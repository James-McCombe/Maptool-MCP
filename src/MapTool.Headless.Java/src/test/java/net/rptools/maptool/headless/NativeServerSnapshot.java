// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.CodedOutputStream;
import com.google.protobuf.MessageLite;
import java.awt.EventQueue;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.TokenDto;

/** Independent, read-only comparison of synchronized native model data in a test client. */
final class NativeServerSnapshot {
    private static final long WAIT_SECONDS = 5;
    private static final String TYPE = "addon:";
    private static final String NAMESPACE = "fixture.sixb";
    private static final String FLAG = "internal:needsInit";

    private final CampaignDto campaign;
    private final DataStoreDto data;
    private final String fingerprint;

    private NativeServerSnapshot(CampaignDto campaign, DataStoreDto data) throws Exception {
        this.campaign = normalizeCampaign(campaign);
        this.data = normalizeData(data);
        var digest = MessageDigest.getInstance("SHA-256");
        hash(digest, this.campaign);
        hash(digest, this.data);
        fingerprint = HexFormat.of().formatHex(digest.digest());
    }

    static NativeServerSnapshot fromDtos(CampaignDto campaign, DataStoreDto data) throws Exception {
        return new NativeServerSnapshot(campaign, data);
    }

    /**
     * Capture after the observer's actual server handshake and initial campaign receipt.
     * Sample twice around EDT barriers to detect observable concurrent change. The native
     * server protocol has no atomic cross-model read or way to establish global quiescence.
     * The caller independently verifies the native GM session and owns the process deadline.
     */
    static NativeServerSnapshot capture(MapToolClient client) throws Exception {
        require(!EventQueue.isDispatchThread(), "Snapshot must run off the EDT");
        var before = campaignBoundary(client);
        // The manager exports the actual store shared with getDefaultDataStoreForRemoteUpdate().
        // Await off the EDT so remote updates and the native datastore executor can make progress.
        var firstData = normalizeData(new DataStoreManager().toDto().get(WAIT_SECONDS, TimeUnit.SECONDS));
        var middle = campaignBoundary(client);
        var secondData = normalizeData(new DataStoreManager().toDto().get(WAIT_SECONDS, TimeUnit.SECONDS));
        var after = campaignBoundary(client);
        require(before.equals(middle) && middle.equals(after) && firstData.equals(secondData),
                "Synchronized native snapshot changed during observation");
        return fromDtos(after.campaign(), secondData);
    }

    private record Boundary(long generation, CampaignDto campaign) {}

    private static Boundary campaignBoundary(MapToolClient client) throws Exception {
        var result = new CompletableFuture<Boundary>();
        EventQueue.invokeLater(() -> {
            if (result.isCancelled()) return;
            try {
                require(StageOne.campaignReady.getCount() == 0 && StageOne.campaignGeneration() > 0
                                && StageOne.failure.get() == null && StageOne.stopping.getCount() != 0
                                && !NativeEvents.synchronizing() && NativeGameData.status().equals("ready"),
                        "Native campaign and datastore observation is not ready");
                result.complete(new Boundary(StageOne.campaignGeneration(),
                        normalizeCampaign(client.getCampaign().toDto())));
            } catch (RuntimeException | LinkageError error) {
                result.completeExceptionally(error);
            }
        });
        try {
            return result.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            result.cancel(false);
        }
    }

    String campaignId() {
        return campaign.getId();
    }

    String fingerprint() {
        return fingerprint;
    }

    void requireBaseline(String campaignId, String fingerprint) {
        require(!campaignId.isBlank() && campaignId().equals(campaignId), "Native campaign identity mismatch");
        require(fingerprint().equals(fingerprint), "Native campaign or datastore fingerprint mismatch");
    }

    void requireOrdinaryData() {
        var value = data.getDataList().stream()
                .filter(namespace -> namespace.getType().equals(TYPE) && namespace.getNamespace().equals(NAMESPACE))
                .flatMap(namespace -> namespace.getValuesList().stream())
                .filter(property -> property.getName().equals(FLAG)).findFirst();
        require(value.isPresent() && value.get().getValueCase() == GameDataValueDto.ValueCase.BOOLEAN_VALUE
                        && !value.get().getBooleanValue(),
                "Synthetic ordinary initialization requires a native Boolean false flag");
    }

    private static CampaignDto normalizeCampaign(CampaignDto campaign) {
        require(!campaign.getId().isBlank(), "Native campaign identity unavailable");
        var normalized = campaign.toBuilder().clearZones();
        for (var zone : campaign.getZonesList()) {
            // Native Zone.tokenMap is a HashMap. Token order in its DTO is not authoritative.
            // Campaign zones and both macro button lists retain their native ordering.
            normalized.addZones(zone.toBuilder().clearTokens().addAllTokens(zone.getTokensList().stream()
                    .sorted(Comparator.comparing(TokenDto::getId)).toList()));
        }
        return normalized.build();
    }

    private record NamespaceKey(String type, String namespace) {}

    private static DataStoreDto normalizeData(DataStoreDto data) {
        require(data.getDataStoreType().equals("default"), "Unexpected native datastore type");
        Set<NamespaceKey> namespaces = new HashSet<>();
        var normalized = data.toBuilder().clearData();
        var ordered = data.getDataList().stream().sorted(Comparator.comparing(GameDataDto::getType)
                .thenComparing(GameDataDto::getNamespace)).toList();
        for (var namespace : ordered) {
            require(namespaces.add(new NamespaceKey(namespace.getType(), namespace.getNamespace())),
                    "Duplicate native datastore namespace");
            Set<String> names = new HashSet<>();
            var properties = namespace.getValuesList().stream()
                    .sorted(Comparator.comparing(GameDataValueDto::getName)).toList();
            for (var value : properties) {
                require(names.add(value.getName()), "Duplicate native datastore property");
            }
            normalized.addData(namespace.toBuilder().clearValues().addAllValues(properties));
        }
        return normalized.build();
    }

    private static void hash(MessageDigest digest, MessageLite message) throws IOException {
        // Protobuf map iteration order can differ across JVMs. Preserve field presence,
        // oneofs, repeated-list order and all native fields in a deterministic encoding.
        var bytes = new byte[message.getSerializedSize()];
        var output = CodedOutputStream.newInstance(bytes);
        output.useDeterministicSerialization();
        message.writeTo(output);
        output.checkNoSpaceLeft();
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
