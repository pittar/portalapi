package ca.pitt.rhcl.api;

import ca.pitt.rhcl.rhcl.RhclCatalogService;
import ca.pitt.rhcl.security.PortalIdentity;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.NamespaceBuilder;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.openshift.client.OpenShiftClient;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.kubernetes.client.WithKubernetesTestServer;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static ca.pitt.rhcl.rhcl.RhclResourceDefinitions.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.*;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.*;

@WithKubernetesTestServer(crud = true)
@QuarkusTest
class ApplicationResourceTest {

    private static final String CONSUMER_NS = "rhcl-portal";

    @Inject
    OpenShiftClient client;

    @Inject
    RhclCatalogService catalogService;

    @BeforeEach
    void setUp() {
        catalogService.invalidateCache();

        ensureNamespace("inference-demo", Map.of(LABEL_EXTERNAL_CATALOG, "true"));
        ensureNamespace(CONSUMER_NS, Map.of());

        // Clean any existing APIKeys & Secrets in consumer namespace between tests
        var existingKeys = client.genericKubernetesResources(API_KEY).inNamespace(CONSUMER_NS).list();
        if (existingKeys != null && existingKeys.getItems() != null) {
            for (var k : existingKeys.getItems()) {
                client.genericKubernetesResources(API_KEY).inNamespace(CONSUMER_NS).withName(k.getMetadata().getName()).delete();
            }
        }
        var existingSecrets = client.secrets().inNamespace(CONSUMER_NS).list();
        if (existingSecrets != null && existingSecrets.getItems() != null) {
            for (var s : existingSecrets.getItems()) {
                client.secrets().inNamespace(CONSUMER_NS).withName(s.getMetadata().getName()).delete();
            }
        }

        // Seed inference-demo/rhaiis-gemma4 (APIKey + Bearer + free/pro plans)
        GenericKubernetesResource route = new GenericKubernetesResource();
        route.setApiVersion("gateway.networking.k8s.io/v1");
        route.setKind("HTTPRoute");
        route.setMetadata(new ObjectMetaBuilder().withNamespace("inference-demo").withName("rhaiis").build());
        route.setAdditionalProperty("spec", Map.of(
                "hostnames", List.of("api.rhcl.prime.pitt.ca"),
                "rules", List.of(Map.of("matches", List.of(Map.of("path", Map.of("type", "PathPrefix", "value", "/v1")))))
        ));
        upsert(HTTP_ROUTE, "inference-demo", route);

        GenericKubernetesResource product = new GenericKubernetesResource();
        product.setApiVersion("devportal.kuadrant.io/v1alpha1");
        product.setKind("APIProduct");
        product.setMetadata(new ObjectMetaBuilder().withNamespace("inference-demo").withName("rhaiis-gemma4").build());
        product.setAdditionalProperty("spec", Map.of(
                "displayName", "Gemma 4 Inference API",
                "description", "OpenAI-compatible vLLM endpoint serving gemma-4-E2B-it with tool calling support.",
                "version", "v1",
                "approvalMode", "manual",
                "publishStatus", "Published",
                "tags", List.of("ai", "llm", "vllm"),
                "targetRef", Map.of("group", "gateway.networking.k8s.io", "kind", "HTTPRoute", "name", "rhaiis")
        ));
        product.setAdditionalProperty("status", Map.of(
                "discoveredAuthScheme", Map.of(
                        "authentication", Map.of(
                                "api-key-users", Map.of(
                                        "apiKey", Map.of("allNamespaces", true),
                                        "credentials", Map.of("authorizationHeader", Map.of("prefix", "Bearer"))
                                )
                        )
                ),
                "discoveredPlans", List.of(
                        Map.of("tier", "free", "limits", Map.of("daily", 500)),
                        Map.of("tier", "pro", "limits", Map.of("daily", 10000))
                )
        ));
        upsert(API_PRODUCT, "inference-demo", product);
    }

