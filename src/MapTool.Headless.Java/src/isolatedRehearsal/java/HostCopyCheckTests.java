// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Rectangle2D;
import java.lang.reflect.Method;
import java.util.List;
import net.rptools.maptool.model.Campaign;
import net.rptools.maptool.model.InitiativeList;
import net.rptools.maptool.model.Zone;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.ServerCommand;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.ZoneDto;
import net.rptools.maptool.server.proto.drawing.AreaDto;

/** Synthetic checks of the narrow constructor-command gate and nontransmitting proxies. */
public final class HostCopyCheckTests {
    private HostCopyCheckTests() {}

    public static void main(String[] args) throws Exception {
        IsolatedNetworkGuard.requireMode("offline");
        Method update = ServerCommand.class.getMethod("updateInitiative", InitiativeList.class, Boolean.class);
        var list = new InitiativeList(null);
        Object[] command = {list, null};
        var current = stack("setCurrent", 284, 669);
        check(allowed(update, command, current), "current setter");
        check(allowed(update, command, stack("setRound", 353, 670)), "round setter");
        check(allowed(update, command, stack("setHideNPC", 642, 671)), "hide NPC setter");
        check(!HostCopyCheck.constructorUpdate(update, command, false, "multiplayer-copy", current), "off EDT");
        check(!HostCopyCheck.constructorUpdate(update, command, true, "personal-copy", current), "wrong phase");
        check(!allowed(ServerCommand.class.getMethod("removeAllAddOnLibraries"), command, current), "wrong command");
        check(!allowed(update, new Object[]{list, Boolean.FALSE}, current), "owner permission argument");
        check(!allowed(update, new Object[]{null, null}, current), "missing native list");
        check(!allowed(update, new Object[]{new Object(), null}, current), "wrong list type");
        check(!allowed(update, new Object[]{list}, current), "wrong arity");
        check(!allowed(update, command, stack("setCurrent", 284, 670)), "wrong Zone call site");
        check(!allowed(update, command, stack("setRound", 284, 670)), "wrong initiative call site");
        check(!allowed(update, command, stack("nextInitiative", 284, 669)), "gameplay setter");

        var wrongCaller = current.clone();
        wrongCaller[3] = frame(HostCopyCheckTests.class, "unrelated", 598);
        check(!allowed(update, command, wrongCaller), "unrelated immediate caller");
        var shifted = new StackTraceElement[current.length + 1];
        System.arraycopy(current, 0, shifted, 0, 3);
        shifted[3] = frame(HostCopyCheckTests.class, "reentrant", 1);
        System.arraycopy(current, 3, shifted, 4, current.length - 3);
        check(!allowed(update, command, shifted), "reentrant callback above native update chain");
        var wrongConstructor = current.clone();
        wrongConstructor[8] = frame(Campaign.class, "<init>", 182);
        check(!allowed(update, command, wrongConstructor), "wrong campaign copy call site");
        var wrongOrigin = current.clone();
        wrongOrigin[9] = frame(HostCopyCheckTests.class, "compare", 1);
        check(!allowed(update, command, wrongOrigin), "wrong copy origin");
        check(!allowed(update, command, new StackTraceElement[0]), "missing stack");

        var recorder = new HostCopyCheck.CopyRecorder();
        var commands = recorder.commands();
        expectRejection(() -> commands.updateInitiative(list, null));
        expectRejection(commands::removeAllAddOnLibraries);
        var transport = recorder.transport();
        check(!transport.isAlive(), "transport is never alive");
        expectRejection(() -> transport.sendMessage(new byte[0]));
        transport.close();
        check(recorder.unexpectedAttempts() == 3 && recorder.constructorUpdates() == 0,
                "only unexpected activity counted by actual rejected proxy calls");

        detachedFogTests();
        nativeFogUnionTests();
        fogGeometryMeasurementTests();
        projectedDesktopFogTests();
        System.out.println("HOST_COPY_CHECK_TESTS_OK");
    }

