package ac.cult.reload.host;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * A JDK logger over a host's SLF4J logger that names CultAC in each line, as Bukkit's plugin loggers do, for hosts
 * whose log format leaves the logger's name out (Fabric, Sponge).
 */
public final class HostLogs {
    /** The JDK loggers CultAC's runtime and its libraries log through, by name. */
    private static final List<String> RUNTIME_LOGGERS =
            List.of("CultAC", "CultAC-codecs", "cult-config", "cult-datastore", "cult-history-migrate");

    /** JDK loggers hold their configuration only while referenced. */
    private static final List<Logger> ADOPTED = new ArrayList<>();

    private HostLogs() {}

    /**
     * Whether the host leaves JDK logging to the JDK's own manager, whose root logger prints to the process's standard
     * error. A host that installs its own manager (Velocity's Log4j bridge) already routes every JDK logger into its
     * log and ignores added handlers.
     */
    public static boolean plainJdkLogging() {
        return LogManager.getLogManager().getClass() == LogManager.class;
    }

    /**
     * Routes CultAC's own JDK loggers to {@code target} instead of the JDK root logger's console, where the host has
     * not routed JDK logging itself; a no-op elsewhere. {@link #release} undoes it.
     */
    public static synchronized void adopt(Logger target) {
        if (!plainJdkLogging()) return;
        release();
        Handler forward = new Handler() {
            @Override
            public void publish(LogRecord record) {
                target.log(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        for (String name : RUNTIME_LOGGERS) {
            Logger logger = Logger.getLogger(name);
            if (logger == target) continue;
            logger.setUseParentHandlers(false);
            logger.addHandler(forward);
            ADOPTED.add(logger);
        }
    }

    /** Gives CultAC's JDK loggers back to the root logger. */
    public static synchronized void release() {
        for (Logger logger : ADOPTED) {
            for (Handler handler : logger.getHandlers()) logger.removeHandler(handler);
            logger.setUseParentHandlers(true);
        }
        ADOPTED.clear();
    }

    public static Logger prefixed(Object slf4j, String prefix) {
        Method info, warn, error;
        try {
            var contract = slf4j.getClass().getClassLoader().loadClass("org.slf4j.Logger");
            info = contract.getMethod("info", String.class, Throwable.class);
            warn = contract.getMethod("warn", String.class, Throwable.class);
            error = contract.getMethod("error", String.class, Throwable.class);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalArgumentException("Not an SLF4J logger: " + slf4j, failure);
        }
        Logger logger = new Logger("CultAC", null) {};
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                int level = record.getLevel().intValue();
                Method method =
                        level >= Level.SEVERE.intValue() ? error : level >= Level.WARNING.intValue() ? warn : info;
                try {
                    method.invoke(slf4j, prefix + record.getMessage(), record.getThrown());
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException(failure);
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        return logger;
    }
}
