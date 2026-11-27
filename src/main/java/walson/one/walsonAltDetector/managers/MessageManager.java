package walson.one.walsonAltDetector.managers;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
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
