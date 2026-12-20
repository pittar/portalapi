# Example: Onboarding a Fictitious API for `portalapi` Discovery

> **Reference Only — Not Meant to Be Applied As-Is**
>
> The manifests in this directory illustrate how an API team configures an OpenShift namespace and Red Hat Connectivity Link (RHCL) 1.5 resources for a fictitious **Wildfire Alerts API** so that `portalapi` can automatically discover it and expose it in the Drupal Developer Portal.

---

## Files in This Example

| File | Resource | Role in Discovery & Enforcement |
| --- | --- | --- |
| `01-namespace.yaml` | `Namespace` (`api-wildfire-alerts`) | Carries the required opt-in label `portal.rhcl.io/external-catalog: "true"` so `portalapi` includes this namespace when scanning for APIs (ADR-011). |
| `02-rolebinding.yaml` | `RoleBinding` (`portalapi-catalog-reader`) | Grants `ServiceAccount/portalapi` (from `rhcl-portal`) read-only access to RHCL & Gateway API resources in `api-wildfire-alerts`. |
| `03-httproute.yaml` | `HTTPRoute` (`wildfire-alerts-route`) | Exposes `/wildfire/v1` on a shared external `Gateway` (`api-gateway/external-api-gateway`) and routes traffic to a fictitious backend service. |
| `04-authpolicy.yaml` | `AuthPolicy` (`kuadrant.io/v1`) | Enforces Red Hat Build of Keycloak (RHBK 26) Bearer JWT validation and required OAuth scope (`api:wildfire:read`) at the RHCL Authorino gateway. |
| `05-ratelimitpolicy.yaml` | `RateLimitPolicy` (`kuadrant.io/v1`) | Enforces GA tiered quotas (`bronze`, `silver`, `gold`) via Limitador using `auth.identity.api_plan` and `auth.identity.azp` JWT claims. |
| `06-apiproduct.yaml` | `APIProduct` (`devportal.kuadrant.io/v1alpha1`) | Publishes the API (`publishStatus: Published`) with catalog metadata (`displayName`, `version`, `tags`, `contact`, `documentation`) and links it to `HTTPRoute/wildfire-alerts-route`. |

---

## How `portalapi` Reads This Namespace

1. `portalapi` lists namespaces matching label selector `portal.rhcl.io/external-catalog=true` and finds `api-wildfire-alerts`.
2. Using `RoleBinding/portalapi-catalog-reader`, `portalapi` lists `APIProduct` CRs in `api-wildfire-alerts` and keeps those with `spec.publishStatus: Published` (and not excluded via `portal.rhcl.io/external-catalog: "false"`).
3. `portalapi` follows `APIProduct.spec.targetRef` -> `HTTPRoute/wildfire-alerts-route` (and its parent `Gateway`) to resolve the public `gateway_url` (`https://api.example.gc.ca/wildfire/v1`) and protocol (`REST`).
4. `portalapi` correlates `AuthPolicy/wildfire-alerts-auth` (plus `APIProduct.status.discoveredAuthScheme`) to determine `auth_type: oauth2`, issuer/token URLs, and scopes, and correlates `RateLimitPolicy/wildfire-alerts-limits` to populate the `Bronze`, `Silver`, and `Gold` rate-limit tiers.
5. Editorial metadata (`department`, `contact`, `category`, `lifecycle`, `sla`, `slug`) is read from `APIProduct.spec` fields and `portal.rhcl.io/*` annotations (falling back to namespace annotations where omitted).
