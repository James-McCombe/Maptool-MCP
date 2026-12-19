// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Buffers.Binary;
using System.Text;
using System.Text.Json;
using MapTool.Protocol.Transport;
using ZstdSharp;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class FrameTests
{
    [TestMethod]
    public async Task FrameContainsBigEndianLengthAndStandardZstandardPayload()
    {
        using var stream = new MemoryStream();
        var payload = Encoding.UTF8.GetBytes("independent frame payload");
        await new MapToolFrameStream(stream).WriteAsync(payload);
        var wire = stream.ToArray();
        Assert.AreEqual(wire.Length - 4, BinaryPrimitives.ReadInt32BigEndian(wire));
        CollectionAssert.AreEqual(new byte[] { 0x28, 0xb5, 0x2f, 0xfd }, wire[4..8]);
        using var decompressor = new Decompressor();
        CollectionAssert.AreEqual(payload, decompressor.Unwrap(wire.AsSpan(4)).ToArray());
    }

    [TestMethod]
    public async Task FragmentedHeaderAndBodyAndConsecutiveFramesRemainDistinct()
    {
        using var output = new MemoryStream();
        var writer = new MapToolFrameStream(output);
        var first = Encoding.UTF8.GetBytes("first message");
        var second = Encoding.UTF8.GetBytes(new string('x', 50000));
        await writer.WriteAsync(first);
        await writer.WriteAsync(second);
        using var fragments = new FragmentedStream(output.ToArray(), 1);
        var reader = new MapToolFrameStream(fragments);
        CollectionAssert.AreEqual(first, await reader.ReadAsync());
        CollectionAssert.AreEqual(second, await reader.ReadAsync());
        await Assert.ThrowsAsync<EndOfStreamException>(() => reader.ReadAsync());
    }

    [TestMethod]
    public async Task ConsecutiveFramesInOneReadBufferRemainDistinct()
    {
        using var stream = new MemoryStream();
        var frames = new MapToolFrameStream(stream);
        await frames.WriteAsync(new byte[] { 1, 2, 3 });
        await frames.WriteAsync(new byte[] { 4, 5 });
        stream.Position = 0;
        CollectionAssert.AreEqual(new byte[] { 1, 2, 3 }, await frames.ReadAsync());
        CollectionAssert.AreEqual(new byte[] { 4, 5 }, await frames.ReadAsync());
    }

    [TestMethod]
    public async Task JavaStyleStreamingZstandardWithoutContentSizeIsAccepted()
    {
        var payload = Encoding.UTF8.GetBytes(new string('s', 3000));
        using var compressed = new MemoryStream();
        using (var encoder = new CompressionStream(compressed, leaveOpen: true))
            encoder.Write(payload);
        using var wire = new MemoryStream();
        var header = new byte[4];
        BinaryPrimitives.WriteInt32BigEndian(header, (int)compressed.Length);
        wire.Write(header);
        compressed.Position = 0;
        compressed.CopyTo(wire);
        wire.Position = 0;
        CollectionAssert.AreEqual(payload, await new MapToolFrameStream(wire).ReadAsync());
    }

    [TestMethod]
    public void CompressionRoundTripsEmptyBinaryAndUnicodeData()
    {
        foreach (var payload in new[]
        {
            Array.Empty<byte>(), Encoding.UTF8.GetBytes("MapTool 🎲 é"),
            Enumerable.Range(0, 65536).Select(i => (byte)i).ToArray()
        })
            CollectionAssert.AreEqual(payload, ZstandardCodec.Decompress(ZstandardCodec.Compress(payload), 100000));
    }

    [TestMethod]
    public void DecodesIndependentPythonStandardLibraryZstandardFixture()
    {
        var path = Path.Combine(AppContext.BaseDirectory, "Fixtures", "zstandard-python.json");
        using var fixture = JsonDocument.Parse(File.ReadAllText(path));
        var payload = Convert.FromHexString(fixture.RootElement.GetProperty("PayloadHex").GetString()!);
        var compressed = Convert.FromHexString(fixture.RootElement.GetProperty("CompressedHex").GetString()!);
        CollectionAssert.AreEqual(payload, ZstandardCodec.Decompress(compressed, 100000));
    }

    [TestMethod]
    public async Task InvalidLengthsAndTruncatedFramesAreRejected()
    {
        foreach (var length in new[] { 0, -1 })
        {
            var header = new byte[4];
            BinaryPrimitives.WriteInt32BigEndian(header, length);
            using var stream = new MemoryStream(header);
            await Assert.ThrowsAsync<InvalidDataException>(() => new MapToolFrameStream(stream, 1024).ReadAsync());
        }
        foreach (var bytes in new[] { new byte[] { 0, 0 }, new byte[] { 0, 0, 0, 5, 1, 2 } })
        {
            using var stream = new MemoryStream(bytes);
            await Assert.ThrowsAsync<EndOfStreamException>(() => new MapToolFrameStream(stream).ReadAsync());
        }
    }

    [TestMethod]
    public void DecompressedSizeLimitAndCorruptCompressionAreRejected()
    {
        var compressed = ZstandardCodec.Compress(new byte[10000]);
        Assert.Throws<MessageSizeLimitException>(() => ZstandardCodec.Decompress(compressed, 100));
        Assert.Throws<ZstdException>(() => ZstandardCodec.Decompress(new byte[] { 1, 2, 3, 4, 5 }, 100));
        Assert.Throws<EndOfStreamException>(() => ZstandardCodec.Decompress(compressed[..^1], 20000));
    }

    [TestMethod]
    public async Task IndependentLimitsAcceptExactBoundariesAndRejectOneByteOver()
    {
        var payload = new byte[10000];
        using var wire = new MemoryStream();
        await new MapToolFrameStream(wire).WriteAsync(payload);
        var compressedLength = (int)wire.Length - 4;
        wire.Position = 0;
        CollectionAssert.AreEqual(payload, await new MapToolFrameStream(wire,
            new MapToolMessageLimits(compressedLength, payload.Length)).ReadAsync());

        wire.Position = 0;
        var compressed = await Assert.ThrowsAsync<MessageSizeLimitException>(() => new MapToolFrameStream(wire,
            new MapToolMessageLimits(compressedLength - 1, payload.Length)).ReadAsync());
        Assert.AreEqual(4L, wire.Position, "Reject the header before allocating or reading the body.");
        Assert.AreEqual(compressedLength - 1, compressed.LimitBytes);
        Assert.AreEqual((long)compressedLength, compressed.ObservedBytes);

        wire.Position = 0;
        var decompressed = await Assert.ThrowsAsync<MessageSizeLimitException>(() => new MapToolFrameStream(wire,
            new MapToolMessageLimits(compressedLength, payload.Length - 1)).ReadAsync());
        Assert.AreEqual(payload.Length - 1, decompressed.LimitBytes);
        Assert.AreEqual((long)payload.Length, decompressed.ObservedBytes);
        foreach (var authenticated in new[] { false, true })
        {
            StringAssert.Contains(MapTool.ConsoleApp.OperationFailureDiagnostics.Describe(compressed, authenticated, false), "Incoming compressed frame");
            StringAssert.Contains(MapTool.ConsoleApp.OperationFailureDiagnostics.Describe(decompressed, authenticated, false), "Incoming decompressed message");
        }
        var wrapped = new MapToolSession.MapToolConnectionLostException("untrusted", decompressed);
        var diagnostic = MapTool.ConsoleApp.OperationFailureDiagnostics.Describe(wrapped, true, true);
        StringAssert.Contains(diagnostic, "Reconcile authoritative state before retrying");
        StringAssert.Contains(diagnostic, "Incoming decompressed message");
        Assert.IsFalse(diagnostic.Contains("untrusted"));
        StringAssert.Contains(MapTool.ConsoleApp.OperationFailureDiagnostics.Describe(new InitiativeRefreshException(compressed), true, true), "No mutation was sent");
    }

    [TestMethod]
    public void InvalidMessageLimitsAreRejected()
    {
        foreach (var invalid in new[] { 0, -1, MapToolMessageLimits.MaximumSupportedBytes + 1, int.MaxValue })
        {
            Assert.Throws<ArgumentOutOfRangeException>(() => new MapToolMessageLimits(invalid, 1));
            Assert.Throws<ArgumentOutOfRangeException>(() => new MapToolMessageLimits(1, invalid));
        }
        var maximum = new MapToolMessageLimits(MapToolMessageLimits.MaximumSupportedBytes, 1);
        Assert.AreEqual(MapToolMessageLimits.MaximumSupportedBytes, maximum.CompressedBytes);
        Assert.AreEqual(1, maximum.DecompressedBytes);
    }

    [TestMethod]
    public async Task CancelledReadsDoNotContinue()
    {
        using var stream = new MemoryStream(new byte[4]);
        using var cancellation = new CancellationTokenSource();
        cancellation.Cancel();
        await Assert.ThrowsAsync<TaskCanceledException>(() =>
            new MapToolFrameStream(stream).ReadAsync(cancellation.Token));
    }

    private sealed class FragmentedStream(byte[] bytes, int fragmentSize) : MemoryStream(bytes)
    {
        public override ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default)
            => base.ReadAsync(buffer[..Math.Min(fragmentSize, buffer.Length)], cancellationToken);
    }

    [TestMethod]
    public async Task InitiativeMutationInterruptedDuringFrameWriteReportsUncertainDelivery()
    {
        using var caller = new CancellationTokenSource();
        using var stream = new CancelAfterHeaderStream(caller);
        var transmission = new InitiativeMutationTransmission();
        var message = new Maptool.Message { UpdateInitiativeMsg = new Maptool.UpdateInitiativeMsg
        {
            List = new Maptool.InitiativeListDto { ZoneId = "map-a" }
        }};
        var error = await Assert.ThrowsAsync<InitiativeMutationInterruptedException>(() =>
            transmission.WriteAsync(new MapToolFrameStream(stream), message, caller.Token));
        Assert.AreEqual(4L, stream.Length);
        Assert.AreEqual(0, error.CompletedWrites);
        Assert.IsTrue(error.WriteInProgress);
        Assert.IsTrue(transmission.MayHaveTransmitted);
        var diagnostic = MapTool.ConsoleApp.OperationFailureDiagnostics.Describe(error, authenticated: true, initiativeOperation: true);
        StringAssert.Contains(diagnostic, "Delivery of the current frame is uncertain");
        StringAssert.Contains(diagnostic, "Completed local mutation writes: 0");
    }

    [TestMethod]
    public async Task InitiativeMutationCancelledBeforeFrameWriteHasNoUncertainDelivery()
    {
        using var caller = new CancellationTokenSource();
        using var stream = new MemoryStream();
        caller.Cancel();
        var transmission = new InitiativeMutationTransmission();
        var error = await Assert.ThrowsAsync<OperationCanceledException>(() =>
            transmission.WriteAsync(new MapToolFrameStream(stream), new Maptool.Message(), caller.Token));
        Assert.IsFalse(error is InitiativeMutationInterruptedException);
        Assert.AreEqual(0L, stream.Length);
        Assert.IsFalse(transmission.MayHaveTransmitted);
    }

    private sealed class CancelAfterHeaderStream(CancellationTokenSource caller) : MemoryStream
    {
        public override async ValueTask WriteAsync(ReadOnlyMemory<byte> buffer, CancellationToken cancellationToken = default)
        {
            await base.WriteAsync(buffer, cancellationToken);
            caller.Cancel();
        }
    }
}
