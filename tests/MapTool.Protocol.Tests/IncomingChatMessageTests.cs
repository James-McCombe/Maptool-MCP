// SPDX-License-Identifier: AGPL-3.0-or-later
using Maptool;
using MapTool.ConsoleApp;
using MapTool.Protocol.Chat;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class IncomingChatMessageTests
{
    [TestMethod]
    public void PlainTextAndAvailableMetadataArePreserved()
    {
        var source = new TextMessageDto { Channel = 2, Source = "Goblin", Message = "Attack roll: 15 + 4 = 19" };
        source.Target = "MCP-GM";
        source.Transform.Add("fixture-transform");

        var decoded = IncomingChatMessage.Decode(source);
        Assert.AreEqual(2, decoded.Channel);
        Assert.AreEqual("Goblin", decoded.Sender);
        Assert.AreEqual("MCP-GM", decoded.Recipient);
        CollectionAssert.AreEqual(new[] { "fixture-transform" }, decoded.Transforms.ToArray());
        Assert.AreEqual(source.Message, decoded.OriginalContent);
        Assert.AreEqual(source.Message, decoded.ReadableContent);
        StringAssert.Contains(ChatConsoleFormatter.Format(decoded), "Attack roll: 15 + 4 = 19");
    }

    [TestMethod]
    public void Pf2eStyleHtmlCardKeepsCombatTextOrderAndLineBreaks()
    {
        const string html = "<div style='color:red'><h3>Awakened Tree - Branch +6</h3><div>REACH 15</div><table>" +
            "<tr><th>Attack Roll</th></tr><tr><td>5 + 16 - 10 = 11</td></tr>" +
            "<tr><th>Damage</th></tr><tr><td>2d8+6 = 17 bludgeoning</td></tr>" +
            "<tr><th>Critical Damage</th></tr><tr><td>(2d8+6)x2 = 34 bludgeoning</td></tr>" +
            "</table><img src='never-fetch' alt='decoration'><script>unsafe()</script></div>";
        var decoded = IncomingChatMessage.Decode(new TextMessageDto { Message = html, Source = "GM" });
        const string expected = "Awakened Tree - Branch +6\nREACH 15\nAttack Roll\n5 + 16 - 10 = 11\nDamage\n2d8+6 = 17 bludgeoning\nCritical Damage\n(2d8+6)x2 = 34 bludgeoning";
        Assert.AreEqual(html, decoded.OriginalContent);
        Assert.AreEqual(expected, decoded.ReadableContent);
        Assert.IsFalse(decoded.ReadableContent.Contains("unsafe", StringComparison.Ordinal));
        Assert.IsFalse(decoded.ReadableContent.Contains("never-fetch", StringComparison.Ordinal));
    }

    [TestMethod]
    public void HtmlEntitiesAndMalformedMarkupAreHandledAsInertText()
    {
        Assert.AreEqual("A & B < C\nDice: 2d6+3", IncomingChatMessage.ToPlainText("<p>A &amp; B &lt; C</p><p>Dice: 2d6+3</p>"));
        Assert.AreEqual("unfinished</b", IncomingChatMessage.ToPlainText("<b>unfinished</b"));
        Assert.AreEqual("left < right", IncomingChatMessage.ToPlainText("left < right"));
    }

    [TestMethod]
    public void EmptyAndAbsentMessagesAreSafeAndMissingRecipientStaysAbsent()
    {
        var empty = IncomingChatMessage.Decode(new TextMessageDto { Message = "" });
        Assert.AreEqual("", empty.OriginalContent);
        Assert.AreEqual("[empty chat message]", empty.ReadableContent);
        Assert.IsNull(empty.Recipient);
        var absent = IncomingChatMessage.Decode(null);
        Assert.AreEqual("[empty chat message]", absent.ReadableContent);
    }
}
