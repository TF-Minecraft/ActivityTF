package net.tfminecraft.activitytf.gui;

import com.google.common.collect.ImmutableMultimap;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import net.tfminecraft.activitytf.config.ActivityConfiguration;
import net.tfminecraft.activitytf.config.ReturnConfiguration;
import net.tfminecraft.activitytf.hooks.ItemsAdderItems;
import net.tfminecraft.activitytf.hooks.TLibsItems;
import net.tfminecraft.activitytf.config.Messages;
import net.tfminecraft.activitytf.managers.ActivityManager;
import net.tfminecraft.activitytf.managers.ReturnManager;
import net.tfminecraft.activitytf.models.ActivityDef;
import net.tfminecraft.activitytf.models.PlayerData;
import net.tfminecraft.activitytf.models.ReturnData;
import net.tfminecraft.activitytf.models.ReturnGoal;
import net.tfminecraft.activitytf.models.RewardEntry;
import net.tfminecraft.activitytf.utils.Bar;
import net.tfminecraft.activitytf.utils.ItemPath;
import net.tfminecraft.activitytf.utils.Utils;
import net.tfminecraft.tlibs.feedback.Arg;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

public class ActivityGui implements Listener {

    private static final int SIZE = 27;
    private static final int DAILY_BAR_SLOT = 3;
    private static final int REROLL_SLOT = 4;
    private static final int BAR_SLOT = 5;
    private static final int REFERRAL_SLOT = 22;
    private static final int RETURN_SLOT = 21;

    private static final int[] TASK_SLOTS = {9, 10, 11, 12, 14, 15, 16, 17};

    private static final int PROGRESS_BAR_LENGTH = 20;

    /** Most reward options the weekly icon lists before it sums up the rest. */
    static final int MAX_PREVIEW_LINES = 10;

    private final ActivityManager manager;

    private Consumer<Player> referralOpener;

    public ActivityGui(ActivityManager manager) {
        this.manager = manager;
    }

    /** Adds the referral button, which opens the referral menu through {@code opener}. */
    public void setReferralOpener(Consumer<Player> opener) {
        this.referralOpener = opener;
    }

    public void open(Player player) {
        Inventory inventory = build(player);
        manager.claimDailyReward(player);
        player.openInventory(inventory);
    }

    public static final class Marker implements InventoryHolder {

        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    // Keep the existing legacy text representation, formatting, and exact-string comparisons.
    @SuppressWarnings("deprecation")
    public Inventory build(Player player) {
        ActivityConfiguration config = manager.getConfiguration();
        Messages messages = config.messages();
        PlayerData data = manager.tasks(player.getUniqueId());

        Marker marker = new Marker();
        Inventory inventory = Bukkit.createInventory(marker, SIZE, messages.title("gui.title"));
        marker.inventory = inventory;

        inventory.setItem(DAILY_BAR_SLOT, dailyBarItem(config, messages, data));
        inventory.setItem(REROLL_SLOT, rerollItem(config, messages, data, player));
        inventory.setItem(BAR_SLOT, barItem(config, messages, data, player));

        for (int slot = 0; slot < TASK_SLOTS.length; slot++) {
            ItemStack task = taskItem(config, messages, data, slot);
            if (task != null) {
                inventory.setItem(TASK_SLOTS[slot], task);
            }
        }

        if (referralShown(player)) {
            inventory.setItem(REFERRAL_SLOT, item(Material.PLAYER_HEAD, messages.get("gui.referral-name"),
                List.of(messages.get("gui.referral-lore"))));
        }

        inventory.setItem(RETURN_SLOT, returnItem(messages, player));

        fillEmptySlots(inventory, messages);

        return inventory;
    }

    private ItemStack taskItem(ActivityConfiguration config, Messages messages, PlayerData data, int slot) {
        String id = taskIdAt(config, data, slot);
        if (id == null) {
            return null;
        }
        ActivityDef def = config.activity(id);
        if (!data.isRevealed(def.id())) {
            return item(Material.GRAY_DYE, messages.get("gui.hidden-task-name"), List.of());
        }
        return activityItem(config, messages, def, data);
    }

    static String taskIdAt(ActivityConfiguration config, PlayerData data, int slot) {
        List<String> tasks = data.tasks();
        if (slot < 0 || slot >= tasks.size()) {
            return null;
        }
        String id = tasks.get(slot);
        return config.activity(id) == null ? null : id;
    }

