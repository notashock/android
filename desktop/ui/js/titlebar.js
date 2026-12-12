// The app's own title bar: the main window has no system frame (decorations: false), so drag, double-click to
// maximize (both via data-tauri-drag-region) and the three caption buttons are drawn here in Windows 11 style.
const win = window.__TAURI__.window.getCurrentWindow();
const max = document.getElementById('tb-max');

document.getElementById('tb-min').onclick = () => win.minimize();
max.onclick = () => win.toggleMaximize();
document.getElementById('tb-close').onclick = () => win.close();

// maximize ⇄ restore glyph, like the system buttons
async function sync() {
  const on = await win.isMaximized();
  max.innerHTML = on ? '&#xE923;' : '&#xE922;';
  max.title = on ? 'Restore down' : 'Maximize';
}
win.onResized(sync);
sync();

// dimmed caption when the window is not focused, as Windows does
win.onFocusChanged(({ payload }) => document.body.classList.toggle('blurred', !payload));
