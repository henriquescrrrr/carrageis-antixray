package pt.henrique.antiXRAY.command;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pt.henrique.antiXRAY.config.ConfigManager;
import pt.henrique.antiXRAY.i18n.LangManager;
import pt.henrique.antiXRAY.service.AntiXrayService;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** /antixray command handler. Sub-commands: reload, debug, flush, info. */
public final class AntiXrayCommand implements CommandExecutor, TabCompleter {

    private static final String PERMISSION = "antixray.admin";

    private final AntiXrayService service;
    private final ConfigManager config;
    private final LangManager lang;

    public AntiXrayCommand(AntiXrayService service, ConfigManager config, LangManager lang) {
        this.service = service;
        this.config = config;
        this.lang = lang;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            lang.send(sender, "no-permission");
            return true;
        }
        if (args.length == 0) {
            sendUsage(sender);
            return true;
        }
        switch (args[0].toLowerCase()) {
            case "reload" -> handleReload(sender);
            case "debug" -> handleDebug(sender, args);
            case "flush" -> handleFlush(sender, args);
            case "info" -> handleInfo(sender);
            default -> sendUsage(sender);
        }
        return true;
    }

    private void handleReload(CommandSender sender) {
        config.reload();
        service.reload();
        lang.load();
        lang.send(sender, "reloaded");
    }

    private void handleDebug(CommandSender sender, String[] args) {
        if (args.length < 2) {
            lang.send(sender, "debug-status", Map.of("state", config.isDebug() ? "ON" : "OFF"));
            return;
        }
        boolean on = args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("true");
        config.setDebug(on);
        lang.send(sender, on ? "debug-on" : "debug-off");
    }

    private void handleFlush(CommandSender sender, String[] args) {
        if (args.length < 2 || args[1].equalsIgnoreCase("all") || args[1].equals("*")) {
            service.flushAll();
            lang.send(sender, "flushed-all");
            for (Player player : Bukkit.getOnlinePlayers()) {
                service.processPlayerSurroundings(player);
            }
        } else {
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                lang.send(sender, "player-not-found", Map.of("player", args[1]));
                return;
            }
            service.flushPlayer(target);
            service.processPlayerSurroundings(target);
            lang.send(sender, "flushed-player", Map.of("player", target.getName()));
        }
    }

    private void handleInfo(CommandSender sender) {
        if (sender instanceof Player player) {
            lang.send(sender, "info-player", Map.of("info", service.debugInfo(player)));
        } else {
            lang.send(sender, "info-console", Map.of(
                    "enabled", String.valueOf(config.isEnabled()),
                    "debug", String.valueOf(config.isDebug()),
                    "shared", String.valueOf(service.sharedChunkCount()),
                    "queue", String.valueOf(service.queueSize())));
        }
    }

    private void sendUsage(CommandSender sender) {
        lang.send(sender, "usage-header");
        lang.send(sender, "usage-reload");
        lang.send(sender, "usage-debug");
        lang.send(sender, "usage-flush");
        lang.send(sender, "usage-info");
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
                                                @NotNull String label, @NotNull String[] args) {
        if (!sender.hasPermission(PERMISSION)) return List.of();
        if (args.length == 1) {
            return filterStartsWith(Arrays.asList("reload", "debug", "flush", "info"), args[0]);
        }
        if (args.length == 2) {
            return switch (args[0].toLowerCase()) {
                case "debug" -> filterStartsWith(Arrays.asList("on", "off"), args[1]);
                case "flush" -> {
                    List<String> names = new ArrayList<>();
                    names.add("all");
                    for (Player p : Bukkit.getOnlinePlayers()) names.add(p.getName());
                    yield filterStartsWith(names, args[1]);
                }
                default -> List.of();
            };
        }
        return List.of();
    }

    private List<String> filterStartsWith(List<String> options, String prefix) {
        String lower = prefix.toLowerCase();
        return options.stream().filter(s -> s.toLowerCase().startsWith(lower)).collect(Collectors.toList());
    }
}
