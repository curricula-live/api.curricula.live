package live.curricula.api.catalog;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import live.curricula.api.rdf.RdfOntologyRegistry;
import live.curricula.api.rdf.RdfReleaseStore;
import live.curricula.api.rdf.RdfQueryStore;
import org.apache.jena.query.QueryExecutionFactory;
import org.apache.jena.query.QuerySolution;
import org.apache.jena.rdf.model.Literal;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.DCTerms;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.SKOS;

/** Read-only RDF-native query adapter. Never relies on default-graph unions. */
public final class JenaKnowledgeCatalog implements KnowledgeCatalog {
    private static final String NS = RdfReleaseStore.BASE;
    private static final String ASSERTED = NS + "graph/asserted";
    private static final List<Property> SEARCH_PROPERTIES =
            List.of(SKOS.prefLabel, SKOS.altLabel, SKOS.definition, SKOS.notation, DCTerms.identifier);
    private static final Comparator<ConceptSummary> SEARCH_ORDER = Comparator.comparing(
            (ConceptSummary concept) -> concept.label().toLowerCase(Locale.ROOT))
            .thenComparing(ConceptSummary::iri)
            .thenComparing(ConceptSummary::label);
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern SEPARATORS = Pattern.compile("[-_\\s]+");
    private static final Comparator<Ranked> RANK_ORDER = Comparator.comparingInt(Ranked::rank).reversed()
            .thenComparing(Ranked::concept, SEARCH_ORDER);
    private final RdfQueryStore store;
    private final RdfOntologyRegistry ontologies;
    private final ScientificArticleAuthorizations articleAuthorizations;

    public JenaKnowledgeCatalog(RdfQueryStore store) {
        this(store, RdfOntologyRegistry.DEFAULT);
    }

    public JenaKnowledgeCatalog(RdfQueryStore store, RdfOntologyRegistry ontologies) {
        this(store, ontologies, ScientificArticleAuthorizations.none());
    }

    public JenaKnowledgeCatalog(RdfQueryStore store, RdfOntologyRegistry ontologies,
                                ScientificArticleAuthorizations articleAuthorizations) {
        this.store = store;
        this.ontologies = ontologies;
        this.articleAuthorizations = articleAuthorizations;
    }

    public static String slugFromIri(String iri) {
        int index = iri.lastIndexOf('/');
        return index < 0 ? iri : iri.substring(index + 1);
    }

    private static ConceptSummary summary(Resource resource, Literal label) {
        return new ConceptSummary(resource.getURI(), slugFromIri(resource.getURI()), label.getString());
    }

    @Override public boolean available() { return store.available(); }

    @Override public List<ConceptSummary> list(int limit) {
        return browse(null, 0, limit);
    }

