package pt.henrique.antiXRAY.listeners;

import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDamageEvent;
import pt.henrique.antiXRAY.service.AntiXrayService;

/**
 * On block damage (the first dig swing), drops the illusion if the hit position
 * is spoofed for the digging player: a fake ore reveals itself at the first hit
 * instead of surviving until the break completes. Deliberately reveal-on-touch
 * only — no distance or line-of-sight reveal, which would hand an X-Ray user an
 * oracle to tell fakes from real ores without mining.
 */
public final class BlockDamageListener implements Listener {

    private final AntiXrayService service;

    public BlockDamageListener(AntiXrayService service) {
        this.service = service;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockDamage(BlockDamageEvent event) {
        Block block = event.getBlock();
        // Cheap map lookup first — almost every dig hits a real, unspoofed block.
        if (!service.isSpoofedFor(event.getPlayer(), block.getWorld(),
                block.getX(), block.getY(), block.getZ())) {
            return;
        }
        service.handleBlockExposeForAll(
                block.getX(), block.getY(), block.getZ(), block.getWorld());
    }
}
