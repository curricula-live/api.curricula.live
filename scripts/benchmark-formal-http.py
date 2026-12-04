#!/usr/bin/env python3
"""Measure local HTTP and JVM memory with isolated, pre-imported RC5 storage."""
import argparse
import concurrent.futures
import json
import math
import os
from pathlib import Path
import platform
import re
import socket
import statistics
import subprocess
import tempfile
import time
import urllib.parse
import urllib.request

CANONICAL = "57269f00045e7840659ce529448da78bbe3fc6400df4de8053a9dbe9a7b26da2"
COMMIT = "fabcb3662459f52c7f192c5790c7e7718a3f1ef8"
PROJECTION = "6975ef7d5a043841acf92ec1896dd15386b05fc959e38794506bdbae052430bb"
GENERATION = "b48fba25cd30777f713149938bfdd524fba614950e2dba89716a97203295ab90"
SHARD = "tcslib/0fbb65f2072e5cea340e1f69e0bdcd57cd56945b/0000-TCSlib.Programs.jsonl.gz"
REV = "https://curricula.live/id/formal-sciences/formal/tcslib/revision/0fbb65f2072e5cea340e1f69e0bdcd57cd56945b/declaration/"
P = "/api/v1/knowledge/formal/"
BASELINE = {"canonical_search": "/api/v1/search?q=Kruskal&limit=25",
            "canonical_detail": "/api/v1/concepts/kruskal-s-algorithm"}
FORMAL = {"formal_evidence": P+"evidence?concept=kruskal-s-algorithm&limit=25",
          "formal_declaration": P+"declaration?"+urllib.parse.urlencode({"revision": REV+"Kruskal.kruskal_optimal"}),
          "formal_dependencies": P+"dependencies?"+urllib.parse.urlencode({"revision":REV+"Kruskal.kruskal_optimal","limit":25}),
          "formal_search": P+"search?q=Kruskal&limit=25"}
NATIVE = {"native_declaration": P+"native-declaration?"+urllib.parse.urlencode({"revision":REV+"WordRAM.Instr.reject"})}
FLAGS = ["-Xms128m","-Xmx768m","-XX:ActiveProcessorCount=4"]

def fetch(base, path):
    start = time.perf_counter_ns()
    with urllib.request.urlopen(base+path, timeout=15) as response:
        body = response.read()
        if response.status != 200: raise RuntimeError(response.status)
    return ((time.perf_counter_ns()-start)/1e6, len(body), body)

def stats(rows):
    latency=sorted(x[0] for x in rows)
    sizes=[x[1] for x in rows]
    return {"n":len(rows),"median_ms":round(statistics.median(latency),3),
            "p95_ms":round(latency[math.ceil(.95*len(latency))-1],3),
            "median_bytes":int(statistics.median(sizes)),"max_bytes":max(sizes)}

def memory(pid,jcmd):
    # Explicit full GC only for comparative memory snapshots; not timed queries.
    subprocess.run([jcmd,str(pid),"GC.run"],check=True,capture_output=True,timeout=30)
    info=subprocess.check_output([jcmd,str(pid),"GC.heap_info"],text=True,timeout=30)
    used=re.search(r"(?:committed|total)\s+(\d+)K, used\s+(\d+)K",info)
    if not used: raise RuntimeError("Cannot parse JVM heap information: "+info)
    values={}
    for line in Path(f"/proc/{pid}/status").read_text().splitlines():
        if line.startswith(("VmRSS:","VmHWM:")): values[line.split(":")[0]+"_KiB"]=int(line.split()[1])
    return {"heap_committed_KiB":int(used[1]),"heap_used_after_gc_KiB":int(used[2]),**values}

