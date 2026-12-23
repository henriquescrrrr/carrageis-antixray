package pt.henrique.antiXRAY.service;

import org.bukkit.*;
import org.bukkit.block.Biome;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import pt.henrique.antiXRAY.AntiXRAY;
import pt.henrique.antiXRAY.cache.PlayerSpoofCache;
import pt.henrique.antiXRAY.cache.PlayerSpoofCache.ChunkView;
import pt.henrique.antiXRAY.config.ConfigManager;
import pt.henrique.antiXRAY.ore.OreSelector;
import pt.henrique.antiXRAY.scanner.ChunkScanner;
import pt.henrique.antiXRAY.scanner.ChunkScanner.BlockPos;
import pt.henrique.antiXRAY.scanner.ChunkScanner.Neighborhood;
import pt.henrique.antiXRAY.sender.BlockSender;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * Central orchestrator for the AntiXray system.
 * Coordinates scanning, caching, and sending of fake ore blocks.
 */
public final class AntiXrayService {

    /** Size of the vanilla ore feature that lays the rock pocket under every ice cave ore. */
    private static final int ICE_CAVE_POCKET_SIZE = 20;

    private final AntiXRAY plugin;
    private final ConfigManager config;
    private final ChunkScanner scanner;
    private final BlockSender sender;
    /** Swapped on reload; read by async compute tasks. */
    private volatile OreSelector oreSelector;

    /**
     * Per-player spoof caches. Keyed by player UUID.
     */
    private final ConcurrentHashMap<UUID, PlayerSpoofCache> playerCaches = new ConcurrentHashMap<>();

    /**
     * Shared spoof results in seed-mode WORLD: worldId → chunkKey → immutable spoof map.
     * In WORLD mode the fake ores of a chunk are identical for every player, so the
     * expensive scan + vein computation runs once per chunk instead of once per player
     * (previously N× CPU and N× heap for identical data). Entries are evicted when the
     * server unloads the chunk and cleared on stop/reload.
     */
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<Long, Map<BlockPos, Material>>> sharedChunkCache = new ConcurrentHashMap<>();

    /**
     * Rate limiter: chunks processed this tick. Reset every tick.
     */
    private final AtomicInteger chunksThisTick = new AtomicInteger(0);

    private BukkitTask refreshTask;
    private BukkitTask tickResetTask;

    public AntiXrayService(AntiXRAY plugin, ConfigManager config) {
        this.plugin = plugin;
        this.config = config;
        this.scanner = new ChunkScanner(config);
        this.sender = new BlockSender(plugin, config);
        this.sender.setStaleSpoofHandler(this::discardStaleSpoof);
        this.oreSelector = new OreSelector(config);
    }

    public void start() {
        sender.start();

        // Reset chunks-per-tick counter every tick
        tickResetTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> chunksThisTick.set(0), 1L, 1L);

