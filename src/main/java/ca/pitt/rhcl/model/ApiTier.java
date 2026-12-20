package ca.pitt.rhcl.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiTier(
        String name,
        String code,
        String rate,
        @JsonProperty("token_rate") String tokenRate,
        @JsonProperty("limit_unit") String limitUnit,
        String approval,
        @JsonProperty("approval_label") String approvalLabel,
        String notes
) {
}
