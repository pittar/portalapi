package ca.pitt.rhcl.api;

import ca.pitt.rhcl.model.CreateSubscriptionRequest;
import ca.pitt.rhcl.model.DeveloperApplicationDto;
import ca.pitt.rhcl.model.ProvisionedCredentialDto;
import ca.pitt.rhcl.rhcl.RhclApiKeyService;
import ca.pitt.rhcl.security.PortalIdentity;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

import java.util.List;
import java.util.Map;

@Path("/api/v1")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Developer Applications & Subscriptions", description = "Self-service API sign-up, credential rotation, and revocation scoped to the calling developer/organization")
public class ApplicationResource {

    private final RhclApiKeyService apiKeyService;

    @Inject
    public ApplicationResource(RhclApiKeyService apiKeyService) {
        this.apiKeyService = apiKeyService;
    }

    @GET
    @Path("/applications")
    @Operation(summary = "List applications and API subscriptions owned by the calling developer/organization (never returns plaintext secrets)")
    public Map<String, Object> listApplications(
            @HeaderParam(PortalIdentity.HEADER_USER_SUB) String userSub,
            @HeaderParam(PortalIdentity.HEADER_USER_EMAIL) String userEmail,
            @HeaderParam(PortalIdentity.HEADER_ORG_ID) String orgId
    ) {
        PortalIdentity identity = PortalIdentity.fromHeaders(userSub, userEmail, orgId);
        List<DeveloperApplicationDto> apps = apiKeyService.listApplications(identity);
        return Map.of("applications", apps, "count", apps.size());
    }

    @GET
    @Path("/applications/{appId}")
    @Operation(summary = "Get a single developer application and its subscriptions")
    public DeveloperApplicationDto getApplication(
            @HeaderParam(PortalIdentity.HEADER_USER_SUB) String userSub,
            @HeaderParam(PortalIdentity.HEADER_USER_EMAIL) String userEmail,
            @HeaderParam(PortalIdentity.HEADER_ORG_ID) String orgId,
            @PathParam("appId") String appId
    ) {
        PortalIdentity identity = PortalIdentity.fromHeaders(userSub, userEmail, orgId);
        return apiKeyService.getApplication(identity, appId);
    }

    @POST
    @Path("/subscriptions")
    @Consumes(MediaType.APPLICATION_JSON)
    @Operation(summary = "Request access to an API (creating or reusing an application) and return the one-time API key")
    public Response createSubscription(
            @HeaderParam(PortalIdentity.HEADER_USER_SUB) String userSub,
            @HeaderParam(PortalIdentity.HEADER_USER_EMAIL) String userEmail,
            @HeaderParam(PortalIdentity.HEADER_ORG_ID) String orgId,
            @Valid CreateSubscriptionRequest request
    ) {
        PortalIdentity identity = PortalIdentity.fromHeaders(userSub, userEmail, orgId);
        ProvisionedCredentialDto credential = apiKeyService.createSubscription(identity, null, request);
        return noStoreResponse(Response.Status.CREATED, credential);
    }

    @POST
    @Path("/applications/{appId}/subscriptions")
    @Consumes(MediaType.APPLICATION_JSON)
    @Operation(summary = "Subscribe an application to an API product and tier, returning the one-time API key")
    public Response createAppSubscription(
            @HeaderParam(PortalIdentity.HEADER_USER_SUB) String userSub,
            @HeaderParam(PortalIdentity.HEADER_USER_EMAIL) String userEmail,
            @HeaderParam(PortalIdentity.HEADER_ORG_ID) String orgId,
            @PathParam("appId") String appId,
            @Valid CreateSubscriptionRequest request
    ) {
        PortalIdentity identity = PortalIdentity.fromHeaders(userSub, userEmail, orgId);
        ProvisionedCredentialDto credential = apiKeyService.createSubscription(identity, appId, request);
        return noStoreResponse(Response.Status.CREATED, credential);
    }

    @POST
    @Path("/applications/{appId}/subscriptions/{subscriptionId}/rotate-secret")
    @Operation(summary = "Rotate the API key for a subscription and return the new key once")
    public Response rotateSubscriptionSecret(
            @HeaderParam(PortalIdentity.HEADER_USER_SUB) String userSub,
            @HeaderParam(PortalIdentity.HEADER_USER_EMAIL) String userEmail,
            @HeaderParam(PortalIdentity.HEADER_ORG_ID) String orgId,
            @PathParam("appId") String appId,
            @PathParam("subscriptionId") String subscriptionId
    ) {
        PortalIdentity identity = PortalIdentity.fromHeaders(userSub, userEmail, orgId);
        ProvisionedCredentialDto credential = apiKeyService.rotateSubscriptionSecret(identity, appId, subscriptionId);
        return noStoreResponse(Response.Status.OK, credential);
    }

    @DELETE
    @Path("/applications/{appId}/subscriptions/{subscriptionId}")
    @Operation(summary = "Revoke a single API subscription and delete its backing APIKey CR and Secret")
    public Response revokeSubscription(
            @HeaderParam(PortalIdentity.HEADER_USER_SUB) String userSub,
            @HeaderParam(PortalIdentity.HEADER_USER_EMAIL) String userEmail,
            @HeaderParam(PortalIdentity.HEADER_ORG_ID) String orgId,
            @PathParam("appId") String appId,
            @PathParam("subscriptionId") String subscriptionId
    ) {
        PortalIdentity identity = PortalIdentity.fromHeaders(userSub, userEmail, orgId);
        apiKeyService.revokeSubscription(identity, appId, subscriptionId);
        return Response.noContent().build();
    }

    @DELETE
    @Path("/applications/{appId}")
    @Operation(summary = "Delete an application and revoke all of its API subscriptions")
    public Response deleteApplication(
            @HeaderParam(PortalIdentity.HEADER_USER_SUB) String userSub,
            @HeaderParam(PortalIdentity.HEADER_USER_EMAIL) String userEmail,
            @HeaderParam(PortalIdentity.HEADER_ORG_ID) String orgId,
            @PathParam("appId") String appId
    ) {
        PortalIdentity identity = PortalIdentity.fromHeaders(userSub, userEmail, orgId);
        apiKeyService.deleteApplication(identity, appId);
        return Response.noContent().build();
    }

    private Response noStoreResponse(Response.Status status, Object entity) {
        return Response.status(status)
                .type(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("Pragma", "no-cache")
                .entity(entity)
                .build();
    }
}
