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
