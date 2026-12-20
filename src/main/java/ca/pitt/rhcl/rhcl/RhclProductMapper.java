package ca.pitt.rhcl.rhcl;

import ca.pitt.rhcl.model.ApiEndpoint;
import ca.pitt.rhcl.model.ApiProductDto;
import ca.pitt.rhcl.model.ApiTier;
import ca.pitt.rhcl.model.ModelMetadata;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.Namespace;
import jakarta.enterprise.context.ApplicationScoped;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static ca.pitt.rhcl.rhcl.RhclResourceDefinitions.*;

/**
 * Maps an RHCL 1.5 APIProduct and its correlated Gateway API / Kuadrant policies
 * into the catalog DTO shape expected by Drupal's rhcl_portal module.
 */
@ApplicationScoped
public class RhclProductMapper {

    private static final Pattern SCOPE_PATTERN = Pattern.compile("['\"]([a-zA-Z0-9._-]+:[a-zA-Z0-9._:-]+)['\"]");
    private static final Pattern PLAN_PREDICATE_PATTERN = Pattern.compile(
            "(?:api_plan|plan|groups|plan-id)[^=]*==\\s*['\"]([a-zA-Z0-9_-]+)['\"]");
    private static final Pattern SERVING_MODEL_PATTERN = Pattern.compile(
            "(?i)\\bserving\\s+([a-zA-Z0-9][a-zA-Z0-9._/-]{1,80})");

    private static final Set<String> HEALTH_PATHS = Set.of("/health", "/healthz", "/ready", "/readyz", "/live", "/livez");

    public boolean isPublishable(GenericKubernetesResource apiProduct) {
        if (apiProduct == null) {
            return false;
        }
        Map<String, String> labels = apiProduct.getMetadata() != null && apiProduct.getMetadata().getLabels() != null
                ? apiProduct.getMetadata().getLabels()
                : Map.of();
        if ("false".equalsIgnoreCase(labels.get(LABEL_EXTERNAL_CATALOG))) {
            return false;
        }
        String publishStatus = asString(getNested(apiProduct.getAdditionalProperties(), "spec", "publishStatus"));
        return "Published".equalsIgnoreCase(publishStatus);
    }

