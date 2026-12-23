package pt.henrique.antiXRAY.ore;

import org.bukkit.Material;
import pt.henrique.antiXRAY.config.ConfigManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Deterministic weighted ore selector.
 * Given a seed (from world/chunk/optional player), selects fake ores consistently.
 *
 * Selection is filtered by the host block as well as by Y: a vanilla ore feature only
 * replaces the blocks its target predicate matches, so an ore that cannot generate in
 * the block being replaced must never be picked for it.
 */
public final class OreSelector {

    private record WeightedOreEntry(ConfigManager.OreEntry entry, int cumulativeWeight) {}
    private record WeightedNetherEntry(ConfigManager.NetherOreEntry entry, int cumulativeWeight) {}

    private final List<WeightedOreEntry> overworldOreEntries;
    private final List<WeightedNetherEntry> netherOreEntries;
    private final int overworldEntryTotalWeight;
    private final int netherEntryTotalWeight;

    public OreSelector(ConfigManager config) {
        List<WeightedOreEntry> entryList = new ArrayList<>();
        int entryW = 0;
        for (ConfigManager.OreEntry entry : config.getOverworldOres()) {
            entryW += entry.weight();
            entryList.add(new WeightedOreEntry(entry, entryW));
        }
        this.overworldOreEntries = entryList;
        this.overworldEntryTotalWeight = entryW;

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
     * The ore state a vanilla feature would leave in this host block: the DEEPSLATE_
     * variant inside {@code #deepslate_ore_replaceables}, the plain one inside
     * {@code #stone_ore_replaceables}, and inside {@code #height_specific_ore_replaceables}
     * (tuff, from 26.3) the plain one from {@link ConfigManager#HEIGHT_SPECIFIC_PLAIN_MIN_Y}
     * up and the DEEPSLATE_ one below.
     * The Y threshold is only a fallback for hosts outside every tag, which exist only
     * when enforce-vanilla-ore-hosts is off.
     */
    public static Material variantFor(ConfigManager.OreEntry entry, Material host,
                                      int y, int deepslateYThreshold) {
        if (ConfigManager.DEEPSLATE_ORE_HOSTS.contains(host)) return entry.deepslateVariant();
        if (ConfigManager.STONE_ORE_HOSTS.contains(host)) return entry.stoneVariant();
        if (ConfigManager.HEIGHT_SPECIFIC_ORE_HOSTS.contains(host)) {
            return y >= ConfigManager.HEIGHT_SPECIFIC_PLAIN_MIN_Y
                    ? entry.stoneVariant() : entry.deepslateVariant();
        }
        return y < deepslateYThreshold ? entry.deepslateVariant() : entry.stoneVariant();
    }

    /** The rock an ice cave ore feature puts around its ore at this height. */
    public static Material iceCaveRock(int y) {
        return y >= ConfigManager.HEIGHT_SPECIFIC_PLAIN_MIN_Y ? Material.STONE : Material.DEEPSLATE;
    }

    /**
     * The ore state in the ice_caves biome. Andesite and diorite are placed there after the
     * ores, over the finished pocket, so ore inside them has the variant of the pocket rock
     * at that height and not the plain one they give everywhere else.
     */
    public static Material iceCaveVariantFor(ConfigManager.OreEntry entry, Material host, int y) {
        Material rock = host == Material.STONE || host == Material.DEEPSLATE ? host : iceCaveRock(y);
        return rock == Material.STONE ? entry.stoneVariant() : entry.deepslateVariant();
    }

    /**
     * Select a random overworld OreEntry that can generate at this Y inside this host
     * block. Returns null when no configured ore qualifies.
     */
    public ConfigManager.OreEntry selectOverworldEntry(Random rng, int y, Material host) {
        return selectOverworldEntry(rng, y, host, false);
    }

    /**
     * Select a random ore for a pocket in the ice_caves biome: the same ores and heights as
     * elsewhere, without emerald, which the biome does not generate.
     */
    public ConfigManager.OreEntry selectIceCaveEntry(Random rng, int y) {
        return selectOverworldEntry(rng, y, iceCaveRock(y), true);
    }

    private ConfigManager.OreEntry selectOverworldEntry(Random rng, int y, Material host, boolean iceCave) {
        if (overworldEntryTotalWeight == 0) return null;
        int totalWeight = 0;
        List<WeightedOreEntry> filtered = new ArrayList<>();
        for (WeightedOreEntry e : overworldOreEntries) {
            if (iceCave && e.entry().stoneVariant() == Material.EMERALD_ORE) continue;
            if (y < e.entry().minY() || y > e.entry().maxY()) continue;
            if (!e.entry().hosts().contains(host)) continue;
            totalWeight += e.entry().weight();
            filtered.add(new WeightedOreEntry(e.entry(), totalWeight));
        }
        if (totalWeight == 0 || filtered.isEmpty()) return null;
        int roll = rng.nextInt(totalWeight);
        for (WeightedOreEntry e : filtered) {
            if (roll < e.cumulativeWeight()) return e.entry();
        }
        return filtered.getLast().entry();
    }

    /**
     * Select a random nether NetherOreEntry that can generate at this Y inside this host
     * block. Returns null when no configured ore qualifies.
     */
    public ConfigManager.NetherOreEntry selectNetherEntry(Random rng, int y, Material host) {
        if (netherEntryTotalWeight == 0) return null;
        int totalWeight = 0;
        List<WeightedNetherEntry> filtered = new ArrayList<>();
        for (WeightedNetherEntry e : netherOreEntries) {
            if (y < e.entry().minY() || y > e.entry().maxY()) continue;
            if (!e.entry().hosts().contains(host)) continue;
            totalWeight += e.entry().weight();
            filtered.add(new WeightedNetherEntry(e.entry(), totalWeight));
        }
        if (totalWeight == 0 || filtered.isEmpty()) return null;
        int roll = rng.nextInt(totalWeight);
        for (WeightedNetherEntry e : filtered) {
            if (roll < e.cumulativeWeight()) return e.entry();
        }
        return filtered.getLast().entry();
    }

    /**
     * Select a fake ore for one overworld block (scatter modes). Returns null when the
     * block's host type or Y admits no configured ore.
     */
    public Material selectOverworld(long chunkSeed, int x, int y, int z,
                                    Material host, int deepslateYThreshold) {
        ConfigManager.OreEntry entry = selectOverworldEntry(blockRng(chunkSeed, x, y, z), y, host);
        return entry == null ? null : variantFor(entry, host, y, deepslateYThreshold);
    }

    /**
     * Select a fake ore for one nether block (scatter modes). Returns null when the
     * block's host type or Y admits no configured ore.
     */
    public Material selectNether(long chunkSeed, int x, int y, int z, Material host) {
        ConfigManager.NetherOreEntry entry = selectNetherEntry(blockRng(chunkSeed, x, y, z), y, host);
        return entry == null ? null : entry.variant();
    }

    private static Random blockRng(long chunkSeed, int x, int y, int z) {
        return new Random(chunkSeed ^ ((long) x * 735936677L + (long) y * 67890L + (long) z * 987654321L));
    }
}
