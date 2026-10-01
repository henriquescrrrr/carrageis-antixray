package pt.henrique.antiXRAY;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import pt.henrique.antiXRAY.api.AntiXrayApi;
import pt.henrique.antiXRAY.command.AntiXrayCommand;
import pt.henrique.antiXRAY.config.ConfigManager;
import pt.henrique.antiXRAY.i18n.LangManager;
import pt.henrique.antiXRAY.i18n.PlayerSettingsHook;
import pt.henrique.antiXRAY.listeners.*;
import pt.henrique.antiXRAY.service.AntiXrayService;

public final class AntiXRAY extends JavaPlugin {

    private static AntiXRAY instance;
    private ConfigManager configManager;
    private AntiXrayService service;
    private final PlayerSettingsHook settingsHook = new PlayerSettingsHook();
    private LangManager langManager;

    @Override
    public void onEnable() {
        instance = this;

        configManager = new ConfigManager(this);

        settingsHook.init(getLogger());
        langManager = new LangManager(this, settingsHook);

        service = new AntiXrayService(this, configManager);
        service.start();

        PluginManager pm = getServer().getPluginManager();
        pm.registerEvents(new PlayerMoveListener(this, service), this);
        pm.registerEvents(new ChunkLoadListener(service), this);
        pm.registerEvents(new BlockBreakListener(service), this);
        pm.registerEvents(new BlockDamageListener(service), this);
        pm.registerEvents(new BlockPlaceListener(service, configManager), this);
        pm.registerEvents(new ExplosionListener(service, configManager), this);
        pm.registerEvents(new BlockUpdateListener(service, configManager), this);
        try {
            pm.registerEvents(new ClientChunkListener(service), this);
        } catch (Throwable t) {
            getLogger().warning("Paper packet chunk events unavailable (" + t +
                    ") - falling back to move/load triggers only.");
        }

        getServer().getServicesManager().register(
                AntiXrayApi.class, new AntiXrayApi(service), this, ServicePriority.Normal);

        PluginCommand cmd = getCommand("antixray");
        if (cmd != null) {
            AntiXrayCommand executor = new AntiXrayCommand(service, configManager, langManager);
            cmd.setExecutor(executor);
            cmd.setTabCompleter(executor);
        }

        getLogger().info("AntiXRAY enabled - ghost ore obfuscation active.");
        if (configManager.isDebug()) {
            getLogger().info("[Debug] Debug mode is ON.");
        }
    }

    @Override
    public void onDisable() {
        if (service != null) {
            service.stop();
        }
        getLogger().info("AntiXRAY disabled - all fake ores reverted.");
        instance = null;
    }

    public static AntiXRAY getInstance() {
        return instance;
    }

    public ConfigManager getConfigManager() {
        return configManager;
    }

    public AntiXrayService getService() {
        return service;
    }

    public LangManager getLangManager() {
        return langManager;
    }
}
