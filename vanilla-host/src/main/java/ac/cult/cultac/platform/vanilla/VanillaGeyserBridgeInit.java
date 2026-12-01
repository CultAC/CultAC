package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.bridge.GeyserBedrockBridgeRuntime;
import ac.cult.cultac.manager.init.start.StartableInitable;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.floodgate.GeyserPresence;

/** Starts the Bedrock bridge for a Geyser that runs inside this server (Geyser-Fabric). */
final class VanillaGeyserBridgeInit implements StartableInitable {
    @Override
    public void start() {
        if (!GeyserPresence.installed()) return;
        try {
            GeyserBedrockBridgeRuntime.start();
            // The server's packets are owned by I/O, except Bedrock sessions on Geyser's tick loop.
            if (GeyserBedrockBridgeRuntime.isRunning()) {
                CultAPI.INSTANCE.getNetworkManager().setPacketOwnerResolver(GeyserBedrockBridgeRuntime::packetOwner);
            }
        } catch (LinkageError error) {
            LogUtil.warn("Unable to start the Geyser Bedrock movement bridge: " + error);
        }
    }
}
