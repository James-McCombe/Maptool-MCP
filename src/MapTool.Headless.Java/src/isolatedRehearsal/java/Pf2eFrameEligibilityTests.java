// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;

/** Invented values test exact comparisons and private transfer without any native execution. */
final class Pf2eFrameEligibilityTests {
    private static final String IMAGE = "image_dict";
    private static final String SOURCES = IsolatedPf2eWrites.SOURCES;
    private static final String TOKEN_PROPERTY = "isolated.frameTransferTokenSha256";

    private Pf2eFrameEligibilityTests() {}

    static void run() {
        checkResourceOrder();
        var ascending = order(false);
        var first = data(ascending);
        var reordered = replace(first, json(IMAGE, "{\"beta\":2,\"alpha\":1}"));
        String input = IsolatedPf2eWrites.normalizedDigest(first);
        var frames = frames(ascending, first);
        var exact = Pf2eFrameEligibility.compare(input, first, frames);
        check(exact.get("allExact").getAsBoolean() && exact.getAsJsonArray("frames").size() == 23, "Complete exact frames");
        check(Pf2eFrameEligibility.compare(input, first, frames(order(true), first)).get("allExact").getAsBoolean(),
                "Static import enumeration order can differ");
        var different = Pf2eFrameEligibility.compare(input, reordered, frames);
        check(!different.get("allExact").getAsBoolean()
                && !different.getAsJsonArray("frames").get(0).getAsJsonObject().get("exact").getAsBoolean(), "Image JSON key order differs in bytes");
        check(!different.toString().contains("alpha") && !different.toString().contains("beta"), "No values in report");

        var temporarySource = new ArrayList<>(frames);
        temporarySource.set(ascending.indexOf(SOURCES), new Pf2eFrameEligibility.Frame(SOURCES,
                NativeConnectedFixtureClient.sha256(Pf2eFrameEligibility.frame(array(SOURCES, "[]")))));
        var source = Pf2eFrameEligibility.compare(input, first, temporarySource);
        check(!source.get("allExact").getAsBoolean() && source.getAsJsonArray("frames").get(22).getAsJsonObject()
                .get("exact").getAsBoolean(), "Initial enabled-source write and restoration independently checked");
        rejects(() -> Pf2eFrameEligibility.compare(input, first, frames.subList(0, 22)));
        var wrongOrder = new ArrayList<>(frames);
        java.util.Collections.swap(wrongOrder, 0, 1);
        rejects(() -> Pf2eFrameEligibility.compare(input, first, wrongOrder));

        Pf2eFrameTransfer.verifyTransition(first, reordered);
        rejects(() -> Pf2eFrameTransfer.verifyTransition(first, replace(first, array(SOURCES, "[]"))));
        rejects(() -> Pf2eFrameTransfer.verifyTransition(first, replace(first, json("unrelated", "{}"))));
        rejects(() -> Pf2eFrameTransfer.verifyTransition(first, replace(first, array(IMAGE, "[]"))));
        rejects(() -> Pf2eFrameTransfer.verifyTransition(first, replace(first,
                GameDataValueDto.newBuilder().setName(IsolatedPf2eWrites.FLAG).setBooleanValue(true).build())));
        rejects(() -> Pf2eFrameTransfer.verifyTransition(first, first.toBuilder().setData(0,
                first.getData(0).toBuilder().addValues(json("extra", "{}"))).build()));
        try { checkTransfer(first, reordered); }
        catch (Exception failure) { throw new AssertionError("Synthetic transfer check failed", failure); }
    }

