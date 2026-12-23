// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.lang.reflect.Proxy;
import java.util.Set;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.CellPoint;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.player.LocalPlayer;

/** Native model import/copy check before permitting the isolated transport to open. */
public final class VanillaRoundTripTests {
    public static void main(String[] args) {
        int exit = 1;
        try {
            if (args.length != 0 || !Boolean.getBoolean("maptool.stageOne")) {
                throw new IllegalArgumentException("Expected the isolated Stage 1 test runtime");
            }
            var client = new MapToolClient(new LocalPlayer("fixture-roundtrip", "synthetic"), connection());
            MapTool.initializeStageOne(client);
            EventQueue.invokeAndWait(() -> {
                var campaign = VanillaFixture.createCampaign();
                client.setCampaign(campaign);
                var map = campaign.getZone(new GUID(VanillaFixture.MAP_ID));
                var grid = map.getGrid();
                for (var token : map.getAllTokens()) {
                    var footprint = token.getFootprint(grid);
                    if (!"Medium".equals(footprint.getName())
                            || !footprint.getOccupiedCells(new CellPoint(0, 0)).equals(Set.of(new CellPoint(0, 0)))) {
                        throw new IllegalStateException("Unexpected native fixture footprint");
                    }
                }

                // Same stock copy used in MapTool.startServer, including any native side effects
                // on the source campaign before the new server begins accepting connections.
                var hosted = new Campaign(campaign);
                var hostedBaseline = VanillaFixture.zone(hosted);
                VanillaFixture.assertBaseline(hostedBaseline);
                VanillaFixture.assertCampaign(hosted.toDto(), hostedBaseline);

                // Both stages must remain lossless after complete campaign import on a new client.
                for (var expected : new net.rptools.maptool.server.proto.ZoneDto[] {
                        hostedBaseline, VanillaFixture.expectedNext(hostedBaseline),
                        VanillaFixture.expectedMoved(hostedBaseline)}) {
                    var rawCampaign = hosted.toDto().toBuilder().setZones(0, expected).build();
                    var imported = Campaign.fromDto(rawCampaign);
                    VanillaFixture.assertZone(expected, VanillaFixture.zone(imported));
                    VanillaFixture.assertCampaign(imported.toDto(), expected);
                }
            });
            System.out.println("PASS native vanilla fixture roundtrip");
            exit = 0;
        } catch (Throwable failure) {
            var cause = failure.getCause() == null ? failure : failure.getCause();
            String message = cause.getMessage();
            // Only our own assertion messages provide field paths. Other errors are redacted.
            if (cause instanceof IllegalStateException && message != null
                    && (message.startsWith("Fixture map, initiative, tokens")
                    || message.startsWith("Unrelated campaign state or policy")
                    || message.equals("Unexpected native fixture footprint"))) {
                System.err.println(message);
            } else {
                System.err.println("Native fixture roundtrip failed: " + cause.getClass().getSimpleName());
                for (var frame : cause.getStackTrace()) {
                    if (frame.getClassName().startsWith("net.rptools.maptool.")) {
                        System.err.println(frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber());
                        break;
                    }
                }
            }
        } finally {
            System.exit(exit);
        }
    }

    // A native connection wrapper may register listeners, but any attempted transport action
    // fails. No real network connection or endpoint exists in this process.
    private static Connection connection() {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> "fixture-roundtrip";
                    case "isAlive" -> false;
                    case "getError", "addMessageHandler", "removeMessageHandler", "addDisconnectHandler",
                            "removeDisconnectHandler", "addActivityListener", "removeActivityListener" -> null;
                    default -> throw new AssertionError("Unexpected transport action");
                });
    }
}
