package dev.arnav.discordconsole;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Collectors;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.OnlineStatus;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.jetbrains.annotations.NotNull;

public final class DiscordBridge extends ListenerAdapter {

    private final DiscordConsolePlugin plugin;
    private final ConcurrentLinkedQueue<String> pendingLines = new ConcurrentLinkedQueue<>();

    private JDA jda;

    public DiscordBridge(DiscordConsolePlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        String token = this.plugin.getConfig().getString("discord.bot-token", "YOUR_BOT_TOKEN_HERE");
        if (token.isBlank() || token.equals("YOUR_BOT_TOKEN_HERE")) {
            this.plugin.getLogger().warning("Discord bot token is not configured. Fill config.yml and reload the plugin.");
            return;
        }

        try {
            this.jda = JDABuilder.createDefault(token)
                .enableIntents(GatewayIntent.GUILD_MESSAGES, GatewayIntent.MESSAGE_CONTENT, GatewayIntent.GUILD_MEMBERS)
                .setMemberCachePolicy(MemberCachePolicy.DEFAULT)
                .setStatus(OnlineStatus.IDLE)
                .setActivity(Activity.playing(statusText()))
                .addEventListeners(this)
                .build();

            this.jda.awaitReady();
            this.plugin.setBridgeReady(true);
            updatePresence();
            registerSlashCommands();
            sendLifecycleMessage(true);
            sendStartupBacklog();
            this.plugin.getLogger().info("Discord bridge connected.");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            this.plugin.getLogger().severe("Discord bridge startup was interrupted.");
        } catch (Exception exception) {
            this.plugin.getLogger().severe("Failed to start Discord bridge: " + exception.getMessage());
        }
    }

    public void shutdown() {
        sendLifecycleMessage(false);
        this.plugin.setBridgeReady(false);
        if (this.jda != null) {
            this.jda.shutdown();
            this.jda = null;
        }
    }

    public JDA getJda() {
        return this.jda;
    }

    public void queueLogLine(String line) {
        if (!this.plugin.isBridgeReady()) {
            this.plugin.addBacklogLine(line);
            return;
        }
        this.pendingLines.add(line);
        this.plugin.addBacklogLine(line);
    }

    public void flushBufferedLogs() {
        if (!this.plugin.isBridgeReady()) {
            return;
        }

        TextChannel channel = getConsoleChannel();
        if (channel == null) {
            return;
        }

        int batchSize = Math.max(1, this.plugin.getFeaturesConfig().getInt("relay.batch-size", 20));
        List<String> drained = new ArrayList<>(batchSize);
        for (int i = 0; i < batchSize; i++) {
            String line = this.pendingLines.poll();
            if (line == null) {
                break;
            }
            drained.add(line);
        }

        if (drained.isEmpty()) {
            return;
        }

        String joined = drained.stream().collect(Collectors.joining("\n"));
        for (MessageCreateData chunk : splitAsCodeBlocks(joined, Math.max(500, this.plugin.getFeaturesConfig().getInt("relay.discord-message-limit", 1900)))) {
            channel.sendMessage(chunk).queue();
        }
    }

    @Override
    public void onMessageReceived(@NotNull MessageReceivedEvent event) {
        if (event.getAuthor().isBot()) {
            return;
        }

        if (!event.isFromGuild()) {
            return;
        }

        TextChannel consoleChannel = getConsoleChannel();
        if (consoleChannel == null || !event.getChannel().getId().equals(consoleChannel.getId())) {
            return;
        }

        String raw = event.getMessage().getContentRaw().trim();
        if (raw.isEmpty()) {
            return;
        }

        FileConfiguration features = this.plugin.getFeaturesConfig();
        boolean prefixMode = features.getBoolean("commands.prefix-mode.enabled", true);
        boolean plainMode = features.getBoolean("commands.plain-message-mode.enabled", false);
        String prefix = features.getString("commands.prefix-mode.prefix", "!");

        String command = null;
        if (prefixMode && raw.startsWith(prefix)) {
            command = raw.substring(prefix.length()).trim();
        } else if (plainMode) {
            command = raw;
        }

        if (command == null || command.isBlank()) {
            return;
        }

        executeDiscordCommand(command, event.getAuthor().getAsTag(), event.getMessage());
    }

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        if (!event.isFromGuild()) {
            event.reply("This command only works in the configured guild.").setEphemeral(true).queue();
            return;
        }

