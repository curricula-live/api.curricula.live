package live.curricula.api.catalog;

import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import live.curricula.api.rdf.RdfOntologyRegistry.Producer;
import org.apache.jena.query.Dataset;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.ResourceFactory;
import org.apache.jena.vocabulary.DCTerms;
import org.apache.jena.vocabulary.RDF;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** J002 projection from one selected publication and its owned graph layers. */
final class ScientificArticleProjection {
    private static final String PROFILE = "curricula-scientific-article/v1";
    private static final String REVIEWED = "published-reviewed";
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern SYMBOL = Pattern.compile("[\\p{L}][\\p{L}\\p{N}_]*");
    private static final Pattern NUMBER = Pattern.compile("-?[0-9]+(\\.[0-9]+)?");
    private static final String PROV = "http://www.w3.org/ns/prov#";
    private static final Property DERIVED_FROM = ResourceFactory.createProperty(PROV + "wasDerivedFrom");
    private static final Property GENERATED_BY = ResourceFactory.createProperty(PROV + "wasGeneratedBy");
    private static final Map<String, Set<String>> SCOPES = Map.of(
            "definition", Set.of("necessary", "equivalent", "descriptive"),
            "observation", Set.of("scoped"),
            "specification", Set.of("algorithm-variant"),
            "proposition", Set.of("conditional"));
    private static final Set<String> CONDITIONS = Set.of("precondition", "postcondition", "invariant");
    private static final Set<String> BINARY = Set.of("eq", "ne", "lt", "le", "gt", "ge", "add",
            "sub", "mul", "implies", "iff", "in");
    private static final Set<String> VARIADIC = Set.of("and", "or", "intersection", "union");
    private static final List<String> FIELDS = List.of("id", "kind", "title", "language", "text",
            "claimScope", "scopeNote", "reviewState", "sourceIri", "expression", "conditions", "derivation");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    public record Article(String profile, String conceptIri, String manifestSha256, List<JsonNode> entries) {}
    public record Review(int projected, Map<String, Integer> withheldByReviewState, int invalid,
                         boolean truncated) {}
    record Result(Article article, Review review) {}

    static Result read(Dataset dataset, Producer producer, String conceptIri, String manifest, ScientificArticleAuthorizations authorizations) {
        if (!https(conceptIri) || manifest == null || !DIGEST.matcher(manifest).matches()) {
            return new Result(null, null);
        }
        Model provenance = dataset.getNamedModel(producer.graphIri("provenance"));
        Model asserted = dataset.getNamedModel(producer.graphIri("asserted"));
        Resource concept = provenance.getResource(conceptIri);
        Property relation = provenance.getProperty(producer.namespace() + "vocab/hasScientificCharacterisation");
        Property payload = provenance.getProperty(producer.namespace() + "vocab/scientificArticleEntry");
        var entries = new TreeMap<String, JsonNode>();
        var withheld = new TreeMap<String, Integer>();
        int invalid = 0;
        boolean truncated = false;
        var links = provenance.listObjectsOfProperty(concept, relation);
        try {
            while (links.hasNext()) {
                var node = links.next();
                if (!node.isURIResource() || !https(node.asResource().getURI())) {
                    invalid++;
                    continue;
                }
                Resource record = node.asResource();
                JsonNode entry = readEntry(record, payload);
                if (entry == null || !record.getURI().equals(text(entry, "id"))
                        || !conceptIri.equals(text(entry, "conceptIri"))
                        || !concept.equals(unique(record, DCTerms.subject))
                        || entry.has("manifestSha256") && !manifest.equals(text(entry, "manifestSha256"))) {
                    invalid++;
                    continue;
                }

                if (!valid(entry, record, concept, relation, provenance, asserted)) {
                    invalid++;
                    continue;
                }
                // RDF carries the immutable candidate; only external operator-pinned approval authorizes it.
                String state = text(entry, "reviewState");
                if (!"editorial-candidate".equals(state) || !authorizations.permits(manifest, conceptIri, record.getURI(), entry)) {
                    String reported = "editorial-candidate".equals(state) ? "awaiting-authorized-approval" : "unrecognized-or-missing";
                    withheld.merge(reported, 1, Integer::sum);
                    continue;
                }
                var projected = JSON.createObjectNode();
                for (String field : FIELDS) {
                    if (entry.hasNonNull(field)) projected.set(field, entry.get(field));
                }
                projected.put("reviewState", REVIEWED);
                entries.put(record.getURI(), projected);
                if (entries.size() > 40) {
                    entries.pollLastEntry();
                    truncated = true;
                }
            }
        } finally {
            links.close();
        }
        var article = entries.isEmpty() ? null : new Article(PROFILE, conceptIri, manifest, List.copyOf(entries.values()));
        var review = article == null && withheld.isEmpty() && invalid == 0 ? null
                : new Review(entries.size(), Map.copyOf(withheld), invalid, truncated);
        return new Result(article, review);
    }

    private static JsonNode readEntry(Resource record, Property payload) {
        RDFNode node = unique(record, payload);
        if (node == null || !node.isLiteral()) return null;
        var literal = node.asLiteral();
        String value = literal.getLexicalForm();
        if (!(RDF.uri + "JSON").equals(literal.getDatatypeURI()) || value.length() > 65536) return null;
        try {
            JsonNode entry = JSON.readTree(value);
            return entry instanceof ObjectNode ? entry : null;
        } catch (tools.jackson.core.JacksonException ex) {
            return null;
        }
    }

