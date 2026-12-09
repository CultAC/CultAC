package ac.cult.reload.host;

import static org.junit.jupiter.api.Assertions.assertSame;

import ac.cult.cultac.manager.datastore.EngineStoreFixture;
import ac.cult.cultac.manager.datastore.SharedVerboseTags;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RuntimeClassLoaderTest {
    @TempDir
    Path directory;

    /** A later engine build can add a class to the data store's package without a loader that knows its name. */
    @Test
    void theStorePackageIsTheLoadersApartFromWhatTheEngineShips() throws Exception {
        Path jar = directory.resolve("runtime.jar");
        String shipped = EngineStoreFixture.class.getName().replace('.', '/') + ".class";
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry(shipped));
            try (var input = getClass().getClassLoader().getResourceAsStream(shipped)) {
                input.transferTo(out);
            }
            out.closeEntry();
        }

        try (var engine = new RuntimeClassLoader(jar.toUri().toURL(), getClass().getClassLoader())) {
            assertSame(
                    engine, engine.loadClass(EngineStoreFixture.class.getName()).getClassLoader());
            assertSame(SharedVerboseTags.class, engine.loadClass(SharedVerboseTags.class.getName()));
        }
    }
}
