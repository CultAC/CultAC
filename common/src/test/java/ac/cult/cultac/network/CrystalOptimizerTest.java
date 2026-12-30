package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.combat.MultiInteractA;
import ac.cult.cultac.checks.impl.crystal.CrystalA;
import ac.cult.cultac.checks.impl.crystal.CrystalB;
import ac.cult.cultac.checks.impl.crystal.CrystalC;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsF;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderJ;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderN;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.ClientCrystalOptimizer;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * Client ticks as Marlow's Crystal Optimizer sends them, after the client announced its version on
 * marlowcrystal:version: none of them flags, and the same ticks from a client that announced no version, an older
 * one, or the opt-out still do.
 *
 * <p>1.1.x picks blocks again right after a breaking attack on an end crystal, so the tick's later clicks use, place on
 * or dig the block behind it. 2.x keeps the crystal under the crosshair for 30 client ticks: an attack aims at the end
 * crystal behind it, the hand holding an end crystal uses the obsidian behind it, and a hand without one still uses the
 * hidden crystal.
 */
class CrystalOptimizerTest {
    private static final Vec3 STAND = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 AHEAD = new Vec3(0, 0, 2);
    private static final BlockPos UNDER_TARGET = new BlockPos(0, FLOOR_Y - 1, 2);
    private static final int FIRST = 9001;
    private static final int SECOND = 9002;
    private static final int CRYSTAL = EntityTypeIds.END_CRYSTAL;
    private static final int PIG = EntityTypeIds.PIG;

