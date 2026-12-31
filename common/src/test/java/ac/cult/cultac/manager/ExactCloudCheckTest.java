package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.StampedConfig;
import ac.cult.cultac.checks.impl.cloud.CloudAutomation;
import ac.cult.cultac.checks.impl.cloud.CloudCombat;
import ac.cult.cultac.checks.impl.cloud.CloudCombatExperimental;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheck;
import ac.cult.cultac.checks.impl.cloud.CloudFlagCheckTest;
import ac.cult.cultac.checks.verdict.FlagOutcome;
import ac.cult.cultac.manager.datastore.DataStoreLifecycle;
import ac.cult.cultac.manager.datastore.StorageWriteHooks;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

/** Entries for exactly one cloud check, {@code =cloud:<name>}, and the flags whose exact cloud check the service told. */
class ExactCloudCheckTest {
    private EmbeddedChannel channel;
    private CultPlayer player;
    private PlatformPlayer staff;
    private CommandRecorder platform;
    private final Map<String, Object> settings = new HashMap<>(Map.of(
            "test-mode",
            true,
            "alerts-format",
            "%check_name% x%vl% of %group_flags% by %stable_key%",
            CheckNames.PUNISHMENTS_KEY,
            CheckNames.LATEST));

    @BeforeEach
    void connect() throws ReflectiveOperationException {
        OfflineCultTestBootstrap.installConfig();
        channel = new EmbeddedChannel();
        player = new CultPlayer(TestUsers.create(new User.Profile(UUID.randomUUID(), "Flagged"), channel));
        // Test mode sends a player their own alerts.
        staff = mock(PlatformPlayer.class);
        player.platformPlayer = staff;
        platform = new CommandRecorder();
    }

    @AfterEach
    void disconnect() throws ReflectiveOperationException {
        platform.close();
        player.onRemove();
        channel.finishAndReleaseAll();
    }

    @Test
    void anEntryCountsOnlyFlagsOfThatCloudCheckWhateverItsCategoryAndCase() {
        group(List.of("=cloud:AimAssist 1"), "3:0 ban probe");

        for (int i = 0; i < 3; i++) {
            raise(CloudCombat.class, "AimAssist 11");
            raise(CloudCombat.class, "AimAssist1");
            raise(CloudCombat.class, "Aim");
            raise(CloudCombat.class, null);
        }
        raise(CloudCombat.class, "AimAssist 1");
        raise(CloudAutomation.class, "aimassist 1");
        assertEquals(List.of(), platform.ran);

        raise(CloudCombat.class, "AIMASSIST 1");
        assertEquals(List.of("ban probe"), platform.ran);
    }

    @Test
    void anEntryForACategoryCountsItsFlagsWithAndWithoutAnExactCheck() {
        group(List.of("CloudCombat"), "4:0 ban probe");

        raise(CloudCombat.class, "AimAssist 1");
        raise(CloudCombat.class, null);
        raise(CloudAutomation.class, "Chest Stealer 1");
        raise(CloudCombat.class, "A Check Of Next Year 7");
        assertEquals(List.of(), platform.ran);

        raise(CloudCombat.class, "AimAssist 1");
        assertEquals(List.of("ban probe"), platform.ran);
    }

    @Test
    void anAlertNamesTheExactCheckWhereTheServiceToldIt() {
        group(List.of("Cloud"), "1:1 [alert]");

        raise(CloudCombat.class, null);
        raise(CloudCombat.class, "AimAssist 1");
        raise(CloudAutomation.class, "Chest Stealer 1");
        raise(CloudCombat.class, "aimassist 1");

        assertEquals(
                List.of(
                        "CloudCombat x1 of CloudCombat x1 by cult.cloud.combat",
                        "AimAssist 1 x1 of AimAssist 1 x1, CloudCombat x1 by cult.cloud.combat",
                        "Chest Stealer 1 x1 of AimAssist 1 x1, Chest Stealer 1 x1, CloudCombat x1"
                                + " by cult.cloud.automation",
                        "aimassist 1 x2 of AimAssist 1 x2, Chest Stealer 1 x1, CloudCombat x1 by cult.cloud.combat"),
                alerts());
    }

