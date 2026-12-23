// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;

/** Private, non-persistent handoff of one completed offline initializer's settled datastore. */
final class Pf2eFrameTransfer {
    private static final int MAGIC = 0x50463245;
    private static final int VERSION = 1;
    private static final int MAX_DATA_BYTES = 128 * 1024 * 1024;
    private static final int HASH_BYTES = 32;
    private static final String TOKEN_PROPERTY = "isolated.frameTransferTokenSha256";
    private static byte[] producerBinding;
    private static boolean producerAttempted;
    private static boolean producerUsed;

    private Pf2eFrameTransfer() {}

    static synchronized void requireProducer(InputStream input) throws IOException {
        require(!producerAttempted && producerBinding == null && !producerUsed);
        producerAttempted = true;
        byte[] expected = binding();
        byte[] nonce = input.readNBytes(HASH_BYTES);
        try {
            require(nonce.length == HASH_BYTES && input.read() == -1 && Arrays.equals(expected, sha256(nonce)));
            producerBinding = expected;
        } finally {
            Arrays.fill(nonce, (byte) 0);
        }
    }

    static synchronized void write(OutputStream output, DataStoreDto settled) throws IOException {
        require(producerBinding != null && !producerUsed);
        byte[] binding = producerBinding;
        producerBinding = null;
        producerUsed = true;
        byte[] normalized = HexFormat.of().parseHex(IsolatedPf2eWrites.normalizedDigest(settled));
        require(settled.getSerializedSize() > 0 && settled.getSerializedSize() <= MAX_DATA_BYTES);
        byte[] raw = settled.toByteArray();
        try {
            var stream = new DataOutputStream(output);
            stream.writeInt(MAGIC);
            stream.writeInt(VERSION);
            stream.writeInt(raw.length);
            stream.write(binding);
            stream.write(normalized);
            stream.write(sha256(raw));
            stream.write(raw);
            stream.flush();
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    static DataStoreDto read(InputStream input, DataStoreDto saved) throws IOException {
        var stream = new DataInputStream(input);
        require(stream.readInt() == MAGIC && stream.readInt() == VERSION);
        int length = stream.readInt();
        require(length > 0 && length <= MAX_DATA_BYTES);
        byte[] receivedBinding = stream.readNBytes(HASH_BYTES);
        require(Arrays.equals(receivedBinding, binding()));
        byte[] expectedNormalized = stream.readNBytes(HASH_BYTES);
        require(expectedNormalized.length == HASH_BYTES);
        byte[] expected = stream.readNBytes(HASH_BYTES);
        require(expected.length == HASH_BYTES);
        byte[] raw = stream.readNBytes(length);
        try {
            // The supervisor closes stdin only after the producer has exited. Require EOF so
            // a fresh consumer cannot begin before the prior rehearsal has finished cleanup.
            require(raw.length == length && stream.read() == -1 && Arrays.equals(expected, sha256(raw)));
            var settled = DataStoreDto.parseFrom(raw);
            require(Arrays.equals(expectedNormalized, HexFormat.of().parseHex(IsolatedPf2eWrites.normalizedDigest(settled))));
            verifyTransition(saved, settled);
            return settled;
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    static void verifyTransition(DataStoreDto saved, DataStoreDto settled) {
        IsolatedPf2eWrites.normalizedDigest(saved);
        IsolatedPf2eWrites.normalizedDigest(settled);
        require(saved.toBuilder().clearData().build().equals(settled.toBuilder().clearData().build()));
        var originalNamespace = saved.getData(0);
        var settledNamespace = settled.getData(0);
        require(originalNamespace.toBuilder().clearValues().build().equals(settledNamespace.toBuilder().clearValues().build()));
        var before = values(saved);
        var after = values(settled);
        require(before.keySet().equals(after.keySet()));
        for (var entry : before.entrySet()) {
            String property = entry.getKey();
            var received = after.get(property);
            boolean reviewed = IsolatedPf2eWrites.STATIC_DATA.contains(property)
                    || List.of("image_dict", "pz2e_glossary", "pz2e_themes").contains(property);
            if (!reviewed || IsolatedPf2eWrites.SOURCES.equals(property)) require(entry.getValue().equals(received));
            else require(IsolatedPf2eWrites.nativeJsonShape(entry.getValue()) && IsolatedPf2eWrites.nativeJsonShape(received));
        }
    }

    private static Map<String, GameDataValueDto> values(DataStoreDto data) {
        var values = new HashMap<String, GameDataValueDto>();
        for (var value : data.getData(0).getValuesList()) require(values.putIfAbsent(value.getName(), value) == null);
        return values;
    }

    private static byte[] sha256(byte[] raw) {
        try { return MessageDigest.getInstance("SHA-256").digest(raw); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable", impossible); }
    }

    private static byte[] binding() {
        String expected = System.getProperty(TOKEN_PROPERTY);
        require(System.console() == null && expected != null && expected.matches("[0-9a-f]{64}"));
        return HexFormat.of().parseHex(expected);
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalStateException("Offline native datastore handoff rejected");
    }
}
