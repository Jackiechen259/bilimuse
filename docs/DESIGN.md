# BiliMuse 设计语言 · Flat Press 2.0（触感扁平）

三端（Web / 桌面 / Android）共用的 Flat Design 2.0 视觉语言。在保留「干净、可扫读、B 站粉只作信号」唱片编辑气质的基础上，引入**多层实色表面、层级圆角、克制微阴影与清晰的控件示能**，同时继续**严格禁止毛玻璃与背景渐变**。

## 五条原则

1. **多层实色 + 微阴影**：面板与浮层全部采用实色，依靠 4 级明度差（画布 `bg` → 侧栏/凹槽 `surface-recessed` → 抬起卡片 `bg-elev` → 浮层 `bg-elev-2`）、1px 细线与克制的 Z 轴微阴影建立物理层级；深色配顶缘 1px 微高光。不用毛玻璃、不加噪点或背景渐变。
2. **粉色是信号**：`#FB7299` 只出现在播放状态、进度、选中项、主按钮、当前歌词与焦点环。
3. **层级圆角**：建立有序圆角梯度，消除刺眼直角与杂乱圆角：
   - 微元件 / 缩略图 / `kbd` / 分段子项：`6px`
   - 按钮 / 输入框 / 列表行 / 导航项 / 小封面：`8px`
   - 卡片 / 账号块 / 主题预览卡：`10–12px`
   - 模态窗 / 设置窗 / 播放页大封面 / 底部抽屉顶缘：`14–18px`
   - 主播放键 / 开关 / 进度条 / 状态点 / 芯片 / 播放头端帽：全圆胶囊 `999px`
4. **排版承担个性**：系统 sans + mono；标题更粗更紧，微标签大写宽字距，数字一律 `tabular-nums`。不引入网络字体或字体文件。
5. **动效服务层级**：120–380ms 的 opacity / transform；保留页面进入、首屏列表错峰、开关滑块与卡片轻量抬升（`-1px`）；不做呼吸光、旋转、涟漪、视差、扫光与圆形揭示。系统「减少动态效果」时默认全部跳过，网页 / 桌面可在 设置 → 外观 →「始终播放动效」覆盖。

## 签名：Playhead 2.0（播放头）

一条带**圆角胶囊端帽的粉色轨**，三种角色，只代表「播放位置」：

| 形态 | 用在 |
| --- | --- |
| 圆角水平轨 | 底部播放条进度（4px/3dp）、详情进度（4px/4dp）、启动页加载线（3px） |
| 圆角竖向胶囊条 | 当前曲目行、队列当前行、侧栏/设置选中项（3px 宽圆角胶囊，嵌于选中卡片内） |
| 圆角短底线 | 横向选中标签（Android 收藏夹导轨、歌词当前行下划线、移动端设置导航） |

播放页大封面（`14px` / `14dp` 圆角）不再在左缘加硬直角边线，改用更高的 Z 轴抬升投影与右下角胶囊均衡器徽标表达播放态。不要把粉色用在 Logo 以外的常规卡片边框、普通图标或统计数字上。

## 颜色与投影令牌

Web 令牌在 `bilimuse/web/style.css` 顶部，Android 在 `ui/Theme.kt` 的 `BiliPalette`、`BiliRadius`、`BiliElevation`，三端同名同值。

### sky · 淡蓝（默认）

| 令牌 | 值 | 用途 |
| --- | --- | --- |
| `bg` | `#E6F1FB` | 页面底色（淡蓝） |
| `sidebar-bg` / `surface-recessed` | `#D9E9F8` / `#D9E9F8` | 侧栏 / 内凹槽底 |
| `bg-elev` (`panel`) | `#F8FBFF` | 播放条 / 卡片 |
| `bg-elev-2` (`panel2`) | `#FFFFFF` | 悬浮窗 / 浮层 |
| `selected` | `#FFFFFF` | 选中底 |
| `text` / `text2` | `#0F1B2D` / `#34465C` | 主文字 / 次级文字 |
| `muted` / `faint` | `#4F6379` / `#7B8EA4` | 辅助文字 / 禁用 |
| `line` / `line-soft` / `line-strong` | `#C6DAEE` / `#D7E6F5` / `#6C8198` | 边界 / 弱分隔 / 滑轨 |
| `track` | `#C6DAEE` | 未填充进度轨 |
| `accent` / `accent-hover` | `#FB7299` / `#F25E89` | 粉底填充 / 悬停 |
| `accent-strong` / `accent-text` | `#D63669` / `#B4235A` | 播放头 / 浅色底粉字 |
| `on-accent` | `#1A0A10` | 粉底上的文字 / 图标 |

### ink · 深色

| 令牌 | 值 | 用途 |
| --- | --- | --- |
| `bg` | `#111216` | 页面底色 |
| `sidebar-bg` / `surface-recessed` | `#15161B` / `#14151A` | 侧栏 / 内凹槽底 |
| `bg-elev` (`panel`) | `#181A20` | 播放条 / 卡片 |
| `bg-elev-2` (`panel2`) | `#20222A` | 悬浮窗 / 浮层 |
| `selected` | `#23252F` | 选中底 |
| `text` / `text2` | `#F5F5F7` / `#C2C3CC` | 主文字 / 次级文字 |
| `muted` / `faint` | `#8E909C` / `#676976` | 辅助文字 / 禁用 |
| `line` / `line-soft` / `line-strong` | `#2A2C36` / `#21232B` / `#656878` | 边界 / 弱分隔 / 滑轨 |
| `track` | `#343742` | 未填充进度轨 |
| `accent` / `accent-hover` | `#FB7299` / `#FF84A7` | 粉底填充 / 悬停 |
| `accent-strong` / `accent-text` | `#FB7299` / `#FB7299` | 播放头 / 深色底粉字 |
| `on-accent` | `#1A0A10` | 粉底上的文字 / 图标 |
| `highlight` | `rgba(255,255,255,0.06)` | 顶缘 1px 内高光 |

