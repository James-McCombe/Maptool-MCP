// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.proto.drawing.AreaDto;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.TokenDto;
import net.rptools.maptool.server.proto.ZoneDto;

/** One-time policy for the approved native personal-server to multiplayer copy. */
public final class HostCopyTransition {
    private static final String ZONE = "campaign.zones[].";
    private static final String TOKEN = ZONE + "tokens[].";
    private static final Set<String> BASIC_PATHS = Set.of("campaign.has_used_fog_toolbar.presence",
            ZONE + "exposed_area_meta.keys", TOKEN + "exposed_area_guid", TOKEN + "gm_name.presence",
            TOKEN + "gm_notes.presence", TOKEN + "iso_height", TOKEN + "iso_width", TOKEN + "last_path.presence",
            TOKEN + "last_x", TOKEN + "last_y", TOKEN + "notes.presence");
    private static final Set<String> PF2E_PATHS = pf2ePaths();
    // Only the reviewed nonempty, unreferenced histories in the two pinned saves may disappear.
    private static final String BASIC_ORPHAN_SHA256 = "18cb5bc2f22c09149f754f4a11d3d4c1e5bff7a8cc31cb42dfc9ee5a1ed43398";
    private static final String PF2E_ORPHAN_SHA256 = "7e7af67ff48f36fab5dfe08b68d85acfd565fa680455db62656ce5e81ef56efb";
    // Reviewed native two-union re-encoding in exactly one of the three PF2E active histories.
    private static final String PF2E_ACTIVE_SOURCE = "d31dabb298481f398592b75f9bba89ffa330b1526c484049543fb7cdf76c5cda";
    private static final String PF2E_ACTIVE_PERSONAL = "22e0064a192a7c265d6d305075859921ca5c1df323562d31a7b0f0fbaaefc330";
    private static final String PF2E_ACTIVE_HOSTED = "96195ddcf97266ecc8cc3b5604a0f36a6675680a1ed19d854a0921fce58a45b8";

    private HostCopyTransition() {}

    private record Orphan(String zoneId, String historyKey, AreaDto area) {}
    private record ActiveHistory(String zoneId, String tokenId, AreaDto area) {}

    /** Aggregate active history identity independent of the regenerated exposure GUIDs. */
    public static String activeHistoryDigest(CampaignDto campaign) {
        return activeHistoryDigest(activeHistories(HostCopyFields.normalize(campaign)));
    }

