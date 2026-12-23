// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import net.rptools.maptool.server.proto.Message;
import net.rptools.maptool.server.proto.PathDto;
import net.rptools.maptool.server.proto.PutTokenMsg;
import net.rptools.maptool.server.proto.UpdateInitiativeMsg;
import net.rptools.maptool.server.proto.ZoneDto;

/** Expected wire and model evidence, independent of the native walker and callback code.
 * The first approval covers two ordered frames. The other three each cover one. */
public final class GameplayFixture {
    private GameplayFixture() {}

    public static int framesAfterStep(int completedOperations) {
        VanillaFixture.require(completedOperations >= 0 && completedOperations <= 4, "Unexpected gameplay step");
        return completedOperations == 0 ? 0 : completedOperations + 1;
    }

    public static ZoneDto expectedZone(ZoneDto baseline, int completedFrames) {
        VanillaFixture.assertBaseline(baseline);
        VanillaFixture.require(completedFrames >= 0 && completedFrames <= 5, "Unexpected gameplay frame");
        if (completedFrames == 0) return baseline;
        var zone = baseline.toBuilder();
        var first = VanillaFixture.token(baseline, VanillaFixture.FIRST_ID);
        var actor = first.toBuilder();
        // The approved reset returns to the original start and clears the invalid history.
        // The trap effect survives the reset, shortened movement and initiative advance.
        if (completedFrames != 3) {
            int end = completedFrames <= 2 ? 4 : 2;
            var path = PathDto.newBuilder().setPointType(PathDto.PointType.CELL_POINT)
                    .addWaypoints(VanillaFixture.point(0, 0)).addWaypoints(VanillaFixture.point(end, 0));
            for (int x = 0; x <= end; x++) path.addCells(VanillaFixture.point(x, 0));
            actor.setX(end * 50).setLastX(0).setLastY(0).setLastPath(path);
        }
        if (completedFrames >= 2) actor.putProperties("FixtureEffect", "veto-retained");
        zone.setTokens(baseline.getTokensList().indexOf(first), actor);
        if (completedFrames == 5) zone.setInitiative(baseline.getInitiative().toBuilder().setCurrent(1));
        return zone.build();
    }

    public static Message envelope(ZoneDto baseline, int frame) {
        VanillaFixture.require(frame >= 1 && frame <= 5, "Unexpected gameplay envelope");
        var after = expectedZone(baseline, frame);
        if (frame == 5) {
            return Message.newBuilder().setUpdateInitiativeMsg(UpdateInitiativeMsg.newBuilder()
                    .setList(after.getInitiative())).build();
        }
        return Message.newBuilder().setPutTokenMsg(PutTokenMsg.newBuilder().setZoneGuid(VanillaFixture.MAP_ID)
                .setToken(VanillaFixture.token(after, VanillaFixture.FIRST_ID))).build();
    }
}
