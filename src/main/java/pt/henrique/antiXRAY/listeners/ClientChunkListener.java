package pt.henrique.antiXRAY.listeners;

import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import pt.henrique.antiXRAY.service.AntiXrayService;

/**
 * Tracks what the CLIENT actually has, via Paper's packet-level chunk events.
 *
 * Chunk data sent to the client wipes any block change delivered before it, so fake
 * ores computed while the chunk was still in the client's send queue used to vanish
 * silently (fast travel/elytra) — and the per-player cache said "done", so they were
 * never sent again. Re-sending on receive closes that gap; evicting on client unload
 * keeps the cache in lockstep with what the player can actually see.
 */
public final class ClientChunkListener implements Listener {

    private final AntiXrayService service;

    public ClientChunkListener(AntiXrayService service) {
        this.service = service;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkSentToClient(PlayerChunkLoadEvent event) {
        service.onClientChunkReceive(event.getPlayer(), event.getWorld(),
                event.getChunk().getX(), event.getChunk().getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnloadedFromClient(PlayerChunkUnloadEvent event) {
        service.onClientChunkUnload(event.getPlayer(), event.getWorld(),
                event.getChunk().getX(), event.getChunk().getZ());
    }
}
