package ca.pitt.rhcl.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * One-time credential response returned ONLY on creation or secret rotation
 * with Cache-Control: no-store. Never logged or returned on GET requests.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProvisionedCredentialDto(
        @JsonProperty("subscription_id") String subscriptionId,
        @JsonProperty("app_id") String appId,
        @JsonProperty("app_name") String appName,
        @JsonProperty("api_slug") String apiSlug,
        String tier,
        @JsonProperty("auth_type") String authType,
        @JsonProperty("auth_header") String authHeader,
        @JsonProperty("gateway_url") String gatewayUrl,
        @JsonProperty("token_url") String tokenUrl,
        List<String> scopes,
        @JsonProperty("client_id") String clientId,
        @JsonProperty("client_secret") String clientSecret,
        @JsonProperty("api_key") String apiKey,
        @JsonProperty("key_preview") String keyPreview,
        String status,
        @JsonProperty("approval_mode") String approvalMode,
        String notice
) {
    /**
     * Prevent accidental secret leakage if ever converted to a string in logs.
     */
    @Override
    public String toString() {
        return "ProvisionedCredentialDto[subscriptionId=" + subscriptionId
                + ", appId=" + appId
                + ", apiSlug=" + apiSlug
                + ", tier=" + tier
                + ", authType=" + authType
                + ", status=" + status
                + ", secret=REDACTED]";
    }
}
