// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Buffers.Binary;

namespace MapTool.Protocol.Transport;

/// <summary>A non-owning stream adapter: 4-byte big-endian length, then Zstandard data.</summary>
public sealed class MapToolFrameStream
{
    public const int DefaultMaximumMessageBytes = MapToolMessageLimits.DefaultDecompressedBytes;
    private readonly Stream stream;
    private readonly MapToolMessageLimits limits;

    internal int LastCompressedBytes { get; private set; }
    internal int LastDecompressedBytes { get; private set; }

    public MapToolFrameStream(Stream stream) : this(stream, new MapToolMessageLimits()) { }

    // Preserve callers that explicitly use a single limit for both sizes.
    public MapToolFrameStream(Stream stream, int maximumMessageBytes)
        : this(stream, new MapToolMessageLimits(maximumMessageBytes, maximumMessageBytes)) { }

    public MapToolFrameStream(Stream stream, MapToolMessageLimits limits)
    {
        ArgumentNullException.ThrowIfNull(stream);
        ArgumentNullException.ThrowIfNull(limits);
        this.stream = stream;
        this.limits = limits;
    }

    public Task WriteAsync(ReadOnlyMemory<byte> payload, CancellationToken cancellationToken = default)
        => WriteAsync(payload, cancellationToken, null);

    internal async Task WriteAsync(ReadOnlyMemory<byte> payload, CancellationToken cancellationToken, Action? onWriteStarting)
    {
        if (payload.Length > limits.DecompressedBytes)
            throw new MessageSizeLimitException("Outgoing uncompressed message", limits.DecompressedBytes, payload.Length);
        var compressed = ZstandardCodec.Compress(payload.Span);
        if (compressed.Length > limits.CompressedBytes)
            throw new MessageSizeLimitException("Outgoing compressed frame", limits.CompressedBytes, compressed.Length);
        var header = new byte[4];
        BinaryPrimitives.WriteInt32BigEndian(header, compressed.Length);
        cancellationToken.ThrowIfCancellationRequested();
        onWriteStarting?.Invoke();
        await stream.WriteAsync(header, cancellationToken);
        await stream.WriteAsync(compressed, cancellationToken);
        await stream.FlushAsync(cancellationToken);
    }

    public async Task<byte[]> ReadAsync(CancellationToken cancellationToken = default)
    {
        var header = new byte[4];
        await stream.ReadExactlyAsync(header, cancellationToken);
        var length = BinaryPrimitives.ReadInt32BigEndian(header);
        if (length <= 0)
            throw new InvalidDataException("Received an invalid frame length.");
        if (length > limits.CompressedBytes)
            throw new MessageSizeLimitException("Incoming compressed frame (declared)", limits.CompressedBytes, length);
        var compressed = new byte[length];
        await stream.ReadExactlyAsync(compressed, cancellationToken);
        cancellationToken.ThrowIfCancellationRequested();
        var payload = ZstandardCodec.Decompress(compressed, limits.DecompressedBytes);
        LastCompressedBytes = length;
        LastDecompressedBytes = payload.Length;
        return payload;
    }
}
