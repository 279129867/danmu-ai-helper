package com.danmu.aihelper;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * 悬浮桌宠：一张抠好底的图盖在抖音直播画面上。
 * 观众看不到（不进推流），只给主播自己看状态。
 * 形象是 res/drawable-nodpi/pet.png，换形象只换这张图，代码不用动。
 */
public class PetOverlay {

    public static final int IDLE = 0;
    public static final int READ = 1;
    public static final int SPEAK = 2;
    public static final int MISS = 3;

    private static PetOverlay s;

    private final Context ctx;
    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private PetView view;
    private boolean shown;

    public static PetOverlay get(Context c) {
        if (s == null) {
            s = new PetOverlay(c.getApplicationContext());
        }
        return s;
    }

    private PetOverlay(Context c) {
        this.ctx = c;
    }

    /** 有没有悬浮窗权限（Android 6 起必须人工授权） */
    public static boolean canShow(Context c) {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c);
    }

    public boolean isShown() {
        return shown;
    }

    public synchronized boolean show() {
        if (shown) {
            return true;
        }
        if (!canShow(ctx)) {
            return false;
        }
        try {
            wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            view = new PetView(ctx, this);
            lp = new WindowManager.LayoutParams();
            lp.type = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            lp.format = PixelFormat.TRANSLUCENT;
            lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.width = view.desiredWidth();
            lp.height = view.desiredHeight();
            SharedPreferences sp = ctx.getSharedPreferences("danmu_cfg", Context.MODE_PRIVATE);
            int screenW = wm.getDefaultDisplay().getWidth();
            lp.x = sp.getInt("petX", screenW - lp.width - dp(6));
            lp.y = sp.getInt("petY", dp(120));
            if (lp.x < -lp.width / 3) {
                lp.x = 0;
            }
            if (lp.x > screenW - dp(24)) {
                lp.x = screenW - lp.width - dp(6);
            }
            wm.addView(view, lp);
            shown = true;
            view.startLoop();
            return true;
        } catch (Exception e) {
            shown = false;
            return false;
        }
    }

    public synchronized void hide() {
        if (!shown || view == null || wm == null) {
            return;
        }
        try {
            view.stopLoop();
            wm.removeView(view);
        } catch (Exception ignored) {
        }
        view = null;
        shown = false;
    }

    void moveTo(int x, int y) {
        if (!shown || lp == null || wm == null || view == null) {
            return;
        }
        lp.x = x;
        lp.y = y;
        try {
            wm.updateViewLayout(view, lp);
        } catch (Exception ignored) {
        }
    }

    int currentX() {
        return lp == null ? 0 : lp.x;
    }

    int currentY() {
        return lp == null ? 0 : lp.y;
    }

    int screenWidth() {
        return wm == null ? 1080 : wm.getDefaultDisplay().getWidth();
    }

    int screenHeight() {
        return wm == null ? 1920 : wm.getDefaultDisplay().getHeight();
    }

    /** 收起/展开，不重建窗口，位置不丢 */
    void setCollapsed(boolean collapsed) {
        if (!shown || view == null || lp == null || wm == null) {
            return;
        }
        view.collapsed = collapsed;
        lp.width = view.desiredWidth();
        lp.height = view.desiredHeight();
        try {
            wm.updateViewLayout(view, lp);
        } catch (Exception ignored) {
        }
    }

    void savePosition() {
        if (lp == null) {
            return;
        }
        ctx.getSharedPreferences("danmu_cfg", Context.MODE_PRIVATE)
                .edit().putInt("petX", lp.x).putInt("petY", lp.y).apply();
    }

    public void onRead(String user, String text) {
        if (shown && view != null) {
            view.setState(READ, text == null ? "" : text);
        }
    }

    public void onSpeak(String text) {
        if (shown && view != null) {
            view.setState(SPEAK, text == null ? "" : text);
        }
    }

    public void onMiss(String text) {
        if (shown && view != null) {
            view.setState(MISS, text == null ? "" : text);
        }
    }

    private int dp(int v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density);
    }

    // ================= 桌宠本体 =================

    static class PetView extends View {

        private final PetOverlay host;
        private int state = IDLE;
        private String text = "";
        private long deadline = 0;
        private int frame = 0;
        boolean collapsed = false;

        private int startX, startY, originX, originY;
        private boolean dragging;
        private long downAt;

        private final Handler ui = new Handler(Looper.getMainLooper());
        private Bitmap bmp;

        private final Paint pImg = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint pBubble = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pBadge = new Paint(Paint.ANTI_ALIAS_FLAG);

        private final Runnable ticker = new Runnable() {
            @Override
            public void run() {
                frame++;
                if (state != IDLE && System.currentTimeMillis() > deadline) {
                    state = IDLE;
                    text = "";
                }
                invalidate();
                ui.postDelayed(this, state == IDLE ? 170 : 55);
            }
        };

        PetView(Context c, PetOverlay host) {
            super(c);
            this.host = host;
            pBubble.setColor(Color.parseColor("#EE1A2230"));
            pText.setColor(Color.WHITE);
            pText.setTextSize(sp(12));
            pText.setTypeface(Typeface.DEFAULT);
            pBadge.setColor(Color.parseColor("#FF4D4F"));
            try {
                bmp = BitmapFactory.decodeResource(getResources(), R.drawable.pet);
            } catch (Exception ignored) {
            }
        }

        void startLoop() {
            ui.removeCallbacks(ticker);
            ui.postDelayed(ticker, 60);
        }

        void stopLoop() {
            ui.removeCallbacks(ticker);
        }

        int desiredWidth() {
            return collapsed ? dp(62) : dp(172);
        }

        int desiredHeight() {
            return collapsed ? dp(84) : dp(172);
        }

        void setState(int s, String t) {
            state = s;
            text = t == null ? "" : t;
            int hold = 1500;
            if (s == READ) {
                hold = 1800;
            } else if (s == SPEAK) {
                hold = 6000 + Math.min(40, text.length()) * 60;
            } else if (s == MISS) {
                hold = 2600;
            }
            deadline = System.currentTimeMillis() + hold;
            invalidate();
        }

        private int dp(int v) {
            return (int) (v * getResources().getDisplayMetrics().density);
        }

        private float dpf(float v) {
            return v * getResources().getDisplayMetrics().density;
        }

        private float sp(float v) {
            return v * getResources().getDisplayMetrics().scaledDensity;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = (int) e.getRawX();
                    startY = (int) e.getRawY();
                    originX = host.currentX();
                    originY = host.currentY();
                    downAt = System.currentTimeMillis();
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int dx = (int) e.getRawX() - startX;
                    int dy = (int) e.getRawY() - startY;
                    if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) {
                        dragging = true;
                    }
                    if (dragging) {
                        int nx = originX + dx;
                        int ny = originY + dy;
                        int sw = host.screenWidth();
                        int sh = host.screenHeight();
                        nx = Math.max(-getWidth() / 3, Math.min(sw - getWidth() / 3, nx));
                        ny = Math.max(0, Math.min(sh - getHeight() / 2, ny));
                        host.moveTo(nx, ny);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (dragging) {
                        // 松手贴边：离哪边近吸哪边，别挡直播间中间的报名按钮
                        int sw = host.screenWidth();
                        int x = host.currentX();
                        int dw = getWidth();
                        host.moveTo(x + dw / 2 < sw / 2 ? dp(2) : sw - dw - dp(2), host.currentY());
                        host.savePosition();
                    } else if (System.currentTimeMillis() - downAt < 600) {
                        host.setCollapsed(!collapsed);
                    }
                    return true;
                default:
                    return true;
            }
        }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth();
            int h = getHeight();
            if (bmp == null) {
                return;
            }

            float drawH = collapsed ? h * 0.94f : dpf(120);
            float drawW = drawH * bmp.getWidth() / (float) bmp.getHeight();

            float bob = 0;
            float shake = 0;
            float lift = 0;
            if (state == IDLE) {
                bob = ((float) Math.sin(frame * 0.16)) * dpf(2f);
            } else if (state == READ) {
                bob = -dpf(5f) + ((float) Math.sin(frame * 0.5)) * dpf(1.5f);
            } else if (state == SPEAK) {
                bob = ((float) Math.sin(frame * 0.30)) * dpf(1.4f);
                lift = Math.abs((float) Math.sin(frame * 0.30)) * dpf(1.8f);
            } else if (state == MISS) {
                shake = ((float) Math.sin(frame * 0.85)) * dpf(4.5f);
            }

            float left = (w - drawW) / 2f + shake;
            float bottom = h - dpf(2) + bob - lift;
            RectF dst = new RectF(left, bottom - drawH, left + drawW, bottom);
            cv.drawBitmap(bmp, null, dst, pImg);

            if (collapsed) {
                return;
            }

            // 没命中：右上角挂一个红问号，扫一眼就知道这条它没答
            if (state == MISS) {
                float r = dpf(9);
                float bx = dst.right - r - dpf(2);
                float by = dst.top + r + dpf(6);
                cv.drawCircle(bx, by, r, pBadge);
                Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
                q.setColor(Color.WHITE);
                q.setTextSize(sp(13));
                q.setTypeface(Typeface.DEFAULT_BOLD);
                q.setTextAlign(Paint.Align.CENTER);
                cv.drawText("?", bx, by + sp(5), q);
            }

            if (!text.isEmpty()) {
                drawBubble(cv, w, dst.top - dpf(4));
            }
        }

        private void drawBubble(Canvas cv, int w, float bottomLimit) {
            float padX = dpf(8);
            float padY = dpf(6);
            float maxW = w - dpf(4);

            String[] lines = wrap(text, maxW - padX * 2, 2);
            float lh = pText.getTextSize() + dpf(3);

            float bw = 0;
            for (String l : lines) {
                bw = Math.max(bw, pText.measureText(l));
            }
            bw += padX * 2;
            float bh = lines.length * lh + padY * 2;
            if (bw > maxW) {
                bw = maxW;
            }

            float left = (w - bw) / 2f;
            float top = bottomLimit - bh;
            if (top < 0) {
                top = 0;
            }
            RectF box = new RectF(left, top, left + bw, top + bh);
            cv.drawRoundRect(box, dpf(9), dpf(9), pBubble);

            float ty = top + padY + pText.getTextSize();
            for (String l : lines) {
                float tw = pText.measureText(l);
                cv.drawText(l, left + (bw - tw) / 2f, ty, pText);
                ty += lh;
            }

            Paint tri = new Paint(Paint.ANTI_ALIAS_FLAG);
            tri.setColor(Color.parseColor("#EE1A2230"));
            android.graphics.Path path = new android.graphics.Path();
            float tx = w / 2f;
            float by = top + bh;
            path.moveTo(tx - dpf(4), by);
            path.lineTo(tx + dpf(4), by);
            path.lineTo(tx, by + dpf(5));
            path.close();
            cv.drawPath(path, tri);
        }

        /** 按像素宽度硬换行，最多 maxLines 行 */
        private String[] wrap(String src, float maxW, int maxLines) {
            String s = src.replace("\n", " ").trim();
            if (s.isEmpty()) {
                return new String[]{" "};
            }
            java.util.ArrayList<String> out = new java.util.ArrayList<>();
            StringBuilder cur = new StringBuilder();
            for (int i = 0; i < s.length(); i++) {
                char ch = s.charAt(i);
                cur.append(ch);
                if (pText.measureText(cur.toString()) > maxW) {
                    if (cur.length() <= 1) {
                        break;
                    }
                    cur.deleteCharAt(cur.length() - 1);
                    out.add(cur.toString());
                    cur.setLength(0);
                    cur.append(ch);
                    if (out.size() == maxLines) {
                        break;
                    }
                }
            }
            if (out.size() < maxLines && cur.length() > 0) {
                out.add(cur.toString());
            }
            return out.toArray(new String[0]);
        }
    }
}
