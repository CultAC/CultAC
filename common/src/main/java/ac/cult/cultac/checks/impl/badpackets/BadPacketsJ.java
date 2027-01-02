package ac.cult.cultac.checks.impl.badpackets;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.CameraDetachListener;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.ForwardHold;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.nmsutil.BoatRiderYaw;

@CheckData(
        name = "BadPacketsJ",
        stableKey = "cult.badpackets.use_item_rotation_mismatch",
        description = "Rotation in use item packet did not match tick rotation")
public class BadPacketsJ extends Check implements CameraDetachListener, ClientTickEndListener {
    private static final String MINECART_IMPROVEMENTS = "minecraft:minecart_improvements";
    // The furthest a frame use's camera reaches past either end of its mouse path, in degrees of aim
    private static final double TURN_BACK = 3.0;
    private float yaw;
    private float pitch;
    private int rotations;
    // Whether the uses since the last tick rotation share one rotation
    private boolean oneRotation;
    // The rotation the client last sent when the first of them was sent
    private float pathYaw;
    private float pathPitch;
    // The bounds of their rotations, yaws taken to the turn of pathYaw
    private double minYaw;
    private double maxYaw;
    private float minPitch;
    private float maxPitch;

    public BadPacketsJ(CultPlayer player) {
        super(player);
    }

    // No handler of this check would settle the uses it holds back.
    @Override
    protected void onStop() {
        if (this.rotations > 0) ended(false);
    }

    @Override
    public void onCameraDetached() {
        judged(false);
    }

    @CultPacketHandler
    public void onUseItem(PacketReceiveEvent<ServerboundUseItem> event, CultPlayer player, ServerboundUseItem packet) {
        if (!player.cameraEntity.isSelf()) {
            judged(false);
            return;
        }

        final float yaw = packet.yaw();
        final float pitch = packet.pitch();

        // The client last sent its rotation in the tick its ServerboundClientTickEndPacket closed; AutoclickerThrow
        // judges such a use for the clients whose frame order this check reads
        if (framesUses()
                && player.clientTickOrder.firstAfterTickEnd()
                && sameYaw(yaw, player.packetStateData.lastSentTickYaw)
                && pitch == player.packetStateData.lastSentTickPitch) return;

        // Entity#turn ends a boat rider's mouse turn with AbstractBoat#clampRotation against the boat's yaw, which only
        // the client tick after this use_item changes; without a mouse turn the yaw is the one the client last sent.
        PacketEntity boat = riddenBoat();
        if (boat != null
                && !sameYaw(yaw, player.xRot)
                && (drives(boat) || boat.clientPhysicalYawCurrent)
                && !BoatRiderYaw.canHold(yaw, boat.clientPhysicalYaw)) {
            flag();
        }

        boolean sameRotation = (Math.abs(yaw) < Math.abs(this.yaw) ? sameYaw(this.yaw, yaw) : sameYaw(yaw, this.yaw))
                && this.pitch == pitch;
        boolean first = this.rotations == 0;
        if (first) {
            this.oneRotation = true;
            this.pathYaw = player.packetStateData.lastSentTickYaw;
            this.pathPitch = player.packetStateData.lastSentTickPitch;
        } else {
            this.oneRotation &= sameRotation;
        }
        double turns = Math.rint((yaw - (double) this.pathYaw) / 360.0);
        double pathSideYaw = yaw - 360.0 * turns;
        double shiftError = turns == 0 ? 0 : turnError(this.pathYaw);
        if (first) {
            this.minYaw = pathSideYaw + shiftError;
            this.maxYaw = pathSideYaw - shiftError;
            this.minPitch = this.maxPitch = pitch;
        } else {
            this.minYaw = Math.min(this.minYaw, pathSideYaw + shiftError);
            this.maxYaw = Math.max(this.maxYaw, pathSideYaw - shiftError);
            this.minPitch = Math.min(this.minPitch, pitch);
            this.maxPitch = Math.max(this.maxPitch, pitch);
        }

        if (this.rotations != Integer.MAX_VALUE) this.rotations++;
        this.yaw = yaw;
        this.pitch = pitch;
        if (holdsUses()) hold().gate(this);
    }

