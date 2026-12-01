#!/usr/bin/env bash
# Download the immutable RC5 canonical and reviewed formal projection fixtures.
set -euo pipefail
base=https://raw.githubusercontent.com/curricula-live/ontology-formal-sciences
canonical_commit=fabcb3662459f52c7f192c5790c7e7718a3f1ef8
projection_commit=ee17d9acd4dd388506718597e4d46f88af7e4b3c
canonical_digest=57269f00045e7840659ce529448da78bbe3fc6400df4de8053a9dbe9a7b26da2
projection_digest=6975ef7d5a043841acf92ec1896dd15386b05fc959e38794506bdbae052430bb
archive_digest=3062bd1df4e87610411d4cac6edd95440a94c1a642684064ad867ab36ae8214f
canonical="${CURRICULA_RDF_FIXTURE_RC5:-target/ontology-fixture-rc5}"
projection="${CURRICULA_FORMAL_FIXTURE_RC5:-target/formal-fixture-rc5}"
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
download() {
    curl --fail --silent --show-error --location --retry 3 --connect-timeout 20 \
         --proto '=https' --proto-redir '=https' "$1" -o "$2"
}
mkdir -p "$scratch/canonical" "$scratch/projection"
for name in manifest.json formal-sciences.ttl formal-sciences.trig formal-sciences.nq source-alignments.trig validation-report.json; do
    download "$base/$canonical_commit/dist/$name" "$scratch/canonical/$name"
done
download "$base/$projection_commit/integration/formal-consumption-rc5.tar.gz" "$scratch/projection.tar.gz"
python3 - "$scratch" "$canonical_digest" "$projection_digest" "$archive_digest" <<'PY'
from pathlib import Path
import hashlib, json, sys, tarfile
root=Path(sys.argv[1])
def digest(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()
def verify(directory, expected, roster):
    manifest=directory/"manifest.json"
    assert digest(manifest)==expected, "Fixture manifest pin mismatch"
    artifacts=json.loads(manifest.read_bytes())["artifacts"]
    assert set(artifacts)==roster, "Unexpected artifact roster"
    for name,value in artifacts.items():
        assert digest(directory/name)==value, f"Fixture digest mismatch: {name}"
verify(root/"canonical",sys.argv[2],{"formal-sciences.ttl","formal-sciences.trig","formal-sciences.nq",
                                    "source-alignments.trig","validation-report.json"})
archive=root/"projection.tar.gz"
assert digest(archive)==sys.argv[4], "Formal archive pin mismatch"
roster={"reviewed.json","NOTICE.md","Apache-2.0.txt","CC0-1.0.txt","MPL-2.0.txt"}
with tarfile.open(archive,"r:gz") as tar:
    members=tar.getmembers()
    assert len(members)==len(roster)+1 and {m.name for m in members}==roster|{"manifest.json"}
    for m in members:
        assert m.isfile() and m.size<=64*1024*1024
        (root/"projection"/m.name).write_bytes(tar.extractfile(m).read())
verify(root/"projection",sys.argv[3],roster)
PY
mkdir -p "$canonical" "$projection"
cp "$scratch/canonical/"* "$canonical/"
cp "$scratch/projection/"* "$projection/"
echo "Verified pinned RC5 canonical and reviewed formal fixtures."
