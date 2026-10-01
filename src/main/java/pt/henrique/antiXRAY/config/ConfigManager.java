package pt.henrique.antiXRAY.config;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import pt.henrique.antiXRAY.AntiXRAY;

import java.util.*;

/**
 * Loads and validates the plugin configuration.
 *
 * All settings live in an immutable {@link Settings} bundle behind a single volatile
 * reference: async compute tasks read config getters off the main thread while
 * /antixray reload rebuilds the config on the main thread. Building the whole bundle
 * first and publishing it with one volatile write means a reader can never observe a
 * half-built list or a mix of torn fields from the middle of a reload.
 */
public final class ConfigManager {

    public enum RadiusMode { CHUNKS, BLOCKS }
    public enum SeedMode { WORLD, PER_PLAYER }
    public enum PlacementMode { DENSITY, PERCENT, VEINS }

    /**
     * Which blocks a vanilla ore feature can turn into ore. Taken from the vanilla data
     * pack, not from taste: every overworld ore feature targets
     * {@code #minecraft:stone_ore_replaceables} and {@code #minecraft:deepslate_ore_replaceables},
     * every nether ore except ancient debris targets {@code minecraft:netherrack} by block
     * match, and ancient debris targets {@code #minecraft:base_stone_nether}.
     *
     * <p>Both directions of a mismatch break the plugin:
     * <ul>
     *   <li>A fake ore in a block that cannot host ore (cinnabar, sulfur, planks, basalt for
     *       gold) is a state the generator can never produce, so every such ore is provably
     *       fake. Do not add the 26.2 sulfur or cinnabar blocks here: they are bulk terrain
     *       written by the noise router and no ore feature targets them.</li>
     *   <li>A host left out (granite, diorite, andesite, tuff, or basalt/blackstone for
     *       ancient debris) is worse: real ore does generate there and fake ore never does,
     *       so every ore in it is provably real.</li>
     * </ul>
     */
    /** {@code #minecraft:stone_ore_replaceables} — ore here takes the plain variant. */
    public static final Set<Material> STONE_ORE_HOSTS =
            Set.of(Material.STONE, Material.GRANITE, Material.DIORITE, Material.ANDESITE);
    /** {@code #minecraft:deepslate_ore_replaceables} — ore here takes the DEEPSLATE_ variant. */
    public static final Set<Material> DEEPSLATE_ORE_HOSTS =
            Set.of(Material.DEEPSLATE);
    /**
     * {@code #minecraft:height_specific_ore_replaceables}, new in 26.3 — ore here takes the
     * plain variant at y 0 and above and the DEEPSLATE_ variant below. Tuff moved here out
     * of the deepslate tag. Chunks generated before 26.3 still hold deepslate ore in tuff
     * at any height; the plugin follows what the running version generates.
     */
    public static final Set<Material> HEIGHT_SPECIFIC_ORE_HOSTS =
            Set.of(Material.TUFF);
    /** Lowest Y at which a height-specific host takes the plain variant (vanilla 26.3). */
    public static final int HEIGHT_SPECIFIC_PLAIN_MIN_Y = 0;
    /** Union of both overworld tags. */
    public static final Set<Material> OVERWORLD_ORE_HOSTS =
            Set.of(Material.STONE, Material.GRANITE, Material.DIORITE, Material.ANDESITE,
                   Material.DEEPSLATE, Material.TUFF);
    /** {@code #minecraft:base_stone_nether} — only ancient debris uses this set. */
    public static final Set<Material> NETHER_ORE_HOSTS =
            Set.of(Material.NETHERRACK, Material.BASALT, Material.BLACKSTONE);
    /** Every nether ore other than ancient debris is a block match on netherrack alone. */
    public static final Set<Material> NETHERRACK_ONLY = Set.of(Material.NETHERRACK);

    public record OreEntry(Material stoneVariant, Material deepslateVariant, Set<Material> hosts,
                           int weight, int minVeinSize, int maxVeinSize, int minY, int maxY) {}
    public record NetherOreEntry(Material variant, Set<Material> hosts, int weight,
                                 int minVeinSize, int maxVeinSize, int minY, int maxY) {}

    /** One complete, effectively-immutable snapshot of every setting. */
    private static final class Settings {
        boolean enabled;
        boolean debugDefault;

