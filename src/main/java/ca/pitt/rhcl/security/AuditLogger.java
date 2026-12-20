package ca.pitt.rhcl.security;

import jakarta.enterprise.context.ApplicationScoped;
import org.jboss.logging.Logger;

/**
 * Structured audit logger for state-changing provisioning and security events.
 * Never logs plaintext secrets or API keys.
 */
@ApplicationScoped
public class AuditLogger {

    private static final Logger AUDIT = Logger.getLogger("ca.pitt.rhcl.audit");

    public void record(String action, PortalIdentity actor, String appId, String apiSlug, String targetResource, String outcome) {
        AUDIT.infof("AUDIT action=%s actorSub=%s orgId=%s appId=%s apiSlug=%s resource=%s outcome=%s",
                safe(action),
                actor != null ? safe(actor.userSub()) : "-",
                actor != null ? safe(actor.orgId()) : "-",
                safe(appId),
                safe(apiSlug),
                safe(targetResource),
                safe(outcome));
    }

    private String safe(String value) {
        if (value == null || value.isBlank()) {
            return "-";
        }
        return value.replaceAll("[\\r\\n\\s]+", "_");
    }
}
