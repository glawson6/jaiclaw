package io.jaiclaw.mcp.client

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory

/** Captures logback events of one logger for assertions. */
class LogCapture implements Closeable {

    private final Logger logger
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>()

    LogCapture(Class<?> type) {
        logger = (Logger) LoggerFactory.getLogger(type)
        appender.start()
        logger.addAppender(appender)
    }

    List<String> messages(Level level) {
        appender.list.findAll { it.level == level }*.formattedMessage
    }

    List<String> warnings() { messages(Level.WARN) }

    @Override
    void close() {
        logger.detachAppender(appender)
        appender.stop()
    }
}