        RadiusMode radiusMode;
        int radiusChunks;
        int radiusBlocks;

        int refreshIntervalTicks;
        int maxChunksPerTick;
        int maxBlockChangesPerTick;
        boolean asyncCompute;

        boolean considerWaterExposed;
        boolean considerLavaExposed;
        boolean considerLeavesExposed;

        SeedMode seedMode;
        boolean perPlayerSalt;

        boolean enforceVanillaOreHosts;

        boolean overworldEnabled;
        Set<Material> overworldBaseBlocks;
        int deepslateYThreshold;
        List<OreEntry> overworldOres;
        PlacementMode overworldPlacementMode;
        int overworldDensityPerChunk;
        double overworldPercent;
        int overworldVeinsPerChunk;

        boolean netherEnabled;
        Set<Material> netherBaseBlocks;
        List<NetherOreEntry> netherOres;
        PlacementMode netherPlacementMode;
        int netherDensityPerChunk;
        double netherPercent;
        int netherVeinsPerChunk;

        boolean geodesEnabled;
        double geodeChancePerChunk;
        int geodeMinY;
        int geodeMaxY;
        int geodeMinRadius;
        int geodeMaxRadius;
        Material geodeOuterShell;
        Material geodeMiddleLayer;
        Material geodeInnerBlock;
        Material geodeBuddingBlock;
        double geodeBuddingChance;
        boolean geodePlaceClusters;
        Material geodeClusterBlock;

        Set<String> enabledWorlds;
        Set<String> disabledWorlds;

        String bypassPermission;

        boolean triggerBlockPlace;
        boolean triggerExplosion;
        boolean triggerPiston;
        boolean triggerBlockUpdate;
    }

    private final AntiXRAY plugin;
    private volatile Settings s;
    /** Runtime-togglable via /antixray debug; reset from config on reload. */
    private volatile boolean debug;

