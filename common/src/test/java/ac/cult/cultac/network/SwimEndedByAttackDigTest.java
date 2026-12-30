package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.network.ServerUseLimitTest.Session;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Player#causeExtraKnockback clears the sprint flag in Minecraft#handleKeybinds, so the tick's Entity#updateSwimming
 * ends the swim and its Player#updatePlayerPose stands or crouches the player. LocalPlayer#aiStep may sprint again in
 * between, unsent. The next tick picks from that pose, and from inside a block VoxelShape#clip reports the face
 * opposite the look.
 */
class SwimEndedByAttackDigTest {
    private static final ClientVersion[] VERSIONS = {ClientVersion.V_1_21_11, ClientVersion.V_26_2};
    private static final int COBWEB = state("cobweb");
    private static final int STONE = state("stone");
    private static final int WATER = state("water");
    private static final int TARGET = 77;
    private static final int STAND = 78;
    private static final ServerboundPlayerInput SNEAK_LEFT =
            new ServerboundPlayerInput(false, false, true, false, false, true, true);
    /** The recorded swimmers, moved to the fixture's floor. */
    private static final Vec3 IN_COBWEB = new Vec3(0.5548265793825, FLOOR_Y, 0.44235242042);

    private static final Vec3 COBWEB_ATTACK_END = new Vec3(0.6828252059018, FLOOR_Y, 0.362111391232);
    private static final Vec3 UNDER_STONE = new Vec3(0.1073182985516, FLOOR_Y, 0.76611964958);
    private static final Vec3 STONE_ATTACK_END = new Vec3(0.0730478343836, FLOOR_Y, 0.818665020284);
    /** The cell of the crouching and the standing eye; the swimming eye is in the cell below. */
    private static final BlockPos EYES = new BlockPos(0, FLOOR_Y + 1, 0);

