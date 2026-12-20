package ca.pitt.rhcl.rhcl;

import io.fabric8.kubernetes.client.dsl.base.ResourceDefinitionContext;

/**
 * Fabric8 ResourceDefinitionContext descriptors for RHCL 1.5 and Gateway API CRDs.
 */
public final class RhclResourceDefinitions {

    public static final String LABEL_EXTERNAL_CATALOG = "portal.rhcl.io/external-catalog";
    public static final String LABEL_MANAGED_BY = "portal.rhcl.io/managed-by";
    public static final String LABEL_ORG_ID = "portal.rhcl.io/org-id";
    public static final String LABEL_APP_ID = "portal.rhcl.io/app-id";
    public static final String LABEL_API_SLUG = "portal.rhcl.io/api-slug";
    public static final String LABEL_TIER = "portal.rhcl.io/tier";

    public static final String MANAGED_BY_VALUE = "portalapi";

    public static final String ANN_SLUG = "portal.rhcl.io/slug";
    public static final String ANN_CATEGORY = "portal.rhcl.io/category";
    public static final String ANN_DEPARTMENT = "portal.rhcl.io/department";
    public static final String ANN_CONTACT = "portal.rhcl.io/contact";
    public static final String ANN_LIFECYCLE = "portal.rhcl.io/lifecycle";
    public static final String ANN_PROTOCOL = "portal.rhcl.io/protocol";
    public static final String ANN_SLA = "portal.rhcl.io/sla";
    public static final String ANN_MODEL_ID = "portal.rhcl.io/model-id";
    public static final String ANN_CONTEXT_WINDOW = "portal.rhcl.io/context-window";
    public static final String ANN_CAPABILITIES = "portal.rhcl.io/capabilities";

    public static final String ANN_OWNER_SUB = "portal.rhcl.io/owner-sub";
    public static final String ANN_OWNER_EMAIL = "portal.rhcl.io/owner-email";
    public static final String ANN_APP_NAME = "portal.rhcl.io/app-name";
    public static final String ANN_APP_DESCRIPTION = "portal.rhcl.io/app-description";
    public static final String ANN_ENVIRONMENT = "portal.rhcl.io/environment";
    public static final String ANN_KEY_PREVIEW = "portal.rhcl.io/key-preview";
    public static final String ANN_ROTATED_AT = "portal.rhcl.io/rotated-at";

    public static final ResourceDefinitionContext API_PRODUCT = new ResourceDefinitionContext.Builder()
            .withGroup("devportal.kuadrant.io")
            .withVersion("v1alpha1")
            .withKind("APIProduct")
            .withPlural("apiproducts")
            .withNamespaced(true)
            .build();

    public static final ResourceDefinitionContext API_KEY = new ResourceDefinitionContext.Builder()
            .withGroup("devportal.kuadrant.io")
            .withVersion("v1alpha1")
            .withKind("APIKey")
            .withPlural("apikeys")
            .withNamespaced(true)
            .build();

    public static final ResourceDefinitionContext AUTH_POLICY = new ResourceDefinitionContext.Builder()
            .withGroup("kuadrant.io")
            .withVersion("v1")
            .withKind("AuthPolicy")
            .withPlural("authpolicies")
            .withNamespaced(true)
            .build();

    public static final ResourceDefinitionContext RATE_LIMIT_POLICY = new ResourceDefinitionContext.Builder()
            .withGroup("kuadrant.io")
            .withVersion("v1")
            .withKind("RateLimitPolicy")
            .withPlural("ratelimitpolicies")
            .withNamespaced(true)
            .build();

    public static final ResourceDefinitionContext TOKEN_RATE_LIMIT_POLICY = new ResourceDefinitionContext.Builder()
            .withGroup("kuadrant.io")
            .withVersion("v1alpha1")
            .withKind("TokenRateLimitPolicy")
            .withPlural("tokenratelimitpolicies")
            .withNamespaced(true)
            .build();

    public static final ResourceDefinitionContext PLAN_POLICY = new ResourceDefinitionContext.Builder()
            .withGroup("extensions.kuadrant.io")
            .withVersion("v1alpha1")
            .withKind("PlanPolicy")
            .withPlural("planpolicies")
            .withNamespaced(true)
            .build();

    public static final ResourceDefinitionContext HTTP_ROUTE = new ResourceDefinitionContext.Builder()
            .withGroup("gateway.networking.k8s.io")
            .withVersion("v1")
            .withKind("HTTPRoute")
            .withPlural("httproutes")
            .withNamespaced(true)
            .build();

    public static final ResourceDefinitionContext GRPC_ROUTE = new ResourceDefinitionContext.Builder()
            .withGroup("gateway.networking.k8s.io")
            .withVersion("v1")
            .withKind("GRPCRoute")
            .withPlural("grpcroutes")
            .withNamespaced(true)
            .build();

    public static final ResourceDefinitionContext GATEWAY = new ResourceDefinitionContext.Builder()
            .withGroup("gateway.networking.k8s.io")
            .withVersion("v1")
            .withKind("Gateway")
            .withPlural("gateways")
            .withNamespaced(true)
            .build();

    private RhclResourceDefinitions() {
    }
}
