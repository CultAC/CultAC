package ac.cult.reload.host;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PluginInstallerTest {
    private static final String LOADER = "loader/Main.class";

    @TempDir
    Path directory;

    private final byte[] engine = new byte[200_000];
    private final byte[] loader = new byte[50_000];
    private Path installed;
    private Path runtime;
    private RuntimeArtifact artifact;

    @BeforeEach
    void setUp() throws Exception {
        new Random(1).nextBytes(engine);
        new Random(2).nextBytes(loader);
        installed = Files.createDirectories(directory.resolve("plugins")).resolve("CultAC.jar");
        runtime = Files.createDirectories(directory.resolve("home")).resolve("runtime.jar");
        Files.write(runtime, engine);
        artifact = new RuntimeArtifact(
                "2",
                "x",
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(engine)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"paper", "velocity", "fabric"})
    void leavesAJarThatHoldsTheRunningBuildUntouched(String platform) throws Exception {
        write(installed, release(platform, "2", engine));
        assertFalse(rewrites(platform));
    }

    @Test
    void leavesItsOwnResultUntouched() throws Exception {
        write(installed, release("paper", "1", new byte[] {1}));
        assertTrue(rewrites("paper"));
        assertHoldsRunningBuild();
        assertFalse(rewrites("paper"));
    }

    @Test
    void rewritesAnotherVersionOrEngine() throws Exception {
        write(installed, release("paper", "1", engine));
        assertTrue(rewrites("paper"));
        assertHoldsRunningBuild();
        byte[] other = engine.clone();
        other[100_000] ^= 1;
        write(installed, release("paper", "2", other));
        assertTrue(rewrites("paper"));
        assertHoldsRunningBuild();
    }

    @Test
    void addsAMissingEngine() throws Exception {
        var entries = release("paper", "2", engine);
        entries.remove(PluginInstaller.ENGINE);
        write(installed, entries);
        assertTrue(rewrites("paper"));
        assertHoldsRunningBuild();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SF", "RSA", "DSA"})
    void stripsSignatures(String type) throws Exception {
        var entries = release("paper", "2", engine);
        entries.put("META-INF/CULT." + type, new byte[] {1});
        write(installed, entries);
        assertTrue(rewrites("paper"));
        assertHoldsRunningBuild();
        try (var jar = new ZipFile(installed.toFile())) {
            assertNull(jar.getEntry("META-INF/CULT." + type));
        }
    }

    @Test
    void repairsADamagedEngine() throws Exception {
        write(installed, release("paper", "2", engine));
        damage(engine);
        assertTrue(rewrites("paper"));
        assertHoldsRunningBuild();
    }

    @Test
    void refusesAJarWithAnUnreadableEntry() throws Exception {
        write(installed, release("paper", "2", engine));
        damage(loader);
        byte[] before = Files.readAllBytes(installed);
        assertThrows(IOException.class, () -> rewrites("paper"));
        assertArrayEquals(before, Files.readAllBytes(installed));
    }

    @Test
    void installsADistributionWhoseLoaderDiffersOnly() throws Exception {
        write(installed, release("paper", "2", engine));
        var entries = release("paper", "2", engine);
        entries.put(LOADER, "loader fix".getBytes(StandardCharsets.UTF_8));
        Path distribution = runtime.resolveSibling("distribution.jar");
        write(distribution, entries);
        assertTrue(rewrites("paper"));
        assertArrayEquals(Files.readAllBytes(distribution), Files.readAllBytes(installed));
    }

    @Test
    void repairsATruncatedJarFromTheDistribution() throws Exception {
        Path distribution = runtime.resolveSibling("distribution.jar");
        write(distribution, release("paper", "2", engine));
        byte[] whole = Files.readAllBytes(distribution);
        Files.write(installed, Arrays.copyOf(whole, whole.length / 2));
        assertTrue(rewrites("paper"));
        assertArrayEquals(whole, Files.readAllBytes(installed));
    }

    @Test
    void refusesATruncatedJarWithoutADistribution() throws Exception {
        write(installed, release("paper", "2", engine));
        byte[] whole = Files.readAllBytes(installed);
        Files.write(installed, Arrays.copyOf(whole, whole.length / 2));
        assertThrows(IOException.class, () -> rewrites("paper"));
    }

    /** Whether an install writes the jar, which replaces the file and so its modification time. */
    private boolean rewrites(String platform) throws Exception {
        var old = FileTime.fromMillis(1_000_000_000_000L);
        Files.setLastModifiedTime(installed, old);
        PluginInstaller.install(installed, runtime, artifact, platform);
        try (var files = Files.list(installed.getParent())) {
            assertEquals(1, files.count());
        }
        return !Files.getLastModifiedTime(installed).equals(old);
    }

    private void assertHoldsRunningBuild() throws Exception {
        try (var jar = new ZipFile(installed.toFile())) {
            assertEquals("2", PluginDescriptors.version(read(jar, "plugin.yml"), "paper"));
            assertArrayEquals(engine, read(jar, PluginInstaller.ENGINE));
            assertArrayEquals(loader, read(jar, LOADER));
        }
    }

    private static byte[] read(ZipFile jar, String name) throws IOException {
        try (var input = jar.getInputStream(jar.getEntry(name))) {
            return input.readAllBytes();
        }
    }

    private Map<String, byte[]> release(String platform, String version, byte[] engine) {
        String descriptor = platform.equals("paper")
                ? "name: CultAC\nversion: '" + version + "'\n"
                : "{\"version\":\"" + version + "\"}";
        var entries = new LinkedHashMap<String, byte[]>();
        entries.put("META-INF/", null);
        entries.put(PluginDescriptors.name(platform), descriptor.getBytes(StandardCharsets.UTF_8));
        entries.put(PluginInstaller.ENGINE, engine);
        entries.put(LOADER, loader);
        return entries;
    }

    private static void write(Path jar, Map<String, byte[]> entries) throws IOException {
        try (var output = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (var entry : entries.entrySet()) {
                output.putNextEntry(new ZipEntry(entry.getKey()));
                if (entry.getValue() != null) output.write(entry.getValue());
                output.closeEntry();
            }
        }
    }

    /** Overwrites a deflate block header of the entry holding {@code content}; random bytes are stored verbatim. */
    private void damage(byte[] content) throws IOException {
        byte[] jar = Files.readAllBytes(installed);
        byte[] start = Arrays.copyOf(content, 64);
        for (int i = 5; i < jar.length - start.length; i++) {
            if (!Arrays.equals(jar, i, i + start.length, start, 0, start.length)) continue;
            Arrays.fill(jar, i - 5, i, (byte) 0xff);
            Files.write(installed, jar);
            return;
        }
        fail("entry not found");
    }
}
