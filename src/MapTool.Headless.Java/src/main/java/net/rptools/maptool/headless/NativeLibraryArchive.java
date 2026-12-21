// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import java.util.zip.CRC32;
import net.rptools.lib.MD5Key;

/** Static view of a verified MTLib asset. No importer, extracted files or runtime registration. */
final class NativeLibraryArchive {
    static final long MAX_EXPANDED_BYTES = 64L * 1024 * 1024;
    private static final int MAX_ENTRIES = 10_000;
    private static final int MAX_TEXT_BYTES = 1_048_576;
    private static final int MAX_TOTAL_TEXT_BYTES = 16 * MAX_TEXT_BYTES;
    private static final Set<String> METADATA = Set.of("library.json", "events.json", "mts_properties.json",
            "slash_commands.json", "stat_sheets.json");
    private static final Pattern JS_REGISTRATION = Pattern.compile("MTScript\\.registerMacro\\s*\\(\\s*(['\"])([\\w.-]+)\\1\\s*,");
    private static final Pattern MTS_REGISTRATION = Pattern.compile("(?i)\\bdefineFunction\\s*\\(\\s*(['\"])([\\w.-]+)\\1\\s*,");

    private record Script(String path, String language, String visibility, long bytes, String source,
                          String qualifiedMacroName, List<String> literalRegistrationCandidates) {
        Map<String, Object> summary() {
            return Map.of("path", path, "language", language, "visibility", visibility, "bytes", bytes,
                    "qualifiedMacroName", qualifiedMacroName, "literalRegistrationCandidates", literalRegistrationCandidates);
        }
    }
    private final Map<String, Script> scripts = new TreeMap<>();
    private final Map<String, JsonElement> metadata = new TreeMap<>();

    static NativeLibraryArchive read(Path file, NativeAddOns.Reference reference) throws IOException {
        try (var input = Files.newInputStream(file)) {
            if (!new MD5Key(input).toString().equalsIgnoreCase(reference.assetKey()))
                throw new IOException("Asset digest mismatch");
        }
        var archive = new NativeLibraryArchive();
        var names = new HashSet<String>();
        int total = 0;
        long expanded = 0;
        try (var zip = new ZipFile(file.toFile())) {
            if (zip.size() > MAX_ENTRIES) throw new IOException("Too many archive entries");
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String path = entry.getName();
                if (!names.add(path)) throw new IOException("Duplicate archive entry");
                if (entry.isDirectory()) {
                    if (entry.getSize() != 0) throw new IOException("Invalid archive directory entry");
                    continue;
                }
                if (entry.getSize() < 0 || entry.getSize() > MAX_EXPANDED_BYTES - expanded)
                    throw new IOException("Archive expanded size exceeds limit");
                expanded += entry.getSize();
                // Validate every entry, including binary resources, before native import.
                try (var input = zip.getInputStream(entry)) {
                    var crc = new CRC32();
                    byte[] buffer = new byte[8192];
                    long count = 0;
                    for (int length; (length = input.read(buffer)) != -1;) {
                        count += length;
                        if (count > entry.getSize()) throw new IOException("Archive entry size mismatch");
                        crc.update(buffer, 0, length);
                    }
                    if (count != entry.getSize() || crc.getValue() != entry.getCrc())
                        throw new IOException("Archive entry integrity mismatch");
                }
                boolean mts = path.startsWith("library/mtscript/") && path.toLowerCase(Locale.ROOT).endsWith(".mts");
                boolean js = path.startsWith("library/") && path.toLowerCase(Locale.ROOT).endsWith(".js");
                if (!mts && !js && !METADATA.contains(path)) continue;
                if (entry.getSize() < 0 || entry.getSize() > MAX_TEXT_BYTES)
                    throw new IOException("Archive text entry exceeds limit");
                byte[] bytes;
                try (var input = zip.getInputStream(entry)) {
                    bytes = input.readNBytes(MAX_TEXT_BYTES + 1);
                }
                total += bytes.length;
                if (bytes.length != entry.getSize() || total > MAX_TOTAL_TEXT_BYTES)
                    throw new IOException("Archive text exceeds limit");
                String source = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                if (source.startsWith("\ufeff")) source = source.substring(1);
                if (METADATA.contains(path)) {
                    archive.metadata.put(path, JsonParser.parseString(source));
                } else {
                    String visibility = path.startsWith("library/mtscript/public/") || path.startsWith("library/public/")
                            ? "public" : "private";
                    String qualifiedName = mts && visibility.equals("public")
                            ? path.substring("library/mtscript/public/".length(), path.length() - 4)
                                + "@lib:" + reference.namespace() : "";
                    var registrations = (mts ? MTS_REGISTRATION : JS_REGISTRATION).matcher(source).results()
                            .map(match -> (mts ? "" : "js.") + match.group(2)).distinct().sorted().toList();
                    archive.scripts.put(path, new Script(path, mts ? "mtscript" : "javascript", visibility,
                            bytes.length, source, qualifiedName, registrations));
                }
            }
        }
        var info = archive.metadata.get("library.json");
        if (info == null || !info.isJsonObject()
                || !reference.namespace().equals(metadataString(info.getAsJsonObject(), "namespace"))
                || !reference.version().equals(metadataString(info.getAsJsonObject(), "version")))
            throw new IOException("Archive identity mismatch");
        return archive;
    }

    private static String metadataString(JsonObject metadata, String name) throws IOException {
        var value = metadata.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new IOException("Invalid library metadata");
        return value.getAsString();
    }

    Object manifest() {
        return Map.of("metadata", metadata, "scripts", scripts.values().stream().map(Script::summary).toList(),
                "registrationAnalysis", "lexical candidates");
    }

    Object inspect(String path) {
        var script = scripts.get(path);
        if (script == null) throw new IllegalArgumentException("Unknown script path");
        var result = new LinkedHashMap<>(script.summary());
        result.put("source", script.source());
        result.put("sourceHints", NativeMacros.sourceHints(script.source()));
        return result;
    }
}
