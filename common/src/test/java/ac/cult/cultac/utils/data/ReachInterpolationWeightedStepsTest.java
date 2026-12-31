package ac.cult.cultac.utils.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * SteppedInterpolationHandler from 26.4 spends the weight of its queued steps over a tick count that every new target
 * restarts: three ticks for a player, the type's update interval for other living entities.
 */
class ReachInterpolationWeightedStepsTest {
    @Test
    void aPlayerArrivesInThreeTicksFrom26_4AndInItsUpdateIntervalBefore() {
        ReachInterpolationData modern = stepped(ClientVersion.V_26_4, EntityTypeIds.PLAYER);
        move(modern, EntityPositionPath.linear(new Vec3(3, 1, 0)));
        modern.tickMovement(true, true);
        assertEquals(1.0, x(modern), 1e-6);
        modern.tickMovement(true, true);
        assertEquals(2.0, x(modern), 1e-6);
        assertTrue(modern.hasActiveInterpolationTarget());
        modern.tickMovement(true, true);
        assertEquals(3.0, x(modern), 1e-9);
        assertFalse(modern.hasActiveInterpolationTarget());

        ReachInterpolationData older = stepped(ClientVersion.V_26_3, EntityTypeIds.PLAYER);
        move(older, EntityPositionPath.linear(new Vec3(3, 1, 0)));
        older.tickMovement(true, true);
        assertEquals(1.5, x(older), 1e-6);
        older.tickMovement(true, true);
        assertEquals(3.0, x(older), 1e-9);
    }

    @Test
    void aNewTargetRestartsTheTicksAndSpendsEveryQueuedStepInThem() {
        ReachInterpolationData data = stepped(ClientVersion.V_26_4, EntityTypeIds.ZOMBIE);
        move(data, EntityPositionPath.linear(new Vec3(3, 1, 0)));
        data.tickMovement(true, true);
        assertEquals(1.0, x(data), 1e-6);

        move(data, EntityPositionPath.linear(new Vec3(6, 1, 0)));
        assertEquals(3, data.remainingSteppedTicks());
        // Weights 2 and 3 over three ticks: 5/3 of weight a tick.
        data.tickMovement(true, true);
        assertEquals(1.0 + 2.0 * (5.0 / 3.0 / 2.0), x(data), 1e-5);
        data.tickMovement(true, true);
        data.tickMovement(true, true);
        assertEquals(6.0, x(data), 1e-9);
        assertFalse(data.hasActiveInterpolationTarget());
    }

    @Test
    void aSteppedPathThatStartsImmediatelyDropsWhatIsQueued() {
        var steps = List.of(
                new EntityPositionPath.Step(new Vec3(2, 1, 0), 1), new EntityPositionPath.Step(new Vec3(4, 1, 0), 1));

        ReachInterpolationData queued = stepped(ClientVersion.V_26_4, EntityTypeIds.ZOMBIE);
        move(queued, EntityPositionPath.linear(new Vec3(3, 1, 0)));
        queued.tickMovement(true, true);
        move(queued, new EntityPositionPath(new Vec3(4, 1, 0), steps, false));
        queued.tickMovement(true, true);
        // Still on the way to the first target: weights 2, 1 and 1 over three ticks.
        assertEquals(1.0 + 2.0 * (4.0 / 3.0 / 2.0), x(queued), 1e-5);

        ReachInterpolationData immediate = stepped(ClientVersion.V_26_4, EntityTypeIds.ZOMBIE);
        move(immediate, EntityPositionPath.linear(new Vec3(3, 1, 0)));
        immediate.tickMovement(true, true);
        move(immediate, new EntityPositionPath(new Vec3(4, 1, 0), steps, true));
        immediate.tickMovement(true, true);
        // From where it stands to the path's first step: weights 1 and 1 over three ticks.
        assertEquals(1.0 + 1.0 * (2.0 / 3.0), x(immediate), 1e-5);
        immediate.tickMovement(true, true);
        immediate.tickMovement(true, true);
        // The float weights of two steps need not sum to the total the last tick spends, so it can stop just short.
        assertEquals(4.0, x(immediate), 1e-6);
        assertFalse(immediate.hasActiveInterpolationTarget());
    }

    @Test
    void theFlagIsIgnoredBefore26_4() {
        var steps = List.of(new EntityPositionPath.Step(new Vec3(4, 1, 0), 1));
        ReachInterpolationData flagged = stepped(ClientVersion.V_26_3, EntityTypeIds.ZOMBIE);
        ReachInterpolationData plain = stepped(ClientVersion.V_26_3, EntityTypeIds.ZOMBIE);
        for (ReachInterpolationData data : List.of(flagged, plain)) {
            move(data, EntityPositionPath.linear(new Vec3(3, 1, 0)));
            data.tickMovement(true, true);
            move(data, new EntityPositionPath(new Vec3(4, 1, 0), steps, data == flagged));
            data.tickMovement(true, true);
        }
        assertEquals(x(plain), x(flagged));
    }

    private static void move(ReachInterpolationData data, EntityPositionPath path) {
        ReachInterpolationData.Transform at = data.nextSteppedTransform();
        // Entity#position at the packet: an idle or just-ticked handler leaves the entity where the last tick put it.
        SimpleCollisionBox box = data.getPossibleMovementLocationCombined();
        Vec3 physical = new Vec3((box.minX + box.maxX) / 2.0D, box.minY, (box.minZ + box.maxZ) / 2.0D);
        data.setPhysicalBeforePathAppend(path, 0, 0, physical, at.yaw(), at.pitch());
        data.appendPath(path, 0, 0);
    }

    private static double x(ReachInterpolationData data) {
        SimpleCollisionBox box = data.getPossibleMovementLocationCombined();
        return (box.minX + box.maxX) / 2.0D;
    }

    private static ReachInterpolationData stepped(ClientVersion version, int type) {
        CultPlayer player = mock(CultPlayer.class);
        when(player.getClientVersion()).thenReturn(version);
        player.packetStateData = new PacketStateData();
        PacketEntity entity = new PacketEntity(type, 1);
        SimpleCollisionBox start = new SimpleCollisionBox(-0.3, 1, -0.3, 0.3, 2.8, 0.3);
        ReachInterpolationData data = new ReachInterpolationData(player, start, 0, 1, 0, 0, 0, 0, 0, entity);
        assertTrue(data.usesSteppedInterpolation());
        // The path the constructor starts from the spawn box ends where it began.
        for (int tick = 0; tick < 8 && data.remainingSteppedTicks() > 0; tick++) data.tickMovement(true, true);
        assertEquals(0, data.remainingSteppedTicks());
        return data;
    }
}
