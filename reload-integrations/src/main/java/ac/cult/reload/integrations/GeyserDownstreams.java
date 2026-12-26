package ac.cult.reload.integrations;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.geysermc.geyser.session.DownstreamSession;
import org.geysermc.mcprotocollib.network.ClientSession;

/**
 * Reads the Java transport of a Geyser session. Geyser's networking API narrowed the return type of
 * DownstreamSession#getSession from ClientSession to ClientNetworkSession, so a compiled call links against only one
 * side of that change.
 */
public final class GeyserDownstreams {
    private static final MethodHandle SESSION;
    /**
     * Why there is no handle. It is thrown by each call: an initializer that throws fails every later call with
     * NoClassDefFoundError, which callers take for Geyser being absent.
     */
    private static final Throwable CHANGED;

    static {
        MethodHandle session = null;
        Throwable changed = null;
        try {
            session = MethodHandles.publicLookup()
                    .unreflect(DownstreamSession.class.getMethod("getSession"))
                    .asType(MethodType.methodType(ClientSession.class, DownstreamSession.class));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            changed = failure;
        }
        SESSION = session;
        CHANGED = changed;
    }

    private GeyserDownstreams() {}

    public static ClientSession session(DownstreamSession downstream) {
        if (SESSION == null) {
            var error = new IncompatibleClassChangeError("Geyser changed DownstreamSession#getSession");
            error.initCause(CHANGED);
            throw error;
        }
        try {
            return (ClientSession) SESSION.invokeExact(downstream);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException(failure);
        }
    }
}
