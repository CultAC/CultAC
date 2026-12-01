package ac.cult.cultac.platform.geyser;

import java.util.Locale;
import org.geysermc.geyser.GeyserImpl;
import org.geysermc.geyser.api.command.CommandSource;
import org.geysermc.geyser.command.GeyserCommandSource;

/** Runs a command through Geyser's own command registry: the only commands a Geyser process has. */
final class GeyserCommandRunner {
    private GeyserCommandRunner() {}

    static boolean known(String command) {
        String root = command.startsWith("/") ? command.substring(1) : command;
        root = root.split(" ", 2)[0].toLowerCase(Locale.ROOT);
        return GeyserImpl.getInstance().commandRegistry().rootCommands().contains(root);
    }

    static void run(CommandSource source, String command) {
        String line = command.startsWith("/") ? command.substring(1) : command;
        GeyserImpl.getInstance().commandRegistry().runCommand((GeyserCommandSource) source, line);
    }
}