    @ParameterizedTest
    @ValueSource(strings = {"=cloud:AimAssist 1", "=CloudCombatExperimental", "Cloud"})
    void anExperimentalFlagNeverCountsTowardAConsoleCommand(String entry) {
        group(List.of(entry, "=cloud:AimAssist 1"), "1:1 [alert]", "1:1 kick probe", "2:0 ban probe");

        for (int i = 0; i < 3; i++) raise(CloudCombatExperimental.class, "AimAssist 1");
        assertEquals(3, alerts().size());
        assertEquals(List.of(), platform.ran);

        raise(CloudCombat.class, "AimAssist 1");
        assertEquals(List.of("kick probe"), platform.ran);
        raise(CloudCombatExperimental.class, "AimAssist 1");
        assertEquals(List.of("kick probe"), platform.ran);
        raise(CloudCombat.class, "AimAssist 1");
        assertEquals(List.of("kick probe", "kick probe", "ban probe"), platform.ran);
        assertEquals(6, alerts().size());
    }

    @Test
    void anExclusionLeavesOutThatCloudCheckAlone() {
        group(List.of("Cloud", "CloudCombat", "!=cloud:AimAssist 1"), "2:0 ban probe");

        for (int i = 0; i < 3; i++) raise(CloudCombat.class, "aimassist 1");
        raise(CloudCombat.class, "KillAura 2");
        assertEquals(List.of(), platform.ran);

        raise(CloudCombat.class, null);
        assertEquals(List.of("ban probe"), platform.ran);
    }

    @Test
    void whileUnheldChecksAreSkippedOnlyFlagsAGroupHoldsAreTaken() {
        settings.put(Check.SKIP_UNHELD_KEY, true);
        group(List.of("=cloud:AimAssist 1"), "1:1 [alert]");
        for (String name : CloudFlagCheckTest.NAMES) {
            CloudFlagCheck check = player.checkManager.getCheck(CloudFlagCheck.of(name));
            assertTrue(check.isEnabled(), name);
            assertTrue(check.raise("AimAssist 1"), name);
            assertFalse(check.raise("KillAura 2"), name);
            assertFalse(check.raise(), name);
            assertEquals(1, check.violations, 0, name);
        }
        assertEquals(CloudFlagCheckTest.NAMES.size(), alerts().size());

        group(List.of("Timer", "!=cloud:AimAssist 1"), "1:1 [alert]");
        CloudFlagCheck unheld = player.checkManager.getCheck(CloudCombat.class);
        assertFalse(unheld.isEnabled());
        assertFalse(unheld.raise("AimAssist 1"));

        group(List.of("CloudCombat"), "1:1 [alert]");
        assertTrue(unheld.raise("KillAura 2"));
        assertTrue(unheld.raise());

        // A group without a command that may run for a check holds it all the same.
        group(List.of("CloudCombatExperimental"), "1:1 kick probe");
        CloudFlagCheck experimental = player.checkManager.getCheck(CloudCombatExperimental.class);
        assertTrue(experimental.raise());
        assertTrue(experimental.raise("AimAssist 1"));
        assertEquals(List.of(), platform.ran);

        // As a plugin holds a check no group does.
        unheld.setEnabled(true);
        assertTrue(unheld.raise());
    }

    @Test
    void aBanIsCausedByEachExactCheckOnItsOwn() throws ReflectiveOperationException {
        group(List.of("CloudAutomation", "=cloud:AimAssist 1"), "100:0 ban probe");
        raise(CloudCombat.class, "AimAssist 1");
        raise(CloudCombat.class, "AimAssist 1");
        raise(CloudCombat.class, "KillAura 2");
        raise(CloudAutomation.class, "Chest Stealer 1");
        raise(CloudAutomation.class, null);

        List<BanCause> causes = new ArrayList<>(PunishmentManager.causes(groups().getFirst()));
        causes.sort(Comparator.comparing(BanCause::check));
        assertEquals(
                List.of(
                        new BanCause("AimAssist 1", "cult.cloud.combat", 2),
                        new BanCause("Chest Stealer 1", "cult.cloud.automation", 1),
                        new BanCause("CloudAutomation", "cult.cloud.automation", 1)),
                causes);
    }

