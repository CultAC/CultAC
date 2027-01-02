package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static ac.cult.cultac.network.JavaTickFixture.vec3d;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import ac.cult.cultac.utils.enums.BoatEntityStatus;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * FishingHook#pullEntity adds 0.1 of the owner's position less the hook's to the hooked player's delta movement. A
 * flying hook moves by its own delta movement every client tick (0.03 gravity first, 0.92 inertia after) and stops on
 * the ground and against a wall; one that gains a hooked entity stops, and only its next tick sets it on that entity's
 * Entity#getY(0.8).
 */
class JavaFishingHookPullTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final int OWNER = 100;
    private static final int HOOK = 101;
    private static final int BOAT = 102;
    private static final byte PULL = 31;
    /** A boat's float height for a source block's surface. */
    private static final Vec3 BOAT_AT = new Vec3(0.5, FLOOR_Y + 1.523264312744146, 0.5);
    private static final Vec3 STANDING = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 GROUNDED = new Vec3(0, -0.0784000015258789, 0);
    private static final Vec3 OWNER_AT = new Vec3(3.5, FLOOR_Y, 0.5);
    private static final Vec3 HOOK_AT = new Vec3(0.5, FLOOR_Y + 2.0, -1.5);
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
        V_26_4(ProtocolVersion.V26_4, ClientVersion.V_26_4),
        V_26_4_1(ProtocolVersion.V26_4, ClientVersion.V_26_4_1);

        final ProtocolVersion protocol;
        final ClientVersion client;

        Client(ProtocolVersion protocol, ClientVersion client) {
            this.protocol = protocol;
            this.client = client;
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void aPullAfterTheHookReachedThePlayerPullsFromThePlayer(Client client) throws Exception {
        try (var f = flown(client)) {
            hook(f, f.player.entityID);
            for (int tick = 0; tick < 2; tick++) assertTrue(exact(f.tick(STANDING, true)));
            pull(f);
            assertFlags(f.tick(STANDING.add(PULL_FROM_THE_FLOWN_HOOK), true));
        }
    }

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

    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookBelowTheWorldPulledFromItsFlightFlags(Client client) throws Exception {
        try (var f = new JavaTickFixture(client.protocol, client.client)) {
            flown(f, belowWorld(f), HOOK_VELOCITY);
            hook(f, f.player.entityID);
            pull(f);
            assertFlags(f.tick(STANDING.add(PULL_FROM_THE_FLOWN_HOOK), true));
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

    /** From 26.3 a hook pulls a boat its own rider casts it at, and one another player hooks. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aHookPullsTheBoatThePlayerRows(Client client) throws Exception {
        boolean pulls = client.client.isNewerThanOrEquals(ClientVersion.V_26_3);
        for (boolean own : new boolean[] {true, false}) {
            for (double share : new double[] {0.0, 1.0, 1.5}) {
                try (var f = floatingBoat(client)) {
                    int owner = own ? f.player.entityID : OWNER;
                    if (!own) f.addRemotePlayer(OWNER, OWNER_AT, GameMode.SURVIVAL);
                    spawn(f, HOOK, "minecraft:fishing_bobber", BOAT_AT.add(0, 0.3, 0), Vec3.ZERO, owner);
                    hook(f, BOAT);
                    for (int tick = 0; tick < 3; tick++) assertTrue(exact(f.rideTick(BOAT_AT, false)));
                    pull(f);
                    // AbstractBoat.getPassengerAttachmentPoint and Player.DEFAULT_VEHICLE_ATTACHMENT seat the rider.
                    Vec3 from = own ? BOAT_AT.add(0, 0.5625 / 3.0 - 0.6, 0) : OWNER_AT;
                    Vec3 pull = from.subtract(BOAT_AT.add(0, 0.5625 * 0.8, 0)).scale(0.1 * share);
                    PredictionResult r =
                            f.rideTick(BOAT_AT.add(pull.x * 0.9F, pull.y * 0.75, pull.z * 0.9F), false);
                    boolean allowed = share == 0.0 || pulls && share == 1.0;
                    assertEquals(allowed, exact(r), (own ? "own" : "other") + " share " + share + " " + describe(r));
                }
            }
        }
    }

    /** Entity#rideTick zeroes the delta movement of a rider, so a pull on it does not last until it dismounts. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aRideTickDropsThePullOnTheRider(Client client) throws Exception {
        try (var f = floatingBoat(client)) {
            f.addRemotePlayer(OWNER, OWNER_AT, GameMode.SURVIVAL);
            spawn(f, HOOK, "minecraft:fishing_bobber", BOAT_AT.add(0, 0.3, 0), Vec3.ZERO, OWNER);
            hook(f, f.player.entityID);
            for (int pulls = 0; pulls < 3; pulls++) pull(f);
            assertEquals(3, f.player.compensatedEntities.fishingRodPulls.size());
            f.rideTick(BOAT_AT, false);
            assertEquals(0, f.player.compensatedEntities.fishingRodPulls.size());
        }
    }

    private static JavaTickFixture floatingBoat(Client client) throws Exception {
        var f = new JavaTickFixture(client.protocol, client.client);
        f.water(new BlockPos(-4, FLOOR_Y, -4), new BlockPos(4, FLOOR_Y + 1, 4));
        f.place(BOAT_AT, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(BOAT, EntityTypeIds.OAK_BOAT, BOAT_AT, 0, 0, 0);
        f.player.compensatedEntities.getEntity(BOAT).boatStatus = BoatEntityStatus.IN_WATER;
        f.setPassengers(BOAT, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.xRot = 0;
        f.player.yRot = 0;
        f.input(NONE);
        f.tickEnd();
        f.player.checkManager.getSimulationProcessor().seedStartingVelocity(Vec3.ZERO);
        return f;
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
