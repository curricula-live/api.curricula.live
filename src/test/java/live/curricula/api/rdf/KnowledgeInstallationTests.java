package live.curricula.api.rdf;

import static org.junit.jupiter.api.Assertions.*;
import static live.curricula.api.rdf.FormalEvidenceIntegrationTests.*;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;

class KnowledgeInstallationTests {
    private static final String SHARD="tcslib/0fbb65f2072e5cea340e1f69e0bdcd57cd56945b/0000-TCSlib.Programs.jsonl.gz";
    private static final JsonMapper JSON=JsonMapper.builder().build();
    @TempDir Path temp;
    private Path fixture(String key) {
        String value=System.getenv(key);
        Assumptions.assumeTrue(value!=null,"Missing real pinned fixture "+key);
        return Path.of(value);
    }
    private void copy(Path from,Path to)throws IOException{
        try(var files=Files.walk(from)){
            for(Path path:files.toList()){
                Path out=to.resolve(from.relativize(path));
                if(Files.isDirectory(path))Files.createDirectories(out);else Files.copy(path,out);
            }
        }
    }
    private Path bundle(String name,boolean reviewed,boolean nativeScope)throws IOException{
        Path b=Files.createDirectory(temp.resolve(name));
        copy(fixture("CURRICULA_RDF_FIXTURE_RC5"),b.resolve("canonical"));
        if(reviewed)copy(fixture("CURRICULA_FORMAL_FIXTURE_RC5"),b.resolve("reviewed"));
        if(nativeScope)copy(fixture("CURRICULA_NATIVE_FIXTURE_RC5"),b.resolve("native"));
        var r=JSON.createObjectNode();
        r.put("contract","curricula.knowledge-installation/v1").put("producer","formal-sciences")
            .put("canonical_contract","curricula.rdf-release/v1").put("scope","staging").put("approval","candidate")
            .put("canonical_commit",COMMIT).put("canonical_version","1.1.0").put("canonical_manifest_sha256",CANONICAL);
        if(reviewed)r.put("projection_manifest_sha256",PROJECTION).put("corpus_generation",GENERATION)
                .put("projection_contract","curricula.formal-consumption/v1").put("corpus_contract","curricula.formal-corpus/v1");
        else r.putNull("projection_manifest_sha256").putNull("corpus_generation");
        var shards=r.putArray("native_shards");if(nativeScope)shards.add(SHARD);
        Files.writeString(b.resolve("receipt.json"),JSON.writeValueAsString(r));
        return b;
    }
    private String digest(Path b)throws IOException{return RdfReleaseVerifier.sha256(b.resolve("receipt.json"));}
    private RdfPublications open(Path root)throws IOException{return new RdfPublications(root,RdfPublications.registry(null));}
    @Test void managedLifecycleAndDegradedRecovery()throws Exception{
        Path complete=bundle("complete",true,true),bare=bundle("bare",false,false),root=temp.resolve("store");
        String completeId=digest(complete),bareId=digest(bare);
        try(var store=open(root)){
            store.installKnowledge(complete,completeId);
            assertFalse(store.status().available());assertNull(store.knowledgeReceipt());
            store.selectKnowledge(completeId);
            assertEquals(completeId,store.knowledgeReceipt());
            assertEquals(3203,store.status().concepts());
            store.activateKnowledge(complete,completeId);
            assertNull(store.previousKnowledgeReceipt());
            assertThrows(IOException.class,()->store.ingest("formal-sciences",complete.resolve("canonical"),CANONICAL,COMMIT));
            var service=new FormalKnowledgeService(store,new MockEnvironment().withProperty("CURRICULA_FORMAL_PROJECTION_DIR","/invalid/stale"));
            assertEquals(469,service.loadedPublication().reviewedAlignments());
            assertEquals(65,service.status().nativeLookup().indexedDeclarations());
            assertEquals(completeId,service.status().receipt());
            store.activateKnowledge(bare,bareId);
            assertEquals(bareId,store.knowledgeReceipt());assertEquals(completeId,store.previousKnowledgeReceipt());
        }
        try(var store=open(root)){
            assertEquals(bareId,store.knowledgeReceipt());
            var service=new FormalKnowledgeService(store,new MockEnvironment().withProperty("CURRICULA_FORMAL_PROJECTION_DIR",complete.resolve("reviewed").toString()));
            assertFalse(service.status().configured());
            store.rollback("formal-sciences");
            assertEquals(completeId,store.knowledgeReceipt());assertEquals(bareId,store.previousKnowledgeReceipt());
        }
        try(var store=open(root)){
            assertEquals(469,new FormalKnowledgeService(store,new MockEnvironment()).loadedPublication().reviewedAlignments());
            Path reviewed=root.resolve("knowledge").resolve(completeId).resolve("reviewed/reviewed.json");
            Files.delete(reviewed);
        }
        try(var store=open(root)){
            var service=new FormalKnowledgeService(store,new MockEnvironment());
            assertTrue(service.status().canonicalAvailable());
            assertEquals(FormalEvidenceCatalog.Availability.FORMAL_UNAVAILABLE,service.status().availability());
            assertEquals("REJECTED",service.status().configurationState());
            store.rollback("formal-sciences");
            assertEquals(bareId,store.knowledgeReceipt());
            assertThrows(IOException.class,()->store.rollback("formal-sciences"));
            assertEquals(bareId,store.knowledgeReceipt());
        }
    }
    @Test void invalidInputsDoNotChangeSelection()throws Exception{
        Path bare=bundle("bare",false,false),complete=bundle("complete",true,true),root=temp.resolve("store");
        try(var store=open(root)){
            store.activateKnowledge(bare,digest(bare));
            String selected=store.knowledgeReceipt();
            assertThrows(IOException.class,()->store.activateKnowledge(complete,"0".repeat(64)));
            Path shard=complete.resolve("native").resolve(SHARD);
            Files.writeString(shard,"corrupt");
            assertThrows(IOException.class,()->store.activateKnowledge(complete,digest(complete)));
            Files.delete(shard);
            assertThrows(IOException.class,()->store.activateKnowledge(complete,digest(complete)));
            var receipt=(tools.jackson.databind.node.ObjectNode)JSON.readTree(Files.readString(complete.resolve("receipt.json")));
            receipt.putArray("native_shards").add("../bad.jsonl.gz");
            Files.writeString(complete.resolve("receipt.json"),JSON.writeValueAsString(receipt));
            assertThrows(IOException.class,()->store.activateKnowledge(complete,digest(complete)));
            receipt.putArray("native_shards");receipt.put("corpus_generation","0".repeat(64));
            Files.writeString(complete.resolve("receipt.json"),JSON.writeValueAsString(receipt));
            assertThrows(IOException.class,()->store.activateKnowledge(complete,digest(complete)));
            assertEquals(selected,store.knowledgeReceipt());
        }
        Files.createDirectory(root.resolve("knowledge/.staging-interrupted"));
        try(var store=open(root)){assertFalse(Files.exists(root.resolve("knowledge/.staging-interrupted")));}
    }
    @Test void switchesDifferentRealCanonicalPublicationsAndPreservesLegacyRecovery()throws Exception{
        Path previous=fixture("CURRICULA_RDF_FIXTURE");
        Path complete=bundle("complete",true,true),root=temp.resolve("different-store");
        String completeId=digest(complete);
        try(var store=open(root)){
            store.ingest("formal-sciences",previous,RdfReleaseIntegrationTests.PINNED_MANIFEST,RdfReleaseIntegrationTests.PINNED_COMMIT);
            store.activateKnowledge(complete,completeId);
            assertEquals(CANONICAL,store.status().manifestSha256());
            assertEquals(completeId,store.knowledgeReceipt());
            assertThrows(IOException.class,()->store.rollbackKnowledge(completeId));
            store.rollback("formal-sciences");
            assertEquals(RdfReleaseIntegrationTests.PINNED_MANIFEST,store.status().manifestSha256());
            assertTrue(store.managedKnowledge());assertNull(store.knowledgeReceipt());
        }
        try(var store=open(root)){
            var service=new FormalKnowledgeService(store,new MockEnvironment().withProperty("CURRICULA_FORMAL_PROJECTION_DIR",
                    complete.resolve("reviewed").toString()));
            assertFalse(service.status().configured());
            store.rollbackKnowledge(completeId);
            assertEquals(CANONICAL,store.status().manifestSha256());
        }
        try(var store=open(root)){
            assertEquals(469,new FormalKnowledgeService(store,new MockEnvironment()).loadedPublication().reviewedAlignments());
        }
    }

