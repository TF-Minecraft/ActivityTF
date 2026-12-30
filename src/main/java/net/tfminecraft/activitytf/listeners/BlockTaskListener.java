package net.tfminecraft.activitytf.listeners;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.plugin.Plugin;
import net.tfminecraft.activitytf.hooks.PlacedBlocks;
import net.tfminecraft.activitytf.managers.ActivityManager;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Credits {@code mine_ores}, {@code chop_logs} and {@code harvest_crops}. Ores and logs somebody placed never count,
 * and neither do crops that are not fully grown.
 */
public class BlockTaskListener implements Listener {

    private record Broken(UUID player, String activityId, Material type) {
    }

    private final Plugin plugin;
    private final ActivityManager manager;
    private final PlacedBlocks placed;
    private final Map<Block, Broken> broken = new LinkedHashMap<>();

    public BlockTaskListener(Plugin plugin, ActivityManager manager, PlacedBlocks placed) {
        this.plugin = plugin;
        this.manager = manager;
        this.placed = placed;
    }

    // A break event can be only a question ("may this player break here?"), and one block can get several. So the
    // block is looked at a tick later and counts once, if it is really gone.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        Block block = event.getBlock();
        String id = taskOf(block);
        if (id == null || player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        if (broken.isEmpty()) {
            plugin.getServer().getScheduler().runTask(plugin, this::credit);
        }
        broken.putIfAbsent(block, new Broken(player.getUniqueId(), id, block.getType()));
    }

    private String taskOf(Block block) {
        Material type = block.getType();
        if (isCrop(type)) {
            return grown(block.getBlockData()) ? "harvest_crops" : null;
        }
        String id = type.name().endsWith("_ORE") ? "mine_ores" : placed.isLog(type) ? "chop_logs" : null;
        return id == null || placed.isPlaced(block) ? null : id;
    }

    void credit() {
        Map<Block, Broken> now = new LinkedHashMap<>(broken);
        broken.clear();
        now.forEach((block, was) -> {
            // Replanted at once: the same crop, but young again.
            boolean gone = block.getType() != was.type() || isCrop(was.type()) && !grown(block.getBlockData());
            if (gone) {
                manager.recordAction(was.player(), was.activityId(), 1);
            }
        });
    }

    private static boolean isCrop(Material type) {
        return switch (type) {
            case WHEAT, CARROTS, POTATOES, BEETROOTS -> true;
            default -> false;
        };
    }

    private static boolean grown(BlockData data) {
        return data instanceof Ageable crop && crop.getAge() >= crop.getMaximumAge();
    }
}
