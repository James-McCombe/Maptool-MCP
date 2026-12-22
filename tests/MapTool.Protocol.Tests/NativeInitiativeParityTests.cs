// SPDX-License-Identifier: AGPL-3.0-or-later
using Google.Protobuf;
using Maptool;
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class NativeInitiativeParityTests
{
    [TestMethod]
    public async Task ApprovedJavaFixtureMatchesLegacyInitiativeAdvanceAndNativeEnvelope()
    {
        var fixture = ReadFixture();
        var mapId = "00000000000000000000000000000011";
        var first = "00000000000000000000000000000021";
        var second = "00000000000000000000000000000022";
        var campaignId = "00000000000000000000000000000001";
        var source = new InitiativeListDto { ZoneId = mapId, Current = 2, Round = 4, HideNpc = true };
        source.Tokens.Add(new TokenInitiativeDto { TokenId = first, Holding = true, State = "17.5" });
        source.Tokens.Add(new TokenInitiativeDto { TokenId = second });
        source.Tokens.Add(new TokenInitiativeDto { TokenId = first, State = "18.25" });

        Assert.AreEqual(fixture[0], source.ToByteString());
        var advanced = InitiativeAdvancement.Advance(source);
        Assert.AreEqual(fixture[1], advanced.ToByteString());
        Assert.AreEqual(fixture[0], source.ToByteString(), "Advancement must preserve its input.");

        var scope = new NativeMutationScope(campaignId, 1, mapId, "fixture-gm",
            ByteString.CopyFromUtf8("fixture-policy"), false, false, false, 1);
        var sessionId = Guid.NewGuid();
        var proposal = new NativeMutationProposal(Guid.NewGuid(), sessionId, scope, "advance_initiative", mapId,
            fixture[0], fixture[1], DateTimeOffset.UtcNow.AddMinutes(1).ToUnixTimeMilliseconds());
        var approvals = 0;
        var sends = 0;
        var authority = new NativeMutationAuthorizationSession(sessionId, scope.CampaignGeneration,
            scope.PlayerName, scope.CampaignId, (requested, _) =>
            {
                Assert.AreEqual(proposal, requested);
                approvals++;
                return Task.FromResult(true);
            }, (grant, _) =>
            {
                Assert.IsTrue(grant.Approved);
                Assert.AreEqual(proposal, grant.Proposal);
                Assert.AreEqual(1, approvals);
                var envelope = InitiativeAdvancement.Create(InitiativeListDto.Parser.ParseFrom(grant.Proposal.Proposed));
                Assert.IsNull(envelope.UpdateInitiativeMsg.OwnerPermission);
                Assert.AreEqual(fixture[2], envelope.ToByteString());
                sends++;
                return Task.FromResult(new NativeMutationResult(grant.Proposal, NativeMutationDisposition.Verified));
            });

        Assert.AreEqual(NativeMutationDisposition.Verified, (await authority.AuthorizeAsync(proposal)).Disposition);
        Assert.AreEqual(NativeMutationDisposition.Unsent, (await authority.AuthorizeAsync(proposal)).Disposition);
        Assert.AreEqual(1, approvals);
        Assert.AreEqual(1, sends);
    }

    private static ByteString[] ReadFixture()
    {
        for (var directory = new DirectoryInfo(AppContext.BaseDirectory); directory is not null; directory = directory.Parent)
        {
            var path = Path.Combine(directory.FullName, "tests", "fixtures", "native-initiative-1.18.9.txt");
            if (!File.Exists(path)) continue;
            var lines = File.ReadAllLines(path);
            Assert.HasCount(3, lines);
            return lines.Select(ByteString.FromBase64).ToArray();
        }
        throw new FileNotFoundException("Shared native initiative parity fixture not found.");
    }
}
