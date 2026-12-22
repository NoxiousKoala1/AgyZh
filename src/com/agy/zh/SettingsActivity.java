package com.agy.zh;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 反重力汉化 (AgyZh) 原生设置界面：支持开关控制、多翻译 API 自定义、在线测试翻译、自定义词典与桌面图标显隐。
 */
public final class SettingsActivity extends Activity {
    private static final String TARGET_PKG = "com.google.android.apps.antigravity";
    private static final String GITHUB_URL = "https://github.com/liuzhaoyu0409-cell/AgyZh";
    private static final String LAUNCHER_ALIAS = "com.agy.zh.LauncherAlias";

    private static final String[] ENGINE_VALUES = {
            Prefs.ENGINE_GOOGLE,
            Prefs.ENGINE_OPENAI,
            Prefs.ENGINE_DEEPLX,
            Prefs.ENGINE_DEEPL
    };

    private static final String[] ENGINE_LABELS = {
            "Google 翻译（免费免 Key · 推荐）",
            "OpenAI 兼容接口（DeepSeek / Gemini / 硅基流动 / 中转）",
            "DeepLX 接口（自建 / 公共翻译服务）",
            "DeepL 官方 API（Free / Pro Key）"
    };

    private final ExecutorService testExecutor = Executors.newSingleThreadExecutor();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private SharedPreferences prefs;
    private boolean worldReadable = false;
    private Prefs.Config config;

    // 配色表（自动适配浅/深色模式）
    private boolean dark;
    private int cBg;
    private int cCard;
    private int cStroke;
    private int cTextPrimary;
    private int cTextSecondary;
    private int cAccent;
    private int cInputBg;
    private int cOkBg;
    private int cOkFg;
    private int cWarnBg;
    private int cWarnFg;

    // 控件引用
    private Switch swModuleEnabled;
    private Switch swLayoutHook;
    private Switch swViewHook;
    private Switch swAutoTranslate;
    private Switch swDump;
    private Switch swHideLauncher;

    private Spinner spEngine;
    private TextView tvEngineHint;
    private View rowApiUrl;
    private EditText etApiUrl;
    private View rowApiKey;
    private EditText etApiKey;
    private View rowApiModel;
    private EditText etApiModel;
    private View rowApiPrompt;
    private EditText etApiPrompt;
    private EditText etMinLength;

    private EditText etTestInput;
    private Button btnTest;
    private TextView tvTestResult;
    private EditText etCustomDict;

    private boolean apiKeyVisible = false;

    /** 供旧版 Xposed 自检 Hook 覆盖，LSPosed 下自动结合 MODE_WORLD_READABLE 精确判定。 */
    public static boolean isModuleActive() {
        return false;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        initPalette();
        configureSystemBars();

        boolean[] wr = new boolean[1];
        prefs = Prefs.openWritablePrefs(this, wr);
        worldReadable = wr[0];
        config = Prefs.fromSharedPreferences(prefs);

        setContentView(buildRootView());
        bindConfigToUi();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        testExecutor.shutdownNow();
    }

    private void initPalette() {
        int uiMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        dark = (uiMode == Configuration.UI_MODE_NIGHT_YES);
        if (dark) {
            cBg = 0xFF101318;
            cCard = 0xFF1B1F27;
            cStroke = 0xFF2B313D;
            cTextPrimary = 0xFFEDF1F7;
            cTextSecondary = 0xFF9AA4B2;
            cAccent = 0xFF669DF6;
            cInputBg = 0xFF13171E;
            cOkBg = 0xFF173424;
            cOkFg = 0xFF81C995;
            cWarnBg = 0xFF3A2814;
            cWarnFg = 0xFFFDD663;
        } else {
            cBg = 0xFFF3F6FA;
            cCard = 0xFFFFFFFF;
            cStroke = 0xFFE2E8F0;
            cTextPrimary = 0xFF1A1F29;
            cTextSecondary = 0xFF5F6B7A;
            cAccent = 0xFF1A73E8;
            cInputBg = 0xFFF7F9FC;
            cOkBg = 0xFFE6F4EA;
            cOkFg = 0xFF137333;
            cWarnBg = 0xFFFEF7E0;
            cWarnFg = 0xFFB06000;
        }
    }

    @SuppressWarnings("deprecation")
    private void configureSystemBars() {
        Window w = getWindow();
        w.setStatusBarColor(cBg);
        w.setNavigationBarColor(cBg);
        if (!dark && Build.VERSION.SDK_INT >= 26) {
            View decor = w.getDecorView();
            int flags = decor.getSystemUiVisibility();
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            decor.setSystemUiVisibility(flags);
        }
    }

