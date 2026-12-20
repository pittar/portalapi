package ca.pitt.rhcl.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiSubscriptionDto(
        String id,
        @JsonProperty("api_slug") String apiSlug,
        @JsonProperty("api_name") String apiName,
        String tier,
        String rate,
        String status,
        @JsonProperty("status_message") String statusMessage,
        @JsonProperty("key_preview") String keyPreview,
        @JsonProperty("auth_header") String authHeader,
        @JsonProperty("gateway_url") String gatewayUrl,
        String created
) {
}
