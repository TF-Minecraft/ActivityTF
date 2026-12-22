package net.tfminecraft.activitytf.config;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.tfminecraft.tlibs.feedback.Arg;
import net.tfminecraft.tlibs.feedback.Look;
import net.tfminecraft.tlibs.feedback.Message;
import net.tfminecraft.tlibs.feedback.MessageType;
import net.tfminecraft.tlibs.feedback.PluginMessages;
import net.tfminecraft.tlibs.feedback.Theme;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

/**
 * Every text players see, from messages.yml through TLibs. The file gives each text its type; one without a type is
 * {@link MessageType#INFO}. The live file only holds what a server changes and is never rewritten.
 */
public class Messages {

    public static final String FILE = "messages.yml";

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
        .hexColors().useUnusualXRepeatedCharacterHexFormat().build();

    // No colour of its own, for a text that goes inside another one.
    private static final Theme PLAIN = new Theme("plain", new Look(null, false, false, false, ""), Map.of());

    private final JavaPlugin plugin;

    private volatile PluginMessages texts;

    public Messages(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /** Reads the files again; a live file that cannot be read keeps the texts it had. */
    public void reload() {
        if (texts == null) {
            texts = PluginMessages.load(plugin);
        } else {
            texts.reload();
        }
    }

    /** What is wrong with the message files, for staff. */
    public List<String> problems() {
        return texts.problems();
    }

    public Message message(String path, Arg... args) {
        return texts.get(path, MessageType.INFO, args);
    }

    public void send(CommandSender to, String path, Arg... args) {
        message(path, args).send(to);
    }

    /** Tells a player what they were just paid. A text that fails to show must not stop the rest of the payout. */
    public void sendPaid(Player to, String path, Arg... args) {
        try {
            send(to, path, args);
        } catch (RuntimeException | LinkageError e) {
            plugin.getLogger().log(Level.WARNING, "Could not show " + path + " to " + to.getUniqueId()
                + ". The reward itself was handed over.", e);
        }
    }

    /** One line with section codes, for an item. */
    public String get(String path, Arg... args) {
        return legacy(message(path, args));
    }

    /** A text of several lines with section codes, for item lore. */
    public List<String> lines(String path, Arg... args) {
        Message message = message(path, args);
        List<String> lines = new ArrayList<>();
        if (!message.isEmpty()) {
            for (Component line : message.itemLines()) {
                lines.add(LEGACY.serialize(line));
            }
        }
        return lines;
    }

    /** A menu title, in the colours for light backgrounds. */
    public String title(String path) {
        return legacy(message(path).onLightBackground());
    }

    /** Words for inside another text: they take its colour unless the file gives them one. */
    public String part(String path, Arg... args) {
        return legacy(message(path, args).withTheme(PLAIN));
    }

    private static String legacy(Message message) {
        return message.isEmpty() ? "" : message.legacy();
    }
}
