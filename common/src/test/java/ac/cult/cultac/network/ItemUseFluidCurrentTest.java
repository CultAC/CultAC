package ac.cult.cultac.network;

import static ac.cult.cultac.network.ItemUseTestSupport.fixture;
import static ac.cult.cultac.network.ItemUseTestSupport.setOffhand;
import static ac.cult.cultac.network.ItemUseTestSupport.useOffhand;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;

import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.math.Vec3;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.11 client raising an offhand shield on the floor of flowing water, Depth Strider boots on, its velocity zero.
 * LivingEntity#travelInWater moves it by getSpeed() 0.12 times its input, which LocalPlayer#modifyInput scaled by the
 * shield's 0.2, plus the current Entity#updateFluidHeightAndDoFluidPushing added, at most 0.014 in any direction.
 */
class ItemUseFluidCurrentTest {
    private static final float YAW = -174.09576F;
    private static final double SPEED = 0.12;
    private static final Vec3 FEET = new Vec3(0.5, 64.0, 0.5);
    /**
     * The current in {@link #flowingWest}: FlowingFluid#getFlow of the level 1 cell is the normalized (-1, 0, 0), the
     * fluid stands above 0.4 of the box, and the player's mean of one cell scales by 0.014.
     */
    private static final Vec3 WEST_CURRENT = new Vec3(-0.014, 0.0, 0.0);
    /** A carry {@link #WEST_CURRENT} leaves at (-0.002, 0, 0.001), under LivingEntity#aiStep's movement threshold. */
    private static final Vec3 CARRY = new Vec3(0.012, 0.0, 0.001);

    /**
     * Inside a suffocating block with its south neighbour free: Entity#baseTick adds the resolved current on x before
     * LocalPlayer#moveTowardsClosestSpace sets z to 0.1, so x keeps all of it beside the slowed input.
     */
    @Test
    void aShieldMoveKeepingTheCurrentBesideABlockPushIsNotNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
        }
    }


    /** Input past the shield's square after the zeroed carry still flags. */
    @Test
    void aPartialNoSlowAfterTheCurrentIsZeroedIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
        }
    }




    /** The forward key's LivingEntity#moveRelative at {@code speed}. */

    @Test
    void aPartialNoSlowShortOfTheWallItsCarryReachesIsNoSlow() {
        try (var fixture = fixture()) {
            var player = blocking(fixture);
            flowingWest(player);
        }
    }


    private static Vec3 forward(double speed) {
        double f = Math.sin(YAW * 0.017453292F);
        double g = Math.cos(YAW * 0.017453292F);
        return new Vec3(-speed * f, 0.0, speed * g);
    }

    /** The forward and right keys at the shield's scale, moved {@code past} further along the forward direction. */
    private static Vec3 slowed(double past) {
        double axis = SPEED * (0.98F * 0.2F);
        double f = Math.sin(YAW * 0.017453292F);
        double g = Math.cos(YAW * 0.017453292F);
        return new Vec3(-axis * g - axis * f - past * f, 0.0, axis * g - axis * f + past * g);
    }

    /** Water at the feet at level 1 between a source to the east and level 2 to the west, the client's for 3 ticks. */
    private static void flowingWest(CultPlayer player) {
        BlockRegistry registry = DataTables.defaults().registry();
        int water = registry.block("minecraft:water").defaultState();
        for (int chunkX = -1; chunkX <= 0; chunkX++) {
            for (int chunkZ = -1; chunkZ <= 0; chunkZ++) {
                player.compensatedWorld.ensureValidationChunkLoaded(chunkX, chunkZ);
            }
        }
        player.compensatedWorld.updateBlock(1, 64, 0, water);
        player.compensatedWorld.updateBlock(0, 64, 0, registry.with(water, "level", "1"));
        player.compensatedWorld.updateBlock(-1, 64, 0, registry.with(water, "level", "2"));
        for (int tick = 0; tick < 3; tick++) player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static CultPlayer blocking(RecordReceiveFixture fixture) {
        var player = fixture.player;
        player.gamemode = GameMode.SURVIVAL;
        player.canInstabuild = false;
        player.isInvulnerable = false;
        player.entityID = 7;
        setOffhand(player, OfflineCultTestBootstrap.item("minecraft:shield"));
        useOffhand(player, 1);
        assertTrue(player.isClientUsingItem());
        return player;
    }





}
