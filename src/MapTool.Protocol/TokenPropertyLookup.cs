// SPDX-License-Identifier: AGPL-3.0-or-later
namespace MapTool.Protocol;

internal static class TokenPropertyLookup
{
    public static bool TryGetValue(IReadOnlyDictionary<string, string> properties, string name, out string? value)
    {
        foreach (var property in properties)
        {
            if (!string.Equals(property.Key, name, StringComparison.OrdinalIgnoreCase)) continue;
            value = property.Value;
            return true;
        }

        value = null;
        return false;
    }
}
