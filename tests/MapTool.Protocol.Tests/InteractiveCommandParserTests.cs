// SPDX-License-Identifier: AGPL-3.0-or-later
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

[TestClass]
public class InteractiveCommandParserTests
{
    [TestMethod]
    [DataRow("set-property map token HP value with spaces", 4, "value with spaces")]
    [DataRow("set-property map token HP", 4, "")]
    [DataRow("set-property map token HP  leading and trailing ", 4, " leading and trailing ")]
    [DataRow("chat hello world", 1, "hello world")]
    public void TailPreservesValues(string command, int words, string expected)
        => Assert.AreEqual(expected, InteractiveCommandParser.Tail(command, words));

    [TestMethod]
    [DataRow("ascending", true)]
    [DataRow("DESCENDING", true)]
    [DataRow("0", false)]
    [DataRow("up", false)]
    public void SortDirectionParsing(string value, bool valid)
        => Assert.AreEqual(valid, InteractiveCommandParser.TrySortDirection(value, out _));

    [TestMethod]
    [DataRow("up", true)]
    [DataRow("DOWN", true)]
    [DataRow("1", false)]
    [DataRow("ascending", false)]
    public void MoveDirectionParsing(string value, bool valid)
        => Assert.AreEqual(valid, InteractiveCommandParser.TryMoveDirection(value, out _));

    [TestMethod]
    [DataRow("advance-initiative map", true)]
    [DataRow("advance-initiative", false)]
    [DataRow("add-to-initiative map token 13.11", true)]
    [DataRow("add-to-initiative map token", true)]
    [DataRow("add-to-initiative map", false)]
    [DataRow("remove-from-initiative map token", true)]
    [DataRow("remove-from-initiative map token extra", false)]
    [DataRow("set-initiative-value map token value with spaces", true)]
    [DataRow("set-initiative-value map token", true)]
    [DataRow("set-initiative-value map", false)]
    [DataRow("sort-initiative map ascending", true)]
    [DataRow("sort-initiative map 0", false)]
    [DataRow("move-initiative-entry map 0 up", true)]
    [DataRow("move-initiative-entry map -1 up", false)]
    [DataRow("move-initiative-entry map x down", false)]
    [DataRow("set-initiative-holding map 1 false", true)]
    [DataRow("set-initiative-holding map 1 maybe", false)]
    public void InitiativeCommandArguments(string command, bool valid)
        => Assert.AreEqual(valid, InteractiveCommandParser.IsValidInitiativeCommand(command.Split(' ')));
}
