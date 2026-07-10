package pt.henrique.antiXRAY.listeners;

import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import pt.henrique.antiXRAY.config.ConfigManager;
import pt.henrique.antiXRAY.service.AntiXrayService;

/**
 * On block place, reverts the spoofed block at the placed position
 * and updates adjacent blocks (a placed block may cover/uncover faces).
 */
public final class BlockPlaceListener implements Listener {

    private final AntiXrayService service;
    private final ConfigManager config;

    public BlockPlaceListener(AntiXrayService service, ConfigManager config) {
        this.service = service;
        this.config = config;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (!config.isTriggerBlockPlace()) return;

        Block block = event.getBlock();
        service.handleBlockExposeForAll(
                block.getX(), block.getY(), block.getZ(), block.getWorld());
    }
}

