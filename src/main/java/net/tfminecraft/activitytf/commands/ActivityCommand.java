package net.tfminecraft.activitytf.commands;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import net.md_5.bungee.api.ChatColor;
import net.tfminecraft.activitytf.config.ActivityConfiguration;
import net.tfminecraft.activitytf.config.Messages;
import net.tfminecraft.activitytf.gui.ActivityGui;
import net.tfminecraft.activitytf.managers.ActivityManager;
import net.tfminecraft.activitytf.managers.ReturnManager;
import net.tfminecraft.activitytf.models.ActivityDef;
import net.tfminecraft.activitytf.models.PlayerData;
import net.tfminecraft.activitytf.models.RecordResult;
import net.tfminecraft.activitytf.models.ReturnData;
import net.tfminecraft.activitytf.models.ReturnGoal;
import net.tfminecraft.activitytf.utils.Utils;
import net.tfminecraft.tlibs.feedback.Arg;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;

public class ActivityCommand implements CommandExecutor, TabCompleter, Listener {

    private static final List<String> SUBCOMMANDS =
        Arrays.asList("reload", "rewards", "check", "reset", "givereroll", "add", "addpoints");

    private static final String APPLY = "apply";

    private static final String FORCE = "--force";

    private static final int MAX_ADD = 1_000_000;

    private static final String ADD_DONE_POINTS = "admin.add-done-points";

    private final ActivityManager manager;
    private final ActivityGui gui;
    private final Map<UUID, String> knownPlayers = new LinkedHashMap<>();

    public ActivityCommand(ActivityManager manager, ActivityGui gui) {
        this.manager = manager;
        this.gui = gui;
    }

    private Messages messages() {
        return manager.getConfiguration().messages();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            openGui(sender);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        if (!SUBCOMMANDS.contains(sub)) {
            boolean anything = sender.hasPermission("activity.admin") || sender.hasPermission("activity.check");
            if (anything) {
                usage(sender);
            } else {
                messages().send(sender, "admin.no-permission");
            }
            return true;
        }

        if (!sender.hasPermission(permissionFor(sub))) {
            messages().send(sender, "admin.no-permission");
            if (!sub.equals("check")) {
                audit(sender, "action=" + sub + " result=denied");
            }
            return true;
        }

        switch (sub) {
            case "reload" -> {
                manager.reload();
                messages().send(sender, "admin.reloaded");
                messageProblems(sender);
                rewardStatus(sender);
                audit(sender, "action=reload result=done");
            }
            case "rewards" -> handleRewards(sender, args);
            case "check" -> handleCheck(sender, args);
            case "reset" -> handleReset(sender, args);
            case "givereroll" -> handleGiveReroll(sender, args);
            case "add" -> handleAdd(sender, args);
            case "addpoints" -> handleAddPoints(sender, args);
        }
        return true;
    }

    private void handleRewards(CommandSender sender, String[] args) {
        if (args.length == 1) {
            rewardStatus(sender);
            return;
        }
        if (args.length != 2 || !args[1].equalsIgnoreCase(APPLY)) {
            usage(sender);
            audit(sender, "action=rewards-apply result=usage");
            return;
        }

        manager.reload();
        ActivityConfiguration config = manager.getConfiguration();
        if (!config.applyRewardsNow()) {
            messages().send(sender, "admin.rewards-apply-failed");
            audit(sender, "action=rewards-apply week=" + config.rewardWeek() + " result=save-failed");
            return;
        }
        messages().send(sender, "admin.rewards-applied", Arg.text("week", config.rewardWeek()));
        messageProblems(sender);
        audit(sender, "action=rewards-apply week=" + config.rewardWeek() + " result=done");
    }

    private void messageProblems(CommandSender sender) {
        int count = messages().problems().size();
        if (count > 0) {
            messages().send(sender, "admin.message-problems", Arg.text("count", count));
        }
    }

