package com.dsh.pet;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 樊醺儿桌宠本体。
 *
 * 爬行：用「周长参数」s 描述位置，绕屏幕四边一圈一圈走：
 *   [0, Lb)            底边（从左往右）      rot = 0
 *   [Lb, Lb+Lr)        右边（从下往上）      rot = 90
 *   [Lb+Lr, +Lb)       顶边（从右往左）      rot = 180
 *   剩下               左边（从上往下）      rot = 270
 *
 * 交互：轻点 → 随机喝酒/敬酒动画；按住拖动 → 跟手指走，松手掉落，落地弹一下继续爬。
 */
public class PetView extends View implements Runnable {

    public interface Host {
        void moveWindow(int x, int y);
        void resizeWindow(int w, int h);
        int screenW();
        int screenH();
        void requestExit();
    }

    private final Map<String, Clip> clips = new LinkedHashMap<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final Random rnd = new Random();
    /** 爬行时的动画（大头照太显眼）按这个系数缩小，交互动画保持正常大小 */
    private final Map<String, Float> clipScale = new LinkedHashMap<>();
    private final Host host;

    private Clip cur;
    private int frame;
    private long frameAccMs;
    private boolean looping;
    private boolean finished;          // 非循环动画已播完（保留最后一帧，别让画面空掉）
    private Runnable afterClip;        // 播完后立刻要做的事

    int winW = 1, winH = 1;
    private float scale = 1f;
    private float widthFraction = 0.16f;   // 角色宽度占屏幕宽度的比例
    private float speed = 120f;

    private float s;                 // 周长参数
    private int dir = 1;
    private int rot;                 // 0 / 90 / 180 / 270
    private float posX, posY;        // 窗口在屏幕上的位置

    private boolean crawling, dragging, falling;
    private float vy;
    private float downRawX, downRawY, dragOffX, dragOffY, lastRawY;
    private long lastMoveMs;
    private float flingVy;

    private long lastTickNs;
    private boolean started;

    public PetView(Context ctx, Host host) {
        super(ctx);
        this.host = host;
        paint.setFilterBitmap(true);
    }

    // ───────────── 资源 ─────────────

    public void load() {
        try {
            InputStream in = getContext().getAssets().open("clips.json");
            byte[] buf = new byte[in.available()];
            //noinspection ResultOfMethodCallIgnored
            in.read(buf);
            in.close();
            JSONObject root = new JSONObject(new String(buf, "UTF-8"));
            List<String> ids = new ArrayList<>();
            for (java.util.Iterator<String> it = root.keys(); it.hasNext(); ) ids.add(it.next());

            int maxW = 1, maxH = 1;
            for (String id : ids) {
                JSONObject o = root.getJSONObject(id);
                int fw = o.getInt("frameWidth");
                int fh = o.getInt("frameHeight");
                int cols = Math.max(1, o.getInt("cols"));
                int count = Math.max(1, o.getInt("frameCount"));
                JSONArray da = o.optJSONArray("durationsMs");
                int[] dur = new int[count];
                for (int i = 0; i < count; i++) {
                    dur[i] = (da != null && i < da.length()) ? Math.max(16, da.getInt(i)) : 100;
                }
                Clip c = new Clip(id, fw, fh, cols, count, dur);
                try {
                    InputStream pi = getContext().getAssets().open("clips/" + id + ".png");
                    c.sheet = BitmapFactory.decodeStream(pi);
                    pi.close();
                } catch (Exception e) {
                    continue;
                }
                if (c.sheet == null) continue;
                clips.put(id, c);
                maxW = Math.max(maxW, fw);
                maxH = Math.max(maxH, fh);
            }
            // 爬行：大头照太抢眼 → 缩小
            for (String id : new String[]{"idle", "jump_1", "jump_2", "shake_1", "shake_2", "shake_3"})
                clipScale.put(id, 0.62f);
            // 交互：这些是全身立绘，按 1.55 放大才跟爬行的大头观感接近
            for (String id : new String[]{"thirsty", "toast_1", "toast_2", "toast_3",
                    "drink_1_happy", "drink_1_sad", "drink_2_happy", "drink_2_sad",
                    "drink_3_happy", "drink_3_sad"})
                clipScale.put(id, 1.55f);
            // 登场/退场：中等
            clipScale.put("startup", 1.1f);
            clipScale.put("shutdown", 1.1f);

            scale = (host.screenW() * widthFraction) / Math.max(1, maxW);
            scale = Math.max(0.08f, Math.min(2.0f, scale));
            // 窗口取正方形，边长按「帧尺寸 × 该动画系数」的最大值算：
            // 旋转 90° 后不会被裁，脚也正好贴住边
            // 初始窗口：爬行态、底边朝上，尺寸就是精灵本身的大小
            Clip base = clips.containsKey("idle") ? clips.get("idle") : clips.values().iterator().next();
            Float bk = clipScale.get(base.id);
            float bscale = (bk == null) ? 1f : bk;
            winW = Math.max(1, Math.round(base.fw * bscale * scale));
            winH = Math.max(1, Math.round(base.fh * bscale * scale));
        } catch (Exception e) {
            host.requestExit();
        }
    }