    private View buildRootView() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(cBg);
        outer.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom, left, right;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets sys = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                top = sys.top;
                bottom = sys.bottom;
                left = sys.left;
                right = sys.right;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
                left = insets.getSystemWindowInsetLeft();
                right = insets.getSystemWindowInsetRight();
            }
            v.setPadding(left, top, right, bottom);
            return insets;
        });

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_ALWAYS);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        content.setPadding(pad, dp(12), pad, dp(24));

        // 1. 头部应用信息与 LSPosed 激活状态卡
        content.addView(buildHeaderCard());

        // 2. 核心汉化开关
        content.addView(buildSectionTitle("汉化开关"));
        LinearLayout swCard = createCard();
        swModuleEnabled = addSwitchRow(swCard, "启用反重力汉化", "总开关，关闭后恢复原版英文界面便于对比", true);
        addDivider(swCard);
        swLayoutHook = addSwitchRow(swCard, "排版层深度拦截", "覆盖服务端下发文本（如云端、用量卡片），已保护输入框防错位", true);
        addDivider(swCard);
        swViewHook = addSwitchRow(swCard, "控件层拦截", "覆盖标准 TextView 文本，自动跳过 EditText 输入框", true);
        addDivider(swCard);
        swAutoTranslate = addSwitchRow(swCard, "自动实时机翻", "自动翻译英文思考过程正文、插件市场简介与新版新增英文", true);
        addDivider(swCard);
        swDump = addSwitchRow(swCard, "收集未翻译文本", "将漏译英文写入 Antigravity 外部目录 untranslated.txt", false);
        content.addView(swCard);

        // 3. 翻译引擎与 API 自定义
        content.addView(buildSectionTitle("翻译引擎与自定义 API"));
        LinearLayout apiCard = createCard();

        TextView lblEng = makeFieldLabel("选择翻译源");
        apiCard.addView(lblEng);

        spEngine = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, ENGINE_LABELS);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spEngine.setAdapter(adapter);
        spEngine.setBackground(makeInputBg());
        spEngine.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.topMargin = dp(4);
        spEngine.setLayoutParams(spLp);
        apiCard.addView(spEngine);

        tvEngineHint = new TextView(this);
        tvEngineHint.setTextSize(12);
        tvEngineHint.setTextColor(cTextSecondary);
        tvEngineHint.setLineSpacing(dp(2), 1.0f);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintLp.topMargin = dp(6);
        tvEngineHint.setLayoutParams(hintLp);
        apiCard.addView(tvEngineHint);

        // API URL
        LinearLayout urlBox = makeFieldBox("API 地址（URL）");
        etApiUrl = makeEditText("", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 1);
        urlBox.addView(etApiUrl);
        rowApiUrl = urlBox;
        apiCard.addView(urlBox);

        // API Key（带显示/隐藏按钮）
        LinearLayout keyBox = makeFieldBox("API Key / Token");
        LinearLayout keyRow = new LinearLayout(this);
        keyRow.setOrientation(LinearLayout.HORIZONTAL);
        keyRow.setGravity(Gravity.CENTER_VERTICAL);
        etApiKey = makeEditText("填写你的 API Key（选填/必填视引擎而定）",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 1);
        LinearLayout.LayoutParams keyEtLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        etApiKey.setLayoutParams(keyEtLp);
        keyRow.addView(etApiKey);

        TextView btnToggleKey = new TextView(this);
        btnToggleKey.setText("显示");
        btnToggleKey.setTextSize(13);
        btnToggleKey.setTextColor(cAccent);
        btnToggleKey.setPadding(dp(12), dp(8), dp(6), dp(8));
        btnToggleKey.setOnClickListener(v -> {
            apiKeyVisible = !apiKeyVisible;
            int sel = etApiKey.getSelectionEnd();
            etApiKey.setInputType(apiKeyVisible
                    ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                    : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
            etApiKey.setSelection(Math.max(0, sel));
            btnToggleKey.setText(apiKeyVisible ? "隐藏" : "显示");
        });
        keyRow.addView(btnToggleKey);
        keyBox.addView(keyRow);
        rowApiKey = keyBox;
        apiCard.addView(keyBox);

        // Model（OpenAI 兼容模式）
        LinearLayout modelBox = makeFieldBox("模型名称（Model）");
        etApiModel = makeEditText("例如：gpt-4o-mini / deepseek-chat / gemini-2.5-flash",
                InputType.TYPE_CLASS_TEXT, 1);
        modelBox.addView(etApiModel);
        rowApiModel = modelBox;
        apiCard.addView(modelBox);

        // Prompt（OpenAI 兼容模式）
        LinearLayout promptBox = makeFieldBox("翻译提示词（System Prompt）");
        etApiPrompt = makeEditText("留空使用默认专业中文本地化提示词",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, 3);
        promptBox.addView(etApiPrompt);
        rowApiPrompt = promptBox;
        apiCard.addView(promptBox);

        // 触发机翻最短字符数
        LinearLayout minBox = makeFieldBox("触发实时机翻的最短英文字符数（默认 12）");
        etMinLength = makeEditText("12", InputType.TYPE_CLASS_NUMBER, 1);
        minBox.addView(etMinLength);
        apiCard.addView(minBox);

        addDivider(apiCard);

        // 在线测试翻译区
        TextView lblTest = makeFieldLabel("在线测试当前翻译接口");
        apiCard.addView(lblTest);
        etTestInput = makeEditText("输入一段英文测试当前翻译引擎",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, 2);
        etTestInput.setText("First I'll review the code for bugs, then pull the latest localization dictionary.");
        apiCard.addView(etTestInput);

        LinearLayout testBtnRow = new LinearLayout(this);
        testBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tbrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbrLp.topMargin = dp(10);
        testBtnRow.setLayoutParams(tbrLp);

        btnTest = makeActionButton("测试翻译", true);
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        b1Lp.rightMargin = dp(8);
        btnTest.setLayoutParams(b1Lp);
        btnTest.setOnClickListener(v -> runTranslateTest());
        testBtnRow.addView(btnTest);

        Button btnClearCache = makeActionButton("清空机翻缓存", false);
        LinearLayout.LayoutParams b2Lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        btnClearCache.setLayoutParams(b2Lp);
        btnClearCache.setOnClickListener(v -> clearCacheAction());
        testBtnRow.addView(btnClearCache);
        apiCard.addView(testBtnRow);

        tvTestResult = new TextView(this);
        tvTestResult.setTextSize(13);
        tvTestResult.setTextColor(cTextSecondary);
        tvTestResult.setVisibility(View.GONE);
        tvTestResult.setBackground(makeInputBg());
        tvTestResult.setPadding(dp(12), dp(10), dp(12), dp(10));
        tvTestResult.setTextIsSelectable(true);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = dp(10);
        tvTestResult.setLayoutParams(trLp);
        apiCard.addView(tvTestResult);

        content.addView(apiCard);

        spEngine.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (view instanceof TextView) {
                    ((TextView) view).setTextColor(cTextPrimary);
                }
                updateEngineFieldsVisibility(ENGINE_VALUES[position]);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        // 4. 自定义词典
        content.addView(buildSectionTitle("自定义词典（优先级最高）"));
        LinearLayout dictCard = createCard();
        TextView dictDesc = new TextView(this);
        dictDesc.setText("每行一条「原文=译文」（# 开头为注释）。可用于覆盖默认译法，或写成「原文=原文」防止某词被机翻。");
        dictDesc.setTextSize(12);
        dictDesc.setTextColor(cTextSecondary);
        dictDesc.setLineSpacing(dp(2), 1.0f);
        dictCard.addView(dictDesc);

        etCustomDict = makeEditText("# 示例：\n# Remote=远程\n# Google AI Pro=Google AI Pro",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, 5);
        etCustomDict.setTypeface(Typeface.MONOSPACE);
        etCustomDict.setTextSize(12.5f);
        LinearLayout.LayoutParams dictLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dictLp.topMargin = dp(8);
        etCustomDict.setLayoutParams(dictLp);
        dictCard.addView(etCustomDict);
        content.addView(dictCard);

        // 5. 其他设置与关于
        content.addView(buildSectionTitle("其他与关于"));
        LinearLayout miscCard = createCard();
        swHideLauncher = addSwitchRow(miscCard, "隐藏桌面图标", "隐藏后仍可在 LSPosed 管理器中点击本模块进入设置", false);
        swHideLauncher.setChecked(isLauncherHidden());
        swHideLauncher.setOnCheckedChangeListener((buttonView, isChecked) -> setLauncherHidden(isChecked));
        addDivider(miscCard);

        TextView aboutTv = new TextView(this);
        aboutTv.setText(
                "内置官方精校词典：1,423 条（覆盖全界面与用量倒计时）\n"
                + "实测机型：红米 K100 Pro Max / vivo X Fold5\n"
                + "开源项目：github.com/liuzhaoyu0409-cell/AgyZh\n"
                + "特别致谢：@NoxiousKoala1 提供图标设计与倒计时修复"
        );
        aboutTv.setTextSize(12.5f);
        aboutTv.setTextColor(cTextSecondary);
        aboutTv.setLineSpacing(dp(4), 1.0f);
        aboutTv.setPadding(0, dp(8), 0, dp(4));
        aboutTv.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_URL)));
            } catch (Throwable ignored) {}
        });
        miscCard.addView(aboutTv);
        content.addView(miscCard);

        scroll.addView(content);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        outer.addView(scroll, scrollLp);

        // 底部固定保存栏
        outer.addView(buildBottomBar());
        return outer;
    }

    private View buildHeaderCard() {
        LinearLayout card = createCard();
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);

        ImageView iv = new ImageView(this);
        try {
            iv.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
        } catch (Throwable ignored) {}
        LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(54), dp(54));
        ivLp.rightMargin = dp(14);
        iv.setLayoutParams(ivLp);
        card.addView(iv);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = new TextView(this);
        title.setText("反重力汉化 (AgyZh)  v" + Prefs.VERSION_NAME);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(cTextPrimary);
        info.addView(title);

        boolean active = worldReadable || isModuleActive();
        TextView badge = new TextView(this);
        badge.setText(active ? "● LSPosed 已激活 · 跨进程配置已就绪" : "● 未在 LSPosed 启用 · 仅本地预览");
        badge.setTextSize(12);
        badge.setTextColor(active ? cOkFg : cWarnFg);
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(active ? cOkBg : cWarnBg);
        bg.setCornerRadius(dp(99));
        badge.setBackground(bg);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = dp(6);
        badge.setLayoutParams(bLp);
        info.addView(badge);

        card.addView(info);
        return card;
    }

    private View buildBottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(cCard);
        bar.setPadding(dp(16), dp(10), dp(16), dp(12));
        bar.setElevation(dp(6));

        Button btnSave = makeActionButton("保存全部设置", true);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, dp(46), 1.4f);
        sLp.rightMargin = dp(10);
        btnSave.setLayoutParams(sLp);
        btnSave.setOnClickListener(v -> saveCurrentSettings(true));
        bar.addView(btnSave);

        Button btnOpenAgy = makeActionButton("打开反重力", false);
        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        btnOpenAgy.setLayoutParams(oLp);
        btnOpenAgy.setOnClickListener(v -> {
            saveCurrentSettings(false);
            Intent launch = getPackageManager().getLaunchIntentForPackage(TARGET_PKG);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(launch);
            } else {
                Toast.makeText(this, "未检测到 Google Antigravity 应用", Toast.LENGTH_SHORT).show();
            }
        });
        bar.addView(btnOpenAgy);

        return bar;
    }

    private void bindConfigToUi() {
        swModuleEnabled.setChecked(config.moduleEnabled);
        swLayoutHook.setChecked(config.layoutHook);
        swViewHook.setChecked(config.viewHook);
        swAutoTranslate.setChecked(config.autoTranslate);
        swDump.setChecked(config.dumpUntranslated);

        int idx = 0;
        for (int i = 0; i < ENGINE_VALUES.length; i++) {
            if (ENGINE_VALUES[i].equals(config.engine)) {
                idx = i;
                break;
            }
        }
        spEngine.setSelection(idx);
        etApiUrl.setText(config.apiUrl);
        etApiKey.setText(config.apiKey);
        etApiModel.setText(config.apiModel);
        etApiPrompt.setText(config.apiPrompt);
        etMinLength.setText(String.valueOf(config.minLength));
        etCustomDict.setText(config.customDict);
        updateEngineFieldsVisibility(ENGINE_VALUES[idx]);
    }

    private Prefs.Config collectConfigFromUi() {
        Prefs.Config c = new Prefs.Config();
        c.moduleEnabled = swModuleEnabled.isChecked();
        c.layoutHook = swLayoutHook.isChecked();
        c.viewHook = swViewHook.isChecked();
        c.autoTranslate = swAutoTranslate.isChecked();
        c.dumpUntranslated = swDump.isChecked();
        int pos = spEngine.getSelectedItemPosition();
        c.engine = (pos >= 0 && pos < ENGINE_VALUES.length) ? ENGINE_VALUES[pos] : Prefs.ENGINE_GOOGLE;
        c.apiUrl = etApiUrl.getText().toString().trim();
        c.apiKey = etApiKey.getText().toString().trim();
        c.apiModel = etApiModel.getText().toString().trim();
        if (c.apiModel.isEmpty()) c.apiModel = Prefs.DEFAULT_OPENAI_MODEL;
        c.apiPrompt = etApiPrompt.getText().toString().trim();
        if (c.apiPrompt.isEmpty()) c.apiPrompt = Prefs.DEFAULT_OPENAI_PROMPT;
        try {
            int ml = Integer.parseInt(etMinLength.getText().toString().trim());
            c.minLength = Math.max(4, Math.min(200, ml));
        } catch (Throwable ignored) {
            c.minLength = Prefs.DEFAULT_MIN_LENGTH;
        }
        c.customDict = etCustomDict.getText().toString();
        c.cacheVersion = config != null ? config.cacheVersion : 1L;
        return c;
    }

    private void updateEngineFieldsVisibility(String engine) {
        switch (engine) {
            case Prefs.ENGINE_OPENAI:
                tvEngineHint.setText("兼容任何 OpenAI 格式接口（如 DeepSeek、硅基流动、Gemini 兼容端点、Ollama 或中转站）。支持仅填 Base URL，会自动补全 /v1/chat/completions。");
                rowApiUrl.setVisibility(View.VISIBLE);
                etApiUrl.setHint("如 https://api.deepseek.com 或 https://api.openai.com/v1");
                rowApiKey.setVisibility(View.VISIBLE);
                etApiKey.setHint("sk-...");
                rowApiModel.setVisibility(View.VISIBLE);
                rowApiPrompt.setVisibility(View.VISIBLE);
                break;
            case Prefs.ENGINE_DEEPLX:
                tvEngineHint.setText("填入自建或公开的 DeepLX POST 接口地址（如 http://127.0.0.1:1188/translate），如服务端需要 Token 可填在下方。");
                rowApiUrl.setVisibility(View.VISIBLE);
                etApiUrl.setHint(Prefs.DEFAULT_DEEPLX_URL);
                rowApiKey.setVisibility(View.VISIBLE);
                etApiKey.setHint("可选：Bearer Token（无鉴权可留空）");
                rowApiModel.setVisibility(View.GONE);
                rowApiPrompt.setVisibility(View.GONE);
                break;
            case Prefs.ENGINE_DEEPL:
                tvEngineHint.setText("填写 DeepL 官方 Auth Key。末尾带 :fx 自动走免费版 api-free.deepl.com，否则走 Pro 端点；也可自填反代地址。");
                rowApiUrl.setVisibility(View.VISIBLE);
                etApiUrl.setHint("留空自动选官方端点（或填反代地址）");
                rowApiKey.setVisibility(View.VISIBLE);
                etApiKey.setHint("必填：DeepL Auth Key（例如 xxxx:fx）");
                rowApiModel.setVisibility(View.GONE);
                rowApiPrompt.setVisibility(View.GONE);
                break;
            case Prefs.ENGINE_GOOGLE:
            default:
                tvEngineHint.setText("开箱即用，免费免 Key、不绑定账号。API 地址留空即走 Google 官方接口，也可填写自建反代域名。");
                rowApiUrl.setVisibility(View.VISIBLE);
                etApiUrl.setHint("留空使用默认：translate.googleapis.com");
                rowApiKey.setVisibility(View.GONE);
                rowApiModel.setVisibility(View.GONE);
                rowApiPrompt.setVisibility(View.GONE);
                break;
        }
    }

    private void saveCurrentSettings(boolean showToast) {
        config = collectConfigFromUi();
        Prefs.saveToSharedPreferences(prefs, config);
        if (showToast) {
            String msg = worldReadable
                    ? "已保存！切回或重启 Antigravity 立即生效"
                    : "已保存到本地（请先在 LSPosed 中启用模块后重启生效）";
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        }
    }

    private void clearCacheAction() {
        config = collectConfigFromUi();
        config.cacheVersion = System.currentTimeMillis();
        Prefs.saveToSharedPreferences(prefs, config);
        Toast.makeText(this, "已标记清空机翻缓存，切回或重启 Antigravity 自动重置", Toast.LENGTH_LONG).show();
    }

    private void runTranslateTest() {
        String sample = etTestInput.getText().toString().trim();
        if (sample.isEmpty()) {
            Toast.makeText(this, "请先输入测试英文", Toast.LENGTH_SHORT).show();
            return;
        }
        Prefs.Config snap = collectConfigFromUi();
        btnTest.setEnabled(false);
        btnTest.setText("测试中...");
        tvTestResult.setVisibility(View.VISIBLE);
        tvTestResult.setTextColor(cTextSecondary);
        tvTestResult.setText("正在请求：" + AutoTranslator.resolveEndpointPreview(snap) + " ...");

        testExecutor.execute(() -> {
            AutoTranslator.TestResult res = AutoTranslator.translateSyncForTest(sample, snap);
            uiHandler.post(() -> {
                btnTest.setEnabled(true);
                btnTest.setText("测试翻译");
                if (res.ok) {
                    tvTestResult.setTextColor(cOkFg);
                    tvTestResult.setText("翻译成功（" + res.elapsedMs + " ms）：\n" + res.translated);
                } else {
                    tvTestResult.setTextColor(cWarnFg);
                    tvTestResult.setText("测试失败（" + res.elapsedMs + " ms）：\n" + res.error
                            + "\n请求地址：" + res.endpoint);
                }
            });
        });
    }

    private boolean isLauncherHidden() {
        try {
            int state = getPackageManager().getComponentEnabledSetting(
                    new ComponentName(this, LAUNCHER_ALIAS));
            return state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void setLauncherHidden(boolean hidden) {
        try {
            getPackageManager().setComponentEnabledSetting(
                    new ComponentName(this, LAUNCHER_ALIAS),
                    hidden ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                           : PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP);
            Toast.makeText(this,
                    hidden ? "已隐藏桌面图标，可从 LSPosed 管理器进入设置" : "已恢复桌面图标显示",
                    Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "切换图标状态失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // ==================== UI 工具方法 ====================

    private TextView buildSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(cAccent);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(18);
        lp.bottomMargin = dp(8);
        lp.leftMargin = dp(4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private LinearLayout createCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cCard);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), cStroke);
        card.setBackground(bg);
        int p = dp(14);
        card.setPadding(p, p, p, p);
        return card;
    }

    private Switch addSwitchRow(LinearLayout parent, String title, String subtitle, boolean defVal) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.rightMargin = dp(12);
        texts.setLayoutParams(tLp);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextSize(15);
        tvTitle.setTextColor(cTextPrimary);
        texts.addView(tvTitle);

        TextView tvSub = new TextView(this);
        tvSub.setText(subtitle);
        tvSub.setTextSize(12);
        tvSub.setTextColor(cTextSecondary);
        tvSub.setPadding(0, dp(2), 0, 0);
        texts.addView(tvSub);

        Switch sw = new Switch(this);
        sw.setChecked(defVal);

        row.addView(texts);
        row.addView(sw);
        row.setOnClickListener(v -> sw.toggle());
        parent.addView(row);
        return sw;
    }

    private void addDivider(LinearLayout parent) {
        View div = new View(this);
        div.setBackgroundColor(cStroke);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(6);
        div.setLayoutParams(lp);
        parent.addView(div);
    }

    private TextView makeFieldLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(cTextPrimary);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private LinearLayout makeFieldBox(String label) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        box.setLayoutParams(lp);
        box.addView(makeFieldLabel(label));
        return box;
    }

    private EditText makeEditText(String hint, int inputType, int lines) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(cTextSecondary);
        et.setTextColor(cTextPrimary);
        et.setTextSize(13.5f);
        et.setInputType(inputType);
        et.setBackground(makeInputBg());
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        if (lines > 1) {
            et.setMinLines(lines);
            et.setMaxLines(lines + 3);
            et.setGravity(Gravity.TOP | Gravity.START);
        } else {
            et.setSingleLine(true);
        }
        return et;
    }

    private GradientDrawable makeInputBg() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cInputBg);
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), cStroke);
        return bg;
    }

    private Button makeActionButton(String text, boolean primary) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextSize(14);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        if (primary) {
            bg.setColor(cAccent);
            btn.setTextColor(Color.WHITE);
        } else {
            bg.setColor(cInputBg);
            bg.setStroke(dp(1), cStroke);
            btn.setTextColor(cTextPrimary);
        }
        btn.setBackground(bg);
        btn.setStateListAnimator(null);
        return btn;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
