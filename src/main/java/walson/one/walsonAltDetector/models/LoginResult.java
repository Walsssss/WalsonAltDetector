package walson.one.walsonAltDetector.models;

import java.util.List;

public record LoginResult(
        String username,
        String ipAddress,
        boolean newUsername,
        boolean newIpForUsername,
        boolean sharedIpDetected,
        List<String> associatedUsernames,
        long timestamp
) {
    public boolean hasSharedIp() {
        return associatedUsernames.size() > 1;
    }
}
