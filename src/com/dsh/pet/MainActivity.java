package com.dsh.pet;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

/** 设置页：开悬浮窗权限、启动/关闭桌宠、调大小和速度。 */
public class MainActivity extends Activity {

    private SharedPreferences sp;
    private TextView sizeLabel, speedLabel, cutLabel;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        sp = getSharedPreferences("pet", MODE_PRIVATE);

        int pad = dp(20);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView title = new TextView(this);
        title.setText("桌宠梵醺儿");
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER);
        root.addView(title, new LinearLayout.LayoutParams(-1, -2));

        TextView hint = new TextView(this);
        hint.setText("她会在屏幕四边爬来爬去，点她会有反应，按住可以拖走。\n需要「显示在其他应用上层」权限。");
        hint.setTextSize(14);
        hint.setPadding(0, pad / 2, 0, pad);
        root.addView(hint, new LinearLayout.LayoutParams(-1, -2));

        sizeLabel = new TextView(this);
        sizeLabel.setTextSize(14);
        root.addView(sizeLabel, new LinearLayout.LayoutParams(-1, -2));
        SeekBar size = new SeekBar(this);
        size.setMax(40);                       // 0.05 ~ 0.45
        size.setProgress(Math.round((sp.getFloat("scale", 0.16f) - 0.05f) * 100));
        root.addView(size, new LinearLayout.LayoutParams(-1, -2));

        speedLabel = new TextView(this);
        speedLabel.setTextSize(14);
        root.addView(speedLabel, new LinearLayout.LayoutParams(-1, -2));
        SeekBar speed = new SeekBar(this);
        speed.setMax(380);                     // 20 ~ 400 px/s
        speed.setProgress(Math.round(sp.getFloat("speed", 120f) - 20f));
        root.addView(speed, new LinearLayout.LayoutParams(-1, -2));

        cutLabel = new TextView(this);
        cutLabel.setTextSize(14);
        root.addView(cutLabel, new LinearLayout.LayoutParams(-1, -2));
        SeekBar cut = new SeekBar(this);
        cut.setMax(60);                        // 0 ~ 60%
        cut.setProgress(Math.round(sp.getFloat("cut", 0f) * 100));
        root.addView(cut, new LinearLayout.LayoutParams(-1, -2));

        Button go = new Button(this);
        go.setText("让她出来");
        go.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!canOverlay()) {
                    requestOverlay();
                    return;
                }
                Intent i = new Intent(MainActivity.this, PetService.class);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                else startService(i);
                Toast.makeText(MainActivity.this, "她来了", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(go, new LinearLayout.LayoutParams(-1, -2));

        Button stop = new Button(this);
        stop.setText("收起来");
        stop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                // 走 ACTION_STOP 才会播退场动画
                Intent i = new Intent(MainActivity.this, PetService.class);
                i.setAction(PetService.ACTION_STOP);
                startService(i);
            }
        });
        root.addView(stop, new LinearLayout.LayoutParams(-1, -2));

        Button bg = new Button(this);
        bg.setText("允许后台运行（防止被清理）");
        bg.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { requestIgnoreBattery(); }
        });
        root.addView(bg, new LinearLayout.LayoutParams(-1, -2));

        Button diag = new Button(this);
        diag.setText("查看诊断日志");
        diag.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showLog(); }
        });
        root.addView(diag, new LinearLayout.LayoutParams(-1, -2));

        Button perm = new Button(this);
        perm.setText("打开「显示在其他应用上层」权限");
        perm.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { requestOverlay(); }
        });
        root.addView(perm, new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);

        size.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean u) {
                float f = 0.05f + p / 100f;
                sp.edit().putFloat("scale", f).apply();
                sizeLabel.setText(String.format("大小：角色约占屏幕宽度 %.0f%%", f * 100));
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        speed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean u) {
                float f = 20f + p;
                sp.edit().putFloat("speed", f).apply();
                speedLabel.setText(String.format("爬行速度：%.0f px/s", f));
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });

        cut.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean u) {
                float f = p / 100f;
                sp.edit().putFloat("cut", f).apply();
                cutLabel.setText(cutText(f));
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        cutLabel.setText(cutText(sp.getFloat("cut", 0f)));

        sizeLabel.setText(String.format("大小：角色约占屏幕宽度 %.0f%%", sp.getFloat("scale", 0.16f) * 100));
        speedLabel.setText(String.format("爬行速度：%.0f px/s", sp.getFloat("speed", 120f)));

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    /** 被从最近任务划掉时，Activity 会以 isFinishing()==false 销毁 —— 这里通知服务播退场 */
    @Override
    protected void onDestroy() {
        try {
            if (!isFinishing() && !isChangingConfigurations()) {
                Intent i = new Intent(this, PetService.class);
                i.setAction(PetService.ACTION_TASK_SWIPED);
                startService(i);
            }
        } catch (Exception ignored) { }
        super.onDestroy();
    }

    private boolean canOverlay() {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this);
    }

    private void requestOverlay() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            Toast.makeText(this, "去设置里手动开启悬浮窗权限", Toast.LENGTH_LONG).show();
        }
    }

    private String cutText(float f) {
        if (f < 0.02f) return "偷瞄模式：关（整个人都露出来）";
        return String.format("偷瞄模式：裁掉下半身 %.0f%%（越大人越藏）", f * 100);
    }

    /** 把 Download/pet.log 显示出来（方便截图反馈） */
    private void showLog() {
        StringBuilder sb = new StringBuilder();
        try {
            android.net.Uri dir = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            try (android.database.Cursor c = getContentResolver().query(dir,
                    new String[]{"_id", "_display_name"}, null, null, null)) {
                boolean found = false;
                while (c != null && c.moveToNext()) {
                    String name = c.getString(1);
                    if (name == null || !name.startsWith("pet.log")) continue;
                    found = true;
                    android.net.Uri u = android.content.ContentUris.withAppendedId(dir, c.getLong(0));
                    try (java.io.InputStream in = getContentResolver().openInputStream(u)) {
                        java.io.BufferedReader r = new java.io.BufferedReader(
                                new java.io.InputStreamReader(in, "UTF-8"));
                        String line;
                        while ((line = r.readLine()) != null) sb.append(line).append('\n');
                    }
                }
                if (!found) sb.append("还没有日志。\n先让她出来，再划掉一次试试。");
            }
        } catch (Exception e) {
            sb.append("读日志失败：").append(e);
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(sb.toString());
        tv.setTextSize(12);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        int pad = dp(12);
        tv.setPadding(pad, pad, pad, pad);
        sv.addView(tv);
        new android.app.AlertDialog.Builder(this)
                .setTitle("诊断日志（Download/pet.log）")
                .setView(sv)
                .setPositiveButton("好", null)
                .show();
    }

    /** 申请「忽略电池优化」，让划掉任务/息屏后不容易被杀 */
    private void requestIgnoreBattery() {
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            Toast.makeText(this, "已经是允许后台运行的状态了", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
            return;
        } catch (Exception ignored) { }
        try {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            return;
        } catch (Exception ignored) { }
        try {   // 再退一步：应用详情页，手动找「电池」/「后台运行」
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            Toast.makeText(this, "请到设置里手动允许后台运行", Toast.LENGTH_LONG).show();
        }
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
