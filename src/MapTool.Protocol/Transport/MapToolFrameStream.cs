// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Buffers.Binary;

namespace MapTool.Protocol.Transport;

/// <summary>A non-owning stream adapter: 4-byte big-endian length, then Zstandard data.</summary>
public sealed class MapToolFrameStream
{
    // Milestone 1 only consumes handshake data, not a potentially much larger campaign.
    public const int DefaultMaximumMessageBytes = 16 * 1024 * 1024;
    private readonly Stream stream;
    private readonly int maximumMessageBytes;

    public MapToolFrameStream(Stream stream, int maximumMessageBytes = DefaultMaximumMessageBytes)
    {
        ArgumentNullException.ThrowIfNull(stream);
        ArgumentOutOfRangeException.ThrowIfNegativeOrZero(maximumMessageBytes);
        this.stream = stream;
        this.maximumMessageBytes = maximumMessageBytes;
    }

    public Task WriteAsync(ReadOnlyMemory<byte> payload, CancellationToken cancellationToken = default)
        => WriteAsync(payload, cancellationToken, null);

    internal async Task WriteAsync(ReadOnlyMemory<byte> payload, CancellationToken cancellationToken, Action? onWriteStarting)
    {
        if (payload.Length > maximumMessageBytes)
            throw new InvalidDataException("Outgoing message exceeds the handshake size limit.");
        var compressed = ZstandardCodec.Compress(payload.Span);
        if (compressed.Length > maximumMessageBytes)
            throw new InvalidDataException("Compressed message exceeds the handshake size limit.");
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
        if (length <= 0 || length > maximumMessageBytes)
            throw new InvalidDataException("Received an invalid or oversized handshake frame length.");
        var compressed = new byte[length];
        await stream.ReadExactlyAsync(compressed, cancellationToken);
        cancellationToken.ThrowIfCancellationRequested();
        return ZstandardCodec.Decompress(compressed, maximumMessageBytes);
    }
}
