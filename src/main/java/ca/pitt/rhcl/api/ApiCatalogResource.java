package ca.pitt.rhcl.api;

import ca.pitt.rhcl.model.ApiProductDto;
import ca.pitt.rhcl.model.CatalogResponseDto;
import ca.pitt.rhcl.rhcl.RhclCatalogService;
import jakarta.inject.Inject;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

import java.util.List;
import java.util.Map;

@Path("/api/v1/apis")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "API Catalog", description = "Discover published RHCL 1.5 APIs and vLLM models from OpenShift")
public class ApiCatalogResource {

    private final RhclCatalogService catalogService;

    @Inject
    public ApiCatalogResource(RhclCatalogService catalogService) {
        this.catalogService = catalogService;
    }

    @GET
    @Operation(summary = "List published RHCL APIs and models", description = "Returns published APIProducts discovered from opted-in namespaces along with catalog filter facets and stats.")
    public CatalogResponseDto listApis(
            @QueryParam("category") String category,
            @QueryParam("authType") String authType,
            @QueryParam("lifecycle") String lifecycle,
            @QueryParam("protocol") String protocol,
            @QueryParam("q") String query,
            @QueryParam("refresh") @DefaultValue("false") boolean refresh
    ) {
        List<ApiProductDto> all = catalogService.listApis(refresh);
        List<ApiProductDto> filtered = catalogService.filterApis(all, category, authType, lifecycle, protocol, query);
        return new CatalogResponseDto(filtered, catalogService.buildMeta(all));
    }

    @GET
    @Path("/{slug}")
    @Operation(summary = "Get a single API or model by slug")
    public ApiProductDto getApiBySlug(
            @PathParam("slug") String slug,
            @QueryParam("refresh") @DefaultValue("false") boolean refresh
    ) {
        return catalogService.findBySlug(slug, refresh)
                .orElseThrow(() -> new NotFoundException("API product not found: " + slug));
    }

    @POST
    @Path("/refresh")
    @Operation(summary = "Invalidate catalog cache and force immediate OpenShift rediscovery")
    public Map<String, Object> refreshCatalog() {
        catalogService.invalidateCache();
        List<ApiProductDto> apis = catalogService.listApis(true);
        return Map.of("refreshed", true, "count", apis.size());
    }
}
