package live.curricula.api.rdf;

import static org.junit.jupiter.api.Assertions.*;
import static live.curricula.api.rdf.FormalEvidenceCatalog.Availability.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.io.TempDir;
import live.curricula.api.catalog.JenaKnowledgeCatalog;
import tools.jackson.databind.json.JsonMapper;

class FormalEvidenceIntegrationTests {
    static final String COMMIT="fabcb3662459f52c7f192c5790c7e7718a3f1ef8";
    static final String CANONICAL="57269f00045e7840659ce529448da78bbe3fc6400df4de8053a9dbe9a7b26da2";
    static final String GENERATION="b48fba25cd30777f713149938bfdd524fba614950e2dba89716a97203295ab90";
    static final String PROJECTION="6975ef7d5a043841acf92ec1896dd15386b05fc959e38794506bdbae052430bb";
    static final String C=RdfReleaseStore.BASE+"concept/";
    @TempDir Path temp;

    private Path fixture(String env) {
        String value=System.getenv(env);
        Assumptions.assumeTrue(value!=null,"Set "+env+" to the pinned real fixture");
        Path path=Path.of(value);
        assertTrue(Files.isDirectory(path));
        return path;
    }
    private FormalEvidenceCatalog open(Path projection) throws IOException {
        return FormalEvidenceCatalog.open(projection,PROJECTION,CANONICAL,GENERATION);
    }
    @Test void importsActualCanonicalRelease() throws Exception {
        Path canonical=fixture("CURRICULA_RDF_FIXTURE_RC5");
        try(var store=new RdfReleaseStore(temp.resolve("canonical"))){
            var p=store.ingest(canonical,CANONICAL,COMMIT);
            assertEquals(3203,p.concepts());
            assertEquals(CANONICAL,p.manifestSha256());
            assertEquals("1.1.0",p.version());
            var cat=new JenaKnowledgeCatalog(store);
            assertTrue(cat.findBySlug("kruskal-s-algorithm").isPresent());
            assertTrue(cat.findBySlug("dpll-algorithm").isPresent());
            assertFalse(cat.search("Kruskal",20).isEmpty());
            assertFalse(new RdfKnowledgeExplorer(store).relationships(C+"kruskal-s-algorithm","asserted",100).isEmpty());
        }
        try(var reopened=new RdfReleaseStore(temp.resolve("canonical"))){
            assertEquals(CANONICAL,reopened.status().manifestSha256());
        }
    }

