package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.data.BlockFamilies;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockRegistry;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import java.util.Locale;
import org.jetbrains.annotations.Nullable;

/**
 * LivingEntity#onSyncedDataUpdated runs LivingEntity#setPosToBed on a Java client that receives its sleeping position,
 * mounted or not. Entity#setPos moves the player without touching deltaMovement, so a sleeper still moving travels on
 * from the bed.
 */
public final class ClientSleepingPosition {
    // Before 26.3, LivingEntity#setPosToBed lifts the sleeper this far whatever the block is.
    private static final double LEGACY_SLEEP_HEIGHT = 0.6875;
    // From 26.3, LivingEntity#setPosToBed adds this to AbstractBedBlock#getSleepHeight.
    private static final double ADJUST_HEIGHT = 0.125;
    private static final BlockRegistry REGISTRY = DataTables.defaults().registry();

    private ClientSleepingPosition() {}

    /** Moves a Java client's player to its bed, as the synced sleeping position does before its next travel. */
    public static void setPosToBed(CultPlayer player, BlockPos bed) {
        if (player.isBedrockMovement()) return;
        Vec3 position = bedPosition(player, bed);
        if (position == null) return;
        moveTo(player, position);
    }

    /**
     * ClientPacketListener#handleAnimate's WAKE_UP runs Player#stopSleepInBed on the local player: when the client
     * still has a bed at its sleeping position, LivingEntity#stopSleeping runs the bed's onStopSleeping and stands
     * the player at the bed's findStandUpPosition in the world that leaves, else above the bed. The server's teleport
     * to its own stand-up position may follow a client tick later. LocalPlayer#sendPosition reports the rotation
     * stopSleeping sets.
     */
    public static void stopSleeping(CultPlayer player, BlockPos bed) {
        if (player.isBedrockMovement() || !player.compensatedWorld.isChunkLoaded(bed.getX() >> 4, bed.getZ() >> 4))
            return;
        int state = player.compensatedWorld.getBlockStateIdAt(bed);
        if (!bedFamily(player).test(state)) return;
        Direction facing = Direction.valueOf(REGISTRY.value(state, "facing").toUpperCase(Locale.ROOT));
        onStopSleeping(player, bed, state);
        Vec3 standUp = ClientBedStandUp.find(player, bed, facing, player.xRot);
        moveTo(player, standUp != null ? standUp : new Vec3(bed.getX() + 0.5, bed.getY() + 1.1, bed.getZ() + 0.5));
    }

    /**
     * ClientPacketListener#handleAnimate's WAKE_UP on another player: LivingEntity#stopSleeping runs the same
     * onStopSleeping for the bed at the sleeping position that player's synced data holds, then Entity#setPos stands
     * it at the bed's stand-up position, so a position sync after the wake-up starts its path there.
     */
    public static void stopRemoteSleeping(CultPlayer player, PacketEntity sleeper, BlockPos bed) {
        if (player.isBedrockMovement() || !player.compensatedWorld.isChunkLoaded(bed.getX() >> 4, bed.getZ() >> 4))
            return;
        int state = player.compensatedWorld.getBlockStateIdAt(bed);
        if (!bedFamily(player).test(state)) return;
        Direction facing = Direction.valueOf(REGISTRY.value(state, "facing").toUpperCase(Locale.ROOT));
        onStopSleeping(player, bed, state);
        Vec3 standUp = ClientBedStandUp.find(player, bed, facing, sleeper.clientPhysicalYaw);
        if (standUp == null) standUp = new Vec3(bed.getX() + 0.5, bed.getY() + 1.1, bed.getZ() + 0.5);
        // stopSleeping turns the player to face the bed's block centre and levels its pitch.
        float yaw = (float) CultMath.wrapDegrees(
                Math.toDegrees(Math.atan2(bed.getZ() + 0.5 - standUp.z, bed.getX() + 0.5 - standUp.x)) - 90.0);
        sleeper.moveLocallyControlledRoot(
                standUp,
                GetBoundingBox.getPacketEntityBoundingBox(player, standUp.x, standUp.y, standUp.z, sleeper),
                yaw,
                0.0F);
    }

