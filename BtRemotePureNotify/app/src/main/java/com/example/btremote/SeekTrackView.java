package com.example.btremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

/**
 * 自绘进度条：轨道、绿色进度、小长方形滑块全部用同一套坐标绘制，
 * 滑块中心 == 进度末端 == 手指位置，从根上保证三者对齐。
 * 不依赖 SeekBar / ProgressBar 的 drawable 机制（那两套机制各自有 inset/thumbOffset 内缩，导致错位）。
 */
public class SeekTrackView extends View {

    public interface Listener {
        void onProgressChanged(int value, boolean fromUser);
        void onStartTrackingTouch();
        void onStopTrackingTouch(int value);
    }

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markPaint = new Paint(Paint.ANTI_ALIAS_FLAG);  // 目标位置红色竖线
    private final RectF rect = new RectF();

    private int max = 1000;
    private int progress = 0;
    private boolean dragging = false;
    private Listener listener;

    // 拖动目标标记：拖动中/跳转中显示红竖线，进度到位后渐隐
    private int markTarget = -1;      // 目标 progress；<0 表示不显示
    private int markAlpha = 255;      // 竖线透明度，渐隐用
    private boolean fading = false;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable fadeTick = new Runnable() {
        @Override public void run() {
            markAlpha -= 26;                 // 约 10 帧渐隐完（~400ms）
            if (markAlpha <= 0) {
                markAlpha = 0;
                markTarget = -1;
                fading = false;
                invalidate();
            } else {
                invalidate();
                ui.postDelayed(this, 40);
            }
        }
    };
    // 兜底：松手后若进度迟迟没到位（跳转失败/协议限制），最多 6 秒后强制渐隐标记
    private final Runnable markTimeout = () -> {
        if (markTarget >= 0 && !fading && !dragging) {
            fading = true;
            markAlpha = 255;
            ui.removeCallbacks(fadeTick);
            ui.postDelayed(fadeTick, 40);
        }
    };

    private float density = 1f;
    private float trackHalfH;   // 轨道半高
    private float thumbW, thumbH;

    public SeekTrackView(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        trackHalfH = dp(3);     // 轨道总高 6dp
        thumbW = dp(7);         // 滑块宽 7dp
        thumbH = dp(22);        // 滑块高 22dp
        bgPaint.setColor(0xFF5A5A5A);
        fgPaint.setColor(0xFF66BB6A);
        thumbPaint.setColor(0xFFECEFF4);
        markPaint.setColor(0xFFFF5252);      // 红色目标标记
        markPaint.setStrokeWidth(dp(2));
        setClickable(true);
    }

    private float dp(float v) { return v * density; }

    public void setMax(int m) { max = m <= 0 ? 1 : m; }
    public int getMax() { return max; }
    public void setProgress(int p) {
        progress = Math.max(0, Math.min(max, p));
        // 真实进度滚动到目标标记附近 → 开始渐隐红竖线
        if (markTarget >= 0 && !dragging && !fading && Math.abs(progress - markTarget) <= max * 0.02f) {
            fading = true;
            markAlpha = 255;
            ui.removeCallbacks(markTimeout);
            ui.removeCallbacks(fadeTick);
            ui.postDelayed(fadeTick, 120);   // 到位后稍停一下再渐隐，让用户看清
        }
        invalidate();
    }
    public int getProgress() { return progress; }
    public void setListener(Listener l) { listener = l; }

    // 进度 0..max 映射到轨道上 x 坐标：左内缩半个滑块宽，右内缩半个滑块宽
    private float trackLeft() { return thumbW / 2f; }
    private float trackRight() { return getWidth() - thumbW / 2f; }

    private int xToProgress(float x) {
        float span = trackRight() - trackLeft();
        if (span <= 0) return 0;
        float ratio = (x - trackLeft()) / span;
        if (ratio < 0) ratio = 0;
        if (ratio > 1) ratio = 1;
        return Math.round(ratio * max);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float cy = h / 2f;
        float l = trackLeft(), r = trackRight();

        // 灰色底轨
        rect.set(l, cy - trackHalfH, r, cy + trackHalfH);
        canvas.drawRoundRect(rect, trackHalfH, trackHalfH, bgPaint);

        // 绿色进度：终点就是滑块中心
        float px = l + (r - l) * (progress / (float) max);
        if (px > l) {
            rect.set(l, cy - trackHalfH, px, cy + trackHalfH);
            canvas.drawRoundRect(rect, trackHalfH, trackHalfH, fgPaint);
        }

        // 拖动/跳转目标：红色细竖线（画在滑块之上），随时间渐隐
        if (markTarget >= 0 && markAlpha > 0) {
            float mx = l + (r - l) * (markTarget / (float) max);
            markPaint.setAlpha(markAlpha);
            canvas.drawLine(mx, cy - thumbH / 2f, mx, cy + thumbH / 2f, markPaint);
        }

        // 小长方形滑块：中心 = px
        rect.set(px - thumbW / 2f, cy - thumbH / 2f, px + thumbW / 2f, cy + thumbH / 2f);
        canvas.drawRoundRect(rect, dp(3), dp(3), thumbPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int value = xToProgress(ev.getX());
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                fading = false;
                ui.removeCallbacks(fadeTick);
                getParent().requestDisallowInterceptTouchEvent(true);
                progress = value;
                markTarget = value;      // 拖动中红竖线跟随手指
                markAlpha = 255;
                invalidate();
                if (listener != null) listener.onStartTrackingTouch();
                if (listener != null) listener.onProgressChanged(progress, true);
                break;
            case MotionEvent.ACTION_MOVE:
                if (dragging) {
                    progress = value;
                    markTarget = value;
                    markAlpha = 255;
                    invalidate();
                    if (listener != null) listener.onProgressChanged(progress, true);
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    dragging = false;
                    progress = value;
                    markTarget = value;   // 松手后红竖线留在目标位置，等进度到位再渐隐
                    markAlpha = 255;
                    ui.removeCallbacks(markTimeout);
                    ui.postDelayed(markTimeout, 6000);
                    invalidate();
                    if (listener != null) listener.onStopTrackingTouch(progress);
                }
                break;
        }
        return true;
    }
}
