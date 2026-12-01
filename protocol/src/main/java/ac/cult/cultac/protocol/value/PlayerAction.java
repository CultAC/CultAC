/*
 * Action mapping adapted from PacketEvents DiggingAction,
 * revision 5da85d7ad888f69732e0726aad8dde8f0e0ef4c1.
 * Copyright (C) 2022 retrooper and contributors; GPL-3.0-or-later.
 * https://github.com/retrooper/packetevents
 */
package ac.cult.cultac.protocol.value;

import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.UnsupportedOnVersionException;

/** Action names in 26.3 wire order, then the action 26.4 added, which its wire places before the offhand swap. */
public enum PlayerAction {
    START_DESTROY_BLOCK,
    CHANGE_DESTROY_DIRECTION,
    ABORT_DESTROY_BLOCK,
    STOP_DESTROY_BLOCK,
    DROP_ALL_ITEMS,
    DROP_ITEM,
    RELEASE_USE_ITEM,
    SWAP_ITEM_WITH_OFFHAND,
    STAB,
    CANCEL_USE_ITEM;

    private static final PlayerAction[] VALUES = values();
    /** ServerboundPlayerActionPacket.Action from 26.4: CANCEL_USE_ITEM is 7, the offhand swap 8 and STAB 9. */
    private static final PlayerAction[] WIRE_26_4 = {
        START_DESTROY_BLOCK,
        CHANGE_DESTROY_DIRECTION,
        ABORT_DESTROY_BLOCK,
        STOP_DESTROY_BLOCK,
        DROP_ALL_ITEMS,
        DROP_ITEM,
        RELEASE_USE_ITEM,
        CANCEL_USE_ITEM,
        SWAP_ITEM_WITH_OFFHAND,
        STAB
    };

    /** The action {@code version} sends as {@code id}; null when it has none. */
    public static PlayerAction fromWire(ProtocolVersion version, int id) {
        if (id < 0) return null;
        if (version.atLeast(ProtocolVersion.V26_4)) return id < WIRE_26_4.length ? WIRE_26_4[id] : null;
        if (version.atLeast(ProtocolVersion.V26_3)) return id <= STAB.ordinal() ? VALUES[id] : null;
        // Before 26.3 the wire has no CHANGE_DESTROY_DIRECTION, and before 1.21.11 no STAB.
        int last =
                version.atLeast(ProtocolVersion.V1_21_11) ? STAB.ordinal() - 1 : SWAP_ITEM_WITH_OFFHAND.ordinal() - 1;
        if (id > last) return null;
        return VALUES[id == 0 ? 0 : id + 1];
    }

    /**
     * Whether the server's handling always ends the player's item use: LivingEntity#releaseUsingItem, and
     * Player#cancelUsingItem, which stops the use without releasing it.
     */
    public boolean endsItemUse() {
        return this == RELEASE_USE_ITEM || this == CANCEL_USE_ITEM;
    }

    /** Also preserves native action IDs in stored check verbose data. */
    public int wireId(ProtocolVersion version) {
        if (this == CHANGE_DESTROY_DIRECTION && !version.atLeast(ProtocolVersion.V26_3)
                || this == STAB && !version.atLeast(ProtocolVersion.V1_21_11)
                || this == CANCEL_USE_ITEM && !version.atLeast(ProtocolVersion.V26_4)) {
            throw new UnsupportedOnVersionException(this + " is unavailable on " + version);
        }
        if (version.atLeast(ProtocolVersion.V26_4))
            return switch (this) {
                case CANCEL_USE_ITEM -> 7;
                case SWAP_ITEM_WITH_OFFHAND -> 8;
                case STAB -> 9;
                default -> ordinal();
            };
        return version.atLeast(ProtocolVersion.V26_3) || this == START_DESTROY_BLOCK ? ordinal() : ordinal() - 1;
    }
}
