package net.tfminecraft.activitytf.config;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import net.tfminecraft.activitytf.hooks.TLibsItems;
import net.tfminecraft.activitytf.managers.ActivityManager;
import net.tfminecraft.activitytf.models.ActivityDef;
import net.tfminecraft.activitytf.models.PlayerData;
import net.tfminecraft.activitytf.models.RewardEntry;

import net.tfminecraft.activitytf.utils.ItemPath;
import net.tfminecraft.activitytf.utils.Utils;
import net.tfminecraft.activitytf.utils.Weeks;

import java.io.File;
import java.io.IOException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

public class ActivityConfiguration {

    private final JavaPlugin plugin;
    private final Messages messages;

    private volatile Map<String, ActivityDef> activities = new LinkedHashMap<>();

    private volatile Map<Material, String> craftActivities = new HashMap<>();

    private volatile List<String> guaranteedActivities = List.of();

    private volatile List<Map.Entry<String, String>> craftPaths = List.of();

    private volatile boolean itemPathsUsable;

    private String missingItemPathPlugins = "";

    private boolean pluginPathConfigured;

    private volatile boolean itemsAdderUsable;

    private boolean itemsAdderPathConfigured;

    private volatile Map<String, String> professionActivities = Map.of();

    private volatile Map<String, String> stationActivities = Map.of();
    private volatile Map<String, Integer> stationActionAmounts = Map.of();

    private volatile DayOfWeek resetDay;
    private volatile int resetHour;

    private volatile Map<String, List<RewardEntry>> rewardPools = Map.of();

    private volatile int rewardMultiplier = 1;

    private volatile Set<String> multiplierPools = Set.of();

    private volatile Map<Integer, RewardEntry> milestoneDrops = Map.of();

    private volatile Map<String, RewardEntry> dailyRewards = Map.of();

    // Rewards are locked per week: a reload only stages config.yml's rewards, and they replace the
    // locked ones at the next weekly reset (or on /activity rewards apply).
    public static final String REWARD_LOCK_FILE = "reward-lock.yml";

    private static final Logger QUIET = quietLogger();

    public record RewardTable(Map<String, List<RewardEntry>> pools, int multiplier, Set<String> multiplierPools,
                              List<Integer> milestones, Map<Integer, RewardEntry> drops,
                              Map<String, RewardEntry> daily) {
    }

    /**
     * Told that a week is over while its rewards are still the active ones, before the next week's replace them.
     * Returns false while what that week left is not saved.
     */
    @FunctionalInterface
    public interface WeekEnd {
        boolean ended(String week, YamlConfiguration rewards, RewardTable table);
    }

    private WeekEnd weekEnd = (week, rewards, table) -> true;

    // What the last week left is not saved, so its lock stays on disk: after a crash that week is ended again.
    private volatile boolean lockHeld;

    private volatile String rewardWeek;

    private volatile boolean rewardsPending;

    private RewardTable stagedRewards;

    private YamlConfiguration stagedSnapshot;

    // What the active rewards were parsed from.
    private YamlConfiguration activeSnapshot;

    private boolean quiet;

    public static final String DEFAULT_POOL = "pool";
    public static final RewardEntry DAILY_POOL = new RewardEntry(0, DEFAULT_POOL, List.of(), List.of());

    public static boolean isPoolName(String value) {
        String name = poolName(value);
        return name.equals(DEFAULT_POOL) || name.startsWith(DEFAULT_POOL + "_");
    }

    public static String poolName(String value) {
        return value.strip().toLowerCase(Locale.ROOT);
    }

    public static RewardEntry poolRef(String name) {
        String pool = poolName(name);
        return pool.equals(DEFAULT_POOL) ? DAILY_POOL : new RewardEntry(0, pool, List.of(), List.of());
    }

    public static String referencedPool(RewardEntry entry) {
        return entry.weight() == 0 && entry.commands().isEmpty() && entry.items().isEmpty()
            ? entry.display()
            : null;
    }

    private volatile Map<String, String> poolDisplayNames = Map.of();

    private volatile int barMax;
    private volatile int dailyMax;
    private volatile int voteShare;
    private volatile List<Integer> milestones = List.of();
    private volatile int barLength;

    private volatile int rerollsPerDay;
    private volatile int rerollMaxPoints;
    private volatile int professionSlots;
    private volatile boolean autoReveal;

    private String goalCompleteSound;
    private String barCompleteSound;

    private int saveIntervalMinutes;

    private volatile int clickCommandCooldownMillis = CLICK_COMMAND_COOLDOWN_DEFAULT;

    private volatile int clickCommandsPerSecond = CLICK_COMMANDS_PER_SECOND_DEFAULT;

    private volatile int clickCommandsPerClick = CLICK_COMMANDS_PER_CLICK_DEFAULT;

    private volatile int afkMinutes;

    private volatile int dailyPointMinutes;

    private volatile int dailyPoints;

    public ActivityConfiguration(JavaPlugin plugin) {
        this.plugin = plugin;
        this.messages = new Messages(plugin);
    }

    public void load() {
        plugin.reloadConfig();
        FileConfiguration config = plugin.getConfig();
        messages.reload();

        List<String> missing = missingItemPathPlugins();
        itemPathsUsable = missing.isEmpty();
        missingItemPathPlugins = String.join(", ", missing);
        itemsAdderUsable = Bukkit.getPluginManager().isPluginEnabled("ItemsAdder");

        resetDay = parseDay(config.getString("reset.day", "MONDAY"));
        resetHour = Math.max(0, Math.min(23, config.getInt("reset.hour", 0)));

        pluginPathConfigured = false;
        itemsAdderPathConfigured = false;
        loadActivities(config.getConfigurationSection("activities"));

        barMax = Math.max(1, config.getInt("bar.max", 50));
        dailyMax = Math.max(1, config.getInt("bar.daily-max", 10));
        voteShare = parseVoteShare(config);
        warnIfVoteShareMisfits();

        synchronized (this) {
            String week = currentKeys().week();
            endWeek(week);
            stageRewards(config);
            if (!resumeEndedWeek(lockFile(), week)) {
                lockRewards(lockFile(), week, false);
            }
        }

        String itemPathProblem = itemPathWarning(pluginPathConfigured || !craftPaths.isEmpty(),
            itemPathsUsable, missingItemPathPlugins);
        if (itemPathProblem != null) {
            log().warning(itemPathProblem);
        }

        String itemsAdderProblem = itemsAdderWarning(itemsAdderPathConfigured, itemsAdderUsable);
        if (itemsAdderProblem != null) {
            log().warning(itemsAdderProblem);
        }

        poolDisplayNames = loadPoolDisplayNames(config);

        barLength = barLength(config.getInt("bar.length", 40));

        rerollsPerDay = parseRerollsPerDay(config);
        rerollMaxPoints = parseRerollMaxPoints(config);
        professionSlots = parseProfessionSlots(config);
        autoReveal = config.getBoolean(AUTO_REVEAL_PATH, false);

        goalCompleteSound = soundKey(config.getString("sounds.goal-complete", ""));
        barCompleteSound = soundKey(config.getString("sounds.bar-complete", ""));

        saveIntervalMinutes = Math.max(1, config.getInt("save-interval-minutes", 5));

        clickCommandCooldownMillis = clamped(config, CLICK_COMMAND_COOLDOWN_PATH,
            CLICK_COMMAND_COOLDOWN_DEFAULT, 50, 60_000);
        clickCommandsPerSecond = clamped(config, CLICK_COMMANDS_PER_SECOND_PATH,
            CLICK_COMMANDS_PER_SECOND_DEFAULT, 1, 200);
        clickCommandsPerClick = clamped(config, CLICK_COMMANDS_PER_CLICK_PATH,
            CLICK_COMMANDS_PER_CLICK_DEFAULT, 1, 50);

        afkMinutes = Math.max(0, config.getInt("playtime.afk-minutes", 5));
        dailyPointMinutes = clamped(config, DAILY_POINT_MINUTES_PATH, 0, 0, 1440);
        dailyPoints = clamped(config, DAILY_POINT_POINTS_PATH, 0, 0, dailyMax);

        if (config.contains("playtime.afk-minutes") && !activities.containsKey("playtime")) {
            log().warning("playtime.afk-minutes is set but there is no 'playtime' activity"
                + " - no minute will ever be credited.");
        }

        warnIfBarUnreachable();
    }

