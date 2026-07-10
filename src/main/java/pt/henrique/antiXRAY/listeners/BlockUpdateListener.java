package pt.henrique.antiXRAY.listeners;

import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import pt.henrique.antiXRAY.config.ConfigManager;
import pt.henrique.antiXRAY.service.AntiXrayService;

/**
 * Covers the block-exposure paths that break/place/explosion/piston listeners miss:
 * flowing liquids, falling blocks and endermen, fading/melting blocks, decaying
 * leaves and burning blocks can all expose a hidden face without any of those events
 * firing — leaving a fake ore stuck in a now-visible wall.
 */
public final class BlockUpdateListener implements Listener {

    private final AntiXrayService service;
    private final ConfigManager config;

    public BlockUpdateListener(AntiXrayService service, ConfigManager config) {
        this.service = service;
        this.config = config;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        // Liquid flows into (or dragon egg teleports to) the target block
        expose(event.getToBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        // Falling block lands/starts falling, enderman picks/places, etc.
        expose(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        expose(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLeavesDecay(LeavesDecayEvent event) {
        expose(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        expose(event.getBlock());
    }

    private void expose(Block block) {
        if (!config.isTriggerBlockUpdate()) return;
        service.handleBlockExposeForAll(
                block.getX(), block.getY(), block.getZ(), block.getWorld());
    }
}
