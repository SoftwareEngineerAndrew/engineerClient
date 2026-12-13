# PackDisabler (CC0) skyblock-items.json -> src/resources/assets/engineerclient/packdisabler/items.tsv.gz
# line: ID \t vanilla item path \t head skin: texture hash, or full base64 value when it names more than one texture
# overrides.tsv (ID \t vanilla item path) adds or replaces rows on every build and --fix. Ids with no row and no override keep
# Hypixel's model when Hypixel draws them on paper (born after the pack, no vanilla look), else the vanilla item Hypixel sends.
# usage: table.py <skyblock-items.json> <out.tsv.gz>   build from the mod's data
#        table.py --fix <items.tsv.gz>                 re-apply the name mapping and head-only skins to a built table, in place
# PackDisablerTableTest checks every model against the game's item definitions; a model the game lacks is logged in-game as
# [PackDisabler][UNMAPPED] and that item keeps Hypixel's model.
import base64, gzip, json, re, sys

# 1.8 item names the mod's data still uses -> the item definition after the flattening. Damage 0 where the name dropped it.
LEGACY = {
    'boat': 'oak_boat',
    'deadbush': 'dead_bush',
    'firework_charge': 'firework_star',
    'fireworks': 'firework_rocket',
    'fish': 'cod',
    'mob_spawner': 'spawner',
    'monster_egg': 'infested_stone',
    'noteblock': 'note_block',
    'record_cat': 'music_disc_cat',
    'stained_hardened_clay': 'white_terracotta',
}
# 1.8 banner damage is dye damage: 0 black .. 15 white. Hypixel writes it as the id suffix (BANNER:1 -> BANNER-1 here).
DYES = ['black', 'red', 'green', 'brown', 'blue', 'purple', 'cyan', 'light_gray', 'gray', 'pink', 'lime', 'yellow', 'light_blue',
        'magenta', 'orange', 'white']


def vanilla(sbid, model):
    if model == 'banner':
        m = re.search(r'[-:](\d+)$', sbid)
        return DYES[int(m.group(1)) if m else 0] + '_banner'
    return LEGACY.get(model, model)


def row(sbid, model, tex):
    model = vanilla(sbid, model)
    # a skin only draws on a player head; on anything else it was downloaded and held caching back for nothing
    return f"{sbid}\t{model}\t{tex if model == 'player_head' else ''}"


def overrides():
    path = __file__.rsplit('/', 1)[0] + '/overrides.tsv'
    out = {}
    for line in open(path, encoding='utf-8'):
        line = line.split('#', 1)[0].strip()
        if line:
            sbid, model = line.split('\t')
            out[sbid] = row(sbid, model, '')
    return out


def write(out, rows):
    over = overrides()
    rows = sorted([r for r in rows if r.split('\t', 1)[0] not in over] + list(over.values()))
    with gzip.open(out, 'wt', encoding='utf-8', compresslevel=9) as f:
        f.write('\n'.join(rows) + '\n')
    print(len(rows), 'items')


if sys.argv[1] == '--fix':
    path = sys.argv[2]
    with gzip.open(path, 'rt', encoding='utf-8') as f:
        rows = [row(*line.split('\t')) for line in f.read().splitlines() if line]
    write(path, rows)
    sys.exit()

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
    rows.append(row(sbid, model[10:], tex))
write(out, rows)
