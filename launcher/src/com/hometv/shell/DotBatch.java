package com.hometv.shell;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.Build;

/** Many soft round dots, each with its own size and colour, drawn in one call without allocations. */
final class DotBatch {
    /** Before Android 10 a hardware canvas cannot draw textured triangles. */
    static final boolean WORKS = Build.VERSION.SDK_INT >= 29;

    private static final int SPRITE = 32;    // bitmap of a single dot with a soft halo
    private static final float HALO = 2.6f;  // halo width relative to the dot itself

    private final float[] corners, texture;
    private final int[] colors;
    private final short[] triangles;
    private final Paint sprite = new Paint(Paint.FILTER_BITMAP_FLAG);

    DotBatch(int dots) {
        corners = new float[dots * 8];
        texture = new float[dots * 8];
        colors = new int[dots * 4];
        triangles = new short[dots * 6];
        for (int i = 0; i < dots; i++) {
            int v = i * 8, q = i * 6, b = i * 4;
            texture[v + 2] = texture[v + 4] = texture[v + 5] = texture[v + 7] = SPRITE;
            triangles[q] = (short) b; triangles[q + 1] = (short) (b + 1); triangles[q + 2] = (short) (b + 2);
            triangles[q + 3] = (short) b; triangles[q + 4] = (short) (b + 2); triangles[q + 5] = (short) (b + 3);
        }
        sprite.setShader(new BitmapShader(dot(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
    }

    void set(int i, float x, float y, float diameter, int color) {
        float h = diameter * HALO * 0.5f;
        int v = i * 8, q = i * 4;
        corners[v] = x - h; corners[v + 1] = y - h;
        corners[v + 2] = x + h; corners[v + 3] = y - h;
        corners[v + 4] = x + h; corners[v + 5] = y + h;
        corners[v + 6] = x - h; corners[v + 7] = y + h;
        colors[q] = colors[q + 1] = colors[q + 2] = colors[q + 3] = color;
    }

    void draw(Canvas c) {
        c.drawVertices(Canvas.VertexMode.TRIANGLES, corners.length, corners, 0, texture, 0, colors, 0,
                triangles, 0, triangles.length, sprite);
    }

    /** Colour between a and b, all four channels at once. */
    static int blend(int a, int b, float t) {
        int k = (int) (t * 256f), j = 256 - k;
        int rb = (((a & 0xFF00FF) * j + (b & 0xFF00FF) * k) >>> 8) & 0xFF00FF;
        int ag = (((a >>> 8) & 0xFF00FF) * j + ((b >>> 8) & 0xFF00FF) * k) & 0xFF00FF00;
        return ag | rb;
    }

    /** Solid centre with a faint halo to the edge. */
    private static Bitmap dot() {
        int n = SPRITE;
        int[] px = new int[n * n];
        float mid = (n - 1) / 2f, core = n / 2f / HALO, edge = n / 2f;
        for (int i = 0; i < px.length; i++) {
            float dx = i % n - mid, dy = i / n - mid;
            float d = (float) Math.sqrt(dx * dx + dy * dy), a;
            if (d <= core - 0.6f) a = 1f;
            else if (d <= core + 0.6f) a = 1f - (d - core + 0.6f) / 1.2f * 0.84f;
            else {
                float k = 1f - (d - core) / (edge - core);
                a = k > 0f ? 0.16f * k * k : 0f;
            }
            px[i] = (Math.round(a * 255f) << 24) | 0xFFFFFF;
        }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888);
    }
}