def benchmark(args,store,profile,root):
    env={k:v for k,v in os.environ.items() if not k.startswith(("CURRICULA_RDF_","CURRICULA_FORMAL_","CURRICULA_PLANNING_"))}
    env["CURRICULA_RDF_STORE"]=str(store)
    if profile!="canonical_only":
        env.update(CURRICULA_FORMAL_PROJECTION_DIR=str(args.projection),
                   CURRICULA_FORMAL_PROJECTION_SHA256=PROJECTION,
                   CURRICULA_FORMAL_CANONICAL_SHA256=CANONICAL,
                   CURRICULA_FORMAL_CORPUS_GENERATION=GENERATION)
    if profile=="reviewed_and_native":
        env.update(CURRICULA_FORMAL_CORPUS_DIR=str(args.native),
                   CURRICULA_FORMAL_DECLARATION_SHARDS=SHARD)
    with socket.socket() as sock:
        sock.bind(("127.0.0.1",0));port=sock.getsockname()[1]
    base=f"http://127.0.0.1:{port}"
    paths=dict(BASELINE)
    if profile!="canonical_only": paths.update(FORMAL)
    if profile=="reviewed_and_native": paths.update(NATIVE)
    with (root/f"{profile}.log").open("w") as log:
        start=time.perf_counter()
        proc=subprocess.Popen([args.java,*FLAGS,"-jar",str(args.jar),"--server.address=127.0.0.1",
                               f"--server.port={port}"],env=env,stdout=log,stderr=subprocess.STDOUT)
        try:
            while time.perf_counter()-start<90:
                if proc.poll() is not None: raise RuntimeError("JVM exited before readiness")
                try:
                    health=json.loads(fetch(base,"/actuator/health")[2])
                    if health["status"]=="UP": break
                except (OSError,ValueError): pass
                time.sleep(.05)
            else: raise RuntimeError("Startup readiness timeout")
            startup=round((time.perf_counter()-start)*1000,1)
            cold={}
            # One first request per route, after health; shared JVM/cache warmup is unavoidable.
            for name,path in paths.items():
                ms,size,body=fetch(base,path)
                cold[name]={"first_ms":round(ms,3),"bytes":size}
                if name=="native_declaration": assert json.loads(body)["declaration"]["name"]=="WordRAM.Instr.reject"
            pub=json.loads(fetch(base,P+"publication")[2])
            assert pub["canonicalAvailable"] is True
            assert pub["loaded"] == (profile!="canonical_only")
            if profile=="reviewed_and_native": assert pub["nativeLookup"]["indexedDeclarations"]==65
            startup_memory=memory(proc.pid,args.jcmd)
            warm={}
            for name,path in paths.items():
                for _ in range(10): fetch(base,path)
                warm[name]=stats([fetch(base,path) for _ in range(args.samples)])
            parallel={}
            for name,path in paths.items():
                with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
                    parallel[name]=stats(list(pool.map(lambda _:fetch(base,path),range(args.samples))))
            return {"startup_ms_to_health":startup,"first_request":cold,
                    "warm_serial":warm,"concurrent_per_route":parallel,
                    "memory_after_first_requests":startup_memory,"memory_after_workload":memory(proc.pid,args.jcmd),
                    "publication":pub}
        finally:
            proc.terminate()
            try: proc.wait(timeout=20)
            except subprocess.TimeoutExpired: proc.kill();proc.wait()

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java",required=True)
    parser.add_argument("--jcmd",required=True)
    parser.add_argument("--jar",type=Path,required=True)
    parser.add_argument("--canonical",type=Path,required=True)
    parser.add_argument("--projection",type=Path,required=True)
    parser.add_argument("--native",type=Path,required=True)
    parser.add_argument("--output",type=Path,required=True)
    parser.add_argument("--samples",type=int,default=80)
    parser.add_argument("--workers",type=int,default=8)
    args=parser.parse_args()
    for name in ("jar","canonical","projection","native"): setattr(args,name,getattr(args,name).resolve())
    if not 10<=args.samples<=1000 or not 1<=args.workers<=32: parser.error("Invalid workload bounds")
    with tempfile.TemporaryDirectory(prefix="curricula-ii-bench-") as directory:
        root=Path(directory);store=root/"rdf"
        env={k:v for k,v in os.environ.items() if not k.startswith(("CURRICULA_RDF_","CURRICULA_FORMAL_","CURRICULA_PLANNING_"))}
        env["CURRICULA_RDF_STORE"]=str(store)
        start=time.perf_counter()
        subprocess.run([args.java,*FLAGS,"-jar",str(args.jar),"rdf-import","formal-sciences",str(args.canonical),
                        CANONICAL,COMMIT],env=env,check=True,capture_output=True,timeout=180)
        receipt={"environment":{"platform":platform.platform(),"logical_cpus":os.cpu_count(),
                               "java":subprocess.check_output([args.java,"-version"],stderr=subprocess.STDOUT,text=True).strip(),
                               "flags":FLAGS,"cpu_model":next((l.split(":",1)[1].strip() for l in Path("/proc/cpuinfo").read_text().splitlines() if l.startswith("model name")),None),
                               "memory_total_KiB":int(Path("/proc/meminfo").read_text().splitlines()[0].split()[1])},
                 "method":{"samples_per_route_per_mode":args.samples,"concurrent_workers":args.workers,
                           "warmup_per_route":10,"transport":"loopback HTTP, new connection per request, full response body",
                           "startup":"isolated pre-imported TDB2, health polling; OS cache not flushed",
                           "memory":"jcmd GC.run then GC.heap_info; Linux RSS/HWM; after first route requests and after workload",
                           "p95":"nearest rank"},
                 "offline_import_ms":round((time.perf_counter()-start)*1000,1),"profiles":{}}
        for profile in ("canonical_only","reviewed_only","reviewed_and_native"):
            receipt["profiles"][profile]=benchmark(args,store,profile,root)
            print(profile,"ready",receipt["profiles"][profile]["startup_ms_to_health"],flush=True)
        args.output.parent.mkdir(parents=True,exist_ok=True)
        args.output.write_text(json.dumps(receipt,indent=2)+"\n")
        print(args.output)
if __name__=="__main__":main()
