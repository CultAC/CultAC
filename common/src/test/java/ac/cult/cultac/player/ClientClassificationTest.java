package ac.cult.cultac.player;

import static ac.cult.cultac.player.ClientClassification.Type.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class ClientClassificationTest {
    @Test
    void brandNames() {
        String[] brands = {
            "vanilla",
            "fabric",
            "forge",
            "neoforge",
            "quilt",
            "lunarclient:v2.23.5-2643",
            "badlion",
            "feather",
            "labymod",
            "custom"
        };
        var types = List.of(VANILLA, FABRIC, FORGE, NEOFORGE, QUILT, LUNAR, BADLION, FEATHER, LABYMOD, UNKNOWN);
        for (int i = 0; i < brands.length; i++) assertEquals(types.get(i), ClientClassification.brandType(brands[i]));
    }

    @Test
    void publicChannelIdentifiers() {
        assertEquals(FABRIC, ClientClassification.channelType(List.of("fabric:registry/sync/direct")));
        assertEquals(FORGE, ClientClassification.channelType(List.of("fml:handshake", "forge:main")));
        assertEquals(FORGE, ClientClassification.channelType(List.of("FML|HS", "FML", "FORGE")));
        assertEquals(NEOFORGE, ClientClassification.channelType(List.of("neoforge:register")));
        assertEquals(LUNAR, ClientClassification.channelType(List.of("lunar:apollo", "lunarclient:pm")));
        assertEquals(BADLION, ClientClassification.channelType(List.of("badlion:mods")));
        assertEquals(LABYMOD, ClientClassification.channelType(List.of("labymod3:main")));
        assertEquals(UNSET, ClientClassification.channelType(List.of("c:register", "minecraft:brand")));
    }

    @Test
    void summaryNamesBrandThenOtherChannelFamiliesAndMod() {
        assertEquals("Fabric", new ClientClassification(FABRIC, FABRIC, UNSET).summary());
        assertEquals("Vanilla", new ClientClassification(VANILLA, UNSET, UNSET).summary());
        assertEquals(
                "Lunar (channels: Fabric, Lunar)",
                new ClientClassification(LUNAR, UNKNOWN, LUNAR, List.of(FABRIC, LUNAR)).summary());
        assertEquals(
                "Unknown (channels: Fabric; mod: Lunar)",
                new ClientClassification(UNKNOWN, FABRIC, LUNAR).summary());
        assertEquals("None", new ClientClassification(VANILLA, UNSET, UNSET).channelLabel());
        assertEquals("NeoForge", NEOFORGE.label());
    }
}
