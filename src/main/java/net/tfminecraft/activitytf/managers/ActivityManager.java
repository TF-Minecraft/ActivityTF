package net.tfminecraft.activitytf.managers;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.permissions.Permissible;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import net.tfminecraft.activitytf.config.ActivityConfiguration;
import net.tfminecraft.activitytf.config.Messages;
import net.tfminecraft.activitytf.gui.ActivityGui;
import net.tfminecraft.activitytf.hooks.ItemsAdderItems;
import net.tfminecraft.activitytf.hooks.TLibsItems;
import net.tfminecraft.activitytf.models.ActivityDef;
import net.tfminecraft.activitytf.models.PlayerData;
import net.tfminecraft.activitytf.models.RecordResult;
import net.tfminecraft.activitytf.models.Recorded;
import net.tfminecraft.activitytf.models.ReturnData;
import net.tfminecraft.activitytf.models.RewardEntry;
import net.tfminecraft.activitytf.store.KeptRewards;
import net.tfminecraft.activitytf.store.KeptRewards.Kept;
import net.tfminecraft.activitytf.store.PlayerStore;
import net.tfminecraft.activitytf.utils.ItemPath;
import net.tfminecraft.activitytf.utils.Utils;
import net.tfminecraft.tlibs.feedback.Arg;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Function;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

public class ActivityManager {

    private static final Pattern SAFE_NAME = Pattern.compile("^[A-Za-z0-9_.]{1,16}$");

    private static final long MINUTE_TICKS = 60L * 20L;

    private static volatile ActivityManager instance;

    private final JavaPlugin plugin;
    private final ActivityConfiguration config;
    private final PlayerStore store;
    private final KeptRewards kept;
    private final ReferralManager referrals;
    private final ReturnManager returns;

    private final Set<String> warnedStoreNotLoaded = new HashSet<>();

    private final Set<String> warnedEmptyPools = new HashSet<>();

    private static String poolPaths(Set<String> pools) {
        return pools.stream().map(name -> name.equals(ActivityConfiguration.DEFAULT_POOL) ? "rewards.pool"
            : "rewards.pools." + name + " (or rewards." + name + ")")
            .collect(Collectors.joining(", "));
    }

    static final Set<String> reportedItemPaths = ConcurrentHashMap.newKeySet();

    static final Set<String> reportedBrokenCommands = ConcurrentHashMap.newKeySet();

    private final Map<UUID, Long> clickCooldowns = new ConcurrentHashMap<>();

    private double clickTokens;
    private long clickTokensAt;
    private boolean clickTokensPrimed;

    private BukkitTask playtime;

