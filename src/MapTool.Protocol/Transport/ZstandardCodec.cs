// SPDX-License-Identifier: AGPL-3.0-or-later
using ZstdSharp;

namespace MapTool.Protocol.Transport;

internal static class ZstandardCodec
{
    public static byte[] Compress(ReadOnlySpan<byte> payload)
    {
        using var compressor = new Compressor();
        return compressor.Wrap(payload).ToArray();
    }

    public static byte[] Decompress(byte[] compressed, int maximumBytes)
    {
        // MapTool's streaming encoder need not include a decompressed size in the frame.
        using var input = new MemoryStream(compressed, writable: false);
        using var decoder = new DecompressionStream(input);
        using var output = new MemoryStream();
        var buffer = new byte[8192];
        int count;
        while ((count = decoder.Read(buffer, 0, buffer.Length)) != 0)
        {
            if (output.Length + count > maximumBytes)
                throw new MessageSizeLimitException("Incoming decompressed message", maximumBytes, output.Length + count);
            // MemoryStream normally doubles its capacity, which can exceed a non-power-of-two limit.
            if (output.Length + count > output.Capacity)
                output.Capacity = (int)Math.Min(maximumBytes, Math.Max(output.Length + count, 2L * output.Capacity));
            output.Write(buffer, 0, count);
        }
        return output.ToArray();
    }
}
