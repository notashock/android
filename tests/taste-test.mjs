// node tests/taste-test.mjs: what the Windows app recommends, against tests/taste-cases.tsv.
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { genresOf, weight, profile, rank, learn, languages, turns, top } from '../desktop/ui/js/taste.js';

let n = 0, seen = [], items = [];
for (const line of readFileSync(new URL('taste-cases.tsv', import.meta.url), 'utf8').split('\n')) {
  if (!line || line[0] === '#') continue;
  const c = line.split('\t');
  if (c[0] === 'seen') { seen.push({ kind: c[1], genres: c[2], lang: c[3], w: Number(c[4]), id: 's' + seen.length, year: c[5] || '' }); continue; }
  if (c[0] === 'item') { items.push({ id: c[1], genres: c[2], lang: c[3], rating: c[4], votes: c[5] ? Number(c[5]) : undefined, year: c[6] }); continue; }
  if (c[0] === 'genres') assert.equal(genresOf(c[1]).join(), c[2], line);
  else if (c[0] === 'weight') assert.ok(Math.abs(weight({ days: Number(c[1]), done: c[2] === 'yes', at: Number(c[3]), episode: Number(c[4]) }) - Number(c[5])) < 1e-9, line);
  else if (c[0] === 'rank') { assert.equal(rank(items, profile(seen, c[1]), new Set(c[2].split(',')), 2026).map(t => t.id).join(), c[3], line); seen = []; items = []; }
  else if (c[0] === 'learn') { const m = learn(seen, items, c[1], 2026); assert.equal(m ? rank(items, profile(seen, c[1]), new Set(), 2026, m).slice(0, 2).map(t => t.id).join() : 'none', c[3], line); seen = []; items = []; }
  else assert.fail('unknown case ' + line);
  n++;
}
assert.equal(languages('IN')[1], 'Tamil');
assert.deepEqual(languages('ZZ'), []);
assert.deepEqual(top({ a: 1, b: 3, c: 0.2 }, 0.3), ['b', 'a']);
assert.deepEqual(turns([{ id: 1 }, { id: 2 }], [{ id: 3 }, { id: 1 }, { id: 4 }]).map(x => x.id), [1, 3, 2, 4]);
// the country table is the same as Android's
const java = readFileSync(new URL('../src/me/champdev/weblock/Catalog.java', import.meta.url), 'utf8').match(/String\[\] LOCAL = \{([\s\S]*?)\};/)[1];
const rows = [...java.matchAll(/"([A-Z]{2})=([^"]+)"/g)];
for (const [, k, l] of rows) assert.equal(languages(k).join(), l, k);
assert.ok(rows.length > 60);
console.log(`PASS ${n} shared recommendation cases, ${rows.length} countries`);
