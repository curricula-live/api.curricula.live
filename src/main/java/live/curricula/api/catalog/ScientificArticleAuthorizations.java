package live.curricula.api.catalog;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Operator-pinned external authorization, not editorial RDF or renderer fixtures. */
public final class ScientificArticleAuthorizations {
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final String PASS6 = "e5b133d4f6ab984725599aac21a866b4017ba62e4d3195acdd23b73351b9c401";
    // Independently enforced holds from the pinned Pass 6 ontology review-holds.json.
    private static final Set<String> PASS6_HOLDS = Set.of(
            "pass4/logic-absorption-law/equational-form",
            "pass5/stato-0000415/evaluation-count",
            "pass5/binary-range-unsigned/verified-width-2",
            "pass5/binary-range-unsigned/verified-width-4",
            "pass5/binary-range-unsigned/verified-width-8");
    private static final String ARTICLE_BASE = "https://curricula.live/id/formal-sciences/article/";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Map<String, Approval> PASS6_ELIGIBILITY = loadPass6Eligibility();
    private final String manifest;
    private final Map<String, Approval> approvals;
    private record Approval(String concept, String hash) {}

    private ScientificArticleAuthorizations(String manifest, Map<String, Approval> approvals) {
        this.manifest = manifest;
        this.approvals = Map.copyOf(approvals);
    }

    public static ScientificArticleAuthorizations none() {
        return new ScientificArticleAuthorizations("", Map.of());
    }

    /** Read exactly the operator-authorized bytes once. Any configuration defect fails closed. */
    public static ScientificArticleAuthorizations load(String path, String expectedSha) {
        if ((path == null || path.isBlank()) && (expectedSha == null || expectedSha.isBlank())) return none();
        try {
            if (path == null || path.isBlank() || !digest(expectedSha)) throw new IllegalArgumentException();
            byte[] bytes;
            try (var stream = Files.newInputStream(Path.of(path))) {
                bytes = stream.readNBytes(MAX_BYTES + 1);
            }
            return parse(bytes, expectedSha);
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(ScientificArticleAuthorizations.class)
                    .warn("Scientific article authorization unavailable or invalid; all entries withheld");
            return none();
        }
    }

    static ScientificArticleAuthorizations parse(byte[] bytes, String expectedSha) {
        if (bytes.length > MAX_BYTES || !digest(expectedSha) || !sha256(bytes).equals(expectedSha))
            throw new IllegalArgumentException("Invalid authorization digest");
        JsonNode root = JSON.readTree(bytes);
        if (!root.isObject() || root.has("fixtureOnly") || root.has("synthetic")
                || !root.path("proposalOnly").isBoolean() || root.path("proposalOnly").asBoolean()
                || !"authorized".equals(text(root, "authorizationState")) || root.has("requestedDecisions")
                || !digest(text(root, "manifestSha256")) || !root.path("authorizations").isArray())
            throw new IllegalArgumentException("Invalid authorization envelope");
        String manifest = text(root, "manifestSha256");
        Map<String, Approval> approvals = new HashMap<>();
        var seen = new java.util.HashSet<String>();
        for (JsonNode row : root.path("authorizations")) {
            String id = text(row, "entryIri"), concept = text(row, "conceptIri"), hash = text(row, "entryContentSha256");
            if (id == null || id.isBlank() || !seen.add(id)
                    || row.has("id") && !id.equals(text(row, "id"))
                    || !manifest.equals(text(row, "manifestSha256")) || concept == null || concept.isBlank()
                    || !digest(hash) || row.has("fixtureOnly") || row.has("synthetic"))
                throw new IllegalArgumentException("Invalid or duplicate authorization record");
            if (!"approved".equals(text(row, "decision"))) continue;
            String approver = text(row, "approverIdentity");
            JsonNode revisionHold = row.get("revisionHold");
            if (approver == null || approver.isBlank() || !"accepted".equals(text(row, "proposedDecision"))
                    || revisionHold != null && (!revisionHold.isBoolean() || revisionHold.asBoolean())
                    || "revision-before-authorization".equals(text(row, "reviewDecision"))
                    || "revision-before-authorization".equals(text(row, "editorialReviewDecision"))
                    || held(manifest, id)) continue;
            approvals.put(id, new Approval(concept, hash));
        }
        return new ScientificArticleAuthorizations(manifest, approvals);
    }

