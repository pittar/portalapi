package ca.pitt.rhcl.rhcl;

import ca.pitt.rhcl.config.PortalConfig;
import ca.pitt.rhcl.model.ApiProductDto;
import ca.pitt.rhcl.model.CatalogResponseDto;
import ca.pitt.rhcl.model.CatalogResponseDto.CatalogMetaDto;
import ca.pitt.rhcl.model.CatalogResponseDto.CatalogStatsDto;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.GenericKubernetesResourceList;
import io.fabric8.kubernetes.api.model.Namespace;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.base.ResourceDefinitionContext;
import io.fabric8.openshift.client.OpenShiftClient;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

import static ca.pitt.rhcl.rhcl.RhclProductMapper.asListOfMaps;
import static ca.pitt.rhcl.rhcl.RhclProductMapper.asMap;
import static ca.pitt.rhcl.rhcl.RhclProductMapper.asString;
import static ca.pitt.rhcl.rhcl.RhclProductMapper.getNested;
import static ca.pitt.rhcl.rhcl.RhclResourceDefinitions.*;

/**
 * Discovers published RHCL 1.5 APIProducts across opted-in OpenShift namespaces
 * and correlates them with Gateway API routes and Kuadrant policies.
 */
@ApplicationScoped
public class RhclCatalogService {

    private static final Logger LOG = Logger.getLogger(RhclCatalogService.class);

    private final OpenShiftClient client;
    private final PortalConfig config;
    private final RhclProductMapper mapper;

    private volatile List<ApiProductDto> cachedApis;
    private volatile Instant cacheExpiresAt = Instant.EPOCH;

    @Inject
    public RhclCatalogService(OpenShiftClient client, PortalConfig config, RhclProductMapper mapper) {
        this.client = client;
        this.config = config;
        this.mapper = mapper;
    }

    public List<ApiProductDto> listApis(boolean forceRefresh) {
        Instant now = Instant.now();
        if (!forceRefresh && cachedApis != null && now.isBefore(cacheExpiresAt)) {
            return cachedApis;
        }
        synchronized (this) {
            now = Instant.now();
            if (!forceRefresh && cachedApis != null && now.isBefore(cacheExpiresAt)) {
                return cachedApis;
            }
            List<ApiProductDto> fresh = discoverAllApis();
            cachedApis = fresh;
            cacheExpiresAt = now.plusSeconds(Math.max(0, config.cacheTtlSeconds()));
            return fresh;
        }
    }

    public Optional<ApiProductDto> findBySlug(String slug, boolean forceRefresh) {
        if (slug == null || slug.isBlank()) {
            return Optional.empty();
        }
        return listApis(forceRefresh).stream()
                .filter(api -> slug.equalsIgnoreCase(api.slug()))
                .findFirst();
    }

    public void invalidateCache() {
        cachedApis = null;
        cacheExpiresAt = Instant.EPOCH;
    }

    public List<ApiProductDto> filterApis(
            List<ApiProductDto> apis,
            String category,
            String authType,
            String lifecycle,
            String protocol,
            String query
    ) {
        String q = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        return apis.stream()
                .filter(api -> isBlank(category) || category.equalsIgnoreCase(api.category()))
                .filter(api -> isBlank(authType) || authType.equalsIgnoreCase(api.authType()))
                .filter(api -> isBlank(lifecycle) || lifecycle.equalsIgnoreCase(api.lifecycle()))
                .filter(api -> isBlank(protocol) || protocol.equalsIgnoreCase(api.protocol()))
                .filter(api -> q.isEmpty() || matchesQuery(api, q))
                .toList();
    }

    public CatalogMetaDto buildMeta(List<ApiProductDto> apis) {
        TreeSet<String> categories = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Map<String, String> authTypes = new LinkedHashMap<>();
        TreeSet<String> protocols = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        int gaCount = 0;
        int oauthCount = 0;
        int autoCount = 0;
        int llmCount = 0;

        for (ApiProductDto api : apis) {
            if (!isBlank(api.category())) {
                categories.add(api.category());
            }
            if (!isBlank(api.authType())) {
                authTypes.putIfAbsent(api.authType(), api.authLabel());
            }
            if (!isBlank(api.protocol())) {
                protocols.add(api.protocol());
            }
            if ("GA".equalsIgnoreCase(api.lifecycle())) {
                gaCount++;
            }
            if ("oauth2".equalsIgnoreCase(api.authType())) {
                oauthCount++;
            }
            if ("Automatic".equalsIgnoreCase(api.approvalMode())) {
                autoCount++;
            }
            if ("LLM".equalsIgnoreCase(api.protocol())) {
                llmCount++;
            }
        }

        return new CatalogMetaDto(
                List.copyOf(categories),
                authTypes,
                List.of("GA", "Beta", "Alpha"),
                List.copyOf(protocols),
                new CatalogStatsDto(apis.size(), gaCount, oauthCount, autoCount, llmCount)
        );
    }

