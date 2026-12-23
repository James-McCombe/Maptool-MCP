// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import net.rptools.lib.MD5Key;
import net.rptools.maptool.model.AssetManager;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.GameDataImporter;
import net.rptools.maptool.model.gamedata.proto.*;
import net.rptools.maptool.server.proto.ConnectionSuccessfulMsg;
import net.rptools.maptool.server.proto.Message;

/** Passive synchronization of the native remote-update datastore, ordered on the EDT. */
public final class NativeGameData {
    private static String status = "pending";
    private NativeGameData() {}

    static String status() {
        return status;
    }

    private static void report(String next) {
        status = next;
        NativeExecution.invalidateStale();
        NativeAdapter.event("game_data_status", Map.of("state", status));
    }

    public static void receiveHandshake(ConnectionSuccessfulMsg message) {
        EventQueue.invokeLater(() -> {
            if (StageOne.stopping.getCount() == 0 || StageOne.failure.get() != null) return;
            NativeEvents.recordMutationHandshakePolicy(message.hasServerPolicyDto());
            NativeAddOns.recordHandshakeAdvertisement(message.hasAddOnLibraryListDto());
            clear();
            if (!message.hasGameDataDto()) {
                report("missing");
                return;
            }
            try {
                var data = message.getGameDataDto();
                validate(data);
                importer().importData(data);
                report("ready");
            } catch (IllegalArgumentException | com.google.gson.JsonParseException error) {
                clear();
                report("malformed");
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                clear();
                report("failed");
            } catch (ExecutionException | RuntimeException error) {
                clear();
                report("failed");
            }
        });
    }

    private static GameDataImporter importer() {
        return new GameDataImporter(new DataStoreManager().getDefaultDataStoreForRemoteUpdate());
    }

    private static void validate(DataStoreDto dto) {
        if (!dto.getDataStoreType().equals("default"))
            throw new IllegalArgumentException("Unknown datastore type");
        for (var data : dto.getDataList()) validate(data);
    }

    private static void validate(GameDataDto dto) {
        for (var value : dto.getValuesList()) validate(value);
    }

    private static void validate(GameDataValueDto value) {
        if (value.getValueCase() == GameDataValueDto.ValueCase.JSON_VALUE) {
            var json = com.google.gson.JsonParser.parseString(value.getJsonValue());
            if (!json.isJsonArray() && !json.isJsonObject())
                throw new IllegalArgumentException("Invalid game data JSON");
        }
        // Native import waits indefinitely for an asset. Remote asset delivery cannot
        // complete while this EDT dispatch is waiting, so require a cached asset.
        if (value.getValueCase() == GameDataValueDto.ValueCase.ASSET_VALUE) {
            var asset = AssetManager.getAsset(new MD5Key(value.getAssetValue()));
            if (asset == null || asset.getData() == null || asset.getData().length == 0)
                throw new IllegalStateException("Game data asset unavailable");
        }
    }

    static void apply(Message message) {
        var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        try {
            switch (message.getMessageTypeCase()) {
                case UPDATE_DATA_STORE_MSG -> {
                    var msg = message.getUpdateDataStoreMsg();
                    if (!msg.hasStore()) throw new IllegalArgumentException("Missing datastore");
                    validate(msg.getStore());
                    importer().importData(msg.getStore());
                }
                case UPDATE_DATA_NAMESPACE_MSG -> {
                    var msg = message.getUpdateDataNamespaceMsg();
                    if (!msg.hasData()) throw new IllegalArgumentException("Missing namespace");
                    validate(msg.getData());
                    importer().importData(msg.getData());
                }
                case UPDATE_DATA_MSG -> {
                    var msg = message.getUpdateDataMsg();
                    if (!msg.hasValue()) throw new IllegalArgumentException("Missing value");
                    validate(msg.getValue());
                    importer().importData(msg.getType(), msg.getNamespace(), msg.getValue());
                }
                case REMOVE_DATA_MSG -> {
                    var msg = message.getRemoveDataMsg();
                    store.removeProperty(msg.getType(), msg.getNamespace(), msg.getName()).get();
                }
                case REMOVE_DATA_NAMESPACE_MSG -> {
                    var msg = message.getRemoveDataNamespaceMsg();
                    store.clearNamespace(msg.getType(), msg.getNamespace()).get();
                }
                case REMOVE_DATA_STORE_MSG -> store.clear();
                default -> throw new IllegalArgumentException("Unexpected datastore message");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            report("failed");
            throw new IllegalStateException("Game data synchronization interrupted", error);
        } catch (ExecutionException | RuntimeException error) {
            report("failed");
            throw new IllegalStateException("Game data synchronization failed", error);
        }
    }

    static void clear() {
        new DataStoreManager().getDefaultDataStoreForRemoteUpdate().clear();
        status = "pending";
        NativeExecution.invalidateStale();
    }
}