    public List<ConceptSummary> browse(String domain, int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Invalid pagination");
        }
        String sparql = """
                PREFIX skos: <http://www.w3.org/2004/02/skos/core#>
                SELECT DISTINCT ?c ?label WHERE {
                  GRAPH <%s> {
                    ?c a skos:Concept ; skos:prefLabel ?label .
                    FILTER(LANG(?label) = "" || LANGMATCHES(LANG(?label), "en"))
                    %s
                  }
                }
                ORDER BY LCASE(STR(?label)) ?c
                OFFSET %d LIMIT %d
                """.formatted(ASSERTED,
                        (domain == null || domain.isBlank()) ? "" : 
                        "?c skos:inScheme <" + NS + "scheme/" + domain + "> .",
                        offset, limit);
        if (domain != null && !domain.isBlank() && !domain.matches("[a-z][-a-z0-9]*")) {
            throw new IllegalArgumentException("Invalid domain");
        }
        return store.readFormal(dataset -> {
            List<ConceptSummary> list = new ArrayList<>();
            try (var query = QueryExecutionFactory.create(sparql, dataset)) {
                var rs = query.execSelect();
                while (rs.hasNext()) {
                    QuerySolution row = rs.nextSolution();
                    list.add(summary(row.getResource("c"), row.getLiteral("label")));
                }
            }
            return list;
        });
    }

    private record Ranked(ConceptSummary concept, int rank) { }

    public record SearchPage(List<ConceptSummary> concepts, String suggestion) {}

    @Override public List<ConceptSummary> search(String text, int limit) {
        return search(text, limit, null);
    }

    public List<ConceptSummary> search(String text, int limit, String producerId) {
        return searchPage(text, limit, producerId, false).concepts();
    }

    public SearchPage searchPage(String text, int limit, String producerId) {
        return searchPage(text, limit, producerId, true);
    }

    private SearchPage searchPage(String text, int limit, String producerId, boolean suggest) {
        var selectedProducers = producerId == null ? List.of(RdfOntologyRegistry.FORMAL_SCIENCES)
                : ontologies.producers().stream().filter(p -> "all".equals(producerId) || p.id().equals(producerId)).toList();
        if (selectedProducers.isEmpty()) throw new IllegalArgumentException("Unknown ontology producer");
        if (text == null || text.isBlank() || text.codePointCount(0, text.length()) > 160
                || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Provide searchable text of at most 160 characters and a limit of 1..100");
        }
        String needle = normalize(text);
        if (needle.isBlank()) return new SearchPage(List.of(), null);
        java.util.function.Function<org.apache.jena.query.Dataset, SearchPage> query = dataset -> {
            var best = new PriorityQueue<>(limit, RANK_ORDER.reversed());
            var asserted = selectedProducers.stream().map(p -> dataset.getNamedModel(p.graphIri("asserted"))).toList();
            for (var model : asserted) addMatches(model, needle, limit, best);
            var results = best.stream().sorted(RANK_ORDER).map(Ranked::concept).toList();
            return new SearchPage(results, suggest && results.isEmpty() ? spellingSuggestion(asserted, needle) : null);
        };
        return producerId == null ? store.readFormal(query) : store.read(query);
    }

    private static void addMatches(Model asserted, String needle, int limit, PriorityQueue<Ranked> best) {
        for (var match : matchingSubjects(asserted, needle).entrySet()) {
            Resource subject = match.getKey();
            if (!asserted.contains(subject, RDF.type, SKOS.Concept)) continue;
            var labels = subject.listProperties(SKOS.prefLabel);
            ConceptSummary selected = null;
            try {
                while (labels.hasNext()) {
                    if (!(labels.nextStatement().getObject() instanceof Literal label)
                            || !displayLanguage(label)) continue;
                    var candidate = summary(subject, label);
                    if (selected == null || SEARCH_ORDER.compare(candidate, selected) < 0) selected = candidate;
                }
            } finally {
                labels.close();
            }
            if (selected == null) continue;
            var candidate = new Ranked(selected, match.getValue());
            if (best.size() < limit) best.add(candidate);
            else if (RANK_ORDER.compare(candidate, best.element()) < 0) {
                best.remove();
                best.add(candidate);
            }
        }
    }

    /** Use each searchable predicate's TDB2 index and keep one relevance score per matching concept. */
    private static Map<Resource, Integer> matchingSubjects(Model asserted, String needle) {
        var matches = new HashMap<Resource, Integer>();
        String singularNeedle = singularPhrase(needle);
        var concepts = asserted.listResourcesWithProperty(RDF.type, SKOS.Concept);
        try {
            while (concepts.hasNext()) {
                Resource concept = concepts.next();
                if (concept.isURIResource()) recordRank(matches, concept, rank(slugFromIri(concept.getURI()), needle, singularNeedle, 1));
            }
        } finally {
            concepts.close();
        }
        for (Property property : SEARCH_PROPERTIES) {
            int labelPriority = property.equals(SKOS.prefLabel) ? 2 : property.equals(SKOS.altLabel) ? 1 : 0;
            var terms = asserted.listStatements(null, property, (RDFNode) null);
            try {
                while (terms.hasNext()) {
                    var statement = terms.nextStatement();
                    if (!statement.getSubject().isURIResource()) continue;
                    String value = switch (statement.getObject()) {
                        case Literal literal -> literal.getLexicalForm();
                        case Resource resource when resource.isURIResource() -> resource.getURI();
                        default -> "";
                    };
                    recordRank(matches, statement.getSubject(), rank(value, needle, singularNeedle, labelPriority == 1 ? 2 : labelPriority == 2 ? 3 : 0));
                }
            } finally {
                terms.close();
            }
        }
        return matches;
    }

    private static void recordRank(Map<Resource, Integer> matches, Resource concept, int rank) {
        if (rank > 0) matches.merge(concept, rank, Math::max);
    }

    private static int rank(String value, String needle, String singularNeedle, int labelPriority) {
        String normalized = normalize(value);
        if (labelPriority == 0) return normalized.contains(needle) ? 1 : 0;
        if (normalized.equals(needle)) return 80 + labelPriority;
        String singular = singularPhrase(normalized);
        if (singular.equals(singularNeedle)) return 70 + labelPriority;
        if (singular.startsWith(singularNeedle + " ")) return 60 + labelPriority;
        if ((" " + singular + " ").contains(" " + singularNeedle + " ")) return 50 + labelPriority;
        if (normalized.startsWith(needle)) return 30 + labelPriority;
        return normalized.contains(needle) ? 20 + labelPriority : 0;
    }

    private static String singularPhrase(String phrase) {
        // Conservative inflection matching for ordinary English labels. No semantic substitutions.
        if (phrase.indexOf('s') < 0) return phrase;
        return java.util.Arrays.stream(phrase.split(" ")).map(word -> {
            if (word.length() > 4 && word.endsWith("ies")) return word.substring(0, word.length() - 3) + "y";
            if (word.length() > 3 && word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("us")
                    && !word.endsWith("is") && !word.endsWith("es")) return word.substring(0, word.length() - 1);
            return word;
        }).collect(java.util.stream.Collectors.joining(" "));
    }

    private static String spellingSuggestion(List<Model> models, String needle) {
        if (needle.length() < 5 || needle.length() > 42 || !needle.matches("[a-z]+( [a-z]+){0,3}")) return null;
        String[] words = needle.split(" ");
        int best = 3;
        String label = null;
        String identity = null;
        boolean tied = false;
        for (var model : models) {
            var labels = model.listStatements(null, SKOS.prefLabel, (RDFNode) null);
            try {
                while (labels.hasNext()) {
                    var statement = labels.next();
                    if (!statement.getSubject().isURIResource() || !(statement.getObject() instanceof Literal literal)
                            || !displayLanguage(literal) || !model.contains(statement.getSubject(), RDF.type, SKOS.Concept)) continue;
                    String[] candidate = normalize(literal.getString()).split(" ");
                    if (candidate.length != words.length) continue;
                    int edits = 0;
                    for (int i = 0; i < words.length; i++) {
                        if (words[i].equals(candidate[i])) continue;
                        if (words[i].length() < 4 || !oneEdit(words[i], candidate[i])) { edits = 3; break; }
                        edits++;
                    }
                    String iri = statement.getSubject().getURI();
                    if (edits == best && edits < 3 && !iri.equals(identity)) tied = true;
                    if (edits > 0 && edits < best) {
                        best = edits;
                        label = literal.getString();
                        identity = iri;
                        tied = false;
                    }
                }
            } finally { labels.close(); }
        }
        return tied ? null : label;
    }

    private static boolean oneEdit(String left, String right) {
        if (Math.abs(left.length() - right.length()) > 1) return false;
        if (left.length() > right.length()) return oneEdit(right, left);
        int start = 0;
        while (start < left.length() && left.charAt(start) == right.charAt(start)) start++;
        if (left.length() != right.length()) return left.regionMatches(start, right, start + 1, left.length() - start);
        if (start == left.length()) return true;
        if (left.regionMatches(start + 1, right, start + 1, left.length() - start - 1)) return true;
        return start + 1 < left.length() && left.charAt(start) == right.charAt(start + 1)
                && left.charAt(start + 1) == right.charAt(start)
                && left.regionMatches(start + 2, right, start + 2, left.length() - start - 2);
    }

    private static String normalize(String text) {
        String folded = text.toLowerCase(Locale.ROOT);
        if (folded.chars().anyMatch(character -> character > 127)) {
            folded = MARKS.matcher(Normalizer.normalize(folded, Normalizer.Form.NFD)).replaceAll("");
        }
        return SEPARATORS.matcher(folded).replaceAll(" ").strip();
    }

    /** The v1 wire format lists canonical formal-sciences slugs without projecting RDF terms. */
    public List<String> canonicalSlugs() {
        return store.readFormal(dataset -> {
            var slugs = new TreeSet<String>();
            var concepts = dataset.getNamedModel(ASSERTED).listResourcesWithProperty(RDF.type, SKOS.Concept);
            try {
                while (concepts.hasNext()) {
                    Resource concept = concepts.next();
                    if (concept.isURIResource() && RdfOntologyRegistry.FORMAL_SCIENCES.ownsConcept(concept.getURI())) {
                        slugs.add(slugFromIri(concept.getURI()));
                    }
                }
            } finally {
                concepts.close();
            }
            return List.copyOf(slugs);
        });
    }

    private static boolean displayLanguage(Literal label) {
        String language = label.getLanguage().toLowerCase(Locale.ROOT);
        return language.isEmpty() || language.equals("en") || language.startsWith("en-");
    }

    public record Definition(String text, String language) { }
    public record Subject(String iri, String label) { }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Documentation(String iri, List<Definition> definitions, List<Definition> aliases,
                                List<Subject> subjects, String manifestSha256,
                                ScientificArticleProjection.Article scientificArticle,
                                ScientificArticleProjection.Review scientificArticleReview,
                                List<ArticleContextReferences.Reference> contextualReferences) { }

    public Optional<Documentation> documentation(String iri) {
        var producer = ontologies.ownerOf(iri).orElse(null);
        if (producer == null) return Optional.empty();
        return store.read(dataset -> ontologies.concept(dataset, iri).map(concept -> {
            // The producer's read lock is held for the lifetime of this dataset view.
            String manifest = store.status(producer.id()).manifestSha256();
            var subjects = new java.util.TreeMap<String, Subject>();
            var schemes = concept.listProperties(SKOS.inScheme);
            try {
                while (schemes.hasNext()) {
                    if (schemes.next().getObject() instanceof Resource scheme && scheme.isURIResource()) {
                        RdfOntologyRegistry.preferredLabel(scheme).ifPresent(label ->
                                subjects.put(scheme.getURI(), new Subject(scheme.getURI(), label)));
                        if (subjects.size() > 20) subjects.pollLastEntry();
                    }
                }
            } finally {
                schemes.close();
            }
            var article = ScientificArticleProjection.read(dataset, producer, iri, manifest, articleAuthorizations);
            return new Documentation(iri, documentationTerms(concept, SKOS.definition),
                    documentationTerms(concept, SKOS.altLabel), List.copyOf(subjects.values()),
                    manifest, article.article(), article.review(),
                    ArticleContextReferences.read(dataset, ontologies, producer, iri));
        }));
    }

    private static List<Definition> documentationTerms(Resource concept, org.apache.jena.rdf.model.Property property) {
        var values = new TreeSet<>(Comparator.comparing(Definition::language).thenComparing(Definition::text));
        var terms = concept.listProperties(property);
        try {
            while (terms.hasNext()) {
                if (terms.next().getObject() instanceof Literal literal) {
                    values.add(new Definition(literal.getString(), literal.getLanguage()));
                    if (values.size() > 20) values.pollLast();
                }
            }
        } finally {
            terms.close();
        }
        return List.copyOf(values);
    }

    @Override public Optional<ConceptSummary> findBySlug(String slug) {
        if (slug == null || !slug.matches("[a-z0-9][-a-z0-9]*")) return Optional.empty();
        String iri = NS + "concept/" + slug;
        return store.readFormal(dataset -> ontologies.concept(dataset, iri)
                .flatMap(concept -> RdfOntologyRegistry.preferredLabel(concept)
                        .map(label -> new ConceptSummary(iri, slug, label))));
    }

    public Optional<ConceptSummary> findByIri(String iri) {
        var producer = ontologies.ownerOf(iri);
        if (producer.isEmpty()) return Optional.empty();
        return store.read(dataset -> ontologies.concept(dataset, iri)
                .flatMap(concept -> RdfOntologyRegistry.preferredLabel(concept)
                        .map(label -> new ConceptSummary(iri, producer.get().localName(iri), label))));
    }
}
