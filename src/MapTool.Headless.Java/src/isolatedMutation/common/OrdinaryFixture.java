// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.model.library.proto.AddOnLibraryDto;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;

/** One in-memory test archive, advertised on the original synthetic handshake only. */
public final class OrdinaryFixture {
    public static final String NAMESPACE = DatastoreFixture.NAMESPACE;
    public static final String VERSION = "1";
    static final String WRITE = "[h:setLibProperty('" + DatastoreFixture.PROPERTY + "','" + DatastoreFixture.AFTER_JSON
            + "','" + NAMESPACE + "')]";
    private static final byte[] ARCHIVE = createArchive(
            "{\"events\":[{\"name\":\"onInit\",\"js\":\"public/init.js\",\"mts\":\"init\"}]}",
            "MTScript.registerMacro('fixture.ordinarycheck', () => 42);",
            "[h:assert(js.fixture.ordinarycheck() == 42, 'callback order', 0)]" + WRITE, Map.of());
    private static final String KEY = new MD5Key(ARCHIVE).toString();

    private OrdinaryFixture() {}

    public static String assetKey() { return KEY; }
    public static byte[] archive() { return ARCHIVE.clone(); }

    public static AddOnLibraryListDto advertisement() {
        return advertisement(KEY);
    }

    static AddOnLibraryListDto advertisement(String key) {
        return AddOnLibraryListDto.newBuilder()
                .addLibraries(AddOnLibraryListDto.AddOnLibraryEntryDto.newBuilder().setMd5Hash(key)
                        .setDetails(AddOnLibraryDto.newBuilder().setNamespace(NAMESPACE).setVersion(VERSION)))
                .build();
    }

    static byte[] createArchive(String events, String js, String mts, Map<String, String> handlers) {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            entry(zip, "library.json", "{\"namespace\":\"" + NAMESPACE + "\",\"version\":\"" + VERSION
                    + "\",\"allowsUriAccess\":true}");
            entry(zip, "events.json", events);
            entry(zip, "library/public/init.js", js);
            entry(zip, "library/mtscript/public/init.mts", mts);
            for (var handler : new TreeMap<>(handlers).entrySet()) {
                entry(zip, "library/mtscript/public/" + handler.getKey() + ".mts", handler.getValue());
            }
        } catch (IOException error) {
            throw new IllegalStateException("Fixed synthetic library unavailable", error);
        }
        return bytes.toByteArray();
    }

    private static void entry(ZipOutputStream zip, String name, String text) throws IOException {
        var resource = new ZipEntry(name);
        resource.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
        zip.putNextEntry(resource);
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
