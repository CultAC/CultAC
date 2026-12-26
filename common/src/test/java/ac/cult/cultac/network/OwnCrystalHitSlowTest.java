package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertRejected;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.utils.data.ClientSideCrystals;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A client can show an end crystal for its own placement before the server's crystal reaches it, under an id of its
 * own. A sprinting hit on it runs Player#attack like any other, whose causeExtraKnockback damps the velocity.
 */
class OwnCrystalHitSlowTest {
    private static final ServerboundPlayerInput SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final double FRICTION = 0.6F * 0.91F;
    private static final float SPEED = (float) ((double) 0.1F * (1.0D + (double) 0.3F));
    private static final double DAMPING = 0.6;
    private static final int SEQUENCE = 1;
    private static final int OWN = 70;
    private static final int IN_FLIGHT = 300;

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_3"})
    void aHitOnTheOwnCrystalMayDampTheVelocity(ClientVersion version) throws Exception {
        try (var a = new Sprinter(version)) {
            a.f.player.clientSideCrystals.placed(SEQUENCE);
            a.attack(OWN);
            assertExact(a.tick(DAMPING));
            assertExact(a.tick(1.0));
        }
    }

    @Test
    void aHitOnTheOwnCrystalMayLeaveTheVelocity() throws Exception {
        try (var a = new Sprinter()) {
            a.f.player.clientSideCrystals.placed(SEQUENCE);
            a.attack(OWN);
            assertExact(a.tick(1.0));
        }
    }

    @Test
    void anUnknownIdDampsNothing() throws Exception {
        try (var a = new Sprinter()) {
            a.attack(OWN);
            assertRejected(a.tick(DAMPING), "InputKeys");
        }
    }

