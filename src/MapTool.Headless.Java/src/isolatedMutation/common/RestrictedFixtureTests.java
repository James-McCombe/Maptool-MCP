// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.util.List;
import net.rptools.maptool.server.proto.*;

/** Independent structural checks of the generated two-round wire and campaign oracle. */
public final class RestrictedFixtureTests {
    private RestrictedFixtureTests() {}
    public static void main(String[] args) {
        check(args.length == 0);
        var baseline = RestrictedFixture.initialCampaign();
        RestrictedFixture.assertBaseline(baseline);
        var timeline = RestrictedFixture.timeline(baseline);
        var schedule = RestrictedFixture.schedule(timeline);
        check(schedule.size() == 20 && timeline.frames().size() == 148 && timeline.states().size() == 149);
        check(RestrictedFixture.callbacksAfterStep(20) == 30);
        int moves = 0, nexts = 0, deltas = 0, fog = 0, chats = 0, equal = 0;
        for (int step = 0; step < 20; step++) {
            int first = RestrictedFixture.framesAfterStep(step) + 1;
            int last = RestrictedFixture.framesAfterStep(step + 1);
            var effects = (List<?>) schedule.get(step).get("effects");
            check(effects.size() == last - first + 1);
            check(step % 2 == 0 ? timeline.envelope(first).hasPutTokenMsg() : timeline.envelope(last).hasUpdateInitiativeMsg());
            for (int frame = first; frame <= last; frame++) {
                var message = timeline.envelope(frame);
                var before = timeline.campaign(frame - 1);
                var after = timeline.campaign(frame);
                check(before.toBuilder().clearZones().build().equals(after.toBuilder().clearZones().build()));
                var copyBefore = LinkedFixture.zone(before, LinkedFixture.COPY_MAP_ID);
                var copyAfter = LinkedFixture.zone(after, LinkedFixture.COPY_MAP_ID);
                check(VanillaFixture.token(copyBefore, LinkedFixture.DECOY_ID).equals(VanillaFixture.token(copyAfter, LinkedFixture.DECOY_ID)));
                if (message.hasPutTokenMsg()) moves++;
                else if (message.hasUpdateTokenPropertyMsg()) {
                    deltas++;
                    if (before.equals(after)) equal++;
                    if (step >= 10) check(before.equals(after));
                } else if (message.hasUpdateInitiativeMsg()) nexts++;
                else if (RestrictedFog.isFog(message)) fog++;
                else if (RestrictedChat.isChat(message)) {
                    chats++;
                    check(before.equals(after));
                } else throw new IllegalStateException("Unexpected fixture command");
            }
        }
        check(moves == 10 && nexts == 10 && deltas == 102 && fog == 6 && chats == 20 && equal >= 51);
        var end = LinkedFixture.zone(timeline.campaign(148), VanillaFixture.MAP_ID).getInitiative();
        check(end.getRound() == 4 && end.getCurrent() == 0);
        for (String map : RestrictedFixture.MAP_IDS) {
            var observed = LinkedFixture.zone(timeline.campaign(148), map);
            var modified = observed.toBuilder().setName("unexpected replacement").build();
            reject(() -> VanillaFixture.assertZone(observed, modified));
        }
        System.out.println("PASS restricted timeline");
    }
    private static void reject(Runnable assertion) {
        try { assertion.run(); }
        catch (IllegalStateException expected) { return; }
        throw new IllegalStateException("Restricted fixture accepted changed map");
    }
    private static void check(boolean condition) {
        if (!condition) throw new IllegalStateException("Restricted fixture regression failed");
    }
}
