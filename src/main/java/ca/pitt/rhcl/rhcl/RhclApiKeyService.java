package ca.pitt.rhcl.rhcl;

import ca.pitt.rhcl.config.PortalConfig;
import ca.pitt.rhcl.model.ApiProductDto;
import ca.pitt.rhcl.model.ApiSubscriptionDto;
import ca.pitt.rhcl.model.ApiTier;
import ca.pitt.rhcl.model.CreateSubscriptionRequest;
import ca.pitt.rhcl.model.DeveloperApplicationDto;
import ca.pitt.rhcl.model.ProvisionedCredentialDto;
import ca.pitt.rhcl.security.AuditLogger;
import ca.pitt.rhcl.security.PortalIdentity;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.GenericKubernetesResourceList;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.openshift.client.OpenShiftClient;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static ca.pitt.rhcl.rhcl.RhclProductMapper.asListOfMaps;
import static ca.pitt.rhcl.rhcl.RhclProductMapper.asMap;
import static ca.pitt.rhcl.rhcl.RhclProductMapper.asString;
import static ca.pitt.rhcl.rhcl.RhclProductMapper.getNested;
import static ca.pitt.rhcl.rhcl.RhclResourceDefinitions.*;

/**
 * Manages developer APIKey subscriptions (devportal.kuadrant.io/v1alpha1) and their
 * consumer-namespace Secrets in OpenShift with strict per-org/user tenancy checks.
 */
@ApplicationScoped
public class RhclApiKeyService {

