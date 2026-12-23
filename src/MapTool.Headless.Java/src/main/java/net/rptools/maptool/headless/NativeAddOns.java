// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.*;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.server.proto.TransferableAddOnLibraryDto;

/** Server-advertised add-on identities. Registration can execute scripts and is deferred. */
public final class NativeAddOns {
    private static final Map<String, Reference> references = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private static boolean handshakeReceived;
    private static boolean unchangedEmptyHandshake;
    private static boolean recordedAdvertisement;
    private static boolean explicitAdvertisement;
    private static Reference originalOnlyReference;
    record Reference(String namespace, String version, String assetKey) {}

    static Reference resolve(String namespace, String assetKey) {
        var reference = references.get(namespace);
        if (reference == null || !reference.assetKey().equalsIgnoreCase(assetKey))
            throw new IllegalArgumentException("Unknown or changed add-on identity");
        return reference;
    }

    static boolean isOnlyReference(Reference expected) {
        return expected.equals(originalOnlyReference)
                && references.size() == 1 && expected.equals(references.get(expected.namespace()));
    }

    static boolean isUnchangedEmptyHandshake() {
        return explicitAdvertisement && unchangedEmptyHandshake && references.isEmpty();
    }

    // The native add-on callback receives a protobuf default instance when the field
    // is absent. Record presence from the complete handshake before using that list.
    static void recordHandshakeAdvertisement(boolean present) {
        explicitAdvertisement = !recordedAdvertisement && present;
        recordedAdvertisement = true;
    }

    public static void receiveHandshake(AddOnLibraryListDto libraries) {
        EventQueue.invokeLater(() -> {
            unchangedEmptyHandshake = !handshakeReceived && libraries.getLibrariesCount() == 0;
            // The connected fixture requires one exact entry in the original wire list.
            // Its eligibility must not be recovered by collapsed duplicates, a later
            // handshake, or any subsequent add/remove notification.
            if (!handshakeReceived && libraries.getLibrariesCount() == 1) {
                var entry = libraries.getLibraries(0);
                originalOnlyReference = new Reference(entry.getDetails().getNamespace(),
                        entry.getDetails().getVersion(), entry.getMd5Hash());
            } else originalOnlyReference = null;
            handshakeReceived = true;
            references.clear();
            for (var entry : libraries.getLibrariesList()) {
                var details = entry.getDetails();
                put(details.getNamespace(), details.getVersion(), entry.getMd5Hash());
            }
            if (MapTool.getClient() instanceof NativeConnectedFixtureClient fixture
                    && !isOnlyReference(fixture.expectedReference()))
                StageOne.fail("Connected fixture requires the exact original add-on advertisement");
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

    static List<Map<String, String>> advertisedIdentities() {
        return references.values().stream()
                .map(reference -> Map.of("namespace", reference.namespace(), "version", reference.version()))
                .toList();
    }

    private static void changed() {
        unchangedEmptyHandshake = false;
        originalOnlyReference = null;
        if (MapTool.getClient() instanceof NativeConnectedFixtureClient)
            StageOne.fail("Connected fixture add-on advertisement changed");
        NativeLibraryAssets.referencesChanged();
        NativeAdapter.event("add_on_libraries_changed", list());
    }
}
