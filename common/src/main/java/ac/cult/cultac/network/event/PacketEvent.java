package ac.cult.cultac.network.event;

import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.protocol.ConnectionLifecycle;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.Opaque;
import java.util.Objects;

public abstract class PacketEvent<R> {
    private User user;
    private ConnectionPhase phase;
    private PacketType<R> type;
    private R original;
    private long timestamp = System.currentTimeMillis();
    private R packet;
    private boolean cancelled;
    private boolean cancelledFinally;
    private boolean replacedFinally;

    protected PacketEvent(User user, ConnectionPhase phase, PacketType<R> type, R packet) {
        this.user = user;
        this.phase = Objects.requireNonNull(phase);
        this.type = Objects.requireNonNull(type);
        this.original = this.packet = type.recordClass().cast(Objects.requireNonNull(packet));
    }

    /** Gives this event the state a new event of {@code packet} has. */
    final void restartEvent(User user, ConnectionPhase phase, PacketType<R> type, R packet) {
        timestamp = System.currentTimeMillis();
        this.user = user;
        this.phase = Objects.requireNonNull(phase);
        this.type = Objects.requireNonNull(type);
        this.original = this.packet = type.recordClass().cast(Objects.requireNonNull(packet));
        cancelled = false;
        cancelledFinally = false;
        replacedFinally = false;
    }

    /** Drops the user and packets of an event nothing dispatches or holds any more, until it is restarted. */
    final void releaseEvent() {
        user = null;
        original = packet = null;
    }

    public User getUser() {
        return user;
    }

    public PlatformPlayer getPlayer() {
        return user == null ? null : user.getPlayer();
    }

    public ConnectionPhase getPhase() {
        return phase;
    }

    public PacketType<R> getPacketType() {
        return type;
    }

    public R getPacket() {
        return packet;
    }

    public R getOriginalPacket() {
        return original;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public boolean isCancelled() {
        return cancelled;
    }

    /** Whether a handler cancelled or replaced the packet for good. */
    public boolean isFinal() {
        return cancelledFinally || replacedFinally;
    }

    public boolean isReplaced() {
        return packet != original;
    }

    public void setCancelled(boolean cancelled) {
        if (cancelled) requireCancellable();
        this.cancelled = cancelled || cancelledFinally;
    }

    /** Cancels for good: no later handler and no failed dispatch can forward the packet. */
    public void cancelFinally() {
        requireCancellable();
        cancelled = cancelledFinally = true;
    }

    public void replace(R replacement) {
        requireEditable();
        if (!type.writable()) throw new IllegalArgumentException("Read-only packet family: " + type);
        R checked = type.recordClass().cast(Objects.requireNonNull(replacement));
        if (checked instanceof Opaque opaque && opaque.type() != type)
            throw new IllegalArgumentException("Different opaque family");
        packet = checked;
    }

    /** Replaces the packet for good: the codec never sends the original in its place, unless the dispatch fails. */
    public void replaceFinally(R replacement) {
        replace(replacement);
        replacedFinally = true;
    }

    /** The play login gives the client its level; without it the client could never be sent CultAC's packets again. */
    private void requireCancellable() {
        requireEditable();
        if (type == ClientboundPackets.LOGIN)
            throw new IllegalStateException("The play login cannot be cancelled: " + type);
    }

    private void requireEditable() {
        if (ConnectionLifecycle.handles(type))
            throw new IllegalStateException("Protocol-switch packet cannot be cancelled or replaced: " + type);
    }
    /** Packet callback failures retain the original bytes. */
    public void discardChanges() {
        packet = original;
        cancelled = cancelledFinally;
        replacedFinally = false;
    }
}
