package live.curricula.api.resources;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public final class ResourceIndex {
    public enum Kind { PROGRAMMING_PROBLEM, MATHEMATICAL_EXERCISE, THEORETICAL_EXERCISE, FORMAL_PROOF_EXERCISE, ARTICLE, OTHER }
    public enum Relation { PRACTISES, EXPLAINS, ASSESSES, ILLUSTRATES, REQUIRES }
    public record Resource(String id, String provider, String externalId, Kind type, String title,
                           String language, String url, String category, String subcategory, String level,
                           String difficulty, List<String> provenance, String sourceVersion, String publication, String urlStatus) {}
    public record Alignment(String resourceId, String conceptIri, Relation relation, String evidence,
                            String method, String review) {}
    public record Snapshot(int schemaVersion, String ontologyVersion, String ontologySha256, String manifestSha256,
                           List<Resource> resources, List<Alignment> alignments) {}
    public record Item(String id, String provider, Kind type, String title, String language,
                       String url, String category, String subcategory, String level, String difficulty,
                       List<Relation> relations, String urlStatus) {}
    public record Page(List<Item> items, int offset, int limit, int total, boolean hasMore, boolean preview) {}
    private record Entry(Resource resource, List<Relation> relations, int relevance) {}
    private final Map<String,List<Entry>> byConcept;
    private final boolean preview;
    private final String manifestSha256;
    public boolean compatible(String digest) { return manifestSha256 == null || manifestSha256.equals(digest); }

    public ResourceIndex(@Value("${curricula.resources.index:}") String file,
                         @Value("${curricula.resources.index-sha256:${CURRICULA_RESOURCES_INDEX_SHA256:}}") String trustedSha256,
                         @Value("${curricula.resources.private-preview:false}") boolean preview,
                         @Value("${server.address:}") String address) throws java.io.IOException {
        if (preview && !"127.0.0.1".equals(address))
            throw new IllegalArgumentException("Private resource preview requires explicit IPv4 loopback binding");
        this.preview=preview;
        if(file.isBlank()) { byConcept=Map.of(); manifestSha256=null; return; }
        var path=Path.of(file);
        if(Files.size(path)>32_000_000) throw new IllegalArgumentException("Resource index exceeds 32 MB");
        var bytes=Files.readAllBytes(path);
        if(bytes.length>32_000_000) throw new IllegalArgumentException("Resource index exceeds 32 MB");
        if(!preview || !trustedSha256.isBlank()) {
            if(!trustedSha256.matches("[0-9a-f]{64}") || !trustedSha256.equals(sha256(bytes)))
                throw new IllegalArgumentException("Resource publication requires an exact trusted SHA-256 pin");
        }
        var snapshot=JsonMapper.builder().build().readValue(bytes, Snapshot.class);
        if(snapshot.schemaVersion()!=1 || snapshot.ontologySha256()==null ||
                !snapshot.ontologySha256().matches("[0-9a-f]{64}") || snapshot.manifestSha256()==null ||
                !snapshot.manifestSha256().matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Unknown resource index schema or ontology digest");
        manifestSha256=snapshot.manifestSha256();
        var resources=new HashMap<String,Resource>();
        var ids=new HashSet<String>();
        for(var r:snapshot.resources()) {
            if(r.id()==null || !ids.add(r.id())) throw new IllegalArgumentException("Duplicate/missing resource identifier");
            if(r.externalId()==null || r.externalId().isBlank() || r.id().length()>512 || r.provider()==null || !r.provider().matches("[a-z][a-z0-9-]{0,40}") || r.title()==null ||
                    !r.id().startsWith(r.provider()+":") || r.title().isBlank() || r.title().length()>300 || r.type()==null || !safeUrl(r.url(),r.provider())) continue;
            if(!publicLinkEvidence(r.urlStatus()) && !preview) continue;
            if(!"APPROVED".equals(r.publication()) && !(preview && "PENDING".equals(r.publication()))) continue;
            resources.put(r.id(),r);
        }
        var groups=new HashMap<String,Map<String,EnumSet<Relation>>>();
        var relevance=new HashMap<String,Map<String,Integer>>();
        for(var a:snapshot.alignments()) {
            if(!resources.containsKey(a.resourceId()) || a.relation()==null || a.conceptIri()==null ||
               !a.conceptIri().startsWith("https://curricula.live/id/formal-sciences/concept/") ||
               !("APPROVED".equals(a.review()) || preview && "CANDIDATE".equals(a.review()))) continue;
            groups.computeIfAbsent(a.conceptIri(),k->new HashMap<>()).computeIfAbsent(a.resourceId(),
                k->EnumSet.noneOf(Relation.class)).add(a.relation());
            relevance.computeIfAbsent(a.conceptIri(),k->new HashMap<>()).merge(a.resourceId(), rank(a), Math::max);
        }
        var index=new HashMap<String,List<Entry>>();
        groups.forEach((iri,entries)->index.put(iri,entries.entrySet().stream()
            .map(e->new Entry(resources.get(e.getKey()),List.copyOf(e.getValue()),relevance.get(iri).get(e.getKey())))
            .sorted(Comparator.comparingInt(Entry::relevance).reversed().thenComparing(e->e.resource.type()).thenComparing(e->e.resource.title(),String.CASE_INSENSITIVE_ORDER)
                .thenComparing(e->e.resource.id())).toList()));
        byConcept=Map.copyOf(index);
    }
    static boolean safeUrl(String raw,String provider) {
        if(raw==null || provider==null || raw.length()>2048) return false;
        try {
            var u=URI.create(raw);
            if(!"https".equals(u.getScheme()) || u.getHost()==null || u.getUserInfo()!=null ||
               !u.getHost().equals(u.getRawAuthority()) || u.getPort()!=-1 || u.getRawFragment()!=null) return false;
            String h=u.getHost(), p=u.getRawPath();
            if(p==null) return false;
            if ("usaco".equals(provider))
                return h.equals("usaco.org") && p.equals("/index.php") &&
                    u.getRawQuery()!=null && u.getRawQuery().matches("page=viewproblem2&cpid=[1-9][0-9]*");
            if(u.getRawQuery()!=null) return false;
            return switch(provider) {
                case "pbinfo" -> h.equals("www.pbinfo.ro") && p.matches("/(?:probleme|articole|exercitii)/[0-9]+(?:/[A-Za-z0-9_-]+)?/?");
                case "codeforces" -> h.equals("codeforces.com") && p.matches("/(?:problemset/problem/[0-9]+/[A-Za-z0-9]+|contest/[0-9]+/problem/[A-Za-z0-9]+)");
                case "cses" -> h.equals("cses.fi") && p.matches("/problemset/task/[0-9]+/?");
                case "atcoder" -> h.equals("atcoder.jp") && p.matches("/contests/[A-Za-z0-9_-]+/tasks/[A-Za-z0-9_-]+");
                case "exercism" -> (h.equals("exercism.org") && p.matches("/tracks/[a-z0-9-]+/exercises/[a-z0-9-]+")) ||
                    (h.equals("github.com") && p.matches("/exercism/problem-specifications/blob/[a-f0-9]{40}/exercises/[a-z0-9-]+/(?:description|instructions)[.]md"));
                case "nng" -> h.equals("github.com") && p.matches("/leanprover-community/NNG4/blob/[a-f0-9]{40}/Game/Levels/[A-Za-z0-9_]+/L[0-9]+[A-Za-z0-9_]*[.]lean");
                case "mil" -> h.equals("github.com") && p.matches("/leanprover-community/mathematics_in_lean/blob/[a-f0-9]{40}/MIL/C[0-9]+_[A-Za-z0-9_]+/S[0-9]+_[A-Za-z0-9_]+[.]lean");
                case "discrete" -> h.equals("github.com") && p.matches("/oscarlevin/discrete-book/blob/[a-f0-9]{40}/source/exercises/[A-Za-z0-9_-]+[.]ptx");
                default -> false;
            };
        } catch(IllegalArgumentException ex) { return false; }
    }
    // A trusted publication can explicitly approve a reference without claiming HTTP success.
    // Reconstructed IDs alone, blocked/unknown status, and generic unverified links stay private.
    static boolean publicLinkEvidence(String status) {
        return "VERIFIED".equals(status) || "CATALOG_CORROBORATED".equals(status) || "HISTORICAL_URL".equals(status);
    }
    static String sha256(byte[] b) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)); }
        catch(java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static int rank(Alignment a) {
        int base=switch(a.relation()) {
            case PRACTISES, ASSESSES -> 40;
            case EXPLAINS -> 30;
            case ILLUSTRATES -> 20;
            case REQUIRES -> 10;
        };
        return base+("individual-source-inspection-v1".equals(a.method())?20:0);
    }
    public Page query(String iri,String provider,Kind type,int offset,int limit) {
        return query(iri,provider,type,null,null,offset,limit);
    }
    public Page query(String iri,String provider,Kind type,String language,String difficulty,int offset,int limit) {
        if(offset<0 || offset>100_000 || limit<1 || limit>100) throw new IllegalArgumentException("Invalid pagination");
        var entries=byConcept.getOrDefault(iri,List.of()).stream()
            .filter(e->provider==null || provider.equals(e.resource.provider()))
            .filter(e->type==null || type==e.resource.type())
            .filter(e->language==null || language.equals(e.resource.language()))
            .filter(e->difficulty==null || difficulty.equals(e.resource.difficulty())).toList();
        var items=entries.stream().skip(offset).limit(limit).map(e->{
            var r=e.resource;
            return new Item(r.id(),r.provider(),r.type(),r.title(),r.language(),r.url(),r.category(),r.subcategory(),
                    r.level(),r.difficulty(),e.relations,r.urlStatus());
        }).toList();
        return new Page(items,offset,limit,entries.size(),offset+items.size()<entries.size(),preview);
    }
}
