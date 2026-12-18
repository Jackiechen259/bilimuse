# BiliMuse 品牌图标

![图标预览](icon-preview.png)

## 设计

- **小电视 + 连杠八分音符**：外框保留 B 站辨识度最高的双天线圆角小电视，屏幕中央嵌入连杠八分音符，直接传达「B 站 × 音乐播放器」。
- **纯色高对比**：全端统一使用 **B 站粉实底 `#FB7299`** + **纯白图案 `#FFFFFF`**，与界面主信号色 `--accent` / `BiliPink` 完全一致，符合 Flat Press 2.0 禁止背景渐变的原则。
- **同一套坐标**：桌面版、网页版、桌面启动页与 Android 全部共用 `108×108` 画布描述小电视与音符；Android 自适应图标前景与启动页图标整体缩放 `2/3`（`0.6667`），以适配 `72dp` 可见区与 `66dp` 安全区，各端呈现的图形比例完全一致。Android 启动页由主题 `splash_background`（`#FB7299`）铺满粉底，中间叠加透明底白色小电视音符。
- **小尺寸光学微调**：16 / 24 / 32px 的 Windows 图标、macOS 小档位与网页 favicon 依然保留相同的**粉红底 + 白色小电视音符**，仅将主体微放大 `1.09×` 并适度加粗描边，保证小尺寸下轮廓清晰、风格与主图标完全统一。

## 文件

| 文件 | 用途 |
| --- | --- |
| [`bilimuse-icon.svg`](bilimuse-icon.svg) | 主图标母版：粉红圆角方块 `#FB7299` + 纯白小电视音符 |
| [`bilimuse-mark.svg`](bilimuse-mark.svg) | 透明底纯白小电视音符，供网页与界面复用 |
| [`bilimuse-favicon.svg`](bilimuse-favicon.svg) | 小尺寸光学加粗版：同款粉红底 + 纯白小电视音符 |
| [`bilimuse-monochrome.svg`](bilimuse-monochrome.svg) | Android 13+ 主题图标的单色参考 |
| [`icon-preview.png`](icon-preview.png) | 桌面 / Android 圆形 / Android 圆角预览 |
| [`icon-sizes.png`](icon-sizes.png) | 128 / 64 / 32 / 16px 尺寸对比 |

## 跨端应用位置

- **Web / 桌面主界面**：
  - `bilimuse/web/favicon.svg`、`bilimuse/web/favicon.ico`
  - `bilimuse/web/index.html`（侧栏 `.brand .logo`、播放页空封面水印 `.np-art-mark`、设置侧栏 `.settings-brand-mark`、关于页 `.about-mark`）与 `bilimuse/web/style.css`
- **桌面壳**：
  - `desktop/src-tauri/icons/*.png`、`icon.ico`、`icon.icns`
  - `desktop/web/index.html`（启动页标题栏 `.chrome-mark` 与中央大标 `.mark`）
- **Android 端**：
  - `android/app/src/main/res/drawable/ic_launcher_background.xml`
  - `android/app/src/main/res/drawable/ic_launcher_foreground.xml`
  - `android/app/src/main/res/drawable/ic_launcher_monochrome.xml`
  - `android/app/src/main/res/drawable/ic_splash.xml`（透明底白色小电视音符）
  - `android/app/src/main/res/drawable/ic_brand_mark.xml`
  - `android/app/src/main/res/drawable/ic_stat_music.xml`
  - `android/app/src/main/res/values/colors.xml`（`ic_launcher_background`、`splash_background`）
  - `android/app/src/main/res/values/themes.xml`（`windowSplashScreenBackground = @color/splash_background`）
  - `android/app/src/main/kotlin/com/bilimuse/app/ui/Components.kt`（`BrandLogo`）

修改图形时请保持所有母版、`tests/test_branding.py` 校验项与跨端文件同步。

## 色板

| 名称 | 色值 |
| --- | --- |
| Bili 粉（实底） | `#FB7299` |
| 图案白（小电视 + 音符） | `#FFFFFF` |

## 重新生成

桌面版 PNG / ICO / ICNS 和网页 favicon 由 SVG 母版自动生成，脚本会按顺序探测可用的渲染后端（`cairosvg` → `resvg_py` → 本地 `tauri icon` → `rsvg-convert` / `inkscape`）：

```bash
python scripts/make_icon.py
```

输出：

- `desktop/src-tauri/icons/*.png`、`icon.ico`、`icon.icns`
- `bilimuse/web/favicon.svg`、`favicon.ico`
