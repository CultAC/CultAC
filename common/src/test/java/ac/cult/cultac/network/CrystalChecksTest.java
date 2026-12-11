package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.combat.MultiInteractA;
import ac.cult.cultac.checks.impl.crystal.CrystalA;
import ac.cult.cultac.checks.impl.crystal.CrystalB;
import ac.cult.cultac.checks.impl.crystal.CrystalC;
import ac.cult.cultac.checks.impl.crystal.CrystalD;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsF;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderI;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderJ;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * Client ticks from crystal PvP bundles: an attack on an end crystal followed, before the tick ends, by a place, a dig,
 * a use or an interaction with the next crystal. Minecraft#tick picks one hit result before handleKeybinds, so vanilla
 * sends none of these after an entity attack; the Crystal checks own them when the attacked entity is an end crystal,
 * and the checks they come from keep every other target.
 */
class CrystalChecksTest {
    private static final Vec3 STAND = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 AHEAD = new Vec3(0, 0, 2);
    private static final BlockPos UNDER_TARGET = new BlockPos(0, FLOOR_Y - 1, 2);
    private static final int TARGET = 9001;
    private static final int NEXT_CRYSTAL = 9002;

    /** 01a25ecd-bd3a seq 753: attack, swing, use_item_on on the block the crystal stood on. */
    @Test
    void aPlaceAfterAttackingACrystalFlagsCrystalAOnly() throws Exception {
        var counts = tick(EntityTypeIds.END_CRYSTAL, f -> f.useItemOn(UNDER_TARGET, Direction.UP));
        assertEquals(1, counts.of(CrystalA.class));
        assertEquals(0, counts.of(MultiActionsF.class));
    }

