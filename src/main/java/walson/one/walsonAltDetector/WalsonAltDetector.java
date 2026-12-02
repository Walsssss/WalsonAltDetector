package walson.one.walsonAltDetector;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import walson.one.walsonAltDetector.commands.AltCommand;
import walson.one.walsonAltDetector.commands.WalsonAltCommand;
import walson.one.walsonAltDetector.listeners.PlayerConnectionListener;
import walson.one.walsonAltDetector.listeners.NotificationPreferenceListener;
import walson.one.walsonAltDetector.geolocation.GeoLocationManager;
import walson.one.walsonAltDetector.models.GeoLocation;
import walson.one.walsonAltDetector.managers.MessageManager;
import walson.one.walsonAltDetector.models.LoginResult;
import walson.one.walsonAltDetector.storage.JdbcStorage;
import walson.one.walsonAltDetector.integrations.discord.DiscordIntegration;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.configuration.file.FileConfiguration;
import java.util.UUID;
import java.util.List;
import java.util.Map;
import java.sql.SQLException;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class WalsonAltDetector extends JavaPlugin {
    private JdbcStorage storage;
    private ExecutorService databaseExecutor;
    private MessageManager messageManager;
    private String activeStorageType;
    private GeoLocationManager geoLocationManager;
    private File notificationPreferencesFile;
    private YamlConfiguration notificationPreferences;
    private NotificationPreferenceListener notificationGui;
    private DiscordIntegration discordIntegration;
    private FileConfiguration discordConfig;
    private FileConfiguration discordMessagesConfig;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
            getLogger().severe("Could not create plugin data folder.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        loadConfigDefaults();
        loadDiscordConfig();
        loadDiscordMessages();
        messageManager = new MessageManager(this);
        loadNotificationPreferences();
        databaseExecutor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "WalsonAltDetector-Database");
            thread.setDaemon(true);
            return thread;
        });
        try {
            initializeDatabase();
            if (getConfig().getBoolean("integration.velocity.enabled", false)
                    && !"MYSQL".equals(activeStorageType)) {
                throw new SQLException("Velocity integration requires storage.type: MYSQL on every backend server.");
            }
        } catch (Exception exception) {
            getLogger().severe("Could not initialize database: " + exception.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            shutdownExecutor();
            return;
        }

        if (getCommand("walsonalt") == null || getCommand("alt") == null) {
            getLogger().severe("Commands are missing from plugin.yml.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        geoLocationManager = new GeoLocationManager(this);

        WalsonAltCommand mainCommand = new WalsonAltCommand(this);
        AltCommand altCommand = new AltCommand(this);
        getCommand("walsonalt").setExecutor(mainCommand);
        getCommand("walsonalt").setTabCompleter(mainCommand);
        getCommand("alt").setExecutor(altCommand);
        getCommand("alt").setTabCompleter(altCommand);
        getServer().getPluginManager().registerEvents(new PlayerConnectionListener(this), this);
        notificationGui = new NotificationPreferenceListener(this);
        getServer().getPluginManager().registerEvents(notificationGui, this);

        if (getConfig().getBoolean("integration.velocity.enabled", false)) {
            discordIntegration = null;
            getLogger().info("Velocity central mode is enabled. Discord notifications and moderation are owned by the proxy.");
        } else {
            discordIntegration = new DiscordIntegration(this);
            discordIntegration.start();
        }

        printStartupBanner();
    }


    private void printStartupBanner() {
        String version = getDescription().getVersion();
        var console = getServer().getConsoleSender();
        String border = "§8§m------------------------------------------------------------";

        console.sendMessage(border);
        console.sendMessage("§d§l                WALSON ALT DETECTOR");
        console.sendMessage("§7                         Version §f" + version);
        console.sendMessage(" ");
        console.sendMessage("§7  Developed by §dWalson");
        console.sendMessage("§7  §bhttps://github.com/Walsssss");
        console.sendMessage("§7  Storage: §f" + activeStorageType + "   §8|   §aPlugin enabled");
        console.sendMessage(" ");
        console.sendMessage("§8  Copyright © 2026 Walson. All rights reserved.");
        console.sendMessage(border);
    }

    private void loadConfigDefaults() {
        try (InputStream input = getResource("config.yml")) {
            if (input == null) return;
            YamlConfiguration defaults = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(input, StandardCharsets.UTF_8));
            getConfig().setDefaults(defaults);
            getConfig().options().copyDefaults(true);
            saveConfig();
        } catch (IOException exception) {
            getLogger().warning("Could not update config.yml defaults: " + exception.getMessage());
        }
    }

    private void loadDiscordConfig() {
        File file = new File(getDataFolder(), "discord.yml");
        boolean created = !file.exists();
        if (created) saveResource("discord.yml", false);
        discordConfig = YamlConfiguration.loadConfiguration(file);

        // Migrate the former shared staff-role list into per-action role lists.
        List<String> legacyStaffRoles = discordConfig.getStringList("discord.staff-role-ids");
        if (!legacyStaffRoles.isEmpty()) {
            for (String action : List.of("ban", "unban", "kick", "note")) {
                String rolePath = "discord.actions." + action + ".role-ids";
                if (!discordConfig.contains(rolePath)) discordConfig.set(rolePath, legacyStaffRoles);
            }
            discordConfig.set("discord.staff-role-ids", null);
        }

        // Migrate legacy Discord settings from config.yml once, without overwriting discord.yml.
        if (created && getConfig().isConfigurationSection("discord")) {
            var legacySection = getConfig().getConfigurationSection("discord");
            if (legacySection != null) {
                for (var entry : legacySection.getValues(true).entrySet()) {
                    discordConfig.set("discord." + entry.getKey(), entry.getValue());
                }
            }
        }

        try (InputStream input = getResource("discord.yml")) {
            if (input != null) {
                YamlConfiguration defaults = YamlConfiguration.loadConfiguration(
                        new InputStreamReader(input, StandardCharsets.UTF_8));
                discordConfig.setDefaults(defaults);
                discordConfig.options().copyDefaults(true);
                discordConfig.save(file);
            }
        } catch (IOException exception) {
            getLogger().warning("Could not update discord.yml defaults: " + exception.getMessage());
        }

        if (getConfig().isConfigurationSection("discord")) {
            getConfig().set("discord", null);
            saveConfig();
        }
    }


    private void loadDiscordMessages() {
        File file = new File(getDataFolder(), "discord-messages.yml");
        if (!file.exists()) saveResource("discord-messages.yml", false);
        discordMessagesConfig = YamlConfiguration.loadConfiguration(file);
        try (InputStream input = getResource("discord-messages.yml")) {
            if (input != null) {
                YamlConfiguration defaults = YamlConfiguration.loadConfiguration(
                        new InputStreamReader(input, StandardCharsets.UTF_8));
                discordMessagesConfig.setDefaults(defaults);
                discordMessagesConfig.options().copyDefaults(true);
                discordMessagesConfig.save(file);
            }
        } catch (IOException exception) {
            getLogger().warning("Could not update discord-messages.yml defaults: " + exception.getMessage());
        }
    }

    public String getDiscordMessage(String path, Map<String, String> placeholders) {
        String value = discordMessagesConfig == null ? null : discordMessagesConfig.getString(path);
        if (value == null) value = path;
        if (placeholders != null) {
            for (var entry : placeholders.entrySet()) {
                value = value.replace("{" + entry.getKey() + "}", entry.getValue() == null ? "" : entry.getValue());
            }
        }
        return value;
    }

    public String getDiscordMessage(String path) { return getDiscordMessage(path, java.util.Map.of()); }

    private void initializeDatabase() throws SQLException {
        String type = getConfig().getString("storage.type", "SQLITE").toUpperCase(Locale.ROOT);
        if (type.equals("SQLITE")) {
            String filename = getConfig().getString("storage.sqlite.filename", "database.db");
            File databaseFile = new File(getDataFolder(), filename);
            File parent = databaseFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new SQLException("Could not create SQLite database directory.");
            }
            storage = new JdbcStorage("jdbc:sqlite:" + databaseFile.getAbsolutePath(), null, null, true);
        } else if (type.equals("MYSQL")) {
            String host = getConfig().getString("storage.mysql.host", "127.0.0.1");
            int port = getConfig().getInt("storage.mysql.port", 3306);
            String database = getConfig().getString("storage.mysql.database", "walson_altdetector");
            String jdbcUrl = "jdbc:mysql://" + host + ":" + port + "/" + database
                    + "?useSSL=" + getConfig().getBoolean("storage.mysql.use-ssl", false)
                    + "&serverTimezone=UTC&allowPublicKeyRetrieval=false";
            storage = new JdbcStorage(jdbcUrl,
                    getConfig().getString("storage.mysql.username", "root"),
                    getConfig().getString("storage.mysql.password", ""), false);
        } else {
            throw new SQLException("Unsupported storage type: " + type);
        }
        activeStorageType = type;
    }

    public void trackLogin(String username, String ipAddress) {
        if (storage == null || databaseExecutor == null || databaseExecutor.isShutdown()) return;
        databaseExecutor.execute(() -> {
            try {
                LoginResult result = storage.recordLogin(username, ipAddress, System.currentTimeMillis());
                PlayerProfileSnapshot snapshot = getCachedIpSnapshot(username, ipAddress);
                if (isVelocityCentralMode()) {
                    // In central mode, wait for the geolocation lookup (or a valid cache hit)
                    // before inserting the alert. This prevents Velocity from sending an
                    // initial embed containing placeholder ISP/location values.
                    scheduleCentralLoginEvents(result, snapshot);
                } else {
                    enqueueCentralLoginEvents(result, snapshot);
                    scheduleGeolocationLookup(ipAddress);
                }
                runSync(() -> {
                    handleDetection(result);
                    if (snapshot != null && Boolean.TRUE.equals(snapshot.vpn())) {
                        handleVpnJoin(username, ipAddress, snapshot.country(), snapshot.isp());
                    }
                    if (discordIntegration != null) {
                        discordIntegration.onLogin(result, snapshot == null ? null : snapshot.isp(),
                                snapshot == null ? null : snapshot.country(), snapshot == null ? null : snapshot.region(),
                                snapshot == null ? null : snapshot.city(), snapshot == null ? null : snapshot.vpn(),
                                snapshot == null ? null : snapshot.tor());
                    }
                });
            } catch (SQLException exception) {
                getLogger().severe("Failed to record login for " + username + ": " + exception.getMessage());
            }
        });
    }

    private PlayerProfileSnapshot getCachedIpSnapshot(String username, String ipAddress) throws SQLException {
        var profile = storage.getPlayerProfile(username);
        if (profile == null) return null;
        return profile.ipRecords().stream()
                .filter(record -> record.ipAddress().equals(ipAddress))
                .findFirst()
                .map(record -> new PlayerProfileSnapshot(record.vpn(), record.tor(), record.country(),
                        record.region(), record.city(), record.isp()))
                .orElse(null);
    }

    private record PlayerProfileSnapshot(Boolean vpn, Boolean tor, String country, String region, String city, String isp) { }

    /**
     * Queues central login alerts only after geolocation has completed, unless a
     * fresh cached result is already available. Player login itself is never blocked.
     */
    private void scheduleCentralLoginEvents(LoginResult result, PlayerProfileSnapshot cachedSnapshot) {
        if (result == null || !isVelocityCentralMode()) return;
        String ipAddress = result.ipAddress();

        if (geoLocationManager == null || !getConfig().getBoolean("geolocation.enabled", true)) {
            enqueueCentralLoginEvents(result, cachedSnapshot);
            return;
        }

        boolean cacheEnabled = getConfig().getBoolean("geolocation.cache-results", true);
        long cacheHours = Math.max(1L, getConfig().getLong("geolocation.cache-duration-hours", 168));
        long cacheMillis = cacheEnabled ? TimeUnit.HOURS.toMillis(cacheHours) : 0L;
        try {
            if (!storage.shouldLookupGeo(ipAddress, cacheMillis)) {
                enqueueCentralLoginEvents(result, cachedSnapshot);
                return;
            }
        } catch (SQLException exception) {
            getLogger().warning("Could not check geolocation cache for " + ipAddress
                    + "; queuing the login alert with cached data: " + exception.getMessage());
            enqueueCentralLoginEvents(result, cachedSnapshot);
            return;
        }

        geoLocationManager.lookup(ipAddress).whenComplete((geo, error) -> {
            runDatabaseTask(() -> {
                if (error != null || geo == null) {
                    if (error != null) {
                        getLogger().warning("Geolocation lookup failed for " + ipAddress
                                + "; queuing the login alert with cached data: " + error.getMessage());
                    }
                    enqueueCentralLoginEvents(result, cachedSnapshot);
                    return;
                }
                try {
                    storage.updateGeoLocation(geo);
                    PlayerProfileSnapshot enriched = new PlayerProfileSnapshot(
                            geo.vpn(), geo.tor(), geo.country(), geo.region(), geo.city(), geo.isp());
                    enqueueCentralLoginEvents(result, enriched);
                    runSync(() -> handleGeoDetection(geo));
                } catch (SQLException exception) {
                    getLogger().severe("Could not save geolocation for " + ipAddress
                            + "; queuing the login alert with cached data: " + exception.getMessage());
                    enqueueCentralLoginEvents(result, cachedSnapshot);
                }
            });
        });
    }

    private boolean isVelocityCentralMode() {
        return getConfig().getBoolean("integration.velocity.enabled", false)
                && "MYSQL".equalsIgnoreCase(activeStorageType);
    }

    private void enqueueCentralLoginEvents(LoginResult result, PlayerProfileSnapshot snapshot) {
        if (!isVelocityCentralMode() || result == null) return;
        List<String> types = new java.util.ArrayList<>();
        if (result.newUsername()) types.add("new-username");
        if (result.newIpForUsername()) types.add("new-ip");
        if (snapshot != null && Boolean.TRUE.equals(snapshot.vpn())) types.add("vpn-detected");
        if (snapshot != null && Boolean.TRUE.equals(snapshot.tor())) types.add("tor-detected");
        for (String type : types) {
            JsonObject payload = new JsonObject();
            payload.addProperty("eventType", type);
            payload.addProperty("server", getConfig().getString("integration.velocity.server-id", "unknown"));
            payload.addProperty("username", result.username());
            payload.addProperty("ip", result.ipAddress());
            payload.addProperty("isp", snapshot == null ? "Unknown" : snapshot.isp());
            payload.addProperty("country", snapshot == null ? "Unknown" : snapshot.country());
            payload.addProperty("region", snapshot == null ? "Unknown" : snapshot.region());
            payload.addProperty("city", snapshot == null ? "Unknown" : snapshot.city());
            if (snapshot == null || snapshot.vpn() == null) payload.add("vpn", com.google.gson.JsonNull.INSTANCE);
            else payload.addProperty("vpn", snapshot.vpn());
            if (snapshot == null || snapshot.tor() == null) payload.add("tor", com.google.gson.JsonNull.INSTANCE);
            else payload.addProperty("tor", snapshot.tor());
            JsonArray related = new JsonArray();
            result.associatedUsernames().stream().filter(name -> !name.equalsIgnoreCase(result.username())).forEach(related::add);
            payload.add("related", related);
            payload.addProperty("timestamp", result.timestamp());
            String rawKey = switch (type) {
                case "new-username" -> type + "|" + result.username().toLowerCase(Locale.ROOT);
                case "new-ip" -> type + "|" + result.username().toLowerCase(Locale.ROOT) + "|" + result.ipAddress();
                case "vpn-detected", "tor-detected" -> type + "|" + result.ipAddress();
                case "shared-ip" -> type + "|" + result.username().toLowerCase(Locale.ROOT) + "|" + result.ipAddress() + "|" + (result.timestamp() / 10_000L);
                default -> type + "|" + result.username().toLowerCase(Locale.ROOT) + "|" + result.ipAddress() + "|" + result.timestamp();
            };
            String eventKey = java.util.UUID.nameUUIDFromBytes(rawKey.getBytes(StandardCharsets.UTF_8)).toString();
            try {
                storage.enqueueDiscordEvent(eventKey, type, payload.toString(), result.timestamp());
            } catch (SQLException exception) {
                getLogger().warning("Could not queue Velocity Discord event " + type + ": " + exception.getMessage());
            }
        }
    }

    private void enqueueCentralGeoEvents(GeoLocation geo) {
        if (!isVelocityCentralMode() || geo == null) return;
        List<String> types = new java.util.ArrayList<>();
        if (Boolean.TRUE.equals(geo.vpn())) types.add("vpn-detected");
        if (Boolean.TRUE.equals(geo.tor())) types.add("tor-detected");
        for (String type : types) {
            JsonObject payload = new JsonObject();
            payload.addProperty("eventType", type);
            payload.addProperty("server", getConfig().getString("integration.velocity.server-id", "unknown"));
            payload.addProperty("username", "Unknown");
            payload.addProperty("ip", geo.ipAddress());
            payload.addProperty("isp", geo.isp());
            payload.addProperty("country", geo.country());
            payload.addProperty("region", geo.region());
            payload.addProperty("city", geo.city());
            if (geo.vpn() == null) payload.add("vpn", com.google.gson.JsonNull.INSTANCE); else payload.addProperty("vpn", geo.vpn());
            if (geo.tor() == null) payload.add("tor", com.google.gson.JsonNull.INSTANCE); else payload.addProperty("tor", geo.tor());
            payload.add("related", new JsonArray());
            long timestamp = System.currentTimeMillis();
            payload.addProperty("timestamp", timestamp);
            // Stable per-IP/type key prevents both backend instances from posting the same geo result.
            String eventKey = java.util.UUID.nameUUIDFromBytes((type + "|" + geo.ipAddress())
                    .getBytes(StandardCharsets.UTF_8)).toString();
            try {
                storage.enqueueDiscordEvent(eventKey, type, payload.toString(), timestamp);
            } catch (SQLException exception) {
                getLogger().warning("Could not queue Velocity geolocation event " + type + ": " + exception.getMessage());
            }
        }
    }

    private void handleVpnJoin(String username, String ip, String country, String isp) {
        if (!getConfig().getBoolean("notifications.enabled", true)
                || !getConfig().getBoolean("notifications.join-alerts.enabled", true)
                || !getConfig().getBoolean("notifications.events.vpn-detected", true)
                || !getConfig().getBoolean("geolocation.detect.vpn", true)) return;
        notifyStaffTemplate("notifications.vpn-detected",
                "%ip%", ip, "%country%", country, "%isp%", isp);
    }

    private void scheduleGeolocationLookup(String ipAddress) {
        if (geoLocationManager == null
                || !getConfig().getBoolean("geolocation.enabled", true)) return;

        boolean cacheEnabled = getConfig().getBoolean("geolocation.cache-results", true);
        long cacheHours = Math.max(1L, getConfig().getLong(
                "geolocation.cache-duration-hours", 168));
        long cacheMillis = cacheEnabled
                ? java.util.concurrent.TimeUnit.HOURS.toMillis(cacheHours) : 0L;
        try {
            if (!storage.shouldLookupGeo(ipAddress, cacheMillis)) return;
        } catch (SQLException exception) {
            getLogger().warning("Could not check geolocation cache for " + ipAddress
                    + ": " + exception.getMessage());
            return;
        }

        geoLocationManager.lookup(ipAddress).whenComplete((geo, error) -> {
            if (error != null || geo == null) return;
            runDatabaseTask(() -> {
                try {
                    storage.updateGeoLocation(geo);
                    enqueueCentralGeoEvents(geo);
                    runSync(() -> handleGeoDetection(geo));
                } catch (SQLException exception) {
                    getLogger().severe("Could not save geolocation for " + ipAddress
                            + ": " + exception.getMessage());
                }
            });
        });
    }


    /**
     * Ensures an IP has a usable, reasonably fresh geolocation record.
     * Used by /alt scan to backfill historical IPs as well as by join tracking.
     */
    public CompletableFuture<Void> refreshGeolocation(String ipAddress) {
        CompletableFuture<Void> completion = new CompletableFuture<>();
        if (geoLocationManager == null || storage == null
                || !getConfig().getBoolean("geolocation.enabled", true)) {
            completion.complete(null);
            return completion;
        }

        runDatabaseTask(() -> {
            try {
                boolean cacheEnabled = getConfig().getBoolean("geolocation.cache-results", true);
                long cacheHours = Math.max(1L, getConfig().getLong(
                        "geolocation.cache-duration-hours", 168));
                long cacheMillis = cacheEnabled
                        ? TimeUnit.HOURS.toMillis(cacheHours) : 0L;

                if (!storage.shouldLookupGeo(ipAddress, cacheMillis)) {
                    completion.complete(null);
                    return;
                }

                geoLocationManager.lookup(ipAddress).whenComplete((geo, error) -> {
                    if (error != null) {
                        completion.completeExceptionally(error);
                        return;
                    }
                    if (geo == null) {
                        completion.complete(null);
                        return;
                    }

                    runDatabaseTask(() -> {
                        try {
                            storage.updateGeoLocation(geo);
                            enqueueCentralGeoEvents(geo);
                            runSync(() -> handleGeoDetection(geo));
                            completion.complete(null);
                        } catch (SQLException exception) {
                            completion.completeExceptionally(exception);
                            getLogger().warning("Could not save refreshed geolocation for "
                                    + ipAddress + ": " + exception.getMessage());
                        }
                    });
                });
            } catch (SQLException exception) {
                completion.completeExceptionally(exception);
                getLogger().warning("Could not check geolocation cache for "
                        + ipAddress + ": " + exception.getMessage());
            }
        });
        return completion;
    }

    private void handleGeoDetection(GeoLocation geo) {
        if (discordIntegration != null) discordIntegration.onGeoDetection(geo);
        if (!getConfig().getBoolean("notifications.enabled", true)) return;
        String ip = geo.ipAddress();
        if (Boolean.TRUE.equals(geo.vpn())
                && getConfig().getBoolean("geolocation.detect.vpn", true)
                && getConfig().getBoolean("notifications.events.vpn-detected", true)
                && getConfig().getBoolean("notifications.join-alerts.enabled", true)) {
            notifyStaffTemplate("notifications.vpn-detected",
                    "%ip%", ip, "%country%", geo.country(), "%isp%", geo.isp());
        }
        if (Boolean.TRUE.equals(geo.tor())
                && getConfig().getBoolean("geolocation.detect.tor", true)
                && getConfig().getBoolean("notifications.events.tor-detected", true)
                && getConfig().getBoolean("notifications.join-alerts.enabled", true)) {
            notifyStaffTemplate("notifications.tor-detected",
                    "%ip%", ip, "%country%", geo.country(), "%isp%", geo.isp());
        }
    }

    private void handleDetection(LoginResult result) {
        if (!getConfig().getBoolean("notifications.enabled", true)) return;
        String username = result.username();
        String ip = result.ipAddress();
        if (result.newUsername() && getConfig().getBoolean("notifications.events.new-username", true)) {
            notifyStaffTemplate("notifications.new-username", "%username%", username, "%ip%", ip);
        }
        if (result.newIpForUsername() && getConfig().getBoolean("notifications.events.new-ip", true)) {
            notifyStaffTemplate("notifications.new-ip", "%username%", username, "%ip%", ip);
        }
        if (result.hasSharedIp()
                && getConfig().getBoolean("notifications.join-alerts.enabled", true)
                && getConfig().getBoolean("notifications.events.shared-ip", true)) {
            notifyStaffTemplate("notifications.shared-ip", "%usernames%",
                    String.join(", ", result.associatedUsernames()), "%ip%", ip);
        }
    }

    private void notifyStaffTemplate(String path, String... replacements) {
        String permission = getConfig().getString("notifications.permission", "walsonalt.notify");
        String message = messageManager.get(path, replacements);
        for (Player player : Bukkit.getOnlinePlayers()) {
            String eventKey = path.substring(path.lastIndexOf('.') + 1);
            if (player.hasPermission(permission) && isNotificationEnabled(player.getUniqueId())
                    && isNotificationEventEnabled(player.getUniqueId(), eventKey)) player.sendMessage(message);
        }
    }

    private void loadNotificationPreferences() {
        notificationPreferencesFile = new File(getDataFolder(), "notification-preferences.yml");
        if (!notificationPreferencesFile.exists()) {
            try {
                if (!notificationPreferencesFile.createNewFile()) {
                    getLogger().warning("Could not create notification-preferences.yml");
                }
            } catch (IOException exception) {
                getLogger().warning("Could not create notification preferences: " + exception.getMessage());
            }
        }
        notificationPreferences = YamlConfiguration.loadConfiguration(notificationPreferencesFile);
    }

    public boolean isNotificationEventEnabled(String event) { return getConfig().getBoolean("notifications.events." + event, true); }
    public boolean isNotificationEventEnabled(UUID uuid, String event) { return notificationPreferences == null || notificationPreferences.getBoolean("players." + uuid + ".events." + event, true); }
    public void toggleNotificationEvent(Player player, String event) {
        UUID uuid=player.getUniqueId(); boolean enabled=!isNotificationEventEnabled(uuid,event);
        notificationPreferences.set("players."+uuid+".events."+event,enabled);
        try { notificationPreferences.save(notificationPreferencesFile); player.sendMessage(enabled?"§aEnabled "+event+" notifications.":"§cDisabled "+event+" notifications."); }
        catch(IOException ex){getLogger().warning("Could not save notification preference: "+ex.getMessage());}
    }
    public void openNotificationPreferences(Player player) { if(notificationGui!=null) notificationGui.open(player); }

    public boolean isNotificationEnabled(UUID uuid) {
        return notificationPreferences == null
                || notificationPreferences.getBoolean("players." + uuid + ".enabled", true);
    }

    public boolean toggleNotifications(Player player) {
        boolean enabled = !isNotificationEnabled(player.getUniqueId());
        notificationPreferences.set("players." + player.getUniqueId() + ".enabled", enabled);
        try {
            notificationPreferences.save(notificationPreferencesFile);
        } catch (IOException exception) {
            getLogger().severe("Could not save notification preferences: " + exception.getMessage());
            return isNotificationEnabled(player.getUniqueId());
        }
        return enabled;
    }

    public void runDatabaseTask(Runnable task) {
        if (databaseExecutor == null || databaseExecutor.isShutdown()) return;
        databaseExecutor.execute(task);
    }

    public void runSync(Runnable task) {
        if (!isEnabled()) return;
        Bukkit.getScheduler().runTask(this, task);
    }

    public String getActiveStorageType() { return activeStorageType; }

    public void reloadPluginFiles(CommandSender sender) {
        reloadConfig();
        loadConfigDefaults();
        loadDiscordConfig();
        loadDiscordMessages();
        messageManager.reload();
        if (discordIntegration != null) discordIntegration.stop();
        if (getConfig().getBoolean("integration.velocity.enabled", false)) {
            discordIntegration = null;
        } else {
            discordIntegration = new DiscordIntegration(this);
            discordIntegration.start();
        }
        String configured = getConfig().getString("storage.type", "SQLITE").toUpperCase(Locale.ROOT);
        if (!configured.equals(activeStorageType)) {
            messageManager.send(sender, "reload.storage-restart-required");
        } else {
            messageManager.send(sender, "reload.success");
        }
    }

    public MessageManager messages() { return messageManager; }
    public JdbcStorage getStorage() { return storage; }
    public FileConfiguration getDiscordConfig() { return discordConfig; }
    public FileConfiguration getDiscordMessagesConfig() { return discordMessagesConfig; }

    private void shutdownExecutor() {
        if (databaseExecutor != null) {
            databaseExecutor.shutdown();
            try {
                if (!databaseExecutor.awaitTermination(5, TimeUnit.SECONDS)) databaseExecutor.shutdownNow();
            } catch (InterruptedException exception) {
                databaseExecutor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void onDisable() {
        if (discordIntegration != null) discordIntegration.stop();
        if (geoLocationManager != null) geoLocationManager.shutdown();
        shutdownExecutor();
        if (storage != null) {
            try { storage.close(); }
            catch (SQLException exception) { getLogger().severe("Could not close database: " + exception.getMessage()); }
        }
        getLogger().info("WalsonAltDetector disabled.");
    }
}
