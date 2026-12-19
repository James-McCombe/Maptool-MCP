// SPDX-License-Identifier: AGPL-3.0-or-later
namespace MapTool.Protocol.Transport;

/// <summary>Byte limits for compressed frames and uncompressed protobuf messages.</summary>
public sealed class MapToolMessageLimits
{
    public const int DefaultCompressedBytes = 64 * 1024 * 1024;
    public const int DefaultDecompressedBytes = 128 * 1024 * 1024;
    public const int MaximumSupportedBytes = 256 * 1024 * 1024;

    public MapToolMessageLimits(int compressedBytes = DefaultCompressedBytes,
        int decompressedBytes = DefaultDecompressedBytes)
    {
        ArgumentOutOfRangeException.ThrowIfNegativeOrZero(compressedBytes);
        ArgumentOutOfRangeException.ThrowIfGreaterThan(compressedBytes, MaximumSupportedBytes);
        ArgumentOutOfRangeException.ThrowIfNegativeOrZero(decompressedBytes);
        ArgumentOutOfRangeException.ThrowIfGreaterThan(decompressedBytes, MaximumSupportedBytes);
        CompressedBytes = compressedBytes;
        DecompressedBytes = decompressedBytes;
    }

    public int CompressedBytes { get; }
    public int DecompressedBytes { get; }
}

/// <summary>A frame exceeded a configured size limit. The diagnostic contains only size metadata.</summary>
public sealed class MessageSizeLimitException : IOException
{
    internal MessageSizeLimitException(string stage, int limitBytes, long observedBytes)
        : base($"{stage} size limit exceeded: observed at least {observedBytes} bytes; limit {limitBytes} bytes.")
    {
        LimitBytes = limitBytes;
        ObservedBytes = observedBytes;
    }

    public int LimitBytes { get; }
    public long ObservedBytes { get; }
}
