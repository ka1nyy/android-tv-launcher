package com.hometv.shell;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;

import java.util.Locale;

/**
 * «Сейчас играет» (Now Playing) screen: artwork on the left, title, artist and progress bar on the
 * right, blurred artwork as background. Drawn by a single View, no images or libraries.
 * Remote keys go to the iPhone: OK pauses, left/right skip tracks, up/down change volume.
 * While music plays, the artwork is made of dots that move with it (see {@link DotCover}); on pause
 * they melt back into the picture.
 * If lyrics are found (see {@link Lyrics}), the artwork moves left and large lines scroll on the
 * right as in Apple Music: the current line bright, the rest dimmed.
 */
public class NowPlayingActivity extends Activity implements AirPlayReceiver.Listener {

    private AirPlayReceiver air;
    private Stage stage;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        air = AirPlayReceiver.get(this);
        stage = new Stage(this);
        setContentView(stage);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) stage.setSystemUiVisibility(HomeActivity.FULL_SCREEN);
    }

    @Override
    protected void onStart() {
        super.onStart();
        air.listen(this);
        onAirPlay();
    }

    @Override
    protected void onStop() {
        super.onStop();
        air.unlisten(this);
        stage.removeCallbacks(closeIfGone);
    }

    private final Runnable closeIfGone = () -> {
        if (!air.connected) finish();
    };

    @Override
    public void onAirPlay() {
        stage.update();
        stage.removeCallbacks(closeIfGone);
        if (!air.connected) stage.postDelayed(closeIfGone, 1500);
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_SPACE:
                if (e.getRepeatCount() == 0) {
                    air.command(air.playing ? "pause" : "play");
                    stage.flash(getString(air.playing ? R.string.flash_pause : R.string.flash_play));
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (e.getRepeatCount() == 0) {
                    air.command("previtem");
                    stage.flash(getString(R.string.flash_previous));
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (e.getRepeatCount() == 0) {
                    air.command("nextitem");
                    stage.flash(getString(R.string.flash_next));
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                air.command("volumeup");
                stage.flash(getString(R.string.flash_louder));
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                air.command("volumedown");
                stage.flash(getString(R.string.flash_quieter));
                return true;
            default:
                return super.onKeyDown(code, e);
        }
    }

    /** Everything on screen. */
    private final class Stage extends View {
        private final Paint plain = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint shade = new Paint();
        private final Paint artPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint big = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint mid = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Matrix m = new Matrix();
        private final Glyph note = new Glyph(Glyph.MUSIC, 0x99FFFFFF);

        private Bitmap shownArt, shownBg;
        private long artAt;
        private String flashText;
        private long flashAt;

        Stage(Context c) {
            super(c);
            setBackgroundColor(0xFF06070B);
            Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
            Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
            label.setTypeface(medium);
            label.setLetterSpacing(0.12f);
            big.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            big.setColor(Color.WHITE);
            mid.setTypeface(regular);
            mid.setColor(0xE6FFFFFF);
            small.setTypeface(regular);
            small.setColor(0x99FFFFFF);
        }

        private final Runnable tick = this::invalidate;
        private long wait;

        /** Ask for another frame. Whatever is on screen, only the earliest request counts. */
        private void again(long ms) {
            wait = Math.min(wait, ms);
        }

        void update() {
            askLyrics();
            if (air.art != shownArt) {
                shownArt = air.art;
                shownBg = air.artHaze;
                artPaint.setShader(null);
                artAt = Anim.lite ? 0 : SystemClock.uptimeMillis();
                if (dots != null) dots.show(shownArt, SystemClock.uptimeMillis());
            }
            invalidate();
        }

        void flash(String text) {
            flashText = text;
            flashAt = SystemClock.uptimeMillis();
            invalidate();
        }

        private LinearGradient bgTint, bgSide, bgLow;
        private int bgFor, bgW, bgH;

        @Override
        protected void onDraw(Canvas c) {
            final int w = getWidth(), h = getHeight();
            if (w == 0) return;
            long now = SystemClock.uptimeMillis();
            wait = air.playing ? nextTick() : Long.MAX_VALUE;

            // Background: the blurred cover, darker on the right and below.
            if (shownBg != null) {
                plain.setAlpha(150);
                r.set(-w * 0.05f, -h * 0.1f, w * 1.05f, h * 1.1f);
                c.drawBitmap(shownBg, null, r, plain);
                plain.setAlpha(255);
            } else {
                if (bgTint == null || bgFor != air.artColor || bgW != w) {
                    bgTint = new LinearGradient(0, 0, w, h, air.artColor, 0xFF06070B, Shader.TileMode.CLAMP);
                    bgFor = air.artColor;
                }
                shade.setShader(bgTint);
                c.drawRect(0, 0, w, h, shade);
            }
            if (bgSide == null || bgW != w || bgH != h) {
                bgSide = new LinearGradient(0, 0, w, 0, 0x66000000, 0xD9000000, Shader.TileMode.CLAMP);
                bgLow = new LinearGradient(0, h * 0.6f, 0, h, 0x00000000, 0xB3000000, Shader.TileMode.CLAMP);
                bgW = w;
                bgH = h;
            }
            shade.setShader(bgSide);
            c.drawRect(0, 0, w, h, shade);
            shade.setShader(bgLow);
            c.drawRect(0, h * 0.6f, w, h, shade);
            shade.setShader(null);

            if (words != null && !words.empty()) {
                drawWithLyrics(c, w, h, now);
            } else {
                drawClassic(c, w, h, now);
            }

            // Hints at the bottom; with lyrics, only for the first few seconds so they don't get in the way.
            long hintAge = words != null && !words.empty() ? now - wordsAt : 0;
            if (hintAge < 6000) {
                small.setTextSize(h * 0.024f);
                if (hintAge > 5400) small.setAlpha((int) (0x99 * (6000 - hintAge) / 600f));
                String hint = getString(R.string.player_hint);
                c.drawText(hint, (w - small.measureText(hint)) / 2f, h * 0.94f, small);
                small.setColor(0x99FFFFFF);
                if (hintAge > 0) again(Math.max(0, 5400 - hintAge));
            }

            // Brief label after a key press.
            if (flashText != null) {
                long age = now - flashAt;
                if (age > 1100) {
                    flashText = null;
                } else {
                    int a = age < 800 ? 255 : (int) (255 * (1100 - age) / 300f);
                    mid.setTextSize(h * 0.034f);
                    float fw = mid.measureText(flashText) + h * 0.06f, fh = h * 0.07f;
                    r.set((w - fw) / 2f, h * 0.07f, (w + fw) / 2f, h * 0.07f + fh);
                    shade.setColor(Color.argb(a * 200 / 255, 20, 22, 30));
                    c.drawRoundRect(r, fh / 2, fh / 2, shade);
                    int old = mid.getColor();
                    mid.setColor(Color.argb(a, 255, 255, 255));
                    c.drawText(flashText, r.left + h * 0.03f, r.centerY() + mid.getTextSize() * 0.35f, mid);
                    mid.setColor(old);
                    again(age < 800 ? 800 - age : 30);
                }
            }
            removeCallbacks(tick);
            if (wait != Long.MAX_VALUE) postDelayed(tick, wait);
        }

        // lyrics
        private Lyrics words;
        private String wordsFor;
        private StaticLayout[] lines;
        private float[] lineTop;
        private int linesWidth;
        private float lineGap;
        private int shownLine = Integer.MIN_VALUE;
        private float scroll, scrollFrom, scrollTo;
        private long scrollAt;
        private final TextPaint lyric = new TextPaint(Paint.ANTI_ALIAS_FLAG);

        /** Show each line slightly before it's sung; easier to read. */
        private static final long LEAD_MS = 250;
        private static final long SCROLL_MS = 420;

        private final Runnable askLater = this::askNow;

        /** Song changed: look up its lyrics. The iPhone sends the duration a bit after the title. */
        private void askLyrics() {
            String key = air.title == null ? null : Lyrics.keyOf(air.title, air.artist);
            if (key == null) {
                if (words != null) setWords(null);
                wordsFor = null;
                return;
            }
            if (key.equals(wordsFor) || key.equals(waitingFor)) return;
            if (words != null && !words.key.equals(key)) setWords(null);
            // The title arrives before the duration: wait a second so we search with the right duration
            // (otherwise the match would be rejected as a "different version").
            waitingFor = key;
            removeCallbacks(askLater);
            postDelayed(askLater, 1500);
        }

        private String waitingFor;

        private void askNow() {
            removeCallbacks(askLater);
            waitingFor = null;
            final String title = air.title, artist = air.artist;
            if (title == null) return;
            wordsFor = Lyrics.keyOf(title, artist);
            Lyrics have = Lyrics.get(title, artist, air.album, air.duration(), l -> {
                if (!l.key.equals(Lyrics.keyOf(air.title, air.artist))) return;
                setWords(l);
                if (l.failed) { // no network: retry in 30 s
                    wordsFor = null;
                    Lyrics.forget();
                    postDelayed(askLater, 30_000);
                }
            });
            if (have != null) setWords(have);
        }

        private void setWords(Lyrics l) {
            words = l;
            lines = null;
            shownLine = Integer.MIN_VALUE;
            prevLine = Integer.MIN_VALUE;
            wordsAt = SystemClock.uptimeMillis();
            invalidate();
        }

        /** When to redraw: at the start of the next line, but at least every 0.5 s. */
        private long nextTick() {
            Lyrics l = words;
            if (l == null || l.empty() || !l.synced) return 500;
            long pos = air.position() + LEAD_MS;
            int i = l.indexAt(pos);
            if (i + 1 >= l.at.length) return 500;
            return Math.max(30, Math.min(500, l.at[i + 1] - pos + 5));
        }

        private float introH, soft;
        private final Matrix fillShift = new Matrix();
        private LinearGradient fillEdge;
        private int prevLine = Integer.MIN_VALUE;
        private long wordsAt;

        private void buildLines(int width, int h) {
            lyric.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            lyric.setTextSize(h * 0.056f);
            lyric.setLetterSpacing(-0.01f);
            lyric.setColor(Color.WHITE);
            lineGap = h * 0.032f;
            introH = h * 0.07f;
            soft = h * 0.06f;
            // Soft fill edge: sung part on the left (white), unsung on the right (dimmed).
            fillEdge = new LinearGradient(0, 0, soft * 2, 0, 0xFFFFFFFF, DIM, Shader.TileMode.CLAMP);
            String[] text = words.line;
            lines = new StaticLayout[text.length];
            lineTop = new float[text.length + 1];
            float y = 0;
            for (int i = 0; i < text.length; i++) {
                String t = text[i].isEmpty() ? "\u00B7" : text[i];
                lines[i] = StaticLayout.Builder.obtain(t, 0, t.length(), lyric, width)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .setLineSpacing(0, 1.04f)
                        .setIncludePad(false)
                        .setMaxLines(4)
                        .setEllipsize(TextUtils.TruncateAt.END)
                        .build();
                lineTop[i] = y;
                y += (text[i].isEmpty() ? introH : lines[i].getHeight()) + lineGap;
            }
            lineTop[text.length] = y;
            linesWidth = width;
        }

        /** Colour of the not-yet-sung part of the current line. */
        private static final int DIM = 0x70FFFFFF;
        private static final float PAST = 0.2f, NEXT = 0.36f;

        private float topOf(int i) {
            return i < 0 ? -(introH + lineGap) : lineTop[i];
        }

        private void drawWithLyrics(Canvas c, int w, int h, long now) {
            // Left: artwork, with title, artist and time below.
            float col = w * 0.27f, size = Math.min(h * 0.42f, col);
            float ax = w * 0.075f, ay = h * 0.17f;
            label.setTextSize(h * 0.022f);
            label.setColor(Color.HSVToColor(new float[]{hue(), 0.35f, 1f}));
            String dev = air.device;
            String head = "AIRPLAY" + (dev != null && !dev.isEmpty() ? "  ·  " + dev.toUpperCase(Locale.ROOT) : "");
            c.drawText(ellipsize(head, label, col), ax, ay - h * 0.035f, label);
            drawArt(c, ax, ay, size, now);

            float y = ay + size + h * 0.075f;
            big.setTextSize(h * 0.042f);
            c.drawText(ellipsize(air.title != null ? air.title : getString(R.string.untitled), big, col), ax, y, big);
            if (air.artist != null) {
                mid.setTextSize(h * 0.032f);
                y += h * 0.05f;
                c.drawText(ellipsize(air.artist, mid, col), ax, y, mid);
            }
            drawBar(c, ax, y + h * 0.045f, col, h);
            if (air.connected && !air.playing) {
                label.setColor(0xCCFFFFFF);
                c.drawText(getString(R.string.paused), ax, y + h * 0.15f, label);
            }

            // Right: lyric lines, karaoke style.
            float lx = ax + col + w * 0.065f, lw = w * 0.93f - lx;
            if (lines == null || linesWidth != (int) lw) buildLines((int) lw, h);
            Lyrics l = words;
            long pos = air.position() + LEAD_MS;
            int cur, target;
            boolean intro = l.synced && l.at.length > 0 && l.at[0] > 3000;
            if (l.synced) {
                cur = l.indexAt(pos);
                target = cur < 0 ? (intro ? -1 : 0) : cur;
            } else {
                long dur = air.duration();
                cur = -1;
                target = Math.max(0, dur > 0 ? (int) (l.line.length * clamp(pos / (float) dur)) - 2 : 0);
            }
            target = Math.min(lines.length - 1, target);
            if (target != shownLine) {
                float to = topOf(target);
                if (shownLine == Integer.MIN_VALUE || Anim.lite) {
                    scroll = scrollTo = to;
                    scrollAt = 0;
                    prevLine = Integer.MIN_VALUE;
                } else {
                    scrollFrom = scroll;
                    scrollTo = to;
                    scrollAt = now;
                    prevLine = shownLine;
                }
                shownLine = target;
            }
            float k = 1f; // progress of the transition to the new line
            if (scrollAt != 0) {
                float t = clamp((now - scrollAt) / (float) SCROLL_MS);
                k = 1f - (1f - t) * (1f - t) * (1f - t);
                scroll = scrollFrom + (scrollTo - scrollFrom) * k;
                if (t < 1f) again(0);
                else scrollAt = 0;
            }
            boolean live = air.playing && !Anim.lite;
            boolean moving = false;

            float top = h * 0.06f, bottom = h * 0.88f, anchor = h * 0.34f;
            float fade = h * 0.14f;
            c.save();
            c.clipRect(lx - h * 0.04f, top, w, bottom);

            // Instrumental intro before the first line: three dots.
            if (intro) {
                float iy = anchor + topOf(-1) - scroll;
                float q = clamp(pos / (float) l.at[0]);
                float e = target == -1 ? k : (prevLine == -1 ? 1f - k : 0f);
                if (e > 0.01f) moving |= drawDots(c, lx, iy + introH / 2f, h, q, e, now, live);
            }

            for (int i = 0; i < lines.length; i++) {
                float ly = anchor + lineTop[i] - scroll;
                boolean empty = l.line[i].isEmpty();
                float lh = empty ? introH : lines[i].getHeight();
                if (ly + lh < top) continue;
                if (ly > bottom) break;
                float edge = 1f;
                float center = ly + lh / 2f;
                if (center < top + fade) edge = clamp((center - top) / fade);
                if (center > bottom - fade) edge = Math.min(edge, clamp((bottom - center) / fade));
                if (edge <= 0.01f) continue;

                // Highlight grows on the new current line and fades on the previous one.
                float e = i == shownLine ? k : (i == prevLine ? 1f - k : 0f);
                if (!l.synced) e = 0f;

                if (empty) {
                    if (i == cur) {
                        long end = i + 1 < l.at.length ? l.at[i + 1] : l.at[i] + 4000;
                        float q = clamp((pos - l.at[i]) / (float) Math.max(1, end - l.at[i]));
                        moving |= drawDots(c, lx, center, h, q, Math.max(e, 0.01f) * edge, now, live);
                    }
                    continue;
                }

                float scale = 0.9f + 0.1f * e;
                c.save();
                c.translate(lx, ly);
                c.scale(scale, scale, 0, lh / 2f);
                if (!l.synced) {
                    lyric.setColor(Color.argb((int) (255 * 0.82f * edge), 255, 255, 255));
                    lines[i].draw(c);
                } else if (i == cur) {
                    // The current line fills with light left to right as it's sung.
                    long next = i + 1 < l.at.length ? l.at[i + 1] : Long.MAX_VALUE;
                    int chars = l.line[i].length();
                    long byText = chars * 105L + 450;
                    long fillMs = Math.max(300, next == Long.MAX_VALUE ? byText
                            : Math.min((long) ((next - l.at[i]) * 0.88f), byText));
                    float p = clamp((pos - l.at[i]) / (float) fillMs);
                    if (p < 1f && live) moving = true;
                    drawFilled(lines[i], c, p, edge, h);
                } else {
                    float base = i < cur ? PAST : NEXT;
                    float a = base + (1f - base) * e;
                    lyric.setColor(Color.argb((int) (255 * a * edge), 255, 255, 255));
                    lines[i].draw(c);
                }
                c.restore();
            }
            c.restore();
            if (moving) again(50);
        }

        /** A line filled with light to fraction p; wrapped rows fill one after another. */
        private void drawFilled(StaticLayout lay, Canvas c, float p, float edge, int h) {
            int rows = lay.getLineCount();
            float total = 0;
            for (int r = 0; r < rows; r++) total += lay.getLineWidth(r);
            float done = p * (total + soft * 2) - soft; // with margin so the edge passes beyond the end of the line
            lyric.setColor(Color.argb((int) (255 * edge), 255, 255, 255));
            lyric.setShader(fillEdge);
            lyric.setShadowLayer(h * 0.016f, 0, 0, Color.argb((int) (70 * edge * Math.min(1f, p * 4)), 255, 255, 255));
            for (int r = 0; r < rows; r++) {
                float rw = lay.getLineWidth(r);
                float x = lay.getLineLeft(r) + done;
                fillShift.setTranslate(x - soft, 0);
                fillEdge.setLocalMatrix(fillShift);
                c.save();
                c.clipRect(-soft, lay.getLineTop(r), lay.getWidth() + soft, lay.getLineBottom(r));
                lay.draw(c);
                c.restore();
                done -= rw;
            }
            lyric.setShader(null);
            lyric.clearShadowLayer();
        }

        /** Instrumental-break dots: light up one by one towards the next line and "breathe". */
        private boolean drawDots(Canvas c, float x, float cy, int h, float q, float e, long now, boolean live) {
            float r = h * 0.012f, step = h * 0.042f;
            float breath = live ? 1f + 0.12f * (float) Math.sin(now / 650.0 * Math.PI) : 1f;
            float end = q > 0.92f ? 1f - (q - 0.92f) / 0.08f * 0.6f : 1f; // dots shrink just before the line
            dot.setColor(Color.WHITE);
            for (int d = 0; d < 3; d++) {
                float lit = clamp(q * 3f - d);
                dot.setAlpha((int) (255 * e * (0.28f + 0.72f * lit)));
                c.drawCircle(x + r + d * step, cy, r * breath * end * (0.85f + 0.15f * lit), dot);
            }
            return live;
        }

        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);

        private final DotCover dots = DotBatch.WORKS && !Anim.lite ? new DotCover() : null;
        private float dotted; // 0: the picture, 1: the dots
        private long frameAt;
        private int slowFrames;

        /** The picture turns into dots when the music starts and back when it stops. */
        private void drawArt(Canvas c, float ax, float ay, float size, long now) {
            long gap = Math.min(200, now - frameAt);
            frameAt = now;
            boolean dance = dots != null && shownArt != null && air.playing && slowFrames < SLOW_IN_A_ROW;
            dotted = clamp(dotted + (dance ? gap : -gap) / 700f);
            if (dotted < 1f) drawPicture(c, ax, ay, size, 1f - dotted, now);
            if (dotted == 0f) return;
            dots.draw(c, ax, ay, size, dotted, air.beat, now);
            slowFrames = gap > SLOW_FRAME_MS ? slowFrames + 1 : 0;
            again(20);
        }

        /** A TV that cannot keep up with the dots gets the plain picture. */
        private static final int SLOW_FRAME_MS = 100, SLOW_IN_A_ROW = 15;

        private void drawPicture(Canvas c, float ax, float ay, float size, float visible, long now) {
            float corner = size * 0.035f;
            for (int i = 4; i >= 1; i--) { // soft shadow without blur
                shade.setColor((int) ((14 - i * 3) * visible) << 24);
                r.set(ax - i * 4, ay - i * 2 + i * 6, ax + size + i * 4, ay + size + i * 8);
                c.drawRoundRect(r, corner + i * 4, corner + i * 4, shade);
            }
            r.set(ax, ay, ax + size, ay + size);
            if (shownArt != null) {
                if (artPaint.getShader() == null) {
                    artPaint.setShader(new BitmapShader(shownArt, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
                }
                float s = Math.max(size / shownArt.getWidth(), size / shownArt.getHeight());
                m.setScale(s, s);
                m.postTranslate(ax + (size - shownArt.getWidth() * s) / 2f, ay + (size - shownArt.getHeight() * s) / 2f);
                artPaint.getShader().setLocalMatrix(m);
                float t = artAt == 0 ? 1f : Math.min(1f, (now - artAt) / 350f);
                artPaint.setAlpha((int) (255 * t * visible));
                c.drawRoundRect(r, corner, corner, artPaint);
                if (t < 1f) again(0);
            } else {
                shade.setColor(0x26FFFFFF);
                c.drawRoundRect(r, corner, corner, shade);
                int g = (int) (size * 0.36f);
                note.setBounds((int) (ax + size / 2 - g / 2), (int) (ay + size / 2 - g / 2),
                        (int) (ax + size / 2 + g / 2), (int) (ay + size / 2 + g / 2));
                note.draw(c);
            }
        }

        /** Progress bar with time labels below. */
        private void drawBar(Canvas c, float x, float by, float width, int h) {
            long dur = air.duration(), pos = air.position();
            if (dur <= 0) return;
            float bh = h * 0.008f;
            bar.setColor(0x33FFFFFF);
            r.set(x, by, x + width, by + bh);
            c.drawRoundRect(r, bh, bh, bar);
            bar.setColor(0xE6FFFFFF);
            r.set(x, by, x + Math.max(bh, width * Math.min(1f, pos / (float) dur)), by + bh);
            c.drawRoundRect(r, bh, bh, bar);
            small.setTextSize(h * 0.028f);
            float ty = by + bh + h * 0.045f;
            c.drawText(time(pos), x, ty, small);
            String left = "\u2212" + time(dur - pos);
            c.drawText(left, x + width - small.measureText(left), ty, small);
        }

        private void drawClassic(Canvas c, int w, int h, long now) {
            float size = h * 0.56f, ax = w * 0.09f, ay = (h - size) / 2f - h * 0.03f;
            drawArt(c, ax, ay, size, now);
            // Text on the right.
            float tx = ax + size + w * 0.055f, tw = w * 0.92f - tx;
            boolean any = air.title != null || air.artist != null;
            label.setTextSize(h * 0.024f);
            label.setColor(Color.HSVToColor(new float[]{hue(), 0.35f, 1f}));
            String dev = air.device;
            String head = "AIRPLAY" + (dev != null && !dev.isEmpty() ? "  ·  " + dev.toUpperCase(Locale.ROOT) : "");
            float y = ay + h * 0.06f;
            c.drawText(ellipsize(head, label, tw), tx, y, label);

            if (!any) {
                big.setTextSize(h * 0.06f);
                y += h * 0.11f;
                c.drawText(getString(air.connected ? R.string.connected : R.string.waiting_phone), tx, y, big);
                small.setTextSize(h * 0.036f);
                y += h * 0.075f;
                c.drawText(ellipsize(getString(R.string.start_music), small, tw), tx, y, small);
            } else {
                float ts = h * 0.075f;
                big.setTextSize(ts);
                String title = air.title != null ? air.title : getString(R.string.untitled);
                while (big.measureText(title) > tw && ts > h * 0.05f) big.setTextSize(ts -= h * 0.004f);
                y += h * 0.105f;
                c.drawText(ellipsize(title, big, tw), tx, y, big);
                if (air.artist != null) {
                    mid.setTextSize(h * 0.045f);
                    y += h * 0.07f;
                    c.drawText(ellipsize(air.artist, mid, tw), tx, y, mid);
                }
                if (air.album != null && !air.album.equals(air.title)) {
                    small.setTextSize(h * 0.034f);
                    y += h * 0.055f;
                    c.drawText(ellipsize(air.album, small, tw), tx, y, small);
                }
            }

            // Progress bar along the bottom edge of the artwork.
            float by = ay + size - h * 0.05f;
            drawBar(c, tx, by, tw, h);
            if (air.connected && !air.playing && any) {
                label.setColor(0xCCFFFFFF);
                c.drawText(getString(R.string.paused), tx, by - h * 0.035f, label);
            }
        }

        private float hue() {
            float[] hsv = new float[3];
            Color.colorToHSV(air.artColor, hsv);
            return hsv[0];
        }
    }

    private static float clamp(float v) {
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }

    private static String ellipsize(String s, TextPaint p, float w) {
        return TextUtils.ellipsize(s, p, w, TextUtils.TruncateAt.END).toString();
    }

    private static String time(long ms) {
        long s = Math.max(0, ms / 1000);
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }
}
