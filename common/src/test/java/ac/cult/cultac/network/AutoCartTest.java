package ac.cult.cultac.network;

import static ac.cult.cultac.network.CartTickFixture.CART;
import static ac.cult.cultac.network.CartTickFixture.CART_SLOT;
import static ac.cult.cultac.network.CartTickFixture.CROSSBOW;
import static ac.cult.cultac.network.CartTickFixture.CROSSBOW_SLOT;
import static ac.cult.cultac.network.CartTickFixture.FLOOR;
import static ac.cult.cultac.network.CartTickFixture.ON_RAIL;
import static ac.cult.cultac.network.CartTickFixture.RAIL_SLOT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.combat.AutoCart;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ProtocolResolutionException;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.Hand;
import ac.grim.grimac.api.event.events.FlagEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * AutoCart observes TNT minecart play no vanilla 1.21.2+ client sends in a tick, and the cadence of every cart and shot,
 * and reports it to the player's observer only. Each case runs twice, with AutoCart and with it switched off: every
 * check's violations and every flag event match, so AutoCart adds no violation, flag, alert or punishment.
 */
class AutoCartTest {
    /** A real sequence: [slot, use_item_on rail at y 63, slot, use_item_on cart at y 64] in one client tick. */
    @Test
    void aRailThenACartFromOneHandInOneTickIsObserved() throws Exception {
        var observed = withAndWithout(w -> {
            railThenCart(w);
            w.tickEnd();
        });
        assertShapes(observed, "cart_and_switch");
        assertTrue(observed.getFirst().contains("hand=MAIN_HAND"), observed.toString());
    }

    /** A real sequence: [slot, use_item_on cart, slot, use_item crossbow] in one client tick. */
    @Test
    void aCartThenAShotFromOneHandInOneTickIsObserved() throws Exception {
        var observed = withAndWithout(w -> {
            w.select(CART_SLOT);
            w.useOnRail();
            w.select(CROSSBOW_SLOT);
            w.useItem(Hand.MAIN_HAND);
            w.tickEnd();
        });
        assertShapes(observed, "cart_and_switch", "cycle");
        assertTrue(observed.get(1).contains("cartToShot=0,"), observed.toString());
    }

    @Test
    void anOffHandCartThenAnOffHandShotInOneTickIsObserved() throws Exception {
        var observed = withAndWithout(w -> {
            w.holdOffHand(CartTickFixture.item(CART));
            w.useOn(Hand.OFF_HAND, ON_RAIL, Direction.UP);
            // The swap a cheat makes without a swap packet.
            w.holdOffHand(CartTickFixture.chargedCrossbow());
            w.useItem(Hand.OFF_HAND);
            w.tickEnd();
        });
        assertShapes(observed, "cart_and_switch", "cycle");
        assertTrue(observed.getFirst().contains("hand=OFF_HAND"), observed.toString());
        assertTrue(observed.get(1).contains("cartHand=OFF_HAND, shotHand=OFF_HAND"), observed.toString());
    }

    @Test
    void aMainHandRailAndAnOffHandCartOnTwoSpotsInOneTickAreObserved() throws Exception {
        var observed = withAndWithout(w -> {
            w.holdOffHand(CartTickFixture.item(CART));
            w.useOnFloor();
            w.useOn(Hand.OFF_HAND, ON_RAIL, Direction.UP);
            w.tickEnd();
        });
        assertShapes(observed, "cart_two_spots");
    }

    @Test
    void anotherUseOnAnotherSpotAfterACartIsObserved() throws Exception {
        var observed = withAndWithout(w -> {
            w.holdOffHand(CartTickFixture.item("minecraft:stone"));
            w.select(CART_SLOT);
            w.useOnRail();
            w.useOn(Hand.OFF_HAND, FLOOR.offset(1, 0, 0), Direction.UP);
            w.tickEnd();
        });
        assertShapes(observed, "cart_two_spots");
    }

    @Test
    void aCartOnAnotherFaceOfTheSameBlockIsObserved() throws Exception {
        var observed = withAndWithout(w -> {
            w.holdOffHand(CartTickFixture.item(CART));
            w.select(CART_SLOT);
            w.useOnRail();
            w.useOn(Hand.OFF_HAND, ON_RAIL, Direction.NORTH);
            w.tickEnd();
        });
        assertShapes(observed, "cart_two_spots");
    }

    @Test
    void aSwitchAndTwoSpotsInOneTickAreObservedOnce() throws Exception {
        var observed = withAndWithout(w -> {
            railThenCart(w);
            w.select(RAIL_SLOT);
            w.useOn(Hand.MAIN_HAND, FLOOR.offset(1, 0, 0), Direction.UP);
            w.tickEnd();
        });
        assertShapes(observed, "cart_and_switch");
    }