    // The return week: null, and so a filler, when the player has none.
    private ItemStack returnItem(Messages messages, Player player) {
        ReturnManager returns = manager.returns();
        ReturnData data = returns.data(player.getUniqueId());
        ReturnData.Phase phase = returns.phase(player.getUniqueId());
        int claimable = returns.claimable(data).size();
        if (phase == ReturnData.Phase.NONE || phase == ReturnData.Phase.CLAIMING && claimable == 0) {
            return null;
        }
        ReturnConfiguration config = returns.getConfiguration();
        List<String> lore = new ArrayList<>();
        switch (phase) {
            case OFFERED -> lore.addAll(messages.lines("return.menu.offer", Arg.text("days", config.windowDays()),
                Arg.text("times", config.multiplier()), Arg.text("count", data.minutes()),
                Arg.text("target", config.startAfterMinutes())));
            case OPEN -> lore.addAll(messages.lines("return.menu.running", Arg.text("left", returns.left(data)),
                Arg.text("times", config.multiplier())));
            default -> lore.add(messages.get("return.menu.over",
                Arg.text("until", ReturnManager.time(returns.claimableUntil(data)))));
        }
        lore.add(" ");
        config.goals().forEach((goal, wanted) -> {
            String name = returns.goalName(goal);
            if (data.claimed(goal)) {
                lore.add(messages.get("return.menu.claimed", Arg.text("goal", name)));
                return;
            }
            boolean counted = phase == ReturnData.Phase.OPEN && goal != ReturnGoal.ALL;
            lore.add(returns.reached(data).contains(goal) ? messages.get("return.menu.reached", Arg.text("goal", name))
                : counted ? messages.get("return.menu.progress", Arg.text("goal", name),
                    Arg.text("count", data.progress(goal)), Arg.text("target", wanted.target()))
                : messages.get("return.menu.goal", Arg.text("goal", name)));
            lore.add(messages.get("return.menu.reward", Arg.trusted("reward", returnReward(messages, config, wanted.reward()))));
        });
        if (phase == ReturnData.Phase.OFFERED) {
            lore.add(messages.get("return.menu.click-start"));
        } else if (claimable > 0) {
            lore.add(messages.get("gui.reward-click", Arg.text("count", claimable)));
        }
        return item(Material.BELL, messages.get("return.menu.name"), lore);
    }

    private String returnReward(Messages messages, ReturnConfiguration config, ReturnConfiguration.Reward reward) {
        if (reward.fixed() != null) {
            return Utils.colorize(reward.fixed().display());
        }
        String configured = manager.getConfiguration().poolDisplayName(config.poolName(reward));
        String name = configured == null ? messages.get("gui.bar-lore-later-random") : Utils.colorize(configured);
        return reward.draws() == 1 ? name
            : messages.get("gui.bar-lore-later-many", Arg.text("count", reward.draws()), Arg.trusted("reward", name));
    }

    private void clickReturn(Player player, Inventory top) {
        ReturnManager returns = manager.returns();
        if (!returns.start(player)) {
            returns.claim(player);
        }
        Messages messages = manager.getConfiguration().messages();
        top.setItem(RETURN_SLOT, orFiller(returnItem(messages, player), messages));
    }

    private boolean referralShown(Player player) {
        return referralOpener != null && manager.referrals().getConfiguration().enabled()
            && player.hasPermission("activity.referral");
    }

    private void fillEmptySlots(Inventory inventory, Messages messages) {
        ItemStack filler = filler(messages);
        for (int slot = 0; slot < SIZE; slot++) {
            if (inventory.getItem(slot) == null) {
                inventory.setItem(slot, filler);
            }
        }
    }

    private ItemStack barItem(ActivityConfiguration config, Messages messages, PlayerData data, Player player) {
        List<Integer> milestones = config.milestones();
        String bar = Bar.render(data.points(), config.barMax(), config.barLength(), milestones);

        List<String> lore = new ArrayList<>();
        lore.add(Utils.colorize(bar));
        lore.add(" ");
        int kept = manager.kept().count(player.getUniqueId());
        if (kept > 0) {
            lore.add(messages.get("gui.kept-rewards", Arg.text("count", kept)));
            lore.add(" ");
        }
        lore.addAll(weeklyRewardLore(messages, data, milestones, config.milestoneDrops(),
            config.rewardMultiplier(), config.multiplierPools(), config::rewardPool, config::poolDisplayName));

        return item(Material.EXPERIENCE_BOTTLE,
            messages.get("gui.bar-name", Arg.text("points", data.points()), Arg.text("max", config.barMax())),
            lore);
    }

