package ac.cult.cultac.utils.data;

import java.util.ArrayList;
import java.util.List;

/**
 * End crystals a client shows on its own placement before the server's crystal reaches it, under ids its own
 * Entity#ENTITY_COUNTER gives them.
 *
 * <p>Each use_item_on of an end crystal on obsidian or bedrock with air above (EndCrystalItem#useOn) may show one
 * crystal until the client handles the server's ClientboundBlockChangedAckPacket for that use: the server spawns its
 * crystal during the level tick and sends the acknowledgement afterwards, from ServerGamePacketListenerImpl#tick.
 *
 * <p>Entity#ENTITY_COUNTER numbers every entity the client constructs, ClientPacketListener#handleAddEntity's included,
 * so a crystal shown on a later placement has an id above an earlier one's by more than the server spawns the client
 * handled between the two placements.
 */
public final class ClientSideCrystals {
    /** Placements awaiting the server's answer; more than this many are forgotten oldest first. */
    static final int MAX_PENDING = 8;

    private static final int UNBOUND = 0;

    private static final class Placement {
        final int sequence;
        final long order;
        final long constructedBefore;
        int entityId = UNBOUND;

        Placement(int sequence, long order, long constructedBefore) {
            this.sequence = sequence;
            this.order = order;
            this.constructedBefore = constructedBefore;
        }
    }

    private final List<Placement> pending = new ArrayList<>(MAX_PENDING);
    private long placements;
    private long constructed;
    private int highestId = UNBOUND;
    private long highestOrder = -1;
    private long highestConstructedBefore;

    /** The client handled a server spawn, constructing one entity. */
    public void entityConstructed() {
        constructed++;
    }

    /**
     * The client used an end crystal on a crystal base with block prediction {@code sequence}. A sequence at or
     * below a pending one belongs to a newer client level, whose acknowledgements never answer the older uses.
     */
    public void placed(int sequence) {
        pending.removeIf(placement -> placement.sequence >= sequence);
        if (pending.size() >= MAX_PENDING) pending.remove(0);
        pending.add(new Placement(sequence, placements++, constructed));
    }

    /** The client changed level, dropping every block prediction it had outstanding. */
    public void clear() {
        pending.clear();
    }

    /** The client handled the server's acknowledgement of every block prediction up to {@code sequence}. */
    public void serverAnswered(int sequence) {
        pending.removeIf(placement -> placement.sequence <= sequence);
    }

    /**
     * Whether {@code entityId} can be a crystal the client shows for one of its pending placements: the id it already
     * targeted for that placement, or an id Entity#ENTITY_COUNTER can have given at an unclaimed placement.
     */
    public boolean isShownCrystal(int entityId) {
        if (entityId <= UNBOUND) return false;
        for (Placement placement : pending) {
            if (placement.entityId == entityId) return true;
        }
        for (Placement placement : pending) {
            if (placement.entityId != UNBOUND || !counterReaches(placement, entityId)) continue;
            placement.entityId = entityId;
            if (placement.order > highestOrder) {
                highestId = entityId;
                highestOrder = placement.order;
                highestConstructedBefore = placement.constructedBefore;
            }
            return true;
        }
        return false;
    }

    private boolean counterReaches(Placement placement, int entityId) {
        if (highestOrder < 0) return true;
        if (placement.order > highestOrder) {
            return (long) entityId - highestId > placement.constructedBefore - highestConstructedBefore;
        }
        return (long) highestId - entityId > highestConstructedBefore - placement.constructedBefore;
    }
}
