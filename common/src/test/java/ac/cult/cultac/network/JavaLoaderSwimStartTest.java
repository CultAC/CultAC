package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ac.cult.cultac.checks.impl.misc.ClientBrand;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.ClientVersionFixtures;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.utils.nmsutil.JavaLoaderFluids;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The eye and feet a mod loader's Entity#updateSwimming needs for a swim. */
class JavaLoaderSwimStartTest {
    @ParameterizedTest
    @CsvSource({
        "V_1_20_5,forge,false",
        "V_1_20_5,neoforge,false",
        "V_1_21,forge,true",
        "V_1_21,neoforge,true",
        "V_26_3,forge,true",
        "V_26_3,neoforge,true",
        "V_26_4,forge,false",
        "V_26_3,fabric,false"
    })
    void theSampledEyeStartsALoadersSwim(ClientVersion version, String brand, boolean starts)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_26_3)) {
            ClientVersionFixtures.setClientVersion(f.player, version);
            f.player.checkManager.getCheck(ClientBrand.class).restore(brand);
            assertEquals(starts, f.player.loaderFluids.startsSwim(false, true, true));
            assertFalse(f.player.loaderFluids.startsSwim(false, false, true));
        }
    }

    /** What ends the possibility of a client that stayed out of the swim: every rule it may follow resumed it. */
    @ParameterizedTest
    @CsvSource({
        "V_26_3,fabric,true,false",
        "V_26_3,forge,true,true",
        "V_1_21_7,neoforge,true,true",
        "V_1_21_9,neoforge,false,true",
        "V_26_3,neoforge,false,true",
        "V_26_3,fabric neoforge:register,false,false",
        "V_1_21_11,fabric forge:handshake,true,false"
    })
    void aSwimIsCertainOnlyByEveryRule(ClientVersion version, String claim, boolean olderEye, boolean sampledEye)
            throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            JavaSwimStartVersionsTest.claim(f, claim);
            assertEquals(olderEye, f.player.loaderFluids.mustStartSwim(true, false, true));
            assertEquals(sampledEye, f.player.loaderFluids.mustStartSwim(false, true, true));
            assertTrue(f.player.loaderFluids.mustStartSwim(true, true, true));
        }
    }

    @Test
    void aBedrockPlayerStartsOnTheOlderEyeAndWaterAtItsFeet() {
        CultPlayer player = mock(CultPlayer.class);
        when(player.isBedrockMovement()).thenReturn(true);
        when(player.getClientVersion()).thenReturn(ClientVersion.V_26_3);
        var fluids = new JavaLoaderFluids(player);
        assertTrue(fluids.startsSwim(true, false, true));
        assertFalse(fluids.startsSwim(false, true, true));
        assertFalse(fluids.startsSwim(true, true, false));
        assertFalse(fluids.mayStartSwimOnSampledEye());
        assertFalse(fluids.swimStartOpen());
    }
}
