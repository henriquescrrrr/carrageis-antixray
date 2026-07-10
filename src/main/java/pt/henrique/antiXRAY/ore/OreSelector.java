package pt.henrique.antiXRAY.ore;

import org.bukkit.Material;
import pt.henrique.antiXRAY.config.ConfigManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Deterministic weighted ore selector.
 * Given a seed (from world/chunk/optional player), selects fake ores consistently.
 */
public final class OreSelector {

    private record WeightedOre(Material material, int cumulativeWeight) {}
    private record WeightedOreEntry(ConfigManager.OreEntry entry, int cumulativeWeight) {}
    private record WeightedNetherEntry(ConfigManager.NetherOreEntry entry, int cumulativeWeight) {}

    private final List<WeightedOre> overworldStoneOres;
    private final int overworldStoneTotalWeight;
    private final List<WeightedOre> overworldDeepslateOres;
    private final int overworldDeepslateTotalWeight;
    private final List<WeightedOre> netherOres;
    private final int netherTotalWeight;

    // Entry-level tables for vein selection (includes vein size info)
    private final List<WeightedOreEntry> overworldOreEntries;
    private final int overworldEntryTotalWeight;
    private final List<WeightedNetherEntry> netherOreEntries;
    private final int netherEntryTotalWeight;

    public OreSelector(ConfigManager config) {
        // Build overworld stone ore table
        List<WeightedOre> stoneList = new ArrayList<>();
        int stoneW = 0;
        for (ConfigManager.OreEntry entry : config.getOverworldOres()) {
            stoneW += entry.weight();
            stoneList.add(new WeightedOre(entry.stoneVariant(), stoneW));
        }
        this.overworldStoneOres = stoneList;
        this.overworldStoneTotalWeight = stoneW;

        // Build overworld deepslate ore table
        List<WeightedOre> deepList = new ArrayList<>();
        int deepW = 0;
        for (ConfigManager.OreEntry entry : config.getOverworldOres()) {
            deepW += entry.weight();
            deepList.add(new WeightedOre(entry.deepslateVariant(), deepW));
        }
        this.overworldDeepslateOres = deepList;
        this.overworldDeepslateTotalWeight = deepW;

        // Build overworld entry table (for vein selection)
        List<WeightedOreEntry> entryList = new ArrayList<>();
        int entryW = 0;
        for (ConfigManager.OreEntry entry : config.getOverworldOres()) {
            entryW += entry.weight();
            entryList.add(new WeightedOreEntry(entry, entryW));
        }
        this.overworldOreEntries = entryList;
        this.overworldEntryTotalWeight = entryW;

        // Build nether ore table
        List<WeightedOre> netherList = new ArrayList<>();
        int netherW = 0;
        for (ConfigManager.NetherOreEntry entry : config.getNetherOres()) {
            netherW += entry.weight();
            netherList.add(new WeightedOre(entry.variant(), netherW));
        }
        this.netherOres = netherList;
        this.netherTotalWeight = netherW;

        // Build nether entry table (for vein selection)
        List<WeightedNetherEntry> netherEntryList = new ArrayList<>();
        int netherEntryW = 0;
        for (ConfigManager.NetherOreEntry entry : config.getNetherOres()) {
            netherEntryW += entry.weight();
            netherEntryList.add(new WeightedNetherEntry(entry, netherEntryW));
        }
        this.netherOreEntries = netherEntryList;
        this.netherEntryTotalWeight = netherEntryW;
    }

    /**
     * Compute the seed for a given chunk, taking into account config settings.
     */
    public static long computeSeed(long worldSeed, int chunkX, int chunkZ,
                                   java.util.UUID playerUUID, ConfigManager config) {
        long seed = worldSeed ^ ((long) chunkX * 341873128712L + (long) chunkZ * 132897987541L);
        if (config.getSeedMode() == ConfigManager.SeedMode.PER_PLAYER && config.isPerPlayerSalt()) {
            seed ^= playerUUID.getMostSignificantBits() ^ playerUUID.getLeastSignificantBits();
        }
        return seed;
    }