    /** The S001 proposal establishes eligibility only; the owner authorization is still required. */
    private static Map<String, Approval> loadPass6Eligibility() {
        try (var stream = ScientificArticleAuthorizations.class.getResourceAsStream(
                "/scientific-articles/pass6-independent-eligibility.json")) {
            if (stream == null) throw new IllegalArgumentException();
            byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
            if (!"cba1fc67041940753113e1e05e47b9612eb368eeed5c3f71b59512a1420fd72b".equals(sha256(bytes)))
                throw new IllegalArgumentException();
            JsonNode root = JSON.readTree(bytes);
            if (!PASS6.equals(text(root, "manifestSha256"))
                    || !"54d5f0956af6225d7ee7bcfe6db01450669883f0b591fc1f1d063ceba47d81a0".equals(text(root, "sourceProposalSha256"))
                    || !root.path("entries").isArray() || root.path("entries").size() != 70)
                throw new IllegalArgumentException();
            var eligible = new HashMap<String, Approval>();
            for (var entry : root.path("entries")) {
                String id = text(entry, "entryIri"), concept = text(entry, "conceptIri"), hash = text(entry, "entryContentSha256");
                if (id == null || concept == null || !digest(hash) || held(PASS6, id)
                        || eligible.put(id, new Approval(concept, hash)) != null)
                    throw new IllegalArgumentException();
            }
            return Map.copyOf(eligible);
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(ScientificArticleAuthorizations.class)
                    .warn("Pass 6 independent eligibility is unavailable; all Pass 6 entries withheld");
            return Map.of();
        }
    }

    private static boolean held(String manifest, String id) {
        return PASS6.equals(manifest) && id.startsWith(ARTICLE_BASE)
                && PASS6_HOLDS.contains(id.substring(ARTICLE_BASE.length()));
    }

    boolean permits(String activeManifest, String concept, String id, JsonNode entry) {
        if (!manifest.equals(activeManifest) || held(activeManifest, id)) return false;
        Approval approval = approvals.get(id);
        if (approval == null || !concept.equals(approval.concept())) return false;
        if (PASS6.equals(activeManifest) && !approval.equals(PASS6_ELIGIBILITY.get(id))) return false;
        return approval.hash().equals(contentHash(entry));
    }

    /** Match pipeline.pass6_review: recursively sorted compact UTF-8 JSON, excluding conceptIri. */
    static String contentHash(JsonNode entry) {
        var copy = JSON.createObjectNode();
        var fields = new TreeMap<String, JsonNode>();
        entry.properties().forEach(p -> { if (!"conceptIri".equals(p.getKey())) fields.put(p.getKey(), p.getValue()); });
        fields.forEach((key, value) -> copy.set(key, sorted(value)));
        return sha256(JSON.writeValueAsBytes(copy));
    }

    private static JsonNode sorted(JsonNode node) {
        if (node.isObject()) {
            var object = JSON.createObjectNode();
            var fields = new TreeMap<String, JsonNode>();
            node.properties().forEach(p -> fields.put(p.getKey(), p.getValue()));
            fields.forEach((key, value) -> object.set(key, sorted(value)));
            return object;
        }
        if (node.isArray()) {
            var array = JSON.createArrayNode();
            node.forEach(value -> array.add(sorted(value)));
            return array;
        }
        return node;
    }

    private static boolean digest(String s) { return s != null && SHA.matcher(s).matches(); }
    private static String text(JsonNode n, String key) {
        var value = n.get(key);
        return value != null && value.isTextual() ? value.asText() : null;
    }
    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
