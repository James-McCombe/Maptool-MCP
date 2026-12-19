// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.Protocol;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class InitiativeEntryManagementTests
{
    [TestMethod]
    public void AddAppendsStateStringDefaultHoldAndAllowsDuplicates()
    {
        var source = List(2, 5, "a", "b");
        source.HideNpc = true;
        source.Tokens[0].Holding = true;
        source.Tokens[0].State = "4";
        var added = InitiativeEntryManagement.Add(source, "a", " 10 ");

        Assert.AreEqual(3, added.Tokens.Count);
        Assert.AreEqual("a", added.Tokens[2].TokenId);
        Assert.AreEqual("10", added.Tokens[2].State);
        Assert.IsFalse(added.Tokens[2].Holding);
        Assert.AreEqual(2, added.Current);
        Assert.AreEqual(5, added.Round);
        Assert.IsTrue(added.HideNpc);
        Assert.IsTrue(added.Tokens[0].Holding);
        Assert.AreEqual("4", added.Tokens[0].State);
        Assert.AreEqual(2, source.Tokens.Count, "The source DTO must remain unchanged.");
    }

    [TestMethod]
    public void AddToEmptyAndUnstartedListLeavesRoundAndCurrentUnchanged()
    {
        var empty = InitiativeEntryManagement.Add(List(-1, -1), "elf", "10");
        Assert.AreEqual(1, empty.Tokens.Count);
        Assert.AreEqual(-1, empty.Current);
        Assert.AreEqual(-1, empty.Round);
        Assert.IsFalse(empty.Tokens[0].Holding);

        var unstarted = InitiativeEntryManagement.Add(List(-1, -1, "first"), "elf", "10");
        Assert.AreEqual(-1, unstarted.Current);
        Assert.AreEqual(-1, unstarted.Round);
        CollectionAssert.AreEqual(new[] { "first", "elf" }, unstarted.Tokens.Select(entry => entry.TokenId).ToArray());
    }

    [TestMethod]
    public void RemoveBeforeCurrentPreservesActiveTokenAtShiftedIndex()
    {
        var result = InitiativeEntryManagement.Remove(List(2, 8, "a", "b", "c", "d"), "b");
        CollectionAssert.AreEqual(new[] { "a", "c", "d" }, result.Tokens.Select(entry => entry.TokenId).ToArray());
        Assert.AreEqual(1, result.Current);
        Assert.AreEqual("c", result.Tokens[result.Current].TokenId);
        Assert.AreEqual(8, result.Round);
    }

    [TestMethod]
    public void RemoveCurrentSelectsNextAtZeroOrPreviousAtLaterIndex()
    {
        var first = InitiativeEntryManagement.Remove(List(0, 3, "a", "b", "c"), "a");
        Assert.AreEqual(0, first.Current);
        Assert.AreEqual("b", first.Tokens[first.Current].TokenId);
        Assert.AreEqual(3, first.Round);

        var middle = InitiativeEntryManagement.Remove(List(1, 3, "a", "b", "c"), "b");
        Assert.AreEqual(0, middle.Current);
        Assert.AreEqual("a", middle.Tokens[middle.Current].TokenId);
        Assert.AreEqual(3, middle.Round);
    }

    [TestMethod]
    public void RemoveAfterCurrentPreservesActiveIndexAndFinalRemovalUnstartsCurrent()
    {
        var after = InitiativeEntryManagement.Remove(List(1, 6, "a", "b", "c", "d"), "d");
        Assert.AreEqual(1, after.Current);
        Assert.AreEqual("b", after.Tokens[after.Current].TokenId);
        Assert.AreEqual(6, after.Round);

        var final = InitiativeEntryManagement.Remove(List(0, 6, "only"), "only");
        Assert.AreEqual(0, final.Tokens.Count);
        Assert.AreEqual(-1, final.Current);
        Assert.AreEqual(6, final.Round);
    }

    [TestMethod]
    public void RemoveAbsentTokenIsNoOpAndDuplicateOccurrencesAreAllRemoved()
    {
        var source = List(1, 4, "a", "b", "a", "c");
        source.Tokens[0].Holding = true;
        var absent = InitiativeEntryManagement.Remove(source, "missing");
        Assert.IsTrue(InitiativeAdvancement.Equivalent(source, absent));

        var removed = InitiativeEntryManagement.Remove(source, "a");
        CollectionAssert.AreEqual(new[] { "b", "c" }, removed.Tokens.Select(entry => entry.TokenId).ToArray());
        Assert.AreEqual(0, removed.Current);
        Assert.AreEqual("b", removed.Tokens[removed.Current].TokenId);
        Assert.IsFalse(removed.Tokens[0].Holding);
        Assert.IsTrue(source.Tokens[0].Holding);
    }

    private static InitiativeListDto List(int current, int round, params string[] tokenIds)
    {
        var list = new InitiativeListDto { ZoneId = "map-a", Current = current, Round = round, HideNpc = true };
        foreach (var tokenId in tokenIds) list.Tokens.Add(new TokenInitiativeDto { TokenId = tokenId });
        return list;
    }
}
