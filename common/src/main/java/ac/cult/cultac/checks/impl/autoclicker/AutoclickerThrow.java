package ac.cult.cultac.checks.impl.autoclicker;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.CloudVerboseOnly;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsJ;
import ac.cult.cultac.checks.type.ClientTickEndListener;
import ac.cult.cultac.checks.type.RejectedTickListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPaddleBoat;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPong;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.grim.grimac.api.config.ConfigManager;
import java.util.Set;
import org.jetbrains.annotations.NotNull;

@CloudVerboseOnly
@CheckData(
        name = "AutoClickerThrow",
        configName = "AutoclickerThrow",
        stableKey = "cult.autoclicker.throw",
        description = "Threw items automatically",
        experimental = true)
public class AutoclickerThrow extends Check implements ClientTickEndListener, RejectedTickListener {
    // The items whose class implements ProjectileItem
    private static final Set<String> PROJECTILE_ITEMS = Set.of(
            "minecraft:arrow",
            "minecraft:spectral_arrow",
            "minecraft:tipped_arrow",
            "minecraft:snowball",
            "minecraft:egg",
            "minecraft:blue_egg",
            "minecraft:brown_egg",
            "minecraft:experience_bottle",
            "minecraft:fire_charge",
            "minecraft:wind_charge",
            "minecraft:firework_rocket",
            "minecraft:splash_potion",
            "minecraft:lingering_potion",
            "minecraft:trident");
    private static final int NONE = Integer.MIN_VALUE;

    private int gateTicks = 200;
    private int throwsToFlag = 1;
    private int spanTicks = 200;
    private int holdTicks = 4;
    private int vehicleTicks = 2;

    private int tick;
    // The rotation the client last sent
    private boolean rotationKnown;
    private float lastYaw;
    private float lastPitch;
    private int vehicleTick = NONE;
    // Counts the use_items the client sent
    private int uses;

    // A throw sent before the next tick's movement, which a pong or that movement's rotation places outside a tick
    private boolean pending;
    private boolean pendingFramed;
    private float pendingYaw;
    private float pendingPitch;
    private int pendingTick;
    private int pendingUse;
    private String pendingItem;
    // A packet of the client's input that a pong may place outside a tick
    private boolean pendingFrameInput;

    private int lastThrowTick = NONE;
    private int lastThrowUse;
    private int lastFrameInputTick = NONE;
    private int[] waiting = new int[gateTicks + 1];
    private int waitingStart;
    private int waitingSize;
    private int[] counted = new int[throwsToFlag];
    private int countedSize;
    private String lastItem;

    public AutoclickerThrow(CultPlayer player) {
        super(player);
    }

    @Override
    public void onReload(@NotNull ConfigManager config) {
        gateTicks = Math.max(1, config.getIntElse("cult.checks.autoclicker-throw.gate-ticks", 200));
        throwsToFlag = Math.max(1, config.getIntElse("cult.checks.autoclicker-throw.throws", 1));
        spanTicks = Math.max(1, config.getIntElse("cult.checks.autoclicker-throw.span-ticks", 200));
        holdTicks = Math.max(1, config.getIntElse("cult.checks.autoclicker-throw.hold-ticks", 4));
        vehicleTicks = Math.max(0, config.getIntElse("cult.checks.autoclicker-throw.vehicle-ticks", 2));
        waiting = new int[gateTicks + 1];
        waitingStart = 0;
        waitingSize = 0;
        counted = new int[throwsToFlag];
        countedSize = 0;
    }

    // The handlers missed the packets that place a pending throw in a tick or outside one
    @Override
    protected void onResume() {
        pending = false;
        pendingFrameInput = false;
        rotationKnown = false;
        waitingSize = 0;
        countedSize = 0;
        lastThrowTick = NONE;
        lastFrameInputTick = NONE;
        vehicleTick = NONE;
    }

    // Minecraft#tick sends every use_item from handleKeybinds, before the tick's movement and its
    // ServerboundClientTickEndPacket, and Minecraft#runTick answers pings before the frame's ticks
    private boolean readsClient() {
        ClientVersion version = player.getClientVersion();
        return !player.isBedrockMovement()
                && version.isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && version.isOlderThanOrEquals(ClientVersion.V_26_4_1)
                && player.user.getCultConnection().packets().observed().supports(ServerboundPackets.CLIENT_TICK_END);
    }

    @CultPacketHandler
    public void onUseItem(PacketReceiveEvent<ServerboundUseItem> event, CultPlayer player, ServerboundUseItem packet) {
        if (!readsClient()) return;
        uses++;
        if (!rotationKnown) return;
        boolean atLastRotation = BadPacketsJ.sameYaw(packet.yaw(), lastYaw) && packet.pitch() == lastPitch;
        if (!atLastRotation || !player.clientTickOrder.firstAfterTickEnd()) {
            pendingFrameInput = true;
            return;
        }
        String item = player.getInventory().getHandItem(packet.hand()).itemKey();
        if (!PROJECTILE_ITEMS.contains(item) || riding()) return;
        pending = true;
        pendingFramed = false;
        pendingYaw = packet.yaw();
        pendingPitch = packet.pitch();
        pendingTick = tick;
        pendingUse = uses;
        pendingItem = item;
    }

    @CultPacketHandler
    public void onUseItemOn(
            PacketReceiveEvent<ServerboundUseItemOn> event, CultPlayer player, ServerboundUseItemOn packet) {
        pendingFrameInput = true;
    }

