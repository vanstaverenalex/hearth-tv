"""Vale's shelf of films and shows: what Wikidata knows about the titles on our streaming apps. No account, no key."""
import json, re, sys, time, urllib.parse, urllib.request
UA = 'HearthTV-Vale/0.2 (https://github.com/vanstaverenalex/hearth-tv)'

def q(s, tries=5):
    for i in range(tries):
        try:
            r = urllib.request.Request('https://query.wikidata.org/sparql', urllib.parse.urlencode({'query': s, 'format': 'json'}).encode(), {'User-Agent': UA, 'Accept': 'application/sparql-results+json'})
            return [{k: v['value'] for k, v in b.items()} for b in json.load(urllib.request.urlopen(r, timeout=90))['results']['bindings']]
        except Exception as e:
            err = e; time.sleep(6 * (i + 1))
    raise SystemExit(f'Wikidata kept failing: {err}\n{s[:300]}')

# Which apps have an ID on Wikidata at all (worth knowing when a new one appears)
print('ID kinds:', [(p['p'].split('/')[-1], p['l']) for p in q('''SELECT ?p ?l WHERE { ?p wikibase:propertyType wikibase:ExternalId; rdfs:label ?l. FILTER(lang(?l)="en") FILTER(REGEX(?l,"peacock|paramount\\\\+|hbo|^max |apple tv","i")) }''')])

# app -> (property, least number of Wikipedias, link kind). First one found for an app wins.
SERVICES = [('hulu', 'P6466', 5, 'movie'), ('hulu', 'P6467', 5, 'series'), ('disney', 'P13902', 5, ''), ('tubi', 'P7760', 8, 'movies'), ('tubi', 'P7761', 8, 'series'), ('netflix', 'P1874', 10, ''), ('peacock', 'P11815', 5, 'url'), ('max', 'P8298', 8, 'url')]
ADDRESS = {p['p'].split('/')[-1]: p['f'] for p in q('SELECT ?p ?f WHERE { VALUES ?p { wd:P11815 wd:P8298 } ?p wdt:P1630 ?f }')}
print(ADDRESS)
# Netflix drops most films it licenses within a year or two, so only its own count: shows it first aired, and films
# nobody else distributes. HBO's shows on Hulu need an extra subscription there.
OWN = {'netflix': '''{ ?i wdt:P449 wd:Q907311 } UNION { ?i wdt:P750 wd:Q907311. FILTER NOT EXISTS { ?i wdt:P750 ?d. FILTER(?d != wd:Q907311) } FILTER NOT EXISTS { ?i wdt:P449 ?b } }''',
       'hulu': 'FILTER NOT EXISTS { ?i wdt:P449 wd:Q23633 }'}
items = {}
for app, prop, least, kind in SERVICES:
    rows = q(f'SELECT DISTINCT ?i ?x ?n WHERE {{ ?i wdt:{prop} ?x; wikibase:sitelinks ?n. {OWN.get(app, "")} FILTER(?n>={least}) }}')
    for r in rows:
        it = items.setdefault(r['i'].split('/')[-1], {'p': int(r['n']), 's': {}})
        if kind == 'url':
            if prop in ADDRESS: it['s'].setdefault(app, ADDRESS[prop].replace('$1', r['x']))
        else: it['s'].setdefault(app, (kind + '/' if kind else '') + r['x'])
    print(app, prop, len(rows), [r['x'] for r in rows[:3]], flush=True)

def each(name, body, take):
    ids = list(items)
    for at in range(0, len(ids), 400):
        for r in q(f'SELECT ?i ?v WHERE {{ VALUES ?i {{ {" ".join("wd:" + i for i in ids[at:at + 400])} }} {body} }}'):
            if 'genid' not in r['v']: take(items[r['i'].split('/')[-1]], r['v'])      # "unknown value" on Wikidata
        time.sleep(0.5)
    print(name, 'done', flush=True)

def add(key): return lambda it, v: it.setdefault(key, set()).add(v)
def label(path): return f'?i {path} ?o. ?o rdfs:label ?v. FILTER(lang(?v)="en")'
each('titles', '?i rdfs:label ?v. FILTER(lang(?v)="en")', lambda it, v: it.__setitem__('t', v))
each('kinds', label('wdt:P31'), add('kind'))
each('genres', label('wdt:P136'), add('genre'))
each('years', '{ ?i wdt:P577 ?d } UNION { ?i wdt:P580 ?d } BIND(YEAR(?d) AS ?v)', lambda it, v: it.__setitem__('y', min(int(v), it.get('y', 9999))))
each('minutes', '?i wdt:P2047 ?v', lambda it, v: it.__setitem__('m', round(float(v))))
each('ratings', label('wdt:P1657'), add('rated'))
def critics(it, v):
    m = re.match(r'(\d+)\s*%', v)
    if m: it['c'] = int(m[1])
