package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.blocksim.engine.EntityCollisionContext;
import ac.cult.blocksim.entity.EntityTags;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaInsideBlockEffects;
import ac.cult.cultac.checks.impl.prediction.runner.PredictionScratch;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * MCP-Reborn 26.2 PotentSulfurBlockEntity#LAUNCH_ENTITY_TICKER: while a potent
 * sulfur block is ERUPTING or CONTINUOUS, the client (and server) add +0.2 to the
 * deltaMovement of entities inside the geyser plume column every tick. The client
 * ticks entities before block entities (Minecraft#tick), so the impulse lands on
 * the carried deltaMovement and becomes next-tick starting velocity.
 */
public final class GeyserVelocity {
    // Vanilla's literal is 0.2F, promoted to double by Vec3#add.
    private static final double LAUNCH_FORCE = 0.2F;
    private static final float BASE_LAUNCH_SPEED = 0.3F;
    // The client adds a double to 0.3F. Rounding the sum to float loses the third push
    // when two 0.2F impulses have accumulated without travel in a one-block water column.
    private static final double LAUNCH_SPEED_PER_WATER_BLOCK = 0.1D;
    private static final int MAX_WATER_SCAN = 5;
    private static final int FORCE_HEIGHT_PER_WATER_BLOCK = 6;
    private static final int MAX_COLUMN_HEIGHT = FORCE_HEIGHT_PER_WATER_BLOCK * (MAX_WATER_SCAN - 1);

    private GeyserVelocity() {}

    public static Set<Vec3> applyToResult(CultPlayer player, PredictionResult result, Set<Vec3> velocities) {
        if (player.getClientVersion().isOlderThan(ClientVersion.V_26_2) || player.bedrockState != null) {
            return velocities;
        }

        SimulationContext context = result.getSimulationContext();

        // Entity#getRootVehicle is launched, unless that root is itself riding
        // something. That exactly matches the client ticker's isPassenger test.
        PacketEntity launchedEntity =
                context.getVehicle() == null ? context.getEntities().getSelf() : context.getVehicle();
        if (!canLaunch(launchedEntity, context.getVehicle() == null, player.isFlying, player.gamemode)) {
            return velocities;
        }

        PredictionScratch scratch = PredictionScratch.of(player);
        SimpleCollisionBox playerBox =
                context.getToActualPose(scratch == null ? new SimpleCollisionBox() : scratch.geyserBox);
        List<Double> caps = findIntersectingColumnCaps(player, playerBox);
        if (caps.isEmpty()) {
            return velocities;
        }

        return applyLaunchCaps(velocities, caps);
    }

    /** The client caps fall distance before testing whether this ticker can launch the actor. */
    public static JavaInsideBlockEffects.State applyToState(
            CultPlayer player, PredictionResult result, Vec3 end, JavaInsideBlockEffects.State state) {
        if (player.getClientVersion().isOlderThan(ClientVersion.V_26_2)) return state;
        SimulationContext context = result.getSimulationContext();
        PacketEntity actor =
                context.getVehicle() == null ? context.getEntities().getSelf() : context.getVehicle();
        if (actor.isDead || player.gamemode == GameMode.SPECTATOR) return state;
        boolean launch = canLaunch(actor, context.getVehicle() == null, player.isFlying, player.gamemode);
        for (double cap : columnCapsAt(player, context, end)) {
            double distance = capFallDistance(state.fallDistance(), state.velocity().y);
            Vec3 velocity =
                    launch && state.velocity().y < cap ? state.velocity().add(0, LAUNCH_FORCE, 0) : state.velocity();
            state = new JavaInsideBlockEffects.State(distance, velocity, state.stuckSpeed());
        }
        return state;
    }

    public static boolean playerInPlume(CultPlayer player, SimulationContext context, Vec3 end) {
        return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_2)
                && context.getVehicle() == null
                && canLaunch(context.getEntities().getSelf(), true, player.isFlying, player.gamemode)
                && !columnCapsAt(player, context, end).isEmpty();
    }

    private static List<Double> columnCapsAt(CultPlayer player, SimulationContext context, Vec3 end) {
        PredictionScratch scratch = PredictionScratch.of(player);
        SimpleCollisionBox box =
                movedToActualPose(scratch == null ? new SimpleCollisionBox() : scratch.geyserBox, context, end);
        return findIntersectingColumnCaps(player, box);
    }

    /** {@code context.getToActualPose().copy().offset(end.subtract(context.getEnd()))} written into {@code out}. */
    static SimpleCollisionBox movedToActualPose(SimpleCollisionBox out, SimulationContext context, Vec3 end) {
        Vec3 to = context.getEnd();
        return context.getToActualPose(out).offset(end.x + -to.x, end.y + -to.y, end.z + -to.z);
    }

    public static double capFallDistance(double distance, double velocityY) {
        return distance > 1 && velocityY > -0.5 ? 1 : distance;
    }

    private static List<Double> findIntersectingColumnCaps(CultPlayer player, SimpleCollisionBox box) {
        List<Double> caps = null;
        int minX = (int) Math.floor(box.minX);
        int maxX = (int) Math.floor(box.maxX);
        int minZ = (int) Math.floor(box.minZ);
        int maxZ = (int) Math.floor(box.maxZ);
        int minY = (int) Math.floor(box.minY);
        int maxY = (int) Math.floor(box.maxY);

        int lowestY = Math.max(minY - MAX_COLUMN_HEIGHT - 1, player.compensatedWorld.getMinHeight());
        for (BlockPos ticker :
                player.compensatedWorld.getGeysers().getTickersInOrder(minX, lowestY, minZ, maxX, maxY, maxZ)) {
            int x = ticker.getX();
            int y = ticker.getY();
            int z = ticker.getZ();
            int state = player.compensatedWorld.getBlockStateIdAt(ticker);
            if (!isEruptingPotentSulfur(state)) {
                continue;
            }

            int waterBlocks = waterBlocksAbove(player, x, y, z);
            if (waterBlocks < 0) {
                continue;
            }

            int forceHeight = unobstructedCount(player, x, y + 1, z, FORCE_HEIGHT_PER_WATER_BLOCK * waterBlocks);
            if (intersectsPlume(box, x, y, z, forceHeight)) {
                if (caps == null) caps = new ArrayList<>();
                caps.add(launchCap(waterBlocks));
            }
        }
        return caps == null ? List.of() : caps;
    }

    static SimpleCollisionBox plumeBox(int x, int y, int z, int forceHeight) {
        return new SimpleCollisionBox(x, y + 1, z, x + 1, y + 1 + forceHeight, z + 1);
    }

    static boolean intersectsPlume(SimpleCollisionBox box, int x, int y, int z, int forceHeight) {
        return forceHeight > 0 && box.isIntersected(plumeBox(x, y, z, forceHeight));
    }

    static double launchCap(int waterBlocks) {
        return BASE_LAUNCH_SPEED + LAUNCH_SPEED_PER_WATER_BLOCK * waterBlocks;
    }

    /** LocalPlayer skips travel before loading, but Minecraft still ticks block entities. */
    public static List<Double> loadingCaps(CultPlayer player) {
        if (player.getClientVersion().isOlderThan(ClientVersion.V_26_2)
                || !canLaunch(player.compensatedEntities.getSelf(), true, player.isFlying, player.gamemode))
            return List.of();
        return findIntersectingColumnCaps(player, GetBoundingBox.getPlayerBoundingBox(
                player, player.poseAtTickEnd(), player.x, player.y, player.z));
    }

    public static Vec3 launch(Vec3 velocity, List<Double> caps) {
        for (double cap : caps) {
            if (velocity.y < cap) velocity = velocity.add(0.0D, LAUNCH_FORCE, 0.0D);
        }
        return velocity;
    }

    public static Set<Vec3> applyLaunchCaps(Set<Vec3> velocities, List<Double> caps) {
        Set<Vec3> adjusted = new HashSet<>();
        for (Vec3 velocity : velocities) adjusted.add(launch(velocity, caps));
        return adjusted;
    }

    static boolean canLaunch(PacketEntity entity, boolean rootIsPlayer, boolean playerFlying, GameMode gameMode) {
        return entity != null
                && !entity.isDead
                && entity.riding == null
                && !EntityTags.NOT_AFFECTED_BY_GEYSERS.test(entity.type)
                && gameMode != GameMode.SPECTATOR
                && (!rootIsPlayer || !playerFlying);
    }

    private static boolean isEruptingPotentSulfur(int state) {
        if (!BlockIds.is(state, BlockIds.POTENT_SULFUR)) return false;
        // PotentSulfurState ordinals: ERUPTING=3, CONTINUOUS=4.
        int phase = BlockProps.POTENT_SULFUR_STATE.value(state);
        return phase == 3 || phase == 4;
    }

    // MCP-Reborn 26.2 PotentSulfurBlockEntity#findNoxiousGasSourceBlock
    private static int waterBlocksAbove(CultPlayer player, int x, int y, int z) {
        int maxY = y + MAX_WATER_SCAN;
        for (int cy = y + 1; cy <= maxY; cy++) {
            int state = player.compensatedWorld.getBlockStateIdAt(x, cy, z);
            boolean waterSource = player.compensatedWorld.isWaterSourceBlock(x, cy, z);
            if (!waterSource || (!BlockIds.is(state, BlockIds.WATER) && !isPassable(player, state, x, cy, z))) {
                if (DataTables.defaults().registry().facts(state).has(StateFacts.AIR)
                        || isPassable(player, state, x, cy, z)) {
                    return cy - y - 1;
                }
                return -1;
            }
        }
        return -1;
    }

    // MCP-Reborn 26.2 PotentSulfurBlockEntity#getUnobstructedBlockCount
    private static int unobstructedCount(CultPlayer player, int x, int startY, int z, int maxHeight) {
        for (int i = 0; i < maxHeight; i++) {
            int state = player.compensatedWorld.getBlockStateIdAt(x, startY + i, z);
            if (!isPassable(player, state, x, startY + i, z)) {
                return i;
            }
        }
        return maxHeight;
    }

    // MCP-Reborn 26.2 PotentSulfurBlockEntity#isGeyserPassableBlock
    private static boolean isPassable(CultPlayer player, int state, int x, int y, int z) {
        if (DataTables.defaults().registry().facts(state).has(StateFacts.AIR) || BlockIds.is(state, BlockIds.WATER)) {
            return true;
        }
        return player.compensatedWorld
                .geometry()
                .collision(state, new BlockPos(x, y, z), EntityCollisionContext.position(y - 1))
                .isEmpty();
    }
}
