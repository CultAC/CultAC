package ac.cult.cultac.utils.data.packetentity;

import ac.cult.blocksim.data.Box;
import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.ReachInterpolationData;
import ac.cult.cultac.utils.latency.ClientPlayerModes;
import ac.cult.cultac.utils.math.Vec3;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;

/** Remote-player facts needed by action queries; packet movement remains in PacketEntity. */
public final class PacketEntityPlayer extends PacketEntity {
    public UUID profile;
    public boolean actionPresent = true;
    public ClientPlayerModes.Entry cachedInfo;
    // The path whose target a piston can move independently of the relative movement codec.
    ReachInterpolationData pistonPath;
    // A twin started mid-move keeps a third of its start's offset each move, two ticks apart.
    private static final int LINEAR_TWIN_WARMUP = 20;
    // This player moved by LinearInterpolationHandler, while the client may run one it did not declare.
    private @Nullable PacketEntity linearTwin;
    private int linearTwinTicks;

    public PacketEntityPlayer(CultPlayer player, int id, int type, Vec3 pos) {
        super(player, id, type, pos.x, pos.y, pos.z);
    }

    /** Where this player stands if the client runs an undeclared LinearInterpolationHandler; null while that is unknown. */
    public @Nullable PacketEntity linearTwin(CultPlayer player) {
        return linearTwinTicks >= LINEAR_TWIN_WARMUP && player.undeclaredInterpolation.mayRun(player)
                ? linearTwin
                : null;
    }

    private void followLinearly(CultPlayer player) {
        if (usesLinearInterpolationHandler() || !player.undeclaredInterpolation.mayRun(player)) {
            linearTwin = null;
        } else if (linearTwin == null && getRiding() == null && newPacketLocation != null) {
            boolean atRest = clientPhysicalPositionExact && !newPacketLocation.hasActiveInterpolationTarget();
            linearTwinTicks = atRest ? LINEAR_TWIN_WARMUP : 0;
            linearTwin = startLinearTwin(player);
        }
    }

    @Override
    public void onPositionPath(
            EntityPositionPath path,
            boolean hasPosition,
            boolean hasRotation,
            float yaw,
            float pitch,
            CultPlayer player) {
        followLinearly(player);
        super.onPositionPath(path, hasPosition, hasRotation, yaw, pitch, player);
        if (linearTwin != null) linearTwin.onPositionPath(path, hasPosition, hasRotation, yaw, pitch, player);
    }

    @Override
    public void onMovement(CultPlayer player, boolean tickingReliably) {
        followLinearly(player);
        super.onMovement(player, tickingReliably);
        if (linearTwin == null) return;
        linearTwin.onMovement(player, tickingReliably);
        if (linearTwinTicks < LINEAR_TWIN_WARMUP) linearTwinTicks++;
    }

    @Override
    public void snapTo(CultPlayer player, SimpleCollisionBox box, float yaw, float pitch) {
        super.snapTo(player, box, yaw, pitch);
        if (linearTwin != null) linearTwin.snapTo(player, box, yaw, pitch);
    }

    @Override
    public void markPositionInexact() {
        super.markPositionInexact();
        if (linearTwin != null) linearTwin.markPositionInexact();
    }

    @Override
    public void onPose(EntityPose pose, int provenAt) {
        super.onPose(pose, provenAt);
        if (linearTwin != null) linearTwin.onPose(pose, provenAt);
    }

    @Override
    public void onSizeHandled(int transaction) {
        super.onSizeHandled(transaction);
        if (linearTwin != null) linearTwin.onSizeHandled(transaction);
    }

    @Override
    public void onScale(float scale) {
        super.onScale(scale);
        if (linearTwin != null) linearTwin.onScale(scale);
    }

    @Override
    public void mayHaveResized(CultPlayer player) {
        super.mayHaveResized(player);
        if (linearTwin != null) linearTwin.mayHaveResized(player);
    }

    @Override
    public void refreshDimensions(CultPlayer player) {
        super.refreshDimensions(player);
        if (linearTwin != null) linearTwin.refreshDimensions(player);
    }

    @Override
    public void setPositionRaw(SimpleCollisionBox box) {
        super.setPositionRaw(box);
        linearTwin = null;
    }

    @Override
    public void setPassengerPosition(CultPlayer player, SimpleCollisionBox box) {
        super.setPassengerPosition(player, box);
        linearTwin = null;
    }

    @Override
    public void moveByPiston(SimpleCollisionBox box) {
        super.moveByPiston(box);
        linearTwin = null;
    }

    @Override
    public void mount(PacketEntity vehicle) {
        super.mount(vehicle);
        linearTwin = null;
    }

    public void cacheInfo(ClientPlayerModes profiles) {
        if (cachedInfo == null && profile != null) cachedInfo = profiles.get(profile);
    }

    public boolean actionSpectator(ClientPlayerModes profiles) {
        if (profile == null)
            throw new IllegalStateException("Remote player action query requires its received profile UUID");
        cacheInfo(profiles);
        return cachedInfo != null && cachedInfo.mode() == GameMode.SPECTATOR;
    }

    public Box actionBounds(SimpleCollisionBox position) {
        float width = avatarWidth(actionPose, dimensionScale), height = avatarHeight(actionPose, dimensionScale);
        double x = position.minX + .5 * (position.maxX - position.minX);
        double z = position.minZ + .5 * (position.maxZ - position.minZ), radius = width / 2.0F;
        return new Box(x - radius, position.minY, z - radius, x + radius, position.minY + height, z + radius);
    }
}