    @Test
    void eachTickIsObserved() throws Exception {
        var observed = withAndWithout(w -> {
            railThenCart(w);
            w.tickEnd();
            railThenCart(w);
            w.tickEnd();
        });
        assertShapes(observed, "cart_and_switch", "cart_and_switch");
    }

    /**
     * The fastest vanilla play: a rail, a cart on it the next tick, and the next tick a crossbow fired at the rail,
     * whose use_item_on passes before its use_item. Only the cycle is observed.
     */
    @Test
    void aRailACartAndAShotOnThreeTicksAreObservedAsACycleOnly() throws Exception {
        var observed = withAndWithout(AutoCartTest::vanillaCycle);
        assertShapes(observed, "cycle");
        assertTrue(observed.getFirst().startsWith("shape=cycle, railToCart=1, cartToShot=1,"), observed.toString());
        assertTrue(observed.getFirst().contains("cartHand=MAIN_HAND, shotHand=MAIN_HAND"), observed.toString());
    }

    @Test
    void theCyclesLookChangeAndLargestTurnAreObserved() throws Exception {
        var observed = withAndWithout(w -> {
            w.look(0, 0);
            w.useOnFloor();
            w.tickEnd();
            w.select(CART_SLOT);
            w.look(30, 0);
            w.useOnRail();
            w.tickEnd();
            w.select(CROSSBOW_SLOT);
            w.look(36, 8);
            w.useItem(Hand.MAIN_HAND);
            w.tickEnd();
        });
        assertShapes(observed, "cycle");
        assertTrue(observed.getFirst().contains("look=10"), observed.toString());
        assertTrue(observed.getFirst().contains("maxTurn=30"), observed.toString());
    }

    @Test
    void aShotAfterTwoCartsIsTimedFromTheLatest() throws Exception {
        var observed = withAndWithout(w -> {
            w.select(CART_SLOT);
            w.useOnRail();
            w.idle(5);
            w.useOnRail();
            w.tickEnd();
            w.select(CROSSBOW_SLOT);
            w.useItem(Hand.MAIN_HAND);
            w.tickEnd();
        });
        assertShapes(observed, "cycle");
        assertTrue(observed.getFirst().startsWith("shape=cycle, railToCart=-1, cartToShot=1,"), observed.toString());
    }

    @Test
    void aShotTwentyTicksAfterACartIsACycleAndOneMoreIsNot() throws Exception {
        assertShapes(withAndWithout(w -> cartThenShotAfter(w, 20)), "cycle");
        assertShapes(withAndWithout(w -> cartThenShotAfter(w, 21)));
    }

    @Test
    void aCartEndsOneCycleOnly() throws Exception {
        var observed = withAndWithout(w -> {
            vanillaCycle(w);
            w.useItem(Hand.MAIN_HAND);
            w.tickEnd();
        });
        assertShapes(observed, "cycle");
    }

    @Test
    void anUnchargedCrossbowIsNoShot() throws Exception {
        assertShapes(withAndWithout(w -> {
            w.put(CROSSBOW_SLOT, CartTickFixture.item(CROSSBOW));
            w.select(CART_SLOT);
            w.useOnRail();
            w.select(CROSSBOW_SLOT);
            w.useItem(Hand.MAIN_HAND);
            w.tickEnd();
        }));
    }

    @Test
    void aPoweredRailIsARail() throws Exception {
        var observed = withAndWithout(w -> {
            w.put(RAIL_SLOT, CartTickFixture.item("minecraft:powered_rail"));
            railThenCart(w);
            w.tickEnd();
        });
        assertShapes(observed, "cart_and_switch");
    }

    @Test
    void twoCartClicksOnOneSpotInOneTickAreNotObserved() throws Exception {
        assertShapes(withAndWithout(w -> {
            w.select(CART_SLOT);
            w.useOnRail();
            w.useOnRail();
            w.tickEnd();
        }));
    }

    /** A main hand that passes hands the click to the off hand, against the same hit result. */
    @Test
    void aMainHandUseAndAnOffHandCartOnOneBlockInOneTickAreNotObserved() throws Exception {
        assertShapes(withAndWithout(w -> {
            w.holdOffHand(CartTickFixture.item(CART));
            w.useOnRail();
            w.useItem(Hand.MAIN_HAND);
            w.useOn(Hand.OFF_HAND, ON_RAIL, Direction.UP);
            w.tickEnd();
        }));
    }

