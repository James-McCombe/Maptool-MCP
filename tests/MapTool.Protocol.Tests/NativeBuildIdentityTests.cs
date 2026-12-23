// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Reflection;
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class NativeBuildIdentityTests
{
    [TestMethod]
    public void RuntimeReadsConsoleAssemblyMetadata()
    {
        var assembly = typeof(NativeMcpServer).Assembly;
        var metadata = assembly.GetCustomAttributes<AssemblyMetadataAttribute>().ToDictionary(a => a.Key, a => a.Value);
        var identity = NativeBuildIdentity.Current;
        Assert.AreEqual(metadata["MapToolVersion"], identity.Version);
        Assert.AreEqual(assembly.GetCustomAttribute<AssemblyConfigurationAttribute>()?.Configuration, identity.BuildConfiguration);
        Assert.IsTrue(DateTimeOffset.TryParse(metadata["MapToolBuildTimestampUtc"], out var embeddedTimestamp));
        Assert.AreEqual(embeddedTimestamp, DateTimeOffset.Parse(identity.BuildTimestampUtc!));
        Assert.IsTrue(DateTimeOffset.TryParse(identity.BuildTimestampUtc, out var timestamp));
        Assert.AreEqual(TimeSpan.Zero, timestamp.Offset);
        var embeddedCommit = metadata["MapToolBuildCommit"];
        Assert.AreEqual(string.IsNullOrWhiteSpace(embeddedCommit) ? null : embeddedCommit.ToLowerInvariant(), identity.BuildCommit);
        var expectedCommit = Environment.GetEnvironmentVariable("MAPTOOL_EXPECTED_BUILD_COMMIT");
        if (expectedCommit is not null) Assert.AreEqual(expectedCommit == "missing" ? null : expectedCommit, identity.BuildCommit);
    }

    [TestMethod]
    public void MissingOrInvalidMetadataIsReportedHonestly()
    {
        var missing = NativeBuildIdentity.FromMetadata(null, null, null, null);
        Assert.IsNull(missing.Version);
        Assert.IsNull(missing.BuildCommit);
        Assert.IsNull(missing.BuildConfiguration);
        Assert.IsNull(missing.BuildTimestampUtc);
        var invalid = NativeBuildIdentity.FromMetadata("1.0.0", "abc123", "Release", "2026-12-23T12:34:56-05:00");
        Assert.IsNull(invalid.BuildCommit);
        Assert.IsNull(invalid.BuildTimestampUtc);
    }
}
