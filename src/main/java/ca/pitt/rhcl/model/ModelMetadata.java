package ca.pitt.rhcl.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ModelMetadata(
        @JsonProperty("model_id") String modelId,
        @JsonProperty("openai_base_url") String openaiBaseUrl,
        @JsonProperty("context_window") String contextWindow,
        List<String> capabilities
) {
}