    public ConfigManager(AntiXRAY plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        plugin.saveDefaultConfig();
        plugin.reloadConfig();
        FileConfiguration cfg = plugin.getConfig();
        Settings n = new Settings();

        // general
        n.enabled = cfg.getBoolean("general.enabled", true);
        n.debugDefault = cfg.getBoolean("general.debug", false);
        n.enforceVanillaOreHosts = cfg.getBoolean("general.enforce-vanilla-ore-hosts", true);

        // radius
        n.radiusMode = parseEnum(RadiusMode.class, cfg.getString("radius.mode", "CHUNKS"), RadiusMode.CHUNKS);
        n.radiusChunks = clampInt("radius.chunks", cfg.getInt("radius.chunks", 2), 1, 32);
        n.radiusBlocks = clampInt("radius.blocks", cfg.getInt("radius.blocks", 48), 16, 512);

        // updates
        n.refreshIntervalTicks = Math.max(0, cfg.getInt("updates.refresh-interval-ticks", 40)); // 0 = disabled
        n.maxChunksPerTick = clampInt("updates.max-chunks-per-tick",
                cfg.getInt("updates.max-chunks-per-tick", 2), 1, 64);
        n.maxBlockChangesPerTick = clampInt("updates.max-blockchanges-per-tick",
                cfg.getInt("updates.max-blockchanges-per-tick", 8000), 1, 100000);
        n.asyncCompute = cfg.getBoolean("updates.async-compute", true);

        // visibility
        n.considerWaterExposed = cfg.getBoolean("visibility.consider-water-exposed", true);
        n.considerLavaExposed = cfg.getBoolean("visibility.consider-lava-exposed", true);
        n.considerLeavesExposed = cfg.getBoolean("visibility.consider-leaves-exposed", false);

        // randomization
        n.seedMode = parseEnum(SeedMode.class, cfg.getString("randomization.seed-mode", "WORLD"), SeedMode.WORLD);
        n.perPlayerSalt = cfg.getBoolean("randomization.per-player-salt", true);

        // overworld
        n.overworldEnabled = cfg.getBoolean("overworld.enabled", true);
        Set<Material> owBase = parseMaterialSet(cfg.getStringList("overworld.base-blocks"));
        if (owBase.isEmpty()) owBase.addAll(OVERWORLD_ORE_HOSTS);
        n.overworldBaseBlocks = hostSet("overworld.base-blocks", owBase,
                OVERWORLD_ORE_HOSTS, n.enforceVanillaOreHosts);
        n.deepslateYThreshold = cfg.getInt("overworld.deepslate-y-threshold", 0);
        List<OreEntry> owOres = new ArrayList<>();
        ConfigurationSection oreSection = cfg.getConfigurationSection("overworld.fake-ores");
        if (oreSection != null) {
            for (String key : oreSection.getKeys(false)) {
                ConfigurationSection entry = oreSection.getConfigurationSection(key);
                if (entry == null) continue;
                Material stone = parseMaterial(entry.getString("stone-variant"));
                Material deep = parseMaterial(entry.getString("deepslate-variant"));
                int w = clampInt("overworld.fake-ores." + key + ".weight", entry.getInt("weight", 1), 0, 1000);
                int[] vein = validVeinRange("overworld.fake-ores." + key,
                        entry.getInt("min-vein-size", 3), entry.getInt("max-vein-size", 8));
                int[] yRange = validYRange("overworld.fake-ores." + key,
                        entry.getInt("min-y", -64), entry.getInt("max-y", 320));
                if (stone == null || deep == null) continue;
                Set<Material> hosts = oreHosts("overworld.fake-ores." + key, entry,
                        n.overworldBaseBlocks, OVERWORLD_ORE_HOSTS, n.enforceVanillaOreHosts);
                if (hosts.isEmpty()) continue;
                owOres.add(new OreEntry(stone, deep, hosts, w, vein[0], vein[1], yRange[0], yRange[1]));
            }
        }
        n.overworldOres = List.copyOf(owOres);
        n.overworldPlacementMode = parseEnum(PlacementMode.class,
                cfg.getString("overworld.placement.mode", "VEINS"), PlacementMode.VEINS);
        n.overworldDensityPerChunk = Math.max(0, cfg.getInt("overworld.placement.density-per-chunk", 80));
        n.overworldPercent = clampDouble("overworld.placement.percent",
                cfg.getDouble("overworld.placement.percent", 0.3), 0.0, 100.0);
        n.overworldVeinsPerChunk = Math.max(0, cfg.getInt("overworld.placement.veins-per-chunk", 60));

        // nether
        n.netherEnabled = cfg.getBoolean("nether.enabled", true);
        Set<Material> nBase = parseMaterialSet(cfg.getStringList("nether.base-blocks"));
        if (nBase.isEmpty()) nBase.addAll(NETHER_ORE_HOSTS);
        n.netherBaseBlocks = hostSet("nether.base-blocks", nBase,
                NETHER_ORE_HOSTS, n.enforceVanillaOreHosts);
        List<NetherOreEntry> nOres = new ArrayList<>();
        ConfigurationSection netherOreSection = cfg.getConfigurationSection("nether.fake-ores");
        if (netherOreSection != null) {
            for (String key : netherOreSection.getKeys(false)) {
                ConfigurationSection entry = netherOreSection.getConfigurationSection(key);
                if (entry == null) continue;
                Material variant = parseMaterial(entry.getString("variant"));
                int w = clampInt("nether.fake-ores." + key + ".weight", entry.getInt("weight", 1), 0, 1000);
                int[] vein = validVeinRange("nether.fake-ores." + key,
                        entry.getInt("min-vein-size", 1), entry.getInt("max-vein-size", 3));
                int[] yRange = validYRange("nether.fake-ores." + key,
                        entry.getInt("min-y", 0), entry.getInt("max-y", 128));
                if (variant == null) continue;
                // Ancient debris is the only nether ore that generates outside netherrack.
                Set<Material> vanilla = variant == Material.ANCIENT_DEBRIS
                        ? NETHER_ORE_HOSTS : NETHERRACK_ONLY;
                Set<Material> hosts = oreHosts("nether.fake-ores." + key, entry,
                        n.netherBaseBlocks, vanilla, n.enforceVanillaOreHosts);
                if (hosts.isEmpty()) continue;
                nOres.add(new NetherOreEntry(variant, hosts, w, vein[0], vein[1], yRange[0], yRange[1]));
            }
        }
        n.netherOres = List.copyOf(nOres);
        n.netherPlacementMode = parseEnum(PlacementMode.class,
                cfg.getString("nether.placement.mode", "VEINS"), PlacementMode.VEINS);
        n.netherDensityPerChunk = Math.max(0, cfg.getInt("nether.placement.density-per-chunk", 12));
        n.netherPercent = clampDouble("nether.placement.percent",
                cfg.getDouble("nether.placement.percent", 0.1), 0.0, 100.0);
        n.netherVeinsPerChunk = Math.max(0, cfg.getInt("nether.placement.veins-per-chunk", 8));

        // geodes
        n.geodesEnabled = cfg.getBoolean("overworld.fake-geodes.enabled", true);
        n.geodeChancePerChunk = clampDouble("overworld.fake-geodes.chance-per-chunk",
                cfg.getDouble("overworld.fake-geodes.chance-per-chunk", 0.10), 0.0, 1.0);
        int[] geodeY = validYRange("overworld.fake-geodes",
                cfg.getInt("overworld.fake-geodes.min-y", -64), cfg.getInt("overworld.fake-geodes.max-y", 30));
        n.geodeMinY = geodeY[0];
        n.geodeMaxY = geodeY[1];
        int gMinR = clampInt("overworld.fake-geodes.min-radius", cfg.getInt("overworld.fake-geodes.min-radius", 3), 3, 16);
        int gMaxR = clampInt("overworld.fake-geodes.max-radius", cfg.getInt("overworld.fake-geodes.max-radius", 5), 3, 16);
        if (gMinR > gMaxR) {
            plugin.getLogger().warning("Config overworld.fake-geodes: min-radius > max-radius, swapping.");
            int t = gMinR; gMinR = gMaxR; gMaxR = t;
        }
        n.geodeMinRadius = gMinR;
        n.geodeMaxRadius = gMaxR;
        n.geodeOuterShell = parseMaterialOr(cfg.getString("overworld.fake-geodes.outer-shell", "SMOOTH_BASALT"), Material.SMOOTH_BASALT);
        n.geodeMiddleLayer = parseMaterialOr(cfg.getString("overworld.fake-geodes.middle-layer", "CALCITE"), Material.CALCITE);
        n.geodeInnerBlock = parseMaterialOr(cfg.getString("overworld.fake-geodes.inner-block", "AMETHYST_BLOCK"), Material.AMETHYST_BLOCK);
        n.geodeBuddingBlock = parseMaterialOr(cfg.getString("overworld.fake-geodes.budding-block", "BUDDING_AMETHYST"), Material.BUDDING_AMETHYST);
        n.geodeBuddingChance = clampDouble("overworld.fake-geodes.budding-chance",
                cfg.getDouble("overworld.fake-geodes.budding-chance", 0.15), 0.0, 1.0);
        n.geodePlaceClusters = cfg.getBoolean("overworld.fake-geodes.place-clusters", true);
        n.geodeClusterBlock = parseMaterialOr(cfg.getString("overworld.fake-geodes.cluster-block", "AMETHYST_CLUSTER"), Material.AMETHYST_CLUSTER);

        // worlds
        n.enabledWorlds = Set.copyOf(cfg.getStringList("worlds.enabled-worlds"));
        n.disabledWorlds = Set.copyOf(cfg.getStringList("worlds.disabled-worlds"));

        // permissions
        n.bypassPermission = cfg.getString("permissions.bypass", "antixray.bypass");

        // triggers
        n.triggerBlockPlace = cfg.getBoolean("triggers.on-block-place", true);
        n.triggerExplosion = cfg.getBoolean("triggers.on-explosion", true);
        n.triggerPiston = cfg.getBoolean("triggers.on-piston", true);
        n.triggerBlockUpdate = cfg.getBoolean("triggers.on-block-update", true);

        // Publish atomically; every getter reads the new snapshot from here on.
        this.s = n;
        this.debug = n.debugDefault;
    }

