package ca.pitt.rhcl.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateSubscriptionRequest(
        @NotBlank(message = "api_slug is required")
        @JsonProperty("api_slug")
        String apiSlug,

        @NotBlank(message = "tier is required")
        String tier,

        @Size(max = 100)
        @JsonProperty("app_id")
        String appId,

        @Size(max = 120)
        @JsonProperty("app_name")
        String appName,

        @Size(max = 500)
        @JsonProperty("app_description")
        String appDescription,

        @Size(max = 32)
        String environment,

        @Size(max = 500)
        @JsonProperty("use_case")
        String useCase
) {
}
