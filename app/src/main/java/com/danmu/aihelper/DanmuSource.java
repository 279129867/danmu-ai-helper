package com.danmu.aihelper;

/**
 * 弹幕源抽象。v1 用 MockDanmuSource（模拟），
 * 后续接真实抖音弹幕只需要再实现一个 DataSource，其它逻辑全不用改。
 */
public interface DanmuSource {

    interface Callback {
        void onDanmu(String user, String text);
    }

    void start(Callback cb);

    void stop();

    String name();
}