    private static void fogGeometryMeasurementTests() {
        var before = new Area(new Rectangle2D.Double(100_000, 200_000, 10, 10));
        var after = new Area(new Rectangle2D.Double(100_001, 200_000, 10, 10));
        var shifted = FogGeometryDiagnostics.compare(before, after);
        check(!shifted.get("nativeEquals").getAsBoolean()
                        && shifted.get("sourceApproximatePixelsSquared").getAsDouble() == 100
                        && shifted.getAsJsonObject("added").get("approximatePixelsSquared").getAsDouble() == 10
                        && shifted.getAsJsonObject("removed").get("approximatePixelsSquared").getAsDouble() == 10,
                "equal-size movement reports added and removed geometry separately");
        var withHole = new Area(before);
        withHole.subtract(new Area(new Rectangle2D.Double(100_003, 200_003, 4, 4)));
        var hole = FogGeometryDiagnostics.compare(before, withHole);
        check(hole.get("targetApproximatePixelsSquared").getAsDouble() == 84
                        && hole.getAsJsonObject("added").get("empty").getAsBoolean()
                        && hole.getAsJsonObject("removed").get("approximatePixelsSquared").getAsDouble() == 16,
                "hole winding contributes negative area and reports only removals");
        var identical = FogGeometryDiagnostics.compare(before, new Area(before));
        check(identical.get("nativeEquals").getAsBoolean()
                        && identical.getAsJsonObject("added").get("empty").getAsBoolean()
                        && identical.getAsJsonObject("removed").get("empty").getAsBoolean(),
                "identical geometry has no differences");
    }

