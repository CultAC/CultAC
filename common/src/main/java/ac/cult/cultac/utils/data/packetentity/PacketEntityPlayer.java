package ac.cult.cultac.utils.data.packetentity;

import ac.cult.blocksim.data.Box;
import ac.cult.blocksim.data.ItemDefinition;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.network.packet.EntityPositionPath;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.latency.ClientPlayerModes;
import ac.cult.cultac.utils.math.Vec3;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;

/** Remote-player facts needed by action queries; packet movement remains in PacketEntity. */
public final class PacketEntityPlayer extends PacketEntity {
    public UUID profile;
    public boolean actionPresent = true;
    public ClientPlayerModes.Entry cachedInfo;
    // The hand items ClientPacketListener#handleSetEquipment last wrote to this RemotePlayer.
    private ItemDefinition mainHandItem = ItemTypes.AIR;
    private ItemDefinition offHandItem = ItemTypes.AIR;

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
        return linearTwinTicks >= LINEAR_TWIN_WARMUP && !usesLinearInterpolationHandler()
                        && player.undeclaredInterpolation.mayRun(player)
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
    public void onSecondTransaction() {
        super.onSecondTransaction();
        if (linearTwin != null) linearTwin.onSecondTransaction();
    }

    @Override
    public void onMovement(CultPlayer player) {
        followLinearly(player);
        super.onMovement(player);
        if (linearTwin == null) return;
        linearTwin.onMovement(player);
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
    public void onScale(float scale, int provenAt) {
        super.onScale(scale, provenAt);
        if (linearTwin != null) linearTwin.onScale(scale, provenAt);
    }

    @Override
    public void onScaleAttribute(float scale, int provenAt) {
        super.onScaleAttribute(scale, provenAt);
        if (linearTwin != null) linearTwin.onScaleAttribute(scale, provenAt);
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
    public void applyBlockEntityMovement(CultPlayer player, SimpleCollisionBox box, Vec3 movement) {
        super.applyBlockEntityMovement(player, box, movement);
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
        float width = avatarWidth(actionPose, scale), height = avatarHeight(actionPose, scale);
        double x = position.minX + .5 * (position.maxX - position.minX);
        double z = position.minZ + .5 * (position.maxZ - position.minZ), radius = width / 2.0F;
        return new Box(x - radius, position.minY, z - radius, x + radius, position.minY + height, z + radius);
    }

    public void onEquipment(EquipmentSlot slot, SimItemStack stack) {
        if (slot == EquipmentSlot.MAINHAND) mainHandItem = stack.getItem();
        else if (slot == EquipmentSlot.OFFHAND) offHandItem = stack.getItem();
    }

    /** LivingEntity#isHolding(Item): the main or off hand holds {@code item}. */
    public boolean isHolding(ItemDefinition item) {
        return mainHandItem == item || offHandItem == item;
    }
}