    public void setWidthFraction(float f) {
        widthFraction = Math.max(0.05f, Math.min(0.45f, f));
    }

    public void setSpeed(float sp) {
        speed = Math.max(20f, Math.min(600f, sp));
    }

    public int winW() { return winW; }
    public int winH() { return winH; }

    // ───────────── 动画 ─────────────

    private void play(String id, boolean loop) {
        Clip c = clips.get(id);
        if (c == null) return;
        cur = c;
        frame = 0;
        frameAccMs = 0;
        looping = loop;
        finished = false;
        afterClip = null;
        fitWindowTo(cur);
    }

    /** 当前动画在屏幕上的像素尺寸（未旋转）。 */
    private float[] clipPx(Clip c) {
        Float kk = clipScale.get(c.id);
        float k = (kk == null) ? 1f : kk;
        return new float[]{ c.fw * k * scale, c.fh * k * scale };
    }

    /** 按「当前动画 + 当前朝向」把窗口调成精灵本身的尺寸（侧边时宽高互换）。 */
    private void fitWindowTo(Clip c) {
        if (c == null || scale <= 0) return;
        float[] px = clipPx(c);
        boolean sideways = (rot == 90 || rot == 270);
        int w = Math.max(1, Math.round(sideways ? px[1] : px[0]));
        int h = Math.max(1, Math.round(sideways ? px[0] : px[1]));
        if (w == winW && h == winH) return;
        winW = w;
        winH = h;
        host.resizeWindow(w, h);
        if (dragging) {
            host.moveWindow(Math.round(posX), Math.round(posY));   // 拖动中别把人拽回边缘
            return;
        }
        if (crawling && !falling) {
            s = clamp(s, 0, perimeter());
        }
        place(s);
    }

    private void playOnce(String id, long fallbackMs, Runnable after) {
        Clip c = clips.get(id);
        if (c == null) {
            if (after != null) after.run();
            return;
        }
        play(id, false);
        final Runnable fin = after;
        postDelayed(new Runnable() {
            public void run() { if (fin != null) fin.run(); }
        }, fallbackMs > 0 ? fallbackMs : c.totalMs() + 60);
    }

    private boolean playRandomOf(String... ids) {
        List<String> ok = new ArrayList<>();
        for (String i : ids) if (clips.containsKey(i)) ok.add(i);
        if (ok.isEmpty()) return false;
        play(ok.get(rnd.nextInt(ok.size())), false);
        return true;
    }

    private void advance(long dtMs) {
        if (cur == null) return;
        frameAccMs += dtMs;
        if (looping) {
            while (frameAccMs >= cur.dur[frame]) {
                frameAccMs -= cur.dur[frame];
                frame = (frame + 1) % cur.count;
            }
        } else if (!finished && frameAccMs >= cur.dur[frame]) {
            frameAccMs = 0;
            frame++;
            if (frame >= cur.count) {
                frame = cur.count - 1;
                finished = true;
                final Runnable r = afterClip;
                afterClip = null;
                if (r != null) post(r);
            }
        }
    }

