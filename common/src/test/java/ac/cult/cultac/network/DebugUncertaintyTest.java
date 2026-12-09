package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.impl.prediction.PredVector;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.ValidMovements;
import ac.cult.cultac.command.IsolatedCommandManager;
import ac.cult.cultac.command.commands.CultDebugUncertainty;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DebugUncertaintyTest {
    @Test
    void zeroAllowancePreservesTheExactTrace() {
        ValidMovements valid = movement(Vec3.ZERO, new Vec3(1, -1, 1), new Vec3(1, 1, 1));
        var before = valid.getClosestTrace();
        valid.applyDebugUncertainty();
        assertSame(before, valid.getClosestTrace());
    }

    @Test
    void commandSetsTheSenderAndRejectsInvalidValuesAndMissingPermission() throws Exception {
        try (var f = new JavaTickFixture();
                var online = online(f)) {
            Sender sender = sender(f);
            var manager = manager();
            execute(manager, sender, "0.1 0.2 0.3");
            assertEquals(new Vec3(0.1, 0.2, 0.3), f.player.debugUncertainty);
            assertEquals(100.0D, f.player.debugUncertaintyChancePercent);
            Vec3 set = f.player.debugUncertainty;
            for (String invalid : List.of(
                    "-1 0 0",
                    "0 -1 0",
                    "0 0 -1",
                    "NaN 0 0",
                    "0 Infinity 0",
                    "0 0 1e999",
                    "0.1 0.2 0.3 -1",
                    "0.1 0.2 0.3 101",
                    "0.1 0.2 0.3 NaN",
                    "0.1 0.2 0.3 Infinity")) {
                manager.commandExecutor()
                        .executeCommand(sender, "cult debug uncertainty " + invalid)
                        .handle((result, error) -> null)
                        .join();
                assertSame(set, f.player.debugUncertainty, invalid);
                assertEquals(100.0D, f.player.debugUncertaintyChancePercent, invalid);
            }
            when(sender.hasPermission("cult.debug")).thenReturn(false);
            assertThrows(RuntimeException.class, () -> execute(manager, sender, "reset"));
            assertSame(set, f.player.debugUncertainty);
            when(sender.hasPermission("cult.debug")).thenReturn(true);
            execute(manager, sender, "0.1 0.2 0.3 12.5");
            assertEquals(12.5D, f.player.debugUncertaintyChancePercent);
            execute(manager, sender, "reset");
            assertSame(Vec3.ZERO, f.player.debugUncertainty);
            assertEquals(100.0D, f.player.debugUncertaintyChancePercent);
        }
        try (var reconnected = new JavaTickFixture()) {
            assertSame(Vec3.ZERO, reconnected.player.debugUncertainty);
            assertEquals(100.0D, reconnected.player.debugUncertaintyChancePercent);
        }
    }

    @Test
    void actualPredictionUsesTheAllowanceAndResetRestoresTheOriginalOffset() throws Exception {
        double baseline = offset(null);
        assertTrue(baseline > 0.01, "expected a measurable baseline offset, got " + baseline);
        assertEquals(0, offset("0.05 0 0"), 1e-5);
        assertEquals(0, offset("0.05 0 0 100"), 1e-5);
        assertEquals(baseline, offset("0.05 0 0 0"), 1e-12);
        assertEquals(baseline, offset("reset"), 1e-12);
    }

    /** With the allowance on but skipped this tick, nothing extra is carried. */
    @Test
    void aTickWithoutTheAllowanceCarriesNoRange() throws Exception {
        try (var f = new JavaTickFixture();
                var online = online(f)) {
            Vec3 start = new Vec3(0.5, JavaTickFixture.FLOOR_Y + 10, 0.5);
            f.place(start, new Vec3(0.1, 0, 0));
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            execute(manager(), sender(f), "0.05 0 0 0");
            PredictionResult tick = f.tick(start.add(0.13, 0, 0), false);
            assertTrue(tick.getOffset() > 0.02, JavaTickFixture.describe(tick));
            assertEquals(Vec3.ZERO, tick.getValidMovements().getDebugAllowance());
        }
    }

    private static double offset(String command) throws Exception {
        try (var f = new JavaTickFixture();
                var online = online(f)) {
            Vec3 start = new Vec3(0.5, JavaTickFixture.FLOOR_Y, 0.5);
            f.place(start, Vec3.ZERO);
            f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            if (command != null) {
                var manager = manager();
                Sender sender = sender(f);
                execute(manager, sender, "0.05 0 0");
                execute(manager, sender, command);
            }
            return f.tick(start.add(0.04, 0, 0), true).getOffset();
        }
    }

    private static ValidMovements movement(Vec3 radius, Vec3 target, Vec3 stuck) {
        CultPlayer player = mock(CultPlayer.class);
        player.debugUncertainty = radius;
        SimulationContext context = mock(SimulationContext.class);
        when(context.getLastStuckSpeed()).thenReturn(stuck);
        PredVector start = new PredVector(Vec3.ZERO);
        PredictionResult result = new PredictionResult(player, start, context, target, null, List.of(), List.of());
        return new ValidMovements(start, player, result, List.of()).computeClosest(null);
    }

    private static IsolatedCommandManager manager() {
        var manager = new IsolatedCommandManager();
        new CultDebugUncertainty().register(manager, null);
        return manager;
    }

    /** The packet fixture bypasses login; publish its account for the command's UUID lookup. */
    @SuppressWarnings("unchecked")
    private static AutoCloseable online(JavaTickFixture fixture) throws ReflectiveOperationException {
        var manager = CultAPI.INSTANCE.getNetworkManager();
        var connectionsField = CultNetworkManager.class.getDeclaredField("connections");
        connectionsField.setAccessible(true);
        var connections = connectionsField.get(manager);
        var indexField = connections.getClass().getDeclaredField("currentByUuid");
        indexField.setAccessible(true);
        var index = (Map<UUID, CultConnection>) indexField.get(connections);
        index.put(fixture.player.playerUUID, fixture.fixture.connection);
        return () -> index.remove(fixture.player.playerUUID, fixture.fixture.connection);
    }

    private static Sender sender(JavaTickFixture fixture) {
        Sender sender = mock(Sender.class);
        when(sender.getPlatformPlayer()).thenReturn(fixture.player.user.getPlayer());
        when(sender.getUniqueId()).thenReturn(fixture.player.playerUUID);
        when(sender.hasPermission("cult.debug")).thenReturn(true);
        return sender;
    }

    private static void execute(IsolatedCommandManager manager, Sender sender, String arguments) {
        manager.commandExecutor()
                .executeCommand(sender, "cult debug uncertainty " + arguments)
                .join();
    }
}