    private static final byte[] KEPT = {2, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    private static final byte[] REPICK = {1, 1, 0, 0};
    private static final byte[] REMOVE_ONLY = {1, 0, 6, 0};

    @Test
    void keptPlacesOnTheObsidianBehindTheCrystalItBroke() throws Exception {
        var counts = mainHandTick(KEPT, true, List.of(CRYSTAL), f -> {
            attack(f, FIRST);
            place(f);
        });
        counts.assertNone();
    }

    @Test
    void keptStillFlagsACrystalUseOnABlockItCannotPlaceOn() throws Exception {
        var counts = mainHandTick(KEPT, false, List.of(CRYSTAL), f -> {
            attack(f, FIRST);
            place(f);
        });
        assertEquals(1, counts.of(CrystalA.class));
        assertEquals(1, counts.of(CrystalB.class));
    }

    @Test
    void keptStillFlagsADigAfterTheAttack() throws Exception {
        var counts = mainHandTick(KEPT, true, List.of(CRYSTAL), f -> {
            attack(f, FIRST);
            dig(f);
        });
        assertEquals(1, counts.of(CrystalA.class));
    }

    @Test
    void keptStillFlagsAnItemUseWithoutInteractingAfterTheAttack() throws Exception {
        var counts = mainHandTick(KEPT, true, List.of(CRYSTAL), f -> {
            attack(f, FIRST);
            f.useItem(Hand.MAIN_HAND, 0, 0);
        });
        assertEquals(1, counts.of(CrystalB.class));
    }

    @Test
    void repickDigsTheBlockBehindTheCrystalItBroke() throws Exception {
        var counts = mainHandTick(REPICK, false, List.of(CRYSTAL), f -> {
            attack(f, FIRST);
            dig(f);
        });
        counts.assertNone();
    }

    @Test
    void repickUsesAnyBlockBehindTheCrystalItBroke() throws Exception {
        var counts = mainHandTick(REPICK, false, List.of(CRYSTAL), f -> {
            attack(f, FIRST);
            place(f);
        });
        counts.assertNone();
    }

    @Test
    void repickUsesTheItemWhenNoBlockIsBehindTheCrystalItBroke() throws Exception {
        var counts = mainHandTick(REPICK, false, List.of(CRYSTAL), f -> {
            attack(f, FIRST);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            f.useItem(Hand.OFF_HAND, 0, 0);
        });
        counts.assertNone();
    }

    @Test
    void repickStillFlagsAPlaceAfterAttackingAPig() throws Exception {
        var counts = mainHandTick(REPICK, false, List.of(PIG), f -> {
            attack(f, FIRST);
            place(f);
        });
        assertEquals(1, counts.of(MultiActionsF.class));
        assertEquals(1, counts.of(PacketOrderJ.class));
    }

    @Test
    void anOlderVersionOrNoVersionStillFlags() throws Exception {
        for (byte[] version : new byte[][] {REMOVE_ONLY, null}) {
            var counts = mainHandTick(version, true, List.of(CRYSTAL), f -> {
                attack(f, FIRST);
                place(f);
            });
            assertEquals(1, counts.of(CrystalA.class));
            assertEquals(1, counts.of(CrystalB.class));
        }
    }

    @Test
    void anOptOutStillFlags() throws Exception {
        var counts = mainHandTick(KEPT, true, List.of(CRYSTAL), f -> {
            f.player.pluginChannelManager.handle(ClientCrystalOptimizer.OPT_OUT_ACK_CHANNEL, new byte[0], null);
            attack(f, FIRST);
            place(f);
        });
        assertEquals(1, counts.of(CrystalA.class));
    }

    @Test
    void keptAttacksTheCrystalBehindTheOneItBroke() throws Exception {
        var counts = mainHandTick(KEPT, true, List.of(CRYSTAL, CRYSTAL), f -> {
            attack(f, FIRST);
            attack(f, SECOND);
            place(f);
        });
        counts.assertNone();
    }

    @Test
    void attackingTwoCrystalsStillFlagsWithoutTheOptimizer() throws Exception {
        var counts = mainHandTick(null, true, List.of(CRYSTAL, CRYSTAL), f -> {
            attack(f, FIRST);
            attack(f, SECOND);
        });
        assertEquals(1, counts.of(MultiInteractA.class));
    }

    @Test
    void keptStillFlagsAPigAttackedAfterACrystal() throws Exception {
        var counts = mainHandTick(KEPT, true, List.of(CRYSTAL, PIG), f -> {
            attack(f, FIRST);
            attack(f, SECOND);
        });
        assertEquals(1, counts.of(MultiInteractA.class));
    }

    /** Off hand end crystals: a sword hit hides the crystal, and a later tick's right click uses it, then places. */
    @Test
    void keptPlacesWithTheOffHandBehindTheCrystalTheMainHandUses() throws Exception {
        try (var f = offHandFixture(KEPT, List.of(CRYSTAL))) {
            attack(f, FIRST);
            f.tickEnd();
            interactAt(f, FIRST);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            offHandPlace(f);
            f.tickEnd();
            Counts.of(f).assertNone();
        }
    }

    @Test
    void anOffHandPlaceBehindACrystalNeverAttackedStillFlags() throws Exception {
        try (var f = offHandFixture(KEPT, List.of(CRYSTAL))) {
            interactAt(f, FIRST);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            offHandPlace(f);
            f.tickEnd();
            var counts = Counts.of(f);
            assertEquals(1, counts.of(CrystalA.class));
            assertEquals(1, counts.of(PacketOrderN.class));
        }
    }

    @Test
    void theCrystalShowsAgainThirtyTicksAfterTheAttack() throws Exception {
        try (var f = offHandFixture(KEPT, List.of(CRYSTAL))) {
            attack(f, FIRST);
            for (int i = 0; i < 30; i++) f.tickEnd();
            interactAt(f, FIRST);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            offHandPlace(f);
            f.tickEnd();
            assertEquals(1, Counts.of(f).of(CrystalA.class));
        }
    }

    /** The attack aims past the hidden crystal at the next one; the right click still meets the hidden crystal. */
    @Test
    void keptAttacksTheNextCrystalThenUsesTheHiddenOne() throws Exception {
        try (var f = offHandFixture(KEPT, List.of(CRYSTAL, CRYSTAL))) {
            attack(f, FIRST);
            f.tickEnd();
            attack(f, SECOND);
            interactAt(f, FIRST);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            offHandPlace(f);
            f.tickEnd();
            Counts.of(f).assertNone();
        }
    }

    @Test
    void usingACrystalNeverAttackedAfterAttackingAnotherStillFlags() throws Exception {
        try (var f = offHandFixture(KEPT, List.of(CRYSTAL, CRYSTAL))) {
            attack(f, SECOND);
            interactAt(f, FIRST);
            f.tickEnd();
            assertEquals(1, Counts.of(f).of(CrystalC.class));
        }
    }

    /** Minecraft#handleKeybinds runs a tick's attack clicks before its use clicks. */
    @Test
    void anAttackOnAnotherCrystalAfterUsingAHiddenOneStillFlags() throws Exception {
        try (var f = offHandFixture(KEPT, List.of(CRYSTAL, CRYSTAL))) {
            attack(f, FIRST);
            f.tickEnd();
            interactAt(f, FIRST);
            attack(f, SECOND);
            f.tickEnd();
            assertEquals(1, Counts.of(f).of(MultiInteractA.class));
        }
    }

    /** The sword hit, the main hand's use of the hidden crystal and the off hand's place, in one 1.21.11 tick. */
    @Test
    void keptPlacesWithTheOffHandInTheTickOfTheHit() throws Exception {
        try (var f = offHandFixture(
                JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11), KEPT, List.of(CRYSTAL))) {
            attack(f, FIRST);
            interactAt(f, FIRST);
            CheckManagerListener.receiveGeneric(
                    f.event(
                            ServerboundPackets.INTERACT,
                            new ServerboundInteract(
                                    FIRST, InteractAction.INTERACT, Hand.MAIN_HAND, Optional.empty(), false)),
                    f.player);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            offHandPlace(f);
            f.tickEnd();
            Counts.of(f).assertNone();
        }
    }

