package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.CultAPI;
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
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import ac.grim.grimac.api.config.ConfigManager;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Client ticks in the packet order of crystal PvP bundles: an attack on an end crystal followed, before the tick ends,
 * by a place, a dig, a use or an interaction with the next crystal. Minecraft#tick picks one hit result before
 * handleKeybinds, so vanilla sends none of these after an entity attack; the Crystal checks own them when every attack
 * of the tick hit an end crystal, and the checks they come from keep every other tick.
 *
 * <p>Each test rebuilds one tick in a fresh fixture from a bundle's serverbound packet order, swings left out: entities
 * with test ids two blocks ahead of a player standing on a stone floor. It replays none of the bundle's ids, positions
 * or rotations.
 */
class CrystalChecksTest {
    private static final Vec3 STAND = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final Vec3 AHEAD = new Vec3(0, 0, 2);
    private static final BlockPos UNDER_TARGET = new BlockPos(0, FLOOR_Y - 1, 2);
    private static final int FIRST = 9001;
    private static final int SECOND = 9002;
    private static final int THIRD = 9003;
    private static final int UNSEEN = 4242;
    private static final int CRYSTAL = EntityTypeIds.END_CRYSTAL;
    private static final int PIG = EntityTypeIds.PIG;

    /** Order of 01a25ecd-bd3a seq 753: attack on an end crystal, use_item_on the block the crystal stood on. */
    @Test
    void aPlaceAfterAttackingACrystalFlagsCrystalAOnly() throws Exception {
        var counts = tick(List.of(CRYSTAL), f -> {
            attack(f, FIRST);
            place(f);
        });
        assertEquals(1, counts.of(CrystalA.class));
        assertEquals(0, counts.of(MultiActionsF.class));
    }

    /** Order of 01a25cb0-4baa seq 851: attack on an end crystal, start_destroy_block. */
    @Test
    void aDigAfterAttackingACrystalFlagsCrystalAOnly() throws Exception {
        var counts = tick(List.of(CRYSTAL), f -> {
            attack(f, FIRST);
            dig(f);
        });
        assertEquals(1, counts.of(CrystalA.class));
        assertEquals(0, counts.of(MultiActionsF.class));
    }

    @Test
    void aPlaceAfterAttackingTwoCrystalsFlagsCrystalAOnly() throws Exception {
        var counts = tick(List.of(CRYSTAL, CRYSTAL), f -> {
            attack(f, FIRST);
            attack(f, SECOND);
            place(f);
        });
        assertEquals(1, counts.of(CrystalA.class));
        assertEquals(0, counts.of(MultiActionsF.class));
    }

