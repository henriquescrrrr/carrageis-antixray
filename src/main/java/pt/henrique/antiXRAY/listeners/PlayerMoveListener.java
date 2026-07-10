package pt.henrique.antiXRAY.listeners;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;
import pt.henrique.antiXRAY.service.AntiXrayService;

/**
 * Listens for player movement and chunk transitions.
 */
public final class PlayerMoveListener implements Listener {

    private final AntiXrayService service;
    private final JavaPlugin plugin;

    public PlayerMoveListener(JavaPlugin plugin, AntiXrayService service) {
        this.plugin = plugin;
        this.service = service;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        Location from = event.getFrom();
        Location to = event.getTo();
        // Compare chunk coords arithmetically — PlayerMoveEvent is the hottest event
        // on the server and Location#getChunk() does a full chunk lookup per call.
        if ((from.getBlockX() >> 4) == (to.getBlockX() >> 4)
                && (from.getBlockZ() >> 4) == (to.getBlockZ() >> 4)) {
            return;
        }
        service.processPlayerSurroundings(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin,
                () -> service.processPlayerSurroundings(player), 2L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin,
                () -> service.processPlayerSurroundings(player), 10L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        service.removeCache(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        // Drop the previous world's cache before re-processing: the client discarded
        // those chunks, and same-coordinate chunks in the new world must not be
        // skipped as "already processed".
        service.clearCacheOnWorldChange(player.getUniqueId());
        Bukkit.getScheduler().runTaskLater(plugin,
                () -> service.processPlayerSurroundings(player), 2L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        // No flush needed: chunks the client kept remain consistent, chunks it
        // dropped are evicted by the client-unload listener. Just make sure the
        // respawn area is processed.
        Bukkit.getScheduler().runTaskLater(plugin,
                () -> service.processPlayerSurroundings(player), 5L);
    }
}
