// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.awt.geom.Area;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.lib.io.PackedFile;
import net.rptools.maptool.client.MapTool;
import net.rptools.maptool.client.MapToolClient;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.ExposedAreaMetaData;
import net.rptools.maptool.model.GUID;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.model.player.LocalPlayer;
import net.rptools.maptool.model.player.Player;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.drawing.AreaDto;
import net.rptools.maptool.util.PersistenceUtil;

/** Offline comparison of the two native campaign construction paths used by a desktop host. */
public final class HostCopyCheck {
    private static final String FOG_HISTORY_KEYS = "campaign.zones[].exposed_area_meta.keys";
    private static volatile String stage = "guard";
    private static volatile CopyRecorder activeRecorder;
    private static boolean reportWritten;

    private HostCopyCheck() {}

    public static void main(String[] args) {
        final Path report;
        final Path copy;
        try {
            IsolatedNetworkGuard.requireMode("offline");
            require(args.length == 2 && GraphicsEnvironment.isHeadless()
                    && Boolean.getBoolean("maptool.stageOne") && IsolatedPreferencesFactory.isActive());
            var root = Path.of(System.getProperty("isolated.root")).toRealPath();
            copy = Path.of(args[0]).toAbsolutePath().normalize();
            report = Path.of(args[1]).toAbsolutePath().normalize();
            require(copy.toRealPath().startsWith(root) && report.startsWith(root)
                    && report.getParent().toRealPath().startsWith(root)
                    && report.getFileName().toString().endsWith(".json")
                    && !Files.exists(report, LinkOption.NOFOLLOW_LINKS));
        } catch (Throwable error) {
            System.exit(1);
            return;
        }

        // Suppress native model/parser diagnostics, which can contain campaign values.
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        System.setErr(new PrintStream(OutputStream.nullOutputStream()));
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(90_000); }
            catch (InterruptedException ignored) { return; }
            writeReport(report, result("uncertain-timeout"));
            Runtime.getRuntime().halt(2);
        });

        int exit = 1;
        try {
            var observation = run(copy);
            if (writeReport(report, observation)) exit = 0;
        } catch (Throwable error) {
            var failure = result("failed");
            Throwable cause = error;
            for (int i = 0; i < 5 && cause.getCause() != null; i++) cause = cause.getCause();
            failure.addProperty("failureClass", cause.getClass().getName());
            failure.addProperty("source", java.util.Arrays.stream(cause.getStackTrace())
                    .filter(frame -> frame.getClassName().startsWith("net.rptools."))
                    .limit(6).map(frame -> frame.getClassName() + "." + frame.getMethodName()
                            + ":" + frame.getLineNumber()).collect(java.util.stream.Collectors.joining(" ")));
            writeReport(report, failure);
        }
        System.exit(exit);
    }

    private static JsonObject run(Path copy) throws Exception {
        stage = "campaign-preflight";
        CampaignPreflight.verify(copy);

        // Native Token construction uses MapTool.getCampaign() for its default property type.
        // Provide a distinct nontransmitting fixture for the constructor diagnostic only.
        stage = "passive-runtime";
        var recorder = new CopyRecorder();
        activeRecorder = recorder;
        var client = new CopyFixtureClient(recorder);
        MapTool.initializeStageOne(client);
        final JsonObject observation;
        try {
            stage = "packed-campaign-read";
            final Campaign input;
            try (var packed = new PackedFile(copy.toFile())) {
                Object version = packed.getProperty(PersistenceUtil.PROP_CAMPAIGN_VERSION);
                require("1.15.0".equals(version)); // Reviewed current format, no migration.
                var persisted = (PersistenceUtil.PersistedCampaign) packed.getContent((String) version);
                require(persisted != null && persisted.campaign != null);
                input = persisted.campaign;
            }

            // No PersistenceUtil.loadCampaign call, library import, campaign-loaded event,
            // interpreter initialization, server startup, socket, or save occurs here.
            stage = "constructor-comparison";
            boolean pf2e = copy.getFileName().toString().equals("pf2eTestCampaign.cmpgn");
            var work = new FutureTask<>(() -> compare(input, client, pf2e));
            EventQueue.invokeLater(work);
            observation = work.get();
            EventQueue.invokeAndWait(() -> {});
            stage = "copy-postconditions";
            require(recorder.unexpectedAttempts() == 0 && StageOne.failure.get() == null
                    && MapTool.getServer() == null);
            stage = "campaign-copy-verification";
            CampaignPreflight.verify(copy);
            observation.addProperty("campaignCopyUnchanged", true);
        } finally {
            client.close();
        }
        require(recorder.unexpectedAttempts() == 0 && StageOne.failure.get() == null);
        addRecorderCounts(observation);
        return observation;
    }

    private static JsonObject compare(Campaign input, CopyFixtureClient client, boolean pf2e) {
        require(EventQueue.isDispatchThread());
        client.getPlayer().setRole(Player.Role.GM);
        client.setCampaign(input);

        stage = "input-serialization";
        var inputDto = input.toDto();
        var source = HostCopyFields.normalize(inputDto); // Validate identities without changing native construction input.
        stage = "native-fog-union-diagnostic";
        var fogReplay = nativeFogUnion(source, nativeReferencedHistories(input, source));
        var fogUnion = fogReplay.evidence();
        if (CampaignPreflight.verifiedPursuitProfile(pf2e)) {
            boolean replayVerified = PursuitStartupProfile.replayMatches(fogUnion.get("sourceActiveDigest").getAsString(),
                    fogUnion.get("firstUnionActiveDigest").getAsString(), fogUnion.get("secondUnionActiveDigest").getAsString(),
                    fogUnion.get("firstUnionDtoChanges").getAsInt(), fogUnion.get("secondUnionDtoChanges").getAsInt(),
                    fogUnion.get("firstUnionChangedSourceSegments").getAsLong(), fogUnion.get("firstUnionChangedTargetSegments").getAsLong(),
                    fogUnion.get("secondUnionChangedSourceSegments").getAsLong(), fogUnion.get("secondUnionChangedTargetSegments").getAsLong());
            require(replayVerified);
            fogUnion.addProperty("pursuitReplayVerified", true);
        }
        boolean sourceDtoUnchanged = inputDto.equals(input.toDto());
        require(sourceDtoUnchanged);
        fogUnion.addProperty("sourceDtoUnchanged", sourceDtoUnchanged);
        // The stock personal server adopts the SetCampaign DTO. The multiplayer start
        // path constructs two successive Campaign copies (MapTool.startServer and
        // MapToolServer's constructor). Do not replace either with a DTO clone.
        stage = "personal-copy";
        var personal = HostCopyFields.normalize(Campaign.fromDto(inputDto).toDto());
        fogUnion.addProperty("personalActiveDigest", HostCopyTransition.activeHistoryDigest(personal));
        stage = "multiplayer-copy";
        var multiplayer = HostCopyFields.normalize(new Campaign(new Campaign(input)).toDto());

        stage = "field-comparison";
        var policy = HostCopyTransition.evaluate(personal, multiplayer, source, pf2e);
        var differences = policy.differences();
        boolean campaignIdentityPreserved = source.getId().equals(personal.getId())
                && source.getId().equals(multiplayer.getId());
        boolean zoneIdentityOrderPreserved = HostCopyFields.zoneIds(source).equals(HostCopyFields.zoneIds(personal))
                && HostCopyFields.zoneIds(source).equals(HostCopyFields.zoneIds(multiplayer));
        boolean tokenIdentitiesPreserved = HostCopyFields.tokenIds(source).equals(HostCopyFields.tokenIds(personal))
                && HostCopyFields.tokenIds(source).equals(HostCopyFields.tokenIds(multiplayer));
        boolean identical = differences.isEmpty() && campaignIdentityPreserved
                && zoneIdentityOrderPreserved && tokenIdentitiesPreserved;
        var result = result(identical ? "identical" : "different");
        result.addProperty("comparisonComplete", true);
        policy.addEvidence(result);
        result.addProperty("hostTransitionPolicyAccepted", policy.accepted());
        result.addProperty("campaignIdentityPreserved", campaignIdentityPreserved);
        result.addProperty("zoneIdentityOrderPreserved", zoneIdentityOrderPreserved);
        result.addProperty("tokenIdentitiesPreserved", tokenIdentitiesPreserved);
        result.add("nativeFogUnion", fogUnion);
        result.add("globalFogGeometry", globalFogGeometry(source, personal, multiplayer));
        result.addProperty("sourceGlobalExposureDigest", HostCopyTransition.globalExposureDigest(source));
        result.addProperty("personalGlobalExposureDigest", HostCopyTransition.globalExposureDigest(personal));
        result.addProperty("hostedGlobalExposureDigest", HostCopyTransition.globalExposureDigest(multiplayer));
        // Zone's native copy calls exposeArea for nonempty saved token exposure histories.
        // That method depends on the personal-server flag and desktop frame. A detached
        // headless fixture does not reproduce this branch's desktop context.
        int contextSensitiveHistories = nonemptyExposureHistories(inputDto);
        result.addProperty("nonemptyTokenExposureHistories", contextSensitiveHistories);
        boolean serverAbsent = MapTool.getServer() == null;
        boolean frameAbsent = MapTool.getFrame() == null;
        boolean individualFogDisabled = !MapTool.getServerPolicy().isUseIndividualFOW();
        boolean detachedContext = serverAbsent && frameAbsent && individualFogDisabled;
        result.addProperty("detachedFogContextEligible", detachedContext);
        result.addProperty("orphanDigest", HostCopyTransition.orphanDigest(source));
        result.addProperty("verifiedOrphanOmission", HostCopyTransition.verifiedOrphanOmission(source, personal, multiplayer, pf2e));
        if (zoneIdentityOrderPreserved && tokenIdentitiesPreserved) {
            addDetachedFogCounts(result, source, personal, multiplayer);
        }
        boolean detachedDifferenceVerified = detachedContext
                && detachedFogDifferenceVerified(source, personal, multiplayer, policy, pf2e);
        result.addProperty("detachedFogDifferenceVerified", detachedDifferenceVerified);
        // This hypothetical DTO is offline evidence only. Retain the actual detached policy outcome.
        boolean projectedPolicyAccepted = false;
        boolean projectedMappingVerified = false;
        if (detachedDifferenceVerified) {
            try {
                var projection = projectedDesktopFog(source, personal, multiplayer, fogReplay.secondUnion(), pf2e);
                projectedMappingVerified = true;
                projectedPolicyAccepted = HostCopyTransition.evaluate(personal, projection, source, pf2e).accepted();
                result.add("projectedFogEvidence", HostCopyTransition.fogEvidence(source, personal, projection, pf2e));
            } catch (IllegalStateException invalidProjection) {
                // Fail the projection without hiding the observed detached comparison.
            }
        }
        result.addProperty("projectedDesktopFogMappingVerified", projectedMappingVerified);
        result.addProperty("projectedDesktopFogPolicyAccepted", projectedPolicyAccepted);
        result.addProperty("differencePathCount", differences.size());
        return result;
    }

    record NativeHistory(int zoneIndex, String key, Area area) {}
    private record NativeHistoryKey(int zoneIndex, String key) {}
    record NativeFogUnionReplay(JsonObject evidence, CampaignDto secondUnion) {}

    private static List<NativeHistory> nativeReferencedHistories(Campaign campaign, CampaignDto source) {
        var histories = new ArrayList<NativeHistory>();
        var zones = campaign.getZones();
        require(zones.size() == source.getZonesCount());
        for (int z = 0; z < zones.size(); z++) {
            var zone = zones.get(z);
            var zoneDto = source.getZones(z);
            require(zone.getId().toString().equals(zoneDto.getId()));
            // Use the existing map directly. The native per-GUID getter would lazily add histories.
            var map = zone.getExposedAreaMetaData();
            for (var tokenDto : zoneDto.getTokensList()) {
                var token = zone.getToken(GUID.valueOf(tokenDto.getId()));
                require(token != null && token.getExposedAreaGUID().toString().equals(tokenDto.getExposedAreaGuid()));
                var meta = map.get(token.getExposedAreaGUID());
                if (meta == null || meta.getExposedAreaHistory().isEmpty()) continue;
                histories.add(new NativeHistory(z, tokenDto.getExposedAreaGuid(), meta.getExposedAreaHistory()));
            }
        }
        return histories;
    }

    /** Reproduce only the two native Area.add operations, using independent in-memory clones. */
    static NativeFogUnionReplay nativeFogUnion(CampaignDto source, List<NativeHistory> histories) {
        require(histories.size() == nonemptyExposureHistories(source));
        var outstanding = new HashMap<NativeHistoryKey, Integer>();
        for (int z = 0; z < source.getZonesCount(); z++) {
            var zone = source.getZones(z);
            for (var token : zone.getTokensList()) {
                String key = token.getExposedAreaGuid();
                if (hasExposedArea(zone.getExposedAreaMetaMap().get(key))) {
                    outstanding.merge(new NativeHistoryKey(z, key), 1, Integer::sum);
                }
            }
        }
        var first = source.toBuilder();
        var second = source.toBuilder();
        int firstDtoChanges = 0;
        int secondDtoChanges = 0;
        int firstGeometryChanges = 0;
        int secondGeometryChanges = 0;
        long firstChangedSourceSegments = 0;
        long firstChangedTargetSegments = 0;
        long secondChangedSourceSegments = 0;
        long secondChangedTargetSegments = 0;
        var changedHistoryGeometry = new JsonArray();
        for (var history : histories) {
            var key = new NativeHistoryKey(history.zoneIndex(), history.key());
            int remaining = outstanding.getOrDefault(key, 0);
            require(remaining > 0);
            if (remaining == 1) outstanding.remove(key);
            else outstanding.put(key, remaining - 1);
            var sourceArea = history.area();
            var sourceDto = source.getZones(history.zoneIndex()).getExposedAreaMetaMap().get(history.key());
            require(sourceArea != null && !sourceArea.isEmpty() && Objects.equals(sourceDto, Mapper.map(sourceArea)));

            var original = new Area(sourceArea);
            var firstMeta = new ExposedAreaMetaData();
            firstMeta.addToExposedAreaHistory(new Area(original));
            var firstArea = firstMeta.getExposedAreaHistory();
            var firstDto = Mapper.map(firstArea);
            var secondMeta = new ExposedAreaMetaData();
            secondMeta.addToExposedAreaHistory(new Area(firstArea));
            var secondArea = secondMeta.getExposedAreaHistory();
            var secondDto = Mapper.map(secondArea);
            // Compare actual native geometry independently of the serializer's float conversions.
            if (!original.equals(firstArea)) firstGeometryChanges++;
            if (!original.equals(secondArea)) secondGeometryChanges++;
            if (!sourceDto.equals(firstDto)) {
                firstDtoChanges++;
                firstChangedSourceSegments += sourceDto.getPath().getSegmentsCount();
                firstChangedTargetSegments += firstDto.getPath().getSegmentsCount();
            }
            if (!sourceDto.equals(secondDto)) {
                secondDtoChanges++;
                secondChangedSourceSegments += sourceDto.getPath().getSegmentsCount();
                secondChangedTargetSegments += secondDto.getPath().getSegmentsCount();
            }
            if (!sourceDto.equals(firstDto) || !sourceDto.equals(secondDto)) {
                // These diagnostics never participate in transition admission. Distinguish a
                // native union change from the precision loss of serializing each stage.
                var geometry = new JsonObject();
                var zone = source.getZones(history.zoneIndex());
                geometry.addProperty("pursuitMap", "Drann Quays".equals(zone.getName()));
                geometry.addProperty("fogEnabled", zone.getHasFog());
                geometry.addProperty("sourceSegments", sourceDto.getPath().getSegmentsCount());
                geometry.addProperty("firstSegments", firstDto.getPath().getSegmentsCount());
                geometry.addProperty("secondSegments", secondDto.getPath().getSegmentsCount());
                geometry.add("firstUnion", FogGeometryDiagnostics.compare(original, firstArea));
                geometry.add("secondUnion", FogGeometryDiagnostics.compare(original, secondArea));
                geometry.add("secondPass", FogGeometryDiagnostics.compare(firstArea, secondArea));
                geometry.add("sourceDtoRoundTrip", FogGeometryDiagnostics.compare(original, Mapper.map(sourceDto)));
                geometry.add("firstDtoRoundTrip", FogGeometryDiagnostics.compare(firstArea, Mapper.map(firstDto)));
                geometry.add("secondDtoRoundTrip", FogGeometryDiagnostics.compare(secondArea, Mapper.map(secondDto)));
                geometry.add("wireSourceToFirst", FogGeometryDiagnostics.compare(Mapper.map(sourceDto), Mapper.map(firstDto)));
                geometry.add("wireSourceToSecond", FogGeometryDiagnostics.compare(Mapper.map(sourceDto), Mapper.map(secondDto)));
                geometry.add("wireFirstToSecond", FogGeometryDiagnostics.compare(Mapper.map(firstDto), Mapper.map(secondDto)));
                changedHistoryGeometry.add(geometry);
            }
            first.getZonesBuilder(history.zoneIndex()).putExposedAreaMeta(history.key(), firstDto);
            second.getZonesBuilder(history.zoneIndex()).putExposedAreaMeta(history.key(), secondDto);
            require(original.equals(sourceArea) && sourceDto.equals(Mapper.map(sourceArea)));
        }
        require(outstanding.isEmpty());
        var secondDto = second.build();
        var result = new JsonObject();
        result.addProperty("referencedHistoryCount", histories.size());
        result.addProperty("sourceActiveDigest", HostCopyTransition.activeHistoryDigest(source));
        result.addProperty("firstUnionActiveDigest", HostCopyTransition.activeHistoryDigest(first.build()));
        result.addProperty("secondUnionActiveDigest", HostCopyTransition.activeHistoryDigest(secondDto));
        result.addProperty("firstUnionDtoChanges", firstDtoChanges);
        result.addProperty("secondUnionDtoChanges", secondDtoChanges);
        result.addProperty("firstUnionGeometryChanges", firstGeometryChanges);
        result.addProperty("secondUnionGeometryChanges", secondGeometryChanges);
        result.add("changedHistoryGeometry", changedHistoryGeometry);
        result.addProperty("firstUnionChangedSourceSegments", firstChangedSourceSegments);
        result.addProperty("firstUnionChangedTargetSegments", firstChangedTargetSegments);
        result.addProperty("secondUnionChangedSourceSegments", secondChangedSourceSegments);
        result.addProperty("secondUnionChangedTargetSegments", secondChangedTargetSegments);
        return new NativeFogUnionReplay(result, secondDto);
    }

    private static JsonArray globalFogGeometry(CampaignDto source, CampaignDto personal, CampaignDto hosted) {
        var result = new JsonArray();
        require(HostCopyFields.zoneIds(source).equals(HostCopyFields.zoneIds(personal))
                && HostCopyFields.zoneIds(source).equals(HostCopyFields.zoneIds(hosted)));
        for (int i = 0; i < source.getZonesCount(); i++) {
            var zone = source.getZones(i);
            var sourceArea = zone.getExposedArea();
            var personalArea = personal.getZones(i).getExposedArea();
            var hostedArea = hosted.getZones(i).getExposedArea();
            if (sourceArea.equals(personalArea) && sourceArea.equals(hostedArea)) continue;
            var geometry = new JsonObject();
            geometry.addProperty("pursuitMap", "Drann Quays".equals(zone.getName()));
            geometry.addProperty("fogEnabled", zone.getHasFog());
            geometry.add("sourceToPersonal", FogGeometryDiagnostics.compare(Mapper.map(sourceArea), Mapper.map(personalArea)));
            geometry.add("personalToHosted", FogGeometryDiagnostics.compare(Mapper.map(personalArea), Mapper.map(hostedArea)));
            geometry.add("sourceToHosted", FogGeometryDiagnostics.compare(Mapper.map(sourceArea), Mapper.map(hostedArea)));
            result.add(geometry);
        }
        return result;
    }

    /** Project only the already verified detached losses using the immutable native replay. */
    static CampaignDto projectedDesktopFog(CampaignDto source, CampaignDto personal, CampaignDto detached,
                                           CampaignDto replay, boolean pf2e) {
        var observed = HostCopyTransition.evaluate(personal, detached, source, pf2e);
        require(detachedFogDifferenceVerified(source, personal, detached, observed, pf2e));
        source = HostCopyFields.normalize(source);
        detached = HostCopyFields.normalize(detached);
        replay = HostCopyFields.normalize(replay);
        require(source.getId().equals(replay.getId()) && HostCopyFields.zoneIds(source).equals(HostCopyFields.zoneIds(replay))
                && HostCopyFields.tokenIds(source).equals(HostCopyFields.tokenIds(replay)));

        var projected = detached.toBuilder();
        var restoredReplay = replay.toBuilder();
        int projectedHistories = 0;
        for (int z = 0; z < source.getZonesCount(); z++) {
            var sourceZone = source.getZones(z);
            var replayZone = replay.getZones(z);
            var detachedZone = detached.getZones(z);
            var insertedKeys = new HashSet<String>();
            for (int t = 0; t < sourceZone.getTokensCount(); t++) {
                String oldKey = sourceZone.getTokens(t).getExposedAreaGuid();
                String replayKey = replayZone.getTokens(t).getExposedAreaGuid();
                String newKey = detachedZone.getTokens(t).getExposedAreaGuid();
                require(oldKey.equals(replayKey));
                var oldArea = sourceZone.getExposedAreaMetaMap().get(oldKey);
                if (!hasExposedArea(oldArea)) continue;
                var replayArea = replayZone.getExposedAreaMetaMap().get(replayKey);
                require(hasExposedArea(replayArea) && !oldKey.equals(newKey)
                        && !detachedZone.getExposedAreaMetaMap().containsKey(newKey) && insertedKeys.add(newKey));
                projected.getZonesBuilder(z).putExposedAreaMeta(newKey, replayArea);
                restoredReplay.getZonesBuilder(z).putExposedAreaMeta(replayKey, oldArea);
                projectedHistories++;
            }
        }
        // Reversing only the replayed history updates must restore the entire source DTO exactly.
        // This rejects extra/missing history records and any unrelated replay differences.
        require(projectedHistories == nonemptyExposureHistories(source) && restoredReplay.build().equals(source));
        var projection = projected.build();
        require(HostCopyTransition.activeHistoryDigest(projection).equals(HostCopyTransition.activeHistoryDigest(replay)));
        return projection;
    }

    /** Aggregate diagnostic evidence only. No campaign identity or history geometry is emitted. */
    private static void addDetachedFogCounts(JsonObject report, CampaignDto source, CampaignDto personal,
                                             CampaignDto detached) {
        int sourceNonemptyOrphans = 0;
        int detachedMissingNonemptyOrphans = 0;
        int missingReferencedHistories = 0;
        int activeSourceKeyCount = 0;
        var distinctActiveSourceKeys = new HashSet<String>();
        for (int z = 0; z < source.getZonesCount(); z++) {
            var sourceZone = source.getZones(z);
            var personalZone = personal.getZones(z);
            var detachedZone = detached.getZones(z);
            var sourceAreas = sourceZone.getExposedAreaMetaMap();
            var personalAreas = personalZone.getExposedAreaMetaMap();
            var detachedAreas = detachedZone.getExposedAreaMetaMap();
            var sourceTokenKeys = new HashSet<String>();
            for (int t = 0; t < sourceZone.getTokensCount(); t++) {
                String sourceGuid = sourceZone.getTokens(t).getExposedAreaGuid();
                String oldGuid = personalZone.getTokens(t).getExposedAreaGuid();
                String newGuid = detachedZone.getTokens(t).getExposedAreaGuid();
                sourceTokenKeys.add(sourceGuid);
                if (hasExposedArea(sourceAreas.get(sourceGuid))) {
                    activeSourceKeyCount++;
                    distinctActiveSourceKeys.add(sourceGuid);
                }
                if (hasExposedArea(personalAreas.get(oldGuid)) && !hasExposedArea(detachedAreas.get(newGuid)))
                    missingReferencedHistories++;
            }
            for (String key : sourceAreas.keySet()) {
                if (!sourceTokenKeys.contains(key) && hasExposedArea(sourceAreas.get(key))) {
                    sourceNonemptyOrphans++;
                    if (!detachedAreas.containsKey(key)) detachedMissingNonemptyOrphans++;
                }
            }
        }
        report.addProperty("sourceNonemptyOrphanHistories", sourceNonemptyOrphans);
        report.addProperty("detachedMissingNonemptyOrphanHistories", detachedMissingNonemptyOrphans);
        report.addProperty("detachedMissingReferencedHistories", missingReferencedHistories);
        report.addProperty("sourceActiveDistinctKeys", distinctActiveSourceKeys.size());
        report.addProperty("sourceActiveKeyReferences", activeSourceKeyCount);
    }

    /** Detached native construction can lose token histories; an actual host must preserve them. */
    static boolean detachedFogDifferenceVerified(CampaignDto source, CampaignDto personal, CampaignDto detached,
                                                 HostCopyTransition.Result policy, boolean pf2e) {
        if (policy.accepted() || !policy.campaignIdentityPreserved() || !policy.zoneIdentityOrderPreserved()
                || !policy.tokenIdentitiesPreserved() || !policy.currentCoordinatesPreserved()
                || !policy.initiativePreserved() || !policy.unexpectedFieldPaths().isEmpty()
                || !policy.semanticFailures().equals(Set.of(FOG_HISTORY_KEYS))
                || !policy.differences().containsKey(FOG_HISTORY_KEYS)) return false;

        // Normalize only token-map iteration, matching the strict host comparison.
        source = HostCopyFields.normalize(source);
        personal = HostCopyFields.normalize(personal);
        detached = HostCopyFields.normalize(detached);
        boolean verifiedOrphans = HostCopyTransition.verifiedOrphanOmission(source, personal, detached, pf2e);
        int lostHistories = 0;
        for (int z = 0; z < source.getZonesCount(); z++) {
            var sourceZone = source.getZones(z);
            var personalZone = personal.getZones(z);
            var detachedZone = detached.getZones(z);
            var sourceAreas = sourceZone.getExposedAreaMetaMap();
            var personalAreas = personalZone.getExposedAreaMetaMap();
            var detachedAreas = detachedZone.getExposedAreaMetaMap();
            if (!sourceAreas.keySet().equals(personalAreas.keySet())) return false;

            var oldTokenKeys = new HashSet<String>();
            var newTokenKeys = new HashSet<String>();
            for (int t = 0; t < sourceZone.getTokensCount(); t++) {
                String sourceGuid = sourceZone.getTokens(t).getExposedAreaGuid();
                String oldGuid = personalZone.getTokens(t).getExposedAreaGuid();
                String newGuid = detachedZone.getTokens(t).getExposedAreaGuid();
                if (!sourceGuid.equals(oldGuid)) return false;
                oldTokenKeys.add(oldGuid);
                newTokenKeys.add(newGuid);
                var oldHistory = personalAreas.get(oldGuid);
                var newHistory = detachedAreas.get(newGuid);
                if (hasExposedArea(oldHistory)) {
                    if (oldGuid.equals(newGuid) || hasExposedArea(newHistory)) return false;
                    lostHistories++;
                } else if (hasExposedArea(newHistory)) {
                    return false;
                }
            }

            // The corresponding token histories must survive the exact native personal DTO round trip.
            // Unassociated histories retain exact content unless the shared policy verifies the
            // approved source aggregate, personal round trip and omission of the specific keys.
            for (String key : personalAreas.keySet()) {
                if (oldTokenKeys.contains(key)) {
                    if (!personalRoundTrip(sourceAreas.get(key), personalAreas.get(key))) return false;
                } else if (verifiedOrphans && hasExposedArea(sourceAreas.get(key))
                        && hasExposedArea(personalAreas.get(key)) && !detachedAreas.containsKey(key)) {
                    // The shared policy validated this exact admitted omission as part of the aggregate.
                    continue;
                } else if (!sameOrphanArea(sourceAreas.get(key), personalAreas.get(key))
                        || !sameOrphanArea(personalAreas.get(key), detachedAreas.get(key))) return false;
            }
            for (String key : detachedAreas.keySet()) {
                if (!newTokenKeys.contains(key)
                        && (oldTokenKeys.contains(key) || !personalAreas.containsKey(key))) return false;
            }
        }
        // Counts are pinned to the two explicitly admitted, resaved fixtures.
        return lostHistories == (pf2e ? 3 : 1);
    }

    private static boolean personalRoundTrip(AreaDto source, AreaDto personal) {
        return hasExposedArea(source) == hasExposedArea(personal)
                && (Objects.equals(source, personal)
                || Mapper.map(new Area(Mapper.map(source))).equals(personal));
    }

    private static boolean hasExposedArea(AreaDto area) {
        // Native Area DTOs serialize a truly empty area without path segments.
        return area != null && area.getPath().getSegmentsCount() != 0;
    }

    private static boolean sameOrphanArea(AreaDto oldHistory, AreaDto newHistory) {
        return Objects.equals(oldHistory, newHistory)
                || (!hasExposedArea(oldHistory) && !hasExposedArea(newHistory));
    }

    private static int nonemptyExposureHistories(CampaignDto campaign) {
        int count = 0;
        for (var zone : campaign.getZonesList()) {
            for (var token : zone.getTokensList()) {
                var history = zone.getExposedAreaMetaMap().get(token.getExposedAreaGuid());
                if (hasExposedArea(history)) count++;
            }
        }
        return count;
    }

    private static JsonObject result(String outcome) {
        var result = new JsonObject();
        result.addProperty("outcome", outcome);
        result.addProperty("stage", stage);
        result.addProperty("scope", "native-campaign-constructor-comparison");
        addRecorderCounts(result);
        return result;
    }

    private static void addRecorderCounts(JsonObject result) {
        var recorder = activeRecorder;
        result.addProperty("constructorUpdatesDiscarded", recorder == null ? 0 : recorder.constructorUpdates());
        result.addProperty("fixtureOutboundAttempts", recorder == null ? 0 : recorder.unexpectedAttempts());
    }

    /** Testable classification of the exact pinned native Zone-copy call chain. */
    static boolean constructorUpdate(Method method, Object[] arguments, boolean edt, String phase,
                                     StackTraceElement[] stack) {
        if (!edt || !"multiplayer-copy".equals(phase)
                || method == null || stack == null || stack.length < 10
                || method.getDeclaringClass() != ServerCommand.class || !method.getName().equals("updateInitiative")
                || !java.util.Arrays.equals(method.getParameterTypes(), new Class<?>[]{InitiativeList.class, Boolean.class})
                || arguments == null || arguments.length != 2 || arguments[0] == null
                || arguments[0].getClass() != InitiativeList.class || arguments[1] != null) {
            return false;
        }
        // The immediate command proxy caller must be the pinned native update path.
        // Merely finding a Zone constructor somewhere deeper in the stack could also
        // match a reentrant callback issuing an unrelated command.
        if (!frame(stack[0], Thread.class, "getStackTrace", -1)
                || !stack[1].getClassName().equals(CopyRecorder.class.getName())
                || !stack[2].getClassName().startsWith("jdk.proxy")
                || !stack[2].getMethodName().equals("updateInitiative")
                || !frame(stack[3], InitiativeList.class, "updateServer", 598)
                || !frame(stack[4], InitiativeList.class, "finishUnitOfWork", 424)
                || !frame(stack[5], InitiativeList.class, "finishUnitOfWork", 404)
                || !frame(stack[8], Campaign.class, "<init>", 181)
                || !frame(stack[9], HostCopyCheck.class, "compare", -1)) {
            return false;
        }
        // Only the three setters after Zone's copy constructor assigns the new zone.
        return switch (stack[6].getMethodName()) {
            case "setCurrent" -> frame(stack[6], InitiativeList.class, "setCurrent", 284)
                    && frame(stack[7], Zone.class, "<init>", 669);
            case "setRound" -> frame(stack[6], InitiativeList.class, "setRound", 353)
                    && frame(stack[7], Zone.class, "<init>", 670);
            case "setHideNPC" -> frame(stack[6], InitiativeList.class, "setHideNPC", 642)
                    && frame(stack[7], Zone.class, "<init>", 671);
            default -> false;
        };
    }

    private static boolean frame(StackTraceElement frame, Class<?> type, String method, int line) {
        return frame.getClassName().equals(type.getName()) && frame.getMethodName().equals(method)
                && (line < 0 || frame.getLineNumber() == line);
    }

    /** No delegate, socket or retained arguments. Only constructor initiative updates are discarded. */
    static final class CopyRecorder {
        private final AtomicInteger discarded = new AtomicInteger();
        private final AtomicInteger unexpected = new AtomicInteger();

        int constructorUpdates() { return discarded.get(); }
        int unexpectedAttempts() { return unexpected.get(); }

        private Object reject() {
            unexpected.incrementAndGet();
            throw new IllegalStateException("Unexpected offline copy command or frame");
        }

        ServerCommand commands() {
            return (ServerCommand) Proxy.newProxyInstance(ServerCommand.class.getClassLoader(),
                    new Class<?>[]{ServerCommand.class}, (proxy, method, args) -> {
                        if (constructorUpdate(method, args, EventQueue.isDispatchThread(), stage,
                                Thread.currentThread().getStackTrace())) {
                            discarded.incrementAndGet();
                            return null;
                        }
                        return reject();
                    });
        }

        Connection transport() {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getId" -> "offline-host-copy";
                        case "isAlive" -> false;
                        case "getError", "close", "addMessageHandler", "removeMessageHandler",
                                "addDisconnectHandler", "removeDisconnectHandler",
                                "addActivityListener", "removeActivityListener" -> null;
                        default -> reject();
                    });
        }
    }

    private static final class CopyFixtureClient extends MapToolClient {
        private final ServerCommand commands;

        CopyFixtureClient(CopyRecorder recorder) throws java.security.GeneralSecurityException {
            super(new LocalPlayer("offline-host-copy", "fixture"), recorder.transport());
            commands = recorder.commands();
        }

        @Override public ServerCommand getServerCommand() { return commands; }
    }

    private static synchronized boolean writeReport(Path report, JsonObject result) {
        if (reportWritten) return false;
        try {
            Files.writeString(report, result + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            reportWritten = true;
            return true;
        } catch (Exception error) {
            return false;
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Offline host-copy diagnostic rejected");
    }
}
