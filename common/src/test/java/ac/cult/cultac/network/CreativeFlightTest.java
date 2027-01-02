package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockDefinition;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Strafe;
import ac.cult.cultac.events.packets.PacketPlayerAbilities;
import ac.cult.cultac.events.packets.PacketServerRegistries;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerAbilities;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Flight the server grants through player_abilities. LocalPlayer#aiStep adds three times the abilities' flying speed
 * to the delta movement's Y while jump is held, and Player#travel carries 0.6 of the travelled Y without gravity.
 */
class CreativeFlightTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput JUMP =
            new ServerboundPlayerInput(false, false, false, false, true, false, false);
    private static final ServerboundPlayerInput SHIFT =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, false);
    private static final ServerboundPlayerInput FORWARD_SHIFT =
            new ServerboundPlayerInput(true, false, false, false, false, true, false);
    private static final float FLYING_SPEED = 0.05F;
    private static final double IMPULSE = FLYING_SPEED * 3.0F;
    private static final Vec3 HOVER = new Vec3(0.5, FLOOR_Y + 3, 0.5);
    private static final Vec3 GROUND = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final double JUMP_POWER = 0.42F;
    private static final Vec3 KNOCKBACK = new Vec3(0.25, -0.078, -0.3);
    /** Clear floor away from the blocks a test places around {@link #GROUND}. */
    private static final Vec3 TAKEOFF = new Vec3(-2.5, FLOOR_Y, 0.5);
    private static final int HORSE = 100;
    /** LivingEntity#travel's gravity and drag on a fall of 0.2. */
    private static final double FALL = (-0.2 - 0.08) * 0.98F;
    /** The Y velocity a player standing on the floor starts each tick with. */
    private static final double STANDING_Y = (0 - 0.08) * 0.98F;
    /** LivingEntity#getFrictionInfluencedSpeed on stone at 0.1 movement speed, times the 0.98 forward input. */
    private static final double WALK_STEP = (double) 0.98F * (double) (0.1F * (0.21600002F / (0.6F * 0.6F * 0.6F)));
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    private static final ClientVersion[] POOL_VERSIONS = {
        ClientVersion.V_1_21_11, ClientVersion.V_26_2, ClientVersion.V_26_3
    };
    private static final BlockDefinition[] LIQUIDS = {BlockIds.WATER, BlockIds.LAVA};
    /** Player#getFlyingSpeed of a sprinting flyer. */
    private static final float SPRINT_FLYING_SPEED = FLYING_SPEED * 2.0F;
    /** Player#getFlyingSpeed of a sprinting player out of flight. */
    private static final float SPRINT_AIR_SPEED = 0.025999999F;
    /** The movement speed with the minecraft:sprinting modifier, on stone. */
    private static final float SPRINT_GROUND_SPEED = (float) ((double) 0.1F * (1.0D + (double) 0.3F));
    /** The sprint fall's start, its movement then, at yaw 0, forward being +Z. */
    private static final Vec3 FALL_FROM = new Vec3(0.5, FLOOR_Y + 3.05, 0.5);

    private static final Vec3 FALL_VELOCITY = new Vec3(0, -0.65, -0.1);

    /**
     * The server sets a player sneaking in shallow water flying and sends it a velocity, and the client starts
     * sprinting in the tick that takes it: Player#isAffectedByFluids is false in flight, so LivingEntity#travelInAir
     * moves the player off the ground at getSpeed() with minecraft:sprinting.
     */
    @Test
    void aVelocityTakenByAFlyerSprintingOffTheFloorOfAPoolIsNotFlagged() throws Exception {
        for (ClientVersion version : POOL_VERSIONS) {
            for (BlockDefinition liquid : LIQUIDS) {
                String where = version + " " + liquid + " ";
                try (var f = setFlyingInAPool(version, liquid, GROUND)) {
                    f.command(PlayerCommandAction.START_SPRINTING);

                    PredictionResult launch = launch(f, GROUND, SPRINT_GROUND_SPEED);
                    assertTrue(launch.selectionOffset() < 1.0E-5, where + "offset " + launch.selectionOffset());
                    assertEquals(0.0, antiKb(f), where + "the client took the velocity: " + describe(launch));
                }
            }
        }
    }

    /** LivingEntity#getSpeed has no sprint speed without minecraft:sprinting. */
    @Test
    void aVelocityTakenByAFlyerOffTheFloorOfAPoolAtSprintSpeedWithoutSprintingFlags() throws Exception {
        try (var f = setFlyingInAPool(GROUND)) {
            PredictionResult launch = launch(f, GROUND, SPRINT_GROUND_SPEED);
            assertTrue(antiKb(f) > 0, describe(launch));
        }
    }

    private static JavaTickFixture setFlyingInAPool(Vec3 at) throws Exception {
        return setFlyingInAPool(ClientVersion.V_1_21_11, BlockIds.WATER, at);
    }

    /** A player at rest at {@code at}, its feet in {@code liquid}, shift held, that the server sets flying. */
    private static JavaTickFixture setFlyingInAPool(ClientVersion version, BlockDefinition liquid, Vec3 at)
            throws Exception {
        ProtocolVersion protocol =
                switch (version) {
                    case V_1_21_11 -> ProtocolVersion.V1_21_11;
                    case V_26_2 -> ProtocolVersion.V26_2;
                    default -> ProtocolVersion.MODEL;
                };
        var f = new JavaTickFixture(protocol, version);
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) block(f, x, (int) at.y, z, liquid.defaultState());
        }
        f.place(at, Vec3.ZERO);
        f.input(SHIFT);
        f.tick(at, at.y == FLOOR_Y);
        grantFlight(f, true);
        return f;
    }

    /** The tick that takes an upward velocity with forward and shift held, moving at {@code speed}. */
    private static PredictionResult launch(JavaTickFixture f, Vec3 from, float speed) {
        f.pongThrough(f.velocity(new Vec3(0, 2, 0)));
        f.input(FORWARD_SHIFT);
        return f.tick(from.add(0, 2 - IMPULSE, (double) 0.98F * (double) speed), false);
    }

    /** ClientPacketListener#handleRespawn runs MultiPlayerGameMode#setLocalMode on its new LocalPlayer. */
    @Test
    void aPressAfterACreativeRespawnArmsTheToggleBeforeItsAbilities() throws Exception {
        try (var f = new JavaTickFixture()) {
            respawn(f, GameMode.CREATIVE);
            f.player.packetStateData.playerLoadedIntoLevel = true;
            f.teleport(GROUND.add(0, 0.3, 0), new RelativeFlag(0));

            assertArmedTakeoffUnderAKnockback(f);
        }
    }

    /** LocalPlayer#updateAutoJump needs an obstacle ahead, so a press on flat ground arms the toggle. */
    @Test
    void aTakeoffRenewedByAnAutoJumpOnFlatGroundFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            assertFalse(unarmedAfterAWalkingPress(f, JUMP_POWER), "an auto-jump on flat ground was kept");

            pressInTheAirThenTakeOff(f);
            assertTrue(antiKb(f) > 0, "AntiKB violations " + antiKb(f));
        }
    }

    /** A step up with headroom ahead lets updateAutoJump fire on the exempt ticks after flight. */
    @Test
    void aPressWhereAnAutoJumpCanFireAfterFlightMayLeaveTheToggleUnarmed() throws Exception {
        try (var f = new JavaTickFixture()) {
            block(f, 0, FLOOR_Y, 1, BlockIds.STONE.defaultState());
            assertTrue(unarmedAfterAWalkingPressAfterFlight(f, JUMP_POWER), "the auto-jump history was dropped");

            PredictionResult takeoff = pressInTheAirThenTakeOff(f);
            assertPredicted(takeoff);
            assertEquals(0.0, antiKb(f), "the client took the knockback");
        }
    }

    /** LocalPlayer#updateAutoJump needs a rise above 0.5, so a half slab ahead doesn't fire it. */
    @Test
    void aTakeoffRenewedByAnAutoJumpOntoAHalfSlabFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            block(f, 0, FLOOR_Y, 1, DataTables.defaults().registry().block("minecraft:stone_slab").defaultState());
            assertFalse(unarmedAfterAWalkingPress(f, JUMP_POWER), "an auto-jump onto a half slab was kept");

            pressInTheAirThenTakeOff(f);
            assertTrue(antiKb(f) > 0, "AntiKB violations " + antiKb(f));
        }
    }

    /** LocalPlayer#aiStep runs the double-tap toggle before travel, so a toggle can stop flight and land under water. */
    @Test
    void aFlightToggleThatLandsUnderWaterTakesTheKnockback() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 at = flyingDownAFlooredPool(f, true);
            f.pongThrough(f.velocity(new Vec3(0.2, -0.5, 0.2)));
            f.abilities(false);
            f.input(FORWARD_JUMP);
            double swim = (double) 0.98F * (double) (0.02F + (0.1F - 0.02F) * 0.5F);
            PredictionResult landed = f.tick(new Vec3(at.x + 0.2, FLOOR_Y, at.z + 0.2 + swim), true);
            assertEquals(0.0, antiKb(f), "the client took the knockback: " + describe(landed));
        }
    }

    /** LocalPlayer#aiStep toggles on a saddled horse the player controls, which jumpableVehicle() returns. */
    @Test
    void aTakeoffKeptByAPressOnAJumpableHorseFlags() throws Exception {
        try (var f = new JavaTickFixture()) {
            armInTheAir(f);
            f.player.compensatedEntities.addEntity(HORSE, EntityTypeIds.HORSE, TAKEOFF, 0, 0, 0);
            ((PacketEntityHorse) f.player.compensatedEntities.getEntity(HORSE)).hasSaddle = true;
            f.setPassengers(HORSE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.input(JUMP);
            f.rideTick();
            assertTrue((f.player.packetStateData.jumpTriggerTimes & ~1) == 0, "a blocked toggle was kept");

            f.input(NONE);
            dismount(f);
            landThenTakeOff(f);
            assertTrue(antiKb(f) > 0, "AntiKB violations " + antiKb(f));
        }
    }

    /**
     * A join writes LOGIN and player_abilities before the platform player exists to send a ping.
     * ClientPacketListener#handlePlayerAbilities sets flying after handleLogin's MultiPlayerGameMode#setLocalMode.
     */
    @Test
    void aJoinFliesFromTheAbilitiesAfterItsLogin() throws Exception {
        try (var f = new JavaTickFixture()) {
            PlatformPlayer platform = f.fixture.user.getPlayer();
            JavaTickFixture.setField(User.class, f.fixture.user, "player", null);
            ItemUseTestSupport.login(f.player, GameMode.CREATIVE);
            var packet = new ClientboundPlayerAbilities(true, true, true, true, FLYING_SPEED, 0.1F);
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_ABILITIES, packet, false);
            f.player.checkManager.getListener(PacketPlayerAbilities.class).onPlayerAbilities(event, f.player, packet);
            event.getTasksAfterSend().forEach(Runnable::run);
            f.fixture.user.bind(platform);
            f.player.sendTransaction();
            f.pongThrough(f.player.lastTransactionSent.get());
            relayTheFloor(f);
            f.player.packetStateData.playerLoadedIntoLevel = true;
            f.teleport(HOVER, new RelativeFlag(0));

            assertTrue(f.player.isFlying, "the abilities did not set flying");
            assertPredicted(f.tick(HOVER, false));
        }
    }

    /** Without Abilities#mayfly the client never toggles, so the same flight start and stop leave a walking travel. */
    @Test
    void aFlightStartAndStopOnTheLandingTickWithoutMayflyFlags() throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            PredictionResult landing = sprintLandingWithAFlightStartAndStop(f, false, true).landing();
            assertTrue(landing.hasFlag(Strafe.class), describe(landing));
        }
    }

    /** The landing's prediction, position and the forward movement its friction leaves for the next tick. */
    private record SprintFall(PredictionResult landing, Vec3 landed, double carried) {}

    /**
     * A sprinting fall holding forward onto the floor: jump pressed, held and released in the air, then pressed again
     * on the landing tick, whose move is sent after a player_abilities start and stop.
     */
    private static SprintFall sprintLandingWithAFlightStartAndStop(
            JavaTickFixture f, boolean mayfly, boolean onGround) {
        f.place(FALL_FROM, FALL_VELOCITY);
        if (mayfly) grantFlight(f, false);
        f.command(PlayerCommandAction.START_SPRINTING);

        ServerboundPlayerInput[] air = {
            new ServerboundPlayerInput(true, false, false, false, true, false, true),
            null,
            new ServerboundPlayerInput(true, false, false, false, false, false, true),
            FORWARD
        };
        Vec3 at = FALL_FROM;
        double fall = FALL_VELOCITY.y;
        double carried = FALL_VELOCITY.z;
        for (ServerboundPlayerInput keys : air) {
            if (keys != null) f.input(keys);
            double forward = carried + (double) 0.98F * (double) SPRINT_AIR_SPEED;
            at = at.add(0, fall, forward);
            assertPredicted(f.tick(at, false));
            carried = forward * 0.91F;
            fall = (fall - 0.08) * (double) 0.98F;
        }

        f.abilities(true);
        f.abilities(false);
        f.input(FORWARD_JUMP);
        double forward = carried + (double) 0.98F * (double) SPRINT_FLYING_SPEED;
        Vec3 landed = new Vec3(at.x, FLOOR_Y, at.z + forward);
        return new SprintFall(f.tick(landed, onGround), landed, forward * 0.91F);
    }

    /** A player hovering at {@link #HOVER} that the server lets fly and sets flying. */
    private static JavaTickFixture flying() throws Exception {
        return flying(HOVER, true);
    }

    /** A player at {@code position} that the server lets fly, set flying with {@code flying}. */
    private static JavaTickFixture flying(Vec3 position, boolean flying) throws Exception {
        return flying(ClientVersion.V_26_3, position, flying);
    }

    private static JavaTickFixture flying(ClientVersion version, Vec3 position, boolean flying) throws Exception {
        JavaTickFixture f = version == ClientVersion.V_26_3
                ? new JavaTickFixture()
                : new JavaTickFixture(ProtocolVersion.V1_21_4, version);
        f.place(position, Vec3.ZERO);
        grantFlight(f, flying);
        return f;
    }

    /** A player_abilities letting the player fly and setting it flying, answered through its ping. */
    private static void grantFlight(JavaTickFixture f) {
        grantFlight(f, true);
    }

    static void grantFlight(JavaTickFixture f, boolean flying) {
        grantFlight(f, flying, FLYING_SPEED);
    }

    private static void grantFlight(JavaTickFixture f, boolean flying, float flyingSpeed) {
        var packet = new ClientboundPlayerAbilities(false, flying, true, false, flyingSpeed, 0.1F);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_ABILITIES, packet, false);
        f.player.checkManager.getListener(PacketPlayerAbilities.class).onPlayerAbilities(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.isFlying == flying && f.player.canFly, "the abilities did not apply");
    }

    /** A reconfiguration and a LOGIN into {@code mode} answered through its ping, then the chunks around spawn. */
    private static void login(JavaTickFixture f, GameMode mode) {
        var type = ClientboundPackets.FINISH_CONFIGURATION;
        var finish = new PacketSendEvent<>(f.player.user, ConnectionPhase.CONFIGURATION, type, new Opaque(type), false);
        new PacketServerRegistries().onFinishConfiguration(finish, f.player, new Opaque(type));
        finish.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(ItemUseTestSupport.login(f.player, mode));
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) f.player.compensatedWorld.ensureValidationChunkLoaded(x, z);
        }
    }

    /** The fixture's floor in the new level a LOGIN starts. */
    private static void relayTheFloor(JavaTickFixture f) {
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y - 1, z), BlockIds.STONE.defaultState());
            }
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /** A RESPAWN into {@code mode} in the same level, answered through its pings. */
    private static void respawn(JavaTickFixture f, GameMode mode) {
        var spawnInfo = new PlayerSpawnInfo(
                ModelRegistryNamesState.defaults().id("minecraft:dimension_type", "minecraft:the_end"),
                f.player.compensatedWorld.getLastClientboundDimension().dimension(),
                mode);
        var packet = new ClientboundRespawn(spawnInfo, (byte) 0);
        var event =
                new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.RESPAWN, packet, false);
        new PacketPlayerRespawn().onRespawn(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    /**
     * From just above the ground: a press in the air arming the toggle, the landing, the server's player_abilities
     * letting the player fly, and a grounded double-tap under a knockback that takes the takeoff jump.
     */
    private static void assertArmedTakeoffUnderAKnockback(JavaTickFixture f) {
        assertArmedTakeoffUnderAKnockback(f, true);
    }

    /** As above, with or without the server's player_abilities after the landing. */
    private static void assertArmedTakeoffUnderAKnockback(JavaTickFixture f, boolean serverAbilities) {
        f.place(GROUND.add(0, 0.3, 0), new Vec3(0, -0.2, 0));
        f.input(JUMP);
        assertPredicted(f.tick(GROUND.add(0, 0.1, 0), false));
        f.input(NONE);
        assertPredicted(f.tick(GROUND, true));
        if (serverAbilities) grantFlight(f, false);

        f.pongThrough(f.velocity(KNOCKBACK));
        f.abilities(true);
        f.input(JUMP);
        assertPredicted(f.tick(GROUND.add(KNOCKBACK.x, JUMP_POWER + IMPULSE, KNOCKBACK.z), false));
        assertEquals(0.0, antiKb(f), "the client took the knockback");
    }

    /**
     * A player flying down through water three blocks deep over the floor, at a water movement efficiency of 1, for
     * two ticks; an armed player pressed jump on the first. Returns its position.
     */
    private static Vec3 flyingDownAFlooredPool(JavaTickFixture f, boolean armed) {
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                for (int y = FLOOR_Y; y <= FLOOR_Y + 2; y++) block(f, x, y, z, BlockIds.WATER.defaultState());
            }
        }
        f.pongThrough(sendAttribute(f, "minecraft:water_movement_efficiency", 0.0, 1.0));
        Vec3 at = new Vec3(0.5, FLOOR_Y + 0.5, 0.5);
        f.place(at, new Vec3(0, -0.3, 0));
        grantFlight(f, true);
        f.input(armed ? JUMP : NONE);
        double fall = -0.3 + (armed ? IMPULSE : 0.0);
        at = at.add(0, fall, 0);
        f.tick(at, false);
        f.input(NONE);
        at = at.add(0, fall * 0.6, 0);
        f.tick(at, false);
        return at;
    }

    /** An update_attributes for the player; the transaction of its trailing ping. */
    private static int sendAttribute(JavaTickFixture f, String name, double base, double added) {
        var modifier = new AttributeModifier("test:modifier", added, AttributeModifier.Operation.ADD_VALUE);
        var packet = new ClientboundUpdateAttributes(
                f.player.entityID, List.of(new AttributeSnapshot(name, base, List.of(modifier))));
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, packet, false);
        f.player.packetEntityReplication.onUpdateAttributes(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    private static void block(JavaTickFixture f, int x, int y, int z, int state) {
        f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), state);
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    /**
     * A player the server lets fly walks forward from rest on the floor for a tick, then presses jump with forward
     * released and rises by {@code rise}; whether Player#jumpTriggerTime can still be unarmed after the press.
     */
    private static boolean unarmedAfterAWalkingPress(JavaTickFixture f, double rise) {
        f.place(GROUND, new Vec3(0, STANDING_Y, 0));
        grantFlight(f, false);
        f.input(FORWARD);
        assertPredicted(f.tick(GROUND.add(0, 0, WALK_STEP), true));
        f.input(JUMP);
        assertPredicted(f.tick(GROUND.add(0, rise, WALK_STEP + WALK_STEP * (0.6F * 0.91F)), false));
        return (f.player.packetStateData.jumpTriggerTimes & 1) != 0;
    }

    /**
     * As {@link #unarmedAfterAWalkingPress}, on the ticks after the server ends the player's flight, where the
     * simulation exempts the walk.
     */
    private static boolean unarmedAfterAWalkingPressAfterFlight(JavaTickFixture f, double rise) {
        return unarmedAfterAWalkAfterFlight(
                f, GROUND, true, null, new Vec3(0, 0, WALK_STEP), new Vec3(0, rise, WALK_STEP * GROUND_FRICTION));
    }

    /**
     * A player the server lets fly comes to rest at {@code from}: sinking onto the floor there with shift held when
     * {@code onFloor}, hovering otherwise. The server ends the flight and a tick passes with nothing to send. A tick
     * walking forward, after a set_entity_motion of {@code velocity} when there is one, moves the player by
     * {@code walk}, then a press moves it by {@code press}; whether Player#jumpTriggerTime can still be unarmed.
     */
    private static boolean unarmedAfterAWalkAfterFlight(
            JavaTickFixture f, Vec3 from, boolean onFloor, Vec3 velocity, Vec3 walk, Vec3 press) {
        f.place(onFloor ? from.add(0, IMPULSE, 0) : from, Vec3.ZERO);
        grantFlight(f, true);
        f.input(onFloor ? SHIFT : NONE);
        assertTrue(f.tick(from, onFloor).isExempt(), "the flight was judged");
        grantFlight(f, false);
        f.input(NONE);
        f.tickEnd();
        f.input(FORWARD);
        if (velocity != null) f.pongThrough(f.velocity(velocity));
        assertTrue(f.tick(from.add(walk), true).isExempt(), "the walk was judged");
        f.input(JUMP);
        f.tick(from.add(walk).add(press), false);
        return (f.player.packetStateData.jumpTriggerTimes & 1) != 0;
    }

    /**
     * A release and a press in the air without player_abilities, the landing, and a grounded double-tap under a
     * knockback that takes the takeoff jump; the takeoff's prediction.
     */
    private static PredictionResult pressInTheAirThenTakeOff(JavaTickFixture f) {
        f.place(TAKEOFF.add(0, 0.6, 0), new Vec3(0, -0.2, 0));
        f.input(NONE);
        assertPredicted(f.tick(TAKEOFF.add(0, 0.4, 0), false));
        f.input(JUMP);
        assertPredicted(f.tick(TAKEOFF.add(0, 0.4 + FALL, 0), false));
        f.input(NONE);
        assertPredicted(f.tick(TAKEOFF, true));
        return takeOffUnderAKnockback(f);
    }

    /** A player the server lets fly arms the toggle with a press in the air, then releases it. */
    private static void armInTheAir(JavaTickFixture f) {
        f.place(TAKEOFF.add(0, 0.6, 0), new Vec3(0, -0.2, 0));
        grantFlight(f, false);
        f.input(JUMP);
        assertPredicted(f.tick(TAKEOFF.add(0, 0.4, 0), false));
        f.input(NONE);
        assertPredicted(f.tick(TAKEOFF.add(0, 0.4 + FALL, 0), false));
    }

    /** Player#onClimbable is false in flight, so LivingEntity#handleOnClimbable leaves a flyer's velocity alone. */
    @Test
    void aFlyerOnALadderTakesItsWholeVelocity() throws Exception {
        try (var f = flying()) {
            PredictionResult pushed = pushedOnALadder(f);
            assertPredicted(pushed);
            assertTrue(pushed.getFlags().isEmpty(), describe(pushed));
            assertEquals(0.0, antiKb(f));
        }
    }

    @Test
    void aClimberThatSkipsTheLadderClampFlags() throws Exception {
        try (var f = flying(HOVER, false)) {
            PredictionResult pushed = pushedOnALadder(f);
            assertFalse(pushed.getFlags().isEmpty(), describe(pushed));
        }
    }

    private static PredictionResult pushedOnALadder(JavaTickFixture f) {
        block(f, 0, FLOOR_Y + 3, 0, BlockIds.LADDER.defaultState());
        f.input(NONE);
        f.pongThrough(f.velocity(new Vec3(0.4, 0, 0)));
        return f.tick(HOVER.add(0.4, 0, 0), false);
    }

    /** A landing with no keys held, then a grounded double-tap under a knockback with the takeoff jump. */
    private static PredictionResult landThenTakeOff(JavaTickFixture f) {
        f.place(TAKEOFF.add(0, 0.3, 0), new Vec3(0, -0.2, 0));
        f.input(NONE);
        assertPredicted(f.tick(TAKEOFF.add(0, 0.1, 0), false));
        assertPredicted(f.tick(TAKEOFF, true));
        return takeOffUnderAKnockback(f);
    }

    private static PredictionResult takeOffUnderAKnockback(JavaTickFixture f) {
        f.pongThrough(f.velocity(KNOCKBACK));
        f.abilities(true);
        f.input(JUMP);
        return f.tick(TAKEOFF.add(KNOCKBACK.x, JUMP_POWER + IMPULSE, KNOCKBACK.z), false);
    }

    /** set_passengers empties the horse; the client accepts the dismount teleports it is sent. */
    private static void dismount(JavaTickFixture f) {
        List<Integer> before = new ArrayList<>();
        for (TeleportData teleport : f.player.getSetbackTeleportUtil().pendingTeleports) {
            before.add(teleport.getTeleportId());
        }
        f.setPassengers(HORSE, List.of());
        f.pongThrough(f.player.lastTransactionSent.get());
        for (TeleportData teleport : f.player.getSetbackTeleportUtil().pendingTeleports) {
            if (before.contains(teleport.getTeleportId())) continue;
            Vec3 target = teleport.getLocation();
            var packet = new ServerboundAcceptTeleportation(
                    teleport.getTeleportId(),
                    new Vec3d(target.x, target.y, target.z),
                    teleport.getFinalYaw(),
                    teleport.getFinalPitch());
            var event = f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet);
            new PacketServerTeleport().onAcceptTeleportation(event, f.player, packet);
        }
        assertFalse(f.player.inVehicle(), "the dismount did not apply");
    }

    private static double antiKb(JavaTickFixture f) {
        return f.player.checkManager.getKnockbackHandler().violations;
    }

    private static void assertPredicted(PredictionResult result) {
        assertTrue(result.getOffset() < 1.0E-5, describe(result));
    }
}
