# GitOps CI/CD for RHCL Portal Provisioning Bridge (`portalapi`)

Declarative OpenShift GitOps (Argo CD), OpenShift Pipelines (Tekton `v1`), and External Secrets Operator (`v1`) manifests for building and pushing the Quarkus Portal Provisioning Bridge container image.

## Architecture Summary

| Component | Value |
| --- | --- |
| **Build Namespace** | `rhcl-portal-api-cicd` |
| **Pipeline** | `rhcl-portal-api-build` (`tekton.dev/v1`, Cluster Resolver `git-clone` + `buildah` from `openshift-pipelines`) |
| **Containerfile** | `./Containerfile` (repository root) |
| **Base Images** | Red Hat Hardened Images (`registry.access.redhat.com/hi/openjdk:21-builder` -> distroless `registry.access.redhat.com/hi/openjdk:21-runtime`) |
| **Target Image** | `quay.io/pittar-rhdh/rhcl-portal-api:latest` |
| **Registry Auth** | `ExternalSecret` `quay-io-credentials` (`external-secrets.io/v1`) from `ClusterSecretStore/doppler` key `QUAYIO_DOCKERCFG` -> `kubernetes.io/dockerconfigjson` Secret |

## Deploy via OpenShift GitOps (Argo CD)

```bash
oc apply -f gitops/argocd/rhcl-portal-api-cicd-app.yaml
```

## Trigger a Build

```bash
oc create -f gitops/cicd/pipelinerun.yaml
tkn -n rhcl-portal-api-cicd pipelinerun logs --last -f
```
