#!/usr/bin/env bash
# Fetch a tiny, original, checksum-pinned selected corpus subset for tests.
set -euo pipefail
destination="${CURRICULA_NATIVE_FIXTURE_RC5:-target/native-fixture-rc5}"
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
curl --fail --silent --show-error --location --retry 3 --connect-timeout 20 \
     --proto '=https' --proto-redir '=https' \
     https://raw.githubusercontent.com/curricula-live/ontology-formal-sciences/54065cb4d124a52ba0ce6707dff2c526e7cb4727/integration/formal-native-selected-rc5.tar.gz \
     -o "$scratch/native.tar.gz"
python3 - "$scratch" "$destination" <<'PY'
import hashlib,json,sys,tarfile
from pathlib import Path
scratch=Path(sys.argv[1])
destination=Path(sys.argv[2])
archive=scratch/"native.tar.gz"
generation="b48fba25cd30777f713149938bfdd524fba614950e2dba89716a97203295ab90"
shard="tcslib/0fbb65f2072e5cea340e1f69e0bdcd57cd56945b/0000-TCSlib.Programs.jsonl.gz"
assert hashlib.sha256(archive.read_bytes()).hexdigest()=="fc60851a06c14caddc48788a0d27e27aae06d5d40e3ac169127b7d4eb9796199"
with tarfile.open(archive) as tar:
    manifest=tar.extractfile("manifest.json").read()
    assert hashlib.sha256(manifest).hexdigest()==generation
    m=json.loads(manifest)
    part=next(p for s in m["sources"] for p in s["partitions"] if p["declarations"]["path"]==shard)
    entries=[m["navigation"]["rdf"],*m["rights"],part["declarations"],part["rdf"]]
    roster={"manifest.json",*(e["path"] for e in entries)}
    members=tar.getmembers()
    assert len(members)==len(roster) and {i.name for i in members}==roster
    for member in members:
        assert member.isfile() and member.size<1024*1024
    for entry in entries:
        data=tar.extractfile(entry["path"]).read()
        assert hashlib.sha256(data).hexdigest()==entry["sha256"]
        path=destination/entry["path"]
        path.parent.mkdir(parents=True,exist_ok=True)
        path.write_bytes(data)
    (destination/"manifest.json").write_bytes(manifest)
print("Verified original selected native corpus fixture")
PY