    static List<String> weeklyRewardLore(Messages messages, PlayerData data, List<Integer> milestones,
                                          Map<Integer, RewardEntry> drops, int multiplier, Set<String> multiplierPools,
                                          Function<String, List<RewardEntry>> pools,
                                          Function<String, String> poolNames) {
        List<String> lore = new ArrayList<>();
        int due = data.claimable(milestones);
        Integer next = nextMilestone(data, milestones);
        if (next == null) {
            lore.add(messages.get("gui.bar-lore-none"));
            return lore;
        }

        boolean noteShown = false;
        String pool = poolOf(drops.get(next));
        if (pool == null) {
            lore.add(messages.get("gui.bar-lore-reward", Arg.text("points", next), Arg.trusted("reward", fixedDisplay(drops.get(next), multiplier))));
        } else {
            lore.add(messages.get("gui.bar-lore-next-options", Arg.text("points", next)));
            RewardPreview.Preview preview = RewardPreview.preview(entries(pools, pool), messages.get("gui.reward-other"));
            List<String> rewards = preview.lines();
            if (rewards.isEmpty()) {
                lore.add(messages.get("gui.reward-preview-unavailable"));
            } else {
                int draws = draws(pool, multiplier, multiplierPools);
                lore.add(messages.get(draws == 1 ? "gui.reward-preview-one" : "gui.reward-preview-many",
                    Arg.text("count", draws)));
                int shown = Math.min(MAX_PREVIEW_LINES, rewards.size());
                for (String reward : rewards.subList(0, shown)) {
                    lore.add(Utils.colorize(reward));
                }
                if (shown < rewards.size()) {
                    lore.add(messages.get("gui.reward-preview-more", Arg.text("count", rewards.size() - shown)));
                }
                if (preview.ranged(shown)) {
                    lore.addAll(messages.lines("gui.reward-preview-ranges"));
                    noteShown = true;
                }
            }
        }
        lore.addAll(laterRewardLore(messages, next, milestones, drops, multiplier, multiplierPools, pools, poolNames,
            noteShown));
        if (due > 0) {
            lore.add(messages.get("gui.reward-click", Arg.text("count", due)));
        }
        return lore;
    }

    /**
     * One line per later milestone this week naming its reward; neighbours with the same reward share a line.
     * Adds the range note when a line shows a range and {@code noteShown} says it is not above already.
     */
    static List<String> laterRewardLore(Messages messages, int next, List<Integer> milestones,
                                         Map<Integer, RewardEntry> drops, int multiplier, Set<String> multiplierPools,
                                         Function<String, List<RewardEntry>> pools,
                                         Function<String, String> poolNames, boolean noteShown) {
        List<String> points = new ArrayList<>();
        List<String> names = new ArrayList<>();
        boolean ranged = false;
        String lastSource = null;
        for (Integer milestone : milestones) {
            if (milestone <= next) {
                continue;
            }
            RewardEntry drop = drops.get(milestone);
            Later later = laterReward(messages, drop, multiplier, multiplierPools, pools, poolNames);
            if (later == null) {
                continue;
            }
            String name = later.name();
            ranged |= later.ranged();
            // Neighbours join only when they pay from the same pool, or the same fixed reward.
            String pool = poolOf(drop);
            String source = pool != null ? "pool:" + pool : "fixed:" + name;
            if (source.equals(lastSource)) {
                int last = names.size() - 1;
                points.set(last, points.get(last) + "/" + milestone);
            } else {
                points.add(Integer.toString(milestone));
                names.add(name);
            }
            lastSource = source;
        }
        List<String> lore = new ArrayList<>();
        if (names.isEmpty()) {
            return lore;
        }
        lore.add(messages.get("gui.bar-lore-later"));
        for (int i = 0; i < names.size(); i++) {
            lore.add(messages.get("gui.bar-lore-later-line", Arg.text("points", points.get(i)), Arg.trusted("reward", names.get(i))));
        }
        if (ranged && !noteShown) {
            lore.addAll(messages.lines("gui.reward-preview-ranges"));
        }
        return lore;
    }

    // A later milestone's shown name, and whether that name is a generated range.
    private record Later(String name, boolean ranged) {
    }

