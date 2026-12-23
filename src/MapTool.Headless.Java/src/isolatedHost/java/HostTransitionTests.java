// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.protobuf.BoolValue;
import com.google.protobuf.StringValue;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.util.Set;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.CampaignPropertiesDto;
import net.rptools.maptool.server.proto.InitiativeListDto;
import net.rptools.maptool.server.proto.MacroButtonPropertiesDto;
import net.rptools.maptool.server.proto.PathDto;
import net.rptools.maptool.server.proto.StatSheetPropertiesDto;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.TokenInitiativeDto;
import net.rptools.maptool.server.proto.TokenPropertyListDto;
import net.rptools.maptool.server.proto.ZoneDto;
import net.rptools.maptool.server.proto.drawing.AreaDto;
import net.rptools.maptool.server.proto.drawing.CloseSegment;
import net.rptools.maptool.server.proto.drawing.SegmentDto;

/** In-memory DTO policy tests. No runtime client, server, campaign archive or callback. */
public final class HostTransitionTests {
    private static final String OLD_FOG = "00000000000000000000000000000001";
    private static final String NEW_FOG = "00000000000000000000000000000002";
    private static final String OLD_MACRO = "00000000-0000-0000-0000-000000000001";
    private static final String NEW_MACRO = "00000000-0000-0000-0000-000000000002";

    private HostTransitionTests() {}

