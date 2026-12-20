package ca.pitt.rhcl.rhcl;

import ca.pitt.rhcl.model.ApiProductDto;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.Namespace;
import io.fabric8.kubernetes.api.model.NamespaceBuilder;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RhclProductMapperTest {

    private final RhclProductMapper mapper = new RhclProductMapper();

    @Test
    void mapsVllmModelWithApiKeyBearerAndTokenRateLimits() {
        Namespace ns = new NamespaceBuilder()
                .withNewMetadata()
                .withName("inference-demo")
                .addToLabels("portal.rhcl.io/external-catalog", "true")
                .endMetadata()
                .build();

        GenericKubernetesResource product = generic("devportal.kuadrant.io/v1alpha1", "APIProduct", "inference-demo", "rhaiis-gemma4",
                Map.of(), Map.of(),
                Map.of(
                        "spec", Map.of(
                                "displayName", "Gemma 4 Inference API",
                                "description", "OpenAI-compatible vLLM endpoint serving gemma-4-E2B-it with tool calling support.",
                                "version", "v1",
                                "approvalMode", "manual",
                                "publishStatus", "Published",
                                "tags", List.of("ai", "llm", "gemma4", "vllm"),
                                "documentation", Map.of("gitRepository", "https://github.com/pittar-demos/inference-server-demo"),
                                "targetRef", Map.of("group", "gateway.networking.k8s.io", "kind", "HTTPRoute", "name", "rhaiis")
                        ),
                        "status", Map.of(
                                "conditions", List.of(Map.of("type", "Ready", "status", "True", "lastTransitionTime", "2026-12-17T22:34:21Z")),
                                "discoveredAuthScheme", Map.of(
                                        "authentication", Map.of(
                                                "api-key-users", Map.of(
                                                        "apiKey", Map.of("allNamespaces", true),
                                                        "credentials", Map.of("authorizationHeader", Map.of("prefix", "Bearer"))
                                                )
                                        )
                                ),
                                "discoveredPlans", List.of(
                                        Map.of("tier", "pro", "limits", Map.of("daily", 10000)),
                                        Map.of("tier", "free", "limits", Map.of("daily", 500))
                                )
                        )
                ));

        GenericKubernetesResource route = generic("gateway.networking.k8s.io/v1", "HTTPRoute", "inference-demo", "rhaiis",
                Map.of(), Map.of(),
                Map.of(
                        "spec", Map.of(
                                "hostnames", List.of("api.rhcl.prime.pitt.ca"),
                                "rules", List.of(
                                        Map.of("matches", List.of(Map.of("path", Map.of("type", "PathPrefix", "value", "/health")))),
                                        Map.of("matches", List.of(Map.of("path", Map.of("type", "PathPrefix", "value", "/v1"))))
                                )
                        ),
                        "status", Map.of(
                                "parents", List.of(Map.of(
                                        "conditions", List.of(Map.of("type", "kuadrant.io/TLSPolicyAffected", "status", "True"))
                                ))
                        )
                ));

        GenericKubernetesResource tokenRlp = generic("kuadrant.io/v1alpha1", "TokenRateLimitPolicy", "inference-demo", "rhaiis-token-rlp",
                Map.of(), Map.of(),
                Map.of("spec", Map.of(
                        "targetRef", Map.of("group", "gateway.networking.k8s.io", "kind", "HTTPRoute", "name", "rhaiis"),
                        "limits", Map.of(
                                "free-users", Map.of(
                                        "rates", List.of(Map.of("limit", 10000, "window", "24h")),
                                        "when", List.of(Map.of("predicate", "has(auth.identity.plan) && auth.identity.plan == \"free\""))
                                ),
                                "pro-users", Map.of(
                                        "rates", List.of(Map.of("limit", 100000, "window", "24h")),
                                        "when", List.of(Map.of("predicate", "has(auth.identity.plan) && auth.identity.plan == \"pro\""))
                                )
                        )
                )));

        assertTrue(mapper.isPublishable(product));

        ApiProductDto dto = mapper.map(product, ns, route, null, List.of(), List.of(), List.of(tokenRlp), List.of(), null);

        assertEquals("rhaiis-gemma4", dto.slug());
        assertEquals("Gemma 4 Inference API", dto.name());
        assertEquals("LLM", dto.protocol());
        assertEquals("AI / LLM Models", dto.category());
        assertEquals("https://api.rhcl.prime.pitt.ca/v1", dto.gatewayUrl());
        assertEquals("apikey", dto.authType());
        assertEquals("Authorization: Bearer <api-key>", dto.authHeader());
        assertEquals("Manual", dto.approvalMode());
        assertEquals("2026-12-17", dto.updated());

        assertNotNull(dto.model());
        assertEquals("gemma-4-E2B-it", dto.model().modelId());
        assertEquals("https://api.rhcl.prime.pitt.ca/v1", dto.model().openaiBaseUrl());
        assertTrue(dto.model().capabilities().contains("tool-calling"));

        assertEquals(2, dto.tiers().size());
        assertEquals("free", dto.tiers().get(0).code());
        assertEquals("500 req / day · 10,000 tokens / day", dto.tiers().get(0).rate());
        assertEquals("10,000 tokens / day", dto.tiers().get(0).tokenRate());
        assertEquals("pro", dto.tiers().get(1).code());
        assertEquals("10,000 req / day · 100,000 tokens / day", dto.tiers().get(1).rate());

        assertTrue(dto.endpoints().stream().anyMatch(e -> "/chat/completions".equals(e.path())));
    }

    @Test
    void mapsStandardOAuth2RestApiWithNamespaceEditorialDefaults() {
        Namespace ns = new NamespaceBuilder()
                .withNewMetadata()
                .withName("api-wildfire-alerts")
                .addToLabels("portal.rhcl.io/external-catalog", "true")
                .addToAnnotations("portal.rhcl.io/department", "Emergency & Forestry Services")
                .addToAnnotations("portal.rhcl.io/contact", "wildfire-api-team@example.gc.ca")
                .endMetadata()
                .build();

        GenericKubernetesResource product = generic("devportal.kuadrant.io/v1alpha1", "APIProduct", "api-wildfire-alerts", "wildfire-alerts-product",
                Map.of(),
                Map.of(
                        "portal.rhcl.io/slug", "wildfire-alerts-api",
                        "portal.rhcl.io/category", "Open Data & Weather",
                        "portal.rhcl.io/lifecycle", "GA",
                        "portal.rhcl.io/sla", "99.95% uptime"
                ),
                Map.of("spec", Map.of(
                        "displayName", "Wildfire & Smoke Alerts API",
                        "description", "Regional wildfire advisories.",
                        "version", "v1.2.0",
                        "approvalMode", "automatic",
                        "publishStatus", "Published",
                        "tags", List.of("wildfire", "alerts"),
                        "documentation", Map.of("openAPISpecURL", "https://api.example.gc.ca/wildfire/v1/openapi.yaml"),
                        "targetRef", Map.of("group", "gateway.networking.k8s.io", "kind", "HTTPRoute", "name", "wildfire-alerts-route")
                )));

        GenericKubernetesResource route = generic("gateway.networking.k8s.io/v1", "HTTPRoute", "api-wildfire-alerts", "wildfire-alerts-route",
                Map.of(), Map.of(),
                Map.of("spec", Map.of(
                        "hostnames", List.of("api.example.gc.ca"),
                        "rules", List.of(Map.of("matches", List.of(Map.of("path", Map.of("type", "PathPrefix", "value", "/wildfire/v1")))))
                )));

        GenericKubernetesResource authPolicy = generic("kuadrant.io/v1", "AuthPolicy", "api-wildfire-alerts", "wildfire-alerts-auth",
                Map.of(), Map.of(),
                Map.of("spec", Map.of(
                        "targetRef", Map.of("group", "gateway.networking.k8s.io", "kind", "HTTPRoute", "name", "wildfire-alerts-route"),
                        "rules", Map.of(
                                "authentication", Map.of("keycloak-jwt", Map.of("jwt", Map.of("issuerUrl", "https://sso.example.gc.ca/realms/external-api-portal"))),
                                "authorization", Map.of("require-scope", Map.of("patternMatching", Map.of("patterns", List.of(
                                        Map.of("predicate", "has(auth.identity.scope) && auth.identity.scope.split(' ').exists(s, s == 'api:wildfire:read')")
                                ))))
                        )
                )));

        GenericKubernetesResource rateLimitPolicy = generic("kuadrant.io/v1", "RateLimitPolicy", "api-wildfire-alerts", "wildfire-alerts-limits",
                Map.of(), Map.of(),
                Map.of("spec", Map.of(
                        "targetRef", Map.of("group", "gateway.networking.k8s.io", "kind", "HTTPRoute", "name", "wildfire-alerts-route"),
                        "limits", Map.of(
                                "bronze-default", Map.of("rates", List.of(Map.of("limit", 60, "window", "1m"))),
                                "silver-tier", Map.of("rates", List.of(Map.of("limit", 250, "window", "1m")))
                        )
                )));

        ApiProductDto dto = mapper.map(product, ns, route, null, List.of(authPolicy), List.of(rateLimitPolicy), List.of(), List.of(), null);

        assertEquals("wildfire-alerts-api", dto.slug());
        assertEquals("REST", dto.protocol());
        assertEquals("oauth2", dto.authType());
        assertEquals("https://sso.example.gc.ca/realms/external-api-portal/protocol/openid-connect/token", dto.tokenUrl());
        assertEquals(List.of("api:wildfire:read"), dto.scopes());
        assertEquals("Emergency & Forestry Services", dto.department());
        assertEquals("wildfire-api-team@example.gc.ca", dto.contact());
        assertEquals("Automatic", dto.approvalMode());
        assertNull(dto.model());
        assertEquals(2, dto.tiers().size());
        assertEquals("bronze", dto.tiers().get(0).code());
        assertEquals("60 req / min", dto.tiers().get(0).rate());
        assertEquals("silver", dto.tiers().get(1).code());
    }

    @Test
    void filtersDraftAndOptedOutProducts() {
        GenericKubernetesResource draft = generic("devportal.kuadrant.io/v1alpha1", "APIProduct", "ns", "draft-api",
                Map.of(), Map.of(), Map.of("spec", Map.of("publishStatus", "Draft")));
        GenericKubernetesResource optedOut = generic("devportal.kuadrant.io/v1alpha1", "APIProduct", "ns", "internal-api",
                Map.of("portal.rhcl.io/external-catalog", "false"), Map.of(),
                Map.of("spec", Map.of("publishStatus", "Published")));

        assertFalse(mapper.isPublishable(draft));
        assertFalse(mapper.isPublishable(optedOut));
    }

    private GenericKubernetesResource generic(
            String apiVersion,
            String kind,
            String namespace,
            String name,
            Map<String, String> labels,
            Map<String, String> annotations,
            Map<String, Object> additionalProperties
    ) {
        GenericKubernetesResource res = new GenericKubernetesResource();
        res.setApiVersion(apiVersion);
        res.setKind(kind);
        res.setMetadata(new ObjectMetaBuilder()
                .withNamespace(namespace)
                .withName(name)
                .withLabels(labels)
                .withAnnotations(annotations)
                .build());
        additionalProperties.forEach(res::setAdditionalProperty);
        return res;
    }
}
