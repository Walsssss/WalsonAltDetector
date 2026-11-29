package walson.one.walsonAltDetector.storage;

import walson.one.walsonAltDetector.models.AltMatch;
import walson.one.walsonAltDetector.models.GeoLocation;
import walson.one.walsonAltDetector.models.IPRecord;
import walson.one.walsonAltDetector.models.LoginResult;
import walson.one.walsonAltDetector.models.PlayerProfile;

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
 * JDBC persistence layer. All calls must be serialized on the plugin's
 * single database executor because this class intentionally owns one connection.
 */
public final class JdbcStorage {
    private final Connection connection;
    private final boolean sqlite;

    public JdbcStorage(String jdbcUrl, String username, String password, boolean sqlite)
            throws SQLException {
        this.sqlite = sqlite;
        this.connection = sqlite
                ? DriverManager.getConnection(jdbcUrl)
                : DriverManager.getConnection(jdbcUrl, username, password);
        try {
            initialize();
        } catch (SQLException exception) {
            try { connection.close(); } catch (SQLException closeException) {
                exception.addSuppressed(closeException);
            }
            throw exception;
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
            List<String> associated = getAssociatedUsernames(ipAddress);
            if (newUsername) insertDetectionLog("NEW_USERNAME", key, ipAddress, timestamp);
            if (newIp) insertDetectionLog("NEW_IP", key, ipAddress, timestamp);
            if (newIp && associated.size() > 1) insertDetectionLog("SHARED_IP", key, ipAddress, timestamp);
            connection.commit();
            return new LoginResult(username, ipAddress, newUsername, newIp, associated, timestamp);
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

    /** Checks whether a cached geolocation is missing or older than the configured TTL. */
    public synchronized boolean shouldLookupGeo(String ipAddress, long cacheDurationMillis) throws SQLException {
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

    public synchronized List<AltMatch> getAltMatches(String username) throws SQLException {
        String key = username.toLowerCase(Locale.ROOT);
        if (!exists("SELECT 1 FROM players WHERE username_key = ?", key)) return null;
        Map<String, List<String>> matches = new LinkedHashMap<>();
        String sql = """
            SELECT DISTINCT other.username, mine.ip_address
            FROM player_ips mine
            JOIN player_ips theirs ON mine.ip_address = theirs.ip_address
            JOIN players other ON other.username_key = theirs.username_key
            WHERE mine.username_key = ? AND theirs.username_key <> ?
            ORDER BY other.username, mine.ip_address
            """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, key); statement.setString(2, key);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    matches.computeIfAbsent(result.getString("username"), ignored -> new ArrayList<>())
                            .add(result.getString("ip_address"));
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
            SELECT DISTINCT other.username
            FROM player_ips mine
            JOIN player_ips theirs ON mine.ip_address = theirs.ip_address
            JOIN players other ON other.username_key = theirs.username_key
            WHERE mine.username_key = ? AND theirs.username_key <> ?
            ORDER BY other.username
            """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, key); statement.setString(2, key);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) names.add(result.getString("username"));
            }
        }
        return names;
    }

    private Boolean nullableBoolean(ResultSet result, String column) throws SQLException {
        boolean value = result.getBoolean(column);
        return result.wasNull() ? null : value;
    }

    private String valueOrUnknown(String value) {
        return value == null || value.isBlank() ? "Unknown" : value;
    }

    public synchronized boolean isConnected() {
        try { return connection != null && !connection.isClosed() && connection.isValid(2); }
        catch (SQLException exception) { return false; }
    }

    public synchronized void close() throws SQLException {
        if (connection != null && !connection.isClosed()) connection.close();
    }
}
