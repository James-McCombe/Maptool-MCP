// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Net;
using Maptool;

namespace MapTool.Protocol.Chat;

/// <summary>Decoded metadata and unchanged message body from an incoming MapTool chat event.</summary>
public sealed record IncomingChatMessage(int Channel, string? Recipient, string Sender,
    IReadOnlyList<string> Transforms, string OriginalContent, string ReadableContent)
{
    public static IncomingChatMessage Decode(TextMessageDto? message)
    {
        if (message is null)
            return new(0, null, "", Array.Empty<string>(), "", "[empty chat message]");

        var content = message.Message ?? "";
        return new(message.Channel, string.IsNullOrEmpty(message.Target) ? null : message.Target,
            message.Source ?? "", message.Transform.ToArray(), content, ToPlainText(content));
    }

    public static string ToPlainText(string content)
    {
        ArgumentNullException.ThrowIfNull(content);
        if (string.IsNullOrEmpty(content)) return "[empty chat message]";
        if (!content.Contains('<')) return content;

        var output = new System.Text.StringBuilder(content.Length);
        var suppressedElement = "";
        for (var index = 0; index < content.Length;)
        {
            if (content[index] != '<')
            {
                if (suppressedElement.Length == 0) output.Append(content[index]);
                index++;
                continue;
            }

            var tagEnd = content.IndexOf('>', index + 1);
            if (tagEnd < 0)
            {
                if (suppressedElement.Length == 0) output.Append(content.AsSpan(index));
                break;
            }

            var tag = content.AsSpan(index + 1, tagEnd - index - 1).Trim();
            var closing = !tag.IsEmpty && tag[0] == '/';
            if (closing) tag = tag[1..].TrimStart();
            var nameLength = 0;
            while (nameLength < tag.Length && char.IsLetterOrDigit(tag[nameLength])) nameLength++;
            var name = tag[..nameLength].ToString();

            if (suppressedElement.Length > 0)
            {
                if (closing && name.Equals(suppressedElement, StringComparison.OrdinalIgnoreCase)) suppressedElement = "";
            }
            else if (!closing && (name.Equals("script", StringComparison.OrdinalIgnoreCase) || name.Equals("style", StringComparison.OrdinalIgnoreCase)))
            {
                suppressedElement = name;
            }
            else if (name.Equals("br", StringComparison.OrdinalIgnoreCase) || name.Equals("hr", StringComparison.OrdinalIgnoreCase) ||
                     name.Equals("p", StringComparison.OrdinalIgnoreCase) || name.Equals("div", StringComparison.OrdinalIgnoreCase) ||
                     name.Equals("li", StringComparison.OrdinalIgnoreCase) || name.Equals("tr", StringComparison.OrdinalIgnoreCase) ||
                     name.Equals("table", StringComparison.OrdinalIgnoreCase) || name.Equals("h1", StringComparison.OrdinalIgnoreCase) ||
                     name.Equals("h2", StringComparison.OrdinalIgnoreCase) || name.Equals("h3", StringComparison.OrdinalIgnoreCase) ||
                     name.Equals("h4", StringComparison.OrdinalIgnoreCase) || name.Equals("h5", StringComparison.OrdinalIgnoreCase) ||
                     name.Equals("h6", StringComparison.OrdinalIgnoreCase))
            {
                output.Append('\n');
            }
            else if (name.Equals("td", StringComparison.OrdinalIgnoreCase) || name.Equals("th", StringComparison.OrdinalIgnoreCase))
            {
                output.Append('\t');
            }

            index = tagEnd + 1;
        }

        var decoded = WebUtility.HtmlDecode(output.ToString()).Replace('\u00a0', ' ');
        var lines = decoded.Replace("\r\n", "\n").Replace('\r', '\n').Split('\n');
        var normalized = lines.Select(line => string.Join(" ", line.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries)))
            .Where(line => line.Length > 0);
        return string.Join("\n", normalized).Trim();
    }
}
