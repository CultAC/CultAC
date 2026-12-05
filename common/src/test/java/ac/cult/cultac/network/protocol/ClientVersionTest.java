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
    void olderProtocolsResolveToTheirRelease() {
        assertEquals(ClientVersion.V_26_2, ClientVersion.fromProtocolVersion(776));
        assertEquals(ClientVersion.V_1_21_11, ClientVersion.fromProtocolVersion(774));
        assertEquals(ClientVersion.V_1_8, ClientVersion.fromProtocolVersion(47));
    }

    @Test
    void aProtocolBetweenTwoReleasesResolvesToTheOlderOne() {
        assertEquals(ClientVersion.V_1_19, ClientVersion.fromProtocolVersion(760));
    }

    @Test
    void aProtocolAboveTheNewestSupportedIsHigherThanSupported() {
        assertEquals(ClientVersion.HIGHER_THAN_SUPPORTED_VERSIONS, ClientVersion.fromProtocolVersion(779));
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
