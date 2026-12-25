package ac.cult.cultac.checks.type;

/**
 * Told when a timer rejects a packet that ends a client tick's actions: the movement LocalPlayer#sendPosition sent,
 * in its place in the packet order, or the tick's ServerboundClientTickEndPacket. The client still sent those
 * packets after the tick's actions, so per-tick state their receive handlers end ends here too. The rejected packet
 * itself never reaches the listener: nothing it carries is trusted.
 */
public interface RejectedTickListener extends CheckListener {
    void onRejectedTickMovement();

    /** {@link #onRejectedTickMovement} with whether the movement carried a position, the one thing passed on of it. */
    default void onRejectedTickMovement(boolean hasPosition) {
        onRejectedTickMovement();
    }

    /** A tick end ends per-tick state only when no movement arrived this client tick. */
    default void onRejectedTickEnd(boolean movementArrived) {
        if (!movementArrived) onRejectedTickMovement();
    }
}
