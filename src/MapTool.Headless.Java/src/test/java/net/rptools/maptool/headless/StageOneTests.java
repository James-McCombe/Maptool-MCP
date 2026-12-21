// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.util.Map;
import net.rptools.clientserver.ConnectionFactory;
import net.rptools.maptool.client.ClientMessageHandler;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.RemoteServerConfig;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.SetCampaignMsg;

public final class StageOneTests {
    public static void main(String[] args) throws Exception {
        var env = Map.of("MAPTOOL_HOST", "localhost", "MAPTOOL_PORT", "12345",
                "MAPTOOL_USERNAME", "test", "MAPTOOL_GM_PASSWORD", "fixture");
        var config = Configuration.load(new String[] {"--observe", "1"}, env);
        check(config.port() == 12345 && config.observationSeconds() == 1, "configuration");
        rejects(() -> Configuration.load(new String[] {"--port", "65536"}, env));
        rejects(() -> Configuration.load(new String[] {"--password", "fixture"}, env));
        rejects(() -> Configuration.load(new String[0], Map.of()));
        check(GraphicsEnvironment.isHeadless(), "headless mode");
        var player = new LocalPlayer("synthetic-test", "fixture");
        var connection = ConnectionFactory.getInstance().createConnection(
                player.getName(), new RemoteServerConfig.Socket("127.0.0.1", 1));
        var client = new MapToolClient(player, connection);
        MapTool.initializeStageOne(client);
        check(MapTool.getParser() != null && MapTool.getFrame() == null, "native initialization");
        try {
            Campaign campaign = new Campaign();
            campaign.setName("Synthetic stage one");
            var message = Message.newBuilder().setSetCampaignMsg(
                    SetCampaignMsg.newBuilder().setCampaign(campaign.toDto())).build();
            new ClientMessageHandler(client).handleMessage("fixture", message.toByteArray());
            EventQueue.invokeAndWait(() -> {});
            check(client.getCampaign().getId().equals(campaign.getId()), "native campaign ID");
            check(client.getCampaign().getName().equals(campaign.getName()), "native campaign name");
            var parameters = new com.google.gson.JsonObject();
            check(NativeAdapter.campaign(client).get("id").equals(campaign.getId().toString()), "IPC campaign ID");
            check(NativeAdapter.execute(client, "list_maps", parameters) instanceof java.util.List, "IPC maps");
            check(NativeAdapter.status(client).get("connected").equals(false), "IPC disconnected status");
            rejects(() -> NativeAdapter.execute(client, "unknown", parameters));
            check(Window.getWindows().length == 0, "no windows");
        } finally {
            client.close();
        }
        check(client.getState() == MapToolClient.State.Closed, "closed state");
        check(!client.getConnection().isAlive(), "closed transport");
        System.out.println("PASS configuration, native initialization, campaign dispatch, no windows, shutdown");
    }

    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }

    private static void rejects(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected configuration rejection");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }
}
