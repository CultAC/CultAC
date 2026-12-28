package ac.cult.cultac.bedrock.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.util.List;
import javax.tools.ToolProvider;
import org.geysermc.geyser.session.DownstreamSession;
import org.geysermc.mcprotocollib.network.ClientSession;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.Mockito;

/** The runtime's reader of a Geyser session's Java transport and the loader's copy of it. */
public final class GeyserDownstreamsTest {
    private static final List<Class<?>> READERS =
            List.of(GeyserDownstreams.class, ac.cult.reload.integrations.GeyserDownstreams.class);

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void bothReadTheTransportOfThePinnedGeyser() {
        ClientSession transport = Mockito.mock(ClientSession.class);
        DownstreamSession downstream = new DownstreamSession(transport);
        assertSame(transport, GeyserDownstreams.session(downstream));
        assertSame(transport, ac.cult.reload.integrations.GeyserDownstreams.session(downstream));
    }

    /** A second call that failed with NoClassDefFoundError would read as Geyser being absent, and admit the player. */
    @Test
    public void aGeyserWithoutTheGetterFailsEveryCallAsAChangedGeyser() throws Exception {
        File source = folder.newFile("DownstreamSession.java");
        Files.writeString(source.toPath(), "package org.geysermc.geyser.session; public class DownstreamSession {}");
        File changed = folder.newFolder("changed");
        assertEquals(
                0,
                ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", changed.getPath(), source.getPath()));
        URL[] classes = {
            changed.toURI().toURL(),
            READERS.get(0).getProtectionDomain().getCodeSource().getLocation(),
            READERS.get(1).getProtectionDomain().getCodeSource().getLocation()
        };
        try (var geyser = new ChangedGeyser(classes, getClass().getClassLoader())) {
            for (Class<?> reader : READERS) {
                Class<?> isolated = geyser.loadClass(reader.getName());
                assertNotSame(reader, isolated);
                Method session =
                        isolated.getDeclaredMethod("session", geyser.loadClass(DownstreamSession.class.getName()));
                session.setAccessible(true);
                for (int call = 0; call < 2; call++) {
                    try {
                        session.invoke(null, (Object) null);
                        fail("read a transport without the getter");
                    } catch (InvocationTargetException thrown) {
                        assertSame(
                                IncompatibleClassChangeError.class,
                                thrown.getCause().getClass());
                        assertTrue(thrown.getCause().getCause() instanceof NoSuchMethodException);
                    }
                }
            }
        }
    }

    /** Loads the readers and the changed DownstreamSession itself, and everything else from the tests' class path. */
    private static final class ChangedGeyser extends URLClassLoader {
        ChangedGeyser(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.equals(DownstreamSession.class.getName()) && !name.endsWith(".GeyserDownstreams"))
                return super.loadClass(name, resolve);
            synchronized (getClassLoadingLock(name)) {
                Class<?> type = findLoadedClass(name);
                if (type == null) type = findClass(name);
                if (resolve) resolveClass(type);
                return type;
            }
        }
    }
}
