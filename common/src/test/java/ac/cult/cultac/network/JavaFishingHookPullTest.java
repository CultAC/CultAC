package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockDefinition;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHook;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * FishingHook#pullEntity adds (owner - hook) * 0.1 from the client's own hook. The first FishingHook#tick that sees
 * DATA_HOOKED_ENTITY enters HOOKED_IN_ENTITY without moving the hook, and only the next one puts it at the entity's X,
 * Y(0.8) and Z. A pull before then reads wherever the client flew the hook.
 */
class JavaFishingHookPullTest {
    private static final int OWNER = 80, HOOK = 81;

    private static final Vec3 PLAYER_AT = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);

    private static final Vec3 OWNER_AT = new Vec3(6.5, JavaTickFixture.FLOOR_Y, 0.5);

    private static final Vec3 HOOK_AT = new Vec3(2.5, JavaTickFixture.FLOOR_Y + 1, 0.5);

    @Test
    void aHookThatFollowedThePlayerPullsFromItsAttachmentExactly() throws Exception {
        try (var f = new JavaTickFixture()) {
            var hook = hookedOnPlayer(f);
            hook.onMovement(f.player);
            hook.onMovement(f.player);
            f.player.compensatedEntities.fishingPulls.finishClientTick(f.player);

            var source = hook.pullSource(f.player);
            assertNull(source.range());
            Vec3 attachment = PLAYER_AT.add(0, (double) f.player.getBukkitHeight() * 0.8, 0);
            assertEquals(List.of(attachment), source.positions());
        }
    }

    @Test
    void aHookThatHasNotFollowedYetPullsFromWhereverItMayHaveFlown() throws Exception {
        try (var f = new JavaTickFixture()) {
            var hook = hookedOnPlayer(f);
            hook.onMovement(f.player);

            var source = hook.pullSource(f.player);
            assertNotNull(source.range());
            Vec3 centre = source.positions().getFirst();
            var region = source.range().copy().offset(centre);
            Vec3 attachment = PLAYER_AT.add(0, (double) f.player.getBukkitHeight() * 0.8, 0);
            assertTrue(region.isIntersected(point(HOOK_AT)), "where the server last put the hook: " + region);
            assertTrue(region.isIntersected(point(attachment)), "through the hooked player: " + region);
        }
    }

    private static PacketEntityHook hookedOnPlayer(JavaTickFixture f) {
        f.place(PLAYER_AT, Vec3.ZERO);
        f.addRemotePlayer(OWNER, OWNER_AT, GameMode.SURVIVAL);
        f.player.compensatedEntities.addEntity(HOOK, EntityTypeIds.FISHING_BOBBER, HOOK_AT, 0, 0, OWNER);
        var hook = assertInstanceOf(PacketEntityHook.class, f.player.compensatedEntities.getEntity(HOOK));
        hook.setAttached(f.player, f.player.entityID);
        return hook;
    }

    private static SimpleCollisionBox point(Vec3 at) {
        return new SimpleCollisionBox(at.x, at.y, at.z, at.x, at.y, at.z);
    }

    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);


    private static final byte PULL = 31;

    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);

    private static final Vec3 GROUNDED = new Vec3(0, -0.0784000015258789, 0);

    private static final Vec3 HOOK_VELOCITY = new Vec3(0.1, 0.03, 0.2);

    // Two flight ticks: (0.1, 0, 0.2), then (0.092, -0.03, 0.184); 0.1 of OWNER_AT less that hook, horizontally.
    private static final Vec3 PULL_FROM_THE_FLOWN_HOOK =
            new Vec3(0.1 * (3.5 - (0.5 + 0.1 + 0.092)), 0.0, 0.1 * (0.5 - (-1.5 + 0.2 + 0.184)));

    // 0.1 of OWNER_AT less the player's Entity#getY(0.8) point, horizontally: the pull of a hook set on the player.
    private static final Vec3 PULL_FROM_THE_PLAYER = new Vec3(0.1 * (3.5 - 0.5), 0.0, 0.0);

    enum Client {
        V_1_21_11(ProtocolVersion.V26_3, ClientVersion.V_1_21_11),
        V_26_1(ProtocolVersion.V26_3, ClientVersion.V_26_1),
        V_26_2(ProtocolVersion.V26_3, ClientVersion.V_26_2),
        V_26_3(ProtocolVersion.V26_3, ClientVersion.V_26_3),
        V_26_4(ProtocolVersion.V26_4, ClientVersion.V_26_4);

        final ProtocolVersion protocol;
        final ClientVersion client;

        Client(ProtocolVersion protocol, ClientVersion client) {
            this.protocol = protocol;
            this.client = client;
        }
    }

    @Disabled("Not ported: 9b3e3d76")
    @ParameterizedTest
    @EnumSource(Client.class)
    void aMoveBeyondThePullFromTheFloorFlags(Client client) throws Exception {
        try (var f = flown(client)) {
            ClientHook hook = ClientHook.flown(client);
            Vec3 target = new Vec3(hook.position.x + 0.2, FLOOR_Y + 0.02, hook.position.z + 0.2);
            positionSync(f, target);
            hook.interpolateTo(target);
            for (int tick = 0; tick < 6; tick++) {
                assertTrue(exact(f.tick(STANDING, true)));
                hook.tick();
            }
            hook(f, f.player.entityID);
            pull(f);
            assertFlags(f.tick(STANDING.add(hook.pull()).add(0.0, 0.0, 0.1), true));
        }
    }

    @Disabled("Not ported: 875359aa")
    @ParameterizedTest
    @EnumSource(Client.class)
    void aPullFromThePlayerWhileTheHookFloatsFlags(Client client) throws Exception {
        try (var f = floating(client, new Vec3(3.5, FLOOR_Y, -1.0))) {
            hook(f, f.player.entityID);
            for (int tick = 0; tick < 3; tick++) assertTrue(exact(f.tick(STANDING, true)));
            pull(f);
            assertFlags(f.tick(STANDING.add(PULL_FROM_THE_PLAYER.x, 0.0, -0.15), true));
        }
    }

    /** Entity#restituteMovementAfterCollisions of 26.2 leaves the hook its delta at a wall, which it floats over. */
    @Disabled("Not ported: 875359aa")
    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookFloatingAgainstABankPullsFromBesideOrBeyondIt(Client client) throws Exception {
        Vec3 velocity = new Vec3(0.0, 0.03, 1.0);
        Vec3 owner = new Vec3(3.5, FLOOR_Y, -5.0);
        for (int waited : new int[] {8, 10, 12}) {
            try (var f = new JavaTickFixture(client.protocol, client.client)) {
                f.water(new BlockPos(-3, FLOOR_Y + 2, -5), new BlockPos(3, FLOOR_Y + 2, -2));
                for (int x = -3; x <= 3; x++) block(f, new BlockPos(x, FLOOR_Y + 2, -1), BlockIds.STONE);
                flown(f, HOOK_AT, velocity, owner);
                hook(f, f.player.entityID);
                for (int tick = 0; tick < waited; tick++) assertTrue(exact(f.tick(STANDING, true)));
                pull(f);
                FloatingHook hook = new FloatingHook(client, HOOK_AT, velocity, 1);
                hook.bank = -1.0;
                for (int tick = 0; tick <= waited; tick++) hook.tick(0.5);
                PredictionResult r = f.tick(
                        STANDING.add(0.1 * (owner.x - hook.position.x), 0.0, 0.1 * (owner.z - hook.position.z)), true);
                assertTrue(exact(r), "waited " + waited + " hook " + hook.position + " " + describe(r));
            }
        }
    }

    @Disabled("Not ported: ad0d1e7d")
    @ParameterizedTest
    @EnumSource(Client.class)
    void aMoveBeyondThePullFromTheWebFlags(Client client) throws Exception {
        try (var f = new JavaTickFixture(client.protocol, client.client)) {
            block(f, new BlockPos(0, FLOOR_Y + 2, -2), BlockIds.COBWEB);
            flown(f);
            ClientHook hook = new ClientHook(client, HOOK_AT, HOOK_VELOCITY);
            hook.inWeb = true;
            hook.afterTick().afterTick();
            hook(f, f.player.entityID);
            pull(f);
            assertFlags(f.tick(STANDING.add(hook.pull()).add(0.0, 0.0, 0.1), true));
        }
    }

    /** A BOBBING hook in still water {@code depth} blocks deep from HOOK_AT's block, with an optional bank at +z. */
    private static final class FloatingHook {
        final Client client;
        final int depth;
        double bank = Double.POSITIVE_INFINITY;
        Vec3 position;
        Vec3 delta;

        FloatingHook(Client client, Vec3 at, Vec3 velocity, int depth) {
            this.client = client;
            this.depth = depth;
            position = at;
            delta = velocity.multiply(0.3, 0.2, 0.3);
        }

        void tick(double share) {
            int block = (int) Math.floor(position.y);
            int below = FLOOR_Y + 2 + depth - 1 - block;
            double water = position.z > bank || below < 0 ? 0.0 : below == 0 ? 8.0F / 9.0F : 1.0;
            double force = position.y + delta.y - block - water;
            if (Math.abs(force) < 0.01) force += Math.signum(force) * 0.1;
            Vec3 move = new Vec3(delta.x * 0.9, delta.y - force * share * 0.2, delta.z * 0.9);
            if (water <= 0.0)
                move = move.add(0.0, client.client.isNewerThanOrEquals(ClientVersion.V_26_3) ? -0.03F : -0.03, 0.0);
            double y = position.y + move.y;
            boolean onBank = position.z + ClientHook.HALF > bank && y < FLOOR_Y + 3;
            if (onBank) y = FLOOR_Y + 3;
            double z = y < FLOOR_Y + 3 ? Math.min(position.z + move.z, bank - ClientHook.HALF) : position.z + move.z;
            boolean stopped = z != position.z + move.z && client != Client.V_26_2;
            position = new Vec3(position.x + move.x, y, z);
            delta = new Vec3(
                            move.x,
                            onBank && client.client.isNewerThanOrEquals(ClientVersion.V_26_3) ? 0.0 : move.y,
                            stopped ? 0.0 : move.z)
                    .scale(0.92);
        }
    }

    /** {@link #flown} into still water: one tick to turn BOBBING, one to float. */
    private static JavaTickFixture floating(Client client) throws Exception {
        return floating(client, OWNER_AT);
    }

    private static JavaTickFixture floating(Client client, Vec3 owner) throws Exception {
        var f = new JavaTickFixture(client.protocol, client.client);
        f.water(new BlockPos(-3, FLOOR_Y + 2, -5), new BlockPos(3, FLOOR_Y + 2, 2));
        return flown(f, HOOK_AT, HOOK_VELOCITY, owner);
    }

    private static Vec3 belowWorld(JavaTickFixture f) {
        return new Vec3(HOOK_AT.x, f.player.compensatedWorld.getMinY() - 65.0, HOOK_AT.z);
    }

    private static void block(JavaTickFixture f, BlockPos at, BlockDefinition block) {
        f.player.compensatedWorld.updateBlock(at, block.defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /**
     * Judged and flagged. With no input held, InputKeys owns a move that only other keys explain; Simulation reports
     * the offset left with the keys that explain it best.
     */
    private static void assertFlags(PredictionResult result) {
        assertFalse(result.isExempt(), describe(result));
        assertTrue(
                result.getFlags().stream()
                        .anyMatch(flag -> flag.getCheck().getCheckName().equals("InputKeys")),
                describe(result));
    }

    private static void positionSync(JavaTickFixture f, Vec3 to) {
        positionSync(f, to, false);
    }

    private static void positionSync(JavaTickFixture f, Vec3 to, boolean onGround) {
        var packet = new ClientboundEntityPositionSync(HOOK, new PositionPath.Linear(vec3d(to)), 0F, 0F, onGround);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
        f.player.packetEntityReplication.onEntityPositionSync(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** A standing client, the hook's owner, and the owner's hook two client ticks into its flight. */
    private static JavaTickFixture flown(Client client) throws Exception {
        return flown(new JavaTickFixture(client.protocol, client.client));
    }

    private static JavaTickFixture flown(JavaTickFixture f) {
        return flown(f, HOOK_AT, HOOK_VELOCITY);
    }

    private static JavaTickFixture flown(JavaTickFixture f, Vec3 at, Vec3 velocity) {
        return flown(f, at, velocity, OWNER_AT);
    }

    private static JavaTickFixture flown(JavaTickFixture f, Vec3 at, Vec3 velocity, Vec3 owner) {
        f.place(STANDING, GROUNDED);
        f.input(NONE);
        assertTrue(exact(f.tick(STANDING, true)));
        f.addRemotePlayer(OWNER, owner, GameMode.SURVIVAL);
        spawn(f, HOOK, "minecraft:fishing_bobber", at, velocity, OWNER);
        for (int tick = 0; tick < 2; tick++) assertTrue(exact(f.tick(STANDING, true)));
        return f;
    }

    private static void spawn(JavaTickFixture f, int id, String type, Vec3 at, Vec3 velocity, int data) {
        var add = new ClientboundAddEntity(id, type, vec3d(at), 0, 0, data, new UUID(0, id), vec3d(velocity));
        var event =
                new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, add, false);
        f.player.packetEntityReplication.onAddEntity(event, f.player, add);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /** FishingHook#setHookedEntity's DATA_HOOKED_ENTITY, the hooked entity's id plus 1, answered through its ping. */
    private static void hook(JavaTickFixture f, int entity) {
        hookUnanswered(f, entity);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void hookUnanswered(JavaTickFixture f, int entity) {
        var packet = new EntityMetadata(
                HOOK,
                List.of(EntityMetadata.Entry.of(
                        WatchableIndexUtil.FISHING_HOOKED_ENTITY, entity + 1, new byte[0], 0, 0)));
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        f.player.packetEntityReplication.onSetEntityData(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
    }

    /** FishingHook#retrieve's broadcast event 31, answered through its trailing ping before the client's next tick. */
    private static void pull(JavaTickFixture f) {
        pullUnanswered(f);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void pullUnanswered(JavaTickFixture f) {
        var packet = new ClientboundEntityEvent(HOOK, PULL);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_EVENT, packet, false);
        f.player.packetEntityReplication.onEntityEvent(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
    }

    @SuppressWarnings("unchecked")
    private static PacketType<EntityMetadata> metadataType() {
        return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
    }

    /**
     * The client's flying FishingHook: InterpolationHandler#interpolate lerps it 1/steps of the way to its target,
     * then FishingHook#tick clips its delta movement to the first block on its ray, moves it by that less gravity up to
     * the blocks, and stops it on the ground or against a wall. The move joins the target where the moved target's box
     * stays above the floor.
     */
    private static final class ClientHook {
        static final double HALF = 0.125;
        final double gravity;
        final List<double[]> blocks = new ArrayList<>();
        float speedFactor = 1.0F;
        boolean inWeb;
        boolean stuck;
        boolean onGround;
        Vec3 position;
        Vec3 delta;
        Vec3 target;
        int steps;

        ClientHook(Client client, Vec3 at, Vec3 velocity) {
            gravity = client.client.isNewerThanOrEquals(ClientVersion.V_26_3) ? 0.03F : 0.03D;
            position = at;
            delta = velocity;
            blocks.add(new double[] {-100, FLOOR_Y - 1, -100, 100, FLOOR_Y, 100});
        }

        static ClientHook flown(Client client) {
            return flown(client, HOOK_AT, HOOK_VELOCITY);
        }

        /** Two ticks of a flight that meets nothing. */
        static ClientHook flown(Client client, Vec3 at, Vec3 velocity) {
            ClientHook hook = new ClientHook(client, at, velocity);
            hook.tick();
            hook.tick();
            return hook;
        }

        ClientHook beside(BlockPos at) {
            blocks.add(new double[] {at.x(), at.y(), at.z(), at.x() + 1, at.y() + 1, at.z() + 1});
            return this;
        }

        void interpolateTo(Vec3 to) {
            target = to;
            steps = 3;
        }

        ClientHook afterTick() {
            tick();
            return this;
        }

        void tick() {
            if (steps > 0) {
                double alpha = 1.0 / steps;
                position = new Vec3(
                        position.x + alpha * (target.x - position.x),
                        position.y + alpha * (target.y - position.y),
                        position.z + alpha * (target.z - position.z));
                steps--;
            }
            Vec3 move = delta;
            double met = rayMeets(move);
            if (met < 1.0) {
                double distance = move.length() * met;
                move = move.scale(distance * distance / move.length());
            }
            if (!onGround) move = move.add(0.0, -gravity, 0.0);
            boolean slowed = stuck;
            if (slowed) move = move.multiply(0.25, 0.05F, 0.25);
            stuck = inWeb;
            Vec3 moved = collide(move);
            if (move.y != 0.0) onGround = move.y < 0.0 && moved.y != move.y;
            position = position.add(moved);
            if (steps > 0 && target.y + moved.y >= FLOOR_Y) target = target.add(moved);
            boolean stopped = slowed || onGround || moved.x != move.x || moved.z != move.z;
            delta = stopped
                    ? Vec3.ZERO
                    : move.multiply(speedFactor, 1.0, speedFactor).scale(0.92);
        }

        /** The part of the ray along {@code by} in front of the first block, 1 when it meets none. */
        private double rayMeets(Vec3 by) {
            double first = 1.0;
            double[] from = {position.x, position.y, position.z};
            double[] step = {by.x, by.y, by.z};
            for (double[] block : blocks) {
                double enter = 0.0;
                double leave = 1.0;
                for (int axis = 0; axis < 3; axis++) {
                    if (step[axis] == 0.0) {
                        if (from[axis] <= block[axis] || from[axis] >= block[axis + 3]) enter = 2.0;
                        continue;
                    }
                    double low = (block[axis] - from[axis]) / step[axis];
                    double high = (block[axis + 3] - from[axis]) / step[axis];
                    enter = Math.max(enter, Math.min(low, high));
                    leave = Math.min(leave, Math.max(low, high));
                }
                if (enter < leave) first = Math.min(first, enter);
            }
            return first;
        }

        /** Entity#collide: y first, then the longer horizontal axis. */
        private Vec3 collide(Vec3 by) {
            double[] at = {position.x, position.y, position.z};
            double[] step = {by.x, by.y, by.z};
            int[] order = Math.abs(by.x) < Math.abs(by.z) ? new int[] {1, 2, 0} : new int[] {1, 0, 2};
            for (int axis : order) {
                for (double[] block : blocks) {
                    if (!beside(block, at, axis)) continue;
                    double low = at[axis] - (axis == 1 ? 0.0 : HALF);
                    double high = at[axis] + (axis == 1 ? 2 * HALF : HALF);
                    if (step[axis] > 0.0 && high <= block[axis]) step[axis] = Math.min(step[axis], block[axis] - high);
                    if (step[axis] < 0.0 && low >= block[axis + 3])
                        step[axis] = Math.max(step[axis], block[axis + 3] - low);
                }
                at[axis] += step[axis];
            }
            return new Vec3(step[0], step[1], step[2]);
        }

        private static boolean beside(double[] block, double[] at, int moving) {
            for (int axis = 0; axis < 3; axis++) {
                if (axis == moving) continue;
                double low = at[axis] - (axis == 1 ? 0.0 : HALF);
                double high = at[axis] + (axis == 1 ? 2 * HALF : HALF);
                if (high <= block[axis] || low >= block[axis + 3]) return false;
            }
            return true;
        }

        /** 0.1 of OWNER_AT less this hook, horizontally: the floor stops its downward part. */
        Vec3 pull() {
            return new Vec3(0.1 * (OWNER_AT.x - position.x), 0.0, 0.1 * (OWNER_AT.z - position.z));
        }
    }
}
