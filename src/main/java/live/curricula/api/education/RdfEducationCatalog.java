package live.curricula.api.education;

import java.net.URI;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import live.curricula.api.rdf.RdfOntologyRegistry;
import live.curricula.api.rdf.RdfQueryStore;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.ResourceFactory;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.rdf.model.StmtIterator;
import org.apache.jena.vocabulary.DCTerms;
import org.apache.jena.vocabulary.RDF;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public final class RdfEducationCatalog implements EducationCatalog {
    public static final String VOCAB = "https://curricula.live/ns/education#";
    private static final int LIMIT = 100;
    private static final Property CURRICULUM_MAPPING = ResourceFactory.createProperty(VOCAB + "curriculumMapping");
    private static final Property DERIVED_FROM = ResourceFactory.createProperty("http://www.w3.org/ns/prov#wasDerivedFrom");
    private static final Comparator<Record> ORDER = Comparator.comparing(Record::value)
            .thenComparing(Record::language).thenComparing(Record::graphIri);
    private final RdfQueryStore store;
    private final RdfOntologyRegistry registry;
    private final List<RdfOntologyRegistry.Producer> producers;

    public RdfEducationCatalog(RdfQueryStore store, RdfOntologyRegistry registry,
                               @Value("${CURRICULA_RDF_EDUCATION_PRODUCERS:}") String configured) {
        this.store = store;
        this.registry = registry;
        var ids = Arrays.stream(configured.split(",", -1)).map(String::strip)
                .filter(id -> !id.isBlank()).collect(Collectors.toSet());
        producers = registry.producers().stream().filter(p -> ids.contains(p.id())).toList();
        if (producers.size() != ids.size()) {
            throw new IllegalArgumentException("An educational producer is not registered");
        }
    }

    @Override public Context context(String conceptIri) {
        RdfOntologyRegistry.requireAbsoluteIri(conceptIri);
        return store.read(dataset -> {
            if (registry.concept(dataset, conceptIri).isEmpty()) throw new NoSuchElementException();
            var prerequisites = new Results();
            var mappings = new Results();
            var notes = new Results();
            boolean available = false;
            for (var producer : producers) {
                String graph = producer.graphIri("asserted");
                if (!dataset.containsNamedModel(graph)) continue;
                available = true;
                var model = dataset.getNamedModel(graph);
                var concept = model.getResource(conceptIri);
                each(model.listStatements(null, ResourceFactory.createProperty(VOCAB + "prerequisiteOf"), concept),
                        row -> {
                            if (row.getSubject().isURIResource() && !row.getSubject().equals(concept)) {
                                registry.concept(dataset, row.getSubject().getURI()).ifPresent(canonical ->
                                        prerequisites.add(new Record(canonical.getURI(), "", graph,
                                                RdfOntologyRegistry.preferredLabel(canonical).orElse(null), null)));
                            }
                        });
                String provenanceGraph = producer.graphIri("provenance");
                var provenance = dataset.getNamedModel(provenanceGraph);
                addCurriculumPlacements(provenance, conceptIri, provenanceGraph, mappings);
                each(model.listStatements(concept, CURRICULUM_MAPPING, (org.apache.jena.rdf.model.RDFNode) null),
                        row -> {
                            if (row.getObject().isURIResource()) {
                                var locator = provenance.getResource(row.getResource().getURI());
                                var description = locator.getProperty(DCTerms.description);
                                mappings.add(new Record(locator.getURI(), "", graph,
                                        description != null && description.getObject().isLiteral()
                                                ? description.getString() : null, null));
                            }
                        });
                each(model.listStatements(concept, ResourceFactory.createProperty(VOCAB + "teachingNote"), (org.apache.jena.rdf.model.RDFNode) null),
                        row -> {
                            if (row.getObject().isLiteral()) {
                                var literal = row.getLiteral();
                                notes.add(new Record(literal.getString(), literal.getLanguage(), graph));
                            }
                        });
            }
            return new Context(conceptIri, available, prerequisites.copy(), mappings.copy(), notes.copy(),
                    prerequisites.truncated || mappings.truncated || notes.truncated);
        });
    }

    /** Published curriculum placements use explicit sourced reifications in the producer's evidence graph. */
    private static void addCurriculumPlacements(Model provenance, String conceptIri, String graph, Results results) {
        each(provenance.listStatements(null, RDF.subject, provenance.getResource(conceptIri)), statement -> {
            Resource placement = statement.getSubject();
            if (!placement.isURIResource() || !placement.hasProperty(RDF.type, RDF.Statement)
                    || !placement.hasProperty(RDF.predicate, CURRICULUM_MAPPING)
                    || !placement.hasProperty(DCTerms.type, "curriculum-placement")) return;
            var target = placement.getProperty(RDF.object);
            var source = placement.getProperty(DCTerms.source);
            var description = placement.getProperty(DCTerms.identifier);
            if (target == null || !target.getObject().isURIResource()
                    || source == null || !source.getObject().isURIResource()
                    || description == null || !description.getObject().isLiteral()
                    || !placement.hasProperty(DERIVED_FROM, target.getObject())) return;
            String sourceIri = source.getResource().getURI();
            if (https(sourceIri)) {
                results.add(new Record(target.getResource().getURI(), description.getLanguage(), graph,
                        description.getString(), sourceIri));
            }
        });
    }

    private static boolean https(String value) {
        try {
            var uri = URI.create(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static void each(StmtIterator iterator, Consumer<Statement> action) {
        try { iterator.forEachRemaining(action); } finally { iterator.close(); }
    }

    private static final class Results {
        private final TreeSet<Record> records = new TreeSet<>(ORDER);
        private boolean truncated;

        void add(Record record) {
            records.add(record);
            if (records.size() > LIMIT) {
                records.pollLast();
                truncated = true;
            }
        }

        List<Record> copy() { return List.copyOf(records); }
    }
}
