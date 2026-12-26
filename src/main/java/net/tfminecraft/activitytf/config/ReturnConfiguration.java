package net.tfminecraft.activitytf.config;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import net.tfminecraft.activitytf.models.ReturnGoal;
import net.tfminecraft.activitytf.models.RewardEntry;
import net.tfminecraft.activitytf.utils.Utils;

import java.io.File;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** return.yml: who is offered a return week, how long it runs and what its goals pay. */
public class ReturnConfiguration {

    public static final String FILE = "return.yml";

    /** The pool of the first weekly reward, so rewards follow the act. */
    static final String ACT_POOL = "act";

    static final int MAX_DRAWS = 10;

    private static final long DAY_MILLIS = 24L * 60L * 60L * 1000L;

    /** What a goal pays: {@code fixed}, or {@code draws} draws from {@code pool}. */
    public record Reward(RewardEntry fixed, String pool, int draws) {
    }

    public record Goal(int target, Reward reward) {
    }

    private final JavaPlugin plugin;
    private final ActivityConfiguration activity;

    private volatile boolean enabled;
    private volatile long awayMillis;
    private volatile int activeMinutes;
    private volatile long historyFrom;
    private volatile long everyMillis;
    private volatile int startAfterMinutes;
    private volatile int windowDays;
    private volatile long claimMillis;
    private volatile int multiplier;
    private volatile int dayMinutes;
    private volatile Set<String> normalTasks = Set.of();
    private volatile Map<ReturnGoal, Goal> goals = Map.of();

    public ReturnConfiguration(JavaPlugin plugin, ActivityConfiguration activity) {
        this.plugin = plugin;
        this.activity = activity;
    }

    public void load() {
        File file = new File(plugin.getDataFolder(), FILE);
        if (!file.exists()) {
            plugin.saveResource(FILE, false);
        }
        load(YamlConfiguration.loadConfiguration(file));
    }

    void load(ConfigurationSection config) {
        boolean wanted = config.getBoolean("enabled", false);
        awayMillis = atLeastOne(config, "away-days", 28) * DAY_MILLIS;
        activeMinutes = Math.max(0, config.getInt("active-hours", 10)) * 60;
        startAfterMinutes = atLeastOne(config, "start-after-minutes", 30);
        windowDays = atLeastOne(config, "window-days", 7);
        int claimDays = Math.max(0, config.getInt("claim-days", 7));
        claimMillis = claimDays * DAY_MILLIS;
        // A new week never starts while the last one can still be claimed.
        everyMillis = Math.max(windowDays + claimDays, config.getInt("every-days", 90)) * DAY_MILLIS;
        multiplier = Math.min(10, atLeastOne(config, "task-multiplier", 2));
        dayMinutes = atLeastOne(config, "goals.days.day-minutes", 20);
        normalTasks = Set.copyOf(config.getStringList("normal-tasks"));

        String from = config.getString("history-from", "").strip();
        try {
            historyFrom = from.isEmpty() ? 0
                : LocalDate.parse(from).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (DateTimeParseException e) {
            warn("history-from '" + Utils.safeForLog(from) + "' is not a date (2026-10-25), so nobody skips"
                + " active-hours.");
            historyFrom = 0;
        }

        Map<ReturnGoal, Goal> loaded = new EnumMap<>(ReturnGoal.class);
        if (wanted) {
            for (ReturnGoal goal : ReturnGoal.values()) {
                ConfigurationSection section = config.getConfigurationSection("goals." + goal.key());
                Reward reward = section == null ? null : reward(section, "goals." + goal.key() + ".reward");
                if (reward != null) {
                    loaded.put(goal, new Goal(atLeastOne(section, "target", 1), reward));
                }
            }
            if (loaded.size() == 1) {
                loaded.remove(ReturnGoal.ALL);
            }
            if (loaded.isEmpty()) {
                warn("has no usable goal, so return weeks stay off.");
            }
        }
        goals = loaded;
        enabled = !loaded.isEmpty();
    }

    private static int atLeastOne(ConfigurationSection config, String path, int fallback) {
        return Math.max(1, config.getInt(path, fallback));
    }

    private Reward reward(ConfigurationSection goal, String at) {
        ConfigurationSection block = goal.getConfigurationSection("reward");
        if (block == null) {
            warn(at + " is missing, so this goal is off.");
            return null;
        }
        String pool = block.getString("pool");
        if (pool == null) {
            RewardEntry fixed = activity.rewardEntry(block.getValues(false), FILE + " " + at);
            return fixed == null ? null : new Reward(fixed, null, 1);
        }
        if (!pool.equals(ACT_POOL) && !ActivityConfiguration.isPoolName(pool)) {
            warn(at + ".pool '" + Utils.safeForLog(pool) + "' is not 'act' or a pool_<name>, so this goal is off.");
            return null;
        }
        return new Reward(null, pool, Math.min(MAX_DRAWS, atLeastOne(block, "draws", 1)));
    }

    private void warn(String what) {
        plugin.getLogger().warning(FILE + " " + what);
    }

    /** The reward pool's name this week, or null when the first weekly reward is not a pool. */
    public String poolName(Reward reward) {
        if (!reward.pool().equals(ACT_POOL)) {
            return reward.pool();
        }
        List<Integer> milestones = activity.milestones();
        RewardEntry first = milestones.isEmpty() ? null : activity.milestoneDrops().get(milestones.get(0));
        return first == null ? ActivityConfiguration.DEFAULT_POOL : ActivityConfiguration.referencedPool(first);
    }

    public boolean enabled() {
        return enabled;
    }

    public long awayMillis() {
        return awayMillis;
    }

    /** Whether an account's playtime from before it left is enough, or was never fully counted. */
    public boolean playedEnough(long firstSeen, int minutes) {
        return firstSeen < historyFrom || minutes >= activeMinutes;
    }

    public long everyMillis() {
        return everyMillis;
    }

    public int startAfterMinutes() {
        return startAfterMinutes;
    }

    public int windowDays() {
        return windowDays;
    }

    public long windowMillis() {
        return windowDays * DAY_MILLIS;
    }

    public long claimMillis() {
        return claimMillis;
    }

    public int multiplier() {
        return multiplier;
    }

    /** Whether a task gets the bonus and counts as one of the different tasks. */
    public boolean boosts(String activityId) {
        return !normalTasks.contains(activityId);
    }

    public int dayMinutes() {
        return dayMinutes;
    }

    /** The goals in use, in menu order. */
    public Map<ReturnGoal, Goal> goals() {
        return goals;
    }
}
