package ac.cult.reload.host;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RuntimeArtifactTest {
    @TempDir
    Path directory;

    @Test
    void acceptsEveryHostInTheRange() {
        for (String host : new String[] {"1.21.2", "1.21.4", "1.21.11", "26.1", "26.2", "26.3", "26.3.1"})
            assertTrue(RuntimeArtifact.supports("1.21.2", "26.3", host), host);
    }

    @Test
    void refusesHostsOutsideTheRange() {
        for (String host : new String[] {"1.21.1", "1.21", "1.20.6", "26.4", "27.0"})
            assertFalse(RuntimeArtifact.supports("1.21.2", "26.3", host), host);
    }

    @Test
    void ignoresPreReleaseSuffixes() {
        assertTrue(RuntimeArtifact.supports("1.21.2", "26.3", "26.3-rc-2"));
    }

    @Test
    void loadsAnOlderHostThanTheBuildBundle() throws Exception {
        var jar = jar(Map.of("Cult-Runtime-Host-Min", "1.21.2", "Cult-Runtime-Host-Max", "26.3"));
        RuntimeArtifact.validateHost(jar, "26.2");
        assertThrows(IOException.class, () -> RuntimeArtifact.validateHost(jar, "26.4"));
    }

    @Test
    void refusesARuntimeThatNamesNoRange() throws Exception {
        var jar = jar(Map.of("Cult-Runtime-Host-Max", "26.3"));
        assertThrows(IOException.class, () -> RuntimeArtifact.validateHost(jar, "26.3"));
    }

    @Test
    void refusesAnEngineThatShipsAStoreClassTheLoaderHas() throws Exception {
        String shared = "ac/cult/cultac/manager/datastore/SharedVerboseTags.class";
        var refused = assertThrows(IOException.class, () -> RuntimeArtifact.inspect(engine(shared), "paper", "7"));
        assertEquals("Runtime bundles shared ABI: " + shared, refused.getMessage());

        RuntimeArtifact.inspect(engine("ac/cult/cultac/manager/datastore/EngineOnly.class"), "paper", "7");
    }

    /** A complete engine jar that also ships {@code extra}. */
    private Path engine(String extra) throws Exception {
        var manifest = new Manifest();
        var fields = manifest.getMainAttributes();
        fields.putValue("Manifest-Version", "1.0");
        fields.putValue("Cult-Runtime-SPI", "1");
        fields.putValue("Cult-Runtime-Platform", "paper");
        fields.putValue("Cult-Runtime-Java", "21");
        fields.putValue("Cult-Runtime-Entrypoint", "engine.Main");
        var path = Files.createTempFile(directory, "engine", ".jar");
        try (var output = new JarOutputStream(Files.newOutputStream(path), manifest)) {
            for (String entry : new String[] {"engine/Main.class", "plugin.yml", extra}) {
                output.putNextEntry(new JarEntry(entry));
                if (entry.equals("plugin.yml"))
                    output.write(
                            "name: CultAC\nversion: '1'\ncult-loader-version: '7'\n".getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }
        return path;
    }

    private Path jar(Map<String, String> attributes) throws Exception {
        var manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        attributes.forEach(manifest.getMainAttributes()::putValue);
        var path = Files.createTempFile(directory, "runtime", ".jar");
        try (var output = new JarOutputStream(Files.newOutputStream(path), manifest)) {}
        return path;
    }
}