    /**
     * Select a fake ore for an overworld block position (scatter mode).
     */
    public Material selectOverworld(long chunkSeed, int x, int y, int z, int deepslateYThreshold) {
        if (overworldStoneTotalWeight == 0) return Material.STONE;
        long blockSeed = chunkSeed ^ ((long) x * 735936677L + (long) y * 67890L + (long) z * 987654321L);
        Random rng = new Random(blockSeed);
        if (y < deepslateYThreshold) {
            int roll = rng.nextInt(overworldDeepslateTotalWeight);
            for (WeightedOre ore : overworldDeepslateOres) {
                if (roll < ore.cumulativeWeight()) return ore.material();
            }
            return overworldDeepslateOres.getLast().material();
        } else {
            int roll = rng.nextInt(overworldStoneTotalWeight);
            for (WeightedOre ore : overworldStoneOres) {
                if (roll < ore.cumulativeWeight()) return ore.material();
            }
            return overworldStoneOres.getLast().material();
        }
    }

    /**
     * Select a random overworld OreEntry for vein generation.
     * Returns the entry with vein size info so the caller can grow a vein.
     */
    public ConfigManager.OreEntry selectOverworldEntry(Random rng) {
        if (overworldEntryTotalWeight == 0) return null;
        int roll = rng.nextInt(overworldEntryTotalWeight);
        for (WeightedOreEntry e : overworldOreEntries) {
            if (roll < e.cumulativeWeight()) return e.entry();
        }
        return overworldOreEntries.getLast().entry();
    }

    /**
     * Select a random overworld OreEntry that is valid at the given Y level.
     * Only considers ores whose minY <= y <= maxY.
     * Returns null if no ores are valid at this Y.
     */
    public ConfigManager.OreEntry selectOverworldEntryForY(Random rng, int y) {
        // Build a filtered list of entries valid at this Y
        int totalWeight = 0;
        List<WeightedOreEntry> filtered = new ArrayList<>();
        for (WeightedOreEntry e : overworldOreEntries) {
            if (y >= e.entry().minY() && y <= e.entry().maxY()) {
                totalWeight += e.entry().weight();
                filtered.add(new WeightedOreEntry(e.entry(), totalWeight));
            }
        }
        if (totalWeight == 0 || filtered.isEmpty()) return null;
        int roll = rng.nextInt(totalWeight);
        for (WeightedOreEntry e : filtered) {
            if (roll < e.cumulativeWeight()) return e.entry();
        }
        return filtered.getLast().entry();
    }

    /**
     * Select a random nether NetherOreEntry for vein generation.
     */
    public ConfigManager.NetherOreEntry selectNetherEntry(Random rng) {
        if (netherEntryTotalWeight == 0) return null;
        int roll = rng.nextInt(netherEntryTotalWeight);
        for (WeightedNetherEntry e : netherOreEntries) {
            if (roll < e.cumulativeWeight()) return e.entry();
        }
        return netherOreEntries.getLast().entry();
    }

    /**
     * Select a random nether NetherOreEntry that is valid at the given Y level.
     * Only considers ores whose minY <= y <= maxY.
     * Returns null if no ores are valid at this Y.
     */
    public ConfigManager.NetherOreEntry selectNetherEntryForY(Random rng, int y) {
        int totalWeight = 0;
        List<WeightedNetherEntry> filtered = new ArrayList<>();
        for (WeightedNetherEntry e : netherOreEntries) {
            if (y >= e.entry().minY() && y <= e.entry().maxY()) {
                totalWeight += e.entry().weight();
                filtered.add(new WeightedNetherEntry(e.entry(), totalWeight));
            }
        }
        if (totalWeight == 0 || filtered.isEmpty()) return null;
        int roll = rng.nextInt(totalWeight);
        for (WeightedNetherEntry e : filtered) {
            if (roll < e.cumulativeWeight()) return e.entry();
        }
        return filtered.getLast().entry();
    }

    /**
     * Select a fake ore for a nether block position (scatter mode).
     */
    public Material selectNether(long chunkSeed, int x, int y, int z) {
        if (netherTotalWeight == 0) return Material.NETHERRACK;
        long blockSeed = chunkSeed ^ ((long) x * 735936677L + (long) y * 67890L + (long) z * 987654321L);
        Random rng = new Random(blockSeed);
        int roll = rng.nextInt(netherTotalWeight);
        for (WeightedOre ore : netherOres) {
            if (roll < ore.cumulativeWeight()) return ore.material();
        }
        return netherOres.getLast().material();
    }

    public boolean hasOverworldOres() { return overworldStoneTotalWeight > 0; }
    public boolean hasNetherOres() { return netherTotalWeight > 0; }
}