    @Test
    void aDigOfTheCobwebAroundTheCrouchingEyeIsVisible() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var s = swimming(version, IN_COBWEB, -89.79941F)) {
                s.f.player.compensatedWorld.updateBlock(EYES, COBWEB);
                attack(s);
                s.f.input(SNEAK_LEFT);
                s.f.command(PlayerCommandAction.STOP_SPRINTING);
                look(s, -89.15195F, -5.414597F);
                endAt(s, COBWEB_ATTACK_END);
                assertEquals(Pose.SWIMMING, s.f.player.pose, version.toString());
                assertEquals(Pose.CROUCHING, s.f.player.swimState.poseOutOfSwim(), version.toString());

                look(s, -88.42355F, -8.247082F);
                s.dig(EYES, Direction.WEST);
                assertFalse(s.flags.containsKey("BreakVisibility"), version + " " + s.flags);
            }
        }
    }

    /** The stone arrives after the attack tick, whose Player#updatePlayerPose still found room to crouch. */
    @Test
    void aDigOfStoneThatFormedAroundTheCrouchingEyeIsVisible() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var s = swimming(version, UNDER_STONE, -3.79306F)) {
                attack(s);
                s.f.input(SNEAK_LEFT);
                look(s, -7.185883F, -33.27029F);
                endAt(s, STONE_ATTACK_END);
                assertTrue(s.f.player.isSprinting, "the client sprints again unsent");

                s.f.player.compensatedWorld.updateBlock(EYES, STONE);
                look(s, -8.111206F, -29.774717F);
                s.dig(EYES, Direction.NORTH);
                assertFalse(s.flags.containsKey("BreakVisibility"), version + " " + s.flags);
            }
        }
    }

    /**
     * Player#updatePlayerPose changes nothing while not even the swimming box fits: a player buried in the tick after
     * the attack keeps the pose that one left, however long it stays buried.
     */
    @Test
    void aBuriedPlayerKeepsThePoseOutOfTheSwim() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var s = buried(version)) {
                assertEquals(Pose.SWIMMING, s.f.player.pose, version.toString());
                assertEquals(Pose.CROUCHING, s.f.player.swimState.poseOutOfSwim(), version.toString());

                s.dig(EYES, Direction.NORTH);
                assertFalse(s.flags.containsKey("BreakVisibility"), version + " " + s.flags);
            }
        }
    }

    @Test
    void aBuriedPlayerDigsNothingButTheBlocksAroundItsEyes() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var s = buried(version)) {
                s.dig(EYES.relative(Direction.UP), Direction.NORTH);
                assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), version + " " + s.flags);
            }
        }
    }

    @Test
    void roomForAPoseEndsTheOneOutOfTheSwim() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var s = buried(version)) {
                fill(s, EYES.below(), WATER);
                s.endTick();
                assertNull(s.f.player.swimState.poseOutOfSwim(), version.toString());

                s.flags.clear();
                s.dig(EYES, Direction.NORTH);
                assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), version + " " + s.flags);
            }
        }
    }

    /** Stone forms in every cell of the swimmer that may have crouched. */
    private static Session buried(ClientVersion version) throws Exception {
        Vec3 start = new Vec3(0.1, FLOOR_Y, 0.75);
        var s = swimming(version, start, 0.0F);
        attack(s);
        s.f.input(SNEAK_LEFT);
        look(s, 0.0F, -30.0F);
        endAt(s, start.add(0, 0, 0.05));
        for (BlockPos cell : List.of(EYES.below(), EYES, EYES.relative(Direction.UP))) fill(s, cell, STONE);
        for (int tick = 0; tick < 3; tick++) s.endTick();
        s.flags.clear();
        return s;
    }

    private static void fill(Session s, BlockPos center, int state) {
        for (int x = -1; x <= 1; x++)
            for (int z = -1; z <= 1; z++)
                s.f.player.compensatedWorld.updateBlock(
                        new BlockPos(center.x() + x, center.y(), center.z() + z), state);
    }

    /** Entity#startRiding sets the standing pose, and a passenger that steers nothing predicts no tick after it. */
    @Test
    void aMountEndsThePoseOutOfTheSwim() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var s = swimming(version, IN_COBWEB, -89.79941F)) {
                attack(s);
                s.f.input(SNEAK_LEFT);
                endAt(s, COBWEB_ATTACK_END);
                assertEquals(Pose.CROUCHING, s.f.player.swimState.poseOutOfSwim(), version.toString());

                s.f.addEntity(STAND, "minecraft:armor_stand", COBWEB_ATTACK_END);
                s.f.setPassengers(STAND, List.of(s.f.player.entityID));
                s.f.pongThrough(s.f.player.lastTransactionSent.get());
                assertTrue(s.f.player.inVehicle(), "the client handled the mount");
                assertEquals(Pose.STANDING, s.f.player.pose, version.toString());
                assertNull(s.f.player.swimState.poseOutOfSwim(), version.toString());
            }
        }
    }

    @Test
    void aSwimmerWhoDidNotAttackDigsNothingAroundAnEyeItDoesNotHold() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var s = swimming(version, IN_COBWEB, -89.79941F)) {
                s.f.player.compensatedWorld.updateBlock(EYES, COBWEB);
                s.f.input(SNEAK_LEFT);
                endAt(s, COBWEB_ATTACK_END);
                assertNull(s.f.player.swimState.poseOutOfSwim(), version.toString());

                s.dig(EYES, Direction.WEST);
                assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), version + " " + s.flags);
            }
        }
    }

    /** MultiPlayerGameMode#attack needs an entity the client holds. */
    @Test
    void anAttackOnAnEntityTheClientDoesNotHoldLeavesTheSwimmingEyeAlone() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var s = swimming(version, IN_COBWEB, -89.79941F)) {
                s.f.player.compensatedWorld.updateBlock(EYES, COBWEB);
                attack(s, TARGET + 1);
                s.f.input(SNEAK_LEFT);
                endAt(s, COBWEB_ATTACK_END);

                s.dig(EYES, Direction.WEST);
                assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), version + " " + s.flags);
            }
        }
    }

    @Test
    void aDigOfABlockAroundNeitherEyeFlagsAfterAnAttack() throws Exception {
        for (ClientVersion version : VERSIONS) {
            try (var s = swimming(version, IN_COBWEB, -89.79941F)) {
                BlockPos above = EYES.relative(Direction.UP);
                s.f.player.compensatedWorld.updateBlock(above, COBWEB);
                attack(s);
                s.f.input(SNEAK_LEFT);
                endAt(s, COBWEB_ATTACK_END);

                s.dig(above, Direction.WEST);
                assertEquals(1, s.flags.getOrDefault("BreakVisibility", 0), version + " " + s.flags);
            }
        }
    }

    private static Session swimming(ClientVersion version, Vec3 at, float yaw) throws Exception {
        var s = new Session(40, at, yaw, 5.8344207F);
        OfflineCultTestBootstrap.installConfig();
        JavaTickFixture.setField(CultPlayer.class, s.f.player, "resolvedClientVersion", version);
        s.readsTeleports = true;
        for (int tick = 0; tick < 20; tick++) s.endTick();
        s.f.water(new BlockPos(-2, FLOOR_Y, -2), new BlockPos(2, FLOOR_Y, 2));
        s.f.addRemotePlayer(TARGET, at.add(1.5, 0, 0), GameMode.SURVIVAL);
        s.f.player.pose = Pose.SWIMMING;
        s.f.place(at, Vec3.ZERO);
        s.f.player.swimState.onClientTick(true, false, false);
        s.f.player.isSprinting = true;
        s.f.player.sprintState.onClientTick(true);
        s.f.player.sprintState.onClientTickEnd();
        // Whether the attack strength is full is open, which leaves the reset only possible.
        s.f.player.attackStrength.onPossibleReset();
        return s;
    }

    private static void attack(Session s) {
        attack(s, TARGET);
        assertFalse(s.f.player.sprintState.flagKnown(), "the attack may have reset the sprint flag");
    }

    private static void attack(Session s, int target) {
        var packet = new ServerboundInteract(target, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        new PacketPlayerAttack().onInteract(s.f.event(ServerboundPackets.INTERACT, packet), s.f.player, packet);
    }

    private static void look(Session s, float yaw, float pitch) {
        s.f.player.xRot = yaw;
        s.f.player.yRot = pitch;
    }

    private static void endAt(Session s, Vec3 at) {
        s.move(at, true);
        s.endTick();
        s.flags.clear();
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block("minecraft:" + name).defaultState();
    }
}
