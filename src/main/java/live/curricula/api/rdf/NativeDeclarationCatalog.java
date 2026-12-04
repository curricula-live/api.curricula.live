package live.curricula.api.rdf;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.GZIPInputStream;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.riot.system.StreamRDFBase;
import org.apache.jena.sparql.core.Quad;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Optional exact revision index over explicitly selected, verified local shards.
 * No disk I/O, network I/O, or corpus scan occurs during a request. */
public final class NativeDeclarationCatalog {
    static final String SCOPE="selected-local-shards-only";
    private static final String BASE=RdfReleaseStore.BASE;
    private static final String GRAPH=BASE+"graph/formal-provenance";
    private static final String SYSTEM=BASE+"vocab/formalProofSystem";
    private static final String PRIMARY="http://www.w3.org/ns/prov#hadPrimarySource";
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final int MAX_FILE=64*1024*1024;
    private static final long MAX_TOTAL=128L*1024*1024;
    private static final Set<String> FIELDS=Set.of("stable_id","revision_id","source","revision","name","module",
            "kind","elaborated_type","documentation","statement_fingerprint","source_range","verification_status",
            "mathematical_status","direct_admission","explicit_axiom","independently_rechecked","body_available",
            "body_fingerprint","universe_parameters","is_structure","is_type_class");
    public enum Availability { FOUND_NATIVE_DECLARATION, NOT_IN_SELECTED_SHARDS, LOCAL_PARTITION_UNAVAILABLE,
        INCOMPATIBLE_PUBLICATION, FORMAL_UNAVAILABLE }
    public record Status(boolean configured, boolean loaded, int selectedShards,int indexedDeclarations,String scope) {}
    public record Result(String scope,String corpusGeneration,Availability availability,
            Boolean inReviewedProjection,JsonNode declaration) {}
    private record Partition(JsonNode source,JsonNode declarations,JsonNode rdf) {}
    private final Map<String,JsonNode> rows;
    private final int shardCount;

    private NativeDeclarationCatalog(Map<String,JsonNode> rows,int shardCount){
        this.rows=Map.copyOf(rows);this.shardCount=shardCount;
    }
    int size(){return rows.size();}
    int shardCount(){return shardCount;}
    JsonNode find(String revision){var row=rows.get(revision);return row==null?null:row.deepCopy();}

    static NativeDeclarationCatalog open(Path directory,String generation,String selection) throws IOException {
        if(!RdfReleaseVerifier.validDigest(generation))throw new IOException("Missing corpus generation");
        Path root=directory.toRealPath();
        byte[] manifestBytes=bytes(root,"manifest.json",1024*1024);
        if(!generation.equals(hash(manifestBytes)))throw new IOException("Corpus manifest identity mismatch");
        var manifest=JSON.readTree(manifestBytes);
        if(!"curricula.formal-corpus/v1".equals(manifest.path("contract").asText()))throw new IOException("Invalid corpus contract");
        if(selection==null||selection.isBlank())throw new IOException("Missing selected shards");
        var requested=Arrays.asList(selection.split(",",-1));
        if(requested.size()>8||new HashSet<>(requested).size()!=requested.size())
            throw new IOException("Select 1–8 distinct local shards");
        var available=new HashMap<String,Partition>();
        for(var source:manifest.path("sources")){
            for(var part:source.path("partitions")){
                var d=part.path("declarations");
                available.put(d.path("path").asText(),new Partition(source,d,part.path("rdf")));
            }
        }
        long total=0;
        var navigation=manifest.path("navigation").path("rdf");
        total+=logicalSize(navigation);
        for(String name:requested){
            var p=available.get(name);
            if(p==null)throw new IOException("Selected shard absent from corpus manifest");
            total+=logicalSize(p.declarations())+logicalSize(p.rdf());
        }
        if(total>MAX_TOTAL)throw new IOException("Selected logical corpus bytes exceed bound");
        for(var rights:manifest.path("rights")){
            if(!hash(bytes(root,rights.path("path").asText(),1024*1024)).equals(rights.path("sha256").asText()))
                throw new IOException("Invalid corpus rights file");
        }
        var systems=metadata(logical(root,navigation),SYSTEM,false);
        var all=new HashMap<String,JsonNode>();
        for(String name:requested){
            var p=available.get(name);
            String source=p.source().path("source").asText(), revision=p.source().path("revision").asText();
            String sourceId=BASE+"formal/"+encode(source)+"/revision/"+encode(revision);
            String system=systems.get(sourceId);
            if(system==null)throw new IOException("Source formal system unavailable");
            var urls=metadata(logical(root,p.rdf()),PRIMARY,true);
            byte[] data=logical(root,p.declarations());
            int count=0;
            try(var lines=new java.io.BufferedReader(new java.io.InputStreamReader(new ByteArrayInputStream(data),StandardCharsets.UTF_8))){
                for(String line;(line=lines.readLine())!=null;){
                    var row=JSON.readTree(line); count++;
                    if(count>20000||all.size()>=20000)throw new IOException("Selected declaration count exceeds bound");
                    String id=row.path("revision_id").asText(),nativeName=row.path("name").asText();
                    String stable=BASE+"formal/"+encode(source)+"/declaration/"+encode(nativeName);
                    if(!source.equals(row.path("source").asText())||!revision.equals(row.path("revision").asText())
                            ||!stable.equals(row.path("stable_id").asText())
                            ||!id.equals(sourceId+"/declaration/"+encode(nativeName))
                            ||!hash(row.path("elaborated_type").asText().getBytes(StandardCharsets.UTF_8))
                                .equals(row.path("statement_fingerprint").asText()))
                        throw new IOException("Invalid native declaration identity");
                    String url=urls.get(sourceId+"/module/"+encode(row.path("module").asText()));
                    if(url==null||!url.contains("/blob/"+revision+"/"))throw new IOException("Missing pinned source URL");
                    ObjectNode detail=JSON.createObjectNode();
                    for(String field:FIELDS){
                        var value=row.get(field);
                        if(value==null)detail.putNull(field);else detail.set(field,value);
                    }
                    detail.put("source_url",url);detail.put("formal_system",system);
                    detail.put("repository",p.source().path("repository").asText());
                    detail.put("license",p.source().path("license").asText());
                    if(detail.toString().getBytes(StandardCharsets.UTF_8).length>256*1024)
                        throw new IOException("Native declaration detail exceeds response bound");
                    if(all.putIfAbsent(id,detail)!=null)throw new IOException("Duplicate native revision");
                }
            }
            if(count!=p.declarations().path("lines").asInt(-1))throw new IOException("Native declaration count mismatch");
        }
        return new NativeDeclarationCatalog(all,requested.size());
    }