    private static void nativeFogUnionTests() {
        var firstArea = new Area(new Rectangle2D.Double(10, 14, 20, 25));
        var secondArea = new Area(new Ellipse2D.Double(10.125, 12.375, 17.25, 30.875));
        secondArea.subtract(new Area(new Rectangle2D.Double(15.625, 7.25, 20, 18.125)));
        var firstSourceDto = Mapper.map(firstArea);
        var secondSourceDto = Mapper.map(secondArea);
        var source = fogCopies(2, firstSourceDto).personal();
        var zone = source.getZones(0).toBuilder();
        String firstKey = zone.getTokens(0).getExposedAreaGuid();
        String secondKey = zone.getTokens(1).getExposedAreaGuid();
        zone.putExposedAreaMeta(secondKey, secondSourceDto);
        // An empty referenced history is not counted or supplied to the native union diagnostic.
        String emptyKey = "0000000000000000000000000000FFFF";
        zone.addTokens(TokenDto.newBuilder().setId("empty-synthetic-token").setExposedAreaGuid(emptyKey))
                .putExposedAreaMeta(emptyKey, Mapper.map(new Area()));
        source = source.toBuilder().setZones(0, zone).build();

        var histories = List.of(new HostCopyCheck.NativeHistory(0, firstKey, firstArea),
                new HostCopyCheck.NativeHistory(0, secondKey, secondArea));
        var replay = HostCopyCheck.nativeFogUnion(source, histories);
        var report = replay.evidence();
        var firstLeg = source.toBuilder();
        var secondLeg = source.toBuilder();
        int changedFirst = 0;
        int changedSecond = 0;
        int geometryFirst = 0;
        int geometrySecond = 0;
        long sourceSegmentsFirst = 0;
        long targetSegmentsFirst = 0;
        long sourceSegmentsSecond = 0;
        long targetSegmentsSecond = 0;
        for (var history : histories) {
            var nativeBefore = new Area(history.area());
            var nativeFirst = new Area();
            nativeFirst.add(new Area(nativeBefore));
            var nativeSecond = new Area();
            nativeSecond.add(new Area(nativeFirst));
            var beforeDto = Mapper.map(nativeBefore);
            var firstDto = Mapper.map(nativeFirst);
            var secondDto = Mapper.map(nativeSecond);
            if (!beforeDto.equals(firstDto)) {
                changedFirst++;
                sourceSegmentsFirst += beforeDto.getPath().getSegmentsCount();
                targetSegmentsFirst += firstDto.getPath().getSegmentsCount();
            }
            if (!beforeDto.equals(secondDto)) {
                changedSecond++;
                sourceSegmentsSecond += beforeDto.getPath().getSegmentsCount();
                targetSegmentsSecond += secondDto.getPath().getSegmentsCount();
            }
            if (!nativeBefore.equals(nativeFirst)) geometryFirst++;
            if (!nativeBefore.equals(nativeSecond)) geometrySecond++;
            firstLeg.getZonesBuilder(0).putExposedAreaMeta(history.key(), firstDto);
            secondLeg.getZonesBuilder(0).putExposedAreaMeta(history.key(), secondDto);
        }
        check(report.get("referencedHistoryCount").getAsInt() == 2
                && report.get("firstUnionDtoChanges").getAsInt() == changedFirst
                && report.get("secondUnionDtoChanges").getAsInt() == changedSecond
                && report.get("firstUnionGeometryChanges").getAsInt() == geometryFirst
                && report.get("secondUnionGeometryChanges").getAsInt() == geometrySecond
                && report.get("firstUnionChangedSourceSegments").getAsLong() == sourceSegmentsFirst
                && report.get("firstUnionChangedTargetSegments").getAsLong() == targetSegmentsFirst
                && report.get("secondUnionChangedSourceSegments").getAsLong() == sourceSegmentsSecond
                && report.get("secondUnionChangedTargetSegments").getAsLong() == targetSegmentsSecond,
                "native union comparison on rectilinear and curved native histories");
        check(report.get("sourceActiveDigest").getAsString().equals(HostCopyTransition.activeHistoryDigest(source))
                && report.get("firstUnionActiveDigest").getAsString().equals(HostCopyTransition.activeHistoryDigest(firstLeg.build()))
                && report.get("secondUnionActiveDigest").getAsString().equals(HostCopyTransition.activeHistoryDigest(secondLeg.build()))
                && replay.secondUnion().equals(secondLeg.build()),
                "each leg's active digest uses native results with the original token association");
        check(firstSourceDto.equals(Mapper.map(firstArea)) && secondSourceDto.equals(Mapper.map(secondArea))
                && source.getZones(0).getExposedAreaMetaMap().get(firstKey).equals(firstSourceDto)
                && source.getZones(0).getExposedAreaMetaMap().get(secondKey).equals(secondSourceDto)
                && !report.toString().contains("synthetic-token") && !report.toString().contains(firstKey),
                "source native and DTO values unchanged, report has no identities");
        var finalSource = source;
        expectRejection(() -> HostCopyCheck.nativeFogUnion(finalSource, List.of(histories.getFirst())));
        expectRejection(() -> HostCopyCheck.nativeFogUnion(finalSource, List.of(histories.getFirst(), histories.getFirst())));
        expectRejection(() -> HostCopyCheck.nativeFogUnion(finalSource, List.of(histories.getFirst(),
                new HostCopyCheck.NativeHistory(0, secondKey, firstArea))));
    }

