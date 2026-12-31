package net.tfminecraft.activitytf.managers;

import net.tfminecraft.activitytf.config.ActivityConfiguration;
import net.tfminecraft.activitytf.gui.ActivityGui;
import net.tfminecraft.activitytf.hooks.PlaceholderHook;
import net.tfminecraft.activitytf.managers.ReferralFixture.TestPlayer;
import net.tfminecraft.activitytf.models.PlayerData;
import net.tfminecraft.activitytf.store.KeptRewards;
import net.tfminecraft.activitytf.store.KeptRewards.Kept;
import net.tfminecraft.activitytf.store.PlayerStore;
import net.tfminecraft.activitytf.testsupport.Lines;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rewards reached but not claimed before the reset, and the day's point for being active. */
class KeptRewardsTest {

    // Milestones 10 to 40: two draws of iron, a fixed drop paid twice, paper, and whatever the test puts last.
    private static final String OLD = """
        multiplier: 2
        multiplier-pools: [pool_a]
        drops: {drop_1: pool_a, drop_2: "DIAMOND 3", drop_3: pool_skin, drop_4: pool_last}
        pool_a: [{weight: 1, display: "Iron", items: [{item: IRON_INGOT, amount: 7}]}]
        pool_skin: [{weight: 1, display: "Paper", items: [{item: PAPER, amount: 1}]}]
        pool_last: [{weight: 1, display: "Last", %s}]
        """;

    private static final String NEW = """
        multiplier: 1
        drops: {drop_1: pool_b, drop_2: pool_b, drop_3: pool_b, drop_4: pool_b}
        pool_b: [{weight: 1, display: "Gold", items: [{item: GOLD_INGOT, amount: 1}]}]
        """;

    private static final String EMERALD = "items: [{item: EMERALD, amount: 5}]";

    private ReferralFixture fixture;
    private Path folder;
    private String thisWeek;
    private String lastWeek;

    @BeforeEach
    void start() throws Exception {
        fixture = ReferralFixture.start();
        folder = fixture.plugin.getDataFolder().toPath();
        thisWeek = manager().getConfiguration().currentKeys().week();
        lastWeek = LocalDate.parse(thisWeek).minusWeeks(1).toString();
        rewards(OLD.formatted(EMERALD));
        manager().reload();
        assertTrue(manager().getConfiguration().applyRewardsNow());
    }

    @AfterEach
    void stop() throws Exception {
        fixture.stop();
    }

    private static ActivityManager manager() {
        return ActivityManager.getInstance();
    }

    private void rewards(String rewards) throws Exception {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(folder.resolve("config.yml").toFile());
        YamlConfiguration parsed = new YamlConfiguration();
        parsed.loadFromString(rewards);
        config.set("rewards", null);
        config.createSection("rewards", ActivityConfiguration.plainSection(parsed));
        config.set("bar.milestones", List.of(10, 20, 30, 40));
        config.save(folder.resolve("config.yml").toFile());
    }

    private static void set(Class<?> owner, Object target, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    /** As if everything so far happened last week and nobody has been on since the reset. */
    private void aWeekAgo() throws Exception {
        set(ActivityConfiguration.class, manager().getConfiguration(), "rewardWeek", lastWeek);
        Path lock = folder.resolve(ActivityConfiguration.REWARD_LOCK_FILE);
        Files.writeString(lock, Files.readString(lock).replace(thisWeek, lastWeek));
    }

    private void played(UUID uuid, int points, int claimed, String week) throws Exception {
        Field players = PlayerStore.class.getDeclaredField("players");
        players.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<UUID, PlayerData> map = (Map<UUID, PlayerData>) players.get(manager().getStore());
        map.put(uuid, new PlayerData(points, 0, week, week, claimed, Map.of()));
    }

    private TestPlayer join(String name) {
        TestPlayer player = fixture.join(name, null);
        said(player);
        return player;
    }

    private static List<String> said(TestPlayer player) {
        List<String> lines = new ArrayList<>();
        for (String line = player.nextMessage(); line != null; line = player.nextMessage()) {
            lines.add(Lines.plain(line));
        }
        return lines;
    }

    private static int count(Player player, Material material) {
        int count = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            count += stack != null && stack.getType() == material ? stack.getAmount() : 0;
        }
        return count;
    }

