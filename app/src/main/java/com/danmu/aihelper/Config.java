package com.danmu.aihelper;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 全部配置都存在 SharedPreferences 里，每次读取都是实时值，
 * 这样保存配置后引擎立刻生效，不用重启。
 */
public class Config {

    public static final String DEFAULT_PERSONA =
            "你是直播间里的一位真人主播，正在直播。观众发弹幕时，你要用口语回一句话。"
            + "要求：像朋友聊天，短、快、自然；不超过30字；不加表情符号；"
            + "不要念「回复」「答」这类词；不要重复观众的昵称；"
            + "不承诺价格、发货、抽奖等做不到的事；"
            + "遇到辱骂、敏感、抬杠的弹幕就轻轻带过并把话题拉回直播内容。";

    private final SharedPreferences sp;

    public Config(Context c) {
        sp = c.getApplicationContext().getSharedPreferences("danmu_cfg", Context.MODE_PRIVATE);
    }

    private final SharedPreferences.Editor e() {
        return sp.edit();
    }

    public String baseUrl() {
        return sp.getString("base", "https://ark.cn-beijing.volces.com/api/v3");
    }

    public String apiKey() {
        return sp.getString("key", "");
    }

    public String model() {
        return sp.getString("model", "");
    }

    public String persona() {
        String v = sp.getString("persona", DEFAULT_PERSONA);
        return (v == null || v.trim().isEmpty()) ? DEFAULT_PERSONA : v;
    }

    public int maxChars() {
        return sp.getInt("maxChars", 30);
    }

    public boolean speakNick() {
        return sp.getBoolean("speakNick", true);
    }

    public boolean maxVolume() {
        return sp.getBoolean("maxVol", true);
    }

    public int minGapSec() {
        return sp.getInt("gap", 6);
    }

    public int simGapSec() {
        return sp.getInt("simGap", 4);
    }

    public float rate() {
        return sp.getFloat("rate", 1.0f);
    }

    /**
     * 未命中本地库时怎么办：
     * 0 = 交给 AI 自由回答（覆盖率高，但可能答错）
     * 1 = 不回复，只记异常日志（最稳，零出错，但冷场）
     * 2 = 念一句备用话术，并记异常日志
     */
    public int missMode() {
        return sp.getInt("missMode", 0);
    }

    public void setMissMode(int v) {
        e().putInt("missMode", v).apply();
    }

    /** 未命中时念的那句话（备用话术） */
    public String missPhrase() {
        String v = sp.getString("missPhrase", "这个我一会儿细说，先看看下方链接。");
        return (v == null || v.trim().isEmpty()) ? "这个我一会儿细说，先看看下方链接。" : v;
    }

    public void setMissPhrase(String v) {
        e().putString("missPhrase", v).apply();
    }

    public void save(String base, String key, String model, String persona, int maxChars,
                     boolean speakNick, boolean maxVol, int gap, int simGap, float rate) {
        e().putString("base", base)
                .putString("key", key)
                .putString("model", model)
                .putString("persona", persona)
                .putInt("maxChars", maxChars)
                .putBoolean("speakNick", speakNick)
                .putBoolean("maxVol", maxVol)
                .putInt("gap", gap)
                .putInt("simGap", simGap)
                .putFloat("rate", rate)
                .apply();
    }

    public void saveBase(String base) {
        e().putString("base", base).apply();
    }

    /** 清掉旧版预填的过期模型 ID（升级安装时 SharedPreferences 会把旧值带过来） */
    public void clearModel() {
        e().putString("model", "").apply();
    }
}
