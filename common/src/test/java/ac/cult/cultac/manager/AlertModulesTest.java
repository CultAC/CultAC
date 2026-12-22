package ac.cult.cultac.manager;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class AlertModulesTest {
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