    @Test
    void aCrossbowFiredAtABlockIsOneHandsItem() throws Exception {
        assertShapes(withAndWithout(w -> {
            w.select(CROSSBOW_SLOT);
            w.useOnRail();
            w.useItem(Hand.MAIN_HAND);
            w.tickEnd();
        }));
    }

    /**
     * A client without tick ends is never judged. The fixture simulates no use for one: each use runs AutoCart's
     * handler, which reads the stack ahead of the client's own use, and then fails in the block simulation.
     */
    @Test
    void aClientWithoutTickEndsIsNotJudged() throws Exception {
        assertShapes(withAndWithout(w -> {
            w.version(ClientVersion.V_1_21);
            unsimulated(() -> w.useOnFloor());
            w.select(CART_SLOT);
            unsimulated(() -> w.useOnRail());
            unsimulated(() -> w.useOn(Hand.MAIN_HAND, FLOOR.offset(1, 0, 0), Direction.UP));
            w.select(CROSSBOW_SLOT);
            unsimulated(() -> w.useItem(Hand.MAIN_HAND));
            w.version(ClientVersion.V_1_21_11);
            w.tickEnd();
        }));
    }

    private static void unsimulated(Executable use) {
        assertThrows(ProtocolResolutionException.class, use);
    }

    @Test
    void theFirstClientWithTickEndsIsJudged() throws Exception {
        var observed = withAndWithout(
                () -> new CartTickFixture(
                        JavaTickFixture.olderHost(ProtocolVersion.V1_21_3, ClientVersion.V_1_21_2)),
                w -> {
                    railThenCart(w);
                    w.tickEnd();
                });
        assertShapes(observed, "cart_and_switch");
    }

    @Test
    void bedrockMovementIsNotJudged() throws Exception {
        assertShapes(withAndWithout(w -> {
            w.f.player.movementPlatform = MovementPlatform.BEDROCK;
            railThenCart(w);
            w.select(CROSSBOW_SLOT);
            w.useItem(Hand.MAIN_HAND);
            w.f.player.movementPlatform = MovementPlatform.JAVA;
            w.tickEnd();
        }));
    }

    /** ClientTickEndTimeout's tick end is server time, not a client tick: the packets around it are one client tick. */
    @Test
    void theWatchdogsTickEndDoesNotSplitAClientTick() throws Exception {
        var observed = withAndWithout(w -> {
            w.useOnFloor();
            w.watchdogTickEnd();
            w.select(CART_SLOT);
            w.useOnRail();
            w.tickEnd();
        });
        assertShapes(observed, "cart_and_switch");
    }

    /** The client sent the tick end the timer rejects at the end of a tick it ran. */
    @Test
    void aRailAndACartAcrossARejectedTickEndAreTwoTicks() throws Exception {
        var observed = withAndWithout(w -> {
            w.useOnFloor();
            w.rejectedTickEnd();
            w.select(CART_SLOT);
            w.useOnRail();
            w.rejectedTickEnd();
            w.select(CROSSBOW_SLOT);
            w.useItem(Hand.MAIN_HAND);
            w.tickEnd();
        });
        assertShapes(observed, "cycle");
        assertTrue(observed.getFirst().startsWith("shape=cycle, railToCart=1, cartToShot=1,"), observed.toString());
    }

    @Test
    void aTeleportEndsTheCycle() throws Exception {
        assertShapes(withAndWithout(w -> {
            w.select(CART_SLOT);
            w.useOnRail();
            w.tickEnd();
            w.teleport();
            w.tickEnd();
            w.select(CROSSBOW_SLOT);
            w.useItem(Hand.MAIN_HAND);
            w.tickEnd();
        }));
    }

    @Test
    void aRespawnEndsTheCycle() throws Exception {
        assertShapes(withAndWithout(w -> {
            w.select(CART_SLOT);
            w.useOnRail();
            w.tickEnd();
            w.f.player.checkManager.getCheck(AutoCart.class).onNewLocalPlayer();
            w.select(CROSSBOW_SLOT);
            w.useItem(Hand.MAIN_HAND);
            w.tickEnd();
        }));
    }

    @Test
    void aLoginEndsTheCycle() throws Exception {
        assertShapes(withAndWithout(w -> {
            w.select(CART_SLOT);
            w.useOnRail();
            w.tickEnd();
            w.login();
            w.select(CROSSBOW_SLOT);
            w.useItem(Hand.MAIN_HAND);
            w.tickEnd();
        }));
    }

