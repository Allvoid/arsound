package app.revanced.extension.soundcloud.theme.effect;

import static app.revanced.extension.soundcloud.shared.Colors.blend;
import static app.revanced.extension.soundcloud.theme.effect.Keyframes.progress;
import static app.revanced.extension.soundcloud.theme.effect.Keyframes.pulse;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Shader;

/**
 * «Новый год»: crisp frosty winter twilight warmed by festive pine-bough fairy lights, gently swaying holiday
 * ornaments/baubles along the garland, golden sparkler stars, and sparkling frost-white snow that catches the warm
 * holiday glow. All paths and shaders are prepared in {@link #layout} so drawing allocates nothing per frame.
 */
final class NewYearScene implements EffectScene {
    /** Bright, joyful holiday bulb colours glowing warmly against frosty midnight blue. */
    private static final int[] BULBS_DARK = {
            0xFFFFD166, // warm champagne gold
            0xFFFF4D6A, // festive ruby red
            0xFF3CE088, // evergreen emerald
            0xFFFF9642, // cozy tangerine amber
            0xFF7ED8FF, // crisp winter starlight blue
    };
    /** Rich jewel tones so the garland reads clearly on crisp snowy white. */
    private static final int[] BULBS_LIGHT = {
            0xFFD98B0F,
            0xFFC4253B,
            0xFF1A8752,
            0xFFD46418,
            0xFF2179AD,
    };

    private static final int GOLD_DARK = 0xFFFFC94D;
    private static final int GOLD_LIGHT = 0xFFC88A14;
    private static final int RUBY_DARK = 0xFFFF5E6C;
    private static final int EMERALD_DARK = 0xFF3CE088;
    private static final int FROST_SNOW = 0xFFEAF5FF;
    private static final int ICE_CRYSTAL = 0xFFC4E8FF;

    private static final class Bulb {
        float x, y;
        int colorIndex;
        float period, phase;
    }

    /** Small holiday ornament (bauble or hanging golden star) suspended below the garland arch. */
    private static final class Ornament {
        float anchorX, anchorY;
        float cordLen;
        float radius;
        int color;
        boolean star;
        float swayPeriod, swayPhase;
    }

    private static final class Sparkle {
        float x, yStart, travel, size, duration, delay, opacity, sway;
        boolean star;
        boolean ruby;
    }

    private static final class Flake {
        float x, size, duration, delay, opacity, sway, swayDuration, swayDelay;
        boolean crystal;
        float spin;
        boolean glints;
        boolean rubyGlint;
        float glintDuration, glintDelay;
    }

    private final EffectBrush brush;
    private final Sparkle[] sparkles;
    private final Flake[] flakes;

    private final Path wirePath = new Path();
    private final Path boughPath = new Path();
    private Bulb[] bulbs = new Bulb[0];
    private Ornament[] ornaments = new Ornament[0];
    private LinearGradient canopyShader;
    private float canopyHeight;
    private int lastW = -1, lastH = -1;

    NewYearScene(EffectBrush brush, float density) {
        this.brush = brush;
        ParticleRandom random = new ParticleRandom();

        // Warm golden festive starlight & cozy bokeh rising softly through the cool winter air.
        sparkles = new Sparkle[Particles.count(16, density)];
        for (int i = 0; i < sparkles.length; i++) {
            Sparkle s = sparkles[i] = new Sparkle();
            s.x = random.next();
            s.yStart = 0.22f + random.next() * 0.74f;
            s.travel = 95f + random.next() * 145f;
            s.size = 1.7f + random.next() * 2.5f;
            s.duration = 6f + random.next() * 6f;
            s.delay = -random.next() * s.duration;
            s.opacity = 0.48f + random.next() * 0.36f;
            s.sway = (random.next() * 2f - 1f) * 14f;
            s.star = random.next() < 0.55f;
            s.ruby = !s.star && random.next() < 0.30f;
        }

        // Crisp winter snowfall (frosty white & crystalline flakes catching warm garland light).
        flakes = new Flake[Particles.count(32, density)];
        for (int i = 0; i < flakes.length; i++) {
            Flake f = flakes[i] = new Flake();
            float depth = random.next();
            int layer = depth < 0.55f ? 0 : depth < 0.85f ? 1 : 2;
            f.size = layer == 0 ? 1.2f + random.next() * 0.8f : layer == 1 ? 2.0f + random.next() * 1.0f : 3.2f + random.next() * 1.3f;
            f.duration = layer == 0 ? 18f + random.next() * 6f : layer == 1 ? 12f + random.next() * 4f : 8.5f + random.next() * 3f;
            f.sway = layer == 0 ? 6f : layer == 1 ? 12f : 18f;
            f.opacity = layer == 0 ? 0.36f + random.next() * 0.14f : layer == 1 ? 0.58f + random.next() * 0.18f : 0.84f;
            f.x = random.next();
            f.delay = -random.next() * f.duration;
            f.swayDuration = 3.2f + random.next() * 3f;
            f.swayDelay = -random.next() * f.swayDuration;
            f.crystal = layer == 2 && random.next() < 0.55f;
            f.spin = (random.next() * 2f - 1f) * 24f;
            f.glints = random.next() < 0.36f;
            f.rubyGlint = random.next() < 0.30f;
            f.glintDuration = 5.5f + random.next() * 5f;
            f.glintDelay = -random.next() * f.glintDuration;
        }
    }