    /** The beds LivingEntity#stopSleeping and the bunk bed test accept: AbstractBedBlock from 26.3, BedBlock before. */
    static BlockFamilies bedFamily(CultPlayer player) {
        return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)
                ? BlockFamilies.ABSTRACT_BED
                : BlockFamilies.BED;
    }

    /**
     * AbstractBedBlock#onStopSleeping on a 26.3+ client. gameplay/straw_bed_rule is not syncable, so the client reads
     * its default DESTROY_ON_LEAVE in every dimension, and StrawBedBlock#destroyOnLeave replaces the bed's head with
     * air through Level#setBlockAndUpdate. Block#updateOrDestroy destroys nothing on a client, so the foot stays until
     * the server's block update. gameplay/bed_rule's default keeps a BedBlock.
     */
    private static void onStopSleeping(CultPlayer player, BlockPos bed, int state) {
        if (BlockIds.is(state, BlockIds.STRAW_BED)) player.compensatedWorld.setClientBlockAndUpdate(bed, 0);
    }

    private static void moveTo(CultPlayer player, Vec3 position) {
        player.compensatedEntities.observeLocalPlayerPosition(position);
        if (player.compensatedEntities.getSelf().inVehicle()) {
            player.checkManager.getSimulationProcessor().moveRider(position);
            // After a ride tick the passenger's position is its ride state, and player.x/y/z may hold the vehicle it
            // drives. Before one, the passenger is still where Entity#startRiding found it, in player.x/y/z.
            if (player.compensatedEntities.rodeLastClientTick()) return;
        }
        player.lastX = player.x;
        player.lastY = player.y;
        player.lastZ = player.z;
        player.x = position.x;
        player.y = position.y;
        player.z = position.z;
        player.packetStateData.clientSidePosition = position;
        player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, position.x, position.y, position.z);
    }

    /**
     * Null when a 26.3+ client's LivingEntity#setPosToBed finds no AbstractBedBlock#getSleepHeight there and leaves
     * the player.
     */
    static @Nullable Vec3 bedPosition(CultPlayer player, BlockPos bed) {
        double height;
        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)) {
            int state = player.compensatedWorld.getBlockStateIdAt(bed);
            if (!BlockFamilies.ABSTRACT_BED.test(state)) return null;
            BlockPos layingOn = bed;
            if (BlockIds.is(state, BlockIds.STRAW_BED) && "head".equals(REGISTRY.value(state, "part"))) {
                // StrawBedBlock#getSleepHeight lays a head's sleeper on its foot: the half its connected direction
                // reaches, which must be a straw bed foot.
                Direction facing =
                        Direction.valueOf(REGISTRY.value(state, "facing").toUpperCase(Locale.ROOT));
                layingOn = bed.relative(facing.getOpposite());
                state = player.compensatedWorld.getBlockStateIdAt(layingOn);
                if (!BlockIds.is(state, BlockIds.STRAW_BED) || !"foot".equals(REGISTRY.value(state, "part"))) {
                    return null;
                }
            }
            // AbstractBedBlock#getSleepHeight is the top of BlockState#getShape, which a bed also collides with.
            double[] top = {Double.NEGATIVE_INFINITY};
            NativeBlockCollisionHelper.getContextFreeCollisionShape(
                            player, state, layingOn.getX(), layingOn.getY(), layingOn.getZ())
                    .forEachBox((minX, minY, minZ, maxX, maxY, maxZ) -> top[0] = Math.max(top[0], maxY));
            if (top[0] == Double.NEGATIVE_INFINITY) return null;
            height = top[0] + ADJUST_HEIGHT;
        } else {
            height = LEGACY_SLEEP_HEIGHT;
        }
        return new Vec3(bed.getX() + 0.5, bed.getY() + height, bed.getZ() + 0.5);
    }
}
