package net.tfminecraft.activitytf;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import net.tfminecraft.activitytf.commands.ActivityCommand;
import net.tfminecraft.activitytf.commands.ReferralCommand;
import net.tfminecraft.activitytf.gui.ActivityGui;
import net.tfminecraft.activitytf.gui.ReferralGui;
import net.tfminecraft.activitytf.hooks.PlacedBlocks;
import net.tfminecraft.activitytf.hooks.PlaceholderHook;
import net.tfminecraft.activitytf.listeners.AdvancedCraftListener;
import net.tfminecraft.activitytf.listeners.ArchaeologyListener;
import net.tfminecraft.activitytf.listeners.BattleListener;
import net.tfminecraft.activitytf.listeners.BlockTaskListener;
import net.tfminecraft.activitytf.listeners.BreedListener;
import net.tfminecraft.activitytf.listeners.BreweryListener;
import net.tfminecraft.activitytf.listeners.CasinoWinListener;
import net.tfminecraft.activitytf.listeners.CharacterChatListener;
import net.tfminecraft.activitytf.listeners.CraftListener;
import net.tfminecraft.activitytf.listeners.CreatureKillListener;
import net.tfminecraft.activitytf.listeners.DishCookedListener;
import net.tfminecraft.activitytf.listeners.FurnitureListener;
import net.tfminecraft.activitytf.listeners.GeigerListener;
import net.tfminecraft.activitytf.listeners.InjuryListener;
import net.tfminecraft.activitytf.listeners.InstrumentListener;
import net.tfminecraft.activitytf.listeners.JoinListener;
import net.tfminecraft.activitytf.listeners.MarketSaleListener;
import net.tfminecraft.activitytf.listeners.MmoItemsStationListener;
import net.tfminecraft.activitytf.listeners.ProfessionUpgradeListener;
import net.tfminecraft.activitytf.listeners.ProfessionXpListener;
import net.tfminecraft.activitytf.listeners.ProvinceTravelListener;
import net.tfminecraft.activitytf.listeners.ReferralListener;
import net.tfminecraft.activitytf.listeners.ReturnListener;
import net.tfminecraft.activitytf.listeners.NamedEventHook;
import net.tfminecraft.activitytf.listeners.VehicleBuildListener;
import net.tfminecraft.activitytf.listeners.VoteListener;
import net.tfminecraft.activitytf.managers.ActivityManager;

public class ActivityPlugin extends JavaPlugin {

    private PlaceholderHook placeholderHook;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        ActivityManager manager = ActivityManager.getInstance(this);
        manager.initialize();

        ActivityGui gui = new ActivityGui(manager);
        ReferralGui referralGui = new ReferralGui(manager, gui::open);
        gui.setReferralOpener(referralGui::open);

        ActivityCommand command = new ActivityCommand(manager, gui);
        command.loadKnownPlayers();
        getServer().getPluginManager().registerEvents(command, this);
        getCommand("activity").setExecutor(command);
        getCommand("activity").setTabCompleter(command);

        getServer().getPluginManager().registerEvents(new JoinListener(manager), this);
        getServer().getPluginManager().registerEvents(new CraftListener(manager), this);
        getServer().getPluginManager().registerEvents(new BreedListener(manager), this);
        getServer().getPluginManager().registerEvents(new CreatureKillListener(manager), this);
        getServer().getPluginManager().registerEvents(gui, this);

        ReferralCommand referralCommand = new ReferralCommand(manager, referralGui);
        getCommand("referral").setExecutor(referralCommand);
        getCommand("referral").setTabCompleter(referralCommand);
        getServer().getPluginManager().registerEvents(new ReferralListener(manager.referrals()), this);
        getServer().getPluginManager().registerEvents(new ReturnListener(manager.returns()), this);
        getServer().getPluginManager().registerEvents(referralGui, this);

        // Paper can enable soft dependencies after this plugin when their own dependencies form
        // a cycle, so re-check them once every plugin has finished enabling.
        getServer().getScheduler().runTask(this, () -> {
            if (manager.getConfiguration().itemPluginsChanged()) {
                getLogger().info("An item plugin finished enabling after activity - reloading the config.");
                manager.reload();
            }
            registerHooks();
        });

