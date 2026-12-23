// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;

/** Exact resource enumeration for the separately staged, guarded pursuit test only. */
public final class PursuitResourceOrder {
    private static final String NAMESPACE = "ca.pz2e";
    private static final String ASSET_MD5 = "c6708ef88cbd167a4f45a29d880d75b4";
    static final String ALL_PATHS_SHA256 = "db73ebdd5abe3599323533bc8a6b6209c768548a006d21720420fbbac477ee4b";
    static final String PNG_PATHS_SHA256 = "d1daa9c49c88950b705a70a7b86cc966010a13ce666eb9cc77ba182b3bd8f418";
    static final String LANGUAGE_PATHS_SHA256 = "3a7d7652e93ebf23ab2b22b2443e689ace13ebfdc8e0a649a7b6a202c6db23e9";
    static final String THEME_PATHS_SHA256 = "0f530fa6db5f2b7339dcd9dc8d699c6626b1f37207574e5cac95ec87678fa7e2";

    // Reviewed saved image_dict member order as indexes into the sorted pinned PNG path set.
    // The language order likewise reproduces the reviewed saved glossary in the static model.
    private static final int[] PNG_ORDER = {17,56,9,62,61,63,70,13,39,53,65,81,46,72,28,32,24,35,0,33,54,2,66,16,30,4,
            34,50,77,26,19,11,15,6,69,79,20,36,37,22,74,10,58,8,14,76,43,48,68,44,12,18,29,27,64,23,71,80,38,67,
            40,41,1,25,55,3,51,75,73,82,45,5,47,78,52,42,49,21,57,60,7,59,31};
    private static final int[] LANGUAGE_ORDER = {2,1,0,3};
    private static final int[] THEME_ORDER = {0,1,2,3};
    private static Boolean observedStable;
    private static boolean adaptiveTarget;
    private static Order adaptiveDerived;
    private static Order observedAdaptive;

    record Order(List<Integer> png, List<Integer> languages, List<Integer> themes) {
        Order {
            png = checkedOrder(png, 83);
            languages = checkedOrder(languages, 4);
            themes = checkedOrder(themes, 4);
        }

        private static List<Integer> checkedOrder(List<Integer> order, int count) {
            require(order.size() == count && new HashSet<>(order).size() == count
                    && order.stream().allMatch(i -> i != null && i >= 0 && i < count));
            return List.copyOf(order);
        }

        String fingerprint(String archiveSha256, String targetDataSha256) {
            require(archiveSha256.matches("[0-9a-f]{64}") && targetDataSha256.matches("[0-9a-f]{64}"));
            try {
                String binding = "pf2e-pursuit-adaptive-v1\n" + NAMESPACE + "\n" + ASSET_MD5 + "\n"
                        + archiveSha256 + "\n" + ALL_PATHS_SHA256 + "\n" + targetDataSha256 + "\n"
                        + png + "\n" + languages + "\n" + themes + "\n";
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(binding.getBytes(StandardCharsets.US_ASCII)));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException("Pursuit resource digest unavailable", impossible);
            }
        }