    private static int kept(Player player) {
        return manager().kept().count(player.getUniqueId());
    }

    private boolean logged(String part) {
        return fixture.logs.stream().anyMatch(line -> line != null && line.contains(part));
    }

    private void saving(String file, boolean works) throws IOException {
        Path tmp = folder.resolve(file + ".tmp");
        if (works) {
            Files.delete(tmp.resolve("keep"));
            Files.delete(tmp);
        } else {
            Files.createDirectories(tmp.resolve("keep"));
        }
    }

    private void restart() {
        fixture.server.getPluginManager().disablePlugin(fixture.plugin);
        fixture.server.getPluginManager().enablePlugin(fixture.plugin);
    }

    @Test
    void whatWasNotClaimedIsPaidLaterWithTheRewardsOfItsWeek() throws Exception {
        TestPlayer player = join("Late");
        aWeekAgo();
        played(player.getUniqueId(), 45, 0, lastWeek);
        UUID older = UUID.randomUUID();
        played(older, 45, 0, LocalDate.parse(lastWeek).minusWeeks(1).toString());
        UUID claimed = UUID.randomUUID();
        played(claimed, 25, 20, lastWeek);
        rewards(NEW);
        manager().reload();

        assertEquals(4, kept(player));
        assertEquals(0, manager().kept().count(older), "their week was over before this one");
        assertEquals(0, manager().kept().count(claimed));
        assertTrue(logged("The activity week of " + lastWeek + " is over: kept 4 unclaimed rewards for 1 players."));
        assertEquals(thisWeek, manager().getConfiguration().rewardWeek());
        assertEquals("GOLD_INGOT", manager().getConfiguration().rewardPool("pool_b").get(0).items().get(0).path());

        manager().onJoin(player);
        assertEquals(1, said(player).stream().filter(line ->
            line.contains("You still have 4 unclaimed reward(s) from earlier weeks")).count());
        assertEquals("4", new PlaceholderHook(manager()).onRequest(player, "claimable"));
        List<String> lore = new ActivityGui(manager()).build(player).getItem(5).getItemMeta().getLore().stream()
            .map(Lines::plain).toList();
        assertTrue(lore.stream().anyMatch(line -> line.contains("Click to claim 4 reward(s) from earlier weeks")));

        manager().getStore().get(player.getUniqueId()).addPoints(10, 50);
        assertEquals(5, manager().claim(player), "last week's four and this week's first");

        assertEquals(14, count(player, Material.IRON_INGOT));
        assertEquals(6, count(player, Material.DIAMOND));
        assertEquals(1, count(player, Material.PAPER));
        assertEquals(5, count(player, Material.EMERALD));
        assertEquals(1, count(player, Material.GOLD_INGOT));
        assertEquals(0, kept(player));
        assertEquals(0, manager().claim(player));
        String file = Files.readString(folder.resolve(KeptRewards.FILE));
        assertFalse(file.contains("IRON_INGOT"), "rewards nobody waits for leave the file");
        assertTrue(file.contains(lastWeek));
        assertFalse(new ActivityGui(manager()).build(player).getItem(5).getItemMeta().getLore().stream()
            .map(Lines::plain).anyMatch(line -> line.contains("earlier weeks")));
    }

    @Test
    void theFirstOneOnAfterTheResetEndsTheWeek() throws Exception {
        TestPlayer player = join("Late");
        aWeekAgo();
        played(player.getUniqueId(), 12, 0, lastWeek);

        assertEquals(1, manager().claim(player));

        assertEquals(14, count(player, Material.IRON_INGOT));
        assertEquals(0, manager().getStore().get(player.getUniqueId()).points());
    }