        getLogger().info("activity has been enabled!");
    }

    @Override
    public void onDisable() {
        if (ActivityManager.getInstance() != null) {
            ActivityManager.getInstance().shutdown();
        }

        if (placeholderHook != null) {
            try {
                // PlaceholderAPI removes by identifier; only remove the instance we registered.
                if (placeholderHook.getPlaceholderAPI().getLocalExpansionManager()
                    .getExpansion(placeholderHook.getIdentifier()) == placeholderHook) {
                    placeholderHook.unregister();
                }
            } catch (Throwable t) {
                getLogger().warning("Failed to unregister the PlaceholderAPI expansion: " + t.getMessage());
            }
            placeholderHook = null;
        }
        getLogger().info("activity has been disabled!");
    }

    private void hookByName(String pluginName, String eventClass, String activityId) {
        hookByName(pluginName, eventClass, null, activityId);
    }

    private void hookByName(String pluginName, String eventClass, String wanted, String activityId) {
        Plugin source = Bukkit.getPluginManager().getPlugin(pluginName);
        if (source != null && source.isEnabled() && NamedEventHook.register(this, source.getClass().getClassLoader(),
                eventClass, wanted, activityId, ActivityManager.getInstance())) {
            getLogger().info("Hooked into " + pluginName + ".");
        }
    }

    private void registerHooks() {
        if (Bukkit.getPluginManager().isPluginEnabled("VotingPlugin")) {
            getServer().getPluginManager().registerEvents(new VoteListener(this, ActivityManager.getInstance()), this);
            getLogger().info("Hooked into VotingPlugin.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("MusicalInstruments")) {
            getServer().getPluginManager().registerEvents(new InstrumentListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into MusicalInstruments.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("geiger_counter")) {
            getServer().getPluginManager().registerEvents(new GeigerListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into geiger_counter.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("MMOCore")) {
            getServer().getPluginManager().registerEvents(
                new ProfessionXpListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into MMOCore.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("MMOItems")) {
            getServer().getPluginManager().registerEvents(
                new MmoItemsStationListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into MMOItems.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("VFBuilders")) {
            getServer().getPluginManager().registerEvents(
                new VehicleBuildListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into VFBuilders.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("RPCharacters")) {
            getServer().getPluginManager().registerEvents(
                new CharacterChatListener(ActivityManager.getInstance()), this);
            getServer().getPluginManager().registerEvents(
                new InjuryListener(ActivityManager.getInstance()), this);
            getServer().getPluginManager().registerEvents(
                new ProfessionUpgradeListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into RPCharacters.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("InteractibleFurniture")) {
            getServer().getPluginManager().registerEvents(
                new FurnitureListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into InteractibleFurniture.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("SimpleFactions")) {
            getServer().getPluginManager().registerEvents(
                new BattleListener(ActivityManager.getInstance()), this);
            getServer().getPluginManager().registerEvents(
                new ProvinceTravelListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into SimpleFactions.");
        }

        hookByName("Research", "net.tfminecraft.research.event.ResearchCompleteEvent", "research_complete");
        hookByName("Recycler", "net.tfminecraft.recycler.event.RecycleCompleteEvent", "recycle_item");
        hookByName("CustomFishing", "net.momirealms.customfishing.api.event.FishingResultEvent", "SUCCESS",
            "catch_fish");

        PlacedBlocks placed = PlacedBlocks.of(Bukkit.getPluginManager().getPlugin("TFMCCore"), getLogger());
        getServer().getPluginManager().registerEvents(
            new BlockTaskListener(this, ActivityManager.getInstance(), placed), this);
        if (placed.available()) {
            getLogger().info("Hooked into TFMCCore.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("AdvancedCrafting")) {
            getServer().getPluginManager().registerEvents(
                new AdvancedCraftListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into AdvancedCrafting.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("Archaeo")) {
            getServer().getPluginManager().registerEvents(
                new ArchaeologyListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into Archaeo.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("MarketBlock")) {
            getServer().getPluginManager().registerEvents(
                new MarketSaleListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into MarketBlock.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("Games")) {
            getServer().getPluginManager().registerEvents(
                new CasinoWinListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into Games.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("Cooking")) {
            getServer().getPluginManager().registerEvents(
                new DishCookedListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into Cooking.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("BreweryX")) {
            getServer().getPluginManager().registerEvents(
                new BreweryListener(ActivityManager.getInstance()), this);
            getLogger().info("Hooked into BreweryX.");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            PlaceholderHook hook = new PlaceholderHook(ActivityManager.getInstance());
            if (hook.register()) {
                placeholderHook = hook;
                getLogger().info("Hooked into PlaceholderAPI.");
            } else {
                getLogger().warning("Failed to register the PlaceholderAPI expansion.");
            }
        }
    }
}