        TextChannel consoleChannel = getConsoleChannel();
        String configuredGuild = this.plugin.getConfig().getString("discord.guild-id", "YOUR_GUILD_ID_HERE");
        if (consoleChannel == null || !event.getGuild().getId().equals(configuredGuild)) {
            event.reply("DiscordConsole is not fully configured yet.").setEphemeral(true).queue();
            return;
        }

        switch (event.getName()) {
            case "mc" -> {
                String command = event.getOption("command") == null ? "" : event.getOption("command").getAsString().trim();
                if (command.isBlank()) {
                    event.reply("Command cannot be blank.").setEphemeral(true).queue();
                    return;
                }
                executeDiscordCommand(command, event.getUser().getAsTag(), null);
                event.reply("Sent to console: `" + command + "`").queue();
            }
            case "mcstatus" -> event.replyEmbeds(buildStatusEmbed().build()).setEphemeral(true).queue();
            case "mctail" -> {
                String backlog = String.join("\n", this.plugin.getBacklogSnapshot());
                if (backlog.isBlank()) {
                    backlog = "No console lines buffered yet.";
                }
                List<MessageCreateData> chunks = splitAsCodeBlocks(backlog, 1800);
                event.reply(chunks.getFirst()).setEphemeral(true).queue(hook -> {
                    for (int i = 1; i < chunks.size(); i++) {
                        hook.sendMessage(chunks.get(i)).setEphemeral(true).queue();
                    }
                });
            }
            case "mchelp" -> event.replyEmbeds(buildHelpEmbed().build()).setEphemeral(true).queue();
            default -> event.reply("Unknown command.").setEphemeral(true).queue();
        }
    }

    private void executeDiscordCommand(String command, String actor, Message sourceMessage) {
        this.plugin.dispatchConsoleCommand(command, actor);

        if (this.plugin.getFeaturesConfig().getBoolean("audit.enabled", true)) {
            TextChannel auditChannel = getAuditChannel();
            if (auditChannel != null) {
                String sourceSuffix = sourceMessage == null ? "via slash command" : "from message " + sourceMessage.getId();
                auditChannel.sendMessage("`" + actor + "` executed `" + command + "` " + sourceSuffix + ".").queue();
            }
        }
    }

    private void registerSlashCommands() {
        Guild guild = getConfiguredGuild();
        if (guild == null) {
            this.plugin.getLogger().warning("Guild not found. Slash commands were not registered.");
            return;
        }

        guild.updateCommands()
            .addCommands(
                Commands.slash("mc", "Run a Minecraft console command")
                    .addOption(OptionType.STRING, "command", "Console command to run", true),
                Commands.slash("mcstatus", "Show server and bridge status"),
                Commands.slash("mctail", "Show the recent console backlog"),
                Commands.slash("mchelp", "Show DiscordConsole help")
            )
            .queue();
    }

    private void sendStartupBacklog() {
        if (!this.plugin.getFeaturesConfig().getBoolean("relay.send-startup-backlog", true)) {
            return;
        }

        TextChannel channel = getConsoleChannel();
        if (channel == null) {
            return;
        }

        List<String> backlog = this.plugin.getBacklogSnapshot();
        if (backlog.isEmpty()) {
            return;
        }

        String body = backlog.stream().collect(Collectors.joining("\n"));
        for (MessageCreateData chunk : splitAsCodeBlocks(body, 1800)) {
            channel.sendMessage(chunk).queue();
        }
    }

    private void sendLifecycleMessage(boolean starting) {
        if (!this.plugin.getFeaturesConfig().getBoolean("announcements.lifecycle-messages", true)) {
            return;
        }

        TextChannel channel = getConsoleChannel();
        if (channel == null) {
            return;
        }

        String message = starting
            ? ":white_check_mark: Minecraft server bridge connected at <t:" + Instant.now().getEpochSecond() + ":F>."
            : ":octagonal_sign: Minecraft server bridge shutting down at <t:" + Instant.now().getEpochSecond() + ":F>.";
        channel.sendMessage(message).queue();
    }

    private void updatePresence() {
        if (this.jda == null || !this.plugin.getFeaturesConfig().getBoolean("status.presence-enabled", true)) {
            return;
        }

        this.jda.getPresence().setPresence(OnlineStatus.ONLINE, Activity.playing(statusText()));
    }

    private String statusText() {
        return this.plugin.getFeaturesConfig().getString("status.presence-text", "Paper 1.21.11 console bridge");
    }

    private Guild getConfiguredGuild() {
        if (this.jda == null) {
            return null;
        }
        String guildId = this.plugin.getConfig().getString("discord.guild-id", "YOUR_GUILD_ID_HERE");
        if (guildId.isBlank() || guildId.contains("YOUR_")) {
            return null;
        }
        return this.jda.getGuildById(guildId);
    }

    private TextChannel getConsoleChannel() {
        Guild guild = getConfiguredGuild();
        if (guild == null) {
            return null;
        }
        String channelId = this.plugin.getConfig().getString("discord.console-channel-id", "YOUR_CONSOLE_CHANNEL_ID_HERE");
        if (channelId.isBlank() || channelId.contains("YOUR_")) {
            return null;
        }
        return guild.getTextChannelById(channelId);
    }

    private TextChannel getAuditChannel() {
        Guild guild = getConfiguredGuild();
        if (guild == null) {
            return null;
        }
        String channelId = this.plugin.getConfig().getString("discord.audit-channel-id", "").trim();
        if (channelId.isEmpty()) {
            return null;
        }
        return guild.getTextChannelById(channelId);
    }

    private EmbedBuilder buildStatusEmbed() {
        return new EmbedBuilder()
            .setTitle("DiscordConsole Status")
            .addField("Minecraft Version", Bukkit.getMinecraftVersion(), true)
            .addField("Online Players", String.valueOf(Bukkit.getOnlinePlayers().size()), true)
            .addField("Max Players", String.valueOf(Bukkit.getMaxPlayers()), true)
            .addField("Bridge Ready", String.valueOf(this.plugin.isBridgeReady()), true)
            .addField("Queue Size", String.valueOf(this.pendingLines.size()), true)
            .addField("TPS", formatTps(), true)
            .setTimestamp(Instant.now());
    }

    private EmbedBuilder buildHelpEmbed() {
        return new EmbedBuilder()
            .setTitle("DiscordConsole Commands")
            .setDescription("Use the configured console channel or these slash commands.")
            .addField("Message Command", "Use the configured prefix from `features.yml`, or enable plain-message mode.", false)
            .addField("/mc", "Run any console command as the server console.", false)
            .addField("/mcstatus", "Show bridge and server status.", false)
            .addField("/mctail", "Show recent buffered console lines.", false)
            .addField("/mchelp", "Show this help embed.", false)
            .setTimestamp(Instant.now());
    }

    private String formatTps() {
        try {
            double[] tps = Bukkit.getServer().getTPS();
            return String.format("%.2f / %.2f / %.2f", tps[0], tps[1], tps[2]);
        } catch (Throwable ignored) {
            return "Unavailable";
        }
    }

    private List<MessageCreateData> splitAsCodeBlocks(String body, int maxLength) {
        List<MessageCreateData> chunks = new ArrayList<>();
        String sanitized = body.replace("```", "''' ");
        String[] lines = sanitized.split("\\r?\\n");
        StringBuilder current = new StringBuilder();

        for (String line : lines) {
            if (current.length() + line.length() + 1 > maxLength && current.length() > 0) {
                chunks.add(new MessageCreateBuilder().setContent("```ansi\n" + current + "\n```").build());
                current.setLength(0);
            }

            if (line.length() > maxLength) {
                int start = 0;
                while (start < line.length()) {
                    int end = Math.min(line.length(), start + maxLength);
                    String piece = line.substring(start, end);
                    chunks.add(new MessageCreateBuilder().setContent("```ansi\n" + piece + "\n```").build());
                    start = end;
                }
                continue;
            }

            if (current.length() > 0) {
                current.append('\n');
            }
            current.append(line);
        }

        if (current.length() > 0 || chunks.isEmpty()) {
            chunks.add(new MessageCreateBuilder().setContent("```ansi\n" + current + "\n```").build());
        }

        return chunks;
    }
}
