package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.events.packets.PacketChangeGameState;
import ac.cult.cultac.events.packets.listeners.PacketSelfMetadataListener;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundGameEvent;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * LocalPlayer#sendChanges sends the keys KeyboardInput#tick read before the tick's position, and on the ground they add
 * exactly their input before Entity#move. Player#maybeBackOffFromEdge shortens that move only for a shift key, so a
 * Safe Walk client holding back without shift moves less than its keys, or not at all.
 */
class InputKeysTest {
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);
    private static final ServerboundPlayerInput BACK =
            new ServerboundPlayerInput(false, true, false, false, false, false, false);
    private static final ServerboundPlayerInput SNEAK =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput SPRINT_FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput SPRINT_FORWARD_JUMP =
            new ServerboundPlayerInput(true, false, false, false, true, false, true);
    private static final Vec3 GROUNDED = new Vec3(0, -0.0784000015258789, 0);
    private static final double WALK = (double) 0.98F * (double) 0.1F;
    private static final double SPRINT = (double) 0.98F * (double) 0.13F;
    private static final double FRICTION = 0.6F * 0.91F;
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput SNEAK_FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, true, false);
    // Speed II raises the movement speed to 0.14, which a stone or slab block leaves unchanged on the ground.
    private static final double WALKING_WITH_SPEED = (double) 0.98F * (float) (0.1F * 1.4D);
    private static final double SNEAKING_WITH_SPEED = (double) (0.98F * 0.3F) * (float) (0.1F * 1.4D);
    private static final float SPRINTING_SPEED = (float) ((double) 0.1F * (1.0D + (double) 0.3F));
    private static final double MINECART_MIN_X = 0.01;
    private static final double MINECART_MAX_X = 0.99;

    @Test
    void aDeadPlayerCannotMoveFromReportedKeys() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 position = new Vec3(.5, FLOOR_Y, .5);
            f.place(position, GROUNDED);
            f.input(NONE);
            assertExact(f.tick(position, true));
            f.pongThrough(metadataHealth(f, 0));
            f.input(BACK);
            PredictionResult moved = f.tick(position.add(0, 0, -WALK), true);
            assertTrue(moved.hasFlag(InputKeys.class), describe(moved));
        }
    }

    @Test
    void groundSpeedOnTheFirstMoveAfterSpectatingIsFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            Vec3 respawn = respawnAfterSpectating(f);
            Vec3 ground = ClientMoveInput.of(f, SPRINT_FORWARD_JUMP, 1.0F, SPRINTING_SPEED, f.player.xRot);
            PredictionResult moved = f.tick(respawn.add(ground.x, 0, ground.z), false);
            assertFalse(exact(moved), describe(moved));
            assertTrue(moved.hasEffectiveFlags(), describe(moved));
        }
    }

    private static Vec3 respawnAfterSpectating(JavaTickFixture f) {
        Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
        Vec3 position = new Vec3(.5, FLOOR_Y, .5);
        f.place(position, GROUNDED);
        f.input(NONE);
        assertExact(f.tick(position, true));
        gameMode(f, 3);
        for (int tick = 0; tick < 160; tick++) f.tickEnd();
        f.input(SPRINT_FORWARD);
        f.command(PlayerCommandAction.START_SPRINTING);
        f.tickEnd();
        gameMode(f, 0);
        f.input(SPRINT_FORWARD_JUMP);
        Vec3 respawn = new Vec3(.5, FLOOR_Y, .5);
        f.playerPosition(respawn, Vec3.ZERO, Set.of());
        f.player.xRot = 140.0F;
        return respawn;
    }

    /** A CHANGE_GAME_MODE game event, answered through its ping. */
    private static void gameMode(JavaTickFixture f, int mode) {
        var packet = new ClientboundGameEvent(GameEventType.CHANGE_GAME_MODE, mode);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.GAME_EVENT, packet, false);
        f.player.checkManager.getListener(PacketChangeGameState.class).onGameEvent(event, f.player, packet);
        event.getTasksAfterSend().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }

    private static int metadataHealth(JavaTickFixture f, float health) {
        var packet = new EntityMetadata(
                f.player.entityID,
                List.of(EntityMetadata.Entry.health(
                        WatchableIndexUtil.LIVING_HEALTH, f.fixture.data.version(), health)));
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        f.player.packetEntityReplication.onSetEntityData(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    private static int health(JavaTickFixture f, float health) {
        var packet = new ac.cult.cultac.protocol.packet.clientbound.ClientboundSetHealth(health, 20, 5);
        var event = new PacketSendEvent<>(
                f.fixture.user,
                ConnectionPhase.PLAY,
                ac.cult.cultac.protocol.packet.ClientboundPackets.SET_HEALTH,
                packet,
                false);
        new ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn().onSetHealth(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    @Test
    void sprintingUnderAHappyGhastHoveringABlockUpIsNotFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            sprintUnderAHoveringHappyGhast(f, false);
        }
    }

    /**
     * HappyGhast#canBeCollidedWith admits a player below the top of a ghast's box only while it stays still, and
     * never admits a ghastling, so neither blocks the standing pose.
     */
    private static void sprintUnderAHoveringHappyGhast(JavaTickFixture f, boolean baby) {
        f.player.compensatedEntities.addEntity(
                100, EntityTypeIds.HAPPY_GHAST, new Vec3(0.5, FLOOR_Y + 1, 0.5), 0, 0, 0);
        var ghast = (PacketEntityHappyGhast) f.player.compensatedEntities.getEntity(100);
        ghast.isBaby = baby;
        assertFalse(ghast.staysStill);
        f.place(new Vec3(0.5, FLOOR_Y, -4.5), GROUNDED);
        f.player.isSprinting = true;
        f.player.sprintState.onClientTick(true);
        f.input(SPRINT_FORWARD);
        double z = -4.5;
        double velocity = 0.0;
        while (z < 0.5) {
            z += velocity + SPRINT;
            f.tick(new Vec3(0.5, FLOOR_Y, z), true);
            velocity = (velocity + SPRINT) * FRICTION;
        }

        assertNoFlags(f);
        var standing = new SimpleCollisionBox(0.2, FLOOR_Y, z - 0.3, 0.8, FLOOR_Y + 1.8, z + 0.3);
        assertTrue(ghast.getPossibleMovementCollisionBoxes().isIntersected(standing));
        assertEquals(Pose.STANDING, f.player.pose);
    }

    @Test
    void walkingUnderAStillHappyGhastHoveringABlockUpAtTheWalkingSpeedIsFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            assertTrue(walkUnderAStillHappyGhast(f, (double) 0.98F * (float) (0.1F * 1.4D)) > 0);
        }
    }

    /**
     * The InputKeys violations of a walk with Speed II along +x by {@code accel} under an adult happy ghast that stays
     * still a block up. HappyGhast#canBeCollidedWith admits the player there, so neither the standing nor the crouching pose fits and
     * Player#updatePlayerPose falls back to the swimming pose, which LocalPlayer#isMovingSlowly counts as crawling.
     */
    private static double walkUnderAStillHappyGhast(JavaTickFixture f, double accel) {
        f.player.compensatedEntities.addEntity(
                100, EntityTypeIds.HAPPY_GHAST, new Vec3(0.5, FLOOR_Y + 1, 0.5), 0, 0, 0);
        ((PacketEntityHappyGhast) f.player.compensatedEntities.getEntity(100)).staysStill = true;
        f.player.compensatedEntities.updateAttributes(
                f.player.entityID,
                List.of(new AttributeSnapshot(
                        "minecraft:movement_speed",
                        0.1F,
                        List.of(new AttributeModifier(
                                "minecraft:effect.speed", 0.4D, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL)))));
        f.player.xRot = -90;
        double x = 0.5;
        f.place(new Vec3(x, FLOOR_Y, 0.5), GROUNDED);
        f.input(NONE);
        f.tick(new Vec3(x, FLOOR_Y, 0.5), true);
        assertEquals(Pose.SWIMMING, f.player.pose);
        f.input(FORWARD);
        double velocity = 0.0;
        for (int tick = 0; tick < 4; tick++) {
            velocity += accel;
            x += velocity;
            f.tick(new Vec3(x, FLOOR_Y, 0.5), true);
            velocity *= FRICTION;
        }
        return keyFlags(f);
    }

    @Test
    void pressingShiftAsTheBoxEntersAMinecartSlowsTheKeys() throws Exception {
        try (var f = new JavaTickFixture()) {
            pressShiftAsTheBoxEntersAMinecart(f, SNEAKING_WITH_SPEED);
            assertNoFlags(f);
        }
    }

    @Test
    void walkingOnAfterPressingShiftAsTheBoxEntersAMinecartIsFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            pressShiftAsTheBoxEntersAMinecart(f, WALKING_WITH_SPEED);
            assertTrue(keyFlags(f) > 0);
        }
    }

    /**
     * Walks into a minecart with Speed II, pressing shift on the tick whose move brings the box into the cart, then
     * accelerates by {@code accel}. LocalPlayer#aiStep reads the previous tick's shift, so the press tick still walks.
     */
    private static void pressShiftAsTheBoxEntersAMinecart(JavaTickFixture f, double accel) {
        double x = -3.5;
        startAlongX(f, x, FLOOR_Y);
        addMinecart(f);
        f.input(FORWARD);
        double velocity = 0.0;
        int pressed = -1;
        for (int tick = 0; pressed < 0 || tick < pressed + 4; tick++) {
            if (pressed < 0 && x + velocity + WALKING_WITH_SPEED + 0.3 > MINECART_MIN_X) {
                pressed = tick;
                f.input(SNEAK_FORWARD);
            }
            velocity += pressed < 0 || tick == pressed ? WALKING_WITH_SPEED : accel;
            x += velocity;
            PredictionResult result = f.tick(new Vec3(x, FLOOR_Y, 0.5), true);
            if (accel == SNEAKING_WITH_SPEED) assertExact(result);
            velocity *= FRICTION;
        }
        assertTrue(x - 0.3 < MINECART_MAX_X, "the box left the cart at " + x);
    }

    @Test
    void releasingShiftUnderAShulkerThatBlocksStandingAndWalkingOnIsFlagged() throws Exception {
        try (var f = new JavaTickFixture()) {
            releaseShiftUnderAShulkerThatBlocksStanding(f, WALKING_WITH_SPEED, 3, false);
            assertTrue(keyFlags(f) > 0);
        }
    }

    /**
     * Sneaks with Speed II along slabs under a shulker whose box overlaps the standing box there but not the crouching
     * one, releases shift under it and then accelerates by {@code accel} for {@code ticks} ticks; {@code pressAgain}
     * accelerates by it only on the last of them, which presses shift again. LocalPlayer#aiStep reads the previous
     * tick's shift, so the release tick still sneaks.
     */
    private static void releaseShiftUnderAShulkerThatBlocksStanding(
            JavaTickFixture f, double accel, int ticks, boolean pressAgain) {
        var registry = DataTables.defaults().registry();
        int slab = registry.with(registry.block("minecraft:stone_slab").defaultState(), "type", "bottom");
        for (int blockX = -5; blockX <= 3; blockX++) {
            f.player.compensatedWorld.updateBlock(new BlockPos(blockX, FLOOR_Y, 0), slab);
        }
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
        f.player.compensatedEntities.addEntity(100, EntityTypeIds.SHULKER, new Vec3(0.5, FLOOR_Y + 2, 0.5), 0, 0, 0);
        double y = FLOOR_Y + 0.5;
        double x = -3.5;
        startAlongX(f, x, y);
        f.input(SNEAK);
        assertExact(f.tick(new Vec3(x, y, 0.5), true));
        f.input(SNEAK_FORWARD);
        double velocity = 0.0;
        int released = -1;
        for (int tick = 0; released < 0 || tick <= released + ticks; tick++) {
            if (released < 0 && x > -0.2) {
                released = tick;
                f.input(FORWARD);
            }
            boolean last = released >= 0 && tick == released + ticks;
            if (pressAgain && last) f.input(SNEAK_FORWARD);
            boolean sneaks = released < 0 || tick == released || pressAgain && !last;
            velocity += sneaks ? SNEAKING_WITH_SPEED : accel;
            x += velocity;
            PredictionResult result = f.tick(new Vec3(x, y, 0.5), true);
            if (accel == SNEAKING_WITH_SPEED) assertExact(result);
            velocity *= FRICTION;
        }
        assertTrue(x - 0.3 < 1.0, "the box left the shulker at " + x);
    }

    /** Places the player grounded at {@code (x, y, 0.5)} facing +x with Speed II. */
    private static void startAlongX(JavaTickFixture f, double x, double y) {
        f.player.compensatedEntities.updateAttributes(
                f.player.entityID,
                List.of(new AttributeSnapshot(
                        "minecraft:movement_speed",
                        0.1F,
                        List.of(new AttributeModifier(
                                "minecraft:effect.speed", 0.4D, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL)))));
        f.player.xRot = -90;
        f.place(new Vec3(x, y, 0.5), GROUNDED);
    }

    /** A minecart on the floor block at (0, 0), its box spanning x from 0.01 to 0.99. */
    private static void addMinecart(JavaTickFixture f) {
        f.player.compensatedEntities.addEntity(
                101, EntityTypes.defaults().byKey("minecart").id(), new Vec3(0.5, FLOOR_Y + 0.0625, 0.5), 0, 0, 0);
    }

    static void selfMetadata(JavaTickFixture f, int index, byte value) {
        var packet = new EntityMetadata(
                f.player.entityID, List.of(new EntityMetadata.Entry(index, value, ByteBuffer.allocate(0))));
        var event = new PacketSendEvent<>(f.player.user, ConnectionPhase.PLAY, metadataType(), packet, false);
        new PacketSelfMetadataListener().onSetEntityData(event, f.player, packet);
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

    private static double keyFlags(JavaTickFixture f) {
        return f.player.checkManager.getListener(InputKeys.class).violations;
    }

    private static double simulationFlags(JavaTickFixture f) {
        return f.player.checkManager.getCheck(OffsetHandler.class).violations;
    }

    private static void assertNoFlags(JavaTickFixture f) {
        assertEquals(0, keyFlags(f));
        assertEquals(0, simulationFlags(f));
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }
}