    @Test void realReviewedEvidenceAndCrossFoundationNavigation() throws Exception {
        Path canonical=fixture("CURRICULA_RDF_FIXTURE_RC5");
        Path projection=fixture("CURRICULA_FORMAL_FIXTURE_RC5");
        var formal=open(projection);
        assertEquals(918654,formal.publication().corpusDeclarations());
        assertEquals(395,formal.publication().projectedDeclarations());
        assertEquals(469,formal.publication().reviewedAlignments());
        assertEquals(353,formal.publication().reviewedConcepts());
        try(var store=new RdfReleaseStore(temp.resolve("store"))){
            assertEquals(FORMAL_UNAVAILABLE,formal.evidence(store,C+"kruskal-s-algorithm",0,10).availability());
            store.ingest(canonical,CANONICAL,COMMIT);
            var kruskal=formal.evidence(store,C+"kruskal-s-algorithm",0,100);
            assertEquals(AVAILABLE,kruskal.availability());
            assertTrue(kruskal.items().stream().anyMatch(a->a.role().equals("implementation")&&a.revisionId().endsWith("/Kruskal.kruskal")));
            assertTrue(kruskal.items().stream().anyMatch(a->a.role().equals("correctness")&&a.revisionId().endsWith("/Kruskal.kruskal_spans")));
            assertEquals(1,formal.evidence(store,C+"kruskal-s-algorithm",1,1).items().size());
            assertEquals(kruskal.total(),formal.evidence(store,C+"kruskal-s-algorithm",1,1).total());
            var theorem=kruskal.items().stream().filter(a->a.revisionId().endsWith("/Kruskal.kruskal_optimal")).findFirst().orElseThrow();
            var detail=formal.declaration(store,theorem.revisionId()).declaration();
            assertEquals("theorem",detail.path("kind").asText());
            assertEquals("compiled-theorem-with-body",detail.path("verification_status").asText());
            assertTrue(detail.path("source_url").asText().contains("/blob/0fbb65f2072e5cea340e1f69e0bdcd57cd56945b/"));
            assertFalse(detail.has("dependencies"));
            var deps=formal.dependencies(store,theorem.revisionId(),0,1);
            assertEquals(1,deps.items().size());
            assertTrue(deps.total()>1);
            assertTrue(formal.dependencies(store,theorem.revisionId(),0,100).items().stream().anyMatch(d->!d.inReviewedProjection()));
            var conjecture=formal.evidence(store,C+"p-versus-np-separation-conjecture",0,10).items().getFirst();
            var statement=formal.declaration(store,conjecture.revisionId()).declaration();
            assertEquals("source-reported-open",statement.path("mathematical_status").asText());
            assertEquals("direct-admitted-dependency",statement.path("verification_status").asText());
            assertTrue(statement.path("direct_admission").asBoolean());
            assertTrue(formal.dependencies(store,conjecture.revisionId(),0,100).items().stream()
                    .anyMatch(d->!d.referenceStatus().equals("imported")&&!d.inReviewedProjection()));
            assertTrue(formal.dependencies(store,conjecture.revisionId(),0,100).items().stream()
                    .anyMatch(d->d.predicate().endsWith("/formalUsesAxiom")));
            for(String slug:ListOfExamples.VALUES){
                assertEquals(AVAILABLE,formal.evidence(store,C+slug,0,100).availability(),slug);
            }
            assertEquals(Set.of("Lean 4","Rocq"),systems(formal,store,"many-one-reduction"));
            assertEquals(Set.of("Lean 4","Metamath"),systems(formal,store,"cartesian-product"));
            assertEquals(NO_REVIEWED_EVIDENCE,formal.evidence(store,C+"dpll-algorithm",0,10).availability());
            assertTrue(new JenaKnowledgeCatalog(store).findBySlug("dpll-algorithm").isPresent());
            assertEquals(UNKNOWN_CONCEPT,formal.evidence(store,C+"synthetic-nonexistent",0,10).availability());
            assertEquals(NOT_IN_PROJECTION,formal.declaration(store,RdfReleaseStore.BASE+"formal/synthetic-missing").availability());
            assertThrows(IllegalArgumentException.class,()->formal.evidence(store,C+"kruskal-s-algorithm",0,101));

            // Check every real reviewed alignment and its exact fingerprint against the live canonical store.
            var all=JsonMapper.builder().build().readTree(Files.readAllBytes(projection.resolve("reviewed.json")));
            for(var link:all.path("alignments")){
                var results=formal.evidence(store,link.path("concept").asText(),0,100);
                assertTrue(results.items().stream().anyMatch(a->a.id().equals(link.path("id").asText())));
                var resolved=formal.declaration(store,link.path("revision_id").asText());
                assertEquals(AVAILABLE,resolved.availability());
                assertEquals(link.path("fingerprint").asText(),resolved.declaration().path("statement_fingerprint").asText());
            }
            // Synthetic publication metadata change: same valid RDF, different
            // independently pinned canonical identity. No scientific data is invented.
            Path alternative=Files.createDirectory(temp.resolve("incompatible"));
            try(var files=Files.list(canonical)){
                for(Path file:files.toList()) Files.copy(file,alternative.resolve(file.getFileName()));
            }
            var json=JsonMapper.builder().build();
            Path manifest=alternative.resolve("manifest.json");
            var altered=(tools.jackson.databind.node.ObjectNode)json.readTree(Files.readAllBytes(manifest));
            altered.put("version","synthetic-incompatible");
            Files.writeString(manifest,json.writeValueAsString(altered));
            store.ingest(alternative,RdfReleaseVerifier.sha256(manifest),COMMIT);
            assertEquals(INCOMPATIBLE_PUBLICATION,formal.evidence(store,C+"kruskal-s-algorithm",0,10).availability());
            assertEquals(INCOMPATIBLE_PUBLICATION,formal.declaration(store,theorem.revisionId()).availability());
            assertTrue(new JenaKnowledgeCatalog(store).findBySlug("kruskal-s-algorithm").isPresent());
            store.rollback();
            assertEquals(AVAILABLE,formal.evidence(store,C+"kruskal-s-algorithm",0,10).availability());
        }
    }
    private Set<String> systems(FormalEvidenceCatalog formal,RdfReleaseStore store,String slug){
        Set<String> result=new HashSet<>();
        for(var a:formal.evidence(store,C+slug,0,100).items())
            result.add(formal.declaration(store,a.revisionId()).declaration().path("formal_system").asText());
        return result;
    }
    private static class ListOfExamples {
        static final String[] VALUES={"word-ram-machine","singleton-bound","boolean-circuit-satisfiability",
                "many-one-reduction","cartesian-product"};
    }
    @Test void rejectCorruptionWrongPinsAndMissingArtifacts() throws Exception {
        Path projection=fixture("CURRICULA_FORMAL_FIXTURE_RC5");
        assertThrows(IOException.class,()->FormalEvidenceCatalog.open(projection,PROJECTION,"0".repeat(64),GENERATION));
        assertThrows(IOException.class,()->FormalEvidenceCatalog.open(projection,PROJECTION,CANONICAL,"0".repeat(64)));
        assertThrows(IOException.class,()->FormalEvidenceCatalog.open(projection,"0".repeat(64),CANONICAL,GENERATION));
        Path copy=Files.createDirectory(temp.resolve("corrupt"));
        try(var files=Files.list(projection)){
            for(Path file:files.toList()) Files.copy(file,copy.resolve(file.getFileName()));
        }
        Files.writeString(copy.resolve("reviewed.json"),"{}");
        assertThrows(IOException.class,()->open(copy));
        Files.delete(copy.resolve("reviewed.json"));
        assertThrows(IOException.class,()->open(copy));
    }
}
