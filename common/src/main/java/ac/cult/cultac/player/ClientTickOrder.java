package ac.cult.cultac.player;

import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ServerboundPackets;

/** Where each serverbound play packet falls among the client's tick ends. On the owner. */
public final class ClientTickOrder {
    private PacketType<?> previous;
    private PacketType<?> current;
    // No packet but set_carried_item has followed the last client_tick_end
    private boolean afterTickEnd;
    private boolean firstAfterTickEnd;

    /** A serverbound play packet the client sent, before any handler reads it. */
    public void received(PacketType<?> type) {
        // ClientCommonPacketListenerImpl#handleKeepAlive and ClientPacketListener#handleChunkBatchFinished answer on
        // the network thread, between any two packets of the client's main thread
        if (type == ServerboundPackets.KEEP_ALIVE || type == ServerboundPackets.CHUNK_BATCH_RECEIVED) return;
        previous = current;
        current = type;
        // MultiPlayerGameMode#ensureHasSentCarriedItem may send it ahead of the packet it precedes
        if (type == ServerboundPackets.SET_CARRIED_ITEM) {
            firstAfterTickEnd = false;
            return;
        }
        firstAfterTickEnd = afterTickEnd;
        afterTickEnd = type == ServerboundPackets.CLIENT_TICK_END;
    }

    /** The connection left play. */
    public void reset() {
        previous = null;
        current = null;
        afterTickEnd = false;
        firstAfterTickEnd = false;
    }

    /** Whether the packet being handled is the first since a client_tick_end, set_carried_item aside. */
    public boolean firstAfterTickEnd() {
        return firstAfterTickEnd;
    }

    /** The type of the packet the client's main thread sent before the one being handled, or null. */
    public PacketType<?> previous() {
        return previous;
    }
}
