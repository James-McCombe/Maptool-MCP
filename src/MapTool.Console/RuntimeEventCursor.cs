// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;

namespace MapTool.ConsoleApp;

/// <summary>Tracks the delivery cursor of one opt-in route, including losses in its local relay.</summary>
internal sealed class RuntimeEventCursor(string runtimeId, long last)
{
    internal IEnumerable<JsonElement> Accept(JsonElement frame)
    {
        if (frame.GetProperty("version").GetInt32() != 1 || frame.GetProperty("runtimeId").GetString() != runtimeId)
            throw new IOException("Runtime notification epoch or version changed. Reattach and query runtime_snapshot.");
        long sequence = frame.GetProperty("sequence").GetInt64();
        if (sequence <= last) yield break;

        bool ownerGap = frame.GetProperty("type").GetString() == "event_gap";
        long first = ownerGap ? frame.GetProperty("data").GetProperty("fromSequence").GetInt64() : sequence;
        if (first > last + 1)
            yield return Gap(last + 1, first - 1, "controller_buffer_overflow");
        if (ownerGap)
            yield return Gap(Math.Max(first, last + 1), sequence, "owner_buffer_overflow");
        else
            yield return frame;
        last = sequence;
    }

    private JsonElement Gap(long from, long to, string reason) => JsonSerializer.SerializeToElement(new
    {
        version = 1, runtimeId, sequence = to, type = "event_gap", timestamp = DateTimeOffset.UtcNow,
        campaignId = (string?)null, operationId = (string?)null, data = new { fromSequence = from, toSequence = to, reason }
    });
}
