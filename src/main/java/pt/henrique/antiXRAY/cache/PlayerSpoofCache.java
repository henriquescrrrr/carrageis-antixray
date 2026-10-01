package pt.henrique.antiXRAY.cache;

import org.bukkit.Material;
import pt.henrique.antiXRAY.scanner.ChunkScanner.BlockPos;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-player record of which chunks were processed and which spoofed positions were
 * already reverted for that player.
 *
 * World-aware: everything is keyed by (world UID, chunk key). Different worlds share
 * the same coordinate space (chunk (10,20) exists in both the overworld and the
 * nether), so a coordinate-only key would collide between dimensions.
 *
 * The spoof map inside a view is IMMUTABLE and may be shared by many players (in
 * seed-mode WORLD each chunk is computed once and reused); the only per-player state
 * is the set of positions already reverted for this player.
 */
public final class PlayerSpoofCache {

    /** A player's view of one processed chunk. */
    public static final class ChunkView {
        private final Map<BlockPos, Material> spoofed;   // immutable, possibly shared
        private final Set<BlockPos> reverted = ConcurrentHashMap.newKeySet();

        ChunkView(Map<BlockPos, Material> spoofed) {
            this.spoofed = spoofed;
        }

        /** Whether this position is spoofed and not yet reverted for this player. */
        public boolean isSpoofed(BlockPos pos) {
            return spoofed.containsKey(pos) && !reverted.contains(pos);
        }

        /** Spoofed positions not yet reverted for this player. Do not mutate. */
        public Map<BlockPos, Material> remainingSpoofed() {
            if (reverted.isEmpty()) return spoofed;
            Map<BlockPos, Material> out = new HashMap<>(spoofed);
            out.keySet().removeAll(reverted);
            return out;
        }

        public int remainingCount() {
            return Math.max(0, spoofed.size() - reverted.size());
        }
    }

    /** worldId → chunkKey → view */
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<Long, ChunkView>> worlds = new ConcurrentHashMap<>();

    /**
     * Compute a chunk key from chunk coordinates.
     */
    public static long chunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    /**
     * Mark a chunk as processed for this player, storing its spoofed blocks.
     * An empty map is stored too — "processed, nothing to fake" must survive as a
     * marker so the chunk is not rescanned on every trigger.
     */
    public void putChunk(UUID worldId, int chunkX, int chunkZ, Map<BlockPos, Material> spoofedBlocks) {
        worlds.computeIfAbsent(worldId, k -> new ConcurrentHashMap<>())
                .put(chunkKey(chunkX, chunkZ), new ChunkView(spoofedBlocks));
    }

    /**
     * Get the view for a chunk, or null if not processed.
     */
    public ChunkView getChunk(UUID worldId, int chunkX, int chunkZ) {
        Map<Long, ChunkView> w = worlds.get(worldId);
        return w == null ? null : w.get(chunkKey(chunkX, chunkZ));
    }

    /**
     * Mark a position as reverted for this player.
     * Returns the fake material if it was spoofed and not yet reverted (the caller
     * should send a revert), null otherwise. Never double-reverts a position.
     */
    public Material markReverted(UUID worldId, BlockPos pos) {
        ChunkView view = getChunk(worldId, pos.x() >> 4, pos.z() >> 4);
        if (view == null) return null;
        Material mat = view.spoofed.get(pos);
        if (mat == null) return null;
        return view.reverted.add(pos) ? mat : null;
    }

    /**
     * Remove an entire chunk from the cache (client or server unloaded it).
     */
    public void removeChunk(UUID worldId, int chunkX, int chunkZ) {
        Map<Long, ChunkView> w = worlds.get(worldId);
        if (w != null) w.remove(chunkKey(chunkX, chunkZ));
    }

    /**
     * Remaining (not yet reverted) spoofed positions, grouped by world.
     */
    public Map<UUID, List<BlockPos>> remainingByWorld() {
        Map<UUID, List<BlockPos>> out = new HashMap<>();
        for (Map.Entry<UUID, ConcurrentHashMap<Long, ChunkView>> we : worlds.entrySet()) {
            List<BlockPos> list = new ArrayList<>();
            for (ChunkView view : we.getValue().values()) {
                list.addAll(view.remainingSpoofed().keySet());
            }
            if (!list.isEmpty()) out.put(we.getKey(), list);
        }
        return out;
    }

    /**
     * Clear all cached data.
     */
    public void clear() {
        worlds.clear();
    }

    /**
     * Total number of live (not reverted) spoofed blocks across all chunks.
     */
    public int totalSpoofedCount() {
        int count = 0;
        for (ConcurrentHashMap<Long, ChunkView> w : worlds.values()) {
            for (ChunkView view : w.values()) count += view.remainingCount();
        }
        return count;
    }

    /**
     * Number of processed chunks currently tracked.
     */
    public int cachedChunkCount() {
        int count = 0;
        for (ConcurrentHashMap<Long, ChunkView> w : worlds.values()) count += w.size();
        return count;
    }
}
