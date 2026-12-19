// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Globalization;
using System.Text.RegularExpressions;
using Maptool;

namespace MapTool.Protocol;

public enum InitiativeSortDirection { Descending, Ascending }

public sealed record InitiativeSortConfirmation(string MapId, string MapName,
    InitiativeSortDirection Direction, InitiativeListDto CurrentState, InitiativeListDto ProposedState,
    string? CurrentActiveTokenName, string? ProposedActiveTokenName, IReadOnlyList<TokenDto> MapTokens);

public sealed record InitiativeSortResult(MapTool.Protocol.Snapshots.CampaignStateCache Cache,
    InitiativeSortConfirmation Request, bool Confirmed, bool Cancelled, bool CommandSent,
    bool NoChange, bool ConcurrentChange);

/// <summary>Replicates MapTool 1.18.9 InitiativeList.sort(boolean).</summary>
public static class InitiativeSorting
{
    private static readonly Regex DecimalFloatingPoint = new(
        @"^[+-]?(?:(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?|NaN|Infinity|(?:0[xX](?:[0-9a-fA-F]+(?:\.[0-9a-fA-F]*)?|\.[0-9a-fA-F]+)[pP][+-]?\d+)|(?:[0-9a-fA-F]+(?:\.[0-9a-fA-F]*)?|\.[0-9a-fA-F]+)[pP][+-]?\d+)(?:[fFdD])?$",
        RegexOptions.CultureInvariant | RegexOptions.Compiled);

    public static InitiativeListDto Sort(InitiativeListDto source,
        InitiativeSortDirection direction = InitiativeSortDirection.Descending)
    {
        ArgumentNullException.ThrowIfNull(source);
        if (direction is not InitiativeSortDirection.Descending and not InitiativeSortDirection.Ascending)
            throw new ArgumentOutOfRangeException(nameof(direction));

        var result = source.Clone();
        TokenInitiativeDto? active = source.Current >= 0 && source.Current < source.Tokens.Count
            ? source.Tokens[source.Current] : null;
        var indexed = source.Tokens.Select((entry, index) => (Entry: entry.Clone(), Index: index)).ToArray();
        Array.Sort(indexed, (left, right) =>
        {
            var comparison = CompareState(left.Entry.State, right.Entry.State, direction);
            return comparison != 0 ? comparison : left.Index.CompareTo(right.Index);
        });
        result.Tokens.Clear();
        foreach (var item in indexed) result.Tokens.Add(item.Entry);
        result.Current = active is null ? -1 : Array.FindIndex(indexed, item => item.Index == source.Current);
        return result;
    }

    private static int CompareState(string? left, string? right, InitiativeSortDirection direction)
    {
        var leftValue = ParseNative(left);
        var rightValue = ParseNative(right);
        var factor = direction == InitiativeSortDirection.Ascending ? -1 : 1;
        if (leftValue.Kind == ValueKind.Null && rightValue.Kind == ValueKind.Null) return 0;
        if (leftValue.Kind == ValueKind.Null) return factor;
        if (rightValue.Kind == ValueKind.Null) return -factor;
        if (leftValue.Kind == ValueKind.Number && rightValue.Kind == ValueKind.Number)
            return CompareJavaDouble(rightValue.Number, leftValue.Number) * factor;
        if (leftValue.Kind == ValueKind.String && rightValue.Kind == ValueKind.String)
            return string.CompareOrdinal(rightValue.Text, leftValue.Text) * factor;
        if (leftValue.Kind == ValueKind.Number) return -factor;
        if (rightValue.Kind == ValueKind.Number) return factor;
        throw new InvalidOperationException("Unexpected initiative sort value kind.");
    }

    private static (ValueKind Kind, double Number, string? Text) ParseNative(string? value)
    {
        if (value is null) return (ValueKind.Null, 0, null);
        var trimmed = TrimJavaString(value);
        if (trimmed is "NaN" or "+NaN" or "-NaN") return (ValueKind.Number, double.NaN, null);
        if (trimmed is "Infinity" or "+Infinity") return (ValueKind.Number, double.PositiveInfinity, null);
        if (trimmed == "-Infinity") return (ValueKind.Number, double.NegativeInfinity, null);
        if (!DecimalFloatingPoint.IsMatch(trimmed) ||
            !double.TryParse(StripDecimalTypeSuffix(trimmed), NumberStyles.Float, CultureInfo.InvariantCulture, out var number))
        {
            // Java accepts hexadecimal floating point values; parse those separately.
            if (TryParseHexDouble(trimmed, out number)) return (ValueKind.Number, number, null);
            return (ValueKind.String, 0, value);
        }
        return (ValueKind.Number, number, null);
    }

    private static string TrimJavaString(string value)
    {
        var start = 0;
        var end = value.Length;
        while (start < end && value[start] <= '\u0020') start++;
        while (end > start && value[end - 1] <= '\u0020') end--;
        return value[start..end];
    }

    private static string StripDecimalTypeSuffix(string value)
    {
        if (value.Length > 0 && value[^1] is 'f' or 'F' or 'd' or 'D')
        {
            var withoutSuffix = value[..^1];
            // A suffix is numeric only on a decimal literal. Specials and malformed
            // strings such as "NaNf" stay strings; hexadecimal suffixes are handled
            // by the native-style hexadecimal parser below.
            if (Regex.IsMatch(withoutSuffix,
                    @"^[+-]?(?:(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?)$",
                    RegexOptions.CultureInvariant))
                return withoutSuffix;
        }
        return value;
    }

    private static bool TryParseHexDouble(string text, out double value)
    {
        value = 0;
        var match = Regex.Match(text, @"^([+-]?)0[xX]([0-9a-fA-F]*)(?:\.([0-9a-fA-F]*))?[pP]([+-]?\d+)[fFdD]?$", RegexOptions.CultureInvariant);
        if (!match.Success) return false;
        var whole = match.Groups[2].Value;
        var fraction = match.Groups[3].Value;
        if (whole.Length == 0 && fraction.Length == 0) return false;
        double significand = 0;
        foreach (var digit in whole) significand = significand * 16 + Convert.ToInt32(digit.ToString(), 16);
        var place = 1.0 / 16;
        foreach (var digit in fraction) { significand += Convert.ToInt32(digit.ToString(), 16) * place; place /= 16; }
        if (!int.TryParse(match.Groups[4].Value, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out var exponent)) return false;
        value = Math.ScaleB(significand, exponent);
        if (match.Groups[1].Value == "-") value = -value;
        return true;
    }

    private static int CompareJavaDouble(double left, double right)
    {
        if (double.IsNaN(left)) return double.IsNaN(right) ? 0 : 1;
        if (double.IsNaN(right)) return -1;
        if (left < right) return -1;
        if (left > right) return 1;
        var leftBits = BitConverter.DoubleToInt64Bits(left);
        var rightBits = BitConverter.DoubleToInt64Bits(right);
        return leftBits == rightBits ? 0 : leftBits < rightBits ? -1 : 1;
    }

    private enum ValueKind { Number, String, Null }
}
