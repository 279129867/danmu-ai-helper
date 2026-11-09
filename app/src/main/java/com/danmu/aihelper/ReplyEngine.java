package com.danmu.aihelper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 核心流水线：弹幕进队列 → 单线程按最小间隔取 → 调 AI → TTS 播报。
 * 队列只留最新 4 条，弹幕刷屏时自动丢旧的，保证说的永远是最新话题。
 */
public class ReplyEngine {

    private static final int QUEUE_CAP = 4;
    private static final long DEDUPE_WINDOW_MS = 30000L;

    private final Config cfg;
    private final LlmClient llm = new LlmClient();
    private final TtsSpeaker tts;
    private final LogSink log;
    private volatile KnowledgeBase kb;

    private final LinkedBlockingQueue<DanmuItem> queue = new LinkedBlockingQueue<>(QUEUE_CAP);
    /** 没命中本地库的弹幕，直播后照这份补库 */
    private final ArrayList<String> misses = new ArrayList<>();
    /** 与 misses 一一对应：AI 当时的回答，空串表示没答 */
    private final ArrayList<String> missAnswers = new ArrayList<>();
    private static final int MISS_CAP = 300;
    private final LinkedHashMap<String, Long> seen = new LinkedHashMap<String, Long>(128, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > 300;
        }
    };

    private volatile boolean running = false;
    private volatile long lastSpeakAt = 0L;
    private volatile int handledCount = 0;
    private Thread worker;

    public ReplyEngine(Config cfg, TtsSpeaker tts, LogSink log) {
        this.cfg = cfg;
        this.tts = tts;
        this.log = log;
    }

    public boolean isRunning() {
        return running;
    }

    public void setKnowledge(KnowledgeBase k) {
        this.kb = k;
    }

    /** 桌宠用：把引擎的三个动作（读到/说出口/没命中）报给悬浮层 */
    public interface StateSink {
        void onRead(String user, String text);

        void onSpeak(String text);

        void onMiss(String text);
    }

    private StateSink stateSink;

    public void setStateSink(StateSink s) {
        this.stateSink = s;
    }

    private int recordMiss(String user, String text) {
        synchronized (misses) {
            for (int i = 0; i < misses.size(); i++) {
                if (misses.get(i).contains("： " + text) && misses.get(i).startsWith("[")) {
                    return -1;
                }
            }
            if (misses.size() >= MISS_CAP) {
                misses.remove(0);
                missAnswers.remove(0);
            }
            String hm = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)
                    .format(new java.util.Date());
            misses.add("[" + hm + "] " + user + "： " + text);
            missAnswers.add("");
            return misses.size() - 1;
        }
    }

    /** 把 AI 当时的回答挂到对应那条记录上，导出时成对列出来 */
    private void attachAnswer(int idx, String answer) {
        if (idx < 0) {
            return;
        }
        synchronized (misses) {
            if (idx < missAnswers.size()) {
                missAnswers.set(idx, answer);
            }
        }
    }

    /** 导出用：没命中本地库的弹幕清单 + AI 当时答了什么 */
    public String missReport() {
        StringBuilder sb = new StringBuilder();
        int n;
        synchronized (misses) {
            n = misses.size();
            sb.append("# AI弹幕助手 · 未命中本地库清单（含 AI 当时的回答）\n");
            sb.append("# 共 ").append(n).append(" 条。补库格式：关键词|答案（一行一条）\n");
            sb.append("# 看哪条 AI 答得还行 → 直接把它改成固定答案进库；答错或答歪 → 就不要放进库\n\n");
            for (int i = 0; i < n; i++) {
                sb.append(misses.get(i));
                String a = missAnswers.get(i);
                if (!a.isEmpty()) {
                    sb.append("  →  AI：").append(a);
                }
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    public int missCount() {
        synchronized (misses) {
            return misses.size();
        }
    }

    public void clearMisses() {
        synchronized (misses) {
            misses.clear();
            missAnswers.clear();
        }
    }

    public int handledCount() {
        return handledCount;
    }

    public void start() {
        if (running) {
            log.log("引擎已经在跑了");
            return;
        }
        queue.clear();
        running = true;
        worker = new Thread(this::loop, "reply-worker");
        worker.setDaemon(true);
        worker.start();
        log.log("▶ 引擎启动：最小间隔 " + cfg.minGapSec() + "s，回复上限 " + cfg.maxChars() + " 字");
    }

    public void stop() {
        running = false;
        queue.clear();
        Thread w = worker;
        if (w != null) {
            w.interrupt();
        }
        worker = null;
        log.log("■ 引擎已停止，本次共播报 " + handledCount + " 条");
    }

    /** 外部把一个弹幕推进来（模拟源、无障碍源、手动输入都走这里） */
    public void feed(String user, String text) {
        if (text == null) {
            return;
        }
        String t = text.trim();
        if (t.isEmpty()) {
            return;
        }
        String u = cleanNick(user);
        if (!running) {
            log.log("（引擎未启动，已忽略）" + u + "：" + t);
            return;
        }
        String key = u + "|" + t;
        long now = System.currentTimeMillis();
        synchronized (seen) {
            Long last = seen.get(key);
            if (last != null && now - last < DEDUPE_WINDOW_MS) {
                return;
            }
            seen.put(key, now);
        }
        log.log("[弹幕] " + u + "：" + t);
        if (queue.size() >= QUEUE_CAP) {
            queue.poll();
        }
        queue.offer(new DanmuItem(u, t, now));
    }

    private void loop() {
        while (running) {
            DanmuItem item;
            try {
                item = queue.poll(400, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                break;
            }
            if (item == null) {
                continue;
            }

            long gapMs = Math.max(0, cfg.minGapSec()) * 1000L;
            long wait = lastSpeakAt + gapMs - System.currentTimeMillis();
            if (wait > 0) {
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException e) {
                    break;
                }
            }
            if (!running) {
                break;
            }

            if (stateSink != null) {
                stateSink.onRead(item.user, item.text);
            }

            // 先查本地库：命中 1 条直接念原文；命中多条才让模型在约束下连成一句
            KnowledgeBase k = kb;
            java.util.List<String> frags = (k == null)
                    ? java.util.Collections.<String>emptyList() : k.matchFragments(item.text);
            if (!frags.isEmpty()) {
                String answer = frags.get(0);
                String tag = "📚 本地库直答：";
                if (frags.size() >= 2) {
                    String fused = null;
                    try {
                        fused = llm.fuse(cfg, frags);
                    } catch (Exception ex) {
                        log.log("（合并失败，改用拼接）" + ex.getMessage());
                    }
                    String cleaned = sanitize(fused);
                    if (!cleaned.isEmpty() && cleaned.length() <= 45 && numbersKept(cleaned, frags)) {
                        answer = cleaned;
                        tag = "📚 本地库合并：";
                    } else {
                        answer = joinFragments(frags);
                        tag = "📚 本地库拼接：";
                    }
                }
                String spoken = cfg.speakNick() ? (item.user + "说，" + answer) : answer;
                if (stateSink != null) {
                    stateSink.onSpeak(answer);
                }
                boolean ok = tts.isReady() && tts.speak(spoken);
                if (!ok) {
                    log.log("✗ 送进 TTS 失败：" + spoken);
                }
                lastSpeakAt = System.currentTimeMillis();
                handledCount++;
                log.log(tag + spoken);
                continue;
            }

            // 没命中库：一律记进异常清单（直播后照着补库），再按所选模式处理
            int missIdx = recordMiss(item.user, item.text);
            log.log("❓未命中：" + item.user + "：" + item.text);
            int mode = cfg.missMode();
            if (mode == 1) {
                // 精准模式：不说话，只记录。硬信息出错一次就是事故，宁可不答
                if (stateSink != null) {
                    stateSink.onMiss(item.text);
                }
                continue;
            }
            if (mode == 2) {
                String phrase = cfg.missPhrase();
                String spoken = cfg.speakNick() ? (item.user + "说，" + phrase) : phrase;
                if (stateSink != null) {
                    stateSink.onSpeak(phrase);
                }
                boolean ok = tts.isReady() && tts.speak(spoken);
                if (!ok) {
                    log.log("✗ 送进 TTS 失败：" + spoken);
                }
                lastSpeakAt = System.currentTimeMillis();
                handledCount++;
                log.log("💬 备用话术：" + spoken);
                continue;
            }

            String reply;
            try {
                reply = llm.reply(cfg, item.user, item.text);
            } catch (Exception ex) {
                attachAnswer(missIdx, "（AI 没答上：调用失败）");
                log.log("✗ AI 调用失败：" + ex.getMessage());
                continue;
            }

            String clean = sanitize(reply);
            int limit = Math.max(10, cfg.maxChars());
            if (clean.length() > limit) {
                clean = clean.substring(0, limit);
            }
            if (clean.isEmpty()) {
                attachAnswer(missIdx, "（AI 没答上：返回空）");
                continue;
            }
            attachAnswer(missIdx, clean);
            log.log("🤖 AI 补答：" + clean);
            String spoken = cfg.speakNick() ? (item.user + "说，" + clean) : clean;
            if (stateSink != null) {
                stateSink.onSpeak(clean);
            }
            if (tts.isReady()) {
                boolean ok = tts.speak(spoken);
                if (!ok) {
                    log.log("✗ 送进 TTS 失败：" + spoken);
                }
            } else {
                log.log("✗ TTS 未就绪，只出文字：" + spoken);
            }
            lastSpeakAt = System.currentTimeMillis();
            handledCount++;
            log.log("🔊 播报：" + spoken);
        }
    }

    /** 片段里的数字必须原样出现在合并结果里；少一个就说明模型动了事实，直接退回拼接 */
    private static boolean numbersKept(String out, java.util.List<String> frags) {
        java.util.regex.Pattern p = java.util.regex.Pattern.compile("[0-9]+(?:\\.[0-9]+)?");
        for (String f : frags) {
            java.util.regex.Matcher m = p.matcher(f);
            while (m.find()) {
                if (!out.contains(m.group())) {
                    return false;
                }
            }
        }
        return true;
    }

    /** 模型没按时退化成机械拼接，难听但事实不改 */
    private static String joinFragments(java.util.List<String> frags) {
        StringBuilder sb = new StringBuilder();
        for (String f : frags) {
            String s = f.trim();
            while (s.length() > 1) {
                char c = s.charAt(s.length() - 1);
                if (c == '。' || c == '，' || c == '！' || c == '？' || c == '.' || c == ',') {
                    s = s.substring(0, s.length() - 1);
                } else {
                    break;
                }
            }
            if (s.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("，");
            }
            sb.append(s);
        }
        String joined = sb.toString();
        return joined.length() > 45 ? frags.get(0) : joined;
    }

    /** 抖音昵称常带等级图标/星号（节点里变成 *、·），念出来会很怪，先洗一遍 */
    static String cleanNick(String raw) {
        if (raw == null) {
            return "观众";
        }
        String s = raw.trim();
        s = s.replaceAll("^[等级LvＬｖ]{1,2}\\.?\\d{1,3}", "");
        s = s.replace("*", "").replace("·", "").replace("•", "").replace("▪", "").trim();
        if (s.isEmpty()) {
            return "观众";
        }
        return s;
    }

    /** 去掉模型爱加的引号、星号、前缀，再按字数截断 */
    static String sanitize(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        s = s.replace("**", "").replace("*", "").replace("`", "");
        s = s.replace("「", "").replace("」", "");
        s = s.replace("“", "").replace("”", "");
        s = s.replace("\"", "");
        String[] prefixes = {"回复：", "回复:", "主播：", "主播:", "答：", "答:"};
        for (String p : prefixes) {
            if (s.startsWith(p)) {
                s = s.substring(p.length()).trim();
            }
        }
        s = s.replaceAll("\\s+", " ").trim();
        return s;
    }
}
