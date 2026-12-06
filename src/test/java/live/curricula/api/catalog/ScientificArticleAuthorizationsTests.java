package live.curricula.api.catalog;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class ScientificArticleAuthorizationsTests {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String MANIFEST = "a".repeat(64);
    private static final String CONCEPT = "https://example.test/concept";
    private static final String ID = "https://example.test/article";
    @TempDir Path temp;

    private JsonNode entry() {
        return JSON.readTree("""
                {"text":"α < β","conceptIri":"https://example.test/concept",
                 "id":"https://example.test/article","reviewState":"editorial-candidate",
                 "expression":{"op":"lt","args":[{"value":"α","op":"symbol"},{"op":"symbol","value":"β"}]}}
                """);
    }

    private ObjectNode ledger() {
        var root = JSON.createObjectNode().put("manifestSha256", MANIFEST)
                .put("authorizationState", "authorized").put("proposalOnly", false);
        root.putArray("authorizations").addObject().put("entryIri", ID).put("conceptIri", CONCEPT)
                .put("manifestSha256", MANIFEST).put("entryContentSha256", ScientificArticleAuthorizations.contentHash(entry()))
                .put("decision", "approved").put("proposedDecision", "accepted").put("approverIdentity", "isolated-test");
        return root;
    }

    private ScientificArticleAuthorizations load(ObjectNode root) {
        byte[] bytes = JSON.writeValueAsBytes(root);
        return ScientificArticleAuthorizations.parse(bytes, ScientificArticleAuthorizations.sha256(bytes));
    }

    @Test void exactIdentityAndContentRequired() {
        var auth = load(ledger());
        assertTrue(auth.permits(MANIFEST, CONCEPT, ID, entry()));
        assertFalse(auth.permits("b".repeat(64), CONCEPT, ID, entry()));
        assertFalse(auth.permits(MANIFEST, CONCEPT + "-other", ID, entry()));
        assertFalse(auth.permits(MANIFEST, CONCEPT, ID + "-other", entry()));
        var changed = (ObjectNode) entry();
        changed.put("text", "Changed");
        assertFalse(auth.permits(MANIFEST, CONCEPT, ID, changed));
    }

    @Test void absentOrBadPinOrMalformedOrSyntheticEnvelopeFailsClosed() throws Exception {
        Path file = temp.resolve("authorization.json");
        var root = ledger();
        byte[] bytes = JSON.writeValueAsBytes(root);
        Files.write(file, bytes);
        String digest = ScientificArticleAuthorizations.sha256(bytes);
        assertTrue(ScientificArticleAuthorizations.load(file.toString(), digest).permits(MANIFEST, CONCEPT, ID, entry()));
        assertFalse(ScientificArticleAuthorizations.load(file.toString(), null).permits(MANIFEST, CONCEPT, ID, entry()));
        assertFalse(ScientificArticleAuthorizations.load(file.toString(), "0".repeat(64)).permits(MANIFEST, CONCEPT, ID, entry()));
        assertFalse(ScientificArticleAuthorizations.load(null, digest).permits(MANIFEST, CONCEPT, ID, entry()));
        root.put("fixtureOnly", true);
        assertThrows(IllegalArgumentException.class, () -> load(root));
        byte[] fixture = JSON.writeValueAsBytes(root);
        Files.write(file, fixture);
        assertFalse(ScientificArticleAuthorizations.load(file.toString(), ScientificArticleAuthorizations.sha256(fixture))
                .permits(MANIFEST, CONCEPT, ID, entry()));
    }

    @Test void incompleteDeniedHeldAndDuplicateApprovalsAreNotAuthority() {
        var root = ledger();
        ((ObjectNode) root.path("authorizations").get(0)).remove("approverIdentity");
        assertFalse(load(root).permits(MANIFEST, CONCEPT, ID, entry()));
        var denied = ledger();
        ((ObjectNode) denied.path("authorizations").get(0)).put("decision", "rejected");
        assertFalse(load(denied).permits(MANIFEST, CONCEPT, ID, entry()));
        var held = ledger();
        ((ObjectNode) held.path("authorizations").get(0)).put("revisionHold", true);
        assertFalse(load(held).permits(MANIFEST, CONCEPT, ID, entry()));
        var malformedHold = ledger();
        ((ObjectNode) malformedHold.path("authorizations").get(0)).put("revisionHold", "pending");
        assertFalse(load(malformedHold).permits(MANIFEST, CONCEPT, ID, entry()));
        ((ObjectNode) malformedHold.path("authorizations").get(0)).put("revisionHold", false);
        assertTrue(load(malformedHold).permits(MANIFEST, CONCEPT, ID, entry()));
        var duplicate = ledger();
        ((tools.jackson.databind.node.ArrayNode) duplicate.path("authorizations")).add(duplicate.path("authorizations").get(0).deepCopy());
        assertThrows(IllegalArgumentException.class, () -> load(duplicate));
    }
}
