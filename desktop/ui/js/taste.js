// What you like, worked out from what you watched, and how well a title fits it. Same rules as Taste.java on Android;
// tests/taste-cases.tsv is run against both. No network and no screen here: foryou.js fetches, this file decides.

/** The languages a country's own films and series are made in (Catalog.LOCAL on Android, the same table). */
export const LOCAL = {
  IN: 'Hindi,Tamil,Telugu,Malayalam,Kannada,Bengali,Marathi,Punjabi,Gujarati', PK: 'Urdu,Punjabi', BD: 'Bengali', LK: 'Sinhalese,Tamil', NP: 'Nepali,Hindi',
  JP: 'Japanese', KR: 'Korean', CN: 'Mandarin', TW: 'Mandarin', HK: 'Mandarin', SG: 'Mandarin,Malay,Tamil', TH: 'Thai', VN: 'Vietnamese', ID: 'Indonesian',
  MY: 'Malay,Mandarin,Tamil', PH: 'Tagalog', TR: 'Turkish', IR: 'Persian', IL: 'Hebrew', SA: 'Arabic', AE: 'Arabic', EG: 'Arabic', MA: 'Arabic,French',
  DZ: 'Arabic,French', TN: 'Arabic,French', IQ: 'Arabic,Kurdish', JO: 'Arabic', KW: 'Arabic', QA: 'Arabic', LB: 'Arabic', SY: 'Arabic', RU: 'Russian', UA: 'Ukrainian',
  BY: 'Belarusian,Russian', KZ: 'Kazakh,Russian', UZ: 'Uzbek', GE: 'Georgian', AM: 'Armenian', PL: 'Polish', CZ: 'Czech', SK: 'Slovak', HU: 'Hungarian', RO: 'Romanian',
  BG: 'Bulgarian', GR: 'Greek', RS: 'Serbian', HR: 'Croatian', SI: 'Slovenian', AL: 'Albanian', DE: 'German', AT: 'German', CH: 'German,French,Italian', FR: 'French',
  BE: 'French,Dutch', NL: 'Dutch', IT: 'Italian', ES: 'Spanish,Catalan', MX: 'Spanish', AR: 'Spanish', CO: 'Spanish', CL: 'Spanish', PE: 'Spanish', VE: 'Spanish',
  PT: 'Portuguese', BR: 'Portuguese', SE: 'Swedish', NO: 'Norwegian', DK: 'Danish', FI: 'Finnish', EE: 'Estonian', LV: 'Latvian', LT: 'Lithuanian', ZA: 'Afrikaans,Zulu',
  KE: 'Swahili', TZ: 'Swahili', SO: 'Somali', GB: 'English', US: 'English', CA: 'English,French', AU: 'English', NZ: 'English', IE: 'English,Irish',
};
export const languages = country => LOCAL[country]?.split(',') || [];
export const ALL = [...new Set(Object.values(LOCAL).flatMap(l => l.split(',')))].sort();

const SAME = { 'science fiction': 'sci-fi', sports: 'sport', historical: 'history', politics: 'war', 'martial arts': 'action', 'super power': 'action', psychological: 'thriller', musical: 'music' };
/** A title's genres in one spelling: every source has its own ("Sci-Fi & Fantasy", "Science Fiction", "Sports"). */
export const genresOf = text => [...new Set(String(text || '').toLowerCase().split(/\s*(?:·|,|&)\s*/).map(g => g.trim()).filter(Boolean).map(g => SAME[g] || g))];

/**
 * How much one watched title says about you. Finished, or a series past its first episode: a full vote. Left in the first tenth: nearly
 * none. `at` is how far you got (0 to 1, 0 = not known). Halves every 45 days, so what you watch now counts most.
 */
export function weight({ days = 0, done = false, at = 0, episode = 0 }) {
  const liked = done || at >= 0.8 || episode > 1 ? 1 : at > 0 && at < 0.1 ? 0.15 : at > 0 ? 0.4 + 0.6 * at : 0.5;
  return liked * 0.5 ** (Math.max(0, days) / 45);
}

/** What the watched titles add up to, for a row of `kind` (movie, series, anime). `seen`: [{ genres, lang, kind, w }]. Anime says little about films, and the other way round. */
export function profile(seen, kind) {
  const p = { genre: {}, lang: {}, total: 0 };
  for (const s of seen) {
    const w = s.w * (s.kind === kind ? 1 : (s.kind === 'anime') !== (kind === 'anime') ? 0.2 : 0.6);
    const g = genresOf(s.genres);
    for (const x of g) p.genre[x] = (p.genre[x] || 0) + w / Math.sqrt(g.length);
    if (s.lang) p.lang[s.lang] = (p.lang[s.lang] || 0) + w;
    p.total += w;
  }
  return p;
}

/** Keys by weight, heaviest first (by name among equals), those with at least `least` of the heaviest. */
export function top(weights, least = 0) {
  const keys = Object.keys(weights).sort((a, b) => weights[b] - weights[a] || (a < b ? -1 : 1));
  return keys.filter(k => weights[k] >= least * weights[keys[0]]);
}

const first = s => Number((String(s || '').match(/\d{4}/) || [0])[0]);

/** How much a genre tells apart the titles at hand: one that all of them have tells nothing. */
function rarity(items) {
  const df = {};
  for (const t of items) for (const k of genresOf(t.genres)) df[k] = (df[k] || 0) + 1;
  return k => Math.log((1 + items.length) / (1 + (df[k] || 0)));
}

/**
 * The fixed rule, 0 to 1: genres count half, the language a quarter, the rest is its rating, how known it is (votes, or how popular it is
 * now) and its age. `lead`: the title's genre you like most.
 */
