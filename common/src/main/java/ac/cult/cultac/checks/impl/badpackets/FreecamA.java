package ac.cult.cultac.checks.impl.badpackets;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.FormerName;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.utils.data.SentPositionCache;
import ac.grim.grimac.api.storage.verbose.Verbose;

/**
 * Flags a burst of movement packets that repeat the last sent position before the position reminder was due, each
 * with no rotation or the last sent rotation. {@code LocalPlayer#sendPosition} sends a position only when it moved more
 * than 2.0E-4 from {@code xLast} or {@code positionReminder} reached 20, and a rotation only when it differs from
 * {@code yRotLast}/{@code xRotLast}; the {@code ClientPacketListener#handleMovePlayer} answer writes neither.
 */
@CheckData(
        name = "FreecamA",
        formerNames = @FormerName(name = "Freecam", until = 3),
        stableKey = "cult.badpackets.repeated_position",
        description = "Sent repeated position updates without moving")
public class FreecamA extends Check implements CheckListener {
    private static final Verbose V = Verbose.of("ticks={uint}");
    private static final int BURST = 5;
    private static final int WINDOW_TICKS = 20;
    private static final int POSITION_AT_LEAST_EVERY_N_TICKS = 19;

    private final long[] hitTicks = new long[BURST];
    private int next;
    private int hits;
    private long localPlayer = -1;
    // LocalPlayer#yRotLast and xRotLast, while known.
    private boolean rotationKnown;
    private float lastYaw;
    private float lastPitch;

    public FreecamA(CultPlayer player) {
        super(player);
    }

    @Override
    protected void onResume() {
        hits = 0;
        rotationKnown = false;
    }

    @CultPacketHandler
    public void onMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        if (player.isBedrockMovement()
                || !player.user.getCultConnection().runtime().supports(ServerboundPackets.CLIENT_TICK_END)) return;
        SentPositionCache sent = player.packetStateData.sentPositionCache;
        if (sent.localPlayers() != localPlayer) {
            localPlayer = sent.localPlayers();
            hits = 0;
            rotationKnown = false;
        }
        if (event.answersTeleport()) {
            hits = 0;
            return;
        }
        // A rider's LocalPlayer#tick sends its Rot without sendPosition.
        if (player.compensatedEntities.getSelf().inVehicle()) {
            hits = 0;
            rotationKnown = false;
            return;
        }

        boolean repeatsRotation =
                !packet.hasRotation() || (rotationKnown && packet.yaw() == lastYaw && packet.pitch() == lastPitch);
        if (packet.hasRotation()) {
            rotationKnown = true;
            lastYaw = packet.yaw();
            lastPitch = packet.pitch();
        }
        double threshold = player.getMovementThreshold();
        if (packet.hasPosition()
                && repeatsRotation
                && sent.ticksWithoutPositionBeforeSent() < POSITION_AT_LEAST_EVERY_N_TICKS
                && sent.sentDistanceSquared() <= threshold * threshold) {
            hit(sent.clientTicks());
        }
    }

    private void hit(long tick) {
        hitTicks[next] = tick;
        next = (next + 1) % BURST;
        if (hits < BURST) hits++;
        long span = tick - hitTicks[next];
        if (hits == BURST && span < WINDOW_TICKS) {
            hits = 0;
            flag(V.write(verbose()).uint((int) span));
        }
    }
}
