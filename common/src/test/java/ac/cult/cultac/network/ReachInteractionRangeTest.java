package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.Components;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.combat.EntityHitboxes;
import ac.cult.cultac.checks.impl.combat.EntityReach;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.combat.ReachCheck;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.verbose.VerboseCodecs;
import ac.cult.cultac.checks.impl.visibility.AttackEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.AttackPlayerVisibility;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.manager.player.SetbackFixtures;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.ClientVersionFixtures;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveMinecart;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerRotation;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPassengers;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundTeleportEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.ObjIntConsumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

class ReachInteractionRangeTest {
    // ServerPlayer#CREATIVE_ENTITY_INTERACTION_RANGE_MODIFIER
    private static final AttributeModifier CREATIVE =
            new AttributeModifier("minecraft:creative_mode_entity_range", 2.0, AttributeModifier.Operation.ADD_VALUE);
    private static final String REACH = "{\"max_reach\":4.5,\"hitbox_margin\":0.125}";
    private static final String SPEAR = "{\"min_reach\":5,\"max_reach\":4,\"hitbox_margin\":1}";

    @Test
    void attacksAreBoundedByTheEntityInteractionRangeAttribute() throws Exception {
        try (var setup = new Setup()) {
            assertFalse(setup.attack(2.5));
            assertTrue(setup.attack(3.5));
            setup.self().entityInteractionRange.replace(4.5, List.of());
            assertFalse(setup.attack(3.5));
            assertTrue(setup.attack(5.0));
        }
    }

    @Test
    void creativeReachComesFromTheServerModifierNotTheGameMode() throws Exception {
        try (var setup = new Setup()) {
            setup.player.gamemode = GameMode.CREATIVE;
            setup.self().onGameModeChange(true);
            assertTrue(setup.attack(4.5));
            setup.self().entityInteractionRange.replace(3.0, List.of(CREATIVE));
            assertFalse(setup.attack(4.5));
            assertTrue(setup.attack(5.5));
        }
    }

    @Test
    void gameModeChangesKeepTheAttributeAndRespawnsDropOnlyModifiers() throws Exception {
        try (var setup = new Setup()) {
            setup.self().entityInteractionRange.replace(6.0, List.of(CREATIVE));
            setup.self().onGameModeChange(false);
            assertEquals(8.0, setup.self().getEntityInteractionRange());
            setup.self().onRespawn(true, false);
            assertEquals(8.0, setup.self().getEntityInteractionRange());
            setup.self().onRespawn(false, false);
            assertEquals(6.0, setup.self().getEntityInteractionRange());
        }
    }