    private static void projectedDesktopFogTests() {
        var nativeArea = new Area(new Rectangle2D.Double(1, 2, 30, 40));
        var area = Mapper.map(nativeArea);
        var basic = fogCopies(1, area);
        var source = basic.personal();
        var detached = basic.detached();
        var sourceZone = source.getZones(0);
        var detachedZone = detached.getZones(0);
        String originalKey = sourceZone.getTokens(0).getExposedAreaGuid();
        String projectedKey = detachedZone.getTokens(0).getExposedAreaGuid();
        String extraKey = "0000000000000000000000000000FFFF";
        var replay = HostCopyCheck.nativeFogUnion(source,
                List.of(new HostCopyCheck.NativeHistory(0, originalKey, nativeArea))).secondUnion();
        var originalDetachedPolicy = HostCopyTransition.evaluate(source, detached, source, false);
        check(!originalDetachedPolicy.accepted() && !detachedZone.getExposedAreaMetaMap().containsKey(projectedKey),
                "detached DTO lacks the active history and remains rejected");
        var projected = HostCopyCheck.projectedDesktopFog(source, source, detached, replay, false);
        check(HostCopyTransition.evaluate(source, projected, source, false).accepted()
                && projected.getZones(0).getExposedAreaMetaMap().get(projectedKey).equals(area)
                && HostCopyTransition.activeHistoryDigest(projected).equals(HostCopyTransition.activeHistoryDigest(replay)),
                "projected ordinary native geometry passes the actual host policy under the regenerated key");
        check(!detachedZone.getExposedAreaMetaMap().containsKey(projectedKey)
                && !HostCopyTransition.evaluate(source, detached, source, false).accepted(),
                "projection never changes detached result or its original policy");

        expectRejection(() -> HostCopyCheck.projectedDesktopFog(source, source, detached,
                replay.toBuilder().setId("other-campaign").build(), false));
        expectRejection(() -> HostCopyCheck.projectedDesktopFog(source, source, detached,
                replay.toBuilder().setZones(0, replay.getZones(0).toBuilder().setId("other-zone")).build(), false));
        expectRejection(() -> HostCopyCheck.projectedDesktopFog(source, source, detached,
                replay.toBuilder().setZones(0, replay.getZones(0).toBuilder().setTokens(0,
                        replay.getZones(0).getTokens(0).toBuilder().setId("other-token"))).build(), false));
        expectRejection(() -> HostCopyCheck.projectedDesktopFog(source, source, detached,
                replay.toBuilder().setZones(0, replay.getZones(0).toBuilder().setTokens(0,
                        replay.getZones(0).getTokens(0).toBuilder().setX(9))).build(), false));
        expectRejection(() -> HostCopyCheck.projectedDesktopFog(source, source, detached,
                replay.toBuilder().setZones(0, replay.getZones(0).toBuilder().removeExposedAreaMeta(originalKey)).build(), false));
        expectRejection(() -> HostCopyCheck.projectedDesktopFog(source, source, detached,
                replay.toBuilder().setZones(0, replay.getZones(0).toBuilder().putExposedAreaMeta(extraKey, area)).build(), false));
        expectRejection(() -> HostCopyCheck.projectedDesktopFog(source, source, detached,
                replay.toBuilder().setZones(0, replay.getZones(0).toBuilder()
                        .putExposedAreaMeta(extraKey, AreaDto.getDefaultInstance())).build(), false));
        var retained = detached.toBuilder().setZones(0, detachedZone.toBuilder()
                .putExposedAreaMeta(projectedKey, area)).build();
        expectRejection(() -> HostCopyCheck.projectedDesktopFog(source, source, retained, replay, false));
        var retainedEmpty = detached.toBuilder().setZones(0, detachedZone.toBuilder()
                .putExposedAreaMeta(projectedKey, AreaDto.getDefaultInstance())).build();
        expectRejection(() -> HostCopyCheck.projectedDesktopFog(source, source, retainedEmpty, replay, false));
        var changedIdentity = detached.toBuilder().setZones(0, detachedZone.toBuilder().setTokens(0,
                detachedZone.getTokens(0).toBuilder().setId("other-token"))).build();
        expectRejection(() -> HostCopyCheck.projectedDesktopFog(source, source, changedIdentity, replay, false));
    }

