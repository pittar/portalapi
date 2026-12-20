package ca.pitt.rhcl.health;

import io.fabric8.openshift.client.OpenShiftClient;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.HealthCheckResponseBuilder;
import org.eclipse.microprofile.health.Readiness;

@Readiness
@ApplicationScoped
public class OpenShiftReadinessCheck implements HealthCheck {

    private final OpenShiftClient client;

    @Inject
    public OpenShiftReadinessCheck(OpenShiftClient client) {
        this.client = client;
    }

    @Override
    public HealthCheckResponse call() {
        HealthCheckResponseBuilder builder = HealthCheckResponse.named("openshift-api");
        try {
            var version = client.getKubernetesVersion();
            if (version != null && version.getGitVersion() != null) {
                return builder.up().withData("kubernetesVersion", version.getGitVersion()).build();
            }
            return builder.up().build();
        } catch (Exception e) {
            return builder.down().withData("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()).build();
        }
    }
}
