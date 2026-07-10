package pt.henrique.antiXRAY.i18n;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import pt.henrique.antiXRAY.AntiXRAY;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Per-player language manager. Loads every lang/*.yml, resolves the locale per player
 * via PlayerSettingsHook and falls back to the config locale. Uses legacy ampersand colours.
 */
public class LangManager {

    private final AntiXRAY plugin;
    private final PlayerSettingsHook settingsHook;
    private final Map<String, FileConfiguration> languages = new HashMap<>();
    private String defaultLocale;
    private String defaultPrefix;

    public LangManager(AntiXRAY plugin, PlayerSettingsHook settingsHook) {
        this.plugin = plugin;
        this.settingsHook = settingsHook;
        load();
    }

    public void load() {
        languages.clear();
        // Default locale is pt_PT (this is a Portuguese-first plugin); en_US is only
        // the emergency fallback if the configured locale file is missing entirely.
        defaultLocale = plugin.getConfig().getString("locale", "pt_PT");
        saveLangFileIfAbsent("lang/en_US.yml");
        saveLangFileIfAbsent("lang/pt_PT.yml");

        File langDir = new File(plugin.getDataFolder(), "lang");
        if (langDir.isDirectory()) {
            File[] files = langDir.listFiles((dir, name) -> name.endsWith(".yml"));
            if (files != null) {
                for (File file : files) {
                    String locale = file.getName().replace(".yml", "");
                    FileConfiguration cfg = YamlConfiguration.loadConfiguration(file);
                    InputStream jar = plugin.getResource("lang/" + file.getName());
                    if (jar != null) {
                        cfg.setDefaults(YamlConfiguration.loadConfiguration(
                                new InputStreamReader(jar, StandardCharsets.UTF_8)));
                    }
                    languages.put(locale, cfg);
                }
            }
        }

        if (!languages.containsKey(defaultLocale)) {
            plugin.getLogger().warning("Language " + defaultLocale + ".yml not found, falling back to en_US.");
            InputStream fb = plugin.getResource("lang/en_US.yml");
            if (fb != null) {
                languages.put("en_US", YamlConfiguration.loadConfiguration(
                        new InputStreamReader(fb, StandardCharsets.UTF_8)));
                defaultLocale = "en_US";
            }
        }

        defaultPrefix = messages(defaultLocale).getString("prefix", "");
        plugin.getLogger().info("[Lang] Loaded " + languages.size() + " language(s): " + languages.keySet());
    }

    public String getPlayerLocale(Player player) {
        if (settingsHook != null && settingsHook.isAvailable()) {
            String lang = settingsHook.getLanguage(player);
            if (lang != null && languages.containsKey(lang)) return lang;
        }
        return defaultLocale;
    }

    public Component get(Player player, String key, Map<String, String> replacements) {
        String locale = getPlayerLocale(player);
        return LegacyComponentSerializer.legacyAmpersand().deserialize(prefix(locale) + raw(locale, key, replacements));
    }

    public Component get(String key, Map<String, String> replacements) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(prefix(defaultLocale) + raw(defaultLocale, key, replacements));
    }

    public void send(CommandSender sender, String key, Map<String, String> replacements) {
        if (sender instanceof Player player) sender.sendMessage(get(player, key, replacements));
        else sender.sendMessage(get(key, replacements));
    }

    public void send(CommandSender sender, String key) {
        send(sender, key, null);
    }

    private FileConfiguration messages(String locale) {
        FileConfiguration cfg = languages.get(locale);
        if (cfg != null) return cfg;
        cfg = languages.get(defaultLocale);
        return cfg != null ? cfg : new YamlConfiguration();
    }

    private String prefix(String locale) {
        return messages(locale).getString("prefix", defaultPrefix);
    }

    private String raw(String locale, String key, Map<String, String> replacements) {
        String msg = messages(locale).getString(key);
        if (msg == null) msg = messages(defaultLocale).getString(key, "&cMissing message: " + key);
        if (replacements != null) {
            for (Map.Entry<String, String> e : replacements.entrySet()) {
                msg = msg.replace("{" + e.getKey() + "}", e.getValue());
            }
        }
        return msg;
    }

    private void saveLangFileIfAbsent(String path) {
        File target = new File(plugin.getDataFolder(), path);
        if (!target.exists()) plugin.saveResource(path, false);
    }
}
