// node tests/find-test.mjs: the search rules of the Windows app against tests/search-cases.tsv, and how a whole answer is sorted out.
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { score, hint, kindOf, sortOut, order } from '../desktop/ui/js/find.js';

let n = 0;
for (const line of readFileSync(new URL('search-cases.tsv', import.meta.url), 'utf8').split('\n')) {
  if (!line || line[0] === '#') continue;
  const c = line.split('\t');
  if (c[0] === 'score') assert.equal(score(c[1], c[2]), Number(c[3]), line);
  else if (c[0] === 'hint') assert.deepEqual(hint(c[1]), { text: c[2], kind: c[3] }, line);
  else if (c[0] === 'kind') assert.equal(kindOf({ type: c[1], genres: c[2], anime: c[3] === 'anime' }), c[4], line);
  else assert.fail('unknown case ' + line);
  n++;
}
const t = (id, type, name, more = {}) => ({ id, type, name, genres: '', ...more });
// the anime list's copy of a title replaces the catalog's; loose finds are cut to 3 a type when something fits by name
const g = sortOut([t('tt1', 'series', 'One Piece'), t('tt2', 'series', 'One Piece (live action)'), ...[1, 2, 3, 4, 5].map(i => t('m' + i, 'movie', 'Other ' + i)),
  t('kitsu:12', 'series', 'One Piece', { anime: true, imdb: 'tt1' })], ['one piece']);
assert.deepEqual([g.get('anime').items.length, g.get('series').items.map(x => x.id), g.get('movie').items.length], [1, ['tt2'], 3]);
assert.deepEqual(order(g, ''), ['anime', 'series', 'movie']);
assert.deepEqual(order(g, 'movie'), ['movie', 'anime', 'series']);
assert.equal(sortOut([1, 2, 3, 4, 5].map(i => t('m' + i, 'movie', 'Other ' + i)), ['xyz']).get('movie').items.length, 5);
console.log(`PASS ${n} shared cases, 4 sorting checks`);