    private ActivityManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.config = new ActivityConfiguration(plugin);
        this.store = new PlayerStore(plugin, config);
        this.kept = new KeptRewards(plugin);
        config.onWeekEnd(this::weekEnded);
        this.referrals = new ReferralManager(plugin, this);
        this.returns = new ReturnManager(plugin, this);
    }

    public static ActivityManager getInstance(JavaPlugin plugin) {
        if (instance == null) {
            instance = new ActivityManager(plugin);
        }
        return instance;
    }

    public static ActivityManager getInstance() {
        return instance;
    }

    public static boolean isSafeCommandName(String name) {
        return name != null && SAFE_NAME.matcher(name).matches();
    }

    public static boolean canRunCommand(String command, String name) {
        return command != null && (!command.contains("%player%") || isSafeCommandName(name));
    }

    public void initialize() {
        config.load();
        store.load();
        kept.load(config::parseEarlierRewards);
        // If the server was off across the reset, last week ends here, now that the players are loaded.
        config.rollRewardWeek(config.currentKeys().week());
        store.startAutoSave();
        startPlaytime();
        referrals.initialize();
        returns.initialize();
    }

    private void startPlaytime() {
        if (playtime != null) {
            playtime.cancel();
        }

        playtime = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            Duration afk = afkThreshold(config.afkMinutes());
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (afk != null && player.getIdleDuration().compareTo(afk) >= 0) {
                    continue;
                }
                recordAction(player.getUniqueId(), "playtime", 1);
                recordActiveMinute(player.getUniqueId());
            }
            saveKept();
        }, MINUTE_TICKS, MINUTE_TICKS);
    }

    private void saveKept() {
        if (kept.saveIfDirty() && store.isLoaded()) {
            config.saveHeldLock();
        }
    }

    static Duration afkThreshold(int minutes) {
        return minutes <= 0 ? null : Duration.ofMinutes(minutes);
    }

    public void shutdown() {
        if (playtime != null) {
            playtime.cancel();
            playtime = null;
        }
        saveKept();
        store.shutdown();
        returns.shutdown();
        referrals.shutdown();
        instance = null;
    }

    public ActivityConfiguration getConfiguration() {
        return config;
    }

    public PlayerStore getStore() {
        return store;
    }

    public KeptRewards kept() {
        return kept;
    }

    public ReferralManager referrals() {
        return referrals;
    }

    public ReturnManager returns() {
        return returns;
    }

    public Logger logger() {
        return plugin.getLogger();
    }

    public Recorded recordAction(UUID uuid, String activityId, int amount) {
        return recordPlayed(uuid, activityId, returns.boosted(uuid, activityId, amount)).outcome();
    }

    // Something a player did themselves, unlike what staff add: it also counts for their return week.
    private RecordResult recordPlayed(UUID uuid, String activityId, int amount) {
        if (returns.phase(uuid) != ReturnData.Phase.OPEN) {
            return record(uuid, activityId, amount, true);
        }
        int before = completions(uuid, activityId);
        RecordResult result = record(uuid, activityId, amount, true);
        returns.onProgress(uuid, activityId, result.pointsAwarded(), completions(uuid, activityId) > before);
        return result;
    }

    private int completions(UUID uuid, String activityId) {
        ActivityDef def = config.activity(activityId);
        PlayerData data = def == null ? null : store.rolled(uuid);
        return data == null ? 0 : def.completions(data.count(activityId));
    }

    public RecordResult recordAdmin(UUID uuid, String activityId, int amount, boolean force) {
        return record(uuid, activityId, amount, !force);
    }

    private RecordResult record(UUID uuid, String activityId, int amount, boolean gated) {
        ActivityDef def = config.activity(activityId);
        if (def == null || amount <= 0) {
            return new RecordResult(0, 0, Recorded.UNKNOWN);
        }

        PlayerData data = gated ? dealt(uuid) : store.get(uuid);
        if (gated && data == null && config.autoReveal() && def.requiresReveal()) {
            data = store.get(uuid);
        }
        if (gated && data == null) {
            return new RecordResult(0, 0, Recorded.NOT_A_TASK);
        }
        if (gated && !data.isRevealed(activityId)) {
            if (config.autoReveal() && def.requiresReveal()
                    && (data.tasks().isEmpty() || data.tasks().contains(activityId))) {
                data.addPending(activityId, amount);
                store.markDirty();
                return new RecordResult(0, 0, Recorded.HELD);
            }
            return new RecordResult(0, 0, Recorded.NOT_A_TASK);
        }

        int dailyBefore = data.dailyPoints();
        RecordResult result = gated
            ? data.record(amount, def, config.barMax(), config.dailyMax(), nonVoteMax(), config.milestones())
            : data.recordForced(amount, def, config.barMax(), config.milestones());
        boolean filledToday = gated && dailyBefore < config.dailyMax() && data.dailyPoints() >= config.dailyMax();
        return credited(uuid, data, result, def.display(), filledToday);
    }

    private int nonVoteMax() {
        return config.activity("vote") == null ? config.dailyMax() : config.nonVoteDailyMax();
    }

    /** Counts an active minute towards the day's point for being active, and pays it when it is due. */
    void recordActiveMinute(UUID uuid) {
        int needed = config.dailyPointMinutes();
        if (needed <= 0) {
            return;
        }
        PlayerData data = store.get(uuid);
        store.markDirty();
        if (!data.addActiveMinute(needed)) {
            return;
        }
        RecordResult result = data.creditActive(config.dailyPoints(), config.barMax(), config.dailyMax(),
            nonVoteMax(), config.milestones());
        credited(uuid, data, result, config.messages().part("active-point-source"),
            data.dailyPoints() >= config.dailyMax());
        if (returns.phase(uuid) == ReturnData.Phase.OPEN) {
            returns.onProgress(uuid, "daily-point", result.pointsAwarded(), false);
        }
    }

    public RecordResult recordPoints(UUID uuid, int points) {
        if (points <= 0) {
            return new RecordResult(0, 0, Recorded.UNKNOWN);
        }
        PlayerData data = store.get(uuid);
        return credited(uuid, data, data.creditForced(points, config.barMax(), config.milestones()),
            config.messages().part("points-granted-source"), false);
    }

    private RecordResult credited(UUID uuid, PlayerData data, RecordResult result, String source,
                                  boolean filledToday) {
        store.markDirty();

        if (result.pointsAwarded() <= 0) {
            return result;
        }

        Player player = Bukkit.getPlayer(uuid);
        if (player == null) {
            return result;
        }

        Messages messages = config.messages();
        messages.send(player, "points-earned",
            Arg.trusted("activity", source),
            Arg.text("points", result.pointsAwarded()),
            Arg.text("total", data.points()),
            Arg.text("max", config.barMax()));
        if (data.dailyPoints() == result.pointsAwarded()) {
            messages.send(player, "first-points-today", Arg.text("max", config.dailyMax()));
        }
        if (filledToday) {
            messages.send(player, "daily-max-reached", Arg.text("max", config.dailyMax()),
                Arg.text("zone", Utils.serverZone()));
        }
        playSound(player, config.goalCompleteSound());

        if (result.milestonesReached() > 0) {
            messages.send(player, "reward-ready");
            playSound(player, config.barCompleteSound());
        }
        return result;
    }

    public boolean isTracked(UUID uuid, String activityId) {
        if (config.activity(activityId) == null) {
            return false;
        }
        PlayerData data = dealt(uuid);
        return data != null && data.isRevealed(activityId);
    }

    /**
     * Today's data with the tasks dealt: an online player always has a day dealt (and their tasks follow their
     * professions), an offline player keeps whatever was dealt while they were on.
     */
    private PlayerData dealt(UUID uuid) {
        if (Bukkit.getPlayer(uuid) == null) {
            return store.rolled(uuid);
        }
        return tasks(uuid);
    }

    public PlayerData tasks(UUID uuid) {
        PlayerData data = store.get(uuid);
        if (ensureTasks(data, uuid)) {
            store.markDirty();
        }
        return data;
    }

    private boolean ensureTasks(PlayerData data, UUID uuid) {
        Player player = Bukkit.getPlayer(uuid);
        boolean changed = data.ensureTasks(activityIds(), config.guaranteed(), professionIds(),
            config.professionSlots(), id -> eligible(player, id), player != null, ThreadLocalRandom.current());
        if (!config.autoReveal()) {
            return changed;
        }
        for (String id : data.tasks()) {
            ActivityDef def = config.activity(id);
            if (def != null && !def.requiresReveal()) {
                changed |= data.markRevealed(id);
            }
        }
        return changed;
    }

    /** Whether {@code player} may be dealt the activity: anyone for a task without {@code requires}. */
    boolean eligible(Player player, String id) {
        ActivityDef def = config.activity(id);
        if (def == null) {
            return false;
        }
        if (def.requires().isEmpty()) {
            return true;
        }
        if (player == null) {
            return false;
        }
        for (String permission : def.requires()) {
            if (player.hasPermission(permission)) {
                return true;
            }
        }
        return false;
    }

    private List<String> professionIds() {
        return config.activities().stream().filter(def -> !def.requires().isEmpty()).map(ActivityDef::id).toList();
    }

    /** Points today's non-guaranteed tasks have paid; a reroll is refused once this passes reroll.max-points. */
    public int rerollPaidPoints(PlayerData data) {
        Set<String> guaranteed = new HashSet<>(config.guaranteed());
        int paid = 0;
        for (String id : data.tasks()) {
            ActivityDef def = config.activity(id);
            if (def != null && !guaranteed.contains(id)) {
                paid += def.worth(data.count(id));
            }
        }
        return paid;
    }

    private List<String> activityIds() {
        return config.activities().stream().map(ActivityDef::id).toList();
    }

    public enum Rerolled {
        DONE,
        NONE_LEFT,
        TOO_LATE,
        DISABLED,
        FAILED
    }

    public Rerolled reroll(UUID uuid) {
        int perDay = config.rerollsPerDay();
        if (perDay <= 0) {
            return Rerolled.DISABLED;
        }

        if (storeNeverLoaded("Refusing every reroll")) {
            return Rerolled.FAILED;
        }

        PlayerData data = tasks(uuid);
        if (rerollPaidPoints(data) > config.rerollMaxPoints()) {
            return Rerolled.TOO_LATE;
        }

        if (data.rerolls() >= perDay) {
            return Rerolled.NONE_LEFT;
        }

        Player player = Bukkit.getPlayer(uuid);
        Set<String> guaranteed = new HashSet<>(config.guaranteed());
        Set<String> profession = new HashSet<>(professionIds());
        List<String> pool = activityIds().stream()
            .filter(id -> !guaranteed.contains(id) && eligible(player, id)).collect(Collectors.toList());
        pool.removeAll(data.tasks());
        long keptProfession = data.tasks().stream()
            .filter(id -> profession.contains(id) && (data.count(id) > 0 || data.pending().containsKey(id)))
            .count();
        List<String> candidates = PlayerData.ordered(pool, profession,
            (int) Math.max(0, config.professionSlots() - keptProfession), ThreadLocalRandom.current());
        if (!data.redraw(guaranteed::contains, candidates)) {
            return Rerolled.TOO_LATE;
        }
        ensureTasks(data, uuid);
        store.markDirty();
        return Rerolled.DONE;
    }

    private boolean storeNeverLoaded(String refusing) {
        if (store.isLoaded()) {
            return false;
        }
        if (warnedStoreNotLoaded.add(refusing)) {
            plugin.getLogger().severe(refusing + ": " + PlayerStore.FILE
                + " was never loaded, so nothing done here could be saved.");
        }
        return true;
    }

    public record Reveal(String revealedId, boolean drawChanged) {
    }

    public Reveal reveal(UUID uuid, int slot) {
        PlayerData data = store.get(uuid);
        List<String> before = data.tasks();
        String clicked = slot >= 0 && slot < before.size() ? before.get(slot) : null;

        boolean drawChanged = ensureTasks(data, uuid);
        int index = clicked == null ? slot : data.tasks().indexOf(clicked);

        boolean revealed = index >= 0 && index < data.tasks().size()
            && config.activity(data.tasks().get(index)) != null
            && data.reveal(index);

        if (drawChanged || revealed) {
            store.markDirty();
        }
        String revealedId = revealed ? data.tasks().get(index) : null;
        if (revealedId != null) {
            int held = data.takePending(revealedId);
            if (held > 0) {
                recordPlayed(uuid, revealedId, held);
            }
        }
        return new Reveal(revealedId, drawChanged);
    }

    public int claim(Player player) {
        Messages messages = config.messages();

        if (storeNeverLoaded("Refusing every reward claim")) {
            messages.send(player, "reward-failed");
            return 0;
        }

        // Rolls the week first, so what was left of the last one is already kept.
        PlayerData data = store.get(player.getUniqueId());
        KeptClaim earlier = claimKept(player);
        return earlier.stopped() ? earlier.paid() : earlier.paid() + claimThisWeek(player, data);
    }

    /** Keeps what players reached and did not claim in the week that just ended. */
    private boolean weekEnded(String week, YamlConfiguration rewards, ActivityConfiguration.RewardTable table) {
        if (!store.isLoaded()) {
            // Nobody's points are known. The week ends at the first start that can read them.
            return false;
        }
        Map<UUID, List<Integer>> due = new LinkedHashMap<>();
        store.all().forEach((uuid, data) -> {
            List<Integer> left = PlayerData.due(data.points(), data.claimedPoints(), table.milestones());
            if (data.weekKey().equals(week) && !left.isEmpty()) {
                due.put(uuid, left);
            }
        });
        if (kept.keep(week, rewards, table, due)) {
            plugin.getLogger().info("The activity week of " + week + " is over: kept "
                + due.values().stream().mapToInt(List::size).sum() + " unclaimed rewards for " + due.size()
                + " players.");
        }
        return kept.saved();
    }

    private record KeptClaim(int paid, boolean stopped) {
    }

    /**
     * Hands over the rewards kept from earlier weeks, one by one. Stops at the first that has no room or fails, so
     * nothing else is paid by that click; a reward that is not configured only holds up itself.
     */
    private KeptClaim claimKept(Player player) {
        Messages messages = config.messages();
        UUID uuid = player.getUniqueId();
        int paid = 0;
        for (Kept one : kept.of(uuid)) {
            ActivityConfiguration.RewardTable table = kept.table(one);
            List<Integer> milestone = List.of(one.milestone());
            Map<String, List<RewardEntry>> pools = new HashMap<>();
            for (String pool : neededPools(milestone, table.drops())) {
                pools.put(pool, runnableEntries(table.pools().getOrDefault(pool, List.of()), player.getName()));
            }
            if (pools.values().stream().anyMatch(List::isEmpty)) {
                messages.send(player, "reward-unconfigured");
                continue;
            }
            String refused = referrals.getConfiguration().ignoredWorld(player.getWorld().getName())
                ? "return.wrong-world"
                : ReturnManager.freeSlots(player) < slots(one.milestone(), table, pools) ? "return.no-room"
                : !kept.take(uuid, one) ? "reward-failed" : null;
            if (refused != null) {
                messages.send(player, refused);
                return new KeptClaim(paid, true);
            }
            Payout payout = payMilestones(milestone, table.drops(), table.multiplier(), table.multiplierPools(),
                pools::get, ActivityManager::draw, payer(player),
                Utils.safeForLog(player.getName()) + "/" + uuid, plugin.getLogger());
            plugin.getLogger().info("ACTIVITY-AUDIT sender=" + Utils.quotedForLog(player.getName()) + " uuid=" + uuid
                + " action=claim-kept week=" + one.rewards() + " milestone=" + one.milestone() + " result="
                + (payout.failed() ? payout.paid() == 0 ? "failed" : "part-paid" : "paid"));
            if (payout.paid() == 0) {
                kept.putBack(uuid, one);
            }
            paid += payout.paid();
            if (payout.failed()) {
                messages.send(player, "reward-failed");
                return new KeptClaim(paid, true);
            }
        }
        if (paid > 0) {
            playSound(player, config.barCompleteSound());
        }
        return new KeptClaim(paid, false);
    }

    // Room for the largest reward, so a full inventory is refused before anything is drawn.
    private int slots(int milestone, ActivityConfiguration.RewardTable table, Map<String, List<RewardEntry>> pools) {
        RewardEntry fixed = table.drops().get(milestone);
        String pool = poolOf(fixed);
        if (pool == null) {
            // One payout of a multiplied amount, so its stacks fill up; a pool is drawn that many times instead.
            return requiredSlots(fixed, table.multiplier());
        }
        int draws = table.multiplierPools().contains(pool) ? table.multiplier() : 1;
        return draws * pools.get(pool).stream().mapToInt(this::requiredSlots).max().orElse(0);
    }

    private SpinPayer payer(Player player) {
        return (milestone, drawn, itemMultiplier) -> {
            if (!dispatchRewards(player, drawn, "milestone " + milestone, itemMultiplier)) {
                return false;
            }
            config.messages().sendPaid(player, "reward-claimed", Arg.trusted("reward", drawn.display()));
            return true;
        };
    }

    private int claimThisWeek(Player player, PlayerData data) {
        Messages messages = config.messages();
        List<Integer> due = PlayerData.due(data.points(), data.claimedPoints(), config.milestones());
        if (due.isEmpty()) {
            return 0;
        }

        Map<Integer, RewardEntry> drops = config.milestoneDrops();
        Set<String> needed = neededPools(due, drops);
        boolean needsPool = !needed.isEmpty();

        Set<String> empty = needed.stream().filter(name -> config.rewardPool(name).isEmpty())
            .collect(Collectors.toCollection(LinkedHashSet::new));
        if (!empty.isEmpty()) {
            if (warnedEmptyPools.add(String.join(", ", empty))) {
                plugin.getLogger().warning("Handed nothing to " + player.getUniqueId()
                    + ": " + poolPaths(empty) + " has no usable entry, so the milestone stays claimable.");
            }
            messages.send(player, "reward-unconfigured");
            return 0;
        }

        Map<String, List<RewardEntry>> snapshot = new HashMap<>();
        for (String name : needed) {
            snapshot.put(name, runnableEntries(config.rewardPool(name), player.getName()));
        }
        Function<String, List<RewardEntry>> pools = name -> snapshot.getOrDefault(name, List.of());
        if (needsPool && needed.stream().anyMatch(name -> pools.apply(name).isEmpty())) {
            plugin.getLogger().warning("No reward command could be run for '"
                + Utils.safeForLog(player.getName()) + "': the name cannot be safely pasted into a console"
                + " command. Use %uuid%-based reward commands to support Bedrock/unsafe names.");
            messages.send(player, "reward-failed");
            return 0;
        }

        int claimedBefore = data.claimedPoints();
        int claimedAfter = Collections.max(due);
        data.setClaimedPoints(claimedAfter);
        store.markDirty();

        if (!store.saveNow()) {
            data.setClaimedPoints(claimedBefore);
            store.markDirty();
            plugin.getLogger().severe("Handed nothing to " + player.getUniqueId() + ": claimed-points could"
                + " not be saved before the rewards ran (would have gone " + claimedBefore + " -> "
                + claimedAfter + "), so nothing was dispatched.");
            messages.send(player, "reward-failed");
            return 0;
        }

        Payout payout = payMilestones(due, drops, config.rewardMultiplier(), config.multiplierPools(),
            pools, ActivityManager::draw, payer(player),
            Utils.safeForLog(player.getName()) + "/" + player.getUniqueId(), plugin.getLogger());
        int paid = payout.paid();
        boolean spinFailed = payout.failed();

        if (paid < due.size()) {
            int rolledBack = rollbackClaimedPoints(claimedBefore, paid, due);
            data.setClaimedPoints(rolledBack);
            store.markDirty();
            if (rolledBack == claimedBefore) {
                store.saveSoon();
                plugin.getLogger().warning("Reward payout for " + player.getUniqueId() + " paid none of the"
                    + " milestones " + due + ": claimed-points is back at " + claimedBefore + " in memory but"
                    + " still " + claimedAfter + " on disk until the queued save lands.");
            } else if (!store.saveNow()) {
                plugin.getLogger().severe("Reward payout for " + player.getUniqueId() + " is out of sync:"
                    + " paid " + paid + " of the milestones " + due + ", claimed-points is " + rolledBack
                    + " in memory but " + claimedAfter + " on disk. Repair " + PlayerStore.FILE + " by hand.");
            }
            messages.send(player, "reward-failed");
            return paid;
        }

        if (spinFailed) {
            messages.send(player, "reward-failed");
            return paid;
        }

        playSound(player, config.barCompleteSound());
        return paid;
    }

    record Payout(int paid, boolean failed) {}

    @FunctionalInterface
    interface SpinPayer {
        boolean pay(int milestone, RewardEntry entry, int multiplier);
    }

    static Payout payMilestones(List<Integer> due, Map<Integer, RewardEntry> drops, int multiplier,
                                Set<String> multiplierPools,
                                Function<String, List<RewardEntry>> pools,
                                Function<List<RewardEntry>, RewardEntry> draw,
                                SpinPayer pay, String who, Logger logger) {
        int paid = 0;
        for (int milestone : due) {
            int itemMultiplier = poolOf(drops.get(milestone)) == null ? multiplier : 1;
            List<RewardEntry> spins = rewardFor(milestone, drops, multiplier, multiplierPools, pools, draw);
            int spun = 0;
            for (RewardEntry drawn : spins) {
                if (drawn != null && pay.pay(milestone, drawn, itemMultiplier)) {
                    spun++;
                }
            }
            if (spun == 0) {
                return new Payout(paid, true);
            }
            paid++;
            if (spun < spins.size()) {
                int owed = spins.size() - spun;
                logger.severe("Milestone " + milestone + " paid " + spun + " of " + spins.size() + " spins for "
                    + who + "; it stays claimed, so " + owed + (owed == 1 ? " spin is" : " spins are")
                    + " owed - see the 'milestone " + milestone + "' lines above for what failed.");
                return new Payout(paid, true);
            }
        }
        return new Payout(paid, false);
    }

    public static boolean needsPool(List<Integer> milestones, Map<Integer, RewardEntry> drops) {
        return !neededPools(milestones, drops).isEmpty();
    }

    public static Set<String> neededPools(List<Integer> milestones, Map<Integer, RewardEntry> drops) {
        Set<String> pools = new LinkedHashSet<>();
        for (int milestone : milestones) {
            String pool = poolOf(drops.get(milestone));
            if (pool != null) {
                pools.add(pool);
            }
        }
        return pools;
    }

    private static String poolOf(RewardEntry drop) {
        return drop == null ? ActivityConfiguration.DEFAULT_POOL : ActivityConfiguration.referencedPool(drop);
    }

    static List<RewardEntry> rewardFor(int milestone, Map<Integer, RewardEntry> drops, int multiplier,
                                Set<String> multiplierPools,
                                       Function<String, List<RewardEntry>> pools,
                                       Function<List<RewardEntry>, RewardEntry> draw) {
        RewardEntry fixed = drops.get(milestone);
        String pool = poolOf(fixed);
        if (pool == null) {
            return List.of(withPaidAmount(fixed, multiplier));
        }
        List<RewardEntry> entries = pools.apply(pool);
        List<RewardEntry> spins = new ArrayList<>();
        int spinCount = multiplierPools.contains(pool) ? multiplier : 1;
        for (int spin = 0; spin < spinCount; spin++) {
            spins.add(draw.apply(entries));
        }
        return spins;
    }

    static RewardEntry withPaidAmount(RewardEntry fixed, int multiplier) {
        return new RewardEntry(fixed.weight(), "#50d990x" + fixed.items().get(0).amount() * multiplier
            + " #b8906e" + fixed.display(), fixed.commands(), fixed.items());
    }

    public boolean claimDailyReward(Player player) {
        return claimDailyReward(player, path -> usable(resolveRewardItem(path)),
            (reward, multiplier) -> dispatchRewards(player, reward, "daily reward", multiplier));
    }

    boolean claimDailyReward(Player player, Predicate<String> resolvable,
                             BiPredicate<RewardEntry, Integer> pay) {
        PlayerData data = tasks(player.getUniqueId());
        if (data.dailyRewardClaimed() || !data.allRevealed()) {
            return false;
        }
        RewardEntry reward = dailyRewardFor(config.dailyRewards(), player);
        if (reward == null) {
            return false;
        }

        Messages messages = config.messages();
        String fromPool = ActivityConfiguration.referencedPool(reward);
        if (fromPool != null) {
            List<RewardEntry> pool = config.rewardPool(fromPool);
            if (pool.isEmpty()) {
                if (warnedEmptyPools.add(fromPool)) {
                    plugin.getLogger().warning("Handed nothing to " + player.getUniqueId()
                        + ": " + poolPaths(Set.of(fromPool)) + " has no usable entry, so the daily reward"
                        + " stays unclaimed.");
                }
                messages.send(player, "reward-unconfigured");
                return false;
            }
            reward = draw(runnableEntries(pool, player.getName()));
            if (reward == null) {
                plugin.getLogger().warning("No daily reward command could be run for '"
                    + Utils.safeForLog(player.getName()) + "': the name cannot be safely pasted into a console"
                    + " command. Use %uuid%-based reward commands to support Bedrock/unsafe names.");
                messages.send(player, "reward-failed");
                return false;
            }
        }

        boolean resolved = !reward.commands().isEmpty();
        for (RewardEntry.Item item : reward.items()) {
            try {
                resolved |= resolvable.test(item.path());
            } catch (Throwable t) {
            }
        }
        if (!resolved) {
            for (RewardEntry.Item item : reward.items()) {
                if (reportedItemPaths.add(item.path())) {
                    plugin.getLogger().warning("Daily reward item '" + Utils.safeForLog(item.path())
                        + "' could not be resolved for " + player.getUniqueId() + " - nothing was handed"
                        + " over; it is retried on the next /activity open.");
                }
            }
            messages.send(player, "reward-failed");
            return false;
        }

        if (storeNeverLoaded("Refusing every daily reward")) {
            messages.send(player, "reward-failed");
            return false;
        }

        data.setDailyRewardClaimed(true);
        store.markDirty();
        if (!store.saveNow()) {
            data.setDailyRewardClaimed(false);
            store.markDirty();
            plugin.getLogger().severe("Handed nothing to " + player.getUniqueId() + ": the daily reward could"
                + " not be saved as claimed before it was paid, so nothing was handed over.");
            messages.send(player, "reward-failed");
            return false;
        }

        int multiplier = fromPool != null ? 1 : config.rewardMultiplier();
        RewardEntry paid = fromPool != null ? reward : withPaidAmount(reward, multiplier);
        if (!pay.test(paid, multiplier)) {
            data.setDailyRewardClaimed(false);
            store.markDirty();
            store.saveSoon();
            plugin.getLogger().warning("Daily reward for " + player.getUniqueId() + " handed nothing over:"
                + " it is unclaimed again in memory, and on disk once the queued save lands.");
            messages.send(player, "reward-failed");
            return false;
        }

        messages.sendPaid(player, "daily-reward-claimed", Arg.trusted("reward", paid.display()));
        playSound(player, config.barCompleteSound());
        return true;
    }

    static RewardEntry dailyRewardFor(Map<String, RewardEntry> groups, Permissible player) {
        for (Map.Entry<String, RewardEntry> group : groups.entrySet()) {
            String node = "group." + group.getKey();
            if (player.isPermissionSet(node) && player.hasPermission(node)) {
                return group.getValue();
            }
        }
        return null;
    }

    static RewardEntry draw(List<RewardEntry> pool) {
        int total = RewardEntry.totalWeight(pool);
        if (total <= 0) {
            return null;
        }
        return RewardEntry.pick(pool, ThreadLocalRandom.current().nextInt(total));
    }

    static int rollbackClaimedPoints(int claimedBefore, int paid, List<Integer> due) {
        int cap = Math.min(paid, due.size());
        return cap <= 0 ? claimedBefore : Collections.max(due.subList(0, cap));
    }

    static List<RewardEntry> runnableEntries(List<RewardEntry> pool, String name) {
        List<RewardEntry> runnable = new ArrayList<>();
        for (RewardEntry entry : pool) {
            if (!entry.items().isEmpty()) {
                runnable.add(entry);
                continue;
            }
            for (String command : entry.commands()) {
                if (canRunCommand(command, name)) {
                    runnable.add(entry);
                    break;
                }
            }
        }
        return runnable;
    }

    boolean dispatchRewards(Player player, RewardEntry entry, String at, int multiplier) {
        return dispatchRewards(
            () -> giveItems(player, entry, multiplier, at,
                this::resolveRewardItem, plugin.getLogger()),
            () -> dispatchCommands(player, entry.commands(), "reward", plugin.getLogger(), CONSOLE));
    }

    boolean dispatchReturnRewards(Player player, RewardEntry entry, String at) {
        return dispatchRewards(
            () -> giveItems(player, entry, 1, at,
                this::resolveRewardItem, plugin.getLogger()),
            () -> dispatchCommands(player, entry.commands(), "reward", plugin.getLogger(), CONSOLE, true));
    }

    int requiredSlots(RewardEntry entry) {
        return requiredSlots(entry, 1);
    }

    private int requiredSlots(RewardEntry entry, int multiplier) {
        int slots = 0;
        for (RewardEntry.Item item : entry.items()) {
            ItemStack stack = resolveRewardItem(item.path());
            int max = usable(stack) ? Math.max(1, stack.getMaxStackSize()) : 64;
            slots += (item.amount() * multiplier + max - 1) / max;
        }
        return slots;
    }

    static boolean dispatchRewards(BooleanSupplier items, BooleanSupplier commands) {
        boolean gaveItems = items.getAsBoolean();
        boolean ranCommands = commands.getAsBoolean();
        return gaveItems || ranCommands;
    }

    private ItemStack resolveRewardItem(String path) {
        return resolveRewardItem(path, config.itemPathsUsable(), config.itemsAdderUsable(),
            p -> TLibsItems.item(p), id -> ItemsAdderItems.item(id));
    }

    public static ItemStack resolveRewardItem(String path, boolean tlibs, boolean ia,
                                       Function<String, ItemStack> tlibsItems,
                                       Function<String, ItemStack> iaItems) {
        if (ItemPath.isPluginPath(path) || ItemPath.isCookingPath(path)) {
            return tlibs ? tlibsItems.apply(path) : null;
        }
        if (ItemPath.isItemsAdderPath(path)) {
            String id = ItemPath.itemsAdderId(path);
            return id != null && ia ? iaItems.apply(id) : null;
        }
        Material material = ItemPath.material(path);
        return material == null ? null : new ItemStack(material);
    }

    public static boolean usable(ItemStack stack) {
        return stack != null && stack.getType() != Material.AIR && isItem(stack);
    }

    static boolean isItem(ItemStack stack) {
        try {
            return stack.getType().isItem();
        } catch (Throwable t) {
            return true;
        }
    }

    static boolean giveItems(Player player, RewardEntry entry, int multiplier, String at,
                             Function<String, ItemStack> resolver, Logger logger) {
        boolean gaveAny = false;
        boolean insertedAny = false;
        boolean missedAny = false;
        for (RewardEntry.Item item : entry.items()) {
            int total = item.amount() * multiplier;
            try {
                ItemStack stack = resolver.apply(item.path());
                if (!usable(stack)) {
                    missedAny = true;
                    if (reportedItemPaths.add(item.path())) {
                        logger.warning("Reward item '" + Utils.safeForLog(item.path()) + "' (x" + total
                            + ", " + at + ") could not be resolved for "
                            + player.getUniqueId() + " - nothing was handed over for it.");
                    }
                    continue;
                }
                int max = Math.max(1, stack.getMaxStackSize());
                for (int left = total; left > 0; left -= max) {
                    ItemStack chunk = stack.clone();
                    chunk.setAmount(Math.min(left, max));
                    gaveAny = true;
                    Map<Integer, ItemStack> leftovers = player.getInventory().addItem(chunk);
                    insertedAny = true;
                    for (ItemStack leftover : leftovers.values()) {
                        player.getWorld().dropItemNaturally(player.getLocation(), leftover, drop -> {
                            drop.setOwner(player.getUniqueId());
                            drop.setThrower(player.getUniqueId());
                        });
                    }
                }
            } catch (Throwable t) {
                missedAny = true;
                logger.severe("Reward item '" + Utils.safeForLog(item.path()) + "' (x" + total
                    + ", " + at + ") threw for " + player.getUniqueId() + ": " + t);
            }
        }

        if (insertedAny && missedAny) {
            logger.warning("Only part of reward '" + Utils.safeForLog(entry.display()) + "' reached "
                + player.getUniqueId() + " at " + at + " - it stays claimed,"
                + " so hand the rest over by hand.");
        }
        if (gaveAny) {
            try {
                player.updateInventory();
            } catch (Throwable t) {
                logger.warning("Could not resync the inventory of " + player.getUniqueId()
                    + " after reward '" + Utils.safeForLog(entry.display()) + "' at " + at
                    + ": " + t);
            }
        }
        return gaveAny;
    }

    private static final Predicate<String> CONSOLE =
        command -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);

    static boolean dispatchCommands(Player player, List<String> commands, String what, Logger logger,
                                    Predicate<String> console) {
        return dispatchCommands(player, commands, what, logger, console, false);
    }

    static boolean dispatchCommands(Player player, List<String> commands, String what, Logger logger,
                                    Predicate<String> console, boolean requireAccepted) {
        String name = player.getName();
        String uuid = player.getUniqueId().toString();
        boolean ranAny = false;

        for (String command : commands) {
            if (!canRunCommand(command, name)) {
                logger.warning("Skipping " + what + " command '" + Utils.safeForLog(String.valueOf(command))
                    + "' for '" + Utils.safeForLog(name) + "': the name is not one that can be safely pasted"
                    + " into a console command.");
                continue;
            }

            try {
                boolean accepted = console.test(command.replace("%player%", name).replace("%uuid%", uuid));
                if (!accepted && reportOnce(what, command)) {
                    logger.warning("The " + what + " command '" + Utils.safeForLog(String.valueOf(command))
                        + "' was refused by the console - it is probably unknown on this server. Not"
                        + " reported again until /activity reload.");
                }
                if (accepted || !requireAccepted) {
                    ranAny = true;
                }
            } catch (Throwable t) {
                if (reportOnce(what + "-threw", command)) {
                    logger.severe("A " + what + " command '" + Utils.safeForLog(String.valueOf(command))
                        + "' threw for " + Utils.safeForLog(name) + ": " + t + ". Not reported again until"
                        + " /activity reload.");
                }
            }
        }

        return ranAny;
    }

    private static boolean reportOnce(String what, String command) {
        return reportedBrokenCommands.add(what + "|" + command);
    }

    public boolean runClickCommands(Player player, int slot) {
        PlayerData data = tasks(player.getUniqueId());
        List<String> drawn = data.tasks();
        if (slot < 0 || slot >= drawn.size()) {
            return false;
        }

        String id = drawn.get(slot);
        ActivityDef def = config.activity(id);
        if (def == null || !data.isRevealed(id)) {
            return false;
        }

        List<String> commands = runnableClickCommands(def, player.getName(), config.clickCommandsPerClick(),
            plugin.getLogger());
        if (commands.isEmpty()) {
            return false;
        }

        long now = System.nanoTime();
        if (!clickBudget(now, config.clickCommandsPerSecond(), false)) {
            return false;
        }
        if (!clickCooldownPassed(player.getUniqueId(), now,
            config.clickCommandCooldownMillis() * 1_000_000L)) {
            return false;
        }
        clickBudget(now, config.clickCommandsPerSecond(), commands.size(), true);

        return schedule(() -> runClickCommandsNow(player, commands, id, CONSOLE));
    }

    void runClickCommandsNow(Player player, List<String> commands, String id, Predicate<String> console) {
        InventoryView open = player.getOpenInventory();
        if (open != null && open.getTopInventory().getHolder(false) instanceof ActivityGui.Marker) {
            player.closeInventory();
        }

        Logger logger = plugin.getLogger();
        String name = player.getName();
        UUID uuid = player.getUniqueId();

        dispatchCommands(player, commands, "click", logger, command -> {
            String result = "threw";
            try {
                boolean ran = console.test(command);
                result = ran ? "done" : "refused";
                return ran;
            } finally {
                logger.info("ACTIVITY-AUDIT sender=" + Utils.quotedForLog(name) + " uuid=" + uuid
                    + " action=click-command activity=" + Utils.quotedForLog(id)
                    + " command=" + Utils.quotedForLog(command) + " result=" + result);
            }
        });
    }

    static List<String> runnableClickCommands(ActivityDef def, String name, int max, Logger logger) {
        List<String> runnable = new ArrayList<>();
        for (String command : def.clickCommands()) {
            if (!canRunCommand(command, name)) {
                continue;
            }
            if (runnable.size() == max) {
                if (reportOnce("click-cap", def.id())) {
                    logger.warning("Activity '" + Utils.safeForLog(def.id()) + "' lists more than " + max
                        + " click-commands - only the first " + max + " are run (see"
                        + " click-commands-per-click). Not reported again until /activity reload.");
                }
                break;
            }
            runnable.add(command);
        }
        return runnable;
    }

    private boolean schedule(Runnable work) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, work);
            return true;
        } catch (Throwable t) {
            plugin.getLogger().warning("Could not schedule an activity click's commands: " + t);
            return false;
        }
    }

    boolean clickBudget(long now, int perSecond, boolean take) {
        return clickBudget(now, perSecond, 1, take);
    }

    boolean clickBudget(long now, int perSecond, int cost, boolean take) {
        if (!clickTokensPrimed) {
            clickTokensPrimed = true;
            clickTokensAt = now;
            clickTokens = perSecond;
        }
        clickTokens = Math.min(perSecond, clickTokens + (now - clickTokensAt) / 1e9 * perSecond);
        clickTokensAt = now;
        if (clickTokens < 1) {
            return false;
        }
        if (take) {
            clickTokens -= cost;
        }
        return true;
    }

    boolean clickCooldownPassed(UUID uuid, long now, long intervalNanos) {
        Long last = clickCooldowns.get(uuid);
        if (last != null && now - last < intervalNanos) {
            return false;
        }
        clickCooldowns.put(uuid, now);
        return true;
    }

    public void forgetClickCooldown(UUID uuid) {
        clickCooldowns.remove(uuid);
    }

    int clickCooldownEntries() {
        return clickCooldowns.size();
    }

    public void onJoin(Player player) {
        PlayerData data = tasks(player.getUniqueId());
        int waiting = kept.count(player.getUniqueId());
        if (waiting > 0) {
            config.messages().send(player, "kept-rewards", Arg.text("count", waiting));
        } else if (data.claimable(config.milestones()) > 0) {
            config.messages().send(player, "reward-ready");
        }
    }

    public void reload() {
        config.load();
        warnedEmptyPools.clear();
        reportedItemPaths.clear();
        ItemsAdderItems.reset();
        TLibsItems.reset();
        reportedBrokenCommands.clear();
        referrals.reload();
        returns.reload();
    }

    private void playSound(Player player, String soundKey) {
        if (soundKey != null) {
            player.playSound(player.getLocation(), soundKey, 1.0f, 1.0f);
        }
    }
}
