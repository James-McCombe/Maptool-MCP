// SPDX-License-Identifier: AGPL-3.0-or-later
// Standalone JCA reference fixture generator. No MapTool classes or JAR are loaded.
// Protocol behavior is derived from the pinned MapTool sources; all passwords here
// are deliberately public synthetic test data, never owner credentials.
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

class GenerateAuthenticationFixtures {
    static byte[] sequence(int length, int start) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) bytes[i] = (byte)(start + i);
        return bytes;
    }
    static byte[] key(String password, byte[] salt) throws Exception {
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            .generateSecret(new PBEKeySpec(password.toCharArray(), salt, 2000, 128)).getEncoded();
    }
    static byte[] encrypt(byte[] key, byte[] iv, String text) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        return cipher.doFinal(text.getBytes(StandardCharsets.UTF_8));
    }
    static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        for (byte b : bytes) result.append(String.format("%02x", b & 255));
        return result.toString();
    }
    static void field(String name, String value, boolean last) {
        System.out.println("    \"" + name + "\": \"" + value + "\"" + (last ? "" : ","));
    }
    public static void main(String[] args) throws Exception {
        System.out.println("{\n  \"Vectors\": [");
        String[] users = {"MCP-GM", "GM-\u00e9\ud83c\udfb2"};
        String[] passwords = {"public-test-gm-password", "public-test-\u00e9-\ud83d\udd10"};
        for (int i = 0; i < users.length; i++) {
            byte[] salt = sequence(128, 1 + i);
            byte[] serverIv = sequence(16, 20 + i);
            byte[] responseIv = sequence(16, 50 + i);
            byte[] gmKey = key(passwords[i], salt);
            String nonce = "test-challenge-\u00e9-\ud83c\udfb2-012345";
            System.out.println("  {");
            field("Username", users[i], false);
            field("Password", passwords[i], false);
            field("SaltHex", hex(salt), false);
            field("ServerIvHex", hex(serverIv), false);
            field("ResponseIvHex", hex(responseIv), false);
            field("GmChallengeHex", hex(encrypt(gmKey, serverIv, users[i] + nonce)), false);
            field("PlayerChallengeHex", hex(encrypt(key("public-test-player-password", salt), serverIv, users[i] + nonce)), false);
            field("ExpectedResponseHex", hex(encrypt(gmKey, responseIv, new StringBuilder(nonce).reverse().toString())), true);
            System.out.println(i + 1 == users.length ? "  }" : "  },");
        }
        System.out.println("  ],");
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        byte[] spki = generator.generateKeyPair().getPublic().getEncoded();
        String encoded = "====== Begin Public Key ======\n" + Base64.getEncoder().encodeToString(spki)
            + "\n====== End Public Key ======\n";
        byte[] fingerprint = MessageDigest.getInstance("MD5")
            .digest(encoded.trim().replaceAll("\\s", "").getBytes(StandardCharsets.UTF_8));
        field("SubjectPublicKeyInfoHex", hex(spki), false);
        field("Fingerprint", hex(fingerprint), true);
        System.out.println("}");
    }
}
