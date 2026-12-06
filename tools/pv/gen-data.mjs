// Builds src/resources/assets/engineerclient/pv/data.json from the NEU repo.
//   node tools/pv/gen-data.mjs
import { writeFileSync } from 'node:fs';
const RAW = 'https://raw.githubusercontent.com/NotEnoughUpdates/NotEnoughUpdates-REPO/master/';
const get = async p => {
  const r = await fetch(RAW + p);
  if (r.status === 404) return null;
  if (!r.ok) throw new Error(`${p}: ${r.status}`);
  return r.text();
};
const pets = JSON.parse(await get('constants/pets.json'));
const lvl = JSON.parse(await get('constants/leveling.json'));
const maxLevel = {}, tail = {};
for (const [k, v] of Object.entries(pets.custom_pet_leveling)) {
  if (v.max_level) maxLevel[k] = v.max_level;
  if (v.pet_levels) tail[k] = v.pet_levels[v.pet_levels.length - 1];
}
const types = Object.keys(pets.pet_types);
const jobs = types.flatMap(t => [0, 1, 2, 3, 4, 5].map(i => [t, i]));
const petTextures = {};
for (let i = 0; i < jobs.length; i += 25) {
  await Promise.all(jobs.slice(i, i + 25).map(async ([t, n]) => {
    const body = await get(`items/${t};${n}.json`);
    if (!body) return;
    const m = /SkullOwner:\{[^]*?textures:\[0:\{[^}]*?Value:"([^"]+)"/.exec(JSON.parse(body).nbttag ?? '');
    if (m) petTextures[`${t};${n}`] = m[1];
  }));
}
const sorted = o => Object.fromEntries(Object.entries(o).sort(([a], [b]) => a.localeCompare(b)));
const out = {
  petLevels: pets.pet_levels, rarityOffset: pets.pet_rarity_offset, maxLevel, tail,
  slayerXp: lvl.slayer_xp, petTextures: sorted(petTextures),
};
writeFileSync('src/resources/assets/engineerclient/pv/data.json', JSON.stringify(out));
console.log(Object.keys(petTextures).length, 'textures');
