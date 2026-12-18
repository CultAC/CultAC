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
import ac.cult.cultac.utils.math.CultMath;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseTags;
import com.google.gson.JsonElement;
import java.util.Set;

/**
 * TNT minecart cadence: each charged crossbow shot within {@value #CYCLE_TICKS} client ticks after a cart
 * ({@code cycle}), with the rail before the cart and the turns that led to the shot. Vanilla play produces it too, so it
 * is evidence for the cloud upload only ({@link CloudVerboseOnly}): it counts no violation, raises no flag event,
 * punishment or alert, and changes no packet.
 *
 * <p>Its handlers classify every rail and TNT minecart use-on and charged crossbow use by the item the hand holds when
 * the packet arrives, and count the client ticks, for this check and for {@link AutoCart}'s in-tick shapes, which they
 * hand on only while AutoCart runs; on trial, this check runs whatever group holds it. Judged only where
 * ServerboundClientTickEnd bounds every tick: 1.21.2 and later Java on a connection carrying it.
 */
@CloudVerboseOnly
@Feeds(AutoCart.class)
@CheckData(
        name = "AutoCartCycle",
        stableKey = "cult.combat.auto_cart_cycle",
        description = "How soon a crossbow shot follows a TNT minecart",
        experimental = true)
public class AutoCartCycle extends Check implements CheckListener {
    private static final Verbose V = Verbose.of("shape=cycle, railToCart={sint}, cartToShot={uint}, look={f32}"
            + ", maxTurn={f32}, cartHand={hand}, shotHand={hand}");

    private static final int CYCLE_TICKS = 20;
    // Holds every tick from a rail CYCLE_TICKS before a cart to a shot CYCLE_TICKS after it.
    private static final int TURNS = 64;
    private static final Set<String> RAILS = DataTables.defaults().tags().getOrDefault("item:minecraft:rails", Set.of());

    private AutoCart inTick;

    // The client ticks ended since the check started, counting tick ends the timer rejects.
    private int tick;

    private boolean railSeen, cartSeen;
    private int railTick, cartTick, railBeforeCart;
    private Hand cartHand;
    private float cartYaw, cartPitch;

    private boolean lookSeen;
    private float tickYaw, tickPitch;
    private final float[] turns = new float[TURNS];

    public AutoCartCycle(CultPlayer player) {
        super(player);
    }

    @Override
    protected void onResume() {
        clearCycle();
        lookSeen = false;
    }

    /** The client's new LocalPlayer, from a respawn or a login, ends any cart play the old one began. */
    public void onNewLocalPlayer() {
        clearCycle();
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
        if (rail) {
            railSeen = true;
            railTick = tick;
        } else if (cart) {
            cartSeen = true;
            cartTick = tick;
            cartHand = hand;
            railBeforeCart = railSeen && tick - railTick <= CYCLE_TICKS ? tick - railTick : -1;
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
        if (cartSeen && tick - cartTick <= CYCLE_TICKS) judgeCycle(hand, packet.yaw(), packet.pitch());
    }

    /** The client answers a teleport as its tick starts, before the tick's uses. */
    @CultPacketHandler
    public void onAcceptTeleportation(
            PacketReceiveEvent<ServerboundAcceptTeleportation> event,
            CultPlayer player,
            ServerboundAcceptTeleportation packet) {
        clearCycle();
    }

    /** ClientTickEndTimeout's synthetic tick end is server time; a tick end the timer rejects still ends a tick. */
    @CultPacketHandler("serverbound.client_tick_end")
    public void onClientTickEnd(PacketReceiveEvent<Opaque> event, CultPlayer player, Opaque packet) {
        if (event.isSynthetic() || !judges()) return;
        float yaw = player.xRot;
        float pitch = player.yRot;
        turns[tick & (TURNS - 1)] = lookSeen ? turn(tickYaw, tickPitch, yaw, pitch) : 0;
        lookSeen = true;
        tickYaw = yaw;
        tickPitch = pitch;
        if (cartSeen && cartTick == tick) {
            cartYaw = yaw;
            cartPitch = pitch;
        }
        AutoCart inTick = inTick();
        if (inTick.runs()) inTick.endTick();
        tick++;
    }

    private void judgeCycle(Hand hand, float yaw, float pitch) {
        int cartToShot = tick - cartTick;
        int start = railBeforeCart >= 0 ? cartTick - railBeforeCart : cartTick;
        // The cart's tick sends the look it picked with; a shot in that tick shares it.
        float look = cartToShot == 0 ? 0 : turn(cartYaw, cartPitch, yaw, pitch);
        float maxTurn = 0;
        if (start < tick) {
            maxTurn = lookSeen ? turn(tickYaw, tickPitch, yaw, pitch) : 0;
            for (int t = start + 1; t < tick; t++) maxTurn = Math.max(maxTurn, turns[t & (TURNS - 1)]);
        }
        Hand placedWith = cartHand;
        cartSeen = false;
        flag(V.write(verbose())
                .sint(railBeforeCart)
                .uint(cartToShot)
                .f32(look)
                .f32(maxTurn)
                .uint(VerboseTags.enumId(placedWith))
                .uint(VerboseTags.enumId(hand)));
    }

    private void clearCycle() {
        railSeen = cartSeen = false;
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

    private static float turn(float fromYaw, float fromPitch, float toYaw, float toPitch) {
        return (float) Math.hypot(CultMath.wrapDegrees(toYaw - fromYaw), toPitch - fromPitch);
    }
}
