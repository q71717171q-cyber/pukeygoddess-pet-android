package com.dsh.pet;

import android.app.Notification;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.IBinder;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

/** 前台服务 + 悬浮窗宿主。 */
public class PetService extends Service implements PetView.Host, SensorEventListener {

    public static final String ACTION_STOP = "com.dsh.pet.STOP";
    public static final String ACTION_TASK_SWIPED = "com.dsh.pet.TASK_SWIPED";
    public static final String ACTION_APPLY = "com.dsh.pet.APPLY";       // 设置实时生效
    public static final String ACTION_SHAKE = "com.dsh.pet.SHAKE";       // 通知栏：摇一下
    public static final String ACTION_SETTINGS = "com.dsh.pet.SETTINGS"; // 通知栏：设置
    private static final String CH_ID = "pet_v2";     // 换 ID 才能改重要性（旧的 MIN 看不到按钮）

    private WindowManager wm;
    private FrameLayout root;
    private PetView pet;
    private WindowManager.LayoutParams lp;
    private int screenW, screenH;
    private SensorManager sensors;
    private boolean exiting;
    private boolean hiddenForVideo;
    private boolean offscreenMove;      // 允许把窗口挪到屏外（绕过夹取）
    private android.os.Handler poller;
    private final Runnable pollTask = new Runnable() {
        public void run() {
            try { checkForeground(); } catch (Throwable ignored) { }
            if (poller != null) poller.postDelayed(this, 2000);
        }
    };

