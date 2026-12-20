package ca.pitt.rhcl.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiProductDto(
        String slug,
        String name,
        String version,
        String lifecycle,
        String protocol,
        String category,
        String department,
        String summary,
        String description,
        @JsonProperty("auth_type") String authType,
        @JsonProperty("auth_label") String authLabel,
        @JsonProperty("auth_detail") String authDetail,
        @JsonProperty("auth_header") String authHeader,
        @JsonProperty("approval_mode") String approvalMode,
        String namespace,
        @JsonProperty("crd_name") String crdName,
        @JsonProperty("gateway_url") String gatewayUrl,
        @JsonProperty("token_url") String tokenUrl,
        @JsonProperty("issuer_url") String issuerUrl,
        @JsonProperty("openapi_url") String openapiUrl,
        @JsonProperty("docs_url") String docsUrl,
        @JsonProperty("git_repository") String gitRepository,
        List<String> scopes,
        String sla,
        String contact,
        String updated,
        List<String> tags,
        List<ApiTier> tiers,
        List<ApiEndpoint> endpoints,
        ModelMetadata model
) {
}
