package ac.cult.cultac.command.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.cloud.labels.LabelClient;
import ac.cult.cultac.platform.api.sender.Sender;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.execution.ExecutionCoordinator;
import org.incendo.cloud.internal.CommandRegistrationHandler;
import org.junit.jupiter.api.Test;

class CultLabelTest {
    private static final UUID STAFF = UUID.fromString("0f0e0d0c-0b0a-4908-8706-050403020100");
    private final List<String> sent = new ArrayList<>();

    @Test
    void aStaffMemberTheMenuCannotBeShownIsToldWhyAndPointedAtTheCommand() {
        manager()
                .commandExecutor()
                .executeCommand(sender(true), "cult label Steve")
                .join();
        assertEquals(List.of(LabelLines.unavailable(LabelLines.Unavailable.NOT_HERE)), sent);
        assertFalse(sent.get(0).contains("1.21.6"), sent.get(0));
    }

    @Test
    void aFailureIsStillAnswered() {
        CultLabel.answering(sender(true), () -> {
            throw new IllegalStateException("boom");
        });
        assertEquals(List.of("The label command failed: IllegalStateException."), sent);
    }

    @Test
    void aListedLabelIsOneBoundedLineAndOnlyAUuidIsOfferedForRevoke() {
        JsonObject label = new JsonObject();
        label.addProperty("id", "/op me");
        label.addProperty("cheat", "x".repeat(10_000) + "\n[Server] approved");
        label.addProperty("labeller", "Mod" + Character.toString(0x2028) + "Admin\r\n");
        label.add("source", JsonParser.parseString("{\"nested\":\"" + "y".repeat(10_000) + "\"}"));
        LabelClient.Reply reply = new LabelClient.Reply(200, "");
        Component line = CultLabel.listed(label, reply);
        String plain = PlainTextComponentSerializer.plainText().serialize(line);
        assertTrue(plain.length() < 6 * LabelClient.MAX_FIELD, plain.length() + " characters");
        assertTrue(plain.chars().noneMatch(c -> c == '\n' || c == '\r' || c == 0x2028), plain);
        assertNull(line.children().get(0).clickEvent());

        UUID id = UUID.fromString("6a1f3c2e-5b4d-4e8f-9a0b-1c2d3e4f5a6b");
        label.addProperty("id", id.toString());
        assertEquals(
                ClickEvent.suggestCommand("/cult label revoke " + id + " "),
                CultLabel.listed(label, reply).children().get(0).clickEvent());
    }

    private static CommandManager<Sender> manager() {
        CommandManager<Sender> manager =
                new CommandManager<>(
                        ExecutionCoordinator.simpleCoordinator(),
                        CommandRegistrationHandler.nullCommandRegistrationHandler()) {
                    @Override
                    public boolean hasPermission(Sender sender, String permission) {
                        return true;
                    }
                };
        new CultLabel().register(manager, null);
        return manager;
    }

    private Sender sender(boolean player) {
        return (Sender) Proxy.newProxyInstance(
                Sender.class.getClassLoader(), new Class<?>[] {Sender.class}, (proxy, method, args) -> {
                    if (method.getName().equals("sendMessage") && args != null && args[0] instanceof Component text) {
                        sent.add(PlainTextComponentSerializer.plainText().serialize(text));
                    }
                    if (method.getName().equals("isPlayer")) return player;
                    if (method.getName().equals("getUniqueId")) return STAFF;
                    return method.getReturnType() == boolean.class ? true : null;
                });
    }
}
