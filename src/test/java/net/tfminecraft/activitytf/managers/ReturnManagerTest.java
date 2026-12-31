package net.tfminecraft.activitytf.managers;

import net.tfminecraft.activitytf.config.ReturnConfiguration;
import net.tfminecraft.activitytf.gui.ActivityGui;
import net.tfminecraft.activitytf.managers.ReferralFixture.TestPlayer;
import net.tfminecraft.activitytf.managers.ReturnManager.Claim;
import net.tfminecraft.activitytf.models.PlayerData;
import net.tfminecraft.activitytf.models.ReturnData;
import net.tfminecraft.activitytf.models.ReturnData.Phase;
import net.tfminecraft.activitytf.models.ReturnGoal;
import net.tfminecraft.activitytf.models.RewardEntry;
import net.tfminecraft.activitytf.store.ReturnStore;
import net.tfminecraft.activitytf.testsupport.Lines;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReturnManagerTest {

    private static final int SLOT = 21;
    private static final long DAY = Duration.ofDays(1).toMillis();
    private static final long OLD = ReferralFixture.millis(LocalDateTime.of(2026, 9, 20, 12, 0));
    // After playtime started to be counted, so both kinds of history exist.
    private static final long START = ReferralFixture.millis(LocalDateTime.of(2026, 12, 1, 12, 0));

    private static final String CONFIG = """
        enabled: true
        away-days: 28
        active-hours: 10
        history-from: "2026-10-25"
        every-days: 90
        start-after-minutes: 30
        window-days: 7
        claim-days: 7
        task-multiplier: 2
        normal-tasks: [vote, playtime]
        goals:
          minutes: {target: 60, reward: {display: "Gold", items: [{item: GOLD_INGOT, amount: 50}]}}
          tasks: {target: 3, reward: {pool: act}}
          days: {target: 3, day-minutes: 20, reward: {pool: act, draws: 1}}
          points: {target: 20, reward: {pool: pool_skin}}
          all: {reward: {pool: act, draws: 2}}
        """;

    private static final String REWARDS = """
        rewards:
          multiplier: 2
          multiplier-pools: [pool_act1, pool_act2]
          drops: {drop_1: %s, drop_2: pool_skin}
          pool_act1: [{weight: 1, display: "Iron", items: [{item: IRON_INGOT, amount: 7}]}]
          pool_act2: [{weight: 1, display: "Diamond", items: [{item: DIAMOND, amount: 5}]}]
          pool_skin: [{weight: 1, display: "Paper", items: [{item: PAPER, amount: 1}]}]
        """;

    private ReferralFixture fixture;
    private ReturnManager returns;
    private Path folder;

    @BeforeEach
    void start() throws Exception {
        fixture = ReferralFixture.start();
        fixture.clock.set(START);
        returns = fixture.manager.returns();
        folder = fixture.plugin.getDataFolder().toPath();
        rewards("pool_act1");
        config(CONFIG);
    }

    @AfterEach
    void stop() throws Exception {
        fixture.stop();
    }

    private void config(String yaml) throws IOException {
        Files.writeString(folder.resolve(ReturnConfiguration.FILE), yaml);
        fixture.manager.reload();
    }

    private void rewards(String first) throws Exception {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(folder.resolve("config.yml").toFile());
        YamlConfiguration rewards = new YamlConfiguration();
        rewards.loadFromString(REWARDS.formatted(first));
        config.set("rewards", rewards.get("rewards"));
        config.set("gui.pool-names.pool_act1", "Act materials");
        config.save(folder.resolve("config.yml").toFile());
        fixture.manager.reload();
        assertTrue(fixture.manager.getConfiguration().applyRewardsNow());
    }

    /** Someone from before playtime was counted who was away for {@code days}. */
    private TestPlayer back(String name, int days) {
        return fixture.join(name, "10.0.0.1", OLD, fixture.clock.get() - days * DAY);
    }

    private TestPlayer rejoin(TestPlayer player, long awayMillis) {
        player.disconnect();
        fixture.clock.addAndGet(awayMillis);
        return fixture.join(player.getName(), "10.0.0.1", OLD, 0);
    }

    private ReturnData data(Player player) {
        return returns.getStore().peek(player.getUniqueId());
    }

    private Phase phase(Player player) {
        return returns.phase(player.getUniqueId());
    }

    private void play(Player player, int minutes) {
        for (int minute = 0; minute < minutes; minute++) {
            fixture.clock.addAndGet(60_000L);
            fixture.referrals.noteActive(player.getUniqueId());
            returns.tick();
        }
    }

    private static List<String> said(TestPlayer player) {
        List<String> lines = new ArrayList<>();
        for (String line = player.nextMessage(); line != null; line = player.nextMessage()) {
            lines.add(Lines.plain(line));
        }
        return lines;
    }

    private static boolean heard(TestPlayer player, String part) {
        return said(player).stream().anyMatch(line -> line.contains(part));
    }

    private List<String> reminded(TestPlayer player) {
        said(player);
        fixture.clock.addAndGet(5000L);
        returns.remind();
        return said(player);
    }

    private static int count(Player player, Material material) {
        int count = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            count += stack != null && stack.getType() == material ? stack.getAmount() : 0;
        }
        return count;
    }

    private void tmpBlocked(boolean blocked) throws IOException {
        Path tmp = folder.resolve(ReturnStore.FILE + ".tmp");
        if (blocked) {
            Files.createDirectories(tmp.resolve("keep"));
        } else {
            Files.delete(tmp.resolve("keep"));
            Files.delete(tmp);
        }
    }

    /** Starts the week and reaches every goal, claiming none. */
    private void reachEverything(TestPlayer player) {
        assertTrue(returns.start(player));
        for (int day = 0; day < 3; day++) {
            play(player, 20);
            fixture.clock.addAndGet(DAY);
        }
        for (String task : List.of("cook_dish", "geiger", "instrument")) {
            returns.onProgress(player.getUniqueId(), task, 0, true);
        }
        returns.onProgress(player.getUniqueId(), "vote", 20, true);
    }

    // ---- who gets the offer ------------------------------------------------------------------

    @Test
    void onlyAReturnAfterTwentyEightDaysIsOffered() {
        assertEquals(Phase.NONE, phase(back("Short", 27)));
        TestPlayer back = back("Back", 28);
        assertEquals(Phase.OFFERED, phase(back));
        assertEquals(Phase.NONE, phase(fixture.join("New", null)), "a first join is not a return");
        assertEquals(Phase.NONE, returns.phase(UUID.randomUUID()));
        assertEquals(0, data(back).startedAt());
    }

    @Test
    void accountsFromTheCountedTimeNeedTenActiveHours() {
        long from = ReferralFixture.millis(LocalDateTime.of(2026, 10, 25, 0, 0));
        long left = START - 30 * DAY;
        for (int minutes : new int[] {599, 600}) {
            UUID uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:P" + minutes).getBytes());
            returns.getStore().put(uuid, new ReturnData(from, left, minutes));
            assertEquals(minutes == 600 ? Phase.OFFERED : Phase.NONE, phase(fixture.join("P" + minutes, null)));
        }
        returns.getStore().put(UUID.nameUUIDFromBytes("OfflinePlayer:Early".getBytes()),
            new ReturnData(from - 1, left, 0));
        assertEquals(Phase.OFFERED, phase(fixture.join("Early", null)));
    }

    @Test
    void referralPlaytimeIsTheFirstHistory() throws Exception {
        config("enabled: false\n");
        TestPlayer player = fixture.join("Alice", "10.0.0.1");
        fixture.referrals.setMinutes(player.getUniqueId(), 700);
        player.disconnect();
        assertNull(data(player));
        config(CONFIG);
        assertEquals(700, data(player).activeMinutes());
        assertEquals(START, data(player).lastSeen());
        config(CONFIG);
        assertEquals(700, data(player).activeMinutes(), "copied once");

        fixture.clock.addAndGet(28 * DAY);
        assertEquals(Phase.OFFERED, phase(fixture.join("Alice", "10.0.0.1")));
    }

    @Test
    void playingWhileReturnWeeksAreOffIsNoAbsence() throws Exception {
        TestPlayer player = back("Back", 5);
        player.disconnect();
        config("enabled: false\n");
        fixture.clock.addAndGet(40 * DAY);
        long left = fixture.clock.get();
        fixture.clock.addAndGet(DAY);
        config(CONFIG);
        assertEquals(Phase.NONE, phase(fixture.join("Back", "10.0.0.1", OLD, left)));
    }

    @Test
    void theAbsenceStartsWhenTheLastSessionEnded() throws Exception {
        UUID uuid = UUID.nameUUIDFromBytes("OfflinePlayer:Late".getBytes());
        long login = START - 28 * DAY;
        returns.getStore().put(uuid, new ReturnData(OLD, login, 0));
        TestPlayer late = fixture.join("Late", null, OLD, login + 8 * DAY / 24);
        assertEquals(Phase.NONE, phase(late));
    }

    @Test
    void aShortLookLeavesTheOfferAndNeverStacksASecondOne() {
        TestPlayer player = back("Back", 40);
        play(player, 12);
        for (int visit = 0; visit < 3; visit++) {
            player = rejoin(player, 30 * DAY);
            assertEquals(Phase.OFFERED, phase(player));
            assertEquals(12, data(player).minutes(), "the buffer is kept");
        }
        play(player, 17);
        assertEquals(Phase.OFFERED, phase(player));
        play(player, 1);
        assertEquals(Phase.OPEN, phase(player));
        assertEquals(1, fixture.logs.stream().filter(line -> line.contains("action=offer")).count());
    }

    @Test
    void theNextWeekNeedsNinetyDaysAndAnotherAbsence() {
        TestPlayer player = back("Back", 28);
        assertTrue(returns.start(player));
        play(player, 60);
        assertEquals(Claim.CLAIMED, returns.claim(player));
        long started = data(player).startedAt();

        player = rejoin(player, 40 * DAY);
        assertEquals(Phase.NONE, phase(player), "away long enough, but too soon after the last week");
        fixture.clock.set(started + 90 * DAY - 28 * DAY);
        data(player).seen(fixture.clock.get());
        player = rejoin(player, 28 * DAY - 1);
        assertEquals(Phase.NONE, phase(player));
        fixture.clock.set(started + 90 * DAY);
        data(player).seen(started + 62 * DAY);
        player.disconnect();
        data(player).seen(started + 62 * DAY);
        player = fixture.join("Back", null, OLD, 0);
        assertEquals(Phase.OFFERED, phase(player));
        assertFalse(data(player).claimed(ReturnGoal.MINUTES), "a new week starts clean");
        assertEquals(0, data(player).progress(ReturnGoal.POINTS));
    }

    @Test
    void aClockSetBackIsNoAbsence() {
        TestPlayer player = back("Back", 5);
        player = rejoin(player, -100 * DAY);
        assertEquals(Phase.NONE, phase(player));
    }

    // ---- the week ----------------------------------------------------------------------------

    @Test
    void itStartsAfterThirtyActiveMinutesWhichStillCount() {
        TestPlayer player = back("Back", 28);
        returns.tick();
        assertEquals(0, data(player).minutes(), "joining alone is not activity");
        play(player, 30);
        assertEquals(Phase.OPEN, phase(player));
        assertTrue(heard(player, "Your return week has started!"));
        assertEquals(30, data(player).progress(ReturnGoal.MINUTES));
        assertEquals(1, data(player).progress(ReturnGoal.DAYS), "today already has its 20 minutes");
        assertEquals(data(player).startedAt() + 7 * DAY, data(player).endsAt());

        fixture.clock.addAndGet(Duration.ofMinutes(6).toMillis());
        returns.tick();
        assertEquals(30, data(player).progress(ReturnGoal.MINUTES), "AFK time does not count");
        play(player, 30);
        assertTrue(heard(player, "Return Goal Done! 60 active minutes."));
        assertFalse(returns.start(player), "it only starts once");
    }

    @Test
    void daysNeedTwentyMinutesEachOnTheirOwnDay() {
        TestPlayer player = back("Back", 28);
        play(player, 10);
        assertTrue(returns.start(player));
        assertEquals(0, data(player).progress(ReturnGoal.DAYS));
        play(player, 9);
        fixture.clock.addAndGet(DAY);
        play(player, 19);
        assertEquals(0, data(player).progress(ReturnGoal.DAYS), "minutes of two days do not add up");
        play(player, 5);
        assertEquals(1, data(player).progress(ReturnGoal.DAYS));
    }

    @Test
    void tasksProgressTwiceAsFastButCapsVotingAndStaffStayNormal() {
        TestPlayer player = back("Back", 28);
        UUID uuid = player.getUniqueId();
        assertEquals(1, returns.boosted(uuid, "cook_dish", 1), "nothing before the start");
        assertTrue(returns.start(player));
        assertEquals(2, returns.boosted(uuid, "cook_dish", 1));
        assertEquals(1, returns.boosted(uuid, "vote", 1));
        assertEquals(1, returns.boosted(uuid, "playtime", 1));
        assertEquals(-3, returns.boosted(uuid, "cook_dish", -3));
        assertEquals(Integer.MAX_VALUE, returns.boosted(uuid, "cook_dish", Integer.MAX_VALUE));

        PlayerData tasks = fixture.manager.tasks(uuid);
        String id = tasks.tasks().stream().filter(task -> !List.of("vote", "playtime").contains(task))
            .findFirst().orElseThrow();
        tasks.markRevealed(id);
        fixture.manager.recordAction(uuid, id, 1_000_000);
        int earned = tasks.points();
        assertTrue(earned > 0 && earned <= fixture.manager.getConfiguration().activity(id).capPoints());
        assertEquals(earned, data(player).progress(ReturnGoal.POINTS));
        assertEquals(1, data(player).progress(ReturnGoal.TASKS));
        fixture.manager.recordAction(uuid, id, 1);
        fixture.manager.recordAction(uuid, "no_such_task", 1);
        assertEquals(1, data(player).progress(ReturnGoal.TASKS), "the same task counts once");

        fixture.manager.recordPoints(uuid, 5);
        fixture.manager.recordAdmin(uuid, id, 1, true);
        assertEquals(earned, data(player).progress(ReturnGoal.POINTS), "points from staff are not earned");

        fixture.clock.addAndGet(7 * DAY);
        assertEquals(1, returns.boosted(uuid, "cook_dish", 1), "nothing after the end");
    }

    @Test
    void theWeeklyResetKeepsReturnProgressAndPointsFromOfflineVotesCount() {
        TestPlayer player = back("Back", 28);
        assertTrue(returns.start(player));
        returns.onProgress(player.getUniqueId(), "vote", 12, true);
        fixture.manager.getStore().get(player.getUniqueId()).reset("2020-01-06", "2020-01-06");
        player.disconnect();
        returns.onProgress(player.getUniqueId(), "vote", 8, true);
        assertEquals(20, data(player).progress(ReturnGoal.POINTS));
        assertEquals(0, data(player).progress(ReturnGoal.TASKS), "voting is not one of the different tasks");
        assertEquals(List.of(ReturnGoal.POINTS), returns.claimable(data(player)));
    }

    // ---- claims ------------------------------------------------------------------------------

    @Test
    void everyGoalPaysOnceWithSingleDraws() {
        TestPlayer player = back("Back", 28);
        reachEverything(player);
        assertTrue(heard(player, "All other goals done"));
        assertEquals(Claim.CLAIMED, returns.claim(player));
        assertEquals(50, count(player, Material.GOLD_INGOT));
        assertEquals(4 * 7, count(player, Material.IRON_INGOT), "four single draws, not multiplied");
        assertEquals(1, count(player, Material.PAPER));
        assertEquals(Claim.NOTHING, returns.claim(player));
        assertEquals(4 * 7, count(player, Material.IRON_INGOT));
        assertEquals(6, fixture.logs.stream().filter(line -> line.contains("result=paid")).count());
    }

    @Test
    void aNewActPaysItsOwnPoolWithoutChangingTheProgramme() throws Exception {
        TestPlayer player = back("Back", 28);
        reachEverything(player);
        rewards("pool_act2");
        assertEquals(Claim.CLAIMED, returns.claim(player));
        assertEquals(0, count(player, Material.IRON_INGOT));
        assertEquals(20, count(player, Material.DIAMOND));
    }

    @Test
    void aFirstRewardWithoutAPoolLeavesActGoalsClaimable() throws Exception {
        TestPlayer player = back("Back", 28);
        reachEverything(player);
        rewards("'{item: BREAD, amount: 1}'".replace("'", ""));
        assertEquals(Claim.UNCONFIGURED, returns.claim(player));
        assertEquals(50, count(player, Material.GOLD_INGOT), "goals before it were paid");
        assertFalse(data(player).claimed(ReturnGoal.TASKS));
        assertTrue(heard(player, "Rewards are not configured"));
    }

    @Test
    void aGoalWithoutAConfiguredRewardDoesNotHoldUpTheOthers() throws Exception {
        TestPlayer player = back("Back", 28);
        reachEverything(player);
        config(CONFIG.replace("pool: pool_skin", "pool: pool_gone"));
        assertEquals(Claim.UNCONFIGURED, returns.claim(player));
        assertTrue(heard(player, "Rewards are not configured"));
        assertFalse(data(player).claimed(ReturnGoal.POINTS));
        assertEquals(4 * 7, count(player, Material.IRON_INGOT), "the goals after it were paid");
        config(CONFIG);
        assertEquals(Claim.CLAIMED, returns.claim(player));
        assertEquals(1, count(player, Material.PAPER));
        assertEquals(4 * 7, count(player, Material.IRON_INGOT));
    }

    @Test
    void claimsSurviveARestartAndCannotBeRepeated() throws Exception {
        TestPlayer player = back("Back", 28);
        reachEverything(player);
        assertEquals(Claim.CLAIMED, returns.claim(player));
        ReturnData before = data(player);
        returns.shutdown();
        assertNull(data(player));
        returns.reload();
        ReturnData after = data(player);
        for (ReturnGoal goal : ReturnGoal.values()) {
            assertTrue(after.claimed(goal), goal.key());
            assertEquals(before.progress(goal), after.progress(goal), goal.key());
        }
        assertEquals(before.endsAt(), after.endsAt());
        assertEquals(Claim.NOTHING, returns.claim(player));

        returns.shutdown();
        Files.writeString(folder.resolve(ReturnStore.FILE),
            Files.readString(folder.resolve(ReturnStore.FILE)).replace("- minutes", "- unknown"));
        returns.reload();
        assertFalse(data(player).claimed(ReturnGoal.MINUTES), "unknown goals are ignored");
    }

    @Test
    void anOfferSurvivesARestartWithItsMinutes() {
        TestPlayer player = back("Back", 28);
        play(player, 12);
        returns.shutdown();
        returns.reload();
        assertEquals(Phase.OFFERED, phase(player));
        assertEquals(12, data(player).minutes());
        play(player, 18);
        assertEquals(1, data(player).progress(ReturnGoal.DAYS));
    }

    @Test
    void nothingIsPaidWithoutRoomInTheMenuWorldOrWhenSavingFails() throws Exception {
        TestPlayer player = back("Back", 28);
        reachEverything(player);
        for (int slot = 0; slot < 36; slot++) {
            player.getInventory().setItem(slot, new ItemStack(Material.STONE, 64));
        }
        assertEquals(Claim.NO_ROOM, returns.claim(player));
        assertTrue(heard(player, "Your inventory is too full"));
        player.getInventory().clear();

        Location world = player.getLocation();
        player.setLocation(new Location(fixture.server.getWorld("character_selection"), 0, 5, 0));
        assertEquals(Claim.WRONG_WORLD, returns.claim(player));
        assertTrue(heard(player, "Play a character first"));
        player.setLocation(world);

        tmpBlocked(true);
        assertEquals(Claim.FAILED, returns.claim(player));
        assertTrue(heard(player, "could not be handed over"));
        tmpBlocked(false);
        assertEquals(0, count(player, Material.GOLD_INGOT));
        assertEquals(Claim.CLAIMED, returns.claim(player));
    }

    @Test
    void aRewardThatCannotBeHandedOverStaysClaimable() throws Exception {
        TestPlayer player = back("Back", 28);
        reachEverything(player);
        config(CONFIG.replace("items: [{item: GOLD_INGOT, amount: 50}]", "items: [{item: m.currency.gold_coin}]"));
        assertEquals(Claim.FAILED, returns.claim(player));
        assertFalse(data(player).claimed(ReturnGoal.MINUTES));
        assertTrue(Files.readString(folder.resolve(ReturnStore.FILE)).contains("claimed: []"), "saved at once");
        assertTrue(fixture.logs.stream().anyMatch(line -> line.contains("paid 0 of 1 rewards")));
    }

    @Test
    void aHalfPaidRewardIsNotPaidAgain() throws Exception {
        TestPlayer player = back("Back", 28);
        reachEverything(player);
        config(CONFIG.replace("tasks: {target: 3, reward: {pool: act}}",
            "tasks: {target: 3, reward: {pool: act, draws: 3}}"));
        // The third draw finds an item that no longer exists (the slot check reads the pool once first).
        int[] left = {3};
        TestManagers.pool(fixture.manager, "pool_act1", new AbstractList<>() {
            @Override public RewardEntry get(int index) {
                return new RewardEntry(1, "Iron", List.of(), new AbstractList<>() {
                    @Override public RewardEntry.Item get(int item) {
                        return new RewardEntry.Item(left[0]-- > 0 ? "IRON_INGOT" : "m.materials.gone", 7);
                    }
                    @Override public int size() { return 1; }
                });
            }
            @Override public int size() { return 1; }
        });
        assertEquals(Claim.FAILED, returns.claim(player));
        assertEquals(14, count(player, Material.IRON_INGOT));
        assertTrue(data(player).claimed(ReturnGoal.TASKS));
        assertTrue(fixture.logs.stream().anyMatch(line -> line.contains("paid 2 of 3 rewards")
            && line.contains("the rest is owed")));
    }

    @Test
    void reachedGoalsCanBeClaimedForSevenDaysAfterTheWeek() {
        TestPlayer player = back("Back", 28);
        assertTrue(returns.start(player));
        play(player, 60);
        fixture.clock.set(data(player).endsAt());
        assertEquals(Phase.CLAIMING, phase(player));
        play(player, 60);
        assertEquals(60, data(player).progress(ReturnGoal.MINUTES), "nothing counts after the week");
        assertTrue(reminded(rejoin(player, 1000)).stream().anyMatch(line -> line.contains("Your return week is over")));
        fixture.clock.set(data(player).endsAt() + 7 * DAY);
        assertEquals(Phase.NONE, phase(player));
        assertEquals(Claim.NOTHING, returns.claim(player));
    }

    // ---- telling the player ------------------------------------------------------------------

    @Test
    void everyJoinExplainsWhereTheReturnWeekStands() {
        TestPlayer player = back("Back", 28);
        returns.remind();
        assertFalse(heard(player, "Welcome back!"), "not among the join messages");
        Location world = player.getLocation();
        player.setLocation(new Location(fixture.server.getWorld("character_selection"), 0, 5, 0));
        assertEquals(List.of(), reminded(player), "not while picking a character");
        player.setLocation(world);
        List<String> offer = reminded(player);
        assertTrue(String.join(" ", offer).contains("not started yet"), offer.toString());
        assertTrue(String.join(" ", offer).contains("30 more active minutes"), offer.toString());
        assertEquals(List.of(), reminded(player), "once per join");

        play(player, 12);
        player = rejoin(player, DAY);
        assertTrue(String.join(" ", reminded(player)).contains("18 more active minutes"));

        assertTrue(returns.start(player));
        player = rejoin(player, 1000);
        assertTrue(reminded(player).stream().anyMatch(line -> line.contains("6d 23h left, with 0 of 5 goals")));
        play(player, 60);
        player = rejoin(player, 6 * DAY + DAY / 2);
        List<String> running = reminded(player);
        assertTrue(running.get(0).contains("10h left, with 1 of 5"), running.toString());
        assertTrue(running.get(1).contains("Return Reward Ready!"), running.toString());

        returns.claim(player);
        player = rejoin(player, DAY);
        assertEquals(List.of(), reminded(player), "nothing left to claim");
        player = rejoin(player, 20 * DAY);
        assertEquals(List.of(), reminded(player));
        player.disconnect();
        returns.remind();
    }

    // ---- the menu ----------------------------------------------------------------------------

    private static String text(ItemStack item) {
        List<String> lines = new ArrayList<>(List.of(item.getItemMeta().getDisplayName()));
        lines.addAll(item.getItemMeta().getLore() == null ? List.of() : item.getItemMeta().getLore());
        return Lines.plain(String.join("\n", lines));
    }

    private void click(ActivityGui gui, TestPlayer player) {
        gui.onClick(new InventoryClickEvent(player.getOpenInventory(), InventoryType.SlotType.CONTAINER, SLOT,
            ClickType.LEFT, InventoryAction.PICKUP_ALL));
    }

    @Test
    void theMenuStartsTheWeekShowsProgressAndClaims() {
        ActivityGui gui = new ActivityGui(fixture.manager);
        TestPlayer nobody = back("Nobody", 3);
        nobody.openInventory(gui.build(nobody));
        click(gui, nobody);
        assertEquals(Material.GRAY_STAINED_GLASS_PANE, nobody.getOpenInventory().getItem(SLOT).getType());

        TestPlayer player = back("Back", 28);
        Inventory menu = gui.build(player);
        player.openInventory(menu);
        String offer = text(menu.getItem(SLOT));
        assertTrue(offer.contains("not started yet") && offer.contains("Click to start"), offer);
        assertTrue(offer.contains("60 active minutes\n   Reward: Gold"), offer);
        assertTrue(offer.contains("Reward: 2x Act materials"), offer);
        assertTrue(offer.contains("a random reward"), offer);

        click(gui, player);
        assertEquals(Phase.OPEN, phase(player));
        play(player, 60);
        player.openInventory(gui.build(player));
        String open = text(player.getOpenInventory().getItem(SLOT));
        assertTrue(open.contains("Time left: 6d 23h"), open);
        assertTrue(open.contains("✔ 60 active minutes") && open.contains("activity points earned: 0/20"), open);
        assertTrue(open.contains("Click to claim 1"), open);
        click(gui, player);
        assertEquals(50, count(player, Material.GOLD_INGOT));
        assertTrue(text(player.getOpenInventory().getItem(SLOT)).contains("60 active minutes (claimed)"));

        returns.onProgress(player.getUniqueId(), "vote", 20, true);
        fixture.clock.set(data(player).endsAt());
        String over = text(gui.build(player).getItem(SLOT));
        assertTrue(over.contains("The week is over"), over);
        assertEquals(Claim.CLAIMED, returns.claim(player));
        assertEquals(Material.GRAY_STAINED_GLASS_PANE, gui.build(player).getItem(SLOT).getType());
    }

    @Test
    void staffSeeItInActivityCheck() {
        TestPlayer staff = fixture.join("Staff", null);
        staff.setOp(true);
        TestPlayer player = back("Back", 28);
        said(staff);
        staff.performCommand("activity check Back");
        assertTrue(heard(staff, "Return week: offered, last start never, minutes 0/60, tasks 0/3"));
        assertTrue(returns.start(player));
        play(player, 60);
        returns.claim(player);
        staff.performCommand("activity check Back");
        assertTrue(heard(staff, "claimed [minutes]"));
    }

    @Test
    void theDaysPointForBeingActiveCountsTowardsThePoints() {
        TestPlayer player = back("Back", 28);
        assertTrue(returns.start(player));
        for (int minute = 0; minute < 10; minute++) {
            fixture.manager.recordActiveMinute(player.getUniqueId());
        }
        assertEquals(1, data(player).progress(ReturnGoal.POINTS));
    }

    // ---- files and settings ------------------------------------------------------------------

    @Test
    void turnedOffItKeepsNothingAndTouchesNoFile() throws Exception {
        Files.deleteIfExists(folder.resolve(ReturnStore.FILE));
        returns.shutdown();
        Files.deleteIfExists(folder.resolve(ReturnStore.FILE));
        Files.delete(folder.resolve(ReturnConfiguration.FILE));
        fixture.manager.reload();
        assertTrue(Files.exists(folder.resolve(ReturnConfiguration.FILE)), "the default file is written");
        TestPlayer player = back("Back", 60);
        returns.tick();
        returns.onQuit(player.getUniqueId());
        assertEquals(Phase.NONE, phase(player));
        assertEquals(Claim.NOTHING, returns.claim(player));
        assertFalse(Files.exists(folder.resolve(ReturnStore.FILE)));
    }

    @Test
    void turningItOffWhileSavingFailsLosesNoProgress() throws Exception {
        TestPlayer player = back("Back", 28);
        play(player, 12);
        tmpBlocked(true);
        config("enabled: false\n");
        assertEquals(Phase.NONE, phase(player));
        tmpBlocked(false);
        config(CONFIG);
        assertEquals(Phase.OFFERED, phase(player));
        assertEquals(12, data(player).minutes());
    }

    @Test
    void aBrokenFileTurnsItOffUntilItIsFixed() throws Exception {
        TestPlayer player = back("Back", 28);
        returns.shutdown();
        String good = Files.readString(folder.resolve(ReturnStore.FILE));
        Files.writeString(folder.resolve(ReturnStore.FILE), "players: [");
        returns.reload();
        assertEquals(Phase.NONE, phase(player));
        returns.shutdown();
        assertEquals("players: [", Files.readString(folder.resolve(ReturnStore.FILE)), "never saved over");
        Files.writeString(folder.resolve(ReturnStore.FILE), good.replace("players:\n", "players:\n  nobody: {}\n"
            + "  " + UUID.randomUUID() + ": 5\n"));
        returns.reload();
        assertEquals(Phase.OFFERED, phase(player));
        assertEquals(2, fixture.logs.stream().filter(line -> line.startsWith("Skipping malformed entry")).count());
        Files.writeString(folder.resolve(ReturnStore.FILE), "saved-at: 1\n");
        returns.shutdown();
        Files.writeString(folder.resolve(ReturnStore.FILE), "saved-at: 1\n");
        returns.reload();
        assertNotNull(returns.getStore());
        assertTrue(returns.getStore().isLoaded());
    }

    @Test
    void timeTheServerWasDownIsNotTimeAway() {
        TestPlayer player = back("Back", 5);
        player.disconnect();
        UUID unknown = UUID.randomUUID();
        returns.getStore().put(unknown, new ReturnData(OLD, 0, 0));
        returns.shutdown();
        fixture.clock.addAndGet(40 * DAY);
        returns.reload();
        assertEquals(0, returns.getStore().peek(unknown).lastSeen());
        assertEquals(Phase.NONE, phase(fixture.join("Back", null, OLD, 0)));
    }

    @Test
    void changesAreSavedWithTheTimerAndAnOlderSnapshotNeverWins() throws Exception {
        TestPlayer player = back("Back", 28);
        fixture.server.getScheduler().performTicks(5 * 60 * 20 + 1);
        fixture.server.getScheduler().waitAsyncTasksFinished();
        // The mock scheduler can return before its worker thread has picked the save up.
        for (int wait = 0; wait < 500 && !Files.exists(folder.resolve(ReturnStore.FILE)); wait++) {
            Thread.sleep(10);
        }
        assertTrue(Files.readString(folder.resolve(ReturnStore.FILE)).contains(player.getUniqueId().toString()));
        assertTrue(returns.getStore().saveNow(START));
        // What a slow background save does when a claim was saved in the meantime.
        Method write = ReturnStore.class.getDeclaredMethod("write", YamlConfiguration.class, long.class);
        write.setAccessible(true);
        assertEquals(false, write.invoke(returns.getStore(), new YamlConfiguration(), 0L));
        assertTrue(Files.readString(folder.resolve(ReturnStore.FILE)).contains("saved-at: " + START));
        assertFalse(returns.getStore().isDirty());
    }

    @Test
    void badSettingsSwitchOffOnlyWhatTheyBreak() throws Exception {
        config(CONFIG.replace("history-from: \"2026-10-25\"", "history-from: soon")
            .replace("tasks: {target: 3, reward: {pool: act}}", "tasks: {target: 3}")
            .replace("points: {target: 20, reward: {pool: pool_skin}}", "points: {target: 20, reward: {pool: skins}}")
            .replace("items: [{item: GOLD_INGOT, amount: 50}]", "items: []"));
        assertEquals(List.of(ReturnGoal.DAYS, ReturnGoal.ALL),
            List.copyOf(returns.getConfiguration().goals().keySet()));
        assertEquals(Phase.NONE, phase(back("Back", 60)), "without a date everybody needs the hours");
        config("enabled: true\nhistory-from: ''\ngoals: {all: {reward: {pool: act}}}\n");
        assertFalse(returns.getConfiguration().enabled(), "'all' alone would be a free reward");
        assertTrue(fixture.logs.stream().anyMatch(line -> line.contains("has no usable goal")));
    }

    @Test
    void anUnknownPlayerOnlineIsSkippedByTheTimer() {
        TestPlayer player = back("Back", 28);
        returns.shutdown();
        returns.getStore().load(START);
        try {
            Files.deleteIfExists(folder.resolve(ReturnStore.FILE));
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        returns.getStore().load(START);
        returns.tick();
        assertNull(data(player));
    }

    @Test
    void theFirstRewardWithoutADropUsesTheDefaultPool() throws Exception {
        ReturnConfiguration config = returns.getConfiguration();
        YamlConfiguration file = YamlConfiguration.loadConfiguration(folder.resolve("config.yml").toFile());
        file.set("rewards.drops", null);
        file.save(folder.resolve("config.yml").toFile());
        fixture.manager.reload();
        assertTrue(fixture.manager.getConfiguration().applyRewardsNow());
        assertEquals("pool", config.poolName(config.goals().get(ReturnGoal.TASKS).reward()));
    }

    @Test
    void aRefusedCommandOnlyRewardRollsBackTheClaim() throws Exception {
        config(CONFIG.replace("items: [{item: GOLD_INGOT, amount: 50}]",
            "commands: [\"no-such-denar-command %player% 50\"]"));
        TestPlayer player = back("Back", 28);
        assertTrue(returns.start(player));
        play(player, 60);
        assertEquals(Claim.FAILED, returns.claim(player));
        assertFalse(data(player).claimed(ReturnGoal.MINUTES));
    }

    @Test
    void multiStackRewardsCheckRequiredInventorySlots() throws Exception {
        config(CONFIG.replace("items: [{item: GOLD_INGOT, amount: 50}]",
            "items: [{item: DIAMOND_SWORD, amount: 2}]"));
        TestPlayer player = back("Back", 28);
        assertTrue(returns.start(player));
        play(player, 60);
        for (int slot = 0; slot < 35; slot++) {
            player.getInventory().setItem(slot, new ItemStack(Material.STONE));
        }
        assertEquals(Claim.NO_ROOM, returns.claim(player));
        assertFalse(data(player).claimed(ReturnGoal.MINUTES));
        player.getInventory().setItem(34, null);
        assertEquals(Claim.CLAIMED, returns.claim(player));
        assertEquals(2, count(player, Material.DIAMOND_SWORD));
    }

    @Test
    void qualifyingDaysRecordedWhileOfferedSurviveAutoStart() {
        TestPlayer player = back("Back", 28);
        play(player, 20);
        assertEquals(Phase.OFFERED, phase(player));
        fixture.clock.addAndGet(DAY);
        play(player, 10);
        assertEquals(Phase.OPEN, phase(player));
        assertEquals(30, data(player).progress(ReturnGoal.MINUTES));
        assertEquals(1, data(player).progress(ReturnGoal.DAYS));
    }

    @Test
    void formattedDeadlineUsesThatInstantsTimeZoneName() {
        java.util.TimeZone before = java.util.TimeZone.getDefault();
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/London"));
            long winter = java.time.Instant.parse("2026-01-15T12:00:00Z").toEpochMilli();
            long summer = java.time.Instant.parse("2026-07-15T12:00:00Z").toEpochMilli();
            assertTrue(ReturnManager.time(winter).endsWith("GMT"), ReturnManager.time(winter));
            assertTrue(ReturnManager.time(summer).endsWith("BST"), ReturnManager.time(summer));
        } finally {
            java.util.TimeZone.setDefault(before);
        }
    }
}
