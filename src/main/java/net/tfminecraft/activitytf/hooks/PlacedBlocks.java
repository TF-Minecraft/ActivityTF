package net.tfminecraft.activitytf.hooks;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.logging.Logger;

/**
 * TFMCCore's record of the ores and logs players placed, reached by name so there is no build dependency on it.
 * Without it, or for a block TFMCCore does not keep track of, a block counts as placed: a task must never pay for
 * placing and breaking the same block.
 */
public class PlacedBlocks {

    private static final String TRACKER = "net.tfminecraft.tfmccore.manager.PlacedLogTracker";
    private static final String DROPS = "net.tfminecraft.tfmccore.loader.DropLoader";

    private final Logger logger;
    private final Method isLog;
    private final Method isPlaced;
    private final Method tracks;
    private boolean failed;

    private PlacedBlocks(Logger logger, Method isLog, Method isPlaced, Method tracks) {
        this.logger = logger;
        this.isLog = isLog;
        this.isPlaced = isPlaced;
        this.tracks = tracks;
    }

    /** {@code source} is TFMCCore, or null when it is not there. */
    public static PlacedBlocks of(Plugin source, Logger logger) {
        if (source != null && source.isEnabled()) {
            ClassLoader loader = source.getClass().getClassLoader();
            try {
                Class<?> tracker = Class.forName(TRACKER, true, loader);
                return new PlacedBlocks(logger, tracker.getMethod("isLog", Material.class),
                    tracker.getMethod("isPlaced", Block.class),
                    Class.forName(DROPS, true, loader).getMethod("tracks", Material.class));
            } catch (ReflectiveOperationException | LinkageError e) {
                logger.warning("Could not hook TFMCCore's placed blocks: " + e);
            }
        }
        return new PlacedBlocks(logger, null, null, null);
    }

    public boolean available() {
        return isPlaced != null;
    }

    public boolean isLog(Material type) {
        return available() && ask(isLog, type, false);
    }

    public boolean isPlaced(Block block) {
        return !available() || !ask(tracks, block.getType(), false) && !isLog(block.getType())
            || ask(isPlaced, block, true);
    }

    private boolean ask(Method method, Object about, boolean otherwise) {
        try {
            return (boolean) method.invoke(null, about);
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!failed) {
                failed = true;
                logger.warning("TFMCCore could not say whether a block was placed, so ore and log tasks do not"
                    + " count: " + e + ". Not reported again until a restart.");
            }
            return otherwise;
        }
    }
}
