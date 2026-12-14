/* 封面尺寸裁切、加载去重缓存与翻页预取。 */

import {
  COVER_PREFETCH_AHEAD,
  COVER_PREFETCH_ALL_TRACKS,
  COVER_THUMB_SIZE,
  FOLDER_PAGE_SIZE,
  safeImageUrl,
  state,
} from './state.js';

export const coverPromiseCache = new Map();

let fetchTracksPageFn = null;
let viewKeyFn = null;

export function setCoverPrefetchDeps({ fetchTracksPage, viewKey }) {
  fetchTracksPageFn = fetchTracksPage;
  viewKeyFn = viewKey;
}

export function coverSizeUrl(url, size) {
  if (!url) return '';
  if (/^data:image\//i.test(url)) return safeImageUrl(url);
  let parsed;
  try {
    parsed = new URL(url, window.location.origin);
  } catch (_) {
    return '';
  }
  if (!/(^|\.)(hdslb\.com|biliimg\.com)$/i.test(parsed.hostname)) return safeImageUrl(url);
  const clean = url.split('@')[0];
  const [rawPath, query] = clean.split('?');
  // 收藏夹接口有时返回 http:// 的封面；统一升级到 https，既复用 preconnect 也避免混合内容
  const path = rawPath.startsWith('//')
    ? `https:${rawPath}`
    : rawPath.replace(/^http:\/\//i, 'https://');
  return safeImageUrl(`${path}@${size}w_${size}h_1c.webp${query ? `?${query}` : ''}`);
}

export function preloadCoverImage(url) {
  return new Promise((resolve) => {
    const image = new Image();
    // 页面已经声明 no-referrer；这里再显式指定一次，避免 Image 请求走默认策略
    image.referrerPolicy = 'no-referrer';
    image.onload = () => resolve(url);
    image.onerror = () => resolve('');
    image.src = url;
  });
}

export function resolveCover(url, size) {
  if (!url) return Promise.resolve('');
  const key = `${size}|${url}`;
  const cached = coverPromiseCache.get(key);
  if (cached) return cached;

  const sized = coverSizeUrl(url, size);
  const promise = preloadCoverImage(sized)
    .then((ok) => {
      if (ok) return ok;
      if (sized === url) return '';
      return preloadCoverImage(url);   // 个别图片不支持变体时退回原图
    })
    .then((src) => {
      if (!src) coverPromiseCache.delete(key);
      return src;
    });
  coverPromiseCache.set(key, promise);
  if (coverPromiseCache.size > 400) {
    const oldest = coverPromiseCache.keys().next().value;
    if (oldest !== key) coverPromiseCache.delete(oldest);
  }
  return promise;
}

/** 列表 / 队列封面：先显示 ♪ 占位，加载完成后换成背景并移除占位。 */
export function applyCoverElement(el, cover, size, placeholder = '♪') {
  if (!el) return;
  const key = `${size}|${cover || ''}`;
  if (cover && el._coverKey === key && el.style.backgroundImage) return;

  el._coverToken = (el._coverToken || 0) + 1;
  const token = el._coverToken;
  el._coverKey = '';
  el.style.backgroundImage = '';
  el.textContent = '';   // 清掉初始的 ♪ / 上一次的占位，只保留下面这一个 span

  let ph = el._coverPh;
  if (!ph || ph.parentNode !== el) {
    ph = document.createElement('span');
    ph.className = 'cover-ph';
    ph.setAttribute('aria-hidden', 'true');
    el.prepend(ph);
    el._coverPh = ph;
  }
  ph.textContent = placeholder;

  const safeUrl = safeImageUrl(cover);
  if (!safeUrl) return;
  resolveCover(safeUrl, size).then((src) => {
    if (el._coverToken !== token || !src) return;
    const safeSrc = safeImageUrl(src);
    if (!safeSrc) return;
    el.style.backgroundImage = `url(${JSON.stringify(safeSrc)})`;
    el._coverKey = key;
    ph.remove();
  });
}

export function resetCoverPrefetch() {
  state.coverPrefetchGen += 1;
  state.coverPrefetchPages.clear();
  state.coverPrefetchPending = false;
  if (state.coverPrefetchTimer) {
    clearTimeout(state.coverPrefetchTimer);
    state.coverPrefetchTimer = null;
  }
}

export function scheduleCoverPrefetch() {
  if (state.folderId === null) return;
  if (state.coverPrefetchRunning) {
    state.coverPrefetchPending = true;
    return;
  }
  const gen = state.coverPrefetchGen;
  if (state.coverPrefetchTimer) clearTimeout(state.coverPrefetchTimer);
  state.coverPrefetchTimer = setTimeout(() => {
    state.coverPrefetchTimer = null;
    prefetchCoverPages(gen);
  }, 700);
}

export async function prefetchCoverPages(gen) {
  if (gen !== state.coverPrefetchGen || state.coverPrefetchRunning) return;
  if (state.folderId === null || !state.tracksHasMore || state.tracksLoading) return;
  if (!fetchTracksPageFn || !viewKeyFn) return;
  const fid = state.folderId;
  const keyword = state.keyword || '';
  const loaded = Math.max(1, state.tracksPage);
  const totalPages = state.tracksTotal > 0
    ? Math.ceil(state.tracksTotal / FOLDER_PAGE_SIZE)
    : 0;
  // total 可信且收藏夹不大时全部预取；搜索结果 / 超大收藏夹只提前几页，随滚动续取
  const prefetchAll = totalPages > 0 && state.tracksTotal <= COVER_PREFETCH_ALL_TRACKS;
  const limit = prefetchAll ? totalPages : loaded + COVER_PREFETCH_AHEAD;
  if (limit <= loaded) return;

  const view = viewKeyFn({ folderId: fid, keyword });
  state.coverPrefetchRunning = true;
  try {
    for (let page = loaded + 1; page <= limit; page += 1) {
      if (gen !== state.coverPrefetchGen) return;
      if (state.folderId !== fid || (state.keyword || '') !== keyword) return;
      const key = `${view}:${page}`;
      if (state.coverPrefetchPages.has(key)) continue;
      state.coverPrefetchPages.add(key);

      let data = null;
      try {
        data = await fetchTracksPageFn(fid, page, keyword);
      } catch (_) {
        state.coverPrefetchPages.delete(key);   // 瞬时报错，下次滚动时再试
        break;
      }
      if (gen !== state.coverPrefetchGen) return;
      if (!data) break;
      const items = data.items || [];
      if (items.length) {
        items.forEach((track) => {
          if (track && track.bvid && track.cover) resolveCover(track.cover, COVER_THUMB_SIZE);
        });
      }
      if (!data.has_more) break;
      // 页与页之间让出一点时间，别和正在播放的音频抢带宽
      await new Promise((resolve) => setTimeout(resolve, 120));
    }
  } finally {
    state.coverPrefetchRunning = false;
    if (state.coverPrefetchPending) {
      state.coverPrefetchPending = false;
      scheduleCoverPrefetch();
    }
  }
}
