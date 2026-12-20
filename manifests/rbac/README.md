# `portalapi` RBAC & Label Conventions

Least-privilege OpenShift/Kubernetes RBAC manifests for the `portalapi` Portal Provisioning Bridge (see **ADR-011** in `drupal-gcds-ocp/DESIGN_DECISIONS.md`).

---

## Required & Recommended Labels / Annotations

### 1. Namespace Opt-In (Required for Discovery)

| Type | Key | Value / Example | Purpose |
| --- | --- | --- | --- |
| **Label** *(required)* | `portal.rhcl.io/external-catalog` | `"true"` | Marks a namespace as opted in for external Developer Portal discovery (`portalapi` queries `namespaces` with selector `portal.rhcl.io/external-catalog=true`). Independent of any internal RHDH label. |
| Annotation *(optional)* | `portal.rhcl.io/department` | `"Digital Services Registry"` | Default owning department for `APIProduct`s in this namespace. |
| Annotation *(optional)* | `portal.rhcl.io/contact` | `"api-team@example.gc.ca"` | Default support contact email for `APIProduct`s in this namespace. |

### 2. `APIProduct` Overrides (Optional)

By default, every `APIProduct` with `spec.publishStatus: Published` in an opted-in namespace is surfaced in the catalog.

| Type | Key | Value / Example | Purpose |
| --- | --- | --- | --- |
| Label *(optional)* | `portal.rhcl.io/external-catalog` | `"false"` | Explicitly excludes an internal-only `APIProduct` inside a shared namespace. |
| Annotation *(optional)* | `portal.rhcl.io/slug` | `"registry-api"` | Overrides the auto-generated URL slug. |
| Annotation *(optional)* | `portal.rhcl.io/category` | `"Citizen Registry"` | Catalog category facet. |
| Annotation *(optional)* | `portal.rhcl.io/lifecycle` | `"GA"` \| `"Beta"` \| `"Alpha"` \| `"Deprecated"` | Lifecycle badge shown in Drupal. |
| Annotation *(optional)* | `portal.rhcl.io/protocol` | `"REST"` \| `"gRPC"` \| `"MCP"` \| `"LLM"` | Protocol/type override (`LLM` for OpenAI-compatible vLLM model endpoints, `MCP` for MCP Gateway 1.0). |
| Annotation *(optional)* | `portal.rhcl.io/model-id` | `"granite-3.1-8b-instruct"` | Exact `model` identifier passed to vLLM `/v1/chat/completions` (for `LLM` APIs; can also be discovered via `/v1/models`). |
| Annotation *(optional)* | `portal.rhcl.io/context-window` | `"128k tokens"` | Context window metadata shown on LLM model detail pages. |
| Annotation *(optional)* | `portal.rhcl.io/capabilities` | `"chat,streaming,tool-calling"` | Comma-separated model capabilities (`chat`, `completions`, `embeddings`, `streaming`, `tool-calling`, `vision`). |
| Annotation *(optional)* | `portal.rhcl.io/sla` | `"99.95% uptime"` | Displayed SLA summary. |
| Annotation *(optional)* | `portal.rhcl.io/department` | `"..."` | Overrides namespace default department. |
| Annotation *(optional)* | `portal.rhcl.io/contact` | `"..."` | Overrides namespace default support contact. |

### 3. Consumer `APIKey` CRs Managed by `portalapi`

Applied automatically by `portalapi` to `APIKey` resources it creates in the consumer namespace (`rhcl-portal`) for tenancy filtering and auditability:

| Type | Key | Example | Purpose |
| --- | --- | --- | --- |
| Label | `portal.rhcl.io/managed-by` | `"portalapi"` | Identifies bridge-managed resources. |
| Label | `portal.rhcl.io/org-id` | `"org-ontario-health"` | Fast server-side filtering by Keycloak Organization. |
| Label | `portal.rhcl.io/app-id` | `"app-weather-sandbox"` | Links the key to a developer application. |
| Label | `portal.rhcl.io/api-slug` | `"weather-alerts-api"` | Target API catalog slug. |
| Label | `portal.rhcl.io/tier` | `"bronze"` | Subscribed rate-limit tier. |
| Annotation | `portal.rhcl.io/owner-sub` | `"<exact-keycloak-sub>"` | Exact Keycloak `sub` claim (stored as annotation to avoid the 63-char K8s label value limit for arbitrary IdP subjects). |

