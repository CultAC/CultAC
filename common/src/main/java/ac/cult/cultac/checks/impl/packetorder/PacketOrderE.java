package ac.cult.cultac.checks.impl.packetorder;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.grim.grimac.api.storage.verbose.Verbose;

// OPEN_INVENTORY opens no screen until the server's mount_screen_open, so the actions Minecraft#handleKeybinds runs
// after LocalPlayer#sendOpenInventory still send the slot through MultiPlayerGameMode#ensureHasSentCarriedItem.
@CheckData(
        name = "PacketOrderE",
        stableKey = "cult.packetorder.slot_order",
        description = "Changed held item slot during another conflicting action",
        experimental = true)
public class PacketOrderE extends Check implements PostPredictionListener {
    private static final Verbose V = Verbose.of("attacking={bool}, rightClicking={bool}, releasing={bool}"
            + ", sneaking={bool}, sprinting={bool}, bed={bool}, gliding={bool}, mountJumping={bool}");

    private static final int ATTACKING = 1 << 0;
    private static final int RIGHT_CLICKING = 1 << 1;
    private static final int RELEASING = 1 << 3;
    private static final int SNEAKING = 1 << 4;
    private static final int SPRINTING = 1 << 5;
    private static final int LEAVING_BED = 1 << 6;
    private static final int GLIDING = 1 << 7;
    private static final int MOUNT_JUMPING = 1 << 8;

    public PacketOrderE(final CultPlayer player) {
        super(player);
    }

    private boolean setback;

    @Override
    protected void onResume() {
        setback = false;
    }

    /** Expands the flag bitmask into the template's individual bool fields. */
    private Verbose.Writer write(int flags) {
        return V.write(verbose())
                .bool(has(flags, ATTACKING))
                .bool(has(flags, RIGHT_CLICKING))
                .bool(has(flags, RELEASING))
                .bool(has(flags, SNEAKING))
                .bool(has(flags, SPRINTING))
                .bool(has(flags, LEAVING_BED))
                .bool(has(flags, GLIDING))
                .bool(has(flags, MOUNT_JUMPING));
    }

    @CultPacketHandler
    public void onSetCarriedItem(
            PacketReceiveEvent<ServerboundSetCarriedItem> event, CultPlayer player, ServerboundSetCarriedItem packet) {
        int currentFlags = currentFlags();
        if (currentFlags != 0) {
            if (flag(write(currentFlags))) {
                if (player.packetOrderProcessor.isUsing()) {
                    setback = true;
                }
            }
        }
    }

    @Override
    public void onPredictionComplete(PredictionComplete predictionComplete) {
        if (setback) {
            setback = false;
            setbackIfAboveSetbackVL();
        }
    }

    private int currentFlags() {
        int flags = 0;
        if (player.packetOrderProcessor.isAttackingOrStabbing()) flags |= ATTACKING;
        if (player.packetOrderProcessor.isRightClicking()) flags |= RIGHT_CLICKING;
        if (player.packetOrderProcessor.isReleasing()) flags |= RELEASING;
        if (player.packetOrderProcessor.isSneaking()) flags |= SNEAKING;
        if (player.packetOrderProcessor.isSprinting()) flags |= SPRINTING;
        if (player.packetOrderProcessor.isLeavingBed()) flags |= LEAVING_BED;
        if (player.packetOrderProcessor.isStartingToGlide()) flags |= GLIDING;
        if (player.packetOrderProcessor.isJumpingWithMount()) flags |= MOUNT_JUMPING;
        return flags;
    }

    private static boolean has(int flags, int flag) {
        return (flags & flag) != 0;
    }
}
