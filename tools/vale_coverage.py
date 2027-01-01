"""One-off: how many films and shows does Wikidata know for each of our streaming apps?"""
import json, time, urllib.parse, urllib.request
UA = 'HearthTV-Vale/0.1 (https://github.com/vanstaverenalex/hearth-tv)'
def q(s):
    for i in range(3):
        try:
            r = urllib.request.Request('https://query.wikidata.org/sparql?' + urllib.parse.urlencode({'query': s, 'format': 'json'}), headers={'User-Agent': UA})
            return [{k: v['value'] for k, v in b.items()} for b in json.load(urllib.request.urlopen(r, timeout=70))['results']['bindings']]
        except Exception as e: err = str(e); time.sleep(8)
    return [{'error': err}]
out = {}
props = q('''SELECT ?p ?l ?f WHERE { ?p wikibase:propertyType wikibase:ExternalId; rdfs:label ?l. OPTIONAL{?p wdt:P1630 ?f} FILTER(lang(?l)="en") FILTER(REGEX(?l,"netflix|hulu|disney\\\\+|prime video|amazon video|tubi|youtube (movie|show|video)","i")) }''')
out['props'] = props
for p in props:
    if 'p' not in p: continue
    pid = p['p'].split('/')[-1]; r = {'label': p['l']}
    r['all'] = q(f'SELECT (COUNT(DISTINCT ?i) AS ?n) WHERE {{ ?i wdt:{pid} ?x }}')[0]
    r['enwiki'] = q(f'SELECT (COUNT(DISTINCT ?i) AS ?n) WHERE {{ ?i wdt:{pid} ?x. ?a schema:about ?i; schema:isPartOf <https://en.wikipedia.org/> }}')[0]
    r['since2024'] = q(f'SELECT (COUNT(DISTINCT ?i) AS ?n) WHERE {{ ?i wdt:{pid} ?x. {{?i wdt:P577 ?d}} UNION {{?i wdt:P580 ?d}} FILTER(YEAR(?d)>=2024) }}')[0]
    r['genre'] = q(f'SELECT (COUNT(DISTINCT ?i) AS ?n) WHERE {{ ?i wdt:{pid} ?x; wdt:P136 ?g }}')[0]
    r['runtime'] = q(f'SELECT (COUNT(DISTINCT ?i) AS ?n) WHERE {{ ?i wdt:{pid} ?x; wdt:P2047 ?g }}')[0]
    r['us_rating'] = q(f'SELECT (COUNT(DISTINCT ?i) AS ?n) WHERE {{ ?i wdt:{pid} ?x; wdt:P1657 ?g }}')[0]
    r['ended'] = q(f'SELECT (COUNT(DISTINCT ?i) AS ?n) WHERE {{ ?i p:{pid} ?s. ?s pq:P582 ?e }}')[0]
    r['sample'] = q(f'SELECT ?l ?x ?n WHERE {{ ?i wdt:{pid} ?x; wikibase:sitelinks ?n; rdfs:label ?l. FILTER(lang(?l)="en") FILTER(?n>45) }} ORDER BY DESC(?n) LIMIT 12')
    out[pid] = r; time.sleep(2)
json.dump(out, open('coverage.json', 'w'), indent=1); print(json.dumps(out, indent=1))
