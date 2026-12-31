package net.momirealms.customfishing.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Test stand-in for CustomFishing's event, found by class name like the real one. */
public class FishingResultEvent extends Event {

    public enum Result {
        SUCCESS,
        FAILURE
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final Result result;

    public FishingResultEvent(Player player, Result result) {
        this.player = player;
        this.result = result;
    }

    public Player getPlayer() {
        return player;
    }

    public Result getResult() {
        return result;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
