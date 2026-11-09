package com.danmu.aihelper;

import android.content.Context;
import android.media.AudioAttributes;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;

import java.util.Locale;

/**
 * 系统 TTS 播报器。用手机自带语音引擎（离线、免费、延迟低）。
 * 如果系统没有中文语音引擎，会在顶部状态条提示去装一个。
 */
public class TtsSpeaker implements TextToSpeech.OnInitListener {

    private static final long INIT_TIMEOUT_MS = 8000L;

    public interface Listener {
        void onTtsReady(boolean ok, String message);
    }

    private TextToSpeech tts;
    private volatile boolean ready = false;
    private volatile String failReason = "";
    private float rate = 1.0f;
    private Listener listener;

    private final Handler timeoutHandler = new Handler(Looper.getMainLooper());
    private boolean initDone = false;
    private final long t0 = System.currentTimeMillis();

    /** 有些 ROM 的 TTS 引擎会绑定不上且永远不回调 onInit，必须自己兜底 */
    private final Runnable timeoutRunnable = new Runnable() {
        @Override
        public void run() {
            if (initDone) {
                return;
            }
            initDone = true;
            ready = false;
            failReason = "TTS 引擎 8 秒无响应。系统可能没有语音引擎或引擎卡死，"
                    + "请到「设置 → 文字转语音(TTS)」检查并切换默认引擎";
            notifyListener();
        }
    };

    public TtsSpeaker(Context ctx) {
        tts = new TextToSpeech(ctx.getApplicationContext(), this);
        timeoutHandler.postDelayed(timeoutRunnable, INIT_TIMEOUT_MS);
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    @Override
    public void onInit(int status) {
        timeoutHandler.removeCallbacks(timeoutRunnable);
        initDone = true;
        if (status != TextToSpeech.SUCCESS) {
            ready = false;
            failReason = "TTS 引擎初始化失败（status=" + status + "）";
            notifyListener();
            return;
        }
        int langResult = tts.setLanguage(Locale.CHINA);
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            langResult = tts.setLanguage(new Locale("zh", "CN"));
        }
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            ready = false;
            failReason = "系统没有中文语音包，请安装「讯飞语记」或「Google 语音服务」后在系统设置里切换 TTS 引擎";
            notifyListener();
            return;
        }
        try {
            tts.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
        } catch (Throwable ignore) {
            // 个别老机型不支持，忽略即可
        }
        tts.setSpeechRate(rate);
        ready = true;
        failReason = "";
        notifyListener();
    }

    private void notifyListener() {
        Listener l = listener;
        if (l != null) {
            l.onTtsReady(ready, ready ? "TTS 就绪" : failReason);
        }
    }

    public boolean isReady() {
        return ready;
    }

    /** 返回当前系统默认的 TTS 引擎包名，诊断时很有用 */
    public String engineName() {
        try {
            if (tts != null) {
                String n = tts.getDefaultEngine();
                if (n != null && !n.isEmpty()) {
                    return n;
                }
            }
        } catch (Throwable ignore) {
        }
        return "未知";
    }

    public String failReason() {
        return failReason;
    }

    /** 已等了多少秒，用于界面上倒计时，别让用户干等 */
    public int initElapsedSec() {
        return (int) ((System.currentTimeMillis() - t0) / 1000);
    }

    /** 初始化是否已有结果（成功或超时都算有结果） */
    public boolean isInitDone() {
        return initDone;
    }

    public int initTimeoutSec() {
        return (int) (INIT_TIMEOUT_MS / 1000);
    }

    public void setRate(float r) {
        this.rate = r;
        if (ready && tts != null) {
            tts.setSpeechRate(r);
        }
    }

    public boolean speak(String text) {
        if (!ready || tts == null || text == null || text.trim().isEmpty()) {
            return false;
        }
        String id = "u" + System.currentTimeMillis();
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, id);
        return true;
    }

    public boolean isSpeaking() {
        return ready && tts != null && tts.isSpeaking();
    }

    public void stopSpeaking() {
        if (tts != null) {
            tts.stop();
        }
    }

    public void shutdown() {
        ready = false;
        timeoutHandler.removeCallbacks(timeoutRunnable);
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Throwable ignore) {
            }
            tts = null;
        }
    }
}