    // ---- validation helpers ----

    private int clampInt(String key, int val, int min, int max) {
        if (val < min || val > max) {
            int clamped = Math.min(max, Math.max(min, val));
            plugin.getLogger().warning("Config " + key + "=" + val + " out of range [" + min + ".." + max + "], using " + clamped + ".");
            return clamped;
        }
        return val;
    }

    private double clampDouble(String key, double val, double min, double max) {
        if (val < min || val > max) {
            double clamped = Math.min(max, Math.max(min, val));
            plugin.getLogger().warning("Config " + key + "=" + val + " out of range [" + min + ".." + max + "], using " + clamped + ".");
            return clamped;
        }
        return val;
    }

    /** Ensures 1 <= min <= max, swapping/clamping with a warning if not. */
    private int[] validVeinRange(String key, int min, int max) {
        int lo = Math.max(1, min);
        int hi = Math.max(1, max);
        if (lo != min || hi != max) {
            plugin.getLogger().warning("Config " + key + ": vein sizes must be >= 1, clamping.");
        }
        if (lo > hi) {
            plugin.getLogger().warning("Config " + key + ": min-vein-size > max-vein-size, swapping.");
            int t = lo; lo = hi; hi = t;
        }
        return new int[]{lo, hi};
    }

    /** Ensures min <= max, swapping with a warning if inverted. */
    private int[] validYRange(String key, int min, int max) {
        if (min > max) {
            plugin.getLogger().warning("Config " + key + ": min-y > max-y, swapping.");
            return new int[]{max, min};
        }
        return new int[]{min, max};
    }