    public ApiProductDto map(
            GenericKubernetesResource apiProduct,
            Namespace namespace,
            GenericKubernetesResource route,
            GenericKubernetesResource gateway,
            List<GenericKubernetesResource> authPolicies,
            List<GenericKubernetesResource> rateLimitPolicies,
            List<GenericKubernetesResource> tokenRateLimitPolicies,
            List<GenericKubernetesResource> planPolicies,
            String slugOverride
    ) {
        Map<String, Object> props = apiProduct.getAdditionalProperties();
        Map<String, Object> spec = asMap(props.get("spec"));
        Map<String, Object> status = asMap(props.get("status"));

        String crdName = apiProduct.getMetadata().getName();
        String nsName = apiProduct.getMetadata().getNamespace();
        Map<String, String> prodAnn = safeMap(apiProduct.getMetadata().getAnnotations());
        Map<String, String> nsAnn = namespace != null && namespace.getMetadata() != null
                ? safeMap(namespace.getMetadata().getAnnotations())
                : Map.of();

        String slug = slugOverride != null && !slugOverride.isBlank()
                ? slugOverride
                : firstNonBlank(prodAnn.get(ANN_SLUG), crdName);

        String displayName = firstNonBlank(asString(spec.get("displayName")), crdName);
        String version = firstNonBlank(asString(spec.get("version")), "v1");
        String description = firstNonBlank(asString(spec.get("description")), "");
        String summary = buildSummary(description, displayName);
        List<String> tags = asStringList(spec.get("tags"));

        String rawApproval = firstNonBlank(asString(spec.get("approvalMode")), "manual");
        String approvalMode = "automatic".equalsIgnoreCase(rawApproval) ? "Automatic" : "Manual";

        String targetKind = asString(getNested(spec, "targetRef", "kind"));
        String protocol = detectProtocol(prodAnn, targetKind, tags, description, tokenRateLimitPolicies);

        String gatewayUrl = buildGatewayUrl(route, gateway, protocol);

        AuthInfo auth = extractAuthInfo(status, authPolicies);

        Map<String, Object> contactMap = asMap(spec.get("contact"));
        Map<String, Object> docsMap = asMap(spec.get("documentation"));

        String department = firstNonBlank(
                asString(contactMap.get("team")),
                prodAnn.get(ANN_DEPARTMENT),
                nsAnn.get(ANN_DEPARTMENT),
                nsName
        );
        String contact = firstNonBlank(
                asString(contactMap.get("email")),
                prodAnn.get(ANN_CONTACT),
                nsAnn.get(ANN_CONTACT),
                ""
        );
        String category = firstNonBlank(
                prodAnn.get(ANN_CATEGORY),
                defaultCategoryForProtocol(protocol)
        );
        String lifecycle = firstNonBlank(prodAnn.get(ANN_LIFECYCLE), "GA");
        String sla = firstNonBlank(prodAnn.get(ANN_SLA), "");
        String openapiUrl = firstNonBlank(asString(docsMap.get("openAPISpecURL")), "");
        String docsUrl = firstNonBlank(asString(docsMap.get("docsURL")), "");
        String gitRepo = firstNonBlank(asString(docsMap.get("gitRepository")), "");
        String updated = extractUpdatedDate(apiProduct, status);

        List<ApiTier> tiers = extractTiers(status, rateLimitPolicies, tokenRateLimitPolicies, planPolicies, approvalMode);
        ModelMetadata modelMetadata = "LLM".equals(protocol)
                ? extractModelMetadata(prodAnn, crdName, description, gatewayUrl)
                : null;
        List<ApiEndpoint> endpoints = extractEndpoints(protocol, route, auth.scopes());

        return new ApiProductDto(
                slug,
                displayName,
                version,
                lifecycle,
                protocol,
                category,
                department,
                summary,
                description,
                auth.authType(),
                auth.authLabel(),
                auth.authDetail(),
                auth.authHeader(),
                approvalMode,
                nsName,
                crdName,
                gatewayUrl,
                auth.tokenUrl(),
                auth.issuerUrl(),
                openapiUrl,
                docsUrl,
                gitRepo,
                auth.scopes(),
                sla,
                contact,
                updated,
                tags,
                tiers,
                endpoints,
                modelMetadata
        );
    }

