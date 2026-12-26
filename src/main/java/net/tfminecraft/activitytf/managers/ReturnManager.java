package net.tfminecraft.activitytf.managers;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import net.tfminecraft.activitytf.config.Messages;
import net.tfminecraft.activitytf.config.ReturnConfiguration;
import net.tfminecraft.activitytf.config.ReturnConfiguration.Goal;
import net.tfminecraft.activitytf.config.ReturnConfiguration.Reward;
import net.tfminecraft.activitytf.models.ReferralData;
import net.tfminecraft.activitytf.models.ReturnData;
import net.tfminecraft.activitytf.models.ReturnData.Phase;
import net.tfminecraft.activitytf.models.ReturnGoal;
import net.tfminecraft.activitytf.models.RewardEntry;
import net.tfminecraft.activitytf.store.ReturnStore;
import net.tfminecraft.activitytf.utils.Utils;
import net.tfminecraft.tlibs.feedback.Arg;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The return week. A player who was away long enough is offered it when they join; it starts when they click it or
 * have been active for a while. During the week daily tasks progress faster and goals pay rewards.
 */
public class ReturnManager {

    private static final long MINUTE_TICKS = 60L * 20L;
    private static final long REMIND_TICKS = 5L * 20L;
    private static final long REMIND_MILLIS = 5000L;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("d MMMM HH:mm", Locale.ENGLISH);

    public enum Claim {
        CLAIMED,
        NOTHING,
        WRONG_WORLD,
        NO_ROOM,
        UNCONFIGURED,
        FAILED
    }

    private final JavaPlugin plugin;
    private final ActivityManager activity;
    private final ReturnConfiguration config;
    private final ReturnStore store;

    // Who still has to be told about their return week, by join time.
    private final Map<UUID, Long> reminders = new ConcurrentHashMap<>();

    private final List<BukkitTask> timers = new ArrayList<>();

    ReturnManager(JavaPlugin plugin, ActivityManager activity) {
        this.plugin = plugin;
        this.activity = activity;
        this.config = new ReturnConfiguration(plugin, activity.getConfiguration());
        this.store = new ReturnStore(plugin);
    }

    /** Loads after the referrals, whose playtime is the first history. */
    void initialize() {
        reload();
        repeat(this::tick, MINUTE_TICKS);
        repeat(this::remind, REMIND_TICKS);
        repeat(() -> {
            if (ready() && store.isDirty()) {
                store.saveSoon(now());
            }
        }, activity.getConfiguration().saveIntervalMinutes() * MINUTE_TICKS);
    }

    private void repeat(Runnable work, long ticks) {
        timers.add(plugin.getServer().getScheduler().runTaskTimer(plugin, work, ticks, ticks));
    }

    void reload() {
        config.load();
        if (!config.enabled()) {
            store.close(now());
            reminders.clear();
            return;
        }
        if (!store.isLoaded()) {
            store.load(now());
        }
        // Copied while the referral season still has it: a new season starts counting from zero.
        if (store.isLoaded()) {
            activity.referrals().getStore().all().forEach((uuid, played) -> {
                if (store.peek(uuid) == null) {
                    store.put(uuid, history(played));
                }
            });
        }
    }

    void shutdown() {
        timers.forEach(BukkitTask::cancel);
        timers.clear();
        store.close(now());
    }

    public ReturnConfiguration getConfiguration() {
        return config;
    }

    public ReturnStore getStore() {
        return store;
    }

    private boolean ready() {
        return config.enabled() && store.isLoaded();
    }

    private long now() {
        return activity.referrals().millis();
    }

    private String today() {
        return activity.referrals().now().toLocalDate().toString();
    }

    private Messages messages() {
        return activity.getConfiguration().messages();
    }

    private static ReturnData history(ReferralData played) {
        return new ReturnData(played.firstSeen(), played.lastSeen(), played.minutes());
    }

    /** The account's return week state, or null while return weeks are off or nothing is known. */
    public ReturnData data(UUID uuid) {
        return ready() ? store.peek(uuid) : null;
    }

    public Phase phase(UUID uuid) {
        ReturnData data = data(uuid);
        return data == null ? Phase.NONE : data.phase(now(), config.claimMillis());
    }

    // ---- joining -----------------------------------------------------------------------------

    /** Must run before the referrals note the join, which overwrites when they saw the account last. */
    public void onJoin(Player player) {
        if (!ready()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        long now = now();
        ReturnData data = store.peek(uuid);
        if (data == null) {
            // Not seen since playtime is counted: the server still knows when they first and last played.
            data = new ReturnData(player.getFirstPlayed() > 0 ? player.getFirstPlayed() : now,
                player.getLastPlayed(), 0);
            store.put(uuid, data);
        }
        // The server also knows about sessions from while return weeks were off, and when a session ended.
        data.seen(Math.max(data.lastSeen(), player.getLastPlayed()));
        if (data.phase(now, config.claimMillis()) == Phase.NONE && returning(data, now)) {
            data.offer(now);
            audit(player, "action=offer away-days=" + (now - data.lastSeen()) / 86_400_000L);
        }
        data.seen(now);
        store.markDirty();
        reminders.put(uuid, now);
    }

    private boolean returning(ReturnData data, long now) {
        return data.lastSeen() > 0 && now - data.lastSeen() >= config.awayMillis()
            && (data.startedAt() == 0 || now - data.startedAt() >= config.everyMillis())
            && config.playedEnough(data.firstSeen(), data.activeMinutes());
    }

    public void onQuit(UUID uuid) {
        reminders.remove(uuid);
        ReturnData data = data(uuid);
        if (data != null) {
            data.seen(now());
            store.markDirty();
        }
    }

    // A few seconds after joining and only once they play a character, so it is not lost among the join messages.
    void remind() {
        long now = now();
        reminders.forEach((uuid, joined) -> {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || now - joined < REMIND_MILLIS || inMenuWorld(player)) {
                return;
            }
            reminders.remove(uuid);
            tell(player);
        });
    }

