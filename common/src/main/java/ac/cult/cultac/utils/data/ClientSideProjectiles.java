package ac.cult.cultac.utils.data;

import java.util.ArrayList;
import java.util.List;

/**
 * Wind charges and ender pearls a client shows for its own throw beside the server's projectile, under an id the
 * server never sends.
 *
 * <p>WindChargeItem#use and EnderpearlItem#use spawn the projectile only on a ServerLevel, so the server's projectile
 * for a throw reaches the client in a ClientboundAddEntityPacket whose data is its owner, the thrower
 * (Projectile#getAddEntityPacket). The server spawns it while it handles the use and acknowledges the use afterwards
 * from ServerGamePacketListenerImpl#tick: that spawn precedes the use's ClientboundBlockChangedAckPacket.
 *
 * <p>Each throw may show one projectile, from the use until the client handles the server's acknowledgement of it
 * when the server spawned none for it. A throw the server spawned a projectile for shows one until shortly after the
 * client handles the acknowledgement of the use, and never past the client's handling of that projectile's removal or
 * of a new level.
 */
public final class ClientSideProjectiles {
    /** Throws beyond this many are forgotten oldest first. */
    static final int MAX_THROWS = 8;

    /** Client tick ends after the client handles the acknowledgement that end a spawned throw's shown projectile. */
    static final int TICK_ENDS_AFTER_ANSWER = 2;

    private static final long UNANSWERED = -1;

    private static final class Throw {
        final int sequence;
        boolean answerSent;
        boolean hasProjectile;
        int projectileId;
        long answeredAtTick = UNANSWERED;
        boolean bound;
        int entityId;

        Throw(int sequence) {
            this.sequence = sequence;
        }

        boolean endedBy(long clientTick) {
            return answeredAtTick != UNANSWERED && clientTick - answeredAtTick >= TICK_ENDS_AFTER_ANSWER;
        }
    }

    private final List<Throw> throwsShown = new ArrayList<>(MAX_THROWS);

    /**
     * The client used a wind charge or an ender pearl with block prediction {@code sequence}. A sequence at or below a
     * held one belongs to a newer client level, whose acknowledgements never answer the older uses.
     */
    public void thrown(int sequence) {
        throwsShown.removeIf(shown -> shown.sequence >= sequence);
        if (throwsShown.size() >= MAX_THROWS) throwsShown.remove(0);
        throwsShown.add(new Throw(sequence));
    }

    /**
     * The server sent the player's own wind charge or ender pearl {@code entityId}: it belongs to the oldest throw whose
     * answer was not sent and that has no projectile yet.
     */
    public void projectileSent(int entityId) {
        for (Throw shown : throwsShown) {
            if (shown.answerSent || shown.hasProjectile) continue;
            shown.hasProjectile = true;
            shown.projectileId = entityId;
            return;
        }
    }

    /** The server sent its acknowledgement of every block prediction up to {@code sequence}. */
    public void serverAnswerSent(int sequence) {
        for (Throw shown : throwsShown) {
            if (shown.sequence <= sequence) shown.answerSent = true;
        }
    }

    /**
     * The client handled the server's acknowledgement of every block prediction up to {@code sequence} in the client
     * tick {@code clientTick} counts.
     */
    public void serverAnswered(int sequence, long clientTick) {
        throwsShown.removeIf(shown -> shown.sequence <= sequence && !shown.hasProjectile);
        for (Throw shown : throwsShown) {
            if (shown.sequence <= sequence && shown.answeredAtTick == UNANSWERED) shown.answeredAtTick = clientTick;
        }
    }

    /** The client handled the removal of {@code entityIds}. */
    public void removalHandled(List<Integer> entityIds) {
        throwsShown.removeIf(shown -> shown.hasProjectile && entityIds.contains(shown.projectileId));
    }

    /** The client handled a new level, which holds none of its earlier projectiles. */
    public void clearLevel() {
        throwsShown.clear();
    }

    /**
     * Whether {@code entityId} can be a projectile the client shows, in the client tick {@code clientTick} counts, for
     * one of its throws: the id it already targeted for that throw, or any id at the newest throw whose shown
     * projectile it has not targeted.
     */
    public boolean isShownProjectile(int entityId, long clientTick) {
        throwsShown.removeIf(shown -> shown.endedBy(clientTick));
        for (Throw shown : throwsShown) {
            if (shown.bound && shown.entityId == entityId) return true;
        }
        for (int i = throwsShown.size() - 1; i >= 0; i--) {
            Throw shown = throwsShown.get(i);
            if (shown.bound) continue;
            shown.bound = true;
            shown.entityId = entityId;
            return true;
        }
        return false;
    }
}