    // isTickPacket: movement packets count unless they answered a teleport
    @CultPacketHandler
    public void onMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        if (!player.cameraEntity.isSelf()) {
            judged(false);
            return;
        }

        // A boat rider's Rot carries the turn of the vehicle move the client sends after it, judged at tick end
        if (this.rotations > 0 && !event.answersTeleport() && riddenBoat() == null) {
            judged((packet.hasRotation() || !usesStatedLook()) && onTickPacket(player.xRot, player.yRot));
        }
    }

    // isTickPacket: tick end closes the client tick, also for a movement packet cancelled before this check saw it.
    // Runs after the riding tree's interpolation step, which gives a ridden boat the yaw positionRider clamped against.
    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        // The timeout's tick end ends no client tick: the held use waits for its own tick's rotation
        if (event.isSynthetic() && hold().gating(this)) return;
        judgeTickEnd();
    }

    /** A tick end another check rejects still ends the client tick its uses were made in. */
    public void onRejectedTickEnd() {
        if (this.rotations == 0) return;
        PacketEntity boat = riddenBoat();
        // The comparison reads the riding step that only an accepted tick end runs
        if (boat != null && turnsRider(boat)) {
            ended(shouldModifyPackets());
            return;
        }
        judgeTickEnd();
    }

    private void judgeTickEnd() {
        if (!player.cameraEntity.isSelf()) {
            judged(false);
            return;
        }

        if (this.rotations > 0) {
            boolean flagged = false;
            // The client sends no tick movement, so no rotation, until ClientPacketListener#hasClientLoaded
            if (player.localPlayerTicks()) {
                // LocalPlayer#sendChanges sends Rot every riding tick, so a tick without movement ran sendPosition,
                // which sends no rotation while the player's equals the last one it sent
                if (player.packetStateData.receivedMovementThisClientTick) {
                    flagged = onTickPacket(
                            player.packetStateData.lastSentTickYaw, player.packetStateData.lastSentTickPitch);
                } else {
                    flagged = !usesStatedLook() && onTickPacket(
                            player.packetStateData.lastSendPositionYaw, player.packetStateData.lastSendPositionPitch);
                }
            } else if (levelLoadingScreenShown()) {
                ended(shouldModifyPackets());
                return;
            }
            judged(flagged);
        }
    }

    // Minecraft#tick runs handleKeybinds, which alone sends use_item, only without a screen; the LevelLoadingScreen
    // stays until the tick that sends player_loaded, unless a server packet set another screen in its place
    private boolean levelLoadingScreenShown() {
        return !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && !player.packetStateData.playerLoadedIntoLevel
                && player.openWindow.levelLoadingScreenShown();
    }

    // Some clients take the look a teleport states as sent and send none until the mouse moves; the server has it
    // from their answer.
    private boolean usesStatedLook() {
        return this.oneRotation
                && player.checkManager.getSimulationProcessor().getUnsentLook().states(this.yaw, this.pitch);
    }

    private PacketEntity riddenBoat() {
        PacketEntity vehicle = player.compensatedEntities.getSelf().getRiding();
        return vehicle != null && vehicle.isBoat() ? vehicle : null;
    }

    private boolean drives(PacketEntity boat) {
        return !boat.passengers.isEmpty() && boat.passengers.get(0) == player.compensatedEntities.getSelf();
    }

    // AbstractBoat#controlBoat turns a driven boat by deltaRotation; LinearInterpolationHandler turns another one.
    // Before 26.3 LocalPlayer#tick sends the mounted Rot, before Entity#rideTick runs AbstractBoat#positionRider.
    private boolean turnsRider(PacketEntity boat) {
        if (player.getClientVersion().isOlderThan(ClientVersion.V_26_3)) return false;
        return drives(boat) ? player.boatYawFollowsTurn() : boat.clientPhysicalYawCurrent;
    }

    // Minecraft#tick sends use_item from handleKeybinds, then AbstractBoat#positionRider turns a rider in
    // ClientLevel#tickEntities before LocalPlayer#sendChanges sends the tick's rotation
    private boolean onTickPacket(float tickYaw, float tickPitch) {
        if (Float.isNaN(tickYaw)) return false;
        PacketEntity boat = riddenBoat();
        boolean boatTurn = boat != null && turnsRider(boat);
        float expectedYaw = boatTurn ? player.yawWithoutLook(this.yaw) : this.yaw;
        boolean minecartYaw = minecartMayTurnRider();
        boolean yawDiffers = !sameYaw(expectedYaw, tickYaw) && !minecartYaw;
        boolean lastAtTickRotation = !yawDiffers && this.pitch == tickPitch;
        if (this.oneRotation && lastAtTickRotation) return false;
        if (boatTurn) return flagRotations();
        return !(framesUses() && onMousePath(tickYaw, tickPitch, minecartYaw)) && flagRotations();
    }

    // Minecraft#runTick turns the camera after the frame's client ticks, so a use sent on a frame between two ticks
    // carries a rotation the mouse passed between the rotations those ticks send
    private boolean framesUses() {
        ClientVersion version = player.getClientVersion();
        return version.isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && version.isOlderThanOrEquals(ClientVersion.V_26_4_1);
    }

    // A use sent on a frame between two ticks carries the camera rotation of that frame, which the mouse turned from
    // the rotation the client held towards the next tick's rotation, along the shorter arc between their facings. A
    // boat that turns its rider moves the tick's yaw off that path.
    // The mouse may turn back within the tick and carry that camera past either end of the path.
    private boolean onMousePath(float tickYaw, float tickPitch, boolean minecartYaw) {
        double pathEnd = this.pathYaw + wrapDegrees(tickYaw - (double) this.pathYaw);
        double yawPast = minecartYaw ? 0.0 : pastPath(this.minYaw, this.maxYaw, this.pathYaw, pathEnd);
        double pitchPast = pastPath(this.minPitch, this.maxPitch, this.pathPitch, tickPitch);
        return Math.hypot(yawPast, pitchPast) <= TURN_BACK;
    }

    // How far the rotations [min, max] reach past the nearer end of the path between `from` and `to`
    private static double pastPath(double min, double max, double from, double to) {
        return Math.max(0.0, Math.max(max - Math.max(from, to), Math.min(from, to) - min));
    }

    private static double wrapDegrees(double degrees) {
        double wrapped = degrees % 360.0;
        if (wrapped >= 180.0) wrapped -= 360.0;
        if (wrapped < -180.0) wrapped += 360.0;
        return wrapped;
    }

    // Yaws whole turns apart face one direction, compared at the float precision of a client's whole-turn arithmetic
    public static boolean sameYaw(float yaw, float reference) {
        if (yaw == reference) return true;
        double difference = yaw - (double) reference;
        double turns = Math.rint(difference / 360.0);
        return turns != 0 && Math.abs(difference - 360.0 * turns) <= turnError(reference);
    }

    private static double turnError(float reference) {
        return Math.ulp(Math.min(Math.max(Math.abs(reference), 360.0F), 65536.0F));
    }

    // From 26.3 Minecart#positionRider turns the rider's yaw, never its pitch, before LocalPlayer#sendChanges when the
    // minecart improvements are enabled and the client's rotateWithMinecart option, which it never sends, is on
    private boolean minecartMayTurnRider() {
        PacketEntity vehicle = player.compensatedEntities.getSelf().getRiding();
        return vehicle != null
                && vehicle.type == EntityTypeIds.MINECART
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3)
                && player.compensatedWorld.clientHasFeature(MINECART_IMPROVEMENTS);
    }

    private boolean flagRotations() {
        boolean flagged = false;
        while (this.rotations-- > 0) flagged |= flag();
        return flagged;
    }

    /** Ends the use_items since the last tick rotation; the held ones reach the server unless they were flagged. */
    private void judged(boolean flagged) {
        ended(flagged && shouldModifyPackets());
    }

    private void ended(boolean drop) {
        this.rotations = 0;
        if (!hold().gating(this)) return;
        hold().settle(this, !drop);
        if (drop) player.onPacketCancel();
    }

    // Minecraft#tick ends every client tick with ServerboundClientTickEndPacket, which bounds the hold
    private boolean holdsUses() {
        return shouldModifyPackets()
                && !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2)
                && player.user.getCultConnection().packets().observed().supports(ServerboundPackets.CLIENT_TICK_END);
    }

    private ForwardHold hold() {
        return player.user.getCultConnection().forwardHold();
    }
}
