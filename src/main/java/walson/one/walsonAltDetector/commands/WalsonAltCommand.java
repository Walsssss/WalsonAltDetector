package walson.one.walsonAltDetector.commands;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import walson.one.walsonAltDetector.WalsonAltDetector;

public final class WalsonAltCommand implements CommandExecutor {
    private final WalsonAltDetector plugin;

    public WalsonAltCommand(WalsonAltDetector plugin) { this.plugin = plugin; }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            if (!sender.hasPermission("walsonalt.help")) {
                plugin.messages().send(sender, "general.no-permission");
                return true;
            }
            plugin.messages().send(sender, "help.header");
            plugin.messages().sendList(sender, "help.commands");
            plugin.messages().send(sender, "help.footer");
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "reload" -> {
                if (!sender.hasPermission("walsonalt.reload")) {
                    plugin.messages().send(sender, "general.no-permission");
                    return true;
                }
                plugin.reloadPluginFiles(sender);
                return true;
            }
            case "info" -> {
                if (!sender.hasPermission("walsonalt.info")) {
                    plugin.messages().send(sender, "general.no-permission");
                    return true;
                }
                plugin.messages().send(sender, "info.header");
                plugin.messages().send(sender, "info.name", "%plugin%", plugin.getName());
                plugin.messages().send(sender, "info.version", "%version%", plugin.getDescription().getVersion());
                plugin.messages().send(sender, "info.database", "%database%", plugin.getConfig().getString("storage.type", "UNKNOWN"));
                plugin.messages().send(sender, "info.status", "%database_status%",
                        plugin.getStorage() != null && plugin.getStorage().isConnected()
                                ? plugin.messages().get("info.online") : plugin.messages().get("info.offline"));
                plugin.messages().send(sender, "info.tracking", "%username_tracking%",
                        enabled(plugin.getConfig().getBoolean("tracking.usernames", true)));
                plugin.messages().send(sender, "info.ip-tracking", "%ip_tracking%",
                        enabled(plugin.getConfig().getBoolean("tracking.ip-addresses", true)));
                plugin.messages().send(sender, "info.history", "%login_tracking%",
                        enabled(plugin.getConfig().getBoolean("tracking.login-history", true)));
                plugin.messages().send(sender, "info.footer");
                return true;
            }
            default -> {
                plugin.messages().send(sender, "general.unknown-command");
                return true;
            }
        }
    }

    private String enabled(boolean enabled) {
        return plugin.messages().get(enabled ? "info.enabled" : "info.disabled");
    }
}
