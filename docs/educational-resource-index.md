# R001 resource index — experimental contract v1

The resource index is a separate, read-only snapshot, not an ontology graph or curriculum requirement. Existing RDF/education/planning models remain unchanged.

## Import
Run scripts/import-educational-resources.py with --bundle, --ontology (RC6 source archive including dist), and --output (private directory outside any Git worktree). All 129 source checksums are checked against the archive manifest. The importer deterministically rebuilds the snapshot and audit, preserves raw bytes, records parse failures, and avoids running legacy code. Output replacement is atomic per file; this version rebuilds the complete snapshot instead of delta-updating it.

Index v1 records resource identities (provider, type, provider ID, contextual collision suffix), title, language, category/subcategory, optional level/difficulty, provenance locators and digest, publication and URL status. Alignments carry concept IRI, resource ID, relation, evidence locator, method and review status. The manifest digest pins the ontology. Separate audit includes parse errors, collisions, excluded uncorroborated articles, aggregate local quiz counts and missing-concept candidates. Exercises with conflicting statements are kept distinct and have no inferred external URL. Historical and inferred URLs are distinguished; neither is verified. Sources and candidate inventory remain private.

## Query
GET /api/v1/concepts/by-iri/resources?iri=...&provider=pbinfo&type=PROGRAMMING_PROBLEM&offset=0&limit=12

Provider and type are optional. Limit 1–100, offset 0–100000. Results are ordered by type, title, then resource ID; an item contains all matching relation types. Includes total, offset, limit, hasMore and preview. Missing concept returns 404; release mismatch returns 503. Validating against the active catalog prevents retired/missing IRIs from being served. The same endpoint is intended for the future planner.

The index is loaded only when curricula.resources.index points to an external JSON file. By default only APPROVED resources with VERIFIED URLs and APPROVED alignments can be returned. No source provenance, statements, solutions or quiz material appear in the response. URL allowlist currently supports PbInfo only; adding a provider needs an explicit domain/path policy, not an ontology or contract redesign.

Private preview is opt-in: curricula.resources.private-preview=true plus explicit server.address=127.0.0.1. Use only a separate local process with no public reverse proxy/tunnel; never enable on production. Web preview has the same opt-in gate. Pending resources with unverified links may appear only in this mode and are visibly marked. No data artifact is committed.

## Qualification & remaining work
RC6 reference f631e446882003555650bbe5315d76625071b001; manifest SHA-256 d477f0c4f2401d8ddfba21f12f29e204f172cc2a42b72b72a25b8b817b9af13d. 129 manifest paths, 84 distinct payloads, 3 malformed aliases retained unchanged; 1453 candidate source occurrences, 818 contextual resource groups (650 problem, 144 exercise, 24 article), 35 uncorroborated local article identities excluded. 674 candidate links; zero verified live. 165 candidate alignments across eight concepts; not publication approval. 2417 historical quiz and 625 parametric rows audited separately. Targeted HTTP check returned 403, no bypass attempted. Candidate precision is limited by noisy exports and missing foundational vocabulary. Private evaluation file records a 21-candidate stratified sample (17 supported, 3 uncertain, 1 not exact); not a representative precision estimate. Do not approve the candidate index automatically.

Full source delta ingestion, repair artifact, exhaustive identity adjudication, live URL verification with provider permission, broader label/alias/definition-aware semantic matching, additional providers and full manual evaluation remain follow-up. No ontology change, merge, or deployment authorized.
