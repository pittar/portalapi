# RHCL Portal Provisioning Bridge (`portalapi`)

Lightweight **Quarkus (Java 21)** REST microservice that acts as the **Portal Provisioning Bridge** (`rhcl-portal-api`) between an external Developer Portal and **OpenShift / Red Hat Connectivity Link (RHCL) 1.5**.

It isolates Kubernetes API and RHCL control-plane operations behind a stateless, auditable REST API exposed through **Red Hat Connectivity Link** (`HTTPRoute` + `AuthPolicy` + `PlanPolicy` + `APIProduct`) with Bearer token authentication and zero direct cluster RBAC granted to the internet-facing CMS.

---

## Companion Repository & Dependencies

This service is the backend API for the Drupal + GCDS External API Developer Portal in a separate repository:

| Repository | Role | Repository URL |
| --- | --- | --- |
| **`portalapi`** *(this repo)* | Quarkus REST API (`rhcl-portal-api`) that discovers published RHCL `APIProduct` CRDs, correlates Gateway API / Kuadrant policies, and manages developer `APIKey` credentials and tenancy checks in OpenShift. | <https://github.com/pittar/portalapi> |
| **`drupal-gcds-ocp`** *(companion frontend)* | Drupal 11 + GCDS External API Developer Portal (`web/modules/custom/rhcl_portal`) that consumes `portalapi`'s `/api/v1` endpoints for catalog browsing and self-service API key sign-up/rotation/revocation. | <https://github.com/pittar/drupal-gcds-ocp> |