    public static void main(String[] args) {
        IsolatedNetworkGuard.requireMode("offline");
        var area = Mapper.map(new Area(new Rectangle2D.Double(0, 0, 10, 10)));
        var token = TokenDto.newBuilder().setId("token").setX(12).setY(3).setZ(1)
                .setWidth(30).setHeight(20).setLastX(1).setLastY(2).setLastPath(PathDto.getDefaultInstance())
                .setExposedAreaGuid(OLD_FOG).setNotes(StringValue.of("")).setGmName(StringValue.of(""))
                .setGmNotes(StringValue.of("")).build();
        var zone = ZoneDto.newBuilder().setId("zone").addTokens(token)
                .setInitiative(InitiativeListDto.newBuilder().setZoneId("zone").setCurrent(0).setRound(1)
                        .addTokens(TokenInitiativeDto.newBuilder().setTokenId("token")))
                .putExposedAreaMeta(OLD_FOG, area).setTopology(area).build();
        var base = CampaignDto.newBuilder().setId("campaign").setHasUsedFogToolbar(BoolValue.of(false))
                .setProperties(CampaignPropertiesDto.getDefaultInstance()).addZones(zone).build();
        var copiedToken = token.toBuilder().setExposedAreaGuid(NEW_FOG).setIsoWidth(30).setIsoHeight(20)
                .setLastX(0).setLastY(0).clearLastPath().clearNotes().clearGmName().clearGmNotes().build();
        var copiedZone = zone.toBuilder().setTokens(0, copiedToken).clearExposedAreaMeta().putExposedAreaMeta(NEW_FOG, area).build();
        var copied = base.toBuilder().clearHasUsedFogToolbar().setZones(0, copiedZone).build();
        check(evaluate(base, base, false).accepted(), "identical baseline");
        var baseline = evaluate(base, copied, false);
        check(baseline.accepted() && baseline.differences().size() == 11, "reviewed basic copy effects");

        reject(base, copied.toBuilder().setId("other").build(), false, "campaign identity");
        reject(base, replace(copied, copiedToken.toBuilder().setId("other").build()), false, "token identity");
        var moved = evaluate(base, replace(copied, copiedToken.toBuilder().setX(42).build()), false);
        check(!moved.accepted() && !moved.currentCoordinatesPreserved(), "current coordinates");
        var differentInitiative = copied.toBuilder().setZones(0, copiedZone.toBuilder()
                .setInitiative(copiedZone.getInitiative().toBuilder().setRound(2))).build();
        check(!evaluate(base, differentInitiative, false).initiativePreserved(), "initiative mutation");
        reject(base, replace(copied, copiedToken.toBuilder().setLastX(9).build()), false, "nonzero previous coordinate");
        reject(base, replace(copied, copiedToken.toBuilder().setIsoHeight(99).build()), false, "unexpected ISO dimension");
        reject(replace(base, token.toBuilder().setNotes(StringValue.of("synthetic note")).build()), copied, false,
                "nonempty note loss");
        reject(base, replace(copied, copiedToken.toBuilder().setExposedAreaGuid("invalid").build()), false, "invalid exposure id");
        var unreferencedOldKey = base.toBuilder().setZones(0, zone.toBuilder().putExposedAreaMeta(NEW_FOG,
                net.rptools.maptool.server.proto.drawing.AreaDto.getDefaultInstance())).build();
        reject(unreferencedOldKey, copied, false, "regenerated GUID reuses old unreferenced key");
        var changedHistory = copied.toBuilder().setZones(0, copiedZone.toBuilder().putExposedAreaMeta(NEW_FOG,
                Mapper.map(new Area(new Rectangle2D.Double(0, 0, 20, 10))))).build();
        reject(base, changedHistory, false, "changed exposure contents under rekey");

        var macro = MacroButtonPropertiesDto.newBuilder().setMacroId(OLD_MACRO).setIndex(1).setCommand("synthetic").build();
        var tokenWithMacro = token.toBuilder().putMacroProperties(1, macro).build();
        var copiedWithMacro = copiedToken.toBuilder().putMacroProperties(1, macro.toBuilder().setMacroId(NEW_MACRO).build())
                .putState("synthetic-inactive", TokenDto.State.newBuilder().setBoolValue(false).build()).build();
        var pfBefore = replace(base, tokenWithMacro).toBuilder().setMacroButtonLastIndex(3).setGmMacroButtonLastIndex(2).build();
        var pfAfter = replace(copied, copiedWithMacro);
        var pfSource = replace(pfBefore, tokenWithMacro.toBuilder()
                .putState("synthetic-inactive", TokenDto.State.newBuilder().setBoolValue(false).build()).build());
        check(HostCopyTransition.evaluate(pfBefore, pfAfter, pfSource, true).accepted(), "reviewed PF2E copy effects");
        check(!evaluate(pfBefore, pfAfter, true).accepted(), "false state addition missing from copy source");
        reject(pfBefore, pfAfter, pfSource, false, "PF2E-specific paths on basic fixture");
        reject(pfBefore, replace(pfAfter, copiedWithMacro.toBuilder()
                .putMacroProperties(1, macro.toBuilder().setMacroId(NEW_MACRO).setCommand("changed").build()).build()), pfSource, true,
                "macro content mutation");
        reject(pfBefore, replace(pfAfter, copiedWithMacro.toBuilder()
                .putMacroProperties(1, macro.toBuilder().setMacroId("invalid").build()).build()), pfSource, true,
                "invalid regenerated macro id");
        reject(pfBefore, replace(pfAfter, copiedWithMacro.toBuilder()
                .putState("synthetic-inactive", TokenDto.State.newBuilder().setBoolValue(true).build()).build()), pfSource, true,
                "new enabled state");
        reject(pfBefore, pfAfter.toBuilder().setMacroButtonLastIndex(4).build(), pfSource, true, "nonzero regenerated macro index");
        var withSheet = StatSheetPropertiesDto.newBuilder().setId("synthetic-sheet").build();
        var orphanSheet = pfAfter.toBuilder().setProperties(pfAfter.getProperties().toBuilder()
                .putTokenTypeStatSheet("obsolete-type", withSheet)).build();
        var orphanSource = pfSource.toBuilder().setProperties(orphanSheet.getProperties()).build();
        check(HostCopyTransition.evaluate(pfBefore, orphanSheet, orphanSource, true).accepted(), "retained dangling sheet mapping");
        reject(pfBefore, orphanSheet, pfSource, true, "sheet addition absent from copy source");
        var noProperties = pfSource.toBuilder().clearProperties().build();
        reject(pfBefore, orphanSheet, noProperties, true, "source properties absent");
        check(!noProperties.hasProperties(), "source properties remain absent");
        var alteredSource = orphanSource.toBuilder().setProperties(orphanSource.getProperties().toBuilder()
                .putTokenTypeStatSheet("obsolete-type", withSheet.toBuilder().setId("other-sheet").build())).build();
        reject(pfBefore, orphanSheet, alteredSource, true, "sheet addition differs from copy source");
        var knownType = pfBefore.getProperties().toBuilder().putTokenTypes("existing", TokenPropertyListDto.getDefaultInstance());
        var knownTypeWithSheet = knownType.clone().putTokenTypeStatSheet("existing", withSheet);
        reject(pfBefore.toBuilder().setProperties(knownType).build(), pfAfter.toBuilder().setProperties(knownTypeWithSheet).build(),
                pfSource.toBuilder().setProperties(knownTypeWithSheet).build(), true, "new sheet assignment for current type");

        var changedTopology = pfAfter.toBuilder().setZones(0, pfAfter.getZones(0).toBuilder()
                .setTopology(Mapper.map(new Area(new Rectangle2D.Double(0, 0, 20, 10))))).build();
        check(HostCopyTransition.evaluate(pfBefore, changedTopology, pfSource, true).semanticFailures()
                .contains("campaign.zones[].topology"), "changed geometry rejected despite reviewed path names");

        // Native Mapper reconstructs a float-backed GeneralPath, while the multiplayer
        // constructor copies/clones the original native Area. Verify the exact relation
        // with synthetic non-float-representable coordinates, without an epsilon.
        var fractional = Mapper.map(new Area(new Rectangle2D.Double(0.1, 0.2, 0.3, 0.4)));
        var rounded = Mapper.map(Mapper.map(fractional));
        var globalFractional = Mapper.map(new Area(new Rectangle2D.Double(0, 0, 0.1, 0.2)));
        var globalRounded = Mapper.map(Mapper.map(globalFractional));
        check(!fractional.equals(rounded), "synthetic native round-trip changes representation");
        var geometrySource = base.toBuilder().setZones(0, zone.toBuilder().setTopology(fractional)
                .setTopologyTerrain(fractional).setExposedArea(globalFractional)).build();
        var geometryLoaded = geometrySource.toBuilder().setZones(0, geometrySource.getZones(0).toBuilder()
                .setTopology(rounded).setTopologyTerrain(rounded).setExposedArea(globalRounded)).build();
        var exactCopy = HostCopyTransition.evaluate(geometryLoaded, geometrySource, geometrySource, true);
        check(exactCopy.accepted() && !exactCopy.differences().isEmpty(), "exact native geometry round-trip");
        reject(geometryLoaded, geometryLoaded, geometrySource, true, "host geometry must match actual source even if baseline same");
        reject(base, geometrySource, geometrySource, true, "loaded geometry must be exact native round-trip");
        reject(geometryLoaded, geometrySource.toBuilder().setZones(0, geometrySource.getZones(0).toBuilder()
                .setTopology(area)).build(), geometrySource, true, "host topology changed from source");

        var fractionalHistorySource = base.toBuilder().setZones(0, zone.toBuilder()
                .putExposedAreaMeta(OLD_FOG, fractional)).build();
        var fractionalHistoryLoaded = fractionalHistorySource.toBuilder().setZones(0, fractionalHistorySource.getZones(0)
                .toBuilder().putExposedAreaMeta(OLD_FOG, rounded)).build();
        var fractionalHistoryHosted = fractionalHistorySource.toBuilder().setZones(0, fractionalHistorySource.getZones(0)
                .toBuilder().setTokens(0, token.toBuilder().setExposedAreaGuid(NEW_FOG)).clearExposedAreaMeta()
                .putExposedAreaMeta(NEW_FOG, fractional)).build();
        check(HostCopyTransition.evaluate(fractionalHistoryLoaded, fractionalHistoryHosted, fractionalHistorySource, true)
                .accepted(), "nonempty history exact source under regenerated key");
        var historyEvidence = HostCopyTransition.fogEvidence(fractionalHistorySource, fractionalHistoryLoaded,
                fractionalHistoryHosted, true);
        check(historyEvidence.get("identitiesAligned").getAsBoolean()
                && historyEvidence.get("sourceActiveCount").getAsInt() == 1
                && historyEvidence.get("personalActiveCount").getAsInt() == 1
                && historyEvidence.get("hostedActiveCount").getAsInt() == 1
                && historyEvidence.get("sourcePersonalAssociationMismatchCount").getAsInt() == 0
                && historyEvidence.get("sourceToPersonalChangedCount").getAsInt() == 1
                && historyEvidence.get("personalToHostedChangedCount").getAsInt() == 1
                && historyEvidence.get("sourceToHostedChangedCount").getAsInt() == 0
                && historyEvidence.get("personalExactRoundtripMatchCount").getAsInt() == 1
                && historyEvidence.get("activeHistoryPolicyFailureCount").getAsInt() == 0,
                "aligned fog evidence distinguishes native personal round-trip and exact hosted source");
        check(HostCopyTransition.activeHistoryDigest(fractionalHistorySource)
                .equals(HostCopyTransition.activeHistoryDigest(fractionalHistoryHosted))
                && !HostCopyTransition.activeHistoryDigest(fractionalHistorySource)
                .equals(HostCopyTransition.activeHistoryDigest(fractionalHistoryLoaded))
                && historyEvidence.get("hostedActiveDigest").getAsString()
                .equals(HostCopyTransition.activeHistoryDigest(fractionalHistoryHosted)),
                "active digest includes exact history bytes, excludes regenerated exposure GUID");
        check(!historyEvidence.toString().contains(OLD_FOG) && !historyEvidence.toString().contains(NEW_FOG),
                "fog evidence does not expose history identifiers");
        var staleDuplicate = fractionalHistoryHosted.toBuilder().setZones(0, fractionalHistoryHosted.getZones(0)
                .toBuilder().putExposedAreaMeta(OLD_FOG, fractional)).build();
        check(HostCopyTransition.fogEvidence(fractionalHistorySource, fractionalHistoryLoaded, staleDuplicate, true)
                .get("hostedStaleKeyCount").getAsInt() == 1, "diagnostic identifies stale duplicate");
        reject(fractionalHistoryLoaded, fractionalHistoryHosted.toBuilder().setZones(0, fractionalHistoryHosted.getZones(0)
                .toBuilder().putExposedAreaMeta(OLD_FOG, fractional)).build(), fractionalHistorySource, true,
                "stale duplicate history under old token key");
        reject(fractionalHistoryLoaded, fractionalHistoryHosted.toBuilder().setZones(0, fractionalHistoryHosted.getZones(0)
                .toBuilder().putExposedAreaMeta(NEW_FOG, rounded)).build(), fractionalHistorySource, true,
                "rounded history cannot replace original source history");
        reject(fractionalHistoryLoaded, fractionalHistoryHosted.toBuilder().setZones(0, fractionalHistoryHosted.getZones(0)
                .toBuilder().clearExposedAreaMeta()).build(), fractionalHistorySource, true, "source history lost by host");
        reject(fractionalHistoryLoaded.toBuilder().setZones(0, fractionalHistoryLoaded.getZones(0).toBuilder()
                .clearExposedAreaMeta()).build(), fractionalHistoryHosted, fractionalHistorySource, true,
                "source history absent from loaded personal server");
        var orphanNonemptySource = fractionalHistorySource.toBuilder().setZones(0, fractionalHistorySource.getZones(0)
                .toBuilder().putExposedAreaMeta("orphan", fractional)).build();
        var orphanNonemptyLoaded = fractionalHistoryLoaded.toBuilder().setZones(0, fractionalHistoryLoaded.getZones(0)
                .toBuilder().putExposedAreaMeta("orphan", rounded)).build();
        reject(orphanNonemptyLoaded, fractionalHistoryHosted, orphanNonemptySource, true,
                "unassociated source history lost");
        var syntheticOrphanDigest = HostCopyTransition.orphanDigest(orphanNonemptySource);
        check(syntheticOrphanDigest.matches("[0-9a-f]{64}"), "orphan evidence is a bounded digest");
        check(HostCopyTransition.verifiedOrphanOmission(orphanNonemptySource, orphanNonemptyLoaded,
                fractionalHistoryHosted, syntheticOrphanDigest, 1), "exact test-pinned orphan omission");
        var detachedHosted = fractionalHistoryHosted.toBuilder().setZones(0, fractionalHistoryHosted.getZones(0)
                .toBuilder().clearExposedAreaMeta()).build();
        check(HostCopyTransition.verifiedOrphanOmission(orphanNonemptySource, orphanNonemptyLoaded,
                detachedHosted, syntheticOrphanDigest, 1), "orphan evidence independent of referenced history retention");
        var omittedEvidence = HostCopyTransition.fogEvidence(orphanNonemptySource, orphanNonemptyLoaded,
                detachedHosted, false);
        check(omittedEvidence.get("sourceOrphanCount").getAsInt() == 1
                && omittedEvidence.get("personalOrphanCount").getAsInt() == 1
                && omittedEvidence.get("hostedOrphanCount").getAsInt() == 0
                && omittedEvidence.get("orphanCountMatches").getAsBoolean()
                && !omittedEvidence.get("orphanDigestMatches").getAsBoolean()
                && !omittedEvidence.get("orphanOmissionVerified").getAsBoolean()
                && omittedEvidence.get("orphanPersonalChangedCount").getAsInt() == 1
                && omittedEvidence.get("orphanPersonalRoundtripMismatchCount").getAsInt() == 0
                && omittedEvidence.get("personalToHostedMissingCount").getAsInt() == 1
                && omittedEvidence.get("sourceToHostedMissingCount").getAsInt() == 1
                && omittedEvidence.get("activeHistoryPolicyFailureCount").getAsInt() == 1,
                "orphan pins and active loss remain independently diagnosed");
        check(!HostCopyTransition.verifiedOrphanOmission(orphanNonemptySource, orphanNonemptyLoaded,
                fractionalHistoryHosted, syntheticOrphanDigest, 4), "wrong pinned orphan count");
        check(!HostCopyTransition.verifiedOrphanOmission(orphanNonemptySource, orphanNonemptyLoaded,
                fractionalHistoryHosted, "", 1), "unconfigured pin fails closed");
        check(!HostCopyTransition.verifiedOrphanOmission(orphanNonemptySource, orphanNonemptyLoaded,
                fractionalHistoryHosted, "0".repeat(64), 1), "wrong orphan digest");
        check(!HostCopyTransition.verifiedOrphanOmission(orphanNonemptySource, orphanNonemptyLoaded,
                fractionalHistoryHosted, false), "synthetic fixture cannot satisfy production digest pin");
        var missingPersonalOrphan = orphanNonemptyLoaded.toBuilder().setZones(0, orphanNonemptyLoaded.getZones(0)
                .toBuilder().removeExposedAreaMeta("orphan")).build();
        check(!HostCopyTransition.verifiedOrphanOmission(orphanNonemptySource, missingPersonalOrphan,
                fractionalHistoryHosted, syntheticOrphanDigest, 1), "orphan missing from personal baseline");
        var changedPersonalOrphan = orphanNonemptyLoaded.toBuilder().setZones(0, orphanNonemptyLoaded.getZones(0)
                .toBuilder().putExposedAreaMeta("orphan", area)).build();
        check(!HostCopyTransition.verifiedOrphanOmission(orphanNonemptySource, changedPersonalOrphan,
                fractionalHistoryHosted, syntheticOrphanDigest, 1), "unexpected personal history geometry");
        var retainedEmptyOrphan = fractionalHistoryHosted.toBuilder().setZones(0, fractionalHistoryHosted.getZones(0)
                .toBuilder().putExposedAreaMeta("orphan", net.rptools.maptool.server.proto.drawing.AreaDto.getDefaultInstance())).build();
        check(!HostCopyTransition.verifiedOrphanOmission(orphanNonemptySource, orphanNonemptyLoaded,
                retainedEmptyOrphan, syntheticOrphanDigest, 1), "orphan key must be entirely absent on host");
        var reassociatedPersonal = orphanNonemptyLoaded.toBuilder().setZones(0, orphanNonemptyLoaded.getZones(0)
                .toBuilder().setTokens(0, token.toBuilder().setExposedAreaGuid("orphan"))).build();
        check(!HostCopyTransition.verifiedOrphanOmission(orphanNonemptySource, reassociatedPersonal,
                fractionalHistoryHosted, syntheticOrphanDigest, 1), "personal source association changed");
        var mappingEvidence = HostCopyTransition.fogEvidence(orphanNonemptySource, reassociatedPersonal,
                fractionalHistoryHosted, true);
        check(mappingEvidence.get("sourcePersonalAssociationMismatchCount").getAsInt() == 1
                && mappingEvidence.get("orphanPersonalMappedCount").getAsInt() == 1
                && mappingEvidence.get("personalUnexpectedOrphanCount").getAsInt() == 1,
                "diagnostic identifies changed source-personal association");
        var reassociatedHosted = fractionalHistoryHosted.toBuilder().setZones(0, fractionalHistoryHosted.getZones(0)
                .toBuilder().setTokens(0, token.toBuilder().setExposedAreaGuid("orphan"))).build();
        check(!HostCopyTransition.verifiedOrphanOmission(orphanNonemptySource, orphanNonemptyLoaded,
                reassociatedHosted, syntheticOrphanDigest, 1), "host reuses orphan key");
        var extraZone = ZoneDto.newBuilder().setId("reuse-zone").addTokens(token.toBuilder().setId("reuse-token")).build();
        var crossZoneSource = orphanNonemptySource.toBuilder().addZones(extraZone).build();
        var crossZonePersonal = orphanNonemptyLoaded.toBuilder().addZones(extraZone).build();
        var crossZoneHosted = fractionalHistoryHosted.toBuilder().addZones(extraZone.toBuilder()
                .setTokens(0, extraZone.getTokens(0).toBuilder().setExposedAreaGuid("orphan"))).build();
        check(!HostCopyTransition.verifiedOrphanOmission(crossZoneSource, crossZonePersonal,
                crossZoneHosted, HostCopyTransition.orphanDigest(crossZoneSource), 1), "host reuses orphan key in another zone");
        var unexpectedHostedOrphan = fractionalHistoryHosted.toBuilder().setZones(0, fractionalHistoryHosted.getZones(0)
                .toBuilder().putExposedAreaMeta("new-orphan", area)).build();
        check(!HostCopyTransition.verifiedOrphanOmission(orphanNonemptySource, orphanNonemptyLoaded,
                unexpectedHostedOrphan, syntheticOrphanDigest, 1), "unexplained hosted orphan");
        check(HostCopyTransition.fogEvidence(orphanNonemptySource, orphanNonemptyLoaded, unexpectedHostedOrphan, true)
                .get("hostedNewUnassociatedKeyCount").getAsInt() == 1, "diagnostic identifies unexplained hosted key");
        var changedSourceOrphan = orphanNonemptySource.toBuilder().setZones(0, orphanNonemptySource.getZones(0)
                .toBuilder().putExposedAreaMeta("orphan", area)).build();
        check(!HostCopyTransition.verifiedOrphanOmission(changedSourceOrphan, orphanNonemptyLoaded,
                fractionalHistoryHosted, syntheticOrphanDigest, 1), "changed source orphan digest");
        var secondOrphanZone = ZoneDto.newBuilder().setId("other-zone").putExposedAreaMeta("another-orphan", area).build();
        var orderedOrphans = orphanNonemptySource.toBuilder().addZones(secondOrphanZone).build();
        var reorderedOrphans = orphanNonemptySource.toBuilder().clearZones().addZones(secondOrphanZone)
                .addZones(orphanNonemptySource.getZones(0)).build();
        check(HostCopyTransition.orphanDigest(orderedOrphans).equals(HostCopyTransition.orphanDigest(reorderedOrphans)),
                "aggregate digest sorted by zone identity instead of traversal order");

        var twoTokens = base.toBuilder().setZones(0, zone.toBuilder().addTokens(token.toBuilder().setId("other-token"))).build();
        var reversedTokens = twoTokens.toBuilder().setZones(0, twoTokens.getZones(0).toBuilder().clearTokens()
                .addTokens(twoTokens.getZones(0).getTokens(1)).addTokens(twoTokens.getZones(0).getTokens(0))).build();
        check(HostCopyFields.tokenOrderingOnly(twoTokens, reversedTokens)
                && evaluate(twoTokens, reversedTokens, false).differences().isEmpty(),
                "proved unordered token-map iteration");
        check(!HostCopyFields.tokenOrderingOnly(base, copied), "native field changes are not token ordering");
        var twoZones = base.toBuilder().addZones(ZoneDto.newBuilder().setId("other-zone")).build();
        var reversedZones = twoZones.toBuilder().clearZones().addZones(twoZones.getZones(1)).addZones(twoZones.getZones(0)).build();
        check(!evaluate(twoZones, reversedZones, false).zoneIdentityOrderPreserved(), "zone order preserved");

        testReviewedActiveReencoding();

        System.out.println("HOST_TRANSITION_TESTS_OK");
    }

