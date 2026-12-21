// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Exports only the fixed synthetic probe for manual import into a disposable campaign. */
public final class NativeProbeExporter {
    private NativeProbeExporter() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 0) throw new IllegalArgumentException("No exporter arguments expected");
        String directory = System.getProperty("MAPTOOL_DATADIR");
        if (directory == null || directory.isBlank())
            throw new IllegalArgumentException("Fresh isolated MAPTOOL_DATADIR required");
        Path path = export(Path.of(directory));
        System.out.println("FIXTURE_PATH " + path);
        System.out.println("FIXTURE_MD5 " + NativeProbeLibrary.assetKey());
        System.out.println("FIXTURE_SHA256 " + sha256(Files.readAllBytes(path)));
        System.out.println("PASS native probe export");
    }

    static Path export(Path directory) throws Exception {
        directory = directory.toAbsolutePath().normalize();
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalArgumentException("Precreated isolated exporter directory required");
        Path path = directory.resolve("fixture.sixb.mtlib");
        Files.write(path, NativeProbeLibrary.archive(), StandardOpenOption.CREATE_NEW);
        return path;
    }

    static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
