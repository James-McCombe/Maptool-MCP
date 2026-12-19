// SPDX-License-Identifier: AGPL-3.0-or-later
// Fingerprint encoding follows MapTool CipherUtil.publicKeyMD5 and MD5Key.
using System.Security.Cryptography;
using System.Text;

namespace MapTool.Protocol.Authentication;

internal static class ClientIdentity
{
    public static string CreateEphemeralFingerprint()
    {
        using var rsa = RSA.Create(2048);
        return Fingerprint(rsa.ExportSubjectPublicKeyInfo());
    }

    internal static string Fingerprint(byte[] subjectPublicKeyInfo)
    {
        var text = "====== Begin Public Key ======" + Convert.ToBase64String(subjectPublicKeyInfo) +
                   "====== End Public Key ======";
        var canonical = string.Concat(text.Where(c => !char.IsWhiteSpace(c)));
        // MD5 is MapTool's public-key identifier, not a password hash or security decision here.
        return Convert.ToHexStringLower(MD5.HashData(Encoding.UTF8.GetBytes(canonical)));
    }
}