    @Test
    void aServerThatWasOffAcrossTheResetKeepsThemToo() throws Exception {
        TestPlayer player = join("Late");
        aWeekAgo();
        played(player.getUniqueId(), 20, 10, lastWeek);
        rewards(NEW);
        fixture.server.getPluginManager().disablePlugin(fixture.plugin);
        Path players = folder.resolve(PlayerStore.FILE);
        Files.writeString(players, Files.readString(players).replace(thisWeek, lastWeek));
        fixture.server.getPluginManager().enablePlugin(fixture.plugin);

        assertEquals(List.of(new Kept(lastWeek, 20)), manager().kept().of(player.getUniqueId()));
        assertEquals(thisWeek, manager().getConfiguration().rewardWeek());
        assertFalse(manager().getConfiguration().rewardsPending());

        restart();
        assertEquals(1, kept(player), "and they survive another restart");
        assertEquals(1, manager().claim(player));
        assertEquals(6, count(player, Material.DIAMOND));
        restart();
        assertEquals(0, kept(player));
    }

    @Test
    void aLowerBarMaxSinceTheResetDropsNoReward() throws Exception {
        TestPlayer player = join("Late");
        aWeekAgo();
        played(player.getUniqueId(), 45, 20, lastWeek);
        fixture.server.getPluginManager().disablePlugin(fixture.plugin);
        Path players = folder.resolve(PlayerStore.FILE);
        Files.writeString(players, Files.readString(players).replace(thisWeek, lastWeek));
        YamlConfiguration config = YamlConfiguration.loadConfiguration(folder.resolve("config.yml").toFile());
        config.set("bar.max", 25);
        config.set("bar.milestones", List.of(10, 20));
        config.save(folder.resolve("config.yml").toFile());
        fixture.server.getPluginManager().enablePlugin(fixture.plugin);

        assertEquals(List.of(new Kept(lastWeek, 30), new Kept(lastWeek, 40)),
            manager().kept().of(player.getUniqueId()));
        assertEquals(List.of(10, 20), manager().getConfiguration().milestones());
        assertEquals(25, manager().getConfiguration().barMax());
    }

    @Test
    void theOldLockStaysOnDiskUntilWhatTheWeekLeftIsSaved() throws Exception {
        TestPlayer player = join("Late");
        aWeekAgo();
        played(player.getUniqueId(), 12, 0, lastWeek);
        assertTrue(manager().getStore().saveNow());
        saving(KeptRewards.FILE, false);
        Path lock = folder.resolve(ActivityConfiguration.REWARD_LOCK_FILE);

        manager().getStore().get(player.getUniqueId());

        assertEquals(1, kept(player));
        assertEquals(thisWeek, manager().getConfiguration().rewardWeek());
        assertTrue(Files.readString(lock).contains(lastWeek), "a crash now ends the old week again");
        minutes(1);
        assertTrue(Files.readString(lock).contains(lastWeek));
        assertFalse(manager().getStore().saveNow(), "the reset points must not reach the disk before the rewards");
        assertTrue(Files.readString(folder.resolve(PlayerStore.FILE)).contains("points: 12"));
        rewards(NEW);
        manager().reload();
        assertTrue(manager().getConfiguration().rewardPool("pool_b").isEmpty(), "a reload keeps this week's rewards");

        saving(KeptRewards.FILE, true);
        minutes(1);
        assertTrue(Files.readString(lock).contains("IRON_INGOT"));
        assertTrue(manager().getStore().saveNow());
        assertTrue(Files.readString(lock).contains(thisWeek));
        assertTrue(Files.readString(folder.resolve(KeptRewards.FILE)).contains(player.getUniqueId().toString()));
    }

    @Test
    void aWeekWhosePlayersCouldNotBeReadIsNotOver() throws Exception {
        TestPlayer player = join("Late");
        aWeekAgo();
        set(PlayerStore.class, manager().getStore(), "loaded", false);

        manager().getStore().get(player.getUniqueId());
        minutes(1);

        Path lock = folder.resolve(ActivityConfiguration.REWARD_LOCK_FILE);
        assertTrue(Files.readString(lock).contains(lastWeek), "it ends at the start that can read them");
        assertFalse(Files.exists(folder.resolve(KeptRewards.FILE)));
        assertEquals(thisWeek, manager().getConfiguration().rewardWeek());
    }