each('critics', '?i p:P444 ?s. ?s ps:P444 ?v; pq:P447 wd:Q105584.', critics)

MOODS = {
    'funny': r'comed|sitcom|parody|satire|humou?r|slapstick', 'scary': r'horror|slasher|zombie', 'action': r'action|adventure|martial|spy|superhero|disaster|heist',
    'thriller': r'thriller|suspense|mystery|crime|noir|detective|police|whodunit|heist', 'romance': r'roman(ce|tic)', 'scifi': r'science fiction|sci-fi|cyberpunk|dystopia|space|time travel',
    'fantasy': r'fantasy|fairy|magic|sword', 'drama': r'drama|tragedy|coming-of-age', 'true': r'documentar|biograph|docu|true crime|based on .*(event|true)', 'family': r"famil|children|kids",
    'animated': r'animat|anime|cartoon', 'superhero': r'superhero', 'christmas': r'christmas|holiday', 'music': r'musical|music|concert', 'war': r'\bwar\b|military', 'western': r'western(?!-)', 'sports': r'sport', 'cooking': r'cook|food|culinary', 'reality': r'reality|game show|competition',
}
SAFE = {'G', 'PG', 'TV-Y', 'TV-Y7', 'TV-G', 'TV-PG'}; GROWN = {'R', 'NC-17', 'TV-MA', 'X', 'PG-13', 'TV-14', 'MA'}
out = []
for it in items.values():
    kind = ' | '.join(it.get('kind', [])).lower()
    if 't' not in it or 'y' not in it or re.fullmatch(r'Q\d+', it['t']): continue
    show = bool(re.search(r'series|television (program|show)|miniseries|web series|sitcom', kind)) and not re.search(r'film series', kind)
    film = bool(re.search(r'\bfilm\b|movie', kind)) and not re.search(r'film series|trilogy', kind)
    if not (show or film) or re.search(r'episode|season|franchise|adult', kind): continue
    words = ' | '.join(it.get('genre', [])).lower() + ' | ' + kind
    if re.search(r'porn|erotic|hentai', words): continue
    g = [m for m, r in MOODS.items() if re.search(r, words)]
    rated = it.get('rated', set()); tidy = {re.split(r'[ :(]', r)[0].upper().strip() for r in rated}
    grown = bool(tidy & GROWN)
    rate = next((r for r in ('G', 'PG', 'PG-13', 'R', 'NC-17', 'TV-Y', 'TV-Y7', 'TV-G', 'TV-PG', 'TV-14', 'TV-MA') if r in tidy), '')
    # For children only when it says so: a family-safe rating, or made for families and nothing scary or grown-up in it.
    kids = not grown and not ({'scary', 'thriller', 'war'} & set(g)) and ((bool(tidy & SAFE) and bool({'family', 'animated'} & set(g))) or ('family' in g and 'disney' in it['s']) or bool(re.search(r"children's (television|film)|preschool", words)))
    row = {'t': it['t'], 'y': it['y'], 'p': it['p'], 's': it['s'], 'g': g}
    if show: row['tv'] = 1
    if film and it.get('m') and 40 <= it['m'] <= 260: row['m'] = it['m']
    if rate: row['r'] = rate
    if it.get('c'): row['c'] = it['c']
    if kids: row['k'] = 1
    out.append(row)
out.sort(key=lambda r: -r['p'])
if len(out) < 1500: raise SystemExit(f'Only {len(out)} titles; keeping the old shelf.')
json.dump({'made': int(time.time() * 1000), 'titles': out}, open('picks.json', 'w'), separators=(',', ':'), ensure_ascii=False)
print(len(out), 'titles,', sum('c' in r for r in out), 'with critics,', sum('k' in r for r in out), 'for kids')
for app in ('hulu', 'disney', 'tubi', 'netflix', 'peacock', 'max'): print(app, sum(app in r['s'] for r in out), [r['t'] for r in out if app in r['s']][:12])
for m in MOODS: print(m, sum(m in r['g'] for r in out), [r['t'] for r in out if m in r['g'] and 'netflix' not in r['s']][:8])
print('kids:', [r['t'] for r in out if 'k' in r][:60])
print(json.dumps(out[:3], ensure_ascii=False))
