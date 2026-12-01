package live.curricula.api;

import java.io.IOException;
import java.nio.file.Path;
import live.curricula.api.rdf.RdfPublications;
import live.curricula.api.rdf.FormalKnowledgeService;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(exclude = org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration.class)
public class CurriculaApiApplication {

    public record KnowledgeStatus(live.curricula.api.rdf.RdfReleaseStore.Status canonical,boolean managed,
                                  String receipt,String previousReceipt,FormalKnowledgeService.Status formal) {}
    public static void main(String[] args) throws IOException {
        if (args.length > 0 && ("rdf-rollback".equals(args[0]) || "rdf-import".equals(args[0]) || "knowledge-activate".equals(args[0]) || "knowledge-status".equals(args[0]) || "knowledge-install".equals(args[0]) || "knowledge-select".equals(args[0]) || "knowledge-rollback".equals(args[0]))) {
            String storage = System.getenv("CURRICULA_RDF_STORE");
            if (storage == null || storage.isBlank()) {
                throw new IllegalArgumentException("Set CURRICULA_RDF_STORE to the offline RDF store");
            }
            var registry = RdfPublications.registry(System.getenv("CURRICULA_RDF_PRODUCERS"));
            try (var store = new RdfPublications(Path.of(storage), registry)) {
                var status = switch (args[0]) {
                    case "knowledge-status" -> {
                        if(args.length!=1)throw new IllegalArgumentException("Usage: knowledge-status");
                        yield store.status();
                    }
                    case "knowledge-select" -> {
                        if(args.length!=2)throw new IllegalArgumentException("Usage: knowledge-select receipt-sha256");
                        yield store.selectKnowledge(args[1]);
                    }
                    case "knowledge-install" -> {
                        if(args.length!=3)throw new IllegalArgumentException("Usage: knowledge-install bundle receipt-sha256");
                        yield store.installKnowledge(Path.of(args[1]),args[2]);
                    }
                    case "knowledge-activate" -> {
                        if(args.length!=3)throw new IllegalArgumentException("Usage: knowledge-activate bundle receipt-sha256");
                        yield store.activateKnowledge(Path.of(args[1]),args[2]);
                    }
                    case "knowledge-rollback" -> {
                        if(args.length!=2)throw new IllegalArgumentException("Usage: knowledge-rollback expected-previous-receipt");
                        yield store.rollbackKnowledge(args[1]);
                    }
                    case "rdf-rollback" -> {
                        if (args.length > 2) throw new IllegalArgumentException("Usage: rdf-rollback [producer]");
                        yield store.rollback(args.length == 2 ? args[1] : "formal-sciences");
                    }
                    default -> {
                        if (args.length != 5) throw new IllegalArgumentException("Usage: rdf-import producer path digest commit");
                        yield store.ingest(args[1], Path.of(args[2]), args[3], args[4]);
                    }
                };
                System.out.println(tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(
                        new KnowledgeStatus(status,store.managedKnowledge(),store.knowledgeReceipt(),store.previousKnowledgeReceipt(),
                                "knowledge-status".equals(args[0])?new FormalKnowledgeService(store,new StandardEnvironment()).status():null)));
            }
            return;
        }
        SpringApplication.run(CurriculaApiApplication.class, args);
    }

}
