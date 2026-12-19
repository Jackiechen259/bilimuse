桌面版与安卓版自动更新发布。

GitHub Release 中的 `latest.json` 是桌面版更新端点；安卓版 APK 可直接在应用内检查、下载并安装。
Tauri 安装包与 `.sig` 文件由 Tauri updater 签名校验；安卓 APK 在安装前校验包名、versionCode 与签名。
