# 反重力汉化 (AgyZh)

适用于 **Google Antigravity 安卓端**（`com.google.android.apps.antigravity`）的轻量级 LSPosed / Xposed 中文汉化模块。

> **说明**：本模块为自用小工具，顺手开源分享给大家；已在 **红米 K100 Pro Max** 以及 **vivo X Fold5** 上实测均正常运行无问题。

## 功能特性

- **全量官方 UI 词典（1,400+ 条）**：完整提取并精校 Antigravity 安卓端界面词条与动态模板，全面覆盖首页、设备列表、设置、用量限额与倒计时、外观、权限、插件市场、新建运行、对话菜单、轮次活动（思考过程外壳）、审批弹窗与引导页。
- **三层深度拦截**：同时支持 `Resources`、`TextView`（自动跳过 `EditText` 保护输入框）与 `StaticLayout / BoringLayout` 排版层拦截，连服务端动态下发的用量卡片、设备名（`Remote` → `云端`）也能完整汉化。
- **免费自动实时机翻（v1.1.0 新增）**：
  - 接入 Google Translate 公开接口（**免 Key、免费、不绑定任何账号**），自动将**英文思考过程正文**、**插件市场全部插件简介**及后续新版新增英文长句实时译为简体中文。
  - **智能防误翻**：自动跳过代码片段、URL、文件路径、命令行与短品牌名。
  - **异步不卡顿 + 本地缓存**：后台异步翻译不阻塞 UI，译文自动持久化缓存到本地 `auto_cache.json`，二次打开 0 延迟秒显中文（首次看到新英文段落时后台约 0.5～1 秒完成，轻滑一下或重新点开即刷新显示）。
- **外部热更新词典**：支持在不重装模块的情况下，通过外部 JSON 随时覆盖词条、开关功能或收集漏译。

## 使用步骤

1. 下载并安装最新版 APK。
2. 打开 **LSPosed 管理器 → 模块 → 反重力汉化 (AgyZh)**，打开「启用模块」开关，确认作用域已勾选 **Antigravity**（`com.google.android.apps.antigravity`）。
3. 强行停止并重新打开 Antigravity 即可生效。
4. 可在 LSPosed 日志中搜索 `[AgyZh]` 查看词典加载条数与各 Hook 状态。

## 进阶自定义（可选）

模块外部数据目录为：

```text
/sdcard/Android/data/com.google.android.apps.antigravity/files/
```

- **自定义词典 / 开关功能**：放置 `zh_CN.json` 即可覆盖内置配置（支持 `options.layoutHook`、`options.viewHook`、`options.autoTranslate`、`exact`、`patterns`）。
- **收集未翻译文本**：在该目录新建空文件 `agy_zh_dump` 后重启 Antigravity，浏览界面时未命中的英文会自动记入同目录的 `untranslated.txt`，收集完删除标志文件即可。
- **清理机翻缓存**：删除同目录的 `auto_cache.json` 后重启 App 即可重置缓存。

## 注意事项

- 本模块仅做界面文本本地化显示，不修改任何网络请求、账号状态或订阅逻辑。
- Root / LSPosed 环境本身可能触发部分服务的设备完整性检测，请自行评估使用。
- 开源协议：MIT License。
