# Multi-stage Containerfile for the RHCL Portal Provisioning Bridge (portalapi)
# Built on Red Hat Hardened Images (registry.access.redhat.com/hi/openjdk:21-builder
# and distroless registry.access.redhat.com/hi/openjdk:21-runtime).
#
# Target: OpenShift restricted-v2 SCC (arbitrary non-root UID, GID 0, port 8080).

# -----------------------------------------------------------------------------
# Stage 1: Build Quarkus fast-jar in Red Hat Hardened OpenJDK 21 builder
# -----------------------------------------------------------------------------
FROM registry.access.redhat.com/hi/openjdk:21-builder AS builder
USER 0

# Install minimal utilities needed by Maven Wrapper (./mvnw) to download and unpack Maven
RUN dnf5 install -y --nodocs --setopt=install_weak_deps=False curl unzip tar gzip \
    && dnf5 clean all

WORKDIR /build

# Copy Maven wrapper and pom.xml first to leverage layer caching
COPY .mvn/ ./.mvn/
COPY mvnw pom.xml ./
RUN chmod +x ./mvnw && ./mvnw -B -ntp dependency:go-offline || true

# Copy application source and build the Quarkus fast-jar (running unit tests)
COPY src/ ./src/
RUN ./mvnw -B -ntp package

# -----------------------------------------------------------------------------
# Stage 2: Distroless Red Hat Hardened OpenJDK 21 runtime (no shell, no dnf)
# -----------------------------------------------------------------------------
FROM registry.access.redhat.com/hi/openjdk:21-runtime

LABEL org.opencontainers.image.title="RHCL Portal Provisioning Bridge (portalapi)" \
      org.opencontainers.image.description="Quarkus REST bridge between Drupal 11 + GCDS Developer Portal and OpenShift / Red Hat Connectivity Link (RHCL 1.5), built on Red Hat Hardened Images (hi/openjdk:21-runtime)" \
      org.opencontainers.image.source="https://github.com/pittar/portalapi" \
      org.opencontainers.image.vendor="pittar" \
      io.k8s.display-name="RHCL Portal Provisioning Bridge" \
      io.k8s.description="Quarkus Portal Provisioning Bridge on Red Hat Hardened OpenJDK 21 Runtime" \
      io.openshift.expose-services="8080:http" \
      io.openshift.tags="quarkus,java,openjdk,rhcl,hardened"

WORKDIR /deployments

# Four distinct Quarkus fast-jar layers for optimal registry layer reuse
COPY --from=builder --chown=65532:0 /build/target/quarkus-app/lib/ /deployments/lib/
COPY --from=builder --chown=65532:0 /build/target/quarkus-app/*.jar /deployments/
COPY --from=builder --chown=65532:0 /build/target/quarkus-app/app/ /deployments/app/
COPY --from=builder --chown=65532:0 /build/target/quarkus-app/quarkus/ /deployments/quarkus/

EXPOSE 8080
USER 65532

ENTRYPOINT ["java", \
  "-XX:MaxRAMPercentage=75.0", \
  "-Dquarkus.http.host=0.0.0.0", \
  "-Djava.util.logging.manager=org.jboss.logmanager.LogManager", \
  "-jar", "/deployments/quarkus-run.jar"]