    @CultPacketHandler
    public void onInteract(PacketReceiveEvent<ServerboundInteract> event, CultPlayer player, ServerboundInteract packet) {
        pendingFrameInput = true;
    }

    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        pendingFrameInput = true;
    }

    // MultiPlayerGameMode sends the swing of a use or an interaction right after it
    @CultPacketHandler
    public void onSwing(PacketReceiveEvent<ServerboundSwing> event, CultPlayer player, ServerboundSwing packet) {
        PacketType<?> previous = player.clientTickOrder.previous();
        if (previous != ServerboundPackets.USE_ITEM
                && previous != ServerboundPackets.USE_ITEM_ON
                && previous != ServerboundPackets.INTERACT) pendingFrameInput = true;
    }

    // ClientCommonPacketListenerImpl#handlePing answers from the packets Minecraft#runTick processes before a frame's
    // client ticks, so a packet a pong follows was sent outside a tick
    @CultPacketHandler
    public void onPong(PacketReceiveEvent<ServerboundPong> event, CultPlayer player, ServerboundPong packet) {
        if (!event.isAcceptedTransactionResponse()) return;
        if (pending) pendingFramed = true;
        if (pendingFrameInput) {
            pendingFrameInput = false;
            frameInput();
        }
    }

    @CultPacketHandler
    public void onMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        if (pending) {
            // LocalPlayer#sendPosition sends the rotation the tick's use_items were made with, or none when unchanged
            boolean turned = !event.answersTeleport()
                    && packet.hasRotation()
                    && !(BadPacketsJ.sameYaw(packet.yaw(), pendingYaw) && packet.pitch() == pendingPitch);
            settle(turned);
        }
        pendingFrameInput = false;
        if (packet.hasRotation()) rotationSent(packet.yaw(), packet.pitch());
    }

    @CultPacketHandler
    public void onAcceptTeleportation(
            PacketReceiveEvent<ServerboundAcceptTeleportation> event,
            CultPlayer player,
            ServerboundAcceptTeleportation packet) {
        // From 26.3 the acknowledgement carries the rotation the teleport gave the client
        if (packet.hasPosition()) rotationSent(packet.yaw(), packet.pitch());
    }

    @CultPacketHandler
    public void onMoveVehicle(
            PacketReceiveEvent<ServerboundMoveVehicle> event, CultPlayer player, ServerboundMoveVehicle packet) {
        vehicleTick = tick;
    }

    @CultPacketHandler
    public void onPaddleBoat(
            PacketReceiveEvent<ServerboundPaddleBoat> event, CultPlayer player, ServerboundPaddleBoat packet) {
        vehicleTick = tick;
    }

    // The client turns to the teleport's rotation when it handles it
    @CultPacketHandler
    public void onPlayerPosition(
            PacketSendEvent<ClientboundPlayerPosition> event, CultPlayer player, ClientboundPlayerPosition packet) {
        rotationKnown = false;
    }

    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        if (!event.isSynthetic()) endTick();
    }

    // The client sent the rejected movement after the tick's uses, with a rotation this check does not learn
    @Override
    public void onRejectedTickMovement() {
        if (pending) settle(false);
        pendingFrameInput = false;
        rotationKnown = false;
    }

    // The client ran the tick, and the pongs after its end belong to the next frame
    @Override
    public void onRejectedTickEnd(boolean movementArrived) {
        endTick();
    }

    private void endTick() {
        if (pending) settle(false);
        pendingFrameInput = false;
        tick++;
        while (waitingSize > 0 && waiting[waitingStart] + gateTicks <= tick) {
            int thrown = waiting[waitingStart];
            waitingStart = (waitingStart + 1) % waiting.length;
            waitingSize--;
            count(thrown);
        }
    }

    private void rotationSent(float yaw, float pitch) {
        rotationKnown = true;
        lastYaw = yaw;
        lastPitch = pitch;
    }

    private boolean riding() {
        return player.compensatedEntities.getSelf().inVehicle()
                || vehicleTick != NONE && tick - vehicleTick <= vehicleTicks;
    }

    private void settle(boolean turned) {
        pending = false;
        if (!pendingFramed && !turned) return;
        boolean repeat = lastThrowTick != NONE
                && pendingTick > lastThrowTick
                && (pendingTick - lastThrowTick) % holdTicks == 0
                && lastThrowUse == pendingUse - 1;
        lastThrowTick = pendingTick;
        lastThrowUse = pendingUse;
        lastItem = pendingItem;
        if (repeat) return;
        if (lastFrameInputTick != NONE && pendingTick - lastFrameInputTick <= gateTicks) return;
        if (waitingSize == waiting.length) return;
        waiting[(waitingStart + waitingSize) % waiting.length] = pendingTick;
        waitingSize++;
    }

    private void frameInput() {
        lastFrameInputTick = tick;
        waitingSize = 0;
    }

    private void count(int thrown) {
        int kept = 0;
        for (int i = 0; i < countedSize; i++) {
            if (thrown - counted[i] <= spanTicks) counted[kept++] = counted[i];
        }
        countedSize = kept;
        if (countedSize < counted.length) counted[countedSize++] = thrown;
        if (countedSize < throwsToFlag) return;
        countedSize = 0;
        String item = lastItem;
        flag(() -> item);
    }
}
