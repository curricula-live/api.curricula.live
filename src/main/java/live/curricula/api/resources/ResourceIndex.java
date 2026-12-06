package live.curricula.api.resources;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public final class ResourceIndex {
    public enum Kind { PROGRAMMING_PROBLEM, THEORETICAL_EXERCISE, ARTICLE, OTHER }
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
    private record Entry(Resource resource, List<Relation> relations) {}
    private final Map<String,List<Entry>> byConcept;
    private final boolean preview;
    private final String manifestSha256;
    public boolean compatible(String digest) { return manifestSha256 == null || manifestSha256.equals(digest); }

    public ResourceIndex(@Value("${curricula.resources.index:}") String file,
                         @Value("${curricula.resources.private-preview:false}") boolean preview,
                         @Value("${server.address:}") String address) throws java.io.IOException {
        if (preview && !"127.0.0.1".equals(address))
            throw new IllegalArgumentException("Private resource preview requires explicit IPv4 loopback binding");
        this.preview=preview;
        if(file.isBlank()) { byConcept=Map.of(); manifestSha256=null; return; }
        var path=Path.of(file);
        if(Files.size(path)>32_000_000) throw new IllegalArgumentException("Resource index exceeds 32 MB");
        var snapshot=JsonMapper.builder().build().readValue(path.toFile(), Snapshot.class);
        if(snapshot.schemaVersion()!=1 || snapshot.ontologySha256()==null ||
                !snapshot.ontologySha256().matches("[0-9a-f]{64}") || snapshot.manifestSha256()==null ||
                !snapshot.manifestSha256().matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Unknown resource index schema or ontology digest");
        manifestSha256=snapshot.manifestSha256();
        var resources=new HashMap<String,Resource>();
        var ids=new HashSet<String>();
        for(var r:snapshot.resources()) {
            if(r.id()==null || !ids.add(r.id())) throw new IllegalArgumentException("Duplicate/missing resource identifier");
            if(r.provider()==null || !r.provider().matches("[a-z][a-z0-9-]{0,40}") || r.title()==null ||
                    r.title().isBlank() || r.type()==null || !safeUrl(r.url(),r.provider())) continue;
            if(!"VERIFIED".equals(r.urlStatus()) && !preview) continue;
            if(!"APPROVED".equals(r.publication()) && !(preview && "PENDING".equals(r.publication()))) continue;
            resources.put(r.id(),r);
        }
        var groups=new HashMap<String,Map<String,EnumSet<Relation>>>();
        for(var a:snapshot.alignments()) {
            if(!resources.containsKey(a.resourceId()) || a.relation()==null || a.conceptIri()==null ||
               !a.conceptIri().startsWith("https://curricula.live/id/formal-sciences/concept/") ||
               !("APPROVED".equals(a.review()) || preview && "CANDIDATE".equals(a.review()))) continue;
            groups.computeIfAbsent(a.conceptIri(),k->new HashMap<>()).computeIfAbsent(a.resourceId(),
                k->EnumSet.noneOf(Relation.class)).add(a.relation());
        }
        var index=new HashMap<String,List<Entry>>();
        groups.forEach((iri,entries)->index.put(iri,entries.entrySet().stream()
            .map(e->new Entry(resources.get(e.getKey()),List.copyOf(e.getValue())))
            .sorted(Comparator.comparing((Entry e)->e.resource.type()).thenComparing(e->e.resource.title(),String.CASE_INSENSITIVE_ORDER)
                .thenComparing(e->e.resource.id())).toList()));
        byConcept=Map.copyOf(index);
    }
    static boolean safeUrl(String raw,String provider) {
        if(raw==null || raw.length()>2048) return false;
        try {
            var u=URI.create(raw);
            if(!"https".equals(u.getScheme()) || u.getHost()==null || u.getUserInfo()!=null ||
               u.getPort()!=-1 || u.getRawQuery()!=null || u.getRawFragment()!=null) return false;
            // Each provider owns an explicit URL allowlist. Add new providers here after review.
            return "pbinfo".equals(provider) && "www.pbinfo.ro".equals(u.getHost()) &&
                   u.getRawPath().matches("/(?:probleme|articole|exercitii)/[0-9]+(?:/[A-Za-z0-9_-]+)?/?");
        } catch(IllegalArgumentException ex) { return false; }
    }
    public Page query(String iri,String provider,Kind type,int offset,int limit) {
        if(offset<0 || offset>100_000 || limit<1 || limit>100) throw new IllegalArgumentException("Invalid pagination");
        var entries=byConcept.getOrDefault(iri,List.of()).stream()
            .filter(e->provider==null || provider.equals(e.resource.provider()))
            .filter(e->type==null || type==e.resource.type()).toList();
        var items=entries.stream().skip(offset).limit(limit).map(e->{
            var r=e.resource;
            return new Item(r.id(),r.provider(),r.type(),r.title(),r.language(),r.url(),r.category(),r.subcategory(),
                    r.level(),r.difficulty(),e.relations,r.urlStatus());
        }).toList();
        return new Page(items,offset,limit,entries.size(),offset+items.size()<entries.size(),preview);
    }
}