    private static void checkResourceOrder() {
        PursuitResourceOrder.testPermutations();
        var original = List.of("b.png", "script-a.js", "lang-b.json", "theme-b.json", "other", "a.png", "script-b.js", "lang-a.json", "theme-a.json");
        var expected = List.of("a.png", "script-a.js", "lang-a.json", "theme-a.json", "other", "b.png", "script-b.js", "lang-b.json", "theme-b.json");
        var themes = List.of("theme-a.json", "theme-b.json");
        check(PursuitResourceOrder.reorderSlots(original, List.of("a.png", "b.png"), List.of("lang-a.json", "lang-b.json"), themes)
                .equals(expected), "Only selected slots are changed");
        rejects(() -> PursuitResourceOrder.reorderSlots(original, List.of("a.png", "a.png"), List.of("lang-a.json", "lang-b.json"), themes));
        rejects(() -> PursuitResourceOrder.reorderSlots(original, List.of("a.png", "missing.png"), List.of("lang-a.json", "lang-b.json"), themes));
        rejects(() -> PursuitResourceOrder.reorderSlots(original, List.of("a.png", "b.png"), List.of("lang-a.json", "lang-b.json"), List.of("theme-a.json", "theme-c.json")));
        rejects(() -> PursuitResourceOrder.reorderSlots(original, List.of("a.png", "b.png"), List.of("lang-a.json", "lang-b.json"), List.of("theme-a.json", "lang-a.json")));
        rejects(() -> PursuitResourceOrder.applyPermutation(List.of("a", "b"), new int[]{1, 1}));
        rejects(() -> PursuitResourceOrder.applyPermutation(List.of("a", "b"), new int[]{1, 2}));
        String digest = NativeConnectedFixtureClient.sha256("a\nb\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        PursuitResourceOrder.verifyMembership(List.of("b", "a"), 2, digest);
        rejects(() -> PursuitResourceOrder.verifyMembership(List.of("b", "b"), 2, digest));
        rejects(() -> PursuitResourceOrder.verifyMembership(List.of("b", "c"), 2, digest));
        rejects(() -> PursuitResourceOrder.verifyMembership(List.of("b", "a\n"), 2, digest));
    }

    private static void checkTransfer(DataStoreDto first, DataStoreDto settled) throws Exception {
        String previous = System.getProperty(TOKEN_PROPERTY);
        byte[] nonce = new byte[32];
        Arrays.fill(nonce, (byte) 0x42);
        try {
            System.setProperty(TOKEN_PROPERTY, NativeConnectedFixtureClient.sha256(nonce));
            rejects(() -> Pf2eFrameTransfer.write(new ByteArrayOutputStream(), settled));
            Pf2eFrameTransfer.requireProducer(new ByteArrayInputStream(nonce));
            var output = new ByteArrayOutputStream();
            Pf2eFrameTransfer.write(output, settled);
            var packet = output.toByteArray();
            check(Pf2eFrameTransfer.read(new ByteArrayInputStream(packet), first).equals(settled), "Exact binary handoff");
            rejects(() -> Pf2eFrameTransfer.write(new ByteArrayOutputStream(), first));
            rejects(() -> Pf2eFrameTransfer.requireProducer(new ByteArrayInputStream(nonce)));
            var corrupt = packet.clone(); corrupt[corrupt.length - 1] ^= 1;
            rejects(() -> Pf2eFrameTransfer.read(new ByteArrayInputStream(corrupt), first));
            rejects(() -> Pf2eFrameTransfer.read(new ByteArrayInputStream(Arrays.copyOf(packet, packet.length - 1)), first));
            rejects(() -> Pf2eFrameTransfer.read(new ByteArrayInputStream(Arrays.copyOf(packet, packet.length + 1)), first));
            var overLimit = packet.clone(); overLimit[8] = (byte) 0x7f;
            rejects(() -> Pf2eFrameTransfer.read(new ByteArrayInputStream(overLimit), first));
            System.setProperty(TOKEN_PROPERTY, "0".repeat(64));
            rejects(() -> Pf2eFrameTransfer.read(new ByteArrayInputStream(packet), first));
        } finally {
            Arrays.fill(nonce, (byte) 0);
            if (previous == null) System.clearProperty(TOKEN_PROPERTY);
            else System.setProperty(TOKEN_PROPERTY, previous);
        }
    }

    private static List<String> order(boolean reverse) {
        var result = new ArrayList<>(List.of(IMAGE));
        var staticOrder = IsolatedPf2eWrites.STATIC_DATA.stream().sorted().toList();
        result.addAll(reverse ? staticOrder.reversed() : staticOrder);
        result.addAll(List.of("pz2e_glossary", "pz2e_themes", SOURCES));
        return result;
    }

    private static List<Pf2eFrameEligibility.Frame> frames(List<String> order, DataStoreDto data) {
        return order.stream().map(name -> new Pf2eFrameEligibility.Frame(name, NativeConnectedFixtureClient.sha256(
                Pf2eFrameEligibility.frame(data.getData(0).getValuesList().stream().filter(value -> value.getName().equals(name))
                        .findFirst().orElseThrow())))).toList();
    }

    private static DataStoreDto data(List<String> order) {
        var ns = GameDataDto.newBuilder().setType(IsolatedPf2eWrites.TYPE).setNamespace(IsolatedPf2eWrites.NAMESPACE)
                .addValues(GameDataValueDto.newBuilder().setName(IsolatedPf2eWrites.FLAG).setBooleanValue(false))
                .addValues(GameDataValueDto.newBuilder().setName("unrelated").setStringValue("preserve"));
        for (String name : order.stream().distinct().toList()) {
            ns.addValues(name.equals(SOURCES) || name.equals("pz2e_publications") ? array(name, "[1]") : json(name, "{\"alpha\":1,\"beta\":2}"));
        }
        return DataStoreDto.newBuilder().setDataStoreType("default").addData(ns).build();
    }

    private static DataStoreDto replace(DataStoreDto data, GameDataValueDto value) {
        var ns = data.getData(0).toBuilder();
        for (int i = 0; i < ns.getValuesCount(); i++) {
            if (ns.getValues(i).getName().equals(value.getName())) return data.toBuilder().setData(0, ns.setValues(i, value)).build();
        }
        throw new AssertionError("Synthetic value missing");
    }

    private static GameDataValueDto json(String name, String value) { return GameDataValueDto.newBuilder().setName(name).setJsonValue(value).build(); }
    private static GameDataValueDto array(String name, String value) { return GameDataValueDto.newBuilder().setName(name).setStringValue(value).build(); }

    @FunctionalInterface private interface Checked { void run() throws Exception; }

    private static void rejects(Checked code) {
        try { code.run(); throw new AssertionError("Unexpected eligibility acceptance"); }
        catch (java.io.IOException | IllegalStateException expected) { /* Rejected. */ }
        catch (Exception unexpected) { throw new AssertionError("Unexpected eligibility failure", unexpected); }
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
