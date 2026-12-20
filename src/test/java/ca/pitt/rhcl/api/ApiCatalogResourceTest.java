package ca.pitt.rhcl.api;

import ca.pitt.rhcl.rhcl.RhclCatalogService;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.NamespaceBuilder;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.openshift.client.OpenShiftClient;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.kubernetes.client.WithKubernetesTestServer;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static ca.pitt.rhcl.rhcl.RhclResourceDefinitions.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.equalTo;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.Matchers.hasSize;

@WithKubernetesTestServer(crud = true)
@QuarkusTest
class ApiCatalogResourceTest {

    @Inject
    OpenShiftClient client;

    @Inject
    RhclCatalogService catalogService;

    @BeforeEach
    void setUpClusterResources() {
        catalogService.invalidateCache();

        if (client.namespaces().withName("inference-demo").get() == null) {
            client.namespaces().resource(new NamespaceBuilder()
                    .withNewMetadata()
                    .withName("inference-demo")
                    .addToLabels(LABEL_EXTERNAL_CATALOG, "true")
                    .endMetadata()
                    .build()).create();
        }

        if (client.namespaces().withName("internal-only").get() == null) {
            client.namespaces().resource(new NamespaceBuilder()
                    .withNewMetadata()
                    .withName("internal-only")
                    .endMetadata()
                    .build()).create();
        }

        GenericKubernetesResource route = new GenericKubernetesResource();
        route.setApiVersion("gateway.networking.k8s.io/v1");
        route.setKind("HTTPRoute");
        route.setMetadata(new ObjectMetaBuilder().withNamespace("inference-demo").withName("rhaiis").build());
        route.setAdditionalProperty("spec", Map.of(
                "hostnames", List.of("api.rhcl.prime.pitt.ca"),
                "rules", List.of(Map.of("matches", List.of(Map.of("path", Map.of("type", "PathPrefix", "value", "/v1")))))
        ));
        upsert(HTTP_ROUTE, "inference-demo", route);

        GenericKubernetesResource published = new GenericKubernetesResource();
        published.setApiVersion("devportal.kuadrant.io/v1alpha1");
        published.setKind("APIProduct");
        published.setMetadata(new ObjectMetaBuilder().withNamespace("inference-demo").withName("rhaiis-gemma4").build());
        published.setAdditionalProperty("spec", Map.of(
                "displayName", "Gemma 4 Inference API",
                "description", "OpenAI-compatible vLLM endpoint serving gemma-4-E2B-it with tool calling support.",
                "version", "v1",
                "approvalMode", "manual",
                "publishStatus", "Published",
                "tags", List.of("ai", "llm", "vllm"),
                "targetRef", Map.of("group", "gateway.networking.k8s.io", "kind", "HTTPRoute", "name", "rhaiis")
        ));
        upsert(API_PRODUCT, "inference-demo", published);

        // Draft APIProduct in opted-in namespace (must be ignored)
        GenericKubernetesResource draft = new GenericKubernetesResource();
        draft.setApiVersion("devportal.kuadrant.io/v1alpha1");
        draft.setKind("APIProduct");
        draft.setMetadata(new ObjectMetaBuilder().withNamespace("inference-demo").withName("draft-model").build());
        draft.setAdditionalProperty("spec", Map.of(
                "displayName", "Draft Model",
                "publishStatus", "Draft"
        ));
        upsert(API_PRODUCT, "inference-demo", draft);

        // Published APIProduct in UNLABELED namespace (must be ignored)
        GenericKubernetesResource unlabeled = new GenericKubernetesResource();
        unlabeled.setApiVersion("devportal.kuadrant.io/v1alpha1");
        unlabeled.setKind("APIProduct");
        unlabeled.setMetadata(new ObjectMetaBuilder().withNamespace("internal-only").withName("secret-internal-api").build());
        unlabeled.setAdditionalProperty("spec", Map.of(
                "displayName", "Secret Internal API",
                "publishStatus", "Published"
        ));
        upsert(API_PRODUCT, "internal-only", unlabeled);
    }

    private void upsert(io.fabric8.kubernetes.client.dsl.base.ResourceDefinitionContext rdc, String ns, GenericKubernetesResource resource) {
        var op = client.genericKubernetesResources(rdc).inNamespace(ns);
        if (op.withName(resource.getMetadata().getName()).get() == null) {
            op.resource(resource).create();
        }
    }

    @Test
    void listsOnlyPublishedApisInLabeledNamespaces() {
        given()
                .when().get("/api/v1/apis?refresh=true")
                .then()
                .statusCode(200)
                .body("apis", hasSize(1))
                .body("apis[0].slug", equalTo("rhaiis-gemma4"))
                .body("apis[0].protocol", equalTo("LLM"))
                .body("apis[0].gateway_url", equalTo("https://api.rhcl.prime.pitt.ca/v1"))
                .body("apis[0].model.model_id", equalTo("gemma-4-E2B-it"))
                .body("meta.stats.total", is(1))
                .body("meta.stats.llm", is(1));
    }

    @Test
    void getsSingleApiBySlugAndReturns404ForUnknown() {
        given()
                .when().get("/api/v1/apis/rhaiis-gemma4")
                .then()
                .statusCode(200)
                .body("name", equalTo("Gemma 4 Inference API"));

        given()
                .when().get("/api/v1/apis/does-not-exist")
                .then()
                .statusCode(404)
                .body("code", equalTo("NOT_FOUND"));
    }

    @Test
    void filtersByProtocolAndQuery() {
        given()
                .queryParam("protocol", "REST")
                .when().get("/api/v1/apis")
                .then()
                .statusCode(200)
                .body("apis", hasSize(0))
                .body("meta.stats.total", is(1));

        given()
                .queryParam("q", "gemma")
                .when().get("/api/v1/apis")
                .then()
                .statusCode(200)
                .body("apis", hasSize(1));
    }

    @Test
    void healthEndpointsRespond() {
        given()
                .when().get("/q/health/live")
                .then()
                .statusCode(200)
                .body("status", equalTo("UP"));
    }
}