    @Test
    void aPlaceAfterAttackingAPigStillFlagsMultiActionsD() throws Exception {
        var counts = tick(List.of(PIG), f -> {
            attack(f, FIRST);
            place(f);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @Test
    void aDigAfterAttackingAPigStillFlagsMultiActionsD() throws Exception {
        var counts = tick(List.of(PIG), f -> {
            attack(f, FIRST);
            dig(f);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @Test
    void aPlaceAfterAttackingAPigAndACrystalStillFlagsMultiActionsD() throws Exception {
        var counts = tick(List.of(PIG, CRYSTAL), f -> {
            attack(f, FIRST);
            attack(f, SECOND);
            place(f);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @Test
    void aPlaceBeforeAttackingACrystalStillFlagsMultiActionsD() throws Exception {
        var counts = tick(List.of(CRYSTAL), f -> {
            place(f);
            attack(f, FIRST);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @Test
    void aDigBeforeAttackingACrystalStillFlagsMultiActionsD() throws Exception {
        var counts = tick(List.of(CRYSTAL), f -> {
            dig(f);
            attack(f, FIRST);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @Test
    void aPlaceAfterAttackingAnEntityTheServerNeverSentStillFlagsMultiActionsD() throws Exception {
        var counts = tick(List.of(), f -> {
            attack(f, UNSEEN);
            place(f);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    /** Minecraft#startUseItem's interact packets on one entity for the main hand, per wire version. */
    enum MainHandInteract {
        /** 1.21.x: interactAt, then interact when the entity passed. */
        V1_21_11 {
            @Override
            JavaTickFixture fixture() throws Exception {
                return JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11);
            }

            @Override
            void send(JavaTickFixture f, int target) {
                interactAt(f, target);
                receive(
                        f,
                        new ServerboundInteract(
                                target, InteractAction.INTERACT, Hand.MAIN_HAND, Optional.empty(), false));
            }
        },
        /** 26.x: one interact carrying the hit location. */
        V26 {
            @Override
            JavaTickFixture fixture() throws Exception {
                return new JavaTickFixture();
            }

            @Override
            void send(JavaTickFixture f, int target) {
                interactAt(f, target);
            }
        };

        abstract JavaTickFixture fixture() throws Exception;

        abstract void send(JavaTickFixture f, int target);
    }

    /**
     * Marlow's crystal optimizer with end crystals in the off hand: the crosshair stays on a crystal it hides, so the main
     * hand interacts with that crystal and, when it holds an item, uses it; the off hand then places an end crystal on the
     * obsidian behind.
     */
    @ParameterizedTest
    @MethodSource("offHandShapes")
    void anOffHandCrystalPlaceAfterTheMainHandUsedACrystalFlagsCrystalAOnly(MainHandInteract wire, boolean mainHandItem)
            throws Exception {
        var counts = offHandTick(wire, List.of(CRYSTAL), mainHandItem ? "minecraft:diamond_sword" : null, f -> {
            wire.send(f, FIRST);
            if (mainHandItem) f.useItem(Hand.MAIN_HAND, 0, 0);
            offHandPlace(f);
        });
        assertEquals(0, counts.of(MultiActionsF.class));
        assertEquals(1, counts.of(CrystalA.class));
    }

    static Stream<Arguments> offHandShapes() {
        return Stream.of(MainHandInteract.values())
                .flatMap(wire -> Stream.of(true, false).map(item -> Arguments.of(wire, item)));
    }

    @ParameterizedTest
    @EnumSource(MainHandInteract.class)
    void anOffHandCrystalPlaceAfterAttackingAndUsingACrystalFlagsCrystalAOnly(MainHandInteract wire) throws Exception {
        var counts = offHandTick(wire, List.of(CRYSTAL, CRYSTAL), SWORD, f -> {
            attack(f, FIRST);
            wire.send(f, SECOND);
            offHandPlace(f);
        });
        assertEquals(0, counts.of(MultiActionsF.class));
        assertEquals(1, counts.of(CrystalA.class));
    }

    @ParameterizedTest
    @EnumSource(MainHandInteract.class)
    void anOffHandCrystalPlaceAfterUsingAPigStillFlagsMultiActionsD(MainHandInteract wire) throws Exception {
        var counts = offHandTick(wire, List.of(PIG), SWORD, f -> {
            wire.send(f, FIRST);
            offHandPlace(f);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @ParameterizedTest
    @EnumSource(MainHandInteract.class)
    void anOffHandCrystalPlaceAfterUsingAnEntityTheServerNeverSentStillFlagsMultiActionsD(MainHandInteract wire)
            throws Exception {
        var counts = offHandTick(wire, List.of(), SWORD, f -> {
            wire.send(f, UNSEEN);
            offHandPlace(f);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @ParameterizedTest
    @EnumSource(MainHandInteract.class)
    void anOffHandCrystalPlaceAfterUsingTwoCrystalsStillFlagsMultiActionsD(MainHandInteract wire) throws Exception {
        var counts = offHandTick(wire, List.of(CRYSTAL, CRYSTAL), SWORD, f -> {
            wire.send(f, FIRST);
            wire.send(f, SECOND);
            offHandPlace(f);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @ParameterizedTest
    @EnumSource(MainHandInteract.class)
    void aMainHandPlaceAfterUsingACrystalStillFlagsMultiActionsD(MainHandInteract wire) throws Exception {
        var counts = offHandTick(wire, List.of(CRYSTAL), "minecraft:obsidian", f -> {
            wire.send(f, FIRST);
            place(f);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @ParameterizedTest
    @EnumSource(MainHandInteract.class)
    void anOffHandCrystalPlaceWithCrystalsInBothHandsStillFlagsMultiActionsD(MainHandInteract wire) throws Exception {
        var counts = offHandTick(wire, List.of(CRYSTAL), "minecraft:end_crystal", f -> {
            wire.send(f, FIRST);
            offHandPlace(f);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @Test
    void anOffHandCrystalPlaceAfterAnOffHandInteractStillFlagsMultiActionsD() throws Exception {
        var counts = offHandTick(MainHandInteract.V26, List.of(CRYSTAL), SWORD, f -> {
            receive(
                    f,
                    new ServerboundInteract(
                            FIRST,
                            InteractAction.INTERACT_AT,
                            Hand.OFF_HAND,
                            Optional.of(new Vec3d(0, 0.5, -0.3)),
                            false));
            offHandPlace(f);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @ParameterizedTest
    @EnumSource(MainHandInteract.class)
    void anOffHandCrystalPlaceOnStoneAfterUsingACrystalStillFlagsMultiActionsD(MainHandInteract wire) throws Exception {
        var counts = offHandTick(wire, List.of(CRYSTAL), SWORD, f -> {
            f.player.compensatedWorld.updateBlock(UNDER_TARGET, BlockIds.STONE.defaultState());
            wire.send(f, FIRST);
            offHandPlace(f);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @ParameterizedTest
    @EnumSource(MainHandInteract.class)
    void anOffHandBlockPlaceAfterUsingACrystalStillFlagsMultiActionsD(MainHandInteract wire) throws Exception {
        var counts = offHandTick(wire, List.of(CRYSTAL), SWORD, f -> {
            f.player
                    .getInventory()
                    .inventory
                    .getInventoryStorage()
                    .setItem(Inventory.SLOT_OFFHAND, OfflineCultTestBootstrap.item("minecraft:obsidian"));
            wire.send(f, FIRST);
            offHandPlace(f);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @ParameterizedTest
    @EnumSource(MainHandInteract.class)
    void aDigAfterUsingACrystalStillFlagsMultiActionsD(MainHandInteract wire) throws Exception {
        var counts = offHandTick(wire, List.of(CRYSTAL), SWORD, f -> {
            wire.send(f, FIRST);
            dig(f);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(1, counts.of(MultiActionsF.class));
    }

    @ParameterizedTest
    @EnumSource(MainHandInteract.class)
    void anOffHandCrystalPlaceBeforeUsingACrystalStillFlagsMultiActionsD(MainHandInteract wire) throws Exception {
        var counts = offHandTick(wire, List.of(CRYSTAL), SWORD, f -> {
            offHandPlace(f);
            wire.send(f, FIRST);
        });
        assertEquals(0, counts.of(CrystalA.class));
        assertEquals(wire == MainHandInteract.V1_21_11 ? 2 : 1, counts.of(MultiActionsF.class), "each interact");
    }

    /** Order of 01a25cbc-ade2 seq 5971: attack on an end crystal, use_item_on with no interact between. */
    @Test
    void aBlockUseWithoutInteractingAfterAttackingACrystalFlagsCrystalBOnly() throws Exception {
        var counts = tick(List.of(CRYSTAL), f -> {
            attack(f, FIRST);
            place(f);
        });
        assertEquals(1, counts.of(CrystalB.class));
        assertEquals(0, counts.of(PacketOrderJ.class));
    }

    /** Order of 01a25c4f-ed69 seq 735: attack on an end crystal in interaction range, use_item. */
    @Test
    void anItemUseWithoutInteractingAfterAttackingACrystalFlagsCrystalBOnly() throws Exception {
        var counts = tick(List.of(CRYSTAL), f -> {
            attack(f, FIRST);
            f.useItem(Hand.MAIN_HAND, 0, 0);
        });
        assertEquals(1, counts.of(CrystalB.class));
        assertEquals(0, counts.of(PacketOrderJ.class));
    }

    @Test
    void aBlockUseAfterAttackingTwoCrystalsFlagsCrystalBOnly() throws Exception {
        var counts = tick(List.of(CRYSTAL, CRYSTAL), f -> {
            attack(f, FIRST);
            attack(f, SECOND);
            place(f);
        });
        assertEquals(1, counts.of(CrystalB.class));
        assertEquals(0, counts.of(PacketOrderJ.class));
    }

    @Test
    void aBlockUseWithoutInteractingAfterAttackingAPigStillFlagsPacketOrderJ() throws Exception {
        var counts = tick(List.of(PIG), f -> {
            attack(f, FIRST);
            place(f);
        });
        assertEquals(0, counts.of(CrystalB.class));
        assertEquals(1, counts.of(PacketOrderJ.class));
    }

    @Test
    void anItemUseWithoutInteractingAfterAttackingAPigStillFlagsPacketOrderJ() throws Exception {
        var counts = tick(List.of(PIG), f -> {
            attack(f, FIRST);
            f.useItem(Hand.MAIN_HAND, 0, 0);
        });
        assertEquals(0, counts.of(CrystalB.class));
        assertEquals(1, counts.of(PacketOrderJ.class));
    }

    @Test
    void aBlockUseAfterAttackingAPigAndThenACrystalStillFlagsPacketOrderJ() throws Exception {
        var counts = tick(List.of(PIG, CRYSTAL), f -> {
            attack(f, FIRST);
            attack(f, SECOND);
            place(f);
        });
        assertEquals(0, counts.of(CrystalB.class));
        assertEquals(1, counts.of(PacketOrderJ.class));
    }

    @Test
    void aBlockUseAfterAttackingACrystalAndThenAPigStillFlagsPacketOrderJ() throws Exception {
        var counts = tick(List.of(CRYSTAL, PIG), f -> {
            attack(f, FIRST);
            attack(f, SECOND);
            place(f);
        });
        assertEquals(0, counts.of(CrystalB.class));
        assertEquals(1, counts.of(PacketOrderJ.class));
    }

    @Test
    void aBlockUseAfterAttackingAnEntityTheServerNeverSentStillFlagsPacketOrderJ() throws Exception {
        var counts = tick(List.of(), f -> {
            attack(f, UNSEEN);
            place(f);
        });
        assertEquals(0, counts.of(CrystalB.class));
        assertEquals(1, counts.of(PacketOrderJ.class));
    }

    /** Order of 01a25c81-0f43 seq 19754: attack on an end crystal, then interact and use_item on the next one. */
    @Test
    void anInteractionWithTheNextCrystalAfterAttackingACrystalFlagsCrystalCOnly() throws Exception {
        var counts = tick(List.of(CRYSTAL, CRYSTAL), f -> {
            attack(f, FIRST);
            interact(f, SECOND);
        });
        assertEquals(1, counts.of(CrystalC.class));
        assertEquals(0, counts.of(MultiInteractA.class));
    }

    @Test
    void anInteractAtTheNextCrystalAfterAttackingACrystalFlagsCrystalCOnly() throws Exception {
        var counts = tick(List.of(CRYSTAL, CRYSTAL), f -> {
            attack(f, FIRST);
            interactAt(f, SECOND);
            interact(f, SECOND);
        });
        assertEquals(1, counts.of(CrystalC.class));
        assertEquals(0, counts.of(MultiInteractA.class));
    }

    @Test
    void anInteractionWithACrystalAfterAttackingTwoCrystalsFlagsCrystalCOnTheInteraction() throws Exception {
        var counts = tick(List.of(CRYSTAL, CRYSTAL, CRYSTAL), f -> {
            attack(f, FIRST);
            attack(f, SECOND);
            interact(f, THIRD);
        });
        assertEquals(1, counts.of(CrystalC.class));
        assertEquals(1, counts.of(MultiInteractA.class), "the second attack");
    }

    @Test
    void anInteractionWithACrystalAfterAttackingAPigStillFlagsMultiInteractA() throws Exception {
        var counts = tick(List.of(PIG, CRYSTAL), f -> {
            attack(f, FIRST);
            interact(f, SECOND);
        });
        assertEquals(0, counts.of(CrystalC.class));
        assertEquals(1, counts.of(MultiInteractA.class));
    }

    @Test
    void anInteractionWithAPigAfterAttackingACrystalStillFlagsMultiInteractA() throws Exception {
        var counts = tick(List.of(CRYSTAL, PIG), f -> {
            attack(f, FIRST);
            interact(f, SECOND);
        });
        assertEquals(0, counts.of(CrystalC.class));
        assertEquals(1, counts.of(MultiInteractA.class));
    }

    @Test
    void anInteractionWithACrystalAfterAttackingAPigAndACrystalStillFlagsMultiInteractA() throws Exception {
        var counts = tick(List.of(PIG, CRYSTAL, CRYSTAL), f -> {
            attack(f, FIRST);
            attack(f, SECOND);
            interact(f, THIRD);
        });
        assertEquals(0, counts.of(CrystalC.class));
        assertEquals(2, counts.of(MultiInteractA.class));
    }

    @Test
    void anInteractionWithACrystalBeforeAttackingAnotherStillFlagsMultiInteractA() throws Exception {
        var counts = tick(List.of(CRYSTAL, CRYSTAL), f -> {
            interact(f, SECOND);
            attack(f, FIRST);
        });
        assertEquals(0, counts.of(CrystalC.class));
        assertEquals(1, counts.of(MultiInteractA.class));
    }

    @Test
    void anInteractionWithACrystalAfterAttackingAnEntityTheServerNeverSentStillFlagsMultiInteractA() throws Exception {
        var counts = tick(List.of(CRYSTAL, CRYSTAL), f -> {
            attack(f, UNSEEN);
            interact(f, SECOND);
        });
        assertEquals(0, counts.of(CrystalC.class));
        assertEquals(1, counts.of(MultiInteractA.class));
    }

    /** Order of 01a25bc1-267a seq 323: attack on an end crystal, start_destroy_block, use_item_on the same block. */
    @Test
    void aPlaceWhileDiggingAfterAttackingACrystalFlagsCrystalDOnly() throws Exception {
        var counts = tick(List.of(CRYSTAL), f -> {
            attack(f, FIRST);
            digThenPlace(f);
        });
        assertEquals(1, counts.of(CrystalD.class));
        assertEquals(0, counts.of(PacketOrderI.class));
    }

    @Test
    void aPlaceWhileDiggingAfterAttackingTwoCrystalsFlagsCrystalDOnly() throws Exception {
        var counts = tick(List.of(CRYSTAL, CRYSTAL), f -> {
            attack(f, FIRST);
            attack(f, SECOND);
            digThenPlace(f);
        });
        assertEquals(1, counts.of(CrystalD.class));
        assertEquals(0, counts.of(PacketOrderI.class));
    }

    @Test
    void aPlaceWhileDiggingAfterAttackingAPigStillFlagsPacketOrderI() throws Exception {
        var counts = tick(List.of(PIG), f -> {
            attack(f, FIRST);
            digThenPlace(f);
        });
        assertEquals(0, counts.of(CrystalD.class));
        assertEquals(1, counts.of(PacketOrderI.class));
    }

    @Test
    void aPlaceWhileDiggingAfterAttackingAPigAndACrystalStillFlagsPacketOrderI() throws Exception {
        var counts = tick(List.of(PIG, CRYSTAL), f -> {
            attack(f, FIRST);
            attack(f, SECOND);
            digThenPlace(f);
        });
        assertEquals(0, counts.of(CrystalD.class));
        assertEquals(1, counts.of(PacketOrderI.class));
    }

    @Test
    void aPlaceWhileDiggingAfterAttackingAnEntityTheServerNeverSentStillFlagsPacketOrderI() throws Exception {
        var counts = tick(List.of(), f -> {
            attack(f, UNSEEN);
            digThenPlace(f);
        });
        assertEquals(0, counts.of(CrystalD.class));
        assertEquals(1, counts.of(PacketOrderI.class));
    }

    @Test
    void aPlaceWhileDiggingWithoutAnAttackStillFlagsPacketOrderI() throws Exception {
        var counts = tick(List.of(), CrystalChecksTest::digThenPlace);
        assertEquals(0, counts.of(CrystalD.class));
        assertEquals(1, counts.of(PacketOrderI.class));
    }

    @Test
    void aDigBeforeTheCrystalAttackStillFlagsPacketOrderIOnThePlace() throws Exception {
        try (var f = fixture(List.of(CRYSTAL))) {
            dig(f);
            attack(f, FIRST);
            double atAttack = f.player.checkManager.getCheck(PacketOrderI.class).getViolations();
            place(f);
            f.tickEnd();
            assertEquals(0, f.player.checkManager.getCheck(CrystalD.class).getViolations());
            assertEquals(atAttack + 1, f.player.checkManager.getCheck(PacketOrderI.class).getViolations());
        }
    }

    /** A Crystal check and the check it comes from, with the tick body that follows the attack. */
    private record Split(
            Class<? extends Check> crystal,
            String crystalSelector,
            Class<? extends Check> source,
            String sourceSelector,
            Consumer<JavaTickFixture> afterAttack) {
        @Override
        public String toString() {
            return crystalSelector;
        }
    }

    static Stream<Split> splits() {
        return Stream.of(
                new Split(CrystalA.class, "CrystalA", MultiActionsF.class, "MultiActions", CrystalChecksTest::place),
                new Split(CrystalB.class, "CrystalB", PacketOrderJ.class, "PacketOrderJ", CrystalChecksTest::place),
                new Split(
                        CrystalC.class,
                        "CrystalC",
                        MultiInteractA.class,
                        "MultiInteractA",
                        f -> interact(f, SECOND)),
                new Split(
                        CrystalD.class,
                        "CrystalD",
                        PacketOrderI.class,
                        "PacketOrderI",
                        CrystalChecksTest::digThenPlace));
    }

    @ParameterizedTest
    @MethodSource("splits")
    void aCrystalCheckFlagsWhileNoGroupHoldsTheCheckItComesFrom(Split split) throws Exception {
        var crystalTick = heldTick(List.of(split.crystalSelector()), CRYSTAL, split);
        assertEquals(1, crystalTick.of(split.crystal()));
        assertEquals(0, crystalTick.of(split.source()));

        var pigTick = heldTick(List.of(split.crystalSelector()), PIG, split);
        assertEquals(0, pigTick.of(split.crystal()));
        assertEquals(0, pigTick.of(split.source()));
    }

    @ParameterizedTest
    @MethodSource("splits")
    void theCheckACrystalCheckComesFromFlagsTheSameWhetherOrNotAGroupHoldsTheCrystalCheck(Split split)
            throws Exception {
        List<String> sourceOnly = List.of(split.sourceSelector());
        List<String> both = List.of(split.sourceSelector(), split.crystalSelector());

        var crystalTick = heldTick(sourceOnly, CRYSTAL, split);
        assertEquals(0, crystalTick.of(split.crystal()));
        assertEquals(0, crystalTick.of(split.source()));
        assertEquals(0, heldTick(both, CRYSTAL, split).of(split.source()));

        assertEquals(1, heldTick(sourceOnly, PIG, split).of(split.source()));
        assertEquals(1, heldTick(both, PIG, split).of(split.source()));
    }

    @ParameterizedTest
    @MethodSource("splits")
    void theCheckACrystalCheckComesFromRunsOnlyWhileItOrTheCrystalCheckIsHeld(Split split) throws Exception {
        try (var f = fixture(List.of())) {
            Check source = f.player.checkManager.getCheck(split.source());
            f.player.punishmentManager.reload(holding(List.of(split.crystalSelector())));
            assertTrue(source.runs());
            assertFalse(source.isEnabled());
            f.player.punishmentManager.reload(holding(List.of("Reach")));
            assertFalse(source.runs());
            f.player.punishmentManager.reload(holding(List.of(split.sourceSelector())));
            assertTrue(source.runs());
            assertTrue(source.isEnabled());
        }
    }

    /**
     * One tick under skip-unheld-checks with groups holding {@code selectors}: an attack on a {@code type} entity, then
     * the split's tick body.
     */
    private static Counts heldTick(List<String> selectors, int type, Split split) throws Exception {
        try (var f = fixture(List.of(type, CRYSTAL))) {
            f.player.punishmentManager.reload(holding(selectors));
            attack(f, FIRST);
            split.afterAttack().accept(f);
            f.tickEnd();
            return Counts.of(f);
        }
    }

    /** The installed config with skip-unheld-checks on and one punishment group for each of {@code selectors}. */
    private static ConfigManager holding(List<String> selectors) {
        ConfigManager installed = CultAPI.INSTANCE.getConfigManager().getConfig();
        List<Object> groups = new ArrayList<>();
        for (String selector : selectors) {
            groups.add(new LinkedHashMap<>(Map.of("checks", List.of(selector), "commands", List.of("1:0 [alert]"))));
        }
        return (ConfigManager) Proxy.newProxyInstance(
                ConfigManager.class.getClassLoader(), new Class<?>[] {ConfigManager.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getBooleanElse") && Check.SKIP_UNHELD_KEY.equals(args[0])) return true;
                    if (method.getName().equals("getStringListElse") && "Punishments".equals(args[0])) return groups;
                    return method.invoke(installed, args);
                });
    }

    private static final String SWORD = "minecraft:diamond_sword";

    /**
     * One client tick on {@code wire} with {@code mainHand} (empty when null) in the main hand, end crystals in the off
     * hand and obsidian under the entities of {@code types}.
     */
    private static Counts offHandTick(
            MainHandInteract wire, List<Integer> types, String mainHand, Consumer<JavaTickFixture> body)
            throws Exception {
        try (var f = wire.fixture()) {
            setUp(f, types);
            var storage = f.player.getInventory().inventory;
            storage.setHeldItem(mainHand == null ? SimItemStack.EMPTY : OfflineCultTestBootstrap.item(mainHand));
            storage.getInventoryStorage()
                    .setItem(Inventory.SLOT_OFFHAND, OfflineCultTestBootstrap.item("minecraft:end_crystal"));
            f.player.compensatedWorld.updateBlock(UNDER_TARGET, BlockIds.OBSIDIAN.defaultState());
            body.accept(f);
            f.tickEnd();
            return Counts.of(f);
        }
    }

    private static void offHandPlace(JavaTickFixture f) {
        f.useItemOn(Hand.OFF_HAND, UNDER_TARGET, Direction.UP);
    }

    private static void receive(JavaTickFixture f, ServerboundInteract packet) {
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.INTERACT, packet), f.player);
    }

    private static void place(JavaTickFixture f) {
        f.useItemOn(UNDER_TARGET, Direction.UP);
    }

    private static void dig(JavaTickFixture f) {
        f.dig(PlayerAction.START_DESTROY_BLOCK, UNDER_TARGET, Direction.UP);
    }

    private static void digThenPlace(JavaTickFixture f) {
        dig(f);
        place(f);
    }

    /** An interact on {@code target}, then use_item, as Minecraft#startUseItem sends them. */
    private static void interact(JavaTickFixture f, int target) {
        var interact =
                new ServerboundInteract(target, InteractAction.INTERACT, Hand.MAIN_HAND, Optional.empty(), false);
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.INTERACT, interact), f.player);
        f.useItem(Hand.MAIN_HAND, 0, 0);
    }

    private static void interactAt(JavaTickFixture f, int target) {
        var interactAt = new ServerboundInteract(
                target, InteractAction.INTERACT_AT, Hand.MAIN_HAND, Optional.of(new Vec3d(0, 0.5, -0.3)), false);
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.INTERACT, interactAt), f.player);
    }

    private static void attack(JavaTickFixture f, int target) {
        var attack = new ServerboundInteract(target, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        CheckManagerListener.receiveGeneric(f.event(ServerboundPackets.INTERACT, attack), f.player);
    }

    /** One client tick after entities of {@code types}, ids from {@link #FIRST}, spawned two blocks ahead. */
    private static Counts tick(List<Integer> types, Consumer<JavaTickFixture> body) throws Exception {
        try (var f = fixture(types)) {
            body.accept(f);
            f.tickEnd();
            return Counts.of(f);
        }
    }

    private static JavaTickFixture fixture(List<Integer> types) throws Exception {
        var f = new JavaTickFixture();
        setUp(f, types);
        return f;
    }

    private static void setUp(JavaTickFixture f, List<Integer> types) throws Exception {
        f.player.setExperimentalChecks(true);
        f.player.getInventory().inventory.setHeldItem(OfflineCultTestBootstrap.item("minecraft:end_crystal"));
        f.place(STAND, Vec3.ZERO);
        for (int i = 0; i < types.size(); i++) {
            f.player.compensatedEntities.addEntity(FIRST + i, types.get(i), STAND.add(AHEAD), 0, 0, 0);
        }
        f.pongThrough(f.player.lastTransactionSent.get());
        f.tickEnd();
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
