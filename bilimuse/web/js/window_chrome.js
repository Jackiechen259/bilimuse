/* 桌面壳（Windows 无边框窗口）标题栏按钮绑定与最大化状态同步。 */

export function setupWindowChrome() {
  const controls = Array.from(document.querySelectorAll('.window-controls'));
  if (!controls.length) return;
  const tauri = window.__TAURI__;
  const current = tauri && tauri.window && tauri.window.getCurrentWindow
    ? tauri.window.getCurrentWindow()
    : null;
  if (!current || !document.documentElement.classList.contains('is-windows')) {
    // 普通浏览器（或 macOS/Linux 的原生标题栏窗口）里，别留一排点不动的假按钮
    controls.forEach((el) => el.classList.add('hidden'));
    return;
  }

  const maxButtons = Array.from(document.querySelectorAll('[data-win="max"]'));
  const warn = (action) => (err) => console.warn(`窗口${action}失败`, err);
  const syncMaximized = async () => {
    try {
      const maximized = await current.isMaximized();
      const label = maximized ? '还原' : '最大化';
      maxButtons.forEach((btn) => {
        btn.classList.toggle('is-maximized', maximized);
        btn.title = label;
        btn.setAttribute('aria-label', label);
      });
    } catch (err) {
      warn('状态读取')(err);
    }
  };

  document.querySelectorAll('[data-win]').forEach((btn) => {
    btn.addEventListener('click', () => {
      if (btn.dataset.win === 'min') current.minimize().catch(warn('最小化'));
      else if (btn.dataset.win === 'max') current.toggleMaximize().catch(warn('缩放'));
      else if (btn.dataset.win === 'close') current.close().catch(warn('关闭'));
    });
  });
  // 拖到屏幕边缘吸附、双击标题栏、系统菜单都会走 resize，图标跟着同步
  if (current.onResized) {
    current.onResized(syncMaximized).then((unlisten) => {
      if (typeof unlisten === 'function') {
        window.addEventListener('pagehide', unlisten, { once: true });
      }
    }).catch(warn('监听'));
  }
  syncMaximized();
}
