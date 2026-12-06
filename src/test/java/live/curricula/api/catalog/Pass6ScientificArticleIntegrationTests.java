package live.curricula.api.catalog;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Map;
import java.util.TreeMap;
import live.curricula.api.rdf.RdfOntologyRegistry;
import live.curricula.api.education.RdfEducationCatalog;
import live.curricula.api.rdf.RdfReleaseStore;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class Pass6ScientificArticleIntegrationTests {
    private static final String MANIFEST = "e5b133d4f6ab984725599aac21a866b4017ba62e4d3195acdd23b73351b9c401";
    private static final String COMMIT = "8be281e8e6c544128176d6fa344fce9f1755c053";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @TempDir Path temp;

    @Test void allRealRdfRecordsRequireExactAuthorizationAndMatchPythonContentHashes() throws Exception {
        String dist = System.getenv("CURRICULA_PASS6_DIST");
        String hashFile = System.getenv("CURRICULA_PASS6_ENTRY_HASHES");
        Assumptions.assumeTrue(dist != null && hashFile != null,
                "Set CURRICULA_PASS6_DIST and CURRICULA_PASS6_ENTRY_HASHES to pinned publication and independently computed hashes");
        var hashes = JSON.readTree(Files.readAllBytes(Path.of(hashFile)));
        assertEquals(139, hashes.size());
        var envelope = JSON.createObjectNode().put("manifestSha256", MANIFEST)
                .put("authorizationState", "authorized").put("proposalOnly", false);
        var approvals = envelope.putArray("authorizations");
        var concepts = new HashSet<String>();
        var expected = new TreeMap<String, String>();
        for (var row : hashes) {
            String id = row.path("id").asText(), concept = row.path("conceptIri").asText();
            concepts.add(concept);
            assertNull(expected.put(id, row.path("entryContentSha256").asText()));
            // Fixture-only authorization in test process memory. Intentionally tries all
            // 139 candidates to demonstrate that holds and S001 corrections remain excluded.
            approvals.addObject().put("entryIri", id).put("conceptIri", concept)
                    .put("manifestSha256", MANIFEST).put("entryContentSha256", expected.get(id))
                    .put("decision", "approved").put("proposedDecision", "accepted").put("approverIdentity", "integration-test-only");
        }
        assertEquals(116, concepts.size());
        var bytes = JSON.writeValueAsBytes(envelope);
        var auth = ScientificArticleAuthorizations.parse(bytes, ScientificArticleAuthorizations.sha256(bytes));
        try (var store = new RdfReleaseStore(temp.resolve("pass6"))) {
            assertEquals(4252, store.ingest(Path.of(dist), MANIFEST, COMMIT).concepts());
            var producer = RdfOntologyRegistry.FORMAL_SCIENCES;
            store.read(dataset -> {
                var graph = dataset.getNamedModel(producer.graphIri("provenance"));
                var payload = graph.getProperty(producer.namespace() + "vocab/scientificArticleEntry");
                var found = new HashSet<String>();
                var rows = graph.listStatements(null, payload, (org.apache.jena.rdf.model.RDFNode) null);
                try {
                    rows.forEachRemaining(row -> {
                        var entry = JSON.readTree(row.getString());
                        String id = row.getSubject().getURI();
                        assertTrue(found.add(id), id);
                        assertEquals(expected.get(id), ScientificArticleAuthorizations.contentHash(entry), id);
                    });
                } finally { rows.close(); }
                assertEquals(expected.keySet(), found);
                return null;
            });
            var locked = new JenaKnowledgeCatalog(store);
            var fixture = new JenaKnowledgeCatalog(store, RdfOntologyRegistry.DEFAULT, auth);
            int projected = 0, withheld = 0, invalid = 0;
            var rendererFixtures = JSON.createObjectNode().put("fixtureOnly", true).put("manifestSha256", MANIFEST);
            var fixtureCases = rendererFixtures.putObject("cases");
            var problems = new TreeMap<String, Object>();
            for (String concept : concepts) {
                var unapproved = locked.documentation(concept).orElseThrow();
                assertEquals(MANIFEST, unapproved.manifestSha256());
                assertNull(unapproved.scientificArticle(), concept);
                var approved = fixture.documentation(concept).orElseThrow();
                var review = approved.scientificArticleReview();
                projected += review.projected();
                invalid += review.invalid();
                withheld += review.withheldByReviewState().values().stream().mapToInt(Integer::intValue).sum();
                if (review.invalid() != 0) problems.put(concept, review);
                if (approved.scientificArticle() != null) {
                    for (var entry : approved.scientificArticle().entries())
                        assertEquals("published-reviewed", entry.path("reviewState").asText());
                    fixtureCases.set(concept, JSON.valueToTree(approved));
                }
            }
            System.out.printf("Pass 6 concepts=%d candidateRecords=%d projected=%d withheld=%d invalid=%d%n",
                    concepts.size(), expected.size(), projected, withheld, invalid);
            assertEquals(Map.of(), problems);
            assertEquals(70, projected);
            assertEquals(69, withheld);
            assertTrue(locked.documentation(producer.namespace() + "concept/program-assignment").orElseThrow()
                    .contextualReferences().stream().anyMatch(r -> "scientific-cross-reference".equals(r.kind())
                        && r.conceptIri().endsWith("/programming-expression")));
            assertTrue(locked.documentation(producer.namespace() + "concept/stack-pop").orElseThrow()
                    .contextualReferences().stream().anyMatch(r -> "recommended-learning-context".equals(r.kind())
                        && r.conceptIri().endsWith("/stack-data-structure")));
            var placementConcepts = store.read(dataset -> {
                var graph = dataset.getNamedModel(producer.graphIri("provenance"));
                var found = new HashSet<String>();
                var rows = graph.listResourcesWithProperty(org.apache.jena.vocabulary.DCTerms.type, "curriculum-placement");
                try {
                    rows.forEachRemaining(row -> found.add(row.getPropertyResourceValue(org.apache.jena.vocabulary.RDF.subject).getURI()));
                } finally { rows.close(); }
                return found;
            });
            var education = new RdfEducationCatalog(store, RdfOntologyRegistry.DEFAULT, "formal-sciences");
            int placements = 0;
            for (String concept : placementConcepts) {
                var rows = education.context(concept).curriculumMappings();
                assertTrue(rows.stream().allMatch(row -> row.sourceIri() != null && row.sourceIri().startsWith("https://")), concept);
                placements += rows.size();
            }
            assertEquals(97, placements);
            System.out.printf("Verified curriculum placements=%d%n", placements);
            // Optional renderer-only output; not an authorization file, marked synthetic at envelope level.
            String fixturePath = System.getenv("CURRICULA_PASS6_RENDERER_FIXTURES");
            if (fixturePath != null) Files.write(Path.of(fixturePath), JSON.writeValueAsBytes(rendererFixtures));
        }
    }
}
