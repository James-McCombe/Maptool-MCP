// SPDX-License-Identifier: AGPL-3.0-or-later
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class PasswordResolverTests
{
    [TestMethod]
    public void UsesEnvironmentValueExactlyWithoutCallingPrompt()
    {
        const string password = "  exact password\t ";
        var promptCalled = false;

        var resolved = PasswordResolver.Resolve(password, () =>
        {
            promptCalled = true;
            return "prompt value";
        });

        Assert.AreEqual(password, resolved);
        Assert.IsFalse(promptCalled);
    }

    [TestMethod]
    public void UsesInteractivePromptWhenEnvironmentValueIsMissing()
        => AssertUsesInteractivePrompt(null);

    [TestMethod]
    public void UsesInteractivePromptWhenEnvironmentValueIsEmpty()
        => AssertUsesInteractivePrompt("");

    private static void AssertUsesInteractivePrompt(string? environmentPassword)
    {
        var promptCalls = 0;
        var resolved = PasswordResolver.Resolve(environmentPassword, () =>
        {
            promptCalls++;
            return "interactive password";
        });

        Assert.AreEqual("interactive password", resolved);
        Assert.AreEqual(1, promptCalls);
    }
}