    private String detectProtocol(
            Map<String, String> annotations,
            String targetKind,
            List<String> tags,
            String description,
            List<GenericKubernetesResource> tokenRateLimitPolicies
    ) {
        String explicit = annotations.get(ANN_PROTOCOL);
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim();
        }
        if ("GRPCRoute".equalsIgnoreCase(targetKind)) {
            return "gRPC";
        }
        if (tokenRateLimitPolicies != null && !tokenRateLimitPolicies.isEmpty()) {
            return "LLM";
        }
        Set<String> lowerTags = new LinkedHashSet<>();
        for (String t : tags) {
            lowerTags.add(t.toLowerCase(Locale.ROOT));
        }
        if (lowerTags.contains("llm") || lowerTags.contains("vllm") || lowerTags.contains("ai-model")) {
            return "LLM";
        }
        String lowerDesc = description.toLowerCase(Locale.ROOT);
        if (lowerDesc.contains("vllm") || lowerDesc.contains("openai-compatible")) {
            return "LLM";
        }
        if (lowerTags.contains("mcp")) {
            return "MCP";
        }
        return "REST";
    }

    private String defaultCategoryForProtocol(String protocol) {
        return switch (protocol) {
            case "LLM" -> "AI / LLM Models";
            case "MCP" -> "AI / MCP Gateway";
            case "gRPC" -> "gRPC Services";
            default -> "General APIs";
        };
    }

    private String buildGatewayUrl(GenericKubernetesResource route, GenericKubernetesResource gateway, String protocol) {
        if (route == null) {
            return "";
        }
        Map<String, Object> routeSpec = asMap(route.getAdditionalProperties().get("spec"));
        Map<String, Object> routeStatus = asMap(route.getAdditionalProperties().get("status"));

        List<String> hostnames = asStringList(routeSpec.get("hostnames"));
        String hostname = !hostnames.isEmpty() ? hostnames.getFirst() : extractGatewayHostname(gateway);
        if (hostname == null || hostname.isBlank()) {
            return "";
        }

        boolean tls = isTlsRoute(routeStatus, gateway);
        String scheme;
        if ("gRPC".equals(protocol)) {
            scheme = tls ? "grpcs" : "grpc";
        } else {
            scheme = tls ? "https" : "http";
        }

        String path = extractPrimaryPath(routeSpec);
        if ("gRPC".equals(protocol)) {
            return scheme + "://" + hostname + (tls ? ":443" : "") + path;
        }
        return scheme + "://" + hostname + path;
    }

    private String extractGatewayHostname(GenericKubernetesResource gateway) {
        if (gateway == null) {
            return "";
        }
        List<Map<String, Object>> listeners = asListOfMaps(getNested(gateway.getAdditionalProperties(), "spec", "listeners"));
        for (Map<String, Object> listener : listeners) {
            String host = asString(listener.get("hostname"));
            if (host != null && !host.isBlank() && !host.startsWith("*")) {
                return host;
            }
        }
        return "";
    }

    private boolean isTlsRoute(Map<String, Object> routeStatus, GenericKubernetesResource gateway) {
        List<Map<String, Object>> parents = asListOfMaps(routeStatus.get("parents"));
        for (Map<String, Object> parent : parents) {
            List<Map<String, Object>> conditions = asListOfMaps(parent.get("conditions"));
            for (Map<String, Object> cond : conditions) {
                if ("kuadrant.io/TLSPolicyAffected".equals(asString(cond.get("type")))
                        && "True".equalsIgnoreCase(asString(cond.get("status")))) {
                    return true;
                }
            }
        }
        if (gateway != null) {
            List<Map<String, Object>> listeners = asListOfMaps(getNested(gateway.getAdditionalProperties(), "spec", "listeners"));
            boolean anyHttps = listeners.stream()
                    .map(l -> asString(l.get("protocol")))
                    .filter(Objects::nonNull)
                    .anyMatch(p -> "HTTPS".equalsIgnoreCase(p) || "TLS".equalsIgnoreCase(p));
            if (anyHttps) {
                return true;
            }
            if (!listeners.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private String extractPrimaryPath(Map<String, Object> routeSpec) {
        List<Map<String, Object>> rules = asListOfMaps(routeSpec.get("rules"));
        String fallbackPath = "";
        for (Map<String, Object> rule : rules) {
            List<Map<String, Object>> matches = asListOfMaps(rule.get("matches"));
            for (Map<String, Object> match : matches) {
                String path = asString(getNested(match, "path", "value"));
                if (path == null || path.isBlank()) {
                    continue;
                }
                if (fallbackPath.isBlank()) {
                    fallbackPath = path;
                }
                if (!HEALTH_PATHS.contains(path.toLowerCase(Locale.ROOT))) {
                    return "/".equals(path) ? "" : path;
                }
            }
        }
        return "/".equals(fallbackPath) ? "" : fallbackPath;
    }

    private AuthInfo extractAuthInfo(Map<String, Object> status, List<GenericKubernetesResource> authPolicies) {
        Map<String, Object> authRules = asMap(getNested(status, "discoveredAuthScheme", "authentication"));
        if (authRules.isEmpty() && authPolicies != null) {
            for (GenericKubernetesResource ap : authPolicies) {
                Map<String, Object> candidate = asMap(getNested(ap.getAdditionalProperties(), "spec", "rules", "authentication"));
                if (!candidate.isEmpty()) {
                    authRules = candidate;
                    break;
                }
            }
        }

        Set<String> scopes = new LinkedHashSet<>();
        if (authPolicies != null) {
            for (GenericKubernetesResource ap : authPolicies) {
                Map<String, Object> authorization = asMap(getNested(ap.getAdditionalProperties(), "spec", "rules", "authorization"));
                extractScopesFromObject(authorization, scopes);
            }
        }

        // Check for JWT / OIDC first (Model A)
        for (Object value : authRules.values()) {
            Map<String, Object> rule = asMap(value);
            Map<String, Object> jwt = asMap(rule.get("jwt"));
            if (!jwt.isEmpty()) {
                String issuerUrl = firstNonBlank(asString(jwt.get("issuerUrl")), "");
                String tokenUrl = issuerUrl.isBlank()
                        ? ""
                        : issuerUrl.replaceAll("/+$", "") + "/protocol/openid-connect/token";
                return new AuthInfo(
                        "oauth2",
                        "OAuth 2.0 / JWT",
                        "Bearer JWT validated against " + (issuerUrl.isBlank() ? "configured OIDC issuer" : issuerUrl) + " by RHCL AuthPolicy.",
                        "Authorization: Bearer <token>",
                        issuerUrl,
                        tokenUrl,
                        List.copyOf(scopes)
                );
            }
        }

        // Check for API Key (Model B)
        for (Object value : authRules.values()) {
            Map<String, Object> rule = asMap(value);
            if (rule.containsKey("apiKey")) {
                Map<String, Object> creds = asMap(rule.get("credentials"));
                String authHeader = resolveApiKeyHeader(creds);
                return new AuthInfo(
                        "apikey",
                        "API Key",
                        "RHCL devportal.kuadrant.io APIKey (" + authHeader + ").",
                        authHeader,
                        "",
                        "",
                        List.copyOf(scopes)
                );
            }
        }

        return new AuthInfo(
                "none",
                "Public",
                "No authentication policy discovered on route.",
                "",
                "",
                "",
                List.copyOf(scopes)
        );
    }

    private String resolveApiKeyHeader(Map<String, Object> credentials) {
        Map<String, Object> authHeader = asMap(credentials.get("authorizationHeader"));
        if (!authHeader.isEmpty()) {
            String prefix = firstNonBlank(asString(authHeader.get("prefix")), "APIKEY");
            return "Authorization: " + prefix + " <api-key>";
        }
        Map<String, Object> customHeader = asMap(credentials.get("customHeader"));
        if (!customHeader.isEmpty()) {
            String name = firstNonBlank(asString(customHeader.get("name")), "X-API-Key");
            return name + ": <api-key>";
        }
        return "Authorization: APIKEY <api-key>";
    }

    private void extractScopesFromObject(Object node, Set<String> scopes) {
        if (node instanceof String s) {
            Matcher m = SCOPE_PATTERN.matcher(s);
            while (m.find()) {
                scopes.add(m.group(1));
            }
        } else if (node instanceof Map<?, ?> map) {
            for (Object v : map.values()) {
                extractScopesFromObject(v, scopes);
            }
        } else if (node instanceof List<?> list) {
            for (Object item : list) {
                extractScopesFromObject(item, scopes);
            }
        }
    }

    private List<ApiTier> extractTiers(
            Map<String, Object> status,
            List<GenericKubernetesResource> rateLimitPolicies,
            List<GenericKubernetesResource> tokenRateLimitPolicies,
            List<GenericKubernetesResource> planPolicies,
            String defaultApprovalMode
    ) {
        Map<String, TierAccumulator> tiersByCode = new LinkedHashMap<>();

        // 1. Discovered plans from APIProduct.status.discoveredPlans
        List<Map<String, Object>> discoveredPlans = asListOfMaps(status.get("discoveredPlans"));
        for (Map<String, Object> plan : discoveredPlans) {
            String code = normalizeTierCode(asString(plan.get("tier")));
            if (code == null) {
                continue;
            }
            TierAccumulator acc = tiersByCode.computeIfAbsent(code, TierAccumulator::new);
            String rate = formatPlanLimits(asMap(plan.get("limits")));
            if (rate != null) {
                acc.requestRate = rate;
            }
        }

        // 2. PlanPolicy.spec.plans fallback (if status.discoveredPlans is empty)
        if (tiersByCode.isEmpty() && planPolicies != null) {
            for (GenericKubernetesResource pp : planPolicies) {
                List<Map<String, Object>> plans = asListOfMaps(getNested(pp.getAdditionalProperties(), "spec", "plans"));
                for (Map<String, Object> plan : plans) {
                    String code = normalizeTierCode(asString(plan.get("tier")));
                    if (code == null) {
                        continue;
                    }
                    TierAccumulator acc = tiersByCode.computeIfAbsent(code, TierAccumulator::new);
                    String rate = formatPlanLimits(asMap(plan.get("limits")));
                    if (rate != null) {
                        acc.requestRate = rate;
                    }
                }
            }
        }

        // 3. RateLimitPolicy.spec.limits
        if (rateLimitPolicies != null) {
            for (GenericKubernetesResource rlp : rateLimitPolicies) {
                Map<String, Object> limits = asMap(getNested(rlp.getAdditionalProperties(), "spec", "limits"));
                for (Map.Entry<String, Object> entry : limits.entrySet()) {
                    Map<String, Object> limitDef = asMap(entry.getValue());
                    String code = inferTierCode(entry.getKey(), limitDef);
                    if (code == null) {
                        continue;
                    }
                    TierAccumulator acc = tiersByCode.computeIfAbsent(code, TierAccumulator::new);
                    String formatted = formatKuadrantRates(asListOfMaps(limitDef.get("rates")), "req");
                    if (formatted != null && acc.requestRate == null) {
                        acc.requestRate = formatted;
                    }
                }
            }
        }

        // 4. TokenRateLimitPolicy.spec.limits (LLM token quotas)
        if (tokenRateLimitPolicies != null) {
            for (GenericKubernetesResource trlp : tokenRateLimitPolicies) {
                Map<String, Object> limits = asMap(getNested(trlp.getAdditionalProperties(), "spec", "limits"));
                for (Map.Entry<String, Object> entry : limits.entrySet()) {
                    Map<String, Object> limitDef = asMap(entry.getValue());
                    String code = inferTierCode(entry.getKey(), limitDef);
                    if (code == null) {
                        continue;
                    }
                    TierAccumulator acc = tiersByCode.computeIfAbsent(code, TierAccumulator::new);
                    String formatted = formatKuadrantRates(asListOfMaps(limitDef.get("rates")), "tokens");
                    if (formatted != null) {
                        acc.tokenRate = formatted;
                    }
                }
            }
        }

        // Sort tiers sensibly (free/bronze -> silver/pro -> gold/enterprise -> alphabetical)
        List<TierAccumulator> sorted = new ArrayList<>(tiersByCode.values());
        sorted.sort(Comparator.comparingInt(t -> tierOrder(t.code)));

        List<ApiTier> result = new ArrayList<>();
        for (TierAccumulator acc : sorted) {
            String displayRate;
            String limitUnit;
            if (acc.requestRate != null && acc.tokenRate != null) {
                displayRate = acc.requestRate + " · " + acc.tokenRate;
                limitUnit = "requests+tokens";
            } else if (acc.tokenRate != null) {
                displayRate = acc.tokenRate;
                limitUnit = "tokens";
            } else if (acc.requestRate != null) {
                displayRate = acc.requestRate;
                limitUnit = "requests";
            } else {
                displayRate = "Standard quota";
                limitUnit = "requests";
            }

            String approvalLabel = "Automatic".equalsIgnoreCase(defaultApprovalMode)
                    ? "Automatic"
                    : "Manual Review";

            result.add(new ApiTier(
                    capitalize(acc.code),
                    acc.code,
                    displayRate,
                    acc.tokenRate,
                    limitUnit,
                    defaultApprovalMode,
                    approvalLabel,
                    ""
            ));
        }

        return result;
    }

    private String inferTierCode(String limitKey, Map<String, Object> limitDef) {
        List<Map<String, Object>> when = asListOfMaps(limitDef.get("when"));
        for (Map<String, Object> cond : when) {
            String pred = asString(cond.get("predicate"));
            if (pred != null) {
                Matcher m = PLAN_PREDICATE_PATTERN.matcher(pred);
                if (m.find()) {
                    return normalizeTierCode(m.group(1));
                }
            }
        }
        return normalizeTierCode(limitKey);
    }

    private String normalizeTierCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cleaned = raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("-(users|tier|default|plan|limit)$", "");
        return cleaned.isBlank() ? null : cleaned;
    }

    private int tierOrder(String code) {
        return switch (code) {
            case "free" -> 1;
            case "bronze" -> 2;
            case "starter" -> 3;
            case "silver" -> 4;
            case "pro" -> 5;
            case "gold" -> 6;
            case "enterprise" -> 7;
            default -> 50;
        };
    }

    private String formatPlanLimits(Map<String, Object> limits) {
        if (limits.isEmpty()) {
            return null;
        }
        if (limits.containsKey("daily")) {
            return formatNumber(asLong(limits.get("daily"))) + " req / day";
        }
        if (limits.containsKey("weekly")) {
            return formatNumber(asLong(limits.get("weekly"))) + " req / week";
        }
        if (limits.containsKey("monthly")) {
            return formatNumber(asLong(limits.get("monthly"))) + " req / month";
        }
        if (limits.containsKey("yearly")) {
            return formatNumber(asLong(limits.get("yearly"))) + " req / year";
        }
        List<Map<String, Object>> custom = asListOfMaps(limits.get("custom"));
        return formatKuadrantRates(custom, "req");
    }

    private String formatKuadrantRates(List<Map<String, Object>> rates, String unit) {
        if (rates.isEmpty()) {
            return null;
        }
        Map<String, Object> first = rates.getFirst();
        Long limit = asLong(first.get("limit"));
        String window = asString(first.get("window"));
        if (limit == null) {
            return null;
        }
        String humanWindow = humanizeWindow(window);
        return formatNumber(limit) + " " + unit + " / " + humanWindow;
    }

    private String humanizeWindow(String window) {
        if (window == null || window.isBlank()) {
            return "window";
        }
        return switch (window.trim().toLowerCase(Locale.ROOT)) {
            case "1s" -> "sec";
            case "1m", "60s" -> "min";
            case "1h", "60m" -> "hr";
            case "24h", "1d" -> "day";
            default -> window.trim();
        };
    }

    private ModelMetadata extractModelMetadata(
            Map<String, String> annotations,
            String crdName,
            String description,
            String gatewayUrl
    ) {
        String modelId = annotations.get(ANN_MODEL_ID);
        if (modelId == null || modelId.isBlank()) {
            Matcher m = SERVING_MODEL_PATTERN.matcher(description);
            if (m.find()) {
                modelId = m.group(1).replaceAll("[.,;:]+$", "");
            } else {
                modelId = crdName;
            }
        }

        String contextWindow = annotations.get(ANN_CONTEXT_WINDOW);

        List<String> capabilities = new ArrayList<>();
        String rawCaps = annotations.get(ANN_CAPABILITIES);
        if (rawCaps != null && !rawCaps.isBlank()) {
            for (String part : rawCaps.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    capabilities.add(trimmed);
                }
            }
        } else {
            capabilities.add("chat");
            capabilities.add("completions");
            capabilities.add("streaming");
            if (description.toLowerCase(Locale.ROOT).contains("tool calling")
                    || description.toLowerCase(Locale.ROOT).contains("tool-calling")) {
                capabilities.add("tool-calling");
            }
        }

        return new ModelMetadata(
                modelId,
                gatewayUrl,
                contextWindow,
                List.copyOf(capabilities)
        );
    }

    private List<ApiEndpoint> extractEndpoints(String protocol, GenericKubernetesResource route, List<String> scopes) {
        String defaultScope = scopes != null && !scopes.isEmpty() ? scopes.getFirst() : "";
        if ("LLM".equals(protocol)) {
            return List.of(
                    new ApiEndpoint("POST", "/chat/completions", "OpenAI-compatible chat completion inference endpoint (supports streaming).", defaultScope),
                    new ApiEndpoint("POST", "/completions", "Text completion inference endpoint.", defaultScope),
                    new ApiEndpoint("GET", "/models", "List available served model identifiers.", defaultScope)
            );
        }
        if (route == null) {
            return List.of();
        }
        List<ApiEndpoint> endpoints = new ArrayList<>();
        List<Map<String, Object>> rules = asListOfMaps(getNested(route.getAdditionalProperties(), "spec", "rules"));
        for (Map<String, Object> rule : rules) {
            List<Map<String, Object>> matches = asListOfMaps(rule.get("matches"));
            for (Map<String, Object> match : matches) {
                String path = asString(getNested(match, "path", "value"));
                if (path == null || path.isBlank() || HEALTH_PATHS.contains(path.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                String method = firstNonBlank(asString(match.get("method")), "ANY");
                endpoints.add(new ApiEndpoint(method, path, "Route exposed via " + route.getMetadata().getName(), defaultScope));
            }
        }
        return endpoints;
    }

    private String extractUpdatedDate(GenericKubernetesResource apiProduct, Map<String, Object> status) {
        String latest = "";
        List<Map<String, Object>> conditions = asListOfMaps(status.get("conditions"));
        for (Map<String, Object> cond : conditions) {
            String ts = asString(cond.get("lastTransitionTime"));
            if (ts != null && ts.compareTo(latest) > 0) {
                latest = ts;
            }
        }
        if (latest.isBlank() && apiProduct.getMetadata().getCreationTimestamp() != null) {
            latest = apiProduct.getMetadata().getCreationTimestamp();
        }
        return latest.length() >= 10 ? latest.substring(0, 10) : latest;
    }

    private String buildSummary(String description, String fallback) {
        if (description == null || description.isBlank()) {
            return fallback;
        }
        String singleLine = description.replaceAll("\\s+", " ").trim();
        if (singleLine.length() <= 180) {
            return singleLine;
        }
        return singleLine.substring(0, 177) + "...";
    }

    private String formatNumber(Long value) {
        if (value == null) {
            return "0";
        }
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }

    private String capitalize(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    private String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    private Map<String, String> safeMap(Map<String, String> map) {
        return map != null ? map : Map.of();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return Map.of();
    }

    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> asListOfMaps(Object value) {
        if (value instanceof List<?> list) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    out.add((Map<String, Object>) map);
                }
            }
            return out;
        }
        return List.of();
    }

    public static List<String> asStringList(Object value) {
        if (value instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object item : list) {
                if (item != null) {
                    String s = item.toString().trim();
                    if (!s.isEmpty()) {
                        out.add(s);
                    }
                }
            }
            return out;
        }
        return List.of();
    }

    public static Object getNested(Map<String, Object> map, String... keys) {
        Object current = map;
        for (String key : keys) {
            if (current instanceof Map<?, ?> m) {
                current = m.get(key);
            } else {
                return null;
            }
        }
        return current;
    }

    public static String asString(Object value) {
        return value != null ? value.toString() : null;
    }

    public static Long asLong(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private record AuthInfo(
            String authType,
            String authLabel,
            String authDetail,
            String authHeader,
            String issuerUrl,
            String tokenUrl,
            List<String> scopes
    ) {
    }

    private static final class TierAccumulator {
        final String code;
        String requestRate;
        String tokenRate;

        TierAccumulator(String code) {
            this.code = code;
        }
    }
}
