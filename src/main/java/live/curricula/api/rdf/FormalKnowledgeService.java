package live.curricula.api.rdf;

import java.nio.file.Path;
import java.util.List;
import java.io.IOException;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import static live.curricula.api.rdf.FormalEvidenceCatalog.*;

/** Optional read-only supplement; failure never disables the canonical catalog. */
@Service
public final class FormalKnowledgeService {
    private final RdfReleaseStore store;
    private final FormalEvidenceCatalog catalog;
    private final boolean configured;
    private final String state;
    private final NativeDeclarationCatalog nativeCatalog;
    private final boolean nativeConfigured;
    public record Status(boolean configured, boolean loaded, boolean canonicalAvailable,
            String activeCanonicalManifestSha256, Availability availability, String configurationState,
            String scope, Publication publication, NativeDeclarationCatalog.Status nativeLookup, boolean managed, String receipt, String previousReceipt) { }

    public FormalKnowledgeService(RdfPublications publications,Environment env) {
        store=publications.formalStore();
        String dir=env.getProperty("CURRICULA_FORMAL_PROJECTION_DIR");
        String digest=env.getProperty("CURRICULA_FORMAL_PROJECTION_SHA256");
        String canonical=env.getProperty("CURRICULA_FORMAL_CANONICAL_SHA256");
        String generation=env.getProperty("CURRICULA_FORMAL_CORPUS_GENERATION");
        String corpusDir=env.getProperty("CURRICULA_FORMAL_CORPUS_DIR");
        String shards=env.getProperty("CURRICULA_FORMAL_DECLARATION_SHARDS");
        boolean managed=store.managedSelection();
        boolean receiptRejected=false;
        if(managed){
            dir=digest=canonical=generation=corpusDir=shards=null;
            try{
                var installed=store.selectedInstallation();
                if(installed!=null && installed.projectionDigest()!=null){
                    dir=installed.directory().resolve("reviewed").toString();
                    digest=installed.projectionDigest();canonical=installed.canonicalDigest();generation=installed.generation();
                    if(!installed.shards().isEmpty()){
                        corpusDir=installed.directory().resolve("native").toString();
                        shards=String.join(",",installed.shards());
                    }
                }
            }catch(IOException|RuntimeException failure){receiptRejected=true;}
        }
        configured=receiptRejected||dir!=null||digest!=null||canonical!=null||generation!=null;
        FormalEvidenceCatalog loaded=null;
        if(configured) {
            try {
                if(dir==null||dir.isBlank()) throw new IOException("Missing projection directory");
                loaded=FormalEvidenceCatalog.open(Path.of(dir),digest,canonical,generation);
            } catch(IOException|RuntimeException failure) {
                // Do not leak local paths or artifact content through status or logs.
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Formal evidence supplement rejected");
            }
        }
        catalog=loaded;
        state=!configured?"NOT_CONFIGURED":catalog==null?"REJECTED":"LOADED";
        nativeConfigured=corpusDir!=null||shards!=null;
        NativeDeclarationCatalog local=null;
        if(nativeConfigured&&catalog!=null){
            try{
                if(corpusDir==null||corpusDir.isBlank())throw new IOException("Missing local corpus directory");
                local=NativeDeclarationCatalog.open(Path.of(corpusDir),catalog.publication().corpusGeneration(),shards);
            }catch(IOException|RuntimeException failure){
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Selected native corpus shards unavailable or rejected");
            }
        }
        nativeCatalog=local;
    }
    public Publication loadedPublication() { return catalog==null?null:catalog.publication(); }
    public Status status() {
        var active=store.status();
        var p=catalog==null?null:catalog.publication();
        var availability=p==null||!active.available()?Availability.FORMAL_UNAVAILABLE:
                p.canonicalManifestSha256().equals(active.manifestSha256())?Availability.AVAILABLE:Availability.INCOMPATIBLE_PUBLICATION;
        return new Status(configured,p!=null,active.available(),active.manifestSha256(),availability,state,SCOPE,p,
                new NativeDeclarationCatalog.Status(nativeConfigured,nativeCatalog!=null,nativeCatalog==null?0:nativeCatalog.shardCount(),
                        nativeCatalog==null?0:nativeCatalog.size(),NativeDeclarationCatalog.SCOPE),store.managedSelection(),store.receiptId(),store.previousReceiptId());
    }
    public static String concept(String id) {
        if(id==null||id.isBlank()||id.length()>2048) throw new IllegalArgumentException("Invalid concept identifier");
        if(id.matches("[a-z0-9][-a-z0-9]*")) return RdfReleaseStore.BASE+"concept/"+id;
        RdfOntologyRegistry.requireAbsoluteIri(id);
        if(!id.startsWith(RdfReleaseStore.BASE+"concept/")||!id.substring((RdfReleaseStore.BASE+"concept/").length()).matches("[a-z0-9][-a-z0-9]*")) throw new IllegalArgumentException("Expected a formal-sciences concept IRI");
        return id;
    }
    public static void revision(String id) {
        if(id==null||id.length()>4096||!id.matches(RdfReleaseStore.BASE.replace(".","\\.")+
                "formal/[A-Za-z0-9_.-]+/revision/[a-f0-9]{40}/declaration/[^/?#]+"))
            throw new IllegalArgumentException("Expected an exact formal declaration revision IRI");
        try { new java.net.URI(id); }
        catch(java.net.URISyntaxException e){throw new IllegalArgumentException("Malformed revision IRI");}
    }
    private static void bounds(int offset,int limit){
        if(offset<0||offset>10000||limit<1||limit>100) throw new IllegalArgumentException("Invalid page bounds (limit 1–100)");
    }
    private static <T> Page<T> unavailable(int offset) {
        return new Page<>(Availability.FORMAL_UNAVAILABLE,List.of(),offset,0);
    }
    public Page<Evidence> evidence(String id,int offset,int limit){
        String iri=concept(id);bounds(offset,limit);
        return catalog==null?unavailable(offset):catalog.evidenceDetails(store,iri,offset,limit);
    }
    public ConceptEvidence summary(String id){
        String iri=concept(id);
        return catalog==null?new ConceptEvidence(Availability.FORMAL_UNAVAILABLE,iri,0,0,List.of()):catalog.conceptSummary(store,iri);
    }
    public DeclarationResult declaration(String id){
        revision(id);
        return catalog==null?new DeclarationResult(Availability.FORMAL_UNAVAILABLE,null):catalog.declaration(store,id);
    }
    public Page<Dependency> dependencies(String id,int offset,int limit){
        revision(id);bounds(offset,limit);
        return catalog==null?unavailable(offset):catalog.dependencies(store,id,offset,limit);
    }
    public Page<DeclarationSummary> search(String q,String source,String system,String kind,String concept,int offset,int limit){
        bounds(offset,limit);
        for(String value:new String[]{q,source,system,kind})
            if(value!=null&&(value.length()>160||value.isBlank())) throw new IllegalArgumentException("Invalid search filter (1–160 characters)");
        if(q==null&&source==null&&system==null&&kind==null&&concept==null)
            throw new IllegalArgumentException("Supply at least one search filter");
        String iri=concept==null?null:concept(concept);
        return catalog==null?unavailable(offset):catalog.search(store,q,source,system,kind,iri,offset,limit);
    }

