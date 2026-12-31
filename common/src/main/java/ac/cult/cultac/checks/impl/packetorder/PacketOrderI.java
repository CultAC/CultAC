package ac.cult.cultac.checks.impl.packetorder;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.Feeds;
import ac.cult.cultac.checks.impl.crystal.CrystalD;
import ac.cult.cultac.checks.impl.crystal.EndCrystals;
import ac.cult.cultac.checks.type.PostPredictionListener;
import ac.cult.cultac.checks.type.RejectedTickListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSpectatorAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.nmsutil.BlockBreakSpeed;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.storage.verbose.Verbose;
import org.jetbrains.annotations.NotNull;

@Feeds(CrystalD.class)
@CheckData(
        name = "PacketOrderI",
        stableKey = "cult.packetorder.input_tick_order",
        description = "Sent combat, use, release, or digging packets in an invalid tick order",
        experimental = true)
public class PacketOrderI extends Check implements PostPredictionListener, RejectedTickListener {
    private static final Verbose V = Verbose.of(
            "type={str}[, attacking={bool}][, rightClicking={bool}][, picking={bool}][, releasing={bool}], digging={bool}");

    static final int TYPE_INTERACT = 0;
    static final int TYPE_PLACE_USE = 1;
    static final int TYPE_RELEASE = 2;
    static final int TYPE_ATTACK = 3;

    public PacketOrderI(final CultPlayer player) {
        super(player);
    }

    private boolean exemptPlacingWhileDigging;

    private boolean setback;
    // for placing
    private boolean cancelledDigging;

    private BlockPos startedDiggingPos;
    private int startedDiggingState;
    private boolean digging;
    private boolean dugBeforeCrystalAttack;

    @Override
    protected void onResume() {
        setback = false;
        resetDiggingState();
    }

    static String typeName(int type) {
        return switch (type) {
            case TYPE_INTERACT -> "interact";
            case TYPE_PLACE_USE -> "place/use";
            case TYPE_RELEASE -> "release";
            case TYPE_ATTACK -> "attack";
            default -> "unknown";
        };
    }

    /**
     * Each per-field group is gated so only the fields relevant to the type
     * render: attacking for release; rightClicking/picking for release and
     * attack; releasing for everything but release; digging always.
     */
    private Verbose.Writer write(
            int type, boolean attacking, boolean rightClicking, boolean picking, boolean releasing, boolean digging) {
        boolean release = type == TYPE_RELEASE;
        boolean attack = type == TYPE_ATTACK;
        return V.write(verbose())
                .str(typeName(type))
                .bool(release)
                .bool(attacking)
                .bool(release || attack)
                .bool(rightClicking)
                .bool(release || attack)
                .bool(picking)
                .bool(!release)
                .bool(releasing)
                .bool(digging);
    }

    @CultPacketHandler
    public void onInteract(
            PacketReceiveEvent<ServerboundInteract> event, CultPlayer player, ServerboundInteract packet) {
        if (packet.action() == InteractAction.ATTACK) {
            onAttack(event, player);
        } else if (player.packetOrderProcessor.isReleasing() || player.packetOrderProcessor.isDigging()) {
            boolean releasing = player.packetOrderProcessor.isReleasing();
            boolean digging = player.packetOrderProcessor.isDigging();
            if (flag(write(TYPE_INTERACT, false, false, false, releasing, digging)) && shouldModifyPackets()) {
                event.setCancelled(true);
                player.onPacketCancel();
            }
        }

        resetOnCameraSwitch(player);
    }

    @CultPacketHandler
    public void onUseItemOn(
            PacketReceiveEvent<ServerboundUseItemOn> event, CultPlayer player, ServerboundUseItemOn packet) {
        onPlaceUse(event, player);
    }

    @CultPacketHandler
    public void onUseItem(PacketReceiveEvent<ServerboundUseItem> event, CultPlayer player, ServerboundUseItem packet) {
        onPlaceUse(event, player);
    }

    private void onPlaceUse(PacketReceiveEvent event, CultPlayer player) {
        digging |= cancelledDigging;

        if (startedDiggingPos != null && !digging) {
            // Check this here because we don't know for certain what slot they were using until now.
            // This is because the client doesn't notify the server when changing slots with the number keys,
            // and that the client doesn't sync the hotbar slot when starting to dig.
            // The client does sync on placing and using though, so this is safe.
            double damage = BlockBreakSpeed.getBlockDamage(player, startedDiggingState);
            if (damage < 1 && (damage > 0 || player.gamemode != GameMode.CREATIVE)) {
                digging = true;
            }
        }

        if (player.packetOrderProcessor.isReleasing() || digging) {
            boolean releasing = player.packetOrderProcessor.isReleasing();
            if (!releasing && !dugBeforeCrystalAttack && EndCrystals.attackedThisTick(player)) {
                player.checkManager.getCheck(CrystalD.class).onUseWhileDigging(event);
            } else if (flag(write(TYPE_PLACE_USE, false, false, false, releasing, digging))
                    && shouldModifyPackets()) {
                event.setCancelled(true);
                player.onPacketCancel();
            }
        }

        resetOnCameraSwitch(player);
    }

