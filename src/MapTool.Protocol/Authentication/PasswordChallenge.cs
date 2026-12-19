// SPDX-License-Identifier: AGPL-3.0-or-later
// Protocol behavior derived from RPTools MapTool ClientHandshake, HandshakeChallenge and
// CipherUtil at 0016acbddd8958a588caa0c8faaee862420251e9. See third_party/maptool/1.18.9.
using System.Security.Cryptography;
using System.Text;
using Google.Protobuf;
using Maptool;
using Org.BouncyCastle.Crypto;
using Org.BouncyCastle.Crypto.Engines;
using Org.BouncyCastle.Crypto.Modes;
using Org.BouncyCastle.Crypto.Parameters;

namespace MapTool.Protocol.Authentication;

internal static class PasswordChallenge
{
    private static readonly UTF8Encoding Utf8 = new(false, true);

    public static ClientAuthMsg CreateResponse(string username, string password, UseAuthTypeMsg request)
        => CreateResponse(username, password, request, RandomNumberGenerator.GetBytes(16));

    // Explicit response IV only for reproducible interoperability fixtures.
    internal static ClientAuthMsg CreateResponse(
        string username, string password, UseAuthTypeMsg request, byte[] responseIv)
    {
        if (request.AuthType != AuthTypeEnum.SharedPassword)
            throw MapToolAuthenticationException.FromProtocol("Only standard role-password authentication is supported.");
        if (request.Salt.IsEmpty || request.Iv.Length != 16 || responseIv.Length != 16 ||
            request.Challenge.Count is < 1 or > 2)
            throw MapToolAuthenticationException.FromProtocol("The server sent invalid password-challenge parameters.");

        var key = Rfc2898DeriveBytes.Pbkdf2(password, request.Salt.Span, 2000, HashAlgorithmName.SHA1, 16);
        try
        {
            // The normal server sends GM and player challenges. Match the stock client's order.
            foreach (var challenge in request.Challenge)
            {
                byte[] plaintext;
                try
                {
                    plaintext = Transform(false, key, request.Iv.ToByteArray(), challenge.ToByteArray());
                }
                catch (InvalidCipherTextException)
                {
                    continue;
                }

                try
                {
                    string text;
                    try { text = Utf8.GetString(plaintext); }
                    catch (DecoderFallbackException) { continue; }
                    if (!text.StartsWith(username, StringComparison.Ordinal))
                        continue;

                    // Java StringBuilder.reverse preserves UTF-16 surrogate pairs.
                    var runes = text[username.Length..].EnumerateRunes().ToArray();
                    Array.Reverse(runes);
                    var reversed = new StringBuilder();
                    foreach (var rune in runes)
                        reversed.Append(rune.ToString());
                    var response = Utf8.GetBytes(reversed.ToString());
                    try
                    {
                        return new ClientAuthMsg
                        {
                            ChallengeResponse = ByteString.CopyFrom(Transform(true, key, responseIv, response)),
                            Iv = ByteString.CopyFrom(responseIv)
                        };
                    }
                    finally { CryptographicOperations.ZeroMemory(response); }
                }
                finally { CryptographicOperations.ZeroMemory(plaintext); }
            }
            throw MapToolAuthenticationException.FromProtocol("The password did not match a server challenge.");
        }
        finally { CryptographicOperations.ZeroMemory(key); }
    }

    private static byte[] Transform(bool encrypt, byte[] key, byte[] iv, byte[] input)
    {
        var cipher = new GcmBlockCipher(new AesEngine());
        cipher.Init(encrypt, new AeadParameters(new KeyParameter(key), 128, iv));
        var output = new byte[cipher.GetOutputSize(input.Length)];
        try
        {
            var count = cipher.ProcessBytes(input, 0, input.Length, output, 0);
            count += cipher.DoFinal(output, count);
            return output[..count];
        }
        finally { CryptographicOperations.ZeroMemory(output); }
    }
}