    private static String encode(String raw){
        return java.net.URLEncoder.encode(raw,StandardCharsets.UTF_8).replace("+","%20").replace("%7E","~").replace("*","%2A");
    }
    private static String hash(byte[] bytes){return HexFormat.of().formatHex(RdfReleaseVerifier.sha256Digest().digest(bytes));}
    private static byte[] bytes(Path root,String path,int cap) throws IOException {
        Path file=root.resolve(path).normalize();
        if(!file.startsWith(root)||!file.equals(file.toRealPath())||!Files.isRegularFile(file))
            throw new IOException("Missing or unsafe local corpus file");
        try(var in=Files.newInputStream(file)){
            byte[] b=in.readNBytes(cap+1);
            if(b.length>cap)throw new IOException("Local corpus file exceeds bound");
            return b;
        }
    }
    private static long logicalSize(JsonNode entry)throws IOException{
        long n=entry.path("logical_bytes").asLong(-1);
        if(n<0||n>MAX_FILE)throw new IOException("Logical shard size exceeds bound");
        return n;
    }
    private static byte[] logical(Path root,JsonNode entry)throws IOException{
        int size=(int)logicalSize(entry);
        byte[] compressed=bytes(root,entry.path("path").asText(),MAX_FILE);
        if(compressed.length!=entry.path("bytes").asLong(-1)||!hash(compressed).equals(entry.path("sha256").asText()))
            throw new IOException("Corpus shard checksum mismatch");
        try(var gzip=new GZIPInputStream(new ByteArrayInputStream(compressed))){
            byte[] data=gzip.readNBytes(size+1);
            if(data.length!=size||!hash(data).equals(entry.path("logical_sha256").asText()))
                throw new IOException("Corpus shard logical checksum mismatch");
            return data;
        }
    }
    private static Map<String,String> metadata(byte[] data,String predicate,boolean iri){
        var result=new HashMap<String,String>();
        RDFParser.source(new ByteArrayInputStream(data)).lang(Lang.NQUADS).strict(true).parse(new StreamRDFBase(){
            @Override public void quad(Quad q){
                if(q.getGraph().isURI()&&GRAPH.equals(q.getGraph().getURI())&&q.getPredicate().isURI()
                        &&predicate.equals(q.getPredicate().getURI())&&q.getSubject().isURI()
                        &&(iri?q.getObject().isURI():q.getObject().isLiteral())){
                    String value=iri?q.getObject().getURI():q.getObject().getLiteralLexicalForm();
                    String old=result.putIfAbsent(q.getSubject().getURI(),value);
                    if(old!=null&&!old.equals(value))throw new IllegalArgumentException("Conflicting native provenance");
                }
            }
        });
        return result;
    }
}
