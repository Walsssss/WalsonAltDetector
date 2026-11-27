package walson.one.walsonAltDetector.commands;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import walson.one.walsonAltDetector.WalsonAltDetector;
import walson.one.walsonAltDetector.models.AltMatch;
import walson.one.walsonAltDetector.models.IPRecord;
import walson.one.walsonAltDetector.models.PlayerProfile;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

public final class AltCommand implements CommandExecutor {
    private final WalsonAltDetector plugin;

    public AltCommand(WalsonAltDetector plugin) { this.plugin = plugin; }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 2) {
            plugin.messages().send(sender, "general.invalid-usage", "%usage%", "/alt <check|scan> <username>");
            return true;
        }
        String subcommand = args[0].toLowerCase();
        String username = args[1];
        if (subcommand.equals("check")) {
            if (!sender.hasPermission("walsonalt.check")) {
                plugin.messages().send(sender, "general.no-permission"); return true;
            }
            plugin.runDatabaseTask(() -> {
                try {
                    List<AltMatch> matches = plugin.getStorage().getAltMatches(username);
                    plugin.runSync(() -> showCheck(sender, username, matches));
                } catch (Exception exception) {
                    plugin.getLogger().severe("Alt check failed: " + exception.getMessage());
                    plugin.runSync(() -> plugin.messages().send(sender, "general.database-error"));
                }
            });
            return true;
        }
        if (subcommand.equals("scan")) {
            if (!sender.hasPermission("walsonalt.scan")) {
                plugin.messages().send(sender, "general.no-permission"); return true;
            }
            plugin.runDatabaseTask(() -> {
                try {
                    PlayerProfile profile = plugin.getStorage().getPlayerProfile(username);
                    plugin.runSync(() -> showScan(sender, username, profile));
                } catch (Exception exception) {
                    plugin.getLogger().severe("Player scan failed: " + exception.getMessage());
                    plugin.runSync(() -> plugin.messages().send(sender, "general.database-error"));
                }
            });
            return true;
        }
        plugin.messages().send(sender, "general.invalid-usage", "%usage%", "/alt <check|scan> <username>");
        return true;
    }

    private void showCheck(CommandSender sender, String requested, List<AltMatch> matches) {
        if (matches == null) {
            plugin.messages().send(sender, "general.player-not-found", "%player%", requested); return;
        }
        plugin.messages().send(sender, "alt-check.header");
        plugin.messages().send(sender, "alt-check.target", "%player%", requested);
        plugin.messages().send(sender, "alt-check.total", "%total%", Integer.toString(matches.size()));
        plugin.messages().send(sender, "alt-check.direct", "%direct%", Integer.toString(matches.size()));
        if (matches.isEmpty()) plugin.messages().send(sender, "alt-check.no-results");
        for (AltMatch match : matches) {
            plugin.messages().send(sender, "alt-check.username", "%username%", match.username());
            for (String ip : match.sharedIps()) plugin.messages().send(sender, "alt-check.shared-ip", "%ip%", ip);
        }
        plugin.messages().send(sender, "alt-check.footer");
    }

    private void showScan(CommandSender sender, String requested, PlayerProfile profile) {
        if (profile == null) {
            plugin.messages().send(sender, "general.player-not-found", "%player%", requested); return;
        }
        plugin.messages().send(sender, "alt-scan.header");
        plugin.messages().send(sender, "alt-scan.target", "%player%", profile.username());
        plugin.messages().send(sender, "alt-scan.total-logins", "%logins%", Long.toString(profile.totalLogins()));
        plugin.messages().send(sender, "alt-scan.unique-ips", "%ips%", Integer.toString(profile.uniqueIpCount()));
        plugin.messages().send(sender, "alt-scan.associated", "%associated%", Integer.toString(profile.associatedUsernames().size()));
        plugin.messages().send(sender, "alt-scan.first-join", "%first_seen%", formatDate(profile.firstSeen()));
        plugin.messages().send(sender, "alt-scan.last-join", "%last_seen%", formatDate(profile.lastSeen()));
        if (profile.ipRecords().isEmpty()) plugin.messages().send(sender, "alt-scan.no-history");
        else {
            plugin.messages().send(sender, "alt-scan.ip-header");
            for (IPRecord ip : profile.ipRecords()) {
                plugin.messages().send(sender, "alt-scan.ip-address", "%ip%", ip.ipAddress());
                plugin.messages().send(sender, "alt-scan.country", "%country%", ip.country());
                plugin.messages().send(sender, "alt-scan.region", "%region%", ip.region());
                plugin.messages().send(sender, "alt-scan.city", "%city%", ip.city());
                plugin.messages().send(sender, "alt-scan.isp", "%isp%", ip.isp());
                plugin.messages().send(sender, "alt-scan.organization", "%organization%", ip.organization());
                plugin.messages().send(sender, "alt-scan.asn", "%asn%", ip.asn());
                plugin.messages().send(sender, "alt-scan.vpn", "%vpn%", yesNoUnknown(ip.vpn()));
                plugin.messages().send(sender, "alt-scan.proxy", "%proxy%", yesNoUnknown(ip.proxy()));
                plugin.messages().send(sender, "alt-scan.hosting", "%hosting%", yesNoUnknown(ip.hosting()));
                plugin.messages().send(sender, "alt-scan.first-used", "%first_used%", formatDate(ip.firstUsed()));
                plugin.messages().send(sender, "alt-scan.last-used", "%last_used%", formatDate(ip.lastUsed()));
                plugin.messages().send(sender, "alt-scan.login-count", "%login_count%", Long.toString(ip.loginCount()));
            }
        }
        plugin.messages().send(sender, "alt-scan.associated-header");
        if (profile.associatedUsernames().isEmpty()) plugin.messages().send(sender, "alt-scan.no-associated");
        else for (String name : profile.associatedUsernames()) plugin.messages().send(sender, "alt-scan.associated-player", "%username%", name);
        plugin.messages().send(sender, "alt-scan.footer");
    }

    private String formatDate(long epochMillis) {
        ZoneId zone;
        try {
            zone = ZoneId.of(plugin.getConfig().getString("settings.timezone", "UTC"));
        } catch (Exception ignored) {
            zone = ZoneId.of("UTC");
        }
        return DateTimeFormatter.ofPattern("MMM dd, yyyy HH:mm")
                .withZone(zone)
                .format(Instant.ofEpochMilli(epochMillis));
    }

    private String yesNoUnknown(Boolean value) {
        if (value == null) return plugin.messages().get("status.unknown");
        return plugin.messages().get(value ? "status.yes" : "status.no");
    }
}
