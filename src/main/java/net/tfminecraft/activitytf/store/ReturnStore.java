package net.tfminecraft.activitytf.store;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import net.tfminecraft.activitytf.models.ReturnData;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** returns.yml: when every account was last online, its active playtime and its return week. */
public class ReturnStore {

    public static final String FILE = "returns.yml";

    // Longer than any normal restart. The daily restart saves the file even when nobody played.
    private static final long DOWNTIME_MILLIS = 2L * 24L * 60L * 60L * 1000L;

    private final JavaPlugin plugin;
    private final File file;
    private final Map<UUID, ReturnData> players = new ConcurrentHashMap<>();
    private final Object saveLock = new Object();

    private volatile boolean loaded;
    private volatile boolean dirty;
    private long saves;
    private long lastWritten;

    public ReturnStore(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), FILE);
    }

    /** Reads the file. A file that cannot be read is left alone, and nothing is saved over it. */
    public void load(long now) {
        players.clear();
        loaded = false;
        if (file.exists()) {
            YamlConfiguration yaml = new YamlConfiguration();
            try {
                yaml.load(file);
            } catch (Exception e) {
                plugin.getLogger().severe(FILE + " could not be read (" + e.getMessage() + "), so return weeks are"
                    + " off until it is fixed or moved aside, then /activity reload.");
                return;
            }
            read(yaml, now);
        }
        loaded = true;
    }

    private void read(YamlConfiguration yaml, long now) {
        ConfigurationSection root = yaml.getConfigurationSection("players");
        if (root == null) {
            return;
        }
        for (String key : root.getKeys(false)) {
            ConfigurationSection entry = root.getConfigurationSection(key);
            try {
                players.put(UUID.fromString(key), ReturnData.read(entry));
            } catch (IllegalArgumentException | NullPointerException e) {
                plugin.getLogger().warning("Skipping malformed entry '" + key + "' in " + FILE);
            }
        }
        long down = now - yaml.getLong("saved-at", now);
        if (down >= DOWNTIME_MILLIS) {
            players.values().forEach(data -> data.skip(down));
            plugin.getLogger().info(FILE + " was last saved " + down / 3_600_000L + " hours ago. That time does not"
                + " count as time away.");
        }
    }

    public boolean isLoaded() {
        return loaded;
    }

    public ReturnData peek(UUID uuid) {
        return players.get(uuid);
    }

    public void put(UUID uuid, ReturnData data) {
        players.put(uuid, data);
        dirty = true;
    }

    public void markDirty() {
        dirty = true;
    }

    public boolean isDirty() {
        return dirty;
    }

    public void saveSoon(long now) {
        YamlConfiguration snapshot = snapshot(now);
        long save = ++saves;
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> write(snapshot, save));
    }

    public boolean saveNow(long now) {
        return write(snapshot(now), ++saves);
    }

    /**
     * Saves and forgets everything, on shutdown or when return weeks are turned off. What could not be saved is kept
     * for the next close or for turning them on again.
     */
    public void close(long now) {
        if (loaded) {
            if (!saveNow(now)) {
                return;
            }
            synchronized (saveLock) {
                loaded = false;
            }
        }
        players.clear();
    }

    private YamlConfiguration snapshot(long now) {
        dirty = false;
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().setHeader(List.of("When accounts were last online, their active playtime and their return"
            + " week. Written by the plugin - do not edit while the server runs."));
        yaml.set("saved-at", now);
        ConfigurationSection root = yaml.createSection("players");
        players.forEach((uuid, data) -> data.write(root.createSection(uuid.toString())));
        return yaml;
    }

    // An older snapshot never replaces a newer one, and nothing is written after close.
    private boolean write(YamlConfiguration snapshot, long save) {
        synchronized (saveLock) {
            if (!loaded || save < lastWritten) {
                return false;
            }
            try {
                ReferralStore.replace(file, snapshot);
                lastWritten = save;
                return true;
            } catch (IOException e) {
                plugin.getLogger().severe("Failed to write " + FILE + ": " + e.getMessage());
                dirty = true;
                return false;
            }
        }
    }
}
