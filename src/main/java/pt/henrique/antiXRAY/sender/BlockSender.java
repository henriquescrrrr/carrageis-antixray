package pt.henrique.antiXRAY.sender;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import pt.henrique.antiXRAY.AntiXRAY;
import pt.henrique.antiXRAY.config.ConfigManager;
import pt.henrique.antiXRAY.scanner.ChunkScanner.BlockPos;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Throttled block change sender.
 * Queues block changes and drains up to maxBlockChangesPerTick each tick on the main thread.
 */
public final class BlockSender {

    public record BlockChange(UUID playerId, UUID worldId, int x, int y, int z, Material material) {}

    private final ConcurrentLinkedQueue<BlockChange> queue = new ConcurrentLinkedQueue<>();
    private final ConfigManager config;
    private final AntiXRAY plugin;
    private BukkitTask task;

    public BlockSender(AntiXRAY plugin, ConfigManager config) {
        this.plugin = plugin;
        this.config = config;
    }

    /**
     * Start the drain task. Must be called on enable.
     */
    public void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::drain, 1L, 1L);
    }

    /**
     * Stop the drain task and clear the queue.
     */
    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        queue.clear();
    }

    /**
     * Enqueue a real block revert for a player (sends the actual server-side block).
     * The material is set to null, meaning "send real block".
     */
    public void enqueueRevert(UUID playerId, UUID worldId, BlockPos pos) {
        queue.add(new BlockChange(playerId, worldId, pos.x(), pos.y(), pos.z(), null));
    }

    /**
     * Enqueue a batch of fake block changes.
     */
    public void enqueueSpoofBatch(UUID playerId, UUID worldId, Map<BlockPos, Material> blocks) {
        for (Map.Entry<BlockPos, Material> entry : blocks.entrySet()) {
            BlockPos pos = entry.getKey();
            queue.add(new BlockChange(playerId, worldId, pos.x(), pos.y(), pos.z(), entry.getValue()));
        }
    }

    /**
     * Get the current queue size (for debug).
     */
    public int queueSize() {
        return queue.size();
    }

    /**
     * Drain up to maxBlockChangesPerTick from the queue.
     * Must run on main thread.
     */
    private void drain() {
        int max = config.getMaxBlockChangesPerTick();
        int sent = 0;

        while (sent < max) {
            BlockChange change = queue.poll();
            if (change == null) break;

            Player player = Bukkit.getPlayer(change.playerId());
            if (player == null || !player.isOnline()) continue;

            World world = player.getWorld();
            // Drop changes queued for another world: dimensions share the same
            // coordinate space, so a stale cross-world change would desync blocks at
            // the same coordinates of the world the player is in now.
            if (!world.getUID().equals(change.worldId())) continue;
            // Only send when the target chunk is currently loaded: loc.getBlock() on
            // an unloaded chunk would force a synchronous chunk load on the main
            // thread (a severe TPS stall when reverts target far-away chunks).
            if (!world.isChunkLoaded(change.x() >> 4, change.z() >> 4)) continue;

            Location loc = new Location(world, change.x(), change.y(), change.z());

            if (change.material() == null) {
                // Revert: send real block data
                player.sendBlockChange(loc, loc.getBlock().getBlockData());
            } else {
                // Spoof: send fake block data
                player.sendBlockChange(loc, change.material().createBlockData());
            }
            sent++;
        }
    }
}
