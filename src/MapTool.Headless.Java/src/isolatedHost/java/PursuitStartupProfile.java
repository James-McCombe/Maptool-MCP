// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.rptools.maptool.server.Mapper;
import net.rptools.maptool.server.proto.CampaignDto;
import net.rptools.maptool.server.proto.drawing.AreaDto;

/** Exact recorded native-copy evidence for the separately byte-pinned pursuit save. */
final class PursuitStartupProfile {
    static final String CAMPAIGN = CampaignPreflight.PF2E_PURSUIT_SHA256;
    static final String ORPHANS = "c82a25a16fb8b4ce531fbb26809deacc79f2e37f79e1ebe8c71078f3529c1654";
    static final String FIRST_UNION = "2ea268707ca63677adeff2283534e01552f6cac46963e562d0d852e314fb45fe";
    private static final Pins PINS = new Pins(
            "6550633e7a90beeab86373f066070feb1866f70263d3c79e5b2e5cbcdf15f325",
            "f8190f86886487f23bda5e051bc1695306b69bfef5517caf62a12730886cd731",
            "894b30edcd7fc6a175883d10e2398f47339fcd8eba547c36b9aac03744466e97",
            "98e78423f7adb7da1f31e04978a76db863cddb2c5aefef3179187b764ad1dd17",
            "69f55ca56e5b71a813775adc829318617995b16357df5c5e3d8d6f80b2142110",
            "98e78423f7adb7da1f31e04978a76db863cddb2c5aefef3179187b764ad1dd17",
            Set.of(new Shape(88, 86), new Shape(8089, 9742)));
    static final Map<String, Long> GLOBAL_MOVE_PATHS = Map.of(
            "campaign.zones[].exposed_area.path.segments[].move_to.point_0.x", 41L,
            "campaign.zones[].exposed_area.path.segments[].move_to.point_0.y", 41L,
            "campaign.zones[].exposed_area.path.segments[].move_to.presence", 1017L);

    private PursuitStartupProfile() {}

    record Shape(int source, int hosted) {}
    private record ZoneHistoryKey(String zoneId, String key) {}
    record Pins(String sourceActive, String personalActive, String hostedActive,
                String sourceGlobal, String personalGlobal, String hostedGlobal, Set<Shape> changes) {
        Pins { changes = Set.copyOf(changes); }
    }

    static boolean activeMatches(CampaignDto source, CampaignDto personal, CampaignDto hosted, boolean orphanOmission) {
        return orphanOmission && activeMatches(source, personal, hosted, PINS);
    }

    // Synthetic tests use independent pins and shapes; production calls only the literal pin set.
    static boolean activeMatches(CampaignDto source, CampaignDto personal, CampaignDto hosted, Pins pins) {
        try {
            source = HostCopyFields.normalize(source);
            personal = HostCopyFields.normalize(personal);
            hosted = HostCopyFields.normalize(hosted);
            if (!aligned(source, personal, hosted)
                    || !HostCopyTransition.activeHistoryDigest(source).equals(pins.sourceActive())
                    || !HostCopyTransition.activeHistoryDigest(personal).equals(pins.personalActive())
                    || !HostCopyTransition.activeHistoryDigest(hosted).equals(pins.hostedActive())) return false;
            var oldKeys = new HashSet<String>();
            for (var previous : java.util.List.of(source, personal)) {
                for (var zone : previous.getZonesList()) {
                    oldKeys.addAll(zone.getExposedAreaMetaMap().keySet());
                    zone.getTokensList().forEach(token -> oldKeys.add(token.getExposedAreaGuid()));
                }
            }
            var hostedKeys = new HashSet<String>();
            // Source exposure keys are native zone-local identifiers. Across-map copies may
            // share a key, while the freshly regenerated hosted GUIDs must be globally unique.
            var sourceActiveKeys = new HashSet<ZoneHistoryKey>();
            var changes = new HashSet<Shape>();
            int count = 0;
            for (int z = 0; z < source.getZonesCount(); z++) {
                var a = source.getZones(z);
                var b = personal.getZones(z);
                var c = hosted.getZones(z);
                for (int t = 0; t < a.getTokensCount(); t++) {
                    String oldKey = a.getTokens(t).getExposedAreaGuid();
                    String personalKey = b.getTokens(t).getExposedAreaGuid();
                    String newKey = c.getTokens(t).getExposedAreaGuid();
                    var oldArea = a.getExposedAreaMetaMap().get(oldKey);
                    var personalArea = b.getExposedAreaMetaMap().get(personalKey);
                    var newArea = c.getExposedAreaMetaMap().get(newKey);
                    if (!oldKey.equals(personalKey) || present(oldArea) != present(personalArea)
                            || present(oldArea) != present(newArea)) return false;
                    if (!present(oldArea)) continue;
                    if (!sourceActiveKeys.add(new ZoneHistoryKey(a.getId(), oldKey)) || !newKey.matches("[0-9A-F]{32}")
                            || oldKeys.contains(newKey) || !hostedKeys.add(newKey)
                            || !personalArea.equals(Mapper.map(Mapper.map(oldArea)))) return false;
                    count++;
                    if (!oldArea.equals(newArea) && !changes.add(shape(oldArea, newArea))) return false;
                }
            }
            return count == 3 && changes.equals(pins.changes());
        } catch (RuntimeException error) {
            return false;
        }
    }

