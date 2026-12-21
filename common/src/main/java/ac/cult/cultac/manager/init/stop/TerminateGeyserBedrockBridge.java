package ac.cult.cultac.manager.init.stop;

import ac.cult.cultac.bedrock.bridge.GeyserBedrockBridgeRuntime;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.floodgate.GeyserPresence;

public class TerminateGeyserBedrockBridge implements StoppableInitable {
    @Override
    public void stop() {
        if (!GeyserPresence.installed()) return;
        try {
            GeyserBedrockBridgeRuntime.stop();
        } catch (LinkageError error) {
            LogUtil.warn("Unable to stop the Geyser Bedrock movement bridge cleanly: "
                    + error.getClass().getSimpleName());
        }
    }
}
