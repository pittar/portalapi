package ca.pitt.rhcl.security;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotAuthorizedException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Verified developer identity context forwarded by Drupal for tenancy checks.
 */
public record PortalIdentity(
        String userSub,
        String email,
        String orgId,
        String orgLabelValue
) {

    public static final String HEADER_USER_SUB = "X-Portal-User-Sub";
    public static final String HEADER_USER_EMAIL = "X-Portal-User-Email";
    public static final String HEADER_ORG_ID = "X-Portal-Org-Id";

    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$");

    public static PortalIdentity fromHeaders(String userSub, String email, String orgId) {
        if (userSub == null || userSub.isBlank()) {
            throw new NotAuthorizedException("Bearer", "Missing required " + HEADER_USER_SUB + " header");
        }
        String cleanSub = userSub.trim();
        String cleanEmail = email != null ? email.trim() : "";
        String effectiveOrg = (orgId != null && !orgId.isBlank())
                ? orgId.trim()
                : "dev-" + shortHash(cleanSub);

        return new PortalIdentity(cleanSub, cleanEmail, effectiveOrg, toK8sLabelValue(effectiveOrg));
    }

    public String requireValidEmail() {
        if (email == null || !EMAIL_PATTERN.matcher(email).matches()) {
            throw new BadRequestException("A valid " + HEADER_USER_EMAIL + " header is required to request API credentials");
        }
        return email;
    }

    /**
     * Converts an arbitrary identifier into a valid Kubernetes label value
     * (max 63 chars, alphanumeric with '-', '_', '.'; starts/ends alphanumeric).
     */
    public static String toK8sLabelValue(String raw) {
        if (raw == null || raw.isBlank()) {
            return "unknown";
        }
        String sanitized = raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9._-]+", "-")
                .replaceAll("^[^a-z0-9]+", "")
                .replaceAll("[^a-z0-9]+$", "");
        if (sanitized.isEmpty()) {
            return "id-" + shortHash(raw);
        }
        if (sanitized.length() <= 63) {
            return sanitized;
        }
        return sanitized.substring(0, 50).replaceAll("[^a-z0-9]+$", "") + "-" + shortHash(raw);
    }

    /**
     * Converts an arbitrary string into a valid DNS-1123 Kubernetes resource name segment.
     */
    public static String toDns1123Segment(String raw, int maxLen) {
        String sanitized = (raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT))
                .replaceAll("[^a-z0-9-]+", "-")
                .replaceAll("^-+", "")
                .replaceAll("-+$", "");
        if (sanitized.isEmpty()) {
            sanitized = "app";
        }
        if (sanitized.length() > maxLen) {
            sanitized = sanitized.substring(0, maxLen).replaceAll("-+$", "");
        }
        return sanitized.isEmpty() ? "app" : sanitized;
    }

    public static String shortHash(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 10);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
