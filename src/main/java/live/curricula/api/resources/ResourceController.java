package live.curricula.api.resources;

import live.curricula.api.catalog.JenaKnowledgeCatalog;
import live.curricula.api.rdf.RdfOntologyRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/concepts")
public final class ResourceController {
    private final JenaKnowledgeCatalog concepts;
    private final ResourceIndex index;
    private final live.curricula.api.rdf.RdfQueryStore releases;
    public ResourceController(JenaKnowledgeCatalog concepts,ResourceIndex index, live.curricula.api.rdf.RdfQueryStore releases) {
        this.concepts=concepts; this.index=index; this.releases=releases;
    }
    @GetMapping("/by-iri/resources")
    public ResourceIndex.Page resources(@RequestParam String iri,
            @RequestParam(required=false) String provider,@RequestParam(required=false) ResourceIndex.Kind type,
            @RequestParam(required=false) String language,@RequestParam(required=false) String difficulty,
            @RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="12") int limit) {
        RdfOntologyRegistry.requireAbsoluteIri(iri);
        if(concepts.findByIri(iri).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Concept not found");
        if(offset<0 || offset>100_000 || limit<1 || limit>100 ||
           provider!=null && !provider.matches("[a-z][a-z0-9-]{0,40}") || language!=null && !language.matches("[a-z]{2,3}(?:-[A-Z]{2})?") || difficulty!=null && (difficulty.isBlank() || difficulty.length()>60))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid resource query");
        if(!index.compatible(releases.status().manifestSha256()))
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Resource index needs requalification against active ontology");
        return index.query(iri,provider,type,language,difficulty,offset,limit);
    }
}
