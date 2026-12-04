package live.curricula.api.rdf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Comparator;
import java.util.TreeSet;
import java.util.Set;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.SKOS;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Immutable, checksum-pinned reviewed evidence supplement. It does not own the
 * canonical store, imply completeness, or activate any publication.
 */
public final class FormalEvidenceCatalog {
    public static final String CONTRACT = "curricula.formal-consumption/v1";
    private static final String BASE = RdfReleaseStore.BASE;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> FILES = Set.of("reviewed.json", "NOTICE.md",
            "Apache-2.0.txt", "CC0-1.0.txt", "MPL-2.0.txt");
    private static final Map<String,String> ROLES = Map.of(
            "definition", "hasFormalization", "implementation", "hasFormalImplementation",
            "property", "hasFormalPropertyWitness", "correctness", "hasFormalCorrectnessResult",
            "alternative", "hasAlternativeFormalization", "related", "hasRelatedFormalDeclaration");

    public enum Availability { AVAILABLE, NO_REVIEWED_EVIDENCE, INCOMPATIBLE_PUBLICATION,
        UNKNOWN_CONCEPT, NOT_IN_PROJECTION, FORMAL_UNAVAILABLE }
    public record Publication(String canonicalManifestSha256, String corpusGeneration,
            String projectionManifestSha256, long corpusDeclarations, int projectedDeclarations,
            int reviewedAlignments, int reviewedConcepts) { }
    public record Alignment(String id, String concept, String revisionId, String role,
            String predicate, String fingerprint, String rationale) { }
    public record Page<T>(Availability availability, List<T> items, int offset, int total) { }
    public record DeclarationResult(Availability availability, JsonNode declaration) { }
    public record Dependency(String predicate, String target, String referenceStatus, boolean inReviewedProjection) { }

    public static final String SCOPE = "reviewed-evidence-only";
    public record DeclarationSummary(String revisionId, String stableId, String name, String source,
            String formalSystem, String kind, String verificationStatus, String mathematicalStatus,
            Boolean directAdmission, Boolean independentlyRechecked) { }
    public record Evidence(Alignment alignment, DeclarationSummary declaration, String reviewState) { }
    public record ConceptEvidence(Availability availability, String concept, int reviewedAlignments,
            int distinctDeclarations, List<String> formalSystems) { }
    private record SearchRow(DeclarationSummary summary, String text, Set<String> concepts) { }

    private final Publication publication;
    private final Map<String,List<Alignment>> alignments;
    private final Map<String,DeclarationSummary> summaries;
    private final Map<String,JsonNode> details;
    private final Map<String,List<Dependency>> dependencyIndex;
    private final List<SearchRow> searchIndex;

    private FormalEvidenceCatalog(Publication publication, Map<String,List<Alignment>> alignments,
                                  Map<String,JsonNode> declarations) {
        this.publication = publication;
        this.alignments = Map.copyOf(alignments);
        var summaryMap = new HashMap<String,DeclarationSummary>();
        var detailMap = new HashMap<String,JsonNode>();
        var depMap = new HashMap<String,List<Dependency>>();
        var associations = new HashMap<String,Set<String>>();
        alignments.forEach((concept, rows) -> rows.forEach(a ->
                associations.computeIfAbsent(a.revisionId(), k -> new HashSet<>()).add(concept)));
        var search = new ArrayList<SearchRow>();
        declarations.forEach((id,node) -> {
            var summary = new DeclarationSummary(id,node.path("stable_id").asText(),
                    node.path("name").asText(),node.path("source").asText(),node.path("formal_system").asText(),
                    node.path("kind").asText(),node.path("verification_status").asText(),
                    node.path("mathematical_status").asText(),flag(node,"direct_admission"),flag(node,"independently_rechecked"));
            summaryMap.put(id,summary);
            var detail = (tools.jackson.databind.node.ObjectNode)node.deepCopy();
            for(String key:List.of("dependencies","type_dependencies","value_dependencies","transitive_axioms",
                    "rdf_shard","declaration_shard")) detail.remove(key);
            detailMap.put(id,detail);
            var deps = new ArrayList<Dependency>();
            for(JsonNode edge:node.path("dependencies")){
                String target=edge.path("target").asText();
                deps.add(new Dependency(edge.path("predicate").asText(),target,
                        edge.path("reference_status").asText(),declarations.containsKey(target)));
            }
            depMap.put(id,List.copyOf(deps));
            String searchable = String.join(" ",summary.name(),summary.source(),summary.formalSystem(),
                    summary.kind(),node.path("module").asText(),node.path("documentation").asText(""),
                    node.path("elaborated_type").asText("")).toLowerCase(Locale.ROOT);
            search.add(new SearchRow(summary,searchable,Set.copyOf(associations.getOrDefault(id,Set.of()))));
        });
        summaries=Map.copyOf(summaryMap);
        details=Map.copyOf(detailMap);
        dependencyIndex=Map.copyOf(depMap);
        search.sort(Comparator.comparing((SearchRow r)->r.summary().name().toLowerCase(Locale.ROOT))
                .thenComparing(r->r.summary().revisionId()));
        searchIndex=List.copyOf(search);
    }

