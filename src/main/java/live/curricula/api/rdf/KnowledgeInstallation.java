package live.curricula.api.rdf;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Operator-owned content-addressed installation. Only the store selection commits activation. */
record KnowledgeInstallation(Path directory,String canonicalDigest,String commit,String version,
                             String projectionDigest,String generation,List<String> shards,Map<String,String> canonicalRights) {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final long MAX_FILE=128L*1024*1024;
    private static final List<String> RIGHTS=List.of("NOTICE.md","Apache-2.0.txt","CC0-1.0.txt","MPL-2.0.txt");

    private static void require(boolean condition,String message)throws IOException{
        if(!condition)throw new IOException(message);
    }
    private static Path safe(Path base,String name)throws IOException{
        require(name!=null&&!name.isBlank()&&!name.contains("\\")&&!name.contains(":"),"Unsafe artifact path");
        Path relative=Path.of(name);
        require(!relative.isAbsolute()&&relative.normalize().equals(relative),"Unsafe artifact path");
        Path path=base;
        for(Path part:relative){
            require(!part.toString().equals(".")&&!part.toString().equals(".."),"Unsafe artifact path");
            path=path.resolve(part);
            require(!Files.isSymbolicLink(path),"Symbolic artifact path");
        }
        require(!Files.isSymbolicLink(base)&&Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&Files.size(path)<=MAX_FILE,
                "Missing or oversized artifact");
        return path;
    }
    private static JsonNode json(Path base,String name)throws IOException{
        Path path=safe(base,name);
        require(Files.size(path)<=1024*1024,"Metadata exceeds bound");
        JsonNode node=JSON.readTree(Files.readAllBytes(path));
        require(node!=null&&node.isObject(),"Expected metadata object");
        return node;
    }
    private static String pin(JsonNode node,String key)throws IOException{
        String value=node.path(key).asText();
        require(RdfReleaseVerifier.validDigest(value),"Invalid digest pin: "+key);
        return value;
    }
    static KnowledgeInstallation parse(Path directory,String digest)throws IOException{
        require(RdfReleaseVerifier.validDigest(digest),"Invalid receipt identity");
        require(!Files.isSymbolicLink(directory),"Symbolic installation");
        Path receipt=safe(directory,"receipt.json");
        require(Files.size(receipt)<=1024*1024,"Receipt exceeds bound");
        byte[] receiptBytes=Files.readAllBytes(receipt);
        require(java.util.HexFormat.of().formatHex(RdfReleaseVerifier.sha256Digest().digest(receiptBytes)).equals(digest),"Receipt checksum mismatch");
        var r=JSON.readTree(receiptBytes);
        require(r!=null&&r.isObject(),"Expected receipt object");
        require("curricula.knowledge-installation/v1".equals(r.path("contract").asText())
                &&"formal-sciences".equals(r.path("producer").asText())
                &&"curricula.rdf-release/v1".equals(r.path("canonical_contract").asText())
                &&"staging".equals(r.path("scope").asText())
                &&"candidate".equals(r.path("approval").asText()),"Unsupported installation receipt");
        String commit=r.path("canonical_commit").asText(),version=r.path("canonical_version").asText();
        require(RdfReleaseVerifier.validCommit(commit)&&!version.isBlank(),"Missing canonical identity");
        String canonical=pin(r,"canonical_manifest_sha256");
        String projection=null,generation=null;
        if(!r.path("projection_manifest_sha256").isNull()){
            projection=pin(r,"projection_manifest_sha256");generation=pin(r,"corpus_generation");
            require("curricula.formal-consumption/v1".equals(r.path("projection_contract").asText())
                    &&"curricula.formal-corpus/v1".equals(r.path("corpus_contract").asText()),"Invalid formal contracts");
        }else require(r.path("corpus_generation").isNull(),"Unexpected corpus pin");
        require(r.path("native_shards").isArray(),"Missing shard selection");
        List<String> shards=new ArrayList<>();
        for(var item:r.path("native_shards")){
            String name=item.asText();
            require(name.matches("[A-Za-z0-9_./%+@-]+\\.jsonl\\.gz")&&!name.contains(".."),"Invalid native shard path");
            shards.add(name);
        }
        require(shards.size()<=8&&new HashSet<>(shards).size()==shards.size()
                &&(projection!=null||shards.isEmpty()),"Invalid native scope");
        Map<String,String> rights=new TreeMap<>();
        var rightsNode=r.path("canonical_rights");
        if(!rightsNode.isMissingNode()){
            require(rightsNode.isObject()&&rightsNode.size()==2,"Expected canonical LICENSE and NOTICE.md identities");
            for(String name:List.of("LICENSE","NOTICE.md"))rights.put(name,pin(rightsNode,name));
        }
        // Optional provenance pins describe the transport/checkpoint artifacts;
        // runtime artifact identities are the independently pinned manifests.
        if(r.has("projection_source_commit"))require(projection!=null&&RdfReleaseVerifier.validCommit(
                r.path("projection_source_commit").asText()),"Invalid projection source commit");
        for(String key:List.of("projection_archive_sha256","corpus_archive_index_sha256"))
            if(r.has(key)){require(projection!=null,"Unexpected formal transport identity");pin(r,key);}
        return new KnowledgeInstallation(directory,canonical,commit.toLowerCase(Locale.ROOT),version,projection,generation,List.copyOf(shards),Map.copyOf(rights));
    }
    static KnowledgeInstallation read(Path root,String digest)throws IOException{
        require(RdfReleaseVerifier.validDigest(digest),"Invalid receipt identity");
        return parse(root.resolve("knowledge").resolve(digest),digest);
    }
    private List<String> nativeFiles()throws IOException{
        Path nativeRoot=directory.resolve("native");
        var m=json(nativeRoot,"manifest.json");
        require(RdfReleaseVerifier.sha256(safe(nativeRoot,"manifest.json")).equals(generation),"Corpus identity mismatch");
        List<String> files=new ArrayList<>(List.of("manifest.json",m.path("navigation").path("rdf").path("path").asText()));
        for(var right:m.path("rights"))files.add(right.path("path").asText());
        Set<String> found=new HashSet<>();
        for(var source:m.path("sources"))for(var part:source.path("partitions")){
            String name=part.path("declarations").path("path").asText();
            if(shards.contains(name)){
                found.add(name);files.add(name);files.add(part.path("rdf").path("path").asText());
            }
        }
        require(found.equals(new HashSet<>(shards))&&files.size()<=64,"Invalid corpus file roster");
        return files;
    }
    private void copy(Path stage)throws IOException{
        List<String> canonical=new ArrayList<>(RdfReleaseVerifier.files(RdfOntologyRegistry.FORMAL_SCIENCES));
        canonical.add("manifest.json");canonical.addAll(canonicalRights.keySet());
        copyFiles(directory,stage,List.of("receipt.json"));
        copyFiles(directory.resolve("canonical"),stage.resolve("canonical"),canonical);
        if(projectionDigest!=null){
            List<String> reviewed=new ArrayList<>(RIGHTS);reviewed.addAll(List.of("manifest.json","reviewed.json"));
            copyFiles(directory.resolve("reviewed"),stage.resolve("reviewed"),reviewed);
        }
        if(!shards.isEmpty())copyFiles(directory.resolve("native"),stage.resolve("native"),nativeFiles());
    }
    private static void copyFiles(Path source,Path target,List<String> files)throws IOException{
        long size=0;
        for(String name:files){
            Path in=safe(source,name),out=target.resolve(name);
            size+=Files.size(in);require(size<=256L*1024*1024,"Installation exceeds copy budget");
            Files.createDirectories(out.getParent());try(var stream=Files.newInputStream(in)){Files.copy(stream,out);}
        }
    }
    void validate()throws IOException{
        var canonical=RdfReleaseVerifier.verify(directory.resolve("canonical"),canonicalDigest);
        require(version.equals(canonical.version()),"Canonical version mismatch");
        for(var right:canonicalRights.entrySet()){
            Path file=safe(directory.resolve("canonical"),right.getKey());
            require(Files.size(file)<=1024*1024&&RdfReleaseVerifier.sha256(file).equals(right.getValue()),
                    "Canonical attribution checksum mismatch");
        }
        if(projectionDigest!=null)FormalEvidenceCatalog.open(directory.resolve("reviewed"),projectionDigest,canonicalDigest,generation);
        if(!shards.isEmpty())NativeDeclarationCatalog.open(directory.resolve("native"),generation,String.join(",",shards));
    }
    static KnowledgeInstallation install(Path root,Path bundle,String digest)throws IOException{
        var input=parse(bundle,digest);
        Path knowledge=Files.createDirectories(root.resolve("knowledge"));
        Path destination=knowledge.resolve(digest);
        if(Files.exists(destination)){
            var installed=read(root,digest);installed.validate();return installed;
        }
        Path stage=Files.createTempDirectory(knowledge,".staging-");
        try{
            input.copy(stage);
            parse(stage,digest).validate();
            try(var paths=Files.walk(stage)){
                for(Path path:paths.sorted(Comparator.reverseOrder()).toList()){
                    try(var file=FileChannel.open(path,Files.isDirectory(path)?StandardOpenOption.READ:StandardOpenOption.WRITE)){file.force(true);}
                    // Runtime never mutates accepted artifact files; owner can remove them for maintenance.
                    if(!Files.isDirectory(path))require(path.toFile().setReadOnly(),"Cannot protect installed artifact");
                }
            }
            Files.move(stage,destination,StandardCopyOption.ATOMIC_MOVE);
            try(var file=FileChannel.open(knowledge,StandardOpenOption.READ)){file.force(true);}
            return read(root,digest);
        }finally{
            if(Files.exists(stage))try(var paths=Files.walk(stage)){
                for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(path);
            }
        }
    }
}