        // Periodic refresh task
        int interval = config.getRefreshIntervalTicks();
        if (interval > 0) {
            refreshTask = Bukkit.getScheduler().runTaskTimer(plugin, this::periodicRefresh, interval, interval);
        }
    }

    public void stop() {
        if (refreshTask != null) { refreshTask.cancel(); refreshTask = null; }
        if (tickResetTask != null) { tickResetTask.cancel(); tickResetTask = null; }

        // Revert synchronously BEFORE stopping the sender: sender.stop() clears the
        // queue, so anything merely enqueued here would be dropped and players would
        // keep ghost ores after /reload or a plugin-manager disable.
        for (Player player : Bukkit.getOnlinePlayers()) {
            PlayerSpoofCache cache = playerCaches.get(player.getUniqueId());
            if (cache == null) continue;
            List<BlockPos> remaining = cache.remainingByWorld().get(player.getWorld().getUID());
            if (remaining != null) revertNow(player, remaining);
        }
        sender.stop();
        playerCaches.clear();
        sharedChunkCache.clear();
    }

    /** Send real block data for the given positions immediately. Main thread only. */
    private void revertNow(Player player, List<BlockPos> positions) {
        World world = player.getWorld();
        for (BlockPos pos : positions) {
            // Never touch unloaded chunks (would force a synchronous chunk load)
            if (!world.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) continue;
            Location loc = new Location(world, pos.x(), pos.y(), pos.z());
            player.sendBlockChange(loc, loc.getBlock().getBlockData());
        }
    }

    /**
     * Reload after config change.
     */
    public void reload() {
        stop();
        oreSelector = new OreSelector(config);
        start();

        // Re-process all online players
        for (Player player : Bukkit.getOnlinePlayers()) {
            processPlayerSurroundings(player);
        }
    }

    /**
     * Get or create the cache for a player.
     */
    public PlayerSpoofCache getCache(UUID playerId) {
        return playerCaches.computeIfAbsent(playerId, k -> new PlayerSpoofCache());
    }

    /**
     * Remove cache for a player (on quit).
     */
    public void removeCache(UUID playerId) {
        playerCaches.remove(playerId);
        // no revert needed, player is disconnecting
    }

    /**
     * Drop a player's spoof cache when they change worlds. The client discarded the
     * old world's chunks, so no revert is needed; keeping the entries would only
     * feed stale state to a world the player may re-enter later (re-processing is
     * cheap and deterministic).
     */
    public void clearCacheOnWorldChange(UUID playerId) {
        PlayerSpoofCache cache = playerCaches.get(playerId);
        if (cache != null) cache.clear();
    }

    /** The configured processing radius, in chunks. */
    public int radiusChunks() {
        return config.getRadiusMode() == ConfigManager.RadiusMode.CHUNKS
                ? config.getRadiusChunks()
                : (config.getRadiusBlocks() >> 4) + 1;
    }

    /**
     * Process all chunks in radius around a player.
     */
    public void processPlayerSurroundings(Player player) {
        if (!config.isEnabled()) return;
        if (!player.isOnline()) return;
        if (player.hasPermission(config.getBypassPermission())) return;
        World world = player.getWorld();
        if (!config.isWorldEnabled(world.getName())) return;

        int pcx = player.getLocation().getBlockX() >> 4;
        int pcz = player.getLocation().getBlockZ() >> 4;
        int radius = radiusChunks();

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                processChunkForPlayer(player, world, pcx + dx, pcz + dz);
            }
        }
    }

    /**
     * Process a single chunk for a player.
     * Rate-limited by maxChunksPerTick. Main thread only.
     */
    public void processChunkForPlayer(Player player, World world, int chunkX, int chunkZ) {
        if (!config.isEnabled()) return;
        if (player.hasPermission(config.getBypassPermission())) return;
        if (!config.isWorldEnabled(world.getName())) return;
        if (!world.isChunkLoaded(chunkX, chunkZ)) return;

        boolean isNether = world.getEnvironment() == World.Environment.NETHER;
        if (isNether && !config.isNetherEnabled()) return;
        if (!isNether && !config.isOverworldEnabled()) return;

        UUID playerId = player.getUniqueId();
        UUID worldId = world.getUID();

        // Skip if already processed for this player+world+chunk
        if (getCache(playerId).getChunk(worldId, chunkX, chunkZ) != null) return;

        boolean shareResults = config.getSeedMode() == ConfigManager.SeedMode.WORLD;

        // Fast path: in WORLD seed mode the result is player-independent, so reuse a
        // chunk another player (or an earlier pass) already computed — no scan at all.
        if (shareResults) {
            Map<Long, Map<BlockPos, Material>> worldShared = sharedChunkCache.get(worldId);
            Map<BlockPos, Material> cached = worldShared == null
                    ? null : worldShared.get(PlayerSpoofCache.chunkKey(chunkX, chunkZ));
            if (cached != null) {
                applySpoofs(player, worldId, chunkX, chunkZ, cached);
                return;
            }
        }

        // Rate limit actual scans
        if (chunksThisTick.incrementAndGet() > config.getMaxChunksPerTick()) {
            // Defer to next tick. Re-resolve the player by UUID then — holding the
            // Player reference would act on a stale entity if they disconnect.
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                Player p = Bukkit.getPlayer(playerId);
                if (p == null || !p.isOnline()) return;
                World w = p.getWorld();
                if (!w.getUID().equals(worldId)) return;
                processChunkForPlayer(p, w, chunkX, chunkZ);
            }, 1L);
            return;
        }

        // Snapshots on the main thread: the chunk itself plus its loaded horizontal
        // neighbours, so border columns are checked against the real neighbour blocks.
        // A missing neighbour makes the border count as exposed (never spoofed).
        Neighborhood neigh;
        try {
            Chunk chunk = world.getChunkAt(chunkX, chunkZ);
            // Palette test only. Biomes are copied into the snapshot just for the chunks that need them.
            boolean iceCaves = !isNether && config.isIceCavePockets() && chunk.contains(Biome.ICE_CAVES);
            neigh = new Neighborhood(
                    chunk.getChunkSnapshot(false, iceCaves, false),
                    snapshotIfLoaded(world, chunkX - 1, chunkZ),
                    snapshotIfLoaded(world, chunkX + 1, chunkZ),
                    snapshotIfLoaded(world, chunkX, chunkZ - 1),
                    snapshotIfLoaded(world, chunkX, chunkZ + 1),
                    iceCaves);
        } catch (Exception e) {
            return;
        }

        long worldSeed = world.getSeed();
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight();

        if (config.isAsyncCompute()) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                Map<BlockPos, Material> spoofed = computeSpoofedBlocks(neigh, isNether, worldSeed, playerId, minY, maxY);
                Bukkit.getScheduler().runTask(plugin, () ->
                        finishProcessing(playerId, worldId, chunkX, chunkZ, shareResults, spoofed));
            });
        } else {
            Map<BlockPos, Material> spoofed = computeSpoofedBlocks(neigh, isNether, worldSeed, playerId, minY, maxY);
            finishProcessing(playerId, worldId, chunkX, chunkZ, shareResults, spoofed);
        }
    }

    private ChunkSnapshot snapshotIfLoaded(World world, int chunkX, int chunkZ) {
        return world.isChunkLoaded(chunkX, chunkZ)
                ? world.getChunkAt(chunkX, chunkZ).getChunkSnapshot(false, false, false)
                : null;
    }

    /**
     * Main thread: store the computed result (sharing it in WORLD mode) and send it.
     * The shared store happens even if the requesting player logged out meanwhile,
     * so the work is not wasted for the next player.
     */
    private void finishProcessing(UUID playerId, UUID worldId, int chunkX, int chunkZ,
                                  boolean shareResults, Map<BlockPos, Material> spoofed) {
        Map<BlockPos, Material> result = spoofed;
        if (shareResults) {
            Map<BlockPos, Material> existing = sharedChunkCache
                    .computeIfAbsent(worldId, k -> new ConcurrentHashMap<>())
                    .putIfAbsent(PlayerSpoofCache.chunkKey(chunkX, chunkZ), spoofed);
            if (existing != null) result = existing; // keep every player on one shared instance
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) return;
        if (!player.getWorld().getUID().equals(worldId)) return; // changed world while computing
        applySpoofs(player, worldId, chunkX, chunkZ, result);
    }

    /** Record the processed chunk for the player and queue the fake blocks. */
    private void applySpoofs(Player player, UUID worldId, int chunkX, int chunkZ,
                             Map<BlockPos, Material> spoofed) {
        getCache(player.getUniqueId()).putChunk(worldId, chunkX, chunkZ, spoofed);
        if (spoofed.isEmpty()) return;
        sender.enqueueSpoofBatch(player.getUniqueId(), worldId, spoofed);
        if (config.isDebug()) {
            plugin.getLogger().info("[Debug] Spoofed " + spoofed.size() +
                    " blocks in chunk [" + chunkX + "," + chunkZ + "] for " + player.getName());
        }
    }

    /**
     * Compute the spoofed blocks for a chunk. Safe to call from any thread.
     * The returned map is immutable (it may be cached and shared between players).
     */
    private Map<BlockPos, Material> computeSpoofedBlocks(Neighborhood neigh, boolean isNether,
                                                          long worldSeed, UUID playerId,
                                                          int minY, int maxY) {
        ChunkSnapshot snapshot = neigh.center();
        int chunkX = snapshot.getX();
        int chunkZ = snapshot.getZ();
        long chunkSeed = OreSelector.computeSeed(worldSeed, chunkX, chunkZ, playerId, config);
        OreSelector selector = this.oreSelector; // stable reference across the whole computation

        List<BlockPos> eligible = scanner.scanEligibleBlocks(neigh, isNether, minY, maxY);
        if (eligible.isEmpty()) return Collections.emptyMap();

        ConfigManager.PlacementMode mode = isNether
                ? config.getNetherPlacementMode()
                : config.getOverworldPlacementMode();

        Map<BlockPos, Material> result;
        Set<Material> baseBlocks = isNether ? config.getNetherBaseBlocks() : config.getOverworldBaseBlocks();
        if (mode == ConfigManager.PlacementMode.VEINS) {
            result = computeVeinSpoofedBlocks(eligible, chunkSeed, isNether, neigh, minY, maxY, selector);

            // Generate fake amethyst geodes in overworld
            if (!isNether && config.isGeodesEnabled()) {
                Random geodeRng = new Random(chunkSeed ^ 0x6E0DE5L);
                if (geodeRng.nextDouble() < config.getGeodeChancePerChunk()) {
                    // geode blocks override any vein blocks at the same position
                    result.putAll(generateFakeGeode(neigh, baseBlocks, chunkSeed, minY, maxY));
                }
            }
        } else {
            result = computeScatterSpoofedBlocks(eligible, chunkSeed, isNether, snapshot, selector);
        }

        return result.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(result);
    }

    /**
     * Original scatter-based placement (DENSITY or PERCENT modes).
     * Picks random individual blocks from the eligible list.
     */
    private Map<BlockPos, Material> computeScatterSpoofedBlocks(List<BlockPos> eligible, long chunkSeed,
                                                                 boolean isNether, ChunkSnapshot snapshot,
                                                                 OreSelector selector) {
        int count;
        if (isNether) {
            if (config.getNetherPlacementMode() == ConfigManager.PlacementMode.DENSITY) {
                count = config.getNetherDensityPerChunk();
            } else {
                count = (int) (eligible.size() * config.getNetherPercent() / 100.0);
            }
        } else {
            if (config.getOverworldPlacementMode() == ConfigManager.PlacementMode.DENSITY) {
                count = config.getOverworldDensityPerChunk();
            } else {
                count = (int) (eligible.size() * config.getOverworldPercent() / 100.0);
            }
        }
        count = Math.min(count, eligible.size());

        Map<BlockPos, Material> result = new HashMap<>();
        if (count <= 0) return result;

        Random rng = new Random(chunkSeed);
        Collections.shuffle(eligible, rng);

        int deepslateY = config.getDeepslateYThreshold();

        for (int i = 0; i < count; i++) {
            BlockPos pos = eligible.get(i);
            Material host = snapshot.getBlockType(pos.x() & 15, pos.y(), pos.z() & 15);
            Material fakeOre = isNether
                    ? selector.selectNether(chunkSeed, pos.x(), pos.y(), pos.z(), host)
                    : selector.selectOverworld(chunkSeed, pos.x(), pos.y(), pos.z(), host, deepslateY);
            // No ore of this type generates at this Y inside this host block: leave it real.
            if (fakeOre == null) continue;
            result.put(pos, fakeOre);
        }
        return result;
    }

    /**
     * Vein-based placement (VEINS mode).
     * Picks random seed positions from eligible (hidden) blocks, then grows a connected vein
     * outward from each seed into ANY adjacent base block in the chunk — not just hidden ones.
     * This produces realistic multi-block vein SHAPES that match real ore generation.
     *
     * KEY ANTI-XRAY PRINCIPLE: Only the HIDDEN portions of each vein are sent as fake ores.
     * A block is "hidden" if ALL 6 faces are against opaque blocks (no air, water, lava, etc.).
     *
     * SECOND PRINCIPLE: a vein only grows through, and only replaces, blocks the same ore
     * could replace in vanilla. Host rock is visible to a cheating client, so a fake ore in
     * rock that cannot host it, or a rock that hosts real ore but never a fake one, sorts the
     * two apart with certainty. A seed in the ice_caves biome goes through
     * {@link #addIceCaveVein}, which paints the rock pocket vanilla puts around its ore there.
     */
    private Map<BlockPos, Material> computeVeinSpoofedBlocks(List<BlockPos> eligible, long chunkSeed, boolean isNether,
                                                              Neighborhood neigh,
                                                              int minY, int maxY, OreSelector selector) {
        ChunkSnapshot snapshot = neigh.center();
        // Always a mutable map: the caller merges geode blocks into it.
        Map<BlockPos, Material> result = new HashMap<>();

        int veinsPerChunk = isNether ? config.getNetherVeinsPerChunk() : config.getOverworldVeinsPerChunk();
        if (veinsPerChunk <= 0) return result;

        Random rng = new Random(chunkSeed);
        int deepslateY = config.getDeepslateYThreshold();
        int chunkWorldX = snapshot.getX() << 4;
        int chunkWorldZ = snapshot.getZ() << 4;

        // Build a set of eligible (hidden) world positions for O(1) filtering.
        // Veins grow through any host block for realistic shapes, but only hidden
        // blocks in this set are actually sent as fake ores to the client.
        Set<BlockPos> eligibleWorldSet = new HashSet<>(eligible);

        // Track which LOCAL positions have already been used by any vein (prevents overlap)
        Set<BlockPos> usedLocal = new HashSet<>();

        // Shuffle eligible list to pick random seed positions
        Collections.shuffle(eligible, rng);

        int seedIndex = 0;
        for (int v = 0; v < veinsPerChunk && seedIndex < eligible.size(); v++) {
            // Find a seed position that hasn't been used yet
            BlockPos seedWorld = null;
            BlockPos seedLocal = null;
            boolean iceCave = false;
            while (seedIndex < eligible.size()) {
                BlockPos candidate = eligible.get(seedIndex++);
                BlockPos candidateLocal = new BlockPos(candidate.x() & 15, candidate.y(), candidate.z() & 15);
                if (!usedLocal.contains(candidateLocal)) {
                    iceCave = neigh.isIceCave(candidateLocal.x(), candidateLocal.y(), candidateLocal.z());
                    // Packed ice or calcite outside the biome: an iceberg, a geode, a build.
                    if (!iceCave && neigh.iceCaves() && !config.getOverworldBaseBlocks().contains(
                            snapshot.getBlockType(candidateLocal.x(), candidateLocal.y(), candidateLocal.z()))) continue;
                    seedWorld = candidate;
                    seedLocal = candidateLocal;
                    break;
                }
            }
            if (seedWorld == null) break;
            if (iceCave) {
                addIceCaveVein(result, seedLocal, snapshot, eligibleWorldSet, usedLocal, rng, minY, maxY, selector);
                continue;
            }

            // Select which ore type this vein will be. Both the seed's Y and the rock it
            // sits in restrict the choice, exactly as the feature's height range and target
            // predicate do in vanilla.
            Material seedHost = snapshot.getBlockType(seedLocal.x(), seedLocal.y(), seedLocal.z());
            ConfigManager.OreEntry owEntry = null;
            ConfigManager.NetherOreEntry netherEntry = null;
            Set<Material> hosts;
            int minVein, maxVein;
            if (isNether) {
                netherEntry = selector.selectNetherEntry(rng, seedWorld.y(), seedHost);
                if (netherEntry == null) continue; // no ore generates here in vanilla
                hosts = netherEntry.hosts();
                minVein = netherEntry.minVeinSize();
                maxVein = netherEntry.maxVeinSize();
            } else {
                owEntry = selector.selectOverworldEntry(rng, seedWorld.y(), seedHost);
                if (owEntry == null) continue; // no ore generates here in vanilla
                hosts = owEntry.hosts();
                minVein = owEntry.minVeinSize();
                maxVein = owEntry.maxVeinSize();
            }

            int targetSize = minVein + rng.nextInt(Math.max(1, maxVein - minVein + 1));

            // Grow the vein through the blocks this ore may replace, nothing else.
            List<BlockPos> veinLocal = growVein(seedLocal, targetSize,
                    pos -> hosts.contains(snapshot.getBlockType(pos.x(), pos.y(), pos.z())),
                    usedLocal, rng, minY, maxY);

            for (BlockPos localPos : veinLocal) {
                // Convert local chunk coords back to world coords
                BlockPos worldPos = new BlockPos(chunkWorldX + localPos.x(), localPos.y(), chunkWorldZ + localPos.z());

                // CRITICAL: Only spoof blocks that are completely hidden (not exposed to air/caves).
                // If a player could see this block without X-Ray, we do NOT place a fake ore here.
                if (!eligibleWorldSet.contains(worldPos)) continue;

                // The ore state follows the rock being replaced, block by block: a vein
                // crossing from stone into deepslate changes variant, one crossing from
                // stone into granite keeps the plain variant.
                Material host = snapshot.getBlockType(localPos.x(), localPos.y(), localPos.z());
                Material mat = isNether
                        ? netherEntry.variant()
                        : OreSelector.variantFor(owEntry, host, worldPos.y(), deepslateY);
                result.put(worldPos, mat);
            }
        }

        return result;
    }

    /**
     * One fake vein in the ice_caves biome, built the way vanilla builds a real one: a pocket
     * of stone or deepslate replaces packed ice, calcite and tuff, and the ore goes inside it.
     * Ore straight into the ice would be provably fake, and no ore there at all would leave
     * every ore in a pocket provably real. Andesite, diorite and granite keep their look
     * inside the pocket, because vanilla lays the first two over it afterwards.
     */
    private void addIceCaveVein(Map<BlockPos, Material> result, BlockPos seed, ChunkSnapshot snapshot,
                                Set<BlockPos> eligibleWorldSet, Set<BlockPos> usedLocal, Random rng,
                                int minY, int maxY, OreSelector selector) {
        ConfigManager.OreEntry entry = selector.selectIceCaveEntry(rng, seed.y());
        if (entry == null) return;
        int targetSize = entry.minVeinSize()
                + rng.nextInt(Math.max(1, entry.maxVeinSize() - entry.minVeinSize() + 1));

        Set<BlockPos> pocket = iceCavePocket(seed, rng, minY, maxY);
        Predicate<BlockPos> canHost = pos -> {
            if (!pocket.contains(pos)) return false;
            Material real = snapshot.getBlockType(pos.x(), pos.y(), pos.z());
            return entry.hosts().contains(real) || ConfigManager.ICE_CAVE_POCKET_HOSTS.contains(real);
        };
        // The ore starts at the seed, or next to it when the pocket was moved off the chunk border.
        BlockPos start = null;
        int best = Integer.MAX_VALUE;
        for (BlockPos pos : pocket) {
            int dx = pos.x() - seed.x(), dy = pos.y() - seed.y(), dz = pos.z() - seed.z();
            int distance = dx * dx + dy * dy + dz * dz;
            if (distance < best && !usedLocal.contains(pos) && canHost.test(pos)) {
                best = distance;
                start = pos;
            }
        }
        if (start == null) return;

        int chunkWorldX = snapshot.getX() << 4;
        int chunkWorldZ = snapshot.getZ() << 4;
        for (BlockPos pos : pocket) {
            Material real = snapshot.getBlockType(pos.x(), pos.y(), pos.z());
            if (real != Material.TUFF && !ConfigManager.ICE_CAVE_POCKET_HOSTS.contains(real)) continue;
            BlockPos worldPos = new BlockPos(chunkWorldX + pos.x(), pos.y(), chunkWorldZ + pos.z());
            // Never over the ore of an earlier vein, never where a player could see it.
            if (eligibleWorldSet.contains(worldPos)) result.putIfAbsent(worldPos, OreSelector.iceCaveRock(pos.y()));
        }
        for (BlockPos pos : growVein(start, targetSize, canHost, usedLocal, rng, minY, maxY)) {
            BlockPos worldPos = new BlockPos(chunkWorldX + pos.x(), pos.y(), chunkWorldZ + pos.z());
            if (!eligibleWorldSet.contains(worldPos)) continue;
            Material host = snapshot.getBlockType(pos.x(), pos.y(), pos.z());
            result.put(worldPos, OreSelector.iceCaveVariantFor(entry, host, pos.y()));
        }
    }

    /**
     * The shape vanilla's OreFeature gives a feature of size {@link #ICE_CAVE_POCKET_SIZE}: a
     * row of overlapping spheres along a random horizontal line, 20 to 50 blocks. It is moved
     * back inside the chunk when it crosses the border, so that no pocket ends in a flat cut.
     */
    private static Set<BlockPos> iceCavePocket(BlockPos seed, Random rng, int minY, int maxY) {
        double angle = rng.nextDouble() * Math.PI;
        double half = ICE_CAVE_POCKET_SIZE / 8.0;
        double dirX = Math.sin(angle) * half;
        double dirZ = Math.cos(angle) * half;
        double y0 = seed.y() + rng.nextInt(3) - 2;
        double y1 = seed.y() + rng.nextInt(3) - 2;

        Set<BlockPos> cells = new LinkedHashSet<>();
        int loX = 0, hiX = 15, loZ = 0, hiZ = 15;
        for (int i = 0; i < ICE_CAVE_POCKET_SIZE; i++) {
            double t = (double) i / ICE_CAVE_POCKET_SIZE;
            double cx = seed.x() + dirX - 2 * dirX * t;
            double cy = y0 + (y1 - y0) * t;
            double cz = seed.z() + dirZ - 2 * dirZ * t;
            double r = ((Math.sin(Math.PI * t) + 1) * rng.nextDouble() * ICE_CAVE_POCKET_SIZE / 16.0 + 1) / 2;
            for (int x = (int) Math.floor(cx - r); x <= (int) Math.floor(cx + r); x++) {
                for (int y = (int) Math.floor(cy - r); y <= (int) Math.floor(cy + r); y++) {
                    for (int z = (int) Math.floor(cz - r); z <= (int) Math.floor(cz + r); z++) {
                        double dx = x + 0.5 - cx, dy = y + 0.5 - cy, dz = z + 0.5 - cz;
                        if (dx * dx + dy * dy + dz * dz >= r * r) continue;
                        cells.add(new BlockPos(x, y, z));
                        loX = Math.min(loX, x);
                        hiX = Math.max(hiX, x);
                        loZ = Math.min(loZ, z);
                        hiZ = Math.max(hiZ, z);
                    }
                }
            }
        }
        // The pocket is at most 9 blocks long, so it crosses one side at most on each axis.
        int moveX = -loX + 15 - hiX;
        int moveZ = -loZ + 15 - hiZ;
        Set<BlockPos> pocket = new LinkedHashSet<>();
        for (BlockPos c : cells) {
            if (c.y() >= minY && c.y() < maxY) pocket.add(new BlockPos(c.x() + moveX, c.y(), c.z() + moveZ));
        }
        return pocket;
    }

    /**
     * Grow a vein from a seed position by expanding to adjacent host blocks in the chunk.
     * Uses a random BFS approach similar to vanilla ore generation.
     * Growth expands into any block this ore may replace, so vein shapes are realistic and
     * a vein can span a granite or tuff boundary the way a real one does.
     * The caller is responsible for filtering out exposed blocks before spoofing.
     *
     * All coordinates are LOCAL chunk coords (x: 0-15, z: 0-15, y: world Y).
     */
    private List<BlockPos> growVein(BlockPos seed, int targetSize,
                                     Predicate<BlockPos> canHost,
                                     Set<BlockPos> used, Random rng,
                                     int minY, int maxY) {
        List<BlockPos> vein = new ArrayList<>();
        List<BlockPos> frontier = new ArrayList<>();
        Set<BlockPos> visited = new HashSet<>();

        vein.add(seed);
        used.add(seed);
        visited.add(seed);

        // Seed neighbors into frontier
        addNeighborsToFrontier(seed, visited, used, frontier, canHost, minY, maxY);

        while (vein.size() < targetSize && !frontier.isEmpty()) {
            int idx = rng.nextInt(frontier.size());
            BlockPos next = frontier.remove(idx);
            vein.add(next);
            used.add(next);
            addNeighborsToFrontier(next, visited, used, frontier, canHost, minY, maxY);
        }

        return vein;
    }

    /**
     * Add valid neighbors of a position to the frontier list.
     * A neighbor is valid if it's within chunk bounds, not already visited/used,
     * and the ore may replace the block there.
     */
    private void addNeighborsToFrontier(BlockPos pos, Set<BlockPos> visited, Set<BlockPos> used,
                                         List<BlockPos> frontier,
                                         Predicate<BlockPos> canHost,
                                         int minY, int maxY) {
        int[][] offsets = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] off : offsets) {
            int nx = pos.x() + off[0];
            int ny = pos.y() + off[1];
            int nz = pos.z() + off[2];

            // Stay within chunk boundaries (local coords: 0-15 for x/z)
            if (nx < 0 || nx > 15 || nz < 0 || nz > 15 || ny < minY || ny >= maxY) continue;

            BlockPos neighbor = new BlockPos(nx, ny, nz);
            if (visited.contains(neighbor) || used.contains(neighbor)) continue;
            visited.add(neighbor);

            // Any host block is a valid growth target — not just hidden ones
            if (canHost.test(neighbor)) {
                frontier.add(neighbor);
            }
        }
    }

    /**
     * Generates a fake amethyst geode inside a chunk.
     * Called from computeSpoofedBlocks() when the geode chance check passes.
     *
     * Structure (from outside in):
     *   1. Smooth Basalt shell (radius R)
     *   2. Calcite layer (radius R-1)
     *   3. Amethyst Block / Budding Amethyst (radius R-2)
     *   4. Air cavity in the center (radius R-3, not spoofed — whatever is really there stays)
     *
     * Only blocks whose real type is a base block (stone/deepslate) are spoofed.
     * Blocks that are exposed (visible without X-Ray) are NOT spoofed, maintaining the
     * anti-xray principle: legit players never see fake structures.
     */
    private Map<BlockPos, Material> generateFakeGeode(Neighborhood neigh, Set<Material> baseBlocks,
                                                       long chunkSeed, int minY, int maxY) {
        ChunkSnapshot snapshot = neigh.center();
        Random rng = new Random(chunkSeed ^ 0xA3E7457L);

        int geodMinY = Math.max(config.getGeodeMinY(), minY);
        int geodMaxY = Math.min(config.getGeodeMaxY(), maxY);
        if (geodMaxY - geodMinY < 10) return Collections.emptyMap();

        // Random center position within chunk
        int cx = rng.nextInt(16);
        int cy = geodMinY + rng.nextInt(geodMaxY - geodMinY);
        int cz = rng.nextInt(16);
        // Only base rock is painted, so in an ice cave the shell would stop at the ice.
        // Vanilla drops a geode that starts in packed ice (#geode_invalid_blocks).
        if (neigh.isIceCave(cx, cy, cz)) return Collections.emptyMap();

        int outerR = config.getGeodeMinRadius() + rng.nextInt(
                Math.max(1, config.getGeodeMaxRadius() - config.getGeodeMinRadius() + 1));

        int chunkWorldX = snapshot.getX() << 4;
        int chunkWorldZ = snapshot.getZ() << 4;

        Material shellMat = config.getGeodeOuterShell();
        Material calciteMat = config.getGeodeMiddleLayer();
        Material amethystMat = config.getGeodeInnerBlock();
        Material buddingMat = config.getGeodeBuddingBlock();
        double buddingChance = config.getGeodeBuddingChance();

        Map<BlockPos, Material> result = new HashMap<>();

        for (int dx = -outerR; dx <= outerR; dx++) {
            for (int dy = -outerR; dy <= outerR; dy++) {
                for (int dz = -outerR; dz <= outerR; dz++) {
                    int bx = cx + dx;
                    int by = cy + dy;
                    int bz = cz + dz;

                    // Stay within chunk bounds
                    if (bx < 0 || bx > 15 || bz < 0 || bz > 15 || by < minY || by >= maxY) continue;

                    double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);

                    // Add noise for organic, non-perfect-sphere shape
                    double noise = (rng.nextDouble() - 0.5) * 1.5;
                    dist += noise;

                    Material mat;
                    if (dist <= outerR - 3) {
                        // Inner cavity — don't spoof, represents the air pocket inside
                        continue;
                    } else if (dist <= outerR - 2) {
                        // Amethyst layer
                        mat = (rng.nextDouble() < buddingChance) ? buddingMat : amethystMat;
                    } else if (dist <= outerR - 1) {
                        // Calcite layer
                        mat = calciteMat;
                    } else if (dist <= outerR) {
                        // Smooth basalt shell
                        mat = shellMat;
                    } else {
                        continue;
                    }

                    // Only spoof if the real block is a base block (stone/deepslate)
                    Material real = snapshot.getBlockType(bx, by, bz);
                    if (!baseBlocks.contains(real)) continue;

                    // Only spoof hidden blocks — same neighbour-aware exposure check as
                    // the scanner, so fake geodes never leak into caves either.
                    if (scanner.isExposed(neigh, bx, by, bz, minY, maxY)) continue;

                    BlockPos worldPos = new BlockPos(chunkWorldX + bx, by, chunkWorldZ + bz);
                    result.put(worldPos, mat);
                }
            }
        }

        return result;
    }

    /**
     * Handle a block being broken or becoming exposed.
     * Reverts the spoofed block at the given position and all 6 adjacent blocks for this player.
     *
     * This is the key "trolling" mechanism: when an X-Ray user mines toward a fake ore,
     * this method fires and instantly reverts the fake ore to its real block (stone/deepslate).
     */
    public void handleBlockExpose(Player player, World world, int worldX, int worldY, int worldZ) {
        if (!config.isEnabled()) return;
        UUID playerId = player.getUniqueId();
        PlayerSpoofCache cache = playerCaches.get(playerId);
        if (cache == null) return;
        UUID worldId = world.getUID();

        // Revert the broken block itself
        BlockPos brokenPos = new BlockPos(worldX, worldY, worldZ);
        Material wasSpoofed = cache.markReverted(worldId, brokenPos);
        if (wasSpoofed != null) {
            sender.enqueueRevert(playerId, worldId, brokenPos);
        }

        // Check and revert all 6 adjacent blocks (they may now be exposed)
        int[][] offsets = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] off : offsets) {
            BlockPos adj = new BlockPos(worldX + off[0], worldY + off[1], worldZ + off[2]);
            Material adjSpoofed = cache.markReverted(worldId, adj);
            if (adjSpoofed != null) {
                sender.enqueueRevert(playerId, worldId, adj);
            }
        }
    }

    /**
     * Handle exposure at a position for ALL nearby players.
     *
     * Also retires the exposed position and its 6 neighbours from the shared
     * WORLD-mode cache: per-player reverted marks die with the client chunk view,
     * but the shared map outlives them (it is only evicted on server chunk
     * unload). Without this, any later re-send — relog, re-entering render
     * distance — would paint the fake back over the real block, for players not
     * even online right now, as an unbreakable ghost ore.
     */
    public void handleBlockExposeForAll(int worldX, int worldY, int worldZ, World world) {
        if (!config.isEnabled()) return;
        UUID worldId = world.getUID();
        removeSharedSpoof(worldId, new BlockPos(worldX, worldY, worldZ));
        int[][] offsets = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] off : offsets) {
            removeSharedSpoof(worldId, new BlockPos(worldX + off[0], worldY + off[1], worldZ + off[2]));
        }
        for (Player player : world.getPlayers()) {
            if (player.hasPermission(config.getBypassPermission())) continue;
            handleBlockExpose(player, world, worldX, worldY, worldZ);
        }
    }

    /**
     * Whether the given position is currently spoofed — and not yet reverted —
     * for this player. Cheap map lookups only, safe for hot event paths.
     */
    public boolean isSpoofedFor(Player player, World world, int worldX, int worldY, int worldZ) {
        PlayerSpoofCache cache = playerCaches.get(player.getUniqueId());
        if (cache == null) return false;
        ChunkView view = cache.getChunk(world.getUID(), worldX >> 4, worldZ >> 4);
        return view != null && view.isSpoofed(new BlockPos(worldX, worldY, worldZ));
    }

    /**
     * Send-time validation failed for a queued spoof: the real block at the
     * position is no longer a base block (mined, replaced or exploded since the
     * snapshot), so the cached entry is stale. Nothing was sent, so no revert is
     * needed — mark the position reverted for the player so remainingSpoofed()
     * stops offering it, and drop it from the shared cache so it never comes
     * back for anyone. Main thread only (called from the sender drain).
     */
    private void discardStaleSpoof(UUID playerId, UUID worldId, BlockPos pos) {
        PlayerSpoofCache cache = playerCaches.get(playerId);
        if (cache != null) cache.markReverted(worldId, pos);
        removeSharedSpoof(worldId, pos);
    }

    /**
     * Permanently drop one position from the shared WORLD-mode cache. The cached
     * maps are immutable and shared by every player's ChunkView, so the entry is
     * replaced atomically with a rebuilt smaller copy — computeIfPresent on the
     * concurrent map is safe against the putIfAbsent of the async-compute path.
     * Existing views keep the old instance (their per-player reverted set already
     * hides the position); views created afterwards start from the pruned map.
     * When the last position goes, the chunk entry is removed entirely and the
     * next player triggers a fresh recompute against the real world.
     */
    private void removeSharedSpoof(UUID worldId, BlockPos pos) {
        ConcurrentHashMap<Long, Map<BlockPos, Material>> worldShared = sharedChunkCache.get(worldId);
        if (worldShared == null) return;
        worldShared.computeIfPresent(PlayerSpoofCache.chunkKey(pos.x() >> 4, pos.z() >> 4),
                (key, spoofed) -> {
                    if (!spoofed.containsKey(pos)) return spoofed; // untouched — keep the shared instance
                    if (spoofed.size() == 1) return null;          // last fake gone — drop the chunk entry
                    Map<BlockPos, Material> pruned = new HashMap<>(spoofed);
                    pruned.remove(pos);
                    return Collections.unmodifiableMap(pruned);
                });
    }

    /**
     * Flush all spoofed blocks for a player, reverting to real blocks.
     */
    public void flushPlayer(Player player) {
        UUID playerId = player.getUniqueId();
        PlayerSpoofCache cache = playerCaches.get(playerId);
        if (cache == null) return;

        for (Map.Entry<UUID, List<BlockPos>> entry : cache.remainingByWorld().entrySet()) {
            for (BlockPos pos : entry.getValue()) {
                sender.enqueueRevert(playerId, entry.getKey(), pos);
            }
        }
        cache.clear();
    }

    /**
     * Flush all players.
     */
    public void flushAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            flushPlayer(player);
        }
    }

    /**
     * Server unloaded a chunk: drop the shared result and every player's view of it.
     * A chunk only unloads when no player is near it, so no client still displays it.
     */
    public void evictChunk(World world, int chunkX, int chunkZ) {
        UUID worldId = world.getUID();
        Map<Long, Map<BlockPos, Material>> shared = sharedChunkCache.get(worldId);
        if (shared != null) shared.remove(PlayerSpoofCache.chunkKey(chunkX, chunkZ));
        for (PlayerSpoofCache cache : playerCaches.values()) {
            cache.removeChunk(worldId, chunkX, chunkZ);
        }
    }

    /**
     * The client received chunk data (Paper packet event). Fresh chunk data wipes any
     * block changes sent before it arrived, so spoofs computed while the chunk was
     * still in the client's send queue would silently vanish (fast travel/elytra).
     * Re-send the remaining spoofs; or, if the chunk was never processed for this
     * player and is within radius, process it now.
     */
    public void onClientChunkReceive(Player player, World world, int chunkX, int chunkZ) {
        if (!config.isEnabled()) return;
        if (!Bukkit.isPrimaryThread()) {
            Bukkit.getScheduler().runTask(plugin, () -> onClientChunkReceive(player, world, chunkX, chunkZ));
            return;
        }
        if (!player.isOnline()) return;
        if (player.hasPermission(config.getBypassPermission())) return;
        if (!config.isWorldEnabled(world.getName())) return;

        UUID worldId = world.getUID();
        PlayerSpoofCache cache = playerCaches.get(player.getUniqueId());
        ChunkView view = cache == null ? null : cache.getChunk(worldId, chunkX, chunkZ);
        if (view != null) {
            Map<BlockPos, Material> remaining = view.remainingSpoofed();
            if (!remaining.isEmpty()) {
                sender.enqueueSpoofBatch(player.getUniqueId(), worldId, remaining);
            }
            return;
        }

        // First sight of this chunk: spoof it if it's within the processing radius.
        int pcx = player.getLocation().getBlockX() >> 4;
        int pcz = player.getLocation().getBlockZ() >> 4;
        int radius = radiusChunks();
        if (Math.abs(chunkX - pcx) <= radius && Math.abs(chunkZ - pcz) <= radius) {
            processChunkForPlayer(player, world, chunkX, chunkZ);
        }
    }

    /**
     * The client unloaded a chunk: its fake ores are gone client-side, so drop the
     * player's view. If the player comes back, the chunk is re-processed — results
     * are deterministic, so they see the exact same fakes again.
     */
    public void onClientChunkUnload(Player player, World world, int chunkX, int chunkZ) {
        PlayerSpoofCache cache = playerCaches.get(player.getUniqueId());
        if (cache != null) cache.removeChunk(world.getUID(), chunkX, chunkZ);
    }

    /**
     * Periodic refresh: process chunks that entered a player's radius since the last
     * pass (fallback for anything the move/teleport/chunk-receive triggers missed).
     *
     * Deliberately does NOT evict-and-revert distant chunks: the client still renders
     * chunks far beyond the spoof radius, and reverting fakes at a distance is an
     * ORACLE — an x-ray user could tell fake ores from real ones just by walking away
     * and watching which ones disappear. Views die when the client unloads the chunk
     * (onClientChunkUnload) or the server does (evictChunk).
     */
    private void periodicRefresh() {
        if (!config.isEnabled()) return;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.hasPermission(config.getBypassPermission())) continue;
            World world = player.getWorld();
            if (!config.isWorldEnabled(world.getName())) continue;

            int pcx = player.getLocation().getBlockX() >> 4;
            int pcz = player.getLocation().getBlockZ() >> 4;
            int radius = radiusChunks();

            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    // processChunkForPlayer skips already-processed chunks
                    processChunkForPlayer(player, world, pcx + dx, pcz + dz);
                }
            }
        }
    }

    public ConfigManager getConfig() { return config; }

    /** Number of chunks in the shared WORLD-mode cache (all worlds). */
    public int sharedChunkCount() {
        int count = 0;
        for (Map<Long, Map<BlockPos, Material>> w : sharedChunkCache.values()) count += w.size();
        return count;
    }

    /** Current block-change queue size. */
    public int queueSize() {
        return sender.queueSize();
    }

    /**
     * Get debug info string.
     */
    public String debugInfo(Player player) {
        PlayerSpoofCache cache = playerCaches.get(player.getUniqueId());
        int spoofed = cache == null ? 0 : cache.totalSpoofedCount();
        int chunks = cache == null ? 0 : cache.cachedChunkCount();
        return "Spoofed blocks: " + spoofed + ", Queue: " + sender.queueSize() +
                ", Cached chunks: " + chunks + ", Shared chunks: " + sharedChunkCount();
    }
}
