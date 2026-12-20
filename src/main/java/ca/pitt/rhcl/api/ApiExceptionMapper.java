package ca.pitt.rhcl.api;

import ca.pitt.rhcl.model.ErrorResponseDto;
import io.fabric8.kubernetes.client.KubernetesClientException;
import jakarta.validation.ConstraintViolationException;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

import java.util.stream.Collectors;

/**
 * Maps REST, validation, security, and Kubernetes client exceptions to a consistent JSON error envelope.
 */
public class ApiExceptionMapper {

    private static final Logger LOG = Logger.getLogger(ApiExceptionMapper.class);

    @ServerExceptionMapper
    public Response mapValidation(ConstraintViolationException e) {
        String details = e.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                .collect(Collectors.joining("; "));
        return Response.status(Response.Status.BAD_REQUEST)
                .type(MediaType.APPLICATION_JSON)
                .entity(ErrorResponseDto.of("VALIDATION_ERROR", "Invalid request payload", details))
                .build();
    }

    @ServerExceptionMapper
    public Response mapBadRequest(BadRequestException e) {
        return Response.status(Response.Status.BAD_REQUEST)
                .type(MediaType.APPLICATION_JSON)
                .entity(ErrorResponseDto.of("BAD_REQUEST", e.getMessage(), null))
                .build();
    }

    @ServerExceptionMapper
    public Response mapNotAuthorized(NotAuthorizedException e) {
        return Response.status(Response.Status.UNAUTHORIZED)
                .type(MediaType.APPLICATION_JSON)
                .entity(ErrorResponseDto.of("UNAUTHORIZED", e.getMessage(), null))
                .build();
    }

    @ServerExceptionMapper
    public Response mapForbidden(ForbiddenException e) {
        return Response.status(Response.Status.FORBIDDEN)
                .type(MediaType.APPLICATION_JSON)
                .entity(ErrorResponseDto.of("FORBIDDEN", e.getMessage(), null))
                .build();
    }

    @ServerExceptionMapper
    public Response mapNotFound(NotFoundException e) {
        return Response.status(Response.Status.NOT_FOUND)
                .type(MediaType.APPLICATION_JSON)
                .entity(ErrorResponseDto.of("NOT_FOUND", e.getMessage(), null))
                .build();
    }

    @ServerExceptionMapper
    public Response mapWebAppException(WebApplicationException e) {
        int status = e.getResponse() != null ? e.getResponse().getStatus() : 500;
        String code = switch (status) {
            case 400 -> "BAD_REQUEST";
            case 401 -> "UNAUTHORIZED";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 409 -> "CONFLICT";
            default -> "HTTP_" + status;
        };
        return Response.status(status)
                .type(MediaType.APPLICATION_JSON)
                .entity(ErrorResponseDto.of(code, e.getMessage(), null))
                .build();
    }

    @ServerExceptionMapper
    public Response mapKubernetesException(KubernetesClientException e) {
        int status = switch (e.getCode()) {
            case 403 -> 403;
            case 404 -> 404;
            case 409 -> 409;
            default -> 502;
        };
        LOG.warnf("Kubernetes API error (HTTP %d): %s", e.getCode(), e.getMessage());
        return Response.status(status)
                .type(MediaType.APPLICATION_JSON)
                .entity(ErrorResponseDto.of("OPENSHIFT_API_ERROR", "Upstream OpenShift API request failed", e.getMessage()))
                .build();
    }
}
