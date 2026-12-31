package ac.cult.cultac.player;

import ac.cult.cultac.checks.impl.aim.processor.AimProcessor;
import ac.cult.cultac.player.modprobe.ModProbeResult;
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * A player's client as {@code /cult profile} shows it: sensitivity in that command's percent scale, NaN until known
 * and for Bedrock; {@code fastMath} null for Bedrock. {@code channels} are the plugin channels the client registered or
 * used and {@code mods} the mods it reports, each sorted, both empty when not asked for. {@code modProbe} is how the
 * translation-key probe went and {@code probedMods} the mods it found, each as {@code id name}, sorted.
 */
public record ClientProfile(
        boolean bedrock,
        int protocol,
        String version,
        String brand,
        ClientClassification classification,
        double horizontalSensitivity,
        double verticalSensitivity,
        @Nullable Boolean fastMath,
        List<String> channels,
        List<String> mods,
        ModProbeResult.State modProbe,
        List<String> probedMods) {

    public ClientProfile(
            boolean bedrock,
            int protocol,
            String version,
            String brand,
            ClientClassification classification,
            double horizontalSensitivity,
            double verticalSensitivity,
            @Nullable Boolean fastMath,
            List<String> channels,
            List<String> mods) {
        this(
                bedrock,
                protocol,
                version,
                brand,
                classification,
                horizontalSensitivity,
                verticalSensitivity,
                fastMath,
                channels,
                mods,
                ModProbeResult.State.UNKNOWN,
                List.of());
    }

    public ClientProfile(
            boolean bedrock,
            int protocol,
            String version,
            String brand,
            ClientClassification classification,
            double horizontalSensitivity,
            double verticalSensitivity,
            @Nullable Boolean fastMath) {
        this(
                bedrock,
                protocol,
                version,
                brand,
                classification,
                horizontalSensitivity,
                verticalSensitivity,
                fastMath,
                List.of(),
                List.of());
    }

    /** {@code player}'s profile now, with its channels and mods when {@code lists}; on the player's packet thread. */
    public static ClientProfile of(CultPlayer player, boolean lists) {
        boolean bedrock = player.isBedrockMovement();
        double horizontal = Double.NaN;
        double vertical = Double.NaN;
        if (!bedrock) {
            AimProcessor aim = player.checkManager.getCheck(AimProcessor.class);
            if (aim != null) {
                AimProcessor.Sensitivity sensitivity = aim.sensitivitySnapshot();
                horizontal = sensitivity.horizontal() * 200;
                vertical = sensitivity.vertical() * 200;
            }
        }
        ModProbeResult probe = player.modProbe.result();
        return new ClientProfile(
                bedrock,
                player.getClientVersion().getProtocolVersion(),
                player.getVersionName(),
                player.getBrand(),
                player.getClientClassification(),
                horizontal,
                vertical,
                bedrock ? null : !player.isVanillaMath(),
                lists ? List.copyOf(player.pluginChannelManager.channels()) : List.of(),
                lists ? mods(player) : List.of(),
                lists ? probe.state() : ModProbeResult.State.UNKNOWN,
                lists ? probe.mods() : List.of());
    }

    /** The mods the client reports, each as {@code id name version type}, sorted. */
    private static List<String> mods(CultPlayer player) {
        var reported = player.clientMods;
        if (reported == null || reported.mods().isEmpty()) return List.of();
        List<String> mods = new ArrayList<>(reported.mods().size());
        for (var mod : reported.mods()) mods.add(mod.id() + " " + mod.name() + " " + mod.version() + " " + mod.type());
        mods.sort(null);
        return List.copyOf(mods);
    }
}
