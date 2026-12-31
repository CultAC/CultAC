package ac.cult.cultac.player;

import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;

/**
 * The TransactionOrder verbose for a pong that skips written pings, as one line of {@code key=value} fields:
 * <ul>
 *   <li>{@code skipped}: how many written pings the pong skips.
 *   <li>{@code in}, {@code out}: the connection's serverbound and clientbound phase when the pong arrives.
 *   <li>{@code start_sent_ms}, {@code start_ack_ms}, {@code finish_sent_ms}, {@code finish_ack_ms}: ms since the
 *       connection last sent START_CONFIGURATION, received CONFIGURATION_ACKNOWLEDGED, sent FINISH_CONFIGURATION and
 *       received the client's FINISH_CONFIGURATION; {@code -} when it never has.
 *   <li>{@code pong} for the answered ping, {@code s0} to {@code s2} for the oldest skipped ones:
 *       {@code kind,phase,ageMs,order}. {@code kind} is the ping's provenance kind, {@code phase} the clientbound phase
 *       it was written in, {@code ageMs} the ms since it was written, and {@code order} has one letter for each of
 *       those four terminals in that order ({@code S A F K}): upper case when the ping was written after the last
 *       one, lower case when before, {@code -} when there was none.
 * </ul>
 */
final class SkippedPings {
    private static final int LISTED = 3;
    private static final PacketType<?>[] TERMINALS = {
        ClientboundPackets.START_CONFIGURATION,
        ServerboundPackets.CONFIGURATION_ACKNOWLEDGED,
        ClientboundPackets.FINISH_CONFIGURATION,
        ServerboundPackets.FINISH_CONFIGURATION
    };
    private static final String[] TERMINAL_KEYS = {"start_sent_ms", "start_ack_ms", "finish_sent_ms", "finish_ack_ms"};
    private static final char[] TERMINAL_LETTERS = {'S', 'A', 'F', 'K'};

    private SkippedPings() {}

    /** Describes the pings ahead of the entry of sequence {@code answered}, which must not be the oldest. */
    static String describe(WrittenPings pings, int answered, CultConnection connection, long now) {
        long[] terminals = new long[TERMINALS.length];
        for (int i = 0; i < TERMINALS.length; i++) terminals[i] = connection.configurationTerminalNanos(TERMINALS[i]);
        int skipped = pings.before(answered);
        StringBuilder text = new StringBuilder(256)
                .append("skipped=")
                .append(skipped)
                .append(" in=")
                .append(connection.phase(PacketDirection.SERVERBOUND))
                .append(" out=")
                .append(connection.phase(PacketDirection.CLIENTBOUND));
        for (int i = 0; i < TERMINALS.length; i++) {
            text.append(' ').append(TERMINAL_KEYS[i]).append('=');
            if (terminals[i] == 0) text.append('-');
            else text.append(millis(now - terminals[i]));
        }
        ping(text.append(" pong="), pings, answered, terminals, now);
        for (int i = 0; i < Math.min(skipped, LISTED); i++) {
            ping(text.append(" s").append(i).append('='), pings, pings.sequenceAt(i), terminals, now);
        }
        return text.toString();
    }

    private static void ping(StringBuilder text, WrittenPings pings, int sequence, long[] terminals, long now) {
        long sentAt = pings.sentAtOf(sequence);
        text.append(kind(pings.kindOf(sequence)))
                .append(',')
                .append(pings.phaseOf(sequence))
                .append(',')
                .append(millis(now - sentAt))
                .append(',');
        for (int i = 0; i < terminals.length; i++) {
            if (terminals[i] == 0) text.append('-');
            else if (sentAt > terminals[i]) text.append(TERMINAL_LETTERS[i]);
            else text.append(Character.toLowerCase(TERMINAL_LETTERS[i]));
        }
    }

    private static String kind(int kind) {
        return switch (kind) {
            case CultPlayer.PING_END_OF_TICK -> "end_of_tick";
            case CultPlayer.PING_TRAILING -> "trailing";
            case CultPlayer.PING_LEADING -> "leading";
            default -> "kind" + kind;
        };
    }

    private static long millis(long nanos) {
        return nanos / 1_000_000L;
    }
}
