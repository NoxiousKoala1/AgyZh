# 反重力汉化 (AgyZh)

适用于 **Google Antigravity 安卓端**（`com.google.android.apps.antigravity`）的轻量级 LSPosed / Xposed 中文汉化模块。

> **说明**：本模块为自用小工具，顺手开源分享给大家；已在 **红米 K100 Pro Max** 以及 **vivo X Fold5** 上实测均正常运行无问题。特别感谢 [@NoxiousKoala1](https://github.com/NoxiousKoala1) 提供的图标设计灵感与用量倒计时修复！

## 功能特性

- **专属自适应图标与独立设置页（v1.2.0 新增）**：
  - 全新应用图标（基于官方 Antigravity 图标 + 蓝底「汉」字角标，完整适配圆角矩形与圆形裁切）。
  - 安装后可直接从**手机桌面**或 **LSPosed 管理器模块页**打开图形化设置界面（支持浅色/深色自动跟随系统，也可在设置里一键隐藏桌面图标）。
  - 通过 LSPosed `XSharedPreferences` 自动跨进程同步配置，**无需 Root 文件权限，保存后切回或重启 Antigravity 即可生效**。
- **可自定义多引擎实时机翻（v1.2.0 重磅升级）**：
  - **Google 翻译（默认免费免 Key）**：开箱即用、不绑定账号，也支持填自定义反代地址。
  - **OpenAI 兼容接口**：自由填写 Base URL、API Key、模型名与翻译提示词，兼容 OpenAI、DeepSeek、硅基流动、Gemini 兼容端点、Ollama 及任意中转站。
  - **DeepLX 接口**：支持自建或公开 DeepLX 地址及可选 Token。
  - **DeepL 官方 API**：自动按 Key 识别 Free / Pro 端点。
  - **内置「在线测试翻译」与「一键清空机翻缓存」**：改完 API 当场测试连通与耗时，不再盲猜。
- **全量官方 UI 词典（1,420+ 条）+ 可视化自定义词典**：
  - 完整覆盖首页、设备列表、设置、用量限额与倒计时、外观、权限、插件市场、新建运行、对话菜单、轮次活动（思考过程外壳）、审批弹窗与引导页。
  - 设置页内置**自定义词典编辑器**（每行一条 `原文=译文`，优先级最高），随时改译法或写成 `原文=原文` 保护专有名词不被机翻。
- **三层深度拦截 + 输入框防错位保护**：
  - 支持 `Resources`、`TextView`（译完自动原位刷新）与 `StaticLayout / BoringLayout` 排版层拦截，自动识别 `Editable` / 选区光标并放行输入框，避免输入英文时光标错位。

## 使用步骤

1. 下载并安装最新版 APK。
2. 打开 **LSPosed 管理器 → 模块 → 反重力汉化 (AgyZh)**，打开「启用模块」开关，确认作用域已勾选 **Antigravity**（`com.google.android.apps.antigravity`）。
3. 强行停止并重新打开 Antigravity 即可生效。
4. 如需调整开关、切换/自定义翻译 API 或添加个人词条，直接点桌面 **「反重力汉化」** 图标（或在 LSPosed 模块页点击设置入口）即可随时配置。

## 进阶兼容（可选）

模块同样向下兼容外部目录配置：

```text
/sdcard/Android/data/com.google.android.apps.antigravity/files/
```

- 可选放置外部 `zh_CN.json` 批量扩展词典（设置页自定义词典优先级最高）。
- 在设置页开启「收集未翻译文本」（或手动建空文件 `agy_zh_dump`）后，未命中的英文会记入同目录的 `untranslated.txt`。

## 注意事项

- 本模块仅做界面文本本地化显示，不修改任何账号状态或订阅逻辑。
- 仅在开启「自动实时机翻」时，才将未命中静态词典的英文长句发往你所选的翻译接口（可随时在设置页关闭或改用本地/私有 API）。
- 开源协议：MIT License。
