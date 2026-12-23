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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Throttled block change sender.
 * Queues block changes and drains up to maxBlockChangesPerTick each tick on the main thread.
 */
public final class BlockSender {

    public record BlockChange(UUID playerId, UUID worldId, int x, int y, int z, Material material) {}

    /**
     * Invoked on the main thread when a queued spoof fails send-time validation
     * (the real block is no longer a base block). The send was dropped, so the
     * handler only has to retire the stale cache entry.
     */
    @FunctionalInterface
    public interface StaleSpoofHandler {
        void onStaleSpoof(UUID playerId, UUID worldId, BlockPos pos);
    }

    private final ConcurrentLinkedQueue<BlockChange> queue = new ConcurrentLinkedQueue<>();
    private final ConfigManager config;
    private final AntiXRAY plugin;
    private StaleSpoofHandler staleSpoofHandler;
    private BukkitTask task;

    public BlockSender(AntiXRAY plugin, ConfigManager config) {
        this.plugin = plugin;
        this.config = config;
    }

    /**
     * Install the callback that retires spoof entries dropped by send-time
     * validation. Must be set before {@link #start()}.
     */
    public void setStaleSpoofHandler(StaleSpoofHandler handler) {
        this.staleSpoofHandler = handler;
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
                // Revert: send real block data (never filtered — reverts are
                // inherently correct, they show whatever the server has).
                player.sendBlockChange(loc, loc.getBlock().getBlockData());
            } else {
                // Spoof: validate against the live world before sending. Cached
                // maps are computed from snapshots and shared between players, so
                // the real block may have changed since (mined to air, replaced,
                // exploded). Sending the fake anyway paints an unbreakable "ghost
                // ore" over the real block: the server sees air there, so no
                // BlockBreakEvent can ever fire to revert it. O(1) on a loaded
                // chunk — the isChunkLoaded guard above already ruled out a
                // synchronous chunk load.
                boolean isNether = world.getEnvironment() == World.Environment.NETHER;
                Set<Material> baseBlocks = isNether
                        ? config.getNetherBaseBlocks() : config.getOverworldBaseBlocks();
                Material real = loc.getBlock().getType();
                if (!baseBlocks.contains(real) && (isNether || !config.isIceCavePockets()
                        || !ConfigManager.ICE_CAVE_POCKET_HOSTS.contains(real))) {
                    if (staleSpoofHandler != null) {
                        staleSpoofHandler.onStaleSpoof(change.playerId(), change.worldId(),
                                new BlockPos(change.x(), change.y(), change.z()));
                    }
                    continue;
                }
                player.sendBlockChange(loc, change.material().createBlockData());
            }
            sent++;
        }
    }
}