### paper · 浅色

| 令牌 | 值 |
| --- | --- |
| `bg` | `#F6F7F9` |
| `sidebar-bg` / `surface-recessed` | `#EFF0F4` |
| `bg-elev` / `bg-elev-2` / `selected` | `#FFFFFF` |
| `text` / `text2` | `#16171C` / `#454752` |
| `muted` / `faint` | `#636574` / `#878998` |
| `line` / `line-soft` / `line-strong` | `#E2E4EC` / `#ECEEF3` / `#8A8D9C` |
| `track` | `#E2E4EC` |
| `accent` / `accent-hover` | `#FB7299` / `#F25E89` |
| `accent-strong` / `accent-text` | `#D63669` / `#B4235A` |
| `on-accent` | `#1A0A10` |

### cream · 暖调

| 令牌 | 值 |
| --- | --- |
| `bg` | `#F2EBDF` |
| `sidebar-bg` / `surface-recessed` | `#EAE0CF` / `#E8DECD` |
| `bg-elev` / `bg-elev-2` / `selected` | `#FAF6EE` / `#FFFDF8` / `#FFFDF8` |
| `text` / `text2` | `#1C1A17` / `#524B40` |
| `muted` / `faint` | `#696051` / `#8A7F6D` |
| `line` / `line-soft` / `line-strong` | `#DDD1BE` / `#E7DEC9` / `#8A7F6D` |
| `track` | `#E0D5C3` |
| `accent` / `accent-hover` | `#FB7299` / `#F25E89` |
| `accent-strong` / `accent-text` | `#D63669` / `#B4235A` |
| `on-accent` | `#1A0A10` |

### 阴影层级

- `shadow-xs`：控件、按钮、列表选中行与小卡片的轻触感支撑。
- `shadow-sm`：缩略封面、悬浮按钮与主题卡。
- `shadow-md` / `shadow-bar`：底部播放条上向投影、播放详情大封面与悬浮提示条。
- `shadow-lg`：模态框、设置窗口、BTR 传输抽屉与窄屏滑出队列。
- `shadow-accent`：粉色主播放键与主操作按钮的柔和色相投影。

### 对比度

- `#FB7299` 在淡蓝 / 白色 / 浅灰 / 暖纸上只有 2.2–2.6:1，**不能**做浅色主题的文字或小图形。
- 浅色主题文字用 `accent-text`（`#B4235A`，≥ 5.3:1）；进度轨用 `accent-strong`（`#D63669`，≥ 3.1:1）。
- 粉底上的文字一律 `on-accent`（7.28:1）。
- `faint` 只做装饰与禁用态；微标签用 `muted`（≥ 5.2:1）。

## 三端映射

| 概念 | Web / 桌面 | Android |
| --- | --- | --- |
| 主题切换 | `<html data-theme="sky|ink|paper|cream">`，侧栏 / 设置 / 详情顶栏 | `AppTheme` + `BiliPalette`，设置 → 界面 → 界面风格 |
| 当前曲目 | 圆角行块 + 3px 圆角粉轨 + `selected` 底 + `shadow-xs` | `10dp` 圆角行块 + 3dp 圆角粉轨 + `BiliSelected` 底 |
| 当前歌词 | 粉色文字 + 2px 粉色下划线 | `BiliPinkText` + 3dp 圆角粉色下划线 |
| 进度 | 4px 圆角轨 + 12px 带投影旋钮，`track` + `accent-strong` | 3–4dp 圆角轨 + 12dp 带投影 thumb，`BiliTrack` + `BiliPinkStrong` |
| 播放键 | 42px/58px 粉圆 + `shadow-accent`，深色图标 | 64dp 粉圆 + `6dp` 投影，`BiliOnPink` 图标 |
| 封面 | `14px` 圆角 + 1px 线 + `shadow-md/lg` + 胶囊均衡器 | `14dp` 圆角 + 1px 线 + `12dp` 投影 |
| 控件示能 | 实底 + 细框 + `shadow-xs`，悬停 `-1px` 轻抬 | 显式 `8dp` 圆角按钮 + `12dp` 卡片投影 + 胶囊开关滑块 |

## 实现位置

- `bilimuse/web/style.css`：四套令牌（颜色 / 圆角 / 阴影）与全部组件样式
- `bilimuse/web/js/state.js`、`bilimuse/web/index.html`：`THEME_COLORS` 与首帧 `theme-color`
- `desktop/web/index.html`：启动页的 sky 令牌副本（与默认主题保持同步）
- `android/.../ui/Theme.kt`、`android/.../res/values/colors.xml`：`AppTheme`、`BiliPalette`、`BiliRadius`、`BiliElevation`、`BiliMuseTheme`
- `android/.../ui/*.kt`：全部 Compose 画面、底部面板、对话框与共有组件
- `tests/test_web_design_tokens.py`：三端令牌同步、对比度、圆角与禁模糊/渐变回归测试

## 不在范围内

- 信息架构与页面路由；只做视觉体系升级与局部层次精修。
- 业务逻辑、API、歌词数据层、播放引擎。
- 品牌图标母版与第三方依赖。