    // ---- ore host helpers ----

    /**
     * Reconcile a configured host list with the set vanilla worldgen actually uses.
     * With enforcement on (the default) the vanilla set wins and every difference is
     * logged, because both directions of a mismatch let a client separate fake ore from
     * real ore with certainty. With enforcement off the configured list is used verbatim,
     * for worlds whose generator places ore somewhere else.
     */
    private Set<Material> hostSet(String key, Set<Material> configured, Set<Material> vanilla, boolean enforce) {
        if (!enforce) return Collections.unmodifiableSet(EnumSet.copyOf(configured));

        Set<Material> extra = EnumSet.copyOf(configured);
        extra.removeAll(vanilla);
        for (Material m : extra) {
            plugin.getLogger().warning("Config " + key + ": " + m + " cannot host a vanilla ore, so a fake"
                    + " ore in it is provably fake. Dropped. Set general.enforce-vanilla-ore-hosts:"
                    + " false to keep it (custom worldgen only).");
        }
        Set<Material> missing = EnumSet.copyOf(vanilla);
        missing.removeAll(configured);
        for (Material m : missing) {
            plugin.getLogger().warning("Config " + key + ": " + m + " hosts real ore but was not listed,"
                    + " so every ore in it would be provably real. Added.");
        }
        return Collections.unmodifiableSet(EnumSet.copyOf(vanilla));
    }

    /** Per-ore host set: the blocks this one ore may replace, always within the base blocks. */
    private Set<Material> oreHosts(String key, ConfigurationSection entry, Set<Material> baseBlocks,
                                   Set<Material> vanilla, boolean enforce) {
        Set<Material> hosts = enforce
                ? EnumSet.copyOf(vanilla)
                : parseMaterialSet(entry.getStringList("hosts"));
        if (hosts.isEmpty()) hosts.addAll(baseBlocks);
        hosts.retainAll(baseBlocks);
        if (hosts.isEmpty()) {
            plugin.getLogger().warning("Config " + key + ": no host block left after intersecting with"
                    + " base-blocks, this ore is disabled.");
        }
        return Collections.unmodifiableSet(hosts);
    }

    // ---- parse helpers ----

    private Set<Material> parseMaterialSet(List<String> list) {
        Set<Material> set = EnumSet.noneOf(Material.class);
        for (String str : list) {
            Material m = parseMaterial(str);
            if (m != null) set.add(m);
        }
        return set;
    }