    // ───────────── 生命周期 ─────────────

    public void start() {
        if (started) return;
        started = true;
        if (winW <= 1) load();
        s = Math.max(0, (host.screenW() - winW) / 2f);
        rot = 0;
        place(s);
        lastTickNs = System.nanoTime();
        long ms = clips.containsKey("startup") ? clips.get("startup").totalMs() : 0;
        if (clips.containsKey("startup")) {
            playOnce("startup", ms, new Runnable() {
                public void run() { startCrawl(); }
            });
        } else {
            startCrawl();
        }
        postOnAnimation(this);
    }

    private void startCrawl() {
        crawling = true;
        dragging = false;
        falling = false;
        vy = 0;
        rot = rotForEdge(currentEdge());
        if (!clips.containsKey("idle")) {
            playRandomOf("toast_3", "startup");
        } else {
            play("idle", true);
        }
        scheduleBounce();
    }

    private final Runnable bounce = new Runnable() {
        public void run() {
            if (crawling && !dragging && !falling) {
                playRandomOf("jump_1", "jump_2", "shake_1", "shake_2");
                postDelayed(new Runnable() {
                    public void run() {
                        if (crawling && !dragging && !falling) play("idle", true);
                    }
                }, 900);
            }
            scheduleBounce();
        }
    };

    private void scheduleBounce() {
        removeCallbacks(bounce);
        postDelayed(bounce, 6000 + rnd.nextInt(8000));
    }

    @Override
    public void run() {
        long now = System.nanoTime();
        long dt = Math.min(64, Math.max(1, (now - lastTickNs) / 1_000_000L));
        lastTickNs = now;

        if (falling) {
            vy += 2800f * (dt / 1000f);
            posY += vy * (dt / 1000f);
            int bottom = host.screenH() - winH;
            if (posY >= bottom) {
                posY = bottom;
                vy = 0;
                falling = false;
                rot = 0;
                host.moveWindow(Math.round(posX), Math.round(posY));
                s = clamp(posX, 0, perimeterBottom());
                playRandomOf("shake_1", "shake_2", "shake_3");
                afterClip = resumeCrawl;
                postDelayed(resumeCrawl, 1200);
            } else {
                host.moveWindow(Math.round(posX), Math.round(posY));
            }
            advance(dt);
        } else if (crawling && !dragging) {
            advance(dt);
            s += dir * speed * (dt / 1000f);
            float p = perimeter();
            while (s < 0) s += p;
            while (s >= p) s -= p;
            place(s);
        } else {
            advance(dt);
        }

        invalidate();
        postOnAnimation(this);
    }

    // ───────────── 位置 ─────────────

    private float perimeterBottom() { return Math.max(1, host.screenW() - winW); }
    private float perimeterSide() { return Math.max(1, host.screenH() - winH); }
    private float perimeter() { return 2f * (perimeterBottom() + perimeterSide()); }

    private int currentEdge() {
        float lb = perimeterBottom(), lr = perimeterSide();
        float v = s;
        if (v < lb) return 0;
        if ((v -= lb) < lr) return 1;
        if ((v -= lr) < lb) return 2;
        return 3;
    }

    private static int rotForEdge(int edge) {
        switch (edge) {
            case 0: return 0;      // 底边：正立
            case 1: return 270;    // 右边：脚朝右，头朝左
            case 2: return 180;    // 顶边：倒挂
            default: return 90;    // 左边：脚朝左，头朝右
        }
    }