    private static Boolean flag(JsonNode node,String key) {
        return node.path(key).isBoolean()?node.path(key).asBoolean():null;
    }

    public static FormalEvidenceCatalog open(Path directory, String projectionDigest,
            String canonicalDigest, String generation) throws IOException {
        for (String digest : new String[]{projectionDigest, canonicalDigest, generation}) {
            if (!RdfReleaseVerifier.validDigest(digest)) throw new IOException("Missing or invalid identity pin");
        }
        Path manifestFile = RdfReleaseVerifier.regularFile(directory, "manifest.json");
        byte[] manifestBytes = boundedBytes(manifestFile, 1024*1024);
        if (!projectionDigest.equals(java.util.HexFormat.of().formatHex(
                RdfReleaseVerifier.sha256Digest().digest(manifestBytes))))
            throw new IOException("Formal projection manifest checksum mismatch");
        JsonNode manifest = JSON.readTree(manifestBytes);
        if (!CONTRACT.equals(manifest.path("contract").asText())
                || !"reviewed-evidence-only".equals(manifest.path("scope").asText())
                || !"curricula.formal-corpus/v1".equals(manifest.path("corpus_contract").asText())
                || !canonicalDigest.equals(manifest.path("canonical_manifest_sha256").asText())
                || !generation.equals(manifest.path("corpus_generation").asText()))
            throw new IOException("Incompatible formal projection identity or contract");
        JsonNode artifacts = manifest.path("artifacts");
        if (!artifacts.isObject() || artifacts.size() != FILES.size())
            throw new IOException("Unexpected formal projection artifact roster");
        for (String filename : FILES) {
            String digest = artifacts.path(filename).asText();
            if (Files.size(RdfReleaseVerifier.regularFile(directory,filename)) > (filename.equals("reviewed.json")?64L*1024*1024:1024*1024)
                    || !RdfReleaseVerifier.validDigest(digest) ||
                    !digest.equals(RdfReleaseVerifier.sha256(RdfReleaseVerifier.regularFile(directory,filename))))
                throw new IOException("Invalid formal projection artifact: " + filename);
        }
        Path dataFile = RdfReleaseVerifier.regularFile(directory,"reviewed.json");
        if (Files.size(dataFile) > 64L * 1024 * 1024) throw new IOException("Formal projection exceeds size limit");
        byte[] dataBytes = boundedBytes(dataFile,64*1024*1024);
        // Parse exactly the bytes whose identity is checked, even if a file is replaced concurrently.
        if (!artifacts.path("reviewed.json").asText().equals(
                java.util.HexFormat.of().formatHex(RdfReleaseVerifier.sha256Digest().digest(dataBytes))))
            throw new IOException("Formal projection changed while reading");
        JsonNode data = JSON.readTree(dataBytes);
        if (!data.path("alignments").isArray() || !data.path("declarations").isArray())
            throw new IOException("Invalid formal projection data");
        Map<String,JsonNode> declarations = new HashMap<>();
        for (JsonNode node : data.path("declarations")) {
            String id = required(node,"revision_id");
            String stable = required(node,"stable_id");
            String source = required(node,"source");
            String revision = required(node,"revision");
            String name = required(node,"name");
            String stem = BASE + "formal/" + encode(source);
            if (!id.equals(stem + "/revision/" + encode(revision) + "/declaration/" + encode(name))
                    || !stable.equals(stem + "/declaration/" + encode(name))
                    || !RdfReleaseVerifier.validCommit(revision)
                    || !RdfReleaseVerifier.validDigest(required(node,"statement_fingerprint"))
                    || !required(node,"source_url").contains("/blob/" + revision + "/")
                    || !node.path("dependencies").isArray()
                    || declarations.putIfAbsent(id,node) != null)
                throw new IOException("Invalid or duplicate declaration revision: " + id);
            String fingerprint = java.util.HexFormat.of().formatHex(RdfReleaseVerifier.sha256Digest()
                    .digest(required(node,"elaborated_type").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            if (!fingerprint.equals(node.path("statement_fingerprint").asText()))
                throw new IOException("Formal statement fingerprint mismatch");
            required(node,"verification_status");
            required(node,"mathematical_status");
            required(node,"kind");
            required(node,"module");
            for(String field:List.of("revision_id","stable_id","name","source","revision","module","kind",
                    "formal_system","verification_status","mathematical_status"))
                if(required(node,field).length()>4096)throw new IOException("Oversized declaration metadata");
            var boundedDetail=(tools.jackson.databind.node.ObjectNode)node.deepCopy();
            for(String field:List.of("dependencies","type_dependencies","value_dependencies","transitive_axioms","rdf_shard","declaration_shard"))
                boundedDetail.remove(field);
            if(boundedDetail.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>256*1024)
                throw new IOException("Declaration detail exceeds response bound");
            required(node,"formal_system");
            for (JsonNode edge : node.path("dependencies")) {
                String predicate = required(edge,"predicate");
                String target = required(edge,"target");
                if(target.length()>4096)throw new IOException("Oversized dependency target");
                String referenceStatus = required(edge,"reference_status");
                if (!Set.of("formalTypeDependsOn","formalProofDependsOn","formalDefinitionDependsOn","formalUsesAxiom")
                        .stream().anyMatch(p -> predicate.equals(BASE+"vocab/"+p))
                        || !target.startsWith(BASE+"formal/")
                        || !Set.of("imported","outside-publication-scope","other-pinned-source",
                            "environment-only","unresolved-in-environment","excluded-conflicting-observation")
                            .contains(referenceStatus))
                    throw new IOException("Invalid formal dependency edge: " + target);
            }
        }
        Map<String,List<Alignment>> links = new HashMap<>();
        Set<String> ids = new HashSet<>(), targets = new HashSet<>();
        for (JsonNode node : data.path("alignments")) {
            String id = required(node,"id"), concept = required(node,"concept");
            String revision = required(node,"revision_id"), role = required(node,"role");
            String predicate = required(node,"predicate"), fingerprint = required(node,"fingerprint");
            if (!"reviewed".equals(node.path("state").asText()) || !concept.startsWith(BASE + "concept/")
                    || !id.startsWith(BASE + "formal/alignment/") || !ids.add(id)
                    || !ROLES.containsKey(role) || !predicate.equals(BASE + "vocab/" + ROLES.get(role))
                    || !declarations.containsKey(revision)
                    || !fingerprint.equals(declarations.get(revision).path("statement_fingerprint").asText()))
                throw new IOException("Invalid reviewed alignment: " + id);
            if(required(node,"rationale").length()>16384 || id.length()>4096 || concept.length()>2048)
                throw new IOException("Oversized alignment metadata");
            targets.add(revision);
            links.computeIfAbsent(concept,k -> new ArrayList<>()).add(
                    new Alignment(id,concept,revision,role,predicate,fingerprint,required(node,"rationale")));
        }
        if (!targets.equals(declarations.keySet())
                || ids.size() != count(manifest,"reviewed_alignments")
                || links.size() != count(manifest,"reviewed_concepts")
                || declarations.size() != count(manifest,"projected_declarations")
                || count(manifest,"corpus_declarations") < declarations.size())
            throw new IOException("Formal projection count or reference mismatch");
        links.replaceAll((key,value) -> value.stream().sorted(java.util.Comparator.comparing(Alignment::id)).toList());
        return new FormalEvidenceCatalog(new Publication(canonicalDigest,generation,projectionDigest,
                count(manifest,"corpus_declarations"),declarations.size(),ids.size(),links.size()), links,declarations);
    }

    private static byte[] boundedBytes(Path file,int max) throws IOException {
        try(var stream=Files.newInputStream(file)) {
            byte[] bytes=stream.readNBytes(max+1);
            if(bytes.length>max) throw new IOException("Formal artifact exceeds size bound");
            return bytes;
        }
    }

    private static String encode(String raw) {
        return java.net.URLEncoder.encode(raw,java.nio.charset.StandardCharsets.UTF_8)
                .replace("+","%20").replace("%7E","~").replace("*","%2A");
    }
    private static String required(JsonNode node,String key) throws IOException {
        JsonNode value=node.path(key);
        if (!value.isString() || value.asText().isBlank()) throw new IOException("Missing " + key);
        return value.asText();
    }
    private static long count(JsonNode node,String key) throws IOException {
        JsonNode value=node.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong()<0)
            throw new IOException("Invalid " + key);
        return value.asLong();
    }
    private static void bounds(int offset,int limit) {
        if (offset<0 || limit<1 || limit>100) throw new IllegalArgumentException("Invalid page bounds");
    }
    private static <T> Page<T> page(Availability availability,List<T> all,int offset,int limit) {
        int start=Math.min(offset,all.size()), end=start+Math.min(limit,all.size()-start);
        return new Page<>(availability,List.copyOf(all.subList(start,end)),offset,all.size());
    }

    public Publication publication() { return publication; }
    boolean containsRevision(String revision) { return summaries.containsKey(revision); }

    /** Holds the canonical read lock across version comparison and concept resolution. */
    public Page<Alignment> evidence(RdfReleaseStore store,String concept,int offset,int limit) {
        bounds(offset,limit);
        if (concept==null || concept.length()>2048) throw new IllegalArgumentException("Invalid concept IRI");
        return store.readIfActive(dataset -> {
            if (!publication.canonicalManifestSha256().equals(store.status().manifestSha256()))
                return page(Availability.INCOMPATIBLE_PUBLICATION,List.of(),offset,limit);
            var asserted=dataset.getNamedModel(BASE+"graph/asserted");
            if (!asserted.contains(asserted.createResource(concept),RDF.type,SKOS.Concept))
                return page(Availability.UNKNOWN_CONCEPT,List.of(),offset,limit);
            var all=alignments.getOrDefault(concept,List.of());
            return page(all.isEmpty()?Availability.NO_REVIEWED_EVIDENCE:Availability.AVAILABLE,all,offset,limit);
        }, () -> page(Availability.FORMAL_UNAVAILABLE,List.of(),offset,limit));
    }

    public DeclarationResult declaration(RdfReleaseStore store,String revisionId) {
        if (revisionId==null || revisionId.length()>4096) throw new IllegalArgumentException("Invalid revision IRI");
        return store.readIfActive(dataset -> {
            if (!publication.canonicalManifestSha256().equals(store.status().manifestSha256()))
                return new DeclarationResult(Availability.INCOMPATIBLE_PUBLICATION,null);
            JsonNode node=details.get(revisionId);
            // Do not include an unbounded dependency collection in ordinary detail responses.
            if (node==null) return new DeclarationResult(Availability.NOT_IN_PROJECTION,null);
            return new DeclarationResult(Availability.AVAILABLE,details.get(revisionId).deepCopy());
        }, () -> new DeclarationResult(Availability.FORMAL_UNAVAILABLE,null));
    }

    public Page<Dependency> dependencies(RdfReleaseStore store,String revisionId,int offset,int limit) {
        bounds(offset,limit);
        if (revisionId==null || revisionId.length()>4096) throw new IllegalArgumentException("Invalid revision IRI");
        return store.readIfActive(dataset -> {
            if (!publication.canonicalManifestSha256().equals(store.status().manifestSha256()))
                return page(Availability.INCOMPATIBLE_PUBLICATION,List.of(),offset,limit);
            JsonNode node=details.get(revisionId);
            if (node==null) return page(Availability.NOT_IN_PROJECTION,List.of(),offset,limit);
            var all=dependencyIndex.get(revisionId);
            return page(Availability.AVAILABLE,all,offset,limit);
        }, () -> page(Availability.FORMAL_UNAVAILABLE,List.of(),offset,limit));
    }

    public Page<Evidence> evidenceDetails(RdfReleaseStore store,String concept,int offset,int limit) {
        var result=evidence(store,concept,offset,limit);
        return new Page<>(result.availability(),result.items().stream()
                .map(a->new Evidence(a,summaries.get(a.revisionId()),"reviewed")).toList(),result.offset(),result.total());
    }

    public ConceptEvidence conceptSummary(RdfReleaseStore store,String concept) {
        var result=evidence(store,concept,0,1);
        var rows=result.availability()==Availability.AVAILABLE?alignments.get(concept):List.<Alignment>of();
        var ids=new HashSet<String>();
        var systems=new TreeSet<String>();
        for(var a:rows){ids.add(a.revisionId());systems.add(summaries.get(a.revisionId()).formalSystem());}
        return new ConceptEvidence(result.availability(),concept,rows.size(),ids.size(),List.copyOf(systems));
    }

    public Page<DeclarationSummary> search(RdfReleaseStore store,String q,String source,String system,
            String kind,String concept,int offset,int limit) {
        bounds(offset,limit);
        return store.readIfActive(dataset -> {
            if(!publication.canonicalManifestSha256().equals(store.status().manifestSha256()))
                return page(Availability.INCOMPATIBLE_PUBLICATION,List.of(),offset,limit);
            if(concept!=null){
                var asserted=dataset.getNamedModel(BASE+"graph/asserted");
                if(!asserted.contains(asserted.createResource(concept),RDF.type,SKOS.Concept))
                    return page(Availability.UNKNOWN_CONCEPT,List.of(),offset,limit);
            }
            String term=q==null?"":q.strip().toLowerCase(Locale.ROOT);
            var matches=searchIndex.stream().filter(r->(source==null||r.summary().source().equalsIgnoreCase(source))
                    &&(system==null||r.summary().formalSystem().equalsIgnoreCase(system))
                    &&(kind==null||r.summary().kind().equalsIgnoreCase(kind))
                    &&(concept==null||r.concepts().contains(concept))
                    &&r.text().contains(term)).map(SearchRow::summary).toList();
            return page(Availability.AVAILABLE,matches,offset,limit);
        },()->page(Availability.FORMAL_UNAVAILABLE,List.of(),offset,limit));
    }
}
