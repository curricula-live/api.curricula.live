package live.curricula.api.catalog;

import java.net.URI;
import java.util.List;
import java.util.TreeMap;
import live.curricula.api.rdf.RdfOntologyRegistry;
import org.apache.jena.query.Dataset;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.vocabulary.DCTerms;
import org.apache.jena.vocabulary.RDF;

/** Contextual, sourced cross-references; never promoted to asserted or inferred science. */
final class ArticleContextReferences {
    public record Reference(String id, String kind, String direction, String conceptIri, String label,
                            String sourceIri, String scopeNote) {}
    private static final String LEARNING = "https://curricula.live/ns/education#recommendedLearningContext";
    private static final int LIMIT = 40;

    static List<Reference> read(Dataset dataset, RdfOntologyRegistry registry,
                                RdfOntologyRegistry.Producer producer, String conceptIri) {
        Model provenance = dataset.getNamedModel(producer.graphIri("provenance"));
        Resource root = provenance.getResource(conceptIri);
        Property cross = provenance.getProperty(producer.namespace() + "vocab/scientificArticleCrossReference");
        Property learning = provenance.getProperty(LEARNING);
        var rows = new TreeMap<String, Reference>();
        collect(dataset, registry, provenance, root, cross, learning, false, rows);
        collect(dataset, registry, provenance, root, cross, learning, true, rows);
        return List.copyOf(rows.values());
    }

    private static void collect(Dataset dataset, RdfOntologyRegistry registry, Model provenance,
                                Resource root, Property cross, Property learning, boolean incoming,
                                TreeMap<String, Reference> rows) {
        var links = provenance.listResourcesWithProperty(incoming ? RDF.object : RDF.subject, root);
        try {
            while (links.hasNext()) {
                Resource statement = links.next();
                if (!statement.isURIResource() || !statement.hasProperty(RDF.type, RDF.Statement)) continue;
                var predicate = unique(statement, RDF.predicate);
                boolean crossReference = cross.equals(predicate), recommended = learning.equals(predicate);
                if (!crossReference && !(recommended && !incoming)) continue;
                var rootValue = unique(statement, incoming ? RDF.object : RDF.subject);
                var other = unique(statement, incoming ? RDF.subject : RDF.object);
                var source = unique(statement, DCTerms.source);
                var scope = unique(statement, DCTerms.description);
                if (!root.equals(rootValue) || other == null || !other.isURIResource()
                        || root.equals(other) || source == null || !source.isURIResource()
                        || scope == null || !scope.isLiteral()) continue;
                String otherIri = other.asResource().getURI(), sourceIri = source.asResource().getURI();
                String note = scope.asLiteral().getString();
                if (!https(sourceIri) || note.isBlank() || note.length() > 2000) continue;
                var target = registry.concept(dataset, otherIri).orElse(null);
                if (target == null) continue;
                var label = RdfOntologyRegistry.preferredLabel(target).orElse(null);
                if (label == null) continue;
                // Cross-references carry an explicit local contextual relation as well as a reification.
                if (crossReference && !provenance.contains(incoming ? other.asResource() : root, cross,
                        incoming ? root : other)) continue;
                if (recommended && !statement.hasProperty(DCTerms.type, "recommended-learning-progression")) continue;
                var reference = new Reference(statement.getURI(), crossReference ? "scientific-cross-reference" : "recommended-learning-context",
                        incoming ? "incoming" : "outgoing", otherIri, label, sourceIri, note);
                rows.put(reference.kind() + "|" + reference.direction() + "|" + reference.conceptIri()
                        + "|" + reference.id(), reference);
                if (rows.size() > LIMIT) rows.pollLastEntry();
            }
        } finally { links.close(); }
    }

    private static RDFNode unique(Resource node, Property property) {
        var values = node.listProperties(property);
        try {
            if (!values.hasNext()) return null;
            var value = values.next().getObject();
            return values.hasNext() ? null : value;
        } finally { values.close(); }
    }

    private static boolean https(String value) {
        try {
            var uri = URI.create(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null;
        } catch (IllegalArgumentException ex) { return false; }
    }
}
