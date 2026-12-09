package ac.cult.cultac.companion.sponge;

import ac.cult.cultac.companion.bridge.CompanionLogs;
import ac.cult.cultac.companion.bridge.VanillaCompanion;
import com.google.inject.Inject;
import java.nio.file.Path;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.api.Server;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.config.ConfigDir;
import org.spongepowered.api.event.Listener;
import org.spongepowered.api.event.lifecycle.StartedEngineEvent;
import org.spongepowered.api.event.lifecycle.StoppingEngineEvent;
import org.spongepowered.plugin.builtin.jvm.Plugin;

/** The CultAC companion as a Sponge plugin: starts with the server and stops before it does. */
@Plugin("cultac_companion")
public final class SpongeCompanion {
    private static final Logger LOGGER = CompanionLogs.logger("CultAC-Companion");

    private final Path configDirectory;
    private VanillaCompanion companion;

    @Inject
    SpongeCompanion(@ConfigDir(sharedRoot = false) Path configDirectory) {
        this.configDirectory = configDirectory;
    }

    @Listener
    public void onStarted(StartedEngineEvent<Server> event) {
        if (Sponge.pluginManager().plugin("cultac").isPresent()) {
            LOGGER.severe("CultAC is installed on this server; the CultAC companion replaces it and will not start."
                    + " Remove one of them.");
            return;
        }
        try {
            companion = VanillaCompanion.start((MinecraftServer) event.engine(), configDirectory, LOGGER);
        } catch (Exception | LinkageError failure) {
            LOGGER.log(Level.SEVERE, "The CultAC companion failed to start; the bridge stays disabled", failure);
        }
    }

    @Listener
    public void onStopping(StoppingEngineEvent<Server> event) {
        if (companion != null) companion.stop();
        companion = null;
    }
}
