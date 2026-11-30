package walson.one.walsonAltDetector.commands;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import walson.one.walsonAltDetector.WalsonAltDetector;
import walson.one.walsonAltDetector.models.AltMatch;
import walson.one.walsonAltDetector.models.IPRecord;
import walson.one.walsonAltDetector.models.PlayerProfile;

import java.lang.reflect.Method;
import java.time.Instant;
import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.ArrayList;
import java.util.stream.Collectors;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class AltCommand implements CommandExecutor, TabCompleter {
    private final WalsonAltDetector plugin;

    public AltCommand(WalsonAltDetector plugin) { this.plugin = plugin; }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length >= 3 && args[0].equalsIgnoreCase("putnote")) {
            if (!sender.hasPermission("walsonalt.putnote")) {
                plugin.messages().send(sender, "general.no-permission");
                return true;
            }
            String username = args[1];
            String note = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)).trim();
            if (note.isEmpty()) {
                sender.sendMessage("§cUsage: /alt putnote <username> <note>");
                return true;
            }
            if (note.length() > 500) {
                sender.sendMessage("§cNotes cannot exceed 500 characters.");
                return true;
            }
            plugin.runDatabaseTask(() -> {
                try {
                    plugin.getStorage().setPlayerNote(username, note);
                    plugin.runSync(() -> sender.sendMessage("§aSaved note for §e" + username + "§a."));
                } catch (Exception exception) {
                    reportError(sender, "Could not save player note", exception);
                }
            });
            return true;
        }

        if (args.length == 1 && args[0].equalsIgnoreCase("notify")) {
            if (!(sender instanceof Player player)) {
                plugin.messages().send(sender, "general.players-only");
                return true;
            }
            if (!sender.hasPermission("walsonalt.notify.toggle")) {
                plugin.messages().send(sender, "general.no-permission");
                return true;
            }
            boolean enabled = plugin.toggleNotifications(player);
            plugin.messages().send(sender, enabled ? "notifications.toggle-enabled" : "notifications.toggle-disabled");
            return true;
        }

        if (args.length == 1 && args[0].equalsIgnoreCase("notifycustom")) {
            if (!(sender instanceof Player player)) { plugin.messages().send(sender, "general.players-only"); return true; }
            if (!sender.hasPermission("walsonalt.notify.toggle")) { plugin.messages().send(sender, "general.no-permission"); return true; }
            plugin.openNotificationPreferences(player); return true;
        }
        if (args.length == 3 && (args[0].equalsIgnoreCase("removeuser") || args[0].equalsIgnoreCase("removeip"))) {
            if (!sender.hasPermission("walsonalt.remove")) { plugin.messages().send(sender, "general.no-permission"); return true; }
            String operation = args[0].toLowerCase(Locale.ROOT);
            String target = args[1];
            String association = args[2];
            boolean targetIsIp = target.contains(":") || target.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}");
            boolean associationIsIp = association.contains(":") || association.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}");
            if (operation.equals("removeuser") && (targetIsIp || associationIsIp)) {
                sender.sendMessage("§cUsage: /alt removeuser <username> <associated username>"); return true;
            }
            if (operation.equals("removeip") && !associationIsIp) {
                sender.sendMessage("§cUsage: /alt removeip <username> <IP>"); return true;
            }
            plugin.runDatabaseTask(() -> { try {
                boolean removed = plugin.getStorage().unlinkAssociation(target, association);
                plugin.runSync(() -> sender.sendMessage(removed
                        ? (operation.equals("removeuser")
                            ? "§aUnlinked " + association + " from " + target + " in both directions. IP records and login history were preserved."
                            : "§aRemoved IP " + association + " from " + target + ". Global IP data and login history were preserved.")
                        : "§cNo matching association was found."));
            } catch(Exception ex){ reportError(sender,"Association removal failed",ex); }}); return true;
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("users") || args[0].equalsIgnoreCase("ips"))) {
            String type=args[0].toLowerCase(Locale.ROOT), target=args[1];
            if (!sender.hasPermission("walsonalt." + type)) { plugin.messages().send(sender,"general.no-permission"); return true; }
            plugin.runDatabaseTask(() -> { try {
                if (type.equals("users")) { List<String> names=plugin.getStorage().getUsernamesFor(target);
                    java.util.Map<String, String> notes = new java.util.LinkedHashMap<>();
                    if (names != null) for (String name : names) notes.put(name, plugin.getStorage().getPlayerNote(name));
                    plugin.runSync(() -> {
                    if(names==null){plugin.messages().send(sender,"general.player-not-found","%player%",target);return;}
                    sender.sendMessage("§eAssociated usernames for " + target + ":");
                    if(names.isEmpty()) sender.sendMessage("§7None");
                    else names.forEach(n -> sender.sendMessage("§f- " + n + ((notes.get(n) == null || notes.get(n).isBlank()) ? "" : " §e[" + notes.get(n) + "]")));
                    });
                } else { List<IPRecord> ips=plugin.getStorage().getIpsFor(target); plugin.runSync(() -> {
                    if(ips==null){plugin.messages().send(sender,"general.player-not-found","%player%",target);return;}
                    sender.sendMessage("§eRecorded IPs for " + target + ":"); if(ips.isEmpty()) sender.sendMessage("§7None"); else ips.forEach(ip->sender.sendMessage("§f- "+ip.ipAddress()+" §7("+ip.isp()+")")); }); }
            } catch(Exception ex){reportError(sender,"Alt lookup failed",ex);} }); return true;
        }

        if (args.length < 2 || args.length > 3) {
            sendUsage(sender);
            return true;
        }

        String subcommand = args[0].toLowerCase(Locale.ROOT);
        String target = args[1];
        int page = 1;
        if (args.length == 3) {
            try {
                page = Integer.parseInt(args[2]);
                if (page < 1) throw new NumberFormatException("Page must be positive");
            } catch (NumberFormatException exception) {
                sendUsage(sender);
                return true;
            }
        }
        final int requestedPage = page;
        switch (subcommand) {
            case "check" -> {
                if (!sender.hasPermission("walsonalt.check")) {
                    plugin.messages().send(sender, "general.no-permission");
                    return true;
                }
                runUnlessRestricted(sender, target, "walsonalt.check.restricted", () ->
                        plugin.runDatabaseTask(() -> {
                            try {
                                List<AltMatch> matches = plugin.getStorage().getAltMatches(target);
                                PlayerProfile profile = plugin.getStorage().getPlayerProfile(target);
                                String note = plugin.getStorage().getPlayerNote(target);
                                java.util.Map<String, String> altNotes = new java.util.LinkedHashMap<>();
                                for (AltMatch match : matches) altNotes.put(match.username(), plugin.getStorage().getPlayerNote(match.username()));
                                plugin.runSync(() -> showCheck(sender, target, matches, profile, note, altNotes));
                            } catch (Exception exception) {
                                reportError(sender, "Alt check failed", exception);
                            }
                        }));
                return true;
            }
            case "scan" -> {
                if (!sender.hasPermission("walsonalt.scan")) {
                    plugin.messages().send(sender, "general.no-permission");
                    return true;
                }
                runUnlessRestricted(sender, target, "walsonalt.scan.restricted", () -> scan(sender, target, requestedPage));
                return true;
            }
            case "satellite" -> {
                if (!sender.hasPermission("walsonalt.satellite")) {
                    plugin.messages().send(sender, "general.no-permission");
                    return true;
                }
                runUnlessRestricted(sender, target, "walsonalt.satelite.restricted", () -> satellite(sender, target, requestedPage));
                return true;
            }
            default -> {
                sendUsage(sender);
                return true;
            }
        }
    }

    private void sendUsage(CommandSender sender) {
        plugin.messages().send(sender, "general.invalid-usage", "%usage%",
                "/alt <check|scan|satellite|users|ips> <username|ip> [page] | /alt removeuser <username> <associated username> | /alt removeip <username> <ip> | /alt notify|notifycustom | /alt putnote <username> <note>");
    }

    /**
     * Restriction nodes belong to the target player, not the staff member running the command.
     * Online targets are checked through Bukkit. Offline targets are checked through LuckPerms
     * when it is installed; without LuckPerms there is no Bukkit API for reading offline
     * permission attachments, so the command is denied rather than bypassing a possible restriction.
     */
    private void runUnlessRestricted(CommandSender sender, String target, String permission, Runnable action) {
        Player onlineTarget = Bukkit.getPlayerExact(target);
        if (onlineTarget != null) {
            if (onlineTarget.hasPermission(permission)) {
                plugin.messages().send(sender, "alt-restricted.target-restricted", "%player%", target);
            } else {
                action.run();
            }
            return;
        }

        CompletableFuture.supplyAsync(() -> checkOfflineLuckPermsPermission(target, permission))
                .whenComplete((restricted, error) -> plugin.runSync(() -> {
                    if (error != null) {
                        plugin.getLogger().warning("Could not verify restricted permission for offline target "
                                + target + ": " + error.getMessage());
                        plugin.messages().send(sender, "alt-restricted.offline-check-unavailable");
                    } else if (Boolean.TRUE.equals(restricted)) {
                        plugin.messages().send(sender, "alt-restricted.target-restricted", "%player%", target);
                    } else {
                        action.run();
                    }
                }));
    }

    private boolean checkOfflineLuckPermsPermission(String targetName, String permission) {
        Plugin luckPerms = Bukkit.getPluginManager().getPlugin("LuckPerms");
        if (luckPerms == null || !luckPerms.isEnabled()) {
            throw new IllegalStateException("LuckPerms is required to verify restrictions on offline players");
        }
        try {
            OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(targetName);
            UUID uuid = offlinePlayer.getUniqueId();
            Class<?> provider = Class.forName("net.luckperms.api.LuckPermsProvider");
            Object api = provider.getMethod("get").invoke(null);
            Object userManager = api.getClass().getMethod("getUserManager").invoke(api);
            Method loadUser = userManager.getClass().getMethod("loadUser", UUID.class);
            Object futureObject = loadUser.invoke(userManager, uuid);
            Object user = ((CompletableFuture<?>) futureObject).get(10, TimeUnit.SECONDS);
            Object cachedData = user.getClass().getMethod("getCachedData").invoke(user);
            Object permissionData = cachedData.getClass().getMethod("getPermissionData").invoke(cachedData);
            Object tristate = permissionData.getClass()
                    .getMethod("checkPermission", String.class).invoke(permissionData, permission);
            return "TRUE".equalsIgnoreCase(String.valueOf(tristate));
        } catch (Exception exception) {
            throw new IllegalStateException("LuckPerms offline permission lookup failed", exception);
        }
    }

    private void scan(CommandSender sender, String target, int page) {
        plugin.runDatabaseTask(() -> {
            try {
                PlayerProfile profile = plugin.getStorage().getPlayerProfile(target);
                if (profile == null) {
                    plugin.runSync(() -> showScan(sender, target, null, page));
                    return;
                }
                if (profile.ipRecords().isEmpty()
                        || !plugin.getConfig().getBoolean("geolocation.enabled", true)) {
                    plugin.runSync(() -> showScan(sender, target, profile, page));
                    return;
                }
                plugin.runSync(() -> plugin.messages().send(sender, "alt-scan.lookup-pending"));
                CompletableFuture<?>[] lookups = profile.ipRecords().stream()
                        .map(record -> plugin.refreshGeolocation(record.ipAddress()))
                        .toArray(CompletableFuture[]::new);
                CompletableFuture.allOf(lookups).whenComplete((ignored, lookupError) ->
                        plugin.runDatabaseTask(() -> {
                            try {
                                PlayerProfile refreshed = plugin.getStorage().getPlayerProfile(target);
                                plugin.runSync(() -> showScan(sender, target, refreshed, page));
                            } catch (Exception exception) {
                                reportError(sender, "Player scan refresh failed", exception);
                            }
                        }));
            } catch (Exception exception) {
                reportError(sender, "Player scan failed", exception);
            }
        });
    }

    private void satellite(CommandSender sender, String target, int page) {
        plugin.runDatabaseTask(() -> {
            try {
                PlayerProfile profile = plugin.getStorage().getPlayerProfile(target);
                if (profile == null) {
                    plugin.runSync(() -> showSatellite(sender, target, null, page));
                    return;
                }
                if (profile.ipRecords().isEmpty()
                        || !plugin.getConfig().getBoolean("geolocation.enabled", true)) {
                    plugin.runSync(() -> showSatellite(sender, target, profile.ipRecords(), page));
                    return;
                }
                plugin.runSync(() -> plugin.messages().send(sender, "alt-scan.lookup-pending"));
                CompletableFuture<?>[] lookups = profile.ipRecords().stream()
                        .map(record -> plugin.refreshGeolocation(record.ipAddress()))
                        .toArray(CompletableFuture[]::new);
                CompletableFuture.allOf(lookups).whenComplete((ignored, lookupError) ->
                        plugin.runDatabaseTask(() -> {
                            try {
                                PlayerProfile refreshed = plugin.getStorage().getPlayerProfile(target);
                                plugin.runSync(() -> showSatellite(sender, target,
                                        refreshed == null ? List.of() : refreshed.ipRecords(), page));
                            } catch (Exception exception) {
                                reportError(sender, "Satellite lookup failed", exception);
                            }
                        }));
            } catch (Exception exception) {
                reportError(sender, "Satellite lookup failed", exception);
            }
        });
    }

    private void showCheck(CommandSender sender, String requested, List<AltMatch> matches, PlayerProfile profile,
                           String note, java.util.Map<String, String> altNotes) {
        if (matches == null || profile == null) {
            plugin.messages().send(sender, "general.player-not-found", "%player%", requested);
            return;
        }
        plugin.messages().send(sender, "alt-check.header");
        sender.sendMessage(plugin.messages().get("alt-check.target", "%player%", profile.username())
                + ((note == null || note.isBlank()) ? "" : " §e[" + note + "]"));
        plugin.messages().send(sender, "alt-check.total", "%total%", Integer.toString(matches.size()));
        plugin.messages().send(sender, "alt-check.ip-header", "%total_ips%", Integer.toString(profile.ipRecords().size()));
        if (profile.ipRecords().isEmpty()) {
            plugin.messages().send(sender, "alt-check.no-ips");
        } else {
            List<IPRecord> records = profile.ipRecords().stream()
                    .sorted((first, second) -> Long.compare(second.lastUsed(), first.lastUsed())).toList();
            long newest = records.getFirst().lastUsed();
            for (IPRecord record : records) {
                String age = record.lastUsed() == newest ? "Current" : timeAgo(record.lastUsed());
                plugin.messages().send(sender, "alt-check.ip-entry",
                        "%ip%", record.ipAddress(), "%when%", age, "%isp%", record.isp());
            }
        }
        plugin.messages().send(sender, "alt-check.associated-header");
        if (matches.isEmpty()) plugin.messages().send(sender, "alt-check.no-results");
        else for (AltMatch match : matches) {
            String altNote = altNotes.get(match.username());
            sender.sendMessage(plugin.messages().get("alt-check.username", "%username%", match.username())
                    + ((altNote == null || altNote.isBlank()) ? "" : " §e[" + altNote + "]"));
        }
        plugin.messages().send(sender, "alt-check.footer");
    }

    private void showScan(CommandSender sender, String requested, PlayerProfile profile, int page) {
        if (profile == null) {
            plugin.messages().send(sender, "general.player-not-found", "%player%", requested);
            return;
        }
        List<List<String>> blocks = new java.util.ArrayList<>();
        blocks.add(List.of(
                plugin.messages().get("alt-scan.header"),
                plugin.messages().get("alt-scan.target", "%player%", profile.username()),
                plugin.messages().get("alt-scan.total-logins", "%logins%", Long.toString(profile.totalLogins())),
                plugin.messages().get("alt-scan.unique-ips", "%ips%", Integer.toString(profile.uniqueIpCount())),
                plugin.messages().get("alt-scan.associated", "%associated%", Integer.toString(profile.associatedUsernames().size())),
                plugin.messages().get("alt-scan.first-join", "%first_seen%", formatDate(profile.firstSeen())),
                plugin.messages().get("alt-scan.last-join", "%last_seen%", formatDate(profile.lastSeen())),
                plugin.messages().get("alt-scan.ip-header")
        ));
        if (profile.ipRecords().isEmpty()) {
            blocks.add(List.of(plugin.messages().get("alt-scan.no-history")));
        } else {
            for (IPRecord ip : profile.ipRecords()) {
                blocks.add(List.of(
                        plugin.messages().get("alt-scan.ip-address", "%ip%", ip.ipAddress()),
                        plugin.messages().get("alt-scan.country", "%country%", ip.country()),
                        plugin.messages().get("alt-scan.country-code", "%country_code%", ip.countryCode()),
                        plugin.messages().get("alt-scan.isp", "%isp%", ip.isp()),
                        plugin.messages().get("alt-scan.organization", "%organization%", ip.organization()),
                        plugin.messages().get("alt-scan.vpn", "%vpn%", yesNoUnknown(ip.vpn())),
                        plugin.messages().get("alt-scan.tor", "%tor%", yesNoUnknown(ip.tor())),
                        plugin.messages().get("alt-scan.first-used", "%first_used%", formatDate(ip.firstUsed())),
                        plugin.messages().get("alt-scan.last-used", "%last_used%", formatDate(ip.lastUsed())),
                        plugin.messages().get("alt-scan.login-count", "%login_count%", Long.toString(ip.loginCount()))
                ));
            }
        }
        blocks.add(List.of(plugin.messages().get("alt-scan.associated-header")));
        if (profile.associatedUsernames().isEmpty()) {
            blocks.add(List.of(plugin.messages().get("alt-scan.no-associated")));
        } else {
            for (String name : profile.associatedUsernames()) {
                blocks.add(List.of(plugin.messages().get("alt-scan.associated-player", "%username%", name)));
            }
        }
        sendPagedBlocks(sender, "scan", requested, page, blocks);
    }

    private void showSatellite(CommandSender sender, String requested, List<IPRecord> records, int page) {
        if (records == null) {
            plugin.messages().send(sender, "general.player-not-found", "%player%", requested);
            return;
        }
        List<List<String>> blocks = new java.util.ArrayList<>();
        blocks.add(List.of(
                plugin.messages().get("alt-satellite.header"),
                plugin.messages().get("alt-satellite.target", "%target%", requested)
        ));
        if (records.isEmpty()) {
            blocks.add(List.of(plugin.messages().get("alt-satellite.no-history")));
        } else {
            for (IPRecord ip : records) {
                blocks.add(List.of(
                        plugin.messages().get("alt-satellite.ip", "%ip%", ip.ipAddress()),
                        plugin.messages().get("alt-satellite.country", "%country%", ip.country()),
                        plugin.messages().get("alt-satellite.region", "%region%", ip.region()),
                        plugin.messages().get("alt-satellite.city", "%city%", ip.city()),
                        plugin.messages().get("alt-satellite.isp", "%isp%", ip.isp()),
                        plugin.messages().get("alt-satellite.asn", "%asn%", ip.asn()),
                        plugin.messages().get("alt-satellite.coordinates", "%coordinates%",
                                coordinates(ip.latitude(), ip.longitude()))
                ));
            }
        }
        sendPagedBlocks(sender, "satellite", requested, page, blocks);
    }

    private void sendPagedBlocks(CommandSender sender, String command, String target, int requestedPage,
                                 List<List<String>> blocks) {
        final int linesPerPage = 14;
        List<List<String>> pages = new java.util.ArrayList<>();
        List<String> current = new java.util.ArrayList<>();
        for (List<String> block : blocks) {
            if (!current.isEmpty() && current.size() + block.size() > linesPerPage) {
                pages.add(List.copyOf(current));
                current.clear();
            }
            current.addAll(block);
        }
        if (!current.isEmpty()) pages.add(List.copyOf(current));
        if (pages.isEmpty()) pages.add(List.of());

        int page = Math.min(requestedPage, pages.size());
        if (requestedPage > pages.size()) {
            plugin.messages().send(sender, "alt-pages.invalid-page", "%page%", Integer.toString(pages.size()));
            page = pages.size();
        }
        for (String line : pages.get(page - 1)) sender.sendMessage(line);
        sender.sendMessage(plugin.messages().get("alt-pages.indicator",
                "%page%", Integer.toString(page), "%pages%", Integer.toString(pages.size())));

        if (sender instanceof Player player) {
            Component navigation = Component.empty();
            if (page > 1) {
                navigation = navigation.append(legacy("&e[Previous]").clickEvent(
                        ClickEvent.runCommand("/alt " + command + " " + target + " " + (page - 1))));
            }
            if (page > 1 && page < pages.size()) navigation = navigation.append(legacy(" &8| "));
            if (page < pages.size()) {
                navigation = navigation.append(legacy("&e[Next]").clickEvent(
                        ClickEvent.runCommand("/alt " + command + " " + target + " " + (page + 1))));
            }
            if (page > 1 || page < pages.size()) player.sendMessage(navigation);
        } else if (page < pages.size()) {
            plugin.messages().send(sender, "alt-pages.console-next", "%command%",
                    "/alt " + command + " " + target + " " + (page + 1));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> roots = new ArrayList<>(List.of("check", "scan", "satellite", "users", "ips", "notify", "notifycustom", "putnote"));
            if (sender.hasPermission("walsonalt.remove")) { roots.add("removeuser"); roots.add("removeip"); }
            return roots.stream().distinct()
                    .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(args[0].toLowerCase(Locale.ROOT)))
                    .filter(value -> !value.equals("check") || sender.hasPermission("walsonalt.check"))
                    .filter(value -> !value.equals("scan") || sender.hasPermission("walsonalt.scan"))
                    .filter(value -> !value.equals("satellite") || sender.hasPermission("walsonalt.satellite"))
                    .filter(value -> !value.equals("users") || sender.hasPermission("walsonalt.users"))
                    .filter(value -> !value.equals("ips") || sender.hasPermission("walsonalt.ips"))
                    .filter(value -> !value.equals("notify") && !value.equals("notifycustom")
                            || sender.hasPermission("walsonalt.notify.toggle"))
                    .filter(value -> !value.equals("putnote") || sender.hasPermission("walsonalt.putnote"))
                    .toList();
        }
        if (args.length == 2) {
            String first = args[0].toLowerCase(Locale.ROOT);
            if (first.equals("putnote") && sender.hasPermission("walsonalt.putnote")) {
                return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                        .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                        .sorted(String.CASE_INSENSITIVE_ORDER).toList();
            }
            if (first.equals("check") || first.equals("scan") || first.equals("satellite")
                    || first.equals("users") || first.equals("ips")) {
                return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                        .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                        .sorted(String.CASE_INSENSITIVE_ORDER).toList();
            }
            if ((first.equals("removeuser") || first.equals("removeip")) && sender.hasPermission("walsonalt.remove")) {
                return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                        .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                        .sorted(String.CASE_INSENSITIVE_ORDER).toList();
            }
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("removeuser")
                && sender.hasPermission("walsonalt.remove")) {
            return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[2].toLowerCase(Locale.ROOT)))
                    .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        }
        if (args.length == 3 && (args[0].equalsIgnoreCase("scan") || args[0].equalsIgnoreCase("satellite"))) {
            return List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10")
                    .stream().filter(value -> value.startsWith(args[2])).toList();
        }
        return List.of();
    }

    private Component legacy(String text) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(text);
    }

    private String timeAgo(long epochMillis) {
        long seconds = Math.max(0L, Duration.between(Instant.ofEpochMilli(epochMillis), Instant.now()).getSeconds());
        if (seconds < 60) return seconds + " seconds ago";
        long minutes = seconds / 60;
        if (minutes < 60) return minutes + " minutes ago";
        long hours = minutes / 60;
        if (hours < 24) return hours + " hours ago";
        long days = hours / 24;
        if (days < 30) return days + " days ago";
        long months = days / 30;
        if (months < 12) return months + " months ago";
        return (months / 12) + " years ago";
    }

    private void reportError(CommandSender sender, String action, Exception exception) {
        plugin.getLogger().severe(action + ": " + exception.getMessage());
        plugin.runSync(() -> plugin.messages().send(sender, "general.database-error"));
    }

    private String formatDate(long epochMillis) {
        ZoneId zone;
        try { zone = ZoneId.of(plugin.getConfig().getString("settings.timezone", "UTC")); }
        catch (Exception ignored) { zone = ZoneId.of("UTC"); }
        return DateTimeFormatter.ofPattern("MMM dd, yyyy HH:mm").withZone(zone)
                .format(Instant.ofEpochMilli(epochMillis));
    }

    private String coordinates(Double latitude, Double longitude) {
        if (latitude == null || longitude == null) return plugin.messages().get("status.unknown");
        return String.format(Locale.ROOT, "%.4f, %.4f", latitude, longitude);
    }

    private String yesNoUnknown(Boolean value) {
        if (value == null) return plugin.messages().get("status.unknown");
        return plugin.messages().get(value ? "status.yes" : "status.no");
    }
}
