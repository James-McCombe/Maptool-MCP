// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.*;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.server.proto.TransferableAddOnLibraryDto;

/** Server-advertised add-on identities. Registration can execute scripts and is deferred. */
public final class NativeAddOns {
    private static final Map<String, Reference> references = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    record Reference(String namespace, String version, String assetKey) {}

    static Reference resolve(String namespace, String assetKey) {
        var reference = references.get(namespace);
        if (reference == null || !reference.assetKey().equalsIgnoreCase(assetKey))
            throw new IllegalArgumentException("Unknown or changed add-on identity");
        return reference;
    }

    public static void receiveHandshake(AddOnLibraryListDto libraries) {
        EventQueue.invokeLater(() -> {
            references.clear();
            for (var entry : libraries.getLibrariesList()) {
                var details = entry.getDetails();
                put(details.getNamespace(), details.getVersion(), entry.getMd5Hash());
            }
            NativeLibraryAssets.referencesChanged();
        });
    }

    private static void put(String namespace, String version, String assetKey) {
        references.put(namespace, new Reference(namespace, version, assetKey));
    }

    static void add(List<TransferableAddOnLibraryDto> libraries) {
        for (var entry : libraries) put(entry.getNamespace(), entry.getVersion(), entry.getAssetKey());
        changed();
    }

    static void remove(List<String> namespaces) {
        namespaces.forEach(references::remove);
        changed();
    }

    static void clear() {
        references.clear();
        changed();
    }

    static Object list() {
        return Map.of("libraries", List.copyOf(references.values()),
                "registration", "not initialized", "scriptAvailability", "asset retrieval required");
    }

    private static void changed() {
        NativeLibraryAssets.referencesChanged();
        NativeAdapter.event("add_on_libraries_changed", list());
    }
}
