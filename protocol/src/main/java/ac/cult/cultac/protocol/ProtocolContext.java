package ac.cult.cultac.protocol;

import ac.cult.cultac.protocol.data.ProtocolData;
import java.util.Objects;

/** Immutable wire identity and the connection values supplied for this codec invocation. */
public final class ProtocolContext {
    private final PacketType<?> type;
    private final ProtocolData data;
    private final ConnectionPhase phase;
    private final String wireName;
    private final int commandInputLimit;
    private final int variant;
    private final CodecState state;
    private final int bindingIndex;
    private final ProtocolContext base;

    public ProtocolContext(
            PacketType<?> type,
            ProtocolData data,
            ConnectionPhase phase,
            String wireName,
            int commandInputLimit,
            int variant,
            CodecState state) {
        this(type, data, phase, wireName, commandInputLimit, variant, state, -1, null);
    }

    public ProtocolContext(
            PacketType<?> type,
            ProtocolData data,
            ConnectionPhase phase,
            String wireName,
            int commandInputLimit,
            int variant) {
        this(type, data, phase, wireName, commandInputLimit, variant, CodecState.EMPTY, -1, null);
    }

    ProtocolContext(
            PacketType<?> type,
            ProtocolData data,
            ConnectionPhase phase,
            String wireName,
            int commandInputLimit,
            int variant,
            int bindingIndex) {
        this(type, data, phase, wireName, commandInputLimit, variant, CodecState.EMPTY, bindingIndex, null);
    }

    private ProtocolContext(
            PacketType<?> type,
            ProtocolData data,
            ConnectionPhase phase,
            String wireName,
            int commandInputLimit,
            int variant,
            CodecState state,
            int bindingIndex,
            ProtocolContext base) {
        this.type = Objects.requireNonNull(type);
        this.data = Objects.requireNonNull(data);
        this.phase = Objects.requireNonNull(phase);
        this.wireName = Objects.requireNonNull(wireName);
        this.commandInputLimit = commandInputLimit;
        this.variant = variant;
        this.state = Objects.requireNonNull(state);
        this.bindingIndex = bindingIndex;
        this.base = base;
    }

    public PacketType<?> type() {
        return type;
    }

    public ProtocolData data() {
        return data;
    }

    public ConnectionPhase phase() {
        return phase;
    }

    public String wireName() {
        return wireName;
    }

    public int commandInputLimit() {
        return commandInputLimit;
    }

    public int variant() {
        return variant;
    }

    public CodecState state() {
        return state;
    }

    /** Dense index within the owning {@link ProtocolRuntime}, or -1 for standalone contexts. */
    public int bindingIndex() {
        return bindingIndex;
    }

    /** Base context this bound context was derived from via {@link #withState}, or null. */
    public ProtocolContext base() {
        return base;
    }

    public ProtocolContext withState(CodecState state) {
        return state == this.state
                ? this
                : new ProtocolContext(type, data, phase, wireName, commandInputLimit, variant, state, -1, this);
    }

    /** Whether this context is {@code base} carrying {@code state}, field for field. */
    public boolean binds(ProtocolContext base, CodecState state) {
        return this.state == state
                && type == base.type
                && data == base.data
                && phase == base.phase
                && wireName == base.wireName
                && commandInputLimit == base.commandInputLimit
                && variant == base.variant;
    }

    public PacketDirection direction() {
        return type.direction();
    }

    public ProtocolVersion version() {
        return data.version();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ProtocolContext that)) return false;
        return commandInputLimit == that.commandInputLimit
                && variant == that.variant
                && type.equals(that.type)
                && data.equals(that.data)
                && phase == that.phase
                && wireName.equals(that.wireName)
                && state.equals(that.state);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, data, phase, wireName, commandInputLimit, variant, state);
    }

    @Override
    public String toString() {
        return "ProtocolContext[type=" + type
                + ", data=" + data
                + ", phase=" + phase
                + ", wireName=" + wireName
                + ", commandInputLimit=" + commandInputLimit
                + ", variant=" + variant
                + ", state=" + state + "]";
    }
}
