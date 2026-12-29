package ac.cult.reload.host;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ac.grim.grimac.api.AbstractCheck;
import ac.grim.grimac.api.GrimUser;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HostApiRouterTest {

    @Test
    void detachUserSeversOnlyThatUsersHandlesAndTryUnwrapFollowsLifecycle(@TempDir Path dir)
            throws Exception {
        ClassLoader parent = AbstractCheck.class.getClassLoader();
        ClassLoader child = new ClassLoader(parent) {};
        try (var manager = new GenerationManager(
                dir, "velocity", new Object(), new Object(), new Object(), parent, ignored -> {})) {
            var router = new HostApiRouter(manager);
            Object userA = foreignProxy(child, GrimUser.class);
            Object checkA = foreignProxy(child, AbstractCheck.class);
            Object checkALateUser = foreignProxy(child, AbstractCheck.class);
            Object userB = foreignProxy(child, GrimUser.class);
            Object checkB = foreignProxy(child, AbstractCheck.class);

            bind(manager, userA);
            bind(manager, userB);
            Object wrappedUserA = router.wrap("gen-1", userA, null);
            Object wrappedCheckA = router.wrap("gen-1", checkA, userA);
            // Wrapped first without user, then bound to userA on a later wrap call.
            Object wrappedCheckALate = router.wrap("gen-1", checkALateUser, null);
            assertSame(wrappedCheckALate, router.wrap("gen-1", checkALateUser, userA));

            Object wrappedUserB = router.wrap("gen-1", userB, userB);
            Object wrappedCheckB = router.wrap("gen-1", checkB, userB);

            assertNotSame(userA, wrappedUserA);
            assertSame(userA, router.tryUnwrap(wrappedUserA));
            assertSame(checkA, router.tryUnwrap(wrappedCheckA));
            assertSame(checkALateUser, router.tryUnwrap(wrappedCheckALate));
            assertSame(checkB, router.tryUnwrap(wrappedCheckB));
            assertSame(checkA, router.tryUnwrap(checkA));
            assertNull(router.tryUnwrap(null));

            router.detachUser(userA);

            assertNull(router.tryUnwrap(wrappedUserA));
            assertNull(router.tryUnwrap(wrappedCheckA));
            assertNull(router.tryUnwrap(wrappedCheckALate));
            assertThrows(IllegalStateException.class, () -> router.unwrap(wrappedCheckA));

            // User B's handles stay live and unwrap normally.
            assertSame(userB, router.tryUnwrap(wrappedUserB));
            assertSame(checkB, router.tryUnwrap(wrappedCheckB));
            assertSame(wrappedCheckB, router.wrap("gen-1", checkB, userB));

            // Re-wrapping checkA creates a fresh handle because the old one was removed from handles.
            Object rewrappedCheckA = router.wrap("gen-1", checkA, userA);
            assertNotSame(wrappedCheckA, rewrappedCheckA);
            assertSame(checkA, router.tryUnwrap(rewrappedCheckA));

            // Detaching the generation clears every handle owned by it across all users.
            router.detach("gen-1");
            assertNull(router.tryUnwrap(wrappedUserB));
            assertNull(router.tryUnwrap(wrappedCheckB));
            assertNull(router.tryUnwrap(rewrappedCheckA));
            assertEquals(rewrappedCheckA, rewrappedCheckA);
        }
    }

    /** Puts {@code user} on a connection of its own, which has the router keep and index its handles. */
    @SuppressWarnings("unchecked")
    private static void bind(GenerationManager manager, Object user) throws Exception {
        var users = GenerationManager.class.getDeclaredField("users");
        users.setAccessible(true);
        var connection = new Object();
        ((Map<Object, GenerationManager.UserBinding>) users.get(manager))
                .put(
                        connection,
                        new GenerationManager.UserBinding("gen-1", connection, UUID.randomUUID(), null, user, 1, 1));
    }

    private static Object foreignProxy(ClassLoader loader, Class<?> iface) {
        return Proxy.newProxyInstance(
                loader, new Class<?>[] {iface}, (proxy, method, args) -> switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> iface.getSimpleName();
                    default -> null;
                });
    }
}