    private static void detachedFogTests() {
        var area = Mapper.map(new Area(new Rectangle2D.Double(10, 10, 20, 20)));
        var otherArea = Mapper.map(new Area(new Rectangle2D.Double(10, 10, 30, 30)));
        var basic = fogCopies(1, area);
        var pf2e = fogCopies(3, area);
        check(detachedFog(basic.personal(), basic.personal(), basic.detached(), false), "one known basic history absent");
        check(detachedFog(pf2e.personal(), pf2e.personal(), pf2e.detached(), true), "three known PF2E histories absent");
        check(!detachedFog(basic.personal(), basic.personal(), basic.detached(), true), "wrong PF2E history count");
        check(!detachedFog(pf2e.personal(), pf2e.personal(), pf2e.detached(), false), "wrong basic history count");
        check(!detachedFog(basic.personal(), basic.personal(), basic.personal(), false), "no history loss is ordinary strict success");

        var personalZone = basic.personal().getZones(0);
        var detachedZone = basic.detached().getZones(0);
        String oldGuid = personalZone.getTokens(0).getExposedAreaGuid();
        String newGuid = detachedZone.getTokens(0).getExposedAreaGuid();
        String extraGuid = "0000000000000000000000000000FFFF";
        var empty = AreaDto.getDefaultInstance();

        var emptyRekey = basic.detached().toBuilder().setZones(0, detachedZone.toBuilder()
                .putExposedAreaMeta(newGuid, empty)).build();
        check(detachedFog(basic.personal(), basic.personal(), emptyRekey, false), "empty rekeyed history matches bounded loss");
        var changedHistory = basic.detached().toBuilder().setZones(0, detachedZone.toBuilder()
                .putExposedAreaMeta(newGuid, otherArea)).build();
        check(!detachedFog(basic.personal(), basic.personal(), changedHistory, false), "changed nonempty geometry is unexpected");
        var retained = basic.detached().toBuilder().setZones(0, detachedZone.toBuilder()
                .putExposedAreaMeta(newGuid, area)).build();
        check(!detachedFog(basic.personal(), basic.personal(), retained, false), "actual retained history is not detached loss");

        var extraHistory = basic.detached().toBuilder().setZones(0, detachedZone.toBuilder()
                .putExposedAreaMeta(extraGuid, area)).build();
        check(!detachedFog(basic.personal(), basic.personal(), extraHistory, false), "unassociated new nonempty history");
        var extraEmpty = basic.detached().toBuilder().setZones(0, detachedZone.toBuilder()
                .putExposedAreaMeta(extraGuid, empty)).build();
        check(!detachedFog(basic.personal(), basic.personal(), extraEmpty, false), "unassociated new empty history");
        var retainedOld = basic.detached().toBuilder().setZones(0, detachedZone.toBuilder()
                .putExposedAreaMeta(oldGuid, area)).build();
        check(!detachedFog(basic.personal(), basic.personal(), retainedOld, false), "stale associated history under old key");

        var orphanPersonal = basic.personal().toBuilder().setZones(0, personalZone.toBuilder()
                .putExposedAreaMeta(extraGuid, area)).build();
        check(!detachedFog(orphanPersonal, orphanPersonal, basic.detached(), false), "nonempty orphan history lost");
        check(!HostCopyTransition.verifiedOrphanOmission(orphanPersonal, orphanPersonal, basic.detached(), false),
                "unapproved basic orphan digest rejected despite matching count");
        String syntheticOrphanDigest = HostCopyTransition.orphanDigest(orphanPersonal);
        check(syntheticOrphanDigest.matches("[0-9a-f]{64}")
                && syntheticOrphanDigest.equals(HostCopyTransition.orphanDigest(orphanPersonal))
                && !syntheticOrphanDigest.equals(HostCopyTransition.orphanDigest(basic.personal())),
                "aggregate orphan digest is deterministic and includes orphaned history");
        var orphanPreserved = basic.detached().toBuilder().setZones(0, detachedZone.toBuilder()
                .putExposedAreaMeta(extraGuid, area)).build();
        check(detachedFog(orphanPersonal, orphanPersonal, orphanPreserved, false), "nonempty orphan history preserved precisely");
        var pf2eZoneWithOrphans = pf2e.personal().getZones(0).toBuilder();
        for (int i = 1; i <= 4; i++) {
            pf2eZoneWithOrphans.putExposedAreaMeta(String.format("%032X", 1000 + i), area);
        }
        var pf2eOrphans = pf2e.personal().toBuilder().setZones(0, pf2eZoneWithOrphans).build();
        check(!HostCopyTransition.verifiedOrphanOmission(pf2eOrphans, pf2eOrphans, pf2e.detached(), true)
                && !detachedFog(pf2eOrphans, pf2eOrphans, pf2e.detached(), true),
                "unapproved PF2E orphan digest rejected despite matching count");
        var emptyOrphan = basic.personal().toBuilder().setZones(0, personalZone.toBuilder()
                .putExposedAreaMeta(extraGuid, empty)).build();
        check(detachedFog(emptyOrphan, emptyOrphan, basic.detached(), false), "empty orphan history may be discarded by native copy");
        check(!detachedFog(emptyOrphan, basic.personal(), basic.detached(), false), "source to personal map keys differ");
        var differentSource = basic.personal().toBuilder().setZones(0, personalZone.toBuilder()
                .putExposedAreaMeta(oldGuid, otherArea)).build();
        check(!detachedFog(differentSource, basic.personal(), basic.detached(), false), "source to personal history differs");
        var sourceGuidChanged = basic.personal().toBuilder().setZones(0, personalZone.toBuilder()
                .setTokens(0, personalZone.getTokens(0).toBuilder().setExposedAreaGuid(extraGuid))).build();
        check(!detachedFog(sourceGuidChanged, basic.personal(), basic.detached(), false), "source to personal token history key differs");

        var moved = basic.detached().toBuilder().setZones(0, detachedZone.toBuilder()
                .setTokens(0, detachedZone.getTokens(0).toBuilder().setX(9))).build();
        check(!detachedFog(basic.personal(), basic.personal(), moved, false), "unrelated current coordinates also changed");
        var changedGlobal = basic.detached().toBuilder().setZones(0, detachedZone.toBuilder().setExposedArea(area)).build();
        check(!detachedFog(basic.personal(), basic.personal(), changedGlobal, false), "global fog also changed");
    }

