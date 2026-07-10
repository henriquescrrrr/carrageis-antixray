package pt.henrique.antiXRAY.api;

import org.bukkit.World;
import pt.henrique.antiXRAY.service.AntiXrayService;

import java.util.List;

/**
 * Integration API consumed by other plugins via the Bukkit ServicesManager.
 *
 * ToolMods' AntiXrayHook resolves this exact class and these exact method
 * signatures by reflection: area-effect tools (AreaMine, VeinMiner, Excavator,
 * TreeFeller) remove blocks with setType(AIR), which fires no BlockBreakEvent —
 * without this notification, fake ores stay visible around area-mined regions.
 */
public final class AntiXrayApi {

    private final AntiXrayService service;

    public AntiXrayApi(AntiXrayService service) {
        this.service = service;
    }

    /**
     * Notify that a single block was broken. Call AFTER the block became air.
     * Reverts any fake ore at the position and its 6 neighbours, for all players.
     */
    public void notifyBlockBroken(World world, int x, int y, int z) {
        service.handleBlockExposeForAll(x, y, z, world);
    }

    /**
     * Notify that multiple blocks were broken; each position is {x, y, z}.
     */
    public void notifyBlocksBroken(World world, List<int[]> positions) {
        if (positions == null) return;
        for (int[] pos : positions) {
            if (pos == null || pos.length < 3) continue;
            service.handleBlockExposeForAll(pos[0], pos[1], pos[2], world);
        }
    }
}