    /** 01a25cb0-4baa seq 851: attack on end crystal 1009831, swing, start_destroy_block. */
    @Test
    void aDigAfterAttackingACrystalFlagsCrystalAOnly() throws Exception {
        var counts = tick(
                EntityTypeIds.END_CRYSTAL,
                f -> f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER_TARGET, Direction.UP));
        assertEquals(1, counts.of(CrystalA.class));
        assertEquals(0, counts.of(MultiActionsF.class));
    }

    @Test
    void aPlaceAfterAttackingAPigStillFlagsMultiActionsD() throws Exception {
        var counts = tick(EntityTypeIds.PIG, f -> f.useItemOn(UNDER_TARGET, Direction.UP));
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @Test
    void aDigAfterAttackingAPigStillFlagsMultiActionsD() throws Exception {
        var counts = tick(
                EntityTypeIds.PIG, f -> f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER_TARGET, Direction.UP));
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    /** 01a25cbc-ade2 seq 5971: attack on end crystal 1015203, swing, use_item_on with no interact between. */
    @Test
    void aBlockUseWithoutInteractingAfterAttackingACrystalFlagsCrystalBOnly() throws Exception {
        var counts = tick(EntityTypeIds.END_CRYSTAL, f -> f.useItemOn(UNDER_TARGET, Direction.UP));
        assertEquals(1, counts.of(CrystalB.class));
        assertEquals(0, counts.of(PacketOrderJ.class));
    }

    /** 01a25c4f-ed69 seq 735: attack on an end crystal in interaction range, swing, use_item. */
    @Test
    void anItemUseWithoutInteractingAfterAttackingACrystalFlagsCrystalBOnly() throws Exception {
        var counts = tick(EntityTypeIds.END_CRYSTAL, f -> f.useItem(Hand.MAIN_HAND, 0, 0));
        assertEquals(1, counts.of(CrystalB.class));
        assertEquals(0, counts.of(PacketOrderJ.class));
    }

    @Test
    void aBlockUseWithoutInteractingAfterAttackingAPigStillFlagsPacketOrderJ() throws Exception {
        var counts = tick(EntityTypeIds.PIG, f -> f.useItemOn(UNDER_TARGET, Direction.UP));
        assertEquals(0, counts.of(CrystalB.class));
        assertEquals(1, counts.of(PacketOrderJ.class));
    }

    @Test
    void anItemUseWithoutInteractingAfterAttackingAPigStillFlagsPacketOrderJ() throws Exception {
        var counts = tick(EntityTypeIds.PIG, f -> f.useItem(Hand.MAIN_HAND, 0, 0));
        assertEquals(0, counts.of(CrystalB.class));
        assertEquals(1, counts.of(PacketOrderJ.class));
    }

    /** 01a25c81-0f43 seq 19754: attack on end crystal 22984, then interact and use_item on end crystal 22985. */
    @Test
    void anInteractionWithTheNextCrystalAfterAttackingACrystalFlagsCrystalCOnly() throws Exception {
        var counts = tick(EntityTypeIds.END_CRYSTAL, f -> interactNextCrystal(f, EntityTypeIds.END_CRYSTAL));
        assertEquals(1, counts.of(CrystalC.class));
        assertEquals(0, counts.of(MultiInteractA.class));
    }

    @Test
    void anInteractionWithACrystalAfterAttackingAPigStillFlagsMultiInteractA() throws Exception {
        var counts = tick(EntityTypeIds.PIG, f -> interactNextCrystal(f, EntityTypeIds.END_CRYSTAL));
        assertEquals(0, counts.of(CrystalC.class));
        assertEquals(1, counts.of(MultiInteractA.class));
    }

    @Test
    void anInteractionWithAPigAfterAttackingACrystalStillFlagsMultiInteractA() throws Exception {
        var counts = tick(EntityTypeIds.END_CRYSTAL, f -> interactNextCrystal(f, EntityTypeIds.PIG));
        assertEquals(0, counts.of(CrystalC.class));
        assertEquals(1, counts.of(MultiInteractA.class));
    }

    /** 01a25bc1-267a seq 323: attack on end crystal 507995, swing, start_destroy_block, use_item_on the same block. */
    @Test
    void aPlaceWhileDiggingAfterAttackingACrystalFlagsCrystalDOnly() throws Exception {
        var counts = tick(EntityTypeIds.END_CRYSTAL, CrystalChecksTest::digThenPlace);
        assertEquals(1, counts.of(CrystalD.class));
        assertEquals(0, counts.of(PacketOrderI.class));
    }

    @Test
    void aPlaceWhileDiggingAfterAttackingAPigStillFlagsPacketOrderI() throws Exception {
        var counts = tick(EntityTypeIds.PIG, CrystalChecksTest::digThenPlace);
        assertEquals(0, counts.of(CrystalD.class));
        assertEquals(1, counts.of(PacketOrderI.class));
    }

    @Test
    void aPlaceWhileDiggingWithoutAnAttackStillFlagsPacketOrderI() throws Exception {
        var counts = tick(0, CrystalChecksTest::digThenPlace);
        assertEquals(0, counts.of(CrystalD.class));
        assertEquals(1, counts.of(PacketOrderI.class));
    }

    @Test
    void aDigBeforeTheCrystalAttackStillFlagsPacketOrderIOnThePlace() throws Exception {
        try (var f = fixture(EntityTypeIds.END_CRYSTAL)) {
            f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER_TARGET, Direction.UP);
            attack(f, TARGET);
            double atAttack = f.player.checkManager.getCheck(PacketOrderI.class).getViolations();
            f.useItemOn(UNDER_TARGET, Direction.UP);
            f.tickEnd();
            assertEquals(0, f.player.checkManager.getCheck(CrystalD.class).getViolations());
            assertEquals(atAttack + 1, f.player.checkManager.getCheck(PacketOrderI.class).getViolations());
        }
    }

    private static void digThenPlace(JavaTickFixture f) {
        f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER_TARGET, Direction.UP);
        f.useItemOn(UNDER_TARGET, Direction.UP);
    }

    private static void interactNextCrystal(JavaTickFixture f, int type) {
        f.player.compensatedEntities.addEntity(NEXT_CRYSTAL, type, STAND.add(AHEAD), 0, 0, 0);
        f.pongThrough(f.player.lastTransactionSent.get());
        var interact =
                new ServerboundInteract(NEXT_CRYSTAL, InteractAction.INTERACT, Hand.MAIN_HAND, Optional.empty(), false);
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.INTERACT, interact), f.player);
        f.useItem(Hand.MAIN_HAND, 0, 0);
    }

    /**
     * One client tick holding an end crystal: an attack on a {@code type} entity two blocks ahead (none for type 0),
     * then {@code after}, then the tick end. Returns each check's violations.
     */
    private static Counts tick(int type, Consumer<JavaTickFixture> after) throws Exception {
        try (var f = fixture(type)) {
            if (type != 0) attack(f, TARGET);
            after.accept(f);
            f.tickEnd();
            return Counts.of(f);
        }
    }

    private static JavaTickFixture fixture(int type) throws Exception {
        var f = new JavaTickFixture();
        f.player.setExperimentalChecks(true);
        f.player.getInventory().inventory.setHeldItem(OfflineCultTestBootstrap.item("minecraft:end_crystal"));
        f.place(STAND, Vec3.ZERO);
        if (type != 0) f.player.compensatedEntities.addEntity(TARGET, type, STAND.add(AHEAD), 0, 0, 0);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.tickEnd();
        return f;
    }

    private static void attack(JavaTickFixture f, int target) {
        var attack = new ServerboundInteract(target, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.INTERACT, attack), f.player);
    }

    private record Counts(Map<Class<? extends Check>, Double> violations) {
        private static final List<Class<? extends Check>> CHECKS = List.of(
                CrystalA.class,
                CrystalB.class,
                CrystalC.class,
                CrystalD.class,
                MultiActionsF.class,
                PacketOrderJ.class,
                MultiInteractA.class,
                PacketOrderI.class);

        static Counts of(JavaTickFixture f) {
            Map<Class<? extends Check>, Double> violations = new HashMap<>();
            for (var check : CHECKS) violations.put(check, f.player.checkManager.getCheck(check).getViolations());
            return new Counts(violations);
        }

        double of(Class<? extends Check> check) {
            return violations.get(check);
        }
    }
}