    @Test
    void aCrashBetweenKeepingThemAndTheNewWeekKeepsThemOnce() throws Exception {
        TestPlayer player = join("Late");
        aWeekAgo();
        played(player.getUniqueId(), 20, 0, lastWeek);
        fixture.server.getPluginManager().disablePlugin(fixture.plugin);
        String players = Files.readString(folder.resolve(PlayerStore.FILE));
        String lock = Files.readString(folder.resolve(ActivityConfiguration.REWARD_LOCK_FILE));
        fixture.server.getPluginManager().enablePlugin(fixture.plugin);
        assertEquals(2, kept(player));
        fixture.server.getPluginManager().disablePlugin(fixture.plugin);
        Files.writeString(folder.resolve(PlayerStore.FILE), players);
        Files.writeString(folder.resolve(ActivityConfiguration.REWARD_LOCK_FILE), lock);
        fixture.server.getPluginManager().enablePlugin(fixture.plugin);
        assertEquals(2, kept(player));
    }

    @Test
    void aFullInventoryOrTheMenuWorldPaysNothingAndLosesNothing() throws Exception {
        TestPlayer player = join("Full");
        aWeekAgo();
        played(player.getUniqueId(), 20, 0, lastWeek);
        manager().getStore().get(player.getUniqueId()).addPoints(10, 50);
        for (int slot = 0; slot < 35; slot++) {
            player.getInventory().setItem(slot, new ItemStack(Material.DIRT, 64));
        }
        assertEquals(0, manager().claim(player), "the first may need two slots, and this week's waits behind it");
        assertTrue(said(player).stream().anyMatch(line -> line.contains("inventory is too full")));
        player.getInventory().clear();
        Location home = player.getLocation();
        player.setLocation(new Location(fixture.server.getWorld("character_selection"), 0, 5, 0));
        assertEquals(0, manager().claim(player));
        assertTrue(said(player).stream().anyMatch(line -> line.contains("Play a character first")));
        assertEquals(2, kept(player));
        player.setLocation(home);
        assertEquals(3, manager().claim(player));
        assertEquals(6, count(player, Material.DIAMOND));
    }

    @Test
    void aFixedRewardPaidTwiceNeedsRoomForItsStacksOnly() throws Exception {
        TestPlayer player = join("Stacks");
        aWeekAgo();
        played(player.getUniqueId(), 20, 10, lastWeek);
        for (int slot = 0; slot < 35; slot++) {
            player.getInventory().setItem(slot, new ItemStack(Material.DIRT, 64));
        }

        assertEquals(1, manager().claim(player), "two times 3 diamonds are one stack");

        assertEquals(6, count(player, Material.DIAMOND));
        assertEquals(0, kept(player));
    }

    @Test
    void aFailedSaveNeitherPaysNorLosesAReward() throws Exception {
        TestPlayer player = join("Disk");
        aWeekAgo();
        played(player.getUniqueId(), 10, 0, lastWeek);
        saving(KeptRewards.FILE, false);

        assertEquals(0, manager().claim(player));

        assertTrue(logged("Failed to write " + KeptRewards.FILE));
        assertTrue(said(player).stream().anyMatch(line -> line.contains("could not be handed over")));
        assertEquals(1, kept(player));
        assertEquals(0, count(player, Material.IRON_INGOT));
        assertFalse(Files.exists(folder.resolve(KeptRewards.FILE)));
        saving(KeptRewards.FILE, true);
        fixture.server.getScheduler().performTicks(1200);
        assertTrue(Files.readString(folder.resolve(KeptRewards.FILE)).contains(player.getUniqueId().toString()));
        assertEquals(1, manager().claim(player));
        assertEquals(14, count(player, Material.IRON_INGOT));
    }

