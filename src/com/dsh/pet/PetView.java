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
    private final java.util.Set<String> crawlClips = new java.util.HashSet<>();
    private final Map<String, Bitmap> scaledSheets = new LinkedHashMap<>();   // 按当前 scale 预缩过的雪碧图
    private float scaledFor = -1f;                                            // 缓存对应的缩放值
    private float drawW, drawH;                                               // 当前帧绘制尺寸（缓存，别每帧算）
    private final Host host;

    private Clip cur;
    private int frame;
    private long frameAccMs;
    private boolean looping;
    private boolean finished;          // 非循环动画已播完（保留最后一帧，别让画面空掉）
    private Runnable afterClip;        // 播完后立刻要做的事

    int winW = 1, winH = 1;
    private int maxFrameW = 1, maxFrameH = 1;
    private float scale = 1f;
    private float widthFraction = 0.16f;   // 角色宽度占屏幕宽度的比例
    private float speed = 120f;

    private int edge = 0;            // 当前所在的边：0 底 1 右 2 顶 3 左
    private float t;                 // 沿这条边的偏移（像素）
    private int dir = 1;
    private int rot;                 // 0 / 90 / 180 / 270
    private float posX, posY;        // 窗口在屏幕上的位置
    private int lastWinX = Integer.MIN_VALUE, lastWinY = Integer.MIN_VALUE;

    // 拐角平滑：换边时从旧位置滑到新位置，避免瞬间跳过去
    private float lerpFromX, lerpFromY, lerpToX, lerpToY;
    private long lerpStart, lerpDur;
    private int lastPlacedEdge = -1;

    private boolean crawling, dragging, falling;
    private float vx, vy;            // 掉落时的水平/垂直速度
    private float spin, spinV;       // 掉落时额外旋转（翻滚感）

    // ── 想喝酒 / 三阶段 ──
    private boolean wantDrink;
    private int cupsToday;
    private String cupsDay = "";
    private long nextThirstAt;

    // ── 随机调头 / 随机速度 ──
    private float speedMul = 1f;
    private long nextDirChange, nextSpeedChange;

    // ── 蠕动模式 ──
    private boolean worm;
    private float wormPhase;
    private long wormUntil, nextWormCheck;

    // ── 底部裁切（偷瞄） / 退场 ──
    private float animSpeed = 1f;    // 动画播放倍速
    private float cut = 0f;          // 0~0.6，爬行时把下半个身子藏到边外
    private boolean exiting;
    private boolean suppressed;      // 被"视频自动隐藏"挂起：不动、不画

    // ── 眩晕星星 ──
    private long dizzyUntil;
    private final android.graphics.Path starPath = new android.graphics.Path();
    private final android.graphics.Paint starPaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    private float downRawX, downRawY, dragOffX, dragOffY, lastRawX, lastRawY;
    private long lastMoveMs;
    private float flingVy, flingVx;
    private android.view.VelocityTracker vt;   // 甩出速度用系统采样，比手算稳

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
            for (String id : new String[]{"idle", "jump_1", "jump_2", "shake_1", "shake_2", "shake_3"}) {
                clipScale.put(id, 0.62f);
                crawlClips.add(id);
            }
            // 交互：这些是全身立绘，按 1.55 放大才跟爬行的大头观感接近
            for (String id : new String[]{"thirsty", "toast_1", "toast_2", "toast_3",
                    "drink_1_happy", "drink_1_sad", "drink_2_happy", "drink_2_sad",
                    "drink_3_happy", "drink_3_sad"})
                clipScale.put(id, 1.55f);
            // 登场/退场：中等
            clipScale.put("startup", 1.1f);
            clipScale.put("shutdown", 1.1f);

            loadCups();
            scale = (host.screenW() * widthFraction) / Math.max(1, maxW);
            scale = Math.max(0.08f, Math.min(2.0f, scale));
            // 窗口取正方形，边长按「帧尺寸 × 该动画系数」的最大值算：
            // 旋转 90° 后不会被裁，脚也正好贴住边
            // 初始窗口：爬行态、底边朝上，尺寸就是精灵本身的大小
            Clip base = clips.containsKey("idle") ? clips.get("idle") : clips.values().iterator().next();
            Float bk = clipScale.get(base.id);
            float bscale = (bk == null) ? 1f : bk;
            this.maxFrameW = maxW;
            this.maxFrameH = maxH;
            winW = Math.max(1, Math.round(base.fw * bscale * scale));
            winH = Math.max(1, Math.round(base.fh * bscale * scale));
        } catch (Exception e) {
            host.requestExit();
        }
    }

    public void setWidthFraction(float f) {
        widthFraction = Math.max(0.05f, Math.min(0.45f, f));
    }

    /** 设置实时生效：直接改尺寸，不用收起再放出 */
    public void applyWidthFraction(float f) {
        widthFraction = Math.max(0.05f, Math.min(0.45f, f));
        if (maxFrameW <= 1) return;
        scale = (host.screenW() * widthFraction) / Math.max(1, maxFrameW);
        scale = Math.max(0.08f, Math.min(2.0f, scale));
        scaledSheets.clear();          // 缩放变了，预缩缓存要重做
        scaledFor = -1f;
        if (cur != null) {
            drawW = clipW(cur);
            drawH = clipH(cur);
            fitWindowTo(cur);
        }
    }

    /** 0~0.6：爬行时裁掉下半身的比例（偷瞄模式） */
    public void setCut(float c) {
        cut = Math.max(0f, Math.min(0.6f, c));
    }

    /** 播退场动画，播完回调（fast=划掉任务时用，2 倍速赶时间） */
    public void playExit(final Runnable after) {
        playExit(after, false);
    }

    public void playExit(final Runnable after, boolean fast) {
        animSpeed = fast ? 2.2f : 1f;
        final long wait = clips.containsKey("shutdown")
                ? Math.round(clips.get("shutdown").totalMs() / (fast ? 2.2f : 1f)) + 600
                : 600;
        exiting = true;
        crawling = false;
        dragging = false;
        falling = false;
        spin = 0;
        removeCallbacks(bounce);
        removeCallbacks(resumeCrawl);
        if (!clips.containsKey("shutdown")) {
            if (after != null) after.run();
            return;
        }
        play("shutdown", false);
        afterClip = after;
        postDelayed(new Runnable() {
            public void run() { if (after != null) after.run(); }
        }, wait);
    }

    /** 视频 App 前台时挂起她（窗口移到屏幕外，进程保持活跃，才能继续检测） */
    public void setSuppressed(boolean on) {
        if (suppressed == on) return;
        suppressed = on;
        if (!on) {
            place();                 // 恢复时立刻摆回边上
            invalidate();
        }
    }

    public boolean isSuppressed() { return suppressed; }

    /** 恢复显示时重新贴边 */
    public void resumeOnEdge() {
        if (cur == null) return;
        place();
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
        drawW = clipW(cur);
        drawH = clipH(cur);
        fitWindowTo(cur);
    }

    /** 窗口尺寸参考哪段动画：爬行态统一用 idle（最大），其它用自己的尺寸。 */
    private Clip sizeRef() {
        if (cur == null) return null;
        if (crawlClips.contains(cur.id) && clips.containsKey("idle")) return clips.get("idle");
        return cur;
    }

    /** 当前动画在屏幕上的像素尺寸（未旋转）。 */
    private float clipW(Clip c) {
        Float kk = clipScale.get(c.id);
        float k = (kk == null) ? 1f : kk;
        return c.fw * k * scale;
    }

    private float clipH(Clip c) {
        Float kk = clipScale.get(c.id);
        float k = (kk == null) ? 1f : kk;
        return c.fh * k * scale;
    }

    /** 取按当前缩放预缩好的雪碧图，避免每帧做双线性采样。 */
    private Bitmap sheetFor(Clip c) {
        if (scale != scaledFor) { scaledSheets.clear(); scaledFor = scale; }
        Bitmap b = scaledSheets.get(c.id);
        if (b != null) return b;
        float k = (clipScale.get(c.id) == null) ? 1f : clipScale.get(c.id);
        int w = Math.max(1, Math.round(c.sheet.getWidth() * scale * k));
        int h = Math.max(1, Math.round(c.sheet.getHeight() * scale * k));
        try {
            b = Bitmap.createScaledBitmap(c.sheet, w, h, true);
            scaledSheets.put(c.id, b);
        } catch (Throwable t) {
            b = c.sheet;
        }
        return b;
    }

    /** 按「当前动画 + 当前朝向」把窗口调成精灵本身的尺寸（侧边时宽高互换）。 */
    private void fitWindowTo(Clip c) {
        if (c == null || scale <= 0) return;
        // 爬行态（idle/jump/shake）共用同一个窗口尺寸：切来切去也不动窗口，观感才顺
        Clip sized = (crawlClips.contains(c.id) && clips.containsKey("idle")) ? clips.get("idle") : c;
        float rw = clipW(sized), rh = clipH(sized);
        int side = Math.max(1, Math.round(Math.max(rw, rh)));
        int w = side, h = side;          // 正方形：旋转 90° 不用改宽高
        if (w == winW && h == winH) return;
        winW = w;
        winH = h;
        host.resizeWindow(w, h);
        if (dragging) {
            host.moveWindow(Math.round(posX), Math.round(posY));   // 拖动中别把人拽回边缘
            return;
        }
        place();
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
        dtMs = Math.round(dtMs * animSpeed);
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
        edge = 0;
        t = Math.max(0, (host.screenW() - winW) / 2f);
        rot = 0;
        place();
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
        vx = 0;
        spin = 0;
        spinV = 0;
        rot = rotForEdge(edge);

        long nowMs = System.currentTimeMillis();
        if (nextThirstAt == 0) nextThirstAt = nowMs + thirstDelay();
        if (nextDirChange == 0) nextDirChange = nowMs + 6000 + rnd.nextInt(6000);
        if (nextSpeedChange == 0) nextSpeedChange = nowMs + 8000 + rnd.nextInt(8000);
        if (nextWormCheck == 0) nextWormCheck = nowMs + 12000 + rnd.nextInt(12000);

        if (wantDrink) {
            play("thirsty", true);      // 想喝酒：原地蹦着等她被点
            return;
        }
        if (!clips.containsKey("idle")) {
            playRandomOf("toast_3", "startup");
        } else {
            play("idle", true);
        }
        scheduleBounce();
    }

    // ───────────── 想喝酒 / 三阶段共饮 ─────────────

    private long thirstDelay() {
        return 180_000L + rnd.nextInt(180_000);      // 3~6 分钟
    }

    private void enterThirst() {
        if (wantDrink || dragging || falling) return;
        wantDrink = true;
        crawling = false;
        removeCallbacks(bounce);
        play("thirsty", true);
    }

    private void drinkNow() {
        wantDrink = false;
        cupsToday++;
        saveCups();
        int stage = cupsToday <= 3 ? 1 : (cupsToday <= 6 ? 2 : 3);
        String id = "drink_" + stage + "_" + (rnd.nextInt(100) < 65 ? "happy" : "sad");
        removeCallbacks(resumeCrawl);
        if (!playRandomOf(id, "drink_1_happy")) {
            startCrawl();
            return;
        }
        afterClip = resumeCrawl;
        postDelayed(resumeCrawl, cur.totalMs() + 1500);
        nextThirstAt = System.currentTimeMillis() + thirstDelay();
    }

    private void loadCups() {
        android.content.SharedPreferences sp = getContext().getSharedPreferences("pet", 0);
        cupsToday = sp.getInt("cups", 0);
        cupsDay = sp.getString("cups_day", "");
        String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .format(new java.util.Date());
        if (!today.equals(cupsDay)) {       // 跨天清零
            cupsToday = 0;
            cupsDay = today;
            sp.edit().putInt("cups", 0).putString("cups_day", today).apply();
        }
    }

    private void saveCups() {
        String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .format(new java.util.Date());
        getContext().getSharedPreferences("pet", 0).edit()
                .putInt("cups", cupsToday).putString("cups_day", today).apply();
        cupsDay = today;
    }

    /** 随机调头、随机速度、蠕动模式、想喝酒计时 */
    private void tickTimers() {
        long now = System.currentTimeMillis();

        if (!wantDrink && now >= nextThirstAt) {
            enterThirst();
            nextThirstAt = now + thirstDelay();
            return;
        }

        if (now >= nextDirChange) {
            if (rnd.nextInt(100) < 30) dir = -dir;          // 偶尔掉头
            nextDirChange = now + 6000 + rnd.nextInt(9000);
        }

        if (now >= nextSpeedChange) {
            speedMul = 0.55f + rnd.nextFloat() * 0.9f;     // 速度慢慢变
            nextSpeedChange = now + 8000 + rnd.nextInt(12000);
        }

        if (now >= nextWormCheck) {
            worm = !worm;
            wormPhase = 0;
            wormUntil = now + (worm ? 4000 + rnd.nextInt(4000) : 12000 + rnd.nextInt(12000));
            nextWormCheck = wormUntil;
        }
        if (worm && now > wormUntil) worm = false;
    }

    /** 当前实际速度（叠加随机倍率 / 蠕动） */
    private float effSpeed() {
        float sp = speed * speedMul;
        if (worm) {
            wormPhase += 0.012f;
            float pulse = (float) Math.max(0, Math.sin(wormPhase));
            sp *= 0.12f + 0.88f * pulse * pulse;           // 一拱一拱，幅度平滑
        }
        return sp;
    }

    private final Runnable bounce = new Runnable() {
        public void run() {
            if (crawling && !dragging && !falling && !wantDrink) {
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
        if (suppressed) {                 // 挂起时不推进动画/不移动
            postOnAnimation(this);
            return;
        }
        long now = System.nanoTime();
        long dt = Math.min(64, Math.max(1, (now - lastTickNs) / 1_000_000L));
        lastTickNs = now;

        if (falling) {
            float sec = dt / 1000f;
            vy += 2600f * sec;                       // 重力
            posX += vx * sec;
            posY += vy * sec;
            spin += spinV * sec;
            spinV *= (1f - 0.6f * sec);              // 翻滚慢慢停

            int maxX = Math.max(0, host.screenW() - winW);
            if (posX < 0) { posX = 0; vx = -vx * 0.55f; spinV = -spinV * 0.6f; }
            else if (posX > maxX) { posX = maxX; vx = -vx * 0.55f; spinV = -spinV * 0.6f; }

            int bottom = host.screenH() - winH;
            if (posY >= bottom) {
                posY = bottom;
                vx *= 0.72f;                         // 落地摩擦
                if (Math.abs(vy) > 320) {
                    vy = -vy * 0.45f;                // 弹一下
                    spinV *= 0.5f;
                } else {
                    vy = 0;
                    falling = false;
                    spin = 0;
                    spinV = 0;
                    edge = 0;
                    rot = 0;
                    t = clamp(posX, 0, perimeterBottom());
                    playRandomOf("shake_1", "shake_2", "shake_3");
                    dizzyUntil = System.currentTimeMillis() + 1600;   // 眩晕星星
                    afterClip = resumeCrawl;
                    postDelayed(resumeCrawl, 1200);
                }
            }
            host.moveWindow(Math.round(posX), Math.round(posY));
            advance(dt);
        } else if (crawling && !dragging) {
            advance(dt);
            tickTimers();
            t += dir * effSpeed() * (dt / 1000f);
            // 走到拐角：换边（窗口宽高可能随朝向互换，所以每次都用新的边长判断）
            int guard = 0;
            while (guard++ < 8) {
                applyRotation(rotForEdge(edge));
                float len = edgeLen();
                if (t >= 0 && t < len) break;
                if (t >= len) {
                    // 正向越过终点：余量直接作为下一条边的 t（都是从拐角起算）
                    t -= len;
                    edge = (edge + 1) % 4;
                } else {
                    // 反向越过起点：要换到「上一条边」，而且 t 要从它的**末端**往回退
                    // （之前直接 t += len，把当前边的长度套到上一条边上，所以顺时针会瞬移）
                    edge = (edge + 3) % 4;
                    applyRotation(rotForEdge(edge));
                    float prevLen = edgeLen();
                    t = prevLen + t;          // t 为负，等价于 prevLen - |t|
                }
            }
            place();
        } else {
            advance(dt);
        }

        tickLerp();
        invalidate();
        postOnAnimation(this);
    }

    // ───────────── 位置 ─────────────

    private float perimeterBottom() { return Math.max(1, host.screenW() - winW); }
    private float perimeterSide() { return Math.max(1, host.screenH() - winH); }

    /** 当前这条边的长度 */
    private float edgeLen() { return (edge == 0 || edge == 2) ? perimeterBottom() : perimeterSide(); }

    private static int rotForEdge(int edge) {
        switch (edge) {
            case 0: return 0;      // 底边：正立
            case 1: return 270;    // 右边：脚朝右，头朝左
            case 2: return 180;    // 顶边：倒挂
            default: return 90;    // 左边：脚朝左，头朝右
        }
    }

    /** 按 edge + t 把窗口摆到位；朝向变了先把窗口宽高换过来。 */
    private void place() {
        if (dragging) return;
        applyRotation(rotForEdge(edge));

        t = clamp(t, 0, edgeLen());
        float lb = perimeterBottom(), lr = perimeterSide();
        float x, y;
        switch (edge) {
            case 0:  x = t;             y = host.screenH() - winH; break;   // 底边：左→右
            case 1:  x = host.screenW() - winW; y = lr - t;        break;   // 右边：下→上
            case 2:  x = lb - t;        y = 0;                     break;   // 顶边：右→左
            default: x = 0;             y = t;                     break;   // 左边：上→下
        }
        if (lastPlacedEdge != -1 && lastPlacedEdge != edge) {
            // 换了条边：窗口宽高互换了，直接跳会瞬移 → 用 150ms 滑过去
            lerpFromX = posX;
            lerpFromY = posY;
            lerpToX = x;
            lerpToY = y;
            lerpStart = System.nanoTime();
            lerpDur = 150_000_000L;
            lastPlacedEdge = edge;
            return;                    // 这一帧不直接摆，交给 tickLerp
        }
        lastPlacedEdge = edge;
        if (lerpDur > 0) {
            lerpToX = x;               // 滑行中只更新终点，位置由 tickLerp 推
            lerpToY = y;
            return;
        }

        posX = x;
        posY = y;
        int ix = Math.round(x), iy = Math.round(y);
        if (ix != lastWinX || iy != lastWinY) {      // 像素没变就不惊动系统
            lastWinX = ix;
            lastWinY = iy;
            host.moveWindow(ix, iy);
        }
    }

    /** 朝向变化时把窗口宽高换过来（精灵转 90° 后宽高互换）。 */
    private void applyRotation(int newRot) {
        // 窗口是正方形，旋转不用改宽高 —— 换边时位置天然连续，不会瞬移
        rot = newRot;
    }

    /** 换边时把窗口位置从旧点滑到新点 */
    private void tickLerp() {
        if (lerpDur <= 0) return;
        long t0 = System.nanoTime() - lerpStart;
        float k = Math.min(1f, t0 / (float) lerpDur);
        k = k * k * (3 - 2 * k);                 // smoothstep
        float nx = lerpFromX + (lerpToX - lerpFromX) * k;
        float ny = lerpFromY + (lerpToY - lerpFromY) * k;
        host.moveWindow(Math.round(nx), Math.round(ny));
        posX = nx;
        posY = ny;
        if (k >= 1f) lerpDur = 0;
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

        Bitmap sheet = sheetFor(cur);
        if (sheet.getWidth() != cur.sheet.getWidth() || sheet.getHeight() != cur.sheet.getHeight()) {
            // 预缩图：源矩形按同样比例换算
            float sx = (float) sheet.getWidth() / cur.sheet.getWidth();
            float sy = (float) sheet.getHeight() / cur.sheet.getHeight();
            srcRect.set(Math.round(srcRect.left * sx), Math.round(srcRect.top * sy),
                    Math.round(srcRect.right * sx), Math.round(srcRect.bottom * sy));
        }
        float sink = 0f;
        if (cut > 0 && crawlClips.contains(cur.id)) {
            sink = cut * drawH;      // 只对爬行态生效，交互时完整露出
            dstRect.offset(0, sink);
        }
        canvas.save();
        canvas.rotate(rot + spin, vw / 2f, vh / 2f);
        canvas.drawBitmap(sheet, srcRect, dstRect, paint);
        canvas.restore();

        drawDizzyStars(canvas, vw, vh);
    }

    /** 摔下来之后脑袋周围转的小星星 */
    private void drawDizzyStars(Canvas canvas, int vw, int vh) {
        long left = dizzyUntil - System.currentTimeMillis();
        if (left <= 0) return;
        float progress = 1f - left / 1600f;              // 0→1
        float alpha = left > 400 ? 1f : left / 400f;      // 最后 0.4 秒淡出
        float cx = vw / 2f;
        float cy = vh / 2f;
        float rx = vw * 0.32f;
        float ry = vh * 0.10f;
        float size = Math.max(8f, vw * 0.055f);
        starPaint.setStyle(android.graphics.Paint.Style.FILL);
        starPaint.setColor(0xFFFFD54F);
        starPaint.setAlpha((int) (255 * alpha));
        int n = 3;
        for (int i = 0; i < n; i++) {
            double a = progress * Math.PI * 4 + i * (2 * Math.PI / n);
            float x = (float) (cx + Math.cos(a) * rx);
            float y = (float) (cy + Math.sin(a) * ry - vh * 0.28f);
            float sz = size * (0.75f + 0.25f * (float) Math.sin(a * 2));
            canvas.save();
            canvas.translate(x, y);
            canvas.rotate((float) Math.toDegrees(a));
            starPath.reset();
            for (int k = 0; k < 10; k++) {
                double ang = -Math.PI / 2 + k * Math.PI / 5;
                float r = (k % 2 == 0) ? sz : sz * 0.42f;
                float px = (float) (Math.cos(ang) * r);
                float py = (float) (Math.sin(ang) * r);
                if (k == 0) starPath.moveTo(px, py);
                else starPath.lineTo(px, py);
            }
            starPath.close();
            canvas.drawPath(starPath, starPaint);
            canvas.restore();
        }
    }

    // ───────────── 触摸 ─────────────

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float rx = e.getRawX(), ry = e.getRawY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downRawX = rx;
                downRawY = ry;
                lastRawX = rx;
                lastRawY = ry;
                lastMoveMs = System.currentTimeMillis();
                flingVy = 0;
                flingVx = 0;
                if (vt != null) vt.recycle();
                vt = android.view.VelocityTracker.obtain();
                vt.addMovement(e);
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
                if (vt != null) vt.addMovement(e);
                if (dragging) {
                    long nowMs = System.currentTimeMillis();
                    long d = Math.max(1, nowMs - lastMoveMs);
                    flingVy = (ry - lastRawY) / (d / 1000f);
                    flingVx = (rx - lastRawX) / (d / 1000f);
                    lastRawX = rx;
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
                    float upVx = flingVx, upVy = flingVy;
                    if (vt != null) {
                        vt.addMovement(e);
                        vt.computeCurrentVelocity(1000, 12000f);
                        upVx = vt.getXVelocity();
                        upVy = vt.getYVelocity();
                        vt.recycle();
                        vt = null;
                    }
                    // 甩出去：横向保留原方向，纵向以系统采样为准（向上扔也能飞起来）
                    vx = Math.max(-2600, Math.min(2600, upVx));
                    vy = Math.max(-2600, Math.min(4000, upVy));
                    spinV = Math.max(-620, Math.min(620, upVx * 0.14f));
                    removeCallbacks(bounce);
                } else {
                    onTap();
                }
                return true;
            }
        }
        return super.onTouchEvent(e);
    }

    /** 摇一摇手机 → 把她从边上晃下来 */
    public void shakeOff() {
        if (!crawling || dragging || falling) return;
        removeCallbacks(bounce);
        removeCallbacks(resumeCrawl);
        crawling = false;
        rot = 0;
        playRandomOf("shake_3", "shake_1", "thirsty");
        postDelayed(new Runnable() {
            public void run() {
                if (!dragging && !falling) {
                    falling = true;
                    vy = -260f - rnd.nextInt(180);                       // 先往上弹一点
                    vx = (rnd.nextBoolean() ? 1 : -1) * (280 + rnd.nextInt(420));  // 随机横向甩出
                    spin = 0;
                    spinV = (rnd.nextBoolean() ? 1 : -1) * (200 + rnd.nextInt(420)); // 翻滚速度
                }
            }
        }, 160);
    }

    private void onTap() {
        if (dragging || falling) return;
        if (wantDrink) {                 // 想喝酒的时候点她 = 共饮
            drinkNow();
            return;
        }
        if (!crawling) return;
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
