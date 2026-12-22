package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.player.CultPlayer;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AlertModulesTest {
    @Test
    void numericNamesResolveDirectlyAndInNestedModulesWithoutKeyCollisions() {
        var modules = AlertModules.read("""
                123: {actions: [{type: LOG}]}
                TEXT: {actions: [{type: MODULE, module: 123}]}
                """, warning -> fail(warning));
        assertEquals(AlertModules.Type.LOG, modules.lookup("[123]").getFirst().type());
        assertEquals(modules.lookup("[123]"), modules.lookup("[TEXT]"));
        assertThrows(IllegalArgumentException.class, () -> AlertModules.read("""
                123: {actions: [{type: LOG}]}
                "123": {actions: []}
                """, warning -> fail(warning)));
    }

    @Test
    void previewWaitsForPlayerOwnerAndAllDeliveryReportsIncludingFailures() {
        var modules = AlertModules.read("""
                TEXT:
                  actions:
                    - {type: DISCORD, template: one}
                    - {type: DISCORD, template: two}
                    - {type: DISCORD, template: three}
                """, warning -> fail(warning));
        var player = mock(CultPlayer.class);
        var sender = mock(Sender.class);
        var discord = mock(DiscordManager.class);
        var first = new CompletableFuture<Boolean>();
        var second = new CompletableFuture<Boolean>();
        when(discord.sendTemplate("one", player, "test=true", "Test", 1, true)).thenReturn(first);
        when(discord.sendTemplate("two", player, "test=true", "Test", 1, true)).thenReturn(second);
        when(discord.sendTemplate("three", player, "test=true", "Test", 1, true))
                .thenThrow(new IllegalStateException());
        var done = modules.preview("TEXT", player, sender, discord);
        var task = ArgumentCaptor.forClass(Runnable.class);
        verify(player).runSafely(task.capture());
        assertFalse(done.isDone());
        task.getValue().run();
        verify(sender).sendMessage(Component.text("Discord three: failed"));
        second.completeExceptionally(new IllegalStateException());
        verify(sender).sendMessage(Component.text("Discord two: failed"));
        assertFalse(done.isDone());
        first.complete(true);
        assertTrue(done.isDone());
        done.join();
        verify(sender).sendMessage(Component.text("Discord one: sent"));
    }

    @Test
    void staffChatUsesTheVerbosePathAndOnlyUiActionsRedirectInTestMode() {
        var steps = AlertModules.read("""
                TEXT:
                  actions:
                    - {type: CHAT, target: STAFF, message: "flag %vl%"}
                    - {type: TITLE, message: "flag"}
                    - {type: LOG}
                """, warning -> fail(warning)).lookup("[TEXT]");
        var chat = new ParsedCommand(5, 1, "[TEXT]", null, steps.getFirst());
        assertEquals("flag %vl%", chat.alertFormat);
        assertEquals("[alert]", chat.action());
        assertFalse(chat.custom());
        assertTrue(chat.builtin());
        assertEquals(AlertModules.Target.STAFF, steps.getFirst().effectiveTarget(false));
        assertEquals(AlertModules.Target.PLAYER, steps.getFirst().effectiveTarget(true));
        assertEquals(AlertModules.Target.PLAYER, steps.get(1).effectiveTarget(true));
        assertEquals(AlertModules.Target.STAFF, steps.getLast().effectiveTarget(true));
    }

    @Test
    void expandsReferencesAndPreservesCooldownAndBanSemantics() {
        var modules = AlertModules.read("""
                TEXT:
                  cooldown: 200
                  actions:
                    - {type: MODULE, module: SUB}
                    - {type: DISCORD, template: violation}
                SUB:
                  actions:
                    - {type: CHAT, target: PERMISSION, permission: cult.mod, message: "%player%"}
                    - {type: COMMAND, command: "[ban] plugin punish %player%"}
                """, fail -> fail(fail));
        var steps = modules.lookup("[TEXT]");
        assertEquals(3, steps.size());
        var chat = new ParsedCommand(2, 3, "[TEXT]", null, steps.getFirst());
        assertTrue(chat.custom());
        assertTrue(chat.ready(100));
        assertFalse(chat.ready(299));
        assertTrue(chat.ready(300));
        var ban = new ParsedCommand(2, 3, steps.get(1).line("[TEXT]"), null, steps.get(1));
        assertFalse(ban.custom());
        assertTrue(ban.bans);
        assertEquals("plugin punish %player%", ban.command);
        assertEquals("violation", steps.getLast().template());
    }

    @Test
    void invalidModulesAreIsolatedAndReservedNamesRemainAvailable() {
        var warnings = new ArrayList<String>();
        var modules = AlertModules.read("""
                loop:
                  actions: [{type: MODULE, module: loop}]
                bad:
                  actions: [{type: CHAT, target: PERMISSION, message: secret}]
                alert:
                  actions: []
                valid:
                  actions: [{type: LOG}]
                """, warnings::add);
        assertEquals(3, warnings.size());
        assertNull(modules.lookup("[loop]"));
        assertEquals(1, modules.lookup("[valid]").size());
        assertTrue(AlertModules.isReference("[Missing]"));
        assertFalse(AlertModules.isReference("[alert:custom]"));
        assertFalse(AlertModules.isReference("[webhook]"));
        assertFalse(AlertModules.isReference("[ban] ban Steve"));
    }
}
