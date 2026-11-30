package walson.one.walsonAltDetector.managers;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.List;

public final class MessageManager {
    private final JavaPlugin plugin;
    private File file;
    private YamlConfiguration messages;

    public MessageManager(JavaPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        file = new File(plugin.getDataFolder(), "messages.yml");
        if (!file.exists()) plugin.saveResource("messages.yml", false);
        messages = YamlConfiguration.loadConfiguration(file);

        // Migrate legacy YAML boolean keys ("yes"/"no" parsed as true/false)
        // back to string message keys before defaults are copied and saved.
        if (!messages.contains("status.yes") && messages.contains("status.true")) {
            messages.set("status.yes", messages.getString("status.true", "&aYes"));
        }
        if (!messages.contains("status.no") && messages.contains("status.false")) {
            messages.set("status.no", messages.getString("status.false", "&cNo"));
        }
        messages.set("status.true", null);
        messages.set("status.false", null);

        // Add new default message paths to existing files without overwriting
        // any messages that the server owner has already customized.
        try (InputStream input = plugin.getResource("messages.yml")) {
            if (input != null) {
                YamlConfiguration defaults = YamlConfiguration.loadConfiguration(
                        new InputStreamReader(input, StandardCharsets.UTF_8));
                messages.setDefaults(defaults);
                messages.options().copyDefaults(true);
                messages.save(file);
            }
        } catch (IOException exception) {
            plugin.getLogger().warning("Could not update messages.yml defaults: "
                    + exception.getMessage());
        }
    }

    public String get(String path) {
        String raw = messages.getString(path, "&cMissing message: " + path);
        return color(raw.replace("%prefix%", messages.getString("prefix", "")));
    }

    public String get(String path, String... replacements) {
        String message = get(path);
        for (int i = 0; i + 1 < replacements.length; i += 2) {
            message = message.replace(replacements[i], replacements[i + 1]);
        }
        return message;
    }

    public void send(CommandSender sender, String path) {
        sender.sendMessage(get(path));
    }

    public void send(CommandSender sender, String path, String... replacements) {
        sender.sendMessage(get(path, replacements));
    }

    public void sendList(CommandSender sender, String path) {
        List<String> lines = messages.getStringList(path);
        for (String line : lines) {
            sender.sendMessage(color(line.replace("%prefix%", messages.getString("prefix", ""))));
        }
    }

    public String color(String input) {
        return ChatColor.translateAlternateColorCodes('&', input);
    }
}
