// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using Google.Protobuf;
using Maptool;
using MapTool.Protocol.Authentication;

namespace MapTool.Protocol.Tests;

[TestClass]
public sealed class AuthenticationTests
{
    internal static FixtureSet Fixtures { get; } = JsonSerializer.Deserialize<FixtureSet>(
        File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "Fixtures", "authentication-java.json")))!;

    [TestMethod]
    public void PasswordResponsesMatchIndependentJavaJcaFixtures()
    {
        foreach (var vector in Fixtures.Vectors)
        {
            var response = PasswordChallenge.CreateResponse(vector.Username, vector.Password,
                vector.Request(), Convert.FromHexString(vector.ResponseIvHex));
            Assert.AreEqual(vector.ExpectedResponseHex, Convert.ToHexStringLower(response.ChallengeResponse.Span));
            Assert.AreEqual(vector.ResponseIvHex, Convert.ToHexStringLower(response.Iv.Span));
        }
    }

    [TestMethod]
    public void ChallengeSelectionMatchesStockClientIteration()
    {
        var vector = Fixtures.Vectors[0];
        var request = vector.Request();
        request.Challenge.Clear();
        request.Challenge.Add(ByteString.CopyFrom(Convert.FromHexString(vector.PlayerChallengeHex)));
        request.Challenge.Add(ByteString.CopyFrom(Convert.FromHexString(vector.GmChallengeHex)));
        var response = PasswordChallenge.CreateResponse(vector.Username, vector.Password, request,
            Convert.FromHexString(vector.ResponseIvHex));
        Assert.AreEqual(vector.ExpectedResponseHex, Convert.ToHexStringLower(response.ChallengeResponse.Span));
    }

    [TestMethod]
    public void PublicKeyFingerprintMatchesJavaEncoding()
    {
        Assert.AreEqual(Fixtures.Fingerprint,
            ClientIdentity.Fingerprint(Convert.FromHexString(Fixtures.SubjectPublicKeyInfoHex)));
    }

    [TestMethod]
    public void WrongPasswordAndUsernameFailWithoutDisclosingChallengeData()
    {
        var vector = Fixtures.Vectors[0];
        foreach (var (username, password) in new[]
        {
            (vector.Username, "incorrect-secret"), ("incorrect-user", vector.Password)
        })
        {
            var error = Assert.Throws<MapToolAuthenticationException>(() =>
                PasswordChallenge.CreateResponse(username, password, vector.Request()));
            Assert.AreEqual("The password did not match a server challenge.", error.Message);
        }
    }

    [TestMethod]
    public void TamperedChallengeIsRejected()
    {
        var vector = Fixtures.Vectors[0];
        var request = vector.Request();
        var damaged = request.Challenge[0].ToByteArray();
        damaged[^1] ^= 1;
        request.Challenge.Clear();
        request.Challenge.Add(ByteString.CopyFrom(damaged));
        Assert.Throws<MapToolAuthenticationException>(() =>
            PasswordChallenge.CreateResponse(vector.Username, vector.Password, request));
    }

    [TestMethod]
    public void InvalidParametersAndAsymmetricAuthenticationAreRejected()
    {
        var vector = Fixtures.Vectors[0];
        var invalid = new[]
        {
            new UseAuthTypeMsg { AuthType = AuthTypeEnum.AsymmetricKey },
            new UseAuthTypeMsg(),
            new UseAuthTypeMsg { Salt = ByteString.CopyFrom(new byte[128]), Iv = ByteString.CopyFrom(new byte[12]) }
        };
        foreach (var request in invalid)
            Assert.Throws<MapToolAuthenticationException>(() =>
                PasswordChallenge.CreateResponse(vector.Username, vector.Password, request));
    }

    internal sealed record FixtureSet(AuthenticationVector[] Vectors, string SubjectPublicKeyInfoHex, string Fingerprint);

    internal sealed record AuthenticationVector(string Username, string Password, string SaltHex,
        string ServerIvHex, string ResponseIvHex, string GmChallengeHex,
        string PlayerChallengeHex, string ExpectedResponseHex)
    {
        public UseAuthTypeMsg Request()
        {
            var request = new UseAuthTypeMsg
            {
                AuthType = AuthTypeEnum.SharedPassword,
                Salt = ByteString.CopyFrom(Convert.FromHexString(SaltHex)),
                Iv = ByteString.CopyFrom(Convert.FromHexString(ServerIvHex))
            };
            request.Challenge.Add(ByteString.CopyFrom(Convert.FromHexString(GmChallengeHex)));
            request.Challenge.Add(ByteString.CopyFrom(Convert.FromHexString(PlayerChallengeHex)));
            return request;
        }
    }
}