---

## Manifest Overview

| File | Scope | What It Grants |
| --- | --- | --- |
| `namespace.yaml` | Cluster | Creates the dedicated `rhcl-portal` consumer namespace (**required** before `portalapi` can provision `APIKey` CRs and consumer `Secret`s). |
| `serviceaccount.yaml` | Namespace (`rhcl-portal`) | Creates `ServiceAccount/portalapi`. |
| `clusterrole-namespace-discovery.yaml` | Cluster | Read-only `namespaces` (label-based discovery) + `gateways.gateway.networking.k8s.io` (resolve shared Gateway hostnames referenced by `HTTPRoute.spec.parentRefs`). |
| `clusterrole-catalog-reader.yaml` | Reusable `ClusterRole` *(no ClusterRoleBinding)* | Read-only `apiproducts`, `httproutes`, `grpcroutes`, `authpolicies`, `ratelimitpolicies`, `tokenratelimitpolicies`, `planpolicies`. Bound **per API namespace** via `RoleBinding` (and optionally on the shared `Gateway` namespace if policies are attached at the `Gateway` level). |
| `role-apikey-consumer.yaml` | Namespace (`rhcl-portal`) | CRUD on `apikeys.devportal.kuadrant.io` and `secrets` **strictly inside the consumer namespace** (never cluster-wide Secrets). |
| `rolebinding-api-namespace-example.yaml` | API Namespace (example: `api-registry`) | Template showing how each API team labels its namespace and binds `ServiceAccount/portalapi` to `ClusterRole/portalapi-catalog-reader`. |

---

## Usage

### 1. Apply Core Bridge RBAC & Consumer Namespace

`portalapi` requires the dedicated consumer namespace (`PORTAL_CONSUMER_NAMESPACE`, default `rhcl-portal`) to exist in OpenShift before any developer can request RHCL `APIKey` credentials (all portal-managed `APIKey` CRs and consumer `Secret`s are created strictly inside this namespace).

`kustomization.yaml` includes `namespace.yaml`, so applying it creates `rhcl-portal` and all core RBAC resources together:

```bash
oc apply -k manifests/rbac
```

*(If deploying `portalapi` or storing consumer `APIKey`s in a different namespace than `rhcl-portal`, set `PORTAL_CONSUMER_NAMESPACE` on `portalapi` and update `namespace: rhcl-portal` in the manifests or override it via a Kustomize overlay.)*

### 2. Onboard an API Namespace

Label the API namespace and create a `RoleBinding` to `portalapi-catalog-reader`:

```bash
oc label namespace <api-namespace> portal.rhcl.io/external-catalog=true
oc create rolebinding portalapi-catalog-reader \
  --clusterrole=portalapi-catalog-reader \
  --serviceaccount=rhcl-portal:portalapi \
  -n <api-namespace>
```

Or manage both declaratively in GitOps using `rolebinding-api-namespace-example.yaml` as a template.

### 3. Local Dev Spaces Testing

If running `./mvnw quarkus:dev` locally in OpenShift Dev Spaces without cluster-wide `list namespaces` permission:
- Set `PORTAL_WATCH_NAMESPACES=<ns1>,<ns2>` to bypass cluster namespace listing, and ensure your `oc login` user (or workspace ServiceAccount) has `portalapi-catalog-reader` in those namespaces.

### Phase 3 Note (Manual Approvals)

When Phase 3 API Owner approval workflows (`APIKeyRequest` / `APIKeyApproval`) are added to `portalapi`, create a separate reusable `ClusterRole` (`portalapi-approval-manager`: `get`/`list`/`watch` on `apikeyrequests` and `get`/`list`/`watch`/`create`/`update` on `apikeyapprovals`) bound only to namespaces that opt into portal-driven approvals.