    @Test
    void theCrystalStaysHiddenTwentyNineTicksAfterTheAttack() throws Exception {
        try (var f = offHandFixture(KEPT, List.of(CRYSTAL))) {
            attack(f, FIRST);
            for (int i = 0; i < 29; i++) f.tickEnd();
            interactAt(f, FIRST);
            f.useItem(Hand.MAIN_HAND, 0, 0);
            offHandPlace(f);
            f.tickEnd();
            Counts.of(f).assertNone();
        }
    }

    /**
     * One client tick with an end crystal in the main hand, entities of {@code types} two blocks ahead on obsidian
     * ({@code obsidian}) or stone, after the client announced {@code version} (none when null).
     */
    private static Counts mainHandTick(
            byte[] version, boolean obsidian, List<Integer> types, Consumer<JavaTickFixture> body) throws Exception {
        try (var f = fixture(version, types)) {
            if (obsidian) f.player.compensatedWorld.updateBlock(UNDER_TARGET, BlockIds.OBSIDIAN.defaultState());
            body.accept(f);
            f.tickEnd();
            return Counts.of(f);
        }
    }

    /** A sword in the main hand, end crystals in the off hand and obsidian under the entities. */
    private static JavaTickFixture offHandFixture(byte[] version, List<Integer> types) throws Exception {
        return offHandFixture(new JavaTickFixture(), version, types);
    }

    private static JavaTickFixture offHandFixture(JavaTickFixture f, byte[] version, List<Integer> types)
            throws Exception {
        setUp(f, version, types);
        var storage = f.player.getInventory().inventory;
        storage.setHeldItem(OfflineCultTestBootstrap.item("minecraft:diamond_sword"));
        storage.getInventoryStorage()
                .setItem(Inventory.SLOT_OFFHAND, OfflineCultTestBootstrap.item("minecraft:end_crystal"));
        f.player.compensatedWorld.updateBlock(UNDER_TARGET, BlockIds.OBSIDIAN.defaultState());
        return f;
    }

    private static JavaTickFixture fixture(byte[] version, List<Integer> types) throws Exception {
        var f = new JavaTickFixture();
        setUp(f, version, types);
        return f;
    }

    private static void setUp(JavaTickFixture f, byte[] version, List<Integer> types) throws Exception {
        f.player.setExperimentalChecks(true);
        f.player.getInventory().inventory.setHeldItem(OfflineCultTestBootstrap.item("minecraft:end_crystal"));
        f.place(STAND, Vec3.ZERO);
        for (int i = 0; i < types.size(); i++) {
            f.player.compensatedEntities.addEntity(FIRST + i, types.get(i), STAND.add(AHEAD), 0, 0, 0);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
        if (version != null)
            f.player.pluginChannelManager.handle(ClientCrystalOptimizer.VERSION_CHANNEL, version, null);
        f.tickEnd();
    }

    private static void place(JavaTickFixture f) {
        f.useItemOn(UNDER_TARGET, Direction.UP);
    }

    private static void offHandPlace(JavaTickFixture f) {
        f.useItemOn(Hand.OFF_HAND, UNDER_TARGET, Direction.UP);
    }

    private static void dig(JavaTickFixture f) {
        f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER_TARGET, Direction.UP);
    }

    private static void attack(JavaTickFixture f, int target) {
        var attack = new ServerboundInteract(target, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.INTERACT, attack), f.player);
    }

    private static void interactAt(JavaTickFixture f, int target) {
        var interactAt = new ServerboundInteract(
                target, InteractAction.INTERACT_AT, Hand.MAIN_HAND, Optional.of(new Vec3d(0, 0.5, -0.3)), false);
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.INTERACT, interactAt), f.player);
    }

    private record Counts(Map<Class<? extends Check>, Double> violations) {
        private static final List<Class<? extends Check>> CHECKS = List.of(
                CrystalA.class,
                CrystalB.class,
                CrystalC.class,
                MultiActionsF.class,
                PacketOrderJ.class,
                PacketOrderN.class,
                MultiInteractA.class);

        static Counts of(JavaTickFixture f) {
            Map<Class<? extends Check>, Double> violations = new HashMap<>();
            for (var check : CHECKS)
                violations.put(check, f.player.checkManager.getCheck(check).getViolations());
            return new Counts(violations);
        }

        double of(Class<? extends Check> check) {
            return violations.get(check);
        }

        void assertNone() {
            for (var check : CHECKS) assertEquals(0, of(check), check.getSimpleName());
        }
    }
}
