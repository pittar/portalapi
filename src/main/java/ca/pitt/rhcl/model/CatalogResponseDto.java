package ca.pitt.rhcl.model;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

public record CatalogResponseDto(
        List<ApiProductDto> apis,
        CatalogMetaDto meta
) {
    public record CatalogMetaDto(
            List<String> categories,
            @JsonProperty("auth_types") Map<String, String> authTypes,
            List<String> lifecycles,
            List<String> protocols,
            CatalogStatsDto stats
    ) {
    }

    public record CatalogStatsDto(
            int total,
            int ga,
            int oauth,
            int auto,
            int llm
    ) {
    }
}
