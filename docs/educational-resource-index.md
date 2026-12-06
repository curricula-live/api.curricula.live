# R001 resource index — experimental contract v1

The resource index is a separate, read-only snapshot, not an ontology graph or curriculum requirement. Existing RDF/education/planning models remain unchanged.

## Import and publication
The authoritative acquisition, normalization, alignment, review and publication pipeline has moved to [exercisebank-formal-sciences](https://github.com/curricula-live/exercisebank-formal-sciences). The historical PbInfo importer is preserved there as pipeline/import_pbinfo.py. The API consumes its versioned ResourceIndex v1 projection, not private source records.

Production requires curricula.resources.index and an independently trusted curricula.resources.index-sha256 (CURRICULA_RESOURCES_INDEX_SHA256). A missing or mismatched pin rejects the configured publication. Empty resource configuration still permits startup without resources. The publication producer binds its snapshot to the canonical ontology manifest, validates exact owner authorization and preserves link-only rights evidence outside the public projection. Provider URL allowlists are explicit. Private preview remains loopback-only.

## Query
GET /api/v1/concepts/by-iri/resources?iri=...&provider=pbinfo&type=PROGRAMMING_PROBLEM&offset=0&limit=12

Provider, type, language and difficulty are optional. Limit 1–100, offset 0–100000. Results are ordered by type, title, then resource ID; an item contains all matching relation types. Includes total, offset, limit, hasMore and preview. Missing concept returns 404; release mismatch returns 503. Validating against the active catalog prevents retired/missing IRIs from being served. The same endpoint is intended for the future planner.

The index is loaded only when curricula.resources.index points to an external JSON file. By default only APPROVED resources with VERIFIED URLs and APPROVED alignments can be returned. No source provenance, statements, solutions or quiz material appear in the response. URL validation uses explicit provider origin/path policies for PbInfo, CSES, Codeforces, AtCoder, Exercism and selected pinned mathematical and formal-reasoning sources.

Private preview is opt-in: curricula.resources.private-preview=true plus explicit server.address=127.0.0.1. Use only a separate local process with no public reverse proxy/tunnel; never enable on production. Web preview has the same opt-in gate. Pending resources with unverified links may appear only in this mode and are visibly marked. No data artifact is committed.

## Qualification & remaining work
RC6 reference f631e446882003555650bbe5315d76625071b001; manifest SHA-256 d477f0c4f2401d8ddfba21f12f29e204f172cc2a42b72b72a25b8b817b9af13d. 129 manifest paths, 84 distinct payloads, 3 malformed aliases retained unchanged; 1453 candidate source occurrences, 818 contextual resource groups (650 problem, 144 exercise, 24 article), 35 uncorroborated local article identities excluded. 674 candidate links; zero verified live. 165 candidate alignments across eight concepts; not publication approval. 2417 historical quiz and 625 parametric rows audited separately. Targeted HTTP check returned 403, no bypass attempted. Candidate precision is limited by noisy exports and missing foundational vocabulary. Private evaluation file records a 21-candidate stratified sample (17 supported, 3 uncertain, 1 not exact); not a representative precision estimate. Do not approve the candidate index automatically.

Full source delta ingestion, repair artifact, exhaustive identity adjudication, live URL verification with provider permission, broader label/alias/definition-aware semantic matching, additional providers and full manual evaluation remain follow-up. No ontology change, merge, or deployment authorized.