    @Test
    void aRewardThatCannotBeHandedOverIsKept() throws Exception {
        rewards(OLD.formatted("items: [{item: 'ia.test:gone', amount: 1}]"));
        manager().reload();
        assertTrue(manager().getConfiguration().applyRewardsNow());
        TestPlayer player = join("Gone");
        aWeekAgo();
        played(player.getUniqueId(), 40, 20, lastWeek);

        assertEquals(1, manager().claim(player));

        assertEquals(1, count(player, Material.PAPER));
        assertEquals(List.of(new Kept(lastWeek, 40)), manager().kept().of(player.getUniqueId()));
        assertTrue(said(player).stream().anyMatch(line -> line.contains("could not be handed over")));
        assertTrue(logged("milestone=40 result=failed"));
    }

    @Test
    void aRewardWithNothingToRunOnlyHoldsUpItself() throws Exception {
        rewards(OLD.formatted("commands: ['give %player% stone']").replace("drop_1: pool_a", "drop_1: pool_last"));
        manager().reload();
        assertTrue(manager().getConfiguration().applyRewardsNow());
        TestPlayer player = join("Bad Name");
        aWeekAgo();
        played(player.getUniqueId(), 20, 0, lastWeek);

        assertEquals(1, manager().claim(player));

        assertEquals(6, count(player, Material.DIAMOND));
        assertEquals(1, kept(player));
        assertTrue(said(player).stream().anyMatch(line -> line.contains("Rewards are not configured")));
    }

    @Test
    void weeksWithTheSameRewardsShareOneCopyAndStaffSeeTheCount() throws Exception {
        TestPlayer player = join("Twice");
        aWeekAgo();
        played(player.getUniqueId(), 10, 0, lastWeek);
        manager().getStore().get(player.getUniqueId());
        String nextWeek = LocalDate.parse(thisWeek).plusWeeks(1).toString();
        played(player.getUniqueId(), 25, 0, thisWeek);

        manager().getConfiguration().rollRewardWeek(nextWeek);

        assertEquals(List.of(new Kept(lastWeek, 10), new Kept(lastWeek, 10), new Kept(lastWeek, 20)),
            manager().kept().of(player.getUniqueId()));
        restart();
        assertEquals(3, kept(player));
        TestPlayer staff = join("Staff");
        staff.setOp(true);
        said(staff);
        staff.performCommand("activity check Twice");
        assertTrue(said(staff).stream().anyMatch(line -> line.contains("Unclaimed rewards from earlier weeks: 3")));
        staff.performCommand("activity check Staff");
        assertFalse(said(staff).stream().anyMatch(line -> line.contains("Unclaimed rewards")));

        played(player.getUniqueId(), 0, 0, thisWeek);
        restart();
        staff.performCommand("activity check Twice");
        List<String> afterReset = said(staff);
        assertTrue(afterReset.stream().anyMatch(line -> line.contains("has no activity data")));
        assertTrue(afterReset.stream().anyMatch(line -> line.contains("Unclaimed rewards from earlier weeks: 3")));
    }

    @Test
    void weeksWithOtherRewardsKeepTheirOwn() throws Exception {
        TestPlayer player = join("Twice");
        aWeekAgo();
        played(player.getUniqueId(), 10, 0, lastWeek);
        rewards(NEW);
        manager().reload();
        played(player.getUniqueId(), 10, 0, thisWeek);
        manager().getConfiguration().rollRewardWeek(LocalDate.parse(thisWeek).plusWeeks(1).toString());
        played(player.getUniqueId(), 0, 0, thisWeek);
        restart();

        assertEquals(List.of(new Kept(lastWeek, 10), new Kept(thisWeek, 10)),
            manager().kept().of(player.getUniqueId()));
        assertEquals(2, manager().claim(player));
        assertEquals(14, count(player, Material.IRON_INGOT));
        assertEquals(1, count(player, Material.GOLD_INGOT));
    }