    static boolean globalMatches(CampaignDto source, CampaignDto personal, CampaignDto hosted) {
        return globalMatches(source, personal, hosted, PINS);
    }

    static boolean globalMatches(CampaignDto source, CampaignDto personal, CampaignDto hosted, Pins pins) {
        try {
            source = HostCopyFields.normalize(source);
            personal = HostCopyFields.normalize(personal);
            hosted = HostCopyFields.normalize(hosted);
            if (!aligned(source, personal, hosted)
                    || !HostCopyTransition.globalExposureDigest(source).equals(pins.sourceGlobal())
                    || !HostCopyTransition.globalExposureDigest(personal).equals(pins.personalGlobal())
                    || !HostCopyTransition.globalExposureDigest(hosted).equals(pins.hostedGlobal())) return false;
            for (int z = 0; z < source.getZonesCount(); z++) {
                var a = source.getZones(z);
                var b = personal.getZones(z);
                var c = hosted.getZones(z);
                var before = a.hasExposedArea() ? a.getExposedArea() : null;
                var middle = b.hasExposedArea() ? b.getExposedArea() : null;
                var after = c.hasExposedArea() ? c.getExposedArea() : null;
                if (!java.util.Objects.equals(before, after)
                        || (!java.util.Objects.equals(middle, before) && (before == null || middle == null
                        || !middle.equals(Mapper.map(Mapper.map(before)))))) return false;
                if (before != null && !Mapper.map(before).equals(Mapper.map(after))) return false;
            }
            return true;
        } catch (RuntimeException error) {
            return false;
        }
    }

    static boolean reviewedShape(AreaDto source, AreaDto hosted) {
        return present(source) && present(hosted) && !source.equals(hosted) && PINS.changes().contains(shape(source, hosted));
    }

    static boolean replayMatches(String source, String first, String second, int firstChanges, int secondChanges,
                                 long firstSource, long firstTarget, long secondSource, long secondTarget) {
        return PINS.sourceActive().equals(source) && FIRST_UNION.equals(first) && PINS.hostedActive().equals(second)
                && firstChanges == 2 && secondChanges == 2 && firstSource == 8177 && firstTarget == 8828
                && secondSource == 8177 && secondTarget == 9828;
    }

    private static boolean aligned(CampaignDto source, CampaignDto personal, CampaignDto hosted) {
        return source.getId().equals(personal.getId()) && source.getId().equals(hosted.getId())
                && HostCopyFields.zoneIds(source).equals(HostCopyFields.zoneIds(personal))
                && HostCopyFields.zoneIds(source).equals(HostCopyFields.zoneIds(hosted))
                && HostCopyFields.tokenIds(source).equals(HostCopyFields.tokenIds(personal))
                && HostCopyFields.tokenIds(source).equals(HostCopyFields.tokenIds(hosted));
    }

    private static boolean present(AreaDto area) {
        return area != null && area.getPath().getSegmentsCount() != 0;
    }

    private static Shape shape(AreaDto source, AreaDto hosted) {
        return new Shape(source.getPath().getSegmentsCount(), hosted.getPath().getSegmentsCount());
    }
}