    /** Normalized catenary droop in [0..1] for a fraction across one garland span. */
    static float garlandSag(float spanProgress) {
        float t = Math.max(0f, Math.min(1f, spanProgress));
        return 4f * t * (1f - t);
    }

    @Override
    public void layout(Rect bounds) {
        int w = bounds.width();
        int h = bounds.height();
        if (w <= 0 || h <= 0 || (w == lastW && h == lastH)) return;
        lastW = w;
        lastH = h;
        float dp = brush.dp;
        boolean night = brush.isNight();

        // Crisp frosty winter sky sheen blended with warm golden garland radiance at the top edge.
        canopyHeight = Math.min(h * 0.24f, 112f * dp);
        int topFrost = night ? 0x2E7ED8FF : 0x2068B5E8;
        int midWarm = night ? 0x22FFC94D : 0x16D98B0F;
        canopyShader = new LinearGradient(0, 0, 0, canopyHeight,
                new int[]{topFrost, midWarm, 0x00000000},
                new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP);

        boolean compact = w < 190f * dp;
        int arcs = compact ? 1 : 2;
        int bulbsPerArc = compact ? 5 : 7;
        float baseY = Math.min(h * 0.04f, 6f * dp);
        float droop = Math.min(h * 0.14f, (compact ? 12f : 26f) * dp);

        wirePath.reset();
        boughPath.reset();
        Bulb[] list = new Bulb[arcs * bulbsPerArc];
        int idx = 0;
        float arcW = w / (float) arcs;
        for (int a = 0; a < arcs; a++) {
            float x0 = a * arcW;
            float xMid = x0 + arcW * 0.5f;
            float x1 = x0 + arcW;
            if (a == 0) {
                wirePath.moveTo(x0, baseY);
                boughPath.moveTo(x0, baseY - 2f * dp);
            }
            wirePath.quadTo(xMid, baseY + droop * 2f, x1, baseY);
            boughPath.quadTo(xMid, baseY + droop * 2f - 2f * dp, x1, baseY - 2f * dp);

            for (int b = 0; b < bulbsPerArc; b++) {
                float u = (b + 0.5f) / bulbsPerArc;
                Bulb bulb = new Bulb();
                bulb.x = x0 + u * arcW;
                bulb.y = baseY + droop * garlandSag(u) + 3.2f * dp;
                bulb.colorIndex = idx % BULBS_DARK.length;
                bulb.period = 2.4f + (idx % 4) * 0.65f;
                bulb.phase = (idx * 0.63f) % bulb.period;
                list[idx++] = bulb;
            }
        }
        bulbs = list;

        // Delicate hanging ornaments suspended from the garland (3 on full screens, 1 golden star on preview tiles).
        if (compact) {
            Ornament star = new Ornament();
            star.anchorX = w * 0.5f;
            star.anchorY = baseY + droop;
            star.cordLen = 7f * dp;
            star.radius = 3.6f * dp;
            star.color = night ? GOLD_DARK : GOLD_LIGHT;
            star.star = true;
            star.swayPeriod = 4.5f;
            star.swayPhase = 0f;
            ornaments = new Ornament[]{star};
        } else {
            float[] us = {0.25f, 0.50f, 0.75f};
            int[] cols = {
                    night ? RUBY_DARK : 0xFFC4253B,
                    night ? GOLD_DARK : GOLD_LIGHT,
                    night ? EMERALD_DARK : 0xFF1A8752,
            };
            boolean[] isStar = {false, true, false};
            Ornament[] hung = new Ornament[us.length];
            for (int i = 0; i < us.length; i++) {
                Ornament o = new Ornament();
                float gx = us[i] * w;
                float localU = (gx % arcW) / arcW;
                o.anchorX = gx;
                o.anchorY = baseY + droop * garlandSag(localU);
                o.cordLen = (i == 1 ? 15f : 11f) * dp;
                o.radius = (i == 1 ? 5.2f : 4.4f) * dp;
                o.color = cols[i];
                o.star = isStar[i];
                o.swayPeriod = 4.2f + i * 0.9f;
                o.swayPhase = i * 1.4f;
                hung[i] = o;
            }
            ornaments = hung;
        }
    }

