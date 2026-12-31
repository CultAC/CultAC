package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.blocksim.entity.PaintingSize;
import ac.cult.blocksim.interaction.BlockHit;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.bedrock.player.BedrockPlayerState;
import ac.cult.cultac.bedrock.prediction.input.BedrockInputFrame;
import ac.cult.cultac.bedrock.prediction.integration.BedrockNextTickStates;
import ac.cult.cultac.bedrock.prediction.integration.BedrockProfileState;
import ac.cult.cultac.bedrock.prediction.model.BedrockCollisionFlags;
import ac.cult.cultac.bedrock.prediction.simulation.frame.BedrockMobJumpComponentState;
import ac.cult.cultac.bedrock.prediction.state.BedrockCameraWaterState;
import ac.cult.cultac.bedrock.prediction.state.BedrockMovementState;
import ac.cult.cultac.bedrock.protocol.BedrockAuthInputFrame;
import ac.cult.cultac.bedrock.protocol.BedrockMoveFrame;
import ac.cult.cultac.bedrock.protocol.BedrockProtocolVersion;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.combat.BedrockEntityHitboxes;
import ac.cult.cultac.checks.impl.combat.BedrockEntityReach;
import ac.cult.cultac.checks.impl.combat.BedrockPlayerReach;
import ac.cult.cultac.checks.impl.combat.EntityReach;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.checks.impl.visibility.AttackEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.AttackPlayerVisibility;
import ac.cult.cultac.checks.impl.visibility.BreakVisibility;
import ac.cult.cultac.checks.impl.visibility.InteractEntityVisibility;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPolarBear;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import ac.cult.cultac.utils.visibility.ClientVisibility;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class InteractionVisibilityTest {
    private static final BlockPos TARGET = new BlockPos(0, 64, 2);

    /** CultAC#172: a pointer painting summoned on a wall, hit and clicked from in front of it and from behind. */
    @Test
    void aPaintingIsSelectedThroughItsVariantBox() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            for (int x = 5; x <= 8; x++) for (int y = 64; y <= 67; y++) setup.block(x, y, 5, "stone");
            var mobs = setup.check(AttackEntityVisibility.class);
            var interact = setup.check(InteractEntityVisibility.class);
            var painting = EntityTypes.defaults().byKey("minecraft:painting").id();
            // Painting#getAddEntityPacket sends the block position with SOUTH's 3D data value.
            player.compensatedEntities.addEntity(42, painting, new Vec3(6, 65, 6), 0, 0, 3);
            player.compensatedEntities.updateEntityMetadata(
                    42, List.of(new EntityMetadata.Entry(9, new PaintingSize(4, 4), ByteBuffer.allocate(0))));
            player.x = 8.9;
            player.y = 64;
            player.z = 8.5;
            player.yRot = 180;
            var click = new ServerboundInteract(
                    42,
                    InteractAction.INTERACT_AT,
                    Hand.MAIN_HAND,
                    Optional.of(new Vec3d(1.9030702557529144, -0.3800280778856131, 0.03125190746505524)),
                    false);
            assertFalse(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertFalse(setup.route(ServerboundPackets.INTERACT, click).isCancelled());
            assertEquals(0, mobs.violations);
            assertEquals(0, interact.violations);
            player.x = 7.5;
            player.z = 3.5;
            player.yRot = 0;
            assertTrue(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
            assertTrue(setup.route(ServerboundPackets.INTERACT, click).isCancelled());
            assertEquals(1, mobs.violations);
            assertEquals(1, interact.violations);
        }
    }

    @Test
    void aFrozenPolarBearKeepsItsStandingBox() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            var type = EntityTypes.defaults().byKey("minecraft:polar_bear").id();
            player.compensatedEntities.addEntity(42, type, new Vec3(2.5, 64, -.7), 0, 0, 0);
            var bear = (PacketEntityPolarBear) player.compensatedEntities.getEntity(42);
            data(player, 18, true);
            for (int tick = 0; tick < 2; tick++) bear.onMovement(player, true);
            assertEquals(1, bear.standAnimation());
            player.packetStateData.serverTicksFrozen = true;
            for (int tick = 0; tick < 10; tick++) bear.onMovement(player, true);
            assertEquals(1, bear.standAnimation());
            player.packetStateData.serverTicksFrozen = false;
            bear.onMovement(player, true);
            assertEquals(2, bear.standAnimation());
        }
    }

    private static void data(CultPlayer player, int index, Object value) {
        int proof = player.lastTransactionSent.get() + 1;
        player.compensatedEntities.updateEntityMetadata(
                42, List.of(new EntityMetadata.Entry(index, value, ByteBuffer.allocate(0))), proof);
        player.sendTrailingTransaction();
        player.lastTransactionReceived.set(proof);
        player.latencyUtils.handleNettySyncTransaction(proof);
    }

    private static ServerboundInteract attack(int entityId) {
        return new ServerboundInteract(entityId, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
    }

    @Test
    void clearFrontFaceIsPossibleAndBackFaceIsImpossible() throws Exception {
        try (var setup = new Setup()) {
            assertFalse(setup.visibility.blockFaceHidden(TARGET, Direction.NORTH, 0));
            assertTrue(setup.visibility.blockFaceHidden(TARGET, Direction.SOUTH, 0));
            assertTrue(setup.visibility.blockFaceHidden(TARGET, Direction.SOUTH, .0002));
        }
    }

    @Test
    void anEntityReachEnforcesIsLeftToReachBeyondEveryPickRange() throws Exception {
        for (int type : new int[] {EntityTypeIds.PLAYER, EntityTypeIds.COW, EntityTypeIds.OAK_BOAT}) {
            try (var setup = new Setup()) {
                var players = setup.check(AttackPlayerVisibility.class);
                var mobs = setup.check(AttackEntityVisibility.class);
                setup.check(PlayerReach.class);
                setup.check(EntityReach.class);
                setup.block(0, 64, 2, "air");
                // 3.7 blocks from the eye to the hitbox: out of reach, in plain sight.
                setup.fixture.player.compensatedEntities.addEntity(42, type, new Vec3(.5, 64, 2.5), 0, 0, 0);
                assertFalse(setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled());
                assertEquals(0, players.violations + mobs.violations);
            }
        }
    }

    @Test
    void aBedrockClientsActorIsSizedByTheDataItReceived() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var player = setup.fixture.player;
            player.movementPlatform = MovementPlatform.BEDROCK;
            player.bedrockState = new BedrockPlayerState(player.playerUUID);
            bedrockProtocol(player, BedrockProtocolVersion.V1_26_60.protocol());
            player.compensatedEntities.addEntity(42, EntityTypeIds.OAK_BOAT, new Vec3(.5, 64, 2.5), 0, 0, 0);
            var boat = player.compensatedEntities.getEntity(42);

            boat.setBedrockSize(1.6F, 0.6F, 1.0F);
            boat.refreshDimensions(player);
            SimpleCollisionBox picked = entities.getReachBox(boat);
            assertEquals(1.6F + 0.2, picked.maxX - picked.minX, 1.0E-6);
            assertEquals(1.6F + 0.2, picked.maxZ - picked.minZ, 1.0E-6);
            assertEquals(0.6F + 0.2, picked.maxY - picked.minY, 1.0E-6);

            boat.setBedrockSize(null, null, 2.0F);
            boat.refreshDimensions(player);
            picked = entities.getReachBox(boat);
            assertEquals(3.2F + 0.2, picked.maxX - picked.minX, 1.0E-6);
            assertEquals(1.2F + 0.2, picked.maxY - picked.minY, 1.0E-6);
        }
    }

    @Test
    void aBedrockClientPicksARavagerOnItsFixedSubBox() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var player = bedrockAttacker(setup);
            player.compensatedEntities.addEntity(42, EntityTypeIds.RAVAGER, new Vec3(.5, 64, 2.5), 0, 0, 0);
            var ravager = player.compensatedEntities.getEntity(42);

            for (float scale : new float[] {1.0F, 1.5F, 0.6F}) {
                ravager.setBedrockSize(1.2F, 1.9F, scale);
                ravager.refreshDimensions(player);
                SimpleCollisionBox picked = entities.getReachBox(ravager);
                assertEquals(1.95 + 0.2, picked.maxX - picked.minX, 1.0E-6, "scale " + scale);
                assertEquals(1.95 + 0.2, picked.maxZ - picked.minZ, 1.0E-6, "scale " + scale);
                assertEquals(64 - 0.1, picked.minY, 1.0E-6, "scale " + scale);
                assertEquals(64 + 2.2 + 0.1, picked.maxY, 1.0E-6, "scale " + scale);
            }
        }
    }

    @Test
    void aBedrockClientsAttackRangeIsItsPickRange() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var hitboxes = setup.check(BedrockEntityHitboxes.class);
            var player = bedrockAttacker(setup);
            // Each zombie's box grown by the pick margin starts 2.85 and 2.95 blocks in front of the eye.
            player.compensatedEntities.addEntity(
                    42, EntityTypeIds.ZOMBIE, new Vec3(player.x, player.y, player.z + 3.25), 0, 0, 0);
            player.compensatedEntities.addEntity(
                    43, EntityTypeIds.ZOMBIE, new Vec3(player.x, player.y, player.z + 3.35), 0, 0, 0);
            double eye = player.y + 1.62;

            entities.onBedrockAttack(42, new Vec3(player.x, eye, player.z + 2.85), 1.0E-5);
            bedrockTick(player, 0);
            assertEquals(0, entities.violations);
            entities.onBedrockAttack(43, new Vec3(player.x, eye, player.z + 2.95), 1.0E-5);
            bedrockTick(player, 0);
            assertEquals(1, entities.violations);
            player.gamemode = GameMode.CREATIVE;
            entities.onBedrockAttack(43, new Vec3(player.x, eye, player.z + 2.95), 1.0E-5);
            bedrockTick(player, 0);
            assertEquals(1, entities.violations);
            assertEquals(0, hitboxes.violations);
        }
    }

    @Test
    void anExperimentalBedrockReachCheckDropsAnImpossibleHitOnlyWithExperimentalChecksOn() throws Exception {
        try (var setup = new Setup()) {
            var players = setup.check(BedrockPlayerReach.class);
            var player = bedrockAttacker(setup);
            player.compensatedEntities.addEntity(
                    43, EntityTypeIds.PLAYER, new Vec3(player.x, player.y, player.z + 2.5), 0, 0, 0);
            // Where a view along +z from the eye enters the player's box grown by the pick margin, and a hit off it.
            Vec3 front = new Vec3(player.x, player.y + 1.62, player.z + 2.1);
            Vec3 offBox = new Vec3(front.x + 0.5, front.y, front.z);
            assertTrue(players.isExperimental());

            player.setExperimentalChecks(true);
            assertFalse(players.onBedrockAttack(43, front, 1.0E-5), "the hit lies on the box");
            bedrockTick(player, 0);
            assertTrue(players.onBedrockAttack(43, offBox, 1.0E-5), "the hit lies off the box");
            bedrockTick(player, 0);

            player.setExperimentalChecks(false);
            assertFalse(players.onBedrockAttack(43, offBox, 1.0E-5), "experimental checks are off");
            bedrockTick(player, 0);
        }
    }

    @Test
    void aBedrockTouchClientPicksAnywhereAroundIt() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var hitboxes = setup.check(BedrockEntityHitboxes.class);
            var player = bedrockAttacker(setup);
            bedrockTick(player, 0, TOUCH);
            double eye = player.y + 1.62;
            // One zombie 60 degrees to the side of the view and one behind it, each 2.3 blocks from the eye.
            double side = Math.toRadians(60);
            Vec3 aside = new Vec3(player.x - Math.sin(side) * 2.3, player.y, player.z + Math.cos(side) * 2.3);
            Vec3 behind = new Vec3(player.x, player.y, player.z - 2.3);
            player.compensatedEntities.addEntity(42, EntityTypeIds.ZOMBIE, aside, 0, 0, 0);
            player.compensatedEntities.addEntity(43, EntityTypeIds.ZOMBIE, behind, 0, 0, 0);

            entities.onBedrockAttack(42, new Vec3(aside.x, eye, aside.z), 1.0E-5);
            bedrockTick(player, 0, TOUCH);
            assertEquals(0, hitboxes.violations, "a touch picks at a screen point off the view");

            entities.onBedrockAttack(43, new Vec3(behind.x, eye, behind.z), 1.0E-5);
            bedrockTick(player, 0, TOUCH);
            assertEquals(0, hitboxes.violations, "a touch picks behind the look");

            bedrockTick(player, 0, MOUSE);
            entities.onBedrockAttack(42, new Vec3(aside.x, eye, aside.z), 1.0E-5);
            bedrockTick(player, 0, MOUSE);
            assertEquals(1, hitboxes.violations, "a mouse picks along the view");
            assertEquals(0, entities.violations);
        }
    }

    private static void wall(Setup setup, int z) {
        for (int x = 0; x <= 3; x++) {
            for (int y = 63; y <= 69; y++) setup.block(x, y, z, "stone");
        }
    }

    @Test
    void aBedrockClientPicksFromTheEyeItsCameraEasedTo() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.check(BedrockEntityReach.class);
            var hitboxes = setup.check(BedrockEntityHitboxes.class);
            var player = bedrockAttacker(setup);
            // The zombie's box grown by the pick margin starts 2.85 blocks in front of the client.
            player.compensatedEntities.addEntity(
                    42, EntityTypeIds.ZOMBIE, new Vec3(player.x, player.y, player.z + 3.25), 0, 0, 0);
            double standing = 1.62001;
            double sneaking = standing - 0.35;

            carryCamera(player, 0.35F, 0.35F);
            bedrockAttackAt(player, entities, new Vec3(player.x, player.y + sneaking, player.z + 2.85), sneaking);
            assertEquals(0, hitboxes.violations, "a sneaking client picks from its lowered eye");
            bedrockAttackAt(player, entities, new Vec3(player.x, player.y + standing, player.z + 2.85), standing);
            assertEquals(1, hitboxes.violations, "a level view from the lowered eye does not meet the standing hit");

            // Halfway through easing down from standing, the eye lies between the two heights.
            carryCamera(player, 0.175F, 0.0F);
            double easing = standing - 0.1;
            bedrockAttackAt(player, entities, new Vec3(player.x, player.y + easing, player.z + 2.85), easing);
            assertEquals(1, hitboxes.violations, "the eye passed this height as its camera eased");
            bedrockAttackAt(player, entities, new Vec3(player.x, player.y + sneaking, player.z + 2.85), sneaking);
            assertEquals(2, hitboxes.violations, "the eye had not yet eased down to sneaking height");
            assertEquals(0, entities.violations);

            // A standing client measures its reach from its standing eye only.
            carryCamera(player, 0.0F, 0.0F);
            bedrockAttackAt(player, entities, new Vec3(player.x, player.y + 0.4, player.z + 2.85), standing);
            assertEquals(1, entities.violations, "the low hit lies beyond range from the standing eye");
        }
    }

    // The movement engine's carried state for the client's next tick, with its camera offset now and a tick before.
    private static void carryCamera(CultPlayer player, float current, float previous) throws Exception {
        var state = BedrockMovementState.fromPhysicalFeet(
                        new ac.cult.cultac.bedrock.prediction.geometry.Vec3d(player.x, player.y, player.z),
                        ac.cult.cultac.bedrock.prediction.geometry.Vec3d.ZERO,
                        BedrockInputFrame.idle(11L),
                        BedrockCollisionFlags.ON_GROUND)
                .withCameraWater(new BedrockCameraWaterState(current, previous, false, false));
        Field carry = SimulationProcessor.class.getDeclaredField("profileCarry");
        carry.setAccessible(true);
        carry.set(
                player.checkManager.getSimulationProcessor(),
                new BedrockNextTickStates(
                        List.of(new BedrockProfileState.Entry(state, BedrockMobJumpComponentState.DEFAULT))));
    }

    // A tick turned toward hit from the standing eye, then an attack reporting it and the tick that ends with that
    // view.
    private static void bedrockAttackAt(CultPlayer player, BedrockEntityReach entities, Vec3 hit) {
        bedrockAttackAt(player, entities, hit, 1.62);
    }

    // The same from an eye this high above the feet.
    private static void bedrockAttackAt(CultPlayer player, BedrockEntityReach entities, Vec3 hit, double eye) {
        double x = hit.x - player.x;
        double y = hit.y - (player.y + eye);
        double z = hit.z - player.z;
        float yaw = (float) Math.toDegrees(Math.atan2(-x, z));
        float pitch = (float) Math.toDegrees(Math.atan2(-y, Math.sqrt(x * x + z * z)));
        bedrockTick(player, yaw, pitch, MOUSE);
        bedrockTick(player, yaw, pitch, MOUSE);
        entities.onBedrockAttack(42, hit, 1.0E-5);
        bedrockTick(player, yaw, pitch, MOUSE);
    }

    // A survival Bedrock client on 1.26.60 standing at the setup's position, looking along +z.
    private static CultPlayer bedrockAttacker(Setup setup) {
        CultPlayer player = setup.fixture.player;
        player.movementPlatform = MovementPlatform.BEDROCK;
        player.bedrockState = new BedrockPlayerState(player.playerUUID);
        player.lastX = player.x;
        player.lastY = player.y;
        player.lastZ = player.z;
        bedrockTick(player, 0);
        bedrockTick(player, 0);
        return player;
    }

    // PlayerAuthInput input modes.
    private static final int MOUSE = 1;
    private static final int TOUCH = 2;

    // A Bedrock client tick that ends with the client turned to yaw, level.
    private static void bedrockTick(CultPlayer player, float yaw) {
        bedrockTick(player, yaw, MOUSE);
    }

    private static void bedrockTick(CultPlayer player, float yaw, int inputMode) {
        bedrockTick(player, yaw, 0, inputMode);
    }

    private static void bedrockTick(CultPlayer player, float yaw, float pitch, int inputMode) {
        player.bedrockState.offerAuthInputFrame(BedrockAuthInputFrame.builder(player.playerUUID)
                .protocolVersion(BedrockProtocolVersion.V1_26_60.protocol())
                .inputMode(inputMode)
                .rotation(yaw, pitch, yaw)
                .build());
        player.checkManager.endBedrockClientTick();
    }

    private static void bedrockProtocol(CultPlayer player, int protocol) {
        player.bedrockState.setLastMoveFrame(new BedrockMoveFrame(
                player.playerUUID, new BedrockProtocolVersion(protocol), 0, new Vec3(.5, 64, -1.5), 0, 0, 0));
    }

    @Test
    void heightsBetweenPosesAreNotInvented() throws Exception {
        try (var setup = new Setup()) {
            setup.block(0, 64, -1, "oak_slab[type=bottom]");
            setup.block(0, 65, -1, "stone");
            assertTrue(setup.visibility.entityHidden(new SimpleCollisionBox(.2, 64.85, 1.2, .8, 64.9, 1.8), 0));
        }
    }

    @Test
    void anEyeNextToAWallCannotUseTheBufferToEnterIt() throws Exception {
        try (var setup = new Setup()) {
            setup.wall("stone");
            setup.fixture.player.z = -.0005;
            assertTrue(setup.visibility.blockFaceHidden(TARGET, Direction.NORTH, 0));
            assertTrue(setup.visibility.entityHidden(new SimpleCollisionBox(.2, 64, 1.2, .8, 65.8, 1.8), 0));
            assertEquals(ClientVisibility.BlockVisibility.OCCLUDED, setup.visibility.blockVisibility(TARGET, 10));
        }
    }

    @Test
    void aLocallyBrokenOpenShulkerKeepsItsLidInTheSameTicksSelection() throws Exception {
        try (var setup = new Setup()) {
            var world = setup.fixture.player.compensatedWorld;
            setup.block(0, 64, 2, "shulker_box[facing=north]");
            world.applyPredictedBlockEntityData(
                    TARGET,
                    new ac.cult.blocksim.engine.BlockEntityData(
                            "minecraft:shulker_box",
                            new ac.cult.blocksim.data.Components(java.util.Map.of(
                                    "animation_status", new com.google.gson.JsonPrimitive("OPENED"),
                                    "progress", new com.google.gson.JsonPrimitive(1.0F))),
                            new ac.cult.blocksim.data.nbt.NbtValue.Compound(java.util.Map.of())));
            world.beginSelectionSnapshot();
            world.startPredicting();
            world.updateBlock(TARGET, state("air"));
            world.stopPredicting(1);

            var selected = world.withSelectionSnapshot(() -> world.getClientBlockEntityData(TARGET));
            assertEquals(1.0F, selected.data().get("progress").getAsFloat());
            assertNull(world.getClientBlockEntityData(TARGET));
            world.endSelectionSnapshot();
            assertNull(world.getClientBlockEntityData(TARGET));
        }
    }

    @Test
    void initialSampleCanReportADifferentFaceFromGeometricEntry() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            player.x = -.001;
            player.y = 63;
            player.z = 2.5;
            var eye = new ac.cult.cultac.utils.math.Vec3(player.x, player.y + player.getEyeHeight(), player.z);
            var end = eye.add(
                    new ac.cult.cultac.utils.math.Vec3(.5, -1, 0).normalize().scale(4.5));
            var pick = player.compensatedWorld.geometry().clipOutline(eye, end, player, state -> false);
            assertNotNull(pick);
            assertEquals(ac.cult.blocksim.engine.Direction.UP, pick.face());
            assertTrue(pick.inside());
            assertFalse(setup.visibility.blockFaceHidden(TARGET, Direction.UP, 0));
        }
    }

    @Test
    void aFaceNoViewFromInsideScaffoldingReportsStaysHidden() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            for (int y = 64; y <= 68; y++) setup.block(0, y, 0, "scaffolding");
            player.x = .5;
            player.y = 65.1 - player.getEyeHeight();
            player.z = .5;
            assertTrue(setup.visibility.blockFaceHidden(new BlockPos(0, 65, 0), Direction.UP, 0));
        }
    }

    @Test
    void everyFaceVanillaReportsFromInsideScaffoldingIsVisible() throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            for (int y = 64; y <= 68; y++) setup.block(0, y, 0, "scaffolding");
            var scaffolding = new BlockPos(0, 65, 0);
            for (Vec3 eye : List.of(
                    new Vec3(.5, 65.5, .5),
                    new Vec3(.14, 65.5, .14),
                    new Vec3(.5, 65.86, .5),
                    new Vec3(.02, 65.62, .14))) {
                player.x = eye.x;
                player.y = eye.y - player.getEyeHeight();
                player.z = eye.z;
                Set<Direction> faces = EnumSet.noneOf(Direction.class);
                for (double pitch = -90; pitch <= 90; pitch += 1.5)
                    for (double yaw = -180; yaw < 180; yaw += 1.5) {
                        double cos = Math.cos(Math.toRadians(pitch));
                        var look = new Vec3(
                                -Math.sin(Math.toRadians(yaw)) * cos,
                                -Math.sin(Math.toRadians(pitch)),
                                Math.cos(Math.toRadians(yaw)) * cos);
                        var pick = pick(setup, eye, look);
                        if (pick != null && pick.pos().equals(new ac.cult.blocksim.engine.BlockPos(0, 65, 0)))
                            faces.add(Direction.valueOf(pick.face().name()));
                    }
                assertFalse(faces.isEmpty(), eye::toString);
                for (Direction face : faces)
                    assertFalse(setup.visibility.blockFaceHidden(scaffolding, face, 0), () -> eye + " " + face);
            }
        }
    }

    private static BlockHit pick(Setup setup, Vec3 eye, Vec3 look) {
        var player = setup.fixture.player;
        return player.compensatedWorld
                .geometry()
                .clipBlocks(
                        eye,
                        eye.add(look.scale(4.5)),
                        (state, pos) ->
                                NativeBlockCollisionHelper.getSelectionShape(player, state, pos.x(), pos.y(), pos.z()));
    }

    /** A recorded pit around (8973, 63, 58), shifted by (-8968, 0, -56), without its two obsidian blocks. */
    private static final String[] SEALED_PIT = {
        "4 62 1 brown_concrete_powder",
        "5 62 1 brown_concrete_powder",
        "6 62 1 coarse_dirt",
        "4 62 2 stone",
        "5 62 2 moss_block",
        "6 62 2 moss_block",
        "4 62 3 stone",
        "5 62 3 stone",
        "6 62 3 tuff",
        "4 63 1 oak_planks",
        "5 63 1 oak_planks",
        "4 63 2 stone",
        "6 63 2 oak_planks",
        "4 63 3 stone",
        "5 63 3 stone",
        "6 63 3 stone",
        "4 64 2 stone",
        "4 64 3 stone",
        "5 64 3 stone",
        "6 64 3 stone",
        "4 65 1 oak_planks",
        "5 65 1 oak_planks",
        "6 65 1 oak_planks",
        "4 65 2 stone",
        "6 65 2 oak_planks",
        "4 65 3 stone",
        "5 65 3 stone",
        "6 65 3 stone",
        "4 66 1 oak_planks",
        "4 66 2 stone",
        "5 66 2 oak_planks",
        "4 66 3 stone",
        "5 66 3 stone"
    };

    private static final BlockPos SEALED = new BlockPos(5, 63, 2);

    private static Setup sealedPit() throws Exception {
        var setup = new Setup();
        setup.block(0, 64, 2, "air");
        for (String row : SEALED_PIT) {
            String[] cell = row.split(" ");
            setup.block(Integer.parseInt(cell[0]), Integer.parseInt(cell[1]), Integer.parseInt(cell[2]), cell[3]);
        }
        var player = setup.fixture.player;
        player.x = 5.33506848904;
        player.y = 63;
        player.z = 2.30000001192093;
        return setup;
    }

    private static double digSealedSouthFace(Setup setup) {
        var breaking = setup.check(BreakVisibility.class);
        var dig = new ServerboundPlayerAction(PlayerAction.START_DESTROY_BLOCK, SEALED, Direction.SOUTH, 162);
        breaking.onDig(
                new PacketReceiveEvent<>(setup.fixture.user, ConnectionPhase.PLAY, ServerboundPackets.PLAYER_ACTION, dig),
                setup.fixture.player,
                dig);
        return breaking.violations;
    }

    @Test
    void aCrawlerSealedInsideABlockDigsItFromTheCrawlingEye() throws Exception {
        try (var setup = sealedPit()) {
            var player = setup.fixture.player;
            setup.block(5, 64, 2, "obsidian");
            player.refreshPlayerPose();
            assertEquals(Pose.SWIMMING, player.pose);
            setup.block(5, 63, 2, "obsidian");
            player.refreshPlayerPose();
            assertEquals(0, digSealedSouthFace(setup));
            assertEquals(Pose.SWIMMING, player.pose, "Player#updatePlayerPose keeps the pose the swimming box cannot fit");
        }
    }

    @Test
    void aStanderSealedInsideABlockCannotDigItFromTheCrawlingEye() throws Exception {
        try (var setup = sealedPit()) {
            var player = setup.fixture.player;
            player.refreshPlayerPose();
            assertEquals(Pose.STANDING, player.pose);
            setup.block(5, 64, 2, "obsidian");
            setup.block(5, 63, 2, "obsidian");
            player.refreshPlayerPose();
            assertEquals(Pose.STANDING, player.pose);
            assertEquals(1, digSealedSouthFace(setup));
        }
    }

    /** A recorded attack on a player suffocating in obsidian, its box's north face flush with the block's. */
    @Test
    void aTargetFlushWithTheFaceOfTheBlockItIsInsideStaysSelectable() throws Exception {
        attackThePlayerInsideObsidian("chest[facing=west]", 0, true);
        attackThePlayerInsideObsidian("obsidian", 0, false);
    }

    @Test
    void aTargetBehindTheFaceOfTheBlockItIsInsideStaysHidden() throws Exception {
        attackThePlayerInsideObsidian("chest[facing=west]", 1.0E-7, false);
        attackThePlayerInsideObsidian("chest[facing=west]", 0.01, false);
    }

    private static void attackThePlayerInsideObsidian(String front, double depth, boolean open) throws Exception {
        try (var setup = new Setup()) {
            var player = setup.fixture.player;
            player.compensatedWorld.ensureValidationChunkLoaded(-1, -2);
            player.x = -14.24538479317988;
            player.y = 79.1212968405392;
            player.z = -19.10505506408117;
            player.isSneaking = true;
            player.refreshPlayerPose();
            assertEquals(Pose.CROUCHING, player.pose);
            setup.block(-13, 78, -20, front);
            setup.block(-13, 77, -20, "obsidian");
            setup.block(-13, 79, -20, "dark_oak_log");
            setup.block(-14, 78, -19, "dark_oak_planks");
            setup.block(-13, 79, -19, "oak_planks");
            setup.block(-13, 78, -19, "obsidian");
            setup.block(-13, 77, -19, "stone");
            setup.block(-12, 78, -19, "dark_oak_log");
            setup.block(-12, 77, -19, "dark_oak_log");
            setup.block(-13, 78, -18, "water");
            setup.block(-13, 77, -18, "dirt");
            var target = new Vec3(-12.645044062178158, 77, -18.69999998807907 + depth);
            player.compensatedEntities.addEntity(42, EntityTypeIds.PLAYER, target, 0, 0, 0);
            assertEquals(depth == 0, -19 == player.compensatedEntities.getEntity(42).getPossibleCollisionBoxes().minZ);
            var check = setup.check(AttackPlayerVisibility.class);
            assertEquals(!open, setup.route(ServerboundPackets.INTERACT, attack(42)).isCancelled(), front);
            assertEquals(open ? 0 : 1, check.violations, front);
        }
    }

    private static int state(String key) {
        var registry = DataTables.defaults().registry();
        int bracket = key.indexOf('[');
        int result = registry.block("minecraft:" + (bracket < 0 ? key : key.substring(0, bracket)))
                .defaultState();
        if (bracket >= 0)
            for (String property : key.substring(bracket + 1, key.length() - 1).split(",")) {
                String[] entry = property.split("=", 2);
                result = registry.with(result, entry[0], entry[1]);
            }
        return result;
    }

    private static final class Setup implements AutoCloseable {
        final RecordConsumerServices services = new RecordConsumerServices();
        final RecordReceiveFixture fixture = new RecordReceiveFixture(ProtocolVersion.MODEL);
        final ClientVisibility visibility = new ClientVisibility(fixture.player);

        Setup() throws Exception {
            var player = fixture.player;
            player.gamemode = GameMode.SURVIVAL;
            player.x = .5;
            player.y = 64;
            player.z = -1.5;
            player.registryState = new ClientComponentRegistries();
            var world = player.compensatedWorld;
            var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
            world.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
            world.setDimension("minecraft:overworld", dimension);
            world.ensureValidationChunkLoaded(0, 0);
            world.ensureValidationChunkLoaded(0, -1);
            block(0, 64, 2, "stone");
            player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
        }

        <T extends Check> T check(Class<T> type) {
            var check = fixture.player.checkManager.getCheck(type);
            check.setEnabled(true);
            return check;
        }

        <T extends ServerboundPacket> PacketReceiveEvent<T> route(PacketType<T> type, T packet) {
            var event = new PacketReceiveEvent<>(fixture.user, ConnectionPhase.PLAY, type, packet);
            fixture.player.checkManager.dispatchEarlyReceive(event);
            return event;
        }

        void wall(String block) {
            block(0, 64, 0, block);
            block(0, 65, 0, block);
        }

        void block(int x, int y, int z, String block) {
            fixture.player.compensatedWorld.applyBlockChangeRawDANGER(x, y, z, state(block));
        }

        @Override
        public void close() throws Exception {
            try {
                fixture.close();
            } finally {
                services.close();
            }
        }
    }
}
