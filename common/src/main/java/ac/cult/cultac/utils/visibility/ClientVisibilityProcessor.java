package ac.cult.cultac.utils.visibility;

import ac.cult.cultac.checks.CultProcessor;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.checks.type.RejectedTickListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Ray;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import java.util.List;
import java.util.function.Supplier;
import org.jetbrains.annotations.Nullable;

/** One selection lifecycle: Minecraft#pick precedes every action in handleKeybinds. */
public final class ClientVisibilityProcessor extends CultProcessor
        implements CheckListener, ClientTickEndListener, RejectedTickListener {
    private final ClientVisibility visibility;
    private boolean positionReported;
    private boolean movedThisTick;
    private int unreportedPickTick;
    private @Nullable BlockPos unreportedPick;

    public ClientVisibilityProcessor(CultPlayer player) {
        super(player);
        visibility = new ClientVisibility(player);
    }

    @CultPacketHandler
    public void onMove(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        if (player.isBedrockMovement()) return;
        positionReported = packet.hasPosition();
        movedThisTick = true;
    }

    @CultPacketHandler
    public void onSetCarriedItem(
            PacketReceiveEvent<ServerboundSetCarriedItem> event, CultPlayer player, ServerboundSetCarriedItem packet) {
        if (!player.isBedrockMovement()) visibility.onSlotChange(packet.slot());
    }

    @CultPacketHandler
    public void onUseItem(PacketReceiveEvent<ServerboundUseItem> event, CultPlayer player, ServerboundUseItem packet) {
        beginSelection();
    }

    @CultPacketHandler
    public void onUseItemOn(
            PacketReceiveEvent<ServerboundUseItemOn> event, CultPlayer player, ServerboundUseItemOn packet) {
        beginSelection();
    }

    @CultPacketHandler
    public void onDig(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        // Drops, swaps and releases can also change the held item after this tick's pick.
        beginSelection();
    }

    @CultPacketHandler
    public void onInteract(
            PacketReceiveEvent<ServerboundInteract> event, CultPlayer player, ServerboundInteract packet) {
        if (player.compensatedEntities.getEntity(packet.entityId()) != null) beginSelection();
    }

    private void beginSelection() {
        if (!player.isBedrockMovement()) visibility.beginSelection();
    }

    public boolean blockFaceHidden(BlockPos position, Direction face) {
        return hidden(() -> visibility.blockFaceHidden(position, face, positionError()));
    }

    public List<SimpleCollisionBox> outlineBoxes(BlockPos position) {
        return inClientLevel(() -> visibility.outlineBoxes(position));
    }

    public ClientVisibility.Sight entitySight(PacketEntity entity) {
        ClientVisibility.Sight sight = inClientLevel(() -> visibility.entitySight(entity, positionError()));
        if (sight == ClientVisibility.Sight.VISIBLE || !player.compensatedWorld.mayRefuseUnlitCrops()) return sight;
        ClientVisibility.Sight without = player.compensatedWorld.withoutUnlitCrops(
                () -> inClientLevel(() -> visibility.entitySight(entity, positionError())));
        // Out of range hides less than blocked: the reach check still judges the distance.
        return without == ClientVisibility.Sight.BLOCKED ? sight : without;
    }

    public boolean entityHidden(PacketEntity entity, SimpleCollisionBox box) {
        return hidden(() -> visibility.entityHidden(entity, box, positionError()));
    }

    /** The longest Java pick ray of this tick's selections; Bedrock rays are not modeled here. */
    public double maxPickRange() {
        return player.isBedrockMovement() ? 0 : visibility.maxPickRange();
    }

    public List<ClientVisibility.ItemPick> attackItemPicks() {
        return player.isBedrockMovement() ? List.of() : visibility.attackItemPicks();
    }

    public boolean entityInteractionHidden(PacketEntity entity) {
        return hidden(() -> visibility.entityInteractionHidden(entity, positionError()));
    }

    /** Whether {@code query} hides the target both with and without the crops the client may have refused. */
    private boolean hidden(Supplier<Boolean> query) {
        var world = player.compensatedWorld;
        return inClientLevel(query)
                && (!world.mayRefuseUnlitCrops() || world.withoutUnlitCrops(() -> inClientLevel(query)));
    }

    /**
     * Whether {@code position} is the block every action of this client tick names while no packet reports the look:
     * Minecraft#tick runs pick(1.0F) once before handleKeybinds.
     */
    public boolean sharesUnreportedPick(BlockPos position) {
        int tick = player.packetStateData.acceptedClientTick;
        if (unreportedPick != null && unreportedPickTick == tick) return unreportedPick.equals(position);
        unreportedPickTick = tick;
        unreportedPick = position;
        return true;
    }

    /** LocalPlayer#pick hits the outline within blockInteractionRange along some look from the eye. */
    public boolean anyLookHits(List<SimpleCollisionBox> outline, List<Vec3> origins, List<Double> eyeHeights) {
        double range = player.compensatedEntities.getSelf().getBlockInteractionRange();
        for (Vec3 origin : origins) {
            for (double height : eyeHeights) {
                double eyeY = origin.y + height;
                for (SimpleCollisionBox box : outline) {
                    double dx = Math.max(0, Math.max(box.minX - origin.x, origin.x - box.maxX));
                    double dy = Math.max(0, Math.max(box.minY - eyeY, eyeY - box.maxY));
                    double dz = Math.max(0, Math.max(box.minZ - origin.z, origin.z - box.maxZ));
                    if (dx * dx + dy * dy + dz * dz < range * range) return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether an item's AttackRange may have picked {@code position} this tick. Before LocalPlayer#pick,
     * LocalPlayer#raycastHitResult clips the outlines along Entity#getHeadLookAngle: the pitch, with the head yaw
     * LivingEntity#aiStep left last tick, which neither a mouse turn nor a teleport changes.
     */
    public boolean headLookPicks(
            BlockPos position, List<SimpleCollisionBox> outline, List<Vec3> origins, List<Double> eyeHeights) {
        if (attackItemPicks().isEmpty()) return false;
        for (Vec3 origin : origins) {
            for (double height : eyeHeights) {
                if (headLookPicks(position, outline, origin, height, player.headYaw)
                        || !Float.isNaN(player.unclampedHeadYaw)
                                && headLookPicks(position, outline, origin, height, player.unclampedHeadYaw))
                    return true;
            }
        }
        return false;
    }

    private boolean headLookPicks(
            BlockPos position, List<SimpleCollisionBox> outline, Vec3 origin, double height, float headYaw) {
        Ray look = new Ray(player, origin.x, origin.y + height, origin.z, headYaw, player.yRot);
        return ReachUtils.pickHits(player, position, outline, look);
    }

    /**
     * Minecraft#pick clips the ClientLevel as it stood before the tick's predictions, which shows the states of uses
     * the server never received.
     */
    private <T> T inClientLevel(Supplier<T> query) {
        var world = player.compensatedWorld;
        boolean shown = world.showsClientOnly();
        world.setClientOnlyView(true);
        try {
            return world.withSelectionSnapshot(query);
        } finally {
            world.setClientOnlyView(shown);
        }
    }

    public boolean entityWithinInteractionRange(PacketEntity entity) {
        return visibility.entityWithinInteractionRange(entity, positionError());
    }

    private double positionError() {
        return positionReported ? 0 : player.getMovementThreshold();
    }

    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        if (!player.isBedrockMovement()) endPick();
    }

    @Override
    public void onRejectedTickMovement() {}

    @Override
    public void onRejectedTickEnd(boolean movementArrived) {
        unreportedPick = null;
        endPick();
    }

    private void endPick() {
        if (!movedThisTick) positionReported = false;
        movedThisTick = false;
        visibility.endSelection();
    }
}
