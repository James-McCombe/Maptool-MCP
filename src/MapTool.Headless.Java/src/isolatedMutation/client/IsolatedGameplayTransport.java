// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import net.rptools.clientserver.simple.connection.Connection;
import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.ZoneDto;

/** Independent restriction for the callback fixture's four approvals and five native writes. */
final class IsolatedGameplayTransport extends IsolatedEncounterTransport {
    private static final int OPERATIONS = 4;

    IsolatedGameplayTransport(Connection delegate, String username, IsolatedEncounterClient.Report report) {
        super(delegate, username, report, OPERATIONS, GameplayFixture.framesAfterStep(OPERATIONS));
    }

    @Override protected int framesAfterStep(int completedOperations) {
        return GameplayFixture.framesAfterStep(completedOperations);
    }

    @Override protected ZoneDto fixtureBaseline(ZoneDto observed) {
        return VanillaFixture.baselineFor(observed);
    }

    @Override protected ZoneDto fixtureZone(ZoneDto baseline, int frame) {
        return GameplayFixture.expectedZone(baseline, frame);
    }

    @Override protected Message fixtureEnvelope(ZoneDto baseline, int frame) {
        return GameplayFixture.envelope(baseline, frame);
    }
}
