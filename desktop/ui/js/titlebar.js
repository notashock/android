// The app's own title bar: the main window has no system frame (decorations: false), so moving the window,
// double-click to maximize and the three caption buttons are handled here, in Windows 11 style.
//
// Tauri's data-tauri-drag-region is not used: on Windows it cannot drag a *maximized* frameless window (and the
// app starts maximized). So a drag from the maximized state first restores the window under the cursor, keeping
// the grab point at the same spot of the bar, and then hands the move to Windows with startDragging().
const { getCurrentWindow, PhysicalPosition } = window.__TAURI__.window;
const win = getCurrentWindow();
const bar = document.getElementById('titlebar');
const max = document.getElementById('tb-max');

document.getElementById('tb-min').onclick = () => win.minimize();
max.onclick = () => win.toggleMaximize();
document.getElementById('tb-close').onclick = () => win.close();

// Back: app.js keeps the screens' stack, and tells us whether there is a screen to go back to
const back = document.getElementById('tb-back');
back.onclick = () => window.dispatchEvent(new CustomEvent('ap-back'));
window.addEventListener('ap-nav', e => { back.disabled = !e.detail.canBack; });

const fail = e => console.error('title bar:', e);

bar.addEventListener('mousedown', async e => {
  if (e.button !== 0 || e.target.closest('button')) return;   // the buttons (Back, minimize, …) are not drag handles
  e.preventDefault();
  if (e.detail === 2) return win.toggleMaximize().catch(fail);
  if (e.detail !== 1) return;
  if (!(await win.isMaximized())) return win.startDragging().catch(fail);
  // maximized: wait until the mouse really moves, so a plain click or a double-click does nothing odd
  const x0 = e.screenX, y0 = e.screenY, fx = e.clientX / window.innerWidth, gy = e.clientY;
  const move = async m => {
    if (Math.abs(m.screenX - x0) + Math.abs(m.screenY - y0) < 6) return;
    stop();
    try {
      const dpr = window.devicePixelRatio || 1;
      await win.unmaximize();
      const size = await win.outerSize();
      const x = Math.round(m.screenX * dpr - size.width * fx);
      const y = Math.round(m.screenY * dpr - gy * dpr);
      await win.setPosition(new PhysicalPosition(x, y));
      await win.startDragging();
    } catch (err) { fail(err); }
  };
  const stop = () => { window.removeEventListener('mousemove', move); window.removeEventListener('mouseup', stop); };
  window.addEventListener('mousemove', move);
  window.addEventListener('mouseup', stop);
});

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
