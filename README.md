# 墨阅 · MoYue Reader

一个为安卓手机设计的轻量本地电子书阅读器。安静的纸感界面，把字体、版心、亮度和翻页方式交还给读者。

> Made by LinJC with deepseek HARNESS

最新版本：[`墨阅 1.8.1 底部状态栏与导航栏精修版 · GitHub Releases`](https://github.com/YOMIs-oi/MoYueReader/releases/latest)（**8.63 MB**，正式 R8 压缩轻量版）

---

## 核心特性

| 模块 | 说明 |
| --- | --- |
| **极速加载与极小体积** | 移除 172 MB 离线听书模型 + 开启正式 Release R8 混淆与资源压缩，APK 精简至 **8.62 MB**；采用 `ReaderWebViewPool` 预热复用池 + v17 分章二进制随机访问缓存 + 流式低内存 TXT 导入 |
| **事务级数据安全** | 底层基于 WAL 模式 SQLite 数据库（`MoYueDatabase`），支持书架/文件夹/进度/多色笔记/书签/阅读统计事务持久化与旧版 JSON 无痛迁移；支持 JSON 备份与恢复 |
| **多格式支持** | 支持 **TXT / EPUB / PDF / MOBI / AZW3 / CBZ / CBR / ZIP**；支持系统「用墨阅打开」、多选文件导入、3 并发文件夹递归导入与 SHA-256 内容去重 |
| **原生 TXT 极速引擎（带开关）** | 可选纯 Android `Canvas` + `StaticLayout` 原生排版引擎，免加载 WebView 更省电，支持 4 色笔记高亮、点按查笔记、长按选句「复制 / 记笔记 / 问 DeepSeek / 全选本页」与跟手拖拽翻页 |
| **PDF 深度优化** | 默认 1.15× 快速渲染 + 放大 >1.6× 自动 2.0× 高清重绘、双向预渲染、**PDF 夜间柔和反色（带开关）**、**PDF 自动切白边放大正文（带开关）**、大纲目录与全书搜索 |
| **沉浸全屏与手势（全开关可控）** | Edge-to-Edge 刘海/挖孔全屏避让无黑边；支持**跟手拖拽翻页**、**上下连续滚动模式**（含章末切章按钮开关）、**九宫格点击区**、**左缘上下滑调亮度**、**双指捏合调字号**、**音量键翻页** |
| **中文排版与自定义字体** | 5 套护眼主题 + 自定义配色、字号/行距/字间距/段间距/页边距/图片宽度、**首行缩进两格**、两端对齐、导入本机 `.ttf / .otf / .woff2` 自定义字体；EPUB 保留安全行内样式 |
| **笔记、书架与传输** | **4 色高亮笔记**（黄/绿/蓝/粉）、**全书架笔记汇总**与 Markdown 一键导出、书架「**继续阅读**」卡片与**阅读统计**、网格/列表视图与排序、编辑书名/作者/更换封面、**局域网 Wi-Fi 传书**（带独立启停开关） |
| **DeepSeek 解释小窗** | 长按划词唤出可拖动、可缩放悬浮小窗，支持连续追问与调用本地 DeepSeek App；API Key 仅存本机 |

---

## 安装与覆盖更新

1. 前往 [Releases](https://github.com/YOMIs-oi/MoYueReader/releases/latest) 下载 `墨阅-1.8.1-底部状态栏与导航栏精修版.apk`（8.63 MB）。
2. 允许“安装未知应用”，点击安装（支持 Android 8.0+ / API 26–34）。
3. 项目固定使用 `keystore/moyue.jks` 签名，递增 `versionCode` 即可直接覆盖更新，书架、分类、进度、书签与笔记完整保留。

---

## 构建

环境：JDK 17+、Android SDK Platform 34、Build Tools 34.0.0。

```bash
cd MoYueReader
./gradlew assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`

---

## 代码结构

```
app/src/main/java/com/moyue/reader/
├── App.kt / MainActivity.kt / ReaderActivity.kt / SettingsActivity.kt
├── data/        Models / MoYueDatabase (SQLite WAL) / Store / BookCache
├── format/      Streaming TxtParser / EpubParser / MobiParser / PdfParser / ComicParser / BookImporter / FolderImporter
├── reader/      NativeTxtPageView / PdfPageView / ComicPageView / ReaderWebViewPool / ReaderGestureController / ReaderNotesCoordinator / ReaderSnapshotHelper
├── transfer/    WifiTransferServer (零依赖局域网 HTTP 传书)
├── ai/          DeepSeekClient / FloatingAssistantView
├── ui/          MainShelfViewModel / LibraryAdapter / TocSheet / AppearanceSheet / SettingsSheet / SearchSheet / AllNotesDialog / WifiTransferDialog
└── util/        CoverUtil / Fmt
```

---

## 隐私

- 所有书籍、笔记、阅读统计均保存在应用私有目录，不上传。
- 仅保留 `INTERNET` 权限（用于用户主动触发的 DeepSeek API 请求及局域网传书）。

---

Made by **LinJC** with **deepseek HARNESS**