    private void place(float sp) {
        if (dragging) return;
        float lb = perimeterBottom(), lr = perimeterSide();
        float v = sp;
        int newRot;
        if (v < lb) newRot = 0;
        else if ((v -= lb) < lr) newRot = 270;
        else if ((v -= lr) < lb) newRot = 180;
        else newRot = 90;

        // 朝向变了 → 窗口宽高要互换，先调窗口再用新尺寸算坐标
        if (newRot != rot) {
            rot = newRot;
            if (cur != null) {
                float[] px = clipPx(cur);
                boolean sideways = (rot == 90 || rot == 270);
                int w = Math.max(1, Math.round(sideways ? px[1] : px[0]));
                int h = Math.max(1, Math.round(sideways ? px[0] : px[1]));
                if (w != winW || h != winH) {
                    winW = w; winH = h;
                    host.resizeWindow(w, h);
                }
            }
        }

        float x, y;
        if (rot == 0) {
            x = v; y = host.screenH() - winH;
        } else if (rot == 270) {
            x = host.screenW() - winW; y = host.screenH() - winH - v;
        } else if (rot == 180) {
            x = lb - v; y = 0;
        } else {
            x = 0; y = v;
        }
        posX = x;
        posY = y;
        host.moveWindow(Math.round(x), Math.round(y));
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ───────────── 绘制 ─────────────

    @Override
    protected void onDraw(Canvas canvas) {
        if (cur == null || cur.sheet == null) return;
        cur.frameRect(frame, srcRect);

        Float f = clipScale.get(cur.id);
        float k = (f == null) ? 1f : f;
        float dw = cur.fw * scale * k;
        float dh = cur.fh * scale * k;
        int vw = getWidth() > 0 ? getWidth() : winW;
        int vh = getHeight() > 0 ? getHeight() : winH;
        float left = (vw - dw) / 2f;
        float top = vh - dh;
        dstRect.set(left, top, left + dw, top + dh);

        canvas.save();
        canvas.rotate(rot, vw / 2f, vh / 2f);
        canvas.drawBitmap(cur.sheet, srcRect, dstRect, paint);
        canvas.restore();
    }

    // ───────────── 触摸 ─────────────

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float rx = e.getRawX(), ry = e.getRawY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downRawX = rx;
                downRawY = ry;
                lastRawY = ry;
                lastMoveMs = System.currentTimeMillis();
                flingVy = 0;
                return true;

            case MotionEvent.ACTION_MOVE: {
                if (!dragging) {
                    float dist = (float) Math.hypot(rx - downRawX, ry - downRawY);
                    if (dist > dp(12)) {
                        dragging = true;
                        crawling = false;
                        falling = false;
                        vy = 0;
                        rot = 0;
                        dragOffX = rx - posX;
                        dragOffY = ry - posY;
                        playRandomOf("thirsty", "shake_1");
                    }
                }
                if (dragging) {
                    long nowMs = System.currentTimeMillis();
                    long d = Math.max(1, nowMs - lastMoveMs);
                    flingVy = (ry - lastRawY) / (d / 1000f);
                    lastRawY = ry;
                    lastMoveMs = nowMs;
                    posX = rx - dragOffX;
                    posY = ry - dragOffY;
                    host.moveWindow(Math.round(posX), Math.round(posY));
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (dragging) {
                    dragging = false;
                    falling = true;
                    vy = Math.max(0, Math.min(4000, flingVy));
                    removeCallbacks(bounce);
                } else {
                    onTap();
                }
                return true;
            }
        }
        return super.onTouchEvent(e);
    }

    private void onTap() {
        if (!crawling || dragging || falling) return;
        removeCallbacks(bounce);
        removeCallbacks(resumeCrawl);
        crawling = false;
        boolean ok = playRandomOf("drink_1_happy", "drink_2_happy", "drink_3_happy",
                "drink_1_sad", "toast_1", "toast_2", "thirsty");
        if (!ok) {
            postDelayed(resumeCrawl, 300);
            return;
        }
        afterClip = resumeCrawl;                 // 动画一播完立刻接上爬行
        postDelayed(resumeCrawl, cur.totalMs() + 1500);   // 保险丝：万一没触发也别卡死
    }

    private final Runnable resumeCrawl = new Runnable() {
        public void run() {
            if (!crawling && !dragging && !falling) startCrawl();
        }
    };

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
