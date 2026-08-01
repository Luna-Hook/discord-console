package dev.arnav.discordconsole;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

public final class PluginCommandHandler implements CommandExecutor, TabCompleter {

    private final DiscordConsolePlugin plugin;

    public PluginCommandHandler(DiscordConsolePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (args.length == 0) {
            sender.sendMessage("/discordconsole reload|status");
            return true;
        }

        if (args[0].equalsIgnoreCase("reload")) {
            this.plugin.reloadPlugin();
            sender.sendMessage("DiscordConsole reloaded.");
            return true;
        }

        if (args[0].equalsIgnoreCase("status")) {
            sender.sendMessage("Bridge ready: " + this.plugin.isBridgeReady());
            sender.sendMessage("Discord configured guild: " + this.plugin.getConfig().getString("discord.guild-id"));
            sender.sendMessage("Discord configured channel: " + this.plugin.getConfig().getString("discord.console-channel-id"));
            return true;
        }

        sender.sendMessage("Unknown subcommand.");
        return true;
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
        if (args.length == 1) {
            return List.of("reload", "status");
        }
        return List.of();
    }
}
