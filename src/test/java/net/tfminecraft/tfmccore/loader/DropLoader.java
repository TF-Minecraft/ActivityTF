package net.tfminecraft.tfmccore.loader;

import org.bukkit.Material;

/** Test stand-in for TFMCCore's class, found by name like the real one. */
public final class DropLoader {

    private DropLoader() {
    }

    public static boolean tracks(Material material) {
        return material == Material.IRON_ORE || material == Material.DEEPSLATE_IRON_ORE;
    }
}