    @Test
    void aBrokenFileIsMovedAsideAndBadEntriesAreSkipped() throws Exception {
        UUID uuid = UUID.randomUUID();
        fixture.server.getPluginManager().disablePlugin(fixture.plugin);
        Files.writeString(folder.resolve(KeptRewards.FILE), "players: [");
        fixture.server.getPluginManager().enablePlugin(fixture.plugin);
        assertTrue(logged(KeptRewards.FILE + " could not be read"));
        assertFalse(Files.exists(folder.resolve(KeptRewards.FILE)));
        try (var files = Files.list(folder)) {
            assertEquals(1, files.filter(file -> file.getFileName().toString().contains(".corrupt-")).count());
        }

        fixture.server.getPluginManager().disablePlugin(fixture.plugin);
        Files.writeString(folder.resolve(KeptRewards.FILE), """
            last-week: '2026-01-05'
            rewards:
              odd: 5
              '2026-01-05':
                bar: {milestones: [90]}
                rewards: {drops: {drop_1: 'DIAMOND 1'}}
            players:
              nobody: {'2026-01-05': [10]}
              %s: {'2026-01-05': [90], '2020-01-06': [10]}
              %s: {'2020-01-06': [10]}
            """.formatted(uuid, UUID.randomUUID()));
        fixture.server.getPluginManager().enablePlugin(fixture.plugin);
        List<Kept> kept = manager().kept().of(uuid);
        assertEquals(List.of(new Kept("2026-01-05", 90)), kept);
        assertEquals("DIAMOND", manager().kept().table(kept.get(0)).drops().get(90).items().get(0).path(),
            "a milestone above today's bar.max still pays");
        assertEquals(List.of(10, 20, 30, 40), manager().getConfiguration().milestones());
        assertEquals(50, manager().getConfiguration().barMax());
        assertTrue(logged("Skipping malformed UUID 'nobody'"));
        assertTrue(logged("has no rewards '2020-01-06'"));

        KeptRewards store = manager().kept();
        assertFalse(store.take(UUID.randomUUID(), kept.get(0)));
        set(KeptRewards.class, store, "loaded", false);
        assertFalse(store.take(uuid, kept.get(0)));
        assertEquals(1, store.count(uuid));
        assertFalse(store.saveIfDirty());
        assertTrue(logged("Not writing " + KeptRewards.FILE));
    }

    @Test
    void aClockSetBackEndsNoWeek() {
        manager().getConfiguration().rollRewardWeek(lastWeek);
        manager().getConfiguration().rollRewardWeek(thisWeek);
        assertFalse(logged("The activity week of " + thisWeek));
    }

    // ---- the day's point ---------------------------------------------------------------------

    private static List<String> dailyLore(Player player) {
        return new ActivityGui(manager()).build(player).getItem(3).getItemMeta().getLore().stream()
            .map(Lines::plain).toList();
    }

    private void minutes(int minutes) {
        for (int minute = 0; minute < minutes; minute++) {
            fixture.server.getScheduler().performTicks(1200);
        }
    }

    @Test
    void tenActiveMinutesEarnOnePointOnceADay() {
        TestPlayer player = join("Active");
        TestPlayer idle = join("Idle");
        idle.idle = Duration.ofMinutes(6);
        minutes(9);
        PlayerData data = manager().getStore().get(player.getUniqueId());
        assertEquals(0, data.dailyPoints());
        assertTrue(dailyLore(player).stream().anyMatch(line -> line.contains("+1 for being active today: 9/10 minutes")));
        said(player);

        minutes(1);

        assertEquals(1, data.dailyPoints());
        assertTrue(said(player).stream().anyMatch(line -> line.contains("+1 Active Today")));
        assertTrue(dailyLore(player).stream().anyMatch(line -> line.contains("✔ +1 for being active today")));
        minutes(5);
        assertEquals(1, data.points());
        assertEquals(0, manager().getStore().get(idle.getUniqueId()).activeMinutes());
        data.roll(data.weekKey(), "2020-01-01");
        assertEquals(0, data.activeMinutes());
        assertFalse(data.dailyPointPaid());
    }

    @Test
    void theDaysPointCanBeTurnedOff() throws Exception {
        TestPlayer player = join("Active");
        YamlConfiguration config = YamlConfiguration.loadConfiguration(folder.resolve("config.yml").toFile());
        config.set("daily-point.points", 0);
        config.save(folder.resolve("config.yml").toFile());
        manager().reload();
        minutes(11);
        assertEquals(0, manager().getStore().get(player.getUniqueId()).points());
        assertEquals(2, dailyLore(player).size());
    }
}
