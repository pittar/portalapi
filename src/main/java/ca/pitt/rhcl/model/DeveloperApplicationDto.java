package ca.pitt.rhcl.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Developer application metadata (never contains plaintext secrets).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DeveloperApplicationDto(
        String id,
        String name,
        String description,
        String environment,
        @JsonProperty("auth_type") String authType,
        @JsonProperty("auth_label") String authLabel,
        @JsonProperty("client_id") String clientId,
        String status,
        String created,
        List<ApiSubscriptionDto> subscriptions
) {
}
