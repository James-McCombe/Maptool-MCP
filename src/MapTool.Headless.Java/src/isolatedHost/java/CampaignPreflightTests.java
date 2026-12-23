// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Offline synthetic fixtures. No MapTool API or actual campaign file is accessed. */
public final class CampaignPreflightTests {
    private CampaignPreflightTests() {}

    public static void main(String[] args) throws IOException {
        IsolatedNetworkGuard.requireMode("offline");
        profiles();
        store("{\"dataStoreType\":\"default\"}", false);
        store(storeWithFlag("{\"name\":\"internal:needsInit\",\"booleanValue\":false}"), true);
        store(storeWithFlag("{\"booleanValue\":false,\"name\":\"internal:needsInit\"}"), true);
        reject(() -> store(storeWithFlag("{\"name\":\"internal:needsInit\",\"booleanValue\":true}"), true));
        reject(() -> store(storeWithFlag("{\"name\":\"internal:needsInit\",\"booleanValue\":\"false\"}"), true));
        reject(() -> store(storeWithFlag("{\"name\":\"internal:needsInit\",\"stringValue\":\"false\"}"), true));
        reject(() -> store(storeWithFlag("{\"name\":\"internal:needsInit\",\"booleanValue\":0}"), true));
        reject(() -> store(storeWithFlag("{\"name\":\"internal:needsInit\",\"booleanValue\":null}"), true));
        reject(() -> store(storeWithFlag("{\"name\":\"internal:needsInit\",\"booleanValue\":false,\"stringValue\":\"false\"}"), true));
        reject(() -> store(storeWithFlag("{\"name\":\"internal:needsInit\",\"booleanValue\":false,\"booleanValue\":false}"), true));
        reject(() -> store(storeWithFlag("{\"name\":\"internal:needsInit\",\"booleanValue\":false},{\"name\":\"internal:needsInit\",\"booleanValue\":false}"), true));
        reject(() -> store(storeWithFlag(""), true));
        reject(() -> store(storeWithFlag("{\"name\":\"other\",\"booleanValue\":false}"), true));
        reject(() -> store(storeWithFlag("{\"name\":\"internal:needsInit\",\"booleanValue\":false}").replace("ca.pz2e", "wrong"), true));
        reject(() -> store(storeWithFlag("{\"name\":\"internal:needsInit\",\"booleanValue\":false}"), false));
        reject(() -> store("{\"dataStoreType\":\"default\"}", true));
        reject(() -> store("{\"dataStoreType\":\"default\"} null", false));
        reject(() -> store("{\"dataStoreType\":\"default\",\"dataStoreType\":\"default\"}", false));

        Path fixture = Files.createTempFile("synthetic-preflight-", ".zip");
        try {
            var campaignEntries = Map.of("content.xml", "<synthetic/>", "properties.xml", "<synthetic/>",
                    "libraries/libraries.json", "{}", "data/game-data.json", "{\"dataStoreType\":\"default\"}");
            writeArchive(fixture, campaignEntries);
            CampaignPreflight.validateArchive(fixture, false);
            reject(() -> CampaignPreflight.validateArchive(fixture, true));
            reject(() -> CampaignPreflight.verify(fixture));
            writeArchive(fixture, Map.of("content.xml", "<synthetic/>"));
            reject(() -> CampaignPreflight.validateArchive(fixture, false));
            writeArchive(fixture, Map.of("content.xml", "<synthetic/>", "properties.xml", "<synthetic/>",
                    "libraries/libraries.json", "{}", "libraries/assets/synthetic", "asset",
                    "data/game-data.json", "{\"dataStoreType\":\"default\"}"));
            reject(() -> CampaignPreflight.validateArchive(fixture, false));
        } finally {
            Files.deleteIfExists(fixture);
        }
        System.out.println("CAMPAIGN_PREFLIGHT_SYNTHETIC_TESTS_OK");
    }

    private static void profiles() throws IOException {
        require(CampaignPreflight.reviewedDigest("TestCampaign.cmpgn", null)
                .equals("34c9be79b41317afe9367223905db6b2e7fce37cbef6c28dea95db27f679091d"));
        require(CampaignPreflight.reviewedDigest("pf2eTestCampaign.cmpgn", null)
                .equals("61db6aa18700cac5bdd63a7e585f1a0fd7ab862df6839f8a894902b5d135dd96"));
        require(CampaignPreflight.reviewedDigest("pf2eTestCampaign.cmpgn", "pf2e-pursuit")
                .equals("c99178c802e938eddb5a75940ef7deeda1c49c686dc35c86b9323ee0bae8ef84"));
        reject(() -> CampaignPreflight.reviewedDigest("TestCampaign.cmpgn", "pf2e-pursuit"));
        reject(() -> CampaignPreflight.reviewedDigest("other.cmpgn", "pf2e-pursuit"));
        reject(() -> CampaignPreflight.reviewedDigest("PF2ETestCampaign.cmpgn", "pf2e-pursuit"));
        reject(() -> CampaignPreflight.reviewedDigest("pf2eTestCampaign.cmpgn", ""));
        reject(() -> CampaignPreflight.reviewedDigest("pf2eTestCampaign.cmpgn", "PF2E-PURSUIT"));
        reject(() -> CampaignPreflight.reviewedDigest("pf2eTestCampaign.cmpgn", "other"));
        reject(() -> CampaignPreflight.reviewedDigest("other.cmpgn", null));
        require(!CampaignPreflight.verifiedPursuitProfile(true));
        System.setProperty("isolated.fixture.profile", "pf2e-pursuit");
        try {
            rejectUnverifiedProfile(true);
            rejectUnverifiedProfile(false);
        } finally {
            System.clearProperty("isolated.fixture.profile");
        }
    }

    private static void rejectUnverifiedProfile(boolean pf2e) {
        try {
            CampaignPreflight.verifiedPursuitProfile(pf2e);
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError("Transition profile accepted before the campaign preflight");
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError("unexpected fixture profile digest");
    }

    private static String storeWithFlag(String value) {
        return "{\"dataStoreType\":\"default\",\"data\":[{\"type\":\"addon:\",\"namespace\":\"ca.pz2e\",\"values\":["
                + value + "]}]}";
    }

    private static void store(String json, boolean pf2e) throws IOException {
        CampaignPreflight.checkStore(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), pf2e);
    }

    private static void writeArchive(Path path, Map<String, String> entries) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
    }

    private static void reject(Checked action) throws IOException {
        try {
            action.run();
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("preflight accepted an invalid synthetic case");
    }

    @FunctionalInterface private interface Checked { void run() throws IOException; }
}
