// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonObject;
import com.google.protobuf.ByteString;
import com.google.protobuf.util.JsonFormat;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import net.rptools.lib.io.PackedFile;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.MacroButtonProperties;
import net.rptools.maptool.model.gamedata.DataStoreManager;
import net.rptools.maptool.model.gamedata.data.DataType;
import net.rptools.maptool.model.gamedata.proto.DataStoreDto;
import net.rptools.maptool.model.gamedata.proto.GameDataValueDto;
import net.rptools.maptool.model.library.proto.AddOnLibraryListDto;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.proto.AssetChunkDto;
import net.rptools.maptool.server.proto.AssetTransferHeaderDto;
import net.rptools.maptool.server.proto.ConnectionSuccessfulMsg;
import net.rptools.maptool.server.proto.MacroButtonPropertiesDto;
import net.rptools.maptool.util.PersistenceUtil;

/** One-process offline rehearsal using only the original reviewed PF2e campaign bytes. */
public final class Pf2eRehearsal {
    private static final String ORDINARY_MODE = "ordinary-initialization";
    private static final String PURSUIT_MODE = "pursuit";
    private static final String NAMESPACE = "ca.pz2e";
    private static final String VERSION = "0.16.0";
    private static final String ASSET = "c6708ef88cbd167a4f45a29d880d75b4";
    private static final String DATA_TYPE = "addon:";
    private static final String FLAG = "internal:needsInit";
    private static final String EXPECTED_PROPERTY = "image_dict";
    private static final String EXPECTED_PHASE = "onInit MTScript";
    private static final String EXPECTED_REJECTION = "Fixture outbound command rejected: updateData";
    private static final Set<String> SAFE_PHASES = Set.of("prepared", "ordinary initialization preflight",
            "register", "sheets", "data namespace lookup", "data namespace", "create data namespace",
            "data initial flag", "data flag", "create data flag", "needs initialization",
            "first initialization required", "JavaScript context", "first initialization flag",
            "onFirstInit JavaScript", "onFirstInit MTScript", "onInit JavaScript", EXPECTED_PHASE,
            "registration event", "complete");
    private static final Set<String> SAFE_OPERATIONS = Set.of("updateData", "updateDataNamespace",
            "removeData", "removeDataNamespace", "execFunction", "execLink", "message", "putAsset");
    private static final Set<String> PREPARATION_STATES = Set.of("not-started", "requested", "receiving",
            "verifying", "ready", "failed", "cancelled", "expired");
    private static final Set<String> PREPARATION_REASONS = Set.of("", "timeout", "request failed",
            "invalid asset header", "invalid asset chunk", "asset storage unavailable", "server asset unavailable",
            "asset or archive verification failed", "cancelled", "advertised identity changed",
            "advertised identity changed or session closed");
    private static volatile String stage = "guard";
    private static volatile PreparationStatus lastPreparation = new PreparationStatus("not-started", "", false, false);
    private static boolean ordinary;
    private static boolean pursuit;
    private static boolean campaignDtoRoundTrip;
    private static String transfer;
    private static boolean adaptiveTransfer;
    private static String adaptiveTargetDataSha256;
    private static DataStoreDto transferData;
    private static volatile Pf2ePursuit gameplay;
    private static long processDeadline;
    private static volatile NativeFixtureClient ordinaryClient;
    private static volatile Pf2eEffects ordinaryEffects;
    private static volatile NativeExecution.Initialization ordinaryInitialization;
    private static boolean reportWritten;

    private Pf2eRehearsal() {}

    public static void main(String[] args) {
        Path report;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            campaignDtoRoundTrip = args.length == 3 && "pursuit-dto".equals(args[2]);
            pursuit = campaignDtoRoundTrip || (args.length == 3 && PURSUIT_MODE.equals(args[2]));
            if (args.length == 4) {
                require(ORDINARY_MODE.equals(args[2]) && Set.of("producer", "consumer", "adaptive-producer", "adaptive-consumer").contains(args[3])
                        && System.console() == null);
                adaptiveTransfer = args[3].startsWith("adaptive-");
                require(!adaptiveTransfer || System.getProperty("isolated.pursuit.nativeResourceOrder") == null);
                transfer = adaptiveTransfer ? args[3].substring("adaptive-".length()) : args[3];
            }
            require((args.length == 2 || (args.length == 3 && (ORDINARY_MODE.equals(args[2]) || pursuit))
                    || transfer != null) && ((!pursuit && transfer == null)
                    || "pf2e-pursuit".equals(System.getProperty("isolated.fixture.profile")))
                    && GraphicsEnvironment.isHeadless()
                    && Boolean.getBoolean("maptool.stageOne"));
            ordinary = args.length >= 3;
            processDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(pursuit ? 480 : ordinary ? 300 : 90);
            report = Path.of(args[1]).toAbsolutePath().normalize();
            Path root = Path.of(System.getProperty("isolated.root"));
            require(report.startsWith(root) && report.getFileName().toString().endsWith(".json")
                    && !Files.exists(report));
        } catch (Throwable error) {
            System.exit(1);
            return;
        }