    @Test
    void mainHandAttackRangeReplacesTheAttributeLimit() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("{\"max_reach\":6,\"hitbox_margin\":0.3}");
            assertFalse(setup.attack(6.2));
            assertTrue(setup.attack(6.5));
            setup.self().entityInteractionRange.replace(10.0, List.of());
            assertTrue(setup.attack(6.5));
        }
    }

    @Test
    void itemRaysHitWithinTheHitboxMargin() throws Exception {
        try (var setup = new Setup()) {
            assertEquals(List.of("PlayerHitboxes"), setup.attack(EntityTypeIds.PLAYER, .9, 2.5));
            setup.hold("{\"max_reach\":4.5,\"hitbox_margin\":0.125}");
            assertEquals(List.of(), setup.attack(EntityTypeIds.PLAYER, .9, 4.0));
            assertEquals(List.of("PlayerHitboxes"), setup.attack(EntityTypeIds.PLAYER, 1.0, 4.0));
        }
    }

    @Test
    void anAttackBeyondReachInPlainSightIsPlayerReachsToFlag() throws Exception {
        try (var setup = new Setup()) {
            Check visibility = setup.player.checkManager.getCheck(AttackPlayerVisibility.class);
            visibility.setEnabled(true);
            var plain = setup.routedAttack(3.7);
            assertEquals(List.of("PlayerReach"), plain.flagged());
            assertTrue(plain.cancelled(), "PlayerReach cancels it");
            assertEquals(0, visibility.violations);
            setup.wall();
            var walled = setup.routedAttack(3.7);
            assertEquals(List.of("PlayerReach"), walled.flagged(), "Beyond every pick range reach owns it");
            assertTrue(walled.cancelled(), "PlayerReach cancels it");
            assertEquals(0, visibility.violations);
            var near = setup.routedAttack(2.5);
            assertEquals(List.of(), near.flagged(), "Visibility cancels an attack through blocks");
            assertTrue(near.cancelled());
            assertEquals(1, visibility.violations);
        }
    }

    @Test
    void anotherSelectionsItemRangeKeepsAnAttackThroughBlocksWithVisibility() throws Exception {
        try (var setup = new Setup()) {
            Check visibility = setup.player.checkManager.getCheck(AttackPlayerVisibility.class);
            visibility.setEnabled(true);
            setup.hold(0, "{\"min_reach\":2,\"max_reach\":4.5,\"hitbox_margin\":0.125}");
            setup.hold(1, null);
            setup.tickEnd();
            setup.wall();
            // Within the held weapon's range, beyond the hand's: the hotbar switch keeps both selections this tick.
            setup.selectSlot(1);
            var routed = setup.routedAttack(3.5);
            assertTrue(routed.cancelled(), "The weapon's selection reaches it and every ray is blocked");
            assertEquals(List.of(), routed.flagged());
            assertEquals(1, visibility.violations);
        }
    }

    @Test
    void aDisabledReachLeavesTheDistanceToVisibility() throws Exception {
        try (var setup = new Setup()) {
            Check visibility = setup.player.checkManager.getCheck(AttackPlayerVisibility.class);
            visibility.setEnabled(true);
            setup.player.checkManager.getCheck(PlayerReach.class).setEnabled(false);
            var routed = setup.routedAttack(3.7);
            assertTrue(routed.cancelled());
            assertEquals(1, visibility.violations);
        }
    }

    @Test
    void aLowTargetOnlyTheEyeInsideGrassReachesStaysWithVisibility() throws Exception {
        for (String mode : new String[] {"plain", "grass", "grass+wall"}) {
            try (var setup = new Setup()) {
                Check visibility = setup.player.checkManager.getCheck(AttackPlayerVisibility.class);
                visibility.setEnabled(true);
                // LocalPlayer#pick's block clip from the crawling eye inside the grass outline hits the grass.
                if (!mode.equals("plain")) setup.block(0, 64, -2, "short_grass");
                if (mode.endsWith("wall")) for (int y = 58; y <= 68; y++) setup.block(0, y, 0, "stone");
                setup.look(0, 0, 22, 0, 22);
                // The near face 2.65 ahead and its top 0.5 below the feet: only the crawling eye is within range.
                var routed = setup.routedAttack(EntityTypeIds.PLAYER, new Vec3(.5, 61.7, 1.45));
                assertEquals(List.of(), routed.flagged(), mode);
                if (mode.equals("plain")) {
                    assertFalse(routed.cancelled(), "The crawling eye sees it");
                    assertEquals(0, visibility.violations);
                } else {
                    assertTrue(routed.cancelled(), mode);
                    assertEquals(1, visibility.violations, mode);
                }
            }
        }
    }

    @Test
    void anInexactTargetBehindAWallJustBeyondItsPhysicalBoxStaysCancelled() throws Exception {
        for (boolean walled : new boolean[] {false, true}) {
            for (double face : new double[] {3.01, 3.025, 3.04}) {
                try (var setup = new Setup()) {
                    Check visibility = setup.player.checkManager.getCheck(AttackPlayerVisibility.class);
                    visibility.setEnabled(true);
                    if (walled) for (int y = 60; y <= 68; y++) setup.block(0, y, 0, "stone");
                    int id = setup.addTarget(EntityTypeIds.PLAYER, new Vec3(.5, 64, -1.5 + face + .3));
                    setup.player.compensatedEntities.getEntity(id).markPositionInexact();
                    var routed = setup.routedAttack(id);
                    String at = "face=" + face + " wall=" + walled;
                    if (face > 3.03) {
                        // The reach box, 0.03125 larger, is beyond range from every eye.
                        assertEquals(List.of("PlayerReach"), routed.flagged(), at);
                        assertTrue(routed.cancelled(), at);
                        assertEquals(0, visibility.violations, at);
                    } else if (walled) {
                        assertEquals(List.of(), routed.flagged(), at);
                        assertTrue(routed.cancelled(), at);
                        assertEquals(1, visibility.violations, at);
                    } else {
                        assertEquals(List.of(), routed.flagged(), at);
                        assertFalse(routed.cancelled(), "In sight and within reach of the reach box: " + at);
                        assertEquals(0, visibility.violations, at);
                    }
                }
            }
        }
    }

    @Test
    void itemRaysLookWithTheYawTheLastTickEndedWith() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("{\"max_reach\":4.5,\"hitbox_margin\":0.125}");
            setup.look(0, 0, -30, 90, 0);
            assertFalse(setup.attack(4.0));
            assertTrue(setup.attack(4.8));
            setup.look(90, 0, -30, 90, 0);
            assertTrue(setup.attack(4.0));
        }
    }

    @Test
    void itemHitsNearerThanTheMinimumReachFlag() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":2,\"max_reach\":4.5,\"hitbox_margin\":0.125}");
            assertTrue(setup.attack(1.0));
            assertFalse(setup.attack(1.5));
            setup.player.gamemode = GameMode.CREATIVE;
            setup.hold("{\"min_creative_reach\":1,\"max_reach\":4.5,\"hitbox_margin\":0.125}");
            assertFalse(setup.attack(1.0));
        }
    }

    @Test
    void piercingWeaponsGrantNoItemReach() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("{\"max_reach\":4.5,\"hitbox_margin\":0.125}");
            assertFalse(setup.attack(4.5));
            setup.hold(Map.of(
                    "minecraft:attack_range",
                    JsonParser.parseString("{\"max_reach\":4.5,\"hitbox_margin\":0.125}"),
                    "minecraft:piercing_weapon",
                    JsonParser.parseString("{}")));
            assertTrue(setup.attack(4.5));
            assertFalse(setup.attack(2.5));
        }
    }

    @Test
    void itemRaysTraceBackFromAMinimumBeyondTheMaximum() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":5,\"max_reach\":4,\"hitbox_margin\":1}");
            assertFalse(setup.attack(4.1));
            assertTrue(setup.attack(5.1));
        }
    }

    @Test
    void knownMovementAlongTheLookShortensAReversedItemRay() throws Exception {
        // ProjectileUtil#getHitEntitiesAlong: from 5 looks back to 4 plus the .5 the last tick left along the look.
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":5,\"max_reach\":4,\"hitbox_margin\":1}");
            assertEquals(.5, setup.drift(.55), 1.0E-3);
            assertEquals(List.of(), setup.attackAlong(0, 4.1, 0));
        }
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":5,\"max_reach\":4,\"hitbox_margin\":1}");
            setup.drift(.55);
            assertEquals(List.of("PlayerReach"), setup.attackAlong(0, 3.6, 0));
        }
    }

    @Test
    void knownMovementAlongTheLookFlipsAReversedItemRayForward() throws Exception {
        // From 4.5 to 4 plus .6 along the look runs forward to 4.6, entering a box at 4.55 but not one at 4.8.
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":4.5,\"max_reach\":4,\"hitbox_margin\":1}");
            assertEquals(.6, setup.drift(.66), 1.0E-3);
            assertEquals(List.of(), setup.attackAlong(0, 4.55, 0));
        }
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":4.5,\"max_reach\":4,\"hitbox_margin\":1}");
            setup.drift(.66);
            assertEquals(List.of("PlayerReach"), setup.attackAlong(0, 4.8, 0));
        }
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":4.5,\"max_reach\":4,\"hitbox_margin\":1}");
            assertEquals(List.of("PlayerReach"), setup.attackAlong(0, 4.55, 0));
        }
    }

    @Test
    void aMotionHandledBeforeThePickReplacesTheKnownMovement() throws Exception {
        // ClientPacketListener#handleSetEntityMotion sets the delta movement to 1 along the look: from 5 to 4 plus 1.
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":5,\"max_reach\":4,\"hitbox_margin\":1}");
            assertEquals(0, setup.drift(0));
            setup.motion(1);
            assertEquals(List.of("PlayerReach"), setup.attackAlong(0, 4.1, 0));
        }
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":5,\"max_reach\":4,\"hitbox_margin\":1}");
            setup.drift(1.0989);
            setup.motion(0);
            assertEquals(List.of(), setup.attackAlong(0, 4.1, 0));
        }
    }

    @Test
    void aMotionTheClientMayNotHaveHandledKeepsBothKnownMovements() throws Exception {
        // Until the motion's trailing ping is answered, the pick may read the motion or what the last tick left.
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":5,\"max_reach\":4,\"hitbox_margin\":1}");
            setup.drift(0);
            setup.pendingMotion(1);
            assertEquals(List.of(), setup.attackAlong(0, 4.1, 0));
        }
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":5,\"max_reach\":4,\"hitbox_margin\":1}");
            setup.drift(1.0989);
            setup.pendingMotion(0);
            assertEquals(List.of(), setup.attackAlong(0, 4.1, 0));
        }
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":5,\"max_reach\":4,\"hitbox_margin\":1}");
            setup.drift(1.0989);
            setup.pendingMotion(1);
            assertEquals(List.of("PlayerReach"), setup.attackAlong(0, 4.1, 0));
        }
    }

    @Test
    void anExplosionAddsToTheMotionBeforeItAndAMotionReplacesTheExplosionBeforeIt() throws Exception {
        // ClientPacketListener#handleAddEntityMotion adds .5 to the motion's .5: from 5 to 4 plus 1 leaves no segment.
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":5,\"max_reach\":4,\"hitbox_margin\":1}");
            setup.drift(0);
            setup.motion(.5);
            setup.explosion(.5);
            assertEquals(List.of("PlayerReach"), setup.attackAlong(0, 4.1, 0));
        }
        // The motion after the push sets .5: from 5 back to 4.5 enters the box at 4.7.
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":5,\"max_reach\":4,\"hitbox_margin\":1}");
            setup.drift(0);
            setup.explosion(.5);
            setup.motion(.5);
            assertEquals(List.of(), setup.attackAlong(0, 4.1, 0));
        }
    }

    @Test
    void oneFlushPingProvingAMotionAndAnExplosionKeepsTheirWireOrder() throws Exception {
        // ClientPacketListener handles the bundle in wire order: the push after the motion adds to it, from 5 to 4
        // plus 1 leaving no segment.
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":5,\"max_reach\":4,\"hitbox_margin\":1}");
            setup.drift(0);
            setup.sharedFlush(true, .5, .5);
            assertEquals(List.of("PlayerReach"), setup.attackAlong(0, 4.1, 0));
        }
        // The motion after the push replaces it: from 5 back to 4.5 enters the box at 4.7.
        try (var setup = new Setup()) {
            setup.hold("{\"min_reach\":5,\"max_reach\":4,\"hitbox_margin\":1}");
            setup.drift(0);
            setup.sharedFlush(false, .5, .5);
            assertEquals(List.of(), setup.attackAlong(0, 4.1, 0));
        }
    }

    @Test
    void anAttackBeforeTheFirstTickAfterARespawnIsCancelledAfterAMotionAndAnUnloadedTickEnd() throws Exception {
        try (var setup = new Setup()) {
            setup.respawnFacing(0, SPEAR);
            setup.motion(1);
            setup.unloadedTickEnd();
            setup.playerLoaded();
            Vec3 to = new Vec3(setup.player.x, setup.player.y, setup.player.z + 1);
            setup.assertCancelledAlong(0, 4.1, () -> {
                setup.move(to);
                setup.loadedTickEnd();
            });
            var result = setup.player.checkManager.getSimulationProcessor().getLastPrediction();
            assertTrue(JavaTickFixture.exact(result), JavaTickFixture.describe(result));
            // The first travel leaves the motion times the air drag .91: from 5 back to 4.91, past a box from 4.1 to
            // 4.7.
            assertEquals(List.of("PlayerReach"), setup.attackAlong(0, 4.1, () -> setup.fall(1)));
            result = setup.exactTickAfter(result);
            // The second leaves .91 of that: from 5 back to 4.17, inside a box from 4.5 to 5.1.
            assertEquals(List.of(), setup.attackAlong(0, 4.5, () -> setup.fall(2)));
            setup.exactTickAfter(result);
        }
    }

    @Test
    void anUnloadedRideTickZeroesAnExplosionBeforeIt() throws Exception {
        try (var setup = new Setup()) {
            setup.respawnFacing(0, SPEAR);
            setup.explosion(.5);
            setup.board(0);
            setup.unloadedTickEnd();
            setup.setPassengers(Setup.BOAT, List.of(Setup.BOAT + 1));
            setup.explosion(.25);
            // ClientLevel#tickPassenger runs Entity#rideTick, whose setDeltaMovement(ZERO) drops the first push.
            assertEquals(
                    new Vec3(0, 0, .25),
                    setup.player.checkManager.getExplosionHandler().secondBread.getVel());
        }
    }

    @Test
    void anAttackInThePlayerLoadedTickIsCancelled() throws Exception {
        // Minecraft#tick sends ServerboundPlayerLoadedPacket before handleKeybinds and the LocalPlayer's first tick.
        try (var setup = new Setup()) {
            setup.respawnFacing(0, REACH);
            setup.unloadedTickEnd();
            setup.playerLoaded();
            setup.assertCancelledAlong(0, 4.0, () -> {
                setup.rotate(0);
                setup.loadedTickEnd();
            });
            assertEquals(List.of(), setup.attackAlong(0, 4.0, 0));
            assertEquals(List.of("PlayerReach"), setup.attackAlong(0, 4.8, 0));
        }
    }

    @Test
    void theRetainedViewHitIsBoundedByTheItemSelectedAfterThePick() throws Exception {
        try (var setup = new Setup()) {
            setup.hold(0, null);
            setup.hold(1, "{\"min_reach\":2,\"max_reach\":4.5,\"hitbox_margin\":0.125}");
            setup.rotate(90);
            setup.tickEnd();
            setup.selectSlot(1);
            assertEquals(1, setup.player.getInventory().inventory.selected);
            assertEquals(List.of("PlayerReach"), setup.attackAhead(1.7, 0));
            assertEquals(List.of(), setup.attackAhead(2.1, 0));
        }
    }

    @Test
    void aTargetMovingAwayPastTheMinimumReachIsJudgedAtItsFarthestPosition() throws Exception {
        try (var setup = new Setup()) {
            setup.standOnAFloor();
            setup.hold(0, null);
            setup.hold(1, "{\"min_reach\":2,\"max_reach\":4.5,\"hitbox_margin\":0.125}");
            setup.rotate(90);
            setup.tickEnd();
            setup.selectSlot(1);
            assertEquals(List.of(), setup.attackAhead(1.5, .6, 0));
            assertEquals(List.of("PlayerReach"), setup.attackAhead(1, .2, 0));
        }
    }

    @Test
    void aMarginOnlyHitIsJudgedAtTheFarthestCornerOfTheTargetBoxes() throws Exception {
        try (var setup = new Setup()) {
            setup.standOnAFloor();
            setup.hold(0, "{\"max_reach\":4.5,\"hitbox_margin\":0.125}");
            setup.hold(1, "{\"min_reach\":2,\"max_reach\":4.5,\"hitbox_margin\":0.125}");
            setup.rotate(0);
            setup.tickEnd();
            assertEquals(List.of(), setup.attackAheadSelecting(.4, 1.5, .6, 1));
            setup.selectSlot(0);
            setup.tickEnd();
            assertEquals(List.of(), setup.attackAheadSelecting(.4, 1.5, 0, 1));
        }
    }

    @Test
    void aCrouchingTargetBelowTheAttackerKeepsItsLegalMinimumReach() throws Exception {
        try (var setup = new Setup()) {
            assertEquals(List.of(), setup.attackBelow(EntityPose.CROUCHING));
        }
    }

    @Test
    void aStandingTargetBelowTheAttackerHitTooCloseFlagsTheMinimumReach() throws Exception {
        try (var setup = new Setup()) {
            assertEquals(List.of("PlayerReach"), setup.attackBelow(EntityPose.STANDING));
        }
    }

    @Test
    void aScaleForTheLastOfManyUnansweredSpawnsIsHeld() throws Exception {
        try (var setup = new Setup()) {
            assertEquals(List.of(), setup.horseScaledAfterManySpawns());
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ProtocolVersion.class,
            names = {"V1_21_11", "V26_1", "V26_2", "V26_3", "V26_4"})
    void aShrunkTargetKeepsItsBoxUntilItsNextTick(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            int id = setup.scaledAhead(3.5, 2);
            setup.answeredScale(id, 1);
            assertEquals(List.of(), setup.attackEntity(id, EntityTypeIds.PLAYER, () -> setup.rotate(0, 0)));
            assertEquals(
                    List.of("PlayerReach"),
                    setup.attackEntity(id, EntityTypeIds.PLAYER, () -> setup.rotate(0, 0)));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ProtocolVersion.class,
            names = {"V1_21_11", "V26_1", "V26_2", "V26_3", "V26_4"})
    void aGrownTargetKeepsItsBoxUntilItsNextTick(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            int id = setup.scaledAhead(3.5, 1);
            setup.answeredScale(id, 2);
            assertEquals(
                    List.of("PlayerReach"),
                    setup.attackEntity(id, EntityTypeIds.PLAYER, () -> setup.rotate(0, 0)));
            assertEquals(List.of(), setup.attackEntity(id, EntityTypeIds.PLAYER, () -> setup.rotate(0, 0)));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ProtocolVersion.class,
            names = {"V1_21_11", "V26_1", "V26_2", "V26_3", "V26_4"})
    void anAttackPastTheOldBoxOfAShrunkTargetFlags(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            int id = setup.scaledAhead(3.7, 2);
            setup.answeredScale(id, 1);
            assertEquals(
                    List.of("PlayerReach"),
                    setup.attackEntity(id, EntityTypeIds.PLAYER, () -> setup.rotate(0, 0)));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ProtocolVersion.class,
            names = {"V1_21_11", "V26_1", "V26_2", "V26_3", "V26_4"})
    void aLookOnlyTheGrownBoxCrossesMissesUntilTheTargetTicks(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            int id = setup.scaledAhead(2, 1);
            setup.rotate(20, 0);
            setup.tickEnd();
            setup.rotate(15, 0);
            setup.tickEnd();
            setup.answeredScale(id, 2);
            assertEquals(
                    List.of("PlayerHitboxes"),
                    setup.attackEntity(id, EntityTypeIds.PLAYER, () -> setup.rotate(15, 0)));
            assertEquals(List.of(), setup.attackEntity(id, EntityTypeIds.PLAYER, () -> setup.rotate(15, 0)));
        }
    }

    @Test
    void aShulkerMovedAfterItGrewHasItsNewBoxAtOnce() throws Exception {
        for (var version : List.of(
                ProtocolVersion.V1_21_11,
                ProtocolVersion.V26_1,
                ProtocolVersion.V26_2,
                ProtocolVersion.V26_3,
                ProtocolVersion.V26_4)) {
            try (var setup = new Setup(version)) {
                Check visibility = setup.player.checkManager.getCheck(AttackEntityVisibility.class);
                visibility.setEnabled(true);
                int id = setup.scaledAt(EntityTypeIds.SHULKER, new Vec3(.5, 65, 3.5), 1);
                setup.answeredScale(id, 3);
                setup.bundledPositionSync(id, new Vec3(.5, 65, 2.5));
                assertEquals(false, setup.routedAttack(id).cancelled(), version::toString);
                assertEquals(0, visibility.violations, version::toString);
            }
        }
    }

    @Test
    void aShulkerMovedAfterItShrankHasItsNewBoxAtOnce() throws Exception {
        for (var version : List.of(
                ProtocolVersion.V1_21_11,
                ProtocolVersion.V26_1,
                ProtocolVersion.V26_2,
                ProtocolVersion.V26_3,
                ProtocolVersion.V26_4)) {
            try (var setup = new Setup(version)) {
                Check visibility = setup.player.checkManager.getCheck(AttackEntityVisibility.class);
                visibility.setEnabled(true);
                int id = setup.scaledAt(EntityTypeIds.SHULKER, new Vec3(.5, 65, 3.5), 3);
                setup.answeredScale(id, 1);
                setup.bundledPositionSync(id, new Vec3(.5, 65, 2.5));
                assertEquals(true, setup.routedAttack(id).cancelled(), version::toString);
                assertEquals(1, visibility.violations, version::toString);
            }
        }
    }

    @Test
    void aShulkerMovedBeforeItGrewKeepsItsBoxUntilItTicks() throws Exception {
        for (var version : List.of(
                ProtocolVersion.V1_21_11,
                ProtocolVersion.V26_1,
                ProtocolVersion.V26_2,
                ProtocolVersion.V26_3,
                ProtocolVersion.V26_4)) {
            try (var setup = new Setup(version)) {
                Check visibility = setup.player.checkManager.getCheck(AttackEntityVisibility.class);
                visibility.setEnabled(true);
                int id = setup.scaledAt(EntityTypeIds.SHULKER, new Vec3(.5, 65, 3.5), 1);
                setup.bundledPositionSync(id, new Vec3(.5, 65, 2.5));
                setup.answeredScale(id, 3);
                assertEquals(true, setup.routedAttack(id).cancelled(), version::toString);
                assertEquals(1, visibility.violations, version::toString);
            }
        }
    }

    @Test
    void aShulkerMovedBeforeItShrankKeepsItsBoxUntilItTicks() throws Exception {
        for (var version : List.of(
                ProtocolVersion.V1_21_11,
                ProtocolVersion.V26_1,
                ProtocolVersion.V26_2,
                ProtocolVersion.V26_3,
                ProtocolVersion.V26_4)) {
            try (var setup = new Setup(version)) {
                Check visibility = setup.player.checkManager.getCheck(AttackEntityVisibility.class);
                visibility.setEnabled(true);
                int id = setup.scaledAt(EntityTypeIds.SHULKER, new Vec3(.5, 65, 3.5), 3);
                setup.bundledPositionSync(id, new Vec3(.5, 65, 2.5));
                setup.answeredScale(id, 1);
                assertEquals(false, setup.routedAttack(id).cancelled(), version::toString);
                assertEquals(0, visibility.violations, version::toString);
            }
        }
    }

    @Test
    void anAttackOutsideBothBoxesOfAMovedShulkerFlags() throws Exception {
        for (var version : List.of(
                ProtocolVersion.V1_21_11,
                ProtocolVersion.V26_1,
                ProtocolVersion.V26_2,
                ProtocolVersion.V26_3,
                ProtocolVersion.V26_4)) {
            try (var setup = new Setup(version)) {
                Check visibility = setup.player.checkManager.getCheck(AttackEntityVisibility.class);
                visibility.setEnabled(true);
                int id = setup.scaledAt(EntityTypeIds.SHULKER, new Vec3(.5, 65, 4.5), 1);
                setup.answeredScale(id, 3);
                setup.bundledPositionSync(id, new Vec3(.5, 65, 3.5));
                assertEquals(true, setup.routedAttack(id).cancelled(), version::toString);
                assertEquals(1, visibility.violations, version::toString);
            }
        }
    }

    @Test
    void anAttackOutsideBothBoxesOfAMovedShrunkShulkerFlags() throws Exception {
        for (var version : List.of(
                ProtocolVersion.V1_21_11,
                ProtocolVersion.V26_1,
                ProtocolVersion.V26_2,
                ProtocolVersion.V26_3,
                ProtocolVersion.V26_4)) {
            try (var setup = new Setup(version)) {
                Check visibility = setup.player.checkManager.getCheck(AttackEntityVisibility.class);
                visibility.setEnabled(true);
                int id = setup.scaledAt(EntityTypeIds.SHULKER, new Vec3(.5, 65, 4.5), 3);
                setup.answeredScale(id, 1);
                setup.bundledPositionSync(id, new Vec3(.5, 65, 3.5));
                assertEquals(true, setup.routedAttack(id).cancelled(), version::toString);
                assertEquals(1, visibility.violations, version::toString);
            }
        }
    }

    @Test
    void dataWhoseHandlerSizesTheEntityAppliesItsScaleAtOnce() throws Exception {
        for (var version : List.of(ProtocolVersion.V1_21_11, ProtocolVersion.V26_2, ProtocolVersion.V26_3)) {
            try (var setup = new Setup(version)) {
                int state = version == ProtocolVersion.V1_21_11 ? 17 : 18;
                assertEquals(2F, setup.sizeAfterData("shulker", 16, Direction.UP));
                assertEquals(1F, setup.sizeAfterData("shulker", 17, (byte) 0));
                assertEquals(2F, setup.sizeAfterData("sniffer", state, 0));
                assertEquals(1F, setup.sizeAfterData("sniffer", state + 1, 0));
                assertEquals(2F, setup.sizeAfterData("salmon", 17, 0));
                assertEquals(1F, setup.sizeAfterData("salmon", 16, false));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ProtocolVersion.class,
            names = {"V1_21_11", "V26_1", "V26_2", "V26_3", "V26_4"})
    void aPoseResizesTheTargetAtOnce(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            int id = setup.scaledAhead(3.5, 2);
            setup.answeredScale(id, 1);
            setup.player.compensatedEntities.updateEntityMetadata(
                    id,
                    List.of(new EntityMetadata.Entry(6, EntityPose.STANDING, ByteBuffer.allocate(0))));
            assertEquals(
                    List.of("PlayerReach"),
                    setup.attackEntity(id, EntityTypeIds.PLAYER, () -> setup.rotate(0, 0)));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ProtocolVersion.class,
            names = {"V1_21_11", "V26_1", "V26_2", "V26_3", "V26_4"})
    void aTargetOutsideTheLoadedChunksKeepsItsBox(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            float yaw = (float) Math.toDegrees(Math.atan2(1.1, 3.3));
            int id = setup.scaledAt(EntityTypeIds.ZOMBIE, new Vec3(setup.player.x - 1.1, 64, setup.player.z + 3.3), 1);
            setup.player.compensatedEntities.getEntity(id).refreshDimensions(setup.player);
            setup.rotate(yaw, 0);
            setup.tickEnd();
            setup.answeredScale(id, 2);
            for (int tick = 0; tick < 3; tick++) {
                assertEquals(
                        List.of("EntityReach"),
                        setup.attackEntity(id, EntityTypeIds.ZOMBIE, () -> setup.rotate(yaw, 0)));
            }
            setup.player.compensatedWorld.ensureValidationChunkLoaded(-1, 0);
            setup.tickEnd();
            assertEquals(List.of(), setup.attackEntity(id, EntityTypeIds.ZOMBIE, () -> setup.rotate(yaw, 0)));
        }
    }

    @Test
    void aClientWithoutTickEndsMayShowEitherSizeUntilItsNextKnownTick() throws Exception {
        for (double[] change : new double[][] {{1, 2}, {2, 1}}) {
            try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
                int id = setup.scaledAhead(3.5, change[0]);
                ClientVersionFixtures.setClientVersion(setup.player, ClientVersion.V_1_21);
                setup.answeredScale(id, change[1]);
                assertEquals(List.of(), setup.attackEntity(id, EntityTypeIds.PLAYER, () -> setup.rotate(0, 0)));
                assertEquals(
                        change[1] == 2 ? List.of() : List.of("PlayerReach"),
                        setup.attackEntity(id, EntityTypeIds.PLAYER, () -> setup.rotate(0, 0)));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = ProtocolVersion.class,
            names = {"V1_21_11", "V26_1", "V26_2", "V26_3", "V26_4"})
    void aRidersOwnScaleReachesThePickEyeOnlyAfterTheClientTicks(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.board(0);
            setup.selfScale(2);
            assertEquals(1F, setup.player.pickEyeScale());
            setup.tickEnd();
            assertEquals(2F, setup.player.pickEyeScale());
        }
    }

    @Test
    void aProvenSelfScaleReachesThePickEyeOnlyAfterTheClientTicks() throws Exception {
        try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
            setup.standOnAFloor();
            setup.selfScale(2);
            setup.rotate(0, 0);
            setup.tickEnd();
            assertEquals(2F, setup.player.dimensionScale);
            setup.selfScale(1);
            assertEquals(1F, setup.player.getScale());
            assertEquals(List.of(), setup.attackAboveAhead(2));
        }
    }

    @Test
    void aSelfScaleTheClientTickedThroughMovesThePickEye() throws Exception {
        try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
            setup.standOnAFloor();
            setup.selfScale(2);
            setup.rotate(0, 0);
            setup.tickEnd();
            setup.selfScale(1);
            setup.rotate(0, 0);
            setup.tickEnd();
            assertEquals(1F, setup.player.dimensionScale);
            assertEquals(List.of("PlayerHitboxes"), setup.attackAboveAhead(2));
        }
    }

    @Test
    void aGrownSelfScaleReachesThePickEyeOnlyAfterTheClientTicks() throws Exception {
        try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
            setup.standOnAFloor();
            setup.rotate(0, 0);
            setup.tickEnd();
            setup.selfScale(2);
            assertEquals(1F, setup.player.dimensionScale);
            assertEquals(List.of("PlayerHitboxes"), setup.attackAboveAhead(2));
            assertEquals(2F, setup.player.dimensionScale);
            assertEquals(List.of(), setup.attackAboveAhead(2));
        }
    }

    @Test
    void aGrownSelfScaleReachesAHoveringPickEyeOnceTheClientTicks() throws Exception {
        try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
            setup.hover();
            setup.selfScale(2);
            setup.rotate(0, 0);
            setup.tickEnd();
            assertEquals(1F, setup.player.dimensionScale);
            assertEquals(List.of(), setup.attackAboveAhead(2));
        }
    }

    @Test
    void aClientWithoutTickEndsPicksAtTheProvenSelfScale() throws Exception {
        try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
            setup.standOnAFloor();
            ClientVersionFixtures.setClientVersion(setup.player, ClientVersion.V_1_21);
            setup.rotate(0, 0);
            setup.selfScale(2);
            assertEquals(1F, setup.player.dimensionScale);
            assertEquals(List.of(), setup.attackAboveAhead(2));
        }
    }

    @Test
    void aMarginHitFromInsideTheGrownTargetBoxesIsJudgedAtItsFarthestProjection() throws Exception {
        try (var setup = new Setup()) {
            setup.standOnAFloor();
            setup.hold(0, "{\"min_reach\":2,\"max_reach\":4.5,\"hitbox_margin\":1}");
            setup.hold(1, "{\"min_reach\":4.3,\"max_reach\":4.5,\"hitbox_margin\":1}");
            setup.rotate(0);
            setup.tickEnd();
            assertEquals(List.of(), setup.attackSelecting(new Vec3(0, 0, 3), new Vec3(1.1, 0, .5), 1, 0));
        }
    }

    @Test
    void aRayStartingWithinTheMarginPastEveryTargetBoxMisses() throws Exception {
        try (var setup = new Setup()) {
            setup.hold(0, "{\"min_reach\":2,\"max_reach\":4.5,\"hitbox_margin\":1}");
            setup.hold(1, "{\"min_reach\":2,\"max_reach\":4.5,\"hitbox_margin\":1}");
            setup.rotate(0);
            setup.tickEnd();
            assertEquals(
                    List.of("PlayerHitboxes"), setup.attackSelecting(new Vec3(1, 0, 2.3), new Vec3(0, 0, 0), 1, 0));
        }
    }

    @Test
    void boatRidersPickWithTheHeadYawTheBoatLeftUnclamped() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("{\"max_reach\":4.5,\"hitbox_margin\":0.125}");
            setup.board(0);
            setup.rotate(0);
            setup.tickEnd();
            // ClientPacketListener#handleRotatePlayer turns the rider backwards; positionRider clamps only its yaw.
            setup.forcedRotation(180);
            setup.rotate(255);
            setup.tickEnd();
            assertEquals(List.of(), setup.attackAlong(180, 4.0, 255));
            assertEquals(List.of("PlayerReach"), setup.attackAlong(180, 4.0, 255));
        }
        try (var setup = new Setup()) {
            setup.hold("{\"max_reach\":4.5,\"hitbox_margin\":0.125}");
            setup.board(0);
            setup.rotate(0);
            setup.tickEnd();
            setup.forcedRotation(180);
            setup.rotate(255);
            setup.tickEnd();
            assertEquals(List.of("PlayerReach"), setup.attackAlong(180, 4.8, 255));
        }
    }

    @Test
    void firstBoatMountsTurnTheHeadToTheBoat() throws Exception {
        try (var setup = new Setup()) {
            setup.hold("{\"max_reach\":4.5,\"hitbox_margin\":0.125}");
            setup.rotate(0);
            setup.tickEnd();
            setup.board(90);
            assertEquals(List.of(), setup.attackAlong(90, 4.0, 90));
            assertEquals(List.of("PlayerReach"), setup.attackAlong(90, 4.8, 90));
            setup.rotate(0);
            setup.tickEnd();
            setup.board(90);
            assertEquals(List.of("PlayerReach"), setup.attackAlong(90, 4.0, 0));
        }
    }

    @Test
    void aNewLocalPlayerIsJudgedWithTheHeadYawOfItsFirstTick() throws Exception {
        // LivingEntity's constructor head yaw, between 0 and 2*PI degrees, holds only until the first tick.
        try (var setup = new Setup()) {
            setup.standOnAFloor();
            setup.respawnFacing(90, REACH);
            setup.unloadedTickEnd();
            setup.playerLoaded();
            setup.assertCancelledAlong(3, 4.0, () -> {
                setup.rotate(90);
                setup.loadedTickEnd();
            });
            assertEquals(List.of("PlayerReach"), setup.attackAlong(3, 4.0, 90));
            assertEquals(List.of("PlayerHitboxes"), setup.attackAlong(20, 4.0, 90));
            assertEquals(List.of(), setup.attackAlong(90, 4.0, 90));
            assertEquals(List.of("PlayerReach"), setup.attackAlong(90, 4.8, 90));
        }
    }

    @Test
    void playerAndEntityTargetsFlagTheirOwnReachAndHitboxChecks() throws Exception {
        try (var setup = new Setup()) {
            assertEquals(List.of("PlayerReach"), setup.attack(EntityTypeIds.PLAYER, .5, 3.5));
            assertEquals(List.of("EntityReach"), setup.attack(EntityTypeIds.ZOMBIE, .5, 3.5));
            assertEquals(List.of(), setup.attack(EntityTypeIds.ZOMBIE, .5, 2.5));
            assertEquals(List.of("PlayerHitboxes"), setup.attack(EntityTypeIds.PLAYER, 2.5, 2.0));
            assertEquals(List.of("EntityHitboxes"), setup.attack(EntityTypeIds.ZOMBIE, 2.5, 2.0));
        }
    }

    // A Java client holds a target moved only by proven movements exactly where the server tracks it.
    @Test
    void aTargetMovedOnlyByBundledMovementsIsJudgedWithoutAMargin() throws Exception {
        try (var setup = new Setup()) {
            setup.standOnAFloor();
            assertFalse(setup.attack(2.99));
            assertTrue(setup.attack(3.01));
            assertEquals(List.of(), setup.attackAfter(2.99, entity -> setup.moveAwayAndBack(entity, 4)));
            assertEquals(List.of("EntityReach"), setup.attackAfter(3.01, entity -> setup.moveAwayAndBack(entity, 4)));
        }
    }

    // A folded queue samples the client's interpolation only approximately.
    @Test
    void aTargetWhoseQueueFoldedKeepsTheMargin() throws Exception {
        try (var setup = new Setup()) {
            setup.standOnAFloor();
            assertEquals(List.of(), setup.attackAfter(3.01, entity -> setup.moveAwayAndBack(entity, 200)));
            assertEquals(List.of("EntityReach"), setup.attackAfter(3.10, entity -> setup.moveAwayAndBack(entity, 200)));
        }
    }

    // A snap assigns a position without proving that every feasible client took it.
    @Test
    void aSnapOntoAFarPositionSyncKeepsTheMargin() throws Exception {
        try (var setup = new Setup()) {
            setup.standOnAFloor();
            assertEquals(List.of(), setup.attackAfter(3.01, entity -> snapAwayAndBack(setup, entity)));
            assertEquals(List.of("EntityReach"), setup.attackAfter(3.10, entity -> snapAwayAndBack(setup, entity)));
        }
    }

    private static void snapAwayAndBack(Setup setup, PacketEntity entity) {
        setup.moveAwayAndBack(entity, 2);
        Vec3 at = entity.newPacketLocation.targetPosition();
        setup.bundledPositionSync(entity.getEntityId(), at.add(100, 0, 0));
        setup.bundledPositionSync(entity.getEntityId(), at);
        setup.moveAwayAndBack(entity, 2);
    }

    // The client sets a far teleport's position at once, where the model interpolates toward it.
    @Test
    void aTargetTeleportedAwayAndBackKeepsTheMargin() throws Exception {
        try (var setup = new Setup()) {
            setup.bind();
            int id = 101;
            double z = 3.01 - 1.2;
            setup.player.compensatedEntities.addEntity(id, EntityTypeIds.ZOMBIE, new Vec3(.5, 64, z), 0, 0, 0);
            setup.teleport(id, new Vec3(.5, 64, z + 100));
            setup.teleport(id, new Vec3(.5, 64, z - .02));
            assertEquals(List.of(), setup.attackEntity(id, EntityTypeIds.ZOMBIE, () -> {}));
        }
    }

    private static final List<ProtocolVersion> CODEC_BASE_VERSIONS =
            List.of(ProtocolVersion.MODEL, ProtocolVersion.V26_3, ProtocolVersion.V1_21_4);

    // ClientPacketListener#handleTeleportEntity places the entity and keeps the base relative moves decode from.
    @Test
    void aRelativeMoveAfterATeleportDecodesFromTheBaseTheTeleportKept() throws Exception {
        List<String> failures = new ArrayList<>();
        for (ProtocolVersion version : CODEC_BASE_VERSIONS) {
            try (var setup = new Setup(version)) {
                int id = setup.spawn(new Vec3(.5, 64, 1));
                setup.teleport(id, new Vec3(10.5, 64, 1));
                setup.moveRelative(id, 0, 0, 1024);
                PacketEntity entity = setup.player.compensatedEntities.getEntity(id);
                Vec3 target = entity.newPacketLocation.targetPosition();
                if (!target.equals(new Vec3(.5, 64, 1.25))) failures.add(version + ": " + target);
            }
        }
        assertEquals(List.of(), failures);
    }

    // The move lands a quarter block past the spawn, half a block beyond reach, though the teleport placed it in reach.
    @Test
    void aTargetMovedFromTheBaseATeleportKeptFlagsWhereTheTeleportPlacedIt() throws Exception {
        assertEquals(
                List.of(),
                teleportThenMoveFlags(
                        new Vec3(.5, 64, 2.05), (setup, id) -> {}, new Vec3(.5, 64, .8), List.of("EntityReach")));
    }

    // ClientPacketListener#handleEntityPositionSync sets the base that later teleports keep.
    @Test
    void aPositionSyncAfterATeleportResetsTheBase() throws Exception {
        assertEquals(
                List.of(),
                teleportThenMoveFlags(
                        new Vec3(.5, 64, 5.3),
                        (setup, id) -> {
                            setup.teleport(id, new Vec3(.5, 64, 8.3));
                            // The teleport's steps end first; a sync landing on steps still owed would send the
                            // zombie back along them.
                            for (int tick = 0; tick < 6; tick++) setup.tickEnd();
                            setup.sendPositionSync(id, new Vec3(.5, 64, 1.3));
                            setup.pongThrough(setup.player.lastTransactionSent.get() + 1);
                        },
                        new Vec3(.5, 64, 11.3),
                        List.of()));
    }

    // From 1.21.5 a snap keeps the teleport's owed steps, which carry the zombie out of reach; before it, the zombie
    // stays on the synced base.
    @Test
    void aPositionSyncOnStepsATeleportStillOwesSendsTheZombieBackAlongThem() throws Exception {
        List<String> outcomes = new ArrayList<>();
        for (ProtocolVersion version : CODEC_BASE_VERSIONS) {
            try (var setup = new Setup(version)) {
                int id = setup.spawn(new Vec3(.5, 64, 21.3));
                setup.teleport(id, new Vec3(.5, 64, 31.3));
                setup.sendPositionSync(id, new Vec3(.5, 64, 1.3));
                setup.pongThrough(setup.player.lastTransactionSent.get() + 1);
                setup.teleport(id, new Vec3(.5, 64, 11.3));
                setup.moveRelative(id, 0, 0, 1024);
                PacketEntity entity = setup.player.compensatedEntities.getEntity(id);
                for (int tick = 0; tick < 100 && entity.newPacketLocation.hasActiveInterpolationTarget(); tick++)
                    setup.tickEnd();
                outcomes.add(version + ": " + setup.attackOutcome(id));
            }
        }
        assertEquals(List.of("V26_4: exempt []", "V26_3: exempt []", "V1_21_4: measured []"), outcomes);
    }

    // ViaBackwards 26.3->26.2 sums a stepped move into the one delta handleMoveEntity decodes from the kept base.
    @Test
    void aViaBackwardsSteppedMoveAfterATeleportDecodesFromTheBaseTheTeleportKept() throws Exception {
        var steps = new EntityDelta.Stepped(List.of(
                new EntityDelta.Step((short) 0, (short) 0, (short) 512, 1),
                new EntityDelta.Step((short) 0, (short) 0, (short) 512, 1)));
        assertEquals(
                List.of(),
                trackedAfterAMove(
                        () -> new Setup(ProtocolVersion.MODEL, ProtocolVersion.V26_2),
                        "minecraft:zombie",
                        (setup, id) -> setup.teleport(id, new Vec3(.5, 64, 10)),
                        steps,
                        new Vec3(.5, 64, 1.25)));
    }

    // ItemFrame#recalculateBoundingBox syncs the base on the Entity#setPos a hanging entity's teleport reaches.
    @Test
    void aRelativeMoveAfterAnItemFrameTeleportDecodesFromTheTeleport() throws Exception {
        assertEquals(
                List.of(),
                trackedAfterAMove(
                        () -> new Setup(ProtocolVersion.MODEL),
                        "minecraft:item_frame",
                        (setup, id) -> setup.teleport(id, new Vec3(.5, 64, 10)),
                        new EntityDelta.Linear((short) 0, (short) 0, (short) 1024),
                        new Vec3(.5, 64, 10.25)));
    }

    // ClientPacketListener#handleMinecartAlongTrack only queues lerp steps.
    @Test
    void aRelativeMoveAfterAMinecartStepDecodesFromTheBaseTheStepKept() throws Exception {
        assertEquals(
                List.of(),
                trackedAfterAMove(
                        () -> new Setup(ProtocolVersion.MODEL),
                        "minecraft:minecart",
                        (setup, id) -> setup.moveMinecart(id, new Vec3(.5, 64, 10)),
                        new EntityDelta.Linear((short) 0, (short) 0, (short) 1024),
                        new Vec3(.5, 64, 1.25)));
    }

    /**
     * Spawns this type at (.5, 64, 1), places it, then moves it by this delta; returns the tracked position when it
     * differs from expected.
     */
    private static List<String> trackedAfterAMove(
            Callable<Setup> setups, String type, ObjIntConsumer<Setup> place, EntityDelta move, Vec3 expected)
            throws Exception {
        List<String> failures = new ArrayList<>();
        try (var setup = setups.call()) {
            int id = setup.spawn(type, new Vec3(.5, 64, 1));
            place.accept(setup, id);
            setup.moveRelative(id, move);
            var tracked = setup.player.compensatedEntities.getTrackedEntity(id);
            Vec3 position = new Vec3(tracked.getX(), tracked.getY(), tracked.getZ());
            if (!position.equals(expected)) failures.add(String.valueOf(position));
        }
        return failures;
    }

    /**
     * Spawns a zombie, runs before, teleports it and moves it a quarter block along the look, then attacks it once its
     * interpolation finished; returns each version and bundling whose flags differ from expected.
     */
    private static List<String> teleportThenMoveFlags(
            Vec3 spawn, ObjIntConsumer<Setup> before, Vec3 teleport, List<String> expected) throws Exception {
        List<String> failures = new ArrayList<>();
        for (ProtocolVersion version : CODEC_BASE_VERSIONS) {
            try (var setup = new Setup(version)) {
                setup.standOnAFloor();
                int id = setup.spawn(spawn);
                before.accept(setup, id);
                setup.teleport(id, teleport);
                setup.moveRelative(id, 0, 0, 1024);
                PacketEntity entity = setup.player.compensatedEntities.getEntity(id);
                for (int tick = 0; tick < 100 && entity.newPacketLocation.hasActiveInterpolationTarget(); tick++)
                    setup.tickEnd();
                List<String> flags = setup.attackEntity(id, EntityTypeIds.ZOMBIE, () -> {});
                if (!flags.equals(expected)) failures.add(version + ": " + flags);
            }
        }
        return failures;
    }

    // A client that received an earlier movement late can be within 64 blocks of a sync the model snaps to.
    @Test
    void aFarSyncDoesNotProveASnap() throws Exception {
        try (var setup = new Setup()) {
            int id = 101;
            setup.player.compensatedEntities.addEntity(id, EntityTypeIds.ZOMBIE, new Vec3(.5, 64, 1), 0, 0, 0);
            PacketEntity entity = setup.player.compensatedEntities.getEntity(id);
            entity.onPositionPath(EntityPositionPath.linear(new Vec3(1.5, 64, 1)), true, null, null, setup.player);
            entity.onMovement(setup.player, true);
            setup.bundledPositionSync(id, new Vec3(-63.3, 64, 1));
            assertFalse(entity.newPacketLocation.hasExactPosition());
        }
    }

    // A seat derived from a vehicle whose position is uncertain is uncertain too.
    @Test
    void aRiderSettledAtAnUncertainSeatKeepsTheMargin() throws Exception {
        try (var setup = new Setup()) {
            setup.player.compensatedEntities.addEntity(101, EntityTypeIds.OAK_BOAT, new Vec3(.5, 64, 1), 0, 0, 0);
            setup.player.compensatedEntities.addEntity(102, EntityTypeIds.ZOMBIE, new Vec3(.5, 64, 1), 0, 0, 0);
            PacketEntity boat = setup.player.compensatedEntities.getEntity(101);
            PacketEntity rider = setup.player.compensatedEntities.getEntity(102);
            rider.mount(boat);
            boat.onBundleFirstTransaction(false, true, .56, 64, 1, setup.player);
            assertFalse(boat.newPacketLocation.hasExactPosition());
            setup.player.compensatedEntities.settleIfUntrackedRider(rider);
            rider.eject();
            assertFalse(rider.newPacketLocation.hasExactPosition());
        }
    }

    // A rider whose vehicle chain has no root gets no seat and no proof.
    @Test
    void aRiderOfAVehicleCycleKeepsTheMargin() throws Exception {
        try (var setup = new Setup()) {
            var entities = setup.player.compensatedEntities;
            entities.addEntity(101, EntityTypeIds.ZOMBIE, new Vec3(.5, 64, 1), 0, 0, 0);
            entities.addEntity(102, EntityTypeIds.ZOMBIE, new Vec3(.5, 64, 1), 0, 0, 0);
            PacketEntity rider = entities.getEntity(101);
            PacketEntity vehicle = entities.getEntity(102);
            rider.mount(vehicle);
            vehicle.mount(rider);
            assertTrue(rider.newPacketLocation.hasExactPosition());
            entities.settleIfUntrackedRider(rider);
            assertFalse(rider.newPacketLocation.hasExactPosition());
        }
    }

    // A rider seated before its ride tick is still at its spawn on the client, 2.99 away.
    @Test
    void aRiderMountedBeforeItsRideTickKeepsTheMargin() throws Exception {
        try (var setup = new Setup()) {
            setup.bind();
            var entities = setup.player.compensatedEntities;
            entities.addEntity(301, EntityTypeIds.OAK_BOAT, new Vec3(.5, 64, 1.81), 0, 0, 0);
            entities.addEntity(302, EntityTypeIds.ZOMBIE, new Vec3(.5, 64, 1.79), 0, 0, 0);
            PacketEntity rider = entities.getEntity(302);
            setup.setPassengers(301, List.of(302));
            assertFalse(rider.newPacketLocation.hasExactPosition());
        }
    }

    // ServerGamePacketListenerImpl#handleAttack accepts attacks up to 3 past entity_interaction_range.
    @Test
    void boatsAreBoundedByTheEntityInteractionRange() throws Exception {
        try (var setup = new Setup()) {
            setup.standOnAFloor();
            for (String key : List.of("oak_boat", "oak_chest_boat", "bamboo_raft", "bamboo_chest_raft")) {
                int type = EntityTypes.defaults().byKey(key).id();
                assertEquals(List.of(), setup.attackBoat(type, 2.9, 0), key);
                assertEquals(List.of("EntityReach"), setup.attackBoat(type, 3.1, 0), key);
                assertEquals(List.of("EntityReach"), setup.attackBoat(type, 5.5, 0), key);
            }
        }
    }

    // AbstractBoat interpolates linearly to the last position the client may have received.
    @Test
    void aMovingBoatIsJudgedWhereverItsInterpolationMayHaveIt() throws Exception {
        try (var setup = new Setup()) {
            setup.standOnAFloor();
            assertEquals(List.of(), setup.attackBoat(EntityTypeIds.OAK_BOAT, 3.5, -1));
            assertEquals(List.of(), setup.attackBoat(EntityTypeIds.OAK_BOAT, 2.9, 1));
            assertEquals(List.of("EntityReach"), setup.attackBoat(EntityTypeIds.OAK_BOAT, 3.1, 1));
        }
    }

    @Test
    void aRiderAttackingItsOwnBoatIsInRange() throws Exception {
        try (var setup = new Setup()) {
            setup.board(0);
            setup.rotate(0, 90);
            setup.tickEnd();
            assertEquals(List.of(), setup.attackEntity(Setup.BOAT, EntityTypeIds.OAK_BOAT, () -> setup.rotate(0, 90)));
        }
    }

    private static final class Setup implements AutoCloseable {
        final RecordConsumerServices services = new RecordConsumerServices();
        final RecordReceiveFixture fixture;
        final CultPlayer player;
        static final int BOAT = 90;
        final CheckManagerListener listener = new CheckManagerListener();
        final List<Check> checks;
        int nextEntity = 100;

        Setup() throws Exception {
            this(ProtocolVersion.MODEL, false);
        }

        // A client that joined with this version on a host of it, not one Via translates from the model.
        Setup(ProtocolVersion version) throws Exception {
            this(version, true);
        }

        // A client of this version that Via translates the server's packets for.
        Setup(ProtocolVersion server, ProtocolVersion client) throws Exception {
            this(server, false);
            Mockito.when(fixture.connection.platform().getClientProtocol()).thenReturn(client);
        }

        private Setup(ProtocolVersion version, boolean originalClient) throws Exception {
            // Simulation's flag verbose needs the tags DataStoreLifecycle registers at startup.
            VerboseCodecs.ensureRegistered();
            // A host of another version is an older host under the model, as Paper and Velocity configure it.
            fixture = version == ProtocolVersion.MODEL
                    ? new RecordReceiveFixture(version, false)
                    : RecordReceiveFixture.olderHost(version, false);
            if (originalClient)
                Mockito.when(fixture.connection.platform().getClientProtocol()).thenReturn(version);
            services.useNetwork(fixture.manager);
            CultAPI.INSTANCE.getPlayerDataManager().addUser(fixture.user);
            player = fixture.user.getCultPlayer();
            player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            checks = List.of(
                    player.checkManager.getCheck(PlayerReach.class),
                    player.checkManager.getCheck(EntityReach.class),
                    player.checkManager.getCheck(PlayerHitboxes.class),
                    player.checkManager.getCheck(EntityHitboxes.class));
            checks.forEach(check -> check.setEnabled(true));
            player.gamemode = GameMode.SURVIVAL;
            player.x = .5;
            player.y = 64;
            player.z = -1.5;
            player.registryState = new ClientComponentRegistries();
            SetbackFixtures.setLoaded(player.getSetbackTeleportUtil(), true);
            var world = player.compensatedWorld;
            var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
            world.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
            world.setDimension("minecraft:overworld", dimension);
            world.ensureValidationChunkLoaded(0, 0);
            world.ensureValidationChunkLoaded(0, -1);
            // ReachCheck#measuredAttacks keeps a tick's attacks only while something observes the player.
            player.observer = new PlayerObserver() {};
            fixture.registrar.register(routes -> routes.registerReceiveListener(PacketListenerPriority.LOW, listener));
        }

        // Tick ends without a position still run LocalPlayer#tick, so a player idling through them stands on a floor.
        void standOnAFloor() {
            for (int x = 0; x <= 1; x++) {
                for (int z = -3; z <= 0; z++) {
                    player.compensatedWorld.updateBlock(new BlockPos(x, 63, z), BlockIds.STONE.defaultState());
                }
            }
            for (int tick = 0; tick < 3; tick++) player.compensatedWorld.removeInvalidPistonLikeStuff(0);
            player.onGround = player.lastOnGround = true;
            player.checkManager.getSimulationProcessor().setLastOnGround(DesyncStatus.TRUE);
        }

        ac.cult.cultac.utils.data.packetentity.PacketEntitySelf self() {
            return player.compensatedEntities.getSelf();
        }

        void hold(String attackRange) {
            hold(Map.of("minecraft:attack_range", JsonParser.parseString(attackRange)));
        }

        void hold(Map<String, JsonElement> components) {
            var sword = ItemUtil.modelItems().stack("minecraft:iron_sword", 1);
            player.getInventory()
                    .inventory
                    .setHeldItem(new SimItemStack(sword.definition(), 1, new Components(components)));
        }

        void hold(int slot, String attackRange) {
            var sword = ItemUtil.modelItems().stack("minecraft:iron_sword", 1);
            Map<String, JsonElement> components = attackRange == null
                    ? Map.of()
                    : Map.of("minecraft:attack_range", JsonParser.parseString(attackRange));
            player.getInventory()
                    .inventory
                    .getInventoryStorage()
                    .setItem(36 + slot, new SimItemStack(sword.definition(), 1, new Components(components)));
        }

        void selectSlot(int slot) {
            var packet = new ServerboundSetCarriedItem(slot);
            var event = new PacketReceiveEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ServerboundPackets.SET_CARRIED_ITEM, packet);
            player.checkManager.dispatchEarlyReceive(event);
            player.checkManager.dispatchReceiveHandlers(event);
        }

        void rotate(float yaw) {
            rotate(yaw, 0);
        }

        void rotate(float yaw, float pitch) {
            var packet = new ServerboundMovePlayer(0, 0, 0, yaw, pitch, false, false, false, true);
            listener.onMovePlayer(
                    new PacketReceiveEvent<>(
                            fixture.user, ConnectionPhase.PLAY, ServerboundPackets.MOVE_PLAYER, packet),
                    player,
                    packet);
        }

        // A player_rotation to this yaw and the Rot ClientPacketListener#handleRotatePlayer answers it with, before
        // the ping after the packet. A client tick sends one Rot of its own, so a second one needs this packet.
        void forcedRotation(float yaw) {
            bind();
            // Pings this fixture answered before it wrote them are written now, so the packet's own follows them.
            int answered = player.lastTransactionReceived.get();
            for (int sent = player.lastTransactionSent.get(); sent < answered; sent++) player.sendTransaction();
            var packet = new ClientboundPlayerRotation(yaw, false, 0, false);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_ROTATION, packet, false);
            new PacketServerTeleport().onPlayerRotation(event, player, packet);
            event.getTasksAfterSend().forEach(Runnable::run);
            var pending = player.getSetbackTeleportUtil().pendingTeleports;
            assertEquals(1, pending.size(), "the rotation awaits its Rot");
            rotate(yaw);
            assertTrue(pending.isEmpty(), "the Rot answers the rotation");
            pongThrough(player.lastTransactionSent.get());
        }

        // Stone from the feet to above the eye, 1.5 blocks down the look.
        void wall() {
            block(0, 64, 0, "stone");
            block(0, 65, 0, "stone");
        }

        void block(int x, int y, int z, String block) {
            int state =
                    DataTables.defaults().registry().block("minecraft:" + block).defaultState();
            player.compensatedWorld.applyBlockChangeRawDANGER(x, y, z, state);
        }

        void tickEnd() {
            listener.processClientTickEndReceive(
                    new PacketReceiveEvent<>(
                            fixture.user,
                            ConnectionPhase.PLAY,
                            ServerboundPackets.CLIENT_TICK_END,
                            ServerboundPackets.CLIENT_TICK_END.opaqueValue()),
                    player);
        }

        // One client tick falling through the air at this speed along +z, looking along +z; the speed along +z its
        // committed prediction leaves as the delta movement the next pick reads.
        double drift(double speed) {
            var simulation = player.checkManager.getSimulationProcessor();
            player.lastX = player.x;
            player.lastY = player.y;
            player.lastZ = player.z;
            player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, player.x, player.y, player.z);
            simulation.seedStartingVelocity(new Vec3(0, 0, speed));
            var packet =
                    new ServerboundMovePlayer(player.x, player.y, player.z + speed, 0, 0, false, false, true, true);
            listener.onMovePlayer(
                    new PacketReceiveEvent<>(
                            fixture.user, ConnectionPhase.PLAY, ServerboundPackets.MOVE_PLAYER, packet),
                    player,
                    packet);
            tickEnd();
            Set<Vec3> movements = simulation.getLastDerivedNextTickVelocities();
            assertEquals(1, movements.size(), movements::toString);
            return movements.iterator().next().z;
        }

        // A set_entity_motion of this speed along +z for the player, its proof answered before the next pick.
        void motion(double speed) {
            bind();
            var packet = new ClientboundEntityMotion(player.entityID, new Vec3d(0, 0, speed));
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_MOTION, packet, false);
            int proof = player.checkManager.getKnockbackHandler().handleEntityVelocity(event, packet);
            event.getTasksAfterSend().forEach(Runnable::run);
            pongThrough(Math.max(proof, player.lastTransactionSent.get()));
            assertNotNull(player.checkManager.getKnockbackHandler().secondBread);
        }

        // A motion of this speed along +z between two pings, the client answering the first but not yet the second.
        void pendingMotion(double speed) {
            bind();
            var knockback = player.checkManager.getKnockbackHandler();
            int proof = knockback.handleDebugPseudoEvent(new Vec3(0, 0, speed), true, player.entityID);
            pongThrough(proof - 1);
            assertNotNull(knockback.firstBread);
        }

        // An explosion pushing the player this far along +z, its proof answered before the next pick: the
        // add_entity_motion ServerExplosion#hurtEntities sends on the model wire.
        void explosion(double push) {
            bind();
            var packet = new ClientboundAddEntityMotion(player.entityID, new Vec3d(0, 0, push));
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY_MOTION, packet, false);
            player.checkManager.getExplosionHandler().onAddEntityMotion(event, player, packet);
            event.getTasksAfterSend().forEach(Runnable::run);
            pongThrough(player.lastTransactionSent.get());
            assertNotNull(player.checkManager.getExplosionHandler().secondBread);
        }

        // A motion and an explosion along +z in one flush bundle, both proven by its one ping, answered before the
        // next pick.
        void sharedFlush(boolean motionFirst, double speed, double push) {
            bind();
            int ping = player.sendTrailingTransaction();
            var motionPacket = new ClientboundEntityMotion(player.entityID, new Vec3d(0, 0, speed));
            var motion = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_MOTION, motionPacket, false);
            var explodePacket = new ClientboundAddEntityMotion(player.entityID, new Vec3d(0, 0, push));
            var explode = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY_MOTION, explodePacket, false);
            motion.sharedPing(ping);
            explode.sharedPing(ping);
            var knockback = player.checkManager.getKnockbackHandler();
            var explosion = player.checkManager.getExplosionHandler();
            if (!motionFirst) explosion.onAddEntityMotion(explode, player, explodePacket);
            knockback.handleEntityVelocity(motion, motionPacket);
            if (motionFirst) explosion.onAddEntityMotion(explode, player, explodePacket);
            motion.getTasksAfterSend().forEach(Runnable::run);
            explode.getTasksAfterSend().forEach(Runnable::run);
            assertEquals(ping, knockback.getLastSent().getTransaction());
            assertEquals(ping, explosion.getLastSent().getTransaction());
            pongThrough(ping);
            assertNotNull(knockback.secondBread);
            // A later set-motion replaces the push even when one pong confirms both packets.
            if (motionFirst) assertNotNull(explosion.secondBread);
            else assertNull(explosion.secondBread);
        }

        // The fixture writes pings only to a bound player.
        private void bind() {
            if (fixture.user.getPlayer() == null) fixture.user.bind(Mockito.mock(PlatformPlayer.class));
        }

        private void pongThrough(int transaction) {
            for (int id = player.lastTransactionReceived.get() + 1; id <= transaction; id++) {
                player.lastTransactionReceived.set(id);
                player.latencyUtils.handleNettySyncTransaction(id);
            }
        }

        // Seats the player behind another passenger of a boat with this yaw at its feet, answering the ping.
        void board(float boatYaw) {
            int boat = BOAT;
            if (player.compensatedEntities.getEntity(boat) == null) {
                player.compensatedEntities.addEntity(
                        boat, EntityTypeIds.OAK_BOAT, new Vec3(.5, 64, -1.5), boatYaw, 0, 0);
                player.compensatedEntities.addEntity(boat + 1, EntityTypeIds.ZOMBIE, new Vec3(.5, 64, -1.5), 0, 0, 0);
            }
            var packet = new ClientboundSetPassengers(boat, List.of(boat + 1, player.entityID));
            player.packetEntityReplication.onSetPassengers(
                    new PacketSendEvent<>(
                            fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false),
                    player,
                    packet);
            int proof = player.compensatedEntities.vehicles.serverPlayerVehicleTransaction;
            player.lastTransactionReceived.set(proof);
            player.latencyUtils.handleNettySyncTransaction(proof);
        }

        // A respawn after facing this yaw whose position teleport the client accepted, answering its ping, holding this
        // attack range.
        void respawnFacing(float yaw, String attackRange) {
            rotate(yaw);
            tickEnd();
            var spawnInfo = new PlayerSpawnInfo(
                    ModelRegistryNamesState.defaults().id("minecraft:dimension_type", "minecraft:overworld"),
                    player.compensatedWorld.getLastClientboundDimension().dimension(),
                    GameMode.SURVIVAL);
            var packet = new ClientboundRespawn(spawnInfo, (byte) 0);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.RESPAWN, packet, false);
            new PacketPlayerRespawn().onRespawn(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
            // The fixture writes no pings; the client answers the one after the respawn.
            pongThrough(player.lastTransactionSent.get() + 1);
            assertFalse(player.packetStateData.localPlayerTickedSinceSpawn);
            SetbackFixtures.setLoaded(player.getSetbackTeleportUtil(), true);
            hold(attackRange);
        }

        // A client tick end before the client has loaded, which LocalPlayer#tick skips.
        void unloadedTickEnd() {
            tickEnd();
            assertFalse(player.packetStateData.playerLoadedIntoLevel);
            assertFalse(player.packetStateData.localPlayerTickedSinceSpawn);
        }

        // ClientPacketListener#notifyPlayerLoaded's ServerboundPlayerLoadedPacket, through the receive pipeline.
        void playerLoaded() {
            fixture.forward(fixture.id(ServerboundPackets.PLAYER_LOADED, "player_loaded"));
            assertTrue(player.packetStateData.playerLoadedIntoLevel);
        }

        // A client tick end of a tick that ran LocalPlayer#tick.
        void loadedTickEnd() {
            tickEnd();
            assertTrue(player.packetStateData.localPlayerTickedSinceSpawn);
        }

        // A client tick that sends this position, from where the player stands.
        void move(Vec3 to) {
            player.lastX = player.x;
            player.lastY = player.y;
            player.lastZ = player.z;
            player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, player.x, player.y, player.z);
            var packet = new ServerboundMovePlayer(to.x, to.y, to.z, 0, 0, false, false, true, true);
            listener.onMovePlayer(
                    new PacketReceiveEvent<>(
                            fixture.user, ConnectionPhase.PLAY, ServerboundPackets.MOVE_PLAYER, packet),
                    player,
                    packet);
        }

        // The client tick this many ticks after a travel that started in the air at 1 along +z with no input:
        // LivingEntity#travelInAir leaves the horizontal movement times .91F and the vertical one, less the gravity
        // .08, times .98F, and the next tick moves by what it left.
        void fall(int ticksAfter) {
            double y = 0, z = 1;
            for (int tick = 0; tick < ticksAfter; tick++) {
                y = (y - .08) * .98F;
                z *= .91F;
            }
            move(new Vec3(player.x, player.y + y, player.z + z));
        }

        // The client tick that just ended committed a prediction of its own, and its movement matched it exactly.
        PredictionResult exactTickAfter(PredictionResult before) {
            PredictionResult result = player.checkManager.getSimulationProcessor().getLastPrediction();
            assertNotSame(before, result, "the tick committed no prediction");
            assertTrue(JavaTickFixture.exact(result), JavaTickFixture.describe(result));
            return result;
        }

        // One client tick attacking a player whose hitbox face is this far straight ahead, then sending this yaw.
        List<String> attackAhead(double distance, float yaw) {
            return attackAt(new Vec3(.5, 64, distance - 1.2), yaw);
        }

        // As attackAhead, the target's relative move this much further ahead sent but not yet proven, and the client
        // ticks its interpolation could have finished in.
        List<String> attackAhead(double distance, double moved, float yaw) {
            return attackAt(new Vec3(.5, 64, distance - 1.2), moved, () -> rotate(yaw));
        }

        // As attackAhead looking straight ahead at a target centred this far to the side, selecting this slot after
        // the client's last pick.
        List<String> attackAheadSelecting(double side, double distance, double moved, int slot) {
            return attackAt(
                    new Vec3(.5 + side, 64, distance - 1.2),
                    new Vec3(0, 0, moved),
                    () -> selectSlot(slot),
                    () -> rotate(0));
        }

        // A target whose feet are this far from the attacker's, its relative move pending as in attackAhead, attacked
        // looking at this pitch with yaw 0 and selecting this slot after the client's last pick.
        List<String> attackSelecting(Vec3 offset, Vec3 moved, int slot, float pitch) {
            Vec3 position = new Vec3(player.x + offset.x, player.y + offset.y, player.z + offset.z);
            return attackAt(position, moved, () -> selectSlot(slot), () -> rotate(0, pitch));
        }

        // A still player in this pose with its feet 1.9 below and 2 ahead of the attacker's, attacked with an item of
        // minimum reach 2.7 and no margin after a tick ending at yaw 90, pitch 45 and sending yaw 0, pitch 45: the
        // item ray looks along yaw 90 and misses, so the view hit at 2.02 * sqrt(2) through a crouching target's top
        // is the vanilla hit.
        List<String> attackBelow(EntityPose pose) {
            return attackBelow(EntityTypeIds.PLAYER, pose);
        }

        // As attackBelow, the target an entity of this type.
        List<String> attackBelow(int type, EntityPose pose) {
            return attackBelow(type, 2.7, () -> player.compensatedEntities.getEntity(nextEntity - 1).actionPose = pose);
        }

        // An update_attributes setting the player's own scale base, its proof answered.
        void selfScale(double base) {
            scale(player.entityID, base);
            pongThrough(player.lastTransactionSent.get());
            assertEquals((float) base, player.getScale());
        }

        // A creative flyer holding still in the air, ending one tick that sends only its look.
        void hover() {
            player.gamemode = GameMode.CREATIVE;
            player.canFly = true;
            player.isFlying = true;
            player.onGround = player.lastOnGround = false;
            rotate(0, 0);
            tickEnd();
        }

        // One client tick attacking a player 2 ahead whose feet are this far above the attacker's, looking along +z.
        List<String> attackAboveAhead(double above) {
            int id = nextEntity++;
            player.compensatedEntities.addEntity(
                    id, EntityTypeIds.PLAYER, new Vec3(player.x, player.y + above, player.z + 2), 0, 0, 0);
            return attackEntity(id, EntityTypeIds.PLAYER, () -> rotate(0, 0));
        }

        // A player this far ahead at the attacker's height, which the client has ticked at this scale.
        int scaledAhead(double distance, double base) {
            return scaledAt(EntityTypeIds.PLAYER, new Vec3(player.x, player.y, player.z + distance), base);
        }

        int scaledAt(int type, Vec3 position, double base) {
            int id = nextEntity++;
            player.compensatedEntities.addEntity(id, type, position, 0, 0, 0);
            answeredScale(id, base);
            rotate(0, 0);
            tickEnd();
            return id;
        }

        // The scale of an entity's box once the client handled a scale of 2 and then this entry, before any tick.
        float sizeAfterData(String type, int index, Object value) {
            int id = scaledAt(EntityTypes.defaults().byKey("minecraft:" + type).id(), new Vec3(.5, 65, 5.5), 1);
            answeredScale(id, 2);
            player.compensatedEntities.updateEntityMetadata(
                    id, List.of(new EntityMetadata.Entry(index, value, ByteBuffer.allocate(0))));
            return player.compensatedEntities.getEntity(id).dimensionScale;
        }

        void answeredScale(int id, double base) {
            scale(id, base);
            pongThrough(player.lastTransactionSent.get());
            assertEquals((float) base, player.compensatedEntities.getEntity(id).scale);
        }

        // An update_attributes setting this entity's scale base.
        private void scale(int id, double base) {
            attribute(id, "minecraft:scale", base);
        }

        // An update_attributes setting this base of this entity's attribute.
        private void attribute(int id, String attribute, double base) {
            bind();
            var packet =
                    new ClientboundUpdateAttributes(id, List.of(new AttributeSnapshot(attribute, base, List.of())));
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, packet, false);
            player.packetEntityReplication.onUpdateAttributes(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
        }

        // 256 zombies behind the attacker spawn with attributes each, then a horse 4 ahead with its feet .5 above the
        // attacker's spawns scaled by 2, all before any answer; once every ping is answered, the empty hand attacks
        // it at yaw 0: its scale-2 near face is at 2.6, within the interaction range 3, and its scale-1 one at 3.3.
        List<String> horseScaledAfterManySpawns() {
            for (int filler = 0; filler < 256; filler++) {
                int id = nextEntity++;
                spawn(id, "minecraft:zombie", new Vec3d(player.x, player.y, player.z - 20));
                scale(id, 1);
            }
            int id = nextEntity++;
            spawn(id, "minecraft:horse", new Vec3d(player.x, player.y + .5, player.z + 4));
            scale(id, 2);
            assertNull(player.compensatedEntities.getEntity(id));
            pongThrough(player.lastTransactionSent.get() + 1);
            PacketEntity horse = player.compensatedEntities.getEntity(id);
            assertEquals(2F, horse.scale);
            rotate(0, 0);
            tickEnd();
            assertEquals(2F, horse.leastScale());
            return attackEntity(id, EntityTypeIds.HORSE, () -> rotate(0, 0));
        }

        // An add_entity of this type at this position, its proof unanswered.
        private void spawn(int id, String type, Vec3d position) {
            bind();
            var packet = new ClientboundAddEntity(id, type, position, 0, 0, 0);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, packet, false);
            player.packetEntityReplication.onAddEntity(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
        }

        private List<String> attackBelow(int type, double minReach, Runnable beforeAttack) {
            hold("{\"min_reach\":" + minReach + ",\"max_reach\":4.5,\"hitbox_margin\":0}");
            rotate(90, 45);
            tickEnd();
            Vec3 position = new Vec3(player.x, player.y - 1.9, player.z + 2);
            return attackAt(type, position, Vec3.ZERO, beforeAttack, () -> rotate(0, 45));
        }

        // One client tick attacking a boat of this type straight ahead at the eye's height whose near face is this far
        // from the eye, its relative move this much further ahead sent but not yet proven.
        List<String> attackBoat(int type, double distance, double moved) {
            Vec3 position = new Vec3(player.x, player.y + 1.62 - .3, player.z + distance + 1.375 / 2);
            return attackAt(type, position, new Vec3(0, 0, moved), () -> {}, () -> rotate(0, 0));
        }

        // One client tick attacking a player whose hitbox face is this far along a look of this yaw from the seat.
        List<String> attackAlong(float lookYaw, double distance, float yaw) {
            return attackAlong(lookYaw, distance, () -> rotate(yaw));
        }

        // One client tick attacking a player whose hitbox face is this far along a look of this yaw, then this
        // movement.
        List<String> attackAlong(float lookYaw, double distance, Runnable movement) {
            return attackAt(along(lookYaw, distance), movement);
        }

        // Attacks a player whose hitbox face is this far along a look of this yaw, then runs the rest of the client's
        // packets; asserts ReachCheck cancelled the attack unmeasured and nothing flagged.
        void assertCancelledAlong(float lookYaw, double distance, Runnable rest) {
            int id = nextEntity++;
            player.compensatedEntities.addEntity(id, EntityTypeIds.PLAYER, along(lookYaw, distance), 0, 0, 0);
            double[] before =
                    checks.stream().mapToDouble(check -> check.violations).toArray();
            var packet = new ServerboundInteract(id, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            var event =
                    new PacketReceiveEvent<>(fixture.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
            player.checkManager.dispatchReceiveHandlers(event);
            assertTrue(event.isCancelled(), "attack on " + id + " passed");
            rest.run();
            assertArrayEquals(
                    before,
                    checks.stream().mapToDouble(check -> check.violations).toArray());
            assertTrue(player.checkManager.getCheck(PlayerReach.class).measuredAttacks().stream()
                    .noneMatch(attack -> attack.entityId() == id));
        }

        private Vec3 along(float lookYaw, double distance) {
            Vec3 seat = player.checkManager
                    .getCheck(PlayerReach.class)
                    .getAttackOrigins()
                    .getFirst();
            double x = -Math.sin(Math.toRadians(lookYaw));
            double z = Math.cos(Math.toRadians(lookYaw));
            double center = distance + .3;
            return new Vec3(seat.x + x * center, seat.y, seat.z + z * center);
        }

        private List<String> attackAt(Vec3 position, float yaw) {
            return attackAt(position, () -> rotate(yaw));
        }

        private List<String> attackAt(Vec3 position, Runnable movement) {
            return attackAt(position, 0, movement);
        }

        private List<String> attackAt(Vec3 position, double moved, Runnable movement) {
            return attackAt(position, new Vec3(0, 0, moved), () -> {}, movement);
        }

        private List<String> attackAt(Vec3 position, Vec3 moved, Runnable beforeAttack, Runnable movement) {
            return attackAt(EntityTypeIds.PLAYER, position, moved, beforeAttack, movement);
        }

        private List<String> attackAt(int type, Vec3 position, Vec3 moved, Runnable beforeAttack, Runnable movement) {
            int id = nextEntity++;
            player.compensatedEntities.addEntity(id, type, position, 0, 0, 0);
            if (moved.x != 0 || moved.y != 0 || moved.z != 0) {
                player.compensatedEntities
                        .getEntity(id)
                        .onBundleFirstTransaction(true, true, moved.x, moved.y, moved.z, player);
                for (int tick = 0; tick < 3; tick++) tickEnd();
            }
            beforeAttack.run();
            return attackEntity(id, type, movement);
        }

        // One client tick attacking this entity, then this movement; returns the checks that flagged.
        private List<String> attackEntity(int id, int type, Runnable movement) {
            double[] before =
                    checks.stream().mapToDouble(check -> check.violations).toArray();
            var packet = new ServerboundInteract(id, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            player.checkManager.dispatchReceiveHandlers(
                    new PacketReceiveEvent<>(fixture.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet));
            movement.run();
            tickEnd();
            assertMeasured(id, type);
            List<String> flagged = new ArrayList<>();
            for (int i = 0; i < checks.size(); i++) {
                if (checks.get(i).violations > before[i])
                    flagged.add(checks.get(i).getCheckName());
            }
            return flagged;
        }

        // One client tick attacking this zombie; returns whether ReachCheck measured it and the checks that flagged.
        private String attackOutcome(int id) {
            double[] before =
                    checks.stream().mapToDouble(check -> check.violations).toArray();
            var packet = new ServerboundInteract(id, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            player.checkManager.dispatchReceiveHandlers(
                    new PacketReceiveEvent<>(fixture.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet));
            tickEnd();
            boolean measured = player.checkManager.getCheck(EntityReach.class).measuredAttacks().stream()
                    .anyMatch(attack -> attack.entityId() == id);
            List<String> flagged = new ArrayList<>();
            for (int i = 0; i < checks.size(); i++) {
                if (checks.get(i).violations > before[i])
                    flagged.add(checks.get(i).getCheckName());
            }
            return (measured ? "measured " : "exempt ") + flagged;
        }

        // CultPlayer keeps yaw in xRot and pitch in yRot; headYaw is the yaw the last tick ended with.
        void look(float headYaw, float lastYaw, float lastPitch, float yaw, float pitch) {
            player.headYaw = headYaw;
            player.lastTickXRot = lastYaw;
            player.lastTickYRot = lastPitch;
            player.xRot = yaw;
            player.yRot = pitch;
        }

        // Attacks a player looked at head-on whose hitbox face is this far from the eye; returns whether it flagged.
        boolean attack(double distance) {
            return !attack(EntityTypeIds.PLAYER, .5, distance).isEmpty();
        }

        record Routed(boolean cancelled, List<String> flagged) {}

        // Attacks a player head-on through the early handlers first, as PacketDispatcher routes it; a cancel ends it.
        Routed routedAttack(double distance) {
            return routedAttack(EntityTypeIds.PLAYER, new Vec3(.5, 64, distance - 1.2));
        }

        Routed routedAttack(int type, Vec3 position) {
            return routedAttack(addTarget(type, position));
        }

        int addTarget(int type, Vec3 position) {
            int id = nextEntity++;
            player.compensatedEntities.addEntity(id, type, position, 0, 0, 0);
            return id;
        }

        Routed routedAttack(int id) {
            var packet = new ServerboundInteract(id, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            var event =
                    new PacketReceiveEvent<>(fixture.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
            double[] before =
                    checks.stream().mapToDouble(check -> check.violations).toArray();
            player.checkManager.dispatchEarlyReceive(event);
            if (!event.isCancelled()) player.checkManager.dispatchReceiveHandlers(event);
            for (Check check : checks) {
                if (check instanceof ReachCheck reach) reach.onPlayerTickEnd(null);
            }
            player.checkManager.getListener(ClientVisibilityProcessor.class).onPlayerTickEnd(null);
            List<String> flagged = new ArrayList<>();
            for (int i = 0; i < checks.size(); i++) {
                if (checks.get(i).violations > before[i])
                    flagged.add(checks.get(i).getCheckName());
            }
            return new Routed(event.isCancelled(), flagged);
        }

        // Attacks an entity at this x whose hitbox face is this far down the look; returns the checks that flagged.
        List<String> attack(int type, double x, double distance) {
            int id = nextEntity++;
            player.compensatedEntities.addEntity(id, type, new Vec3(x, 64, distance - 1.2), 0, 0, 0);
            var packet = new ServerboundInteract(id, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            var event =
                    new PacketReceiveEvent<>(fixture.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet);
            double[] before =
                    checks.stream().mapToDouble(check -> check.violations).toArray();
            player.checkManager.dispatchReceiveHandlers(event);
            for (Check check : checks) {
                if (check instanceof ReachCheck reach) reach.onPlayerTickEnd(null);
            }
            player.checkManager.getListener(ClientVisibilityProcessor.class).onPlayerTickEnd(null);
            assertMeasured(id, type);
            List<String> flagged = new java.util.ArrayList<>();
            for (int i = 0; i < checks.size(); i++) {
                if (checks.get(i).violations > before[i])
                    flagged.add(checks.get(i).getCheckName());
            }
            return flagged;
        }

        // Attacks a zombie whose hitbox face is this far down the look once this history of tracked movements, ending
        // where it spawned, has finished interpolating; returns the checks that flagged.
        List<String> attackAfter(double distance, Consumer<PacketEntity> history) {
            int id = nextEntity++;
            player.compensatedEntities.addEntity(id, EntityTypeIds.ZOMBIE, new Vec3(.5, 64, distance - 1.2), 0, 0, 0);
            PacketEntity entity = player.compensatedEntities.getEntity(id);
            history.accept(entity);
            for (int tick = 0; tick < 1_000 && entity.newPacketLocation.hasActiveInterpolationTarget(); tick++)
                tickEnd();
            assertFalse(entity.newPacketLocation.hasActiveInterpolationTarget());
            assertTrue(entity.newPacketLocation.usesSteppedInterpolation());
            return attackEntity(id, EntityTypeIds.ZOMBIE, () -> {});
        }

        // This many movements half a block along +z and back, each proven by its bundle.
        void moveAwayAndBack(PacketEntity entity, int moves) {
            Vec3 at = entity.desyncClientPos;
            for (int move = 1; move <= moves; move++) {
                Vec3 to = move % 2 == 0 ? at : at.add(0, 0, .5);
                entity.onPositionPath(EntityPositionPath.linear(to), true, null, null, player);
            }
        }

        void setPassengers(int vehicle, List<Integer> passengers) {
            var packet = new ClientboundSetPassengers(vehicle, passengers);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.SET_PASSENGERS, packet, false);
            player.packetEntityReplication.onSetPassengers(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
            pongThrough(player.lastTransactionSent.get() + 1);
        }

        // A position sync in its own bundle, its proof answered.
        void bundledPositionSync(int id, Vec3 to) {
            sendPositionSync(id, to);
            pongThrough(player.lastTransactionSent.get() + 1);
        }

        private void sendPositionSync(int id, Vec3 to) {
            var packet = new ClientboundEntityPositionSync(
                    id, new PositionPath.Linear(new Vec3d(to.x, to.y, to.z)), 0, 0, false);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
            player.packetEntityReplication.onEntityPositionSync(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
        }

        // An absolute entity teleport in its own bundle, its proof answered.
        void teleport(int id, Vec3 to) {
            var packet =
                    new ClientboundTeleportEntity(id, new Vec3d(to.x, to.y, to.z), Vec3d.ZERO, 0, 0, Set.of(), false);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.TELEPORT_ENTITY, packet, false);
            player.packetEntityReplication.onTeleportEntity(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
            pongThrough(player.lastTransactionSent.get() + 1);
        }

        // A zombie spawned by add_entity, which gives the tracker its codec base, its proof answered.
        int spawn(Vec3 at) {
            return spawn("minecraft:zombie", at);
        }

        int spawn(String type, Vec3 at) {
            bind();
            int id = nextEntity++;
            var packet = new ClientboundAddEntity(id, type, new Vec3d(at.x, at.y, at.z), 0, 0, 0);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, packet, false);
            player.packetEntityReplication.onAddEntity(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
            pongThrough(player.lastTransactionSent.get());
            assertNotNull(player.compensatedEntities.getEntity(id));
            return id;
        }

        // A move_entity of these 1/4096 block deltas, its proof answered.
        void moveRelative(int id, int xa, int ya, int za) {
            moveRelative(id, new EntityDelta.Linear((short) xa, (short) ya, (short) za));
        }

        void moveRelative(int id, EntityDelta delta) {
            var packet = new ClientboundMoveEntity(id, delta, 0, 0, false, true, false);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_ENTITY, packet, false);
            player.packetEntityReplication.onMoveEntity(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
            pongThrough(player.lastTransactionSent.get() + 1);
        }

        // A move_minecart_along_track ending at this position, its proof answered.
        void moveMinecart(int id, Vec3 to) {
            var step = new ClientboundMoveMinecart.Step(new Vec3d(to.x, to.y, to.z), new Vec3d(0, 0, 0), 0, 0, 1);
            var packet = new ClientboundMoveMinecart(id, List.of(step));
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOVE_MINECART, packet, false);
            player.packetEntityReplication.onMoveMinecart(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
            pongThrough(player.lastTransactionSent.get() + 1);
        }

        // The attack reached ReachCheck's measurement, so no exemption in ReachCheck#handleInteract dropped it.
        private void assertMeasured(int id, int type) {
            ReachCheck reach = type == EntityTypeIds.PLAYER
                    ? player.checkManager.getCheck(PlayerReach.class)
                    : player.checkManager.getCheck(EntityReach.class);
            assertTrue(
                    reach.measuredAttacks().stream().anyMatch(attack -> attack.entityId() == id),
                    "attack on " + id + " exempt");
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