    private Logger log() {
        return quiet ? QUIET : plugin.getLogger();
    }

    private static Logger quietLogger() {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.OFF);
        return logger;
    }

    private File lockFile() {
        return new File(plugin.getDataFolder(), REWARD_LOCK_FILE);
    }

    // Parses config.yml's rewards, with warnings, and keeps them as the staged table.
    void stageRewards(ConfigurationSection config) {
        stagedSnapshot = rewardSnapshot(config);
        stagedRewards = parseRewards(stagedSnapshot);
    }

    /**
     * Picks the rewards this week pays. A lock for the same week wins over the staged table unless
     * {@code applyNow}; any other case locks the staged table for {@code week}.
     */
    synchronized boolean lockRewards(File file, String week, boolean applyNow) {
        String staged = stagedSnapshot.saveToString();
        // A held lock is not on disk yet, so a reload keeps the active rewards instead of taking config.yml's.
        YamlConfiguration lock = applyNow ? null
            : lockHeld && week.equals(rewardWeek) ? activeSnapshot : readLock(file, week);
        if (lock != null) {
            rewardWeek = week;
            if (lock.saveToString().equals(staged)) {
                useRewards(stagedRewards);
                activeSnapshot = stagedSnapshot;
                rewardsPending = false;
                return true;
            }
            useLocked(lock);
            log().info("The rewards in config.yml differ from the ones locked for the week of " + week
                + " - this week keeps the locked rewards, and config.yml's apply from the reset on "
                + nextReset(week) + ". Run /activity rewards apply to use them now.");
            return true;
        }

        boolean saved = !lockHeld && writeLock(file, week, stagedSnapshot);
        if (!saved && applyNow) {
            return false;
        }
        boolean newWeek = rewardWeek != null && !rewardWeek.equals(week);
        useRewards(stagedRewards);
        activeSnapshot = stagedSnapshot;
        rewardWeek = week;
        rewardsPending = false;
        if (newWeek) {
            log().info("New activity week " + week + " - config.yml's rewards are now locked for it.");
        }
        return saved;
    }

    private void useLocked(YamlConfiguration lock) {
        quiet = true;
        try {
            parseRewards(lock);
        } finally {
            quiet = false;
        }
        activeSnapshot = lock;
        rewardsPending = true;
    }

    public void onWeekEnd(WeekEnd weekEnd) {
        this.weekEnd = weekEnd;
    }

    private void endWeek(String next) {
        if (rewardWeek != null && rewardWeek.compareTo(next) < 0) {
            lockHeld = !weekEnd.ended(rewardWeek, activeSnapshot, activeRewards());
        }
    }

    /** True while what the last week left is not saved. The players' new week must not reach the disk before it. */
    public boolean lockHeld() {
        return lockHeld;
    }

    /** Writes this week's lock once what the last week left is saved. */
    public synchronized void saveHeldLock() {
        if (lockHeld) {
            lockHeld = false;
            writeLock(lockFile(), rewardWeek, activeSnapshot);
        }
    }

    /**
     * The first load after the server was off across a reset: the old week stays active until the player data is
     * there to be looked through, then {@link #rollRewardWeek} ends it like any other.
     */
    synchronized boolean resumeEndedWeek(File file, String week) {
        String locked = rewardWeek != null || !file.isFile() ? null
            : YamlConfiguration.loadConfiguration(file).getString("week");
        YamlConfiguration lock = locked == null || locked.compareTo(week) >= 0 ? null : readLock(file, locked);
        if (lock == null) {
            return false;
        }
        rewardWeek = locked;
        int max = barMax;
        try {
            // Its milestones were valid then; a lower bar.max since must not drop any.
            barMax = Integer.MAX_VALUE;
            useLocked(lock);
        } finally {
            barMax = max;
        }
        return true;
    }

    /** Parses rewards saved from an earlier week, without warnings and without touching the active ones. */
    public synchronized RewardTable parseEarlierRewards(ConfigurationSection saved) {
        RewardTable active = activeRewards();
        int max = barMax;
        quiet = true;
        try {
            // Their milestones were valid then; a lower bar.max since must not drop any.
            barMax = Integer.MAX_VALUE;
            return parseRewards(rewardSnapshot(saved));
        } finally {
            quiet = false;
            barMax = max;
            useRewards(active);
        }
    }

    /** Called with each player-week roll; locks the staged rewards once the week has changed. */
    public void rollRewardWeek(String week) {
        String locked = rewardWeek;
        if (locked != null && !locked.equals(week)) {
            synchronized (this) {
                if (!week.equals(rewardWeek)) {
                    endWeek(week);
                    lockRewards(lockFile(), week, false);
                }
            }
        }
    }

    /** Makes config.yml's (staged) rewards apply to the current week straight away. */
    public boolean applyRewardsNow() {
        return lockRewards(lockFile(), currentKeys().week(), true);
    }

    private YamlConfiguration readLock(File file, String week) {
        if (!file.isFile()) {
            return null;
        }
        YamlConfiguration lock = YamlConfiguration.loadConfiguration(file);
        String lockedWeek = lock.getString("week");
        ConfigurationSection locked = lock.getConfigurationSection("rewards-config");
        if (lockedWeek == null || locked == null) {
            log().warning(REWARD_LOCK_FILE + " has no week or rewards-config - locking config.yml's rewards"
                + " for this week instead.");
            return null;
        }
        return lockedWeek.equals(week) ? rewardSnapshot(locked) : null;
    }

    private boolean writeLock(File file, String week, YamlConfiguration snapshot) {
        YamlConfiguration lock = new YamlConfiguration();
        lock.options().setHeader(List.of(
            "The activity rewards locked for one week. Written by the plugin - do not edit.",
            "Edit config.yml instead: its rewards replace these at the next weekly reset,",
            "or right away with /activity rewards apply."));
        lock.set("week", week);
        lock.createSection("rewards-config", plainSection(snapshot));
        try {
            lock.save(file);
            return true;
        } catch (IOException e) {
            log().severe("Could not save " + REWARD_LOCK_FILE + " (" + e.getMessage() + ") - config.yml's"
                + " rewards are used, but a restart this week may not keep them.");
            return false;
        }
    }

    // Everything that decides what a claim pays. bar.milestones is copied as read (jar default included),
    // the rest only where config.yml sets it, so a lock never picks up the jar's example rewards.
    public static YamlConfiguration rewardSnapshot(ConfigurationSection config) {
        YamlConfiguration snapshot = new YamlConfiguration();
        snapshot.set("bar.milestones", config.getIntegerList("bar.milestones"));
        for (String path : List.of(REWARDS_PATH, DAILY_REWARD_GROUPS_PATH)) {
            if (!set(config, path)) {
                continue;
            }
            Object value = config.get(path);
            if (value instanceof ConfigurationSection section) {
                snapshot.createSection(path, plainSection(section));
            } else {
                snapshot.set(path, value);
            }
        }
        return snapshot;
    }

    public static Map<String, Object> plainSection(ConfigurationSection section) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String key : keys(section)) {
            Object value = section.get(key);
            values.put(key, value instanceof ConfigurationSection child ? plainSection(child) : value);
        }
        return values;
    }

    private RewardTable parseRewards(ConfigurationSection source) {
        rewardPools = loadRewardPools(source);
        rewardMultiplier = rewardMultiplier(source);
        multiplierPools = loadMultiplierPools(source);
        milestones = loadMilestones(source.getIntegerList("bar.milestones"));
        milestoneDrops = loadMilestoneDrops(source);
        if (poolNeededButEmpty(rewardPool(), milestoneDrops, milestones)) {
            log().warning("rewards.pool is empty or every entry in it was dropped - a milestone"
                + " can be reached but nothing can ever be claimed.");
        }
        dailyRewards = loadDailyRewards(source);
        return activeRewards();
    }

    private void useRewards(RewardTable table) {
        rewardPools = table.pools();
        rewardMultiplier = table.multiplier();
        multiplierPools = table.multiplierPools();
        milestones = table.milestones();
        milestoneDrops = table.drops();
        dailyRewards = table.daily();
    }

    public RewardTable activeRewards() {
        return new RewardTable(rewardPools, rewardMultiplier, multiplierPools, milestones, milestoneDrops,
            dailyRewards);
    }

    public String rewardWeek() {
        return rewardWeek;
    }

    /** True when config.yml's rewards differ from the locked ones and wait for the next reset. */
    public boolean rewardsPending() {
        return rewardsPending;
    }

    public String nextReset(String week) {
        return LocalDate.parse(week).plusWeeks(1) + String.format(Locale.ROOT, " %02d:00", resetHour);
    }

    static final String DAILY_POINT_MINUTES_PATH = "daily-point.active-minutes";
    static final String DAILY_POINT_POINTS_PATH = "daily-point.points";
    static final String REROLLS_PER_DAY_PATH = "reroll.per-day";
    static final String REROLL_MAX_POINTS_PATH = "reroll.max-points";
    static final String PROFESSION_SLOTS_PATH = "draw.profession-slots";
    static final String AUTO_REVEAL_PATH = "draw.auto-reveal";
    static final String REQUIRES_KEY = "requires";
    static final String REQUIRES_REVEAL_KEY = "requires-reveal";

    public static final String REWARDS_PATH = "rewards";
    static final String REWARDS_MULTIPLIER_PATH = "rewards.multiplier";
    static final String REWARDS_POOL_PATH = REWARDS_PATH + "." + DEFAULT_POOL;
    static final String REWARDS_DROPS_PATH = "rewards.drops";
    static final String DAILY_REWARD_GROUPS_PATH = "daily-reward.groups";

    static final String CLICK_COMMANDS_KEY = "click-commands";

    static final String DESCRIPTION_KEY = "description";
    static final String CLICK_COMMAND_COOLDOWN_PATH = "click-command-cooldown-millis";
    static final String CLICK_COMMANDS_PER_SECOND_PATH = "click-commands-per-second";
    static final String CLICK_COMMANDS_PER_CLICK_PATH = "click-commands-per-click";

    static final int CLICK_COMMAND_COOLDOWN_DEFAULT = 1000;
    static final int CLICK_COMMANDS_PER_SECOND_DEFAULT = 20;
    static final int CLICK_COMMANDS_PER_CLICK_DEFAULT = 5;

    private int clamped(ConfigurationSection config, String path, int fallback, int min, int max) {
        Object raw = config.get(path);
        if (raw == null) {
            return fallback;
        }
        if (!(raw instanceof Number number)) {
            log().warning(path + " is not a number ('"
                + Utils.safeForLog(String.valueOf(raw)) + "') - using " + fallback + ".");
            return fallback;
        }
        long value = number.longValue();
        if (value < min || value > max) {
            long clamp = Math.max(min, Math.min(max, value));
            log().warning(path + " " + value
                + " is outside " + min + "-" + max + " - using " + clamp + ".");
            return (int) clamp;
        }
        return (int) value;
    }

    static int parseRerollsPerDay(ConfigurationSection config) {
        return Math.max(0, config.getInt(REROLLS_PER_DAY_PATH, 1));
    }

    static int parseProfessionSlots(ConfigurationSection config) {
        return Math.max(0, Math.min(PlayerData.TASKS_PER_DAY, config.getInt(PROFESSION_SLOTS_PATH, 0)));
    }

    static int parseRerollMaxPoints(ConfigurationSection config) {
        return Math.max(0, config.getInt(REROLL_MAX_POINTS_PATH, 1));
    }

    private void loadActivities(ConfigurationSection section) {
        if (section == null) {
            log().warning("config.yml has no 'activities' section - the bar can never fill.");
            activities = new LinkedHashMap<>();
            craftActivities = new HashMap<>();
            craftPaths = List.of();
            professionActivities = Map.of();
            stationActivities = Map.of();
            stationActionAmounts = Map.of();
            guaranteedActivities = List.of();
            return;
        }

        Map<String, ActivityDef> loaded = new LinkedHashMap<>();
        Map<Material, String> crafts = new HashMap<>();
        List<Map.Entry<String, String>> paths = new ArrayList<>();
        Map<String, String> professions = new LinkedHashMap<>();
        Map<String, String> stations = new LinkedHashMap<>();
        Map<String, Integer> stationAmounts = new LinkedHashMap<>();
        List<String> guaranteed = new ArrayList<>();
        for (String id : section.getKeys(false)) {
            ConfigurationSection entry = section.getConfigurationSection(id);
            if (entry == null) {
                log().warning("Activity '" + id + "' is not a configuration section - it is"
                    + " dropped entirely and nothing will ever be credited to it.");
                continue;
            }

            int points = wholeNumber(entry, id, "points", 0);
            if (points <= 0) {
                log().warning("Activity '" + id + "' is worth " + points
                    + " points - skipping it, since meeting its goal could never move the bar.");
                continue;
            }

            int dailyCap = Math.max(0, wholeNumber(entry, id, "daily-cap", 0));

            String iconValue = entry.getString("material", "PAPER");
            String iconPath = iconPath(iconValue, "activities." + id + ".material");

            loaded.put(id, new ActivityDef(
                id,
                entry.getString("display", id),
                ItemPath.isPluginPath(iconValue) || ItemPath.isItemsAdderPath(iconValue)
                    ? Material.PAPER
                    : material(iconValue, "activities." + id + ".material"),
                iconPath,
                Math.max(1, wholeNumber(entry, id, "every", 1)),
                points,
                dailyCap,
                clickCommands(entry, id),
                description(entry, id),
                requires(entry, id),
                flag(entry, id, REQUIRES_REVEAL_KEY, ActivityDef.defaultRequiresReveal(id))
            ));

            loadCraft(crafts, paths, entry.getString("craft"), id);

            String profession = entry.getString("profession");
            if (profession != null && !profession.isBlank()) {
                String key = normalizeProfessionId(profession);
                String previous = professions.put(key, id);
                if (previous != null) {
                    log().warning("Activities '" + previous + "' and '" + id
                        + "' both track profession '" + key + "' - only '" + id + "' will be fed.");
                }
                if (dailyCap <= 0) {
                    log().warning("Activity '" + id + "' tracks profession '" + key
                        + "' with no daily-cap - profession XP is unbounded, so this activity can"
                        + " fill the bar on its own.");
                }
            }

            loadStation(stations, stationAmounts, entry, id);

            if (flag(entry, id, "daily-guaranteed", false)) {
                guaranteed.add(id);
            }
        }

        if (guaranteed.size() > PlayerData.TASKS_PER_DAY) {
            log().warning(guaranteed.size() + " activities are marked daily-guaranteed but only "
                + PlayerData.TASKS_PER_DAY + " tasks are handed out a day - every draw is "
                + PlayerData.TASKS_PER_DAY + " of them picked at random and no other activity can"
                + " ever be drawn.");
        }

        activities = loaded;
        craftActivities = crafts;
        craftPaths = List.copyOf(paths);
        professionActivities = professions;
        stationActivities = stations;
        stationActionAmounts = stationAmounts;
        guaranteedActivities = List.copyOf(guaranteed);
    }

    private void loadStation(Map<String, String> stations, Map<String, Integer> amounts,
                             ConfigurationSection entry, String id) {
        String station = entry.getString("station");
        if (station == null) {
            return;
        }
        if (station.isBlank()) {
            log().warning("Activity '" + id + "' has a malformed 'station': "
                + Utils.safeForLog(station) + " - expected <station> or <station>/<recipe> - nothing will"
                + " ever feed that activity.");
            return;
        }

        String other = null;
        for (String key : List.of("craft", "profession")) {
            String value = entry.getString(key);
            if (value != null && !value.isBlank()) {
                other = key;
                break;
            }
        }
        if (other != null) {
            log().warning("Activity '" + id + "' has both '" + other + "' and 'station' - an"
                + " activity can only be fed by one source, so 'station' is ignored and '" + other
                + "' is kept.");
            return;
        }

        String stationKey = stationKey(station);
        if (stationKey.isEmpty() || stationKey.startsWith("/") || stationKey.endsWith("/")) {
            log().warning("Activity '" + id + "' has a malformed 'station': "
                + Utils.safeForLog(station) + " - expected <station> or <station>/<recipe> - nothing will"
                + " ever feed that activity.");
            return;
        }

        String previous = stations.put(stationKey, id);
        amounts.remove(stationKey);
        if (previous != null) {
            log().warning("Activities '" + previous + "' and '" + id
                + "' both track station '" + stationKey + "' - only '" + id + "' will be fed.");
        }
        ConfigurationSection alternatives = entry.getConfigurationSection("station-actions");
        if (alternatives == null) {
            return;
        }
        for (String recipe : alternatives.getKeys(false)) {
            String key = stationKey(recipe);
            Object raw = alternatives.get(recipe);
            double value = raw instanceof Number number ? number.doubleValue() : Double.NaN;
            if (key.isEmpty() || key.startsWith("/") || key.endsWith("/") || !key.contains("/")
                    || key.equals(stationKey) || !Double.isFinite(value) || value < 1
                    || value > Integer.MAX_VALUE || Math.rint(value) != value) {
                log().warning("Activity '" + id + "' has invalid station-actions entry '"
                    + Utils.safeForLog(recipe) + "' - expected a different <station>/<recipe>"
                    + " with a positive whole-number amount within the int range.");
                continue;
            }
            int amount = (int) value;
            String displaced = stations.put(key, id);
            if (displaced != null) {
                log().warning("Activities '" + displaced + "' and '" + id
                    + "' both track station '" + key + "' - only '" + id + "' will be fed.");
            }
            amounts.put(key, amount);
        }
    }

    private static String stationKey(String station) {
        int slash = station.indexOf('/');
        if (slash < 0) {
            return normalizeStationPart(station);
        }
        if (station.indexOf('/', slash + 1) >= 0) {
            return "";
        }
        return normalizeStationPart(station.substring(0, slash))
            + "/" + normalizeStationPart(station.substring(slash + 1));
    }

    private static String normalizeStationPart(String part) {
        return part.trim().toLowerCase(Locale.ROOT);
    }

    private void loadCraft(Map<Material, String> crafts, List<Map.Entry<String, String>> paths,
                           String name, String id) {
        String problem = registerCraft(crafts, paths, name, id, ActivityConfiguration::craftableItem);
        if (problem != null) {
            log().warning(problem);
        }
    }

    static String registerCraft(Map<Material, String> crafts, List<Map.Entry<String, String>> paths,
                                String name, String id, Predicate<Material> craftable) {
        if (name == null || name.isBlank()) {
            return null;
        }

        String safe = Utils.safeForLog(name);
        String safeId = Utils.safeForLog(id);

        if (ItemPath.isPluginPath(name)) {
            String path = ItemPath.pluginPath(name);
            if (path == null) {
                return "Malformed item path '" + safe + "' at activities." + safeId
                    + ".craft - expected m.<type>.<id> - nothing will ever feed that activity.";
            }
            for (Map.Entry<String, String> entry : paths) {
                if (entry.getKey().equalsIgnoreCase(path)) {
                    String safeOwner = Utils.safeForLog(entry.getValue());
                    return "activities." + safeId + ".craft is " + safe
                        + ", which activity '" + safeOwner + "' already tracks - only '" + safeOwner
                        + "' will be credited.";
                }
            }
            paths.add(Map.entry(path, id));
            return null;
        }

        if (ItemPath.isItemsAdderPath(name)) {
            return "ItemsAdder item path '" + safe + "' at activities." + safeId
                + ".craft - ia.<namespace:id> is not supported for craft keys (only for 'material:'"
                + " icons and reward items) - nothing will ever feed that activity.";
        }

        if (ItemPath.isUnsupportedPath(name)) {
            return "Unsupported item path '" + safe + "' at activities." + safeId
                + ".craft - only bare Material names, v.<material> and m.<type>.<id> are supported"
                + " - nothing will ever feed that activity.";
        }

        Material crafted = ItemPath.material(name);
        if (crafted == null) {
            return "Unknown material '" + safe + "' at activities." + safeId
                + ".craft - nothing will ever feed that activity.";
        }
        if (!craftable.test(crafted)) {
            return "'" + safe + "' at activities." + safeId
                + ".craft is not an item and cannot be crafted - nothing will ever feed"
                + " that activity.";
        }

        String existing = crafts.putIfAbsent(crafted, id);
        if (existing == null) {
            return null;
        }
        String safeExisting = Utils.safeForLog(existing);
        return "activities." + safeId + ".craft is " + crafted
            + ", which activity '" + safeExisting + "' already tracks - only '" + safeExisting
            + "' will be credited.";
    }

    private static boolean craftableItem(Material material) {
        return !material.isAir() && material.isItem();
    }

    private int wholeNumber(ConfigurationSection entry, String id, String key, int fallback) {
        if (entry.contains(key) && !entry.isInt(key)) {
            log().warning("activities." + id + "." + key + " is not a whole number ('"
                + entry.get(key) + "') - using " + fallback + ".");
            return fallback;
        }
        return entry.getInt(key, fallback);
    }

    private boolean flag(ConfigurationSection entry, String id, String key, boolean fallback) {
        if (entry.contains(key) && !entry.isBoolean(key)) {
            log().warning("activities." + id + "." + key + " is not true or false ('"
                + entry.get(key) + "') - using " + fallback + ".");
            return fallback;
        }
        return entry.getBoolean(key, fallback);
    }

    private List<String> clickCommands(ConfigurationSection entry, String id) {
        Object raw = entry.get(CLICK_COMMANDS_KEY);
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            log().warning("activities." + id + "." + CLICK_COMMANDS_KEY + " is not a list of"
                + " commands ('" + Utils.safeForLog(String.valueOf(raw)) + "') - no command will ever be run"
                + " for this activity.");
            return List.of();
        }
        return nonBlank(list);
    }

    private List<String> requires(ConfigurationSection entry, String id) {
        Object raw = entry.get(REQUIRES_KEY);
        if (raw == null) {
            return List.of();
        }
        if (raw instanceof List<?> list) {
            return nonBlank(list).stream().map(String::trim).toList();
        }
        if (raw instanceof String text) {
            return text.isBlank() ? List.of() : List.of(text.trim());
        }
        log().warning("activities." + id + "." + REQUIRES_KEY + " is neither a permission nor a list of"
            + " permissions ('" + Utils.safeForLog(String.valueOf(raw)) + "') - anyone can be dealt this task.");
        return List.of();
    }

    private List<String> description(ConfigurationSection entry, String id) {
        Object raw = entry.get(DESCRIPTION_KEY);
        if (raw == null) {
            return List.of();
        }
        if (raw instanceof List<?> list) {
            return nonBlank(list);
        }
        if (raw instanceof String text) {
            return text.isBlank() ? List.of() : List.of(text);
        }
        log().warning("activities." + id + "." + DESCRIPTION_KEY + " is neither a string nor a"
            + " list of lines ('" + Utils.safeForLog(String.valueOf(raw)) + "') - this activity shows no"
            + " description.");
        return List.of();
    }

    private static List<String> nonBlank(List<?> list) {
        List<String> kept = new ArrayList<>();
        for (Object value : list) {
            if (value != null && !String.valueOf(value).isBlank()) {
                kept.add(String.valueOf(value));
            }
        }
        return List.copyOf(kept);
    }

    private int barLength(int length) {
        if (length < 1 || length > 100) {
            int clamped = Math.max(1, Math.min(100, length));
            log().warning("bar.length " + length + " is outside 1-100 - using " + clamped + ".");
            return clamped;
        }
        return length;
    }

    private static boolean set(ConfigurationSection config, String path) {
        return config.contains(path, true);
    }

    private static ConfigurationSection section(ConfigurationSection config, String path) {
        return set(config, path) ? config.getConfigurationSection(path) : null;
    }

    private static List<String> keys(ConfigurationSection section) {
        List<String> keys = new ArrayList<>();
        for (String key : section.getKeys(false)) {
            if (set(section, key)) {
                keys.add(key);
            }
        }
        return keys;
    }

    private Map<String, List<RewardEntry>> loadRewardPools(ConfigurationSection config) {
        ConfigurationSection rewards = section(config, REWARDS_PATH);
        if (rewards == null) {
            return Map.of();
        }
        Map<String, List<RewardEntry>> pools = new LinkedHashMap<>();
        for (String key : keys(rewards)) {
            if (isPoolName(key)) {
                pools.put(poolName(key), loadRewardPool(config, REWARDS_PATH + "." + key));
            }
        }
        ConfigurationSection named = section(config, "rewards.pools");
        if (named != null) {
            for (String key : keys(named)) {
                if (!isPoolName(key) || poolName(key).equals(DEFAULT_POOL)) {
                    log().warning("rewards.pools." + Utils.safeForLog(key)
                        + " must use a pool_<name> name - ignored.");
                    continue;
                }
                pools.put(poolName(key), loadRewardPool(config, "rewards.pools." + key));
            }
        }
        return Map.copyOf(pools);
    }

    List<RewardEntry> loadRewardPool(ConfigurationSection config, String path) {
        List<RewardEntry> pool = new ArrayList<>();
        if (!set(config, path)) {
            return List.of();
        }
        int index = 0;
        for (Map<?, ?> entry : config.getMapList(path)) {
            RewardEntry reward = rewardEntry(entry, path + "[" + index++ + "]");
            if (reward != null) {
                pool.add(reward);
            }
        }
        return List.copyOf(pool);
    }

    // One pool-style entry (weight, display, items, commands); null, with a warning, when it pays nothing.
    RewardEntry rewardEntry(Map<?, ?> entry, String where) {
        int weight = entry.get("weight") instanceof Number number ? number.intValue() : 1;
        if (weight <= 0) {
            log().warning(where + " has weight " + weight + " - a weight must be above 0,"
                + " so this reward is skipped and can never be drawn.");
            return null;
        }

        List<String> commands = new ArrayList<>();
        if (entry.get("commands") instanceof List<?> raw) {
            for (Object command : raw) {
                if (command != null) {
                    commands.add(String.valueOf(command));
                }
            }
        }
        List<RewardEntry.Item> items = loadRewardItems(entry.get("items"), where);

        if (commands.isEmpty() && items.isEmpty()) {
            log().warning(where + " has no commands and no items - skipped, since drawing it"
                + " would pay the player nothing.");
            return null;
        }

        Object display = entry.get("display");
        return new RewardEntry(Math.min(weight, 1_000_000),
            display == null ? "" : String.valueOf(display), List.copyOf(commands), List.copyOf(items));
    }

    private List<RewardEntry.Item> loadRewardItems(Object raw, String where) {
        List<RewardEntry.Item> items = new ArrayList<>();
        if (raw == null) {
            return items;
        }
        if (!(raw instanceof List<?> list)) {
            log().warning(where + ".items is not a list of 'item:'/'amount:' blocks ('"
                + Utils.safeForLog(String.valueOf(raw)) + "') - no item is handed over for this entry.");
            return items;
        }
        int index = 0;
        for (Object element : list) {
            String at = where + ".items[" + index++ + "]";
            if (!(element instanceof Map<?, ?> map)) {
                log().warning(at + " is not an 'item:'/'amount:' block - ignored.");
                continue;
            }
            Object path = map.get("item");
            if (path == null || String.valueOf(path).isBlank()) {
                log().warning(at + " has no 'item:' path - ignored.");
                continue;
            }
            String value = String.valueOf(path).strip();
            if (!validItemPath(value, at)) {
                continue;
            }
            Object name = map.get("name");
            String label = name == null || String.valueOf(name).isBlank() ? null : String.valueOf(name).strip();
            items.add(new RewardEntry.Item(value, rewardAmount(map.get("amount"), at), label));
        }
        return items;
    }

    private boolean validItemPath(String value, String at) {
        if (ItemPath.isCookingPath(value)) {
            if (ItemPath.cookingPath(value) == null) {
                log().warning("Malformed item path '" + Utils.safeForLog(value) + "' at " + at
                    + " - expected c.<category>(type=<food>;...) - ignored.");
                return false;
            }
            pluginPathConfigured = true;
            if (!pluginEnabled("Cooking")) {
                log().warning("Cooking item path '" + Utils.safeForLog(value) + "' at " + at
                    + " but Cooking is not enabled - it hands over nothing.");
            }
            return true;
        }
        if (ItemPath.isUnsupportedPath(value)) {
            log().warning("Unsupported item path '" + Utils.safeForLog(value) + "' at " + at
                + " - only bare Material names, v.<material>, m.<type>.<id>, ia.<namespace:id> and"
                + " c.<category>(...) are supported - ignored.");
            return false;
        }
        if (ItemPath.isItemsAdderPath(value)) {
            if (ItemPath.itemsAdderId(value) == null) {
                log().warning("Malformed item path '" + Utils.safeForLog(value) + "' at " + at
                    + " - expected ia.<namespace:id> - ignored.");
                return false;
            }
            itemsAdderPathConfigured = true;
            return true;
        }
        if (ItemPath.isPluginPath(value)) {
            if (ItemPath.pluginPath(value) == null) {
                log().warning("Malformed item path '" + Utils.safeForLog(value) + "' at " + at
                    + " - expected m.<type>.<id> - ignored.");
                return false;
            }
            pluginPathConfigured = true;
            return true;
        }
        if (ItemPath.material(value) == null) {
            log().warning("Unknown material '" + Utils.safeForLog(value) + "' at " + at
                + " - ignored.");
            return false;
        }
        return true;
    }

    private int rewardAmount(Object raw, String at) {
        if (raw == null) {
            return 1;
        }
        if (!(raw instanceof Number number)) {
            log().warning(at + " has a non-numeric amount '" + Utils.safeForLog(String.valueOf(raw))
                + "' - using 1.");
            return 1;
        }
        long amount = number.longValue();
        if (number.doubleValue() != amount) {
            log().warning(at + " amount '" + Utils.safeForLog(String.valueOf(raw))
                + "' is not a whole number - using 1.");
            return 1;
        }
        if (amount < 1 || amount > 64) {
            long clamped = Math.max(1, Math.min(64, amount));
            log().warning(at + " amount " + amount + " is outside 1-64 - using " + clamped + ".");
            return (int) clamped;
        }
        return (int) amount;
    }

    Set<String> loadMultiplierPools(ConfigurationSection config) {
        String path = "rewards.multiplier-pools";
        Object raw = config.get(path);
        if (raw == null) {
            return Set.of();
        }
        if (!(raw instanceof List<?> entries)) {
            log().warning(path + " must be a list of pool names - no pools are multiplied.");
            return Set.of();
        }
        Set<String> names = new HashSet<>();
        for (Object entry : entries) {
            if (!(entry instanceof String name) || !isPoolName(name)) {
                log().warning(path + " contains an invalid pool name - ignored.");
                continue;
            }
            names.add(poolName(name));
        }
        return Set.copyOf(names);
    }

    public Set<String> multiplierPools() {
        return multiplierPools;
    }

    private int rewardMultiplier(ConfigurationSection config) {
        Object raw = config.get(REWARDS_MULTIPLIER_PATH);
        if (raw == null) {
            return 1;
        }
        if (!(raw instanceof Number number)) {
            log().warning(REWARDS_MULTIPLIER_PATH + " is not a number ('"
                + Utils.safeForLog(String.valueOf(raw)) + "') - using 1.");
            return 1;
        }
        long value = number.longValue();
        if (number.doubleValue() != value) {
            log().warning(REWARDS_MULTIPLIER_PATH + " '" + Utils.safeForLog(String.valueOf(raw))
                + "' is not a whole number - using 1.");
            return 1;
        }
        if (value < 1 || value > 64) {
            long clamped = Math.max(1, Math.min(64, value));
            log().warning(REWARDS_MULTIPLIER_PATH + " " + value + " is outside 1-64 - using "
                + clamped + ".");
            return (int) clamped;
        }
        return (int) value;
    }

    private Map<Integer, RewardEntry> loadMilestoneDrops(ConfigurationSection config) {
        ConfigurationSection section = section(config, REWARDS_DROPS_PATH);
        if (section == null) {
            if (set(config, REWARDS_DROPS_PATH)) {
                log().warning(REWARDS_DROPS_PATH + " is not a section of drop_<N> keys - ignored,"
                    + " every milestone draws from the pool.");
            }
            return Map.of();
        }
        Map<Integer, RewardEntry> drops = new HashMap<>();
        for (String key : keys(section)) {
            String at = REWARDS_DROPS_PATH + "." + key;
            String number = key.startsWith("drop_") ? key.substring(5) : "";
            if (!number.matches("[1-9][0-9]*")) {
                log().warning(at + " is not a drop_<N> key (N = 1, 2, ...) - ignored.");
                continue;
            }
            if (number.length() > 9 || Integer.parseInt(number) > milestones.size()) {
                log().warning(at + " is past the last of the " + milestones.size()
                    + " bar.milestones - ignored.");
                continue;
            }
            int milestone = milestones.get(Integer.parseInt(number) - 1);

            Object raw = section.get(key);
            if (raw instanceof String string && isPoolName(string)) {
                if (poolName(string).equals(DEFAULT_POOL)) {
                    continue;
                }
                drops.put(milestone, warnedPoolRef(at, string, "milestone " + milestone
                    + " pays nothing and stays claimable"));
                continue;
            }
            RewardEntry drop = fixedItem(at, raw, "milestone " + milestone + " draws from the pool");
            if (drop != null) {
                drops.put(milestone, drop);
            }
        }
        return Map.copyOf(drops);
    }

    private RewardEntry warnedPoolRef(String at, String value, String otherwise) {
        String pool = poolName(value);
        if (rewardPool(pool).isEmpty()) {
            log().warning(at + " draws from '" + Utils.safeForLog(pool) + "', which is not a pool"
                + " under rewards.pools or rewards, or has no usable entry - " + otherwise + ".");
        }
        return poolRef(pool);
    }

    private RewardEntry fixedItem(String at, Object raw, String otherwise) {
        if (raw instanceof ConfigurationSection block) {
            return fixedItemBlock(at, block, otherwise);
        }
        return fixedItemString(at, String.valueOf(raw).strip(), otherwise);
    }

    private RewardEntry fixedItemString(String at, String value, String otherwise) {
        String[] parts = value.split("\\s+");
        int amount = parts.length == 1 ? 1
            : parts.length == 2 && parts[1].matches("[0-9]{1,2}") ? Integer.parseInt(parts[1]) : 0;
        if (amount < 1 || amount > 64) {
            log().warning(at + " '" + Utils.safeForLog(value) + "' is not '<item path>' or"
                + " '<item path> <amount 1-64>' - " + otherwise + ".");
            return null;
        }
        if (!validItemPath(parts[0], at)) {
            log().warning(at + " has no usable item path - " + otherwise + ".");
            return null;
        }
        return new RewardEntry(1, itemName(parts[0]), List.of(), List.of(new RewardEntry.Item(parts[0], amount)));
    }

    private RewardEntry fixedItemBlock(String at, ConfigurationSection block, String otherwise) {
        String path = block.getString("item");
        if (path == null || path.isBlank()) {
            log().warning(at + " has no 'item:' path - " + otherwise + ".");
            return null;
        }
        path = path.strip();

        Object amountRaw = block.get("amount");
        String amountText = amountRaw == null ? "" : String.valueOf(amountRaw).strip();
        int amount = amountRaw == null ? 1 : amountText.matches("[0-9]{1,2}") ? Integer.parseInt(amountText) : 0;
        if (amount < 1 || amount > 64) {
            log().warning(at + ".amount '" + Utils.safeForLog(amountText) + "' is not 1-64 - "
                + otherwise + ".");
            return null;
        }

        if (!validItemPath(path, at)) {
            log().warning(at + " has no usable item path - " + otherwise + ".");
            return null;
        }

        List<String> unknown = new ArrayList<>();
        for (String key : block.getKeys(false)) {
            if (!key.equals("item") && !key.equals("amount")) {
                unknown.add(key);
            }
        }
        if (!unknown.isEmpty()) {
            log().warning(at + " has unknown key(s) " + Utils.safeForLog(String.join(", ", unknown))
                + " - ignored.");
        }

        return new RewardEntry(1, itemName(path), List.of(), List.of(new RewardEntry.Item(path, amount)));
    }

    private Map<String, RewardEntry> loadDailyRewards(ConfigurationSection config) {
        ConfigurationSection section = section(config, DAILY_REWARD_GROUPS_PATH);
        if (section == null) {
            if (set(config, DAILY_REWARD_GROUPS_PATH)) {
                log().warning(DAILY_REWARD_GROUPS_PATH + " is not a section of <group>: <item>"
                    + " lines - ignored, no daily reward is paid.");
            }
            return Map.of();
        }
        Map<String, RewardEntry> groups = new LinkedHashMap<>();
        for (String group : keys(section)) {
            Object raw = section.get(group);
            if (raw instanceof String string && isPoolName(string)) {
                groups.put(group, poolName(string).equals(DEFAULT_POOL)
                    ? DAILY_POOL
                    : warnedPoolRef(DAILY_REWARD_GROUPS_PATH + "." + Utils.safeForLog(group), string,
                        "group " + Utils.safeForLog(group) + " gets no daily reward"));
                continue;
            }
            RewardEntry reward = fixedItem(DAILY_REWARD_GROUPS_PATH + "." + Utils.safeForLog(group),
                raw,
                "group " + Utils.safeForLog(group) + " gets no daily reward");
            if (reward != null) {
                groups.put(group, reward);
            }
        }
        if (rewardPool().isEmpty() && groups.containsValue(DAILY_POOL)) {
            log().warning("rewards.pool is empty or every entry in it was dropped - a "
                + DAILY_REWARD_GROUPS_PATH + " group set to 'pool' can never be paid its daily reward.");
        }
        return Collections.unmodifiableMap(groups);
    }

    static boolean poolNeededButEmpty(List<RewardEntry> pool, Map<Integer, RewardEntry> drops,
                                      List<Integer> milestones) {
        return pool.isEmpty() && ActivityManager.neededPools(milestones, drops).contains(DEFAULT_POOL);
    }

    /** The item's configured name, or one built from its path. */
    public static String itemName(RewardEntry.Item item) {
        return item.name() != null ? item.name() : itemName(item.path());
    }

    public static String itemName(String path) {
        String type = ItemPath.cookingType(path);
        String last = type != null ? type
            : path.substring(Math.max(path.lastIndexOf('.'), path.lastIndexOf(':')) + 1);
        StringBuilder name = new StringBuilder();
        for (String word : last.toLowerCase(Locale.ROOT).split("_")) {
            if (!word.isEmpty()) {
                name.append(name.isEmpty() ? "" : " ").append(Character.toUpperCase(word.charAt(0)))
                    .append(word.substring(1));
            }
        }
        return name.toString();
    }

    private List<Integer> loadMilestones(List<Integer> raw) {
        TreeSet<Integer> milestones = new TreeSet<>();
        for (Integer milestone : raw) {
            if (milestone == null || milestone < 1 || milestone > barMax) {
                log().warning("bar.milestones value " + milestone + " is outside 1-" + barMax
                    + " - ignored.");
                continue;
            }
            milestones.add(milestone);
        }

        if (milestones.isEmpty()) {
            log().warning("bar.milestones is missing or has no usable value - falling back to"
                + " 10 and 20, clipped to bar.max (" + barMax + ").");
            for (int fallback : new int[] {10, 20}) {
                if (fallback <= barMax) {
                    milestones.add(fallback);
                }
            }
            if (milestones.isEmpty()) {
                milestones.add(barMax);
            }
        }
        return List.copyOf(milestones);
    }

    private void warnIfVoteShareMisfits() {
        if (voteShare == 0) {
            return;
        }
        ActivityDef vote = activities.get("vote");
        if (vote == null) {
            log().warning("bar.vote-share is " + voteShare + " but there is no 'vote' activity"
                + " - the share is not applied.");
            return;
        }
        if (!guaranteedActivities.contains("vote")) {
            log().warning("bar.vote-share is " + voteShare + " but 'vote' is not daily-guaranteed"
                + " - on a day it is not drawn, the reserved share cannot be earned.");
        }
        int reserved = dailyMax - nonVoteDailyMax();
        if (vote.dailyCap() > 0 && vote.capPoints() < reserved) {
            log().warning("activities.vote.daily-cap " + vote.dailyCap() + " (" + vote.capPoints()
                + " points) is below the "
                + reserved + " points bar.vote-share keeps for voting - the rest of that share is never earned.");
        }
    }

    private void warnIfBarUnreachable() {
        List<Integer> caps = new ArrayList<>();
        for (ActivityDef def : activities.values()) {
            if (def.dailyCap() > 0) {
                caps.add(def.capPoints());
            }
        }

        boolean shared = voteShare > 0 && activities.containsKey("vote");
        String warning = unreachableWarning(caps, activities.size(), shared ? nonVoteDailyMax() : dailyMax,
            milestones.get(0));
        if (warning != null) {
            log().warning(shared ? warning + " This is without voting: bar.vote-share keeps "
                + (dailyMax - nonVoteDailyMax()) + " of bar.daily-max for it." : warning);
        }
    }

    static String unreachableWarning(List<Integer> dailyCaps, int activityCount, int dailyMax,
                                     int firstMilestone) {
        long capCeiling = dailyCeiling(dailyCaps, activityCount, Integer.MAX_VALUE);
        long dailyCeiling = Math.min(capCeiling, dailyMax);
        long weekly = dailyCeiling * 7;
        if (weekly >= firstMilestone) {
            return null;
        }

        String boundBy = capCeiling < dailyMax ? "per-activity daily-caps"
            : capCeiling > dailyMax ? "bar.daily-max"
            : "per-activity daily-caps and bar.daily-max";

        return "A day's " + Math.min(activityCount, PlayerData.TASKS_PER_DAY) + " drawn tasks are capped at "
            + dailyCeiling + " points, so " + weekly + " a week (bound by " + boundBy + ") - a player"
            + " cannot count on reaching the first reward at " + firstMilestone + ".";
    }

    static long dailyCeiling(List<Integer> dailyCaps, int activityCount, int dailyMax) {
        List<Integer> caps = new ArrayList<>(dailyCaps);
        caps.sort(null);

        if (caps.size() < PlayerData.TASKS_PER_DAY && caps.size() != activityCount) {
            return dailyMax;
        }

        long sum = 0;
        for (int i = 0; i < Math.min(PlayerData.TASKS_PER_DAY, caps.size()); i++) {
            sum += caps.get(i);
        }
        return Math.min(sum, dailyMax);
    }

    private String iconPath(String name, String path) {
        if (ItemPath.isItemsAdderPath(name)) {
            String id = ItemPath.itemsAdderId(name);
            if (id == null) {
                log().warning("Malformed item path '" + Utils.safeForLog(name) + "' at " + path
                    + " - expected ia.<namespace:id> - using PAPER.");
                return null;
            }
            itemsAdderPathConfigured = true;
            return "ia." + id;
        }
        if (!ItemPath.isPluginPath(name)) {
            return null;
        }
        String resolved = ItemPath.pluginPath(name);
        if (resolved == null) {
            log().warning("Malformed item path '" + Utils.safeForLog(name) + "' at " + path
                + " - expected m.<type>.<id> - using PAPER.");
            return null;
        }
        pluginPathConfigured = true;
        return itemPathsUsable ? resolved : null;
    }

    private Material material(String name, String path) {
        if (ItemPath.isUnsupportedPath(name)) {
            log().warning("Unsupported item path '" + Utils.safeForLog(name) + "' at " + path
                + " - only bare Material names, v.<material>, m.<type>.<id> and ia.<namespace:id>"
                + " are supported - using PAPER.");
            return Material.PAPER;
        }
        Material material = ItemPath.material(name);
        if (material == null) {
            log().warning("Unknown material '" + name + "' at " + path + " - using PAPER.");
            return Material.PAPER;
        }
        return material;
    }

    private DayOfWeek parseDay(String name) {
        try {
            return DayOfWeek.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            log().warning("Unknown reset.day '" + name + "' - using MONDAY.");
            return DayOfWeek.MONDAY;
        }
    }

    private String soundKey(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String value = name.trim();
        if (org.bukkit.NamespacedKey.fromString(value.toLowerCase(Locale.ROOT)) == null) {
            log().warning("Invalid sound '" + value + "' - disabling it.");
            return null;
        }
        if (value.indexOf('.') >= 0 || value.indexOf(':') >= 0) {
            return value.toLowerCase(Locale.ROOT);
        }
        try {
            return Sound.valueOf(value.toUpperCase(Locale.ROOT)).getKey().getKey();
        } catch (IllegalArgumentException ignored) {
            return value.toLowerCase(Locale.ROOT);
        }
    }

    public Messages messages() {
        return messages;
    }

    public List<ActivityDef> activities() {
        return new ArrayList<>(activities.values());
    }

    public ActivityDef activity(String id) {
        return activities.get(id);
    }

    public List<String> guaranteed() {
        return guaranteedActivities;
    }

    public String craftActivity(ItemStack crafted) {
        String id = craftActivities.get(crafted.getType());
        if (id != null || craftPaths.isEmpty() || !itemPathsUsable) {
            return id;
        }
        return TLibsItems.match(crafted, craftPaths);
    }

    public Optional<String> stationActivity(String stationId, String recipeId) {
        return stationAction(stationId, recipeId).map(StationActionCredit::activityId);
    }

    public record StationActionCredit(String activityId, int amount) {}

    public Optional<StationActionCredit> stationAction(String stationId, String recipeId) {
        if (stationId == null || stationId.isBlank()) {
            return Optional.empty();
        }
        String station = normalizeStationPart(stationId);
        if (recipeId != null && !recipeId.isBlank()) {
            String key = station + "/" + normalizeStationPart(recipeId);
            String specific = stationActivities.get(key);
            if (specific != null) {
                return Optional.of(new StationActionCredit(specific, stationActionAmounts.getOrDefault(key, 1)));
            }
        }
        return Optional.ofNullable(stationActivities.get(station))
            .map(id -> new StationActionCredit(id, 1));
    }

    public String professionActivity(String professionId) {
        return professionActivity(professionActivities, professionId);
    }

    static String professionActivity(Map<String, String> professions, String professionId) {
        if (professionId == null || professionId.isBlank()) {
            return null;
        }
        return professions.get(normalizeProfessionId(professionId));
    }

    static String normalizeProfessionId(String professionId) {
        return professionId.trim().toLowerCase(Locale.ROOT).replace('_', '-').replace(' ', '-');
    }

    public int afkMinutes() {
        return afkMinutes;
    }

    /** Active minutes a day that earn {@link #dailyPoints()}; 0 when the daily point is off. */
    public int dailyPointMinutes() {
        return dailyPoints == 0 ? 0 : dailyPointMinutes;
    }

    public int dailyPoints() {
        return dailyPoints;
    }

    public Keys currentKeys() {
        LocalDateTime now = LocalDateTime.now();
        return new Keys(Weeks.weekKey(now, resetDay, resetHour), Weeks.dayKey(now.toLocalDate()));
    }

    public record Keys(String week, String day) {
    }

    public DayOfWeek resetDay() {
        return resetDay;
    }

    public int resetHour() {
        return resetHour;
    }

    public List<RewardEntry> rewardPool() {
        return rewardPool(DEFAULT_POOL);
    }

    public List<RewardEntry> rewardPool(String name) {
        return rewardPools.getOrDefault(poolName(name), List.of());
    }

    public int rewardMultiplier() {
        return rewardMultiplier;
    }

    public Map<Integer, RewardEntry> milestoneDrops() {
        return milestoneDrops;
    }

    public Map<String, RewardEntry> dailyRewards() {
        return dailyRewards;
    }

    /** The short name gui.pool-names gives a reward pool for the weekly icon, or null. */
    public String poolDisplayName(String pool) {
        return pool == null ? null : poolDisplayNames.get(poolName(pool));
    }

    private Map<String, String> loadPoolDisplayNames(ConfigurationSection config) {
        ConfigurationSection names = section(config, "gui.pool-names");
        if (names == null) {
            return Map.of();
        }
        Map<String, String> loaded = new LinkedHashMap<>();
        for (String key : keys(names)) {
            String name = names.isString(key) ? names.getString(key) : null;
            if (name != null && !name.isBlank()) {
                loaded.put(poolName(key), name);
            }
        }
        return Map.copyOf(loaded);
    }

    public int barMax() {
        return barMax;
    }

    public int dailyMax() {
        return dailyMax;
    }

    public int nonVoteDailyMax() {
        return nonVoteDailyMax(dailyMax, voteShare);
    }

    static int nonVoteDailyMax(int dailyMax, int voteShare) {
        return (int) ((long) dailyMax * (100 - voteShare) / 100);
    }

    int parseVoteShare(ConfigurationSection config) {
        return clamped(config, "bar.vote-share", 50, 0, 100);
    }

    public List<Integer> milestones() {
        return milestones;
    }

    public int barLength() {
        return barLength;
    }

    public int rerollsPerDay() {
        return rerollsPerDay;
    }

    /** How many of a player's daily tasks are dealt from the tasks their professions qualify them for. */
    public int professionSlots() {
        return professionSlots;
    }

    /** Whether dealt tasks start revealed (and count) unless they have {@code requires-reveal: true}. */
    public boolean autoReveal() {
        return autoReveal;
    }

    public int rerollMaxPoints() {
        return rerollMaxPoints;
    }

    public String goalCompleteSound() {
        return goalCompleteSound;
    }

    public String barCompleteSound() {
        return barCompleteSound;
    }

    public int saveIntervalMinutes() {
        return saveIntervalMinutes;
    }

    public int clickCommandCooldownMillis() {
        return clickCommandCooldownMillis;
    }

    public int clickCommandsPerSecond() {
        return clickCommandsPerSecond;
    }

    public int clickCommandsPerClick() {
        return clickCommandsPerClick;
    }

    public boolean itemPathsUsable() {
        return itemPathsUsable;
    }

    private static List<String> missingItemPathPlugins() {
        List<String> missing = new ArrayList<>();
        for (String name : List.of("TLibs", "MMOItems", "MythicLib")) {
            if (!Bukkit.getPluginManager().isPluginEnabled(name)) {
                missing.add(name);
            }
        }
        return missing;
    }

    /**
     * True when an item plugin was enabled or disabled since the last load, e.g. when Paper
     * breaks a dependency cycle by enabling MMOItems after this plugin.
     */
    public boolean itemPluginsChanged() {
        return itemPathsUsable != missingItemPathPlugins().isEmpty()
            || itemsAdderUsable != Bukkit.getPluginManager().isPluginEnabled("ItemsAdder");
    }

    public boolean itemsAdderUsable() {
        return itemsAdderUsable;
    }

    // Whether a plugin is on; without a running server (unit tests) it counts as on, so nothing warns.
    static boolean pluginEnabled(String name) {
        try {
            return Bukkit.getPluginManager().isPluginEnabled(name);
        } catch (RuntimeException e) {
            return true;
        }
    }

    static String itemPathWarning(boolean configured, boolean usable, String missing) {
        if (!configured || usable) {
            return null;
        }
        return "config.yml uses m.<type>.<id> item paths but " + missing
            + (missing.contains(",") ? " are" : " is") + " not enabled - those icons"
            + " fall back to PAPER, those crafts are never credited, and any reward item on such a path"
            + " hands over nothing and leaves its milestone unclaimed.";
    }

    static String itemsAdderWarning(boolean configured, boolean usable) {
        if (!configured || usable) {
            return null;
        }
        return "config.yml uses ia.<namespace:id> item paths but ItemsAdder is not enabled -"
            + " those icons fall back to PAPER, and any reward item on such a path hands over"
            + " nothing and leaves its milestone unclaimed.";
    }
}
