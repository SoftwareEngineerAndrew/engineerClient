// Anonymises a Hypixel /v2/skyblock/profiles response into a test fixture.
//   node scrub.mjs <in.json> <out.json.gz> <targetUuid> [extra,names]
// Target member becomes ...0001, other members ...0002+, profile ids 00000000-0000-0000-0000-00000000000N,
// every other UUID 1000+. Item NBT blobs are rewritten with same-length replacements.
import { readFileSync, writeFileSync } from 'node:fs';
import { gzipSync, gunzipSync } from 'node:zlib';
const [inp, out, target, extra = ''] = process.argv.slice(2);
const norm = s => s.replace(/-/g, '').toLowerCase();
const UUID = /(?<![0-9a-f])(?:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|[0-9a-f]{32})(?![0-9a-f])/gi;
const NAME_KEY = /^(ign|username|player_name|display_name|initiator_name|sender_name|recipient_name|cake_owner|captured_player|initiator_player|leaderboard_player|player)$/;
const root = JSON.parse(readFileSync(inp, 'utf8'));
const ids = new Map([[norm(target), 1]]);
let members = 1, profiles = 0, others = 1000;
const assign = (u, n) => { u = norm(u); if (!ids.has(u)) ids.set(u, n()); };
for (const p of root.profiles) {
  assign(p.profile_id, () => ++profiles);
  for (const m of Object.keys(p.members)) assign(m, () => ++members);
}
const ph = n => `00000000-0000-0000-0000-${String(n).padStart(12, '0')}`;
function mapId(u) {
  const k = norm(u);
  if (!ids.has(k)) ids.set(k, ++others);
  const d = ph(ids.get(k));
  return u.includes('-') ? d : d.replace(/-/g, '');
}
const mapIds = s => s.replace(UUID, mapId);

const names = new Set(extra.split(',').filter(Boolean));
const addName = v => {
  const m = /^(?:§.)*(?:\[[^\]]*\](?:§.)*\s*)?([A-Za-z0-9_]{3,16})(?:§.)*(?::.*)?$/.exec(v.replace(/§./g, m => m));
  if (m) names.add(m[1]);
};
(function w(o, k) {
  if (typeof o === 'string') { if (NAME_KEY.test(k)) addName(o); }
  else if (o && typeof o === 'object') for (const [kk, v] of Object.entries(o)) w(v, kk);
})(root, '');

function nbtStrings(b, fn) {
  let p = 0;
  const str = () => { const n = b.readUInt16BE(p); p += 2; return n; };
  function pl(t, k) {
    switch (t) {
      case 1: p++; break; case 2: p += 2; break; case 3: case 5: p += 4; break; case 4: case 6: p += 8; break;
      case 7: p += 4 + b.readInt32BE(p); break;
      case 8: { const n = str(); fn(k, p, n); p += n; break; }
      case 9: { const et = b[p++], n = b.readInt32BE(p); p += 4; for (let i = 0; i < n; i++) pl(et, k); break; }
      case 10: for (;;) { const t2 = b[p++]; if (!t2) break; const n = str(); const kn = b.toString('utf8', p, p + n); p += n; pl(t2, kn); } break;
      case 11: p += 4 + 4 * b.readInt32BE(p); break;
      case 12: p += 4 + 8 * b.readInt32BE(p); break;
    }
  }
  const t = b[p++]; p += 2 + b.readUInt16BE(p); pl(t, '');
}
const blob = s => { try { const b = gunzipSync(Buffer.from(s, 'base64')); return b[0] === 10 ? b : null; } catch { return null; } };
const blobs = [];
(function w(o) {
  if (o && typeof o === 'object') for (const [k, v] of Object.entries(o)) {
    if (k === 'data' && typeof v === 'string' && v.length > 20) { const b = blob(v); if (b) { blobs.push([o, b]); nbtStrings(b, (kk, p, n) => { if (NAME_KEY.test(kk)) addName(b.toString('utf8', p, p + n)); }); } }
    else w(v);
  }
})(root);

const nameRe = names.size ? new RegExp(`(?:(?<![A-Za-z0-9_])|(?<=§.))(?:${[...names].map(n => n.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')).join('|')})(?![A-Za-z0-9_])`, 'gi') : null;
const blank = s => nameRe ? s.replace(nameRe, m => 'x'.repeat(m.length)) : s;
const tex = v => {
  const d = Buffer.from(v, 'base64').toString('latin1');
  const r = blank(mapIds(d)).replace(/("profileName"\s*:\s*")([^"]*)/g, (_, a, n) => a + 'x'.repeat(n.length));
  // keep the original padding: a longer string would overwrite the following NBT bytes
  const e = Buffer.from(r, 'latin1').toString('base64').replace(/=+$/, '') + '='.repeat(v.length - v.replace(/=+$/, '').length);
  if (e.length !== v.length) throw new Error('texture length changed');
  return e;
};
for (const [o, b] of blobs) {
  nbtStrings(b, (k, p, n) => { if (k === 'Value') b.write(tex(b.toString('latin1', p, p + n)), p, 'latin1'); });
  const t = Buffer.from(blank(mapIds(b.toString('latin1'))), 'latin1');
  if (t.length !== b.length) throw new Error('length changed');
  o.data = gzipSync(t).toString('base64');
}
writeFileSync(out, gzipSync(blank(mapIds(JSON.stringify(root))), { level: 9 }));
console.error(`${ids.size} ids, ${names.size} names, ${blobs.length} blobs`);