    // What a later milestone pays: a fixed drop, the pool's configured name, the pool's only option, or
    // "a random reward". Null when there is nothing to pay (an empty pool).
    private static Later laterReward(Messages messages, RewardEntry drop, int multiplier,
                                     Set<String> multiplierPools, Function<String, List<RewardEntry>> pools,
                                     Function<String, String> poolNames) {
        String pool = poolOf(drop);
        if (pool == null) {
            return new Later(fixedDisplay(drop, multiplier), false);
        }
        RewardPreview.Preview preview = RewardPreview.preview(entries(pools, pool), messages.get("gui.reward-other"));
        List<String> options = preview.lines();
        if (options.isEmpty()) {
            return null;
        }
        String configured = poolNames == null ? null : poolNames.apply(pool);
        boolean onlyOption = (configured == null || configured.isBlank()) && options.size() == 1;
        String name = configured != null && !configured.isBlank() ? Utils.colorize(configured)
            : onlyOption ? Utils.colorize(options.get(0))
            : messages.get("gui.bar-lore-later-random");
        int draws = draws(pool, multiplier, multiplierPools);
        return new Later(draws == 1 ? name : messages.get("gui.bar-lore-later-many", Arg.text("count", draws), Arg.trusted("reward", name)),
            onlyOption && preview.ranged());
    }

    private static List<RewardEntry> entries(Function<String, List<RewardEntry>> pools, String pool) {
        List<RewardEntry> entries = pools.apply(pool);
        return entries == null ? List.of() : entries;
    }

    private static String poolOf(RewardEntry drop) {
        return drop == null ? ActivityConfiguration.DEFAULT_POOL : ActivityConfiguration.referencedPool(drop);
    }

    private static int draws(String pool, int multiplier, Set<String> multiplierPools) {
        return multiplierPools.contains(pool) ? multiplier : 1;
    }

    private static String fixedDisplay(RewardEntry drop, int multiplier) {
        RewardEntry.Item item = drop.items().get(0);
        return "#50d990x" + item.amount() * multiplier + " <val>" + drop.display();
    }

    private static Integer nextMilestone(PlayerData data, List<Integer> milestones) {
        for (Integer milestone : milestones) {
            if (milestone > data.claimedPoints()) {
                return milestone;
            }
        }
        return null;
    }

    private ItemStack rerollItem(ActivityConfiguration config, Messages messages, PlayerData data, Player player) {
        int perDay = config.rerollsPerDay();
        String lore;
        if (perDay <= 0) {
            lore = messages.get("gui.reroll-lore-disabled");
        } else if (!player.hasPermission("activity.reroll")) {
            lore = messages.get("gui.reroll-lore-locked");
        } else if (manager.rerollPaidPoints(data) > config.rerollMaxPoints()) {
            lore = messages.get("gui.reroll-lore-too-late", Arg.text("points", config.rerollMaxPoints()));
        } else {
            lore = messages.get("gui.reroll-lore-left",
                Arg.text("left", Math.max(0, perDay - data.rerolls())), Arg.text("max", perDay));
        }

        return item(Material.NETHER_STAR, messages.get("gui.reroll-name"), List.of(lore));
    }

    private ItemStack dailyBarItem(ActivityConfiguration config, Messages messages, PlayerData data) {
        int dailyPoints = Math.min(data.dailyPoints(), config.dailyMax());
        String bar = Bar.render(dailyPoints, config.dailyMax(), config.barLength());

        List<String> lore = new ArrayList<>(List.of(Utils.colorize(bar),
            dailyBarLore(messages, dailyPoints, config.dailyMax())));
        if (config.dailyPointMinutes() > 0) {
            lore.add(messages.get(data.dailyPointPaid() ? "gui.active-point-done" : "gui.active-point",
                Arg.text("points", config.dailyPoints()), Arg.text("target", config.dailyPointMinutes()),
                Arg.text("count", Math.min(data.activeMinutes(), config.dailyPointMinutes()))));
        }
        return item(Material.EXPERIENCE_BOTTLE,
            messages.get("gui.daily-bar-name", Arg.text("points", dailyPoints), Arg.text("max", config.dailyMax())),
            lore);
    }

    static String dailyBarLore(Messages messages, int dailyPoints, int dailyMax) {
        return messages.get(dailyPoints >= dailyMax ? "gui.daily-bar-lore-full" : "gui.daily-bar-lore",
            Arg.text("max", dailyMax), Arg.text("zone", Utils.serverZone()));
    }

