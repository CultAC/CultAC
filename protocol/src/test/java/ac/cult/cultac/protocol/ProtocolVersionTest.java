package ac.cult.cultac.protocol;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.protocol.data.ModelBlockStates;
import ac.cult.cultac.protocol.data.ModelIdMappings;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.cultac.protocol.data.ProtocolData;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProtocolVersionTest {
    @Test
    void bothNumbersOf26_4ResolveToIt() {
        assertSame(ProtocolVersion.V26_4, ProtocolVersion.of(778));
        assertSame(ProtocolVersion.V26_4, ProtocolVersion.of(ProtocolVersion.V26_4_SECOND_PROTOCOL));
        assertEquals(778, ProtocolVersion.canonical(ProtocolVersion.V26_4_SECOND_PROTOCOL));
    }

    @Test
    void noNumberBeside26_4sTwoResolves() {
        for (int offset : new int[] {-2, -1, 1}) {
            int other = ProtocolVersion.V26_4_SECOND_PROTOCOL + offset;
            assertEquals(other, ProtocolVersion.canonical(other));
            assertThrows(ProtocolResolutionException.class, () -> ProtocolVersion.of(other));
        }
        assertThrows(
                ProtocolResolutionException.class, () -> ProtocolVersion.of(ProtocolVersion.NEWEST.protocol() + 1));
    }

    @Test
    void bothNumbersOf26_4_1ResolveToIt() {
        assertSame(ProtocolVersion.V26_4_1, ProtocolVersion.of(779));
        assertSame(ProtocolVersion.V26_4_1, ProtocolVersion.of(ProtocolVersion.V26_4_1_SECOND_PROTOCOL));
        assertEquals(779, ProtocolVersion.canonical(ProtocolVersion.V26_4_1_SECOND_PROTOCOL));
        for (int offset : new int[] {-1, 1}) {
            int other = ProtocolVersion.V26_4_1_SECOND_PROTOCOL + offset;
            assertThrows(ProtocolResolutionException.class, () -> ProtocolVersion.of(other));
        }
    }

    @Test
    void onlyARenumberedVersionReadsAnotherVersionsTables() {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            if (version != ProtocolVersion.V26_4_1) assertSame(version, version.tables());
            assertEquals(version.tables() == ProtocolVersion.MODEL, version.isModel());
        }
        assertSame(ProtocolVersion.V26_4, ProtocolVersion.V26_4_1.tables());
        assertTrue(ProtocolVersion.V26_4_1.isModel());
        assertFalse(ProtocolVersion.V26_3.isModel());
    }

    @Test
    void aRenumberedVersionHasTheIdsOfTheVersionItNamesAndKeepsItsOwnNumber() {
        var named = ProtocolData.load(ProtocolVersion.V26_4);
        var renumbered = ProtocolData.load(ProtocolVersion.V26_4_1);
        assertSame(ProtocolVersion.V26_4_1, renumbered.version());
        for (ConnectionPhase phase : ConnectionPhase.values()) {
            for (PacketDirection direction : PacketDirection.values()) {
                if (phase == ConnectionPhase.HANDSHAKE && direction == PacketDirection.CLIENTBOUND) continue;
                assertEquals(
                        named.packets(phase, direction).names(),
                        renumbered.packets(phase, direction).names());
            }
        }
        assertEquals(named.registries().keySet(), renumbered.registries().keySet());
        named.registries().forEach((name, table) -> assertEquals(
                table.names(), renumbered.registry(name).names()));
        assertSame(
                ModelRegistryData.load(ProtocolVersion.V26_4), ModelRegistryData.load(ProtocolVersion.V26_4_1));
    }

    @Test
    void nothingIsTranslatedBetweenARenumberedVersionAndTheVersionItNames() {
        var older = ProtocolVersion.V26_3;
        assertSame(
                ModelIdMappings.project(older, ProtocolVersion.V26_4),
                ModelIdMappings.project(older, ProtocolVersion.V26_4_1));
        assertSame(
                ModelIdMappings.project(ProtocolVersion.V26_4, older),
                ModelIdMappings.project(ProtocolVersion.V26_4_1, older));
        var states = ModelBlockStates.project(ProtocolVersion.V26_4_1, ProtocolVersion.V26_4);
        int count = ModelRegistryData.load(ProtocolVersion.V26_4).blockStates().size();
        assertEquals(count, states.sourceCount());
        for (int id = 0; id < count; id++) assertEquals(id, states.toModel(id));
        var tags = Map.of("minecraft:mineable/axe", List.of("minecraft:oak_log"));
        assertEquals(
                tags,
                ProtocolCodecs.projectTags(
                        "minecraft:block",
                        tags,
                        ProtocolVersion.V26_4_1,
                        ProtocolVersion.V26_4,
                        ProtocolVersion.MODEL));
        assertEquals(
                ProtocolCodecs.projectTags(
                        "minecraft:block", tags, ProtocolVersion.V26_4, older, ProtocolVersion.MODEL),
                ProtocolCodecs.projectTags(
                        "minecraft:block", tags, ProtocolVersion.V26_4_1, older, ProtocolVersion.MODEL));
    }

    @Test
    void everyVersionKeepsItsOwnNumber() {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            assertEquals(version.protocol(), ProtocolVersion.canonical(version.protocol()));
            assertSame(version, ProtocolVersion.of(version.protocol()));
        }
    }
}