    private static boolean valid(JsonNode entry, Resource record, Resource concept, Property relation,
                                 Model provenance, Model asserted) {
        String kind = text(entry, "kind");
        String source = text(entry, "sourceIri");
        if (kind == null || !SCOPES.containsKey(kind)
                || !SCOPES.get(kind).contains(entry.path("claimScope").asText(""))
                || !present(text(entry, "title"), 240) || !present(text(entry, "scopeNote"), 2000)
                || entry.hasNonNull("language") && !present(text(entry, "language"), 35)
                || !statement(entry) || !https(source)) return false;
        Resource sourceNode = provenance.getResource(source);
        if (!sourceNode.equals(unique(record, DCTerms.source))
                || !sourceAssertion(provenance, concept, relation, record, sourceNode)) return false;

        JsonNode conditions = entry.path("conditions");
        if (entry.hasNonNull("conditions")) {
            if (!conditions.isArray() || conditions.size() > 12) return false;
            for (var condition : conditions) {
                if (!CONDITIONS.contains(condition.path("role").asText("")) || !statement(condition)) return false;
            }
        }
        if ("specification".equals(kind) && conditions.isEmpty()) return false;
        return "proposition".equals(kind) ? checked(entry.path("derivation"), record, provenance, asserted)
                : !entry.hasNonNull("derivation");
    }

    private static boolean sourceAssertion(Model provenance, Resource concept, Property relation,
                                           Resource record, Resource source) {
        var assertions = provenance.listResourcesWithProperty(RDF.object, record);
        try {
            while (assertions.hasNext()) {
                var assertion = assertions.next();
                if (assertion.isURIResource() && https(assertion.getURI())
                        && assertion.hasProperty(RDF.type, RDF.Statement)
                        && concept.equals(unique(assertion, RDF.subject))
                        && relation.equals(unique(assertion, RDF.predicate))
                        && source.equals(unique(assertion, DCTerms.source))
                        && assertion.hasProperty(DERIVED_FROM, record)) return true;
            }
            return false;
        } finally {
            assertions.close();
        }
    }

    private static boolean checked(JsonNode trace, Resource record, Model provenance, Model asserted) {
        String ruleIri = text(trace, "ruleIri");
        JsonNode premises = trace.path("premises");
        if (!"checked".equals(text(trace, "status")) || !https(ruleIri)
                || !present(text(trace, "ruleLabel"), 200) || !premises.isArray()
                || premises.isEmpty() || premises.size() > 12) return false;
        Resource rule = provenance.getResource(ruleIri);
        if (!rule.equals(unique(record, GENERATED_BY)) || !rule.hasProperty(DCTerms.description)) return false;

        var seen = new HashSet<String>();
        for (var premise : premises) {
            String iri = text(premise, "assertionIri");
            if (!https(iri) || iri.equals(ruleIri) || iri.equals(record.getURI()) || !seen.add(iri)
                    || !statement(premise)) return false;
            Resource evidence = provenance.getResource(iri);
            if (!record.hasProperty(DERIVED_FROM, evidence) || !resolved(evidence, premise, asserted)) return false;
        }
        return true;
    }

    private static boolean resolved(Resource evidence, JsonNode premise, Model asserted) {
        if (evidence.hasProperty(RDF.type, RDF.Statement)) {
            var subject = unique(evidence, RDF.subject);
            var predicate = unique(evidence, RDF.predicate);
            var object = unique(evidence, RDF.object);
            return subject != null && subject.isURIResource() && predicate != null && predicate.isURIResource()
                    && object != null && evidence.hasProperty(DCTerms.source)
                    && asserted.contains(subject.asResource(), asserted.getProperty(predicate.asResource().getURI()), object);
        }
        var description = unique(evidence, DCTerms.description);
        return description != null && description.isLiteral()
                && description.asLiteral().getString().equals(text(premise, "text"));
    }

    private static RDFNode unique(Resource node, Property property) {
        var values = node.listProperties(property);
        try {
            if (!values.hasNext()) return null;
            var value = values.next().getObject();
            return values.hasNext() ? null : value;
        } finally {
            values.close();
        }
    }

    private static boolean statement(JsonNode node) {
        boolean prose = node.hasNonNull("text");
        boolean notation = node.hasNonNull("expression");
        return (prose || notation) && (!prose || present(text(node, "text"), 4000))
                && (!notation || expression(node.get("expression"), 0, new int[]{64}));
    }

    private static boolean expression(JsonNode node, int depth, int[] remaining) {
        if (!node.isObject() || depth >= 10 || --remaining[0] < 0) return false;
        String op = text(node, "op");
        if (op == null) return false;
        JsonNode arguments = node.path("args");
        if (node.hasNonNull("args") && !arguments.isArray()) return false;
        int arity = arguments.size();
        if ("symbol".equals(op) || "number".equals(op)) {
            String value = text(node, "value");
            return arity == 0 && present(value, 40)
                    && ("symbol".equals(op) ? SYMBOL : NUMBER).matcher(value).matches();
        }
        if (arity > 8 || node.hasNonNull("value")) return false;
        boolean supported = switch (arity) {
            case 0 -> false;
            case 1 -> "not".equals(op);
            case 2 -> BINARY.contains(op) || VARIADIC.contains(op);
            default -> VARIADIC.contains(op);
        };
        if (!supported) return false;
        for (var arg : arguments) if (!expression(arg, depth + 1, remaining)) return false;
        return true;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private static boolean present(String value, int limit) {
        return value != null && !value.isBlank() && value.length() <= limit;
    }

    private static boolean https(String value) {
        if (!present(value, 2048)) return false;
        try {
            URI uri = URI.create(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