    private ItemStack activityItem(ActivityConfiguration config, Messages messages, ActivityDef def, PlayerData data) {
        return item(iconStack(config, def.icon(), def.iconPath()), Utils.colorize(def.display()),
            activityLore(messages, def, data.count(def.id()), data.isUnpaid(def.id()),
                data.dailyPoints() >= config.dailyMax()));
    }

    static List<String> activityLore(Messages messages, ActivityDef def, int count) {
        return activityLore(messages, def, count, false, false);
    }

    /**
     * {@code unpaid}: a completion today paid nothing because today's points were full; a finished task then says so
     * instead of showing a full bar. {@code dayFull}: today's points are full, so an unfinished task pays nothing more.
     */
    static List<String> activityLore(Messages messages, ActivityDef def, int count, boolean unpaid, boolean dayFull) {
        List<String> lore = new ArrayList<>();
        for (String line : def.description()) {
            lore.add(Utils.colorize(line
                .replace("%every%", Integer.toString(def.every()))
                .replace("%points%", Integer.toString(def.points()))
                .replace("%daily-cap%", Integer.toString(def.dailyCap()))));
        }
        boolean finished = def.dailyCap() > 0 && def.worth(count) >= def.capPoints();
        String progress = progressBar(def, count);
        if (finished && unpaid) {
            lore.add(messages.get("gui.activity-lore-done-unpaid"));
        } else if (progress != null) {
            lore.add(messages.get("gui.activity-lore-progress", Arg.trusted("bar", progress)));
        }
        lore.add(def.dailyCap() > 0
            ? messages.get("gui.activity-lore-today-capped", Arg.text("today", def.completions(count)), Arg.text("cap", def.dailyCap()))
            : messages.get("gui.activity-lore-today", Arg.text("today", def.completions(count))));
        if (dayFull && !finished) {
            lore.add(messages.get("gui.activity-lore-day-full"));
        }
        return lore;
    }

    static String progressBar(ActivityDef def, int count) {
        if (def.dailyCap() > 0 && def.worth(count) >= def.capPoints()) {
            return Bar.render(1, 1, PROGRESS_BAR_LENGTH);
        }
        if (def.every() > 1) {
            return Bar.render(count % def.every(), def.every(), PROGRESS_BAR_LENGTH);
        }
        return null;
    }

    private ItemStack iconStack(ActivityConfiguration config, Material icon, String iconPath) {
        ItemStack fromPath = fromPath(config, iconPath);
        if (fromPath != null && !fromPath.getType().isAir()) {
            return fromPath;
        }
        return new ItemStack(icon);
    }

    private ItemStack fromPath(ActivityConfiguration config, String iconPath) {
        return fromPath(iconPath, config.itemPathsUsable(), config.itemsAdderUsable(),
            path -> TLibsItems.item(path), id -> ItemsAdderItems.item(id));
    }

    static ItemStack fromPath(String iconPath, boolean tlibs, boolean ia,
                              Function<String, ItemStack> tlibsItems,
                              Function<String, ItemStack> iaItems) {
        if (iconPath == null) {
            return null;
        }
        if (ItemPath.isItemsAdderPath(iconPath)) {
            String id = ItemPath.itemsAdderId(iconPath);
            return id != null && ia ? iaItems.apply(id) : null;
        }
        return tlibs ? tlibsItems.apply(iconPath) : null;
    }

    private ItemStack item(Material material, String name, List<String> lore) {
        return item(new ItemStack(material), name, lore);
    }

