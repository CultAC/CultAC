package ac.cult.cultac.network.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.protocol.ProtocolVersion;
import org.junit.jupiter.api.Test;

class ClientVersionTest {

    @Test
    void theNewestSupportedProtocolResolvesToItsRelease() {
        assertEquals(ClientVersion.V_26_3, ClientVersion.fromProtocolVersion(777));
        assertEquals("26.3", ClientVersion.fromProtocolVersion(777).getReleaseName());
    }

    @Test
    void aProtocolBetweenTwoReleasesResolvesToTheOlderOne() {
        assertEquals(ClientVersion.V_1_19, ClientVersion.fromProtocolVersion(760));
    }

    @Test
    void aProtocolAboveTheNewestSupportedIsHigherThanSupported() {
        assertEquals(ClientVersion.HIGHER_THAN_SUPPORTED_VERSIONS, ClientVersion.fromProtocolVersion(780));
    }

    @Test
    void bothNumbersOf26_4_1ResolveToIt() {
        assertEquals(ClientVersion.V_26_4_1, ClientVersion.fromProtocolVersion(779));
        assertEquals("26.4.1", ClientVersion.fromProtocolVersion(779).getReleaseName());
        assertEquals(
                ClientVersion.V_26_4_1, ClientVersion.fromProtocolVersion(ProtocolVersion.V26_4_1_SECOND_PROTOCOL));
    }

    @Test
    void bothNumbersOf26_4ResolveToIt() {
        assertEquals(ClientVersion.V_26_4, ClientVersion.fromProtocolVersion(778));
        assertEquals("26.4", ClientVersion.fromProtocolVersion(778).getReleaseName());
        assertEquals(ClientVersion.V_26_4, ClientVersion.fromProtocolVersion(ProtocolVersion.V26_4_SECOND_PROTOCOL));
    }

    @Test
    void theNeighboursOf26_4sSecondNumberAreHigherThanSupported() {
        int second = ProtocolVersion.V26_4_SECOND_PROTOCOL;
        assertEquals(ClientVersion.HIGHER_THAN_SUPPORTED_VERSIONS, ClientVersion.fromProtocolVersion(second + 1));
        assertEquals(ClientVersion.HIGHER_THAN_SUPPORTED_VERSIONS, ClientVersion.fromProtocolVersion(second - 1));
    }
}