    @Test
    void aCommandThatWaitsForAServerRunsForItsExactCheck() throws ReflectiveOperationException {
        group(List.of("=cloud:AimAssist 1"), "2:0 ban probe for %check_name%");
        platform.reachable = false;
        raise(CloudCombat.class, "AimAssist 1");
        raise(CloudCombat.class, "AimAssist 1");
        Delivery waiting = groups().getFirst().commands.getFirst().waiting;
        assertEquals("AimAssist 1", waiting.cloudCheck());
        assertEquals("cult.cloud.combat", waiting.checkKey());

        platform.reachable = true;
        player.punishmentManager.deliverWaiting();
        assertEquals(List.of("ban probe for AimAssist 1"), platform.ran);
    }

    @Test
    void aFlagThatWaitsForAVerdictKeepsItsExactCheck() {
        List<FlagOutcome> outcomes = new ArrayList<>();
        player.setFlagArbiter((flagged, verbose, prospective, outcome) -> outcomes.add(outcome));
        group(List.of("=cloud:AimAssist 1"), "1:1 say %check_name% x%vl%");
        raise(CloudCombat.class, "AimAssist 1");
        raise(CloudCombat.class, "KillAura 2");
        raise(CloudCombat.class, "AimAssist 1");
        assertEquals(List.of(), platform.ran);

        outcomes.forEach(FlagOutcome::commit);
        assertEquals(List.of("say AimAssist 1 x1", "say AimAssist 1 x2"), platform.ran);
    }

    @Test
    void aHistoryRowStaysOneOfTheCategory() throws ReflectiveOperationException {
        StorageWriteHooks history = mock(StorageWriteHooks.class);
        DataStoreLifecycle lifecycle =
                new DataStoreLifecycle(CultAPI.INSTANCE.getGrimPlugin(), CultAPI.INSTANCE.getBackendRegistry());
        Object shared = field(DataStoreLifecycle.class, "shared").get(lifecycle);
        field(shared.getClass(), "liveWriteHooks").set(shared, history);
        Field stored = field(CultAPI.class, "dataStoreLifecycle");
        Object original = stored.get(CultAPI.INSTANCE);
        stored.set(CultAPI.INSTANCE, lifecycle);
        try {
            group(List.of("CloudCombat"), "1:1 [log]");
            raise(CloudCombat.class, "AimAssist 1");
            raise(CloudCombat.class, null);
            raise(CloudCombat.class, "KillAura 2");
        } finally {
            stored.set(CultAPI.INSTANCE, original);
        }
        Check category = player.checkManager.getCheck(CloudCombat.class);
        for (double vl = 1; vl <= 3; vl++)
            verify(history).recordFlag(any(), eq(category), eq(vl), eq(""), anyLong(), any());
    }

    @Test
    void theNameIsShownAsWritten() {
        settings.put("alerts-format", "%check_name%");
        group(List.of("CloudCombat"), "1:1 [alert]", "1:1 say %check_name%");
        String name = "<red>Reach & %vl% &cHits";
        raise(CloudCombat.class, name);
        assertEquals(List.of(name), alerts());
        assertEquals(List.of("say \\<red>Reach & 1 &cHits"), platform.ran);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"", "  ", "two\nlines", "12345678901234567890123456789012345678901234567890123456789012345"})
    void aNameNoCheckCanHaveCountsAsNone(String name) {
        settings.put("alerts-format", "%check_name%");
        group(List.of("CloudCombat"), "1:1 [alert]");
        raise(CloudCombat.class, name);
        assertEquals(List.of("CloudCombat"), alerts());
    }

    /** Loads one group that holds {@code checks} and runs {@code commands}. */
    private void group(List<String> checks, String... commands) {
        settings.put(
                "Punishments", List.of(new LinkedHashMap<>(Map.of("checks", checks, "commands", List.of(commands)))));
        player.punishmentManager.reload(StampedConfig.of(settings));
        clearInvocations(staff);
    }

    private void raise(Class<? extends CloudFlagCheck> category, String cloudCheck) {
        assertTrue(player.checkManager.getCheck(category).raise(cloudCheck));
    }

    @SuppressWarnings("unchecked")
    private List<PunishGroup> groups() throws ReflectiveOperationException {
        return (List<PunishGroup>) field(PunishmentManager.class, "groups").get(player.punishmentManager);
    }

    private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /** The alerts sent since the group was loaded, as text. */
    private List<String> alerts() {
        ArgumentCaptor<Component> sent = ArgumentCaptor.forClass(Component.class);
        verify(staff, atLeast(0)).sendMessage(sent.capture());
        return sent.getAllValues().stream()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .toList();
    }
}