    private Material parseMaterial(String name) {
        if (name == null || name.isBlank()) return null;
        try {
            return Material.valueOf(name.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("Unknown material: " + name);
            return null;
        }
    }

    private Material parseMaterialOr(String name, Material def) {
        Material m = parseMaterial(name);
        return m == null ? def : m;
    }

    private <E extends Enum<E>> E parseEnum(Class<E> clazz, String value, E def) {
        if (value == null) return def;
        try {
            return Enum.valueOf(clazz, value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return def;
        }
    }

    // ---- public getters ----

    public boolean isEnabled() { return s.enabled; }
    public boolean isDebug() { return debug; }
    public void setDebug(boolean debug) { this.debug = debug; }

    public RadiusMode getRadiusMode() { return s.radiusMode; }
    public int getRadiusChunks() { return s.radiusChunks; }
    public int getRadiusBlocks() { return s.radiusBlocks; }

    public int getRefreshIntervalTicks() { return s.refreshIntervalTicks; }
    public int getMaxChunksPerTick() { return s.maxChunksPerTick; }
    public int getMaxBlockChangesPerTick() { return s.maxBlockChangesPerTick; }
    public boolean isAsyncCompute() { return s.asyncCompute; }

    public boolean isConsiderWaterExposed() { return s.considerWaterExposed; }
    public boolean isConsiderLavaExposed() { return s.considerLavaExposed; }
    public boolean isConsiderLeavesExposed() { return s.considerLeavesExposed; }

    public SeedMode getSeedMode() { return s.seedMode; }
    public boolean isPerPlayerSalt() { return s.perPlayerSalt; }

    public boolean isOverworldEnabled() { return s.overworldEnabled; }
    public Set<Material> getOverworldBaseBlocks() { return s.overworldBaseBlocks; }
    public int getDeepslateYThreshold() { return s.deepslateYThreshold; }
    public List<OreEntry> getOverworldOres() { return s.overworldOres; }
    public PlacementMode getOverworldPlacementMode() { return s.overworldPlacementMode; }
    public int getOverworldDensityPerChunk() { return s.overworldDensityPerChunk; }
    public double getOverworldPercent() { return s.overworldPercent; }
    public int getOverworldVeinsPerChunk() { return s.overworldVeinsPerChunk; }

    public boolean isNetherEnabled() { return s.netherEnabled; }
    public Set<Material> getNetherBaseBlocks() { return s.netherBaseBlocks; }
    public List<NetherOreEntry> getNetherOres() { return s.netherOres; }
    public PlacementMode getNetherPlacementMode() { return s.netherPlacementMode; }
    public int getNetherDensityPerChunk() { return s.netherDensityPerChunk; }
    public double getNetherPercent() { return s.netherPercent; }
    public int getNetherVeinsPerChunk() { return s.netherVeinsPerChunk; }

    public boolean isGeodesEnabled() { return s.geodesEnabled; }
    public double getGeodeChancePerChunk() { return s.geodeChancePerChunk; }
    public int getGeodeMinY() { return s.geodeMinY; }
    public int getGeodeMaxY() { return s.geodeMaxY; }
    public int getGeodeMinRadius() { return s.geodeMinRadius; }
    public int getGeodeMaxRadius() { return s.geodeMaxRadius; }
    public Material getGeodeOuterShell() { return s.geodeOuterShell; }
    public Material getGeodeMiddleLayer() { return s.geodeMiddleLayer; }
    public Material getGeodeInnerBlock() { return s.geodeInnerBlock; }
    public Material getGeodeBuddingBlock() { return s.geodeBuddingBlock; }
    public double getGeodeBuddingChance() { return s.geodeBuddingChance; }
    public boolean isGeodePlaceClusters() { return s.geodePlaceClusters; }
    public Material getGeodeClusterBlock() { return s.geodeClusterBlock; }

    public Set<String> getEnabledWorlds() { return s.enabledWorlds; }
    public Set<String> getDisabledWorlds() { return s.disabledWorlds; }

    public String getBypassPermission() { return s.bypassPermission; }

    public boolean isTriggerBlockPlace() { return s.triggerBlockPlace; }
    public boolean isTriggerExplosion() { return s.triggerExplosion; }
    public boolean isTriggerPiston() { return s.triggerPiston; }
    public boolean isTriggerBlockUpdate() { return s.triggerBlockUpdate; }

    /**
     * Whether a given world name is enabled for anti-xray processing.
     */
    public boolean isWorldEnabled(String worldName) {
        Settings x = s;
        if (x.disabledWorlds.contains(worldName)) return false;
        if (!x.enabledWorlds.isEmpty()) return x.enabledWorlds.contains(worldName);
        return true;
    }
}
