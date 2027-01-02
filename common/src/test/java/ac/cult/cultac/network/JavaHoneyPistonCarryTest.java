package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** PistonMovingBlockEntity#moveStuckEntities carries a player on a honey block half a block in each of its two ticks. */
class JavaHoneyPistonCarryTest {
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();
    private static final double FALL = 0.0784000015258789;
    private static final double START = 1.15;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aMovedHoneyBlockCarriesThePlayerOnIt(ClientVersion version) throws Exception {
        try (var f = pushed(version, "honey_block")) {
            boolean after = version.isNewerThanOrEquals(ClientVersion.V_26_3);
            if (!after) assertExact(stand(f, START, true));
            assertExact(stand(f, START + 0.5, !after));
            assertExact(stand(f, START + 1.0, !after));
            for (int tick = 0; tick < 3; tick++) assertExact(stand(f, START + 1.0, true));
        }
    }

    /** The travel that leaves the face beside the honey stands on it, and ends over the lower honey alone. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aHoneyBlockCarriesThePlayerWhoseTravelLeavesTheFloorBesideIt(ClientVersion version) throws Exception {
        try (var f = pushed(version, "honey_block", new Vec3(0.75, FLOOR_Y, 1.65), new Vec3(-0.1, -FALL, 0.0))) {
            assertExact(f.tick(new Vec3(0.65, FLOOR_Y, 2.15), false));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_3", "V_26_4"})
    void anotherBlockCarriesNobody(ClientVersion version) throws Exception {
        try (var f = pushed(version, "stone")) {
            if (version.isOlderThan(ClientVersion.V_26_3)) assertExact(stand(f, START, true));
            assertFalse(exact(stand(f, START + 0.5, version.isOlderThan(ClientVersion.V_26_3))));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_4", "V_1_21_11", "V_26_3", "V_26_4"})
    void aHoneyBlockCarriesNoFurtherThanItMoves(ClientVersion version) throws Exception {
        try (var f = pushed(version, "honey_block")) {
            if (version.isOlderThan(ClientVersion.V_26_3)) assertExact(stand(f, START, true));
            assertFalse(exact(stand(f, START + 0.8, version.isOlderThan(ClientVersion.V_26_3))));
        }
    }

    /** The shove leaves the player in the air: the next travel slows the crouching player's input at the speed of the air. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aHoneyBlockCarriesACrouchingPlayerWhoWalks(ClientVersion version) throws Exception {
        walkCrouchingOnMovedHoney(version, true);
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2"})
    void aHoneyBlockLeavesTheInputOfACrouchingPlayerSlow(ClientVersion version) throws Exception {
        walkCrouchingOnMovedHoney(version, false);
    }

    private static void walkCrouchingOnMovedHoney(ClientVersion version, boolean slows) throws Exception {
        try (var f = pushed(version, "honey_block")) {
            float yaw = 24.0F;
            f.player.xRot = yaw;
            Vec3 at = new Vec3(0.5, FLOOR_Y, START);
            f.input(new ServerboundPlayerInput(true, false, false, false, false, true, false));
            Vec3 first = input(0.0, 0.98, 0.1, yaw);
            at = at.add(first);
            assertExact(f.tick(at, true));
            f.input(new ServerboundPlayerInput(true, false, true, false, false, false, false));
            double slow = slows ? 0.98 * 0.3 : 0.98 * 0.5;
            Vec3 second = first.scale(0.6F * 0.91F).add(input(slow, slow, 0.02, yaw));
            at = at.add(second).add(0, 0, 0.5);
            PredictionResult carried = f.tick(at, true);
            if (slows) assertExact(carried);
            else JavaTickFixture.assertRejected(carried, "NoSneakSlow");
        }
    }

    private static Vec3 input(double left, double forward, double speed, float yaw) {
        double sin = Math.sin(Math.toRadians(yaw));
        double cos = Math.cos(Math.toRadians(yaw));
        return new Vec3((left * cos - forward * sin) * speed, 0, (forward * cos + left * sin) * speed);
    }

    /** The carry steps the player, who stands 1/16 lower on the honey, onto the floor behind it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void aHoneyBlockCarriesThePlayerUpOntoTheFloorBehindIt(ClientVersion version) throws Exception {
        for (double walk : new double[] {0.0, 0.98}) {
            Vec3 at = new Vec3(0.5, FLOOR_Y - 0.0625, 1.9);
            try (var f = pushed(version, "honey_block", at, new Vec3(0, -FALL, 0))) {
                boolean after = version.isNewerThanOrEquals(ClientVersion.V_26_3);
                f.input(new ServerboundPlayerInput(walk > 0, false, false, false, false, false, false));
                double own = walk * 0.1;
                if (!after) at = at.add(0, 0, own);
                if (!after) assertExact(f.tick(at, true));
                if (!after) own = own * 0.4 * (0.6F * 0.91F) + walk * 0.02;
                at = at.add(0, 0, 0.5 + own);
                assertExact(f.tick(at, !after));
                own = own * (after ? 0.4 * (0.6F * 0.91F) : 0.91F) + walk * 0.02;
                at = at.add(0, 0.0625, 0.5 + own);
                assertExact(f.tick(at, !after));
            }
        }
    }

    /** The travel leaves the honey, which still supports the player: Entity#checkSupportingBlock looks back along it. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_4"})
    void aHoneyBlockCarriesThePlayerWhoWalksOffItUpOntoTheFloorBehindIt(ClientVersion version) throws Exception {
        for (double past : new double[] {0.0, 0.05}) {
            Vec3 at = new Vec3(0.5, FLOOR_Y - 0.0625, 2.15);
            try (var f = pushed(version, "honey_block", at, new Vec3(0, -FALL, 0))) {
                f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
                double own = 0.098;
                if (version.isOlderThan(ClientVersion.V_26_3)) {
                    at = at.add(0, 0, own);
                    assertExact(f.tick(at, true));
                    own = own * (0.6F * 0.91F) + 0.0196;
                }
                var carried = f.tick(at.add(0, 0.0625, 0.5 + own + past), version.isOlderThan(ClientVersion.V_26_3));
                if (past == 0.0) assertExact(carried);
                else assertFalse(exact(carried));
            }
        }
    }

    /** The travel steps the player from above the honey onto the floor behind it. */
    @Test
    void aHoneyBlockCarriesThePlayerWhoStepsOffItBack() throws Exception {
        for (double past : new double[] {0.0, 0.05}) {
            Vec3 at = new Vec3(0.5, FLOOR_Y, 3.65);
            try (var f = pulledOnto(at, 0.1)) {
                f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
                var carried = f.tick(at.add(0, 0, 0.1 + 0.098 - 0.5 - past), false);
                if (past == 0.0) assertExact(carried);
                else assertFalse(exact(carried));
            }
        }
    }