    @Test
    void rejectsMissingIdentityHeaderWith401() {
        given()
                .when().get("/api/v1/applications")
                .then()
                .statusCode(401)
                .body("code", equalTo("UNAUTHORIZED"));
    }

    @Test
    void rejectsInvalidTierOrMissingEmailWith400() {
        given()
                .header(PortalIdentity.HEADER_USER_SUB, "user-123")
                .header(PortalIdentity.HEADER_ORG_ID, "org-alpha")
                .contentType(ContentType.JSON)
                .body(Map.of("api_slug", "rhaiis-gemma4", "tier", "free"))
                .when().post("/api/v1/applications/my-ai-app/subscriptions")
                .then()
                .statusCode(400)
                .body("code", equalTo("BAD_REQUEST"));

        given()
                .header(PortalIdentity.HEADER_USER_SUB, "user-123")
                .header(PortalIdentity.HEADER_USER_EMAIL, "dev@example.gc.ca")
                .header(PortalIdentity.HEADER_ORG_ID, "org-alpha")
                .contentType(ContentType.JSON)
                .body(Map.of("api_slug", "rhaiis-gemma4", "tier", "nonexistent-tier"))
                .when().post("/api/v1/applications/my-ai-app/subscriptions")
                .then()
                .statusCode(400)
                .body("code", equalTo("BAD_REQUEST"));
    }

