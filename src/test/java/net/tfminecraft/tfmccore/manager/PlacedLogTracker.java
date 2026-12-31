package net.tfminecraft.tfmccore.manager;

import org.bukkit.Material;
import org.bukkit.block.Block;

import java.util.HashSet;
import java.util.Set;

/** Test stand-in for TFMCCore's class, found by name like the real one. */
public final class PlacedLogTracker {

    public static final Set<Block> PLACED = new HashSet<>();
    public static boolean broken;

    private PlacedLogTracker() {
    }

    public static boolean isLog(Material material) {
        return material.name().endsWith("_LOG");
    }

    public static boolean isPlaced(Block block) {
        if (broken) {
            throw new IllegalStateException("broken on purpose");
        }
        return PLACED.contains(block);
    }
}