    private record FogCopies(CampaignDto personal, CampaignDto detached) {}

    private static FogCopies fogCopies(int count, AreaDto area) {
        var zone = ZoneDto.newBuilder().setId("synthetic-zone");
        var detached = ZoneDto.newBuilder().setId("synthetic-zone");
        for (int i = 1; i <= count; i++) {
            String oldGuid = String.format("%032X", i);
            String newGuid = String.format("%032X", 100 + i);
            var token = TokenDto.newBuilder().setId("synthetic-token-" + i).setExposedAreaGuid(oldGuid).build();
            zone.addTokens(token).putExposedAreaMeta(oldGuid, area);
            detached.addTokens(token.toBuilder().setExposedAreaGuid(newGuid));
        }
        return new FogCopies(CampaignDto.newBuilder().setId("synthetic-campaign").addZones(zone).build(),
                CampaignDto.newBuilder().setId("synthetic-campaign").addZones(detached).build());
    }

    private static boolean detachedFog(CampaignDto source, CampaignDto personal, CampaignDto detached, boolean pf2e) {
        var strict = HostCopyTransition.evaluate(personal, detached, source, pf2e);
        return HostCopyCheck.detachedFogDifferenceVerified(source, personal, detached, strict, pf2e);
    }

    private static boolean allowed(Method method, Object[] arguments, StackTraceElement[] stack) {
        return HostCopyCheck.constructorUpdate(method, arguments, true, "multiplayer-copy", stack);
    }

    private static StackTraceElement[] stack(String setter, int initiativeLine, int zoneLine) {
        return new StackTraceElement[]{
                frame(Thread.class, "getStackTrace", 1),
                frame(HostCopyCheck.CopyRecorder.class, "lambda$commands$0", 1),
                new StackTraceElement("jdk.proxy1.$Proxy0", "updateInitiative", null, -1),
                frame(InitiativeList.class, "updateServer", 598),
                frame(InitiativeList.class, "finishUnitOfWork", 424),
                frame(InitiativeList.class, "finishUnitOfWork", 404),
                frame(InitiativeList.class, setter, initiativeLine),
                frame(Zone.class, "<init>", zoneLine),
                frame(Campaign.class, "<init>", 181),
                frame(HostCopyCheck.class, "compare", 1)
        };
    }

    private static StackTraceElement frame(Class<?> type, String method, int line) {
        return new StackTraceElement(type.getName(), method, null, line);
    }

    private static void expectRejection(Runnable operation) {
        try {
            operation.run();
        } catch (IllegalStateException rejected) {
            return;
        }
        throw new AssertionError("Unexpected command or frame was allowed");
    }

    private static void check(boolean condition, String failure) {
        if (!condition) throw new AssertionError(failure);
    }
}