    private static void testReviewedActiveReencoding() {
        // Synthetic DTOs with exact controlled pins, not claims about native campaign geometry.
        // Extra close segments give a harmless representation with the reviewed counts.
        AreaDto[] originals = {
                paddedHistory(Mapper.map(new Area(new Rectangle2D.Double(0, 0, 1, 1))), 88),
                paddedHistory(Mapper.map(new Area(new Rectangle2D.Double(2, 2, 1, 1))), 88),
                Mapper.map(new Area(new Rectangle2D.Double(4, 4, 1, 1)))
        };
        var sourceZone = ZoneDto.newBuilder().setId("synthetic-zone");
        var personalZone = ZoneDto.newBuilder().setId("synthetic-zone");
        var hostedZone = ZoneDto.newBuilder().setId("synthetic-zone");
        for (int index = 0; index < originals.length; index++) {
            String oldGuid = String.format("%032X", index + 1);
            String newGuid = String.format("%032X", index + 100);
            var token = TokenDto.newBuilder().setId("synthetic-token-" + index).setExposedAreaGuid(oldGuid).build();
            var original = originals[index];
            sourceZone.addTokens(token).putExposedAreaMeta(oldGuid, original);
            personalZone.addTokens(token).putExposedAreaMeta(oldGuid, Mapper.map(Mapper.map(original)));
            hostedZone.addTokens(token.toBuilder().setExposedAreaGuid(newGuid)).putExposedAreaMeta(newGuid,
                    index == 0 ? original.toBuilder().setPath(original.getPath().toBuilder().removeSegments(87)
                            .removeSegments(86)).build() : original);
        }
        // Inactive entries must stay inactive. The reviewed orphan evidence is independent.
        var inactive = TokenDto.newBuilder().setId("synthetic-inactive").setExposedAreaGuid(String.format("%032X", 10)).build();
        sourceZone.addTokens(inactive);
        personalZone.addTokens(inactive);
        hostedZone.addTokens(inactive.toBuilder().setExposedAreaGuid(String.format("%032X", 110)));
        for (int index = 0; index < 4; index++) {
            String key = String.format("%032X", index + 200);
            sourceZone.putExposedAreaMeta(key, originals[2]);
            personalZone.putExposedAreaMeta(key, Mapper.map(Mapper.map(originals[2])));
        }
        var source = CampaignDto.newBuilder().setId("synthetic-campaign").addZones(sourceZone).build();
        var personal = CampaignDto.newBuilder().setId("synthetic-campaign").addZones(personalZone).build();
        var hosted = CampaignDto.newBuilder().setId("synthetic-campaign").addZones(hostedZone).build();
        boolean verifiedOrphans = HostCopyTransition.verifiedOrphanOmission(source, personal, hosted,
                HostCopyTransition.orphanDigest(source), 4);
        check(verifiedOrphans, "synthetic approved orphan set independently verified");
        String sourcePin = HostCopyTransition.activeHistoryDigest(source);
        String personalPin = HostCopyTransition.activeHistoryDigest(personal);
        String hostedPin = HostCopyTransition.activeHistoryDigest(hosted);
        check(HostCopyTransition.verifiedActiveReencoding(source, personal, hosted, true, verifiedOrphans,
                sourcePin, personalPin, hostedPin), "exact reviewed shape and three test-pinned history aggregates");
        check(!HostCopyTransition.evaluate(personal, hosted, source, true).accepted(),
                "synthetic evidence cannot bypass actual reviewed pins");
        check(!HostCopyTransition.verifiedActiveReencoding(source, personal, hosted, false, true,
                sourcePin, personalPin, hostedPin), "exception restricted to PF2E");
        check(!HostCopyTransition.verifiedActiveReencoding(source, personal, hosted, true, false,
                sourcePin, personalPin, hostedPin), "orphan verification prerequisite");
        check(!HostCopyTransition.verifiedActiveReencoding(source, personal, hosted, true, true,
                "0".repeat(64), personalPin, hostedPin), "source active pin mismatch");
        check(!HostCopyTransition.verifiedActiveReencoding(source, personal, hosted, true, true,
                sourcePin, "0".repeat(64), hostedPin), "personal active pin mismatch");
        check(!HostCopyTransition.verifiedActiveReencoding(source, personal, hosted, true, true,
                sourcePin, personalPin, "0".repeat(64)), "hosted active pin mismatch");

        String changedKey = hosted.getZones(0).getTokens(0).getExposedAreaGuid();
        var changedHistory = hosted.getZones(0).getExposedAreaMetaMap().get(changedKey);
        var wrongShape = hosted.toBuilder().setZones(0, hosted.getZones(0).toBuilder().putExposedAreaMeta(changedKey,
                paddedHistory(changedHistory, 87))).build();
        check(!testPinnedReencoding(source, personal, wrongShape), "different segment transition despite matching test pins");
        String secondKey = hosted.getZones(0).getTokens(1).getExposedAreaGuid();
        var twoChanged = hosted.toBuilder().setZones(0, hosted.getZones(0).toBuilder().putExposedAreaMeta(secondKey,
                originals[1].toBuilder().setPath(originals[1].getPath().toBuilder().removeSegments(87)
                        .removeSegments(86)).build())).build();
        check(!testPinnedReencoding(source, personal, twoChanged), "second changed history rejected");
        var noneChanged = hosted.toBuilder().setZones(0, hosted.getZones(0).toBuilder()
                .putExposedAreaMeta(changedKey, originals[0])).build();
        check(!testPinnedReencoding(source, personal, noneChanged), "exactly one history must be re-encoded");
        var missing = hosted.toBuilder().setZones(0, hosted.getZones(0).toBuilder().removeExposedAreaMeta(changedKey)).build();
        check(!testPinnedReencoding(source, personal, missing), "missing active history");
        var added = hosted.toBuilder().setZones(0, hosted.getZones(0).toBuilder()
                .putExposedAreaMeta(hosted.getZones(0).getTokens(3).getExposedAreaGuid(), originals[2])).build();
        check(!testPinnedReencoding(source, personal, added), "unexpected active history added");
        String oldKey = source.getZones(0).getTokens(0).getExposedAreaGuid();
        var wrongPersonal = personal.toBuilder().setZones(0, personal.getZones(0).toBuilder()
                .putExposedAreaMeta(oldKey, originals[2])).build();
        check(!testPinnedReencoding(source, wrongPersonal, hosted), "personal history is not the exact native round-trip");
        var reassignedPersonal = personal.toBuilder().setZones(0, personal.getZones(0).toBuilder()
                .setTokens(0, personal.getZones(0).getTokens(0).toBuilder().setExposedAreaGuid(changedKey))
                .putExposedAreaMeta(changedKey, personal.getZones(0).getExposedAreaMetaMap().get(oldKey))
                .removeExposedAreaMeta(oldKey)).build();
        check(!testPinnedReencoding(source, reassignedPersonal, hosted), "source-personal history association changed");
        var staleHosted = hosted.toBuilder().setZones(0, hosted.getZones(0).toBuilder()
                .setTokens(0, hosted.getZones(0).getTokens(0).toBuilder().setExposedAreaGuid(oldKey))
                .putExposedAreaMeta(oldKey, changedHistory).removeExposedAreaMeta(changedKey)).build();
        check(!testPinnedReencoding(source, personal, staleHosted), "unchanged or stale exposure key not a native rekey");

        // The future pursuit profile has its own immutable set of two active transitions.
        // Test its structural proofs with synthetic areas and independent test-only pins.
        var pursuitHosted = hosted.toBuilder().setZones(0, hosted.getZones(0).toBuilder()
                .putExposedAreaMeta(secondKey, originals[1].toBuilder().setPath(originals[1].getPath().toBuilder()
                        .removeSegments(87)).build())).build();
        var shapes = Set.of(new PursuitStartupProfile.Shape(88, 86), new PursuitStartupProfile.Shape(88, 87));
        var pursuitPins = testPursuitPins(source, personal, pursuitHosted, shapes);
        check(PursuitStartupProfile.activeMatches(source, personal, pursuitHosted, pursuitPins),
                "exact two-change synthetic pursuit evidence");
        check(!PursuitStartupProfile.activeMatches(source, personal, hosted, pursuitPins), "different hosted stage");
        check(!PursuitStartupProfile.activeMatches(source, personal, pursuitHosted, false),
                "unverified orphan prerequisite cannot grant actual profile");
        check(!PursuitStartupProfile.activeMatches(source, personal, pursuitHosted, true),
                "synthetic evidence cannot pass literal pursuit pins");
        var swapped = pursuitHosted.toBuilder().setZones(0, pursuitHosted.getZones(0).toBuilder()
                .putExposedAreaMeta(changedKey, pursuitHosted.getZones(0).getExposedAreaMetaMap().get(secondKey))
                .putExposedAreaMeta(secondKey, pursuitHosted.getZones(0).getExposedAreaMetaMap().get(changedKey))).build();
        check(!PursuitStartupProfile.activeMatches(source, personal, swapped, pursuitPins), "active areas exchanged");
        var aliased = pursuitHosted.toBuilder().setZones(0, pursuitHosted.getZones(0).toBuilder()
                .setTokens(1, pursuitHosted.getZones(0).getTokens(1).toBuilder().setExposedAreaGuid(changedKey))
                .removeExposedAreaMeta(secondKey)).build();
        check(!PursuitStartupProfile.activeMatches(source, personal, aliased,
                testPursuitPins(source, personal, aliased, shapes)), "hosted GUID alias fails even with matching digests");
        var stale = pursuitHosted.toBuilder().setZones(0, pursuitHosted.getZones(0).toBuilder()
                .setTokens(0, pursuitHosted.getZones(0).getTokens(0).toBuilder().setExposedAreaGuid(oldKey))
                .putExposedAreaMeta(oldKey, changedHistory).removeExposedAreaMeta(changedKey)).build();
        check(!PursuitStartupProfile.activeMatches(source, personal, stale,
                testPursuitPins(source, personal, stale, shapes)), "old hosted GUID rejected with matching pins");
        var displaced = pursuitHosted.toBuilder().setZones(0, pursuitHosted.getZones(0).toBuilder()
                .putExposedAreaMeta(changedKey, paddedHistory(Mapper.map(new Area(new Rectangle2D.Double(1, 0, 1, 1))), 86))).build();
        check(!PursuitStartupProfile.activeMatches(source, personal, displaced, pursuitPins),
                "same segment count and area at a different location rejected");
        String orphanKey = String.format("%032X", 200);
        var orphanReattached = pursuitHosted.toBuilder().setZones(0, pursuitHosted.getZones(0).toBuilder()
                .setTokens(3, pursuitHosted.getZones(0).getTokens(3).toBuilder().setExposedAreaGuid(orphanKey))
                .putExposedAreaMeta(orphanKey, originals[2])).build();
        check(!HostCopyTransition.verifiedOrphanOmission(source, personal, orphanReattached,
                HostCopyTransition.orphanDigest(source), 4), "orphan reattachment rejected");

        var globalArea = Mapper.map(new Area(new Rectangle2D.Double(10.125, 20.25, 30.5, 40.125)));
        var globalSource = source.toBuilder().setZones(0, source.getZones(0).toBuilder().setExposedArea(globalArea)).build();
        var globalPersonal = personal.toBuilder().setZones(0, personal.getZones(0).toBuilder()
                .setExposedArea(Mapper.map(Mapper.map(globalArea)))).build();
        var globalHosted = pursuitHosted.toBuilder().setZones(0, pursuitHosted.getZones(0).toBuilder()
                .setExposedArea(globalArea)).build();
        var globalPins = testPursuitPins(globalSource, globalPersonal, globalHosted, shapes);
        check(PursuitStartupProfile.globalMatches(globalSource, globalPersonal, globalHosted, globalPins),
                "exact global source and copy presence and DTO pins");
        var absent = globalHosted.toBuilder().setZones(0, globalHosted.getZones(0).toBuilder().clearExposedArea()).build();
        check(!PursuitStartupProfile.globalMatches(globalSource, globalPersonal, absent, globalPins), "global presence change");
        var shiftedGlobal = globalHosted.toBuilder().setZones(0, globalHosted.getZones(0).toBuilder()
                .setExposedArea(Mapper.map(new Area(new Rectangle2D.Double(11.125, 20.25, 30.5, 40.125))))).build();
        check(!PursuitStartupProfile.globalMatches(globalSource, globalPersonal, shiftedGlobal,
                testPursuitPins(globalSource, globalPersonal, shiftedGlobal, shapes)),
                "equal-area global displacement rejected even with matching stage hashes");
        var extra = globalHosted.toBuilder().addZones(ZoneDto.newBuilder().setId("unrelated-zone").setExposedArea(globalArea)).build();
        check(!PursuitStartupProfile.globalMatches(globalSource, globalPersonal, extra, globalPins), "unrelated global geometry introduced");
    }

