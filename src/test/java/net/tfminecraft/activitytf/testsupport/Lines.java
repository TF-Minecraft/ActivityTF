package net.tfminecraft.activitytf.testsupport;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.configuration.ConfigurationSection;

/** Chat lines as {@code Messages.get} returns them, and texts as messages.yml holds them. */
public final class Lines {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
        .hexColors().useUnusualXRepeatedCharacterHexFormat().build();

    private Lines() {
    }

    /** What sendMessage was given, with section codes and without the prefix of staff messages. */
    public static String sent(Object message) {
        String line = message instanceof Component component ? LEGACY.serialize(component) : String.valueOf(message);
        return line.replaceFirst("^(?:§.)+\\[(?:activity|null|[A-Z][A-Za-z]+)] ", "");
    }

    /** The visible characters, because MockBukkit rounds colours. */
    public static String plain(String line) {
        return line == null ? null : line.replaceAll("§.", "");
    }

    /** The text of a key that holds only text, or a section with a text. */
    public static String raw(ConfigurationSection file, String key) {
        return file.isConfigurationSection(key) ? file.getString(key + ".text")
            : file.isList(key) ? String.join("\n", file.getStringList(key)) : file.getString(key);
    }
}