    @Test
    void fullApiKeyLifecycleWithTenancyAndRotation() {
        // 1. Create subscription for Org Alpha
        var createResp = given()
                .header(PortalIdentity.HEADER_USER_SUB, "kc-sub-alice")
                .header(PortalIdentity.HEADER_USER_EMAIL, "alice@partner.gc.ca")
                .header(PortalIdentity.HEADER_ORG_ID, "org-alpha")
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "api_slug", "rhaiis-gemma4",
                        "tier", "free",
                        "app_name", "Gemma Sandbox Assistant",
                        "app_description", "Testing vLLM tool calling",
                        "environment", "Sandbox"
                ))
                .when().post("/api/v1/applications/gemma-sandbox/subscriptions")
                .then()
                .statusCode(201)
                .header("Cache-Control", containsString("no-store"))
                .header("Pragma", equalTo("no-cache"))
                .body("app_id", equalTo("gemma-sandbox"))
                .body("api_slug", equalTo("rhaiis-gemma4"))
                .body("tier", equalTo("free"))
                .body("auth_type", equalTo("apikey"))
                .body("auth_header", equalTo("Authorization: Bearer <api-key>"))
                .body("status", equalTo("Pending Approval"))
                .body("api_key", startsWith("rhcl_"))
                .extract();

        String subscriptionId = createResp.path("subscription_id");
        String originalApiKey = createResp.path("api_key");
        assertNotNull(subscriptionId);
        assertNotNull(originalApiKey);

        // Verify both APIKey CR and backing Secret exist in consumer namespace
        GenericKubernetesResource createdCr = client.genericKubernetesResources(API_KEY)
                .inNamespace(CONSUMER_NS)
                .withName(subscriptionId)
                .get();
        assertNotNull(createdCr);
        Secret backingSecret = client.secrets().inNamespace(CONSUMER_NS).withName(subscriptionId + "-secret").get();
        assertNotNull(backingSecret);

        // 2. Duplicate subscription to same API on same app returns 409 Conflict
        given()
                .header(PortalIdentity.HEADER_USER_SUB, "kc-sub-alice")
                .header(PortalIdentity.HEADER_USER_EMAIL, "alice@partner.gc.ca")
                .header(PortalIdentity.HEADER_ORG_ID, "org-alpha")
                .contentType(ContentType.JSON)
                .body(Map.of("api_slug", "rhaiis-gemma4", "tier", "pro"))
                .when().post("/api/v1/applications/gemma-sandbox/subscriptions")
                .then()
                .statusCode(409)
                .body("code", equalTo("CONFLICT"));

        // 3. Listing applications for Org Alpha returns metadata ONLY (no plaintext key)
        String listBody = given()
                .header(PortalIdentity.HEADER_USER_SUB, "kc-sub-alice")
                .header(PortalIdentity.HEADER_ORG_ID, "org-alpha")
                .when().get("/api/v1/applications")
                .then()
                .statusCode(200)
                .body("count", is(1))
                .body("applications[0].id", equalTo("gemma-sandbox"))
                .body("applications[0].name", equalTo("Gemma Sandbox Assistant"))
                .body("applications[0].subscriptions", hasSize(1))
                .body("applications[0].subscriptions[0].id", equalTo(subscriptionId))
                .body("applications[0].subscriptions[0].api_slug", equalTo("rhaiis-gemma4"))
                .extract().asString();
        assertFalse(listBody.contains(originalApiKey), "GET /api/v1/applications must never return plaintext api_key");

        // 4. Tenancy enforcement: Org Beta sees 0 apps and gets 403 on rotate/delete
        given()
                .header(PortalIdentity.HEADER_USER_SUB, "kc-sub-bob")
                .header(PortalIdentity.HEADER_ORG_ID, "org-beta")
                .when().get("/api/v1/applications")
                .then()
                .statusCode(200)
                .body("count", is(0));

        given()
                .header(PortalIdentity.HEADER_USER_SUB, "kc-sub-bob")
                .header(PortalIdentity.HEADER_ORG_ID, "org-beta")
                .when().post("/api/v1/applications/gemma-sandbox/subscriptions/" + subscriptionId + "/rotate-secret")
                .then()
                .statusCode(403)
                .body("code", equalTo("FORBIDDEN"));

        given()
                .header(PortalIdentity.HEADER_USER_SUB, "kc-sub-bob")
                .header(PortalIdentity.HEADER_ORG_ID, "org-beta")
                .when().delete("/api/v1/applications/gemma-sandbox/subscriptions/" + subscriptionId)
                .then()
                .statusCode(403)
                .body("code", equalTo("FORBIDDEN"));

        // 5. Rotate secret as Org Alpha returns a brand-new one-time key with Cache-Control: no-store
        String rotatedKey = given()
                .header(PortalIdentity.HEADER_USER_SUB, "kc-sub-alice")
                .header(PortalIdentity.HEADER_ORG_ID, "org-alpha")
                .when().post("/api/v1/applications/gemma-sandbox/subscriptions/" + subscriptionId + "/rotate-secret")
                .then()
                .statusCode(200)
                .header("Cache-Control", containsString("no-store"))
                .body("api_key", startsWith("rhcl_"))
                .extract().path("api_key");
        assertNotEquals(originalApiKey, rotatedKey);

        // 6. Revoke subscription removes both APIKey CR and consumer Secret
        given()
                .header(PortalIdentity.HEADER_USER_SUB, "kc-sub-alice")
                .header(PortalIdentity.HEADER_ORG_ID, "org-alpha")
                .when().delete("/api/v1/applications/gemma-sandbox/subscriptions/" + subscriptionId)
                .then()
                .statusCode(204);

        assertNull(client.genericKubernetesResources(API_KEY).inNamespace(CONSUMER_NS).withName(subscriptionId).get());
        assertNull(client.secrets().inNamespace(CONSUMER_NS).withName(subscriptionId + "-secret").get());
    }

    private void ensureNamespace(String name, Map<String, String> labels) {
        if (client.namespaces().withName(name).get() == null) {
            client.namespaces().resource(new NamespaceBuilder()
                    .withNewMetadata()
                    .withName(name)
                    .withLabels(labels)
                    .endMetadata()
                    .build()).create();
        }
    }

    private void upsert(io.fabric8.kubernetes.client.dsl.base.ResourceDefinitionContext rdc, String ns, GenericKubernetesResource resource) {
        var op = client.genericKubernetesResources(rdc).inNamespace(ns);
        if (op.withName(resource.getMetadata().getName()).get() == null) {
            op.resource(resource).create();
        }
    }
}
