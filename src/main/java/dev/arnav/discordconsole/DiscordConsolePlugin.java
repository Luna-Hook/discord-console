package dev.arnav.discordconsole;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import net.dv8tion.jda.api.JDA;
import org.bukkit.Bukkit;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

public final class DiscordConsolePlugin extends JavaPlugin {

    private final Deque<String> logBacklog = new ArrayDeque<>();
    private final AtomicBoolean bridgeReady = new AtomicBoolean(false);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    private FileConfiguration featuresConfig;
    private DiscordBridge discordBridge;
    private DiscordLogAppender logAppender;
    private long flushTaskId = -1L;

    @Override
    public void onEnable() {
        this.shuttingDown.set(false);
        saveDefaultConfig();
        saveResourceIfMissing("features.yml");
        reloadLocalConfigs();

        PluginCommandHandler commandHandler = new PluginCommandHandler(this);
        if (getCommand("discordconsole") != null) {
            getCommand("discordconsole").setExecutor(commandHandler);
            getCommand("discordconsole").setTabCompleter(commandHandler);
        }

        this.discordBridge = new DiscordBridge(this);
        this.logAppender = new DiscordLogAppender(this);
        this.logAppender.install();

        startFlushTask();
        this.discordBridge.start();
    }

    @Override
    public void onDisable() {
        this.shuttingDown.set(true);

        if (this.flushTaskId != -1L) {
            Bukkit.getScheduler().cancelTask((int) this.flushTaskId);
            this.flushTaskId = -1L;
        }

        if (this.discordBridge != null) {
            this.discordBridge.shutdown();
        }

        if (this.logAppender != null) {
            this.logAppender.uninstall();
        }
    }

    public void reloadPlugin() {
        this.shuttingDown.set(false);
        reloadConfig();
        reloadLocalConfigs();
        this.logBacklog.clear();
        this.bridgeReady.set(false);

        if (this.flushTaskId != -1L) {
            Bukkit.getScheduler().cancelTask((int) this.flushTaskId);
            this.flushTaskId = -1L;
        }

        if (this.discordBridge != null) {
            this.discordBridge.shutdown();
        }

        this.discordBridge = new DiscordBridge(this);
        startFlushTask();
        this.discordBridge.start();
    }

    private void reloadLocalConfigs() {
        this.featuresConfig = YamlConfiguration.loadConfiguration(new java.io.File(getDataFolder(), "features.yml"));
    }

    private void saveResourceIfMissing(String resourcePath) {
        java.io.File target = new java.io.File(getDataFolder(), resourcePath);
        if (!target.exists()) {
            saveResource(resourcePath, false);
        }
    }

    private void startFlushTask() {
        long periodTicks = Math.max(1L, getFeaturesConfig().getLong("relay.flush-interval-ticks", 20L));
        this.flushTaskId = Bukkit.getScheduler().runTaskTimerAsynchronously(this, () -> {
            if (this.shuttingDown.get()) {
                return;
            }
            if (this.discordBridge != null) {
                this.discordBridge.flushBufferedLogs();
            }
        }, periodTicks, periodTicks).getTaskId();
    }

    public void addBacklogLine(String line) {
        synchronized (this.logBacklog) {
            int maxLines = Math.max(10, getFeaturesConfig().getInt("relay.startup-backlog-lines", 100));
            this.logBacklog.addLast(line);
            while (this.logBacklog.size() > maxLines) {
                this.logBacklog.removeFirst();
            }
        }
    }

    public List<String> getBacklogSnapshot() {
        synchronized (this.logBacklog) {
            return new ArrayList<>(this.logBacklog);
        }
    }

    public boolean isBridgeReady() {
        return this.bridgeReady.get();
    }

    public void setBridgeReady(boolean ready) {
        this.bridgeReady.set(ready);
    }

    public boolean isShuttingDown() {
        return this.shuttingDown.get();
    }

    public FileConfiguration getFeaturesConfig() {
        return this.featuresConfig;
    }

    public JDA getJda() {
        return this.discordBridge == null ? null : this.discordBridge.getJda();
    }

    public void queueConsoleLine(String line) {
        if (this.discordBridge != null) {
            this.discordBridge.queueLogLine(line);
        }
    }

    public boolean shouldRelayLine(String line) {
        if (line == null || line.isBlank()) {
            return false;
        }

        if (!getFeaturesConfig().getBoolean("relay.enabled", true)) {
            return false;
        }

        List<String> blockedKeywords = getFeaturesConfig().getStringList("filters.blocked-keywords");
        for (String keyword : blockedKeywords) {
            if (!keyword.isBlank() && line.toLowerCase().contains(keyword.toLowerCase())) {
                return false;
            }
        }

        List<String> patterns = getFeaturesConfig().getStringList("filters.blocked-regex");
        for (String pattern : patterns) {
            if (!pattern.isBlank() && line.matches(pattern)) {
                return false;
            }
        }

        return true;
    }

    public String sanitizeLine(String input) {
        String output = input;
        for (String secret : getConfig().getStringList("security.redact-strings")) {
            if (!secret.isBlank()) {
                output = output.replace(secret, "[REDACTED]");
            }
        }
        return output;
    }

    public void dispatchConsoleCommand(String command, String sourceLabel) {
        Bukkit.getScheduler().runTask(this, () -> {
            ConsoleCommandSender console = Bukkit.getServer().getConsoleSender();
            Bukkit.dispatchCommand(console, command);
            getLogger().info("[DiscordConsole] Executed Discord command from " + sourceLabel + ": " + command);
        });
    }
}
