// Line icons, 24 x 24, one stroke weight. The Android app draws the same shapes (res/drawable/ic_*.xml).
const P = {
  search: '<circle cx="11" cy="11" r="7"/><path d="m20.5 20.5-4.6-4.6"/>',
  home: '<path d="M3.5 10.6 12 3.8l8.5 6.8v8.1a1.8 1.8 0 0 1-1.8 1.8H15v-6H9v6H5.300a1.8 1.8 0 0 1-1.8-1.8z"/>',
  movies: '<rect x="3.5" y="4" width="17" height="16" rx="3"/><path d="M8 4v16M16 4v16M3.500 12h17M3.500 8H8M3.500 16H8M16 8h4.500M16 16h4.500"/>',
  tv: '<rect x="2.500" y="4.500" width="19" height="13" rx="2.800"/><path d="M8.500 20.800h7"/>',
  sports: '<path d="M7.500 4h9v5.500a4.500 4.500 0 0 1-9 0zM7.500 5.500H4.300v1.200a3.300 3.300 0 0 0 3.300 3.300M16.500 5.500h3.200v1.200a3.300 3.300 0 0 1-3.300 3.300M12 14v4M8.500 20.500h7M10 18h4"/>',
  anime: '<path d="m11 4 1.700 5a2 2 0 0 0 1.300 1.300l5 1.700-5 1.700a2 2 0 0 0-1.300 1.300l-1.700 5-1.700-5A2 2 0 0 0 8 13.700L3 12l5-1.700A2 2 0 0 0 9.300 9zM19 3.500v4M17 5.500h4"/>',
  iptv: '<circle cx="12" cy="12" r="1.800"/><path d="M8.100 15.900a5.500 5.500 0 0 1 0-7.800M15.900 8.100a5.500 5.500 0 0 1 0 7.800M5.300 18.700a9.500 9.500 0 0 1 0-13.400M18.700 5.300a9.500 9.500 0 0 1 0 13.400"/>',
  doc: '<rect x="3.500" y="7" width="12" height="11" rx="2.500"/><path d="m15.500 11 5-2.700v8.400l-5-2.700M7 11.200h3"/>',
  globe: '<circle cx="12" cy="12" r="8.500"/><path d="M3.500 12h17M12 3.500c2.600 2.400 3.600 5.200 3.600 8.500s-1 6.100-3.600 8.500c-2.600-2.400-3.600-5.200-3.600-8.500s1-6.100 3.600-8.500z"/>',
  grid: '<rect x="4" y="4" width="6.500" height="6.500" rx="1.800"/><rect x="13.500" y="4" width="6.500" height="6.500" rx="1.800"/><rect x="4" y="13.500" width="6.500" height="6.500" rx="1.800"/><rect x="13.500" y="13.500" width="6.500" height="6.500" rx="1.800"/>',
  download: '<path d="M12 4v11M7.500 10.800 12 15.300l4.500-4.500M4.500 19.800h15"/>',
  shield: '<path d="M12 3.300 19.300 6v5.500c0 4.600-3 7.700-7.300 9.200-4.300-1.500-7.300-4.600-7.300-9.200V6z"/><path d="m9 11.900 2.200 2.200 3.900-4"/>',
  settings: '<path d="M4 7.500h8.500M17.500 7.500H20M4 16.500h2.500M11.500 16.500H20"/><circle cx="15" cy="7.500" r="2.500"/><circle cx="9" cy="16.500" r="2.500"/>',
  play: '<path d="M8 5.300v13.400a.8.800 0 0 0 1.200.7l10.600-6.700a.8.800 0 0 0 0-1.400L9.200 4.600a.8.800 0 0 0-1.200.7z" fill="currentColor" stroke="none"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  check: '<path d="m5 12.500 4.700 4.700L19.500 7.300"/>',
  close: '<path d="m6 6 12 12M18 6 6 18"/>',
  back: '<path d="M20 12H4.5M11 5.5 4.5 12l6.5 6.5"/>',
  left: '<path d="m14.500 5.500-6.500 6.500 6.500 6.500"/>',
  right: '<path d="m9.500 5.500 6.500 6.500-6.500 6.500"/>',
  down: '<path d="m5.500 9.500 6.500 6.500 6.500-6.500"/>',
  heart: '<path d="M12 20s-8-4.700-8-10.400A4.400 4.400 0 0 1 12 7a4.400 4.400 0 0 1 8 2.600C20 15.300 12 20 12 20z"/>',
  more: '<g fill="currentColor" stroke="none"><circle cx="5.500" cy="12" r="1.700"/><circle cx="12" cy="12" r="1.700"/><circle cx="18.500" cy="12" r="1.700"/></g>',
  film: '<rect x="3" y="5" width="18" height="14" rx="3"/><path d="m10.500 9.300 4.500 2.700-4.500 2.700z" fill="currentColor"/>',
  swap: '<path d="M4 8.500h14.500M15 5l3.500 3.500L15 12M20 15.500H5.500M9 12l-3.500 3.500L9 19"/>',
  clock: '<circle cx="12" cy="12" r="8.500"/><path d="M12 7.300V12l3.200 2"/>',
  wifi: '<path d="M3 3l18 18M8.500 15.300a5 5 0 0 1 6.200-.7M5 11.800a10 10 0 0 1 4-2.500M13.500 8.700A10 10 0 0 1 19 11.800M12 19h.01"/>',
};
export function icon(name, cls = '') {
  const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  s.setAttribute('viewBox', '0 0 24 24');
  s.setAttribute('class', ('i ' + cls).trim());
  s.setAttribute('aria-hidden', 'true');
  s.innerHTML = P[name] || '';
  return s;
}
