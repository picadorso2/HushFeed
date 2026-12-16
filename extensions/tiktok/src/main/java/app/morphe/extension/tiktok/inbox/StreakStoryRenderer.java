/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/picadorso2/HushFeed
 */
package app.morphe.extension.tiktok.inbox;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Movie;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.Surface;

import androidx.annotation.Nullable;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.tiktok.inbox.StreakStoryAssets.StreakVisual;
import app.morphe.extension.tiktok.settings.L10n;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Renders 9:16 TikTok-style Streak Story cards (static PNG preview/export and animated H.264 MP4
 * playback using TikTok's on-device Streak/Pet GIFs, WebPs, or vector flames) and publishes them
 * to the Android gallery or TikTok's Story share composer.
 */
public final class StreakStoryRenderer {
    public static final int PNG_WIDTH = 1080;
    public static final int PNG_HEIGHT = 1920;
    public static final int MP4_WIDTH = 720;
    public static final int MP4_HEIGHT = 1280;
    private static final int MP4_FPS = 30;
    private static final int MP4_FRAMES = 120; // 4 seconds loop

    private StreakStoryRenderer() {}

    public static final class ThemePalette {
        public final String labelKey;
        public final int bgTop;
        public final int bgBottom;
        public final int accentPrimary;
        public final int accentSecondary;

        ThemePalette(String labelKey, int bgTop, int bgBottom, int accentPrimary, int accentSecondary) {
            this.labelKey = labelKey;
            this.bgTop = bgTop;
            this.bgBottom = bgBottom;
            this.accentPrimary = accentPrimary;
            this.accentSecondary = accentSecondary;
        }
    }

    public static final ThemePalette[] THEMES = {
            new ThemePalette("TikTok night",
                    Color.rgb(10, 10, 18), Color.rgb(29, 13, 26),
                    Color.rgb(254, 44, 85), Color.rgb(37, 244, 238)),
            new ThemePalette("Streak flame",
                    Color.rgb(22, 10, 5), Color.rgb(48, 18, 6),
                    Color.rgb(255, 107, 0), Color.rgb(255, 214, 70)),
            new ThemePalette("Cosmic purple",
                    Color.rgb(13, 8, 29), Color.rgb(36, 13, 56),
                    Color.rgb(179, 102, 255), Color.rgb(254, 44, 85)),
            new ThemePalette("Neon mint",
                    Color.rgb(6, 19, 24), Color.rgb(14, 34, 42),
                    Color.rgb(37, 244, 238), Color.rgb(254, 44, 85))
    };

    public static final class StoryConfig {
        public String selfName = "You";
        public String selfHandle = "";
        @Nullable public Bitmap selfAvatar;
        public String friendName = "Friend";
        public String friendHandle = "";
        @Nullable public Bitmap friendAvatar;
        public int streakDays = 100;
        public int messageCount = 1240;
        public String subtitle = "";
        public int themeIndex = 0;
        @Nullable public StreakVisual visual;

        public ThemePalette theme() {
            int idx = Math.max(0, Math.min(themeIndex, THEMES.length - 1));
            return THEMES[idx];
        }
    }

    public static final class SavedMedia {
        public final Uri uri;
        @Nullable public final File file;
        public final String displayName;
        public final String mimeType;

        SavedMedia(Uri uri, @Nullable File file, String displayName, String mimeType) {
            this.uri = uri;
            this.file = file;
            this.displayName = displayName;
            this.mimeType = mimeType;
        }
    }

    /** Wraps decoded animated GIF / WebP state so frames can be drawn cleanly at any timestamp. */
    public static final class AnimatedHero {
        @Nullable private final Movie gifMovie;
        @Nullable private final Drawable animatedDrawable;
        @Nullable private final Bitmap staticBitmap;
        private final int durationMs;

        private AnimatedHero(@Nullable Movie gifMovie, @Nullable Drawable animatedDrawable,
                @Nullable Bitmap staticBitmap, int durationMs) {
            this.gifMovie = gifMovie;
            this.animatedDrawable = animatedDrawable;
            this.staticBitmap = staticBitmap;
            this.durationMs = durationMs > 0 ? durationMs : 1200;
        }

        public static AnimatedHero from(@Nullable StreakVisual visual) {
            if (visual == null) return new AnimatedHero(null, null, null, 1200);
            byte[] raw = visual.rawBytes;
            if (raw != null && StreakStoryAssets.isGif(raw)) {
                Movie movie = Movie.decodeByteArray(raw, 0, raw.length);
                if (movie != null && movie.width() > 0 && movie.height() > 0) {
                    int dur = movie.duration();
                    return new AnimatedHero(movie, null, visual.previewBitmap, dur > 0 ? dur : 1200);
                }
            }
            if (raw != null && Build.VERSION.SDK_INT >= 28 && StreakStoryAssets.isAnimatedWebp(raw)) {
                try {
                    ImageDecoder.Source source = ImageDecoder.createSource(ByteBuffer.wrap(raw));
                    Drawable drawable = ImageDecoder.decodeDrawable(source);
                    if (drawable instanceof Animatable) {
                        ((Animatable) drawable).start();
                    }
                    return new AnimatedHero(null, drawable, visual.previewBitmap, 1500);
                } catch (Throwable ignored) {
                    // Fall back to static preview bitmap.
                }
            }
            return new AnimatedHero(null, null, visual.previewBitmap, 1200);
        }

        public void draw(Canvas canvas, RectF bounds, long timeMs) {
            if (gifMovie != null) {
                gifMovie.setTime((int) (timeMs % durationMs));
                float sx = bounds.width() / Math.max(1, gifMovie.width());
                float sy = bounds.height() / Math.max(1, gifMovie.height());
                float scale = Math.min(sx, sy);
                float drawW = gifMovie.width() * scale;
                float drawH = gifMovie.height() * scale;
                float dx = bounds.centerX() - drawW * 0.5f;
                float dy = bounds.centerY() - drawH * 0.5f;
                canvas.save();
                canvas.translate(dx, dy);
                canvas.scale(scale, scale);
                gifMovie.draw(canvas, 0f, 0f);
                canvas.restore();
                return;
            }
            if (animatedDrawable != null) {
                int iw = Math.max(1, animatedDrawable.getIntrinsicWidth());
                int ih = Math.max(1, animatedDrawable.getIntrinsicHeight());
                float scale = Math.min(bounds.width() / iw, bounds.height() / ih);
                int w = Math.round(iw * scale);
                int h = Math.round(ih * scale);
                int left = Math.round(bounds.centerX() - w * 0.5f);
                int top = Math.round(bounds.centerY() - h * 0.5f);
                animatedDrawable.setBounds(left, top, left + w, top + h);
                animatedDrawable.draw(canvas);
                return;
            }
            if (staticBitmap != null && !staticBitmap.isRecycled()) {
                float scale = Math.min(bounds.width() / Math.max(1, staticBitmap.getWidth()),
                        bounds.height() / Math.max(1, staticBitmap.getHeight()));
                float drawW = staticBitmap.getWidth() * scale;
                float drawH = staticBitmap.getHeight() * scale;
                RectF dst = new RectF(
                        bounds.centerX() - drawW * 0.5f,
                        bounds.centerY() - drawH * 0.5f,
                        bounds.centerX() + drawW * 0.5f,
                        bounds.centerY() + drawH * 0.5f
                );
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                canvas.drawBitmap(staticBitmap, null, dst, p);
            }
        }

        public boolean hasVisual() {
            return gifMovie != null || animatedDrawable != null
                    || (staticBitmap != null && !staticBitmap.isRecycled());
        }
    }

    /** Renders a complete 9:16 Streak Story card into a new Bitmap. */
    public static Bitmap renderBitmap(Context context, StoryConfig config, int width, int height,
            float animPhase, long movieTimeMs) {
        Bitmap out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        AnimatedHero hero = AnimatedHero.from(config.visual);
        drawFrame(context, canvas, config, hero, width, height, animPhase, movieTimeMs);
        return out;
    }

    public static void drawFrame(Context context, Canvas canvas, StoryConfig config,
            @Nullable AnimatedHero hero, int width, int height, float animPhase, long movieTimeMs) {
        ThemePalette palette = config.theme();
        float w = width;
        float h = height;
        float u = w / 1080f;

        // 1. Background gradient
        Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setShader(new LinearGradient(0f, 0f, w * 0.35f, h,
                palette.bgTop, palette.bgBottom, Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, h, bgPaint);

        // Soft glowing radial blobs
        float pulse = 1f + 0.06f * (float) Math.sin(animPhase * Math.PI * 2.0);
        Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        glowPaint.setShader(new RadialGradient(w * 0.5f, h * 0.45f, 520f * u * pulse,
                withAlpha(palette.accentPrimary, 95), Color.TRANSPARENT, Shader.TileMode.CLAMP));
        canvas.drawCircle(w * 0.5f, h * 0.45f, 520f * u * pulse, glowPaint);

        Paint secondaryGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
        secondaryGlow.setShader(new RadialGradient(w * 0.2f, h * 0.18f, 360f * u,
                withAlpha(palette.accentSecondary, 55), Color.TRANSPARENT, Shader.TileMode.CLAMP));
        canvas.drawCircle(w * 0.2f, h * 0.18f, 360f * u, secondaryGlow);

        // Animated spark particles
        drawSparkParticles(canvas, palette, w, h, u, animPhase);

        // 2. Top status pills ("Streak Story" + milestone badge)
        drawTopHeader(context, canvas, config, palette, w, u);

        // 3. Dual avatars + handles
        drawDualAvatars(context, canvas, config, palette, w, h, u, pulse);

        // 4. Center Streak Hero visual (TikTok GIF/WebP/Bitmap or vector Flame) + Huge day number
        float heroCenterY = h * 0.47f;
        float heroSize = 370f * u * (hero != null && hero.hasVisual() ? 1f : (0.97f + 0.04f * pulse));
        RectF heroRect = new RectF(
                w * 0.5f - heroSize * 0.5f,
                heroCenterY - heroSize * 0.5f - 45f * u,
                w * 0.5f + heroSize * 0.5f,
                heroCenterY + heroSize * 0.5f - 45f * u
        );

        if (hero != null && hero.hasVisual()) {
            // Subtle aura behind TikTok's GIF/icon
            Paint aura = new Paint(Paint.ANTI_ALIAS_FLAG);
            aura.setShader(new RadialGradient(heroRect.centerX(), heroRect.centerY(), heroSize * 0.65f,
                    withAlpha(palette.accentSecondary, 90), Color.TRANSPARENT, Shader.TileMode.CLAMP));
            canvas.drawCircle(heroRect.centerX(), heroRect.centerY(), heroSize * 0.65f, aura);
            hero.draw(canvas, heroRect, movieTimeMs);
        } else {
            int flamePrimary = config.visual != null ? config.visual.primaryColor : palette.accentPrimary;
            int flameSecondary = config.visual != null ? config.visual.secondaryColor : palette.accentSecondary;
            drawVectorFlame(canvas, heroRect, flamePrimary, flameSecondary, animPhase);
        }

        // Giant Streak Day Number + "DAY STREAK" pill
        NumberFormat nf = NumberFormat.getIntegerInstance();
        String dayNumber = nf.format(Math.max(1, config.streakDays));
        Paint dayPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        dayPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        dayPaint.setTextAlign(Paint.Align.CENTER);
        float dayTextSize = dayNumber.length() >= 4 ? 148f * u : 176f * u;
        dayPaint.setTextSize(dayTextSize);
        float dayBaseline = h * 0.65f;
        dayPaint.setShadowLayer(24f * u, 0f, 8f * u, withAlpha(palette.accentPrimary, 170));
        dayPaint.setShader(new LinearGradient(0f, dayBaseline - dayTextSize, 0f, dayBaseline,
                Color.WHITE, Color.rgb(255, 228, 200), Shader.TileMode.CLAMP));
        canvas.drawText(dayNumber, w * 0.5f, dayBaseline, dayPaint);

        String dayStreakLabel = L10n.t(context, "DAY STREAK").toUpperCase(Locale.getDefault());
        drawCenterPill(canvas, dayStreakLabel, w * 0.5f, dayBaseline + 56f * u,
                palette.accentPrimary, palette.accentSecondary, u);

        // 5. Bottom glass stats card
        drawStatsCard(context, canvas, config, palette, w, h, u, nf);

        // 6. Subtle footer caption
        Paint footerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        footerPaint.setColor(Color.argb(145, 255, 255, 255));
        footerPaint.setTextAlign(Paint.Align.CENTER);
        footerPaint.setTextSize(30f * u);
        footerPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        canvas.drawText(L10n.t(context, "TikTok · Streak"), w * 0.5f, h - 56f * u, footerPaint);
    }

    private static void drawSparkParticles(Canvas canvas, ThemePalette palette,
            float w, float h, float u, float animPhase) {
        Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float[][] seeds = {
                {0.14f, 0.25f, 7f, 0.2f}, {0.86f, 0.22f, 9f, 0.5f},
                {0.19f, 0.52f, 6f, 0.8f}, {0.83f, 0.49f, 8f, 0.1f},
                {0.12f, 0.71f, 5f, 0.4f}, {0.88f, 0.68f, 7f, 0.7f},
                {0.31f, 0.37f, 5f, 0.3f}, {0.72f, 0.36f, 6f, 0.9f}
        };
        for (int i = 0; i < seeds.length; i++) {
            float[] s = seeds[i];
            double angle = (animPhase + s[3]) * Math.PI * 2.0;
            float cx = s[0] * w + (float) Math.cos(angle) * 10f * u;
            float cy = s[1] * h + (float) Math.sin(angle) * 14f * u;
            int alpha = 100 + (int) (110 * (0.5 + 0.5 * Math.sin(angle * 2.0)));
            dotPaint.setColor(withAlpha(i % 2 == 0 ? palette.accentPrimary : palette.accentSecondary, alpha));
            canvas.drawCircle(cx, cy, s[2] * u, dotPaint);
        }
    }

    private static void drawTopHeader(Context context, Canvas canvas, StoryConfig config,
            ThemePalette palette, float w, float u) {
        String title = L10n.t(context, "Streak Story");
        Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(34f * u);
        textPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        float textW = textPaint.measureText(title);
        float pillW = textW + 96f * u;
        float pillH = 68f * u;
        float top = 86f * u;
        RectF pill = new RectF(w * 0.5f - pillW * 0.5f, top, w * 0.5f + pillW * 0.5f, top + pillH);

        Paint pillBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        pillBg.setColor(Color.argb(65, 255, 255, 255));
        canvas.drawRoundRect(pill, pillH * 0.5f, pillH * 0.5f, pillBg);

        Paint pillStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        pillStroke.setStyle(Paint.Style.STROKE);
        pillStroke.setStrokeWidth(2f * u);
        pillStroke.setColor(Color.argb(90, 255, 255, 255));
        canvas.drawRoundRect(pill, pillH * 0.5f, pillH * 0.5f, pillStroke);

        // Mini flame dot on left
        RectF miniFlame = new RectF(pill.left + 22f * u, pill.centerY() - 15f * u,
                pill.left + 52f * u, pill.centerY() + 15f * u);
        drawVectorFlame(canvas, miniFlame, palette.accentPrimary, palette.accentSecondary, 0f);

        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baseline = pill.centerY() - (fm.ascent + fm.descent) * 0.5f;
        canvas.drawText(title, pill.left + 64f * u, baseline, textPaint);
    }

    private static void drawDualAvatars(Context context, Canvas canvas, StoryConfig config,
            ThemePalette palette, float w, float h, float u, float pulse) {
        float cy = h * 0.23f;
        float radius = 104f * u;
        float offset = 84f * u;
        float leftCx = w * 0.5f - offset;
        float rightCx = w * 0.5f + offset;

        drawAvatarCircle(canvas, leftCx, cy, radius, config.selfAvatar, config.selfName,
                palette.accentSecondary, Color.rgb(18, 28, 42), u);
        drawAvatarCircle(canvas, rightCx, cy, radius, config.friendAvatar, config.friendName,
                palette.accentPrimary, Color.rgb(42, 18, 30), u);

        // Center connector flame badge
        float badgeR = 38f * u * (0.96f + 0.04f * pulse);
        Paint badgeBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        badgeBg.setColor(Color.rgb(18, 16, 24));
        canvas.drawCircle(w * 0.5f, cy, badgeR + 5f * u, badgeBg);
        badgeBg.setShader(new LinearGradient(w * 0.5f - badgeR, cy - badgeR, w * 0.5f + badgeR, cy + badgeR,
                palette.accentPrimary, palette.accentSecondary, Shader.TileMode.CLAMP));
        canvas.drawCircle(w * 0.5f, cy, badgeR, badgeBg);
        RectF badgeFlame = new RectF(w * 0.5f - 22f * u, cy - 22f * u, w * 0.5f + 22f * u, cy + 22f * u);
        drawVectorFlame(canvas, badgeFlame, Color.WHITE, Color.rgb(255, 240, 190), 0f);

        // Names + handles beneath avatars
        String selfLabel = displayOrFallback(config.selfName, L10n.t(context, "You"));
        String friendLabel = displayOrFallback(config.friendName, L10n.t(context, "Friend"));
        Paint namePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        namePaint.setColor(Color.WHITE);
        namePaint.setTextAlign(Paint.Align.CENTER);
        namePaint.setTextSize(42f * u);
        namePaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        String pairNames = ellipsize(selfLabel, 14) + "  ×  " + ellipsize(friendLabel, 14);
        canvas.drawText(pairNames, w * 0.5f, cy + radius + 68f * u, namePaint);

        String selfSub = formatHandle(config.selfHandle);
        String friendSub = formatHandle(config.friendHandle);
        if (!selfSub.isEmpty() || !friendSub.isEmpty()) {
            Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            handlePaint.setColor(Color.argb(190, 225, 225, 235));
            handlePaint.setTextAlign(Paint.Align.CENTER);
            handlePaint.setTextSize(28f * u);
            String joined = (!selfSub.isEmpty() && !friendSub.isEmpty())
                    ? selfSub + "  ·  " + friendSub
                    : !friendSub.isEmpty() ? friendSub : selfSub;
            canvas.drawText(ellipsize(joined, 42), w * 0.5f, cy + radius + 110f * u, handlePaint);
        }
    }

    private static void drawAvatarCircle(Canvas canvas, float cx, float cy, float radius,
            @Nullable Bitmap avatar, String name, int ringColor, int fillFallback, float u) {
        // Outer ring
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setColor(ringColor);
        canvas.drawCircle(cx, cy, radius + 9f * u, ring);

        Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        border.setColor(Color.rgb(12, 12, 18));
        canvas.drawCircle(cx, cy, radius + 3f * u, border);

        if (avatar != null && !avatar.isRecycled()) {
            BitmapShader shader = new BitmapShader(avatar, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix matrix = new Matrix();
            float scale = Math.max((radius * 2f) / Math.max(1, avatar.getWidth()),
                    (radius * 2f) / Math.max(1, avatar.getHeight()));
            float dx = cx - avatar.getWidth() * scale * 0.5f;
            float dy = cy - avatar.getHeight() * scale * 0.5f;
            matrix.setScale(scale, scale);
            matrix.postTranslate(dx, dy);
            shader.setLocalMatrix(matrix);
            Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            bmpPaint.setShader(shader);
            canvas.drawCircle(cx, cy, radius, bmpPaint);
        } else {
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setShader(new LinearGradient(cx - radius, cy - radius, cx + radius, cy + radius,
                    fillFallback, withAlpha(ringColor, 180), Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, radius, bg);

            String initial = initialOf(name);
            Paint letter = new Paint(Paint.ANTI_ALIAS_FLAG);
            letter.setColor(Color.WHITE);
            letter.setTextAlign(Paint.Align.CENTER);
            letter.setTextSize(radius * 0.82f);
            letter.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            Paint.FontMetrics fm = letter.getFontMetrics();
            canvas.drawText(initial, cx, cy - (fm.ascent + fm.descent) * 0.5f, letter);
        }
    }

    private static void drawCenterPill(Canvas canvas, String text, float cx, float cy,
            int leftColor, int rightColor, float u) {
        Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(34f * u);
        textPaint.setLetterSpacing(0.12f);
        textPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        float textW = textPaint.measureText(text);
        float pillW = textW + 84f * u;
        float pillH = 66f * u;
        RectF rect = new RectF(cx - pillW * 0.5f, cy - pillH * 0.5f, cx + pillW * 0.5f, cy + pillH * 0.5f);

        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setShader(new LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
                withAlpha(leftColor, 230), withAlpha(rightColor, 230), Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, pillH * 0.5f, pillH * 0.5f, bg);

        Paint.FontMetrics fm = textPaint.getFontMetrics();
        canvas.drawText(text, cx, rect.centerY() - (fm.ascent + fm.descent) * 0.5f, textPaint);
    }

    private static void drawStatsCard(Context context, Canvas canvas, StoryConfig config,
            ThemePalette palette, float w, float h, float u, NumberFormat nf) {
        float margin = 76f * u;
        float top = h * 0.725f;
        float cardH = 290f * u;
        RectF card = new RectF(margin, top, w - margin, top + cardH);

        Paint cardBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        cardBg.setColor(Color.argb(46, 255, 255, 255));
        canvas.drawRoundRect(card, 40f * u, 40f * u, cardBg);

        Paint cardStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        cardStroke.setStyle(Paint.Style.STROKE);
        cardStroke.setStrokeWidth(2.5f * u);
        cardStroke.setShader(new LinearGradient(card.left, card.top, card.right, card.bottom,
                withAlpha(palette.accentSecondary, 140), withAlpha(palette.accentPrimary, 140),
                Shader.TileMode.CLAMP));
        canvas.drawRoundRect(card, 40f * u, 40f * u, cardStroke);

        // Vertical divider between the two stats
        float splitYTop = card.top + 38f * u;
        float splitYBot = card.top + 168f * u;
        Paint div = new Paint(Paint.ANTI_ALIAS_FLAG);
        div.setColor(Color.argb(55, 255, 255, 255));
        div.setStrokeWidth(2f * u);
        canvas.drawLine(card.centerX(), splitYTop, card.centerX(), splitYBot, div);

        // Stat 1: Streak days
        float leftCenter = (card.left + card.centerX()) * 0.5f;
        float rightCenter = (card.centerX() + card.right) * 0.5f;
        drawStatBlock(canvas, nf.format(Math.max(1, config.streakDays)),
                L10n.t(context, "Streak days"), leftCenter, card.top + 102f * u, u);
        drawStatBlock(canvas, nf.format(Math.max(1, config.messageCount)),
                L10n.t(context, "Messages"), rightCenter, card.top + 102f * u, u);

        // Horizontal divider
        float rowDivY = card.top + 196f * u;
        canvas.drawLine(card.left + 44f * u, rowDivY, card.right - 44f * u, rowDivY, div);

        // Status note / tier name
        String note = config.subtitle == null ? "" : config.subtitle.trim();
        if (note.isEmpty()) {
            note = milestoneNote(context, config.streakDays);
        }
        Paint notePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        notePaint.setColor(Color.argb(235, 255, 240, 230));
        notePaint.setTextAlign(Paint.Align.CENTER);
        notePaint.setTextSize(32f * u);
        notePaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        canvas.drawText(ellipsize(note, 34), card.centerX(), card.top + 252f * u, notePaint);
    }

    private static void drawStatBlock(Canvas canvas, String value, String label, float cx,
            float valueY, float u) {
        Paint valPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        valPaint.setColor(Color.WHITE);
        valPaint.setTextAlign(Paint.Align.CENTER);
        valPaint.setTextSize(value.length() >= 7 ? 52f * u : 64f * u);
        valPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        canvas.drawText(value, cx, valueY, valPaint);

        Paint lblPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        lblPaint.setColor(Color.argb(185, 225, 225, 235));
        lblPaint.setTextAlign(Paint.Align.CENTER);
        lblPaint.setTextSize(28f * u);
        canvas.drawText(label, cx, valueY + 46f * u, lblPaint);
    }

    private static void drawVectorFlame(Canvas canvas, RectF bounds, int primary, int secondary,
            float animPhase) {
        float w = bounds.width();
        float h = bounds.height();
        float l = bounds.left;
        float t = bounds.top;
        float sway = (float) Math.sin(animPhase * Math.PI * 2.0) * (w * 0.03f);

        Path outer = new Path();
        outer.moveTo(l + w * 0.50f + sway, t + h * 0.04f);
        outer.cubicTo(l + w * 0.64f, t + h * 0.24f, l + w * 0.88f, t + h * 0.36f, l + w * 0.86f, t + h * 0.63f);
        outer.cubicTo(l + w * 0.85f, t + h * 0.86f, l + w * 0.68f, t + h * 0.97f, l + w * 0.50f, t + h * 0.97f);
        outer.cubicTo(l + w * 0.30f, t + h * 0.97f, l + w * 0.14f, t + h * 0.85f, l + w * 0.14f, t + h * 0.62f);
        outer.cubicTo(l + w * 0.14f, t + h * 0.44f, l + w * 0.26f, t + h * 0.32f, l + w * 0.31f, t + h * 0.24f);
        outer.cubicTo(l + w * 0.33f, t + h * 0.35f, l + w * 0.38f, t + h * 0.39f, l + w * 0.42f, t + h * 0.38f);
        outer.cubicTo(l + w * 0.39f, t + h * 0.24f, l + w * 0.44f, t + h * 0.13f, l + w * 0.50f + sway, t + h * 0.04f);
        outer.close();

        Paint outerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        outerPaint.setShader(new LinearGradient(l, t, l, t + h,
                secondary, primary, Shader.TileMode.CLAMP));
        canvas.drawPath(outer, outerPaint);

        Path inner = new Path();
        inner.moveTo(l + w * 0.50f - sway * 0.5f, t + h * 0.38f);
        inner.cubicTo(l + w * 0.63f, t + h * 0.50f, l + w * 0.69f, t + h * 0.64f, l + w * 0.67f, t + h * 0.77f);
        inner.cubicTo(l + w * 0.65f, t + h * 0.89f, l + w * 0.58f, t + h * 0.94f, l + w * 0.50f, t + h * 0.94f);
        inner.cubicTo(l + w * 0.40f, t + h * 0.94f, l + w * 0.33f, t + h * 0.86f, l + w * 0.33f, t + h * 0.74f);
        inner.cubicTo(l + w * 0.33f, t + h * 0.60f, l + w * 0.42f, t + h * 0.49f, l + w * 0.50f - sway * 0.5f, t + h * 0.38f);
        inner.close();

        Paint innerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        innerPaint.setShader(new LinearGradient(l, t + h * 0.38f, l, t + h * 0.95f,
                Color.WHITE, withAlpha(secondary, 235), Shader.TileMode.CLAMP));
        canvas.drawPath(inner, innerPaint);
    }

    private static String milestoneNote(Context context, int days) {
        if (days >= 365) return L10n.t(context, "Legendary year-long streak");
        if (days >= 100) return L10n.t(context, "100+ Club · Unstoppable");
        if (days >= 30) return L10n.t(context, "Monthly streak milestone");
        if (days >= 7) return L10n.t(context, "Weekly streak on fire");
        return L10n.t(context, "Fresh spark started");
    }

    /** Saves a 1080x1920 PNG card into the Android Pictures/Hushfeed gallery folder. */
    public static SavedMedia savePngToGallery(Context context, StoryConfig config) throws IOException {
        Bitmap bitmap = renderBitmap(context, config, PNG_WIDTH, PNG_HEIGHT, 0f, 0L);
        String name = "Seri_Hikayesi_" + timestamp() + ".png";
        try {
            return publishImage(context, bitmap, name);
        } finally {
            bitmap.recycle();
        }
    }

    /**
     * Renders a 4-second 30fps animated 720x1280 H.264 MP4 story video (animating any TikTok
     * Streak GIF / WebP + flame glow & sparks) and saves it to Movies/Hushfeed.
     */
    public static SavedMedia saveMp4ToGallery(Context context, StoryConfig config) throws IOException {
        File cacheDir = context.getCacheDir();
        if (cacheDir == null) throw new IOException("No cache directory");
        File tempMp4 = File.createTempFile("streak_story_", ".mp4", cacheDir);
        try {
            encodeMp4(context, config, tempMp4);
            String name = "Seri_Hikayesi_" + timestamp() + ".mp4";
            return publishVideoFile(context, tempMp4, name);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tempMp4.delete();
        }
    }

    private static void encodeMp4(Context context, StoryConfig config, File output) throws IOException {
        AnimatedHero hero = AnimatedHero.from(config.visual);
        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, MP4_WIDTH, MP4_HEIGHT);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, 4_500_000);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, MP4_FPS);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

        MediaCodec encoder = null;
        MediaMuxer muxer = null;
        Surface inputSurface = null;
        boolean muxerStarted = false;
        int trackIndex = -1;
        try {
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            inputSurface = encoder.createInputSurface();
            encoder.start();
            muxer = new MediaMuxer(output.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

            MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
            int outFrameCount = 0;
            for (int frame = 0; frame < MP4_FRAMES; frame++) {
                float phase = (float) frame / MP4_FRAMES;
                long movieTimeMs = (frame * 1000L) / MP4_FPS;
                Canvas canvas = inputSurface.lockCanvas(null);
                try {
                    drawFrame(context, canvas, config, hero, MP4_WIDTH, MP4_HEIGHT, phase, movieTimeMs);
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas);
                }
                int[] drained = drainEncoder(encoder, muxer, bufferInfo, trackIndex, muxerStarted, outFrameCount, false);
                trackIndex = drained[0];
                muxerStarted = drained[1] == 1;
                outFrameCount = drained[2];
            }
            encoder.signalEndOfInputStream();
            int[] drained = drainEncoder(encoder, muxer, bufferInfo, trackIndex, muxerStarted, outFrameCount, true);
            muxerStarted = drained[1] == 1;
        } catch (RuntimeException error) {
            throw new IOException("MP4 encoding failed: " + error.getMessage(), error);
        } finally {
            if (inputSurface != null) {
                try { inputSurface.release(); } catch (Throwable ignored) {}
            }
            if (encoder != null) {
                try { encoder.stop(); } catch (Throwable ignored) {}
                try { encoder.release(); } catch (Throwable ignored) {}
            }
            if (muxer != null) {
                if (muxerStarted) {
                    try { muxer.stop(); } catch (Throwable ignored) {}
                }
                try { muxer.release(); } catch (Throwable ignored) {}
            }
        }
    }

    private static int[] drainEncoder(MediaCodec encoder, MediaMuxer muxer,
            MediaCodec.BufferInfo info, int trackIndex, boolean muxerStarted, int outFrameCount, boolean endOfStream) {
        final long timeoutUs = 10_000L;
        while (true) {
            int outIndex = encoder.dequeueOutputBuffer(info, timeoutUs);
            if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) break;
            } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (muxerStarted) throw new IllegalStateException("Format changed twice");
                trackIndex = muxer.addTrack(encoder.getOutputFormat());
                muxer.start();
                muxerStarted = true;
            } else if (outIndex >= 0) {
                ByteBuffer encoded = encoder.getOutputBuffer(outIndex);
                if (encoded == null) throw new IllegalStateException("Encoder returned null buffer");
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                if (info.size > 0 && muxerStarted) {
                    encoded.position(info.offset);
                    encoded.limit(info.offset + info.size);
                    info.presentationTimeUs = (outFrameCount++) * (1_000_000L / MP4_FPS);
                    muxer.writeSampleData(trackIndex, encoded, info);
                }
                encoder.releaseOutputBuffer(outIndex, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
        }
        return new int[]{trackIndex, muxerStarted ? 1 : 0, outFrameCount};
    }

    private static SavedMedia publishImage(Context context, Bitmap bitmap, String name) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Hushfeed");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
            if (uri == null) throw new IOException("MediaStore rejected PNG");
            boolean ok = false;
            try (OutputStream out = resolver.openOutputStream(uri, "w")) {
                if (out == null || !bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw new IOException("Could not write PNG");
                }
                out.flush();
                values.clear();
                values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(uri, values, null, null);
                ok = true;
                return new SavedMedia(uri, null, name, "image/png");
            } finally {
                if (!ok) {
                    try { resolver.delete(uri, null, null); } catch (Throwable ignored) {}
                }
            }
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Hushfeed");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create Pictures/Hushfeed");
        File dest = new File(dir, name);
        try (FileOutputStream out = new FileOutputStream(dest)) {
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw new IOException("Could not write PNG");
            }
        }
        MediaScannerConnection.scanFile(context, new String[]{dest.getAbsolutePath()}, new String[]{"image/png"}, null);
        return new SavedMedia(Uri.fromFile(dest), dest, name, "image/png");
    }

    private static SavedMedia publishVideoFile(Context context, File source, String name) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Hushfeed");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
            if (uri == null) throw new IOException("MediaStore rejected MP4");
            boolean ok = false;
            try (InputStream in = new FileInputStream(source);
                 OutputStream out = resolver.openOutputStream(uri, "w")) {
                if (out == null) throw new IOException("Could not open MP4 stream");
                byte[] buf = new byte[8192];
                int read;
                while ((read = in.read(buf)) != -1) out.write(buf, 0, read);
                out.flush();
                values.clear();
                values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(uri, values, null, null);
                ok = true;
                return new SavedMedia(uri, null, name, "video/mp4");
            } finally {
                if (!ok) {
                    try { resolver.delete(uri, null, null); } catch (Throwable ignored) {}
                }
            }
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Hushfeed");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create Movies/Hushfeed");
        File dest = new File(dir, name);
        try (InputStream in = new FileInputStream(source); FileOutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[8192];
            int read;
            while ((read = in.read(buf)) != -1) out.write(buf, 0, read);
        }
        MediaScannerConnection.scanFile(context, new String[]{dest.getAbsolutePath()}, new String[]{"video/mp4"}, null);
        return new SavedMedia(Uri.fromFile(dest), dest, name, "video/mp4");
    }

    /** Launches an Android share intent targeted at TikTok's Story/Composer activity when available. */
    public static boolean shareToTikTokStory(Context context, SavedMedia media) {
        if (context == null || media == null || media.uri == null) return false;
        Intent direct = new Intent(Intent.ACTION_SEND);
        direct.setType(media.mimeType);
        direct.putExtra(Intent.EXTRA_STREAM, media.uri);
        direct.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        direct.setPackage(context.getPackageName());

        PackageManager pm = context.getPackageManager();
        try {
            if (pm != null && direct.resolveActivity(pm) != null) {
                context.startActivity(direct);
                return true;
            }
            Intent fallback = new Intent(Intent.ACTION_SEND);
            fallback.setType(media.mimeType);
            fallback.putExtra(Intent.EXTRA_STREAM, media.uri);
            fallback.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(fallback, L10n.t(context, "Share to TikTok Story"));
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(chooser);
            return true;
        } catch (Throwable error) {
            Logger.printException(() -> "Streak story: could not start share intent", error);
            return false;
        }
    }

    private static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static String displayOrFallback(String value, String fallback) {
        String trimmed = value == null ? "" : value.trim();
        return trimmed.isEmpty() ? fallback : trimmed;
    }

    private static String formatHandle(String raw) {
        String h = raw == null ? "" : raw.trim();
        if (h.isEmpty()) return "";
        return h.startsWith("@") ? h : "@" + h;
    }

    private static String initialOf(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) return "?";
        int first = trimmed.codePointAt(0);
        return new String(Character.toChars(Character.toUpperCase(first)));
    }

    private static String ellipsize(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) return text == null ? "" : text;
        return text.substring(0, Math.max(1, maxChars - 1)) + "…";
    }

    private static String timestamp() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
    }
}
