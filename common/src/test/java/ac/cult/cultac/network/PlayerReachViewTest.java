package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.combat.EntityHitboxes;
import ac.cult.cultac.checks.impl.combat.EntityReach;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PlayerReachViewTest {
    private static final int STAND = 101;
    private static final int TARGET = 102;

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_2"})
    void theViewUsesHeadYawAndCurrentPitch(ClientVersion version) throws Exception {
        attack(version, true, new Vec3(0, 0, 2), 0, 0);
    }

    @ParameterizedTest
    @EnumSource(value = ClientVersion.class, names = {"V_1_21_11", "V_26_1", "V_26_2"})
    void theViewPicksAMobAlongTheHeadToo(ClientVersion version) throws Exception {
        attackMob(version, true, new Vec3(0, 0, 2), 0);
        attackMob(version, true, new Vec3(0.32, 0, 2), 1);
        attackMob(version, false, new Vec3(0, 0, 2), 1);
    }

    @Test
    void aMissBesideTheHeadRayStillFlags() throws Exception {
        attack(ClientVersion.V_1_21_11, true, new Vec3(0.32, 0, 2), 1, 0);
    }

    @Test
    void theOldPitchCannotPickAPlayerAboveTheLevelRay() throws Exception {
        // At Z = 1 the old ray is tan(60) above the eye. Only that stale pitch hits.
        attack(ClientVersion.V_1_21_11, true, new Vec3(0, 2, 1), 1, 0);
    }

    @Test
    void aHitBeyondThreeBlocksStillFlagsReach() throws Exception {
        attack(ClientVersion.V_1_21_11, true, new Vec3(0, 0, 3.02), 0, 1);
    }

    @Test
    void aStandingPlayerAndTheNewViewUseTheCurrentYaw() throws Exception {
        attack(ClientVersion.V_1_21_11, false, new Vec3(0, 0, 2), 1, 0);
        attack(ClientVersion.V_26_3, true, new Vec3(0, 0, 2), 1, 0);
    }

    // Head yaw 0 faces +Z. The mouse turns the player toward +X and levels the pitch before pick.
    // The target's near face is measured from the attacker's feet.
    private static void attack(ClientVersion version, boolean mounted, Vec3 face, int misses, int far)
            throws Exception {
        attack(version, mounted, face, misses, far, false);
    }

    private static void attackMob(ClientVersion version, boolean mounted, Vec3 face, int misses) throws Exception {
        attack(version, mounted, face, misses, 0, true);
    }

    private static void attack(
            ClientVersion version, boolean mounted, Vec3 face, int misses, int far, boolean mob) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            Vec3 feet = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(feet, Vec3.ZERO);
            if (mounted) {
                f.player.compensatedEntities.addEntity(STAND, EntityTypeIds.ARMOR_STAND, feet, 0, 0, 0);
                f.setPassengers(STAND, List.of(f.player.entityID));
                f.pongThrough(f.player.lastTransactionSent.get());
                f.rideTick();
                feet = f.player.compensatedEntities.lastRideTickSeat();
            }
            Vec3 target = feet.add(face.x, face.y, face.z + 0.6F / 2);
            if (mob) f.player.compensatedEntities.addEntity(TARGET, EntityTypeIds.ZOMBIE, target, 0, 0, 0);
            else f.addRemotePlayer(TARGET, target, GameMode.SURVIVAL);
            f.pongThrough(f.player.lastTransactionSent.get());
            var checks = f.player.checkManager;
            Check reach = mob ? checks.getCheck(EntityReach.class) : checks.getCheck(PlayerReach.class);
            Check boxes = mob ? checks.getCheck(EntityHitboxes.class) : checks.getCheck(PlayerHitboxes.class);
            reach.setEnabled(true);
            boxes.setEnabled(true);
            look(f, feet, mounted, 0, -60);
            var attack = new ServerboundInteract(TARGET, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            f.player.checkManager.dispatchReceiveHandlers(f.event(ServerboundPackets.INTERACT, attack));
            look(f, feet, mounted, -90, 0);
            assertEquals(misses, boxes.violations);
            assertEquals(far, reach.violations);
        }
    }

    private static void look(JavaTickFixture f, Vec3 feet, boolean mounted, float yaw, float pitch) {
        var packet = new ServerboundMovePlayer(feet.x, feet.y, feet.z, yaw, pitch, true, false, !mounted, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
        f.tickEnd();
    }
}