    private void tell(Player player) {
        ReturnData data = data(player.getUniqueId());
        int claimable = claimable(data).size();
        switch (phase(player.getUniqueId())) {
            case OFFERED -> messages().send(player, "return.offer", Arg.text("days", config.windowDays()),
                Arg.text("times", config.multiplier()),
                Arg.text("minutes", Math.max(1, config.startAfterMinutes() - data.minutes())));
            case OPEN -> {
                messages().send(player, "return.running", Arg.text("left", left(data)),
                    Arg.text("count", reached(data).size()), Arg.text("target", config.goals().size()));
                if (claimable > 0) {
                    messages().send(player, "return.ready");
                }
            }
            case CLAIMING -> {
                if (claimable > 0) {
                    messages().send(player, "return.over", Arg.text("until", time(claimableUntil(data))));
                }
            }
            case NONE -> { }
        }
    }

    private boolean inMenuWorld(Player player) {
        return activity.referrals().getConfiguration().ignoredWorld(player.getWorld().getName());
    }

    /** "3d 4h" until the week ends. */
    public String left(ReturnData data) {
        long hours = Math.max(0, data.endsAt() - now()) / 3_600_000L;
        return hours >= 24 ? hours / 24 + "d " + hours % 24 + "h" : hours + "h";
    }

    public long claimableUntil(ReturnData data) {
        return data.endsAt() + config.claimMillis();
    }

