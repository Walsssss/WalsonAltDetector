package walson.one.walsonAltDetector.storage;

import walson.one.walsonAltDetector.models.AltMatch;
import walson.one.walsonAltDetector.models.GeoLocation;
import walson.one.walsonAltDetector.models.IPRecord;
import walson.one.walsonAltDetector.models.LoginResult;
import walson.one.walsonAltDetector.models.PlayerProfile;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * JDBC persistence layer. Calls are serialized by the plugin database executor.
 * A stale or closed connection is validated and re-opened before each public operation.
 */
public final class JdbcStorage {
    private Connection connection;
    private final boolean sqlite;
    private final String jdbcUrl;
    private final String username;
    private final String password;
    private boolean shutdown;

    public JdbcStorage(String jdbcUrl, String username, String password, boolean sqlite)
            throws SQLException {
        this.sqlite = sqlite;
        this.jdbcUrl = jdbcUrl;
        this.username = username;
        this.password = password;
        this.connection = openConnection();
        try {
            initialize();
        } catch (SQLException exception) {
            try { connection.close(); } catch (SQLException closeException) {
                exception.addSuppressed(closeException);
            }
            throw exception;
        }
    }

    private Connection openConnection() throws SQLException {
        if (sqlite) return DriverManager.getConnection(jdbcUrl);
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (ClassNotFoundException exception) {
            throw new SQLException("MySQL Connector/J driver is unavailable.", exception);
        }
        return DriverManager.getConnection(jdbcUrl, username, password);
    }

    /**
     * Validates the current JDBC connection and transparently reconnects when
     * MySQL or SQLite has closed it. Schema initialization is repeated after a
     * reconnect; CREATE/ALTER helpers are idempotent and preserve existing data.
     */
    private void ensureConnection() throws SQLException {
        if (shutdown) throw new SQLException("Database storage has been shut down.");
        boolean valid = false;
        if (connection != null) {
            try {
                valid = !connection.isClosed() && connection.isValid(2);
            } catch (SQLException ignored) {
                valid = false;
            }
        }
        if (valid) return;

        if (connection != null) {
            try { connection.close(); } catch (SQLException ignored) { }
        }
        connection = openConnection();
        try {
            initialize();
        } catch (SQLException exception) {
            try { connection.close(); } catch (SQLException closeException) {
                exception.addSuppressed(closeException);
            }
            connection = null;
            throw new SQLException("Database reconnected, but schema validation failed.", exception);
        }
    }

