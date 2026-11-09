package com.danmu.aihelper;

import android.os.Handler;
import android.os.Looper;

import java.util.Random;

/**
 * 模拟直播间弹幕：按设定间隔随机吐一条，用来验证整条链路。
 */
public class MockDanmuSource implements DanmuSource {

    public static final String[] NICKS = {
            "小鱼干", "北方的狼", "阿May", "今晚打老虎", "月亮不睡",
            "老张头", "阿杰", "橘子汽水", "打工人小李", "夜猫子",
            "一只猹", "阿星", "风里雨里", "隔壁老王", "小满"
    };

    public static final String[] TEXTS = {
            "主播这个多少钱？", "刚来，主播在讲啥", "声音好好听", "666",
            "能不能连麦", "主播是哪里人", "这个怎么买", "求个链接",
            "已关注了", "主播加油", "哈哈哈哈哈", "第一次来直播间",
            "这个效果真的假的", "能便宜点吗", "主播多大了", "明天还播吗",
            "讲慢点，没跟上", "帮我看看这个", "有没有优惠券", "主播推荐个入门款"
    };

    private final Random random = new Random();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Callback callback;
    private int intervalSec = 4;
    private boolean running = false;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) {
                return;
            }
            Callback cb = callback;
            if (cb != null) {
                cb.onDanmu(randomNick(), randomText());
            }
            handler.postDelayed(this, Math.max(1, intervalSec) * 1000L);
        }
    };

    public String randomNick() {
        return NICKS[random.nextInt(NICKS.length)];
    }

    public String randomText() {
        return TEXTS[random.nextInt(TEXTS.length)];
    }

    @Override
    public void start(Callback cb) {
        this.callback = cb;
        this.running = true;
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 800);
    }

    public void setIntervalSec(int sec) {
        this.intervalSec = Math.max(1, sec);
    }

    @Override
    public void stop() {
        running = false;
        callback = null;
        handler.removeCallbacks(tick);
    }

    @Override
    public String name() {
        return "模拟弹幕";
    }
}
