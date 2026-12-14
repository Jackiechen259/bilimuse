/* 底部播放条与播放详情共用的进度条拖动/键盘控制。 */

import { $, fmtTime, state } from './state.js';

export function setupSeekBar(seek, { preview, commit, getDuration }, tip = null) {
  let dragging = false;
  let lastRatio = 0;

  const ratioFromEvent = (evt) => {
    const rect = seek.getBoundingClientRect();
    if (!rect.width) return 0;
    return Math.min(1, Math.max(0, (evt.clientX - rect.left) / rect.width));
  };

  const showTip = (ratio) => {
    if (!tip) return;
    const duration = getDuration ? getDuration() : 0;
    tip.textContent = fmtTime(ratio * duration);
    tip.style.left = `${ratio * 100}%`;
  };

  // 悬停预览线：和滑块、气泡共用同一个比例，鼠标离开由 CSS :hover 收起
  const showHover = (ratio) => {
    seek.style.setProperty('--seek-hover', `${ratio * 100}%`);
  };

  seek.addEventListener('pointerdown', (evt) => {
    dragging = true;
    state.seekDragging = true;
    seek.classList.add('is-dragging');
    try { seek.setPointerCapture(evt.pointerId); } catch (_) { /* ignore */ }
    const ratio = ratioFromEvent(evt);
    lastRatio = ratio;
    preview(ratio);
    showTip(ratio);
    showHover(ratio);
  });
  seek.addEventListener('pointermove', (evt) => {
    const ratio = ratioFromEvent(evt);
    showTip(ratio);
    showHover(ratio);
    if (dragging) {
      lastRatio = ratio;
      preview(ratio);
    }
  });
  seek.addEventListener('pointerup', (evt) => {
    if (!dragging) return;
    const ratio = ratioFromEvent(evt);
    lastRatio = ratio;
    dragging = false;
    state.seekDragging = false;
    seek.classList.remove('is-dragging');
    try { seek.releasePointerCapture(evt.pointerId); } catch (_) { /* ignore */ }
    commit(ratio);
  });
  seek.addEventListener('pointercancel', () => {
    dragging = false;
    state.seekDragging = false;
    seek.classList.remove('is-dragging');
    preview(lastRatio);
  });
  seek.addEventListener('keydown', (evt) => {
    if (evt.code !== 'ArrowLeft' && evt.code !== 'ArrowRight') return;
    evt.preventDefault();
    evt.stopPropagation();
    const audio = $('audio');
    const duration = getDuration ? getDuration() : 0;
    if (!duration) return;
    const step = evt.code === 'ArrowRight' ? 5 : -5;
    audio.currentTime = Math.min(duration, Math.max(0, audio.currentTime + step));
    commit(audio.currentTime / duration);
  });
}
