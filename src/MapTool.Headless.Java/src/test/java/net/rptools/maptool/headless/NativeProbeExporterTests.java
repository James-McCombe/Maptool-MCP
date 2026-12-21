// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;

/** Offline fixture export and preservation checks. */
public final class NativeProbeExporterTests {
    public static void main(String[] args) throws Exception {
        check(args.length == 0, "No exporter test arguments expected");
        Path root = Path.of(System.getProperty("MAPTOOL_DATADIR"));
        Path directory = Files.createTempDirectory(root, "probe-export-");
        Path path = NativeProbeExporter.export(directory);
        check(path.equals(directory.toAbsolutePath().resolve("fixture.sixb.mtlib")), "Fixed archive location");
        byte[] bytes = Files.readAllBytes(path);
        check(Arrays.equals(bytes, NativeProbeLibrary.archive()), "Exact fixed archive bytes");
        String actualMd5 = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
        check(actualMd5.equals(NativeProbeLibrary.assetKey()), "Native asset identity");
        String actualSha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(NativeProbeLibrary.archive()));
        check(actualSha256.equals(NativeProbeExporter.sha256(bytes)), "Export SHA-256 identity");
        try (var entries = Files.list(directory)) {
            check(entries.count() == 1, "Only the fixed archive was written");
        }
        rejects(() -> NativeProbeExporter.export(directory));
        check(Arrays.equals(bytes, Files.readAllBytes(path)), "Existing archive was preserved");

        Path occupied = Files.createTempDirectory(root, "probe-export-occupied-");
        Path sentinel = occupied.resolve("unrelated.txt");
        Files.writeString(sentinel, "preserve");
        NativeProbeExporter.export(occupied);
        check("preserve".equals(Files.readString(sentinel)), "Existing unrelated data was preserved");
        check(Arrays.equals(bytes, Files.readAllBytes(occupied.resolve("fixture.sixb.mtlib"))),
                "Repeated export produced exact archive bytes");
        Path cliDirectory = Files.createTempDirectory(root, "probe-export-cli-");
        var stdout = System.out;
        var output = new ByteArrayOutputStream();
        String originalDirectory = System.getProperty("MAPTOOL_DATADIR");
        try (var capture = new PrintStream(output, true, StandardCharsets.UTF_8)) {
            System.setProperty("MAPTOOL_DATADIR", cliDirectory.toString());
            System.setOut(capture);
            try {
                NativeProbeExporter.main(new String[] {"unexpected-path"});
                throw new AssertionError("Exporter unexpectedly accepted arguments");
            } catch (IllegalArgumentException expected) {
                check(!Files.exists(cliDirectory.resolve("fixture.sixb.mtlib")), "Rejected arguments caused no export");
            }
            NativeProbeExporter.main(new String[0]);
        } finally {
            System.setOut(stdout);
            System.setProperty("MAPTOOL_DATADIR", originalDirectory);
        }
        Path cliFile = cliDirectory.toAbsolutePath().resolve("fixture.sixb.mtlib");
        check(Arrays.equals(bytes, Files.readAllBytes(cliFile)), "Command line exported exact fixed bytes");
        var lines = output.toString(StandardCharsets.UTF_8).lines().toList();
        check(lines.equals(java.util.List.of("FIXTURE_PATH " + cliFile, "FIXTURE_MD5 " + actualMd5,
                        "FIXTURE_SHA256 " + actualSha256, "PASS native probe export")),
                "Export evidence markers");
        System.out.println("PASS native probe exporter tests");
    }

    private static void rejects(ThrowingAction action) throws Exception {
        try {
            action.run();
        } catch (java.nio.file.FileAlreadyExistsException expected) {
            return;
        }
        throw new AssertionError("Exporter unexpectedly replaced a file");
    }

    private interface ThrowingAction {
        void run() throws Exception;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
