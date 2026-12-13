package com.dsh.pet;

import android.graphics.Bitmap;

/** 一段序列帧动画：一张横向/网格排布的雪碧图 + 每帧时长。 */
public class Clip {
    public final String id;
    public final int fw, fh, cols, count;
    public final int[] dur;
    public Bitmap sheet;

    public Clip(String id, int fw, int fh, int cols, int count, int[] dur) {
        this.id = id;
        this.fw = fw;
        this.fh = fh;
        this.cols = cols;
        this.count = count;
        this.dur = dur;
    }

    public int totalMs() {
        int s = 0;
        for (int d : dur) s += d;
        return s;
    }

    /** 第 i 帧在雪碧图里的矩形（% cols 换行）。 */
    public void frameRect(int i, android.graphics.Rect out) {
        int idx = i % count;
        int col = idx % cols;
        int row = idx / cols;
        out.set(col * fw, row * fh, col * fw + fw, row * fh + fh);
    }

    /** 某些雪碧图帧数不是 cols 的整数倍，行数按向上取整。 */
    public int rows() {
        return (count + cols - 1) / cols;
    }
}
