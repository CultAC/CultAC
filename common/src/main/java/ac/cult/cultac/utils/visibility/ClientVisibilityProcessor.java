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
import ac.cult.cultac.utils.nmsutil.Ray;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import java.util.List;
import java.util.function.Supplier;

/** One selection lifecycle: Minecraft#pick precedes every action in handleKeybinds. */
public final class ClientVisibilityProcessor extends CultProcessor
        implements CheckListener, ClientTickEndListener, RejectedTickListener {
    // The view vector's float steps over the length of a pick ray.
    private static final double EDGE_LOOK_ERROR = 1.0E-5;

    private final ClientVisibility visibility;
    private boolean positionReported;
    private boolean movedThisTick;
    private int unreportedPickTick;
    private BlockPos unreportedPick;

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

    public boolean placeHidden(ServerboundUseItemOn packet) {
        if (untrackedCamera() || player.compensatedWorld.lacksColumn(packet.blockPosition())) return false;
        return hidden(() -> visibility.placeHidden(packet, positionError()));
    }

    public boolean blockFaceHidden(BlockPos position, Direction face) {
        if (untrackedCamera() || player.compensatedWorld.lacksColumn(position)) return false;
        return hidden(() -> visibility.blockFaceHidden(position, face, positionError()));
    }

    /** Whether an eye sees of the hidden {@code face} only the strip a look right at one of its edges selects. */
    public boolean edgeVisible(BlockPos position, Direction face) {
        return !hidden(() -> !visibility.edgeVisible(position, face, positionError()));
    }

    /** Whether a look of this tick from an eye meets {@code face} right at one of its edges. */
    public boolean looksAtEdge(BlockPos position, Direction face) {
        double error = EDGE_LOOK_ERROR + positionError();
        double range = player.compensatedEntities.getSelf().getBlockInteractionRange();
        float[][] looks = {
            {player.xRot, player.yRot}, {player.lastTickXRot, player.yRot}, {player.lastTickXRot, player.lastTickYRot}
        };
        for (SimpleCollisionBox box : outlineBoxes(position)) {
            for (SimpleCollisionBox rim : ClientVisibility.rims(ClientVisibility.faceEnvelope(box, face))) {
                SimpleCollisionBox strip = rim.copy().expand(error);
                for (double height : player.getPossibleEyeHeights()) {
                    for (float[] look : looks) {
                        Ray ray = new Ray(player, player.x, player.y + height, player.z, look[0], look[1]);
                        if (ReachUtils.calculateIntercept(strip, ray.getOrigin(), ray.getPointAtDistance(range))
                                        .first()
                                != null) return true;
                    }
                }
            }
        }
        return false;
    }

    /** The outline at {@code position}, with that of the block a client that refused its last placement there holds. */
    public List<SimpleCollisionBox> outlineBoxes(BlockPos position) {
        var world = player.compensatedWorld;
        List<SimpleCollisionBox> boxes = inClientLevel(() -> visibility.outlineBoxes(position));
        if (!world.mayRefuseUnlitCrops()) return boxes;
        boxes.addAll(world.withoutUnlitCrops(() -> pickedOutline(position)));
        return boxes;
    }

    /** The outline the pick of this tick clipped at {@code position}, before the tick's own uses and digs changed it. */
    public List<SimpleCollisionBox> pickedOutline(BlockPos position) {
        return inClientLevel(() -> visibility.pickedOutline(position));
    }

    /**
     * Whether an item's AttackRange may have picked {@code position} this tick. Before LocalPlayer#pick,
     * LocalPlayer#raycastHitResult clips the outlines along Entity#getHeadLookAngle: the pitch, with the head yaw
     * LivingEntity#aiStep left last tick, which neither a mouse turn nor a teleport changes.
     */
    public boolean headLookPicks(BlockPos position, List<SimpleCollisionBox> outline) {
        if (attackItemPicks().isEmpty()) return false;
        for (double height : player.getPossibleEyeHeights()) {
            if (headLookPicks(position, outline, height, player.headYaw)
                    || !Float.isNaN(player.unclampedHeadYaw)
                            && headLookPicks(position, outline, height, player.unclampedHeadYaw)) return true;
        }
        return false;
    }

    private boolean headLookPicks(BlockPos position, List<SimpleCollisionBox> outline, double height, float headYaw) {
        Ray look = new Ray(player, player.x, player.y + height, player.z, headYaw, player.yRot);
        return ReachUtils.pickHits(player, position, outline, look);
    }

    /**
     * Whether {@code position} may be picked with a look no packet reported: some look from an eye hits its outline
     * within blockInteractionRange, and it is the block every action of this client tick names, as Minecraft#tick runs
     * pick(1.0F) once before handleKeybinds.
     */
    public boolean unreportedLookPicks(BlockPos position) {
        int tick = player.packetStateData.acceptedClientTick;
        if (unreportedPick == null || unreportedPickTick != tick) {
            unreportedPickTick = tick;
            unreportedPick = position;
        } else if (!unreportedPick.equals(position)) {
            return false;
        }
        double range = player.compensatedEntities.getSelf().getBlockInteractionRange();
        for (double height : player.getPossibleEyeHeights()) {
            double eyeY = player.y + height;
            for (SimpleCollisionBox box : outlineBoxes(position)) {
                double dx = Math.max(0, Math.max(box.minX - player.x, player.x - box.maxX));
                double dy = Math.max(0, Math.max(box.minY - eyeY, eyeY - box.maxY));
                double dz = Math.max(0, Math.max(box.minZ - player.z, player.z - box.maxZ));
                if (dx * dx + dy * dy + dz * dz < range * range) return true;
            }
        }
        return false;
    }

    public ClientVisibility.Sight entitySight(PacketEntity entity) {
        if (untrackedView(entity)) return ClientVisibility.Sight.VISIBLE;
        ClientVisibility.Sight sight = inClientLevel(() -> visibility.entitySight(entity, positionError()));
        if (sight == ClientVisibility.Sight.VISIBLE || !player.compensatedWorld.mayRefuseUnlitCrops()) return sight;
        ClientVisibility.Sight without = player.compensatedWorld.withoutUnlitCrops(
                () -> inClientLevel(() -> visibility.entitySight(entity, positionError())));
        // Out of range hides less than blocked: the reach check still judges the distance.
        return without == ClientVisibility.Sight.BLOCKED ? sight : without;
    }

    public boolean entityHidden(PacketEntity entity, SimpleCollisionBox box) {
        if (untrackedView(entity)) return false;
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
        if (untrackedView(entity)) return false;
        return hidden(() -> visibility.entityInteractionHidden(entity, positionError()));
    }

    /** Whether {@code query} hides the target both with and without the crops the client may have refused. */
    private boolean hidden(Supplier<Boolean> query) {
        var world = player.compensatedWorld;
        return inClientLevel(query)
                && (!world.mayRefuseUnlitCrops() || world.withoutUnlitCrops(() -> inClientLevel(query)));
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

    // A target or camera riding outside the local player's own riding tree has no simulated position.
    private boolean untrackedView(PacketEntity target) {
        return player.compensatedEntities.isUntrackedRider(target) || untrackedCamera();
    }

    private boolean untrackedCamera() {
        if (player.cameraEntity.isSelf()) return false;
        for (PacketEntity camera : player.cameraEntity.getPossibilities()) {
            if (player.compensatedEntities.isUntrackedRider(camera)) return true;
        }
        return false;
    }

    public boolean entityWithinInteractionRange(PacketEntity entity) {
        return visibility.entityWithinInteractionRange(entity, positionError());
    }

    private double positionError() {
        return positionReported ? 0 : player.getMovementThreshold();
    }

    @Override
    public void onRejectedTickMovement() {}

    /** The next tick picks again, with acceptedClientTick still this one's. */
    @Override
    public void onRejectedTickEnd(boolean movementArrived) {
        unreportedPick = null;
        endPick();
    }

    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        if (!player.isBedrockMovement()) endPick();
    }

    private void endPick() {
        if (!movedThisTick) positionReported = false;
        movedThisTick = false;
        visibility.endSelection();
    }
}