### How the Two Repositories Connect
- **Exposure**: `portalapi` does not create an OpenShift `Route`; it is exposed via Red Hat Connectivity Link at **`https://api.rhcl.prime.pitt.ca/api/v1`** (`HTTPRoute/rhcl-portal-api` on shared `Gateway/kuadrant-gateway` in namespace `kuadrant-gateway`).
- **Authentication**: `AuthPolicy/rhcl-portal-api-auth` (`kuadrant.io/v1`) enforces `Authorization: Bearer <token>` via Authorino. Tokens can be issued either:
  1. Via the **OpenShift Connectivity Link UI** using `APIProduct/rhcl-portal-api` (`PlanPolicy/rhcl-portal-api-plans` tiers: `portal` and `standard`), or
  2. Via **Doppler / External Secrets Operator** (`ExternalSecret/rhcl-portal-api-token` syncing `RHCL_BRIDGE_TOKEN` into `rhcl-portal-api`, matching `ExternalSecret/drupal-gcds-rhcl-bridge` in [`drupal-gcds-ocp`](https://github.com/pittar/drupal-gcds-ocp)).
- **Tenancy Headers**: Application and subscription endpoints (`/api/v1/applications/**`, `/api/v1/subscriptions`) require verified developer identity headers forwarded by the portal (`X-Portal-User-Sub`, `X-Portal-User-Email`, and optional `X-Portal-Org-Id`) and enforce per-org ownership on all reads, rotations, and revocations.

### Working on This Repository Independently
You do **not** need Drupal running to develop, test, or deploy `portalapi`:
- Run the automated unit & mock-Kubernetes test suite locally with `./mvnw test`.
- Run `./mvnw quarkus:dev` (port `8081`) and exercise the REST API via Swagger UI (`http://localhost:8081/q/swagger-ui/`) or `curl`.
- Any changes to the `/api/v1` JSON DTOs (`ca.pitt.rhcl.model.*`) should stay compatible with `BridgeApiCatalogProvider.php` in [`drupal-gcds-ocp`](https://github.com/pittar/drupal-gcds-ocp/blob/main/web/modules/custom/rhcl_portal/src/Catalog/BridgeApiCatalogProvider.php).

### Platform Dependencies (OpenShift)
- **Red Hat Connectivity Link (RHCL) 1.5** (`devportal.kuadrant.io/v1alpha1`, `kuadrant.io/v1`, `extensions.kuadrant.io/v1alpha1`) and shared `Gateway/kuadrant-gateway` (`kuadrant-gateway` namespace)
- **OpenShift Service Mesh** (`Istio/default` with `discoverySelectors` matching `istio-discovery: enabled`)
- **External Secrets Operator (`external-secrets.io/v1`)** with `ClusterSecretStore/doppler` containing:
  - `QUAYIO_DOCKERCFG` — Quay.io push/pull credentials
  - `RHCL_BRIDGE_TOKEN` — Shared Bearer token for `AuthPolicy/rhcl-portal-api-auth`
- **Consumer Namespace (`rhcl-portal`)**: Must exist in the cluster; `portalapi` creates consumer `APIKey` CRs and backing `Secret`s strictly inside this namespace.
- **OpenShift Pipelines (Tekton `v1`)** and **OpenShift GitOps (Argo CD)**

---

## REST API Overview

| Method & Path | Auth / Headers | Description |
| --- | --- | --- |
| `GET /api/v1/apis` | Bearer token (at RHCL Gateway) | List published RHCL `APIProduct`s from opted-in namespaces (supports `category`, `authType`, `lifecycle`, `protocol`, `q`, `refresh`) |
| `GET /api/v1/apis/{slug}` | Bearer token | Get detailed catalog entry, gateway URL, auth scheme, tiers, and model metadata for a single API |
| `POST /api/v1/apis/refresh` | Bearer token | Invalidate the in-memory catalog cache and force immediate OpenShift rediscovery |
| `GET /api/v1/applications` | Bearer token + `X-Portal-User-Sub` | List applications & subscriptions owned by the calling developer/org (never returns plaintext secrets) |
| `GET /api/v1/applications/{appId}` | Bearer token + `X-Portal-User-Sub` | Get a single developer application and its subscriptions |
| `POST /api/v1/subscriptions` | Bearer token + `X-Portal-User-Sub`, `X-Portal-User-Email` | Create/reuse an application, provision an RHCL `APIKey`, and return the key **once** (`Cache-Control: no-store`) |
| `POST /api/v1/applications/{appId}/subscriptions` | Bearer token + `X-Portal-User-Sub`, `X-Portal-User-Email` | Subscribe an existing application to an API product and tier |
| `POST /api/v1/applications/{appId}/subscriptions/{subId}/rotate-secret` | Bearer token + `X-Portal-User-Sub` | Rotate the backing `Secret` for a subscription and return the new key **once** (`Cache-Control: no-store`) |
| `DELETE /api/v1/applications/{appId}/subscriptions/{subId}` | Bearer token + `X-Portal-User-Sub` | Revoke a subscription and delete its `APIKey` CR and consumer `Secret` |
| `DELETE /api/v1/applications/{appId}` | Bearer token + `X-Portal-User-Sub` | Delete an application and revoke all of its subscriptions |
| `GET /q/health/ready`, `/q/health/live`, `/q/health/started` | Internal only (port `8080`) | Quarkus SmallRye Health probes (not exposed on `HTTPRoute`) |

---

## Repository Layout

```text
portalapi/
├── Containerfile                     # Multi-stage Red Hat Hardened OpenJDK 21 distroless image
├── pom.xml                           # Quarkus 3.40 + OpenShift Client + REST Jackson + Health + OpenAPI
├── src/
│   ├── main/java/ca/pitt/rhcl/
│   │   ├── api/                      # JAX-RS resources (ApiCatalogResource, ApplicationResource)
│   │   ├── config/                   # PortalConfig (@ConfigMapping)
│   │   ├── health/                   # OpenShiftReadinessCheck
│   │   ├── model/                    # Catalog, application, subscription, and credential DTOs
│   │   ├── rhcl/                     # RhclCatalogService, RhclProductMapper, RhclApiKeyService
│   │   └── security/                 # PortalIdentity tenancy checks & AuditLogger
│   └── test/                         # Unit & mock-Kubernetes tests
├── gitops/
│   ├── argocd/                       # Argo CD Applications (rhcl-portal-api & rhcl-portal-api-cicd)
│   ├── cicd/                         # Tekton v1 Pipeline & PipelineRun template
│   └── deploy/                       # Kustomize runtime: Deployment, Service, RBAC, NetworkPolicy,
│                                     # ExternalSecrets, HTTPRoute, AuthPolicy, PlanPolicy, APIProduct
├── manifests/
│   ├── rbac/                         # Standalone RBAC reference manifests
│   └── example/                      # Reference example for onboarding a new API namespace
└── TASKS.md                          # Implementation roadmap & remaining slices
```

---

## Configuration & Environment Variables

| Environment Variable | Property | Default | Description |
| --- | --- | --- | --- |
| `PORTAL_NAMESPACE_SELECTOR` | `portal.namespace-selector` | `portal.rhcl.io/external-catalog=true` | Label selector for discovering opt-in API namespaces |
| `PORTAL_WATCH_NAMESPACES` | `portal.watch-namespaces` | *(unset)* | Optional comma-separated namespace override for local dev without cluster-wide namespace listing |
| `PORTAL_CONSUMER_NAMESPACE` | `portal.consumer-namespace` | `rhcl-portal` | Namespace where consumer `APIKey` CRs and backing `Secret`s are created |
| `PORTAL_CACHE_TTL_SECONDS` | `portal.cache-ttl-seconds` | `30` | In-memory catalog discovery cache TTL |

---

## Local Development & Testing

### Run Automated Tests
```bash
./mvnw test
```

### Run in Dev Mode (Port `8081`)
Dev mode listens on port **`8081`** so it can run alongside Drupal on port `8080`:

```bash
./mvnw quarkus:dev
```

- **Base URL**: <http://localhost:8081>
- **Swagger UI**: <http://localhost:8081/q/swagger-ui/>
- **Quarkus Dev UI**: <http://localhost:8081/q/dev/>
- **Readiness Probe**: <http://localhost:8081/q/health/ready>

*(Local runs use your active `oc` / kubeconfig context. Ensure the `rhcl-portal` consumer namespace exists and at least one API namespace is labeled `portal.rhcl.io/external-catalog=true`.)*

### Packaging
```bash
# Fast-jar JVM package
./mvnw package

# Native executable (optional)
./mvnw package -Dnative
```

---

## Container Build & OpenShift GitOps Deployment

### 1. Build & Push Container Image (Tekton)
Builds `quay.io/pittar-rhdh/rhcl-portal-api:latest` from `./Containerfile` in namespace `rhcl-portal-api-cicd`:

```bash
# One-time: register CI/CD Argo CD Application
oc apply -f gitops/argocd/rhcl-portal-api-cicd-app.yaml

# Trigger a fresh image build from main
oc create -f gitops/cicd/pipelinerun.yaml
```

### 2. Deploy Runtime & Connectivity Link Exposure (Argo CD + Kustomize)
Deploys `rhcl-portal-api` into namespace `rhcl-portal-api` (`istio-discovery: enabled`, `portal.rhcl.io/external-catalog: "true"`) along with `HTTPRoute`, `AuthPolicy`, `PlanPolicy`, `APIProduct`, `ExternalSecret`s, `NetworkPolicy`, and least-privilege RBAC:

```bash
oc apply -f gitops/argocd/rhcl-portal-api-app.yaml
```

### 3. Verify Connectivity Link Endpoint
```bash
# Unauthenticated request returns 401 Unauthorized
curl -i https://api.rhcl.prime.pitt.ca/api/v1/apis

# Authenticated request with Bearer token returns 200 OK
curl -s -H "Authorization: Bearer ${RHCL_BRIDGE_TOKEN}" https://api.rhcl.prime.pitt.ca/api/v1/apis
```

### 4. Onboarding a New API Namespace to the Portal Catalog
Because `ClusterRole/portalapi-catalog-reader` is bound cluster-wide (read-only on Gateway API & Kuadrant metadata CRDs only — zero access to `Secrets` or workloads), onboarding any API namespace requires only:
1. Label the namespace:
   ```bash
   oc label namespace <api-namespace> portal.rhcl.io/external-catalog=true
   ```
2. Publish an `APIProduct` (`spec.publishStatus: Published`) in that namespace. (Add `portal.rhcl.io/external-catalog: "false"` on any individual `APIProduct` that should stay hidden from the portal.)

---

## Further Documentation

- [`gitops/README.md`](gitops/README.md) — Tekton CI/CD & Kustomize deployment details
- [`manifests/rbac/README.md`](manifests/rbac/README.md) — RBAC model and label/annotation taxonomy
- [`manifests/example/README.md`](manifests/example/README.md) — Reference RHCL API onboarding example
- [`TASKS.md`](TASKS.md) — Implementation status and upcoming phases (Keycloak OAuth 2.0 provisioning, approvals)
- [`drupal-gcds-ocp` Repository](https://github.com/pittar/drupal-gcds-ocp) — Companion Drupal 11 + GCDS External API Developer Portal (see `DESIGN_DECISIONS.md` and `portal.md`)
