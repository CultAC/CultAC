package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.worldreader.PacketWorldReaderTwentySix;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.WorldPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A travel after an Entity#move of a piston or an opening shulker starts from the motion the last packet set and off the
 * supporting block: for a player on foot, a horse or a boat the player rides, and one the player only sits on.
 */
class PushedStartVersionsTest {
    private static final int SHULKER = 100;
    private static final int VEHICLE = 101;
    private static final int DRIVER = 102;
    private static final double HORSE_HALF = 1.3964844F / 2.0;
    private static final double BOAT_HALF = 1.375F / 2.0;
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final Vec3 MOTION = new Vec3(0, 0.2, 0.05);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aPlayerOnFootPushedByAShulkerKeepsTheLastMotion(ClientVersion version) throws Exception {
        try (var f = besideShulker(version)) {
            Vec3 at = new Vec3(1.001 + 0.6F / 2.0, FLOOR_Y, 0.5);
            // A respawn in the same level adds the player behind the entities already there.
            f.player.compensatedEntities.appendSelfToClientTickOrder();
            f.place(at, Vec3.ZERO);
            f.input(NONE);
            for (int tick = 0; tick < 4; tick++) assertExact(f.tick(at, true), "still " + tick);
            // The ground and its friction are the last tick's; the shove takes the player off both.
            motion(f, f.player.entityID);
            peek(f);
            follow(version, at, (to, ground) -> f.tick(to, ground), 0.6F / 2.0);
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiddenHorsePushedByAShulkerKeepsTheLastMotion(ClientVersion version) throws Exception {
        try (var f = besideShulker(version)) {
            Vec3 at = new Vec3(1.001 + HORSE_HALF, FLOOR_Y, 0.5);
            mount(f, at, true);
            for (int tick = 0; tick < 6; tick++) assertExact(f.rideTick(at, tick != 0), "still " + tick);
            motion(f, VEHICLE);
            peek(f);
            follow(version, at, (to, ground) -> f.rideTick(to, ground), HORSE_HALF);
        }
    }

    /** AbstractBoat#floatBoat reads the ground under the boat itself, so its friction follows the lift, not the last tick. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aRiddenBoatPushedByAShulkerKeepsTheLastMotion(ClientVersion version) throws Exception {
        try (var f = besideShulker(version)) {
            Vec3 at = new Vec3(1.001 + BOAT_HALF, FLOOR_Y, 0.5);
            sit(f, EntityTypeIds.OAK_BOAT, at, List.of(f.player.entityID));
            for (int tick = 0; tick < 6; tick++) assertExact(f.rideTick(at, true), "still " + tick);
            motion(f, VEHICLE);
            peek(f);
            Vec3 velocity = MOTION;
            float peek = 0;
            for (int tick = 0; tick < 12; tick++) {
                float before = physical(version, peek);
                peek = Math.min(peek + 0.05F, 0.4F);
                float after = physical(version, peek);
                if (at.x - BOAT_HALF < 1 + after) at = at.add(after - before, 0, 0);
                velocity = floated(at, velocity);
                double landed = Math.max(at.y + velocity.y, FLOOR_Y);
                boolean ground = landed != at.y + velocity.y;
                at = new Vec3(at.x, landed, at.z + velocity.z);
                assertExact(f.rideTick(at, ground), version + " tick " + tick);
                if (ground) velocity = new Vec3(0, 0, velocity.z);
            }
        }
    }

    /**
     * Another player steers the boat until the slime block pushed it. Through 26.2 that sets the motion behind the
     * boat's tick, so the local player, who steers it from the next one on, travels with it.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aBoatItsDriverLeftGoesOnWithTheLastMotion(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.player.compensatedWorld.applyClientTime(new WorldPackets.TimeUpdate(24_000L, Map.of()));
            Vec3 at = new Vec3(BOAT_HALF + 0.1, FLOOR_Y, 0.5);
            f.addRemotePlayer(DRIVER, at, GameMode.SURVIVAL);
            sit(f, EntityTypeIds.OAK_BOAT, at, List.of(DRIVER, f.player.entityID));
            for (int tick = 0; tick < 6; tick++) f.rideTick();
            slime(f);
            for (int tick = 0; tick < 2; tick++) {
                at = at.add(Math.min(0.5 * (tick + 1) - (at.x - BOAT_HALF), 0.5) + 0.01, 0, 0);
                f.rideTick();
            }
            f.setPassengers(VEHICLE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            boolean moving = version.isOlderThan(ClientVersion.V_26_3);
            Vec3 velocity = new Vec3(moving ? 1 : 0, 0, 0);
            for (int tick = 0; tick < 4; tick++) {
                velocity = floated(at, velocity);
                at = at.add(velocity.x, 0, 0);
                assertExact(f.rideTick(at, true), version + " tick " + tick);
                velocity = new Vec3(velocity.x, 0, 0);
            }
        }
    }

    /** AbstractBoat#floatBoat over the stone floor or in the air. */
    private static Vec3 floated(Vec3 at, Vec3 velocity) {
        float friction = at.y - 0.001 < FLOOR_Y ? 0.6F : 0.9F;
        return new Vec3(velocity.x * friction, velocity.y - 0.04, velocity.z * friction);
    }

    private interface Report {
        PredictionResult tick(Vec3 to, boolean ground);
    }

    /** Six ticks of LivingEntity#travelInAir without input, each after the shulker's own tick. */
    private static void follow(ClientVersion version, Vec3 at, Report report, double half) {
        Vec3 velocity = MOTION;
        float peek = 0;
        for (int tick = 0; tick < 6; tick++) {
            float before = physical(version, peek);
            peek = Math.min(peek + 0.05F, 0.4F);
            float after = physical(version, peek);
            if (at.x - half < 1 + after) at = at.add(after - before, 0, 0);
            double landed = Math.max(at.y + velocity.y, FLOOR_Y);
            boolean ground = landed != at.y + velocity.y;
            at = new Vec3(at.x, landed, at.z + velocity.z);
            assertExact(report.tick(at, ground), version + " tick " + tick);
            if (ground) return;
            velocity = new Vec3(0, (velocity.y - 0.08) * (double) 0.98F, velocity.z * (double) 0.91F);
        }
    }

    /** Through 26.2 the slime block sets the motion of the horse, which starts to travel once it has its saddle. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3"})
    void aSaddledHorseGoesOnWithThePushItTookUnsaddled(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.player.compensatedWorld.applyClientTime(new WorldPackets.TimeUpdate(24_000L, Map.of()));
            Vec3 at = new Vec3(HORSE_HALF + 0.1, FLOOR_Y, 0.5);
            mount(f, at, false);
            for (int tick = 0; tick < 6; tick++) f.rideTick();
            slime(f);
            double x = 0;
            boolean pushedMotion = version.isOlderThan(ClientVersion.V_26_3);
            for (int tick = 0; tick < 4; tick++) {
                x = Math.abs(x * 0.98) < 0.003 ? 0 : x * 0.98;
                if (tick < 2) {
                    double inside = 0.5 * (tick + 1) - (at.x - HORSE_HALF);
                    at = at.add(Math.min(inside, 0.5) + 0.01, 0, 0);
                    if (pushedMotion) x = 1;
                }
                f.rideTick();
            }
            ((PacketEntityHorse) f.player.compensatedEntities.getEntity(VEHICLE)).hasSaddle = true;
            double y = 0;
            boolean onGround = true;
            for (int tick = 0; tick < 4; tick++) {
                double friction = onGround ? 0.6F * 0.91F : 0.91F;
                onGround = y < 0;
                at = at.add(x, 0, 0);
                assertExact(f.rideTick(at, onGround), version + " saddled " + tick);
                x = Math.abs(x * friction) < 0.003 ? 0 : x * friction;
                y = -0.08 * (double) 0.98F;
            }
        }
    }

    private static void slime(JavaTickFixture f) {
        BlockRegistry blocks = DataTables.defaults().registry();
        BlockPos base = new BlockPos(-2, FLOOR_Y, 0);
        int piston = blocks.with(blocks.block("minecraft:piston").defaultState(), "facing", "east");
        f.player.compensatedWorld.updateBlock(base, piston);
        f.player.compensatedWorld.updateBlock(
                base.east(), blocks.block("minecraft:slime_block").defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff();
        var packet = new ClientboundBlockEvent(base, 0, 5, blocks.blockIndex(piston));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.BLOCK_EVENT, packet, false);
        new PacketWorldReaderTwentySix().handleBlockEvent(f.player, event, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void mount(JavaTickFixture f, Vec3 at, boolean saddle) {
        sit(f, EntityTypeIds.HORSE, at, List.of(f.player.entityID));
        ((PacketEntityHorse) f.player.compensatedEntities.getEntity(VEHICLE)).hasSaddle = saddle;
    }

    private static void sit(JavaTickFixture f, int type, Vec3 at, List<Integer> riders) {
        f.place(at, Vec3.ZERO);
        f.player.compensatedEntities.addEntity(VEHICLE, type, at, 0, 0, 0);
        f.player.compensatedEntities.getEntity(VEHICLE).onGround = true;
        f.setPassengers(VEHICLE, riders);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.input(NONE);
    }

    private static JavaTickFixture besideShulker(ClientVersion version) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.compensatedWorld.applyClientTime(new WorldPackets.TimeUpdate(24_000L, Map.of()));
        // ClientLevel#tickEntities runs the entities in the order they were added.
        f.player.compensatedEntities.addEntity(
                SHULKER, EntityTypeIds.SHULKER, new Vec3(0.5, FLOOR_Y, 0.5), 0, 0, 0);
        metadata(
                f,
                new EntityMetadata.Entry(
                        WatchableIndexUtil.SHULKER_ATTACH_FACE,
                        Direction.WEST,
                        ByteBuffer.wrap(new byte[] {
                            (byte) WatchableIndexUtil.SHULKER_ATTACH_FACE, 11, (byte) Direction.WEST.ordinal()
                        })));
        return f;
    }

    private static void motion(JavaTickFixture f, int entity) {
        f.player.sendTransaction();
        var packet = new ClientboundEntityMotion(entity, new Vec3d(MOTION.x, MOTION.y, MOTION.z));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_MOTION, packet, false);
        f.player.packetEntityReplication.onSetEntityMotion(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void peek(JavaTickFixture f) {
        metadata(f, EntityMetadata.Entry.byteValue(WatchableIndexUtil.SHULKER_PEEK, (byte) 40));
    }

    private static void metadata(JavaTickFixture f, EntityMetadata.Entry entry) {
        var packet = new EntityMetadata(SHULKER, List.of(entry));
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        f.player.packetEntityReplication.onSetEntityData(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    @SuppressWarnings("unchecked")
    private static PacketType<EntityMetadata> metadataType() {
        return (PacketType<EntityMetadata>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == EntityMetadata.class)
                .findFirst()
                .orElseThrow();
    }

    /** Shulker#getPhysicalPeek. */
    private static float physical(ClientVersion version, float amount) {
        return 0.5F - VanillaMath.sin(version, (0.5F + amount) * (float) Math.PI) * 0.5F;
    }

    private static void assertExact(PredictionResult result, String name) {
        assertFalse(result.isExempt(), name + ": " + describe(result));
        assertTrue(exact(result), name + ": " + describe(result));
    }
}