    private static final Logger LOG = Logger.getLogger(RhclApiKeyService.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final OpenShiftClient client;
    private final PortalConfig config;
    private final RhclCatalogService catalogService;
    private final AuditLogger auditLogger;

    @Inject
    public RhclApiKeyService(
            OpenShiftClient client,
            PortalConfig config,
            RhclCatalogService catalogService,
            AuditLogger auditLogger
    ) {
        this.client = client;
        this.config = config;
        this.catalogService = catalogService;
        this.auditLogger = auditLogger;
    }

    public List<DeveloperApplicationDto> listApplications(PortalIdentity identity) {
        List<GenericKubernetesResource> keys = listKeysForOrg(identity);
        if (keys.isEmpty()) {
            return List.of();
        }
        Map<String, ApiProductDto> apisBySlug = indexApisBySlug();
        return groupIntoApplications(keys, apisBySlug);
    }

    public DeveloperApplicationDto getApplication(PortalIdentity identity, String appId) {
        String cleanAppId = PortalIdentity.toK8sLabelValue(appId);
        List<GenericKubernetesResource> keys = listKeysForOrgAndApp(identity, cleanAppId);
        if (keys.isEmpty()) {
            throw new NotFoundException("Application not found: " + appId);
        }
        Map<String, ApiProductDto> apisBySlug = indexApisBySlug();
        return groupIntoApplications(keys, apisBySlug).getFirst();
    }

    public ProvisionedCredentialDto createSubscription(
            PortalIdentity identity,
            String pathAppId,
            CreateSubscriptionRequest request
    ) {
        String email = identity.requireValidEmail();

        ApiProductDto api = catalogService.findBySlug(request.apiSlug(), false)
                .orElseThrow(() -> new NotFoundException("API product not found: " + request.apiSlug()));

        if (!"apikey".equalsIgnoreCase(api.authType())) {
            throw new ClientErrorException(
                    "API '" + api.slug() + "' uses auth type '" + api.authType()
                            + "'. APIKey provisioning only applies to APIKey-authenticated products (OAuth 2.0 client provisioning is planned in Slice 3).",
                    Response.Status.BAD_REQUEST
            );
        }

        String requestedTier = request.tier().trim().toLowerCase(Locale.ROOT);
        validateTier(api, requestedTier);

        String effectiveAppId = resolveAppId(pathAppId, request.appId(), request.appName());
        String effectiveAppName = firstNonBlank(request.appName(), effectiveAppId);
        String effectiveDescription = firstNonBlank(request.appDescription(), request.useCase(), "");
        String effectiveEnv = normalizeEnvironment(request.environment());
        String useCase = firstNonBlank(request.useCase(), request.appDescription(), "Developer Portal API subscription for " + effectiveAppName);

        // Prevent duplicate active subscriptions for the same (org, app, apiSlug)
        List<GenericKubernetesResource> existing = listKeysForOrgAndApp(identity, effectiveAppId);
        for (GenericKubernetesResource k : existing) {
            String existingSlug = labelOf(k, LABEL_API_SLUG);
            if (api.slug().equalsIgnoreCase(existingSlug)) {
                throw new ClientErrorException(
                        "Application '" + effectiveAppId + "' already has an active or pending subscription to '" + api.slug() + "'.",
                        Response.Status.CONFLICT
                );
            }
        }

        String consumerNs = config.consumerNamespace();
        String keyCrName = buildKeyResourceName(effectiveAppId, api.slug());
        String secretName = keyCrName + "-secret";
        String rawApiKey = generateApiKey();
        String keyPreview = maskApiKey(rawApiKey);

        Map<String, String> labels = new LinkedHashMap<>();
        labels.put(LABEL_MANAGED_BY, MANAGED_BY_VALUE);
        labels.put(LABEL_ORG_ID, identity.orgLabelValue());
        labels.put(LABEL_APP_ID, effectiveAppId);
        labels.put(LABEL_API_SLUG, PortalIdentity.toK8sLabelValue(api.slug()));
        labels.put(LABEL_TIER, PortalIdentity.toK8sLabelValue(requestedTier));

        Map<String, String> annotations = new LinkedHashMap<>();
        annotations.put(ANN_OWNER_SUB, identity.userSub());
        annotations.put(ANN_OWNER_EMAIL, email);
        annotations.put(ANN_APP_NAME, effectiveAppName);
        annotations.put(ANN_APP_DESCRIPTION, effectiveDescription);
        annotations.put(ANN_ENVIRONMENT, effectiveEnv);
        annotations.put(ANN_KEY_PREVIEW, keyPreview);

        // 1. Create consumer Secret FIRST (required by RHCL APIKey CRD spec.secretRef)
        Secret consumerSecret = new SecretBuilder()
                .withNewMetadata()
                .withName(secretName)
                .withNamespace(consumerNs)
                .withLabels(labels)
                .withAnnotations(Map.of(
                        ANN_OWNER_SUB, identity.userSub(),
                        ANN_KEY_PREVIEW, keyPreview
                ))
                .endMetadata()
                .withType("Opaque")
                .addToStringData("api_key", rawApiKey)
                .build();

        client.secrets().inNamespace(consumerNs).resource(consumerSecret).create();

        // 2. Create RHCL APIKey CR referencing consumer Secret and target APIProduct
        GenericKubernetesResource apiKeyCr = new GenericKubernetesResource();
        apiKeyCr.setApiVersion("devportal.kuadrant.io/v1alpha1");
        apiKeyCr.setKind("APIKey");
        apiKeyCr.setMetadata(new ObjectMetaBuilder()
                .withName(keyCrName)
                .withNamespace(consumerNs)
                .withLabels(labels)
                .withAnnotations(annotations)
                .build());

        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("apiProductRef", Map.of(
                "name", api.crdName(),
                "namespace", api.namespace()
        ));
        spec.put("planTier", requestedTier);
        spec.put("requestedBy", Map.of(
                "userId", identity.userSub(),
                "email", email
        ));
        spec.put("secretRef", Map.of("name", secretName));
        spec.put("useCase", useCase);
        apiKeyCr.setAdditionalProperty("spec", spec);

        GenericKubernetesResource created;
        try {
            created = client.genericKubernetesResources(API_KEY)
                    .inNamespace(consumerNs)
                    .resource(apiKeyCr)
                    .create();
        } catch (RuntimeException e) {
            // Best-effort cleanup of consumer Secret if APIKey CR creation fails
            safeDeleteSecret(consumerNs, secretName);
            auditLogger.record("SUBSCRIPTION_CREATED", identity, effectiveAppId, api.slug(), consumerNs + "/" + keyCrName, "FAILED");
            throw e;
        }

        // For automatic-approval products, briefly check if RHCL controller already reconciled Approved=True
        if ("Automatic".equalsIgnoreCase(api.approvalMode()) && config.apikeyReconcileWaitMs() > 0) {
            created = pollForInitialApproval(consumerNs, keyCrName, created, config.apikeyReconcileWaitMs());
        }

        ApprovalState state = resolveApprovalState(created);
        auditLogger.record("SUBSCRIPTION_CREATED", identity, effectiveAppId, api.slug(), consumerNs + "/" + keyCrName, state.status());

        String notice = "Approved".equals(state.status())
                ? "Save this API key now — it will not be shown again."
                : "Save this API key now — it will not be shown again. Access is currently pending API owner approval and will activate automatically once approved.";

        return new ProvisionedCredentialDto(
                keyCrName,
                effectiveAppId,
                effectiveAppName,
                api.slug(),
                requestedTier,
                "apikey",
                api.authHeader(),
                api.gatewayUrl(),
                null,
                api.scopes(),
                keyPreview,
                null,
                rawApiKey,
                keyPreview,
                state.status(),
                api.approvalMode(),
                notice
        );
    }

    public ProvisionedCredentialDto rotateSubscriptionSecret(
            PortalIdentity identity,
            String appId,
            String subscriptionId
    ) {
        String consumerNs = config.consumerNamespace();
        GenericKubernetesResource apiKeyCr = loadAndAuthorizeKey(identity, appId, subscriptionId);

        String secretName = asString(getNested(apiKeyCr.getAdditionalProperties(), "spec", "secretRef", "name"));
        if (secretName == null || secretName.isBlank()) {
            throw new IllegalStateException("APIKey '" + subscriptionId + "' is missing spec.secretRef.name");
        }

        String newRawKey = generateApiKey();
        String newPreview = maskApiKey(newRawKey);
        String rotatedAt = Instant.now().toString();

        // Update Secret with new api_key value
        Secret existingSecret = client.secrets().inNamespace(consumerNs).withName(secretName).get();
        if (existingSecret == null) {
            throw new NotFoundException("Backing secret not found for subscription: " + subscriptionId);
        }
        Map<String, String> secretAnn = existingSecret.getMetadata().getAnnotations() != null
                ? new LinkedHashMap<>(existingSecret.getMetadata().getAnnotations())
                : new LinkedHashMap<>();
        secretAnn.put(ANN_KEY_PREVIEW, newPreview);
        secretAnn.put(ANN_ROTATED_AT, rotatedAt);

        Secret updatedSecret = new SecretBuilder(existingSecret)
                .editMetadata()
                .withAnnotations(secretAnn)
                .endMetadata()
                .withData(null)
                .withStringData(Map.of("api_key", newRawKey))
                .build();
        client.secrets().inNamespace(consumerNs).resource(updatedSecret).update();

        // Update APIKey annotations so masked preview & rotation timestamp stay in sync
        Map<String, String> keyAnn = apiKeyCr.getMetadata().getAnnotations() != null
                ? new LinkedHashMap<>(apiKeyCr.getMetadata().getAnnotations())
                : new LinkedHashMap<>();
        keyAnn.put(ANN_KEY_PREVIEW, newPreview);
        keyAnn.put(ANN_ROTATED_AT, rotatedAt);
        apiKeyCr.getMetadata().setAnnotations(keyAnn);
        client.genericKubernetesResources(API_KEY).inNamespace(consumerNs).resource(apiKeyCr).update();

        String apiSlug = labelOf(apiKeyCr, LABEL_API_SLUG);
        String tier = firstNonBlank(asString(getNested(apiKeyCr.getAdditionalProperties(), "spec", "planTier")), labelOf(apiKeyCr, LABEL_TIER));
        String appName = firstNonBlank(keyAnn.get(ANN_APP_NAME), appId);
        Optional<ApiProductDto> api = catalogService.findBySlug(apiSlug, false);
        ApprovalState state = resolveApprovalState(apiKeyCr);

        auditLogger.record("SECRET_ROTATED", identity, appId, apiSlug, consumerNs + "/" + subscriptionId, "SUCCESS");

        return new ProvisionedCredentialDto(
                subscriptionId,
                PortalIdentity.toK8sLabelValue(appId),
                appName,
                apiSlug,
                tier,
                "apikey",
                api.map(ApiProductDto::authHeader).orElse("Authorization: APIKEY <api-key>"),
                api.map(ApiProductDto::gatewayUrl).orElse(""),
                null,
                api.map(ApiProductDto::scopes).orElse(List.of()),
                newPreview,
                null,
                newRawKey,
                newPreview,
                state.status(),
                api.map(ApiProductDto::approvalMode).orElse("Manual"),
                "API key rotated. Save this new key now — it will not be shown again."
        );
    }

    public void revokeSubscription(PortalIdentity identity, String appId, String subscriptionId) {
        String consumerNs = config.consumerNamespace();
        GenericKubernetesResource apiKeyCr = loadAndAuthorizeKey(identity, appId, subscriptionId);
        String secretName = asString(getNested(apiKeyCr.getAdditionalProperties(), "spec", "secretRef", "name"));
        String apiSlug = labelOf(apiKeyCr, LABEL_API_SLUG);

        client.genericKubernetesResources(API_KEY).inNamespace(consumerNs).withName(subscriptionId).delete();
        if (secretName != null && !secretName.isBlank()) {
            safeDeleteSecret(consumerNs, secretName);
        }

        auditLogger.record("SUBSCRIPTION_REVOKED", identity, appId, apiSlug, consumerNs + "/" + subscriptionId, "SUCCESS");
    }

    public void deleteApplication(PortalIdentity identity, String appId) {
        String cleanAppId = PortalIdentity.toK8sLabelValue(appId);
        String consumerNs = config.consumerNamespace();
        List<GenericKubernetesResource> keys = listKeysForOrgAndApp(identity, cleanAppId);
        if (keys.isEmpty()) {
            throw new NotFoundException("Application not found: " + appId);
        }

        for (GenericKubernetesResource key : keys) {
            String name = key.getMetadata().getName();
            String secretName = asString(getNested(key.getAdditionalProperties(), "spec", "secretRef", "name"));
            client.genericKubernetesResources(API_KEY).inNamespace(consumerNs).withName(name).delete();
            if (secretName != null && !secretName.isBlank()) {
                safeDeleteSecret(consumerNs, secretName);
            }
        }

        auditLogger.record("APPLICATION_DELETED", identity, cleanAppId, "-", consumerNs + " (" + keys.size() + " keys)", "SUCCESS");
    }

    private GenericKubernetesResource loadAndAuthorizeKey(PortalIdentity identity, String appId, String subscriptionId) {
        String consumerNs = config.consumerNamespace();
        GenericKubernetesResource key = client.genericKubernetesResources(API_KEY)
                .inNamespace(consumerNs)
                .withName(subscriptionId)
                .get();

        if (key == null || !MANAGED_BY_VALUE.equals(labelOf(key, LABEL_MANAGED_BY))) {
            throw new NotFoundException("Subscription not found: " + subscriptionId);
        }

        String ownerOrg = labelOf(key, LABEL_ORG_ID);
        String keyAppId = labelOf(key, LABEL_APP_ID);
        String expectedAppId = PortalIdentity.toK8sLabelValue(appId);

        if (!identity.orgLabelValue().equals(ownerOrg)) {
            auditLogger.record("TENANCY_DENIED", identity, expectedAppId, labelOf(key, LABEL_API_SLUG), consumerNs + "/" + subscriptionId, "FORBIDDEN");
            throw new ForbiddenException("You do not have permission to access subscription: " + subscriptionId);
        }
        if (!expectedAppId.equals(keyAppId)) {
            throw new NotFoundException("Subscription '" + subscriptionId + "' does not belong to application '" + appId + "'");
        }
        return key;
    }

    private List<GenericKubernetesResource> listKeysForOrg(PortalIdentity identity) {
        String consumerNs = config.consumerNamespace();
        GenericKubernetesResourceList list = client.genericKubernetesResources(API_KEY)
                .inNamespace(consumerNs)
                .withLabels(Map.of(
                        LABEL_MANAGED_BY, MANAGED_BY_VALUE,
                        LABEL_ORG_ID, identity.orgLabelValue()
                ))
                .list();
        return list != null && list.getItems() != null ? list.getItems() : List.of();
    }

    private List<GenericKubernetesResource> listKeysForOrgAndApp(PortalIdentity identity, String cleanAppId) {
        String consumerNs = config.consumerNamespace();
        GenericKubernetesResourceList list = client.genericKubernetesResources(API_KEY)
                .inNamespace(consumerNs)
                .withLabels(Map.of(
                        LABEL_MANAGED_BY, MANAGED_BY_VALUE,
                        LABEL_ORG_ID, identity.orgLabelValue(),
                        LABEL_APP_ID, cleanAppId
                ))
                .list();
        return list != null && list.getItems() != null ? list.getItems() : List.of();
    }

    private List<DeveloperApplicationDto> groupIntoApplications(
            List<GenericKubernetesResource> keys,
            Map<String, ApiProductDto> apisBySlug
    ) {
        Map<String, List<GenericKubernetesResource>> byApp = new LinkedHashMap<>();
        for (GenericKubernetesResource key : keys) {
            String appId = firstNonBlank(labelOf(key, LABEL_APP_ID), key.getMetadata().getName());
            byApp.computeIfAbsent(appId, k -> new ArrayList<>()).add(key);
        }

        List<DeveloperApplicationDto> apps = new ArrayList<>();
        for (Map.Entry<String, List<GenericKubernetesResource>> entry : byApp.entrySet()) {
            String appId = entry.getKey();
            List<GenericKubernetesResource> appKeys = entry.getValue();
            GenericKubernetesResource first = appKeys.getFirst();
            Map<String, String> ann = annotationsOf(first);

            String appName = firstNonBlank(ann.get(ANN_APP_NAME), appId);
            String appDesc = firstNonBlank(ann.get(ANN_APP_DESCRIPTION), "");
            String env = firstNonBlank(ann.get(ANN_ENVIRONMENT), "Sandbox");
            String created = formatDate(first.getMetadata().getCreationTimestamp());
            String primaryPreview = firstNonBlank(ann.get(ANN_KEY_PREVIEW), "rhcl_••••");

            List<ApiSubscriptionDto> subs = new ArrayList<>();
            boolean anyApproved = false;
            for (GenericKubernetesResource k : appKeys) {
                Map<String, String> kAnn = annotationsOf(k);
                String apiSlug = firstNonBlank(labelOf(k, LABEL_API_SLUG), asString(getNested(k.getAdditionalProperties(), "spec", "apiProductRef", "name")));
                String tierCode = firstNonBlank(asString(getNested(k.getAdditionalProperties(), "spec", "planTier")), labelOf(k, LABEL_TIER));
                ApiProductDto api = apisBySlug.get(apiSlug);
                ApprovalState state = resolveApprovalState(k);
                if ("Approved".equals(state.status())) {
                    anyApproved = true;
                }

                String rate = resolveTierRate(api, tierCode);
                String subCreated = formatDate(k.getMetadata().getCreationTimestamp());

                subs.add(new ApiSubscriptionDto(
                        k.getMetadata().getName(),
                        apiSlug,
                        api != null ? api.name() : apiSlug,
                        capitalize(tierCode),
                        rate,
                        state.status(),
                        state.message(),
                        firstNonBlank(kAnn.get(ANN_KEY_PREVIEW), "rhcl_••••"),
                        api != null ? api.authHeader() : "Authorization: APIKEY <api-key>",
                        api != null ? api.gatewayUrl() : "",
                        subCreated
                ));
            }
            subs.sort(Comparator.comparing(ApiSubscriptionDto::apiSlug, String.CASE_INSENSITIVE_ORDER));

            String appStatus = anyApproved ? "Active" : "Pending Approval";
            apps.add(new DeveloperApplicationDto(
                    appId,
                    appName,
                    appDesc,
                    env,
                    "apikey",
                    "API Key",
                    primaryPreview,
                    appStatus,
                    created,
                    subs
            ));
        }

        apps.sort(Comparator.comparing(DeveloperApplicationDto::name, String.CASE_INSENSITIVE_ORDER));
        return apps;
    }

    private ApprovalState resolveApprovalState(GenericKubernetesResource apiKeyCr) {
        List<Map<String, Object>> conditions = asListOfMaps(getNested(apiKeyCr.getAdditionalProperties(), "status", "conditions"));
        for (Map<String, Object> cond : conditions) {
            if ("Approved".equalsIgnoreCase(asString(cond.get("type")))) {
                String status = asString(cond.get("status"));
                String reason = firstNonBlank(asString(cond.get("reason")), "");
                String message = firstNonBlank(asString(cond.get("message")), "");
                if ("True".equalsIgnoreCase(status)) {
                    return new ApprovalState("Approved", message);
                }
                if ("Rejected".equalsIgnoreCase(reason) || "Denied".equalsIgnoreCase(reason)) {
                    return new ApprovalState("Rejected", message);
                }
                return new ApprovalState("Pending Approval", message);
            }
        }
        return new ApprovalState("Pending Approval", "Awaiting RHCL controller reconciliation / API owner approval.");
    }

    private GenericKubernetesResource pollForInitialApproval(
            String namespace,
            String name,
            GenericKubernetesResource initial,
            long maxWaitMs
    ) {
        long deadline = System.currentTimeMillis() + maxWaitMs;
        GenericKubernetesResource current = initial;
        while (System.currentTimeMillis() < deadline) {
            if ("Approved".equals(resolveApprovalState(current).status())) {
                return current;
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return current;
            }
            GenericKubernetesResource refreshed = client.genericKubernetesResources(API_KEY)
                    .inNamespace(namespace)
                    .withName(name)
                    .get();
            if (refreshed != null) {
                current = refreshed;
            }
        }
        return current;
    }

    private void validateTier(ApiProductDto api, String requestedTier) {
        if (api.tiers() == null || api.tiers().isEmpty()) {
            return;
        }
        boolean found = api.tiers().stream()
                .anyMatch(t -> requestedTier.equalsIgnoreCase(t.code()) || requestedTier.equalsIgnoreCase(t.name()));
        if (!found) {
            List<String> valid = api.tiers().stream().map(ApiTier::code).toList();
            throw new BadRequestException("Invalid tier '" + requestedTier + "' for API '" + api.slug() + "'. Available tiers: " + valid);
        }
    }

    private String resolveTierRate(ApiProductDto api, String tierCode) {
        if (api == null || api.tiers() == null) {
            return "";
        }
        return api.tiers().stream()
                .filter(t -> tierCode.equalsIgnoreCase(t.code()) || tierCode.equalsIgnoreCase(t.name()))
                .map(ApiTier::rate)
                .findFirst()
                .orElse("");
    }

    private Map<String, ApiProductDto> indexApisBySlug() {
        Map<String, ApiProductDto> map = new HashMap<>();
        try {
            for (ApiProductDto api : catalogService.listApis(false)) {
                map.put(api.slug(), api);
            }
        } catch (Exception e) {
            LOG.debugf("Could not enrich subscriptions with live catalog metadata: %s", e.getMessage());
        }
        return map;
    }

    private String resolveAppId(String pathAppId, String bodyAppId, String appName) {
        String candidate = firstNonBlank(pathAppId, bodyAppId, appName);
        if (candidate.isBlank()) {
            return "app-" + randomHex(6);
        }
        return PortalIdentity.toK8sLabelValue(candidate);
    }

    private String buildKeyResourceName(String appId, String apiSlug) {
        String appPart = PortalIdentity.toDns1123Segment(appId, 18);
        String apiPart = PortalIdentity.toDns1123Segment(apiSlug, 18);
        return "key-" + appPart + "-" + apiPart + "-" + randomHex(6);
    }

    private String generateApiKey() {
        byte[] bytes = new byte[24];
        SECURE_RANDOM.nextBytes(bytes);
        return "rhcl_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String maskApiKey(String rawKey) {
        if (rawKey == null || rawKey.length() < 12) {
            return "rhcl_••••";
        }
        return rawKey.substring(0, 9) + "••••" + rawKey.substring(rawKey.length() - 4);
    }

    private String randomHex(int length) {
        byte[] bytes = new byte[(length + 1) / 2];
        SECURE_RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.substring(0, length);
    }

    private void safeDeleteSecret(String namespace, String secretName) {
        try {
            client.secrets().inNamespace(namespace).withName(secretName).delete();
        } catch (KubernetesClientException e) {
            LOG.warnf("Failed cleaning up secret %s/%s: %s", namespace, secretName, e.getMessage());
        }
    }

    private String normalizeEnvironment(String env) {
        if (env != null && "production".equalsIgnoreCase(env.trim())) {
            return "Production";
        }
        return "Sandbox";
    }

    private String labelOf(GenericKubernetesResource res, String key) {
        if (res.getMetadata() == null || res.getMetadata().getLabels() == null) {
            return "";
        }
        return firstNonBlank(res.getMetadata().getLabels().get(key), "");
    }

    private Map<String, String> annotationsOf(GenericKubernetesResource res) {
        return res.getMetadata() != null && res.getMetadata().getAnnotations() != null
                ? res.getMetadata().getAnnotations()
                : Map.of();
    }

    private String formatDate(String timestamp) {
        if (timestamp == null || timestamp.isBlank()) {
            return "";
        }
        return timestamp.length() >= 10 ? timestamp.substring(0, 10) : timestamp;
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

    private record ApprovalState(String status, String message) {
    }
}
