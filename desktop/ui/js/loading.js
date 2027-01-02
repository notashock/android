// The loading screen: shown in the app's own window from the press of Play until the player opens. The sites are tried
// out of sight (src/race.rs), which reports here, so a site's page never shows. It says which site is being tried, and
// has Next site and Cancel.
import { $, h, invoke, listen } from './api.js';

const STAGE = { opening: 'Opening its page', waiting: 'Looking for the video', testing: 'Video found, testing it', language: 'Has the film, asking for your language', check: 'Checks that you are a person, trying the next site', trouble: 'Says it cannot play, trying the next site' };
let box = null, before = null, turns = 0, gone = 0, found = false;

/** Changes whenever a title is opened or given up: what was being prepared for an earlier one is then dropped. */
export const turn = () => turns;
export const on = () => !!box;

/** Opens the screen for a title. Rust's first report fills in the sites. */
export function show({ title, season = 0, episode = 0, image = '' }) {
  turns++;
  found = false;
  clearTimeout(gone);
  before = box ? before : document.activeElement;
  box?.remove();
  box = h('div', { id: 'loading', role: 'dialog', 'aria-modal': 'true', 'aria-label': `Opening ${title}`, tabindex: -1 },
    image ? h('div', { class: 'pic', style: { backgroundImage: `url("${encodeURI(image).replace(/"/g, '%22')}")` } }) : null,
    h('div', { class: 'in' },
      h('div', { class: 'spinner' }),
      h('h2', {}, title), episode ? h('p', { class: 'muted ep-name' }, `Season ${season}, episode ${episode}`) : null,
      h('div', { class: 'tried', role: 'status', 'aria-live': 'polite' }, h('p', {}, h('b', {}, 'Choosing the best site'))),
      h('div', { class: 'pill', hidden: true, role: 'status', 'aria-live': 'polite' }),
      h('p', { class: 'muted out' }),
      h('div', { class: 'actions' },
        h('button', { class: 'btn next', disabled: true, title: 'Skip this site (Alt+→)', onclick: next }, 'Next site'),
        h('button', { class: 'btn cancel', title: 'Cancel (Esc)', onclick: cancel }, 'Cancel'))));
  document.body.append(box);
  document.body.classList.add('is-loading');
  box.querySelector('.cancel').focus({ preventScroll: true });
}

export function hide() {
  clearTimeout(gone);
  if (!box) return;
  box.remove();
  box = null;
  document.body.classList.remove('is-loading');
  if (before?.isConnected) before.focus({ preventScroll: true });
}

/** Gives the title up. False when nothing was loading. */
export function cancel() {
  if (!box) return false;
  turns++;
  hide();
  if (found) invoke('player_stop');   // it may be opening already
  invoke('close_site').catch(e => console.warn('cancel', e));
  return true;
}

export function next() {
  const b = box?.querySelector('.next');
  if (!b || b.disabled) return;
  b.disabled = true;   // until the next report: one press, one site
  invoke('next_site').catch(e => console.warn('next site', e));
}

/** What goes on for the audio language, in a pill under the sites. */
function pill(s) {
  const at = box.querySelector('.pill');
  at.hidden = !s.language;
  if (!s.language) return;
  const asked = s.open.filter(o => o.stage === 'language').map(o => o.site);
  const words = s.other ? `${s.other} has it in another language. Waiting a moment for ${s.language}`
    : asked.length ? `Asking ${asked.join(' and ')} for ${s.language} audio` : `Looking for ${s.language} audio`;
  const old = at.querySelector('.words');
  if (old?.textContent === words) return;
  at.replaceChildren(...[h('i', { class: 'dot-spin' }), h('span', { class: 'words' }, words),
    s.other ? h('button', { class: 'btn small play-other', onclick: e => { e.target.disabled = true; invoke('play_other').catch(x => console.warn('play', x)); } }, 'Play it now') : null].filter(Boolean));
}

function update(s) {
  if (!s) return hide();
  if (s.found) {
    if (!box) return;
    found = true;
    box.querySelector('.tried').replaceChildren(h('p', {}, h('b', {}, s.found), ' ', h('span', { class: 'muted' }, 'Starting the video')));
    box.querySelector('.next').disabled = true;
    box.querySelector('.pill').hidden = true;
    return;
  }
  if (!box) show(s);
  const rows = s.open.map(o => h('p', {}, h('b', {}, o.site), ' ', h('span', { class: 'muted' }, STAGE[o.stage] || '')));
  box.querySelector('.tried').replaceChildren(...(rows.length ? rows : [h('p', {}, h('b', {}, 'Going on to the next site'))]));
  pill(s);
  box.querySelector('.out').textContent = s.out.length ? `Without a video: ${s.out.join(', ')}` : '';
  box.querySelector('.next').disabled = !s.open.length || (!s.left && s.open.length < 2);
}

export function init() {
  listen('loading', update);
  document.addEventListener('keydown', e => {
    if (!box) return;
    if (e.altKey && e.key === 'ArrowRight') { e.preventDefault(); next(); }
    if (e.key === 'Tab') {   // the focus stays on the buttons
      const b = [...box.querySelectorAll('button:not(:disabled)')];
      e.preventDefault();
      b[(b.indexOf(document.activeElement) + 1) % b.length]?.focus();
    }
  });
}

/** The player is there: its window needs a moment to draw. */
export function done() { clearTimeout(gone); gone = setTimeout(hide, 700); }
