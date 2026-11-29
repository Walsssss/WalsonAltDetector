package walson.one.walsonAltDetector.models;

public record IPRecord(
        String ipAddress,
        long firstUsed,
        long lastUsed,
        long loginCount,
        String country,
        String countryCode,
        String region,
        String city,
        String isp,
        String organization,
        String asn,
        String timezone,
        Double latitude,
        Double longitude,
        Boolean vpn,
        Boolean proxy,
        Boolean hosting,
        Boolean tor
) { }
