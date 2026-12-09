# PackDisabler (CC0) skyblock-items.json -> src/resources/assets/engineerclient/packdisabler/items.tsv.gz
# line: ID \t vanilla item path \t head skin: texture hash, or full base64 value when it names more than one texture
import base64, gzip, json, re, sys

src, out = sys.argv[1], sys.argv[2]
url = re.compile(r'textures\.minecraft\.net/texture/([0-9a-fA-F]+)')
rows = []
for sbid, v in sorted(json.load(open(src)).items()):
    model = v['model']
    assert model.startswith('minecraft:'), (sbid, model)
    tex = ''
    if v.get('texture'):
        hits = set(url.findall(base64.b64decode(v['texture'] + '=' * (-len(v['texture']) % 4)).decode()))
        tex = hits.pop().lower() if len(hits) == 1 else v['texture']
    rows.append(f"{sbid}\t{model[10:]}\t{tex}")
with gzip.open(out, 'wt', encoding='utf-8', compresslevel=9) as f:
    f.write('\n'.join(rows) + '\n')
print(len(rows), 'items')
