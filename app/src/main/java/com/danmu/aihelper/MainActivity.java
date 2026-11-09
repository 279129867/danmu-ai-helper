package com.danmu.aihelper;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.media.AudioManager;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.method.ScrollingMovementMethod;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements LogSink, TtsSpeaker.Listener {

    private Config cfg;
    private TtsSpeaker tts;
    private ReplyEngine engine;
    private final MockDanmuSource mock = new MockDanmuSource();
    private final SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss", Locale.CHINA);

    private EditText etBase, etKey, etModel, etPersona, etMaxChars, etGap, etSimGap, etDanmu;
    private CheckBox cbNick, cbMaxVol;
    private SeekBar sbRate;
    private TextView tvStatus, tvTts, tvLog, tvRate, tvAccHint;
    private ScrollView svLog;
    private Button btnSend, btnAuto;
    private boolean autoSim = false;
    private boolean staleModelCleared = false;
    private boolean warnedTts = false;
    private Runnable ttsTicker;
    private Runnable statusTicker;
    private KnowledgeBase kb;
    private TextView tvKbState;
    private Button btnImportKb;
    private RadioGroup rgMiss;
    private TextView tvPetState;
    private Button btnPet;
    private String pendingExport = "";
    private static final int REQ_KB = 1001;
    private static final int REQ_EXPORT = 1002;
    private static final int REQ_OVERLAY = 1003;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        bindViews();
        cfg = new Config(this);

        // 升级安装会保留旧配置，v1.0 预填的过期模型 ID 要清掉，否则一直报 404
        if (Diagnose.isStaleModel(cfg.model())) {
            cfg.clearModel();
            staleModelCleared = true;
        }

        tvLog.setMovementMethod(new ScrollingMovementMethod());

        tts = new TtsSpeaker(this);
        tts.setListener(this);
        startTtsTicker();

        engine = new ReplyEngine(cfg, tts, this);
        kb = new KnowledgeBase();
        kb.load(this);
        engine.setKnowledge(kb);
        DanmuAccessibilityService.setSink((user, text) -> engine.feed(user, text));
        DanmuAccessibilityService.setLogSink(this::log);

        PetOverlay pet = PetOverlay.get(this);
        engine.setStateSink(new ReplyEngine.StateSink() {
            @Override
            public void onRead(String user, String text) {
                pet.onRead(user, text);
            }

            @Override
            public void onSpeak(String text) {
                pet.onSpeak(text);
            }

            @Override
            public void onMiss(String text) {
                pet.onMiss(text);
            }
        });

        loadConfigToUi();
        wireButtons();
        log("版本 2.3 · 手机端 · 桌宠换成企鹅小人：读弹幕/说话/没命中都有动作");
        refreshKbState();
        if (staleModelCleared) {
            log("⚠ 检测到旧的过期模型ID（v1.0 预填的那个），已自动清空 → 请到方舟控制台复制新的填进第①栏");
        }
        log("提示：先填 API Key，点「开始播报」，再点「送入一条」或「自动模拟」试跑");
        Diagnose.run(this, cfg, line -> log(line));

    }

    private void bindViews() {
        etBase = findViewById(R.id.etBase);
        etKey = findViewById(R.id.etKey);
        etModel = findViewById(R.id.etModel);
        etPersona = findViewById(R.id.etPersona);
        etMaxChars = findViewById(R.id.etMaxChars);
        etGap = findViewById(R.id.etGap);
        etSimGap = findViewById(R.id.etSimGap);
        etDanmu = findViewById(R.id.etDanmu);
        cbNick = findViewById(R.id.cbNick);
        cbMaxVol = findViewById(R.id.cbMaxVol);
        sbRate = findViewById(R.id.sbRate);
        tvStatus = findViewById(R.id.tvStatus);
        tvTts = findViewById(R.id.tvTts);
        tvLog = findViewById(R.id.tvLog);
        tvRate = findViewById(R.id.tvRate);
        tvAccHint = findViewById(R.id.tvAccHint);
        svLog = findViewById(R.id.svLog);
        btnSend = findViewById(R.id.btnSend);
        btnAuto = findViewById(R.id.btnAuto);
        tvKbState = findViewById(R.id.tvKbState);
        btnImportKb = findViewById(R.id.btnImportKb);
        rgMiss = findViewById(R.id.rgMiss);
        tvPetState = findViewById(R.id.tvPetState);
        btnPet = (Button) findViewById(R.id.btnPet);
    }

    private void loadConfigToUi() {
        etBase.setText(cfg.baseUrl());
        etKey.setText(cfg.apiKey());
        etModel.setText(cfg.model());
        etPersona.setText(cfg.persona());
        etMaxChars.setText(String.valueOf(cfg.maxChars()));
        etGap.setText(String.valueOf(cfg.minGapSec()));
        etSimGap.setText(String.valueOf(cfg.simGapSec()));
        cbNick.setChecked(cfg.speakNick());
        cbMaxVol.setChecked(cfg.maxVolume());
        sbRate.setMax(30);
        int prog = Math.round(cfg.rate() * 10f);
        sbRate.setProgress(Math.max(5, Math.min(30, prog)));
        tvRate.setText("语速 " + rateFromSeek() + "x");
        int mode = cfg.missMode();
        rgMiss.check(mode == 1 ? R.id.rbMissSilent : (mode == 2 ? R.id.rbMissPhrase : R.id.rbMissAi));
    }

    private String missModeName(int mode) {
        if (mode == 1) {
            return "不回复，只记异常";
        }
        if (mode == 2) {
            return "念备用话术";
        }
        return "交给 AI";
    }

    private float rateFromSeek() {
        float r = sbRate.getProgress() / 10f;
        if (r < 0.5f) {
            r = 0.5f;
        }
        return r;
    }

    private int intOf(EditText et, int def) {
        try {
            String s = et.getText().toString().trim();
            return s.isEmpty() ? def : Integer.parseInt(s);
        } catch (Exception e) {
            return def;
        }
    }

    private void saveConfig() {
        cfg.save(
                etBase.getText().toString().trim(),
                etKey.getText().toString().trim(),
                etModel.getText().toString().trim(),
                etPersona.getText().toString().trim(),
                intOf(etMaxChars, 30),
                cbNick.isChecked(),
                cbMaxVol.isChecked(),
                intOf(etGap, 6),
                intOf(etSimGap, 4),
                rateFromSeek()
        );
        if (tts != null) {
            tts.setRate(rateFromSeek());
        }
        mock.setIntervalSec(intOf(etSimGap, 4));
        log("配置已保存");
    }

    private void wireButtons() {
        ((Button) findViewById(R.id.btnSave)).setOnClickListener(v -> {
            saveConfig();
            toast("已保存");
        });

        ((Button) findViewById(R.id.btnStart)).setOnClickListener(v -> startEngine());

        ((Button) findViewById(R.id.btnStop)).setOnClickListener(v -> {
            stopAll();
        });

        ((Button) findViewById(R.id.btnClear)).setOnClickListener(v -> tvLog.setText(""));

        findViewById(R.id.btnTestTts).setOnClickListener(v -> {
            saveConfig();
            if (!tts.isReady()) {
                toast("TTS 还没就绪：" + tts.failReason());
                return;
            }
            if (cbMaxVol.isChecked()) {
                raiseVolume();
            }
            tts.speak("大家好，我是直播间的AI助手，这条是试听，听到就说明外放正常。");
            log("试听已发送");
        });

        btnSend.setOnClickListener(v -> {
            String typed = etDanmu.getText().toString().trim();
            String text = typed.isEmpty() ? mock.randomText() : typed;
            String user = typed.isEmpty() ? mock.randomNick() : "测试观众";
            etDanmu.setText("");
            engine.feed(user, text);
        });

        btnAuto.setOnClickListener(v -> toggleAuto());

        btnImportKb.setOnClickListener(v -> pickKbFile());

        ((Button) findViewById(R.id.btnExportMiss)).setOnClickListener(v -> exportMiss());

        btnPet.setOnClickListener(v -> togglePet());

        rgMiss.setOnCheckedChangeListener((group, checkedId) -> {
            int mode = 0;
            if (checkedId == R.id.rbMissSilent) {
                mode = 1;
            } else if (checkedId == R.id.rbMissPhrase) {
                mode = 2;
            }
            cfg.setMissMode(mode);
            log("未命中处理已切换：" + missModeName(mode));
        });

        ((Button) findViewById(R.id.btnAccSetting)).setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                toast("在列表里找到「AI弹幕助手·读取弹幕」并打开");
            } catch (Exception e) {
                toast("打不开系统设置：" + e.getMessage());
            }
        });

        sbRate.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvRate.setText("语速 " + rateFromSeek() + "x");
                if (tts != null) {
                    tts.setRate(rateFromSeek());
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
    }

    private void startEngine() {
        saveConfig();
        if (TextUtils.isEmpty(cfg.apiKey())) {
            new AlertDialog.Builder(this)
                    .setTitle("还差一步")
                    .setMessage("API Key 是空的。去火山方舟控制台（或者任意 OpenAI 兼容服务）申请一个 Key 填进第①栏，再点开始。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        if (cfg.speakNick()) {
            log("播报会带上昵称，如「小鱼干说，……」");
        }
        if (TextUtils.isEmpty(cfg.model())) {
            new AlertDialog.Builder(this)
                    .setTitle("模型ID还没填")
                    .setMessage("去火山方舟控制台「开通管理」，点开你要用的模型，把详情页里的 Model ID 复制到第①栏。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        engine.start();
        if (cbMaxVol.isChecked()) {
            raiseVolume();
        }
        setStatus(true, "● 运行中 · 已播报 " + engine.handledCount() + " 条");
        startStatusTicker();
    }

    private void startStatusTicker() {
        stopStatusTicker();
        statusTicker = new Runnable() {
            @Override
            public void run() {
                if (engine == null || !engine.isRunning() || tvStatus == null) {
                    return;
                }
                tvStatus.setText("● 运行中 · 已播报 " + engine.handledCount() + " 条");
                tvStatus.setTextColor(Color.parseColor("#3DD68C"));
                tvStatus.postDelayed(this, 1000);
            }
        };
        tvStatus.postDelayed(statusTicker, 1000);
    }

    private void stopStatusTicker() {
        if (statusTicker != null && tvStatus != null) {
            tvStatus.removeCallbacks(statusTicker);
        }
        statusTicker = null;
    }

    private void stopAll() {
        engine.stop();
        if (autoSim) {
            toggleAuto();
        }
        if (tts != null) {
            tts.stopSpeaking();
        }
        setStatus(false, "● 已停止");
        stopStatusTicker();
    }

    private void toggleAuto() {
        if (autoSim) {
            mock.stop();
            autoSim = false;
            btnAuto.setText("自动模拟：关");
            log("自动模拟已关闭");
            return;
        }
        if (!engine.isRunning()) {
            toast("先点「开始播报」再开自动模拟");
            return;
        }
        mock.setIntervalSec(intOf(etSimGap, 4));
        mock.start((user, text) -> engine.feed(user, text));
        autoSim = true;
        btnAuto.setText("自动模拟：开");
        log("自动模拟已开启，每 " + intOf(etSimGap, 4) + " 秒一条");
    }

    private void raiseVolume() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                am.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0);
                log("媒体音量已拉到最大（" + max + "）");
            }
        } catch (Exception e) {
            log("调音量失败：" + e.getMessage());
        }
    }

    private void pickKbFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_KB);
        } catch (Exception e) {
            toast("打不开文件选择器：" + e.getMessage());
        }
    }

    private void togglePet() {
        PetOverlay pet = PetOverlay.get(this);
        if (pet.isShown()) {
            pet.hide();
            updatePetUi();
            log("桌宠已隐藏");
            return;
        }
        if (!PetOverlay.canShow(this)) {
            log("需要「显示在其他应用上层」权限，正在跳转设置…");
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:" + getPackageName()));
                startActivityForResult(i, REQ_OVERLAY);
            } catch (Exception e) {
                toast("请到系统设置里给本应用开「悬浮窗」权限");
            }
            return;
        }
        boolean ok = pet.show();
        updatePetUi();
        log(ok ? "✓ 桌宠已显示：拖到不挡报名按钮的角落，点一下缩成小球" : "✗ 桌宠显示失败，检查悬浮窗权限");
    }

    private void updatePetUi() {
        if (btnPet == null) {
            return;
        }
        boolean shown = PetOverlay.get(this).isShown();
        btnPet.setText(shown ? "隐藏桌宠" : "显示桌宠");
        tvPetState.setText(shown
                ? "● 已浮在屏幕上：拖动挪位，点一下缩成小球，再点展开"
                : "未开启：开启后直播间上方会浮一张小脸，表情告诉你它在干什么");
        tvPetState.setTextColor(Color.parseColor(shown ? "#3DD68C" : "#8A919F"));
    }

    private void exportMiss() {
        if (engine.missCount() == 0) {
            toast("还没有未命中的弹幕");
            return;
        }
        pendingExport = engine.missReport();
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("text/plain");
        String name = "未命中弹幕_" + new SimpleDateFormat("MMdd_HHmm", Locale.CHINA).format(new Date()) + ".txt";
        i.putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(i, REQ_EXPORT);
        } catch (Exception e) {
            log("✗ 打不开保存对话框：" + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OVERLAY) {
            // 从权限页回来，再试一次
            togglePet();
            return;
        }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        if (requestCode == REQ_EXPORT) {
            try {
                java.io.OutputStream out = getContentResolver().openOutputStream(data.getData());
                out.write(pendingExport.getBytes("UTF-8"));
                out.flush();
                out.close();
                log("✓ 已导出 " + engine.missCount() + " 条未命中弹幕");
                toast("已保存，拿去改库");
            } catch (Exception e) {
                log("✗ 导出失败：" + e.getMessage());
            }
            return;
        }
        if (requestCode != REQ_KB) {
            return;
        }
        try {
            java.io.InputStream in = getContentResolver().openInputStream(data.getData());
            KnowledgeBase.writeFrom(this, in);
            in.close();
        } catch (Exception e) {
            log("✗ 导入失败：" + e.getMessage());
            return;
        }
        boolean ok = kb.load(this);
        refreshKbState();
        if (ok) {
            log("✓ 知识库已导入：" + kb.size() + " 个关键词，命中就直接念原文");
        } else if (kb.error() != null && !kb.error().isEmpty()) {
            log("✗ 知识库读不出来：" + kb.error());
        } else {
            log("✗ 导入的文件是空的，格式应为「关键词|答案」，一行一条");
        }
    }

    private void refreshKbState() {
        if (tvKbState == null) {
            return;
        }
        if (kb == null || kb.size() == 0) {
            tvKbState.setText("未导入：所有弹幕都交给 AI");
            tvKbState.setTextColor(Color.parseColor("#8A919F"));
        } else {
            int miss = engine == null ? 0 : engine.missCount();
            tvKbState.setText("● 已加载 " + kb.size() + " 个关键词；未命中 " + miss + " 条");
            tvKbState.setTextColor(Color.parseColor("#3DD68C"));
        }
    }

    private void setStatus(boolean running, String text) {
        runOnUiThread(() -> {
            tvStatus.setText(text);
            tvStatus.setTextColor(Color.parseColor(running ? "#3DD68C" : "#FF6B6B"));
        });
    }

    @Override
    public void onTtsReady(boolean ok, String message) {
        runOnUiThread(() -> {
            stopTtsTicker();
            tvTts.setText(ok ? "✓ TTS 就绪" : "✗ TTS 异常");
            tvTts.setTextColor(Color.parseColor(ok ? "#3DD68C" : "#FF6B6B"));
            if (ok) {
                log("✓ TTS 就绪，引擎：" + tts.engineName() + " → 点「试听」马上验证能不能出声");
            } else {
                log("✗ " + message);
                if (!warnedTts && !isFinishing()) {
                    warnedTts = true;
                    new AlertDialog.Builder(this)
                            .setTitle("语音引擎没起来")
                            .setMessage(message + "\n\n去系统设置把「文字转语音(TTS)」的默认引擎切换一下，"
                                    + "没有引擎就先装「讯飞语记」或 Google 语音服务，再回到本页。")
                            .setPositiveButton("去系统设置", (d, w) -> openTtsSettings())
                            .setNegativeButton("知道了", null)
                            .show();
                }
            }
        });
    }

    private void openTtsSettings() {
        try {
            startActivity(new Intent("com.android.settings.TTS_SETTINGS"));
        } catch (Throwable e) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
                toast("请在设置里找到「文字转语音」并切换引擎");
            } catch (Throwable e2) {
                toast("打不开系统设置，请手动进入：设置 → 文字转语音");
            }
        }
    }

    private void startTtsTicker() {
        stopTtsTicker();
        ttsTicker = new Runnable() {
            @Override
            public void run() {
                if (tts == null || tts.isInitDone() || tvTts == null) {
                    return;
                }
                tvTts.setText("TTS 初始化中… " + tts.initElapsedSec() + "s / 最多 "
                        + tts.initTimeoutSec() + "s");
                tvTts.setTextColor(Color.parseColor("#8A919F"));
                tvTts.postDelayed(this, 1000);
            }
        };
        tvTts.postDelayed(ttsTicker, 800);
    }

    private void stopTtsTicker() {
        if (ttsTicker != null && tvTts != null) {
            tvTts.removeCallbacks(ttsTicker);
        }
        ttsTicker = null;
    }

    @Override
    public void log(String line) {
        runOnUiThread(() -> {
            String old = tvLog.getText().toString();
            StringBuilder sb = new StringBuilder(old);
            if (sb.length() == 0) {
                sb.append("[").append(fmt.format(new Date())).append("] ").append(line);
            } else {
                sb.append("\n[").append(fmt.format(new Date())).append("] ").append(line);
            }
            if (sb.length() > 14000) {
                int cut = sb.indexOf("\n", 4000);
                if (cut > 0) {
                    sb.delete(0, cut + 1);
                }
            }
            tvLog.setText(sb.toString());
            svLog.post(() -> svLog.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private boolean isAccessibilityOn() {
        try {
            AccessibilityManager am = (AccessibilityManager) getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null || !am.isEnabled()) {
                return false;
            }
            List<AccessibilityServiceInfo> list =
                    am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            for (AccessibilityServiceInfo info : list) {
                if (info.getResolveInfo() == null || info.getResolveInfo().serviceInfo == null) {
                    continue;
                }
                if (getPackageName().equals(info.getResolveInfo().serviceInfo.packageName)) {
                    return true;
                }
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean on = isAccessibilityOn();
        tvAccHint.setText(on
                ? "● 读屏已开启：切到抖音直播间后，界面上的「昵称：内容」会被抓进来"
                : "○ 未开启：v1 先用模拟弹幕，真实弹幕需要在这里开读屏");
        tvAccHint.setTextColor(Color.parseColor(on ? "#1E9E63" : "#8A919F"));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopTtsTicker();
        try {
            DanmuAccessibilityService.clearSink();
            if (autoSim) {
                mock.stop();
            }
            engine.stop();
            tts.shutdown();
        } catch (Throwable ignore) {
        }
    }
}
