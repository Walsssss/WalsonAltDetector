package walson.one.walsonAltDetector;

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

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import java.util.UUID;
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

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
            getLogger().severe("Could not create plugin data folder.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        loadConfigDefaults();
        messageManager = new MessageManager(this);
        loadNotificationPreferences();
        databaseExecutor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "WalsonAltDetector-Database");
            thread.setDaemon(true);
            return thread;
        });
        try {
            initializeDatabase();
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

        getLogger().info("WalsonAltDetector enabled. Storage: " + activeStorageType);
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
                runSync(() -> {
                    handleDetection(result);
                    if (snapshot != null && Boolean.TRUE.equals(snapshot.vpn())) {
                        handleVpnJoin(username, ipAddress, snapshot.country(), snapshot.isp());
                    }
                });
                scheduleGeolocationLookup(ipAddress);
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
                .map(record -> new PlayerProfileSnapshot(record.vpn(), record.country(), record.isp()))
                .orElse(null);
    }

    private record PlayerProfileSnapshot(Boolean vpn, String country, String isp) { }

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
        messageManager.reload();
        String configured = getConfig().getString("storage.type", "SQLITE").toUpperCase(Locale.ROOT);
        if (!configured.equals(activeStorageType)) {
            messageManager.send(sender, "reload.storage-restart-required");
        } else {
            messageManager.send(sender, "reload.success");
        }
    }

    public MessageManager messages() { return messageManager; }
    public JdbcStorage getStorage() { return storage; }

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
        if (geoLocationManager != null) geoLocationManager.shutdown();
        shutdownExecutor();
        if (storage != null) {
            try { storage.close(); }
            catch (SQLException exception) { getLogger().severe("Could not close database: " + exception.getMessage()); }
        }
        getLogger().info("WalsonAltDetector disabled.");
    }
}
