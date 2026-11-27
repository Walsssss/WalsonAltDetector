package walson.one.walsonAltDetector;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import walson.one.walsonAltDetector.commands.AltCommand;
import walson.one.walsonAltDetector.commands.WalsonAltCommand;
import walson.one.walsonAltDetector.listeners.PlayerConnectionListener;
import walson.one.walsonAltDetector.managers.MessageManager;
import walson.one.walsonAltDetector.models.LoginResult;
import walson.one.walsonAltDetector.storage.JdbcStorage;

import java.io.File;
import java.sql.SQLException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class WalsonAltDetector extends JavaPlugin {
    private JdbcStorage storage;
    private ExecutorService databaseExecutor;
    private MessageManager messageManager;
    private String activeStorageType;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
            getLogger().severe("Could not create plugin data folder.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        messageManager = new MessageManager(this);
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
        getCommand("walsonalt").setExecutor(new WalsonAltCommand(this));
        getCommand("alt").setExecutor(new AltCommand(this));
        getServer().getPluginManager().registerEvents(new PlayerConnectionListener(this), this);

        getLogger().info("WalsonAltDetector enabled. Storage: " + activeStorageType);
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
                runSync(() -> handleDetection(result));
            } catch (SQLException exception) {
                getLogger().severe("Failed to record login for " + username + ": " + exception.getMessage());
            }
        });
    }

    private void handleDetection(LoginResult result) {
        if (!getConfig().getBoolean("notifications.enabled", true)) return;
        String username = result.username();
        String ip = result.ipAddress();
        if (result.newUsername() && getConfig().getBoolean("notifications.events.new-username", true)) {
            notifyStaff("&a[WAD] &fNew username detected: &e" + username + " &7(IP: &f" + ip + "&7)");
        }
        if (result.newIpForUsername() && getConfig().getBoolean("notifications.events.new-ip", true)) {
            notifyStaff("&a[WAD] &fNew IP detected for &e" + username + " &7(IP: &f" + ip + "&7)");
        }
        if (result.newIpForUsername() && result.hasSharedIp()
                && getConfig().getBoolean("notifications.events.shared-ip", true)) {
            notifyStaff("&c[WAD] &fShared IP detected: &e" + String.join(", ", result.associatedUsernames())
                    + " &7(IP: &f" + ip + "&7)");
        }
    }

    private void notifyStaff(String rawMessage) {
        String permission = getConfig().getString("notifications.permission", "walsonalt.notify");
        String message = messageManager.color(rawMessage);
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.hasPermission(permission)) player.sendMessage(message);
        }
    }

    public void runDatabaseTask(Runnable task) {
        if (databaseExecutor == null || databaseExecutor.isShutdown()) return;
        databaseExecutor.execute(task);
    }

    public void runSync(Runnable task) {
        if (!isEnabled()) return;
        Bukkit.getScheduler().runTask(this, task);
    }

    public void reloadPluginFiles(CommandSender sender) {
        reloadConfig();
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
        shutdownExecutor();
        if (storage != null) {
            try { storage.close(); }
            catch (SQLException exception) { getLogger().severe("Could not close database: " + exception.getMessage()); }
        }
        getLogger().info("WalsonAltDetector disabled.");
    }
}