    public NativeDeclarationCatalog.Result nativeDeclaration(String id){
        revision(id);
        String generation=catalog==null?null:catalog.publication().corpusGeneration();
        return store.readIfActive(dataset->{
            if(catalog==null)return nativeResult(generation,NativeDeclarationCatalog.Availability.FORMAL_UNAVAILABLE,null,null);
            if(!catalog.publication().canonicalManifestSha256().equals(store.status().manifestSha256()))
                return nativeResult(generation,NativeDeclarationCatalog.Availability.INCOMPATIBLE_PUBLICATION,null,null);
            if(nativeCatalog==null)return nativeResult(generation,NativeDeclarationCatalog.Availability.LOCAL_PARTITION_UNAVAILABLE,null,null);
            var row=nativeCatalog.find(id);
            return nativeResult(generation,row==null?NativeDeclarationCatalog.Availability.NOT_IN_SELECTED_SHARDS:
                    NativeDeclarationCatalog.Availability.FOUND_NATIVE_DECLARATION,
                    row==null?null:catalog.containsRevision(id),row);
        },()->nativeResult(generation,NativeDeclarationCatalog.Availability.FORMAL_UNAVAILABLE,null,null));
    }
    private NativeDeclarationCatalog.Result nativeResult(String generation,NativeDeclarationCatalog.Availability availability,
            Boolean reviewed,tools.jackson.databind.JsonNode row){
        return new NativeDeclarationCatalog.Result(NativeDeclarationCatalog.SCOPE,generation,availability,reviewed,row);
    }
}
