package live.curricula.api.http;

import live.curricula.api.rdf.FormalKnowledgeService;
import live.curricula.api.rdf.NativeDeclarationCatalog;
import static live.curricula.api.rdf.FormalEvidenceCatalog.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public final class FormalKnowledgeController {
    private final FormalKnowledgeService formal;
    public FormalKnowledgeController(FormalKnowledgeService formal){this.formal=formal;}
    public record Scoped<T>(String scope,Publication projection,T result) {}
    private static int status(Availability a){
        return switch(a){
            case AVAILABLE,NO_REVIEWED_EVIDENCE -> 200;
            case NOT_IN_PROJECTION,UNKNOWN_CONCEPT -> 404;
            case INCOMPATIBLE_PUBLICATION -> 409;
            case FORMAL_UNAVAILABLE -> 503;
        };
    }
    private <T> ResponseEntity<Scoped<T>> respond(Availability a,T value){
        return ResponseEntity.status(status(a)).body(new Scoped<>(SCOPE,formal.loadedPublication(),value));
    }
    @GetMapping("/knowledge/formal/publication")
    public FormalKnowledgeService.Status publication(){return formal.status();}
    @GetMapping("/knowledge/formal/evidence")
    public ResponseEntity<Scoped<Page<Evidence>>> evidence(@RequestParam String concept,
            @RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="25") int limit){
        var r=formal.evidence(concept,offset,limit);return respond(r.availability(),r);
    }
    @GetMapping("/concepts/{slug}/formal")
    public ResponseEntity<Scoped<ConceptEvidence>> summary(@PathVariable String slug){
        var r=formal.summary(slug);return respond(r.availability(),r);
    }
    @GetMapping("/knowledge/formal/summary")
    public ResponseEntity<Scoped<ConceptEvidence>> summaryByIri(@RequestParam String concept){
        var r=formal.summary(concept);return respond(r.availability(),r);
    }
    @GetMapping("/knowledge/formal/declaration")
    public ResponseEntity<Scoped<DeclarationResult>> declaration(@RequestParam String revision){
        var r=formal.declaration(revision);return respond(r.availability(),r);
    }
    @GetMapping("/knowledge/formal/dependencies")
    public ResponseEntity<Scoped<Page<Dependency>>> dependencies(@RequestParam String revision,
            @RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="25") int limit){
        var r=formal.dependencies(revision,offset,limit);return respond(r.availability(),r);
    }
    @GetMapping("/knowledge/formal/search")
    public ResponseEntity<Scoped<Page<DeclarationSummary>>> search(@RequestParam(required=false) String q,
            @RequestParam(required=false) String source,@RequestParam(required=false) String system,
            @RequestParam(required=false) String kind,@RequestParam(required=false) String concept,
            @RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="25") int limit){
        var r=formal.search(q,source,system,kind,concept,offset,limit);return respond(r.availability(),r);
    }

    @GetMapping("/knowledge/formal/native-declaration")
    public ResponseEntity<NativeDeclarationCatalog.Result> nativeDeclaration(@RequestParam String revision){
        var r=formal.nativeDeclaration(revision);
        int status=switch(r.availability()){
            case FOUND_NATIVE_DECLARATION->200;
            case NOT_IN_SELECTED_SHARDS->404;
            case INCOMPATIBLE_PUBLICATION->409;
            case LOCAL_PARTITION_UNAVAILABLE,FORMAL_UNAVAILABLE->503;
        };
        return ResponseEntity.status(status).body(r);
    }
}
