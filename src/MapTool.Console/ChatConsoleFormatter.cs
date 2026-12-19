// SPDX-License-Identifier: AGPL-3.0-or-later
using MapTool.Protocol.Chat;

namespace MapTool.ConsoleApp;

public static class ChatConsoleFormatter
{
    public static string Format(IncomingChatMessage message)
    {
        ArgumentNullException.ThrowIfNull(message);
        var recipient = message.Recipient is null ? "" : $" -> {message.Recipient}";
        return $"Chat [channel {message.Channel}] {message.Sender}{recipient}:{Environment.NewLine}{message.ReadableContent}";
    }
}
