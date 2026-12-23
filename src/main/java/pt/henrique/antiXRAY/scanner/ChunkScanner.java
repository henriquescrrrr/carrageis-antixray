package pt.henrique.antiXRAY.scanner;

import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.block.Biome;
import pt.henrique.antiXRAY.config.ConfigManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Scans a chunk to find blocks eligible for fake ore replacement.
 * A block is eligible if:
 * - It is one of the configured base blocks: the rock a vanilla ore feature can replace,
 *   stone/granite/diorite/andesite/deepslate/tuff in the overworld and
 *   netherrack/basalt/blackstone in the nether. In a chunk with the ice_caves biome,
 *   packed ice and calcite too: a fake vein there replaces them together with its pocket
 * - It is NOT exposed (no adjacent face touches air/water/lava as configured)
 *
 * This means fake ores ONLY exist where a player cannot see them without X-Ray.
 * A legit player in a cave will never encounter a fake ore — they are all behind solid walls.
 *
 * This class does NOT access any Bukkit world objects, only ChunkSnapshots,
 * so it is safe to run off the main thread.
 */
public final class ChunkScanner {

    public record BlockPos(int x, int y, int z) {}

    /**
     * The chunk being scanned plus its four horizontal neighbours (null when the
     * neighbour chunk was not loaded when the snapshots were taken).
     *
     * Exposure checks on border columns (x/z = 0 or 15) consult the neighbour
     * snapshot. When a neighbour is missing, the border block is treated as EXPOSED:
     * a fake ore must never be placed where the plugin cannot prove it is hidden,
     * otherwise a stone face against a cave in the adjacent chunk would receive a
     * fake ore that a legit player inside that cave can see.
     *
     * {@code iceCaves} says that the chunk holds the ice_caves biome and that the center
     * snapshot was taken with biomes; reading a biome from it is an error otherwise.
     */
    public record Neighborhood(ChunkSnapshot center, ChunkSnapshot west, ChunkSnapshot east,
                               ChunkSnapshot north, ChunkSnapshot south, boolean iceCaves) {

        /** Whether local coords of the center chunk are in the ice_caves biome. */
        public boolean isIceCave(int x, int y, int z) {
            return iceCaves && Biome.ICE_CAVES.equals(center.getBiome(x, y, z));
        }

        /**
         * Block type at local coords of the center chunk. x/z may exceed 0..15 by
         * exactly one (face neighbours only, never diagonals). Returns null when the
         * owning snapshot is unavailable.
         */
        Material typeAt(int x, int y, int z) {
            if (x >= 0 && x <= 15 && z >= 0 && z <= 15) return center.getBlockType(x, y, z);
            if (x == -1) return west == null ? null : west.getBlockType(15, y, z);
            if (x == 16) return east == null ? null : east.getBlockType(0, y, z);
            if (z == -1) return north == null ? null : north.getBlockType(x, y, 15);
            return south == null ? null : south.getBlockType(x, y, 0); // z == 16
        }
    }

    private static final int[][] FACE_OFFSETS = {
            {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };

    private final ConfigManager config;

    public ChunkScanner(ConfigManager config) {
        this.config = config;
    }

    /**
     * Scan a chunk and return a list of eligible block world-positions.
     * This can be called from any thread.
     *
     * @param chunk    the chunk snapshot with its horizontal neighbours
     * @param isNether whether this chunk is in the nether
     * @param minY     the minimum Y of the world (e.g. -64 for overworld)
     * @param maxY     the maximum Y of the world (e.g. 320 for overworld)
     * @return list of world-coordinate BlockPos that are eligible for replacement
     */
    public List<BlockPos> scanEligibleBlocks(Neighborhood chunk, boolean isNether, int minY, int maxY) {
        Set<Material> baseBlocks = isNether ? config.getNetherBaseBlocks() : config.getOverworldBaseBlocks();
        ChunkSnapshot snapshot = chunk.center();
        int chunkWorldX = snapshot.getX() << 4;
        int chunkWorldZ = snapshot.getZ() << 4;

        List<BlockPos> eligible = new ArrayList<>();

        for (int sy = minY; sy < maxY; sy++) {
            for (int sx = 0; sx < 16; sx++) {
                for (int sz = 0; sz < 16; sz++) {
                    Material mat = snapshot.getBlockType(sx, sy, sz);
                    if (!baseBlocks.contains(mat)
                            && !(chunk.iceCaves() && ConfigManager.ICE_CAVE_POCKET_HOSTS.contains(mat))) continue;
                    if (isExposed(chunk, sx, sy, sz, minY, maxY)) continue;
                    eligible.add(new BlockPos(chunkWorldX + sx, sy, chunkWorldZ + sz));
                }
            }
        }
        return eligible;
    }

    /**
     * Check if a block at local chunk coords is exposed: any face against a
     * non-occluding block, against the world border, or against anything the plugin
     * cannot inspect (unloaded neighbour chunk).
     */
    public boolean isExposed(Neighborhood chunk, int x, int y, int z, int minY, int maxY) {
        for (int[] off : FACE_OFFSETS) {
            int nx = x + off[0];
            int ny = y + off[1];
            int nz = z + off[2];

            // Out of world bounds vertically → treat as exposed
            if (ny < minY || ny >= maxY) return true;

            Material neighbour = chunk.typeAt(nx, ny, nz);
            // Neighbour chunk unavailable → cannot prove the face is hidden
            if (neighbour == null) return true;
            if (isTransparent(neighbour)) return true;
        }
        return false;
    }

    /**
     * Whether a material counts as "exposing" adjacent blocks.
     */
    private boolean isTransparent(Material mat) {
        if (mat == Material.AIR || mat == Material.CAVE_AIR || mat == Material.VOID_AIR) return true;
        if (config.isConsiderWaterExposed() && mat == Material.WATER) return true;
        if (config.isConsiderLavaExposed() && mat == Material.LAVA) return true;
        if (config.isConsiderLeavesExposed() && isLeaves(mat)) return true;
        // also treat other common transparent blocks as exposing
        return !mat.isOccluding();
    }

    private boolean isLeaves(Material mat) {
        return mat.name().endsWith("_LEAVES");
    }
}
