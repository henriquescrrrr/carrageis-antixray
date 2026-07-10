package pt.henrique.antiXRAY.listeners;

import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import pt.henrique.antiXRAY.config.ConfigManager;
import pt.henrique.antiXRAY.service.AntiXrayService;

import java.util.List;

/**
 * Handles explosions and pistons to revert spoofed blocks.
 */
public final class ExplosionListener implements Listener {

    private final AntiXrayService service;
    private final ConfigManager config;

    public ExplosionListener(AntiXrayService service, ConfigManager config) {
        this.service = service;
        this.config = config;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (!config.isTriggerExplosion()) return;
        handleExposedBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (!config.isTriggerExplosion()) return;
        handleExposedBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (!config.isTriggerPiston()) return;
        handleExposedBlocks(event.getBlocks());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (!config.isTriggerPiston()) return;
        handleExposedBlocks(event.getBlocks());
    }

    private void handleExposedBlocks(List<Block> blocks) {
        for (Block block : blocks) {
            service.handleBlockExposeForAll(
                    block.getX(), block.getY(), block.getZ(), block.getWorld());
        }
    }
}

