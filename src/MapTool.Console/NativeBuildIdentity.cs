// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Globalization;
using System.Reflection;
using System.Text.Json;

namespace MapTool.ConsoleApp;

internal sealed record NativeBuildIdentity(string? Version, string? BuildCommit,
    string? BuildConfiguration, string? BuildTimestampUtc)
{
    internal static NativeBuildIdentity Current { get; } = Read(typeof(NativeBuildIdentity).Assembly);

    internal static NativeBuildIdentity Read(Assembly assembly)
    {
        var metadata = assembly.GetCustomAttributes<AssemblyMetadataAttribute>();
        string? GetValue(string key) => metadata.FirstOrDefault(value => value.Key == key)?.Value;
        return FromMetadata(GetValue("MapToolVersion"), GetValue("MapToolBuildCommit"),
            assembly.GetCustomAttribute<AssemblyConfigurationAttribute>()?.Configuration,
            GetValue("MapToolBuildTimestampUtc"));
    }

    internal static NativeBuildIdentity FromMetadata(string? version, string? commit,
        string? configuration, string? timestamp)
    {
        static string? NonEmpty(string? value) => string.IsNullOrWhiteSpace(value) ? null : value;
        bool fullCommit = commit is { Length: 40 or 64 } && commit.All(Uri.IsHexDigit);
        // Only accept an explicitly UTC value. Never substitute the runtime clock.
        string? utc = timestamp is not null && (timestamp.EndsWith('Z') || timestamp.EndsWith("+00:00", StringComparison.Ordinal)) &&
            DateTimeOffset.TryParse(timestamp, CultureInfo.InvariantCulture, DateTimeStyles.None, out var parsed)
            ? parsed.UtcDateTime.ToString("O", CultureInfo.InvariantCulture) : null;
        return new(NonEmpty(version), fullCommit ? commit!.ToLowerInvariant() : null, NonEmpty(configuration), utc);
    }

    internal JsonElement RuntimeStatus(string hostSessionId) => JsonSerializer.SerializeToElement(new
    {
        version = Version,
        buildCommit = BuildCommit,
        buildConfiguration = BuildConfiguration,
        buildTimestampUtc = BuildTimestampUtc,
        hostProcessId = Environment.ProcessId,
        hostSessionId
    });
}
