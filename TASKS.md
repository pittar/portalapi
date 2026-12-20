# `portalapi` — Portal Provisioning Bridge Task List

This document tracks the implementation tasks for **`portalapi`**, the Quarkus microservice that acts as the **Portal Provisioning Bridge** between the public **Drupal 11 + GCDS Developer Portal** (`drupal-gcds-ocp`, module `rhcl_portal`), **OpenShift / Red Hat Connectivity Link (RHCL) 1.5**, and **Red Hat Build of Keycloak (RHBK) 26**.

---

## Current Status & Resume Point (2026-12-20)

**Where we stopped**: **Slices 1 & 2 + Drupal live wiring are complete and verified end-to-end against live OpenShift!**

- **Working end-to-end today**:
  - OpenShift namespace `inference-demo` is labeled `portal.rhcl.io/external-catalog=true` and `rhcl-portal` consumer namespace exists.
  - `portalapi` (port `8081` in dev mode) discovers `inference-demo/rhaiis-gemma4` (`Gemma 4 Inference API`, `LLM`, `Free`/`Pro` request + token tiers from `PlanPolicy`/`RateLimitPolicy`/`TokenRateLimitPolicy`, `Authorization: Bearer <api-key>`).
  - Drupal `rhcl_portal` (`BridgeApiCatalogProvider`, port `8080`) displays the live catalog, vLLM model metadata + OpenAI SDK quickstart snippets, and proxies authenticated sign-up / rotation / revocation calls with CSRF protection and `Cache-Control: no-store`.
  - **Live smoke test passed**: requested an API key for `rhaiis-gemma4` from Drupal -> `portalapi` created `Secret` + `APIKey` in `rhcl-portal` -> RHCL controller created `APIKeyRequest` in `inference-demo` -> approved -> `GET /v1/models` returned `401` unauthenticated / `200` authenticated, and `POST /v1/chat/completions` returned `200` from `gemma-4-E2B-it`.
  - Automated test suite: `./mvnw test` passes (**11/11 tests**).
- **How to resume tomorrow in Dev Spaces**:
  1. Start `portalapi`: `cd /projects/portalapi && ./mvnw quarkus:dev` (port `8081`; verify `curl http://127.0.0.1:8081/q/health/ready`).
  2. Start Drupal: `cd /projects/drupal-gcds-ocp && ./scripts/start-server.sh --daemon` (port `8080`; open `/developer-portal`).
  3. Remember uncommitted changes exist in both `/projects/portalapi` and `/projects/drupal-gcds-ocp` (`git status` to review/commit).
- **Next slices to pick up**:
  1. **Slice 3 — Keycloak (RHBK 26) OAuth 2.0 Provisioning (Phase 4A)**: add `quarkus-keycloak-admin-rest-client` + `ProvisioningOrchestrator` so `oauth2` APIProducts provision/rotate/revoke RHBK 26 `client_credentials` clients with scopes and `api_plan`/`org_id` claims.
  2. **API Owner Approvals (Phase 4C / Phase 3)**: add `GET /api/v1/approvals` and `POST /api/v1/approvals/{id}/approve|reject` (creating `APIKeyApproval` CRs in API owner namespaces) + optional Drupal approval queue UI.
  3. **Slice 4 — Security, RHCL Entry Point & OpenShift Deployment (Phase 5 & 7)**: protect `portalapi` with `quarkus-oidc` / RHCL `HTTPRoute` + `AuthPolicy`, switch Drupal `RHCL_BRIDGE_URL` + `RHCL_BRIDGE_TOKEN` for non-localhost cluster access, and add `manifests/` `Deployment`, `Service`, `NetworkPolicy`, and ESO `ExternalSecret`.