    // Keep the existing legacy text representation, formatting, and exact-string comparisons.
    @SuppressWarnings("deprecation")
    private ItemStack item(ItemStack stack, String name, List<String> lore) {
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            meta.setLore(lore);
            meta.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_STORED_ENCHANTS);
            meta.setAttributeModifiers(ImmutableMultimap.of());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof Marker)) {
            return;
        }
        event.setCancelled(true);

        if (event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }

        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }

        if (!player.hasPermission("activity.use")) {
            return;
        }

        if (event.getRawSlot() == BAR_SLOT) {
            clickSound(player);
            claim(player, event);
            return;
        }

        if (event.getRawSlot() == REFERRAL_SLOT && referralShown(player)) {
            clickSound(player);
            manager.referrals().runNextTick(() -> {
                if (player.isOnline()) {
                    referralOpener.accept(player);
                }
            });
            return;
        }

        if (event.getRawSlot() == RETURN_SLOT) {
            if (returnItem(manager.getConfiguration().messages(), player) != null) {
                clickSound(player);
                clickReturn(player, event.getView().getTopInventory());
            }
            return;
        }

        if (event.getRawSlot() == REROLL_SLOT) {
            clickSound(player);
            reroll(player, event);
            return;
        }

        int task = taskSlot(event.getRawSlot());
        if (task < 0) {
            return;
        }

        ActivityManager.Reveal reveal = revealTask(player, task);
        if (reveal.revealedId() != null) {
            clickSound(player);
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
        } else if (!reveal.drawChanged()) {
            if (manager.runClickCommands(player, task)) {
                clickSound(player);
            }
            return;
        }

        ActivityConfiguration config = manager.getConfiguration();
        PlayerData data = manager.tasks(player.getUniqueId());
        // A reveal can pay held credit, so the bars are repainted with the tasks.
        repaintAll(event.getView().getTopInventory(), config, data, player);
    }

    ActivityManager.Reveal revealTask(Player player, int task) {
        ActivityManager.Reveal reveal = manager.reveal(player.getUniqueId(), task);
        if (reveal.revealedId() != null) {
            manager.claimDailyReward(player);
        }
        return reveal;
    }

    private void repaintAll(Inventory top, ActivityConfiguration config, PlayerData data, Player player) {
        Messages messages = config.messages();
        top.setItem(DAILY_BAR_SLOT, dailyBarItem(config, messages, data));
        top.setItem(REROLL_SLOT, rerollItem(config, messages, data, player));
        top.setItem(BAR_SLOT, barItem(config, messages, data, player));
        top.setItem(RETURN_SLOT, orFiller(returnItem(messages, player), messages));
        for (int slot = 0; slot < TASK_SLOTS.length; slot++) {
            top.setItem(TASK_SLOTS[slot], taskOrFiller(config, data, slot));
        }
    }

    private void reroll(Player player, InventoryClickEvent event) {
        ActivityConfiguration config = manager.getConfiguration();
        Messages messages = config.messages();

        // Disabled rerolls still report DISABLED before the permission check.
        // The manager returns it before reading or changing player data.
        if (config.rerollsPerDay() > 0 && !player.hasPermission("activity.reroll")) {
            messages.send(player, "reroll-locked");
            return;
        }

        switch (manager.reroll(player.getUniqueId())) {
            case DISABLED -> messages.send(player, "reroll-disabled");
            case FAILED -> messages.send(player, "reroll-failed");
            case NONE_LEFT -> messages.send(player, "reroll-none-left");
            case TOO_LATE -> messages.send(player, "reroll-too-late", Arg.text("points", config.rerollMaxPoints()));
            case DONE -> {
                messages.send(player, "reroll-done");
                repaintAll(event.getView().getTopInventory(), config,
                    manager.getStore().get(player.getUniqueId()), player);
            }
        }
    }

    private ItemStack taskOrFiller(ActivityConfiguration config, PlayerData data, int slot) {
        Messages messages = config.messages();
        return orFiller(taskItem(config, messages, data, slot), messages);
    }

    private ItemStack orFiller(ItemStack item, Messages messages) {
        return item != null ? item : filler(messages);
    }

    private ItemStack filler(Messages messages) {
        return item(Material.GRAY_STAINED_GLASS_PANE, messages.get("gui.filler-name"), List.of());
    }

    static int taskSlot(int rawSlot) {
        for (int slot = 0; slot < TASK_SLOTS.length; slot++) {
            if (TASK_SLOTS[slot] == rawSlot) {
                return slot;
            }
        }
        return -1;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        manager.forgetClickCooldown(event.getPlayer().getUniqueId());
    }

    private static void clickSound(Player player) {
        player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BIT, 1f, 1f);
    }

    private void claim(Player player, InventoryClickEvent event) {
        ActivityConfiguration config = manager.getConfiguration();
        if (manager.claim(player) == 0) {
            return;
        }
        event.getView().getTopInventory().setItem(BAR_SLOT,
            barItem(config, config.messages(), manager.getStore().get(player.getUniqueId()), player));
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof Marker)) {
            return;
        }
        for (int rawSlot : event.getRawSlots()) {
            if (rawSlot < SIZE) {
                event.setCancelled(true);
                return;
            }
        }
    }
}
