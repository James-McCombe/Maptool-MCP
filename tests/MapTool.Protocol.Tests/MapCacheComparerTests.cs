// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.Protocol.Snapshots;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class MapCacheComparerTests
{
    [TestMethod]
    public void IdenticalAndReorderedSetsMatch()
    {
        var map = new ZoneDto { Id = "map", Tokens = { new TokenDto { Id = "a", OwnerList = { "a", "b" } }, new TokenDto { Id = "b" } } };
        map.Tokens[0].Properties["A"] = "a";
        map.Tokens[0].Properties["B"] = "b";
        var actual = map.Clone();
        actual.Tokens[0].OwnerList.Clear();
        actual.Tokens[0].OwnerList.Add(new[] { "b", "a" });
        actual.Tokens[0].Properties.Clear();
        actual.Tokens[0].Properties["B"] = "b";
        actual.Tokens[0].Properties["A"] = "a";
        var first = actual.Tokens[0];
        actual.Tokens.RemoveAt(0);
        actual.Tokens.Add(first);
        Assert.IsTrue(MapCacheComparer.Compare(map, map.Clone()).Matches);
        Assert.IsTrue(MapCacheComparer.Compare(map, actual).Matches);
    }

    [TestMethod]
    public void ComparesRawValuesPresenceTokenMembershipStateAndInitiative()
    {
        var map = new ZoneDto { Id = "map", Tokens = { new TokenDto { Id = "a", X = 1 }, new TokenDto { Id = "removed" } },
            Initiative = new InitiativeListDto { ZoneId = "map", Tokens = { new TokenInitiativeDto { TokenId = "a" } } } };
        map.Tokens[0].Properties["same length"] = new string('a', 1000);
        var actual = map.Clone();
        var token = actual.Tokens[0];
        token.Properties["same length"] = new string('b', 1000);
        token.Properties["empty"] = "";
        token.X = 2;
        token.LastX = 1;
        token.State["HP"] = new TokenDto.Types.State { DoubleValue = 0.5 };
        token.GmName = "GM";
        actual.Tokens.RemoveAt(1);
        actual.Tokens.Add(new TokenDto { Id = "added" });
        actual.Initiative.Round = 2;
        actual.Initiative.Current = 1;
        actual.Initiative.Tokens[0].Holding = true;
        actual.Initiative.Tokens[0].State = "";
        var result = MapCacheComparer.Compare(map, actual);
        var fields = result.Differences.ToDictionary(d => d.Field);
        Assert.AreEqual(12, fields.Count);
        Assert.AreEqual(new string('a', 1000), fields["token a.properties[same length]"].Cached);
        Assert.AreEqual(new string('b', 1000), fields["token a.properties[same length]"].Authoritative);
        Assert.IsNull(fields["token a.properties[empty]"].Cached);
        Assert.AreEqual("", fields["token a.properties[empty]"].Authoritative);
        Assert.IsNull(fields["initiative[0].state"].Cached);
        Assert.AreEqual("", fields["initiative[0].state"].Authoritative);
        Assert.IsFalse(fields["token a.gm_name"].IncrementallyTracked);
        Assert.IsTrue(fields["token a.state[HP]"].IncrementallyTracked);
        Assert.IsNull(fields["token added.existence"].Cached);
        Assert.IsNull(fields["token removed.existence"].Authoritative);
        Assert.AreEqual(1, map.Tokens[0].X);
        token.Properties["same length"] = "later";
        Assert.AreEqual(new string('b', 1000), fields["token a.properties[same length]"].Authoritative);
    }
}
