package ca.pitt.rhcl.model;

import java.time.Instant;

public record ErrorResponseDto(
        String code,
        String message,
        String details,
        Instant timestamp
) {
    public static ErrorResponseDto of(String code, String message, String details) {
        return new ErrorResponseDto(code, message, details, Instant.now());
    }
}
