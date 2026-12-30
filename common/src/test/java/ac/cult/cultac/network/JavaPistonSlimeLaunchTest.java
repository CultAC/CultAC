package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketBlockAction;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.events.packets.worldreader.PacketWorldReaderTwentySix;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockEvent;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class JavaPistonSlimeLaunchTest {
    /** The second tick of a fall at 0.1. */
    private static final double SECOND_FALL = (-0.1 - 0.08) * 0.98F;

    private static final ServerboundPlayerInput SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double FALL = 0.0784000015258789;
    private static final double PLAYER_HALF_WIDTH = 0.6F / 2.0F;
    private static final float ICE = 0.98F;
    private static final double ICE_FRICTION = ICE * 0.91F;
    private static final float SPRINT_SPEED = (float) ((double) 0.1F * (1.0D + (double) 0.3F));
    // LivingEntity#getFrictionInfluencedSpeed on the ground and Player#getFlyingSpeed in the air, scaled by the
    // 0.98F forward impulse LivingEntity#aiStep leaves in zza.
    private static final double ICE_SPRINT = (double) 0.98F * (SPRINT_SPEED * (0.21600002F / (ICE * ICE * ICE)));
    private static final double AIR_SPRINT = (double) 0.98F * 0.025999999F;

    /**
     * A sprinting 26.1 client on ice into a slime block that a sticky piston pushes north. Minecraft#tick runs
     * the piston's first PistonMovingBlockEntity#tick after LocalPlayer#sendPosition. Its moveCollidedEntities sets
     * the Z delta movement to the north step for the slime block and shoves the player with Entity#move(PISTON),
     * whose horizontal-only delta leaves Entity#onGround false. The next travel therefore uses the flying speed and
     * the 0.91 air friction, and the tick after it slides on ice again.
     */
    @Test
    void aSlimePistonLaunchOnIceCarriesTheAirborneTravel() throws Exception {
        try (var f = new JavaTickFixture()) {
            JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", ClientVersion.V_26_1);
            int ice = REGISTRY.block("minecraft:ice").defaultState();
            for (int x = -8; x <= 8; x++) {
                for (int z = -8; z <= 8; z++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), ice);
                }
            }
            BlockPos piston = new BlockPos(0, FLOOR_Y + 1, 2);
            int stickyPiston =
                    REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "north");
            f.player.compensatedWorld.updateBlock(piston, stickyPiston);
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(0, FLOOR_Y + 1, 1),
                    REGISTRY.block("minecraft:slime_block").defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);

            Vec3 position = new Vec3(0.5, FLOOR_Y, 0.2);
            double velocity = 0.1;
            f.place(position, new Vec3(0, -FALL, velocity));
            var command = new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_SPRINTING, 0);
            new PacketEntityAction()
                    .onPlayerCommand(f.event(ServerboundPackets.PLAYER_COMMAND, command), f.player, command);

            f.input(SPRINT);
            velocity += ICE_SPRINT;
            position = position.add(new Vec3(0, 0, velocity));
            velocity *= ICE_FRICTION;
            assertExact(f.tick(position, true));

            // Level#blockEvent reaches PistonBaseBlock#triggerEvent before this tick's LocalPlayer#tick.
            blockEvent(f, piston, 0, 2, stickyPiston);
            f.input(SPRINT);
            velocity += ICE_SPRINT;
            position = position.add(new Vec3(0, 0, velocity));
            velocity *= ICE_FRICTION;
            assertExact(f.tick(position, true));

            // PistonMovingBlockEntity#moveCollidedEntities: the slime's movement area at progress 0 ends at the
            // slime's north face z = 1 and reaches deltaProgress 0.5 north of it; the shove is the entity's depth
            // into it plus 0.01.
            double shove = Math.min(position.z + PLAYER_HALF_WIDTH - 0.5, 0.5) + 0.01;
            double launched = -1.0 + AIR_SPRINT;
            position = position.add(new Vec3(0, 0, -shove + launched));
            velocity = launched * 0.91F;
            assertExact(f.tick(position, true));

            for (int tick = 0; tick < 3; tick++) {
                f.input(SPRINT);
                velocity += ICE_SPRINT;
                position = position.add(new Vec3(0, 0, velocity));
                velocity *= ICE_FRICTION;
                assertExact(f.tick(position, true));
            }
        }
    }

    /**
     * A 26.3 player jumps beside a sticky piston that pulls the stone above its head down. The player's box touches
     * the column's face without overlapping it, so PistonMovingBlockEntity#moveCollidedEntities, whose AABB#intersects
     * is strict, never shoves it, and the jump arc runs untouched.
     */
    @Test
    void aJumpBesideARetractingPistonColumnIsNotShoved() throws Exception {
        try (var f = new JavaTickFixture()) {
            BlockPos piston = new BlockPos(0, FLOOR_Y, 0);
            int stickyPiston = REGISTRY.with(
                    REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "up"),
                    "extended",
                    "true");
            int head = REGISTRY.with(
                    REGISTRY.with(REGISTRY.block("minecraft:piston_head").defaultState(), "facing", "up"),
                    "type",
                    "sticky");
            f.player.compensatedWorld.updateBlock(piston, stickyPiston);
            f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y + 1, 0), head);
            f.player.compensatedWorld.updateBlock(
                    new BlockPos(0, FLOOR_Y + 2, 0), REGISTRY.block("minecraft:stone").defaultState());
            for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);

            Vec3 position = new Vec3(1.0 + PLAYER_HALF_WIDTH, FLOOR_Y, 0.5);
            f.place(position, new Vec3(0, -FALL, 0));
            assertExact(f.tick(position, true));

            double velocity = 0.42F;
            StringBuilder trace = new StringBuilder();
            boolean exact = true;
            for (int tick = 0; tick < 6; tick++) {
                if (tick == 2) blockEvent(f, piston, 1, Direction.UP.get3DDataValue(), stickyPiston);
                f.input(tick == 0 ? JUMP : NONE);
                position = position.add(new Vec3(0, velocity, 0));
                velocity = (velocity - 0.08) * 0.98F;
                PredictionResult result = f.tick(position, false);
                trace.append(" tick ").append(tick).append(": ").append(describe(result)).append(';');
                exact &= exact(result);
            }
            assertTrue(exact, trace.toString());
        }
    }

    /**
     * A sticky piston pulls the slime block a player falls through. The block's movement area lies below the player's
     * feet, so nothing shoves it, but PistonMovingBlockEntity#moveCollidedEntities launches every entity inside the
     * block too: the next travels end on the retracting head, half a block lower each.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aPulledSlimeBlockLaunchesAPlayerInsideIt(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            fallThroughAPulledSlimeBlock(f, 0.5);
            assertExact(f.tick(new Vec3(0.5, FLOOR_Y + 1.5, 0.5), true));
            assertExact(f.tick(new Vec3(0.5, FLOOR_Y + 1.0, 0.5), true));
        }
    }

    /** The same fall along the block's face: AABB#intersects is strict, so the block launches nothing. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aPulledSlimeBlockDoesNotLaunchAPlayerBesideIt(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            double x = 1.0 + PLAYER_HALF_WIDTH;
            fallThroughAPulledSlimeBlock(f, x);
            assertRejected(f.tick(new Vec3(x, FLOOR_Y + 2.7 - 0.1 + SECOND_FALL - 1.0, 0.5), false), "VerticalOffset");
        }
    }

    /**
     * A slime block pulled up off a crawling player's head launches no one: the crawling box ends below it. From 26.3
     * a shove off the block's face could reach the same height.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aSlimeBlockPulledOffACrawlingPlayerDoesNotLaunchIt(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.place(new Vec3(0.5, FLOOR_Y, 0.5), new Vec3(0, -0.08 * 0.98F, 0));
            f.player.refreshPlayerPose(Pose.SWIMMING);
            BlockPos piston = new BlockPos(0, FLOOR_Y + 3, 0);
            int base = extendedPiston(f, piston, "down", Direction.DOWN);
            blockEvent(f, piston, 1, Direction.DOWN.get3DDataValue(), base);
            assertExact(f.tick(new Vec3(0.5, FLOOR_Y, 0.5), true));
            assertRejected(f.tick(new Vec3(0.5, FLOOR_Y + 0.9, 0.5), false), "VerticalOffset");
        }
    }

    /** Two ticks of a fall, the second in the height of a slime block that a sticky piston starts to pull. */
    private static void fallThroughAPulledSlimeBlock(JavaTickFixture f, double x) {
        double y = FLOOR_Y + 2.7;
        f.place(new Vec3(x, y, 0.5), new Vec3(0, -0.1, 0));
        y -= 0.1;
        assertExact(f.tick(new Vec3(x, y, 0.5), false));

        BlockPos piston = new BlockPos(0, FLOOR_Y, 0);
        int base = extendedPiston(f, piston, "up", Direction.UP);
        blockEvent(f, piston, 1, Direction.UP.get3DDataValue(), base);
        y += SECOND_FALL;
        assertExact(f.tick(new Vec3(x, y, 0.5), false));
    }

    /** An extended sticky piston with a slime block at its head; returns the piston's state. */
    private static int extendedPiston(JavaTickFixture f, BlockPos piston, String facing, Direction direction) {
        int base = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", facing);
        base = REGISTRY.with(base, "extended", "true");
        int head = REGISTRY.with(REGISTRY.block("minecraft:piston_head").defaultState(), "facing", facing);
        f.player.compensatedWorld.updateBlock(piston, base);
        f.player.compensatedWorld.updateBlock(piston.relative(direction), REGISTRY.with(head, "type", "sticky"));
        f.player.compensatedWorld.updateBlock(
                piston.relative(direction).relative(direction),
                REGISTRY.block("minecraft:slime_block").defaultState());
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        return base;
    }

    static void blockEvent(JavaTickFixture f, BlockPos pos, int action, int parameter, int state) {
        var packet = new ClientboundBlockEvent(pos, action, parameter, REGISTRY.blockIndex(state));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.BLOCK_EVENT, packet, false);
        new PacketBlockAction().onBlockEvent(event, f.player, packet);
        new PacketWorldReaderTwentySix().handleBlockEvent(f.player, event, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
