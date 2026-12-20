# portalapi

This project uses Quarkus, the Supersonic Subatomic Java Framework.

If you want to learn more about Quarkus, please visit its website: <https://quarkus.io/>.

## OpenShift Prerequisites

Before running `portalapi` against an OpenShift cluster (locally or in-cluster):

1. **Consumer namespace (`rhcl-portal`, required for API Key sign-up)**:
   `portalapi` creates RHCL `APIKey` CRs (`devportal.kuadrant.io/v1alpha1`) and their backing consumer `Secret`s strictly inside the namespace configured by `PORTAL_CONSUMER_NAMESPACE` (default: `rhcl-portal`). This namespace **must exist** before developers can request API keys:
   ```shell script
   oc apply -k manifests/rbac
   ```
   *(Or for local quickstart only: `oc create namespace rhcl-portal`.)*
2. **Opt-in API namespaces (required for catalog discovery)**:
   Label each namespace containing published RHCL `APIProduct` CRDs with `portal.rhcl.io/external-catalog=true` and bind `ServiceAccount/portalapi` to `ClusterRole/portalapi-catalog-reader` (see `manifests/rbac/README.md` and `manifests/example/`).

## Running the application in dev mode

You can run your application in dev mode (configured on port **8081** so it runs alongside Drupal on port **8080**) using:

```shell script
./mvnw quarkus:dev
```

> **_NOTE:_**  In dev mode, `portalapi` listens on <http://localhost:8081>, with Dev UI at <http://localhost:8081/q/dev/>, OpenAPI/Swagger UI at <http://localhost:8081/q/swagger-ui/>, and health probes at <http://localhost:8081/q/health/ready>.

## Packaging and running the application

The application can be packaged using:

```shell script
./mvnw package
```

It produces the `quarkus-run.jar` file in the `target/quarkus-app/` directory.
Be aware that it’s not an _über-jar_ as the dependencies are copied into the `target/quarkus-app/lib/` directory.

The application is now runnable using `java -jar target/quarkus-app/quarkus-run.jar`.

If you want to build an _über-jar_, execute the following command:

```shell script
./mvnw package -Dquarkus.package.jar.type=uber-jar
```

The application, packaged as an _über-jar_, is now runnable using `java -jar target/*-runner.jar`.

## Creating a native executable

You can create a native executable using:

```shell script
./mvnw package -Dnative
```

Or, if you don't have GraalVM installed, you can run the native executable build in a container using:

```shell script
./mvnw package -Dnative -Dquarkus.native.container-build=true
```

You can then execute your native executable with: `./target/portalapi-1.0.0-SNAPSHOT-runner`

If you want to learn more about building native executables, please consult <https://quarkus.io/guides/maven-tooling>.

## Related Guides

- REST ([guide](https://quarkus.io/guides/rest)): Build RESTful web services and APIs using Jakarta REST (formerly JAX-RS)
- OpenShift Client ([guide](https://quarkus.io/guides/kubernetes-client)): Interact with OpenShift and develop OpenShift Operators

## Provided Code

### REST

Easily start your REST Web Services

[Related guide section...](https://quarkus.io/guides/getting-started-reactive#reactive-jax-rs-resources)