    private static PursuitStartupProfile.Pins testPursuitPins(CampaignDto source, CampaignDto personal, CampaignDto hosted,
                                                            Set<PursuitStartupProfile.Shape> shapes) {
        return new PursuitStartupProfile.Pins(HostCopyTransition.activeHistoryDigest(source),
                HostCopyTransition.activeHistoryDigest(personal), HostCopyTransition.activeHistoryDigest(hosted),
                HostCopyTransition.globalExposureDigest(source), HostCopyTransition.globalExposureDigest(personal),
                HostCopyTransition.globalExposureDigest(hosted), shapes);
    }

    private static AreaDto paddedHistory(AreaDto area, int count) {
        var path = area.getPath().toBuilder();
        while (path.getSegmentsCount() < count) path.addSegments(SegmentDto.newBuilder().setClose(CloseSegment.getDefaultInstance()));
        return area.toBuilder().setPath(path).build();
    }

    private static boolean testPinnedReencoding(CampaignDto source, CampaignDto personal, CampaignDto hosted) {
        return HostCopyTransition.verifiedActiveReencoding(source, personal, hosted, true, true,
                HostCopyTransition.activeHistoryDigest(source), HostCopyTransition.activeHistoryDigest(personal),
                HostCopyTransition.activeHistoryDigest(hosted));
    }

    private static CampaignDto replace(CampaignDto campaign, TokenDto token) {
        return campaign.toBuilder().setZones(0, campaign.getZones(0).toBuilder().setTokens(0, token)).build();
    }

    private static HostCopyTransition.Result evaluate(CampaignDto before, CampaignDto after, boolean pf2e) {
        return HostCopyTransition.evaluate(before, after, before, pf2e);
    }

    private static void reject(CampaignDto before, CampaignDto after, boolean pf2e, String reason) {
        reject(before, after, before, pf2e, reason);
    }

    private static void reject(CampaignDto before, CampaignDto after, CampaignDto source, boolean pf2e, String reason) {
        check(!HostCopyTransition.evaluate(before, after, source, pf2e).accepted(), reason);
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
