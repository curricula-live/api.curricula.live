# RDF producer–consumer integration

The Java API consumes the [formal-sciences RDF release contract](https://github.com/curricula-live/ontology-formal-sciences/blob/ed04aa8c2a39ddc89203c3905381a88d489733dc/docs/contract-v1.md). Its published package contains a manifest and five hashed artifacts. The four named graphs carry assertions, inferences, alignments and provenance. The default graph is empty. Producer review and a versioned GitHub release determine what may be used in production.

## Pinned development fixtures

| Version | Producer commit | Manifest SHA-256 | Concepts | Scientific edges | Mappings |
| --- | --- | --- | ---: | ---: | ---: |
| 0.4.0 | `abbef1de99953316bcd0663f50f3a88a20d38c11` | `4cf71b7d381034596432d4e373dfa8d4509412f98d700b43c47d13d493284b42` | 2,590 | 274 | 210 |
| 0.5.0 | `cbdf2c4de01f561a0af7e9be0a6db4e8d1fe577a` | `c7ffe29c6b34ee974187c77b73db737cbd7eb848c641daf7db963fc623173f51` | 2,667 | 399 | 219 |
| 0.6.0 | `2da2f7676dd1a68fc8dc01427a5240882c7f951a` | `ed70ec240ee39fc1b10026848b4cc4b561d50e8344323c1d69e71d8a5b337b54` | 2,751 | 534 | 230 |
| 0.7.0 | `ed04aa8c2a39ddc89203c3905381a88d489733dc` | `0f76ecfd7e9cf2e6d92d6d76b0d09523c34cf5e776442760e2f7109610424162` | 2,849 | 702 | 234 |
| 0.8.0 | `17c4c1db6901381b41bd377fb8c24c2f868c1f23` | `25152ce02ee0b6b0cf6039b74d9d5d41cb058571cb05097845d86eb88bbaf8ba` | 2,928 | 653 | 234 |

These snapshots are from [ontology PR #1](https://github.com/curricula-live/ontology-formal-sciences/pull/1). The v0.8.0 pin was the inspected PR head during Phase 3. When adding a fixture, pin the commit and manifest together. The test script downloads each immutable GitHub commit archive and extracts the RDF package and published SPARQL queries, and verifies all artifact digests. No producer Python modules are required.

```sh
bash scripts/fetch-integration-fixture.sh
CURRICULA_RDF_FIXTURE=target/ontology-fixture \
CURRICULA_RDF_FIXTURE_050=target/ontology-fixture-0.5.0 \
CURRICULA_RDF_FIXTURE_060=target/ontology-fixture-0.6.0 \
CURRICULA_RDF_FIXTURE_070=target/ontology-fixture-0.7.0 \
CURRICULA_RDF_FIXTURE_080=target/ontology-fixture-0.8.0 \
  ./mvnw -B -ntp verify
```

Tests cover complete named graphs, manifest-driven counts, persistence of canonical IRIs across versions, additional concepts and predicates, provenance, rollback, reactivation and JVM restart. They also execute all published competency queries against their corresponding dataset. Abrupt JVM exits test recovery at three activation stages. CI sets all fixture paths explicitly so a missing fixture fails the run.

## Store operation and recovery

Set `CURRICULA_RDF_STORE` to the persistent store directory. A service launched without an import loads the release already selected there. If the store is empty, the health endpoint reports process health and knowledge endpoints return HTTP 503. Use `/api/v1/status` to check knowledge readiness and `/api/v1/knowledge/publication` to inspect the active pin.

To activate a verified publication during a controlled startup, set:

- `CURRICULA_RDF_PACKAGE_DIR` to the absolute, local path to the published artifact directory.
- `CURRICULA_RDF_MANIFEST_SHA256` to its independently verified manifest digest.
- `CURRICULA_RDF_COMMIT` to the full immutable producer commit SHA.

The store copies the package to a private staging directory. It verifies all digests and the semantic equivalence of the distributed serializations before publishing the TDB2 release directory. Readers can continue querying the current release during parsing and semantic verification. The final selection changes both active and prior digests in one atomic rename after syncing the release files. A failed pre-activation import leaves the previous selection intact. If the final directory sync fails after the rename, the service reports the error and keeps its in-memory selection aligned with the visible file. Verify the selected digest after an I/O error or restart before continuing a rollout.

Run one service process per store on a local Linux volume supporting file locks, directory syncing, and atomic renames. Stop the old service before upgrading, since its implementation predates the process-wide store lock. The upgraded API reads `active.txt` and `previous.txt` until its first successful release switch. Thereafter `release-state` is authoritative. Use a stopped-volume snapshot if reverting to an application image that predates the new state format. Startup removes abandoned staging files and fails if the selected release is invalid. Keep the complete store and the original pinned artifacts in off-host backups. Validate each restore with a representative RDF query.

To roll back, stop the owning API process and run the offline command as an operator with access to the same store:

```sh
CURRICULA_RDF_STORE=/path/to/store java -jar target/curricula-api-0.0.1-SNAPSHOT.jar rdf-rollback
```

Restart the API using only the store configuration so startup does not reactivate a package through the import variables. Check the manifest digest via `/api/v1/knowledge/publication` and issue a representative query via the private API. Another offline rollback swaps back to the release just left. A previously installed digest keeps the producer commit recorded on its initial import when another producer commit has identical manifest bytes.

## Access boundaries and additional producers

The HTTP catalog exposes bounded read queries, and accepts canonical RDF IRIs or formal-sciences slugs on compatibility routes. RDF activation and rollback are filesystem operations performed by the deployment identity. Keep the API private behind the web application, and restrict write access to the TDB2 volume and to deployment configuration. RDF ingestion and restore require no public SPARQL endpoint.

The query registry recognizes disjoint producer namespaces and keeps a concept's canonical IRI independent of its slug or storage location. It can resolve and traverse explicitly recorded cross-source statements if those datasets are present. Persistent activation currently installs the formal-sciences v1 package. Add a new producer only after defining its immutable artifact schema, namespace and graph ownership, independent validated release record and activation policy. Reviewed alignments retain their source provenance.

User accounts and teacher data require a separate transactional store. Establish identity and ownership before migrating user records. Authentication must validate issuer, audience and session state. The API should authorize teacher operations against the specific class, plan or resource, and authorize administration separately. Deployers retain a distinct RDF publication identity.

## Dependency audit

The November 21, 2026 Phase 2 audit scanned 82 resolved API runtime dependencies, 52 resolved web Maven runtime dependencies and HTMX 2.0.11. OSV-Scanner 2.7.1 found no matches against the GitHub-reviewed Maven and npm advisory snapshot. The template's HTMX SHA-384 matched the fetched asset. The audit covers application libraries. Recheck the image and host package inventory separately before an Oracle deployment. [Advisory snapshot](https://github.com/github/advisory-database/tree/cd5460053490e73af2f6d02982373c2765689598/advisories/github-reviewed)

## Independent producers and education

Set `CURRICULA_RDF_PRODUCERS` to comma-separated `producer-id=https://example.org/ontology/producer/` entries. Formal Sciences retains its original store directory. Each additional producer uses `producers/<producer-id>` below that directory and owns a non-overlapping namespace. The same v1 contract uses `<producer-id>.ttl`, `<producer-id>.trig`, `<producer-id>.nq`, `source-alignments.trig` and `validation-report.json`. Empty declared layers may have no quads in N-Quads. All terms, digests and nonempty graph counts are verified before activation.

With the service stopped and the same producer registry configured, use `java -jar ... rdf-import <producer-id> <artifact-directory> <manifest-sha256> <source-commit>` or `java -jar ... rdf-rollback <producer-id>`. Selection remains independent per producer. Read requests open each active store in a fixed order and link owned graphs for the lifetime of the query. No copy of the RDF data or implicit identity agreement is required. The publication index exposes independent active versions. Existing slug URLs and searches default to Formal Sciences. Use canonical IRIs for other namespaces or a search across producers.

Set `CURRICULA_RDF_EDUCATION_PRODUCERS` to the explicitly approved producer IDs that may supply educational RDF. The adapter reads only their asserted layers. Its vocabulary uses `https://curricula.live/ns/education#prerequisiteOf` (from prerequisite to dependent concept), `curriculumMapping` (concept to standard IRI) and `teachingNote` (literal with language). The result includes each statement's layer IRI and reports when no educational producer is active. The adapter does not infer an educational link from scientific, taxonomic or alignment edges. Its integration fixture is synthetic and isolated from all deployment data.

## Reviewed formal knowledge contract (Iteration I)

The canonical RDF package is unchanged. The optional supplemental
[formal consumption contract](https://github.com/curricula-live/ontology-formal-sciences/blob/ee17d9acd4dd388506718597e4d46f88af7e4b3c/docs/formal-consumption-v1.md)
is consumed by `FormalEvidenceCatalog` without authoring tools or a second
database. Load it using the local trusted directory and all three pins
(projection manifest digest, canonical manifest digest, corpus generation).
It validates the compact projection and license hashes, checks declaration
identity and statement fingerprints, and rejects incomplete reviewed
alignment references. It does not own activation.

The RC5 canonical fixture is the actual 1.1.0 package at producer commit
`fabcb3662459f52c7f192c5790c7e7718a3f1ef8` with manifest
`57269f00045e7840659ce529448da78bbe3fc6400df4de8053a9dbe9a7b26da2`.
The actual reviewed evidence fixture at producer commit
`ee17d9acd4dd388506718597e4d46f88af7e4b3c` has manifest
`6975ef7d5a043841acf92ec1896dd15386b05fc959e38794506bdbae052430bb`
and formal generation
`b48fba25cd30777f713149938bfdd524fba614950e2dba89716a97203295ab90`.

```sh
bash scripts/fetch-formal-fixture.sh
CURRICULA_RDF_FIXTURE_RC5=target/ontology-fixture-rc5 \
CURRICULA_FORMAL_FIXTURE_RC5=target/formal-fixture-rc5 \
./mvnw -B -ntp -Dtest=FormalEvidenceIntegrationTests test
```

The existing CI downloads the immutable artifacts and sets both variables
explicitly. Tests import the actual canonical package, assert representative
scientific relationships, inspect all 469 reviewed links and fingerprints,
validate cross-foundation alternatives (not equivalence), preserve open
conjecture admission, distinguish imported from unresolved dependency
targets, and reject tampering and incompatible pins. A synthetic negative
publication changes only version metadata; canonical reads continue across
that incompatible selection, and rollback restores formal compatibility.

### Java-facing methods

- `publication()`: canonical/projection/generation identities and scope counts.
- `evidence(store, conceptIri, offset, limit)`: reviewed alignments.
- `declaration(store, revisionIri)`: exact native declaration metadata,
  without unbounded dependency arrays.
- `dependencies(store, revisionIri, offset, limit)`: original RDF predicate,
  exact target, source reference state and projection membership.

These methods are contract-level infrastructure, not public REST endpoints.
Each lookup holds the canonical store read transaction while checking the
selected digest. Existing canonical search/detail/relationship/provenance
interfaces are unchanged. Page sizes are bounded (1–100); missing evidence
does not mean the concept or declaration is absent from the full corpus.
A failed formal projection open must not prevent canonical initialization.
Explicit integration of optional runtime configuration and HTTP routing,
full corpus retrieval, persistent formal storage, activation/rollback of
the paired formal artifact and operational rehearsal belong to the remaining
iterations. There is no public file import or administrative query interface.

## Iteration II — operational query and retrieval

The optional immutable reviewed projection is loaded once during Spring
Boot startup. Configure all four variables together:

| Variable | Meaning |
| --- | --- |
| `CURRICULA_FORMAL_PROJECTION_DIR` | Trusted local directory containing the verified reviewed projection |
| `CURRICULA_FORMAL_PROJECTION_SHA256` | Independently pinned projection manifest SHA-256 |
| `CURRICULA_FORMAL_CANONICAL_SHA256` | Exact compatible canonical manifest SHA-256 |
| `CURRICULA_FORMAL_CORPUS_GENERATION` | Exact corpus manifest SHA-256 |

A missing configuration leaves the service in NOT_CONFIGURED. Partial or
invalid configuration is REJECTED without aborting startup or exposing
the path in the response. A valid supplement is LOADED even if the
canonical store is currently empty or selects an incompatible release.
The process remains healthy; `/api/v1/status` has additive
`formalSciencesAvailable` and `formalEvidenceAvailability` fields.
The formal publication route reports configured, loaded, active canonical
digest, compatibility, scope, and the immutable projection identity.
Canonical concept detail and search payloads are unchanged; the web
application can request the adjacent formal summary only when needed.
The existing canonical read lock spans each formal query's identity
check and canonical concept validation. The response then uses only
immutable records from the selected projection; it never looks up
another publication after releasing that lock.

### Exact local launch

From the API checkout, use Java 25 and the existing Maven wrapper:

```sh
bash scripts/fetch-formal-fixture.sh
bash scripts/fetch-native-fixture.sh
./mvnw -B -ntp -DskipTests package

export CURRICULA_RDF_STORE="$PWD/target/local-iteration-ii-rdf"
export CURRICULA_RDF_PACKAGE_DIR="$PWD/target/ontology-fixture-rc5"
export CURRICULA_RDF_MANIFEST_SHA256=57269f00045e7840659ce529448da78bbe3fc6400df4de8053a9dbe9a7b26da2
export CURRICULA_RDF_COMMIT=fabcb3662459f52c7f192c5790c7e7718a3f1ef8
export CURRICULA_FORMAL_PROJECTION_DIR="$PWD/target/formal-fixture-rc5"
export CURRICULA_FORMAL_PROJECTION_SHA256=6975ef7d5a043841acf92ec1896dd15386b05fc959e38794506bdbae052430bb
export CURRICULA_FORMAL_CANONICAL_SHA256="$CURRICULA_RDF_MANIFEST_SHA256"
export CURRICULA_FORMAL_CORPUS_GENERATION=b48fba25cd30777f713149938bfdd524fba614950e2dba89716a97203295ab90

# Optional selected native access; omission leaves reviewed evidence operational.
export CURRICULA_FORMAL_CORPUS_DIR="$PWD/target/native-fixture-rc5"
export CURRICULA_FORMAL_DECLARATION_SHARDS=tcslib/0fbb65f2072e5cea340e1f69e0bdcd57cd56945b/0000-TCSlib.Programs.jsonl.gz

java -jar target/curricula-api-0.0.1-SNAPSHOT.jar --server.address=127.0.0.1 --server.port=18081
```

For later launches against the same already activated local store, unset
the RDF package directory/import pins to avoid unintentionally selecting
the old canonical release. Leave the formal configuration explicitly
pinned. Use a separate directory for each rehearsal; never point this
example at production storage.

### Read-only HTTP interfaces

| GET route | Parameters | Representation |
| --- | --- | --- |
| `/api/v1/knowledge/formal/publication` | none | Optional configuration and publication state |
| `/api/v1/knowledge/formal/evidence` | concept, offset, limit | Reviewed alignment, rationale, declaration summary and review state |
| `/api/v1/concepts/{slug}/formal` | canonical slug | Lightweight counts and systems |
| `/api/v1/knowledge/formal/summary` | concept | Equivalent summary by slug or canonical IRI |
| `/api/v1/knowledge/formal/declaration` | revision | Exact reviewed declaration, without dependencies or shard paths |
| `/api/v1/knowledge/formal/dependencies` | revision, offset, limit | Single-hop type/definition/proof and transitive axiom observations |
| `/api/v1/knowledge/formal/search` | q, source, system, kind, concept, offset, limit | Reviewed declaration search, all supplied filters conjunctive |
| `/api/v1/knowledge/formal/native-declaration` | revision | Exact native declaration in selected local shards |

```sh
base=http://127.0.0.1:18081/api/v1
curl -fsS "$base/knowledge/formal/publication"
curl -fsS "$base/concepts/kruskal-s-algorithm/formal"
curl -fsS "$base/knowledge/formal/evidence?concept=many-one-reduction"
curl -fsS "$base/knowledge/formal/search?q=Kruskal&limit=5"
revision=https://curricula.live/id/formal-sciences/formal/tcslib/revision/0fbb65f2072e5cea340e1f69e0bdcd57cd56945b/declaration/Kruskal.kruskal_optimal
curl -fsSG "$base/knowledge/formal/declaration" --data-urlencode "revision=$revision"
curl -fsSG "$base/knowledge/formal/dependencies" --data-urlencode "revision=$revision" --data-urlencode 'limit=10'
target=https://curricula.live/id/formal-sciences/formal/tcslib/revision/0fbb65f2072e5cea340e1f69e0bdcd57cd56945b/declaration/WordRAM.Instr.reject
curl -fsSG "$base/knowledge/formal/native-declaration" --data-urlencode "revision=$target"
```

Reviewed responses have `scope=reviewed-evidence-only`, the immutable
configured `projection` receipt, and a typed `result`. Publication
metadata is descriptive and is HTTP 200 even while unavailable.
Read result states AVAILABLE and NO_REVIEWED_EVIDENCE are HTTP 200;
UNKNOWN_CONCEPT and NOT_IN_PROJECTION are 404; INCOMPATIBLE_PUBLICATION
is 409; FORMAL_UNAVAILABLE is 503. Invalid input is HTTP 400 through the
existing input problem handler. An empty successful search is AVAILABLE
with total 0. No result interprets a projection miss as nonexistence.
Offsets are 0–10,000 and limits 1–100 (default 25). Text filters are
1–160 characters; exact concept identifiers are at most 2,048 characters
and revision IRIs at most 4,096. Search is a bounded in-memory scan of
the normalized 395 reviewed declaration search rows, ordered by
lowercased native name then revision IRI, not a scan of 918,654 declarations.
Exact declaration and dependency maps and evidence associations are
precomputed once, not rebuilt during HTTP requests.

The native endpoint has separate scope and availability states.
`CURRICULA_FORMAL_CORPUS_DIR` must contain the original verified manifest,
rights, navigation RDF and selected shard pairs;
`CURRICULA_FORMAL_DECLARATION_SHARDS` is an operator-only comma-separated
list of exact declaration shard paths present in that manifest. The
reader validates compressed and logical hashes, file sizes, source
revision IDs and statement fingerprints, and obtains source system and
module URL from the original RDF. It permits at most 8 shard pairs, 64
MiB logical per file, 128 MiB total logical navigation/shard bytes and
20,000 declaration records. It loads no remote files and indexes the
selected records once at startup. The explicit local lookup is
FOUND_NATIVE_DECLARATION (200), NOT_IN_SELECTED_SHARDS (404),
INCOMPATIBLE_PUBLICATION (409), LOCAL_PARTITION_UNAVAILABLE or
FORMAL_UNAVAILABLE (503). Corrupt or missing native inputs disable that
optional index only. The boolean inReviewedProjection describes exact
membership in the existing reviewed projection, not a review of every
native declaration. Unselected sources and references remain unresolved
at this layer. No native declarations become canonical concepts or
reviewed alignments by being indexed.

The actual selected fixture contains 65 TCSlib declarations and exposes
the imported but non-projected `WordRAM.Instr.reject` dependency of
`WordRAM.exec`. P versus NP remains source-reported-open and admitted.
Lean/Rocq and Lean/Metamath alternatives are kept separately.
No transitive graph closure or educational prerequisites are inferred.

### Real-fixture HTTP tests

```sh
CURRICULA_RDF_FIXTURE_RC5=target/ontology-fixture-rc5 \
CURRICULA_FORMAL_FIXTURE_RC5=target/formal-fixture-rc5 \
CURRICULA_NATIVE_FIXTURE_RC5=target/native-fixture-rc5 \
./mvnw -B -ntp -Dtest=FormalHttpIntegrationTests,FormalEvidenceIntegrationTests,HttpContractTests test
```

The embedded Tomcat tests bind a random loopback port and import the actual
RC5 canonical fixture, query all 469 alignments over HTTP, verify native
lookups and reference states, test corrupt/missing inputs and exercise
concurrent read requests during canonical activation and rollback.
The API OpenAPI file documents the response and parameter schemas.

### Iteration II measured HTTP qualification

Measured on tower (Linux x86_64, Intel Core i7-9700F, 8 logical CPUs,
15.54 GiB RAM, Temurin 25.0.5.1). JVM flags:
`-Xms128m -Xmx768m -XX:ActiveProcessorCount=4`.
The actual packaged Spring Boot JAR was launched as three independent
loopback processes with the same isolated pre-imported TDB2 store.
The offline import took 7.09 seconds. The OS cache was not flushed.
Each route had one initial request, ten warmup requests, 80 sequential
measurements and 80 measurements with eight concurrent workers. Each
measurement includes a new loopback HTTP connection and full response
body. Across all three profiles there were 2,400 timed requests.
All timed requests returned HTTP 200.

The full receipt, including the reviewed-only and canonical-only
profiles, is [iteration-ii-http-benchmark.json](evidence/iteration-ii-http-benchmark.json).
These are the combined reviewed-and-native results:

| Workload | First request ms | Warm median ms | Warm p95 ms | 8-worker p95 ms | Response bytes |
| --- | ---: | ---: | ---: | ---: | ---: |
| Canonical search, Kruskal | 130.542 | 60.017 | 67.910 | 279.467 | 1,246 |
| Canonical concept detail | 5.994 | 7.258 | 7.911 | 4.247 | 138 |
| Reviewed evidence | 17.908 | 7.166 | 8.027 | 4.895 | 5,301 |
| Formal declaration | 6.246 | 1.607 | 6.733 | 5.345 | 1,851 |
| Formal dependencies (25) | 6.084 | 1.612 | 2.332 | 4.353 | 7,584 |
| Reviewed search | 8.194 | 5.088 | 5.755 | 4.498 | 3,806 |
| Selected native declaration | 5.819 | 4.751 | 5.335 | 3.841 | 1,374 |

| Runtime profile | Startup to health | Heap after first requests and explicit GC (KiB) | RSS at same sample (KiB) |
| --- | ---: | ---: | ---: |
| Canonical only | 6.559 s | 32,646 | 334,564 |
| Reviewed supplement | 7.645 s | 41,096 | 347,860 |
| Reviewed and selected native | 6.714 s | 41,368 | 344,964 |

The reviewed profile used about 8.25 MiB more retained heap than the
canonical-only profile in this sample. The 65-record native profile
added about 0.27 MiB above the reviewed profile. These are comparative
observations after differing first-request workloads, not isolated
allocation accounting. RSS and startup vary with JIT, cache, scheduling
and GC; no speedup is inferred from the order of startup measurements.
The canonical TDB2 text search is the slowest measured path, particularly
its concurrent tail; no new query engine is justified for this fixture.
No production capacity, full-corpus performance or Oracle latency is
claimed. The test only covers one local native shard.

Reproduce the benchmark using the existing fixtures and packaged JAR:

```sh
python3 scripts/benchmark-formal-http.py \
  --java "$JAVA_HOME/bin/java" --jcmd "$JAVA_HOME/bin/jcmd" \
  --jar target/curricula-api-0.0.1-SNAPSHOT.jar \
  --canonical target/ontology-fixture-rc5 \
  --projection target/formal-fixture-rc5 \
  --native target/native-fixture-rc5 \
  --output target/iteration-ii-benchmark.json
```

### Iteration III handoff

The HTTP implementation is commit
`8848b12437e68546c3071fc3a07dcb3eb0bcb6eb`.
The selected original native fixture and operator lookup are producer
commit `54065cb4d124a52ba0ce6707dff2c526e7cb4727`.
The canonical six-file package and three existing contract IDs are
unchanged. No frontend or database repository changes were needed.

Remaining work is narrowly operational:

1. Define an immutable local installation layout and trusted paired
   canonical/projection/corpus lock or receipt; copy and verify inputs
   before activation and never rely on mutable external paths.
2. Coordinate durable activation, rollback and restart for the canonical
   TDB2 selection and compatible optional formal artifacts. Preserve
   canonical availability if a formal artifact cannot be activated.
3. Add deterministic provisioning of selected corpus partitions, their
   license files and a bounded revision-to-shard routing index if needed
   by the deployed workload. No request-time draft download or full
   TDB2 corpus import is required.
4. Extend the database/Compose deployment contracts with private read-only
   mounts, file ownership, backup/restore, offline activation, readiness
   checks and staging resource limits. Rehearse on isolated storage.
5. Measure the actual target environment and qualify memory, concurrent
   canonical search, startup, storage and recovery there before release.

The current native lookup is intentionally limited to explicitly selected
local shards. Broader free-text inventory search and full transitive
closure are outside the initial deployment requirement.

### Managed knowledge installations (Iteration III)

Use an isolated, stopped API store with the existing exclusive store lock.
The operator input is a directory containing receipt.json, canonical/ (the
exact RDF release), reviewed/ (optional exact reviewed projection), and
native/ (optional exact corpus manifest, rights, navigation and selected pairs).
Pin the SHA-256 of receipt.json independently of the input directory.
For actual RC5 candidate installations, include canonical/LICENSE and
canonical/NOTICE.md from the pinned producer commit and their exact hashes
under canonical_rights in the receipt. The older canonical contract has no
rights entries in its dist manifest; this additive receipt field preserves
and validates the separate attribution files. Older operational fixtures
without those files remain readable.

Example receipt (candidate staging only):

    {
      "contract": "curricula.knowledge-installation/v1",
      "producer": "formal-sciences",
      "canonical_contract": "curricula.rdf-release/v1",
      "canonical_commit": "fabcb3662459f52c7f192c5790c7e7718a3f1ef8",
      "canonical_version": "1.1.0",
      "canonical_manifest_sha256": "57269f00045e7840659ce529448da78bbe3fc6400df4de8053a9dbe9a7b26da2",
      "projection_contract": "curricula.formal-consumption/v1",
      "projection_manifest_sha256": "6975ef7d5a043841acf92ec1896dd15386b05fc959e38794506bdbae052430bb",
      "corpus_contract": "curricula.formal-corpus/v1",
      "corpus_generation": "b48fba25cd30777f713149938bfdd524fba614950e2dba89716a97203295ab90",
      "native_shards": [],
      "scope": "staging",
      "approval": "candidate"
    }

Set both projection_manifest_sha256 and corpus_generation to JSON null for
an explicit canonical-only receipt (native_shards must then be empty).
The projection manifest is the installed artifact identity; the producer
archive hash is a transport pin, not a second runtime identity. Native
paths are pinned transitively by the exact corpus manifest, including
compressed and logical hashes. No request-time download.

With CURRICULA_RDF_STORE set to an explicit isolated writable path, run
the packaged Java application with one of these arguments:

    knowledge-install /path/to/bundle RECEIPT_SHA256
    knowledge-select RECEIPT_SHA256
    knowledge-activate /path/to/bundle RECEIPT_SHA256
    knowledge-status
    knowledge-rollback EXPECTED_PREVIOUS_RECEIPT_SHA256
    rdf-rollback formal-sciences

Install validates and copies only manifest-listed inputs into
knowledge/<receipt-sha256>/, fsyncs and promotes the installation, and
prepares canonical TDB2 through the existing importer without selecting it.
Select revalidates the installed receipt and artifacts before activation.
Activate combines the two steps. The existing releases/<canonical-sha256>/
TDB2 data is reused if already imported. Installed artifact files are
read-only and owned by the store operator; do not edit them. A stopped
store backup includes the whole directory (including knowledge and releases).
Never put credentials or unrelated data inside a store.

The existing atomic release-state record retains its canonical active and
previous lines. A managed record has two additional lines: active and
previous receipt digests (or "-" for absent). All four lines are replaced
by one fsynced atomic rename, under the exclusive store lock. This supports
different supplements for the same canonical digest without reopening the
dataset. A crash before selection leaves the prior selection; a crash
after selection exposes the new complete identity. Unselected installed
artifacts can be reused; interrupted staging directories are cleaned on
the next open. A rollback to a legacy canonical-only selection stays
managed, so stale startup inputs cannot silently reintroduce a supplement.
The ordinary legacy two-line record remains readable, but legacy formal
rdf-import is rejected once managed mode is selected. Other producers
retain independent state and import semantics.

At startup the managed selection overrides legacy canonical import and
formal environment variables. A missing/corrupt optional layer degrades
only that layer; canonical queries stay available. The formal publication
endpoint exposes managed, receipt and previousReceipt as well as the actual
loaded projection and native status. An explicit rollback validates the
previous receipt before selecting it. The knowledge-rollback command also
requires the intended previous receipt as a pin, checked under the store lock.
The offline knowledge-status command includes the actual loaded formal status. Run the operator commands only when
the owning API process is stopped; do not expose them over HTTP.

## Pass 6 scientific article authorization

The public article projection is **default deny**. Canonical RDF contains
`editorial-candidate` records only; a value of `published-reviewed` inside
RDF is not authority. The API reads concept identity, manifest, RDF
payload, source and derivation witnesses under the same selected read
transaction. It emits `published-reviewed` only after external approval
matches the exact candidate (including the original review state).

S001's independently reviewed proposal (owner-authorization-request.json,
SHA-256 `54d5f0956af6225d7ee7bcfe6db01450669883f0b591fc1f1d063ceba47d81a0`)
identified 70 proposed acceptances, 64 corrections and five pre-existing
holds. The application carries only the release-specific eligible
identity/hash roster, **not approvals**; Pass 6 records outside that roster
remain withheld even if an authorization accidentally lists them. A
subsequent change to that roster requires a separately reviewed consumer
change and requalification. No owner authorization exists in this
repository or in the S001 proposal.

### Final owner authorization file (J004 consumer contract)

D001 supplies a read-only, independently owner-authorized JSON file and
its trusted SHA-256 pin. The file is deliberately distinct from the
S001 proposal, the RDF editorial ledger and all renderer fixtures.

Required root fields:
- `manifestSha256`: exact active canonical manifest.
- `proposalOnly`: boolean false.
- `authorizationState`: string `authorized`.
- `authorizations`: array of unique exact entry decisions.

Each approved row must contain:
- `entryIri` (optional redundant `id` must match), `conceptIri`,
  `manifestSha256`, `entryContentSha256`: copied exactly from the
  S001 requested decision and independently verified against canonical RDF.
- `proposedDecision`: `accepted`.
- `decision`: `approved`, only after explicit owner authorization.
- `approverIdentity`: recorded nonempty identity of the authorized approver.

A proposal envelope, fixture/synthetic markers, duplicate entry IDs, stale
manifest or content, incorrect identity, missing approver, absent file or
digest mismatch never grants publication. A non-approved row or a row
marked with a revision hold does not publish. If supplied, `revisionHold`
must be a JSON boolean and must be false for publication. The exact-byte SHA-256
is supplied through the operator's trusted configuration, not read from
the authorization file itself. No approval file is generated here.

Runtime inputs:
```sh
CURRICULA_ARTICLE_AUTHORIZATION_FILE=/approved/read-only/authorization.json
CURRICULA_ARTICLE_AUTHORIZATION_SHA256=<owner-authorized-file-sha256>
CURRICULA_RDF_EDUCATION_PRODUCERS=formal-sciences
```

Omit both authorization inputs until the owner actually authorizes exact
records. The application continues serving canonical definitions, scoped
cross-references, curriculum evidence, graph and formal evidence. Invalid
authorization logs a warning and withholds articles; it does not activate
or roll back the ontology. Updating or revoking the file requires a
controlled API restart with the new trusted digest (or removal of both
inputs). Never pass renderer fixtures or the S001 proposal as this file.

The documentation response includes `contextualReferences`: sourced
directional scientific article cross-references and explicitly recommended
learning context from the canonical provenance graph. These are not
asserted/inferred scientific edges or formal prerequisites. The API caps
references at 40 per concept. Curriculum placement data remains on the
existing education endpoint; learning resources retain their independent
release and approval gates.
