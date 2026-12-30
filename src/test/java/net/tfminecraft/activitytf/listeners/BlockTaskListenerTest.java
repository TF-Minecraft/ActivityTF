package net.tfminecraft.activitytf.listeners;

import net.tfminecraft.activitytf.hooks.PlacedBlocks;
import net.tfminecraft.activitytf.managers.ActivityManager;
import net.tfminecraft.tfmccore.manager.PlacedLogTracker;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class BlockTaskListenerTest {

    private final UUID uuid = UUID.randomUUID();
    private final Player player = mock(Player.class);
    private final Plugin plugin = mock(Plugin.class);
    private final BukkitScheduler scheduler = mock(BukkitScheduler.class);
    private final ActivityManager manager = mock(ActivityManager.class);
    private final List<String> warnings = new ArrayList<>();
    private final Logger logger = Logger.getAnonymousLogger();
    private BlockTaskListener listener;

    @BeforeEach
    void setUp() {
        PlacedLogTracker.PLACED.clear();
        PlacedLogTracker.broken = false;
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { warnings.add(record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        });
        Server server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getScheduler()).thenReturn(scheduler);
        when(player.getUniqueId()).thenReturn(uuid);
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        listener = listener(PlacedBlocks.of(core(getClass().getClassLoader()), logger));
    }

    @AfterEach
    void tearDown() {
        PlacedLogTracker.PLACED.clear();
        PlacedLogTracker.broken = false;
    }

    private BlockTaskListener listener(PlacedBlocks placed) {
        return new BlockTaskListener(plugin, manager, placed);
    }

    /** An enabled TFMCCore whose classes come from {@code loader}. */
    private static Plugin core(ClassLoader loader) {
        return (Plugin) Proxy.newProxyInstance(loader, new Class<?>[] {Plugin.class}, (proxy, method, args) -> true);
    }

    private static Block block(Material type) {
        Block block = mock(Block.class);
        when(block.getType()).thenReturn(type);
        return block;
    }

    private static BlockData age(int age) {
        Ageable data = mock(Ageable.class);
        when(data.getAge()).thenReturn(age);
        when(data.getMaximumAge()).thenReturn(7);
        return data;
    }

    private static Block crop(Material type, int age) {
        Block block = block(type);
        BlockData data = age(age);
        when(block.getBlockData()).thenReturn(data);
        return block;
    }

    private void hit(Block block) {
        listener.onBreak(new BlockBreakEvent(block, player));
    }

    private void mined(Block block) {
        hit(block);
        when(block.getType()).thenReturn(Material.AIR);
    }

    private void nothingCounts() {
        listener.credit();
        verify(manager, never()).recordAction(any(), anyString(), anyInt());
    }

    @Test
    void oresAndLogsCountOnceTheyAreGone() {
        mined(block(Material.IRON_ORE));
        mined(block(Material.DEEPSLATE_IRON_ORE));
        mined(block(Material.OAK_LOG));
        verify(scheduler, times(1)).runTask(eq(plugin), any(Runnable.class));
        verify(manager, never()).recordAction(any(), anyString(), anyInt());

        listener.credit();

        verify(manager, times(2)).recordAction(uuid, "mine_ores", 1);
        verify(manager, times(1)).recordAction(uuid, "chop_logs", 1);
        listener.credit();
        verifyNoMoreInteractions(manager);
        mined(block(Material.OAK_LOG));
        verify(scheduler, times(2)).runTask(eq(plugin), any(Runnable.class));
    }

    @Test
    void placedBlocksOtherBlocksAndCreativeModeNeverCount() {
        Block ore = block(Material.IRON_ORE);
        Block log = block(Material.OAK_LOG);
        PlacedLogTracker.PLACED.addAll(List.of(ore, log));
        mined(ore);
        mined(log);
        mined(block(Material.STONE));
        mined(block(Material.NETHER_QUARTZ_ORE));
        when(player.getGameMode()).thenReturn(GameMode.CREATIVE);
        mined(block(Material.IRON_ORE));
        nothingCounts();
    }

    @Test
    void anEventThatBreaksNothingDoesNotCountAndTwoForOneBlockCountOnce() {
        Block kept = block(Material.IRON_ORE);
        hit(kept);
        nothingCounts();

        Block twice = block(Material.IRON_ORE);
        hit(twice);
        mined(twice);
        listener.credit();
        verify(manager, times(1)).recordAction(uuid, "mine_ores", 1);
    }

    @Test
    void onlyGrownCropsCountAlsoWhenTheyAreReplantedAtOnce() {
        for (Material type : List.of(Material.WHEAT, Material.CARROTS, Material.POTATOES, Material.BEETROOTS)) {
            mined(crop(type, 7));
            mined(crop(type, 6));
        }
        Block odd = block(Material.WHEAT);
        mined(odd);
        Block replanted = crop(Material.WHEAT, 7);
        hit(replanted);
        BlockData young = age(0);
        when(replanted.getBlockData()).thenReturn(young);
        hit(crop(Material.WHEAT, 7));

        listener.credit();

        verify(manager, times(5)).recordAction(uuid, "harvest_crops", 1);
        verifyNoMoreInteractions(manager);
    }

    @Test
    void withoutTfmcCoreOnlyCropsCount() {
        ClassLoader without = new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("net.tfminecraft.tfmccore.")) {
                    throw new ClassNotFoundException(name);
                }
                return super.loadClass(name, resolve);
            }
        };
        Plugin disabled = mock(Plugin.class);
        assertFalse(PlacedBlocks.of(null, logger).available());
        assertFalse(PlacedBlocks.of(disabled, logger).available());
        assertTrue(warnings.isEmpty());
        PlacedBlocks none = PlacedBlocks.of(core(without), logger);
        assertFalse(none.available());
        assertEquals(1, warnings.size());

        listener = listener(none);
        mined(block(Material.IRON_ORE));
        mined(block(Material.OAK_LOG));
        nothingCounts();
        mined(crop(Material.WHEAT, 7));
        listener.credit();
        verify(manager, times(1)).recordAction(uuid, "harvest_crops", 1);
    }

    @Test
    void aFailingTfmcCoreCountsNothingAndIsReportedOnce() {
        PlacedLogTracker.broken = true;
        mined(block(Material.IRON_ORE));
        mined(block(Material.OAK_LOG));
        nothingCounts();
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("ore and log tasks do not"));
    }
}
