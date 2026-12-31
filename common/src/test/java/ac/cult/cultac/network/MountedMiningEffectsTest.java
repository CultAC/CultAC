package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BlockBreakSpeed;
import org.junit.jupiter.api.Test;

/**
 * Player#getDestroySpeed reads Haste, Conduit Power and Mining Fatigue from the player itself
 * (MobEffectUtil#hasDigSpeed(this), this.hasEffect), so a rider mines on its own effects and never on its vehicle's.
 * The pick's tool rule gives coal ore 29.988; off the ground the speed is divided by five.
 */
class MountedMiningEffectsTest {
    private static final int HORSE = 42;
    private static final String PICK_RULES =
            "{rules:[{blocks:\"minecraft:coal_ore\",speed:29.988f,correct_for_drops:1b},"
                    + "{blocks:\"minecraft:dirt\",speed:70.0f,correct_for_drops:1b}],"
                    + "default_mining_speed:1.0f,damage_per_block:1}";

    @Test
    void aMountedRiderWithHasteMinesOnItsOwnHaste() throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            mountedMiner(f.player, f);
            self(f.player).addPotionEffect(MovementEffect.HASTE, 0);
            assertEquals(13, ticks(f.player, "minecraft:coal_ore"));
        }
    }

    @Test
    void aMountedRiderWithoutHasteMinesAtTheRuleSpeed() throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            mountedMiner(f.player, f);
            assertEquals(16, ticks(f.player, "minecraft:coal_ore"));
        }
    }

    @Test
    void aRiderOnFootWithHasteMinesOnItsHaste() throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            miner(f.player, f);
            f.player.packetStateData.packetPlayerOnGround = true;
            self(f.player).addPotionEffect(MovementEffect.HASTE, 0);
            assertEquals(3, ticks(f.player, "minecraft:coal_ore"));
        }
    }

    @Test
    void theVehiclesHasteDoesNotSpeedUpItsRider() throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            mountedMiner(f.player, f).addPotionEffect(MovementEffect.HASTE, 0);
            assertEquals(16, ticks(f.player, "minecraft:coal_ore"));
        }
    }

    @Test
    void aMountedRiderWithConduitPowerMinesOnItsOwnConduitPower() throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            mountedMiner(f.player, f);
            self(f.player).addPotionEffect(MovementEffect.CONDUIT_POWER, 0);
            assertEquals(13, ticks(f.player, "minecraft:coal_ore"));
        }
    }

    @Test
    void theVehiclesConduitPowerDoesNotSpeedUpItsRider() throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            mountedMiner(f.player, f).addPotionEffect(MovementEffect.CONDUIT_POWER, 0);
            assertEquals(16, ticks(f.player, "minecraft:coal_ore"));
        }
    }

    @Test
    void aMountedRiderWithMiningFatigueMinesOnItsOwnFatigue() throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            mountedMiner(f.player, f);
            self(f.player).addPotionEffect(MovementEffect.MINING_FATIGUE, 0);
            assertEquals(51, ticks(f.player, "minecraft:coal_ore"));
        }
    }

    @Test
    void theVehiclesMiningFatigueDoesNotSlowItsRider() throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            mountedMiner(f.player, f).addPotionEffect(MovementEffect.MINING_FATIGUE, 0);
            assertEquals(16, ticks(f.player, "minecraft:coal_ore"));
        }
    }

    /** 70 * 1.2 / 5 / 0.5 / 30 reaches a whole block in one tick; 70 / 5 / 0.5 / 30 does not. */
    @Test
    void aMountedRiderInstantlyBreaksOnlyOnItsOwnHaste() throws Exception {
        try (var f = new RecordReceiveFixture(ProtocolVersion.MODEL)) {
            PacketEntity horse = mountedMiner(f.player, f);
            int dirt = state("minecraft:dirt");
            horse.addPotionEffect(MovementEffect.HASTE, 0);
            assertFalse(BlockBreakSpeed.couldInstantlyBreakBlock(f.player, dirt));
            self(f.player).addPotionEffect(MovementEffect.HASTE, 0);
            assertTrue(BlockBreakSpeed.couldInstantlyBreakBlock(f.player, dirt));
        }
    }

    private static PacketEntity mountedMiner(CultPlayer player, RecordReceiveFixture f) {
        miner(player, f);
        player.packetStateData.packetPlayerOnGround = false;
        var entities = player.compensatedEntities;
        entities.addEntity(HORSE, EntityTypeIds.SKELETON_HORSE, Vec3.ZERO, 0, 0, 0);
        PacketEntity horse = entities.getEntity(HORSE);
        self(player).mount(horse);
        return horse;
    }

    private static void miner(CultPlayer player, RecordReceiveFixture f) {
        f.user.bind(mock(PlatformPlayer.class));
        SimItemStack pick = OfflineCultTestBootstrap.item("minecraft:wooden_pickaxe");
        pick.setComponent("minecraft:tool", CanonicalSnbt.parse(PICK_RULES));
        player.getInventory().inventory.setHeldItem(pick);
    }

    private static PacketEntity self(CultPlayer player) {
        return player.compensatedEntities.getSelf();
    }

    /** MultiPlayerGameMode#continueDestroyBlock's float destroyProgress sum, one getDestroyProgress per tick. */
    private static int ticks(CultPlayer player, String block) {
        float perTick = (float) BlockBreakSpeed.getBlockDamage(player, player.getInventory().getHeldItem(), state(block));
        float progress = 0.0F;
        int ticks = 0;
        while (progress < 1.0F) {
            progress += perTick;
            ticks++;
        }
        return ticks;
    }

    private static int state(String name) {
        return DataTables.defaults().registry().block(name).defaultState();
    }
}
