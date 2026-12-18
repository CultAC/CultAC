package ac.cult.cultac.checks.impl.combat;

import ac.cult.blocksim.data.ItemDefinition;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.impl.verbose.VerboseCodecs;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.Hand;
import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseTags;

/**
 * TNT minecart play no vanilla client sends in one client tick. Minecraft#tick picks one hit result before
 * Minecraft#handleKeybinds, and every use click of the tick reuses it, so all use-ons of a vanilla tick name one block
 * and face. handleKeybinds reads the hotbar keys before any click, and MultiPlayerGameMode#ensureHasSentCarriedItem
 * sends the slot before each action, so a hand holds one item through the uses of a tick. The fastest vanilla rail, cart
 * and shot therefore take three client ticks.
 *
 * <p>Per client tick it flags at most one of two shapes: a cart and a rail or shot from the same hand
 * ({@code cart_and_switch}), and a cart or rail use-on with another use-on against a different block or face
 * ({@code cart_two_spots}). {@link AutoCartCycle} classifies the uses and bounds the ticks; this check has no handlers.
 * It changes no packet and sets nothing back. MultiPlace, PacketOrderE and BadPacketsJ judge the same in-tick
 * compression generically.
 */
@CheckData(
        name = "AutoCart",
        stableKey = "cult.combat.auto_cart",
        description = "Placed a TNT minecart with a rail or shot, or on two blocks, in a tick",
        experimental = true)
public class AutoCart extends Check implements CheckListener {
    private static final Verbose V = Verbose.of("shape=cart_and_switch, first={item}, then={item}, hand={hand}")
            .or("shape=cart_two_spots, first={item}, pos={mcpos}, face={face}, then={item}, thenPos={mcpos}"
                    + ", thenFace={face}");

    private static final int CART_AND_SWITCH = 0;
    private static final int CART_TWO_SPOTS = 1;

    private boolean judgedTick;
    // Per hand ordinal: this tick's first cart, and its first rail or shot.
    private final ItemDefinition[] tickCart = new ItemDefinition[2];
    private final ItemDefinition[] tickRailOrShot = new ItemDefinition[2];
    // This tick's first use-on, its first cart or rail use-on, and its first use-on against another spot.
    private ServerboundUseItemOn firstOn, cartOn, elsewhereOn;
    private ItemDefinition firstOnItem, cartOnItem, elsewhereOnItem;

    public AutoCart(CultPlayer player) {
        super(player);
    }

    @Override
    protected void onResume() {
        endTick();
    }

    /** A rail, cart or charged crossbow use from {@code hand}. */
    void onCartPlay(Hand hand, boolean cart, ItemDefinition item) {
        int index = hand.ordinal();
        if (cart) {
            if (tickRailOrShot[index] != null) judgeSwitch(tickRailOrShot[index], item, hand);
            if (tickCart[index] == null) tickCart[index] = item;
        } else {
            if (tickCart[index] != null) judgeSwitch(tickCart[index], item, hand);
            if (tickRailOrShot[index] == null) tickRailOrShot[index] = item;
        }
    }

    /** Any use-on; {@code cartPlay} when the hand holds a rail or a cart. */
    void onUseOn(ServerboundUseItemOn packet, boolean cartPlay, ItemDefinition item) {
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

    void endTick() {
        judgedTick = false;
        tickCart[0] = tickCart[1] = null;
        tickRailOrShot[0] = tickRailOrShot[1] = null;
        firstOn = cartOn = elsewhereOn = null;
        firstOnItem = cartOnItem = elsewhereOnItem = null;
    }

    private void judgeSwitch(ItemDefinition first, ItemDefinition then, Hand hand) {
        if (judgedTick) return;
        judgedTick = true;
        flag(V.write(verbose(), CART_AND_SWITCH)
                .sint(VerboseCodecs.item(first.id()))
                .sint(VerboseCodecs.item(then.id()))
                .uint(VerboseTags.enumId(hand)));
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

    private static boolean sameSpot(ServerboundUseItemOn first, ServerboundUseItemOn then) {
        return first.blockFace() == then.blockFace() && first.blockPosition().equals(then.blockPosition());
    }
}
