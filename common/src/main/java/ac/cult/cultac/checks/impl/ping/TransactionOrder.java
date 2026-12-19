package ac.cult.cultac.checks.impl.ping;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.player.CultPlayer;
import org.jetbrains.annotations.Nullable;

/** Flags transaction responses that skip pending transactions. */
@CheckData(
        name = "TransactionOrder",
        stableKey = "cult.ping.invalid_transaction_order",
        description = "Sent transaction or ping responses in an invalid order")
public class TransactionOrder extends Check implements CheckListener {
    public TransactionOrder(CultPlayer player) {
        super(player);
    }

    /** {@code detail} names the skipped pings, as {@code SkippedPings#describe} writes it; null when none is known. */
    public void skipped(int skipped, @Nullable String detail) {
        if (skipped > 0) {
            flag(detail == null ? "skipped=" + skipped : detail);
        }
    }
}
