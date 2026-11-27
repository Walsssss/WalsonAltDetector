package walson.one.walsonAltDetector.models;

public record IPRecord(
        String ipAddress,
        long firstUsed,
        long lastUsed,
        long loginCount,
        String country,
        String region,
        String city,
        String isp,
        String organization,
        String asn,
        Boolean vpn,
        Boolean proxy,
        Boolean hosting
) { }