    /** Binds every zone's global exposure DTO and presence to its native zone identity. */
    public static String globalExposureDigest(CampaignDto campaign) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (var zone : HostCopyFields.normalize(campaign).getZonesList()) {
                hashFrame(digest, zone.getId().getBytes(StandardCharsets.UTF_8));
                hashFrame(digest, new byte[]{(byte) (zone.hasExposedArea() ? 1 : 0)});
                if (zone.hasExposedArea()) hashFrame(digest, zone.getExposedArea().toByteArray());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException("Required global exposure hash unavailable");
        }
    }

    private static List<ActiveHistory> activeHistories(CampaignDto campaign) {
        var entries = new ArrayList<ActiveHistory>();
        for (var zone : campaign.getZonesList()) {
            for (var token : zone.getTokensList()) {
                var area = zone.getExposedAreaMetaMap().get(token.getExposedAreaGuid());
                if (nonemptyHistory(area)) entries.add(new ActiveHistory(zone.getId(), token.getId(), area));
            }
        }
        entries.sort(Comparator.comparing(ActiveHistory::zoneId).thenComparing(ActiveHistory::tokenId));
        return entries;
    }

    private static String activeHistoryDigest(List<ActiveHistory> entries) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (var entry : entries) {
                hashFrame(digest, entry.zoneId().getBytes(StandardCharsets.UTF_8));
                hashFrame(digest, entry.tokenId().getBytes(StandardCharsets.UTF_8));
                hashFrame(digest, entry.area().toByteArray());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException("Required active history hash unavailable");
        }
    }

    /** Digest only the source's nonempty histories that no current token references in that zone. */
    public static String orphanDigest(CampaignDto source) {
        return orphanDigest(orphans(HostCopyFields.normalize(source)));
    }

    private static List<Orphan> orphans(CampaignDto source) {
        var entries = new ArrayList<Orphan>();
        for (var zone : source.getZonesList()) {
            var referenced = exposureKeys(zone);
            for (var history : zone.getExposedAreaMetaMap().entrySet()) {
                if (!referenced.contains(history.getKey()) && nonemptyHistory(history.getValue())) {
                    entries.add(new Orphan(zone.getId(), history.getKey(), history.getValue()));
                }
            }
        }
        entries.sort(Comparator.comparing(Orphan::zoneId).thenComparing(Orphan::historyKey));
        return entries;
    }

    private static String orphanDigest(List<Orphan> entries) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (var entry : entries) {
                hashFrame(digest, entry.zoneId().getBytes(StandardCharsets.UTF_8));
                hashFrame(digest, entry.historyKey().getBytes(StandardCharsets.UTF_8));
                hashFrame(digest, entry.area().toByteArray());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException("Required orphan evidence hash unavailable");
        }
    }

    private static void hashFrame(MessageDigest digest, byte[] bytes) {
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }

    private static boolean reviewedActiveReencoding(CampaignDto source, CampaignDto personal, CampaignDto hosted,
                                                    boolean pf2e, boolean orphanOmission) {
        if (CampaignPreflight.verifiedPursuitProfile(pf2e))
            return PursuitStartupProfile.activeMatches(source, personal, hosted, orphanOmission);
        return verifiedActiveReencoding(source, personal, hosted, pf2e, orphanOmission,
                PF2E_ACTIVE_SOURCE, PF2E_ACTIVE_PERSONAL, PF2E_ACTIVE_HOSTED);
    }

    // Explicit pins are accepted only by the synthetic tests; the transition uses the literals above.
    static boolean verifiedActiveReencoding(CampaignDto source, CampaignDto personal, CampaignDto hosted,
                                            boolean pf2e, boolean orphanOmission, String sourcePin,
                                            String personalPin, String hostedPin) {
        if (!pf2e || !orphanOmission) return false;
        try {
            source = HostCopyFields.normalize(source);
            personal = HostCopyFields.normalize(personal);
            hosted = HostCopyFields.normalize(hosted);
            if (!source.getId().equals(personal.getId()) || !source.getId().equals(hosted.getId())
                    || !HostCopyFields.zoneIds(source).equals(HostCopyFields.zoneIds(personal))
                    || !HostCopyFields.zoneIds(source).equals(HostCopyFields.zoneIds(hosted))
                    || !HostCopyFields.tokenIds(source).equals(HostCopyFields.tokenIds(personal))
                    || !HostCopyFields.tokenIds(source).equals(HostCopyFields.tokenIds(hosted))) return false;
            var sourceActive = activeHistories(source);
            var personalActive = activeHistories(personal);
            var hostedActive = activeHistories(hosted);
            if (sourceActive.size() != 3 || personalActive.size() != 3 || hostedActive.size() != 3
                    || !activeHistoryDigest(sourceActive).equals(sourcePin)
                    || !activeHistoryDigest(personalActive).equals(personalPin)
                    || !activeHistoryDigest(hostedActive).equals(hostedPin)) return false;

            var oldKeys = new HashSet<String>();
            for (var oldCampaign : List.of(source, personal)) {
                for (var zone : oldCampaign.getZonesList()) {
                    oldKeys.addAll(zone.getExposedAreaMetaMap().keySet());
                    oldKeys.addAll(exposureKeys(zone));
                }
            }
            var hostedActiveKeys = new HashSet<String>();
            int changed = 0;
            for (int zone = 0; zone < source.getZonesCount(); zone++) {
                var sourceZone = source.getZones(zone);
                var personalZone = personal.getZones(zone);
                var hostedZone = hosted.getZones(zone);
                for (int token = 0; token < sourceZone.getTokensCount(); token++) {
                    String sourceGuid = sourceZone.getTokens(token).getExposedAreaGuid();
                    String personalGuid = personalZone.getTokens(token).getExposedAreaGuid();
                    String hostedGuid = hostedZone.getTokens(token).getExposedAreaGuid();
                    if (!sourceGuid.equals(personalGuid)) return false;
                    var sourceArea = sourceZone.getExposedAreaMetaMap().get(sourceGuid);
                    var personalArea = personalZone.getExposedAreaMetaMap().get(personalGuid);
                    var hostedArea = hostedZone.getExposedAreaMetaMap().get(hostedGuid);
                    boolean active = nonemptyHistory(sourceArea);
                    if (active != nonemptyHistory(personalArea) || active != nonemptyHistory(hostedArea)) return false;
                    if (!active) continue;
                    if (!hostedGuid.matches("[0-9A-F]{32}") || oldKeys.contains(hostedGuid)
                            || !hostedActiveKeys.add(hostedGuid)
                            || !personalArea.equals(Mapper.map(Mapper.map(sourceArea)))) return false;
                    if (!sourceArea.equals(hostedArea)) {
                        if (!reviewedHistoryShape(sourceArea, hostedArea)) return false;
                        changed++;
                    }
                }
            }
            return changed == 1;
        } catch (RuntimeException error) {
            return false;
        }
    }

    private static boolean reviewedHistoryShape(AreaDto source, AreaDto hosted) {
        return nonemptyHistory(source) && nonemptyHistory(hosted) && !source.equals(hosted)
                && source.getPath().getSegmentsCount() == 88 && hosted.getPath().getSegmentsCount() == 86;
    }

    private static boolean activeHistoryPreserved(AreaDto before, AreaDto after, AreaDto source,
                                                  boolean reviewedReencoding, boolean pursuit) {
        return historyPreserved(before, after, source) || reviewedReencoding
                && (pursuit ? PursuitStartupProfile.reviewedShape(source, after) : reviewedHistoryShape(source, after));
    }

    /** The exception is only for the reviewed orphan set. Current-token histories are checked separately. */
    public static boolean verifiedOrphanOmission(CampaignDto source, CampaignDto personal, CampaignDto hosted,
                                                 boolean pf2e) {
        return verifiedOrphanOmission(source, personal, hosted,
                CampaignPreflight.verifiedPursuitProfile(pf2e) ? PursuitStartupProfile.ORPHANS
                        : pf2e ? PF2E_ORPHAN_SHA256 : BASIC_ORPHAN_SHA256, pf2e ? 4 : 1);
    }

    // Explicit evidence parameters are used only by synthetic tests of this gate.
    static boolean verifiedOrphanOmission(CampaignDto source, CampaignDto personal, CampaignDto hosted,
                                          String expectedDigest, int expectedCount) {
        if (expectedCount <= 0 || expectedDigest == null || !expectedDigest.matches("[0-9a-f]{64}")) return false;
        try {
            source = HostCopyFields.normalize(source);
            personal = HostCopyFields.normalize(personal);
            hosted = HostCopyFields.normalize(hosted);
            if (!source.getId().equals(personal.getId()) || !source.getId().equals(hosted.getId())
                    || !HostCopyFields.zoneIds(source).equals(HostCopyFields.zoneIds(personal))
                    || !HostCopyFields.zoneIds(source).equals(HostCopyFields.zoneIds(hosted))
                    || !HostCopyFields.tokenIds(source).equals(HostCopyFields.tokenIds(personal))
                    || !HostCopyFields.tokenIds(source).equals(HostCopyFields.tokenIds(hosted))) return false;
            var entries = orphans(source);
            if (entries.size() != expectedCount || !orphanDigest(entries).equals(expectedDigest)) return false;
            var omittedKeys = new HashSet<String>();
            for (var entry : entries) omittedKeys.add(entry.historyKey());
            for (var zone : hosted.getZonesList()) {
                // The reviewed obsolete keys must disappear from the entire hosted campaign,
                // including any attempted reassociation in a different zone.
                if (!java.util.Collections.disjoint(omittedKeys, zone.getExposedAreaMetaMap().keySet())
                        || !java.util.Collections.disjoint(omittedKeys, exposureKeys(zone))) return false;
            }
            for (int index = 0; index < source.getZonesCount(); index++) {
                if (!zoneOrphansOmitted(source.getZones(index), personal.getZones(index), hosted.getZones(index))) {
                    return false;
                }
            }
            return true;
        } catch (RuntimeException error) {
            return false;
        }
    }

    private static Set<String> exposureKeys(ZoneDto zone) {
        var keys = new HashSet<String>();
        for (var token : zone.getTokensList()) keys.add(token.getExposedAreaGuid());
        return keys;
    }

    private static boolean zoneOrphansOmitted(ZoneDto source, ZoneDto personal, ZoneDto hosted) {
        for (int index = 0; index < source.getTokensCount(); index++) {
            if (!source.getTokens(index).getExposedAreaGuid().equals(personal.getTokens(index).getExposedAreaGuid())) {
                return false;
            }
        }
        var oldReferenced = exposureKeys(source);
        var newReferenced = exposureKeys(hosted);
        var sourceAreas = source.getExposedAreaMetaMap();
        var personalAreas = personal.getExposedAreaMetaMap();
        var hostedAreas = hosted.getExposedAreaMetaMap();
        var oldKeys = new HashSet<>(sourceAreas.keySet());
        oldKeys.addAll(personalAreas.keySet());
        for (String key : oldKeys) {
            if (oldReferenced.contains(key)) continue;
            if (newReferenced.contains(key)) return false;
            var sourceArea = sourceAreas.get(key);
            var personalArea = personalAreas.get(key);
            if (nonemptyHistory(sourceArea)) {
                // The complete nonempty orphan set was checked against the pinned digest.
                // Every approved key must be absent, not simply replaced by an empty history.
                if (hostedAreas.containsKey(key) || !nonemptyHistory(personalArea)
                        || !nativeAreaCopy(personalArea, sourceArea, sourceArea)) return false;
            } else if (nonemptyHistory(personalArea) || nonemptyHistory(hostedAreas.get(key))) {
                return false;
            }
        }
        for (String key : hostedAreas.keySet()) {
            if (!newReferenced.contains(key) && (oldReferenced.contains(key) || !oldKeys.contains(key))) return false;
        }
        return true;
    }

    /** Desktop-only diagnostic. Uses the immutable observations already passed to the gate. */
    public static JsonObject fogEvidence(CampaignDto source, CampaignDto personal, CampaignDto hosted, boolean pf2e) {
        source = HostCopyFields.normalize(source);
        personal = HostCopyFields.normalize(personal);
        hosted = HostCopyFields.normalize(hosted);
        var evidence = new JsonObject();
        boolean pursuit = CampaignPreflight.verifiedPursuitProfile(pf2e);
        for (String count : List.of("sourcePersonalAssociationMismatchCount",
                "sourceToPersonalMissingCount", "sourceToPersonalAddedCount", "sourceToPersonalChangedCount",
                "personalToHostedMissingCount", "personalToHostedAddedCount", "personalToHostedChangedCount",
                "sourceToHostedMissingCount", "sourceToHostedAddedCount", "sourceToHostedChangedCount",
                "personalExactSourceMatchCount", "personalExactRoundtripMatchCount", "personalExactRoundtripMismatchCount",
                "personalRoundtripErrorCount", "activeHistoryPolicyFailureCount", "orphanPersonalMappedCount",
                "orphanPersonalMissingCount", "orphanPersonalChangedCount", "orphanPersonalRoundtripMismatchCount",
                "orphanPersonalRoundtripErrorCount", "orphanHostedRetainedCount", "orphanHostedReusedCount",
                "personalUnexpectedOrphanCount", "hostedUnexpectedOrphanCount", "hostedStaleKeyCount",
                "hostedNewUnassociatedKeyCount", "hostedOldUnassociatedKeyReusedCount", "unassociatedHistoryPolicyFailureCount")) {
            evidence.addProperty(count, 0);
        }
        var sourceActive = activeHistories(source);
        var personalActive = activeHistories(personal);
        var hostedActive = activeHistories(hosted);
        evidence.addProperty("sourceActiveCount", sourceActive.size());
        evidence.addProperty("personalActiveCount", personalActive.size());
        evidence.addProperty("hostedActiveCount", hostedActive.size());
        evidence.addProperty("sourceActiveDigest", activeHistoryDigest(sourceActive));
        evidence.addProperty("personalActiveDigest", activeHistoryDigest(personalActive));
        evidence.addProperty("hostedActiveDigest", activeHistoryDigest(hostedActive));
        var sourceOrphans = orphans(source);
        evidence.addProperty("sourceOrphanCount", sourceOrphans.size());
        evidence.addProperty("personalOrphanCount", orphans(personal).size());
        evidence.addProperty("hostedOrphanCount", orphans(hosted).size());
        int expectedCount = pf2e ? 4 : 1;
        evidence.addProperty("expectedOrphanCount", expectedCount);
        evidence.addProperty("orphanCountMatches", sourceOrphans.size() == expectedCount);
        evidence.addProperty("orphanDigestMatches", orphanDigest(sourceOrphans).equals(pursuit ? PursuitStartupProfile.ORPHANS
                : pf2e ? PF2E_ORPHAN_SHA256 : BASIC_ORPHAN_SHA256));
        boolean verified = verifiedOrphanOmission(source, personal, hosted, pf2e);
        boolean reencoding = reviewedActiveReencoding(source, personal, hosted, pf2e, verified);
        evidence.addProperty("orphanOmissionVerified", verified);
        if (pursuit) {
            evidence.addProperty("pursuitCampaignSha256", PursuitStartupProfile.CAMPAIGN);
            evidence.addProperty("pursuitOrphanDigest", orphanDigest(sourceOrphans));
            evidence.addProperty("pursuitGlobalSourceDigest", globalExposureDigest(source));
            evidence.addProperty("pursuitGlobalPersonalDigest", globalExposureDigest(personal));
            evidence.addProperty("pursuitGlobalHostedDigest", globalExposureDigest(hosted));
            evidence.addProperty("pursuitGlobalVerified", PursuitStartupProfile.globalMatches(source, personal, hosted));
            evidence.addProperty("pursuitActiveVerified", reencoding);
        }
        boolean aligned = source.getId().equals(personal.getId()) && source.getId().equals(hosted.getId())
                && HostCopyFields.zoneIds(source).equals(HostCopyFields.zoneIds(personal))
                && HostCopyFields.zoneIds(source).equals(HostCopyFields.zoneIds(hosted))
                && HostCopyFields.tokenIds(source).equals(HostCopyFields.tokenIds(personal))
                && HostCopyFields.tokenIds(source).equals(HostCopyFields.tokenIds(hosted));
        evidence.addProperty("identitiesAligned", aligned);
        if (!aligned) return evidence;

        var orphanKeys = new HashSet<String>();
        for (var entry : sourceOrphans) orphanKeys.add(entry.historyKey());
        for (int zone = 0; zone < source.getZonesCount(); zone++) {
            var sourceZone = source.getZones(zone);
            var personalZone = personal.getZones(zone);
            var hostedZone = hosted.getZones(zone);
            activeEvidence(sourceZone, personalZone, hostedZone, reencoding, pursuit, evidence);
            orphanEvidence(sourceZone, personalZone, hostedZone, orphanKeys, verified, evidence);
        }
        return evidence;
    }

    private static void increment(JsonObject evidence, String field) {
        evidence.addProperty(field, evidence.get(field).getAsInt() + 1);
    }

    private static void activeEvidence(ZoneDto source, ZoneDto personal, ZoneDto hosted, boolean reencoding, boolean pursuit,
                                       JsonObject evidence) {
        for (int index = 0; index < source.getTokensCount(); index++) {
            String sourceGuid = source.getTokens(index).getExposedAreaGuid();
            String personalGuid = personal.getTokens(index).getExposedAreaGuid();
            String hostedGuid = hosted.getTokens(index).getExposedAreaGuid();
            var sourceArea = source.getExposedAreaMetaMap().get(sourceGuid);
            var personalArea = personal.getExposedAreaMetaMap().get(personalGuid);
            var hostedArea = hosted.getExposedAreaMetaMap().get(hostedGuid);
            boolean association = sourceGuid.equals(personalGuid);
            if (!association) increment(evidence, "sourcePersonalAssociationMismatchCount");
            compareHistoryLeg(evidence, "sourceToPersonal", sourceArea, personalArea);
            compareHistoryLeg(evidence, "personalToHosted", personalArea, hostedArea);
            compareHistoryLeg(evidence, "sourceToHosted", sourceArea, hostedArea);
            if (nonemptyHistory(sourceArea) && nonemptyHistory(personalArea)) {
                if (sourceArea.equals(personalArea)) increment(evidence, "personalExactSourceMatchCount");
                try {
                    increment(evidence, personalArea.equals(Mapper.map(Mapper.map(sourceArea)))
                            ? "personalExactRoundtripMatchCount" : "personalExactRoundtripMismatchCount");
                } catch (RuntimeException error) {
                    increment(evidence, "personalRoundtripErrorCount");
                }
            }
            if (!association || !diagnosticActiveHistoryPreserved(personalArea, hostedArea, sourceArea, reencoding, pursuit)) {
                increment(evidence, "activeHistoryPolicyFailureCount");
            }
        }
    }

    private static void compareHistoryLeg(JsonObject evidence, String prefix, AreaDto left, AreaDto right) {
        if (nonemptyHistory(left)) {
            if (!nonemptyHistory(right)) increment(evidence, prefix + "MissingCount");
            else if (!left.equals(right)) increment(evidence, prefix + "ChangedCount");
        } else if (nonemptyHistory(right)) {
            increment(evidence, prefix + "AddedCount");
        }
    }

    private static void orphanEvidence(ZoneDto source, ZoneDto personal, ZoneDto hosted, Set<String> orphanKeys,
                                       boolean verified, JsonObject evidence) {
        var sourceReferences = exposureKeys(source);
        var personalReferences = exposureKeys(personal);
        var hostedReferences = exposureKeys(hosted);
        var sourceAreas = source.getExposedAreaMetaMap();
        var personalAreas = personal.getExposedAreaMetaMap();
        var hostedAreas = hosted.getExposedAreaMetaMap();
        var oldKeys = new HashSet<>(sourceAreas.keySet());
        oldKeys.addAll(personalAreas.keySet());
        for (var entry : sourceAreas.entrySet()) {
            String key = entry.getKey();
            if (sourceReferences.contains(key) || !nonemptyHistory(entry.getValue())) continue;
            if (personalReferences.contains(key)) increment(evidence, "orphanPersonalMappedCount");
            var personalArea = personalAreas.get(key);
            if (!nonemptyHistory(personalArea)) increment(evidence, "orphanPersonalMissingCount");
            else {
                if (!entry.getValue().equals(personalArea)) increment(evidence, "orphanPersonalChangedCount");
                try {
                    if (!personalArea.equals(Mapper.map(Mapper.map(entry.getValue())))) {
                        increment(evidence, "orphanPersonalRoundtripMismatchCount");
                    }
                } catch (RuntimeException error) {
                    increment(evidence, "orphanPersonalRoundtripErrorCount");
                }
            }
        }
        for (var entry : personalAreas.entrySet()) {
            String key = entry.getKey();
            if (!personalReferences.contains(key) && nonemptyHistory(entry.getValue())
                    && (sourceReferences.contains(key) || !nonemptyHistory(sourceAreas.get(key)))) {
                increment(evidence, "personalUnexpectedOrphanCount");
            }
        }
        for (var entry : hostedAreas.entrySet()) {
            String key = entry.getKey();
            if (orphanKeys.contains(key)) increment(evidence, "orphanHostedRetainedCount");
            if (hostedReferences.contains(key)) continue;
            if (personalReferences.contains(key)) increment(evidence, "hostedStaleKeyCount");
            if (!oldKeys.contains(key)) increment(evidence, "hostedNewUnassociatedKeyCount");
            if (nonemptyHistory(entry.getValue()) && (sourceReferences.contains(key)
                    || !nonemptyHistory(sourceAreas.get(key)))) increment(evidence, "hostedUnexpectedOrphanCount");
        }
        for (var token : hosted.getTokensList()) {
            String key = token.getExposedAreaGuid();
            if (orphanKeys.contains(key)) increment(evidence, "orphanHostedReusedCount");
            if (oldKeys.contains(key) && !sourceReferences.contains(key)) {
                increment(evidence, "hostedOldUnassociatedKeyReusedCount");
            }
        }
        for (String key : oldKeys) {
            if (personalReferences.contains(key)) continue;
            boolean approved = verified && nonemptyHistory(sourceAreas.get(key))
                    && !hostedAreas.containsKey(key) && !hostedReferences.contains(key);
            if (!approved && !diagnosticHistoryPreserved(personalAreas.get(key), hostedAreas.get(key), sourceAreas.get(key))) {
                increment(evidence, "unassociatedHistoryPolicyFailureCount");
            }
        }
    }

    private static boolean diagnosticHistoryPreserved(AreaDto before, AreaDto after, AreaDto source) {
        try { return historyPreserved(before, after, source); }
        catch (RuntimeException error) { return false; }
    }

    private static boolean diagnosticActiveHistoryPreserved(AreaDto before, AreaDto after, AreaDto source,
                                                              boolean reencoding, boolean pursuit) {
        try { return activeHistoryPreserved(before, after, source, reencoding, pursuit); }
        catch (RuntimeException error) { return false; }
    }

    private static Set<String> pf2ePaths() {
        var paths = new HashSet<>(BASIC_PATHS);
        paths.addAll(Set.of("campaign.gm_macro_button_last_index", "campaign.macro_button_last_index",
                "campaign.properties.token_type_stat_sheet.keys", TOKEN + "macro_properties{}.value.macro_id",
                TOKEN + "state.keys"));
        for (String area : Set.of("exposed_area", "topology", "topology_terrain")) {
            String prefix = ZONE + area + ".path.";
            paths.addAll(Set.of(prefix + "segments.length", prefix + "segments[].close.presence",
                    prefix + "segments[].line_to.point_0.x", prefix + "segments[].line_to.point_0.y",
                    prefix + "segments[].line_to.presence"));
            if (!area.equals("exposed_area")) {
                paths.addAll(Set.of(prefix + "segments[].move_to.point_0.x", prefix + "segments[].move_to.point_0.y",
                        prefix + "segments[].move_to.presence"));
            }
        }
        return Set.copyOf(paths);
    }

    public record Result(Map<String, Long> differences, boolean campaignIdentityPreserved,
                         boolean zoneIdentityOrderPreserved, boolean tokenIdentitiesPreserved,
                         boolean currentCoordinatesPreserved, boolean initiativePreserved,
                         Set<String> unexpectedFieldPaths, Set<String> semanticFailures) {
        public boolean accepted() {
            return campaignIdentityPreserved && zoneIdentityOrderPreserved && tokenIdentitiesPreserved
                    && currentCoordinatesPreserved && initiativePreserved && unexpectedFieldPaths.isEmpty()
                    && semanticFailures.isEmpty();
        }

        public void addEvidence(JsonObject report) {
            report.addProperty("campaignIdentityPreserved", campaignIdentityPreserved);
            report.addProperty("zoneIdentityOrderPreserved", zoneIdentityOrderPreserved);
            report.addProperty("tokenIdentitiesPreserved", tokenIdentitiesPreserved);
            report.addProperty("currentCoordinatesPreserved", currentCoordinatesPreserved);
            report.addProperty("initiativePreserved", initiativePreserved);
            report.addProperty("copySemanticsPreserved", semanticFailures.isEmpty());
            var unexpected = new JsonArray();
            new TreeSet<>(unexpectedFieldPaths).forEach(unexpected::add);
            report.add("unexpectedFieldPaths", unexpected);
            var rejected = new JsonArray();
            new TreeSet<>(semanticFailures).forEach(rejected::add);
            report.add("semanticFailures", rejected);
            var fields = new JsonArray();
            differences.forEach((path, count) -> {
                var field = new JsonObject();
                field.addProperty("fieldPath", path);
                field.addProperty("differenceCount", count);
                fields.add(field);
            });
            report.add("differences", fields);
        }
    }

    public static Result evaluate(CampaignDto loaded, CampaignDto hosted, CampaignDto copySource, boolean pf2e) {
        var before = HostCopyFields.normalize(loaded);
        var after = HostCopyFields.normalize(hosted);
        var source = HostCopyFields.normalize(copySource);
        var differences = HostCopyFields.differences(before, after);
        var unexpected = new TreeSet<>(differences.keySet());
        unexpected.removeAll(pf2e ? PF2E_PATHS : BASIC_PATHS);
        var failures = new TreeSet<String>();
        boolean pursuit = CampaignPreflight.verifiedPursuitProfile(pf2e);
        if (pursuit) {
            boolean globalVerified = PursuitStartupProfile.globalMatches(source, before, after)
                    && PursuitStartupProfile.GLOBAL_MOVE_PATHS.entrySet().stream()
                    .allMatch(entry -> entry.getValue().equals(differences.get(entry.getKey())));
            if (globalVerified) unexpected.removeAll(PursuitStartupProfile.GLOBAL_MOVE_PATHS.keySet());
            else failures.add(ZONE + "exposed_area");
        }
        boolean campaign = before.getId().equals(after.getId()) && before.getId().equals(source.getId());
        boolean zones = HostCopyFields.zoneIds(before).equals(HostCopyFields.zoneIds(after))
                && HostCopyFields.zoneIds(before).equals(HostCopyFields.zoneIds(source));
        boolean tokens = HostCopyFields.tokenIds(before).equals(HostCopyFields.tokenIds(after))
                && HostCopyFields.tokenIds(before).equals(HostCopyFields.tokenIds(source));
        boolean orphanOmission = verifiedOrphanOmission(source, before, after, pf2e);
        boolean reencoding = reviewedActiveReencoding(source, before, after, pf2e, orphanOmission);
        if (pursuit && !reencoding) failures.add(ZONE + "exposed_area_meta.keys");
        boolean coordinates = zones && tokens;
        boolean initiative = zones;
        if (before.hasHasUsedFogToolbar() != after.hasHasUsedFogToolbar() && after.hasHasUsedFogToolbar()) {
            failures.add("campaign.has_used_fog_toolbar.presence");
        }
        if (before.getMacroButtonLastIndex() != after.getMacroButtonLastIndex() && after.getMacroButtonLastIndex() != 0) {
            failures.add("campaign.macro_button_last_index");
        }
        if (before.getGmMacroButtonLastIndex() != after.getGmMacroButtonLastIndex() && after.getGmMacroButtonLastIndex() != 0) {
            failures.add("campaign.gm_macro_button_last_index");
        }
        checkStatSheetMap(before, after, source, failures);
        var oldFogIds = new HashSet<String>();
        var oldMacroIds = new HashSet<String>();
        for (var campaignBeforeCopy : java.util.List.of(before, source)) {
            for (var zone : campaignBeforeCopy.getZonesList()) {
                oldFogIds.addAll(zone.getExposedAreaMetaMap().keySet());
                for (var token : zone.getTokensList()) {
                    oldFogIds.add(token.getExposedAreaGuid());
                    token.getMacroPropertiesMap().values().forEach(macro -> oldMacroIds.add(macro.getMacroId()));
                }
            }
        }
        var newFogIds = new HashSet<String>();
        var newMacroIds = new HashSet<String>();
        if (zones) {
            for (int zoneIndex = 0; zoneIndex < before.getZonesCount(); zoneIndex++) {
                var oldZone = before.getZones(zoneIndex);
                var newZone = after.getZones(zoneIndex);
                var sourceZone = source.getZones(zoneIndex);
                initiative &= oldZone.hasInitiative() == newZone.hasInitiative()
                        && oldZone.getInitiative().equals(newZone.getInitiative())
                        && oldZone.hasInitiative() == sourceZone.hasInitiative()
                        && oldZone.getInitiative().equals(sourceZone.getInitiative());
                checkGeometry(oldZone, newZone, sourceZone, failures);
                if (!tokens) continue;
                for (int tokenIndex = 0; tokenIndex < oldZone.getTokensCount(); tokenIndex++) {
                    var oldToken = oldZone.getTokens(tokenIndex);
                    var newToken = newZone.getTokens(tokenIndex);
                    var sourceToken = sourceZone.getTokens(tokenIndex);
                    coordinates &= oldToken.getX() == newToken.getX() && oldToken.getY() == newToken.getY()
                            && oldToken.getZ() == newToken.getZ() && oldToken.getX() == sourceToken.getX()
                            && oldToken.getY() == sourceToken.getY() && oldToken.getZ() == sourceToken.getZ();
                    checkToken(oldToken, newToken, sourceToken, oldFogIds, newFogIds, oldMacroIds, newMacroIds, failures);
                }
                checkExposureHistories(oldZone, newZone, sourceZone, orphanOmission, reencoding, pursuit, failures);
            }
        }
        return new Result(differences, campaign, zones, tokens, coordinates, initiative,
                Set.copyOf(unexpected), Set.copyOf(failures));
    }

    private static void checkStatSheetMap(CampaignDto before, CampaignDto after, CampaignDto source, Set<String> failures) {
        var oldSheets = before.getProperties().getTokenTypeStatSheetMap();
        var newSheets = after.getProperties().getTokenTypeStatSheetMap();
        if (!newSheets.keySet().containsAll(oldSheets.keySet())
                || !newSheets.equals(source.getProperties().getTokenTypeStatSheetMap())) {
            failures.add("campaign.properties.token_type_stat_sheet.keys");
        }
        for (String key : newSheets.keySet()) {
            // CampaignProperties.fromDto retains sheets only for existing token types;
            // the native direct copy retains the original dangling assignments.
            if (!oldSheets.containsKey(key) && after.getProperties().getTokenTypesMap().containsKey(key)) {
                failures.add("campaign.properties.token_type_stat_sheet.keys");
            }
        }
    }

    private static void checkToken(TokenDto before, TokenDto after, TokenDto source, Set<String> oldFogIds, Set<String> newFogIds,
                                   Set<String> oldMacroIds, Set<String> newMacroIds, Set<String> failures) {
        if (before.hasGmName() != after.hasGmName() && (after.hasGmName() || !before.getGmName().getValue().isEmpty())) {
            failures.add(TOKEN + "gm_name.presence");
        }
        if (before.hasGmNotes() != after.hasGmNotes() && (after.hasGmNotes() || !before.getGmNotes().getValue().isEmpty())) {
            failures.add(TOKEN + "gm_notes.presence");
        }
        if (before.hasNotes() != after.hasNotes() && (after.hasNotes() || !before.getNotes().getValue().isEmpty())) {
            failures.add(TOKEN + "notes.presence");
        }
        if (before.getIsoWidth() != after.getIsoWidth() && (before.getIsoWidth() != 0 || after.getIsoWidth() != after.getWidth())) {
            failures.add(TOKEN + "iso_width");
        }
        if (before.getIsoHeight() != after.getIsoHeight() && (before.getIsoHeight() != 0 || after.getIsoHeight() != after.getHeight())) {
            failures.add(TOKEN + "iso_height");
        }
        if (before.getLastX() != after.getLastX() && after.getLastX() != 0) failures.add(TOKEN + "last_x");
        if (before.getLastY() != after.getLastY() && after.getLastY() != 0) failures.add(TOKEN + "last_y");
        if (before.hasLastPath() != after.hasLastPath() && after.hasLastPath()) failures.add(TOKEN + "last_path.presence");
        String oldFog = before.getExposedAreaGuid();
        String newFog = after.getExposedAreaGuid();
        if (!oldFog.equals(newFog) && (!newFog.matches("[0-9A-F]{32}") || oldFogIds.contains(newFog) || !newFogIds.add(newFog))) {
            failures.add(TOKEN + "exposed_area_guid");
        }
        var oldStates = before.getStateMap();
        var newStates = after.getStateMap();
        if (!newStates.keySet().containsAll(oldStates.keySet()) || !newStates.equals(source.getStateMap())) {
            failures.add(TOKEN + "state.keys");
        }
        for (var state : newStates.entrySet()) {
            if (!oldStates.containsKey(state.getKey()) && (state.getValue().getStateTypeCase() != TokenDto.State.StateTypeCase.BOOL_VALUE
                    || state.getValue().getBoolValue())) failures.add(TOKEN + "state.keys");
        }
        for (var macro : after.getMacroPropertiesMap().entrySet()) {
            var previous = before.getMacroPropertiesMap().get(macro.getKey());
            if (previous == null) continue; // Map additions are rejected by the exact field-path gate.
            String id = macro.getValue().getMacroId();
            if (!id.equals(previous.getMacroId()) && (!validUuid(id) || oldMacroIds.contains(id) || !newMacroIds.add(id))) {
                failures.add(TOKEN + "macro_properties{}.value.macro_id");
            }
        }
    }

    private static boolean validUuid(String id) {
        try { return UUID.fromString(id).toString().equals(id); }
        catch (IllegalArgumentException error) { return false; }
    }

    private static void checkGeometry(ZoneDto before, ZoneDto after, ZoneDto source, Set<String> failures) {
        if (!nativeAreaCopy(before.hasExposedArea() ? before.getExposedArea() : null,
                after.hasExposedArea() ? after.getExposedArea() : null,
                source.hasExposedArea() ? source.getExposedArea() : null)) failures.add(ZONE + "exposed_area");
        if (!nativeAreaCopy(before.hasTopology() ? before.getTopology() : null,
                after.hasTopology() ? after.getTopology() : null,
                source.hasTopology() ? source.getTopology() : null)) failures.add(ZONE + "topology");
        if (!nativeAreaCopy(before.hasTopologyTerrain() ? before.getTopologyTerrain() : null,
                after.hasTopologyTerrain() ? after.getTopologyTerrain() : null,
                source.hasTopologyTerrain() ? source.getTopologyTerrain() : null)) failures.add(ZONE + "topology_terrain");
    }

    private static void checkExposureHistories(ZoneDto before, ZoneDto after, ZoneDto source,
                                                boolean orphanOmission, boolean reencoding, boolean pursuit, Set<String> failures) {
        var oldAreas = before.getExposedAreaMetaMap();
        var newAreas = after.getExposedAreaMetaMap();
        var sourceAreas = source.getExposedAreaMetaMap();
        var usedOld = new HashSet<String>();
        var usedNew = new HashSet<String>();
        for (int index = 0; index < before.getTokensCount(); index++) {
            String oldGuid = before.getTokens(index).getExposedAreaGuid();
            String newGuid = after.getTokens(index).getExposedAreaGuid();
            String sourceGuid = source.getTokens(index).getExposedAreaGuid();
            usedOld.add(oldGuid);
            usedNew.add(newGuid);
            if (!oldGuid.equals(sourceGuid) || !activeHistoryPreserved(oldAreas.get(oldGuid), newAreas.get(newGuid),
                    sourceAreas.get(sourceGuid), reencoding, pursuit)) failures.add(ZONE + "exposed_area_meta.keys");
        }
        // Native Zone.copy discards unreferenced histories. Empty histories and the
        // independently pinned nonempty orphan set are the only approved omissions.
        var oldKeys = new HashSet<>(oldAreas.keySet());
        oldKeys.addAll(sourceAreas.keySet());
        for (String key : oldKeys) {
            if (usedOld.contains(key)) continue;
            boolean approved = orphanOmission && nonemptyHistory(sourceAreas.get(key))
                    && !newAreas.containsKey(key) && !usedNew.contains(key);
            if (!approved && !historyPreserved(oldAreas.get(key), newAreas.get(key), sourceAreas.get(key))) {
                failures.add(ZONE + "exposed_area_meta.keys");
            }
        }
        for (String key : newAreas.keySet()) {
            if (!usedNew.contains(key) && (usedOld.contains(key) || !oldKeys.contains(key))) {
                failures.add(ZONE + "exposed_area_meta.keys");
            }
        }
    }

    private static boolean historyPreserved(AreaDto before, AreaDto after, AreaDto source) {
        // Source DTOs come from native Area path iterators. An empty native Area has no
        // segments. Avoid deciding emptiness by rounding source coordinates again.
        boolean sourceNonempty = nonemptyHistory(source);
        boolean beforeNonempty = nonemptyHistory(before);
        boolean afterNonempty = nonemptyHistory(after);
        if (!sourceNonempty) return !beforeNonempty && !afterNonempty;
        // Zone.copy unions each nonempty source history into a fresh empty Area. Require
        // its exact source DTO nevertheless; an unexplained representation change fails.
        return beforeNonempty && afterNonempty && nativeAreaCopy(before, after, source);
    }

    private static boolean nonemptyHistory(AreaDto history) {
        return history != null && history.getPath().getSegmentsCount() != 0;
    }

    private static boolean nativeAreaCopy(AreaDto before, AreaDto after, AreaDto source) {
        if (!java.util.Objects.equals(after, source)) return false;
        if (java.util.Objects.equals(before, after)) return true;
        // Zone.fromDto reconstructs the personal-server Area through Mapper, including
        // its float-backed GeneralPath despite ExtendedGeneralPath_Double's name.
        // Zone.copy instead copies or clones the original Area. This exact relation
        // explains a native representation/precision change; it is not geometric tolerance.
        return source != null && before != null && before.equals(Mapper.map(Mapper.map(source)));
    }
}