    private List<ApiProductDto> discoverAllApis() {
        List<Namespace> namespaces = resolveTargetNamespaces();
        LOG.debugf("Scanning %d opted-in namespace(s) for published RHCL APIProducts", namespaces.size());

        List<DiscoveredCandidate> candidates = new ArrayList<>();
        Map<String, GenericKubernetesResource> gatewayCache = new HashMap<>();
        Map<String, NamespacePolicies> gatewayNamespacePolicies = new HashMap<>();

        for (Namespace ns : namespaces) {
            String nsName = ns.getMetadata().getName();
            List<GenericKubernetesResource> products = safeList(API_PRODUCT, nsName);
            if (products.isEmpty()) {
                continue;
            }

            List<GenericKubernetesResource> publishable = products.stream()
                    .filter(mapper::isPublishable)
                    .toList();
            if (publishable.isEmpty()) {
                continue;
            }

            Map<String, GenericKubernetesResource> httpRoutes = indexByName(safeList(HTTP_ROUTE, nsName));
            Map<String, GenericKubernetesResource> grpcRoutes = indexByName(safeList(GRPC_ROUTE, nsName));
            NamespacePolicies nsPolicies = loadPolicies(nsName);

            for (GenericKubernetesResource product : publishable) {
                Map<String, Object> targetRef = asMap(getNested(product.getAdditionalProperties(), "spec", "targetRef"));
                String targetKind = asString(targetRef.get("kind"));
                String targetName = asString(targetRef.get("name"));

                GenericKubernetesResource route = "GRPCRoute".equalsIgnoreCase(targetKind)
                        ? grpcRoutes.get(targetName)
                        : httpRoutes.get(targetName);

                GatewayRef gwRef = resolveParentGatewayRef(route, nsName);
                GenericKubernetesResource gateway = null;
                NamespacePolicies gwPolicies = NamespacePolicies.EMPTY;
                if (gwRef != null) {
                    String cacheKey = gwRef.namespace() + "/" + gwRef.name();
                    gateway = gatewayCache.computeIfAbsent(cacheKey, k -> safeGet(GATEWAY, gwRef.namespace(), gwRef.name()));
                    if (!gwRef.namespace().equals(nsName)) {
                        gwPolicies = gatewayNamespacePolicies.computeIfAbsent(gwRef.namespace(), this::loadPolicies);
                    } else {
                        gwPolicies = nsPolicies;
                    }
                }

                List<GenericKubernetesResource> authPolicies = matchPolicies(
                        nsPolicies.authPolicies(), gwPolicies.authPolicies(), targetKind, targetName, gwRef);
                List<GenericKubernetesResource> rateLimitPolicies = matchPolicies(
                        nsPolicies.rateLimitPolicies(), gwPolicies.rateLimitPolicies(), targetKind, targetName, gwRef);
                List<GenericKubernetesResource> tokenRateLimitPolicies = matchPolicies(
                        nsPolicies.tokenRateLimitPolicies(), gwPolicies.tokenRateLimitPolicies(), targetKind, targetName, gwRef);
                List<GenericKubernetesResource> planPolicies = matchPolicies(
                        nsPolicies.planPolicies(), gwPolicies.planPolicies(), targetKind, targetName, gwRef);

                String preferredSlug = product.getMetadata().getAnnotations() != null
                        && !isBlank(product.getMetadata().getAnnotations().get(ANN_SLUG))
                        ? product.getMetadata().getAnnotations().get(ANN_SLUG).trim()
                        : product.getMetadata().getName();

                candidates.add(new DiscoveredCandidate(
                        preferredSlug,
                        product,
                        ns,
                        route,
                        gateway,
                        authPolicies,
                        rateLimitPolicies,
                        tokenRateLimitPolicies,
                        planPolicies
                ));
            }
        }

        // Detect duplicate slugs across namespaces and disambiguate with "{namespace}-{slug}"
        Map<String, Long> slugCounts = new HashMap<>();
        for (DiscoveredCandidate c : candidates) {
            slugCounts.merge(c.preferredSlug().toLowerCase(Locale.ROOT), 1L, Long::sum);
        }

        List<ApiProductDto> result = new ArrayList<>(candidates.size());
        for (DiscoveredCandidate c : candidates) {
            String finalSlug = slugCounts.getOrDefault(c.preferredSlug().toLowerCase(Locale.ROOT), 0L) > 1
                    ? c.namespace().getMetadata().getName() + "-" + c.preferredSlug()
                    : c.preferredSlug();
            result.add(mapper.map(
                    c.product(),
                    c.namespace(),
                    c.route(),
                    c.gateway(),
                    c.authPolicies(),
                    c.rateLimitPolicies(),
                    c.tokenRateLimitPolicies(),
                    c.planPolicies(),
                    finalSlug
            ));
        }

        result.sort(Comparator.comparing(ApiProductDto::name, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(result);
    }

    private List<Namespace> resolveTargetNamespaces() {
        Optional<List<String>> explicit = config.watchNamespaces();
        if (explicit.isPresent() && !explicit.get().isEmpty()) {
            List<Namespace> namespaces = new ArrayList<>();
            for (String raw : explicit.get()) {
                String nsName = raw != null ? raw.trim() : "";
                if (nsName.isEmpty()) {
                    continue;
                }
                Namespace ns = safeGetNamespace(nsName);
                if (ns != null) {
                    namespaces.add(ns);
                } else {
                    Namespace synthetic = new Namespace();
                    synthetic.setMetadata(new io.fabric8.kubernetes.api.model.ObjectMetaBuilder()
                            .withName(nsName)
                            .build());
                    namespaces.add(synthetic);
                }
            }
            return namespaces;
        }

        String selector = config.namespaceSelector();
        Map<String, String> labels = parseLabelSelector(selector);
        try {
            var nsList = labels.isEmpty()
                    ? client.namespaces().list()
                    : client.namespaces().withLabels(labels).list();
            return nsList != null && nsList.getItems() != null ? nsList.getItems() : List.of();
        } catch (KubernetesClientException e) {
            LOG.warnf("Unable to list namespaces with selector '%s' (HTTP %d): %s. "
                            + "Set PORTAL_WATCH_NAMESPACES as a fallback if cluster namespace listing is restricted.",
                    selector, e.getCode(), e.getMessage());
            return List.of();
        }
    }

    private Namespace safeGetNamespace(String nsName) {
        try {
            return client.namespaces().withName(nsName).get();
        } catch (KubernetesClientException e) {
            LOG.debugf("Could not fetch Namespace/%s metadata (HTTP %d); continuing with name only", nsName, e.getCode());
            return null;
        }
    }

    private NamespacePolicies loadPolicies(String namespace) {
        return new NamespacePolicies(
                safeList(AUTH_POLICY, namespace),
                safeList(RATE_LIMIT_POLICY, namespace),
                safeList(TOKEN_RATE_LIMIT_POLICY, namespace),
                safeList(PLAN_POLICY, namespace)
        );
    }

    private List<GenericKubernetesResource> safeList(ResourceDefinitionContext rdc, String namespace) {
        try {
            GenericKubernetesResourceList list = client.genericKubernetesResources(rdc)
                    .inNamespace(namespace)
                    .list();
            return list != null && list.getItems() != null ? list.getItems() : List.of();
        } catch (KubernetesClientException e) {
            if (e.getCode() == 403) {
                LOG.warnf("Access denied listing %s/%s in namespace '%s' (HTTP 403) — verify RoleBinding for portalapi-catalog-reader",
                        rdc.getGroup(), rdc.getPlural(), namespace);
            } else if (e.getCode() == 404) {
                LOG.debugf("CRD %s/%s not found in cluster (HTTP 404)", rdc.getGroup(), rdc.getPlural());
            } else {
                LOG.warnf("Error listing %s/%s in namespace '%s' (HTTP %d): %s",
                        rdc.getGroup(), rdc.getPlural(), namespace, e.getCode(), e.getMessage());
            }
            return List.of();
        }
    }

    private GenericKubernetesResource safeGet(ResourceDefinitionContext rdc, String namespace, String name) {
        if (isBlank(namespace) || isBlank(name)) {
            return null;
        }
        try {
            return client.genericKubernetesResources(rdc)
                    .inNamespace(namespace)
                    .withName(name)
                    .get();
        } catch (KubernetesClientException e) {
            LOG.debugf("Could not fetch %s %s/%s (HTTP %d): %s", rdc.getKind(), namespace, name, e.getCode(), e.getMessage());
            return null;
        }
    }

    private GatewayRef resolveParentGatewayRef(GenericKubernetesResource route, String routeNamespace) {
        if (route == null) {
            return null;
        }
        List<Map<String, Object>> parentRefs = asListOfMaps(getNested(route.getAdditionalProperties(), "spec", "parentRefs"));
        for (Map<String, Object> ref : parentRefs) {
            String kind = asString(ref.get("kind"));
            if (kind == null || "Gateway".equalsIgnoreCase(kind)) {
                String name = asString(ref.get("name"));
                String ns = asString(ref.get("namespace"));
                if (!isBlank(name)) {
                    return new GatewayRef(isBlank(ns) ? routeNamespace : ns, name);
                }
            }
        }
        return null;
    }

    private List<GenericKubernetesResource> matchPolicies(
            List<GenericKubernetesResource> routeNsPolicies,
            List<GenericKubernetesResource> gwNsPolicies,
            String targetKind,
            String targetName,
            GatewayRef gwRef
    ) {
        List<GenericKubernetesResource> matched = new ArrayList<>();
        // Route-level policies take precedence
        for (GenericKubernetesResource p : routeNsPolicies) {
            if (targetsResource(p, targetKind, targetName)) {
                matched.add(p);
            }
        }
        // Append Gateway-inherited policies (common for shared AI/LLM gateways)
        if (gwRef != null) {
            for (GenericKubernetesResource p : gwNsPolicies) {
                if (targetsResource(p, "Gateway", gwRef.name())) {
                    matched.add(p);
                }
            }
        }
        return matched;
    }

    private boolean targetsResource(GenericKubernetesResource policy, String expectedKind, String expectedName) {
        if (isBlank(expectedName)) {
            return false;
        }
        Map<String, Object> ref = asMap(getNested(policy.getAdditionalProperties(), "spec", "targetRef"));
        String kind = asString(ref.get("kind"));
        String name = asString(ref.get("name"));
        return expectedName.equals(name) && (isBlank(expectedKind) || expectedKind.equalsIgnoreCase(kind));
    }

    private Map<String, GenericKubernetesResource> indexByName(List<GenericKubernetesResource> items) {
        Map<String, GenericKubernetesResource> index = new HashMap<>();
        for (GenericKubernetesResource item : items) {
            if (item.getMetadata() != null && item.getMetadata().getName() != null) {
                index.put(item.getMetadata().getName(), item);
            }
        }
        return index;
    }

    private Map<String, String> parseLabelSelector(String selector) {
        Map<String, String> labels = new LinkedHashMap<>();
        if (isBlank(selector)) {
            return labels;
        }
        for (String pair : selector.split(",")) {
            String trimmed = pair.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int eq = trimmed.indexOf('=');
            if (eq > 0) {
                labels.put(trimmed.substring(0, eq).trim(), trimmed.substring(eq + 1).trim());
            }
        }
        return labels;
    }

    private boolean matchesQuery(ApiProductDto api, String q) {
        if (containsIgnoreCase(api.name(), q)
                || containsIgnoreCase(api.slug(), q)
                || containsIgnoreCase(api.description(), q)
                || containsIgnoreCase(api.department(), q)
                || containsIgnoreCase(api.category(), q)) {
            return true;
        }
        if (api.model() != null && containsIgnoreCase(api.model().modelId(), q)) {
            return true;
        }
        for (String tag : api.tags()) {
            if (containsIgnoreCase(tag, q)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsIgnoreCase(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record GatewayRef(String namespace, String name) {
    }

    private record NamespacePolicies(
            List<GenericKubernetesResource> authPolicies,
            List<GenericKubernetesResource> rateLimitPolicies,
            List<GenericKubernetesResource> tokenRateLimitPolicies,
            List<GenericKubernetesResource> planPolicies
    ) {
        static final NamespacePolicies EMPTY = new NamespacePolicies(List.of(), List.of(), List.of(), List.of());
    }

    private record DiscoveredCandidate(
            String preferredSlug,
            GenericKubernetesResource product,
            Namespace namespace,
            GenericKubernetesResource route,
            GenericKubernetesResource gateway,
            List<GenericKubernetesResource> authPolicies,
            List<GenericKubernetesResource> rateLimitPolicies,
            List<GenericKubernetesResource> tokenRateLimitPolicies,
            List<GenericKubernetesResource> planPolicies
    ) {
    }
}
