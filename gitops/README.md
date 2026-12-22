# GitOps CI/CD & Deployment for RHCL Portal Provisioning Bridge (`portalapi`)

Declarative OpenShift GitOps (Argo CD), OpenShift Pipelines (Tekton `v1`), Kustomize, and External Secrets Operator (`v1`) manifests for building and deploying `rhcl-portal-api`.

## Directory Layout

```text
gitops/
├── README.md
├── argocd/
│   ├── rhcl-portal-api-cicd-app.yaml   # Argo CD Application -> gitops/cicd (rhcl-portal-api-cicd)
│   └── rhcl-portal-api-app.yaml        # Argo CD Application -> gitops/deploy (rhcl-portal-api)
├── cicd/                               # Tekton v1 Pipeline + ExternalSecret (Quay push)
└── deploy/                             # Kustomize runtime Deployment, Service, RBAC, NetworkPolicy
```

## CI/CD Build (`rhcl-portal-api-cicd`)

- **Base Images**: Red Hat Hardened Images (`registry.access.redhat.com/hi/openjdk:21-builder` -> distroless `registry.access.redhat.com/hi/openjdk:21-runtime`)
- **Target Image**: `quay.io/pittar-rhdh/rhcl-portal-api:latest`
- **Registry Auth**: `ExternalSecret/quay-io-credentials` (`ClusterSecretStore/doppler`, key `QUAYIO_DOCKERCFG`)

```bash
oc apply -f gitops/argocd/rhcl-portal-api-cicd-app.yaml
oc create -f gitops/cicd/pipelinerun.yaml
```

## Runtime Deployment (`rhcl-portal-api`)

- **Namespace**: `rhcl-portal-api` (labeled `istio-discovery: enabled` so OpenShift Service Mesh / `Istio/default` discovers the `HTTPRoute` and backend `Service`)
- **Internal Service URL**: `http://rhcl-portal-api.rhcl-portal-api.svc.cluster.local:8080`
- **Connectivity Link URL**: `https://api.rhcl.prime.pitt.ca/api/v1` (exposed via `HTTPRoute/rhcl-portal-api` attached to `Gateway/kuadrant-gateway` in namespace `kuadrant-gateway`)
- **Authentication**: `AuthPolicy/rhcl-portal-api-auth` (`kuadrant.io/v1`) enforces `Authorization: Bearer <token>` via Authorino `apiKey` validation against Secrets labeled `app=rhcl-portal-api` and `authorino.kuadrant.io/managed-by=authorino`. Consumers can request API keys directly from the OpenShift Connectivity Link UI (`APIProduct/rhcl-portal-api`, `approvalMode: manual`), and `ExternalSecret/rhcl-portal-api-token` also syncs `RHCL_BRIDGE_TOKEN` from `ClusterSecretStore/doppler` into `Secret/rhcl-portal-api-token` (`portal` tier).
- **Plans & Rate Limiting**: `PlanPolicy/rhcl-portal-api-plans` (`extensions.kuadrant.io/v1alpha1`) defines `portal` (50,000 req/day) and `standard` (5,000 req/day) tiers discovered by `APIProduct/rhcl-portal-api`, automatically generating the `RateLimitPolicy` that overrides the Gateway's default 1 req/10s limit.
- **Security**: `restricted-v2` SCC (`runAsNonRoot: true`, `readOnlyRootFilesystem: true`, all capabilities dropped), `ClusterIP` Service (no OpenShift `Route`), `NetworkPolicy` allowing ingress on port `8080` only from `rhcl-portal` and the `kuadrant-gateway` Envoy proxy pods, and least-privilege RBAC (ADR-011).

```bash
oc apply -f gitops/argocd/rhcl-portal-api-app.yaml
```

### Testing via Connectivity Link

```bash
# Unauthenticated request returns 401 Unauthorized
curl -i https://api.rhcl.prime.pitt.ca/api/v1/apis

# Authenticated request with Bearer token returns 200 OK
curl -s -H "Authorization: Bearer ${RHCL_BRIDGE_TOKEN}" https://api.rhcl.prime.pitt.ca/api/v1/apis
```

### Onboarding an API Namespace
Because `ClusterRole/portalapi-catalog-reader` is bound cluster-wide (read-only on Gateway API and Kuadrant metadata CRDs only — zero access to Secrets or workloads), onboarding a new API namespace (e.g., `inference-demo`) only requires:
1. Label the namespace with `portal.rhcl.io/external-catalog=true`:
   ```bash
   oc label namespace <api-namespace> portal.rhcl.io/external-catalog=true
   ```
2. Publish an `APIProduct` (`spec.publishStatus: Published`) in that namespace. (Add label `portal.rhcl.io/external-catalog: "false"` on any individual `APIProduct` inside an opted-in namespace that should stay hidden from the public portal.)
