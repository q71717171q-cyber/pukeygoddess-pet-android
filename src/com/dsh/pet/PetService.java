package com.dsh.pet;

import android.app.Notification;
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
public class PetService extends Service implements PetView.Host {

    public static final String ACTION_STOP = "com.dsh.pet.STOP";
    private static final String CH_ID = "pet";

    private WindowManager wm;
    private FrameLayout root;
    private PetView pet;
    private WindowManager.LayoutParams lp;
    private int screenW, screenH;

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

        SharedPreferences sp = getSharedPreferences("pet", MODE_PRIVATE);
        float scale = sp.getFloat("scale", 0.16f);   // 相对屏幕宽度
        if (scale < 0.10f) {           // 1.1 之前是按高度存的（常见 0.08），升级后自动抬到 16%
            scale = 0.16f;
            sp.edit().putFloat("scale", scale).apply();
        }
        float speed = sp.getFloat("speed", 120f);

        pet = new PetView(this, this);
        pet.setWidthFraction(scale);
        pet.setSpeed(speed);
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
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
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