    @CultPacketHandler
    public void onSpectatorAction(
            PacketReceiveEvent<ServerboundSpectatorAction> event,
            CultPlayer player,
            ServerboundSpectatorAction packet) {
        onAttack(event, player);
        resetOnCameraSwitch(player);
    }

    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        switch (packet.action()) {
            case STAB -> onAttack(event, player);
            // Minecraft#handleKeybinds releases a use before the tick's attack, use, pick or dig. From 26.4
            // Minecraft#pauseGame cancels one as input is polled or after the frame's ticks, outside Minecraft#tick.
            case RELEASE_USE_ITEM, CANCEL_USE_ITEM -> {
                if (player.packetOrderProcessor.isAttackingOrStabbing()
                        || player.packetOrderProcessor.isRightClicking()
                        || player.packetOrderProcessor.isPicking()
                        || player.packetOrderProcessor.isDigging()) {
                    boolean attacking = player.packetOrderProcessor.isAttackingOrStabbing();
                    boolean rightClicking = player.packetOrderProcessor.isRightClicking();
                    boolean picking = player.packetOrderProcessor.isPicking();
                    boolean digging = player.packetOrderProcessor.isDigging();
                    if (flag(write(TYPE_RELEASE, attacking, rightClicking, picking, false, digging))) {
                        setback = true;
                    }
                }
            }

            case START_DESTROY_BLOCK -> {
                noteDig(player);
                if (shouldCheckPlacingWhileDigging()) {
                    cancelledDigging = false; // we don't care about any cancels before this
                    startedDiggingPos = packet.position();
                    startedDiggingState = player.packetStateData.startDestroyBlockState;
                }
            }

            case ABORT_DESTROY_BLOCK -> {
                if (!player.packetOrderProcessor.isTeleportAbort()) {
                    noteDig(player);
                    cancelledDigging = shouldCheckPlacingWhileDigging();
                }
            }

            case STOP_DESTROY_BLOCK -> {
                noteDig(player);
                digging = shouldCheckPlacingWhileDigging();
            }
            default -> {}
        }

        resetOnCameraSwitch(player);
    }

    // isTickPacket: movement packets reset unless they answered a teleport
    @CultPacketHandler
    public void onMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        if (!player.cameraEntity.isSelf() || !event.answersTeleport()) {
            resetDiggingState();
        }
    }

    @Override
    public void onRejectedTickMovement() {
        resetDiggingState();
    }

    // isTickPacket: tick end resets for 1.21.2+ clients when no movement arrived this client tick
    @CultPacketHandler("serverbound.client_tick_end")
    public void onClientTickEnd(PacketReceiveEvent<Opaque> event, CultPlayer player, Opaque packet) {
        if (!player.cameraEntity.isSelf() || !player.packetStateData.receivedMovementThisClientTick) {
            resetDiggingState();
        }
    }

    private void resetOnCameraSwitch(CultPlayer player) {
        if (!player.cameraEntity.isSelf()) {
            resetDiggingState();
        }
    }

    private void noteDig(CultPlayer player) {
        dugBeforeCrystalAttack |= !EndCrystals.attackedThisTick(player);
    }

    private void resetDiggingState() {
        cancelledDigging = digging = dugBeforeCrystalAttack = false;
        startedDiggingPos = null;
        startedDiggingState = 0;
    }

    private boolean shouldCheckPlacingWhileDigging() {
        return !exemptPlacingWhileDigging;
    }

    @Override
    public void onPredictionComplete(PredictionComplete predictionComplete) {
        if (setback) {
            setbackIfAboveSetbackVL();
            setback = false;
        }
    }

    private void onAttack(PacketReceiveEvent event, CultPlayer player) {
        if (player.packetOrderProcessor.isRightClicking()
                || player.packetOrderProcessor.isPicking()
                || player.packetOrderProcessor.isReleasing()
                || player.packetOrderProcessor.isDigging()) {
            boolean rightClicking = player.packetOrderProcessor.isRightClicking();
            boolean picking = player.packetOrderProcessor.isPicking();
            boolean releasing = player.packetOrderProcessor.isReleasing();
            boolean digging = player.packetOrderProcessor.isDigging();
            if (flag(write(TYPE_ATTACK, false, rightClicking, picking, releasing, digging)) && shouldModifyPackets()) {
                event.setCancelled(true);
                player.onPacketCancel();
            }
        }
    }

    @Override
    public void onReload(@NotNull ConfigManager config) {
        exemptPlacingWhileDigging = config.getBooleanElse(getConfigName() + ".exempt-placing-while-digging", false);
    }
}
