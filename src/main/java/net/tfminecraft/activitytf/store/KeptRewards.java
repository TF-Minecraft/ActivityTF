package net.tfminecraft.activitytf.store;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import net.tfminecraft.activitytf.config.ActivityConfiguration;
import net.tfminecraft.activitytf.config.ActivityConfiguration.RewardTable;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;

/**
 * kept-rewards.yml: weekly rewards that were reached but not claimed before the reset. Each player's milestones are
 * kept with a copy of the rewards of their week, so a later claim still pays what that week paid. They never expire.
 */
public class KeptRewards {

    public static final String FILE = "kept-rewards.yml";

    /** One unclaimed milestone and the key of the rewards it pays from. */
    public record Kept(String rewards, int milestone) {
    }

    private record Rewards(YamlConfiguration saved, RewardTable table) {
    }

    private final JavaPlugin plugin;
    private final File file;
    private final Map<String, Rewards> rewards = new LinkedHashMap<>();
    private final Map<UUID, List<Kept>> players = new LinkedHashMap<>();

    // The last week looked through. It is saved together with what the week left, so a crash never keeps it twice.
    private String lastWeek = "";
    private boolean loaded;
    private boolean dirty;

    public KeptRewards(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), FILE);
    }

    /** Reads the file. One that cannot be read is moved aside for staff, and new rewards are kept in a fresh one. */
    public synchronized void load(Function<ConfigurationSection, RewardTable> parser) {
        rewards.clear();
        players.clear();
        lastWeek = "";
        loaded = true;
        if (!file.exists()) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
        } catch (Exception e) {
            File aside = new File(file.getParentFile(), FILE + ".corrupt-" + System.currentTimeMillis());
            loaded = file.renameTo(aside);
            plugin.getLogger().severe(FILE + " could not be read (" + e.getMessage() + "). " + (loaded
                ? "It was moved to " + aside.getName() + ", and rewards are kept in a new file from now on."
                : "It could not be moved aside either, so kept rewards are not handed out or saved until it is."));
            return;
        }
        lastWeek = yaml.getString("last-week", "");
        section(yaml, "rewards").getValues(false).forEach((key, value) -> {
            if (value instanceof ConfigurationSection saved) {
                YamlConfiguration copy = ActivityConfiguration.rewardSnapshot(saved);
                rewards.put(key, new Rewards(copy, parser.apply(copy)));
            }
        });
        ConfigurationSection root = section(yaml, "players");
        for (String key : root.getKeys(false)) {
            read(key, section(root, key));
        }
    }

    private void read(String key, ConfigurationSection entry) {
        UUID uuid;
        try {
            uuid = UUID.fromString(key);
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("Skipping malformed UUID '" + key + "' in " + FILE);
            return;
        }
        List<Kept> kept = new ArrayList<>();
        for (String table : entry.getKeys(false)) {
            if (rewards.containsKey(table)) {
                entry.getIntegerList(table).forEach(milestone -> kept.add(new Kept(table, milestone)));
            } else {
                plugin.getLogger().warning(FILE + " has no rewards '" + table + "' for " + uuid + " - skipped.");
            }
        }
        if (!kept.isEmpty()) {
            players.put(uuid, kept);
        }
    }

    private static ConfigurationSection section(ConfigurationSection parent, String key) {
        ConfigurationSection section = parent.getConfigurationSection(key);
        return section == null ? new YamlConfiguration() : section;
    }

    /**
     * Keeps what {@code due} players had left when {@code week} ended. Returns false, changing nothing, for a week
     * that was already looked through.
     */
    public synchronized boolean keep(String week, YamlConfiguration saved, RewardTable table,
                                     Map<UUID, List<Integer>> due) {
        if (week.compareTo(lastWeek) <= 0) {
            return false;
        }
        lastWeek = week;
        if (!due.isEmpty()) {
            String key = keyOf(week, saved, table);
            due.forEach((uuid, milestones) -> {
                List<Kept> kept = players.computeIfAbsent(uuid, id -> new ArrayList<>());
                milestones.forEach(milestone -> kept.add(new Kept(key, milestone)));
            });
        }
        dirty = true;
        save();
        return true;
    }

    // Weeks with the same rewards share one copy.
    private String keyOf(String week, YamlConfiguration saved, RewardTable table) {
        String text = saved.saveToString();
        for (Map.Entry<String, Rewards> entry : rewards.entrySet()) {
            if (entry.getValue().saved().saveToString().equals(text)) {
                return entry.getKey();
            }
        }
        rewards.put(week, new Rewards(saved, table));
        return week;
    }

    public synchronized List<Kept> of(UUID uuid) {
        return List.copyOf(players.getOrDefault(uuid, List.of()));
    }

    public synchronized int count(UUID uuid) {
        return players.getOrDefault(uuid, List.of()).size();
    }

    public synchronized RewardTable table(Kept kept) {
        return rewards.get(kept.rewards()).table();
    }

    /** Takes one kept reward out and saves that. Returns false, with the reward still kept, when saving failed. */
    public synchronized boolean take(UUID uuid, Kept kept) {
        List<Kept> left = players.getOrDefault(uuid, new ArrayList<>());
        int index = left.indexOf(kept);
        if (index < 0) {
            return false;
        }
        left.remove(index);
        dirty = true;
        if (save()) {
            return true;
        }
        left.add(index, kept);
        return false;
    }

    /** Keeps a taken reward again because nothing of it could be handed over. */
    public synchronized void putBack(UUID uuid, Kept kept) {
        players.computeIfAbsent(uuid, id -> new ArrayList<>()).add(0, kept);
        dirty = true;
        save();
    }

    public synchronized boolean saved() {
        return !dirty;
    }

    /** Tries again after a failed save. */
    public synchronized boolean saveIfDirty() {
        return !dirty || save();
    }

    private boolean save() {
        if (!loaded) {
            plugin.getLogger().severe("Not writing " + FILE + ": the file there could not be read.");
            return false;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().setHeader(List.of("Weekly rewards players reached but did not claim before the reset, with a"
            + " copy of the rewards of", "that week. Written by the plugin - do not edit while the server runs."));
        yaml.set("last-week", lastWeek);
        Map<String, Map<String, List<Integer>>> kept = new LinkedHashMap<>();
        Set<String> used = new HashSet<>();
        players.forEach((uuid, list) -> list.forEach(one -> {
            used.add(one.rewards());
            kept.computeIfAbsent(uuid.toString(), id -> new TreeMap<>())
                .computeIfAbsent(one.rewards(), id -> new ArrayList<>()).add(one.milestone());
        }));
        // Unused copies leave the file, but stay in memory for a reward that is put back.
        rewards.forEach((key, one) -> {
            if (used.contains(key)) {
                yaml.createSection("rewards." + key, ActivityConfiguration.plainSection(one.saved()));
            }
        });
        yaml.createSection("players", kept);
        try {
            ReferralStore.replace(file, yaml);
        } catch (IOException e) {
            plugin.getLogger().severe("Failed to write " + FILE + ": " + e.getMessage()
                + ". It is tried again every minute.");
            return false;
        }
        dirty = false;
        return true;
    }
}
