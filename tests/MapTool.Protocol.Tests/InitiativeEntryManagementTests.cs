// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.Protocol;
using Google.Protobuf;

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

    [TestMethod]
    public void SetValuePreservesRawFractionalStringsAndAllUnrelatedInitiativeData()
    {
        var values = new[] { "13.11", "14.1", "14.11", "14.2" };
        foreach (var value in values)
        {
            var added = InitiativeEntryManagement.Add(List(-1, -1), "mage", value);
            Assert.AreEqual(value, added.Tokens[0].State, "Adding fractional initiative retains the supplied string.");

            var source = List(1, 7, "a", "mage", "b");
            source.HideNpc = true;
            source.Tokens[0].State = "9";
            source.Tokens[0].Holding = true;
            source.Tokens[1].State = "13.11";
            source.Tokens[1].Holding = true;
            source.Tokens[2].State = "12.50";

            var result = InitiativeEntryManagement.SetValue(source, "mage", value);

            Assert.AreEqual(value, result.Tokens[1].State, "The stored string must not be rounded or reformatted.");
            Assert.AreEqual(1, result.Current);
            Assert.AreEqual(7, result.Round);
            Assert.IsTrue(result.HideNpc);
            Assert.IsTrue(result.Tokens[1].Holding);
            CollectionAssert.AreEqual(new[] { "a", "mage", "b" }, result.Tokens.Select(entry => entry.TokenId).ToArray());
            Assert.AreEqual("9", result.Tokens[0].State);
            Assert.IsTrue(result.Tokens[0].Holding);
            Assert.AreEqual("12.50", result.Tokens[2].State);
            Assert.AreEqual("13.11", source.Tokens[1].State, "The source must remain unchanged.");
        }
    }

    [TestMethod]
    public void SetValueMatchesNativeTrimAndUpdatesEveryDuplicateWithoutSorting()
    {
        var source = List(1, 2, "mage", "a", "mage", "b");
        source.Tokens[0].Holding = true;
        source.Tokens[2].Holding = false;

        var result = InitiativeEntryManagement.SetValue(source, "mage", "\t13.2 \r");

        Assert.AreEqual("13.2", result.Tokens[0].State);
        Assert.AreEqual("13.2", result.Tokens[2].State);
        CollectionAssert.AreEqual(new[] { "mage", "a", "mage", "b" }, result.Tokens.Select(entry => entry.TokenId).ToArray());
        Assert.AreEqual(1, result.Current);
        Assert.AreEqual(2, result.Round);
        Assert.IsTrue(result.Tokens[0].Holding);
        Assert.IsFalse(result.Tokens[2].Holding);
    }

    [TestMethod]
    public void CreateValueUpdatesUseNativeIndexedMessagesAndPreserveHolding()
    {
        var source = List(0, 3, "mage", "a", "mage");
        source.Tokens[0].Holding = true;
        source.Tokens[2].Holding = false;

        var messages = InitiativeEntryManagement.CreateValueUpdates("map", "mage", source, "14.11");

        Assert.AreEqual(2, messages.Count);
        foreach (var message in messages)
        {
            Assert.AreEqual(Message.MessageTypeOneofCase.UpdateTokenInitiativeMsg, message.MessageTypeCase);
            Assert.AreEqual("map", message.UpdateTokenInitiativeMsg.ZoneGuid);
            Assert.AreEqual("mage", message.UpdateTokenInitiativeMsg.TokenGuid);
            Assert.AreEqual("14.11", message.UpdateTokenInitiativeMsg.State);
        }
        Assert.AreEqual(2, messages[0].UpdateTokenInitiativeMsg.Index);
        Assert.IsFalse(messages[0].UpdateTokenInitiativeMsg.IsHolding);
        Assert.AreEqual(0, messages[1].UpdateTokenInitiativeMsg.Index);
        Assert.IsTrue(messages[1].UpdateTokenInitiativeMsg.IsHolding);

        var emptyState = InitiativeEntryManagement.CreateValueUpdates("map", "mage", source, "")[0].UpdateTokenInitiativeMsg;
        Assert.AreEqual("", emptyState.State);
        Assert.IsTrue(emptyState.ToByteArray().Zip(emptyState.ToByteArray().Skip(1))
            .Any(pair => pair.First == 0x22 && pair.Second == 0), "An empty string remains distinct from an absent state on the wire.");
    }

    [TestMethod]
    public void SetValueAllowsIntegerEmptyAndNonnumericStringsButRejectsMissingTargetsAndNull()
    {
        Assert.AreEqual("10", InitiativeEntryManagement.SetValue(List(0, 1, "mage"), "mage", "10").Tokens[0].State);
        Assert.AreEqual("", InitiativeEntryManagement.SetValue(List(0, 1, "mage"), "mage", "").Tokens[0].State);
        Assert.AreEqual("ready", InitiativeEntryManagement.SetValue(List(0, 1, "mage"), "mage", "ready").Tokens[0].State);
        Assert.Throws<InvalidOperationException>(() => InitiativeEntryManagement.SetValue(List(0, 1, "other"), "mage", "13.2"));
        Assert.Throws<ArgumentNullException>(() => InitiativeEntryManagement.SetValue(List(0, 1, "mage"), "mage", null!));
    }

    [TestMethod]
    public void SortMatchesNativeNumericStringNullAndStableOrdering()
    {
        var source = List(3, 8, "first", "null", "empty", "last", "fraction", "equal");
        source.Tokens.Add(new TokenInitiativeDto { TokenId = "duplicate" });
        source.Tokens.Add(new TokenInitiativeDto { TokenId = "duplicate" });
        source.Tokens.Add(new TokenInitiativeDto { TokenId = "duplicate" });
        source.HideNpc = true;
        source.Tokens[0].State = "13.11";
        source.Tokens[0].Holding = true;
        source.Tokens[1].State = null;
        source.Tokens[2].State = "";
        source.Tokens[3].State = "13.2";
        source.Tokens[4].State = "13.2";
        source.Tokens[5].State = "14.11";
        source.Tokens[5].Holding = true;
        source.Tokens[6].State = "13.11";
        source.Tokens[7].State = "13.2";
        source.Tokens[8].State = "13.2";
        source.Tokens.Add(new TokenInitiativeDto { TokenId = "duplicate" });
        source.Tokens[9].State = "13.2";

        var result = InitiativeSorting.Sort(source);

        Assert.AreEqual(source.Tokens.Count, result.Tokens.Count);
        Assert.AreEqual("14.11", result.Tokens[0].State);
        Assert.IsTrue(Array.FindIndex(result.Tokens.ToArray(), entry => entry.State == "") < Array.FindIndex(result.Tokens.ToArray(), entry => entry.State is null));
        Assert.AreEqual(8, result.Round);
        Assert.IsTrue(result.HideNpc);
        Assert.IsTrue(result.Tokens[0].Holding);
        Assert.IsTrue(result.Tokens.Any(entry => entry.Holding && entry.State == "14.11"));
        Assert.AreEqual("14.11", result.Tokens[0].State);
    }

    [TestMethod]
    public void SortSupportsBothDirectionsJavaFloatingPointAndOrdinalStrings()
    {
        var source = List(0, 2, "thirteen-eleven", "thirteen-two", "one", "two", "infinity", "nan", "negative-zero", "positive-zero", "word-a", "word-B");
        source.Tokens.Add(new TokenInitiativeDto { TokenId = "hex" });
        source.Tokens.Add(new TokenInitiativeDto { TokenId = "hex" });
        var states = new string?[] { "13.11", "13.2", "14.1", "14.11", "14.2", "Infinity", "NaN", "-0.0", "+0.0", "word-a", "word-B", "0x1.ap2" };
        for (var i = 0; i < states.Length; i++) source.Tokens[i].State = states[i];
        var descending = InitiativeSorting.Sort(source);
        Assert.AreEqual(source.Tokens.Count, descending.Tokens.Count);
        Assert.AreEqual("NaN", descending.Tokens[0].State);
        Assert.IsTrue(Array.FindIndex(descending.Tokens.ToArray(), entry => entry.State == "Infinity") < Array.FindIndex(descending.Tokens.ToArray(), entry => entry.State == "14.2"));
        var ascending = InitiativeSorting.Sort(source, InitiativeSortDirection.Ascending);
        Assert.AreEqual(source.Tokens[source.Current].TokenId, ascending.Tokens[ascending.Current].TokenId);
        Assert.AreEqual("NaN", ascending.Tokens[^1].State);
        Assert.AreEqual("word-B", ascending.Tokens[0].State);
    }

    [TestMethod]
    public void SortHandlesJavaNumericEdgesSuffixesAndStableDuplicateEntries()
    {
        var source = List(0, 3, "negative", "negative-zero", "positive-zero", "positive", "decimal-f", "decimal-d",
            "hex-f", "hex-d", "duplicate", "duplicate", "negative-infinity", "signed-nan", "signed-nan", "invalid-exponent", "invalid-special", "trimmed");
        var states = new[] { "-2", "-0.0", "+0.0", "+2", "1.5f", "1.25D", "0x1.8p0F", "0X1.4p0d",
            "1.5", "1.25", "-Infinity", "+NaN", "-NaN", "1e+", "NaNf", "\u0000\u001F1.0\u001C" };
        for (var i = 0; i < states.Length; i++) source.Tokens[i].State = states[i];

        var sorted = InitiativeSorting.Sort(source);
        var ids = sorted.Tokens.Select(entry => entry.TokenId).ToArray();
        int IndexOf(string id, int occurrence)
        {
            var seen = 0;
            for (var i = 0; i < ids.Length; i++)
                if (ids[i] == id && ++seen == occurrence) return i;
            return -1;
        }

        Assert.AreEqual("+NaN", sorted.Tokens[0].State);
        Assert.AreEqual("-NaN", sorted.Tokens[1].State);
        Assert.IsTrue(IndexOf("positive", 1) < IndexOf("decimal-f", 1));
        Assert.IsTrue(IndexOf("decimal-f", 1) < IndexOf("hex-f", 1));
        Assert.IsTrue(IndexOf("hex-f", 1) < IndexOf("duplicate", 1));
        Assert.IsTrue(IndexOf("duplicate", 1) < IndexOf("decimal-d", 1));
        Assert.IsTrue(IndexOf("decimal-d", 1) < IndexOf("hex-d", 1));
        Assert.IsTrue(IndexOf("hex-d", 1) < IndexOf("duplicate", 2));
        Assert.IsTrue(IndexOf("duplicate", 2) < IndexOf("negative-zero", 1));
        Assert.IsTrue(IndexOf("positive-zero", 1) < IndexOf("negative-zero", 1));
        Assert.IsTrue(IndexOf("negative", 1) < IndexOf("negative-infinity", 1));
        Assert.IsTrue(IndexOf("trimmed", 1) < IndexOf("invalid-special", 1));
        Assert.IsTrue(IndexOf("invalid-special", 1) < IndexOf("invalid-exponent", 1));

        Assert.AreEqual("1.5f", sorted.Tokens[IndexOf("decimal-f", 1)].State);
        Assert.AreEqual("0x1.8p0F", sorted.Tokens[IndexOf("hex-f", 1)].State);
        Assert.AreEqual("\u0000\u001F1.0\u001C", sorted.Tokens[IndexOf("trimmed", 1)].State);
        Assert.AreEqual(source.Tokens.Count, sorted.Tokens.Count);
        Assert.AreEqual(3, sorted.Round);

        foreach (var suffixedNumber in new[] { "1.0f", "1.0F", "1.0d", "1.0D", "0x1.0p0f", "0x1.0p0F", "0x1.0p0d", "0x1.0p0D" })
        {
            var pair = List(-1, -1, "suffixed", "two");
            pair.Tokens[0].State = suffixedNumber;
            pair.Tokens[1].State = "2";
            var pairSorted = InitiativeSorting.Sort(pair);
            Assert.AreEqual("two", pairSorted.Tokens[0].TokenId, $"'{suffixedNumber}' must parse as numeric.");
        }
    }

    [TestMethod]
    public void SortPreservesActiveDuplicateOccurrenceAndUnstartedState()
    {
        var source = List(1, 6, "dup", "middle", "dup");
        source.Tokens[0].State = "1";
        source.Tokens[1].State = "3";
        source.Tokens[2].State = "2";
        source.Tokens[1].Holding = true;
        var result = InitiativeSorting.Sort(source);
        Assert.AreEqual("middle", result.Tokens[result.Current].TokenId);
        Assert.AreEqual(0, result.Current);
        Assert.IsTrue(result.Tokens[0].Holding);
        Assert.AreEqual(6, result.Round);
        var unstarted = InitiativeSorting.Sort(List(-1, -1, "a", "b"));
        Assert.AreEqual(-1, unstarted.Current);
        Assert.AreEqual(-1, unstarted.Round);
    }

    [TestMethod]
    public void SortRecognizesAlreadySortedOrderAsEquivalentAndKeepsOriginalStrings()
    {
        var source = List(1, 1, "a", "b", "c");
        source.Current = -1;
        source.Tokens[0].State = "14.2";
        source.Tokens[1].State = "13.2";
        source.Tokens[2].State = "13.11";
        var result = InitiativeSorting.Sort(source);
        Assert.IsTrue(InitiativeAdvancement.Equivalent(source, result));
        Assert.AreEqual("14.2", result.Tokens[0].State);
        Assert.AreEqual("13.2", result.Tokens[1].State);
        Assert.AreEqual("13.11", result.Tokens[2].State);
    }

    [TestMethod]
    public void MoveAdjacentEntryPreservesDuplicateOccurrenceMetadataAndRound()
    {
        var source = List(1, 7, "dup", "middle", "dup", "last");
        source.Tokens[0].State = "12.5";
        source.Tokens[1].State = "ready";
        source.Tokens[1].Holding = true;
        source.Tokens[2].State = "12.5";
        source.Tokens[3].State = "4";

        var movedUp = InitiativeReordering.Move(source, 2, InitiativeMoveDirection.Up);
        CollectionAssert.AreEqual(new[] { "dup", "dup", "middle", "last" }, movedUp.Tokens.Select(entry => entry.TokenId).ToArray());
        Assert.AreEqual("ready", movedUp.Tokens[2].State);
        Assert.IsTrue(movedUp.Tokens[2].Holding);
        Assert.AreEqual("12.5", movedUp.Tokens[0].State);
        Assert.AreEqual("12.5", movedUp.Tokens[1].State);
        Assert.AreEqual(2, movedUp.Current, "The active entry crossed by the moved duplicate must remain active.");
        Assert.AreEqual(7, movedUp.Round);

        var movedDown = InitiativeReordering.Move(source, 1, InitiativeMoveDirection.Down);
        CollectionAssert.AreEqual(new[] { "dup", "dup", "middle", "last" }, movedDown.Tokens.Select(entry => entry.TokenId).ToArray());
        Assert.AreEqual(1, movedDown.Current);
        Assert.AreEqual(7, movedDown.Round);
        CollectionAssert.AreEqual(new[] { "dup", "middle", "dup", "last" }, source.Tokens.Select(entry => entry.TokenId).ToArray());
    }

    [TestMethod]
    public void MoveActiveEntrySelectsCrossedEntryAndCrossingActivePreservesIt()
    {
        var source = List(1, 9, "before", "active", "after");
        var movedActiveUp = InitiativeReordering.Move(source, 1, InitiativeMoveDirection.Up);
        CollectionAssert.AreEqual(new[] { "active", "before", "after" }, movedActiveUp.Tokens.Select(entry => entry.TokenId).ToArray());
        Assert.AreEqual(1, movedActiveUp.Current);
        Assert.AreEqual("before", movedActiveUp.Tokens[movedActiveUp.Current].TokenId);

        var movedAcrossActive = InitiativeReordering.Move(source, 0, InitiativeMoveDirection.Down);
        Assert.AreEqual("active", movedAcrossActive.Tokens[movedAcrossActive.Current].TokenId);
        Assert.AreEqual(0, movedAcrossActive.Current);

        var movedActiveDown = InitiativeReordering.Move(source, 1, InitiativeMoveDirection.Down);
        Assert.AreEqual("after", movedActiveDown.Tokens[movedActiveDown.Current].TokenId);
        Assert.AreEqual(1, movedActiveDown.Current);
    }

    [TestMethod]
    public void MoveBoundariesAreNoOpsAndUnstartedListsStayUnstarted()
    {
        var source = List(-1, -1, "first", "last");
        Assert.IsTrue(InitiativeEntryManagement.Equivalent(source, InitiativeReordering.Move(source, 0, InitiativeMoveDirection.Up)));
        Assert.IsTrue(InitiativeEntryManagement.Equivalent(source, InitiativeReordering.Move(source, 1, InitiativeMoveDirection.Down)));
        var moved = InitiativeReordering.Move(source, 0, InitiativeMoveDirection.Down);
        Assert.AreEqual(-1, moved.Current);
        Assert.AreEqual(-1, moved.Round);
        CollectionAssert.AreEqual(new[] { "last", "first" }, moved.Tokens.Select(entry => entry.TokenId).ToArray());
        Assert.Throws<ArgumentOutOfRangeException>(() => InitiativeReordering.Move(source, -1, InitiativeMoveDirection.Up));
        Assert.Throws<ArgumentOutOfRangeException>(() => InitiativeReordering.Move(source, 2, InitiativeMoveDirection.Up));
        Assert.Throws<ArgumentOutOfRangeException>(() => InitiativeReordering.Move(source, 0, (InitiativeMoveDirection)12));
    }

    private static InitiativeListDto List(int current, int round, params string[] tokenIds)
    {
        var list = new InitiativeListDto { ZoneId = "map-a", Current = current, Round = round, HideNpc = true };
        foreach (var tokenId in tokenIds) list.Tokens.Add(new TokenInitiativeDto { TokenId = tokenId });
        return list;
    }
}
