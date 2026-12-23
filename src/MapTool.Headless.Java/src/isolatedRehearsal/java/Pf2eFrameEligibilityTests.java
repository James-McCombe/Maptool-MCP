// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.rptools.maptool.client.functions.MacroJavaScriptBridge;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.MTScriptDataConversion;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;

/** Synthetic inputs test native value conversion and private transfer without framework callback execution. */
final class Pf2eFrameEligibilityTests {
    private static final String IMAGE = "image_dict";
    private static final String SOURCES = IsolatedPf2eWrites.SOURCES;
    private static final String TOKEN_PROPERTY = "isolated.frameTransferTokenSha256";

    private Pf2eFrameEligibilityTests() {}

    static void run() {
        checkResourceOrder();
        try { checkAdaptiveOrder(); }
        catch (Exception failure) { throw new AssertionError("Synthetic adaptive order check failed", failure); }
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

    private static void checkAdaptiveOrder() throws Exception {
        var fixed = PursuitResourceOrder.fixedPngOrder();
        var png = new ArrayList<>(fixed);
        java.util.Collections.swap(png, 0, 1);
        var baseline = new PursuitResourceOrder.Order(fixed, List.of(0, 1, 2, 3), List.of(0, 1, 2, 3));
        var alternate = new PursuitResourceOrder.Order(png, List.of(0, 1, 2, 3), List.of(0, 1, 2, 3));
        String archive = "a".repeat(64), target = "b".repeat(64);
        check(!baseline.alternateToFixed() && alternate.alternateToFixed()
                && !baseline.fingerprint(archive, target).equals(alternate.fingerprint(archive, target)),
                "Alternate PNG order is independently fingerprinted");
        check(!alternate.fingerprint(archive, target).equals(alternate.fingerprint(archive, "c".repeat(64)))
                && !alternate.fingerprint(archive, target).equals(alternate.fingerprint("c".repeat(64), target)),
                "Profile fingerprint is bound to its archive and target data");
        png.set(0, png.get(1));
        check(alternate.alternateToFixed() && alternate.png().stream().distinct().count() == 83, "Profile is immutable");
        rejects(() -> new PursuitResourceOrder.Order(png, List.of(0, 1, 2, 3), List.of(0, 1, 2, 3)));
        rejects(() -> new PursuitResourceOrder.Order(fixed, List.of(0, 1, 2, 4), List.of(0, 1, 2, 3)));
        checkAdaptiveModeRejections(alternate);

        var paths = List.of("public/icons/alpha.png", "public/icons/beta.png");
        String first = "\"alpha\":\"lib://ca.pz2e/icons/alpha.png\"";
        String second = "\"beta\":\"lib://ca.pz2e/icons/beta.png\"";
        String reversed = "{" + second + "," + first + "}";
        check(Pf2eAdaptiveResourceOrder.imageOrder(json(IMAGE, reversed), paths).equals(List.of(1, 0)),
                "Image permutation comes from named native member order");
        rejects(() -> Pf2eAdaptiveResourceOrder.imageOrder(json(IMAGE, "{" + first + "}"), paths));
        rejects(() -> Pf2eAdaptiveResourceOrder.imageOrder(json(IMAGE, "{" + first + "," + first + "," + second + "}"), paths));
        rejects(() -> Pf2eAdaptiveResourceOrder.imageOrder(json(IMAGE, reversed.replace("icons/beta", "other/beta")), paths));
        rejects(() -> Pf2eAdaptiveResourceOrder.imageOrder(json(IMAGE, reversed + " "), paths));
        rejects(() -> Pf2eAdaptiveResourceOrder.imageOrder(json(IMAGE, reversed), List.of(paths.getFirst(), paths.getFirst())));

        rejects(() -> Pf2eAdaptiveResourceOrder.strictObject("{\"outer\":{\"key\":\"one\",\"key\":\"two\"}}"));
        rejects(() -> Pf2eAdaptiveResourceOrder.strictObject("{\"key\":1}"));
        rejects(() -> Pf2eAdaptiveResourceOrder.strictObject("{\"key\":[]}"));
        rejects(() -> Pf2eAdaptiveResourceOrder.strictObject("{\"key\":\"value\"}{}"));
        check(Pf2eAdaptiveResourceOrder.strictObject("{\"k\":".repeat(31) + "{}" + "}".repeat(31)).has("k"),
                "Maximum reviewed object nesting is permitted");
        rejects(() -> Pf2eAdaptiveResourceOrder.strictObject("{\"k\":".repeat(32) + "{}" + "}".repeat(32)));
        rejects(() -> Pf2eAdaptiveResourceOrder.strictObject("{\"key\":\"" + "x".repeat(4 * 1024 * 1024) + "\"}"));
        var permutations = Pf2eAdaptiveResourceOrder.permutations();
        check(permutations.size() == 24 && permutations.stream().distinct().count() == 24,
                "Every four-resource candidate is bounded and distinct");

        // Java HashMap collision keys permit multiple traversal orders without changing content.
        // Obtain the alternate target from the pinned bridge, then run target-only selection.
        var languages = List.of(Pf2eAdaptiveResourceOrder.strictObject("{\"Aa\":\"a\",\"shared\":{\"same\":\"v\"}}"),
                Pf2eAdaptiveResourceOrder.strictObject("{\"BB\":\"b\",\"shared\":{\"same\":\"v\"}}"),
                Pf2eAdaptiveResourceOrder.strictObject("{\"10\":\"ten\"}"),
                Pf2eAdaptiveResourceOrder.strictObject("{\"2\":\"two\"}"));
        var themes = List.of(Pf2eAdaptiveResourceOrder.strictObject("{\"themeName\":\"Aa\",\"value\":\"a\"}"),
                Pf2eAdaptiveResourceOrder.strictObject("{\"themeName\":\"BB\",\"value\":\"b\"}"),
                Pf2eAdaptiveResourceOrder.strictObject("{\"themeName\":\"third\",\"value\":\"c\"}"),
                Pf2eAdaptiveResourceOrder.strictObject("{\"themeName\":\"fourth\",\"value\":\"d\"}"));
        rejects(() -> Pf2eAdaptiveResourceOrder.aggregate(List.of(languages.getFirst(),
                Pf2eAdaptiveResourceOrder.strictObject("{\"Aa\":\"different\"}")), List.of(0, 1), false));
        var overlapping = List.of(Pf2eAdaptiveResourceOrder.strictObject("{\"shared\":{\"child\":\"value\"}}"),
                Pf2eAdaptiveResourceOrder.strictObject("{\"shared\":\"text\"}"));
        check(Pf2eAdaptiveResourceOrder.aggregate(overlapping, List.of(0, 1), false).equals(overlapping.getLast())
                && Pf2eAdaptiveResourceOrder.aggregate(overlapping, List.of(1, 0), false).equals(overlapping.getLast()),
                "Reviewed nonempty string wins the object overlap in both directions");
        rejects(() -> Pf2eAdaptiveResourceOrder.aggregate(List.of(overlapping.getFirst(),
                Pf2eAdaptiveResourceOrder.strictObject("{\"shared\":\"\"}")), List.of(0, 1), false));
        rejects(() -> Pf2eAdaptiveResourceOrder.aggregate(List.of(themes.getFirst(), themes.getFirst()), List.of(0, 1), true));
        try (var context = Context.newBuilder("js").allowAllAccess(false).build()) {
            var parse = context.eval("js", "JSON.parse");
            var order = List.of(1, 0, 2, 3);
            var glossary = nativeTarget("pz2e_glossary", parse.execute(Pf2eAdaptiveResourceOrder.aggregate(languages, order, false).toString()));
            var theme = nativeTarget("pz2e_themes", parse.execute(Pf2eAdaptiveResourceOrder.aggregate(themes, order, true).toString()));
            check(Pf2eAdaptiveResourceOrder.candidate(languages, glossary, parse, false).equals(order)
                    && Pf2eAdaptiveResourceOrder.candidate(themes, theme, parse, true).equals(order),
                    "Finite native conversion finds the alternate exact candidates");
            rejects(() -> Pf2eAdaptiveResourceOrder.candidate(languages,
                    glossary.toBuilder().setJsonValue(glossary.getJsonValue() + " ").build(), parse, false));
        }
    }

    private static void checkAdaptiveModeRejections(PursuitResourceOrder.Order order) {
        String profile = "isolated.fixture.profile", diagnostic = "isolated.pursuit.nativeResourceOrder";
        String priorProfile = System.getProperty(profile), priorDiagnostic = System.getProperty(diagnostic);
        try {
            System.clearProperty(profile);
            rejects(PursuitResourceOrder::beginAdaptiveTarget);
            rejects(() -> PursuitResourceOrder.beginAdaptiveDerived(order));
            System.setProperty(profile, "pf2e-pursuit");
            System.setProperty(diagnostic, "true");
            rejects(PursuitResourceOrder::beginAdaptiveTarget);
            rejects(() -> PursuitResourceOrder.beginAdaptiveDerived(order));
        } finally {
            if (priorProfile == null) System.clearProperty(profile);
            else System.setProperty(profile, priorProfile);
            if (priorDiagnostic == null) System.clearProperty(diagnostic);
            else System.setProperty(diagnostic, priorDiagnostic);
        }
    }

    private static GameDataValueDto nativeTarget(String name, Value object) throws Exception {
        Object converted = MacroJavaScriptBridge.getInstance().JavaScriptToMTScriptType(object);
        var value = new MTScriptDataConversion().parseMTScriptString(name, converted);
        return new DataStoreManager().getDefaultDataStoreForRemoteUpdate().toDto(value).get(5, TimeUnit.SECONDS);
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
