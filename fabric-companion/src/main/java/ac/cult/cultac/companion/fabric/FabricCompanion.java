package ac.cult.cultac.companion.fabric;

import ac.cult.cultac.companion.bridge.CompanionLogs;
import ac.cult.cultac.companion.bridge.VanillaCompanion;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;

/** The CultAC companion as a Fabric mod: starts with the server and stops before it does. */
public final class FabricCompanion implements DedicatedServerModInitializer {
    private static final Logger LOGGER = CompanionLogs.logger("CultAC-Companion");

    private VanillaCompanion companion;

    @Override
    public void onInitializeServer() {
        if (FabricLoader.getInstance().isModLoaded("cultac")) {
            LOGGER.severe("CultAC is installed on this server; the CultAC companion replaces it and will not start."
                    + " Remove one of them.");
            return;
        }
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            try {
                companion = VanillaCompanion.start(
                        server, FabricLoader.getInstance().getConfigDir().resolve("cultac-companion"), LOGGER);
            } catch (Exception | LinkageError failure) {
                LOGGER.log(Level.SEVERE, "The CultAC companion failed to start; the bridge stays disabled", failure);
            }
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            if (companion != null) companion.stop();
            companion = null;
        });
    }
}
