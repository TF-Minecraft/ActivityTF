package net.tfminecraft.activitytf.listeners;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import net.tfminecraft.activitytf.managers.ReturnManager;

/** Tells the return week who comes and goes. */
public class ReturnListener implements Listener {

    private final ReturnManager returns;

    public ReturnListener(ReturnManager returns) {
        this.returns = returns;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onJoin(PlayerJoinEvent event) {
        returns.onJoin(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        returns.onQuit(event.getPlayer().getUniqueId());
    }
}
