package ac.cult.cultac.checks.impl.combat;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.ItemDefinition;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.CloudVerboseOnly;
import ac.cult.cultac.checks.Feeds;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.inventory.ItemTypes;
import com.google.gson.JsonElement;
import java.util.Set;

/** Compatibility key for AutoCart's packet handlers. Cadence is derived from combat replays in Phalanx. */
@CloudVerboseOnly
@Feeds(AutoCart.class)
@CheckData(
        name = "AutoCartCycle",
        stableKey = "cult.combat.auto_cart_cycle",
        description = "Feeds TNT minecart uses to AutoCart",
        experimental = true)
public class AutoCartCycle extends Check implements CheckListener {
    private static final Set<String> RAILS = DataTables.defaults().tags().getOrDefault("item:minecraft:rails", Set.of());

    private AutoCart inTick;

    public AutoCartCycle(CultPlayer player) {
        super(player);
    }

    @Override
    protected void onResume() {
        inTick().endTick();
    }

    /** The client's new LocalPlayer, from a respawn or a login, ends any cart play the old one began. */
    public void onNewLocalPlayer() {
        inTick().endTick();
    }

    @CultPacketHandler
    public void onUseItemOn(
            PacketReceiveEvent<ServerboundUseItemOn> event, CultPlayer player, ServerboundUseItemOn packet) {
        if (!judges()) return;
        Hand hand = packet.hand();
        ItemDefinition item = player.getInventory().getHandItem(hand).getItem();
        boolean cart = item == ItemTypes.TNT_MINECART;
        boolean rail = !cart && RAILS.contains(item.key());
        AutoCart inTick = inTick();
        if (inTick.runs()) {
            if (cart || rail) inTick.onCartPlay(hand, cart, item);
            inTick.onUseOn(packet, cart || rail, item);
        }
    }

    @CultPacketHandler
    public void onUseItem(PacketReceiveEvent<ServerboundUseItem> event, CultPlayer player, ServerboundUseItem packet) {
        if (!judges()) return;
        Hand hand = packet.hand();
        SimItemStack stack = player.getInventory().getHandItem(hand);
        if (stack.getItem() != ItemTypes.CROSSBOW || !charged(stack)) return;
        AutoCart inTick = inTick();
        if (inTick.runs()) inTick.onCartPlay(hand, false, stack.getItem());
    }

    /** The client answers a teleport as its tick starts, before the tick's uses. */
    @CultPacketHandler
    public void onAcceptTeleportation(
            PacketReceiveEvent<ServerboundAcceptTeleportation> event,
            CultPlayer player,
            ServerboundAcceptTeleportation packet) {
        inTick().endTick();
    }

    /** ClientTickEndTimeout's synthetic tick end is server time; a tick end the timer rejects still ends a tick. */
    @CultPacketHandler("serverbound.client_tick_end")
    public void onClientTickEnd(PacketReceiveEvent<Opaque> event, CultPlayer player, Opaque packet) {
        if (event.isSynthetic() || !judges()) return;
        inTick().endTick();
    }

    private AutoCart inTick() {
        AutoCart check = inTick;
        if (check == null) inTick = check = player.checkManager.getCheck(AutoCart.class);
        return check;
    }

    private boolean judges() {
        return !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2)
                && player.user.getCultConnection().packets().observed().supports(ServerboundPackets.CLIENT_TICK_END);
    }

    // CrossbowItem#use shoots only while the stack holds charged projectiles.
    private static boolean charged(SimItemStack stack) {
        JsonElement projectiles = stack.components().get("minecraft:charged_projectiles");
        return projectiles != null && projectiles.isJsonArray() && !projectiles.getAsJsonArray().isEmpty();
    }
}
