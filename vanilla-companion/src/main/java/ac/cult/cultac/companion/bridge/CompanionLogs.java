package ac.cult.cultac.companion.bridge;

import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.slf4j.LoggerFactory;

/** A JUL logger whose records go to the server's own log through SLF4J, which every vanilla-based server ships. */
public final class CompanionLogs {
    private CompanionLogs() {}

    public static Logger logger(String name) {
        Logger logger = Logger.getLogger(name);
        logger.setUseParentHandlers(false);
        for (Handler handler : logger.getHandlers()) logger.removeHandler(handler);
        var target = LoggerFactory.getLogger(name);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                int level = record.getLevel().intValue();
                String message = record.getMessage();
                Throwable thrown = record.getThrown();
                if (level >= Level.SEVERE.intValue()) target.error(message, thrown);
                else if (level >= Level.WARNING.intValue()) target.warn(message, thrown);
                else if (level >= Level.INFO.intValue()) target.info(message, thrown);
                else target.debug(message, thrown);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        return logger;
    }
}