    @Test void canonicalAttributionAndOptionalNativeDamage()throws Exception{
        Path complete=bundle("complete",true,true),root=temp.resolve("rights-store");
        var receipt=(tools.jackson.databind.node.ObjectNode)JSON.readTree(Files.readString(complete.resolve("receipt.json")));
        var rights=receipt.putObject("canonical_rights");
        // Synthetic operational attribution files are used only to test preservation.
        for(String name:List.of("LICENSE","NOTICE.md")){
            Path file=complete.resolve("canonical").resolve(name);Files.writeString(file,"operational fixture "+name);
            rights.put(name,RdfReleaseVerifier.sha256(file));
        }
        Files.writeString(complete.resolve("receipt.json"),JSON.writeValueAsString(receipt));
        String id=digest(complete);
        try(var store=open(root)){
            store.activateKnowledge(complete,id);
            Path installed=root.resolve("knowledge").resolve(id);
            assertEquals(rights.path("LICENSE").asText(),RdfReleaseVerifier.sha256(installed.resolve("canonical/LICENSE")));
            Files.delete(installed.resolve("native").resolve(SHARD));
        }
        try(var store=open(root)){
            var service=new FormalKnowledgeService(store,new MockEnvironment());
            assertTrue(service.status().canonicalAvailable());
            assertTrue(service.status().loaded());
            assertEquals(469,service.loadedPublication().reviewedAlignments());
            assertTrue(service.status().nativeLookup().configured());assertFalse(service.status().nativeLookup().loaded());
        }
    }

