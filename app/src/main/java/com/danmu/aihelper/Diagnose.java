package com.danmu.aihelper;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioManager;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityManager;
import android.accessibilityservice.AccessibilityServiceInfo;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.util.List;

/**
 * 一键体检：把「配置对不对、语音引擎有没有、网通不通、读屏开没开」逐项写进日志。
 * 目的是让用户不用自己判断哪里坏了——出现 ✗ 的那一行就是卡点。
 * 全部在子线程跑，网络检查最多等 5 秒。
 */
public class Diagnose {

    public interface Sink {
        void log(String s);
    }

    /** v1.0 时期预填、现已过期的模型 ID，读到就提示换掉 */
    private static final String[] STALE_MODELS = {
            "doubao-seed-1-6-flash-250615",
            "doubao-seed-1-6-250615"
    };

    public static boolean isStaleModel(String m) {
        if (m == null) {
            return false;
        }
        String t = m.trim();
        for (String s : STALE_MODELS) {
            if (s.equalsIgnoreCase(t)) {
                return true;
            }
        }
        return false;
    }

    public static void run(final Context ctx, final Config cfg, final Sink sink) {
        final Context app = ctx.getApplicationContext();
        Thread th = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    sink.log("—— 体检开始，下面 6 项里出现 ✗ 的就是当前卡点 ——");
                    checkKey(cfg, sink);
                    checkModel(cfg, sink);
                    checkTtsEngine(app, sink);
                    checkNet(cfg, sink);
                    checkAcc(app, sink);
                    checkVolume(app, sink);
                    sink.log("—— 体检结束 ——");
                } catch (Throwable t) {
                    sink.log("体检出错：" + t);
                }
            }
        }, "diagnose");
        th.setDaemon(true);
        th.start();
    }

    // ① API Key
    private static void checkKey(Config cfg, Sink sink) {
        String k = cfg.apiKey();
        if (TextUtils.isEmpty(k)) {
            sink.log("① API Key：空 ✗  去方舟控制台「API Key 管理」新建一个，复制完整串填进第①栏");
            return;
        }
        sink.log("① API Key：已填 ✓（" + mask(k) + "，共 " + k.length() + " 位）");
        if (k.length() < 20) {
            sink.log("   注意：只有 " + k.length() + " 位，可能没复制全（方舟的 Key 一般更长）");
        }
        if (k.contains(" ") || k.contains("…") || k.contains("***")) {
            sink.log("   注意：里面带空格或星号，像是复制了打码后的内容，会是 401");
        }
    }

    // ② Model ID
    private static void checkModel(Config cfg, Sink sink) {
        String m = cfg.model();
        if (TextUtils.isEmpty(m)) {
            sink.log("② 模型ID：空 ✗  去方舟控制台「开通管理」点模型名进详情页，复制 Model ID 填进第①栏");
            return;
        }
        if (isStaleModel(m)) {
            sink.log("② 模型ID：" + m + " ⚠ 这是我早期预填的旧版，现在已失效，请换掉");
            return;
        }
        sink.log("② 模型ID：已填 ✓（" + m + "）");
        if (m.startsWith("ep-")) {
            sink.log("   这是推理接入点 ID，格式看着正常");
        }
    }

    // ③ 系统语音引擎
    private static void checkTtsEngine(Context ctx, Sink sink) {
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent i = new Intent("android.intent.action.TTS_SERVICE");
            List<ResolveInfo> list = pm.queryIntentServices(i, 0);
            if (list == null || list.isEmpty()) {
                sink.log("③ 语音引擎：一个都没查到 ✗  手机可能没装语音引擎；"
                        + "去「设置 → 文字转语音(TTS)」看一眼，没有的话装「讯飞语记」或 Google 语音服务");
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (ResolveInfo ri : list) {
                if (ri != null && ri.serviceInfo != null) {
                    if (sb.length() > 0) {
                        sb.append("、");
                    }
                    sb.append(ri.serviceInfo.packageName);
                }
            }
            sink.log("③ 语音引擎：找到 " + list.size() + " 个 ✓（" + sb + "）");
        } catch (Throwable t) {
            sink.log("③ 语音引擎：查询失败（" + t + "）");
        }
    }

    // ④ 网络
    private static void checkNet(Config cfg, Sink sink) {
        String base = cfg.baseUrl();
        String host = null;
        int port = 443;
        try {
            URI u = new URI(base);
            host = u.getHost();
            if (u.getScheme() != null && u.getScheme().equalsIgnoreCase("http")) {
                port = 80;
            }
            if (u.getPort() > 0) {
                port = u.getPort();
            }
        } catch (Throwable ignore) {
        }
        if (host == null || host.isEmpty()) {
            sink.log("④ 网络：API 地址解析不出域名 ✗（" + base + "）");
            return;
        }
        Socket s = new Socket();
        long t0 = System.currentTimeMillis();
        try {
            s.connect(new InetSocketAddress(host, port), 5000);
            sink.log("④ 网络：能连上 " + host + ":" + port + " ✓（"
                    + (System.currentTimeMillis() - t0) + "ms）");
        } catch (Throwable t) {
            sink.log("④ 网络：连不上 " + host + ":" + port + " ✗（" + t.getMessage()
                    + "）  检查手机网络、WiFi 是否需要认证、有没有开代理/VPN");
        } finally {
            try {
                s.close();
            } catch (Throwable ignore) {
            }
        }
    }

    // ⑤ 读屏（无障碍）
    private static void checkAcc(Context ctx, Sink sink) {
        boolean on = false;
        try {
            AccessibilityManager am =
                    (AccessibilityManager) ctx.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am != null && am.isEnabled()) {
                List<AccessibilityServiceInfo> list =
                        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
                if (list != null) {
                    for (AccessibilityServiceInfo info : list) {
                        if (info == null || info.getResolveInfo() == null
                                || info.getResolveInfo().serviceInfo == null) {
                            continue;
                        }
                        if (ctx.getPackageName().equals(info.getResolveInfo().serviceInfo.packageName)) {
                            on = true;
                            break;
                        }
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        if (on) {
            sink.log("⑤ 读弹幕（无障碍）：已开启 ✓  切到抖音直播间后会自动抓「昵称：内容」");
        } else {
            sink.log("⑤ 读弹幕（无障碍）：未开启 ○  先用模拟弹幕没问题，要读真实弹幕就去开一下");
        }
    }

    // ⑥ 音量
    private static void checkVolume(Context ctx, Sink sink) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return;
            }
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int pct = max > 0 ? (cur * 100 / max) : 0;
            if (pct >= 60) {
                sink.log("⑥ 媒体音量：" + pct + "% ✓（" + cur + "/" + max + "）");
            } else {
                sink.log("⑥ 媒体音量：" + pct + "% ⚠ 偏低（" + cur + "/" + max
                        + "）  外放被抖音麦克风拾取需要够响，建议 60%~80%");
            }
        } catch (Throwable ignore) {
        }
    }

    private static String mask(String k) {
        if (k == null || k.length() < 12) {
            return "***";
        }
        return k.substring(0, 6) + "……" + k.substring(k.length() - 4);
    }
}
