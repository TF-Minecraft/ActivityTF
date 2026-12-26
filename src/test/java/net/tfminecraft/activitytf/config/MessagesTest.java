package net.tfminecraft.activitytf.config;

import net.tfminecraft.activitytf.managers.ReferralManager;
import net.tfminecraft.activitytf.models.ReturnGoal;
import net.tfminecraft.activitytf.testsupport.Lines;
import net.tfminecraft.activitytf.testsupport.Looks;
import net.tfminecraft.activitytf.utils.Bar;
import net.tfminecraft.activitytf.utils.Utils;
import net.tfminecraft.tlibs.feedback.Arg;
import net.tfminecraft.tlibs.feedback.Channel;
import net.tfminecraft.tlibs.feedback.Message;
import net.tfminecraft.tlibs.feedback.MessageType;
import net.tfminecraft.tlibs.feedback.SentMessages;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MessagesTest {

    private static final Set<String> SETTINGS =
        Set.of("text", "subtitle", "type", "theme", "prefix", "channel", "sound");

    /** Lines of the servers' files whose text 1.4.2 no longer read either. */
    private static final Set<String> DEAD = Set.of("gui.bar-lore-next", "gui.bar-lore-done");

    private static final String REWARD = "#50d990x2 #7f7d80Ignitium #7f7d80+ #50d990x5 #d8d8d8Iron Ingot";
    private static final String TASK = "#e6ca40&lVoting";

    /** A value for every placeholder. Only reward, bar and the task of points-earned carry colours. */
    private static final Map<String, String> VALUES = values();

    private static Map<String, String> values() {
        Map<String, String> values = new LinkedHashMap<>();
        for (String name : List.of("points", "total", "max", "count", "today", "cap", "left", "slot", "used", "claimed",
                "before", "after", "requested", "minutes", "hours", "afk", "open-days", "new-days", "completed", "rare",
                "inviter-claimed")) {
            values.put(name, Integer.toString(values.size() + 1));
        }
        values.put("activity", "vote");
        values.put("player", "Some_Player");
        values.put("name", "Some_Player");
        values.put("inviter", "Other_Player");
        values.put("other", "Other_Player");
        values.put("counted", "Other_Player");
        values.put("counted-for", "-");
        values.put("invited", "Other_Player (3h, claimed [1])");
        values.put("flags", "held");
        values.put("names", "Some_Player, Other_Player");
        values.put("value", "five");
        values.put("week", "2026-W52");
        values.put("day", "2026-12-22");
        values.put("reset", "2026-12-28 00:00");
        values.put("zone", "UTC");
        values.put("which", "24h");
        values.put("side", "both");
        values.put("players", "2 players");
        values.put("played", "1h 35m");
        values.put("goal", "5h");
        values.put("days", "7");
        values.put("times", "2");
        values.put("target", "3");
        values.put("until", "2 January 10:16 UTC");
        values.put("phase", "open");
        values.put("start", "never");
        values.put("progress", "minutes 12/60");
        values.put("reward", REWARD);
        values.put("bar", Bar.render(3, 10, 20));
        return values;
    }

    @TempDir
    Path folder;

    private static Arg[] args(String key) {
        List<Arg> args = new ArrayList<>();
        VALUES.forEach((name, value) -> args.add(
            name.equals("reward") || name.equals("bar") ? Arg.trusted(name, value)
                : name.equals("activity") && key.equals("points-earned") ? Arg.trusted(name, TASK)
                : Arg.text(name, value)));
        return args.toArray(Arg[]::new);
    }

    private static String filled(String key, String raw) {
        String text = key.equals("points-earned") ? raw.replace("%activity%", TASK) : raw;
        for (Map.Entry<String, String> value : VALUES.entrySet()) {
            text = text.replace("%" + value.getKey() + "%", value.getValue());
        }
        return text;
    }

    private static JavaPlugin plugin(Path folder) {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getName()).thenReturn("activity");
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getDataFolder()).thenReturn(folder.toFile());
        when(plugin.getResource(anyString()))
            .thenAnswer(call -> MessagesTest.class.getResourceAsStream("/" + call.getArgument(0)));
        return plugin;
    }

    private Messages load(String live) throws IOException {
        Files.writeString(folder.resolve(Messages.FILE), live);
        Messages messages = new Messages(plugin(folder));
        messages.reload();
        return messages;
    }

    private static String resource(String name) throws IOException {
        try (var stream = MessagesTest.class.getResourceAsStream("/" + name)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static YamlConfiguration yaml(String text) {
        return YamlConfiguration.loadConfiguration(new StringReader(text));
    }

    private static boolean isText(YamlConfiguration yaml, String key) {
        ConfigurationSection section = yaml.getConfigurationSection(key);
        return section == null ? !SETTINGS.contains(key.substring(key.lastIndexOf('.') + 1)) : section.isSet("text");
    }

    private static Set<String> keys(YamlConfiguration yaml) {
        Set<String> keys = new TreeSet<>();
        for (String key : yaml.getKeys(true)) {
            if (isText(yaml, key)) {
                keys.add(key);
            }
        }
        return keys;
    }

    /** The files of the servers: Main's, Tutorial's without the referral line, Dev's with another reroll text. */
    private static Map<String, String> serverFiles() throws IOException {
        String main = resource("messages-1.4.2-server.yml");
        String tutorial = main.substring(0, main.indexOf("\n# Only this referral line"));
        String dev = tutorial.replace("Nothing to reroll - only tasks you have not started yet are swapped.",
            "Too far into the day to reroll.");
        assertFalse(dev.equals(tutorial));
        return Map.of("Main", main, "Tutorial", tutorial, "Dev", dev);
    }

    @Test
    void theBarsAndTheRankGradientLookExactlyAsBefore() throws IOException {
        YamlConfiguration old = yaml(resource("messages-1.4.2.yml"));
        Messages shipped = load("");
        for (String key : List.of("gui.bar-name", "gui.daily-bar-name")) {
            String before = filled(key, old.getString(key));
            assertEquals(Looks.before(before), Looks.runs(shipped.message(key, args(key)).component()), key);
            assertEquals(Utils.colorize(before), shipped.get(key, args(key)), key);
            assertEquals("activity", shipped.message(key).theme().id(), key);
        }
        for (String key : List.of("reroll-locked", "gui.reroll-lore-locked")) {
            assertEquals(gradient(Looks.before(old.getString(key))),
                gradient(Looks.runs(shipped.message(key).component())), key);
        }
        String bar = Bar.render(7, 20, 40, List.of(5, 10));
        List<Looks.Run> alone = letters(Looks.before(bar));
        List<Looks.Run> line = letters(Looks.runs(
            shipped.message("gui.activity-lore-progress", Arg.trusted("bar", bar)).component()));
        assertEquals(alone, line.subList(line.size() - alone.size(), line.size()));
    }

    /** One run per character, so two texts can be compared from any point on. */
    private static List<Looks.Run> letters(List<Looks.Run> runs) {
        return runs.stream().flatMap(run -> run.text().chars().mapToObj(
            letter -> new Looks.Run(Character.toString(letter), run.colour(), run.decorations()))).toList();
    }

    private static List<Looks.Run> gradient(List<Looks.Run> runs) {
        List<Looks.Run> bold = runs.stream().filter(run -> !run.decorations().isEmpty()).toList();
        assertEquals("[Ascended]", String.join("", bold.stream().map(Looks.Run::text).toList()));
        return bold;
    }

    @Test
    void everyServersOldFileShowsItsTextsExactlyAsBefore() throws IOException {
        for (Map.Entry<String, String> server : serverFiles().entrySet()) {
            String live = server.getValue();
            Messages messages = load(live);
            Set<String> keys = keys(yaml(live));
            assertTrue(keys.size() >= 54, server.getKey() + keys);
            for (String key : keys) {
                if (DEAD.contains(key)) {
                    continue;
                }
                String before = filled(key, yaml(live).getString(key));
                List<Looks.Run> now = Looks.runs(messages.message(key, args(key)).component());
                assertEquals(text(Looks.before(before)), text(now), server.getKey() + " " + key);
                assertEquals(visible(Looks.before(before)), visible(now), server.getKey() + " " + key);
                assertEquals(Set.of(Channel.CHAT), messages.message(key).channels(), key);
            }
            assertEquals(DEAD.stream().map(key -> key + ": the plugin has no such text").sorted().toList(),
                messages.problems().stream().sorted().toList());
            messages.reload();
            assertEquals(live, Files.readString(folder.resolve(Messages.FILE)), "the live file was rewritten");
        }
    }

    private static String text(List<Looks.Run> runs) {
        return String.join("", runs.stream().map(Looks.Run::text).toList());
    }

    /** The runs without the style of spaces, which nobody sees: a task's gold used to run on into the next one. */
    private static List<Looks.Run> visible(List<Looks.Run> runs) {
        return runs.stream().filter(run -> !run.text().isBlank())
            .map(run -> new Looks.Run(run.text().strip(), run.colour(), run.decorations())).toList();
    }

    // What the servers changed is what the jar says now, so nothing changes when those lines go.
    @Test
    void theServersOwnWordingIsTheShippedWording() throws IOException {
        Messages messages = load("");
        YamlConfiguration live = yaml(serverFiles().get("Main"));
        for (String key : List.of("reward-ready", "reward-claimed", "reward-failed", "reward-unconfigured",
                "reroll-done", "reroll-too-late", "reroll-failed", "gui.reroll-lore-too-late")) {
            assertEquals(words(Lines.plain(Utils.colorize(filled(key, live.getString(key))))),
                words(messages.message(key, args(key)).plain()), key);
        }
    }

    private static String words(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z]+", " ").strip();
    }

    @Test
    void everyKeyOf142StillExists() throws IOException {
        Set<String> gone = keys(yaml(resource("messages-1.4.2.yml")));
        gone.removeAll(keys(yaml(resource(Messages.FILE))));
        assertEquals(Set.of(), gone);
    }

    @Test
    void everyKeyInCodeExistsAndEveryKeyInTheFileIsUsed() throws IOException {
        Set<String> keys = keys(yaml(resource(Messages.FILE)));
        Set<String> used = new TreeSet<>();
        for (ReferralManager.Link link : ReferralManager.Link.values()) {
            used.add("referral.link." + name(link));
        }
        for (ReferralManager.Claim claim : ReferralManager.Claim.values()) {
            if (claim != ReferralManager.Claim.CLAIMED) {
                used.add("referral.claim." + name(claim));
            }
        }
        for (ReferralManager.State state : ReferralManager.State.values()) {
            used.add("referral.gui.invitee-line-" + name(state));
        }
        used.add("referral.gui.invitee-line-held");
        for (ReturnGoal goal : ReturnGoal.values()) {
            used.add("return.goal." + goal.key());
        }
        for (String result : List.of("save-failed", "no-milestone", "no-rare-step", "unchanged")) {
            used.add("referral.admin." + result);
        }
        Pattern dotted = Pattern.compile("\"((?:gui|admin|referral|return|placeholder)\\.[a-z.-]*[a-z])\"");
        Pattern sent = Pattern.compile("(?:send(?:Paid)?\\(player|get|part)[,(] ?\"([a-z-]+)\"");
        try (var files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String code = Files.readString(file);
                for (Pattern pattern : file.toString().contains("config") ? List.<Pattern>of() : List.of(dotted, sent)) {
                    Matcher matcher = pattern.matcher(code);
                    while (matcher.find()) {
                        used.add(matcher.group(1));
                    }
                }
            }
        }
        assertEquals(keys, used);
    }

    private static String name(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    @Test
    void everyShippedTextIsCompleteStaysInChatAndPlaysNoSound() throws IOException {
        Messages messages = load("");
        assertEquals(List.of(), messages.problems());
        YamlConfiguration yaml = yaml(resource(Messages.FILE));
        for (String key : keys(yaml)) {
            assertFalse(SETTINGS.contains(key.substring(key.lastIndexOf('.') + 1)), key);
            Message message = messages.message(key, args(key));
            assertFalse(message.plain().isEmpty(), key);
            assertFalse(Pattern.compile("[{}%]|</|&[0-9a-f]").matcher(message.plain()).find(), key + ": " + message.plain());
            assertEquals(Set.of(Channel.CHAT), message.channels(), key);
            if (Set.of(MessageType.ERROR, MessageType.DENIED, MessageType.DANGER).contains(message.type())) {
                assertEquals("none", yaml.getString(key + ".sound"), key);
            }
            // Players never see the plugin's name; only staff messages carry it.
            assertFalse(message.type() == MessageType.STAFF && !key.contains("admin."), key);
        }
        assertEquals("Usage: /activity <reload|rewards [apply]|check <player>|reset <player>|givereroll <player>"
            + "|add <player> <activity> <count> [--force]>", messages.message("admin.usage").plain());
        assertTrue(messages.message("referral.admin.help").plain()
            .contains("/referral unclaim <player> <hours|all> <new|inviter|both> - make"));
    }

    @Test
    void aMissingKeyUsesTheShippedTextAndABlankOneShowsNothing() throws IOException {
        Messages messages = load("reward-ready: ''\ngui: { reroll-lore-left: '', reward-preview-ranges: [] }\n"
            + "referral: { gui: { rules-lore: ['&aOne %afk%', 'Two'] } }\n");
        Player player = mock(Player.class);
        try (SentMessages sent = SentMessages.record()) {
            messages.send(player, "reward-ready");
            sent.assertNothingSent();
            messages.send(player, "reroll-none-left");
            sent.assertSent(player, MessageType.ERROR, "You have already used your reroll today.");
        }
        assertEquals("", messages.get("gui.reroll-lore-left"));
        assertEquals(List.of(), messages.lines("gui.reward-preview-ranges"));
        List<String> rules = messages.lines("referral.gui.rules-lore", Arg.text("afk", 5));
        assertEquals("§aOne 5", rules.get(0));
        assertEquals("Two", Lines.plain(rules.get(1)));
        assertEquals("Referral reward ready!", messages.message("referral.reward-ready").plain().substring(0, 22)
            .replace("Reward Ready", "reward ready"));
        assertEquals("", messages.get("no-such-key"), "a raw key was shown");
    }

    @Test
    void titlesAreDarkAndPartsTakeTheColourAroundThem() throws IOException {
        Messages messages = load("");
        assertEquals(Utils.colorize("#404040Weekly Activity"), messages.title("gui.title"));
        assertEquals("2 players", messages.part("referral.gui.player-many", Arg.text("count", 2)));
        assertEquals("§a✔", messages.part("placeholder.done"));
        assertEquals("§c✘", messages.part("placeholder.not-done"));
        assertEquals("yes", load("placeholder: { done: 'yes' }\n").part("placeholder.done"));
        assertEquals("§8Board", load("gui: { title: '&8Board' }\n").title("gui.title"));
    }

    @Test
    void aBrokenFileKeepsTheTextsItHadAndIsReported() throws IOException {
        Messages messages = load("reroll-done: '&aSwapped.'\n");
        assertEquals("§aSwapped.", messages.get("reroll-done"));
        Files.writeString(folder.resolve(Messages.FILE), "reroll-done: 'unclosed\n  x: [");
        messages.reload();
        assertEquals("§aSwapped.", messages.get("reroll-done"));
        assertEquals(1, messages.problems().size(), String.valueOf(messages.problems()));
        assertEquals("reroll-done: 'unclosed\n  x: [", Files.readString(folder.resolve(Messages.FILE)));
    }

    // Something a player or staff member typed cannot add colours, tags or placeholders.
    @Test
    void typedValuesAreShownAsTyped() throws IOException {
        Messages messages = load("");
        assertEquals("Unknown player: &c<red>{player}%player%",
            messages.message("admin.unknown-player", Arg.text("player", "&c<red>{player}%player%")).plain());
    }
}