    /** A rejected tick end leaves the teleport it closed in the packet state; the next tick's cart still counts. */
    @Test
    void aTeleportInARejectedTickKeepsTheNextTicksCart() throws Exception {
        var observed = withAndWithout(w -> {
            w.teleport();
            w.rejectedTickEnd();
            w.select(CART_SLOT);
            w.useOnRail();
            w.tickEnd();
            w.select(CROSSBOW_SLOT);
            w.useItem(Hand.MAIN_HAND);
            w.tickEnd();
        });
        assertShapes(observed, "cycle");
    }

    @Test
    void aHostWithoutTickEndsIsNotJudged() throws Exception {
        assertShapes(withAndWithout(w -> {
            w.hostWithoutTickEnds();
            railThenCart(w);
            w.tickEnd();
            w.select(CROSSBOW_SLOT);
            w.useItem(Hand.MAIN_HAND);
            w.tickEnd();
        }));
    }

    @Test
    void aPlayerExemptFromAutoCartIsNotObserved() throws Exception {
        assertShapes(withAndWithout(w -> {
            JavaTickFixture.setField(Check.class, autoCart(w), "exemptPermission", true);
            railThenCart(w);
            w.tickEnd();
        }));
    }

    private static void railThenCart(CartTickFixture w) {
        w.select(RAIL_SLOT);
        w.useOnFloor();
        w.select(CART_SLOT);
        w.useOnRail();
    }

    private static void vanillaCycle(CartTickFixture w) {
        w.useOnFloor();
        w.tickEnd();
        w.select(CART_SLOT);
        w.useOnRail();
        w.tickEnd();
        w.select(CROSSBOW_SLOT);
        w.useOnRail();
        w.useItem(Hand.MAIN_HAND);
        w.tickEnd();
    }

    private static void cartThenShotAfter(CartTickFixture w, int ticks) {
        w.select(CART_SLOT);
        w.useOnRail();
        w.idle(ticks);
        w.select(CROSSBOW_SLOT);
        w.useItem(Hand.MAIN_HAND);
        w.tickEnd();
    }

    private static AutoCart autoCart(CartTickFixture w) {
        return w.f.player.checkManager.getCheck(AutoCart.class);
    }

    private static void assertShapes(List<String> observed, String... shapes) {
        assertEquals(shapes.length, observed.size(), observed.toString());
        for (int i = 0; i < shapes.length; i++) {
            assertTrue(observed.get(i).startsWith("shape=" + shapes[i] + ","), observed.toString());
        }
    }

    private interface Scenario {
        void run(CartTickFixture w) throws Exception;
    }

    private interface Fixture {
        CartTickFixture create() throws Exception;
    }

    private static List<String> withAndWithout(Scenario scenario) throws Exception {
        return withAndWithout(CartTickFixture::new, scenario);
    }

    /**
     * {@code scenario} with AutoCart and with it switched off: every check's violations and flag events match, and
     * AutoCart counts no violation. AutoCart's observations in the run with it.
     */
    private static List<String> withAndWithout(Fixture fixture, Scenario scenario) throws Exception {
        Outcome with = run(fixture, true, scenario);
        Outcome without = run(fixture, false, scenario);
        assertEquals(without.violations, with.violations);
        assertEquals(without.flagEvents, with.flagEvents);
        assertEquals(List.of(), without.observed);
        assertEquals(0, with.violations.get("AutoCart"));
        return with.observed;
    }

    private record Outcome(Map<String, Double> violations, int flagEvents, List<String> observed) {}

    private static Outcome run(Fixture fixture, boolean autoCart, Scenario scenario) throws Exception {
        try (var w = fixture.create()) {
            AutoCart check = autoCart(w);
            check.setSwitchedOff(!autoCart);
            List<String> observed = new ArrayList<>();
            w.f.player.observer = new PlayerObserver() {
                @Override
                public void flagged(Check flagged, double violations, Supplier<String> verbose) {
                    if (flagged == check) observed.add(verbose.get());
                }
            };
            AtomicInteger events = new AtomicInteger();
            FlagEvent.Channel flags = CultAPI.INSTANCE.getEventBus().get(FlagEvent.class);
            FlagEvent.SupplierHandler count = (user, flagged, verbose, cancelled) -> {
                events.incrementAndGet();
                return cancelled;
            };
            flags.onFlagSupplier(CultAPI.INSTANCE.getGrimPlugin(), count, 0, false);
            try {
                scenario.run(w);
            } finally {
                flags.unsubscribe(count);
            }
            Map<String, Double> violations = new TreeMap<>();
            for (var any : w.f.player.getChecks()) {
                if (any instanceof Check named && named.getLatestName() != null) {
                    violations.put(named.getLatestName(), named.getViolations());
                }
            }
            return new Outcome(violations, events.get(), observed);
        }
    }
}
