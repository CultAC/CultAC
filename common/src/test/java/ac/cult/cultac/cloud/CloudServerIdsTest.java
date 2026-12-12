package ac.cult.cultac.cloud;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class CloudServerIdsTest {
    @Test
    void theDefaultTemplateNamesTheProxyAndTheBackend() {
        assertEquals("edge-1.lobby", CloudServerIds.resolve(CloudSettings.DEFAULT_SERVER_ID, "edge-1", "lobby"));
    }

    @Test
    void aDrainSuffixFollowsTheIdWithinItsLength() {
        assertEquals("edge-1.lobby", CloudServerIds.withSuffix("edge-1.lobby", ""));
        assertEquals("edge-1.lobby-drain-1a2b3c4d", CloudServerIds.withSuffix("edge-1.lobby", "-drain-1a2b3c4d"));
        String id = CloudServerIds.withSuffix("x".repeat(CloudServerIds.MAX_LENGTH), "-drain-1a2b3c4d");
        assertEquals(CloudServerIds.MAX_LENGTH, id.length());
        assertTrue(id.endsWith("x-drain-1a2b3c4d"));
    }

    @Test
    void idsKeepToTheServicesAlphabetAndLength() {
        assertEquals("edge-1.survival_2-", CloudServerIds.resolve("{proxy}.{server}", "Edge 1", "Survival_2!"));
        assertEquals("a.b", CloudServerIds.resolve("{proxy}.{server}", "..a", "b"));
        String id = CloudServerIds.resolve("{server}", "", "x".repeat(300));
        assertNotNull(id);
        assertEquals(CloudServerIds.MAX_LENGTH, id.length());
        assertNull(CloudServerIds.resolve("{server}", "", "!!!"));
    }

    @Test
    void dotsInANameNeverMoveTheSeparator() {
        assertEquals("edge-a.b", CloudServerIds.resolve(CloudSettings.DEFAULT_SERVER_ID, "edge.a", "b"));
        assertEquals("edge.a-b", CloudServerIds.resolve(CloudSettings.DEFAULT_SERVER_ID, "edge", "a.b"));
        assertEquals("edge.a.b", CloudServerIds.resolve("{proxy}.a.{server}", "edge", "b"));
    }

    @Test
    void aCollisionNamesOnlyTheValuesTheTemplateUses() {
        assertEquals(CloudServerIds.input("{server}", "a", "x"), CloudServerIds.input("{server}", "b", "x"));
        assertNotEquals(
                CloudServerIds.input("{proxy}.{server}", "a", "x"), CloudServerIds.input("{proxy}.{server}", "b", "x"));
    }
}
