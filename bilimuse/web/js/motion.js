/* 动效开关与三套主题切换。 */

import { MOTION_KEY, THEME_COLORS, THEME_KEY, THEMES, state } from './state.js';

export const motionQuery = window.matchMedia('(prefers-reduced-motion: reduce)');
let themePersistTimer = null;
let themeSaver = null;

export function setThemeSaver(fn) {
  themeSaver = typeof fn === 'function' ? fn : null;
}

export function forceMotionOn() {
  return document.documentElement.getAttribute('data-motion') === 'force';
}

export function applyForceMotion(on, { persist = true } = {}) {
  if (on) document.documentElement.setAttribute('data-motion', 'force');
  else document.documentElement.removeAttribute('data-motion');
  if (!persist) return;
  try {
    if (on) localStorage.setItem(MOTION_KEY, 'force');
    else localStorage.removeItem(MOTION_KEY);
  } catch (_) { /* 受限 webview 忽略 */ }
}

export function reducedMotionActive() {
  return !forceMotionOn() && motionQuery.matches;
}

export function motionAllowed() {
  return typeof Element.prototype.animate === 'function' && !reducedMotionActive();
}

/** 重启一个一次性的 CSS 动效类；同一元素上的定时器会互相覆盖。 */
export function restartClass(el, className, ms) {
  if (!el) return;
  el.classList.remove(className);
  void el.offsetWidth;
  el.classList.add(className);
  el._motionTimers = el._motionTimers || {};
  clearTimeout(el._motionTimers[className]);
  el._motionTimers[className] = setTimeout(() => {
    el.classList.remove(className);
    delete el._motionTimers[className];
  }, ms);
}

/** 换文字时只让新文字浮入一次；内容没变就不动。 */
export function swapText(el, text) {
  if (!el) return;
  const next = String(text == null ? '' : text);
  if (el.textContent === next) return;
  el.textContent = next;
  if (motionAllowed()) restartClass(el, 'is-swapping', 460);
}

export function currentTheme() {
  const value = document.documentElement.getAttribute('data-theme');
  return THEMES.includes(value) ? value : 'ink';
}

export function applyTheme(theme, { persist = true } = {}) {
  const next = THEMES.includes(theme) ? theme : 'ink';
  document.documentElement.setAttribute('data-theme', next);
  document.querySelectorAll('[data-theme-choice]').forEach((btn) => {
    btn.setAttribute('aria-pressed', String(btn.dataset.themeChoice === next));
  });
  const meta = document.getElementById('theme-color');
  if (meta) meta.setAttribute('content', THEME_COLORS[next]);
  if (persist) {
    try { localStorage.setItem(THEME_KEY, next); } catch (_) { /* 受限 webview 忽略 */ }
  }
}

/** 主题也要跨端口 / 跨会话保留，写入服务端设置（防抖合并连点）。 */
export function persistTheme(theme) {
  if (!THEMES.includes(theme)) return;
  state.settings.theme = theme;
  clearTimeout(themePersistTimer);
  themePersistTimer = setTimeout(() => {
    themePersistTimer = null;
    if (themeSaver) themeSaver({ theme: state.settings.theme }, { quiet: true });
  }, 220);
}

export function flushThemeSave({ keepalive = false } = {}) {
  if (!themePersistTimer) return;
  clearTimeout(themePersistTimer);
  themePersistTimer = null;
  if (themeSaver) themeSaver({ theme: state.settings.theme }, { quiet: true, keepalive });
}

export function initTheme() {
  let theme = 'ink';
  try {
    const saved = localStorage.getItem(THEME_KEY);
    if (THEMES.includes(saved)) theme = saved;
  } catch (_) { /* 用默认主题 */ }
  const preset = document.documentElement.getAttribute('data-theme');
  applyTheme(THEMES.includes(preset) ? preset : theme, { persist: false });
}

export function chooseTheme(theme) {
  if (!THEMES.includes(theme) || theme === currentTheme()) return;
  const fallback = () => {
    applyTheme(theme);
    persistTheme(theme);
  };
  if (!motionAllowed() || typeof document.startViewTransition !== 'function') {
    fallback();
    return;
  }
  try {
    document.startViewTransition(fallback);
  } catch (_) {
    fallback();
  }
}