    @Test
    void aSecondDampingOfOneHitFlags() throws Exception {
        try (var a = new Sprinter()) {
            a.f.player.clientSideCrystals.placed(SEQUENCE);
            a.attack(OWN);
            assertRejected(a.tick(DAMPING * DAMPING), "InputKeys");
        }
    }

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, 70, 2",
        "V_1_21_11, 70, 5",
        "V_1_21_11, -70, 1",
        "V_1_21_11, -70, 5",
        "V_26_3, 70, 2",
        "V_26_3, -70, 5"
    })
    void hitsInOneTickMayDampTheVelocityOnce(ClientVersion version, int id, int hits) throws Exception {
        for (int dampings = 0; dampings <= 1; dampings++) {
            try (var a = new Sprinter(version)) {
                a.attackOwn(id, hits);
                assertExact(a.tick(Math.pow(DAMPING, dampings)));
                assertExact(a.tick(1.0));
            }
        }
    }

    @ParameterizedTest
    @CsvSource({
        "V_1_21_11, 70, 2",
        "V_1_21_11, 70, 5",
        "V_1_21_11, -70, 5",
        "V_26_3, 70, 2",
        "V_26_3, -70, 5"
    })
    void hitsInOneTickNeverDampTheVelocityTwice(ClientVersion version, int id, int hits) throws Exception {
        for (int dampings = 2; dampings <= hits; dampings++) {
            try (var a = new Sprinter(version)) {
                a.attackOwn(id, hits);
                assertRejected(a.tick(Math.pow(DAMPING, dampings)), "InputKeys");
            }
        }
    }

    /** The same hits on a player the server has just sent and the client has not yet proven it holds. */
    @ParameterizedTest
    @ValueSource(ints = {2, 5})
    void hitsInOneTickOnAPlayerInFlightDampTheVelocityOnce(int hits) throws Exception {
        for (int dampings = 0; dampings <= hits; dampings++) {
            try (var a = new Sprinter()) {
                a.f.addEntity(IN_FLIGHT, "minecraft:player", new Vec3(0.5, FLOOR_Y, a.z + 2.0));
                for (int hit = 0; hit < hits; hit++) a.attack(IN_FLIGHT);
                PredictionResult result = a.tick(Math.pow(DAMPING, dampings));
                if (dampings <= 1) assertExact(result);
                else assertRejected(result, "InputKeys");
            }
        }
    }

    /** MultiPlayerGameMode#attack restarts the ticker, which reaches full strength again after a rest. */
    @Test
    void aHitAfterTheChargeReturnedMayDampAgain() throws Exception {
        try (var a = new Sprinter()) {
            a.attackOwn(OWN, 1);
            assertExact(a.tick(DAMPING));
            for (int tick = 0; tick < 20; tick++) assertExact(a.tick(1.0));
            a.attack(OWN);
            assertExact(a.tick(DAMPING));
        }
    }

    @Test
    void anExpiredCrystalDampsNothing() throws Exception {
        try (var a = new Sprinter()) {
            a.f.player.clientSideCrystals.placed(SEQUENCE);
            a.f.player.clientSideCrystals.serverAnswered(
                    SEQUENCE,
                    a.f.player.packetStateData.acceptedClientTick - ClientSideCrystals.TICKS_AFTER_ANSWER - 1,
                    true);
            a.attack(OWN);
            assertRejected(a.tick(DAMPING), "InputKeys");
        }
    }

    /** Player#causeExtraKnockback ends the sprint that made the hit a knockback one. */
    @ParameterizedTest
    @EnumSource(Target.class)
    void aSprintDampsOncePerTick(Target target) throws Exception {
        for (int dampings = 0; dampings <= 5; dampings++) {
            try (var a = new Sprinter()) {
                a.attribute("minecraft:attack_speed", 40.0);
                target.attack(a, 5);
                PredictionResult result = a.tick(Math.pow(DAMPING, dampings));
                if (dampings <= 1) assertExact(result);
                else assertRejected(result, "InputKeys");
            }
        }
    }

    /** With attack_knockback every hit is a knockback one. */
    @ParameterizedTest
    @EnumSource(Target.class)
    void everyHitWithTheAttributeMayDamp(Target target) throws Exception {
        for (int dampings = 0; dampings <= 3; dampings++) {
            try (var a = new Sprinter()) {
                a.attribute("minecraft:attack_knockback", 1.0);
                target.attack(a, 3);
                assertExact(a.tick(Math.pow(DAMPING, dampings)));
            }
        }
    }

    /** The next tick's LocalPlayer#aiStep sprints again, so its hit is a knockback one as well. */
    @ParameterizedTest
    @EnumSource(Target.class)
    void aHitInEveryTickDampsEveryTick(Target target) throws Exception {
        for (double knockback : new double[] {0.0, 1.0}) {
            try (var a = new Sprinter()) {
                a.attribute("minecraft:attack_speed", 40.0);
                a.attribute("minecraft:attack_knockback", knockback);
                for (int tick = 0; tick < 4; tick++) {
                    target.attack(a, 1);
                    assertExact(a.tick(DAMPING));
                }
                assertExact(a.tick(1.0));
            }
        }
    }

    private enum Target {
        OWN_CRYSTAL,
        CRYSTAL,
        PLAYER_IN_FLIGHT;

        void attack(Sprinter a, int hits) {
            if (this == OWN_CRYSTAL) {
                int tick = a.f.player.packetStateData.acceptedClientTick;
                if (!a.f.player.clientSideCrystals.isShownCrystal(OWN, tick)) {
                    a.f.player.clientSideCrystals.placed(SEQUENCE);
                }
            } else if (a.f.player.compensatedEntities.getEntity(IN_FLIGHT) == null
                    && a.f.player.compensatedEntities.unprovenEntityType(IN_FLIGHT) < 0) {
                String type = this == CRYSTAL ? "minecraft:end_crystal" : "minecraft:player";
                a.f.addEntity(IN_FLIGHT, type, new Vec3(0.5, FLOOR_Y, a.z + 3.0));
                if (this == CRYSTAL) a.f.pongThrough(a.f.player.lastTransactionSent.get());
            }
            for (int hit = 0; hit < hits; hit++) a.attack(this == OWN_CRYSTAL ? OWN : IN_FLIGHT);
        }
    }

    private static void assertExact(PredictionResult result) {
        assertTrue(exact(result), describe(result));
    }

    /** A client sprinting along +z on stone at full attack strength. */
    private static final class Sprinter implements AutoCloseable {
        final JavaTickFixture f;
        private final Vec3 input;
        private double z = 0.5;
        private double velocity;

        Sprinter() throws Exception {
            this(ClientVersion.V_1_21_11);
        }

        Sprinter(ClientVersion version) throws Exception {
            f = new JavaTickFixture(ProtocolVersion.MODEL, version);
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;
            Vec3 start = new Vec3(0.5, FLOOR_Y, z);
            f.place(start, Vec3.ZERO);
            for (int tick = 0; tick < 20; tick++) assertExact(f.tick(start, true));
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(SPRINT);
            input = ClientMoveInput.of(f, SPRINT, 1.0F, SPEED, 0.0F);
            for (int tick = 0; tick < 3; tick++) assertExact(tick(1.0));
        }

        PredictionResult tick(double damping) {
            double delta = velocity * damping + input.z;
            z += delta;
            velocity = delta * FRICTION;
            return f.tick(new Vec3(0.5, FLOOR_Y, z), true);
        }

        void attribute(String name, double value) {
            f.player.combatAttributes.onServerSnapshot(new AttributeSnapshot(name, value, List.of()));
        }

        void attackOwn(int id, int hits) {
            f.player.clientSideCrystals.placed(SEQUENCE);
            for (int hit = 0; hit < hits; hit++) attack(id);
        }

        void attack(int id) {
            var packet = new ServerboundInteract(id, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            new PacketPlayerAttack().onInteract(f.event(ServerboundPackets.INTERACT, packet), f.player, packet);
        }

        @Override
        public void close() throws Exception {
            f.close();
        }
    }
}