        // Native parser/library diagnostic output can contain source, values and identifiers.
        // The only retained output of this rehearsal is the bounded JSON report below.
        PrintStream privatePipe = "producer".equals(transfer) ? System.out : null;
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        System.setErr(new PrintStream(OutputStream.nullOutputStream()));
        Thread.ofVirtual().start(() -> {
            try { TimeUnit.NANOSECONDS.sleep(processDeadline - System.nanoTime()); }
            catch (InterruptedException ignored) { return; }
            var result = ordinary ? ordinaryProgress("uncertain-timeout") : result("uncertain-timeout");
            if (stage.equals("static-library-preparation")) {
                result.add("failure", preparationDiagnostic(lastPreparation, "process deadline exceeded"));
            }
            writeReport(report, result);
            Runtime.getRuntime().halt(2);
        });

        int exit = 1;
        try {
            if (privatePipe != null) Pf2eFrameTransfer.requireProducer(System.in);
            JsonObject result = run(Path.of(args[0]));
            boolean written = writeReport(report, result);
            String expected = pursuit ? "pursuit-complete" : ordinary ? "ordinary-complete" : "controlled-rejection";
            if (written && result.get("outcome").getAsString().equals(expected)) {
                if (privatePipe != null) {
                    // The one-use private channel is armed before startup. No data enters
                    // it until the producer has passed effects verification and cleanup.
                    Pf2eFrameTransfer.write(privatePipe, transferData);
                    require(!privatePipe.checkError());
                }
                exit = 0;
            }
        } catch (Throwable error) {
            var failed = ordinary ? ordinaryProgress("failed") : result("failed");
            var diagnostic = ordinary ? ordinaryFailureDiagnostic(error, ordinaryInitialization == null
                    ? "none" : ordinaryInitialization.phase()) : failureDiagnostic(error, "none");
            if (stage.equals("static-library-preparation")) {
                diagnostic.add("preparation", preparationDiagnostic(lastPreparation, "preparation exception"));
            }
            failed.add("failure", diagnostic);
            writeReport(report, failed);
        }
        System.exit(exit);
    }

    private static JsonObject run(Path path) throws Exception {
        stage = "archive-preflight";
        require(path.toAbsolutePath().normalize().startsWith(Path.of(System.getProperty("isolated.root")))
                && path.getFileName().toString().equals("pf2eTestCampaign.cmpgn"));
        CampaignPreflight.verify(path);
        var effects = ordinary ? new Pf2eEffects(transfer != null) : null;
        var client = pursuit ? new NativeFixtureClient.Pursuit(effects) : new NativeFixtureClient(effects);
        if (ordinary) {
            ordinaryEffects = effects;
            ordinaryClient = client;
        }
        stage = "passive-runtime";
        MapTool.initializeStageOne(client);

        // Do not use PersistenceUtil.loadCampaign: it imports and registers native add-ons.
        stage = "packed-campaign-read";
        PersistenceUtil.PersistedCampaign persisted;
        DataStoreDto data;
        AddOnLibraryListDto manifest;
        byte[] archive;
        try (var packed = new PackedFile(path.toFile())) {
            var version = packed.getProperty(PersistenceUtil.PROP_CAMPAIGN_VERSION);
            require("1.15.0".equals(version)); // Pinned current format, requires no migration.
            persisted = (PersistenceUtil.PersistedCampaign) packed.getContent((String) version);
            require(persisted != null && persisted.campaign != null);
            var dataBuilder = DataStoreDto.newBuilder();
            try (var input = new InputStreamReader(packed.getFileAsInputStream("data/game-data.json"),
                    StandardCharsets.UTF_8)) {
                JsonFormat.parser().merge(input, dataBuilder);
            }
            data = dataBuilder.build();
            var manifestBuilder = AddOnLibraryListDto.newBuilder();
            try (var input = new InputStreamReader(packed.getFileAsInputStream("libraries/libraries.json"),
                    StandardCharsets.UTF_8)) {
                JsonFormat.parser().merge(input, manifestBuilder);
            }
            manifest = manifestBuilder.build();
            try (var input = packed.getFileAsInputStream("libraries/assets/" + ASSET)) {
                archive = input.readAllBytes();
            }
        }
        require(manifest.getLibrariesCount() == 1 && manifest.getLibraries(0).getMd5Hash().equals(ASSET)
                && manifest.getLibraries(0).getDetails().getNamespace().equals(NAMESPACE)
                && manifest.getLibraries(0).getDetails().getVersion().equals(VERSION));
        if (pursuit || transfer != null) require(NativeConnectedFixtureClient.PF2E_ARCHIVE_SHA256.equals(
                NativeConnectedFixtureClient.sha256(archive)));
        CampaignPreflight.verify(path);
        if ("consumer".equals(transfer)) {
            var saved = data;
            data = Pf2eFrameTransfer.read(System.in, saved);
            if (adaptiveTransfer) {
                stage = "adaptive-resource-order";
                adaptiveTargetDataSha256 = IsolatedPf2eWrites.normalizedDigest(data);
                PursuitResourceOrder.beginAdaptiveDerived(Pf2eAdaptiveResourceOrder.derive(archive, saved, data));
            }
        } else if (adaptiveTransfer) {
            require("producer".equals(transfer));
            PursuitResourceOrder.beginAdaptiveTarget();
        }

        stage = "passive-campaign-install";
        var packedReceiver = campaignDtoRoundTrip ? persisted.campaign : null;
        EventQueue.invokeAndWait(() -> {
            client.getPlayer().setRole(Player.Role.GM);
            if (campaignDtoRoundTrip) {
                // A fresh client reconstructs the model from the campaign DTO, losing
                // object identity shared by XStream metadata under different keys.
                persisted.campaign = Campaign.fromDto(persisted.campaign.toDto());
            }
            client.setCampaign(persisted.campaign);
            StageOne.campaignReceived();
            NativeAdapter.selection.reconcile(client);
            if (persisted.currentZoneId != null) {
                var current = persisted.campaign.getZone(persisted.currentZoneId);
                if (current != null) NativeAdapter.selection.switchTo(current);
            }
            requirePursuitMap(client);
        });
        NativeGameData.receiveHandshake(ConnectionSuccessfulMsg.newBuilder().setGameDataDto(data).build());
        NativeAddOns.receiveHandshake(manifest);
        EventQueue.invokeAndWait(() -> {});
        require(NativeGameData.status().equals("ready") && initializedFlag() && client.attempts().isEmpty()
                && StageOne.failure.get() == null);

        stage = "static-library-preparation";
        var parameters = new JsonObject();
        parameters.addProperty("namespace", NAMESPACE);
        parameters.addProperty("assetKey", ASSET);
        long deadline = Math.min(System.nanoTime() + TimeUnit.SECONDS.toNanos(ordinary ? 130 : 55),
                processDeadline - TimeUnit.SECONDS.toNanos(ordinary ? 140 : 30));
        EventQueue.invokeAndWait(() -> {
            lastPreparation = readPreparationStatus(parameters, archive.length);
            NativeLibraryAssets.header(AssetTransferHeaderDto.newBuilder().setId(ASSET).setName("reviewed-addon")
                    .setSize(archive.length).build());
            lastPreparation = readPreparationStatus(parameters, archive.length);
            if (!lastPreparation.state().equals("receiving")) return;
            NativeLibraryAssets.chunk(AssetChunkDto.newBuilder().setId(ASSET)
                    .setData(ByteString.copyFrom(archive)).build());
            lastPreparation = readPreparationStatus(parameters, archive.length);
        });
        // Static verification is followed by native import, including a TikaConfig and media-type
        // detection for every add-on asset. Allow bounded time for a real, larger archive.
        for (;;) {
            var status = lastPreparation;
            String disposition = preparationDisposition(status, System.nanoTime() >= deadline);
            if (disposition.equals("ready")) break;
            if (!disposition.equals("waiting")) {
                var failed = ordinary ? ordinaryProgress(disposition) : result(disposition);
                String reason = disposition.equals("preparation-timeout")
                        ? "preparation deadline exceeded" : "transfer did not reach verified readiness";
                failed.add("failure", preparationDiagnostic(status, reason));
                return failed;
            }
            Thread.sleep(100);
            EventQueue.invokeAndWait(() -> lastPreparation = readPreparationStatus(parameters, archive.length));
        }

        if (ordinary) return ordinaryInitialization(path, client, effects, persisted.campaign, parameters, packedReceiver);

        stage = "ordinary-initialization";
        var existingButtons = new AtomicReference<ButtonInventory>();
        var nativeResult = new AtomicReference<NativeExecution.Initialization>();
        EventQueue.invokeAndWait(() -> {
            existingButtons.set(buttonInventory(persisted.campaign));
            var identity = new NativeAddOns.Reference(NAMESPACE, VERSION, ASSET);
            var authorization = NativeExecution.authorize(client, parameters, Set.of(identity),
                    NativeExecution.Scope.ORDINARY_ONLY);
            nativeResult.set(NativeExecution.initialize(authorization));
        });
        var initialization = nativeResult.get();
        ExecutionException failure = null;
        try { initialization.await(30, TimeUnit.SECONDS); }
        catch (ExecutionException rejected) { failure = rejected; }
        catch (TimeoutException timeout) {
            var summary = result("uncertain-timeout");
            var attempts = client.attempts();
            summary.addProperty("fixtureAttempts", attempts.size());
            summary.addProperty("firstCommand", attempts.isEmpty() ? "none" : safeOperation(attempts.getFirst().operation()));
            summary.addProperty("nativeFinished", initialization.nativeFinished());
            summary.addProperty("uncertain", true);
            summary.add("failure", failureDiagnostic(timeout, initialization.phase()));
            return summary;
        }
        stage = "post-rejection-read";
        // Drain previously queued events before observing the rejected native operation.
        EventQueue.invokeAndWait(() -> {});
        var attempts = client.attempts();
        var dispatches = initialization.dispatchAttempts();
        var summary = result("unexpected-result");
        summary.addProperty("callbackPhase", safePhase(initialization.phase()));
        summary.addProperty("nativeState", initialization.state().name());
        summary.addProperty("nativeFinished", initialization.nativeFinished());
        summary.addProperty("uncertain", initialization.uncertain());
        summary.addProperty("fixtureAttempts", attempts.size());
        summary.addProperty("dispatchAttempts", dispatches.size());
        summary.addProperty("firstCommand", attempts.isEmpty() ? "none" : safeOperation(attempts.getFirst().operation()));
        summary.addProperty("firstDispatch", dispatches.isEmpty() ? "none" : safeOperation(dispatches.getFirst().operation()));
        summary.addProperty("presentationObservations", initialization.presentation().size());
        if (failure != null) summary.add("failure", failureDiagnostic(failure, initialization.phase()));
        try {
            var buttonsUnchanged = new AtomicReference<Boolean>();
            EventQueue.invokeAndWait(() -> buttonsUnchanged.set(existingButtons.get().equals(buttonInventory(persisted.campaign))));
            boolean flagFalse = initializedFlag();
            boolean runtimeHealthy = StageOne.failure.get() == null;
            boolean expected = expectedRejection(initialization.state(), initialization.nativeFinished(),
                    initialization.uncertain(), initialization.phase(), failure, attempts, dispatches.isEmpty(),
                    initialization.presentation(), buttonsUnchanged.get(), flagFalse, runtimeHealthy);
            summary.addProperty("nativeInitializationFlagFalse", flagFalse);
            summary.addProperty("macroInventoriesUnchanged", buttonsUnchanged.get());
            summary.addProperty("runtimeHealthy", runtimeHealthy);
            if (expected) observeRejectedWrite(summary, attempts.getFirst(), data);
            CampaignPreflight.verify(path);
            summary.addProperty("campaignCopyUnchanged", true);
            EventQueue.invokeAndWait(NativeLibraryAssets::close);
            client.close();
            if (expected && summary.get("localWriteMatchesRejectedCommand").getAsBoolean()
                    && StageOne.failure.get() == null && client.attempts().size() == attempts.size()) {
                summary.addProperty("outcome", "controlled-rejection");
            }
        } catch (Exception postcondition) {
            summary.add("postconditionFailure", failureDiagnostic(postcondition, initialization.phase()));
        }
        return summary;
    }

    private static JsonObject ordinaryInitialization(Path path, NativeFixtureClient client, Pf2eEffects effects,
                                                      Campaign campaign, JsonObject parameters,
                                                      Campaign packedReceiver) throws Exception {
        stage = "ordinary-effects-baseline";
        var baseline = settledData();
        var grant = new AtomicReference<NativeExecution.Authorization>();
        EventQueue.invokeAndWait(() -> {
            require(client.attempts().isEmpty() && StageOne.failure.get() == null && client.getCampaign() == campaign);
            requirePursuitMap(client);
            var identity = new NativeAddOns.Reference(NAMESPACE, VERSION, ASSET);
            require(NativeAddOns.isOnlyReference(identity));
            var authorization = NativeExecution.authorize(client, parameters, Set.of(identity),
                    NativeExecution.Scope.ORDINARY_ONLY);
            grant.set(authorization);
            effects.begin(baseline, campaign);
            stage = "ordinary-initialization";
            ordinaryInitialization = NativeExecution.initialize(authorization);
        });
        var initialization = ordinaryInitialization;
        try {
            initialization.await(120, TimeUnit.SECONDS);
        } catch (TimeoutException error) {
            var failed = ordinaryProgress("uncertain-timeout");
            failed.add("failure", ordinaryFailureDiagnostic(error, initialization.phase()));
            return failed;
        } catch (ExecutionException error) {
            var failed = ordinaryProgress("failed");
            failed.add("failure", ordinaryFailureDiagnostic(error, initialization.phase()));
            return failed;
        }

        stage = "ordinary-effects-verification";
        // Only a native completion may reach verification. Drain queued work before
        // sampling the actual in-memory store, never the original serialized input.
        var after = settledData();
        boolean flagFalse = initializedFlag();
        var executionReady = new AtomicReference<Boolean>();
        var observations = new AtomicReference<Integer>();
        var frames = new AtomicReference<JsonObject>();
        EventQueue.invokeAndWait(() -> {
            executionReady.set(NativeExecution.executionReady(grant.get()));
            observations.set(initialization.presentation().size());
            require(ordinaryComplete(initialization.state(), initialization.phase(), initialization.nativeFinished(),
                    initialization.uncertain(), executionReady.get(), flagFalse, StageOne.failure.get() == null,
                    client.attempts().isEmpty(), expectedWithholding(initialization.dispatchAttempts()), observations.get()));
            require(client.getCampaign() == campaign && NativeAddOns.isOnlyReference(
                    new NativeAddOns.Reference(NAMESPACE, VERSION, ASSET)));
            effects.verify(after, campaign);
            requirePursuitMap(client);
            if (transfer != null) {
                var evidence = effects.frameEligibility(after);
                if (adaptiveTransfer) addAdaptiveEvidence(evidence, "producer".equals(transfer));
                frames.set(evidence);
            }
        });

        var summary = ordinaryProgress("unexpected-result");
        summary.addProperty("presentationObservations", observations.get());
        summary.addProperty("nativeInitializationFlagFalse", flagFalse);
        summary.addProperty("executionReady", executionReady.get());
        require(summary.getAsJsonObject("effects").get("verified").getAsBoolean());
        summary.addProperty("effectsVerified", true);
        if (transfer != null) {
            summary.add("frameEligibility", frames.get());
            if ("producer".equals(transfer)) transferData = after;
        }
        if (pursuit) {
            stage = "pursuit";
            var retainedButtons = new AtomicReference<ButtonInventory>();
            EventQueue.invokeAndWait(() -> {
                retainedButtons.set(buttonInventory(campaign));
                gameplay = new Pf2ePursuit((NativeFixtureClient.Pursuit) client, grant.get(), packedReceiver);
                gameplay.begin();
            });
            for (int step = 0; step < 20; step++) {
                int operation = step;
                EventQueue.invokeAndWait(() -> gameplay.perform(operation));
                // Drain model work and recheck the disposable authority before each next
                // operation. The initialization grant remains ineligible for general execution.
                require(after.equals(settledData()) && initializedFlag());
                EventQueue.invokeAndWait(() -> {
                    require(retainedButtons.get().equals(buttonInventory(campaign))
                            && expectedWithholding(initialization.dispatchAttempts())
                            && initialization.presentation().isEmpty());
                    gameplay.verify(operation);
                });
            }
            summary.add("pursuit", gameplay.progress());
        }
        CampaignPreflight.verify(path);
        summary.addProperty("campaignCopyUnchanged", true);

        stage = "ordinary-cleanup";
        EventQueue.invokeAndWait(NativeLibraryAssets::close);
        NativeLibraryAssets.awaitVerificationCleanup();
        client.close();
        EventQueue.invokeAndWait(() -> {});
        require(StageOne.failure.get() == null && client.attempts().isEmpty()
                && expectedWithholding(initialization.dispatchAttempts()) && !client.getConnection().isAlive());
        summary.addProperty("runtimeHealthy", true);
        summary.addProperty("transportAlive", false);
        summary.addProperty("outcome", pursuit ? "pursuit-complete" : "ordinary-complete");
        summary.addProperty("stage", "complete");
        return summary;
    }

    private static void addAdaptiveEvidence(JsonObject evidence, boolean target) {
        var order = PursuitResourceOrder.adaptiveOrderObserved(target);
        String input = evidence.get("inputDataSha256").getAsString();
        String settled = evidence.get("settledDataSha256").getAsString();
        require(!evidence.get("stableResourceOrder").getAsBoolean() && evidence.get("allExact").getAsBoolean()
                && (target || (input.equals(settled) && input.equals(adaptiveTargetDataSha256))));
        String targetDataSha256 = target ? settled : input;
        var adaptation = new JsonObject();
        adaptation.addProperty("kind", target ? "native-target" : "derived-target");
        adaptation.addProperty("targetDataSha256", targetDataSha256);
        adaptation.addProperty("profileSha256", order.fingerprint(NativeConnectedFixtureClient.PF2E_ARCHIVE_SHA256, targetDataSha256));
        adaptation.addProperty("alternateToFixed", order.alternateToFixed());
        evidence.add("adaptation", adaptation);
    }

    private static void requirePursuitMap(NativeFixtureClient client) {
        if (!"pf2e-pursuit".equals(System.getProperty("isolated.fixture.profile"))) return;
        var current = NativeContext.currentZone();
        require(current != null && "Drann Quays".equals(current.getName())
                && "2485b60559a7d430ed02bb92b41f185257eb88edaac47e2f4c0d6b3ab7ccd1c6".equals(
                        Pf2eTurns.digest(current.getId().toString()))
                && client.getCampaign().getZone(current.getId()) == current);
    }

    private static DataStoreDto settledData() throws Exception {
        EventQueue.invokeAndWait(() -> {});
        var first = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
        EventQueue.invokeAndWait(() -> {});
        var second = new DataStoreManager().toDto().get(5, TimeUnit.SECONDS);
        require(first.equals(second));
        return second;
    }

    static boolean expectedWithholding(List<NativeDispatch.Attempt> dispatches) {
        if (dispatches.size() != 1) return false;
        var dispatch = dispatches.getFirst();
        return dispatch.state() == NativeDispatch.State.WITHHELD && "execFunction".equals(dispatch.operation())
                && "ca.pz2e.updateUI".equals(dispatch.name()) && dispatch.deferred()
                && EXPECTED_PHASE.equals(dispatch.phase()) && dispatch.targets().equals(List.of("self"));
    }

    static boolean ordinaryComplete(NativeExecution.State state, String phase, boolean finished, boolean uncertain,
                                    boolean executionReady, boolean flagFalse, boolean runtimeHealthy,
                                    boolean noAttempts, boolean expectedWithholding, int observations) {
        return state == NativeExecution.State.READY && "complete".equals(phase) && finished && !uncertain
                && !executionReady && flagFalse && runtimeHealthy && noAttempts && expectedWithholding && observations == 0;
    }

    /** Aggregate only. This path is safe to use before cleanup, including when the EDT is blocked. */
    private static JsonObject ordinaryProgress(String outcome) {
        var summary = result(outcome);
        summary.addProperty("mode", pursuit ? PURSUIT_MODE : ORDINARY_MODE);
        var current = gameplay;
        if (current != null) summary.add("pursuit", current.progress());
        var initialization = ordinaryInitialization;
        if (initialization != null) {
            summary.addProperty("nativeState", initialization.state().name());
            summary.addProperty("callbackPhase", safePhase(initialization.phase()));
            summary.addProperty("nativeFinished", initialization.nativeFinished());
            summary.addProperty("uncertain", initialization.uncertain() || outcome.equals("uncertain-timeout"));
            var dispatches = initialization.dispatchAttempts();
            summary.addProperty("dispatchAttempts", dispatches.size());
            summary.addProperty("withheldUiDispatch", expectedWithholding(dispatches));
        } else {
            summary.addProperty("uncertain", outcome.equals("uncertain-timeout"));
        }
        var client = ordinaryClient;
        if (client != null) summary.addProperty("fixtureAttempts", client.attempts().size());
        var effects = ordinaryEffects;
        if (effects != null) summary.add("effects", effects.summary());
        return summary;
    }

    private static void observeRejectedWrite(JsonObject summary, NativeFixtureClient.Attempt attempt,
                                             DataStoreDto data) throws Exception {
        require(isExpectedWrite(attempt));
        var rejectedValue = (GameDataValueDto) attempt.arguments().get(2);
        var store = new DataStoreManager().getDefaultDataStoreForRemoteUpdate();
        var local = store.getProperty(DATA_TYPE, NAMESPACE, rejectedValue.getName()).get(5, TimeUnit.SECONDS);
        var localDto = store.toDto(local).get(5, TimeUnit.SECONDS);
        summary.addProperty("localWriteMatchesRejectedCommand", localDto.equals(rejectedValue));
        summary.addProperty("localWriteDiffersFromInput", data.getData(0).getValuesList().stream()
                .noneMatch(localDto::equals));
    }

    /** The expected diagnostic ends at the first shared image dictionary write in ordinary onInit. */
    static boolean expectedRejection(NativeExecution.State state, boolean finished, boolean uncertain,
                                     String phase, Throwable failure, List<NativeFixtureClient.Attempt> attempts,
                                     boolean noDispatch, List<NativePresentation.Observation> observations,
                                     boolean macrosUnchanged, boolean flagFalse, boolean runtimeHealthy) {
        return state == NativeExecution.State.FAILED && finished && !uncertain && EXPECTED_PHASE.equals(phase)
                && isFixtureRejection(failure) && attempts.size() == 1 && isExpectedWrite(attempts.getFirst())
                && noDispatch && onlyExpectedObservation(observations) && macrosUnchanged && flagFalse
                && runtimeHealthy;
    }

    private static boolean isExpectedWrite(NativeFixtureClient.Attempt attempt) {
        var arguments = attempt.arguments();
        if (!("updateData".equals(attempt.operation()) && arguments.size() == 3
                && DATA_TYPE.equals(arguments.get(0)) && NAMESPACE.equals(arguments.get(1))
                && arguments.get(2) instanceof GameDataValueDto value
                && EXPECTED_PROPERTY.equals(value.getName())
                && value.getValueCase() == GameDataValueDto.ValueCase.JSON_VALUE)) return false;
        try {
            return com.google.gson.JsonParser.parseString(value.getJsonValue()).isJsonObject();
        } catch (com.google.gson.JsonParseException invalid) {
            return false;
        }
    }

    private static boolean onlyExpectedObservation(List<NativePresentation.Observation> observations) {
        if (observations.size() != 1) return false;
        var observation = observations.getFirst();
        return observation.kind().equals("failure") && observation.blocksReadiness()
                && observation.details().equals(Map.of("phase", EXPECTED_PHASE,
                        "type", IllegalStateException.class.getName(), "message", EXPECTED_REJECTION));
    }

    private static boolean isFixtureRejection(Throwable failure) {
        // Unwrap only the future boundaries known to NativeExecution; reject an unrelated outer failure.
        for (int depth = 0; depth < 16; depth++) {
            if (failure == null || failure.getSuppressed().length != 0) return false;
            if (failure instanceof ExecutionException || failure instanceof CompletionException) {
                failure = failure.getCause();
                continue;
            }
            var frames = failure.getStackTrace();
            return failure.getClass() == IllegalStateException.class && failure.getCause() == null
                    && EXPECTED_REJECTION.equals(failure.getMessage()) && frames.length > 0
                    && frames[0].getClassName().equals(NativeFixtureClient.class.getName());
        }
        return false;
    }

    static JsonObject failureDiagnostic(Throwable failure, String phase) {
        var diagnostic = new JsonObject();
        diagnostic.addProperty("phase", safePhase(phase));
        // Keep the deepest observed failure type, bounded even if a cause chain is malformed.
        for (int depth = 0; depth < 16 && failure.getCause() != null; depth++) failure = failure.getCause();
        String type = failure.getClass().getName();
        diagnostic.addProperty("class", safeSymbol(type) ? type : "other");
        for (var frame : failure.getStackTrace()) {
            if (frame.getClassName().startsWith("net.rptools.") && safeSymbol(frame.getClassName())
                    && safeSymbol(frame.getMethodName())) {
                diagnostic.addProperty("firstApplicationFrame", frame.getClassName() + "#" + frame.getMethodName());
                return diagnostic;
            }
        }
        diagnostic.addProperty("firstApplicationFrame", "none");
        return diagnostic;
    }

    static JsonObject ordinaryFailureDiagnostic(Throwable failure, String phase) {
        var diagnostic = failureDiagnostic(failure, phase);
        for (int depth = 0; depth < 16 && failure.getCause() != null; depth++) failure = failure.getCause();
        if (pursuit) {
            for (var frame : failure.getStackTrace()) {
                if (frame.getClassName().equals(Pf2eFog.class.getName()) && !frame.getMethodName().equals("require")
                        && frame.getLineNumber() > 0) {
                    diagnostic.addProperty("fogLine", frame.getLineNumber());
                    break;
                }
            }
        }
        for (var frame : failure.getStackTrace()) {
            if (!frame.getClassName().startsWith("net.rptools.") || !safeSymbol(frame.getClassName())
                    || !safeSymbol(frame.getMethodName())) continue;
            if (frame.getMethodName().equals("require") && (frame.getClassName().equals(Pf2eRehearsal.class.getName())
                    || frame.getClassName().equals(Pf2eTurns.class.getName())
                    || frame.getClassName().equals(Pf2eMovement.class.getName())
                    || frame.getClassName().equals(Pf2eFog.class.getName())
                    || frame.getClassName().equals(Pf2eAdaptiveResourceOrder.class.getName())
                    || frame.getClassName().equals(Pf2eMaskBudget.class.getName())))
                continue;
            diagnostic.addProperty("firstApplicationFrame", frame.getClassName() + "#" + frame.getMethodName());
            if (frame.getLineNumber() > 0) diagnostic.addProperty("firstApplicationLine", frame.getLineNumber());
            break;
        }
        return diagnostic;
    }

    private static boolean safeSymbol(String symbol) {
        return symbol.length() <= 160 && symbol.matches("[A-Za-z_$][A-Za-z0-9_.$]*");
    }

    private static String safePhase(String phase) {
        return phase != null && SAFE_PHASES.contains(phase) ? phase : "other";
    }

    record PreparationStatus(String state, String reason, boolean fullyReceived, boolean prepared) {}

    private static PreparationStatus readPreparationStatus(JsonObject parameters, int size) {
        return preparationStatus((Map<?, ?>) NativeLibraryAssets.request(parameters, ignored -> {}), size);
    }

    static PreparationStatus preparationStatus(Map<?, ?> status, int size) {
        Object state = status.get("state");
        Object reason = status.get("reason");
        boolean complete = status.get("size") instanceof Number expected && expected.longValue() == size
                && status.get("receivedBytes") instanceof Number received && received.longValue() == size;
        return new PreparationStatus(state instanceof String s && PREPARATION_STATES.contains(s) ? s : "other",
                reason instanceof String r && PREPARATION_REASONS.contains(r) ? r : "other",
                complete, Boolean.TRUE.equals(status.get("prepared")));
    }

    static String preparationDisposition(PreparationStatus status, boolean deadlineExceeded) {
        if (status.state().equals("ready")) {
            if (!status.fullyReceived() || !status.prepared() || !status.reason().isEmpty()) return "preparation-failed";
            return deadlineExceeded ? "preparation-timeout" : "ready";
        }
        if (!status.state().equals("verifying") || !status.fullyReceived() || status.prepared()
                || !status.reason().isEmpty()) return "preparation-failed";
        return deadlineExceeded ? "preparation-timeout" : "waiting";
    }

    private static JsonObject preparationDiagnostic(PreparationStatus status, String boundary) {
        var diagnostic = new JsonObject();
        diagnostic.addProperty("class", "library-preparation");
        diagnostic.addProperty("phase", "static-library-preparation");
        diagnostic.addProperty("firstApplicationFrame", "none");
        diagnostic.addProperty("boundary", boundary);
        diagnostic.addProperty("transferState", status.state());
        diagnostic.addProperty("transferReason", status.reason().isEmpty() ? "none" : status.reason());
        diagnostic.addProperty("archiveFullyReceived", status.fullyReceived());
        diagnostic.addProperty("nativeLibraryPrepared", status.prepared());
        return diagnostic;
    }

    private static boolean initializedFlag() throws Exception {
        var flag = new DataStoreManager().getDefaultDataStoreForRemoteUpdate()
                .getProperty(DATA_TYPE, NAMESPACE, FLAG).get(5, TimeUnit.SECONDS);
        return flag != null && !flag.isUndefined() && flag.getDataType() == DataType.BOOLEAN && !flag.asBoolean();
    }

    // Immutable in-memory comparison only. Do not serialize either inventory to the report.
    private record ButtonState(MacroButtonPropertiesDto properties, List<Boolean> comparisonFlags) {}
    private record ButtonInventory(List<ButtonState> campaign, List<ButtonState> gm) {}

    private static ButtonInventory buttonInventory(Campaign campaign) {
        return new ButtonInventory(campaign.getMacroButtonPropertiesArray().stream().map(Pf2eRehearsal::button).toList(),
                campaign.getGmMacroButtonPropertiesArray().stream().map(Pf2eRehearsal::button).toList());
    }

    private static ButtonState button(MacroButtonProperties button) {
        return new ButtonState(button.toDto(), List.of(button.getCommonMacro(), button.getCompareGroup(),
                button.getCompareSortPrefix(), button.getCompareCommand(), button.getCompareIncludeLabel(),
                button.getCompareAutoExecute(), button.getCompareApplyToSelectedTokens()));
    }

    private static String safeOperation(String operation) {
        return SAFE_OPERATIONS.contains(operation) ? operation : "other";
    }

    private static JsonObject result(String outcome) {
        var result = new JsonObject();
        result.addProperty("outcome", outcome);
        result.addProperty("stage", stage);
        return result;
    }

    private static synchronized boolean writeReport(Path report, JsonObject result) {
        if (reportWritten) return false;
        try {
            Files.writeString(report, result.toString(), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            reportWritten = true;
            return true;
        } catch (Exception ignored) {
            // No fallback to unguarded storage or unsanitized output.
            return false;
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Offline rehearsal prerequisite failed");
    }
}