    /** 常见视频/直播 App 的包名关键字 */
    private static final String[] VIDEO_HINTS = {
            "douyin", "aweme", "kuaishou", "gifshow", "bilibili", "bili",
            "iqiyi", "qiyi", "youku", "tudou", "qqvideo", "tencentvideo", "mgtv",
            "sohu", "le", "letv", "pptv", "migu", "youtube", "netflix", "vk", "video", "player"
    };
    private long lastShakeAt;
    private int shakeCount;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        startForeground(1, buildNotification());
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;
    }

    /** 真正把宠物挂到屏幕上；只有「让她出来」才会走这里 */
    private void ensureStarted() {
        if (pet != null) return;

        SharedPreferences sp = getSharedPreferences("pet", MODE_PRIVATE);
        float scale = sp.getFloat("scale", 0.16f);
        if (scale < 0.10f) {
            scale = 0.16f;
            sp.edit().putFloat("scale", scale).apply();
        }
        float speed = sp.getFloat("speed", 120f);
        float cut = sp.getFloat("cut", 0f);

        pet = new PetView(this, this);
        pet.setWidthFraction(scale);
        pet.setSpeed(speed);
        pet.setCut(cut);
        pet.load();

        root = new FrameLayout(this);
        root.addView(pet, new FrameLayout.LayoutParams(-1, -1));

        lp = new WindowManager.LayoutParams(
                pet.winW(), pet.winH(),
                Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = screenH - pet.winH();
        wm.addView(root, lp);

        pet.start();

        if (poller == null) {
            poller = new android.os.Handler(getMainLooper());
            poller.postDelayed(pollTask, 1500);
        }

        sensors = (SensorManager) getSystemService(SENSOR_SERVICE);
        if (sensors != null) {
            Sensor acc = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (acc != null) sensors.registerListener(this, acc, SensorManager.SENSOR_DELAY_GAME);
        }
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH_ID, "桌宠", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
        }

        android.app.PendingIntent shakePi = android.app.PendingIntent.getService(this, 2,
                new Intent(this, PetService.class).setAction(ACTION_SHAKE),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
        android.app.PendingIntent setPi = android.app.PendingIntent.getActivity(this, 3,
                new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
        android.app.PendingIntent stopPi = android.app.PendingIntent.getService(this, 1,
                new Intent(this, PetService.class).setAction(ACTION_STOP),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_ID)
                : new Notification.Builder(this);
        b.setContentTitle("桌宠梵醺儿在爬")
                .setContentText("摇一下 / 设置 / 收起")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setStyle(new Notification.BigTextStyle().bigText(
                        "她在屏幕边上爬。\n【摇一下】把她晃下来\u3000【设置】打开设置页\u3000【收起】放她走"))
                .addAction(android.R.drawable.ic_menu_compass, "摇一下", shakePi)
                .addAction(android.R.drawable.ic_menu_manage, "设置", setPi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "收起", stopPi);
        return b.build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;

        // 「收起」但宠物还没出来：什么都不做，直接结束（别再播一遍退场）
        if ((ACTION_STOP.equals(action) || ACTION_TASK_SWIPED.equals(action)) && pet == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        // 设置实时生效（服务没跑就直接忽略）
        if (ACTION_APPLY.equals(action)) {
            if (pet == null) { stopSelf(); return START_NOT_STICKY; }
            if (intent.hasExtra("scale")) pet.applyWidthFraction(intent.getFloatExtra("scale", 0.16f));
            if (intent.hasExtra("speed")) pet.setSpeed(intent.getFloatExtra("speed", 120f));
            if (intent.hasExtra("cut")) pet.setCut(intent.getFloatExtra("cut", 0f));
            return START_STICKY;
        }
        if (ACTION_SHAKE.equals(action)) {
            if (pet != null) pet.shakeOff();
            else stopSelf();
            return START_STICKY;
        }
        if (ACTION_SETTINGS.equals(action)) {
            Intent i = new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
            return START_STICKY;
        }

        // 正常启动
        if (action == null) {
            ensureStarted();
        }

        if (intent != null && ACTION_TASK_SWIPED.equals(intent.getAction()) && !exiting) {
            exiting = true;
            if (pet != null) {
                pet.playExit(new Runnable() {
                    public void run() { stopSelf(); }
                });
            } else {
                stopSelf();
            }
            new android.os.Handler(getMainLooper()).postDelayed(new Runnable() {
                public void run() { stopSelf(); }
            }, 5000);
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction()) && !exiting) {
            exiting = true;
            if (pet != null) {
                pet.playExit(new Runnable() {          // 先播退场动画，再真正退出
                    public void run() { stopSelf(); }
                });
            } else {
                stopSelf();
            }
        }
        return START_STICKY;
    }

    /** 从最近任务里划掉时，也先播完退场动画再走 */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (!exiting) {
            exiting = true;
            if (pet != null) {
                pet.playExit(new Runnable() {
                    public void run() { stopSelf(); }
                });                       // 正常速度播退场
            } else {
                stopSelf();
            }
            // 保险：系统可能很快就回收进程，最多等 2.5 秒
            new android.os.Handler(getMainLooper()).postDelayed(new Runnable() {
                public void run() { stopSelf(); }
            }, 5000);
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        if (e.sensor.getType() != Sensor.TYPE_ACCELEROMETER) return;
        float x = e.values[0], y = e.values[1], z = e.values[2];
        double g = Math.sqrt(x * x + y * y + z * z);
        double swing = Math.abs(g - 9.81);
        if (swing < 13) return;                    // 正常走动、放桌上都到不了这个值
        long now = System.currentTimeMillis();
        if (now - lastShakeAt > 600) shakeCount = 0;   // 两次晃动之间的窗口
        lastShakeAt = now;
        shakeCount++;
        if (shakeCount >= 2 && pet != null) {          // 连续晃两下才算，防误触
            shakeCount = 0;
            pet.shakeOff();
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    /** 看前台是不是视频类 App，是就把她藏起来（不动服务，只改可见性） */
    private void checkForeground() {
        if (pet == null || root == null) return;
        boolean enabled = getSharedPreferences("pet", MODE_PRIVATE).getBoolean("autohide", true);
        if (!enabled) {
            if (hiddenForVideo) { hiddenForVideo = false; pet.setSuppressed(false); pet.resumeOnEdge(); }
            return;
        }
        String pkg = currentForegroundPackage();
        boolean video = false;
        if (pkg == null) {
            // 查不到就认为不在视频里，别把她一直藏起来
            if (hiddenForVideo) { hiddenForVideo = false; pet.setSuppressed(false); pet.resumeOnEdge(); }
            return;
        }
        if (!pkg.equals(getPackageName())) {
            String low = pkg.toLowerCase();
            for (String hint : VIDEO_HINTS) {
                if (low.contains(hint)) { video = true; break; }
            }
        }
        if (video != hiddenForVideo) {
            hiddenForVideo = video;
            if (video) {
                pet.setSuppressed(true);
                // 把窗口挪到屏幕外：不要用 GONE，否则系统可能冻结进程，检测就停了
                offscreenMove = true;
                moveWindow(-wOff(), -hOff());
                offscreenMove = false;
            } else {
                pet.setSuppressed(false);
                pet.resumeOnEdge();
            }
        }
    }

    private int wOff() { return (pet != null ? pet.winW() : 600) * 3; }
    private int hOff() { return (pet != null ? pet.winH() : 600) * 3; }

    private String currentForegroundPackage() {
        try {
            android.app.usage.UsageStatsManager usm =
                    (android.app.usage.UsageStatsManager) getSystemService(USAGE_STATS_SERVICE);
            if (usm == null) return null;
            long now = System.currentTimeMillis();
            android.app.usage.UsageEvents ev = usm.queryEvents(now - 15000, now);
            android.app.usage.UsageEvents.Event e = new android.app.usage.UsageEvents.Event();
            String last = null;
            while (ev != null && ev.hasNextEvent()) {
                ev.getNextEvent(e);
                if (e.getEventType() == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    last = e.getPackageName();
                }
            }
            if (last != null) return last;
            // 事件拿不到（部分 ROM 不记 MOVE_TO_FOREGROUND）→ 用最近使用记录兜底
            java.util.List<android.app.usage.UsageStats> list =
                    usm.queryUsageStats(android.app.usage.UsageStatsManager.INTERVAL_DAILY, now - 60000, now);
            if (list != null) {
                long best = -1;
                String bestPkg = null;
                for (android.app.usage.UsageStats us : list) {
                    if (us.getLastTimeUsed() > best) { best = us.getLastTimeUsed(); bestPkg = us.getPackageName(); }
                }
                return bestPkg;
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public void onDestroy() {
        if (poller != null) { poller.removeCallbacksAndMessages(null); poller = null; }
        if (sensors != null) {
            try { sensors.unregisterListener(this); } catch (Exception ignored) { }
        }
        try {
            if (root != null && root.getParent() != null) wm.removeView(root);
        } catch (Exception ignored) { }
        root = null;
        pet = null;
        super.onDestroy();
    }

    // ── PetView.Host ─────────────────────────────────────────────

    @Override
    public void moveWindow(int x, int y) {
        if (lp == null) return;
        if (offscreenMove) {                     // 视频隐藏：直接挪出屏外，不夹取
            lp.x = x;
            lp.y = y;
            try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
            return;
        }
        if (lp.x == x && lp.y == y) return;      // 没变就不重建布局
        int w = lp.width > 0 ? lp.width : pet.winW();
        int h = lp.height > 0 ? lp.height : pet.winH();
        lp.x = Math.max(-w / 3, Math.min(screenW - w / 2, x));
        lp.y = Math.max(-h / 3, Math.min(screenH - h / 2, y));
        try {
            wm.updateViewLayout(root, lp);
        } catch (Exception ignored) { }
    }

    @Override
    public void resizeWindow(int w, int h) {
        if (lp == null || root == null) return;
        lp.width = Math.max(1, w);
        lp.height = Math.max(1, h);
        try {
            wm.updateViewLayout(root, lp);
        } catch (Exception ignored) { }
    }

    @Override
    public int screenW() { return screenW; }

    @Override
    public int screenH() { return screenH; }

    @Override
    public void requestExit() {
        stopSelf();
    }
}
