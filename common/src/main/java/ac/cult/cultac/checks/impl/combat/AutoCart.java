package ac.cult.cultac.checks.impl.combat;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.ItemDefinition;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.CloudVerboseOnly;
import ac.cult.cultac.checks.impl.verbose.VerboseCodecs;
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
 * TNT minecart play: a rail use-on-block, a TNT minecart use-on-block and a charged crossbow's use_item, each
 * classified by the item the hand holds when the packet arrives. Minecraft#tick picks one hit result before
 * Minecraft#handleKeybinds, and every use click of the tick reuses it, so all use-ons of a vanilla tick name one block
 * and face. handleKeybinds reads the hotbar keys before any click, and MultiPlayerGameMode#ensureHasSentCarriedItem
 * sends the slot before each action, so a hand holds one item through the uses of a tick. The fastest vanilla rail, cart
 * and shot therefore take three client ticks.
 *
 * <p>Per client tick it observes at most one of two shapes no vanilla client sends: a cart and a rail or shot from the
 * same hand ({@code cart_and_switch}), and a cart or rail use-on with another use-on against a different block or face
 * ({@code cart_two_spots}). Across ticks it observes each shot within {@value #CYCLE_TICKS} client ticks after a cart
 * ({@code cycle}) with its cadence and the turns that led to it: cadence evidence that vanilla play produces too.
 * Judged only where ServerboundClientTickEnd bounds every tick: 1.21.2 and later Java on a connection carrying it. MultiPlace, PacketOrderE and BadPacketsJ judge the same in-tick
 * compression generically.
 *
 * <p>Evidence for the cloud upload only ({@link CloudVerboseOnly}): it counts no violation, raises no flag event,
 * punishment or alert, and changes no packet.
 */
@CloudVerboseOnly
@CheckData(
        name = "AutoCart",
        stableKey = "cult.combat.auto_cart",
        description = "TNT minecart cadence, and in-tick cart play no vanilla client sends",
        experimental = true)
public class AutoCart extends Check implements CheckListener {
    private static final Verbose V = Verbose.of("shape=cart_and_switch, first={item}, then={item}, hand={hand}")
            .or("shape=cart_two_spots, first={item}, pos={mcpos}, face={face}, then={item}, thenPos={mcpos}"
                    + ", thenFace={face}")
            .or("shape=cycle, railToCart={sint}, cartToShot={uint}, look={f32}, maxTurn={f32}, cartHand={hand}"
                    + ", shotHand={hand}");

    private static final int CART_AND_SWITCH = 0;
    private static final int CART_TWO_SPOTS = 1;
    private static final int CYCLE = 2;

    private static final int CYCLE_TICKS = 20;
    // Holds every tick from a rail CYCLE_TICKS before a cart to a shot CYCLE_TICKS after it.
    private static final int TURNS = 64;
    private static final Set<String> RAILS = DataTables.defaults().tags().getOrDefault("item:minecraft:rails", Set.of());

    private static final int OTHER = 0;
    private static final int RAIL = 1;
    private static final int CART = 2;
    private static final int SHOT = 3;

    // The client ticks ended since the check started, counting tick ends the timer rejects.
    private int tick;

    private boolean judgedTick;
    // Per hand ordinal: this tick's first cart, and its first rail or shot.
    private final ItemDefinition[] tickCart = new ItemDefinition[2];
    private final ItemDefinition[] tickRailOrShot = new ItemDefinition[2];
    // This tick's first use-on, its first cart or rail use-on, and its first use-on against another spot.
    private ServerboundUseItemOn firstOn, cartOn, elsewhereOn;
    private ItemDefinition firstOnItem, cartOnItem, elsewhereOnItem;

    private boolean railSeen, cartSeen;
    private int railTick, cartTick, railBeforeCart;
    private Hand cartHand;
    private float cartYaw, cartPitch;

    private boolean lookSeen;
    private float tickYaw, tickPitch;
    private final float[] turns = new float[TURNS];

    public AutoCart(CultPlayer player) {
        super(player);
    }

    @Override
    protected void onResume() {
        endTick();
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
        int kind = item == ItemTypes.TNT_MINECART ? CART : RAILS.contains(item.key()) ? RAIL : OTHER;
        if (kind != OTHER) judgeHand(hand, kind, item);
        judgeSpot(packet, kind != OTHER, item);
        if (kind == RAIL) {
            railSeen = true;
            railTick = tick;
        } else if (kind == CART) {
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
        judgeHand(hand, SHOT, stack.getItem());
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
        endTick();
        tick++;
    }

    private void judgeHand(Hand hand, int kind, ItemDefinition item) {
        int index = hand.ordinal();
        if (kind == CART) {
            if (tickRailOrShot[index] != null) judgeSwitch(tickRailOrShot[index], item, hand);
            if (tickCart[index] == null) tickCart[index] = item;
        } else {
            if (tickCart[index] != null) judgeSwitch(tickCart[index], item, hand);
            if (tickRailOrShot[index] == null) tickRailOrShot[index] = item;
        }
    }

    private void judgeSwitch(ItemDefinition first, ItemDefinition then, Hand hand) {
        if (judgedTick) return;
        judgedTick = true;
        flag(V.write(verbose(), CART_AND_SWITCH)
                .sint(VerboseCodecs.item(first.id()))
                .sint(VerboseCodecs.item(then.id()))
                .uint(VerboseTags.enumId(hand)));
    }

    private void judgeSpot(ServerboundUseItemOn packet, boolean cartPlay, ItemDefinition item) {
        if (firstOn == null) {
            firstOn = packet;
            firstOnItem = item;
        } else {
            boolean elsewhere = !sameSpot(firstOn, packet);
            if (cartPlay && elsewhere) judgeSpots(firstOn, firstOnItem, packet, item);
            else if (cartPlay && elsewhereOn != null) judgeSpots(elsewhereOn, elsewhereOnItem, packet, item);
            else if (cartOn != null && !sameSpot(cartOn, packet)) judgeSpots(cartOn, cartOnItem, packet, item);
            if (elsewhere && elsewhereOn == null) {
                elsewhereOn = packet;
                elsewhereOnItem = item;
            }
        }
        if (cartPlay && cartOn == null) {
            cartOn = packet;
            cartOnItem = item;
        }
    }

    private void judgeSpots(
            ServerboundUseItemOn first, ItemDefinition firstItem, ServerboundUseItemOn then, ItemDefinition thenItem) {
        if (judgedTick) return;
        judgedTick = true;
        var at = first.blockPosition();
        var thenAt = then.blockPosition();
        flag(V.write(verbose(), CART_TWO_SPOTS)
                .sint(VerboseCodecs.item(firstItem.id()))
                .mcPos(at.getX(), at.getY(), at.getZ())
                .uint(VerboseTags.enumId(first.blockFace()))
                .sint(VerboseCodecs.item(thenItem.id()))
                .mcPos(thenAt.getX(), thenAt.getY(), thenAt.getZ())
                .uint(VerboseTags.enumId(then.blockFace())));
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
        flag(V.write(verbose(), CYCLE)
                .sint(railBeforeCart)
                .uint(cartToShot)
                .f32(look)
                .f32(maxTurn)
                .uint(VerboseTags.enumId(placedWith))
                .uint(VerboseTags.enumId(hand)));
    }

    private void endTick() {
        judgedTick = false;
        tickCart[0] = tickCart[1] = null;
        tickRailOrShot[0] = tickRailOrShot[1] = null;
        firstOn = cartOn = elsewhereOn = null;
        firstOnItem = cartOnItem = elsewhereOnItem = null;
    }

    private void clearCycle() {
        railSeen = cartSeen = false;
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

    private static boolean sameSpot(ServerboundUseItemOn first, ServerboundUseItemOn then) {
        return first.blockFace() == then.blockFace() && first.blockPosition().equals(then.blockPosition());
    }

    private static float turn(float fromYaw, float fromPitch, float toYaw, float toPitch) {
        return (float) Math.hypot(CultMath.wrapDegrees(toYaw - fromYaw), toPitch - fromPitch);
    }
}
