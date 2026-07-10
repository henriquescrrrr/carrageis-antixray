package pt.henrique.antiXRAY.listeners;

import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import pt.henrique.antiXRAY.service.AntiXrayService;

/**
 * On block break, reverts spoofed blocks at and adjacent to the broken position.
 */
public final class BlockBreakListener implements Listener {

    private final AntiXrayService service;

    public BlockBreakListener(AntiXrayService service) {
        this.service = service;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        // Update for ALL players that might have this position spoofed
        service.handleBlockExposeForAll(
                block.getX(), block.getY(), block.getZ(), block.getWorld());
    }
}