    private void rewardStatus(CommandSender sender) {
        ActivityConfiguration config = manager.getConfiguration();
        String week = config.rewardWeek();
        if (week == null) {
            return;
        }
        messages().send(sender, "admin.rewards-locked", Arg.text("week", week));
        if (config.rewardsPending()) {
            messages().send(sender, "admin.rewards-pending", Arg.text("reset", config.nextReset(week)));
        } else {
            messages().send(sender, "admin.rewards-in-sync");
        }
    }

    private void usage(CommandSender sender) {
        messages().send(sender, "admin.usage");
        messages().send(sender, "admin.usage-addpoints");
    }

    private void openGui(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messages().send(sender, "admin.players-only");
            return;
        }
        if (!player.hasPermission("activity.use")) {
            messages().send(player, "admin.no-permission");
            return;
        }
        Inventory inventory = gui.build(player);
        manager.claimDailyReward(player);
        player.openInventory(inventory);
    }

    private void handleReset(CommandSender sender, String[] args) {
        if (args.length < 2) {
            usage(sender);
            audit(sender, "action=reset result=usage");
            return;
        }

        OfflinePlayer target = resolve(sender, args[1]);
        if (target == null) {
            audit(sender, "action=reset typed=" + quoted(args[1]) + " result=unknown-player");
            return;
        }

        PlayerData data = manager.getStore().get(target.getUniqueId());
        ActivityConfiguration.Keys keys = manager.getConfiguration().currentKeys();
        data.reset(keys.week(), keys.day());
        manager.getStore().markDirty();

        messages().send(sender, "admin.reset-done", Arg.text("player", name(target, args[1])));
        audit(sender, "action=reset " + who(target, args[1]) + " result=done");
    }

    private void handleGiveReroll(CommandSender sender, String[] args) {
        if (args.length < 2) {
            usage(sender);
            audit(sender, "action=givereroll result=usage");
            return;
        }

        OfflinePlayer target = resolve(sender, args[1]);
        if (target == null) {
            audit(sender, "action=givereroll typed=" + quoted(args[1]) + " result=unknown-player");
            return;
        }

        PlayerData data = manager.getStore().peek(target.getUniqueId());
        boolean today = isToday(data, manager.getConfiguration().currentKeys());
        int before = today ? data.rerolls() : 0;
        boolean given = today && data.refundReroll();
        if (given) {
            manager.getStore().markDirty();
        }

        int after = today ? data.rerolls() : 0;
        messages().send(sender, given ? "admin.reroll-given" : "admin.reroll-none-used",
            Arg.text("before", before), Arg.text("after", after), Arg.text("player", name(target, args[1])));
        audit(sender, "action=givereroll " + who(target, args[1]) + " rerolls=" + before + "->" + after
            + " result=" + (given ? "done" : "noop"));
    }

    private static boolean isToday(PlayerData data, ActivityConfiguration.Keys keys) {
        return data != null && data.weekKey().equals(keys.week()) && data.dayKey().equals(keys.day());
    }

    private void checkKept(CommandSender sender, UUID uuid) {
        int kept = manager.kept().count(uuid);
        if (kept > 0) {
            messages().send(sender, "admin.check-kept", Arg.text("count", kept));
        }
    }

    // Keep the existing legacy text representation, formatting, and exact-string comparisons.
    @SuppressWarnings("deprecation")
    private void handleCheck(CommandSender sender, String[] args) {
        if (args.length < 2) {
            usage(sender);
            return;
        }

        OfflinePlayer target = resolve(sender, args[1]);
        if (target == null) {
            return;
        }

        String player = name(target, args[1]);
        PlayerData data = manager.getStore().peek(target.getUniqueId());
        if (data == null) {
            messages().send(sender, "admin.check-no-data", Arg.text("player", player));
            checkKept(sender, target.getUniqueId());
            return;
        }

        ActivityConfiguration config = manager.getConfiguration();
        ActivityConfiguration.Keys keys = config.currentKeys();
        boolean currentWeek = data.weekKey().equals(keys.week());
        boolean today = isToday(data, keys);
        int points = currentWeek ? Math.min(data.points(), config.barMax()) : 0;
        int claimed = currentWeek ? Math.min(data.claimedPoints(), config.barMax()) : 0;

        messages().send(sender, "admin.check-header", Arg.text("player", player));
        if (!today) {
            messages().send(sender, "admin.check-stale",
                Arg.text("week", data.weekKey()), Arg.text("day", data.dayKey()));
        }
        messages().send(sender, "admin.check-points", Arg.text("points", points),
            Arg.text("max", config.barMax()), Arg.text("claimed", claimed));
        int dailyPoints = today ? Math.min(data.dailyPoints(), config.dailyMax()) : 0;
        messages().send(sender, "admin.check-daily", Arg.text("points", dailyPoints),
            Arg.text("max", config.dailyMax()));
        messages().send(sender, "admin.check-rerolls", Arg.text("used", today ? data.rerolls() : 0),
            Arg.text("max", config.rerollsPerDay()));
        messages().send(sender, today && data.dailyRewardClaimed()
            ? "admin.check-daily-reward-claimed" : "admin.check-daily-reward-unclaimed");
        messages().send(sender, "admin.check-keys", Arg.text("week", data.weekKey()),
            Arg.text("day", data.dayKey()));
        checkReturn(sender, target.getUniqueId());
        checkKept(sender, target.getUniqueId());

        List<String> tasks = today ? data.tasks() : List.of();
        if (tasks.isEmpty()) {
            messages().send(sender, "admin.check-no-tasks");
            return;
        }

        for (int slot = 0; slot < tasks.size(); slot++) {
            String id = tasks.get(slot);
            ActivityDef def = config.activity(id);
            String display = def == null ? id
                : ChatColor.stripColor(Utils.colorize(def.display()));
            int count = data.count(id);
            messages().send(sender,
                data.isRevealed(id) ? "admin.check-task-revealed" : "admin.check-task-hidden",
                Arg.text("slot", slot + 1), Arg.text("count", count),
                Arg.text("points", def == null ? 0 : def.rawWorth(count)), Arg.text("activity", display));
        }
    }

    private void checkReturn(CommandSender sender, UUID uuid) {
        ReturnManager returns = manager.returns();
        ReturnData data = returns.data(uuid);
        if (data == null) {
            return;
        }
        String[] progress = returns.getConfiguration().goals().entrySet().stream()
            .filter(goal -> goal.getKey() != ReturnGoal.ALL)
            .map(goal -> goal.getKey().key() + " " + data.progress(goal.getKey()) + "/" + goal.getValue().target())
            .toArray(String[]::new);
        messages().send(sender, "admin.check-return",
            Arg.text("phase", returns.phase(uuid).name().toLowerCase(Locale.ROOT)),
            Arg.text("minutes", data.activeMinutes()),
            Arg.text("start", data.startedAt() == 0 ? "never" : ReturnManager.time(data.startedAt())),
            Arg.text("progress", String.join(", ", progress)),
            Arg.text("claimed", Arrays.stream(ReturnGoal.values()).filter(data::claimed).map(ReturnGoal::key)
                .toList().toString()));
    }

    private void audit(CommandSender sender, String what) {
        manager.logger().info("ACTIVITY-AUDIT sender=" + quoted(sender.getName()) + " " + what);
    }

    private String who(OfflinePlayer target, String typed) {
        return "target=" + quoted(name(target, typed)) + " uuid=" + target.getUniqueId();
    }

    private static String quoted(String value) {
        return Utils.quotedForLog(value);
    }

    static String permissionFor(String sub) {
        return sub.equals("check") ? "activity.check" : "activity.admin";
    }

    private void handleAdd(CommandSender sender, String[] args) {
        if (!wellFormedAdd(args)) {
            usage(sender);
            audit(sender, "action=add result=usage");
            return;
        }

        OfflinePlayer target = resolve(sender, args[1]);
        if (target == null) {
            audit(sender, "action=add typed=" + quoted(args[1]) + " result=unknown-player");
            return;
        }

        int count;
        try {
            count = Integer.parseInt(args[3]);
        } catch (NumberFormatException e) {
            messages().send(sender, "admin.invalid-number", Arg.text("value", args[3]));
            audit(sender, "action=add " + who(target, args[1]) + " result=invalid-number");
            return;
        }

        if (count <= 0 || count > MAX_ADD) {
            messages().send(sender, "admin.out-of-range", Arg.text("max", MAX_ADD));
            audit(sender, "action=add " + who(target, args[1]) + " result=out-of-range");
            return;
        }

        Added added = add(target.getUniqueId(), args[2], count, forced(args));
        Outcome outcome = added.outcome();
        messages().send(sender,
            outcome == Outcome.ADDED && added.points() > 0 ? ADD_DONE_POINTS : outcome.messageKey(),
            Arg.text("count", count), Arg.text("activity", args[2]), Arg.text("player", name(target, args[1])),
            Arg.text("points", added.points()), Arg.text("max", manager.getConfiguration().barMax()));
        audit(sender, "action=add " + who(target, args[1]) + " activity=" + quoted(args[2])
            + " count=" + count + " force=" + forced(args) + " points=" + added.points()
            + " result=" + outcome);
    }

    // Keep the existing legacy text representation, formatting, and exact-string comparisons.
    @SuppressWarnings("deprecation")
    private void handleAddPoints(CommandSender sender, String[] args) {
        if (args.length != 3) {
            usage(sender);
            audit(sender, "action=addpoints result=usage");
            return;
        }

        OfflinePlayer target = resolve(sender, args[1]);
        if (target == null) {
            audit(sender, "action=addpoints typed=" + quoted(args[1]) + " result=unknown-player");
            return;
        }

        int points;
        try {
            points = Integer.parseInt(args[2]);
        } catch (NumberFormatException e) {
            points = 0;
        }
        if (points <= 0) {
            messages().send(sender, "admin.addpoints-invalid",
                Arg.text("value", ChatColor.stripColor(Utils.colorize(args[2]))));
            audit(sender, "action=addpoints " + who(target, args[1]) + " value=" + quoted(args[2])
                + " result=invalid-number");
            return;
        }

        RecordResult result = manager.recordPoints(target.getUniqueId(), points);
        boolean all = result.pointsAwarded() == points;
        messages().send(sender, all ? "admin.addpoints-done" : "admin.addpoints-clamped",
            Arg.text("points", result.pointsAwarded()), Arg.text("requested", points),
            Arg.text("max", manager.getConfiguration().barMax()), Arg.text("player", name(target, args[1])));
        audit(sender, "action=addpoints " + who(target, args[1]) + " requested=" + points
            + " points=" + result.pointsAwarded() + " result=" + result.outcome());
    }

    enum Outcome {
        ADDED("admin.add-done"),
        NOT_A_TASK("admin.add-not-a-task"),
        HELD("admin.add-held"),
        CAPPED_ACTIVITY("admin.add-capped-activity"),
        CAPPED_DAILY("admin.add-capped-daily"),
        CAPPED_VOTE_SHARE("admin.add-capped-vote-share"),
        CAPPED_WEEKLY("admin.add-capped-weekly"),
        CLAMPED_WEEKLY("admin.add-clamped-weekly"),
        UNKNOWN_ACTIVITY("admin.unknown-activity");

        private final String messageKey;

        Outcome(String messageKey) {
            this.messageKey = messageKey;
        }

        String messageKey() {
            return messageKey;
        }
    }

    Added add(UUID uuid, String activityId, int count, boolean force) {
        RecordResult result = manager.recordAdmin(uuid, activityId, count, force);

        Outcome outcome = switch (result.outcome()) {
            case RECORDED -> Outcome.ADDED;
            case NOT_A_TASK -> Outcome.NOT_A_TASK;
            case HELD -> Outcome.HELD;
            case ACTIVITY_CAP -> Outcome.CAPPED_ACTIVITY;
            case DAILY_MAX -> Outcome.CAPPED_DAILY;
            case VOTE_SHARE -> Outcome.CAPPED_VOTE_SHARE;
            case WEEKLY_MAX -> Outcome.CAPPED_WEEKLY;
            case WEEKLY_CLAMPED -> Outcome.CLAMPED_WEEKLY;
            case UNKNOWN -> Outcome.UNKNOWN_ACTIVITY;
        };
        return new Added(outcome, result.pointsAwarded());
    }

    record Added(Outcome outcome, int points) {
    }

    static boolean wellFormedAdd(String[] args) {
        return args.length == 4 || (args.length == 5 && forced(args));
    }

    static boolean forced(String[] args) {
        return args.length > 4 && args[4].equals(FORCE);
    }

    OfflinePlayer resolve(CommandSender sender, String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return online;
        }

        OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(name);
        if (cached == null || !cached.hasPlayedBefore()) {
            messages().send(sender, "admin.unknown-player", Arg.text("player", name));
            return null;
        }
        return cached;
    }

    private String name(OfflinePlayer target, String typed) {
        return target.getName() == null ? typed : target.getName();
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        boolean admin = sender.hasPermission("activity.admin");
        if (!admin && !sender.hasPermission("activity.check")) {
            return Collections.emptyList();
        }

        if (args.length == 1) {
            return filter(SUBCOMMANDS.stream()
                .filter(sub -> sender.hasPermission(permissionFor(sub))).toList(), args[0]);
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        if (!sender.hasPermission(permissionFor(sub))) {
            return Collections.emptyList();
        }

        if (args.length == 2
            && (sub.equals("reset") || sub.equals("add") || sub.equals("addpoints") || sub.equals("check")
                || sub.equals("givereroll"))) {
            Map<String, String> names = new LinkedHashMap<>();
            for (String name : onlineNames()) {
                names.put(name.toLowerCase(Locale.ROOT), name);
            }
            for (String name : knownPlayers.values()) {
                String key = name.toLowerCase(Locale.ROOT);
                if (!names.containsKey(key) && Bukkit.getOfflinePlayerIfCached(name) != null) {
                    names.put(key, name);
                }
            }
            return filter(new ArrayList<>(names.values()), args[1]);
        }

        if (args.length == 2 && sub.equals("rewards")) {
            return filter(List.of(APPLY), args[1]);
        }

        if (args.length == 5 && sub.equals("add")) {
            return filter(List.of(FORCE), args[4]);
        }

        if (args.length == 3 && sub.equals("add")) {
            List<String> ids = new ArrayList<>();
            for (ActivityDef def : manager.getConfiguration().activities()) {
                ids.add(def.id());
            }
            return filter(ids, args[2]);
        }

        return Collections.emptyList();
    }

    // Enumerate saved players once at enable, never while completing. Joins refresh renamed accounts.
    public void loadKnownPlayers() {
        for (OfflinePlayer player : Bukkit.getOfflinePlayers()) {
            if (player.hasPlayedBefore() && player.getName() != null) {
                knownPlayers.put(player.getUniqueId(), player.getName());
            }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        knownPlayers.put(player.getUniqueId(), player.getName());
    }

    List<String> onlineNames() {
        List<String> names = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            names.add(player.getName());
        }
        return names;
    }

    private List<String> filter(List<String> options, String prefix) {
        List<String> matches = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))) {
                matches.add(option);
            }
        }
        return matches;
    }
}
