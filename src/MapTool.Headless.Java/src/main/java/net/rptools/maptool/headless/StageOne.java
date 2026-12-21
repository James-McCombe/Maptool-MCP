// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.clientserver.ActivityListener;
import net.rptools.clientserver.ConnectionFactory;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.client.RemoteServerConfig;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.player.LocalPlayer;

/** Bounded, read-only native client startup experiment. */
public final class StageOne {
    static final CountDownLatch campaignReady = new CountDownLatch(1);
    static final CountDownLatch stopping = new CountDownLatch(1);
    static final AtomicReference<String> failure = new AtomicReference<>();
    private static volatile boolean ready;
    private static volatile boolean passiveRuntimeReady;
    private static long campaignGeneration;

    public static void passiveRuntimeInitialized() {
        passiveRuntimeReady = true;
    }

    static boolean passiveRuntimeReady() {
        return passiveRuntimeReady;
    }

    public static void campaignReceived() {
        campaignGeneration++;
        NativeExecution.invalidateStale();
        campaignReady.countDown();
    }

    static long campaignGeneration() {
        return campaignGeneration;
    }

    public static void recordFailure(String reason) {
        failure.compareAndSet(null, reason);
    }

    public static void fail(String reason) {
        recordFailure(reason);
        stopping.countDown();
        campaignReady.countDown();
    }

    public static void heartbeat() {
        NativeAdapter.heartbeat();
        System.out.println("HEARTBEAT queued");
    }

    public static void main(String[] args) {
        int exitCode;
        try {
            exitCode = run(Configuration.load(args, System.getenv()));
        } catch (IllegalArgumentException error) {
            System.err.println("FAILED " + error.getMessage());
            exitCode = 2;
        } catch (Exception | LinkageError error) {
            System.err.println("FAILED " + error.getClass().getSimpleName());
            exitCode = 1;
        }
        // MapTool dependencies may own global executors. This is a one-session process.
        System.exit(exitCode);
    }

    static int run(Configuration configuration) throws Exception {
        if (!GraphicsEnvironment.isHeadless()
                || !Boolean.getBoolean("maptool.stageOne")
                || System.getProperty("MAPTOOL_DATADIR") == null) {
            throw new IllegalArgumentException("Use the isolated headless launcher");
        }
        var player = new LocalPlayer(configuration.username(), System.getenv("MAPTOOL_GM_PASSWORD"));
        var connection = ConnectionFactory.getInstance().createConnection(
                player.getName(), new RemoteServerConfig.Socket(configuration.host(), configuration.port()));
        connection.addActivityListener((direction, state, total, current) -> {
            if (ready && direction == ActivityListener.Direction.Outbound
                    && state == ActivityListener.State.Complete) {
                // The only post-handshake outgoing message in Stage 1 is a native heartbeat.
                System.out.println("SESSION outbound frame completed");
            }
        });
        var client = new MapToolClient(player, connection);
        MapTool.initializeStageOne(client);
        Thread shutdown = new Thread(() -> {
            stopping.countDown();
            client.close();
        }, "native-client-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdown);
        Thread input = new Thread(StageOne::readControl, "stage-one-control");
        input.setDaemon(true);
        input.start();
        try {
            System.out.println("INITIALIZED native MapTool " + MapTool.getVersion());
            client.start();
            if (!campaignReady.await(configuration.timeoutSeconds(), TimeUnit.SECONDS)) {
                fail("Timed out waiting for initial campaign");
            }
            if (failure.get() == null && !stopping.await(0, TimeUnit.SECONDS)) {
                EventQueue.invokeAndWait(() -> reportCampaign(client));
                stopping.await(configuration.observationSeconds(), TimeUnit.SECONDS);
                if (!client.getConnection().isAlive()) {
                    fail("Connection closed during observation");
                }
            }
            if (failure.get() != null) {
                System.err.println("FAILED " + failure.get());
                return 1;
            }
            if (stopping.getCount() == 0) {
                System.out.println("CANCELLED");
            }
            return 0;
        } finally {
            ready = false;
            stopping.countDown();
            EventQueue.invokeAndWait(() -> {
                NativeLibraryAssets.close();
                NativeGameData.clear();
            });
            try {
                NativeLibraryAssets.awaitVerificationCleanup();
            } finally {
                client.close();
            }
            Runtime.getRuntime().removeShutdownHook(shutdown);
            System.out.println("DISCONNECTED state=" + client.getState()
                    + " transportAlive=" + client.getConnection().isAlive());
        }
    }

    private static void reportCampaign(MapToolClient client) {
        if (!client.getPlayer().isGM() || client.getState() != MapToolClient.State.Connected
                || !client.getConnection().isAlive() || Window.getWindows().length != 0) {
            fail("Native GM session or headless verification failed");
            return;
        }
        boolean rosterGm = client.getPlayerList().stream().anyMatch(
                player -> player.getName().equals(client.getPlayer().getName()) && player.isGM());
        if (!rosterGm) {
            fail("Server roster did not confirm GM identity");
            return;
        }
        Campaign campaign = client.getCampaign();
        Zone landing = campaign.getLandingMapId() == null ? null
                : campaign.getZone(campaign.getLandingMapId());
        if (landing == null && !campaign.getZones().isEmpty()) {
            landing = campaign.getZones().getFirst();
        }
        ready = true;
        System.out.printf("READY role=GM rosterGM=true campaignId=%s maps=%d windows=%d%n",
                campaign.getId(), campaign.getZones().size(), Window.getWindows().length);
        System.out.println("GAME_DATA state=" + NativeGameData.status());
        System.out.println("CAMPAIGN name=" + campaign.getName());
        System.out.println("LANDING_MAP id=" + (landing == null ? "none" : landing.getId()));
        for (Zone zone : campaign.getZones()) {
            System.out.printf("MAP id=%s tokens=%d name=%s%n", zone.getId(),
                    zone.getAllTokens().size(), zone.getName());
            for (var token : zone.getAllTokens()) {
                System.out.printf("TOKEN map=%s id=%s%n", zone.getId(), token.getId());
            }
        }
    }

    private static void readControl() {
        try {
            var reader = new BufferedReader(new InputStreamReader(System.in));
            for (String line; (line = reader.readLine()) != null;) {
                if (line.equals("STOP")) {
                    stopping.countDown();
                    campaignReady.countDown();
                    return;
                }
            }
        } catch (java.io.IOException ignored) {
            // The observation deadline also bounds noninteractive runs.
        }
    }
}
