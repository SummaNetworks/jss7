package org.mobicents.protocols.ss7.mtp;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;

/**
 * Test support: in-memory log4j2 appender attached to the logger config that serves a class.
 *
 * @author ajimenez, created on 14/12/26.
 */
class LogCapture {

    private final List<String> lines = new CopyOnWriteArrayList<String>();
    private final LoggerContext context;
    private final LoggerConfig loggerConfig;
    private final Level previousLevel;
    private final AbstractAppender appender;

    private LogCapture(Class<?> clazz) {
        context = (LoggerContext) LogManager.getContext(false);
        Configuration config = context.getConfiguration();
        loggerConfig = config.getLoggerConfig(clazz.getName());
        previousLevel = loggerConfig.getLevel();
        appender = new AbstractAppender("LogCapture-" + System.nanoTime(), null, null, true, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                lines.add(event.getLevel().name() + " " + event.getMessage().getFormattedMessage());
            }
        };
        appender.start();
    }

    static LogCapture attach(Class<?> clazz) {
        LogCapture capture = new LogCapture(clazz);
        capture.loggerConfig.addAppender(capture.appender, Level.ALL, null);
        capture.loggerConfig.setLevel(Level.ALL);
        capture.context.updateLoggers();
        return capture;
    }

    void detach() {
        loggerConfig.removeAppender(appender.getName());
        loggerConfig.setLevel(previousLevel);
        context.updateLoggers();
        appender.stop();
    }

    /** Number of captured lines of the given level that contain the text. */
    int count(String level, String text) {
        int n = 0;
        for (String line : lines) {
            if (line.startsWith(level + " ") && line.contains(text)) {
                n++;
            }
        }
        return n;
    }

    List<String> lines() {
        return lines;
    }
}