        boolean alternateToFixed() {
            // Require an actual alternate image-member order, not an equivalent language permutation.
            return !png.equals(java.util.Arrays.stream(PNG_ORDER).boxed().toList());
        }
    }

    private PursuitResourceOrder() {}

    public static synchronized List<String> files(String namespace, String assetMd5, Collection<String> nativePaths) {
        var original = new ArrayList<>(nativePaths);
        if (!"pf2e-pursuit".equals(System.getProperty("isolated.fixture.profile")) || !NAMESPACE.equals(namespace)) return original;
        String mode = System.getProperty("isolated.mode");
        require("offline".equals(mode) || "host".equals(mode) || "client".equals(mode));
        IsolatedNetworkGuard.requireMode(mode);
        require(ASSET_MD5.equalsIgnoreCase(assetMd5));

        // Importer strips library/ from content files and adds root files as metadata/ paths.
        verifyMembership(original, 361, ALL_PATHS_SHA256);
        var png = original.stream().filter(path -> path.endsWith(".png")).sorted().toList();
        verifyMembership(png, 83, PNG_PATHS_SHA256);
        var languages = original.stream().filter(path -> path.contains("/lang_data/") && !path.contains("sf2e-overrides")).sorted().toList();
        verifyMembership(languages, 4, LANGUAGE_PATHS_SHA256);
        var themes = original.stream().filter(path -> path.contains("/themes/")).sorted().toList();
        verifyMembership(themes, 4, THEME_PATHS_SHA256);

        String diagnostic = System.getProperty("isolated.pursuit.nativeResourceOrder");
        require(diagnostic == null || "true".equals(diagnostic));
        if (adaptiveTarget || adaptiveDerived != null) {
            require("offline".equals(mode) && diagnostic == null);
            var order = adaptiveTarget ? new Order(indices(original, png), indices(original, languages), indices(original, themes))
                    : adaptiveDerived;
            require(observedAdaptive == null || observedAdaptive.equals(order));
            observedAdaptive = order;
            // Adaptive evidence deliberately remains ineligible for the legacy connected proof.
            observe(false);
            if (adaptiveTarget) return original;
            return reorderSlots(original, applyOrder(png, order.png()), applyOrder(languages, order.languages()),
                    applyOrder(themes, order.themes()));
        }
        boolean stable = diagnostic == null;
        observe(stable);
        if (!stable) return original;
        return reorderSlots(original, applyPermutation(png, PNG_ORDER), applyPermutation(languages, LANGUAGE_ORDER),
                applyPermutation(themes, THEME_ORDER));
    }

    static synchronized void beginAdaptiveTarget() {
        requireAdaptiveSetup();
        adaptiveTarget = true;
    }

    static synchronized void beginAdaptiveDerived(Order order) {
        requireAdaptiveSetup();
        require(order != null);
        adaptiveDerived = order;
    }

    private static void requireAdaptiveSetup() {
        IsolatedNetworkGuard.requireMode("offline");
        require("pf2e-pursuit".equals(System.getProperty("isolated.fixture.profile"))
                && System.getProperty("isolated.pursuit.nativeResourceOrder") == null
                && !adaptiveTarget && adaptiveDerived == null && observedStable == null && observedAdaptive == null);
    }

    static synchronized Order adaptiveOrderObserved(boolean target) {
        require(target == adaptiveTarget && (target || adaptiveDerived != null) && observedAdaptive != null);
        return observedAdaptive;
    }

    static List<Integer> fixedPngOrder() {
        return java.util.Arrays.stream(PNG_ORDER).boxed().toList();
    }

    private static List<Integer> indices(List<String> original, List<String> sorted) {
        return original.stream().filter(sorted::contains).map(sorted::indexOf).toList();
    }

    private static List<String> applyOrder(List<String> sorted, List<Integer> order) {
        return applyPermutation(sorted, order.stream().mapToInt(Integer::intValue).toArray());
    }

    private static synchronized void observe(boolean stable) {
        require(observedStable == null || observedStable == stable);
        observedStable = stable;
    }

    static synchronized boolean stableOrderObserved() {
        require(observedStable != null);
        return observedStable;
    }

    static void verifyMembership(List<String> paths, int count, String expectedSha256) {
        require(paths.size() == count && new HashSet<>(paths).size() == count);
        require(paths.stream().allMatch(path -> path != null && !path.contains("\n") && !path.contains("\r")));
        String canonical = String.join("\n", paths.stream().sorted().toList()) + "\n";
        try {
            require(expectedSha256.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)))));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Pursuit resource digest unavailable", impossible);
        }
    }

    static List<String> applyPermutation(List<String> sorted, int[] indexes) {
        require(sorted.size() == indexes.length);
        var seen = new HashSet<Integer>();
        var ordered = new ArrayList<String>();
        for (int index : indexes) {
            require(index >= 0 && index < sorted.size() && seen.add(index));
            ordered.add(sorted.get(index));
        }
        return ordered;
    }

    static List<String> reorderSlots(List<String> original, List<String> png, List<String> languages, List<String> themes) {
        var pngSet = new HashSet<>(png);
        var langSet = new HashSet<>(languages);
        var themeSet = new HashSet<>(themes);
        require(pngSet.size() == png.size() && langSet.size() == languages.size() && themeSet.size() == themes.size()
                && java.util.Collections.disjoint(pngSet, langSet) && java.util.Collections.disjoint(pngSet, themeSet)
                && java.util.Collections.disjoint(langSet, themeSet));
        var result = new ArrayList<String>();
        var nextPng = png.iterator();
        var nextLang = languages.iterator();
        var nextTheme = themes.iterator();
        for (String path : original) {
            if (pngSet.contains(path)) {
                require(nextPng.hasNext());
                result.add(nextPng.next());
            } else if (langSet.contains(path)) {
                require(nextLang.hasNext());
                result.add(nextLang.next());
            } else if (themeSet.contains(path)) {
                require(nextTheme.hasNext());
                result.add(nextTheme.next());
            } else result.add(path);
        }
        require(!nextPng.hasNext() && !nextLang.hasNext() && !nextTheme.hasNext());
        return result;
    }

    /** Verify the real reviewed permutations using invented slot labels, without archive access. */
    static void testPermutations() {
        var png = java.util.stream.IntStream.range(0, 83).mapToObj(Integer::toString).toList();
        var language = List.of("0", "1", "2", "3");
        require(new HashSet<>(applyPermutation(png, PNG_ORDER)).equals(new HashSet<>(png)));
        require(new HashSet<>(applyPermutation(language, LANGUAGE_ORDER)).equals(new HashSet<>(language)));
        require(new HashSet<>(applyPermutation(language, THEME_ORDER)).equals(new HashSet<>(language)));
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalStateException("Unreviewed pursuit resource enumeration");
    }
}
