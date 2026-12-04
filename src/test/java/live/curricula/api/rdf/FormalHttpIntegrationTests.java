package live.curricula.api.rdf;

import static org.junit.jupiter.api.Assertions.*;
import static live.curricula.api.rdf.FormalEvidenceIntegrationTests.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import live.curricula.api.CurriculaApiApplication;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class FormalHttpIntegrationTests {
    @TempDir Path temp;
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final HttpClient CLIENT=HttpClient.newHttpClient();
    static final String P="/api/v1/knowledge/formal/";
    static String enc(String x){return URLEncoder.encode(x,StandardCharsets.UTF_8);}
    static Path fixture(String name){
        String value=System.getenv(name);
        Assumptions.assumeTrue(value!=null,"Missing real fixture "+name);
        var path=Path.of(value).toAbsolutePath();
        assertTrue(Files.isDirectory(path));
        return path;
    }
    ConfigurableApplicationContext boot(Path store,Map<String,String> overrides){
        var args=new ArrayList<>(List.of("--server.port=0","--server.address=127.0.0.1",
                "--CURRICULA_RDF_STORE="+store,"--spring.main.banner-mode=off"));
        overrides.forEach((k,v)->args.add("--"+k+"="+v));
        return new SpringApplicationBuilder(CurriculaApiApplication.class)
                .run(args.toArray(String[]::new));
    }
    Map<String,String> pins(Path dir){
        return new HashMap<>(Map.of("CURRICULA_FORMAL_PROJECTION_DIR",dir.toString(),
                "CURRICULA_FORMAL_PROJECTION_SHA256",PROJECTION,
                "CURRICULA_FORMAL_CANONICAL_SHA256",CANONICAL,
                "CURRICULA_FORMAL_CORPUS_GENERATION",GENERATION));
    }
    Path canonicalStore() throws Exception{
        var store=temp.resolve("canonical-store");
        try(var rdf=new RdfReleaseStore(store)){rdf.ingest(fixture("CURRICULA_RDF_FIXTURE_RC5"),CANONICAL,COMMIT);}
        return store;
    }
    static JsonNode get(ConfigurableApplicationContext app,String path,int status) throws Exception{
        var response=CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+app.getEnvironment().getProperty("local.server.port")+path))
                .GET().build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(status,response.statusCode(),path+" "+response.body());
        return JSON.readTree(response.body());
    }
    @Test void actualHttpQueriesAndConcurrentActivation() throws Exception{
        Path store=canonicalStore();
        Path projection=fixture("CURRICULA_FORMAL_FIXTURE_RC5");
        try(var app=boot(store,pins(projection))){
            assertEquals("AVAILABLE",get(app,P+"publication",200).path("availability").asText());
            assertEquals(469,get(app,P+"publication",200).path("publication").path("reviewedAlignments").asInt());
            var exact=get(app,P+"evidence?concept=kruskal-s-algorithm",200);
            assertEquals("reviewed-evidence-only",exact.path("scope").asText());
            assertEquals(PROJECTION,exact.path("projection").path("projectionManifestSha256").asText());
            assertEquals("reviewed",exact.path("result").path("items").get(0).path("reviewState").asText());
            assertEquals("AVAILABLE",get(app,"/api/v1/status",200).path("formalEvidenceAvailability").asText());
            assertEquals(4,get(app,"/api/v1/concepts/kruskal-s-algorithm/formal",200).path("result").path("reviewedAlignments").asInt());
            for(String slug:List.of("kruskal-s-algorithm","many-one-reduction","cartesian-product","word-ram-machine",
                    "singleton-bound","boolean-circuit-satisfiability","p-versus-np-separation-conjecture")){
                var result=get(app,P+"evidence?concept="+slug,200).path("result");
                assertTrue(result.path("total").asInt()>0,slug);
                for(var evidence:result.path("items")){
                    String id=evidence.path("alignment").path("revisionId").asText();
                    var detail=get(app,P+"declaration?revision="+enc(id),200).path("result").path("declaration");
                    assertEquals(id,detail.path("revision_id").asText());
                    assertTrue(detail.path("source_url").asText().contains(detail.path("revision").asText()));
                    assertFalse(detail.has("dependencies")); assertFalse(detail.has("rdf_shard"));
                    if(slug.startsWith("p-versus-np")){
                        assertEquals("source-reported-open",detail.path("mathematical_status").asText());
                        assertTrue(detail.path("direct_admission").asBoolean());
                    }
                }
            }
            for(var item:Map.of("many-one-reduction",Set.of("Lean 4","Rocq"),
                                "cartesian-product",Set.of("Lean 4","Metamath")).entrySet()){
                Set<String> systems=new HashSet<>();
                Set<String> statements=new HashSet<>();
                var result=get(app,P+"evidence?concept="+item.getKey(),200).path("result");
                for(var row:result.path("items")){
                    systems.add(row.path("declaration").path("formalSystem").asText());
                    var detail=get(app,P+"declaration?revision="+enc(row.path("alignment").path("revisionId").asText()),200)
                            .path("result").path("declaration");
                    statements.add(detail.path("elaborated_type").asText());
                }
                assertEquals(item.getValue(),systems);
                assertTrue(statements.size()>1);
            }
            assertEquals("NO_REVIEWED_EVIDENCE",get(app,P+"evidence?concept=dpll-algorithm",200).path("result").path("availability").asText());
            assertEquals("UNKNOWN_CONCEPT",get(app,P+"evidence?concept=synthetic-missing",404).path("result").path("availability").asText());
            assertEquals("dpll-algorithm",get(app,"/api/v1/concepts/dpll-algorithm",200).path("slug").asText());
            var links=get(app,P+"evidence?concept=kruskal-s-algorithm",200).path("result").path("items");
            String id=links.get(0).path("alignment").path("revisionId").asText();
            var deps=get(app,P+"dependencies?revision="+enc(id)+"&limit=1",200).path("result");
            assertEquals(1,deps.path("items").size());
            String missing=id.substring(0,id.lastIndexOf('/')+1)+"synthetic-missing";
            assertEquals("NOT_IN_PROJECTION",get(app,P+"declaration?revision="+enc(missing),404).path("result").path("availability").asText());
            assertEquals(0,get(app,P+"search?q=synthetic-no-match-xyz",200).path("result").path("total").asInt());
            var p1=get(app,P+"search?system=Lean%204&limit=2",200);
            assertEquals(p1,get(app,P+"search?system=Lean%204&limit=2",200));
            assertNotEquals(p1.path("result").path("items"),get(app,P+"search?system=Lean%204&limit=2&offset=2",200).path("result").path("items"));
            assertEquals(3,get(app,P+"search?concept=many-one-reduction&kind=definition",200).path("result").path("total").asInt());
            for(String path:List.of(P+"search",P+"search?q=x&limit=101",P+"search?q=x&offset=10001",
                    P+"search?q="+"x".repeat(161),P+"declaration?revision=bad",P+"evidence?concept=bad%20iri"))
                get(app,path,400);
            var all=JSON.readTree(Files.readAllBytes(projection.resolve("reviewed.json")));
            Map<String,Set<String>> expected=new TreeMap<>();
            for(var alignment:all.path("alignments"))
                expected.computeIfAbsent(alignment.path("concept").asText(),k->new HashSet<>()).add(alignment.path("id").asText());
            int observed=0;
            for(var entry:expected.entrySet()){
                var result=get(app,P+"evidence?concept="+enc(entry.getKey())+"&limit=100",200).path("result");
                Set<String> actual=new HashSet<>();
                for(var row:result.path("items")) actual.add(row.path("alignment").path("id").asText());
                assertEquals(entry.getValue(),actual);
                observed+=actual.size();
            }
            assertEquals(469,observed);
            // Synthetic publication metadata change, preserving actual RDF bytes.
            Path alternative=Files.createDirectory(temp.resolve("alternative"));
            try(var fs=Files.list(fixture("CURRICULA_RDF_FIXTURE_RC5"))){
                for(var file:fs.toList()) Files.copy(file,alternative.resolve(file.getFileName()));
            }
            var manifest=alternative.resolve("manifest.json");
            var changed=(tools.jackson.databind.node.ObjectNode)JSON.readTree(Files.readAllBytes(manifest));
            changed.put("version","synthetic-incompatible");
            Files.writeString(manifest,JSON.writeValueAsString(changed));
            var rdf=app.getBean(RdfPublications.class);
            try(var executor=Executors.newFixedThreadPool(6)){
                var transition=executor.submit(()->{rdf.ingest("formal-sciences",alternative,RdfReleaseVerifier.sha256(manifest),COMMIT);return null;});
                var requests=new ArrayList<Future<?>>();
                for(int i=0;i<24;i++) requests.add(executor.submit(()->{
                    var response=CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+app.getEnvironment().getProperty("local.server.port")+P+"evidence?concept=kruskal-s-algorithm")).GET().build(),HttpResponse.BodyHandlers.ofString());
                    var r=JSON.readTree(response.body()).path("result");
                    if(response.statusCode()==200) assertEquals(4,r.path("total").asInt());
                    else {assertEquals(409,response.statusCode());assertEquals(0,r.path("items").size());}
                    return null;
                }));
                transition.get();for(var request:requests)request.get();
            }
            get(app,P+"evidence?concept=kruskal-s-algorithm",409);
            get(app,"/api/v1/concepts/kruskal-s-algorithm",200);
            rdf.rollback("formal-sciences");
            get(app,P+"evidence?concept=kruskal-s-algorithm",200);
        }
    }
    @Test void selectedNativeLookupAndMissingPartition() throws Exception{
        var store=canonicalStore();
        var projection=fixture("CURRICULA_FORMAL_FIXTURE_RC5");
        var nativeRoot=fixture("CURRICULA_NATIVE_FIXTURE_RC5");
        var props=pins(projection);
        String shard="tcslib/0fbb65f2072e5cea340e1f69e0bdcd57cd56945b/0000-TCSlib.Programs.jsonl.gz";
        props.put("CURRICULA_FORMAL_CORPUS_DIR",nativeRoot.toString());
        props.put("CURRICULA_FORMAL_DECLARATION_SHARDS",shard);
        String target=RdfReleaseStore.BASE+"formal/tcslib/revision/0fbb65f2072e5cea340e1f69e0bdcd57cd56945b/declaration/WordRAM.Instr.reject";
        try(var app=boot(store,props)){
            var status=get(app,P+"publication",200).path("nativeLookup");
            assertTrue(status.path("loaded").asBoolean());
            assertEquals(65,status.path("indexedDeclarations").asInt());
            var evidence=get(app,P+"evidence?concept=word-ram-machine",200).path("result").path("items");
            String exec=evidence.get(0).path("alignment").path("revisionId").asText();
            assertTrue(exec.endsWith("/WordRAM.exec"));
            var deps=get(app,P+"dependencies?revision="+enc(exec)+"&limit=100",200).path("result").path("items");
            assertTrue(java.util.stream.StreamSupport.stream(deps.spliterator(),false)
                    .anyMatch(d->target.equals(d.path("target").asText())&&"imported".equals(d.path("referenceStatus").asText())
                            &&!d.path("inReviewedProjection").asBoolean()));
            get(app,P+"declaration?revision="+enc(target),404);
            var nativeResult=get(app,P+"native-declaration?revision="+enc(target),200);
            assertEquals("selected-local-shards-only",nativeResult.path("scope").asText());
            assertFalse(nativeResult.path("inReviewedProjection").asBoolean());
            var detail=nativeResult.path("declaration");
            assertEquals("constructor",detail.path("kind").asText());
            assertEquals("WordRAM.Instr",detail.path("elaborated_type").asText());
            assertEquals("Lean 4",detail.path("formal_system").asText());
            assertTrue(detail.path("source_url").asText().endsWith("/TCSlib/Programs/WordRAM/Basic.lean"));
            assertEquals("NOT_IN_SELECTED_SHARDS",get(app,P+"native-declaration?revision="+enc(target+"Missing"),404).path("availability").asText());
        }
        // Corruption of local shard bytes must not disable reviewed evidence or canonical knowledge.
        var copied=temp.resolve("native-corrupt");
        try(var files=Files.walk(nativeRoot)){
            for(var path:files.toList()){
                var dest=copied.resolve(nativeRoot.relativize(path));
                if(Files.isDirectory(path))Files.createDirectories(dest);else Files.copy(path,dest);
            }
        }
        props.put("CURRICULA_FORMAL_CORPUS_DIR",copied.toString());
        Files.writeString(copied.resolve(shard),"tampered");
        try(var app=boot(store,props)){
            assertFalse(get(app,P+"publication",200).path("nativeLookup").path("loaded").asBoolean());
            assertEquals("LOCAL_PARTITION_UNAVAILABLE",get(app,P+"native-declaration?revision="+enc(target),503).path("availability").asText());
            get(app,P+"evidence?concept=word-ram-machine",200);
            get(app,"/api/v1/concepts/word-ram-machine",200);
        }
        Files.delete(copied.resolve(shard));
        try(var app=boot(store,props)){
            get(app,P+"native-declaration?revision="+enc(target),503);
            get(app,P+"evidence?concept=word-ram-machine",200);
        }
    }

    @Test void absentAndRejectedConfigurationDoNotDisableCanonical() throws Exception{
        var store=canonicalStore();
        var fixture=fixture("CURRICULA_FORMAL_FIXTURE_RC5");
        var variants=new ArrayList<Map<String,String>>();
        variants.add(Map.of());
        for(var field:List.of("CURRICULA_FORMAL_PROJECTION_SHA256","CURRICULA_FORMAL_CANONICAL_SHA256","CURRICULA_FORMAL_CORPUS_GENERATION")){
            var bad=pins(fixture);bad.put(field,"0".repeat(64));variants.add(bad);
        }
        variants.add(pins(temp.resolve("missing")));
        var damaged=Files.createDirectory(temp.resolve("damaged-projection"));
        try(var files=Files.list(fixture)){
            for(var file:files.toList())Files.copy(file,damaged.resolve(file.getFileName()));
        }
        Files.delete(damaged.resolve("reviewed.json"));
        variants.add(pins(damaged));
        for(var variant:variants){
            try(var app=boot(store,variant)){
                var status=get(app,P+"publication",200);
                assertEquals(variant.isEmpty()?"NOT_CONFIGURED":"REJECTED",status.path("configurationState").asText());
                get(app,P+"evidence?concept=kruskal-s-algorithm",503);
                get(app,"/api/v1/concepts/kruskal-s-algorithm",200);
                get(app,"/actuator/health",200);
            }
        }
    }
}
