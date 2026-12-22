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

- **Namespace**: `rhcl-portal-api`
- **Internal Service URL**: `http://rhcl-portal-api.rhcl-portal-api.svc.cluster.local:8080`
- **Security**: `restricted-v2` SCC (`runAsNonRoot: true`, `readOnlyRootFilesystem: true`, all capabilities dropped), internal-only `ClusterIP` Service, `NetworkPolicy` allowing ingress only from `rhcl-portal`, and least-privilege RBAC (ADR-011).

```bash
oc apply -f gitops/argocd/rhcl-portal-api-app.yaml
```

### Onboarding an API Namespace
For each API namespace (e.g., `inference-demo`) that should appear in the Developer Portal:
1. Label the namespace with `portal.rhcl.io/external-catalog=true`.
2. Bind `ClusterRole/portalapi-catalog-reader` to `ServiceAccount/portalapi` in namespace `rhcl-portal-api`:

```yaml
apiVersion: rbac.authorization.k8s.io/v1
kind: RoleBinding
metadata:
  name: portalapi-catalog-reader
  namespace: <api-namespace>
subjects:
  - kind: ServiceAccount
    name: portalapi
    namespace: rhcl-portal-api
roleRef:
  apiGroup: rbac.authorization.k8s.io
  kind: ClusterRole
  name: portalapi-catalog-reader
```
