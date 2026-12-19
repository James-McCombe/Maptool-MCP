// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.Protocol;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class InitiativeAdvancementTests
{
    [TestMethod]
    public void AdvancesNormallyAndPreservesEveryOtherFieldAndEntry()
    {
        var source = CreateList(current: 0, round: 4, count: 3);
        source.HideNpc = true;
        source.Tokens[0].Holding = true;
        source.Tokens[0].State = "held-state";
        var next = InitiativeAdvancement.Advance(source);

        Assert.AreEqual(1, next.Current);
        Assert.AreEqual(4, next.Round);
        Assert.IsTrue(next.HideNpc);
        Assert.AreEqual(3, next.Tokens.Count);
        Assert.AreEqual("token-0", next.Tokens[0].TokenId);
        Assert.IsTrue(next.Tokens[0].Holding);
        Assert.AreEqual("held-state", next.Tokens[0].State);
        Assert.AreEqual("token-2", next.Tokens[2].TokenId);
        Assert.AreEqual(0, source.Current, "Advancing must not mutate the source DTO.");
    }

    [TestMethod]
    public void RollsOverAtLastEntryAndAdvancesSingleEntryRound()
    {
        var rollover = InitiativeAdvancement.Advance(CreateList(current: 2, round: 1, count: 3));
        Assert.AreEqual(0, rollover.Current);
        Assert.AreEqual(2, rollover.Round);

        var single = InitiativeAdvancement.Advance(CreateList(current: 0, round: 7, count: 1));
        Assert.AreEqual(0, single.Current);
        Assert.AreEqual(8, single.Round);
    }

    [TestMethod]
    public void StartsUnstartedListAtFirstEntryAndEmptyListIsUnchanged()
    {
        var unstarted = InitiativeAdvancement.Advance(CreateList(current: -1, round: -1, count: 2));
        Assert.AreEqual(0, unstarted.Current);
        Assert.AreEqual(1, unstarted.Round);

        var empty = CreateList(current: -1, round: -1, count: 0);
        var unchanged = InitiativeAdvancement.Advance(empty);
        Assert.AreEqual(-1, unchanged.Current);
        Assert.AreEqual(-1, unchanged.Round);
        Assert.AreEqual(0, unchanged.Tokens.Count);
    }

    [TestMethod]
    [DataRow(-1, -1, 1, 0)]
    [DataRow(5, -1, 5, 0)]
    [DataRow(-1, 0, 1, 1)]
    public void PartiallyInitializedRoundAndCurrentAdvanceIndependently(int startRound, int startCurrent, int expectedRound, int expectedCurrent)
    {
        var result = InitiativeAdvancement.Advance(CreateList(startCurrent, startRound, 2));
        Assert.AreEqual(expectedRound, result.Round);
        Assert.AreEqual(expectedCurrent, result.Current);
        Assert.AreEqual(2, result.Tokens.Count);
    }

    [TestMethod]
    public void UpdateMessageContainsClonedFullInitiativeList()
    {
        var list = CreateList(0, 3, 2);
        var message = InitiativeAdvancement.Create(list);
        Assert.AreEqual(Message.MessageTypeOneofCase.UpdateInitiativeMsg, message.MessageTypeCase);
        Assert.AreEqual("map-a", message.UpdateInitiativeMsg.List.ZoneId);
        Assert.AreEqual(0, message.UpdateInitiativeMsg.List.Current);
        Assert.AreEqual(3, message.UpdateInitiativeMsg.List.Round);
        Assert.AreEqual(2, message.UpdateInitiativeMsg.List.Tokens.Count);
        Assert.AreNotSame(list, message.UpdateInitiativeMsg.List);
    }

    [TestMethod]
    public void EquivalenceDetectsAnyObservableInitiativeFieldChange()
    {
        var before = CreateList(0, 3, 2);
        var after = before.Clone();
        Assert.IsTrue(InitiativeAdvancement.Equivalent(before, after));
        after.Tokens[1].Holding = true;
        Assert.IsFalse(InitiativeAdvancement.Equivalent(before, after));
    }

    private static InitiativeListDto CreateList(int current, int round, int count)
    {
        var list = new InitiativeListDto { ZoneId = "map-a", Current = current, Round = round };
        for (var i = 0; i < count; i++) list.Tokens.Add(new TokenInitiativeDto { TokenId = $"token-{i}" });
        return list;
    }
}