> **Reference Architecture**:
> - `../drupal-gcds-ocp/DESIGN_DECISIONS.md` (especially **ADR-004**, **ADR-007**, **ADR-008**, **ADR-010**, **ADR-011**)
> - `../drupal-gcds-ocp/portal.md` (Sections 2–5 & Phase 2/3 roadmap)
> - `../drupal-gcds-ocp/web/modules/custom/rhcl_portal/src/Catalog/ApiCatalogProviderInterface.php` & `MockApiCatalogProvider.php` (Drupal's current UI contract)
> - `manifests/rbac/README.md` (Namespace label taxonomy & least-privilege RBAC manifests)

---

## Cluster & Runtime Context (Verified)

- **Quarkus**: `3.40.1.SP1-redhat-00003` (Java 21, `quarkus-rest`, `quarkus-openshift-client`)
- **Ports**: `8081` in `dev` mode (`%dev.quarkus.http.port=8081`, avoiding Drupal on `8080`); `8080` in `prod` container
- **RHCL 1.5 CRDs confirmed on cluster**:
  - `devportal.kuadrant.io/v1alpha1`: `APIProduct`, `APIKey`, `APIKeyRequest`, `APIKeyApproval`
  - `kuadrant.io/v1`: `AuthPolicy`, `RateLimitPolicy`
  - `kuadrant.io/v1alpha1`: `TokenRateLimitPolicy` *(token-based quotas for vLLM / LLM model APIs)*
  - `extensions.kuadrant.io/v1alpha1`: `PlanPolicy` *(Tech Preview — optional)*
  - `gateway.networking.k8s.io/v1`: `HTTPRoute`, `GRPCRoute`, `Gateway`
- **Supported API Workloads**:
  - Standard REST APIs (`HTTPRoute`), gRPC APIs (`GRPCRoute`), **vLLM / OpenAI-compatible LLM models** (such as the existing model in `inference-demo`, often using `TokenRateLimitPolicy`), and MCP Gateway 1.0 AI tool servers.
- **Namespace Discovery & Consumer Namespace Conventions (ADR-011)**:
  - Opt-in **Namespace label**: `portal.rhcl.io/external-catalog: "true"` (server-side `labelSelector` filter, keeping internal/RHDH and system namespaces isolated)
  - Optional per-API exclusion label: `portal.rhcl.io/external-catalog: "false"` on an `APIProduct` inside a shared namespace
  - Optional dev fallback: `PORTAL_WATCH_NAMESPACES=ns1,ns2` when cluster-wide `list namespaces` is unavailable in Dev Spaces
  - **Required consumer namespace**: `rhcl-portal` (configurable via `PORTAL_CONSUMER_NAMESPACE`, declared in `manifests/rbac/namespace.yaml`) must exist in OpenShift to store portal-managed `APIKey` CRs and their consumer `Secret`s.

---

## Phase 1: Project Foundation, Extensions & OpenShift Connectivity

- [x] **Add Slice 1 Quarkus extensions to `pom.xml`** *(remaining Phase 4/5 extensions `quarkus-oidc`, `quarkus-keycloak-admin-rest-client` to be added in later slices)*:
  - [x] `quarkus-rest-jackson` (JSON serialization for REST endpoints)
  - [x] `quarkus-smallrye-openapi` (OpenAPI spec & Swagger UI in dev mode for the Bridge API contract)
  - [x] `quarkus-smallrye-health` (`/q/health/live` and `/q/health/ready` probes for OpenShift)
  - [x] `quarkus-hibernate-validator` (request payload validation)
  - [x] `quarkus-test-kubernetes-client` (mock OpenShift/K8s API server for tests)
  - [ ] `quarkus-oidc` (protect Bridge endpoints with scoped JWT/service auth — Phase 5)
  - [ ] `quarkus-keycloak-admin-rest-client` (provision/rotate/revoke RHBK 26 OAuth 2.0 consumer clients — Phase 4A)
- [x] **Configure `application.properties` & `PortalConfig` (`@ConfigMapping`) for dev, test, and ESO env-var overrides (ADR-010/ADR-011)**:
  - `%dev.quarkus.http.port=8081` and `quarkus.http.test-port=0`
  - `PORTAL_NAMESPACE_SELECTOR` (default `portal.rhcl.io/external-catalog=true`), optional `PORTAL_WATCH_NAMESPACES`, `PORTAL_CONSUMER_NAMESPACE` (default `rhcl-portal`), `PORTAL_CACHE_TTL_SECONDS` (default `30`)
  - *(Phase 4/5)* `KEYCLOAK_*` and `PORTAL_BRIDGE_AUTH_ENABLED` env vars to be added when wiring Keycloak & OIDC.
- [x] **Create least-privilege OpenShift RBAC manifests (`manifests/rbac/`)**:
  - `ServiceAccount` (`portalapi`), `ClusterRole/portalapi-namespace-discovery` (read `namespaces` + `gateways`), reusable `ClusterRole/portalapi-catalog-reader` (bound per opted-in API namespace via `RoleBinding`), `Role/portalapi-apikey-consumer` (consumer namespace only), and onboarding example.
- [x] **Verify OpenShift client connectivity against live cluster**:
  - Verified `OpenShiftClient` live in `./mvnw quarkus:dev` against OpenShift (`v1.36.6`) discovering `inference-demo/rhaiis-gemma4`.
- [x] **Implement Health & Readiness Checks**:
  - Added `OpenShiftReadinessCheck` (`@Readiness`) verifying OpenShift API reachability at `/q/health/ready`.
- [ ] **Clean up starter scaffold**:
  - Replace starter `GreetingResource` / `GreetingResourceTest` once the `/api/v1` resources and tests are in place.

---

## Phase 2: Bridge REST API Contract & DTOs (Aligned with Drupal `rhcl_portal`)

Design the HTTP JSON contract under `/api/v1` so Drupal's future `BridgeApiCatalogProvider` can drop cleanly behind `ApiCatalogProviderInterface` without rewriting Twig templates or controllers.

- [x] **Define Catalog & Application Java DTO records matching `rhcl_portal` data shapes (supporting both REST APIs and vLLM/LLM models)**:
  - Implemented `ApiProductDto`, `ApiTier`, `ApiEndpoint`, `ModelMetadata`, `CatalogResponseDto`, `ErrorResponseDto`, `ApiSubscriptionDto`, `DeveloperApplicationDto`, `CreateSubscriptionRequest`, and `ProvisionedCredentialDto` (with redacted `toString()`).
  - *(Phase 3 Governance)* Add `ApprovalDecisionRequest` DTO when adding API Owner approval endpoints.
- [x] **Implement Catalog REST Resource (`ApiCatalogResource`)**:
  - `GET /api/v1/apis` — lists published RHCL `APIProduct`s with query filters (`category`, `authType`, `lifecycle`, `protocol`, `q`, `refresh`) and catalog facets/stats.
  - `GET /api/v1/apis/{slug}` — returns full details for a single API/model (`404` if not found or unpublished).
  - `POST /api/v1/apis/refresh` — invalidates cache and triggers immediate rediscovery.
  - *(Optional)* `GET /api/v1/apis/{slug}/openapi` — proxy/cache OpenAPI 3.x document when needed for cluster-internal specs.
- [x] **Implement Developer Applications & Sign-Up REST Resource (`ApplicationResource`)**:
  - `GET /api/v1/applications` & `GET /api/v1/applications/{appId}` — lists applications and subscriptions owned by the calling developer / Keycloak Organization (never returns plaintext secrets).
  - `POST /api/v1/subscriptions` & `POST /api/v1/applications/{appId}/subscriptions` — subscribes an application to an API product + tier, returning one-time credentials with `Cache-Control: no-store`.
  - `POST /api/v1/applications/{appId}/subscriptions/{subscriptionId}/rotate-secret` — rotates the subscription key and returns the new secret once (`Cache-Control: no-store`).
  - `DELETE /api/v1/applications/{appId}/subscriptions/{subscriptionId}` & `DELETE /api/v1/applications/{appId}` — revokes a subscription or deletes an application and all backing credentials.
- [x] **Implement Standardized Error Handling**:
  - Implemented `ApiExceptionMapper` returning consistent `ErrorResponseDto` JSON payloads for `404`, `WebApplicationException`, and `KubernetesClientException`.

---

## Phase 3: OpenShift / RHCL 1.5 Catalog Discovery (Read Path)

- [x] **Define RHCL / Gateway API Kubernetes resource descriptors (`RhclResourceDefinitions`)**:
  - Added Fabric8 `ResourceDefinitionContext` definitions for `APIProduct`, `APIKey`, `AuthPolicy`, `RateLimitPolicy`, `TokenRateLimitPolicy`, `PlanPolicy`, `HTTPRoute`, `GRPCRoute`, and `Gateway`.
- [x] **Build `RhclCatalogService` for live cluster discovery**:
  - Discovers opted-in namespaces via `PORTAL_NAMESPACE_SELECTOR` (`portal.rhcl.io/external-catalog=true`) with `PORTAL_WATCH_NAMESPACES` fallback.
  - Queries `APIProduct` CRs per namespace, handles `403`/`404` gracefully, filters to `publishStatus == Published` (honoring `portal.rhcl.io/external-catalog: "false"`), and disambiguates duplicate slugs across namespaces.
- [x] **Correlate related Gateway API & Kuadrant policies per `APIProduct` (`RhclProductMapper`)**:
  - Follows `spec.targetRef` (`HTTPRoute`/`GRPCRoute`) + parent `Gateway` to compute `gateway_url` and `protocol` (`REST`, `gRPC`, `LLM`, `MCP`).
  - Matches both route-level and Gateway-inherited `AuthPolicy`, `RateLimitPolicy`, `TokenRateLimitPolicy`, and `PlanPolicy`.
  - Detects OAuth 2.0/JWT (issuer, derived token URL, scopes) vs. RHCL `APIKey` (exact `Authorization: Bearer` vs `APIKEY` header).
  - Merges request rates and token limits into unified tiers and extracts vLLM `ModelMetadata` + OpenAI-compatible endpoints.
- [x] **Add TTL caching & refresh**:
  - Added configurable in-memory TTL cache (`portal.cache-ttl-seconds`, default `30s`) with `POST /api/v1/apis/refresh` and `?refresh=true`.

---

## Phase 4: API Sign-Up & Credential Provisioning (Write Path)

### 4A. Model A — OAuth 2.0 / JWT via Red Hat Build of Keycloak 26 *(Primary Model — ADR-007)*

- [ ] **Configure Keycloak provisioner service account**:
  - Create confidential client `portal-provisioner` in the target Keycloak realm with least-privilege `realm-management` roles (`manage-clients`, `view-clients`, `query-clients` — never broad `realm-admin`).
- [ ] **Implement `KeycloakProvisioningService`**:
  - **Create application client**: `POST /admin/realms/{realm}/clients` with `serviceAccountsEnabled: true` (`client_credentials`), confidential access, short access-token TTL (5–15 min), and metadata attributes (`portal.owner_sub`, `portal.org_id`, `portal.app_id`, `portal.environment`, `portal.app_name`).
  - **Attach API scopes & plan claims**: Assign per-API Client Scopes (e.g., `api:registry:read`) and configure Protocol Mappers / client attributes so issued JWTs include `api_plan`, `org_id`, and `app_id` matching RHCL `AuthPolicy` and `RateLimitPolicy` CEL predicates.
  - **List applications**: Query Keycloak clients filtered strictly by `portal.org_id` / `portal.owner_sub` and return metadata only (never fetching or returning `client_secret`).
  - **Rotate secret**: Call Keycloak's client-secret regeneration endpoint and return the new `client_secret` once.
  - **Revoke subscription / delete app**: Remove the API's Client Scope (or disable/delete the Keycloak client when deleting the app).

### 4B. Model B — RHCL Native `APIKey` CRDs (`devportal.kuadrant.io/v1alpha1`) *(Secondary Model — Open Data / Sandbox & vLLM APIKey APIs)*

- [x] **Inspect exact CRD OpenAPI schema on the cluster**:
  - Verified `apikeys.devportal.kuadrant.io` (`v1alpha1`) requires creating the consumer `Secret` (`api_key` entry) before creating the `APIKey` CR (`spec.apiProductRef`, `spec.planTier`, `spec.requestedBy.{userId,email}`, `spec.secretRef.name`, `spec.useCase`), with approval tracked via `status.conditions[type=Approved]`.
- [x] **Implement `RhclApiKeyService`**:
  - **Request / create API Key**: Generates a `SecureRandom` key (`rhcl_...`), creates the consumer `Secret` (`api_key`) and `APIKey` CR in `PORTAL_CONSUMER_NAMESPACE` labeled with `portal.rhcl.io/managed-by`, `org-id`, `app-id`, `api-slug`, `tier` (and exact `owner-sub` + masked `key-preview` annotations). Cleans up the Secret if CR creation fails; rejects duplicate subscriptions with `409 Conflict`.
  - **Reconciliation & approval handling**: Polls briefly (`portal.apikey-reconcile-wait-ms`) for `Automatic` products, surfaces `Approved` / `Pending Approval` / `Rejected` from `status.conditions`, and returns the generated key once with `Cache-Control: no-store`.
  - **List API Keys**: Queries `APIKey` CRs scoped by `org-id` label selector and groups into `DeveloperApplicationDto` with masked key preview only (never returns plaintext keys on `GET`).
  - **Rotate & Revoke**: Rotates the backing `Secret` + preview/timestamp annotations and supports revoking individual subscriptions or deleting entire applications (with `403 Forbidden` cross-tenant protection).
  - **OpenAI SDK Auth Header Support**: Surfaces `auth_header` (`Authorization: Bearer <api-key>` for `rhaiis-gemma4` vs `Authorization: APIKEY <api-key>`) from `AuthPolicy` / `discoveredAuthScheme`.

### 4C. Unified Provisioning Orchestrator & Approval Support

- [ ] **Implement `ProvisioningOrchestrator`**:
  - Inspect the target `APIProduct`'s auth scheme (`oauth2` vs. `apikey`) and tier approval mode (`Automatic` vs. `Manual`) and delegate to `KeycloakProvisioningService` or `RhclApiKeyService` accordingly.
  - Prevent duplicate subscriptions for the same `(appId, apiSlug)` unless performing a tier upgrade.
- [ ] **Prepare Phase 3 API Owner Approval endpoints** *(can be stubbed or implemented after self-service works)*:
  - `GET /api/v1/approvals` — list pending `APIKeyRequest`s (and pending OAuth tier requests).
  - `POST /api/v1/approvals/{requestId}/approve` & `/reject` — create `APIKeyApproval` CR or promote OAuth client scope/`api_plan` claim.

---

## Phase 5: Security, Tenancy Enforcement & Audit Logging

- [ ] **Authenticate Drupal-to-Bridge calls**:
  - Require a valid Bearer JWT (via `quarkus-oidc` client credentials from Drupal) or scoped service token on all `/api/v1/**` endpoints so `portalapi` is never exposed anonymously, even on the internal cluster network.
- [x] **Enforce User & Organization Tenancy (`PortalIdentity`)**:
  - Extracts `X-Portal-User-Sub`, `X-Portal-User-Email`, and `X-Portal-Org-Id` headers (`401` if missing) and enforces per-org ownership on every read/rotate/delete (`403 Forbidden` + audit log on cross-tenant attempts).
- [x] **Enforce Zero-Secret-Storage & Cache Hygiene (ADR-007)**:
  - Sets `Cache-Control: no-store` and `Pragma: no-cache` on all credential creation and rotation responses; redacts `ProvisionedCredentialDto.toString()` and never returns plaintext keys on `GET`.
- [x] **Add Structured Audit Logging (`AuditLogger`)**:
  - Emits structured audit logs (`SUBSCRIPTION_CREATED`, `SUBSCRIPTION_REVOKED`, `SECRET_ROTATED`, `APPLICATION_DELETED`, `TENANCY_DENIED`) with actor `sub`, `orgId`, `appId`, `apiSlug`, resource, and outcome.

---

## Phase 6: Drupal `rhcl_portal` Integration

- [x] **Wire Bridge configuration in Drupal (ADR-010)**:
  - Added `$settings['rhcl_portal']` in `drupal-gcds-ocp/web/sites/default/settings.php` reading `RHCL_BRIDGE_URL` (default `http://127.0.0.1:8081` for local Dev Spaces), optional `RHCL_BRIDGE_TOKEN`, and `RHCL_BRIDGE_TIMEOUT` so production/RHCL deployments only change env vars.
- [x] **Implement `BridgeApiCatalogProvider` in `rhcl_portal`**:
  - Implemented `BridgeApiCatalogProvider` + `BridgeApiException` calling `portalapi` over Drupal's `@http_client` and swapped `rhcl_portal.catalog_provider` in `rhcl_portal.services.yml`.
- [x] **Wire Interactive Sign-Up & App Management Forms in Drupal**:
  - Added authenticated, CSRF-protected Drupal proxy routes (`/developer-portal/api/subscriptions`, `/rotate`, `/revoke`, delete app) returning `Cache-Control: no-store`, and updated `js/rhcl-portal.js` to call them live with graceful error handling.
- [x] **Support vLLM / LLM Model UX in Drupal (`rhcl_portal`)**:
  - Added `AI / LLM Models` catalog summary & `LLM` protocol filter, model metadata (`model_id`, `capabilities`, `context_window`), combined request + token tier quotas, and OpenAI-compatible `cURL` / Python `openai` SDK / JavaScript `openai` SDK quickstart snippets using the exact `auth_header`.
  - [ ] *(Phase 3 Observability)* Surface Kuadrant **token consumption metrics** (prompt/completion/total tokens) in addition to request counts for LLM apps.

---

## Phase 7: Testing, Sample RHCL Fixtures & OpenShift Deployment

- [ ] **Unit & Integration Test Suite**:
  - Unit tests for `APIProduct` + `HTTPRoute` + `AuthPolicy` + `RateLimitPolicy` + `TokenRateLimitPolicy` -> DTO mapping (covering REST, gRPC, LLM/vLLM, MCP, OAuth2, API Key, Gateway-inherited policies, and missing/partial policies).
  - Quarkus tests using Fabric8's mock Kubernetes server (`quarkus-test-kubernetes-client`) for catalog listing, `APIKey` CRUD, reconciliation status handling, and RBAC/not-found error mapping.
  - Mocked Keycloak Admin API tests for client creation, scope/claim assignment, secret rotation, deletion, and cross-tenant `403` rejection.
  - Contract tests verifying `Cache-Control: no-store` on secret-returning endpoints and absence of secrets on `GET /api/v1/applications`.
- [ ] **Sample RHCL 1.5 Manifests & Live Namespace Verification**:
  - [x] Reference example in `manifests/example/` (OAuth 2.0 REST `APIProduct` + `HTTPRoute` + `AuthPolicy` + `RateLimitPolicy`).
  - [x] Validated end-to-end against live vLLM model `inference-demo/rhaiis-gemma4` (Drupal sign-up -> `rhcl-portal/APIKey` -> `inference-demo/APIKeyRequest` + `APIKeyApproval` -> live `200 OK` on `/v1/models` and `/v1/chat/completions`, `401` without key).
  - [ ] Add a reference vLLM / LLM model example (`APIProduct` + `HTTPRoute` + `AuthPolicy` + `TokenRateLimitPolicy`) and an `APIKey` open-data REST example under `manifests/example/`.
- [ ] **OpenShift Production Manifests (`manifests/`)**:
  - [x] RBAC manifests in `manifests/rbac/` (`ServiceAccount`, `ClusterRole/portalapi-namespace-discovery`, reusable `ClusterRole/portalapi-catalog-reader`, consumer-namespace `Role/portalapi-apikey-consumer`, and API namespace onboarding template).
  - [ ] `Deployment` using UBI 9 JVM (or native) image (`src/main/docker/`), referencing `serviceAccountName: portalapi`, non-root `restricted-v2` SCC, port `8080`, `/q/health/live` & `/q/health/ready` probes, resource requests/limits.
  - [ ] Internal `Service` (`ClusterIP` only — **no external OpenShift `Route`**).
  - [ ] `NetworkPolicy` restricting ingress on port `8080` exclusively to the Drupal portal namespace/pods.
  - [ ] `ExternalSecret` (ESO, ADR-010) syncing Keycloak provisioner and OIDC credentials into `portalapi` as environment variables.

---

## Suggested Implementation Order (First Vertical Slice)

To get a live end-to-end demo working quickly before tackling every edge case:

1. **Slice 1 (Live Read-Only Catalog)**: Add `quarkus-rest-jackson` + `quarkus-smallrye-health`, grant dev RBAC to read `APIProduct` / `HTTPRoute` / `AuthPolicy` / `RateLimitPolicy`, implement `GET /api/v1/apis` and `GET /api/v1/apis/{slug}`, and point Drupal's `BridgeApiCatalogProvider` at `http://localhost:8081`.
2. **Slice 2 (API Key Sign-Up on OpenShift)**: Implement `POST /api/v1/applications/{appId}/subscriptions` for RHCL `APIKey` CRDs (`Automatic` tier) with one-time key return and `GET`/`DELETE` lifecycle.
3. **Slice 3 (Keycloak OAuth 2.0 Sign-Up)**: Wire `quarkus-keycloak-admin-rest-client` for `client_credentials` apps, per-API scopes, `api_plan`/`org_id` claims, secret rotation, and revocation.
4. **Slice 4 (Hardening & OpenShift Deploy)**: Enable `quarkus-oidc` + tenancy enforcement + structured audit logs, write mock K8s/Keycloak tests, and add `deploy/` manifests + `NetworkPolicy` + ESO `ExternalSecret`.
