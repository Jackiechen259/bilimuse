/* 歌词常量、编码解码、标题清洗与索引计算纯工具（无 DOM 依赖）。 */

export const LYRICS_OFFSET_STEP = 0.5;
export const LYRICS_OFFSET_MIN = -30;
export const LYRICS_OFFSET_MAX = 30;
export const LYRICS_MAX_FILE = 256 * 1024;

export const LYRICS_SOURCE_LABELS = {
  local: '本地歌词',
  bili: 'B 站字幕',
  lrclib: 'LRCLIB',
  netease: '网易云音乐',
  qq: 'QQ 音乐',
  demo: '演示歌词',
};

export const LYRICS_REASON_TIPS = {
  not_found: {
    title: '没有找到这首歌的歌词',
    hint: '可以搜索在线歌词候选，或导入本地 LRC 文件。歌词不会影响播放。',
    actions: ['import', 'search', 'retry'],
  },
  disabled: {
    title: '歌词来源已关闭',
    hint: '到「设置 → 播放与音质 → 歌词」打开在线歌词或 B 站字幕。',
    actions: ['settings', 'import'],
  },
  not_logged_in: {
    title: '登录后才能读取 B 站字幕',
    hint: '登录后可自动使用人工字幕；也可以搜索在线歌词或导入本地 LRC。',
    actions: ['login', 'search', 'import'],
  },
  timeout: {
    title: '歌词查询超时',
    hint: '在线歌词服务暂时没有响应，稍后重试就好，不影响正在播放的音频。',
    actions: ['retry', 'search', 'import'],
  },
  error: {
    title: '歌词加载失败',
    hint: '网络或歌词接口异常；重试不会影响播放。',
    actions: ['retry', 'import'],
  },
};

export const LYRICS_NOISE_WORDS = /(4K|1080P|60帧|高音质|无损音质|无损|官方|MV|PV|纯享|完整版|现场|Live|中文字幕|动态歌词|HD|HQ|首播|臻享|花絮|翻唱|伴奏|纯音乐|合集)/gi;

export function lyricsHasLines(res) {
  return Boolean(res && res.status === 'ok' && Array.isArray(res.lines) && res.lines.length);
}

export function clampLyricsOffset(value) {
  const rounded = Math.round(Number(value) * 2) / 2;
  if (!Number.isFinite(rounded)) return 0;
  return Math.max(LYRICS_OFFSET_MIN, Math.min(LYRICS_OFFSET_MAX, rounded));
}

export function lyricsFormatOffset(offset) {
  const value = Number(offset) || 0;
  return `${value >= 0 ? '+' : '−'}${Math.abs(value).toFixed(1)}s`;
}

export function lyricsSourceLabel(source) {
  return LYRICS_SOURCE_LABELS[source] || source || '歌词';
}

export function lyricsReasonCopy(reason) {
  return LYRICS_REASON_TIPS[reason] || LYRICS_REASON_TIPS.not_found;
}

export function lyricsActiveIndex(lines, positionSec, offsetSec = 0) {
  if (!Array.isArray(lines) || !lines.length) return -1;
  const now = Number(positionSec) || 0;
  const offset = Number(offsetSec) || 0;
  let index = -1;
  for (let i = 0; i < lines.length; i += 1) {
    const t = Number(lines[i].t);
    if (!Number.isFinite(t)) continue;
    if (t + offset <= now + 0.04) index = i;
    else break;
  }
  return index;
}

/** 编码回退：UTF-8（严格）→ GBK → UTF-8（替换非法字节），与服务端一致。 */
export function lyricsDecodeBuffer(buffer) {
  const bytes = buffer instanceof Uint8Array ? buffer : new Uint8Array(buffer || []);
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  } catch (_) { /* 不是合法 UTF-8，继续试 GBK */ }
  try {
    return new TextDecoder('gbk').decode(bytes);
  } catch (_) { /* 旧环境没有 GBK 解码器 */ }
  try {
    return new TextDecoder('utf-8').decode(bytes);
  } catch (_) {
    return '';
  }
}

export function lyricsCleanText(raw) {
  let text = String(raw == null ? '' : raw);
  try { text = text.normalize('NFKC'); } catch (_) { /* 旧 WebView 忽略 */ }
  text = text.replace(/[【\[（(《「『][^】\]）)》」』]*[】\]）)》」』]/g, ' ');
  text = text.replace(LYRICS_NOISE_WORDS, ' ');
  return text.replace(/\s+/g, ' ').trim();
}

export function lyricsGuessTrack(track) {
  const title = String((track && track.title) || '');
  const upper = String((track && track.upper) || '');
  const cleaned = lyricsCleanText(title);
  let trackName = '';
  let artist = '';

  const book = title.match(/《([^》]+)》/);
  if (book) {
    trackName = lyricsCleanText(book[1]);
    const outside = lyricsCleanText(title.split(book[0]).join(' '));
    artist = outside.replace(/^[-—–－·\s]+|[-—–－·\s]+$/g, '');
    if (artist.length > 30) artist = '';
  }
  if (!trackName) {
    const parts = cleaned.split(/\s*[-—–－]\s*/).map((part) => part.trim()).filter(Boolean);
    if (parts.length >= 2) {
      trackName = parts[0];
      artist = parts.slice(1).join(' ');
    } else {
      trackName = cleaned;
    }
  }
  if (!trackName) trackName = cleaned || title;
  if (!artist) artist = upper;
  return {
    track: trackName,
    artist,
    query: [trackName, artist].filter(Boolean).join(' '),
  };
}
