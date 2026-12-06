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
        var i=new ResourceIndex(fixture(false).toString(),false,"");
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
        assertThrows(IllegalArgumentException.class,()->new ResourceIndex(f,true,"0.0.0.0"));
        var i=new ResourceIndex(f,true,"127.0.0.1");
        assertTrue(i.query(iri,"pbinfo",null,0,1).hasMore());
        assertEquals(2,i.query(iri,null,null,1,1).total());
        assertFalse(i.query(iri,null,null,1,1).hasMore());
    }
    @Test void rejectDuplicateAndUnsafeUrls() throws Exception {
        assertThrows(IllegalArgumentException.class,()->new ResourceIndex(fixture(true).toString(),false,""));
        assertFalse(ResourceIndex.safeUrl("javascript:alert(1)","pbinfo"));
        assertFalse(ResourceIndex.safeUrl("https://www.pbinfo.ro@evil.example/probleme/1","pbinfo"));
        assertFalse(ResourceIndex.safeUrl("https://www.pbinfo.ro/probleme/1?next=x","pbinfo"));
    }
}
