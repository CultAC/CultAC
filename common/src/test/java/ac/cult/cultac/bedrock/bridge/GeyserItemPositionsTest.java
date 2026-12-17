package ac.cult.cultac.bedrock.bridge;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import ac.cult.blocksim.data.Box;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.protocol.BedrockCoordinateFrame;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.latency.ClientItemPositions;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.latency.LatencyUtils;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityAbsolutePacket;
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket;
import org.geysermc.geyser.entity.type.Entity;
import org.geysermc.geyser.session.GeyserSession;
import org.junit.Test;

/**
 * A Bedrock client holds a dropped item where Geyser's move puts it once it answers the latency marker written after
 * the move, and drops it at Geyser's RemoveEntityPacket, which EntityCache#removeAllEntities sends for every actor at a
 * login.
 */
public class GeyserItemPositionsTest {
    private static final BedrockCoordinateFrame ORIGIN = new BedrockCoordinateFrame(20064, 20080, 9);
    private static final long PLAYER = 3;
    private static final long ACTOR = 41;
    private static final int ITEM = 7;
    private static final float X = -29.5F, Y = 110.0F, Z = 2.5F;
    private static final Box FAR = new Box(1000, 0, 1000, 1001, 1, 1001);

    @Test
    public void aMoveOnTheGroundToTheSamePositionRestsTheItemOnlyAtTheMarkerAfterIt() {
        Harness h = new Harness();
        h.capture(move(X, Y, Z, true, false));
        assertTrue(h.items.mayIntersect(FAR));
        h.boundary();
        assertTrue("The client has not answered the marker", h.items.mayIntersect(FAR));
        h.acknowledge();
        assertFalse(h.items.mayIntersect(FAR));
        assertTrue(h.items.mayIntersect(h.near()));
    }

    @Test
    public void aTeleportedOrAirborneMoveNeverRestsTheItem() {
        Harness h = new Harness();
        h.capture(move(X, Y, Z, true, true));
        h.proven();
        assertTrue(h.items.mayIntersect(FAR));
        h.capture(move(X, Y, Z, false, false));
        h.proven();
        assertTrue(h.items.mayIntersect(FAR));
        h.capture(move(X, Y, Z, true, false));
        h.proven();
        assertFalse(h.items.mayIntersect(FAR));
    }

    @Test
    public void geysersRemovalDropsTheItemAtTheMarkerAfterIt() {
        Harness h = new Harness();
        h.capture(move(X, Y, Z, true, false));
        h.proven();
        var remove = new RemoveEntityPacket();
        remove.setUniqueEntityId(ACTOR);
        h.capture(remove);
        assertTrue(h.items.mayIntersect(h.near()));
        h.proven();
        assertFalse(h.items.mayIntersect(h.near()));
    }

    private static MoveEntityAbsolutePacket move(float x, float y, float z, boolean onGround, boolean teleported) {
        var packet = new MoveEntityAbsolutePacket();
        packet.setRuntimeEntityId(ACTOR);
        packet.setPosition(Vector3f.from(x, y, z));
        packet.setRotation(Vector3f.ZERO);
        packet.setOnGround(onGround);
        packet.setTeleported(teleported);
        return packet;
    }

    private static final class Harness {
        final GeyserSession session = mock(GeyserSession.class, RETURNS_DEEP_STUBS);
        final CultPlayer player = mock(CultPlayer.class);
        final GeyserEntityPositions positions = new GeyserEntityPositions();
        final ClientItemPositions items = new ClientItemPositions();
        final List<Runnable> acknowledgements = new ArrayList<>();
        final Vec3 at = ORIGIN.toWorld(new Vec3(X, Y, Z));

        Harness() {
            when(session.getPlayerEntity().geyserId()).thenReturn(PLAYER);
            Entity translated = mock(Entity.class);
            when(translated.getEntityId()).thenReturn(ITEM);
            when(session.getEntityCache().getEntityByGeyserId(ACTOR)).thenReturn(translated);
            CompensatedEntities entities = mock(CompensatedEntities.class);
            try {
                var field = CompensatedEntities.class.getDeclaredField("clientItems");
                field.setAccessible(true);
                field.set(entities, items);
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
            when(entities.getTrackedEntity(ITEM)).thenReturn(new TrackerData(at.x, at.y, at.z, 0, 0, EntityTypeIds.ITEM, 1));
            player.compensatedEntities = entities;
            player.latencyUtils = mock(LatencyUtils.class);
            // The marker's answer has arrived by the time its batch runs.
            doAnswer(call -> {
                        ((Runnable) call.getArgument(1)).run();
                        return null;
                    })
                    .when(player.latencyUtils)
                    .addRealTimeTask(anyInt(), any());
            doAnswer(call -> acknowledgements.add(call.getArgument(1)))
                    .when(player)
                    .addBedrockTransactionTask(any(), any());
            items.addSent(ITEM, at.x, at.y, at.z);
            items.handled(ITEM);
        }

        Box near() {
            return new Box(at.x - 0.5, at.y, at.z - 0.5, at.x + 0.5, at.y + 1, at.z + 0.5);
        }

        void capture(BedrockPacket packet) {
            positions.capture(session, player, packet, ORIGIN);
        }

        void boundary() {
            try {
                var constructor = CultPlayer.BedrockTransaction.class.getDeclaredConstructor(int.class, int.class);
                constructor.setAccessible(true);
                positions.boundary(player, constructor.newInstance(0, 0));
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
        }

        void acknowledge() {
            acknowledgements.forEach(Runnable::run);
            acknowledgements.clear();
        }

        void proven() {
            boundary();
            acknowledge();
        }
    }
}