    /** Neither standing nor crouching fits inside the honey, so nothing slows the input of the player who walks there. */
    @ParameterizedTest
    @ValueSource(doubles = {0.0, 0.02})
    void aPlayerWalksInsidePulledHoneyAtFullInput(double past) throws Exception {
        Vec3 at = new Vec3(0.3F, FLOOR_Y - 1, 3.5);
        try (var f = pulled(ClientVersion.V_26_4, at)) {
            f.player.xRot = 177.5F;
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(new ServerboundPlayerInput(true, false, false, false, false, false, true));
            double own = -0.98 * 0.13 * Math.cos(Math.toRadians(2.5));
            at = at.add(0, 0, own - 0.5);
            assertExact(f.tick(at, false));
            own = own * (0.6F * 0.91F) - 0.98 * 0.026 * Math.cos(Math.toRadians(2.5));
            at = at.add(0, 0, own - 0.51 - past);
            PredictionResult pushed = f.tick(at, false);
            if (past == 0.0) assertExact(pushed);
            else assertFalse(exact(pushed));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aHoneyBlockCarriesNoPlayerWhoJumpsOffIt(ClientVersion version) throws Exception {
        for (double carry : new double[] {0.0, 0.5}) {
            try (var f = pushed(version, "honey_block")) {
                f.input(new ServerboundPlayerInput(false, false, false, false, true, false, false));
                var jump = f.tick(new Vec3(0.5, FLOOR_Y + 0.42F, START + carry), false);
                if (carry == 0.0) assertExact(jump);
                else assertTrue(jump.getOffset() > 0.3, describe(jump));
            }
        }
    }

    /** The honey blocks a sticky piston pulls back carry the player that stands on the trench floor inside them. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_2", "V_26_3", "V_26_4"})
    void pulledHoneyBlocksCarryThePlayerInsideThem(ClientVersion version) throws Exception {
        Vec3 at = new Vec3(0.3F, FLOOR_Y - 1, 3.7);
        try (var f = pulled(version, at)) {
            boolean after = version.isNewerThanOrEquals(ClientVersion.V_26_3);
            if (!after) assertExact(f.tick(at, true));
            assertExact(f.tick(at.add(0, 0, -0.5), !after));
            assertExact(f.tick(at.add(0, 0, -1.0), !after));
            assertExact(f.tick(at.add(0, 0, -1.0), true));
        }
    }

    /** A player {@code at} the floor of a trench, in the two honey blocks a sticky piston starts to pull north. */
    private static JavaTickFixture pulled(ClientVersion version, Vec3 at) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        var world = f.player.compensatedWorld;
        int obsidian = REGISTRY.block("minecraft:obsidian").defaultState();
        int honey = REGISTRY.block("minecraft:honey_block").defaultState();
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 5; z++) {
                world.updateBlock(new BlockPos(x, FLOOR_Y - 2, z), obsidian);
                world.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), x == 0 ? 0 : obsidian);
            }
        }
        f.place(at, new Vec3(0, -FALL, 0));
        assertExact(f.tick(at, true));
        BlockPos piston = new BlockPos(0, FLOOR_Y - 1, 0);
        int base = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "south");
        base = REGISTRY.with(base, "extended", "true");
        int head = REGISTRY.with(REGISTRY.block("minecraft:piston_head").defaultState(), "facing", "south");
        world.updateBlock(piston, base);
        world.updateBlock(new BlockPos(0, FLOOR_Y - 1, 1), REGISTRY.with(head, "type", "sticky"));
        world.updateBlock(new BlockPos(0, FLOOR_Y - 1, 2), honey);
        world.updateBlock(new BlockPos(0, FLOOR_Y - 1, 3), honey);
        for (int tick = 0; tick < 3; tick++) world.removeInvalidPistonLikeStuff(0);
        JavaPistonSlimeLaunchTest.blockEvent(f, piston, 1, Direction.SOUTH.get3DDataValue(), base);
        return f;
    }

    /** A player {@code at} the height of the floor over the two honey blocks a sticky piston starts to pull north. */
    private static JavaTickFixture pulledOnto(Vec3 at, double speed) throws Exception {
        var f = pulled(ClientVersion.V_26_4, new Vec3(0.3F, FLOOR_Y - 1, 3.7));
        int obsidian = REGISTRY.block("minecraft:obsidian").defaultState();
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y - 1, 4), obsidian);
        f.place(at, new Vec3(0, -FALL, speed));
        return f;
    }

    /** A player on a sticky piston's face, beside the block it starts to push from under the player's center. */
    private static JavaTickFixture pushed(ClientVersion version, String block) throws Exception {
        return pushed(version, block, new Vec3(0.5, FLOOR_Y, START), new Vec3(0, -FALL, 0));
    }

    private static JavaTickFixture pushed(ClientVersion version, String block, Vec3 at, Vec3 velocity)
            throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        int obsidian = REGISTRY.block("minecraft:obsidian").defaultState();
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 4; z++) {
                for (int y = 1; y <= 2; y++) {
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - y, z), obsidian);
                }
            }
        }
        BlockPos piston = new BlockPos(0, FLOOR_Y - 1, 0);
        int base = REGISTRY.with(REGISTRY.block("minecraft:sticky_piston").defaultState(), "facing", "south");
        f.player.compensatedWorld.updateBlock(piston, base);
        f.player.compensatedWorld.updateBlock(
                new BlockPos(0, FLOOR_Y - 1, 1), REGISTRY.block("minecraft:" + block).defaultState());
        f.player.compensatedWorld.updateBlock(new BlockPos(0, FLOOR_Y - 1, 2), 0);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.place(at, new Vec3(0, -FALL, 0));
        assertExact(f.tick(at, true));
        if (velocity.x != 0 || velocity.z != 0) f.place(at, velocity);
        JavaPistonSlimeLaunchTest.blockEvent(f, piston, 0, Direction.SOUTH.get3DDataValue(), base);
        return f;
    }

    private static PredictionResult stand(JavaTickFixture f, double z, boolean onGround) {
        return f.tick(new Vec3(0.5, FLOOR_Y, z), onGround);
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
