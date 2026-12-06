package live.curricula.api.resources;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class ResourceIndexTests {
    @TempDir Path temp;
    final String iri="https://curricula.live/id/formal-sciences/concept/factorial";
    final String digest="a".repeat(64);

    private Path fixture(boolean duplicate) throws Exception {
        var row="""
          {"id":"pbinfo:problems:1","provider":"pbinfo","externalId":"1","type":"PROGRAMMING_PROBLEM",
           "title":"Example","url":"https://www.pbinfo.ro/probleme/1","publication":"PENDING","urlStatus":"UNVERIFIED"}
          """;
        var approved=row.replace("problems:1","problems:2").replace("probleme/1","probleme/2")
            .replace("PENDING","APPROVED").replace("UNVERIFIED","VERIFIED");
        var bad=approved.replace("problems:2","problems:3").replace("www.pbinfo.ro","evil.example");
        var a="""
           {"resourceId":"pbinfo:problems:1","conceptIri":"%s","relation":"PRACTISES","review":"CANDIDATE"}
           """.formatted(iri);
        var b=a.replace("problems:1","problems:2").replace("CANDIDATE","APPROVED");
        var c=b.replace("PRACTISES","REQUIRES");
        var d=b.replace("problems:2","problems:3");
        var json="""
            {"schemaVersion":1,"ontologyVersion":"test","ontologySha256":"%s","manifestSha256":"%s",
            "resources":[%s,%s,%s%s],"alignments":[%s,%s,%s,%s]}
            """.formatted(digest,digest,row,approved,bad,duplicate?","+row:"",a,b,c,d);
        return Files.writeString(temp.resolve("index.json"),json);
    }
    @Test void rightsAndLinksFailClosed() throws Exception {
        var f=fixture(false);
        var i=new ResourceIndex(f.toString(),ResourceIndex.sha256(Files.readAllBytes(f)),false,"");
        var page=i.query(iri,null,null,0,10);
        assertEquals(1,page.total());
        assertEquals(2,page.items().getFirst().relations().size());
        assertFalse(page.preview());
        assertFalse(i.compatible("b".repeat(64)));
        assertTrue(i.compatible(digest));
        assertEquals(0,i.query(iri,"other",null,0,10).total());
        assertEquals(0,i.query(iri,null,ResourceIndex.Kind.ARTICLE,0,10).total());
        assertEquals(0,i.query(iri+"-missing",null,null,0,10).total());
        assertThrows(IllegalArgumentException.class,()->i.query(iri,null,null,0,101));
    }
    @Test void privatePreviewExplicitlyLoopbackAndPaginated() throws Exception {
        var f=fixture(false).toString();
        assertThrows(IllegalArgumentException.class,()->new ResourceIndex(f,"",true,"0.0.0.0"));
        var i=new ResourceIndex(f,"",true,"127.0.0.1");
        assertTrue(i.query(iri,"pbinfo",null,0,1).hasMore());
        assertEquals(2,i.query(iri,null,null,1,1).total());
        assertFalse(i.query(iri,null,null,1,1).hasMore());
    }
    @Test void trustedDigestAndProviderPolicies() throws Exception {
        var f=fixture(false);
        assertThrows(IllegalArgumentException.class,()->new ResourceIndex(f.toString(),"",false,""));
        assertThrows(IllegalArgumentException.class,()->new ResourceIndex(f.toString(),"b".repeat(64),false,""));
        assertTrue(ResourceIndex.safeUrl("https://exercism.org/tracks/python/exercises/binary-search","exercism"));
        assertTrue(ResourceIndex.safeUrl("https://cses.fi/problemset/task/123","cses"));
        assertTrue(ResourceIndex.safeUrl("https://codeforces.com/contest/42/problem/A","codeforces"));
        assertTrue(ResourceIndex.safeUrl("https://atcoder.jp/contests/abc123/tasks/abc123_a","atcoder"));
        assertTrue(ResourceIndex.safeUrl("https://github.com/leanprover-community/NNG4/blob/"+"a".repeat(40)+"/Game/Levels/Addition/L01zero_add.lean","nng"));
        assertFalse(ResourceIndex.safeUrl("https://github.com/evil/NNG4/blob/"+"a".repeat(40)+"/Game/Levels/Addition/L01zero_add.lean","nng"));
        assertFalse(ResourceIndex.safeUrl("https://exercism.org.evil/tracks/python/exercises/binary-search","exercism"));
        assertFalse(ResourceIndex.safeUrl("https://exercism.org:443/tracks/python/exercises/binary-search","exercism"));
        assertFalse(ResourceIndex.safeUrl("https://exercism.org/tracks/python/exercises/binary-search?next=x","exercism"));
        assertFalse(ResourceIndex.safeUrl("https://cses.fi/problemset/task/123","pbinfo"));
        assertFalse(ResourceIndex.safeUrl("https://cses.fi/problemset/task/%2e%2e","cses"));
    }
    @Test void separatesIdentityFromReachability() throws Exception {
        for (String status : new String[]{"CATALOG_CORROBORATED","HISTORICAL_URL","HISTORICAL_ID","UNVERIFIED","HTTP_403"}) {
            var f=fixture(false);
            Files.writeString(f,Files.readString(f).replace("\"urlStatus\":\"VERIFIED\"","\"urlStatus\":\""+status+"\""));
            var index=new ResourceIndex(f.toString(),ResourceIndex.sha256(Files.readAllBytes(f)),false,"");
            assertEquals(ResourceIndex.publicLinkEvidence(status)?1:0,index.query(iri,null,null,0,10).total(),status);
        }
        assertTrue(ResourceIndex.publicLinkEvidence("CATALOG_CORROBORATED"));
        assertTrue(ResourceIndex.publicLinkEvidence("HISTORICAL_URL"));
        assertFalse(ResourceIndex.publicLinkEvidence("HISTORICAL_ID"));
        assertFalse(ResourceIndex.publicLinkEvidence("HTTP_403"));
        assertTrue(ResourceIndex.safeUrl("https://usaco.org/index.php?page=viewproblem2&cpid=965","usaco"));
        assertFalse(ResourceIndex.safeUrl("https://usaco.org/index.php?page=viewproblem2&cpid=965&redirect=other","usaco"));
        assertFalse(ResourceIndex.safeUrl("https://usaco.org/index.php?page=viewproblem2&cpid=965","pbinfo"));
        assertFalse(ResourceIndex.safeUrl("https://usaco.org/index.php?page=viewproblem2&cpid=965#x","usaco"));
    }
    @Test void actualR008PreviewPreservesExistingApprovals() throws Exception {
        String file=System.getenv("CURRICULA_EXERCISEBANK_PREVIEW");
        String priorFile=System.getenv("CURRICULA_EXERCISEBANK_PRIOR");
        org.junit.jupiter.api.Assumptions.assumeTrue(file!=null && priorFile!=null,
            "Set exact consolidated preview and previously approved index paths");
        var mapper=tools.jackson.databind.json.JsonMapper.builder().build();
        var bytes=Files.readAllBytes(Path.of(file));var priorBytes=Files.readAllBytes(Path.of(priorFile));
        var snapshot=mapper.readValue(bytes,ResourceIndex.Snapshot.class);
        var prior=mapper.readValue(priorBytes,ResourceIndex.Snapshot.class);
        var preview=new ResourceIndex(file,ResourceIndex.sha256(bytes),true,"127.0.0.1");
        var publicIndex=new ResourceIndex(file,ResourceIndex.sha256(bytes),false,"");
        var priorIndex=new ResourceIndex(priorFile,ResourceIndex.sha256(priorBytes),false,"");
        assertTrue(preview.compatible(snapshot.manifestSha256()));
        assertFalse(preview.compatible("0".repeat(64)));
        assertEquals(56,prior.resources().size());
        assertTrue(snapshot.resources().containsAll(prior.resources()));
        assertTrue(snapshot.alignments().containsAll(prior.alignments()));
        var expected=new java.util.HashMap<String,java.util.Set<String>>();
        for(var a:snapshot.alignments())
            expected.computeIfAbsent(a.conceptIri(),k->new java.util.HashSet<>()).add(a.resourceId());
        for(var group:expected.entrySet()) {
            String iri=group.getKey();var actual=new java.util.HashSet<String>();
            for(int offset=0;offset<group.getValue().size();offset+=100)
                preview.query(iri,null,null,offset,100).items().forEach(x->actual.add(x.id()));
            assertEquals(group.getValue(),actual,iri);
            assertEquals(priorIndex.query(iri,null,null,0,100),publicIndex.query(iri,null,null,0,100),iri);
        }
    }
    @Test void rejectDuplicateAndUnsafeUrls() throws Exception {
        var f=fixture(true);
        assertThrows(IllegalArgumentException.class,()->new ResourceIndex(f.toString(),ResourceIndex.sha256(Files.readAllBytes(f)),false,""));
        assertFalse(ResourceIndex.safeUrl("javascript:alert(1)","pbinfo"));
        assertFalse(ResourceIndex.safeUrl("https://www.pbinfo.ro@evil.example/probleme/1","pbinfo"));
        assertFalse(ResourceIndex.safeUrl("https://www.pbinfo.ro/probleme/1?next=x","pbinfo"));
    }
}
