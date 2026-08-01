package dev.arnav.discordconsole;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.layout.PatternLayout;

public final class DiscordLogAppender extends AbstractAppender {

    private static final String APPENDER_NAME = "DiscordConsoleAppender";

    private final DiscordConsolePlugin plugin;
    private Logger rootLogger;

    public DiscordLogAppender(DiscordConsolePlugin plugin) {
        super(
            APPENDER_NAME,
            null,
            PatternLayout.newBuilder().withPattern("[%d{HH:mm:ss} %level]: %msg%xEx").build(),
            false,
            Property.EMPTY_ARRAY
        );
        this.plugin = plugin;
    }

    public void install() {
        LoggerContext context = (LoggerContext) LogManager.getContext(false);
        this.rootLogger = context.getRootLogger();

        Appender existing = this.rootLogger.getAppenders().get(APPENDER_NAME);
        if (existing != null) {
            this.rootLogger.removeAppender(existing);
            existing.stop();
        }

        start();
        this.rootLogger.addAppender(this);
    }

    public void uninstall() {
        if (this.rootLogger != null) {
            this.rootLogger.removeAppender(this);
        }
        stop();
    }

    @Override
    public void append(LogEvent event) {
        if (event == null) {
            return;
        }

        Level minimumLevel = Level.getLevel(this.plugin.getFeaturesConfig().getString("relay.minimum-level", "INFO"));
        if (minimumLevel != null && event.getLevel().intLevel() < minimumLevel.intLevel()) {
            return;
        }

        String line = getLayout().toSerializable(event).toString().trim();
        line = this.plugin.sanitizeLine(line);

        if (!this.plugin.shouldRelayLine(line)) {
            return;
        }

        this.plugin.queueConsoleLine(line);
    }
}
