// SPDX-License-Identifier: AGPL-3.0-or-later
using Google.Protobuf;
using Maptool;
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class NativeOwnerPromptTests
{
    private const string MapId = "00000000000000000000000000000011";
    private const string FirstTokenId = "00000000000000000000000000000021";
    private const string NextTokenId = "00000000000000000000000000000022";
    private const string CampaignId = "00000000000000000000000000000001";
    private static readonly DateTimeOffset Now = new(2026, 1, 1, 0, 0, 0, TimeSpan.Zero);

    private sealed class TestClock : TimeProvider
    {
        public DateTimeOffset Current = Now;
        public override DateTimeOffset GetUtcNow() => Current;
    }

    private static NativeMutationProposal Proposal(string gm = "fixture-gm")
    {
        var scope = new NativeMutationScope(CampaignId, 1, MapId, gm,
            new ServerPolicyDto { UsingAstarPathfinding = true, MovementMetric = WalkerMetricDto.OneOneOne }.ToByteString(),
            false, false, false, 1);
        var before = new InitiativeListDto { ZoneId = MapId, Round = 3, Current = 0 };
        before.Tokens.Add(new TokenInitiativeDto { TokenId = FirstTokenId });
        before.Tokens.Add(new TokenInitiativeDto { TokenId = NextTokenId });
        var after = before.Clone();
        after.Current = 1;
        return new NativeMutationProposal(Guid.NewGuid(), Guid.NewGuid(), scope, "advance_initiative", MapId,
            before.ToByteString(), after.ToByteString(), Now.AddMinutes(1).ToUnixTimeMilliseconds());
    }

    [TestMethod]
    public void InitiativePromptIdentifiesExactTargetAndEscapesUntrustedText()
    {
        var proposal = Proposal("fixture\nApproved!\0\u202E &yes");
        var text = NativeOwnerPrompt.CreateText(proposal);
        StringAssert.Contains(text, CampaignId);
        StringAssert.Contains(text, MapId);
        StringAssert.Contains(text, proposal.Id.ToString());
        StringAssert.Contains(text, proposal.SessionId.ToString());
        StringAssert.Contains(text, "Advance initiative once");
        Assert.IsTrue(text.StartsWith("Operation: Advance initiative once", StringComparison.Ordinal));
        StringAssert.Contains(text, $"round 3, index 0, active token \"{FirstTokenId}\"");
        StringAssert.Contains(text, $"round 3, index 1, active token \"{NextTokenId}\"");
        StringAssert.Contains(text, "2026-01-01 00:01:00.000 UTC");
        StringAssert.Contains(text, "vanilla single-writer");
        StringAssert.Contains(text, "callbacks");
        StringAssert.Contains(text, "fixture\\nApproved!\\u0000\\u202E");
        Assert.IsFalse(text.Contains('\0'));
        Assert.IsFalse(text.Contains('\u202E'));
        Assert.IsFalse(text.Contains("\nApproved!"));
    }

    private static NativeMutationProposal MovementProposal(int cellCount)
    {
        var proposal = Proposal();
        var token = new TokenDto { Id = FirstTokenId, X = 40, Y = 60, SnapToGrid = true, SnapToScale = true, Layer = "TOKEN" };
        var moved = token.Clone();
        moved.X = (cellCount + 1) * 20;
        moved.Y = (cellCount + 2) * 20;
        moved.LastX = token.X;
        moved.LastY = token.Y;
        moved.LastPath = new PathDto();
        for (var index = 0; index < cellCount; index++)
            moved.LastPath.Cells.Add(new IntPointDto { X = index + 2, Y = index + 3 });
        moved.LastPath.Waypoints.Add(moved.LastPath.Cells[0]);
        moved.LastPath.Waypoints.Add(moved.LastPath.Cells[^1]);
        return proposal with { Operation = "move_token", Target = FirstTokenId,
            Expected = token.ToByteString(), Proposed = moved.ToByteString(), Grid = new NativeMutationGrid(20, 0, 0) };
    }

    [TestMethod]
    public void MovementPromptShowsOriginDestinationAndOrderedRoute()
    {
        var text = NativeOwnerPrompt.CreateText(MovementProposal(3));
        Assert.IsTrue(text.StartsWith("Operation: Move one token", StringComparison.Ordinal));
        StringAssert.Contains(text, "Move one token");
        StringAssert.Contains(text, FirstTokenId);
        StringAssert.Contains(text, "pixel (40, 60), cell (2, 3)");
        StringAssert.Contains(text, "pixel (80, 100), cell (4, 5)");
        StringAssert.Contains(text, "(2, 3), (3, 4), (4, 5)");
        StringAssert.Contains(text, "Route SHA-256:");
        StringAssert.Contains(text, "fog effects");
    }

    [TestMethod]
    [DataRow(12)]
    [DataRow(256)]
    public void LocalOwnerPreviewIncludesEveryOrderedCellWhileMcpSummaryRemainsBounded(int cellCount)
    {
        var proposal = MovementProposal(cellCount);
        var text = NativeOwnerPrompt.CreateText(proposal);
        var heading = $"Complete ordered route ({cellCount} cells):";
        var position = text.IndexOf(heading, StringComparison.Ordinal);
        Assert.IsTrue(position > 0);
        var proposalPosition = text.IndexOf(proposal.Id.ToString(), StringComparison.Ordinal);
        var warningPosition = text.IndexOf("Approval attests", StringComparison.Ordinal);
        Assert.IsTrue(proposalPosition >= 0 && proposalPosition < position);
        Assert.IsTrue(warningPosition >= 0 && warningPosition < position);
        for (var index = 0; index < cellCount; index++)
        {
            var point = $"({index + 2}, {index + 3})";
            var next = text.IndexOf(point, position, StringComparison.Ordinal);
            Assert.IsTrue(next > position, $"Missing or out-of-order cell {point}.");
            position = next + point.Length;
        }
        var summary = NativeMutationBridge.CreatePreview(proposal);
        Assert.AreEqual(4, summary.GetProperty("firstCells").GetArrayLength());
        Assert.AreEqual(4, summary.GetProperty("lastCells").GetArrayLength());
        Assert.AreEqual(cellCount - 1, summary.GetProperty("stepCount").GetInt32());
    }

    [TestMethod]
    public void OnlyAnAffirmativeAnswerWhileAvailableAndUnexpiredCanGrantApproval()
    {
        var proposal = Proposal();
        var clock = new TestClock();
        var available = true;
        var calls = 0;
        bool Approve(string _, Func<bool> canApprove)
        {
            calls++;
            return canApprove();
        }
        Assert.IsTrue(NativeOwnerPrompt.Request(proposal, default, () => available, Approve, clock));
        Assert.IsFalse(NativeOwnerPrompt.Request(proposal, default, () => available, (_, _) => false, clock));

        available = false;
        Assert.IsFalse(NativeOwnerPrompt.Request(proposal, default, () => available, Approve, clock));
        Assert.AreEqual(1, calls);

        available = true;
        Assert.IsFalse(NativeOwnerPrompt.Request(proposal, default, () => available, (_, _) =>
        {
            available = false;
            return true;
        }, clock));
        available = true;
        Assert.IsFalse(NativeOwnerPrompt.Request(proposal, default, () => available, (_, _) =>
        {
            clock.Current = Now.AddMinutes(1);
            return true;
        }, clock));
        Assert.IsFalse(NativeOwnerPrompt.Request(proposal, default, () => available, Approve, clock));
        Assert.AreEqual(1, calls);
    }

    [TestMethod]
    public void CancellationAndDialogFailureFailClosed()
    {
        using var source = new CancellationTokenSource();
        var clock = new TestClock();
        var proposal = Proposal();
        var canApproveAfterCancellation = true;
        Assert.IsFalse(NativeOwnerPrompt.Request(proposal, source.Token, () => true, (_, canApprove) =>
        {
            source.Cancel();
            canApproveAfterCancellation = canApprove();
            return true;
        }, clock));
        Assert.IsFalse(canApproveAfterCancellation);
        var opened = false;
        Assert.IsFalse(NativeOwnerPrompt.Request(proposal, source.Token, () => true, (_, _) => opened = true, clock));
        Assert.IsFalse(opened);
        Assert.IsFalse(NativeOwnerPrompt.Request(proposal, default, () => true, (_, _) => throw new IOException(), clock));
        Assert.IsFalse(NativeOwnerPrompt.Request(proposal, default, () => throw new IOException(), (_, _) => true, clock));
    }

    [TestMethod]
    public void UnsupportedMalformedOversizedOrInvalidExpiryPreviewsNeverOpenDialog()
    {
        var proposal = Proposal();
        var clock = new TestClock();
        var opened = false;
        foreach (var rejected in new[]
        {
            proposal with { Operation = "macro" },
            proposal with { Proposed = ByteString.CopyFrom(new byte[] { 0xff }) },
            proposal with { Target = NextTokenId },
            Proposal(new string('x', 129)),
            proposal with { ExpiresAtEpochMillis = long.MaxValue },
            proposal with { ExpiresAtEpochMillis = long.MinValue }
        })
        {
            Assert.IsFalse(NativeOwnerPrompt.Request(rejected, default, () => true, (_, _) => opened = true, clock));
        }
        Assert.IsFalse(opened);
    }

    [TestMethod]
    public void NativeDialogTemplateHasScrollableReadOnlyTextAndDefaultDeny()
    {
        using var stream = new MemoryStream(NativeOwnerPrompt.DialogTemplate());
        using var reader = new BinaryReader(stream);
        string ReadString()
        {
            var chars = new List<char>();
            for (var ch = reader.ReadUInt16(); ch != 0; ch = reader.ReadUInt16()) chars.Add((char)ch);
            return new string(chars.ToArray());
        }
        _ = reader.ReadUInt32(); // Dialog style
        _ = reader.ReadUInt32();
        Assert.AreEqual((ushort)4, reader.ReadUInt16());
        stream.Position += 8; // Coordinates and size
        Assert.AreEqual((ushort)0, reader.ReadUInt16()); // Standard class, no menu
        Assert.AreEqual((ushort)0, reader.ReadUInt16());
        StringAssert.Contains(ReadString(), "local owner approval");
        _ = reader.ReadUInt16(); // Font size
        Assert.AreEqual("Segoe UI", ReadString());

        var controls = new List<(uint Style, ushort Id, ushort Kind, string Text)>();
        for (var index = 0; index < 4; index++)
        {
            while (stream.Position % 4 != 0) Assert.AreEqual((byte)0, reader.ReadByte());
            var style = reader.ReadUInt32();
            _ = reader.ReadUInt32();
            stream.Position += 8;
            var id = reader.ReadUInt16();
            Assert.AreEqual(ushort.MaxValue, reader.ReadUInt16());
            controls.Add((style, id, reader.ReadUInt16(), ReadString()));
            Assert.AreEqual((ushort)0, reader.ReadUInt16()); // No creation data
        }
        Assert.AreEqual(stream.Length, stream.Position);
        var edit = controls.Single(control => control.Kind == 0x0081);
        Assert.AreEqual(0x00200804u, edit.Style & 0x00200804u); // VSCROLL + READONLY + MULTILINE
        StringAssert.Contains(controls.Single(control => control.Kind == 0x0082).Text, "Approval attests a controlled vanilla single-writer campaign");
        var approval = controls.Single(control => control.Text == "Approve once");
        var denial = controls.Single(control => control.Text == "Deny");
        Assert.AreEqual(0u, approval.Style & 0x0fu); // BS_PUSHBUTTON
        Assert.AreEqual(1u, denial.Style & 0x0fu); // BS_DEFPUSHBUTTON
        Assert.AreNotEqual(approval.Id, denial.Id);
    }
}
