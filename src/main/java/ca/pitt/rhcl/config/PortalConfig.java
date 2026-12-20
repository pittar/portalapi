package ca.pitt.rhcl.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

import java.util.List;
import java.util.Optional;

@ConfigMapping(prefix = "portal")
public interface PortalConfig {

    /**
     * Label selector used to discover opted-in API namespaces (ADR-011).
     */
    @WithDefault("portal.rhcl.io/external-catalog=true")
    String namespaceSelector();

    /**
     * Optional explicit comma-separated namespace list override for local Dev Spaces
     * environments where cluster-wide namespace listing is unavailable.
     */
    Optional<List<String>> watchNamespaces();

    /**
     * Dedicated consumer namespace where portal-managed APIKey CRs and Secrets live.
     */
    @WithDefault("rhcl-portal")
    String consumerNamespace();

    /**
     * In-memory TTL in seconds for discovered RHCL catalog entries.
     */
    @WithDefault("30")
    long cacheTtlSeconds();

    /**
     * Max milliseconds to wait for RHCL controller reconciliation on automatic-approval APIKeys.
     */
    @WithDefault("1500")
    long apikeyReconcileWaitMs();
}
