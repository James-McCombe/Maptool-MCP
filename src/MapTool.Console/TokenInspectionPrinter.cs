// SPDX-License-Identifier: AGPL-3.0-or-later
using Google.Protobuf;
using Maptool;
using System.Text.Json;

namespace MapTool.ConsoleApp;

public static class TokenInspectionPrinter
{
    public static void Print(TokenDto token, TextWriter output)
    {
        output.WriteLine($"Token: {token.Name} (ID: {token.Id}) | X={token.X}, Y={token.Y} | Type={token.TokenType} | Layer={token.Layer}");
        // Protobuf JSON preserves the native field names and optional attributes, including raw property strings.
        using var document = JsonDocument.Parse(new JsonFormatter(JsonFormatter.Settings.Default.WithFormatDefaultValues(true)).Format(token));
        output.WriteLine(JsonSerializer.Serialize(document.RootElement, new JsonSerializerOptions { WriteIndented = true }));
    }
}