function rule(t, p, idf, norm, most, year) {
  let dot = 0, own = 0, lead = '', leads = 0;
  for (const k of genresOf(t.genres)) {
    const f = idf(k), liked = p.genre[k] || 0;
    dot += liked * f * f;
    own += f * f;
    if (!lead || liked * f > leads) { lead = k; leads = liked * f; }
  }
  const like = norm && own ? dot / norm / Math.sqrt(own) : 0, age = first(t.year) ? year - first(t.year) : 99;
  const votes = t.votes ?? 200, rated = Number(t.rating) || 0, counted = rated ? votes : 0;
  const good = Math.min(1, Math.max(0, (counted * rated + 100 * 6.3) / (counted + 100) - 5) / 4);
  return { lead, s: 0.47 * like + 0.23 * (most ? (p.lang[t.lang] || 0) / most : 0) + 0.13 * good + 0.12 * Math.min(1, Math.max(Math.log10(votes + 1) / 4, (t.pop || 0) / 12))
    + 0.05 * (age <= 1 ? 1 : age <= 4 ? 0.5 : 0) };
}

/** What the model sees of a title: its genres, its language, how old it is and (`known`) how many people rated it. */
function marks(t, year, known) {
  const age = first(t.year) ? year - first(t.year) : 99, votes = Math.log10((t.votes ?? 0) + 1);
  return [...genresOf(t.genres).map(g => 'g:' + g), 'l:' + (t.lang || ''), 'a:' + (age <= 1 ? 0 : age <= 5 ? 1 : age <= 15 ? 2 : 3),
    ...(known && t.votes != null ? ['v:' + (votes < 1 ? 0 : votes < 2.5 ? 1 : votes < 3.5 ? 2 : 3)] : [])];
}

export const LEAST = 5;   // liked titles of a kind before there is a model; until then the fixed rule works alone
/**
 * The model: a logistic regression that learns, from your history alone, what tells the titles you watched from those at hand that you did
 * not. It finds habits the fixed rule has no idea of (only new films, only famous ones). Titles you left at once count against.
 * Trained again each time the history changes, in some hundredths of a second; the same history always gives the same model.
 * Returns title => 0..1, or null while too little was watched.
 */
export function learn(seen, list, kind, year = new Date().getFullYear()) {
  const own = new Map(list.map(t => [t.id, t])), mine = new Set(seen.map(s => s.id));
  const of = seen.filter(s => s.kind === kind).slice(0, 40).map(s => ({ ...s, ...(own.get(s.id) || {}) }));   // the list knows more about it
  const liked = of.filter(s => s.w >= 0.2), left = of.filter(s => s.w < 0.2 && s.left), rest = list.filter(t => !mine.has(t.id));
  const others = rest.filter((t, i) => i % Math.ceil(rest.length / 400) === 0);   // from the whole list: it starts with one language's titles
  if (liked.length < LEAST || others.length < 20) return null;
  const known = liked.filter(s => s.votes != null).length * 2 >= liked.length, total = liked.reduce((n, s) => n + s.w, 0);
  const rows = [...liked.map(s => [marks(s, year, known), 1, s.w / total]), ...left.map(s => [marks(s, year, known), 0, 0.5 / liked.length]), ...others.map(t => [marks(t, year, known), 0, 1 / others.length])];
  const w = {};
  let bias = 0;
  const chance = m => 1 / (1 + Math.exp(-m.reduce((n, k) => n + (w[k] || 0), bias)));
  for (let step = 0; step < 80; step++) {
    const g = {};
    let all = 0;
    for (const [m, y, c] of rows) {
      const miss = (chance(m) - y) * c;
      all += miss;
      for (const k of m) g[k] = (g[k] || 0) + miss;
    }
    for (const k in g) w[k] = (w[k] || 0) - 0.5 * (g[k] + 0.05 * (w[k] || 0));   // 0.05: pulled back to nothing, so that one title does not make a habit
    bias -= 0.5 * all;
  }
  return t => chance(marks(t, year, known));
}

/**
 * `list` in the order of how well each title fits, without the ones in `skip`: by the model and the fixed rule together, or the rule alone
 * while there is no model. The same genre is not shown many times in a row. With an empty profile the list keeps its own order.
 * Titles: { id, name, genres, lang, rating, votes, pop, year }.
 */
export function rank(list, p, skip = new Set(), year = new Date().getFullYear(), model = null) {
  const have = new Set(), items = list.filter(t => !skip.has(t.id) && !have.has(t.id) && have.add(t.id));
  if (!p.total) return items;
  const idf = rarity(items), most = Math.max(0, ...Object.values(p.lang));
  const norm = Math.sqrt(Object.keys(p.genre).sort().reduce((n, k) => n + (p.genre[k] * idf(k)) ** 2, 0));
  const left = items.map((t, i) => { const r = rule(t, p, idf, norm, most, year); return { t, i, lead: r.lead, s: model ? 0.7 * model(t) + 0.3 * r.s : r.s }; })
    .sort((a, b) => b.s - a.s || a.i - b.i);
  const out = [];
  while (left.length && out.length < 40) {   // only the part that is seen is mixed
    let best = 0, top = -9;
    for (let i = 0; i < Math.min(left.length, 30); i++) {
      const s = left[i].s - 0.06 * out.slice(-3).filter(o => o.lead === left[i].lead).length;
      if (s > top + 1e-9) { top = s; best = i; }
    }
    out.push(...left.splice(best, 1));
  }
  return [...out, ...left].map(x => x.t);
}

/** Lists taken in turns, each title once: what a row shows while nothing is known about you. */
export function turns(...lists) {
  const out = new Map();
  for (let i = 0; i < Math.max(0, ...lists.map(l => l.length)); i++) for (const l of lists) if (l[i] && !out.has(l[i].id)) out.set(l[i].id, l[i]);
  return [...out.values()];
}
