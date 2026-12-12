package ru.mozgnet.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/**
 * v1.4: «голограмма» поверх экрана — стекло старого терминала, как в Pip-Boy (Fallout 3).
 * Слой только рисует и не перехватывает касания. Экран под ним (WebView) окрашивается в зелёный
 * монохром фильтром слоя ({@link #tint}); сверху — строки развёртки, бегущая полоса, свечение,
 * затемнение по краям, блик на стекле и лёгкое мерцание.
 */
public class HoloView extends View {
    private final Paint line = new Paint();
    private final Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint vig = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glare = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint();
    private final Paint flick = new Paint();
    private int w, h;
    private final long t0 = SystemClock.uptimeMillis();
    private boolean running;

    public HoloView(Context c) {
        super(c);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        line.setColor(0x2A000000);
        glow.setColor(0x0633FF99);
        flick.setColor(0xFF000000);
    }

    /** Зелёный монохром «люминофора»: яркость -> зелёный, немного синего, почти без красного. */
    public static Paint tint() {
        float r = 0.299f, g = 0.587f, b = 0.114f;
        ColorMatrix m = new ColorMatrix(new float[]{
                0.12f * r, 0.12f * g, 0.12f * b, 0, 0,
                1.30f * r, 1.30f * g, 1.30f * b, 0, -6,
                0.50f * r, 0.50f * g, 0.50f * b, 0, -2,
                0, 0, 0, 1, 0});
        Paint p = new Paint();
        p.setColorFilter(new ColorMatrixColorFilter(m));
        return p;
    }

    @Override
    protected void onSizeChanged(int nw, int nh, int ow, int oh) {
        w = nw;
        h = nh;
        if (w <= 0 || h <= 0) return;
        float rad = (float) Math.hypot(w, h) * 0.62f;
        vig.setShader(new RadialGradient(w / 2f, h / 2f, rad,
                new int[]{0x00000000, 0x00000000, 0x55000000, 0xB0000000},
                new float[]{0f, 0.55f, 0.85f, 1f}, Shader.TileMode.CLAMP));
        glare.setShader(new LinearGradient(0, 0, w * 0.75f, h * 0.45f,
                new int[]{0x17FFFFFF, 0x08FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        running = true;
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDetachedFromWindow() {
        running = false;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas c) {
        if (w <= 0 || h <= 0) return;
        float t = (SystemClock.uptimeMillis() - t0) / 1000f;
        // свечение люминофора
        c.drawRect(0, 0, w, h, glow);
        // строки развёртки: тёмная линия каждые 3 px
        for (int y = 0; y < h; y += 3) c.drawRect(0, y, w, y + 1, line);
        // бегущая полоса развёртки — проходит экран за 6 с
        float by = ((t / 6f) % 1f) * (h + 240) - 120;
        band.setShader(new LinearGradient(0, by - 120, 0, by + 120,
                new int[]{0x0033FF99, 0x1A66FFB2, 0x0033FF99}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, by - 120, w, by + 120, band);
        // затемнение по краям (выпуклое стекло) и блик
        c.drawRect(0, 0, w, h, vig);
        c.drawRect(0, 0, w, h, glare);
        // мерцание: едва заметное, иногда — короткий провал яркости
        double f = Math.sin(t * 52.0) * 0.5 + Math.sin(t * 7.3) * 0.5;
        int a = (int) (6 + 6 * f);
        if (((int) (t * 10)) % 97 == 0) a += 22;
        flick.setAlpha(Math.max(0, Math.min(60, a)));
        c.drawRect(0, 0, w, h, flick);
        if (running) postInvalidateDelayed(66);   // ~15 кадров/с — бережём батарею
    }
}
