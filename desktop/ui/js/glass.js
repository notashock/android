// Liquid glass, drawn by the GPU: a `.glass` element bends, blurs and brightens whatever scrolls beneath it.
//
// How it works: CSS `backdrop-filter` hands the pixels behind an element to an SVG filter, and WebView2 runs that filter
// on the graphics card, as one step of putting the page on screen (no JavaScript per frame). The bending is a displacement
// map: a small picture, as big as the element, whose red and green say how far each pixel looks sideways and up or down.
// Grey (128) means "straight through"; only a band along the rounded edge has colour, so the middle stays clear and the rim
// acts like the curved edge of a lens. The map is only drawn again when the element changes size.
//
// Settings, Appearance: Auto uses it when there is a real graphics card; Off (and Auto without one) paints a plain dark
// panel instead, by dropping the `liquid` class from <html>.
import { pref } from './api.js';

const NS = 'http://www.w3.org/2000/svg';
let defs, count = 0;
const live = new Map();   // element -> its filter

/** True when Chromium draws with a graphics card, not with the CPU (SwiftShader, Microsoft Basic Render Driver). */
function hasGpu() {
  try {
    const gl = document.createElement('canvas').getContext('webgl');
    const ext = gl && gl.getExtension('WEBGL_debug_renderer_info');
    const name = gl ? String(gl.getParameter(ext ? ext.UNMASKED_RENDERER_WEBGL : gl.RENDERER)) : 'software';
    gl?.getExtension('WEBGL_lose_context')?.loseContext();
    return !/swiftshader|basic render|software|llvmpipe/i.test(name);
  } catch { return false; }
}

/** The displacement map of a w x h rounded rectangle whose rim is `bezel` px wide. */
function lens(w, h, radius, bezel) {
  const c = document.createElement('canvas');
  c.width = w; c.height = h;
  const g = c.getContext('2d'), img = g.createImageData(w, h), d = img.data;
  const r = Math.min(radius, w / 2, h / 2);
  for (let y = 0, i = 0; y < h; y++) for (let x = 0; x < w; x++, i += 4) {
    // distance to the edge and the direction straight away from it (towards the middle)
    const px = x + .5, py = y + .5;
    const cx = Math.max(r, Math.min(w - r, px)), cy = Math.max(r, Math.min(h - r, py));
    let nx = cx - px, ny = cy - py, dist;
    const len = Math.hypot(nx, ny);
    if (len > 0) { dist = r - len; nx /= len; ny /= len; }   // over a corner's or a side's curve
    else { dist = Math.min(px, w - px, py, h - py); nx = ny = 0; }
    const t = Math.max(0, Math.min(1, 1 - dist / bezel));
    const m = t * t * (dist < 0 ? 0 : 1);   // strongest at the rim, nothing past the bezel
    d[i] = 128 + 127 * nx * m; d[i + 1] = 128 + 127 * ny * m; d[i + 2] = 128; d[i + 3] = 255;
  }
  g.putImageData(img, 0, 0);
  return c.toDataURL();
}

function shape(el) {
  const w = Math.round(el.offsetWidth), h = Math.round(el.offsetHeight);
  let f = live.get(el);
  if (!w || !h || (f && f.w === w && f.h === h)) return;
  if (!f) {
    f = { id: 'lg' + (++count), node: document.createElementNS(NS, 'filter') };
    f.node.id = f.id;
    f.node.setAttribute('filterUnits', 'userSpaceOnUse');
    f.node.setAttribute('color-interpolation-filters', 'sRGB');
    defs.append(f.node);
    live.set(el, f);
  }
  f.w = w; f.h = h;
  const css = getComputedStyle(el), blur = parseFloat(css.getPropertyValue('--blur')) || 14, bend = parseFloat(css.getPropertyValue('--bend')) || 46;
  const radius = parseFloat(css.borderTopLeftRadius) || 0;
  for (const [k, v] of Object.entries({ x: 0, y: 0, width: w, height: h })) f.node.setAttribute(k, v);
  f.node.innerHTML = `<feGaussianBlur in="SourceGraphic" stdDeviation="${blur}" result="soft"/>
    <feImage href="${lens(w, h, radius, Math.min(22, radius))}" x="0" y="0" width="${w}" height="${h}" preserveAspectRatio="none" result="map"/>
    <feDisplacementMap in="soft" in2="map" scale="${bend}" xChannelSelector="R" yChannelSelector="G" result="bent"/>
    <feColorMatrix in="bent" type="saturate" values="1.7"/>`;
  el.style.backdropFilter = `url(#${f.id})`;
}

function drop(el) {
  live.get(el)?.node.remove();
  live.delete(el);
  sizes.unobserve(el);
}
const sizes = new ResizeObserver(es => { if (on()) for (const e of es) shape(e.target); });
const on = () => document.documentElement.classList.contains('liquid');

function scan() {
  for (const el of live.keys()) if (!el.isConnected) drop(el);
  if (on()) for (const el of document.querySelectorAll('.glass:not([data-glassed])')) { el.dataset.glassed = '1'; sizes.observe(el); shape(el); }
}

/** Reads the setting (auto / on / off) and turns the effect on or off. */
export function apply() {
  const want = pref('glass', 'auto');
  const calm = matchMedia('(prefers-reduced-transparency: reduce)').matches;
  document.documentElement.classList.toggle('liquid', want === 'on' || (want === 'auto' && !calm && hasGpu()));
  for (const el of [...live.keys()]) { drop(el); }
  document.querySelectorAll('[data-glassed]').forEach(el => { delete el.dataset.glassed; el.style.backdropFilter = ''; });
  scan();
}

export function init() {
  const svg = document.createElementNS(NS, 'svg');
  svg.setAttribute('width', 0); svg.setAttribute('height', 0);
  svg.style.position = 'absolute';
  defs = svg.appendChild(document.createElementNS(NS, 'defs'));
  document.body.append(svg);
  // glass comes and goes only in these places (dialogs); the page's posters are not watched
  new MutationObserver(scan).observe(document.getElementById('modal'), { childList: true });
  apply();
}
