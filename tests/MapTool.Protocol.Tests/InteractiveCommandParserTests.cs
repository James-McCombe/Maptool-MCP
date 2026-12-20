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
}
