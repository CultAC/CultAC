package ac.cult.cultac.utils.data;

import java.util.ArrayList;
import java.util.List;

/**
 * End crystals a client shows on its own placement before the server's crystal reaches it, under ids of the
 * client's own. Entity#ENTITY_COUNTER counts up from 0, so an id below 0 is not one of that counter.
 *
 * <p>Each use_item_on of an end crystal on obsidian or bedrock with air above (EndCrystalItem#useOn) may show one
 * crystal until the client handles the server's ClientboundBlockChangedAckPacket for that use: the server spawns its
 * crystal during the level tick and sends the acknowledgement afterwards, from ServerGamePacketListenerImpl#tick. No
 * server packet removes the client's own crystal, so it stays a target for a fixed number of client ticks after the
 * client handles that acknowledgement, then expires.
 *
 * <p>Entity#ENTITY_COUNTER numbers every entity the client constructs, ClientPacketListener#handleAddEntity's included,
 * so a crystal shown on a later placement has an id above an earlier one's by more than the server spawns the client
 * handled between the two placements.
 */
public final class ClientSideCrystals {
    /** Placements kept; more than this many are forgotten oldest first. */
    static final int MAX_PENDING = 8;

    /** Client ticks, after the one in which the client handles a placement's answer, that its crystal stays shown. */
    public static final int TICKS_AFTER_ANSWER = 9;

    private static final int UNBOUND = 0;
    private static final int UNANSWERED = Integer.MIN_VALUE;

    private static final class Placement {
        final int sequence;
        final long order;
        final long constructedBefore;
        int entityId = UNBOUND;
        int answeredAtTick = UNANSWERED;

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
    private int clientTick;
    private boolean ticksCounted;

    /**
     * The client ended a tick with ServerboundClientTickEndPacket, which Minecraft#tick sends from 1.21.2. Until the
     * first one the client's ticks are not counted, and a placement's crystal ends with its answer.
     */
    public void clientTickEnded() {
        clientTick++;
        ticksCounted = true;
    }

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

    /**
     * The client handled the server's acknowledgement of every block prediction up to {@code sequence}, in the
     * current client tick. Without counted ticks those placements end at once.
     */
    public void serverAnswered(int sequence) {
        if (!ticksCounted) {
            pending.removeIf(placement -> placement.sequence <= sequence);
            return;
        }
        for (Placement placement : pending) {
            if (placement.sequence <= sequence && placement.answeredAtTick == UNANSWERED) {
                placement.answeredAtTick = clientTick;
            }
        }
    }

    /**
     * Whether {@code entityId}, targeted in the current client tick, can be a crystal the client shows for one of its
     * placements. A placement has one id, and Entity#ENTITY_COUNTER orders the ids above 0.
     */
    public boolean isShownCrystal(int entityId) {
        pending.removeIf(placement -> placement.answeredAtTick != UNANSWERED
                && (long) clientTick - placement.answeredAtTick > TICKS_AFTER_ANSWER);
        if (entityId == UNBOUND) return false;
        for (Placement placement : pending) {
            if (placement.entityId == entityId) return true;
        }
        return claim(entityId, false) || claim(entityId, true);
    }

    /**
     * Binds {@code entityId} to the first unclaimed placement the counter reaches: oldest first among those awaiting
     * the server's answer, newest first among answered ones. An id claimed after the answer, or one below 0, never
     * moves the counter bound later placements are measured from.
     */
    private boolean claim(int entityId, boolean answered) {
        for (int i = 0; i < pending.size(); i++) {
            Placement placement = pending.get(answered ? pending.size() - 1 - i : i);
            if (placement.entityId != UNBOUND
                    || (placement.answeredAtTick != UNANSWERED) != answered
                    || !counterReaches(placement, entityId)) {
                continue;
            }
            placement.entityId = entityId;
            if (!answered && entityId > UNBOUND && placement.order > highestOrder) {
                highestId = entityId;
                highestOrder = placement.order;
                highestConstructedBefore = placement.constructedBefore;
            }
            return true;
        }
        return false;
    }

    private boolean counterReaches(Placement placement, int entityId) {
        if (entityId < UNBOUND || highestOrder < 0) return true;
        if (placement.order > highestOrder) {
            return (long) entityId - highestId > placement.constructedBefore - highestConstructedBefore;
        }
        return (long) highestId - entityId > highestConstructedBefore - placement.constructedBefore;
    }
}