    public static String time(long millis) {
        return TIME.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())) + " "
            + Utils.serverZone(millis);
    }

    // ---- progress ----------------------------------------------------------------------------

    void tick() {
        if (!ready()) {
            return;
        }
        long now = now();
        for (Player player : Bukkit.getOnlinePlayers()) {
            ReturnData data = store.peek(player.getUniqueId());
            if (data == null) {
                continue;
            }
            data.seen(now);
            store.markDirty();
            if (!activity.referrals().active(player, now)) {
                continue;
            }
            Phase phase = phase(player.getUniqueId());
            Set<ReturnGoal> before = reached(data);
            data.addMinute(phase == Phase.OFFERED || phase == Phase.OPEN, today(), config.dayMinutes());
            if (phase == Phase.OFFERED && data.minutes() >= config.startAfterMinutes()) {
                start(player);
            } else if (phase == Phase.OPEN) {
                tellReached(player, data, before);
            }
        }
    }

    /** Starts an offered week; false when there is no offer. */
    public boolean start(Player player) {
        if (phase(player.getUniqueId()) != Phase.OFFERED) {
            return false;
        }
        ReturnData data = data(player.getUniqueId());
        data.start(now(), config.windowMillis(), today(), config.dayMinutes());
        store.markDirty();
        store.saveSoon(now());
        audit(player, "action=start");
        messages().send(player, "return.started", Arg.text("until", time(data.endsAt())),
            Arg.text("times", config.multiplier()));
        tellReached(player, data, EnumSet.noneOf(ReturnGoal.class));
        return true;
    }

    /** How much {@code amount} of a task counts for: more while the player's return week runs. */
    int boosted(UUID uuid, String activityId, int amount) {
        return amount > 0 && config.boosts(activityId) && phase(uuid) == Phase.OPEN
            ? (int) Math.min(Integer.MAX_VALUE, (long) amount * config.multiplier()) : amount;
    }

    /** During the week: points a player earned by playing, and whether that finished one of today's tasks once more. */
    void onProgress(UUID uuid, String activityId, int points, boolean finished) {
        ReturnData data = data(uuid);
        Set<ReturnGoal> before = reached(data);
        data.addPoints(points);
        if (finished && config.boosts(activityId)) {
            data.addTask(activityId);
        }
        store.markDirty();
        Player player = Bukkit.getPlayer(uuid);
        if (player != null) {
            tellReached(player, data, before);
        }
    }

    private void tellReached(Player player, ReturnData data, Set<ReturnGoal> before) {
        Set<ReturnGoal> now = reached(data);
        now.removeAll(before);
        for (ReturnGoal goal : now) {
            messages().send(player, "return.reached", Arg.text("goal", goalName(goal)));
        }
    }

    // ---- goals -------------------------------------------------------------------------------

    /** The goal as players read it, such as "Be active for 60 minutes". */
    public String goalName(ReturnGoal goal) {
        return messages().part("return.goal." + goal.key(), Arg.text("target", config.goals().get(goal).target()),
            Arg.text("minutes", config.dayMinutes()));
    }

    public Set<ReturnGoal> reached(ReturnData data) {
        Set<ReturnGoal> reached = EnumSet.noneOf(ReturnGoal.class);
        Map<ReturnGoal, Goal> goals = config.goals();
        goals.forEach((goal, wanted) -> {
            // ALL comes last, so every other goal is in the set by then.
            if (goal == ReturnGoal.ALL ? reached.size() == goals.size() - 1
                    : data.progress(goal) >= wanted.target()) {
                reached.add(goal);
            }
        });
        return reached;
    }

    /** Reached goals that still have to be claimed, while the week or its claim time runs. */
    public List<ReturnGoal> claimable(ReturnData data) {
        if (data == null) {
            return List.of();
        }
        Phase phase = data.phase(now(), config.claimMillis());
        if (phase != Phase.OPEN && phase != Phase.CLAIMING) {
            return List.of();
        }
        return reached(data).stream().filter(goal -> !data.claimed(goal)).toList();
    }

    /**
     * Claims every reached goal, one by one, and stops at the first that cannot be paid. A goal whose reward is not
     * configured only holds up itself.
     */
    public Claim claim(Player player) {
        ReturnData data = data(player.getUniqueId());
        Claim result = Claim.NOTHING;
        boolean unconfigured = false;
        for (ReturnGoal goal : claimable(data)) {
            result = inMenuWorld(player) ? Claim.WRONG_WORLD : claim(player, data, goal);
            unconfigured |= result == Claim.UNCONFIGURED;
            if (result != Claim.CLAIMED && result != Claim.UNCONFIGURED) {
                break;
            }
        }
        if (unconfigured && result == Claim.CLAIMED) {
            result = Claim.UNCONFIGURED;
        }
        switch (result) {
            case WRONG_WORLD -> messages().send(player, "return.wrong-world");
            case NO_ROOM -> messages().send(player, "return.no-room");
            case UNCONFIGURED -> messages().send(player, "reward-unconfigured");
            case FAILED -> messages().send(player, "reward-failed");
            case CLAIMED, NOTHING -> { }
        }
        return result;
    }

    private Claim claim(Player player, ReturnData data, ReturnGoal goal) {
        Reward reward = config.goals().get(goal).reward();
        List<RewardEntry> pool = pool(reward, player.getName());
        if (pool.isEmpty()) {
            audit(player, "action=claim goal=" + goal.key() + " result=unconfigured");
            return Claim.UNCONFIGURED;
        }
        // Room for the largest reward, checked before drawing, so a full inventory never shows or changes a draw.
        int slots = pool.stream().mapToInt(activity::requiredSlots).max().getAsInt() * reward.draws();
        if (freeSlots(player) < slots) {
            return Claim.NO_ROOM;
        }

        data.setClaimed(goal, true);
        if (!store.saveNow(now())) {
            data.setClaimed(goal, false);
            audit(player, "action=claim goal=" + goal.key() + " result=save-failed");
            return Claim.FAILED;
        }
        int paid = 0;
        for (int draw = 0; draw < reward.draws(); draw++) {
            RewardEntry entry = ActivityManager.draw(pool);
            if (!activity.dispatchReturnRewards(player, entry, "return goal " + goal.key())) {
                break;
            }
            paid++;
            messages().sendPaid(player, "reward-claimed", Arg.trusted("reward", entry.display()));
            audit(player, "action=claim goal=" + goal.key() + " reward="
                + Utils.quotedForLog(ReferralManager.plainText(entry.display())) + " result=paid");
        }
        if (paid == reward.draws()) {
            return Claim.CLAIMED;
        }
        if (paid == 0) {
            // Saved at once: a crash must not leave a goal claimed that paid nothing. The timer retries a failed save.
            data.setClaimed(goal, false);
            store.saveNow(now());
        }
        plugin.getLogger().severe("Return goal " + goal.key() + " paid " + paid + " of " + reward.draws()
            + " rewards to " + player.getUniqueId() + (paid == 0 ? "; it can be claimed again."
            : "; it stays claimed, so the rest is owed."));
        return Claim.FAILED;
    }

    // What one draw can pay: the fixed reward alone, or this week's (locked) pool.
    private List<RewardEntry> pool(Reward reward, String name) {
        if (reward.fixed() != null) {
            return ActivityManager.runnableEntries(List.of(reward.fixed()), name);
        }
        activity.getConfiguration().rollRewardWeek(activity.getConfiguration().currentKeys().week());
        String pool = config.poolName(reward);
        return pool == null ? List.of()
            : ActivityManager.runnableEntries(activity.getConfiguration().rewardPool(pool), name);
    }

    private static int freeSlots(Player player) {
        int free = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) {
                free++;
            }
        }
        return free;
    }

    private void audit(Player player, String what) {
        plugin.getLogger().info("RETURN-AUDIT player=" + Utils.quotedForLog(player.getName()) + " uuid="
            + player.getUniqueId() + " " + what);
    }
}
