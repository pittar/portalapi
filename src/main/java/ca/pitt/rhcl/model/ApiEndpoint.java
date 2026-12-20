package ca.pitt.rhcl.model;

public record ApiEndpoint(
        String method,
        String path,
        String summary,
        String scope
) {
}
