package com.danmu.aihelper;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 实验性：用无障碍读屏把抖音直播间界面上的弹幕文字捞出来。
 * 注意：它是"读界面文字"，不是官方数据接口，抖音改版/换布局可能就失效，
 * 也可能把昵称、进场提示混进来 —— 所以只当 v1.1 的试验田，主力仍走模拟源。
 */
public class DanmuAccessibilityService extends AccessibilityService {

    private static final String[] DOUYIN_PKGS = {
            "com.ss.android.ugc.aweme",
            "com.ss.android.ugc.aweme.lite"
    };

    private static final String[] NOISE = {
            "进入直播间", "离开了直播间", "来了", "点赞", "关注了主播",
            "送出了", "分享了直播间", "正在直播", "直播已结束", "小时榜", "在线人数", "说点什么"
    };

    private static volatile DanmuSource.Callback sink;
    private static volatile LogSink logSink;

    // 诊断用：抓不到弹幕时要能看出"到底看到了什么"，否则等于瞎子
    private static int evCount;
    private static int txtCount;
    private static int passCount;
    private static int dumpCount;
    private static long lastSummaryAt;
    private long lastScanAt;
    private final HashSet<String> dumped = new HashSet<>();
    private String pendingUser;
    private long pendingUserAt;

    private final LinkedHashMap<String, Long> seen = new LinkedHashMap<String, Long>(256, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > 300;
        }
    };

    public static void setSink(DanmuSource.Callback cb) {
        sink = cb;
    }

    public static void clearSink() {
        sink = null;
    }

    public static void setLogSink(LogSink s) {
        logSink = s;
    }

    public static void clearLogSink() {
        logSink = null;
    }

    private static void dbg(String line) {
        LogSink l = logSink;
        if (l != null) {
            l.log(line);
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        dbg("读屏服务已连接，开始监听抖音界面");
    }

    @Override
    public void onDestroy() {
        dbg("读屏服务已断开");
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) {
            return;
        }
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) {
            return;
        }
        String pkg = pkgCs.toString();
        boolean fromDouyin = false;
        for (String p : DOUYIN_PKGS) {
            if (pkg.startsWith(p)) {
                fromDouyin = true;
                break;
            }
        }
        if (!fromDouyin) {
            return;
        }
        List<CharSequence> texts = event.getText();
        evCount++;
        if (texts != null && !texts.isEmpty()) {
            txtCount += texts.size();
            for (CharSequence cs : texts) {
                if (cs == null) {
                    continue;
                }
                handleText(cs.toString().trim());
            }
        }
        // 关键：抖音的弹幕不在 event.getText() 里，必须遍历控件树才拿得到
        scanTree();
        maybeSummary();
    }

    private void scanTree() {
        long now = System.currentTimeMillis();
        if (now - lastScanAt < 800L) {
            return;
        }
        lastScanAt = now;
        AccessibilityNodeInfo root;
        try {
            root = getRootInActiveWindow();
        } catch (Exception e) {
            return;
        }
        if (root == null) {
            return;
        }
        ArrayList<String> texts = new ArrayList<>();
        walk(root, 0, texts);
        for (String s : texts) {
            if (dumpCount < 24 && dumped.add(s)) {
                dumpCount++;
                dbg("读屏节点「" + (s.length() > 50 ? s.substring(0, 50) + "…" : s) + "」");
            }
            handleText(s);
        }
        if (dumped.size() > 300) {
            dumped.clear();
        }
    }

    private void walk(AccessibilityNodeInfo n, int depth, List<String> out) {
        if (n == null || depth > 30 || out.size() > 200) {
            return;
        }
        CharSequence t = null;
        try {
            t = n.getText();
        } catch (Exception ignored) {
        }
        if (t != null) {
            String s = t.toString().trim();
            if (s.length() >= 2 && s.length() <= 80) {
                out.add(s);
            }
        }
        int childCount = 0;
        try {
            childCount = n.getChildCount();
        } catch (Exception ignored) {
        }
        for (int i = 0; i < childCount; i++) {
            try {
                walk(n.getChild(i), depth + 1, out);
            } catch (Exception ignored) {
            }
        }
    }

    private void maybeSummary() {
        long now = System.currentTimeMillis();
        if (now - lastSummaryAt < 2000L) {
            return;
        }
        lastSummaryAt = now;
        dbg("读屏统计：事件 " + evCount + " / 文本 " + txtCount + " / 命中弹幕 " + passCount);
    }

    private void handleText(String raw) {
        if (raw.isEmpty() || raw.length() < 2 || raw.length() > 60) {
            return;
        }
        for (String n : NOISE) {
            if (raw.contains(n)) {
                return;
            }
        }
        if (raw.matches("^[0-9.万+\\s]*$")) {
            return;
        }

        // 抖音有时把「昵称：」和「内容」拆成两个节点，这里做一次配对
        if (raw.endsWith("：") || raw.endsWith(":")) {
            String u = raw.substring(0, raw.length() - 1).trim();
            if (u.length() >= 1 && u.length() <= 20) {
                pendingUser = u;
                pendingUserAt = System.currentTimeMillis();
            }
            return;
        }

        String user;
        String text;
        int idx = raw.indexOf('：');
        if (idx <= 0) {
            idx = raw.indexOf(':');
        }
        if (idx > 0 && idx < 20 && raw.length() > idx + 1) {
            user = raw.substring(0, idx).trim();
            text = raw.substring(idx + 1).trim();
        } else if (pendingUser != null
                && System.currentTimeMillis() - pendingUserAt < 3000L) {
            user = pendingUser;
            text = raw;
        } else {
            return; // 没有「昵称：内容」结构的多半是别的元素（按钮、提示语）
        }
        pendingUser = null;
        if (user.isEmpty()) {
            user = "观众";
        }
        if (text.length() < 2) {
            return;
        }

        long now = System.currentTimeMillis();
        synchronized (seen) {
            Long last = seen.get(raw);
            if (last != null && now - last < 60000L) {
                return;
            }
            seen.put(raw, now);
        }

        DanmuSource.Callback cb = sink;
        if (cb != null) {
            passCount++;
            cb.onDanmu(user, text);
        }
    }

    @Override
    public void onInterrupt() {
    }
}