    @Test void abruptTerminationAroundPairedSelection()throws Exception{
        Path complete=bundle("complete",true,true),bare=bundle("bare",false,false),root=temp.resolve("store");
        String completeId=digest(complete),bareId=digest(bare);
        try(var store=open(root)){store.activateKnowledge(bare,bareId);}
        for(var transition:List.of(RdfReleaseStore.Transition.BEFORE_SELECTION_REPLACE,RdfReleaseStore.Transition.AFTER_SELECTION_REPLACE)){
            Process p=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                    "-cp",System.getProperty("java.class.path"),Crash.class.getName(),root.toString(),complete.toString(),completeId,transition.name())
                    .redirectErrorStream(true).redirectOutput(temp.resolve("child-"+transition+".log").toFile()).start();
            assertTrue(p.waitFor(90,TimeUnit.SECONDS));assertEquals(91,p.exitValue());
            try(var store=open(root)){
                assertEquals(transition==RdfReleaseStore.Transition.BEFORE_SELECTION_REPLACE?bareId:completeId,store.knowledgeReceipt());
                var service=new FormalKnowledgeService(store,new MockEnvironment());
                assertEquals(transition==RdfReleaseStore.Transition.AFTER_SELECTION_REPLACE,service.status().loaded());
            }
        }
    }
    public static class Crash {
        public static void main(String[] args)throws Exception{
            var expected=RdfReleaseStore.Transition.valueOf(args[3]);
            try(var store=new RdfReleaseStore(Path.of(args[0]),transition->{if(transition==expected)Runtime.getRuntime().halt(91);})){
                store.installKnowledge(Path.of(args[1]),args[2],true);
            }
        }
    }
}
