package org.wlpiaoyi.framework.forwarding.utils.socket;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.read.ListAppender;
import org.junit.After;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ForwardingLoggingTest {
    private LoggerContext context;

    @After
    public void restoreLogging() {
        if (context != null) context.reset();
    }

    @Test
    public void nonLogsModeKeepsOnlyErrorOutput() {
        context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.reset();

        Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        root.setLevel(Level.INFO);
        context.getLogger("org.wlpiaoyi.framework.forwarding").setLevel(Level.INFO);

        ListAppender<ILoggingEvent> console = new ListAppender<>();
        console.setName("console");
        console.setContext(context);
        console.start();
        root.addAppender(console);

        RecordingAppender infoFile = new RecordingAppender();
        infoFile.setName("file_info");
        infoFile.setContext(context);
        infoFile.start();
        root.addAppender(infoFile);

        RecordingAppender errorFile = new RecordingAppender();
        errorFile.setName("file_error");
        errorFile.setContext(context);
        errorFile.start();
        root.addAppender(errorFile);

        ForwardingLogging.keepErrorsOnly();

        var log = LoggerFactory.getLogger("org.wlpiaoyi.framework.forwarding.request.Server");
        log.info("normal");
        log.warn("warning");
        log.error("failure");

        assertEquals(Level.ERROR, root.getLevel());
        assertNull(root.getAppender("file_info"));
        assertTrue(infoFile.messages.isEmpty());
        assertEquals(List.of("failure"), messages(console));
        assertEquals(List.of("failure"), errorFile.messages);
    }

    private static List<String> messages(ListAppender<ILoggingEvent> appender) {
        List<String> messages = new ArrayList<>();
        for (ILoggingEvent event : appender.list) messages.add(event.getFormattedMessage());
        return messages;
    }

    private static final class RecordingAppender extends AppenderBase<ILoggingEvent> {
        private final List<String> messages = new ArrayList<>();

        @Override
        protected void append(ILoggingEvent event) {
            messages.add(event.getFormattedMessage());
        }
    }
}
