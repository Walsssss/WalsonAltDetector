package walson.one.walsonAltDetector.models;

import java.util.List;

public record PlayerProfile(
        String username,
        long firstSeen,
        long lastSeen,
        long totalLogins,
        List<IPRecord> ipRecords,
        List<String> associatedUsernames
) {
    public int uniqueIpCount() {
        return ipRecords.size();
    }
}
