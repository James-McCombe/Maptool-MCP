// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Globalization;
using System.Text.Json;
using MapTool.Protocol.Chat;

namespace MapTool.ConsoleApp;

public static partial class NativeMcpServer
{
    private static readonly JsonElement ChatArguments = JsonSerializer.Deserialize<JsonElement>("""
        {"type":"object","properties":{"after":{"type":"string","minLength":1,"maxLength":200,"pattern":"\\S"},
        "limit":{"type":"integer","minimum":1,"maximum":50,"default":10},
        "channels":{"type":"array","minItems":1,"maxItems":6,"uniqueItems":true,"items":{"type":"integer","enum":[0,1,2,5,6,7]}},
        "source":{"type":"string","minLength":1,"maxLength":256,"pattern":"\\S"}},"additionalProperties":false}
        """);

    private static string? ChatCategory(int channel) => channel switch
    {
        0 => "general",
        1 => "say",
        2 => "gm",
        5 => "whisper",
        6 => "gm_and_self",
        7 => "except_self",
        _ => null
    };

    private static bool TryReadChatQuery(IDictionary<string, JsonElement>? arguments,
        out Dictionary<string, object> parameters)
    {
        parameters = new(StringComparer.Ordinal) { ["limit"] = 10 };
        if (arguments is null) return true;
        if (arguments.Keys.Any(key => key is not ("after" or "limit" or "channels" or "source"))) return false;
        foreach (var key in new[] { "after", "source" })
        {
            if (!arguments.TryGetValue(key, out var value)) continue;
            if (!NonBlankString(value) || value.GetString()!.Length > (key == "after" ? 200 : 256)) return false;
            if (key == "source" && !ValidChatIdentity(value.GetString()!)) return false;
            parameters.Add(key, value.GetString()!);
        }
        if (arguments.TryGetValue("limit", out var limit))
        {
            if (limit.ValueKind != JsonValueKind.Number || !limit.TryGetInt32(out int number) || number is < 1 or > 50)
                return false;
            parameters["limit"] = number;
        }
        if (arguments.TryGetValue("channels", out var channels))
        {
            if (channels.ValueKind != JsonValueKind.Array || channels.GetArrayLength() is < 1 or > 6) return false;
            var unique = new HashSet<int>();
            foreach (var item in channels.EnumerateArray())
            {
                if (item.ValueKind != JsonValueKind.Number || !item.TryGetInt32(out int channel) ||
                    ChatCategory(channel) is null || !unique.Add(channel)) return false;
            }
            parameters.Add("channels", unique.ToArray());
        }
        return true;
    }

    private static JsonElement ProjectChatResult(JsonElement result, Dictionary<string, object> parameters)
    {
        var projected = SelectScalars(result, "campaignId", "nextCursor", "hasMore", "gap", "gapReason");
        if (string.IsNullOrWhiteSpace(ReadString(projected["campaignId"])))
            throw new JsonException("Expected native campaign identifier.");
        var messages = result.GetProperty("messages");
        ValidateHistoryPage(projected, messages.GetArrayLength(), (int)parameters["limit"], parameters.GetValueOrDefault("after") as string);
        var records = new List<Dictionary<string, JsonElement>>();
        long previous = 0;
        foreach (var entry in messages.EnumerateArray())
        {
            var record = SelectScalars(entry, "sequence", "observedAt", "channel", "source", "truncated");
            long sequence = record["sequence"].GetInt64();
            string observedAt = ReadString(record["observedAt"]);
            if (sequence <= previous || !observedAt.EndsWith('Z') ||
                !DateTimeOffset.TryParse(observedAt, CultureInfo.InvariantCulture, DateTimeStyles.None, out _))
                throw new JsonException("Unexpected chat ordering or timestamp.");
            previous = sequence;
            int channel = record["channel"].GetInt32();
            string category = ChatCategory(channel) ?? throw new JsonException("Unexpected native chat channel.");
            if (parameters.TryGetValue("channels", out var channels) && !((int[])channels).Contains(channel))
                throw new JsonException("Unexpected chat channel filter result.");
            string source = ReadChatIdentity(record["source"]);
            if (parameters.TryGetValue("source", out var expected) && source != (string)expected)
                throw new JsonException("Unexpected chat source filter result.");
            bool hasTarget = entry.TryGetProperty("target", out var target);
            if (hasTarget != (channel == 5)) throw new JsonException("Unexpected native chat target.");
            if (hasTarget)
                record.Add("target", JsonSerializer.SerializeToElement(ReadChatIdentity(target)));
            string raw = ReadString(entry.GetProperty("message"));
            if (raw.Length > 2048 || (raw.Length > 0 && char.IsHighSurrogate(raw[^1])))
                throw new JsonException("Unexpected native chat message length.");
            record["truncated"].GetBoolean();
            record.Add("category", JsonSerializer.SerializeToElement(category));
            string text = SanitizeChatText(IncomingChatMessage.ToPlainText(raw));
            record.Add("text", JsonSerializer.SerializeToElement(text));
            records.Add(record);
        }
        projected.Add("untrusted", JsonSerializer.SerializeToElement(true));
        projected.Add("messages", JsonSerializer.SerializeToElement(records));
        return JsonSerializer.SerializeToElement(projected);
    }

    private static string ReadChatIdentity(JsonElement value)
    {
        string identity = ReadString(value);
        if (!ValidChatIdentity(identity))
            throw new JsonException("Unexpected native chat identity.");
        return identity;
    }

    private static bool ValidChatIdentity(string identity) =>
        !string.IsNullOrWhiteSpace(identity) && identity.Length <= 256 && !identity.Any(IsUnsafeChatCharacter);

    private static bool IsUnsafeChatCharacter(char character) =>
        char.IsControl(character) || character is '\u061c' or '\u200e' or '\u200f'
            or >= '\u202a' and <= '\u202e' or >= '\u2066' and <= '\u2069';

    private static string SanitizeChatText(string value)
    {
        value = value.Replace("\r\n", "\n").Replace('\r', '\n');
        var characters = value.ToCharArray();
        for (int i = 0; i < characters.Length; i++)
        {
            char character = characters[i];
            if (character is '\n' or '\t') continue;
            if (IsUnsafeChatCharacter(character)) characters[i] = '\ufffd';
        }
        return new string(characters);
    }
}
