// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Net;
using Maptool;

namespace MapTool.Protocol.Chat;

internal static class OutboundChatMessage
{
    /// <summary>Native TextMessage.gm channel, with literal text escaped for MapTool's HTML display.</summary>
    internal static Message Create(string username, string text)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(username);
        ArgumentException.ThrowIfNullOrWhiteSpace(text);
        return new Message
        {
            MessageMsg = new MessageMsg
            {
                Message = new TextMessageDto
                {
                    Channel = 2,
                    Source = username,
                    Message = WebUtility.HtmlEncode(text)
                }
            }
        };
    }
}
