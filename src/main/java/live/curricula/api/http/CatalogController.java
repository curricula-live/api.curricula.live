package live.curricula.api.http;

import java.util.List;
import live.curricula.api.catalog.ConceptSummary;
import live.curricula.api.catalog.JenaKnowledgeCatalog;
import live.curricula.api.catalog.KnowledgeCatalog;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
public class CatalogController {
    private final KnowledgeCatalog catalog;

    private final live.curricula.api.rdf.FormalKnowledgeService formal;
    public CatalogController(KnowledgeCatalog catalog, live.curricula.api.rdf.FormalKnowledgeService formal) {
        this.catalog = catalog; this.formal=formal;
    }

    @GetMapping("/status")
    public Status status() {
        var formalStatus=formal.status();
        boolean available=catalog.available();
        return new Status("curricula-api", available ? "rdf-active" : "bootstrap", available,
                formalStatus.canonicalAvailable(),formalStatus.availability());
    }

    @GetMapping("/concepts")
    public List<ConceptSummary> concepts(@RequestParam(defaultValue = "25") int limit,
                                         @RequestParam(defaultValue = "0") int offset,
                                         @RequestParam(required = false) String domain) {
        checkLimit(limit);
        if (offset < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "offset cannot be negative");
        return ((JenaKnowledgeCatalog)catalog).browse(domain, offset, limit);
    }

    @GetMapping("/concepts/{slug}")
    public ConceptSummary concept(@PathVariable String slug) {
        return catalog.findBySlug(slug).orElseThrow(
            () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Concept not found"));
    }

    @GetMapping("/search")
    public SearchResults search(@RequestParam(required = false) String q,
                                @RequestParam(defaultValue = "25") int limit,
                                @RequestParam(required = false) String producer) {
        if (q == null || q.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Query must not be blank");
        }
        checkLimit(limit);
        var page = ((JenaKnowledgeCatalog) catalog).searchPage(q.trim(), limit, producer);
        return new SearchResults(q.trim(), page.concepts(), page.suggestion());
    }

    private static void checkLimit(int limit) {
        if (limit < 1 || limit > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be between 1 and 100");
        }
    }

    public record Status(String service, String stage, boolean knowledgeAvailable, boolean formalSciencesAvailable,
            live.curricula.api.rdf.FormalEvidenceCatalog.Availability formalEvidenceAvailability) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record SearchResults(String query, List<ConceptSummary> concepts, String suggestion) {}
}
