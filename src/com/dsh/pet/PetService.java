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
    private static final String CH_ID = "pet";

    private WindowManager wm;
    private FrameLayout root;
    private PetView pet;
    private WindowManager.LayoutParams lp;
    private int screenW, screenH;
    private SensorManager sensors;
    private boolean exiting;
    private long lastShakeAt;
    private int shakeCount;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    /** 诊断日志：写进「内部存储/Download/pet.log」，你直接用文件管理器就能看 */
    private static final StringBuilder LOG_BUF = new StringBuilder();

    private void log(String msg) {
        String line = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
                .format(new java.util.Date()) + "  " + msg + "\n";
        synchronized (LOG_BUF) {
            LOG_BUF.append(line);
            if (LOG_BUF.length() > 16000) LOG_BUF.delete(0, LOG_BUF.length() - 16000);
            writeLogToDownload(LOG_BUF.toString());
        }
    }

    private void writeLogToDownload(String text) {
        try {
            android.content.ContentResolver cr = getContentResolver();
            android.net.Uri dir = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            // 先删掉旧的 pet.log（只能删自己写的）
            try (android.database.Cursor c = cr.query(dir, new String[]{"_id", "_display_name"},
                    null, null, null)) {
                if (c != null) {
                    while (c.moveToNext()) {
                        String name = c.getString(1);
                        if (name != null && name.startsWith("pet.log")) {
                            try { cr.delete(android.content.ContentUris.withAppendedId(dir, c.getLong(0)), null, null); }
                            catch (Exception ignored) { }
                        }
                    }
                }
            }
            android.content.ContentValues v = new android.content.ContentValues();
            v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "pet.log");
            v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    android.os.Environment.DIRECTORY_DOWNLOADS);
            android.net.Uri uri = cr.insert(dir, v);
            if (uri == null) return;
            java.io.OutputStream os = cr.openOutputStream(uri, "w");
            if (os != null) {
                os.write(text.getBytes("UTF-8"));
                os.close();
            }
        } catch (Throwable ignored) { }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        startForeground(1, buildNotification());
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;
        log("service created");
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
        log("service start (pet shown)");

        sensors = (SensorManager) getSystemService(SENSOR_SERVICE);
        if (sensors != null) {
            Sensor acc = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (acc != null) sensors.registerListener(this, acc, SensorManager.SENSOR_DELAY_GAME);
        }
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH_ID, "桌宠", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_ID)
                : new Notification.Builder(this);
        b.setContentTitle("桌宠樊醺儿在爬")
                .setContentText("点通知栏可以关掉她")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setOngoing(true);
        return b.build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;

        // 「收起」但宠物还没出来：什么都不做，直接结束（别再播一遍退场）
        if ((ACTION_STOP.equals(action) || ACTION_TASK_SWIPED.equals(action)) && pet == null) {
            log("stop ignored: pet not shown");
            stopSelf();
            return START_NOT_STICKY;
        }
        // 正常启动
        if (action == null) {
            ensureStarted();
        }

        if (intent != null && ACTION_TASK_SWIPED.equals(intent.getAction()) && !exiting) {
            log("ACTION_TASK_SWIPED");
            exiting = true;
            if (pet != null) {
                pet.playExit(new Runnable() {
                    public void run() { log("exit anim done (swiped)"); stopSelf(); }
                }, true);
            } else {
                stopSelf();
            }
            new android.os.Handler(getMainLooper()).postDelayed(new Runnable() {
                public void run() { stopSelf(); }
            }, 2500);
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
        log("onTaskRemoved, exiting=" + exiting);
        if (!exiting) {
            exiting = true;
            if (pet != null) {
                pet.playExit(new Runnable() {
                    public void run() { log("exit anim done"); stopSelf(); }
                }, true);                 // 划掉任务：2 倍速赶在进程被杀前播完
            } else {
                stopSelf();
            }
            // 保险：系统可能很快就回收进程，最多等 2.5 秒
            new android.os.Handler(getMainLooper()).postDelayed(new Runnable() {
                public void run() { stopSelf(); }
            }, 2500);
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

    @Override
    public void onDestroy() {
        log("service destroy");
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
