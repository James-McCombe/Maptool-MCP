// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.rptools.lib.MD5Key;

/** The sole archive eligible for the connected synthetic registration probe. */
final class NativeProbeLibrary {
    static final String NAMESPACE = "fixture.sixb";
    static final String VERSION = "1";
    private static final byte[] ARCHIVE = createArchive();
    private static final String ASSET_KEY = new MD5Key(ARCHIVE).toString();

    private NativeProbeLibrary() {}

    static byte[] archive() { return ARCHIVE.clone(); }

    static String assetKey() { return ASSET_KEY; }

    static NativeAddOns.Reference reference() {
        return new NativeAddOns.Reference(NAMESPACE, VERSION, ASSET_KEY);
    }

    static JsonObject parameters() {
        var parameters = new JsonObject();
        parameters.addProperty("namespace", NAMESPACE);
        parameters.addProperty("assetKey", ASSET_KEY);
        return parameters;
    }

    private static byte[] createArchive() {
        var entries = new TreeMap<>(Map.of(
                "library.json", "{\"namespace\":\"" + NAMESPACE + "\",\"version\":\"" + VERSION + "\",\"allowsUriAccess\":true}",
                "events.json", "{\"events\":[{\"name\":\"onInit\",\"js\":\"public/init.js\",\"mts\":\"init\"}]}",
                "library/public/init.js", "MTScript.registerMacro('fixture.sixbprobe', () => 42);",
                "library/mtscript/public/init.mts", "[h:assert(js.fixture.sixbprobe() == 42, 'callback order', 0)]"
                        + "[h:defineFunction('fixture.sixbalias','target@lib:" + NAMESPACE + "')]",
                "library/mtscript/public/target.mts", "[h:assert(0, 'unexpected target invocation', 0)]"));
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            for (var entry : entries.entrySet()) {
                byte[] content = entry.getValue().getBytes(StandardCharsets.UTF_8);
                var crc = new CRC32();
                crc.update(content);
                var resource = new ZipEntry(entry.getKey());
                resource.setMethod(ZipEntry.STORED);
                resource.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
                resource.setSize(content.length);
                resource.setCompressedSize(content.length);
                resource.setCrc(crc.getValue());
                zip.putNextEntry(resource);
                zip.write(content);
                zip.closeEntry();
            }
        } catch (IOException error) {
            throw new IllegalStateException("Fixed probe archive unavailable", error);
        }
        return bytes.toByteArray();
    }
}
