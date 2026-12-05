#!/usr/bin/env python3
"""Private, deterministic PbInfo metadata inventory; never writes to the repository."""
import argparse, collections, csv, hashlib, io, json, os, pathlib, re, unicodedata, zipfile
from urllib.parse import urlsplit
P='https://curricula.live/id/formal-sciences/concept/'
def norm(s):
    return ''.join(c for c in unicodedata.normalize('NFKD',str(s).lower()) if not unicodedata.combining(c))
def digest(b): return hashlib.sha256(b).hexdigest()
def save(p, v):
    tmp=p.with_suffix('.tmp')
    tmp.write_text(json.dumps(v,ensure_ascii=False,indent=2,sort_keys=True)+'\n')
    os.chmod(tmp,0o600); tmp.replace(p)
def safe(url,kind,id):
    u=urlsplit(url)
    return u.scheme=='https' and u.netloc=='www.pbinfo.ro' and not u.query and not u.fragment and bool(re.fullmatch(r'/'+{'problems':'probleme','articles':'articole','exercises':'exercitii'}[kind]+'/'+id+r'(?:/[a-zA-Z0-9_-]+)?/?',u.path))
def run(args):
    out=pathlib.Path(args.output).resolve()
    if any((p/'.git').exists() for p in (out,*out.parents)): raise ValueError('Output must be outside any Git checkout')
    out.mkdir(mode=0o700,parents=True,exist_ok=True)
    with zipfile.ZipFile(args.ontology) as oz:
        nq=oz.read(next(n for n in oz.namelist() if n.endswith('/dist/formal-sciences.nq')))
        manifest_bytes=oz.read(next(n for n in oz.namelist() if n.endswith('/dist/manifest.json')))
        man=json.loads(manifest_bytes)
    assert digest(nq)==man['artifacts']['formal-sciences.nq']
    labels={m[0]:m[1] for m in re.findall(r'<('+re.escape(P)+r'[^>]+)> <http://www.w3.org/2004/02/skos/core#prefLabel> "([^"]+)"@en',nq.decode())}
    z=zipfile.ZipFile(args.bundle)
    manifest=list(csv.DictReader(io.StringIO(z.read('SOURCE_MANIFEST.csv').decode())))
    for m in manifest:
        b=z.read(m['bundle_path'])
        if digest(b)!=m['sha256'] or len(b)!=int(m['bytes']): raise ValueError('Invalid source integrity: '+m['bundle_path'])
    parsed={}; errors=[]
    for m in manifest:
        n=m['bundle_path']
        if n.endswith('.json'):
            try: parsed[n]=json.loads(z.read(n))
            except ValueError as e: errors.append({'source':n,'error':str(e)})
    main='sources/pbinfo/pbinfo.json'
    d=parsed[main]; rows=[]; excluded=[]; gaps=collections.Counter()
    def add(n,i,k,x,official=True):
        if not isinstance(x,dict): return
        id=str(x.get('id','')); title=str(x.get('title','')).strip()
        if not id.isdigit() or not title: return
        loc=n+'#'+str(i)
        rows.append((k,id,title,x,loc,official))
    for k in ('problems','exercises'):
        for i,x in enumerate(d[k]): add(main,k+'/'+str(i),k,x)
    # Only independently corroborated original article IDs; low sequential IDs are local/unverified.
    article_ids=set()
    for n,v in parsed.items():
        if not n.startswith('sources/pbinfo/json files/'): continue
        if 'articles' in n:
            blocks=v.get('sources',[]) if isinstance(v,dict) else v
            for i,b in enumerate(blocks):
                if not isinstance(b,dict):continue
                for j,x in enumerate(b.get('articles',[])):
                    if str(x.get('id','')).isdigit():
                        article_ids.add((str(x['id']),norm(x.get('title',''))))
                        add(n,('sources/' if isinstance(v,dict) else '')+f'{i}/articles/{j}','articles',x)
        elif 'playlists' not in n and isinstance(v,list):
            for i,x in enumerate(v): add(n,i,'exercises' if 'exercises' in n and 'new_tag' in n else 'problems',x)
    for k,x in d['articles'].items():
        add(main,'articles/'+k,'articles',x,(str(x.get('id')),norm(x.get('title',''))) in article_ids)
    groups=collections.defaultdict(list)
    for k,id,t,x,loc,official in rows:
        # Exercise snapshots are noisy and reused IDs; retain every distinct statement fingerprint.
        context=digest(norm(x.get('statement','')).encode())[:16] if k=='exercises' else norm(t)
        groups[k,id,context].append((t,x,loc,official))
    ids=collections.Counter((k,i) for k,i,c in groups)
    rules=[
      ('fibonacci-sequence',r'fibonacci'),
      ('factorial',r'factorial'),
      ('divisibility',r'divizibilitate|divizibil(?:e|a|i)? cu'),
      ('prime-number',r'numere prime|numar prim|numerele prime|verifprim'),
      ('greatest-common-divisor',r'cmmdc|cel mai mare divizor comun'),
      ('least-common-multiple',r'cmmmc|cel mai mic multiplu comun'),
      ('prime-factorization',r'descompunere[a]? in factori primi|factori primi'),
      ('euclidean-algorithm',r'algoritmul lui euclid'),
      ('sorting-problem',r'sortarea tablourilor|sortare crescatoare|sortare descrescatoare'),
      ('binary-search',r'cautare binara|cautarea binara'),
      ('queue',r'^coada \(queue\)|fill cu coada'),
      ('opencs-c2885',r'liste simplu inlantuite'),
      ('array',r'tablourilor unidimensionale|tablouri unidimensionale|vectori'),
      ('conditional-statement',r'structuri alternative|structura de decizie'),
      ('loop',r'structuri repetitive|instructiunea (?:for|while)'),
      ('positional-notation',r'baze de numeratie'),
      ('string',r'siruri de caractere'),
      ('stato-0000151',r'maxime si minime|maximul|cel mai mare(?: dintre| numar| element)'),
      ('stato-0000150',r'maxime si minime|minimul|cel mai mic(?: dintre| numar| element)'),
    ]
    resources=[]; alignments=[]
    for (kind,id,context), group in sorted(groups.items()):
        title,x,loc,official=group[0]
        if not any(g[3] for g in group):
            excluded.append({'kind':kind,'id':id,'reason':'uncorroborated local article identity','sources':[g[2] for g in group]});continue
        rid=f'pbinfo:{kind}:{id}'
        if ids[kind,id]>1: rid+=':'+digest(context.encode())[:16]
        url=next((str(g[1].get('url')) for g in group if safe(str(g[1].get('url','')),kind,id)),None)
        observed_url=bool(url)
        # Historical explicit problem URLs are retained, not represented as checked live.
        if url is None and kind=='problems' and ids[kind,id]==1: url=f'https://www.pbinfo.ro/probleme/{id}'
        if url is None and kind=='articles' and ids[kind,id]==1: url=f'https://www.pbinfo.ro/articole/{id}'
        # Do not guess individual exercise URLs.
        if kind=='exercises': url=None
        if ids[kind,id]>1: url=None
        cat=next((str(g[1]['category']) for g in group if g[1].get('category')),None)
        sub=next((str(g[1]['subcategory']) for g in group if g[1].get('subcategory')),None)
        cats=next((g[1]['categories'] for g in group if isinstance(g[1].get('categories'),list)),[])
        if not cat and len(cats)>1: cat=cats[1]
        if not sub and len(cats)>2: sub=cats[2]
        typ={'problems':'PROGRAMMING_PROBLEM','exercises':'THEORETICAL_EXERCISE','articles':'ARTICLE'}[kind]
        r=dict(id=rid,provider='pbinfo',externalId=id,type=typ,title=title,language='ro',url=url,category=cat,subcategory=sub,
               level=next((str(g[1]['class']) for g in group if g[1].get('class')),None),difficulty=next((str(g[1]['difficulty']) for g in group if g[1].get('difficulty')),None),
               provenance=sorted({g[2] for g in group}),sourceVersion='sha256:'+digest(z.read(loc.split('#',1)[0])),publication='PENDING',urlStatus=('HISTORICAL_UNVERIFIED' if observed_url else 'INFERRED_UNVERIFIED') if url else 'UNRESOLVED')
        resources.append(r)
        # Exact topical title/category only. Statement matches are deliberately candidates, not approvals.
        for slug,pattern in rules:
            evidence=next(((g[2],field) for g in group for field in ('title','subcategory','statement','cerinta') if re.search(pattern,norm(g[1].get(field,'')))),None)
            if not evidence and sub and re.search(pattern,norm(sub)): evidence=(loc,'category')
            if not evidence: continue
            # Corrupt exercise exports can contain multiple questions; do not treat as provider-verified.
            if typ=='THEORETICAL_EXERCISE' and not x.get('subcategory'): continue
            if P+slug not in labels: gaps[slug]+=1;continue
            alignments.append(dict(resourceId=rid,conceptIri=P+slug,relation={'ARTICLE':'EXPLAINS','THEORETICAL_EXERCISE':'ASSESSES','PROGRAMMING_PROBLEM':'PRACTISES'}[typ],
                evidence=evidence[0]+'#'+evidence[1],method='ro-topic-pattern-v1',review='CANDIDATE'))
    # No raw statements, answers or summaries in the projection. All rights pending.
    private=dict(schemaVersion=1,ontologyVersion=man['version'],ontologySha256=digest(nq),manifestSha256=digest(manifest_bytes),resources=resources,alignments=alignments)
    save(out/'index.json',private)
    save(out/'audit.json',dict(manifestPaths=len(manifest),distinctPayloads=len({m['sha256'] for m in manifest}),parseErrors=errors,sourceRows=len(rows),historicalExplicitLinks=sum(r['urlStatus']=='HISTORICAL_UNVERIFIED' for r in resources),resourceIdentities=len(resources),
        resourceTypes=dict(collections.Counter(r['type'] for r in resources)),candidateLinks=sum(bool(r['url']) for r in resources),verifiedLinks=0,alignments=len(alignments),concepts=len({a['conceptIri'] for a in alignments}),localQuizRows=len(parsed['sources/pbinfo-quiz/quiz-data/questions.json']),parametricRows=len(parsed['sources/pbinfo-quiz/quiz-data/questions_parametric.json']),excluded=excluded,ontologyGaps=dict(gaps),collidingGroups=sum(v>1 for v in ids.values())))
    print((out/'audit.json').read_text()[:2500])
if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--bundle',required=True);p.add_argument('--ontology',required=True);p.add_argument('--output',required=True)
    run(p.parse_args())
