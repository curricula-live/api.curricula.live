package live.curricula.api.catalog;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import tools.jackson.databind.json.JsonMapper;
import live.curricula.api.rdf.RdfOntologyRegistry;
import org.apache.jena.datatypes.TypeMapper;
import org.apache.jena.query.Dataset;
import org.apache.jena.query.DatasetFactory;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.DCTerms;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.Test;

/** Fixture-only review states for exercising the publication boundary. */
class ScientificArticleProjectionTests {
    private static final RdfOntologyRegistry.Producer PRODUCER = RdfOntologyRegistry.FORMAL_SCIENCES;
    private static final String BASE = PRODUCER.namespace();
    private static final String CONCEPT = BASE + "concept/synthetic";
    private static final String DIGEST = "a".repeat(64);
    private static final String SOURCE = "https://example.test/fixture-source";
    private static final String PROV = "http://www.w3.org/ns/prov#";

    @Test
    void bindsReviewedRecordsToTheirConceptAndSelectedPublication() {
        try (var fixture = new Fixture()) {
            fixture.record("approved", "editorial-candidate", "");
            fixture.record("candidate", "editorial-candidate", "");
            fixture.record("wrong-release", "editorial-candidate", ", \"manifestSha256\": \"" + "b".repeat(64) + "\"");
            fixture.record("wrong-owner", "editorial-candidate", "")
                    .removeAll(DCTerms.subject).addProperty(DCTerms.subject, fixture.model.getResource(BASE + "concept/other"));
            fixture.record("wrong-source", "editorial-candidate", "")
                    .removeAll(DCTerms.source).addProperty(DCTerms.source, fixture.model.getResource("https://example.test/other"));

            var result = fixture.read();
            assertEquals(CONCEPT, result.article().conceptIri());
            assertEquals(DIGEST, result.article().manifestSha256());
            assertEquals(BASE + "article/approved", result.article().entries().getFirst().get("id").asText());
            assertEquals(1, result.review().projected());
            assertEquals(Map.of("awaiting-authorized-approval", 1), result.review().withheldByReviewState());
            assertEquals(3, result.review().invalid());
        }
    }

    @Test
    void requiresCheckedDerivationWithLocalRuleAndPremiseAndValidNotation() {
        try (var fixture = new Fixture()) {
            Resource rule = fixture.model.getResource(BASE + "rule/fixture").addProperty(DCTerms.description, "Example rule");
            Resource witness = fixture.model.getResource(BASE + "witness/fixture");
            var candidate = fixture.record("checked", "editorial-candidate", """
                    , "expression": {"op":"ge","args":[{"op":"symbol","value":"n"},{"op":"number","value":"0"}]},
                      "derivation": {"status":"checked","ruleIri":"%s","ruleLabel":"Example rule",
                        "premises":[{"assertionIri":"%s","text":"Recorded witness"}]}
                    """.formatted(rule.getURI(), witness.getURI()), "proposition", "conditional");
            candidate.addProperty(fixture.model.getProperty(PROV + "wasGeneratedBy"), rule)
                    .addProperty(fixture.model.getProperty(PROV + "wasDerivedFrom"), witness);
            fixture.record("invalid-notation", "editorial-candidate",
                    ", \"expression\": {\"op\":\"symbol\", \"value\":\"<script>\"}");

            assertNull(fixture.read().article());
            assertEquals(2, fixture.read().review().invalid());
            witness.addProperty(DCTerms.description, "Recorded witness");
            var result = fixture.read();
            assertEquals("ge", result.article().entries().getFirst().get("expression").get("op").asText());
            assertEquals(1, result.review().invalid());
            rule.removeAll(DCTerms.description);
            assertNull(fixture.read().article());
        }
    }

    @Test
    void rdfStateCannotAuthorizeItselfAndAbsentLedgerWithholdsAll() {
        try (var fixture = new Fixture()) {
            fixture.record("self-approved", "published-reviewed", "");
            fixture.record("approved", "editorial-candidate", "");
            assertNull(fixture.read(ScientificArticleAuthorizations.none()).article());
            var result = fixture.read();
            assertEquals(1, result.article().entries().size());
            assertEquals("published-reviewed", result.article().entries().getFirst().get("reviewState").asText());
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final Dataset dataset = DatasetFactory.createTxnMem();
        private final Model model = dataset.getNamedModel(PRODUCER.graphIri("provenance"));

        Resource record(String name, String review, String extra) {
            return record(name, review, extra, "definition", "descriptive");
        }

        Resource record(String name, String review, String extra, String kind, String scope) {
            var record = model.getResource(BASE + "article/" + name);
            var concept = model.getResource(CONCEPT);
            var source = model.getResource(SOURCE);
            var link = model.getProperty(BASE + "vocab/hasScientificCharacterisation");
            concept.addProperty(link, record);
            model.getResource(BASE + "assertion/" + name).addProperty(RDF.type, RDF.Statement)
                    .addProperty(RDF.subject, concept).addProperty(RDF.predicate, link)
                    .addProperty(RDF.object, record).addProperty(DCTerms.source, source)
                    .addProperty(model.getProperty(PROV + "wasDerivedFrom"), record);
            String entry = """
                    {"id":"%s","conceptIri":"%s","kind":"%s","title":"Fixture","claimScope":"%s",
                     "scopeNote":"Fixture scope","text":"Fixture text","reviewState":"%s","sourceIri":"%s"%s}
                    """.formatted(record.getURI(), CONCEPT, kind, scope, review, SOURCE, extra);
            var json = TypeMapper.getInstance().getSafeTypeByName(RDF.uri + "JSON");
            return record.addProperty(DCTerms.subject, concept).addProperty(DCTerms.source, source)
                    .addLiteral(model.getProperty(BASE + "vocab/scientificArticleEntry"), model.createTypedLiteral(entry, json));
        }

        ScientificArticleProjection.Result read() {
            // Generated in-memory only, never persisted or supplied to the production runtime.
            var mapper = JsonMapper.builder().build();
            var root = mapper.createObjectNode().put("manifestSha256", DIGEST)
                    .put("authorizationState", "authorized").put("proposalOnly", false);
            var records = root.putArray("authorizations");
            var payload = model.getProperty(BASE + "vocab/scientificArticleEntry");
            model.listStatements(null, payload, (org.apache.jena.rdf.model.RDFNode) null).forEachRemaining(statement -> {
                var entry = mapper.readTree(statement.getString());
                String id = entry.path("id").asText();
                if (id.endsWith("/candidate") || id.endsWith("/self-approved")) return;
                records.addObject().put("entryIri", id).put("conceptIri", CONCEPT).put("manifestSha256", DIGEST)
                        .put("entryContentSha256", ScientificArticleAuthorizations.contentHash(entry))
                        .put("decision", "approved").put("proposedDecision", "accepted").put("approverIdentity", "unit-test");
            });
            byte[] bytes = mapper.writeValueAsBytes(root);
            return read(ScientificArticleAuthorizations.parse(bytes, ScientificArticleAuthorizations.sha256(bytes)));
        }

        ScientificArticleProjection.Result read(ScientificArticleAuthorizations authorizations) {
            return dataset.calculateRead(() -> ScientificArticleProjection.read(dataset, PRODUCER, CONCEPT, DIGEST, authorizations));
        }

        @Override public void close() { dataset.close(); }
    }
}
