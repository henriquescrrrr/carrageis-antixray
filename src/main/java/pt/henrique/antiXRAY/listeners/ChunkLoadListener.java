package pt.henrique.antiXRAY.listeners;

import org.bukkit.Chunk;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import pt.henrique.antiXRAY.service.AntiXrayService;

/**
 * Processes newly loaded chunks for nearby players and evicts caches when the
 * server unloads a chunk.
 */
public final class ChunkLoadListener implements Listener {

    private final AntiXrayService service;

    public ChunkLoadListener(AntiXrayService service) {
        this.service = service;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        Chunk chunk = event.getChunk();
        int chunkX = chunk.getX();
        int chunkZ = chunk.getZ();
        int radius = service.radiusChunks();

        for (Player player : chunk.getWorld().getPlayers()) {
            if (player.hasPermission(service.getConfig().getBypassPermission())) continue;
            int pcx = player.getLocation().getBlockX() >> 4;
            int pcz = player.getLocation().getBlockZ() >> 4;
            if (Math.abs(pcx - chunkX) <= radius && Math.abs(pcz - chunkZ) <= radius) {
                service.processChunkForPlayer(player, chunk.getWorld(), chunkX, chunkZ);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        service.evictChunk(event.getWorld(), event.getChunk().getX(), event.getChunk().getZ());
    }
}