    private void initialize() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            if (sqlite) {
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("PRAGMA busy_timeout=5000");
            }
            statement.execute("""
                CREATE TABLE IF NOT EXISTS players (
                    username_key VARCHAR(16) PRIMARY KEY,
                    username VARCHAR(16) NOT NULL,
                    first_seen BIGINT NOT NULL,
                    last_seen BIGINT NOT NULL,
                    total_logins BIGINT NOT NULL DEFAULT 0
                )
                """);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS ip_addresses (
                    ip_address VARCHAR(45) PRIMARY KEY,
                    first_seen BIGINT NOT NULL,
                    last_seen BIGINT NOT NULL,
                    country VARCHAR(100), region VARCHAR(150), city VARCHAR(150),
                    isp VARCHAR(255), organization VARCHAR(255), asn VARCHAR(50),
                    is_vpn BOOLEAN, is_proxy BOOLEAN, is_hosting BOOLEAN,
                    geo_updated BIGINT
                )
                """);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS player_ips (
                    username_key VARCHAR(16) NOT NULL,
                    ip_address VARCHAR(45) NOT NULL,
                    first_seen BIGINT NOT NULL,
                    last_seen BIGINT NOT NULL,
                    login_count BIGINT NOT NULL DEFAULT 0,
                    PRIMARY KEY (username_key, ip_address)
                )
                """);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS alt_unlinks (
                    username_a VARCHAR(16) NOT NULL,
                    username_b VARCHAR(16) NOT NULL,
                    created_at BIGINT NOT NULL,
                    PRIMARY KEY (username_a, username_b)
                )
                """);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS player_notes (
                    username_key VARCHAR(16) PRIMARY KEY,
                    note VARCHAR(500) NOT NULL,
                    updated_at BIGINT NOT NULL
                )
                """);
            if (sqlite) {
                statement.execute("""
                    CREATE TABLE IF NOT EXISTS wad_discord_outbox (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        event_key VARCHAR(191) NOT NULL UNIQUE,
                        event_type VARCHAR(40) NOT NULL,
                        payload TEXT NOT NULL,
                        status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                        created_at BIGINT NOT NULL,
                        claimed_at BIGINT,
                        processed_at BIGINT,
                        last_error TEXT
                    )
                    """);
                statement.execute("""
                    CREATE TABLE IF NOT EXISTS wad_network_punishments (
                        username_key VARCHAR(16) PRIMARY KEY,
                        username VARCHAR(16) NOT NULL,
                        reason VARCHAR(500) NOT NULL,
                        actor VARCHAR(100) NOT NULL,
                        created_at BIGINT NOT NULL,
                        expires_at BIGINT,
                        active BOOLEAN NOT NULL DEFAULT TRUE
                    )
                    """);
            } else {
                statement.execute("""
                    CREATE TABLE IF NOT EXISTS wad_discord_outbox (
                        id BIGINT AUTO_INCREMENT PRIMARY KEY,
                        event_key VARCHAR(191) NOT NULL UNIQUE,
                        event_type VARCHAR(40) NOT NULL,
                        payload LONGTEXT NOT NULL,
                        status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                        created_at BIGINT NOT NULL,
                        claimed_at BIGINT NULL,
                        processed_at BIGINT NULL,
                        last_error TEXT NULL,
                        INDEX idx_wad_outbox_status (status, created_at)
                    ) ENGINE=InnoDB
                    """);
                statement.execute("""
                    CREATE TABLE IF NOT EXISTS wad_network_punishments (
                        username_key VARCHAR(16) PRIMARY KEY,
                        username VARCHAR(16) NOT NULL,
                        reason VARCHAR(500) NOT NULL,
                        actor VARCHAR(100) NOT NULL,
                        created_at BIGINT NOT NULL,
                        expires_at BIGINT NULL,
                        active BOOLEAN NOT NULL DEFAULT TRUE,
                        INDEX idx_wad_punishments_active (active, expires_at)
                    ) ENGINE=InnoDB
                    """);
            }
            if (sqlite) {
                statement.execute("""
                    CREATE TABLE IF NOT EXISTS login_history (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        username_key VARCHAR(16) NOT NULL,
                        username VARCHAR(16) NOT NULL,
                        ip_address VARCHAR(45) NOT NULL,
                        login_time BIGINT NOT NULL
                    )
                    """);
                statement.execute("""
                    CREATE TABLE IF NOT EXISTS detection_logs (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        event_type VARCHAR(50) NOT NULL,
                        username_key VARCHAR(16) NOT NULL,
                        ip_address VARCHAR(45),
                        event_time BIGINT NOT NULL
                    )
                    """);
            } else {
                statement.execute("""
                    CREATE TABLE IF NOT EXISTS login_history (
                        id BIGINT AUTO_INCREMENT PRIMARY KEY,
                        username_key VARCHAR(16) NOT NULL,
                        username VARCHAR(16) NOT NULL,
                        ip_address VARCHAR(45) NOT NULL,
                        login_time BIGINT NOT NULL
                    ) ENGINE=InnoDB
                    """);
                statement.execute("""
                    CREATE TABLE IF NOT EXISTS detection_logs (
                        id BIGINT AUTO_INCREMENT PRIMARY KEY,
                        event_type VARCHAR(50) NOT NULL,
                        username_key VARCHAR(16) NOT NULL,
                        ip_address VARCHAR(45),
                        event_time BIGINT NOT NULL
                    ) ENGINE=InnoDB
                    """);
            }
        }
        // Migrate databases created by earlier plugin builds without deleting history.
        ensureColumn("ip_addresses", "country_code", "VARCHAR(8)");
        ensureColumn("ip_addresses", "timezone", "VARCHAR(100)");
        ensureColumn("ip_addresses", "latitude", "DOUBLE");
        ensureColumn("ip_addresses", "longitude", "DOUBLE");
        ensureColumn("ip_addresses", "is_tor", "BOOLEAN");

        if (sqlite) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE INDEX IF NOT EXISTS idx_login_username ON login_history(username_key)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_login_ip ON login_history(ip_address)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_player_ips_ip ON player_ips(ip_address)");
            }
        } else {
            ensureMySqlIndex("login_history", "idx_login_username", "username_key");
            ensureMySqlIndex("login_history", "idx_login_ip", "ip_address");
            ensureMySqlIndex("player_ips", "idx_player_ips_ip", "ip_address");
        }
    }


    private void ensureColumn(String table, String column, String definition) throws SQLException {
        boolean exists = false;
        if (sqlite) {
            try (Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
                while (result.next()) {
                    if (column.equalsIgnoreCase(result.getString("name"))) {
                        exists = true;
                        break;
                    }
                }
            }
        } else {
            DatabaseMetaData metadata = connection.getMetaData();
            try (ResultSet result = metadata.getColumns(connection.getCatalog(), null, table, null)) {
                while (result.next()) {
                    if (column.equalsIgnoreCase(result.getString("COLUMN_NAME"))) {
                        exists = true;
                        break;
                    }
                }
            }
        }
        if (!exists) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
            }
        }
    }

    private void ensureMySqlIndex(String table, String index, String column) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        try (ResultSet result = metadata.getIndexInfo(connection.getCatalog(), null, table, false, false)) {
            while (result.next()) {
                if (index.equalsIgnoreCase(result.getString("INDEX_NAME"))) return;
            }
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE INDEX " + index + " ON " + table + "(" + column + ")");
        }
    }

    public synchronized LoginResult recordLogin(String username, String ipAddress, long timestamp)
            throws SQLException {
        ensureConnection();
        String key = username.toLowerCase(Locale.ROOT);
        boolean oldAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            boolean newUsername = !exists("SELECT 1 FROM players WHERE username_key = ?", key);
            boolean newIp = !exists("SELECT 1 FROM player_ips WHERE username_key = ? AND ip_address = ?", key, ipAddress);
            upsertPlayer(key, username, timestamp);
            upsertIp(ipAddress, timestamp);
            upsertPlayerIp(key, ipAddress, timestamp);
            insertLoginHistory(key, username, ipAddress, timestamp);
            int reactivatedLinks = clearUnlinksForSharedIp(key, ipAddress);
            // Private, loopback, link-local and CGNAT addresses can identify a
            // proxy/LAN/carrier gateway rather than an individual player. Keep
            // them in login history, but never use them as cross-account evidence.
            List<String> associated = isPublicRoutableIp(ipAddress)
                    ? getAssociatedUsernames(ipAddress, key) : List.of();
            if (newUsername) insertDetectionLog("NEW_USERNAME", key, ipAddress, timestamp);
            if (newIp) insertDetectionLog("NEW_IP", key, ipAddress, timestamp);
            if ((newIp || reactivatedLinks > 0) && associated.size() > 1)
                insertDetectionLog("SHARED_IP", key, ipAddress, timestamp);
            connection.commit();
            return new LoginResult(username, ipAddress, newUsername, newIp,
                    (newIp || reactivatedLinks > 0) && associated.size() > 1, associated, timestamp);
        } catch (SQLException exception) {
            connection.rollback();
            throw exception;
        } finally {
            connection.setAutoCommit(oldAutoCommit);
        }
    }

    private boolean exists(String sql, String... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) statement.setString(i + 1, values[i]);
            try (ResultSet result = statement.executeQuery()) { return result.next(); }
        }
    }

    private void upsertPlayer(String key, String username, long timestamp) throws SQLException {
        String sql = sqlite ? """
            INSERT INTO players (username_key, username, first_seen, last_seen, total_logins)
            VALUES (?, ?, ?, ?, 1)
            ON CONFLICT(username_key) DO UPDATE SET
                username = excluded.username, last_seen = excluded.last_seen,
                total_logins = players.total_logins + 1
            """ : """
            INSERT INTO players (username_key, username, first_seen, last_seen, total_logins)
            VALUES (?, ?, ?, ?, 1)
            ON DUPLICATE KEY UPDATE username = VALUES(username),
                last_seen = VALUES(last_seen), total_logins = total_logins + 1
            """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, key); statement.setString(2, username);
            statement.setLong(3, timestamp); statement.setLong(4, timestamp);
            statement.executeUpdate();
        }
    }

    private void upsertIp(String ip, long timestamp) throws SQLException {
        String sql = sqlite ? """
            INSERT INTO ip_addresses (ip_address, first_seen, last_seen) VALUES (?, ?, ?)
            ON CONFLICT(ip_address) DO UPDATE SET last_seen = excluded.last_seen
            """ : """
            INSERT INTO ip_addresses (ip_address, first_seen, last_seen) VALUES (?, ?, ?)
            ON DUPLICATE KEY UPDATE last_seen = VALUES(last_seen)
            """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, ip); statement.setLong(2, timestamp); statement.setLong(3, timestamp);
            statement.executeUpdate();
        }
    }

    private void upsertPlayerIp(String key, String ip, long timestamp) throws SQLException {
        String sql = sqlite ? """
            INSERT INTO player_ips (username_key, ip_address, first_seen, last_seen, login_count)
            VALUES (?, ?, ?, ?, 1)
            ON CONFLICT(username_key, ip_address) DO UPDATE SET
                last_seen = excluded.last_seen, login_count = player_ips.login_count + 1
            """ : """
            INSERT INTO player_ips (username_key, ip_address, first_seen, last_seen, login_count)
            VALUES (?, ?, ?, ?, 1)
            ON DUPLICATE KEY UPDATE last_seen = VALUES(last_seen), login_count = login_count + 1
            """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, key); statement.setString(2, ip);
            statement.setLong(3, timestamp); statement.setLong(4, timestamp);
            statement.executeUpdate();
        }
    }

    private void insertLoginHistory(String key, String username, String ip, long timestamp) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO login_history (username_key, username, ip_address, login_time) VALUES (?, ?, ?, ?)")) {
            statement.setString(1, key); statement.setString(2, username);
            statement.setString(3, ip); statement.setLong(4, timestamp);
            statement.executeUpdate();
        }
    }

    private void insertDetectionLog(String type, String key, String ip, long timestamp) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO detection_logs (event_type, username_key, ip_address, event_time) VALUES (?, ?, ?, ?)")) {
            statement.setString(1, type); statement.setString(2, key);
            statement.setString(3, ip); statement.setLong(4, timestamp);
            statement.executeUpdate();
        }
    }

    private List<String> getAssociatedUsernames(String ip) throws SQLException {
        if (!isPublicRoutableIp(ip)) return List.of();
        List<String> usernames = new ArrayList<>();
        String sql = "SELECT p.username FROM players p JOIN player_ips pi ON p.username_key = pi.username_key WHERE pi.ip_address = ? ORDER BY p.username";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, ip);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) usernames.add(result.getString("username"));
            }
        }
        return usernames;
    }

    private List<String> getAssociatedUsernames(String ip, String currentUsernameKey) throws SQLException {
        if (!isPublicRoutableIp(ip)) return List.of();
        List<String> usernames = new ArrayList<>();
        String sql = """
            SELECT p.username
            FROM players p
            JOIN player_ips pi ON p.username_key = pi.username_key
            WHERE pi.ip_address = ?
              AND NOT EXISTS (
                  SELECT 1 FROM alt_unlinks u
                  WHERE u.username_a = CASE WHEN ? < pi.username_key THEN ? ELSE pi.username_key END
                    AND u.username_b = CASE WHEN ? < pi.username_key THEN pi.username_key ELSE ? END
              )
            ORDER BY p.username
            """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, ip);
            statement.setString(2, currentUsernameKey);
            statement.setString(3, currentUsernameKey);
            statement.setString(4, currentUsernameKey);
            statement.setString(5, currentUsernameKey);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) usernames.add(result.getString("username"));
            }
        }
        return usernames;
    }

    /** Checks whether a cached geolocation is missing or older than the configured TTL. */
    public synchronized boolean shouldLookupGeo(String ipAddress, long cacheDurationMillis) throws SQLException {
        ensureConnection();
        String sql = "SELECT geo_updated, country FROM ip_addresses WHERE ip_address = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, ipAddress);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) return false;

                // Do not let an incomplete/failed provider response become a valid cache entry.
                String country = result.getString("country");
                if (country == null || country.isBlank() || "Unknown".equalsIgnoreCase(country)) {
                    return true;
                }

                long updated = result.getLong("geo_updated");
                if (result.wasNull() || updated <= 0) return true;
                return System.currentTimeMillis() - updated >= cacheDurationMillis;
            }
        }
    }

    /** Persists a successful provider response. A null signal remains SQL NULL (unknown). */
    public synchronized void updateGeoLocation(GeoLocation geo) throws SQLException {
        ensureConnection();
        String sql = """
            UPDATE ip_addresses SET country = ?, country_code = ?, region = ?, city = ?,
                isp = ?, organization = ?, asn = ?, timezone = ?, latitude = ?, longitude = ?,
                is_vpn = ?, is_proxy = ?, is_hosting = ?, is_tor = ?, geo_updated = ?
            WHERE ip_address = ?
            """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, geo.country());
            statement.setString(2, geo.countryCode());
            statement.setString(3, geo.region());
            statement.setString(4, geo.city());
            statement.setString(5, geo.isp());
            statement.setString(6, geo.organization());
            statement.setString(7, geo.asn());
            statement.setString(8, geo.timezone());
            if (geo.latitude() == null) statement.setNull(9, java.sql.Types.DOUBLE);
            else statement.setDouble(9, geo.latitude());
            if (geo.longitude() == null) statement.setNull(10, java.sql.Types.DOUBLE);
            else statement.setDouble(10, geo.longitude());
            setNullableBoolean(statement, 11, geo.vpn());
            setNullableBoolean(statement, 12, geo.proxy());
            setNullableBoolean(statement, 13, geo.hosting());
            setNullableBoolean(statement, 14, geo.tor());
            statement.setLong(15, geo.fetchedAt());
            statement.setString(16, geo.ipAddress());
            statement.executeUpdate();
        }
    }

    private void setNullableBoolean(PreparedStatement statement, int index, Boolean value)
            throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.BOOLEAN);
        else statement.setBoolean(index, value);
    }

    private Double nullableDouble(ResultSet result, String column) throws SQLException {
        double value = result.getDouble(column);
        return result.wasNull() ? null : value;
    }

    public synchronized PlayerProfile getPlayerProfile(String username) throws SQLException {
        ensureConnection();
        String key = username.toLowerCase(Locale.ROOT);
        String sql = "SELECT username, first_seen, last_seen, total_logins FROM players WHERE username_key = ?";
        String canonicalName;
        long firstSeen, lastSeen, totalLogins;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, key);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) return null;
                canonicalName = result.getString("username");
                firstSeen = result.getLong("first_seen");
                lastSeen = result.getLong("last_seen");
                totalLogins = result.getLong("total_logins");
            }
        }

        List<IPRecord> ips = new ArrayList<>();
        String ipSql = """
            SELECT pi.ip_address, pi.first_seen, pi.last_seen, pi.login_count,
                   ia.country, ia.country_code, ia.region, ia.city, ia.isp,
                   ia.organization, ia.asn, ia.timezone, ia.latitude, ia.longitude,
                   ia.is_vpn, ia.is_proxy, ia.is_hosting, ia.is_tor
            FROM player_ips pi LEFT JOIN ip_addresses ia ON ia.ip_address = pi.ip_address
            WHERE pi.username_key = ? ORDER BY pi.last_seen DESC
            """;
        try (PreparedStatement statement = connection.prepareStatement(ipSql)) {
            statement.setString(1, key);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    ips.add(new IPRecord(
                            result.getString("ip_address"), result.getLong("first_seen"),
                            result.getLong("last_seen"), result.getLong("login_count"),
                            valueOrUnknown(result.getString("country")),
                            valueOrUnknown(result.getString("country_code")),
                            valueOrUnknown(result.getString("region")),
                            valueOrUnknown(result.getString("city")),
                            valueOrUnknown(result.getString("isp")),
                            valueOrUnknown(result.getString("organization")),
                            valueOrUnknown(result.getString("asn")),
                            valueOrUnknown(result.getString("timezone")),
                            nullableDouble(result, "latitude"),
                            nullableDouble(result, "longitude"),
                            nullableBoolean(result, "is_vpn"),
                            nullableBoolean(result, "is_proxy"),
                            nullableBoolean(result, "is_hosting"),
                            nullableBoolean(result, "is_tor")
                    ));
                }
            }
        }
        return new PlayerProfile(canonicalName, firstSeen, lastSeen, totalLogins,
                ips, getAssociatedUsernamesForPlayer(key));
    }

    public synchronized void setPlayerNote(String username, String note) throws SQLException {
        ensureConnection();
        String key = username.toLowerCase(Locale.ROOT);
        if (!exists("SELECT 1 FROM players WHERE username_key = ?", key)) {
            throw new SQLException("Player has not been recorded: " + username);
        }
        String sql = sqlite
                ? "INSERT INTO player_notes (username_key, note, updated_at) VALUES (?, ?, ?) ON CONFLICT(username_key) DO UPDATE SET note = excluded.note, updated_at = excluded.updated_at"
                : "INSERT INTO player_notes (username_key, note, updated_at) VALUES (?, ?, ?) ON DUPLICATE KEY UPDATE note = VALUES(note), updated_at = VALUES(updated_at)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, key);
            statement.setString(2, note);
            statement.setLong(3, System.currentTimeMillis());
            statement.executeUpdate();
        }
    }

    public synchronized String getPlayerNote(String username) throws SQLException {
        ensureConnection();
        String key = username.toLowerCase(Locale.ROOT);
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT note FROM player_notes WHERE username_key = ?")) {
            statement.setString(1, key);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString("note") : null;
            }
        }
    }

    public synchronized List<AltMatch> getAltMatches(String username) throws SQLException {
        ensureConnection();
        String key = username.toLowerCase(Locale.ROOT);
        if (!exists("SELECT 1 FROM players WHERE username_key = ?", key)) return null;
        Map<String, List<String>> matches = new LinkedHashMap<>();
        String sql = """
            SELECT DISTINCT other.username, mine.ip_address
            FROM player_ips mine
            JOIN player_ips theirs ON mine.ip_address = theirs.ip_address
            JOIN players other ON other.username_key = theirs.username_key
            WHERE mine.username_key = ? AND theirs.username_key <> ?
              AND NOT EXISTS (SELECT 1 FROM alt_unlinks u WHERE u.username_a = CASE WHEN mine.username_key < theirs.username_key THEN mine.username_key ELSE theirs.username_key END AND u.username_b = CASE WHEN mine.username_key < theirs.username_key THEN theirs.username_key ELSE mine.username_key END)
            ORDER BY other.username, mine.ip_address
            """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, key); statement.setString(2, key);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    String sharedIp = result.getString("ip_address");
                    if (!isPublicRoutableIp(sharedIp)) continue;
                    matches.computeIfAbsent(result.getString("username"), ignored -> new ArrayList<>())
                            .add(sharedIp);
                }
            }
        }
        List<AltMatch> output = new ArrayList<>();
        matches.forEach((name, sharedIps) -> output.add(new AltMatch(name, List.copyOf(sharedIps))));
        return output;
    }

    private List<String> getAssociatedUsernamesForPlayer(String key) throws SQLException {
        List<String> names = new ArrayList<>();
        String sql = """
            SELECT DISTINCT other.username, mine.ip_address AS shared_ip
            FROM player_ips mine
            JOIN player_ips theirs ON mine.ip_address = theirs.ip_address
            JOIN players other ON other.username_key = theirs.username_key
            WHERE mine.username_key = ? AND theirs.username_key <> ?
              AND NOT EXISTS (SELECT 1 FROM alt_unlinks u WHERE u.username_a = CASE WHEN mine.username_key < theirs.username_key THEN mine.username_key ELSE theirs.username_key END AND u.username_b = CASE WHEN mine.username_key < theirs.username_key THEN theirs.username_key ELSE mine.username_key END)
            ORDER BY other.username
            """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, key); statement.setString(2, key);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    if (isPublicRoutableIp(result.getString("shared_ip"))) {
                        String name = result.getString("username");
                        if (!names.contains(name)) names.add(name);
                    }
                }
            }
        }
        return names;
    }

    /**
     * Returns true only for globally routable client addresses. This deliberately
     * excludes RFC1918/private, loopback, link-local, CGNAT, documentation,
     * benchmarking, multicast and reserved ranges. Such addresses remain stored
     * for diagnostics/history but are not considered cross-account evidence.
     */
    private static boolean isPublicRoutableIp(String value) {
        if (value == null || value.isBlank()) return false;
        String ip = value.trim();
        if (!ip.matches("[0-9a-fA-F:.]+")) return false;
        try {
            InetAddress address = InetAddress.getByName(ip);
            if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                    || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                    || address.isMulticastAddress()) return false;
            byte[] b = address.getAddress();
            if (b.length == 4) {
                int a=b[0]&255, c=b[1]&255, d=b[2]&255;
                if (a == 0 || a == 10 || a == 127 || a >= 224) return false;
                if (a == 100 && c >= 64 && c <= 127) return false; // CGNAT 100.64/10
                if (a == 169 && c == 254) return false;
                if (a == 172 && c >= 16 && c <= 31) return false;
                if (a == 192 && c == 168) return false;
                if (a == 192 && c == 0 && (d == 0 || d == 2)) return false; // 192.0.0.0/24
                if (a == 198 && (c == 18 || c == 19)) return false;
                if (a == 198 && c == 51 && d == 100) return false;
                if (a == 203 && c == 0 && d == 113) return false;
                if (a == 255) return false;
            } else if (b.length == 16) {
                // IPv6 unique-local fc00::/7 and documentation 2001:db8::/32.
                int first = b[0] & 255;
                if ((first & 0xFE) == 0xFC) return false;
                if ((b[0] & 255) == 0x20 && (b[1] & 255) == 0x01
                        && (b[2] & 255) == 0x0D && (b[3] & 255) == 0xB8) return false;
            }
            return true;
        } catch (UnknownHostException exception) {
            return false;
        }
    }



    /**
     * Username-to-username unlink hides only that pair in both directions.
     * It does not delete player_ips, IP intelligence, or login history.
     * The exclusion is lifted on the next login from a shared recorded IP.
     * Username-to-IP unlink removes only that one username/IP association.
     */
    public synchronized boolean unlinkAssociation(String usernameOrIp, String associatedUsernameOrIp) throws SQLException {
        ensureConnection();
        String first = usernameOrIp.trim();
        String second = associatedUsernameOrIp.trim();
        if (isIpAddress(first) || isIpAddress(second)) {
            String username = isIpAddress(first) ? second : first;
            String ip = isIpAddress(first) ? first : second;
            try (PreparedStatement st = connection.prepareStatement(
                    "DELETE FROM player_ips WHERE username_key = ? AND ip_address = ?")) {
                st.setString(1, username.toLowerCase(Locale.ROOT));
                st.setString(2, ip);
                return st.executeUpdate() > 0;
            }
        }

        String a = first.toLowerCase(Locale.ROOT);
        String b = second.toLowerCase(Locale.ROOT);
        if (a.equals(b)) return false;
        if (!exists("SELECT 1 FROM players WHERE username_key = ?", a)
                || !exists("SELECT 1 FROM players WHERE username_key = ?", b)) return false;
        String low = a.compareTo(b) < 0 ? a : b;
        String high = a.compareTo(b) < 0 ? b : a;
        boolean oldAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            String sql = sqlite
                    ? "INSERT INTO alt_unlinks (username_a, username_b, created_at) VALUES (?, ?, ?) ON CONFLICT(username_a, username_b) DO UPDATE SET created_at = excluded.created_at"
                    : "INSERT INTO alt_unlinks (username_a, username_b, created_at) VALUES (?, ?, ?) ON DUPLICATE KEY UPDATE created_at = VALUES(created_at)";
            try (PreparedStatement st = connection.prepareStatement(sql)) {
                st.setString(1, low);
                st.setString(2, high);
                st.setLong(3, System.currentTimeMillis());
                st.executeUpdate();
            }
            connection.commit();
            return true;
        } catch (SQLException ex) {
            connection.rollback();
            throw ex;
        } finally {
            connection.setAutoCommit(oldAutoCommit);
        }
    }

    /**
     * Reactivates a deliberately unlinked username pair only after BOTH accounts
     * have logged in after the unlink timestamp using an IP shared by that pair.
     * Historical player_ips rows alone must never undo an unlink.
     */
    private int clearUnlinksForSharedIp(String usernameKey, String ipAddress) throws SQLException {
        String sql = """
            DELETE FROM alt_unlinks
            WHERE (username_a = ? AND username_b IN (
                SELECT other.username_key
                FROM login_history current_login
                JOIN login_history other ON other.ip_address = current_login.ip_address
                WHERE current_login.username_key = ?
                  AND current_login.ip_address = ?
                  AND current_login.login_time > alt_unlinks.created_at
                  AND other.login_time > alt_unlinks.created_at
                  AND other.username_key = alt_unlinks.username_b
            ))
            OR (username_b = ? AND username_a IN (
                SELECT other.username_key
                FROM login_history current_login
                JOIN login_history other ON other.ip_address = current_login.ip_address
                WHERE current_login.username_key = ?
                  AND current_login.ip_address = ?
                  AND current_login.login_time > alt_unlinks.created_at
                  AND other.login_time > alt_unlinks.created_at
                  AND other.username_key = alt_unlinks.username_a
            ))
            """;
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            st.setString(1, usernameKey);
            st.setString(2, usernameKey);
            st.setString(3, ipAddress);
            st.setString(4, usernameKey);
            st.setString(5, usernameKey);
            st.setString(6, ipAddress);
            return st.executeUpdate();
        }
    }

    public synchronized List<String> getUsernamesFor(String usernameOrIp) throws SQLException {
        ensureConnection();
        if (isIpAddress(usernameOrIp)) return getAssociatedUsernames(usernameOrIp);
        PlayerProfile profile = getPlayerProfile(usernameOrIp);
        return profile == null ? null : profile.associatedUsernames();
    }

    public synchronized List<IPRecord> getIpsFor(String usernameOrIp) throws SQLException {
        ensureConnection();
        if (!isIpAddress(usernameOrIp)) {
            PlayerProfile profile = getPlayerProfile(usernameOrIp);
            return profile == null ? null : profile.ipRecords();
        }
        List<IPRecord> records = new ArrayList<>();
        String sql = "SELECT ia.ip_address, ia.first_seen, ia.last_seen, " +
                "COALESCE((SELECT SUM(pi.login_count) FROM player_ips pi WHERE pi.ip_address=ia.ip_address),0) AS login_count, " +
                "ia.isp, ia.is_vpn, ia.is_tor FROM ip_addresses ia WHERE ia.ip_address = ?";
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            st.setString(1, usernameOrIp);
            try (ResultSet rs = st.executeQuery()) {
                if (rs.next()) records.add(new IPRecord(rs.getString("ip_address"), rs.getLong("first_seen"),
                        rs.getLong("last_seen"), rs.getLong("login_count"), "Unknown", "Unknown", "Unknown", "Unknown",
                        valueOrUnknown(rs.getString("isp")), "Unknown", "Unknown", "Unknown", null, null,
                        nullableBoolean(rs, "is_vpn"), null, null, nullableBoolean(rs, "is_tor")));
            }
        }
        return records;
    }

    private boolean isIpAddress(String value) {
        return value != null && (value.indexOf(':') >= 0 || value.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"));
    }

    private Boolean nullableBoolean(ResultSet result, String column) throws SQLException {
        boolean value = result.getBoolean(column);
        return result.wasNull() ? null : value;
    }

    private String valueOrUnknown(String value) {
        return value == null || value.isBlank() ? "Unknown" : value;
    }

    /** Adds a uniquely keyed event for the central Velocity Discord worker. */
    public synchronized void enqueueDiscordEvent(String eventKey, String eventType, String payload, long createdAt)
            throws SQLException {
        ensureConnection();
        String sql = sqlite
                ? "INSERT OR IGNORE INTO wad_discord_outbox (event_key, event_type, payload, status, created_at) VALUES (?, ?, ?, 'PENDING', ?)"
                : "INSERT IGNORE INTO wad_discord_outbox (event_key, event_type, payload, status, created_at) VALUES (?, ?, ?, 'PENDING', ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, eventKey);
            statement.setString(2, eventType);
            statement.setString(3, payload);
            statement.setLong(4, createdAt);
            statement.executeUpdate();
        }
    }

    public synchronized boolean isConnected() {
        if (shutdown) return false;
        try { return connection != null && !connection.isClosed() && connection.isValid(2); }
        catch (SQLException exception) { return false; }
    }

    public synchronized void close() throws SQLException {
        shutdown = true;
        if (connection != null && !connection.isClosed()) connection.close();
    }
}