    @Override
    public void draw(Canvas canvas, float time, float w, float h) {
        float dp = brush.dp;
        boolean night = brush.isNight();
        int[] palette = night ? BULBS_DARK : BULBS_LIGHT;
        int gold = night ? GOLD_DARK : GOLD_LIGHT;

        // 1. Frosty winter sky mist warmed by golden garland glow.
        if (canopyShader != null && canopyHeight > 0) {
            Paint shaded = brush.shaded;
            shaded.setShader(canopyShader);
            shaded.setAlpha(brush.getAlpha());
            canvas.drawRect(0, 0, w, canopyHeight, shaded);
        }

        // 2. Crisp winter snowfall that catches the warm golden & ruby glow of the garland.
        float fall = h + 20f * dp;
        for (Flake f : flakes) {
            float t = progress(time, f.duration, f.delay);
            float s = progress(time, f.swayDuration, f.swayDelay);
            if (t < 0 || s < 0) continue;
            float x = f.x * w + (float) Math.sin(2.0 * Math.PI * s) * f.sway * dp;
            float y = -10f * dp + fall * t;
            float radius = f.size * dp * 0.5f;
            float opacity = f.opacity * (t > 0.88f ? (1f - t) / 0.12f : 1f);
            if (!night) opacity *= 0.62f;

            float glint = 0f;
            if (f.glints) {
                float g = progress(time, f.glintDuration, f.glintDelay);
                if (g >= 0f && g < 0.14f) glint = pulse(g / 0.14f);
            }
            int glintColor = f.rubyGlint ? (night ? RUBY_DARK : 0xFFC4253B) : gold;
            if (glint > 0f) {
                brush.halo(canvas, x, y, radius * 4.4f, glintColor, opacity * glint * (night ? 0.92f : 0.52f));
            }
            int baseSnow = night ? (f.crystal ? ICE_CRYSTAL : FROST_SNOW) : 0xFF7FA6C9;
            int color = glint > 0f ? blend(baseSnow, glintColor, 0.82f * glint) : baseSnow;

            if (f.crystal) {
                crystal(canvas, x, y, radius * 2.4f, f.spin * time, color, opacity);
            } else {
                if (f.size > 2.8f) brush.halo(canvas, x, y, radius * 1.8f, color, opacity * 0.45f);
                brush.circle(canvas, x, y, radius, color, opacity);
            }
        }

        // 3. Warm golden festive sparkler stars & cozy bokeh rising through the frosty night.
        for (Sparkle sp : sparkles) {
            float t = progress(time, sp.duration, sp.delay);
            if (t < 0) continue;
            float fade = pulse(t);
            float opacity = sp.opacity * fade * (night ? 1f : 0.62f);
            if (opacity <= 0.01f) continue;
            float x = sp.x * w + (float) Math.sin(t * Math.PI * 2.0) * sp.sway * dp;
            float y = sp.yStart * h - EffectBrush.travel(sp.travel, h) * t;
            float r = sp.size * dp * (0.75f + 0.38f * fade);
            int color = sp.ruby ? (night ? RUBY_DARK : 0xFFC4253B) : gold;

            brush.halo(canvas, x, y, r * 3.3f, color, opacity * (night ? 0.78f : 0.42f));
            if (sp.star) {
                star(canvas, x, y, r * 1.8f, color, opacity);
            } else {
                brush.circle(canvas, x, y, r * 0.88f, color, opacity);
            }
        }

        // 4. Pine-bough garland drape, hanging holiday ornaments, and warm twinkling fairy lights.
        if (bulbs.length > 0) {
            Paint paint = brush.paint;
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);

            // Soft evergreen pine garland silhouette behind the wire.
            paint.setStrokeWidth(Math.max(2f, 4.2f * dp));
            int pineColor = night ? 0xFF194534 : 0xFF286B50;
            paint.setColor(EffectBrush.withAlpha(pineColor, (night ? 0.48f : 0.32f) * brush.getAlpha() / 255f));
            canvas.drawPath(boughPath, paint);

            // Delicate metallic cord.
            paint.setStrokeWidth(Math.max(1f, 1.1f * dp));
            int wireColor = night ? 0xFF4F6B78 : 0xFF6B7B8C;
            paint.setColor(EffectBrush.withAlpha(wireColor, (night ? 0.70f : 0.48f) * brush.getAlpha() / 255f));
            canvas.drawPath(wirePath, paint);

            // Gently swaying ornaments hanging from the garland.
            for (Ornament o : ornaments) {
                float sway = (float) Math.sin(2.0 * Math.PI * (time + o.swayPhase) / o.swayPeriod) * 2.4f * dp;
                float ox = o.anchorX + sway;
                float oy = o.anchorY + o.cordLen;
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, 0.85f * dp));
                paint.setColor(EffectBrush.withAlpha(gold, (night ? 0.55f : 0.45f) * brush.getAlpha() / 255f));
                canvas.drawLine(o.anchorX, o.anchorY, ox, oy - o.radius * 0.6f, paint);
                paint.setStyle(Paint.Style.FILL);
                if (o.star) {
                    brush.halo(canvas, ox, oy, o.radius * 2.4f, o.color, night ? 0.75f : 0.45f);
                    star(canvas, ox, oy, o.radius * 1.15f, o.color, night ? 0.95f : 0.85f);
                } else {
                    brush.halo(canvas, ox, oy, o.radius * 2.2f, o.color, night ? 0.65f : 0.38f);
                    brush.circle(canvas, ox, oy, o.radius, o.color, night ? 0.88f : 0.78f);
                    brush.circle(canvas, ox - o.radius * 0.30f, oy - o.radius * 0.30f,
                            o.radius * 0.34f, 0xFFFFFBF0, night ? 0.75f : 0.65f);
                }
            }

            paint.setStyle(Paint.Style.FILL);
            float bulbRadius = Math.max(2.0f, 3.2f * dp);
            for (Bulb b : bulbs) {
                float wave = 0.5f + 0.5f * (float) Math.sin(2.0 * Math.PI * (time + b.phase) / b.period);
                float glow = 0.46f + 0.54f * wave;
                int color = palette[b.colorIndex];
                brush.halo(canvas, b.x, b.y, bulbRadius * (2.8f + 1.2f * wave), color, glow * (night ? 0.96f : 0.58f));
                brush.circle(canvas, b.x, b.y, bulbRadius * (0.92f + 0.14f * wave), color, 0.62f + 0.38f * wave);
                brush.circle(canvas, b.x - bulbRadius * 0.25f, b.y - bulbRadius * 0.25f,
                        bulbRadius * 0.38f, 0xFFFFFBF0, (night ? 0.84f : 0.68f) * glow);
            }
        }
    }

    /** Four-pointed festive star glint: two crisp perpendicular strokes + glowing core. */
    private void star(Canvas canvas, float x, float y, float radius, int color, float opacity) {
        Paint paint = brush.paint;
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(Math.max(1f, 1.0f * brush.dp));
        paint.setColor(EffectBrush.withAlpha(color, opacity * brush.getAlpha() / 255f));
        canvas.drawLine(x - radius, y, x + radius, y, paint);
        canvas.drawLine(x, y - radius, x, y + radius, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setStrokeCap(Paint.Cap.BUTT);
        brush.circle(canvas, x, y, radius * 0.30f, 0xFFFFFBF0, opacity);
    }

    /** Six-armed snow crystal matching Winter's crisp geometric flakes. */
    private void crystal(Canvas canvas, float x, float y, float radius, float angle, int color, float opacity) {
        Paint paint = brush.paint;
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(Math.max(1f, 0.85f * brush.dp));
        paint.setColor(EffectBrush.withAlpha(color, opacity * brush.getAlpha() / 255f));
        canvas.save();
        canvas.translate(x, y);
        canvas.rotate(angle);
        float twig = radius * 0.38f;
        for (int arm = 0; arm < 6; arm++) {
            canvas.drawLine(0, 0, 0, -radius, paint);
            float at = -radius * 0.58f;
            canvas.drawLine(0, at, -twig * 0.7f, at - twig * 0.7f, paint);
            canvas.drawLine(0, at, twig * 0.7f, at - twig * 0.7f, paint);
            canvas.rotate(60);
        }
        canvas.restore();
        paint.setStyle(Paint.Style.FILL);
        paint.setStrokeCap(Paint.Cap.BUTT);
    }
}
