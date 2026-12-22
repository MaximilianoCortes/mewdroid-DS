package ch.plum.mewgenics;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

/**
 * Full-screen 60 FPS Flash-vector animated loading scene for MewDroid DS:
 * Shows the Mewgenics hillside, drifting chimney smoke, animated wooden house door,
 * and both of the user's cats chatting, deciding to head to the crooked house,
 * hop-walking up the footpath together, and hopping inside!
 */
final class MewLoadingSceneView extends View {
    private static final float VW = 1280f;
    private static final float VH = 720f;

    private static final int INK = 0xFF0E0C0B;
    private static final int FUR_WHITE = 0xFFF3EFE5;
    private static final int FUR_CHARCOAL = 0xFF454549;
    private static final int FUR_GREY = 0xFF6E7176;
    private static final int COLLAR_YELLOW = 0xFFE7B73A;
    private static final int COLLAR_GREEN = 0xFF4C8755;
    private static final int BELL_GOLD = 0xFFF0C442;

    private final Bitmap bg;
    private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tmpPath = new Path();
    private final Path clipPath = new Path();
    private final RectF tmpRect = new RectF();
    private final Matrix bgMat = new Matrix();

    private long startMs;
    private boolean running;

    MewLoadingSceneView(Context ctx) {
        super(ctx);
        bg = BitmapFactory.decodeResource(ctx.getResources(), R.drawable.mew_loading_bg);
        fillP.setStyle(Paint.Style.FILL);
        strokeP.setStyle(Paint.Style.STROKE);
        strokeP.setStrokeCap(Paint.Cap.ROUND);
        strokeP.setStrokeJoin(Paint.Join.ROUND);
        strokeP.setColor(INK);
        startMs = SystemClock.uptimeMillis();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        running = true;
        startMs = SystemClock.uptimeMillis();
        postInvalidateOnAnimation();
    }

    @Override protected void onDetachedFromWindow() {
        running = false;
        super.onDetachedFromWindow();
    }

    private static float clamp01(float v) { return v < 0f ? 0f : (v > 1f ? 1f : v); }
    private static float smooth(float v) { float c = clamp01(v); return c * c * (3f - 2f * c); }
    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    /** Quadratic Bezier along the dirt footpath from left hillside up to the house doorway. */
    private static void hillPos(float u, float x0, float y0, float xMid, float yMid, float x1, float y1, float[] out) {
        float inv = 1f - u;
        out[0] = inv * inv * x0 + 2f * inv * u * xMid + u * u * x1;
        out[1] = inv * inv * y0 + 2f * inv * u * yMid + u * u * y1;
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        float elapsed = (SystemClock.uptimeMillis() - startMs) / 1000f;
        // Play the story ONCE cleanly (no restart loop!): once both cats enter the house (~7.4s),
        // keep the cozy warm lit window & drifting chimney smoke alive until the game fades in.
        float t = elapsed;

        // CENTER_CROP transform from virtual 1280x720 scene space to physical display
        float sc = Math.max((float) w / VW, (float) h / VH);
        float dx = (w - VW * sc) * 0.5f;
        float dy = (h - VH * sc) * 0.5f;

        c.save();
        c.translate(dx, dy);
        c.scale(sc, sc);

        // 1. Hillside backdrop
        if (bg != null) {
            bgMat.reset();
            bgMat.setScale(VW / bg.getWidth(), VH / bg.getHeight());
            c.drawBitmap(bg, bgMat, null);
        } else {
            c.drawColor(0xFF8C958E);
        }

        // 2. Continuously drifting chimney smoke puffs (top of chimney at 930, 176)
        drawChimneySmoke(c, elapsed);

        // 3. House doorway animation (door opens at 5.7s..6.15s, stays open while cats enter, closes 7.25s..7.65s)
        float doorOpen = 0f;
        if (t >= 5.7f && t < 6.15f) doorOpen = smooth((t - 5.7f) / 0.45f);
        else if (t >= 6.15f && t < 7.25f) doorOpen = 1f;
        else if (t >= 7.25f && t < 7.65f) doorOpen = 1f - smooth((t - 7.25f) / 0.40f);

        // Warm cozy house window glow stays lit (with gentle breathing flicker) once cats enter!
        float winGlow = t < 6.4f ? 0f
                : (t < 6.85f ? smooth((t - 6.4f) / 0.45f)
                : 0.90f + 0.10f * (float) Math.sin((t - 6.85f) * 3.1f));
        drawHouseDoorAndWindow(c, doorOpen, winGlow);

        // 4. Story choreography for both cats!
        //    0.0 - 1.3s : Idle chatting on left hill
        //    1.3 - 3.0s : Cow cat points at house with speech bubble; Grey tuxedo cat blinks happily & nods
        //    3.0 - 6.1s : Both hop-walk together up the footpath to the house doorway
        //    6.1 - 7.25s: Grey cat hops through open door, Cow cat waves goodbye then hops inside
        //    7.25- 8.4s : Cozy closed door beat, then gentle fade-in on left hill for seamless loop
        float introAlpha = t < 0.45f ? smooth(t / 0.45f) : 1f;

        float[] posCow = new float[2];
        float[] posTux = new float[2];
        float scCow = 0.56f, scTux = 0.56f;
        float hopCow = 0f, hopTux = 0f;
        float walkPhaseCow = t * 5.2f, walkPhaseTux = t * 5.2f + 1.4f;
        boolean cowPointing = false;
        boolean cowWaving = false;
        boolean cowBlink = false;
        boolean tuxBlink = false;
        float cowAlpha = introAlpha, tuxAlpha = introAlpha;
        float cowLookDir = 1f;  // +1 looking right toward tux/house
        float tuxLookDir = -1f; // -1 looking left toward cow, +1 looking right toward house

        if (t < 3.0f) {
            posCow[0] = 265f; posCow[1] = 485f;
            posTux[0] = 430f; posTux[1] = 498f;
            scCow = 0.56f; scTux = 0.56f;
            if (t >= 1.25f && t < 2.95f) {
                cowPointing = true;
                hopCow = Math.abs((float) Math.sin((t - 1.25f) * 6.8f)) * 16f;
            } else {
                hopCow = (float) Math.sin(t * 3.2f) * 4f;
            }
            if (t >= 1.95f && t < 2.95f) {
                tuxBlink = true;
                tuxLookDir = 1f;
                hopTux = Math.abs((float) Math.sin((t - 1.95f) * 7.4f)) * 18f;
            } else {
                hopTux = (float) Math.sin(t * 3.0f + 1.1f) * 4f;
            }
            cowBlink = (t > 0.55f && t < 0.78f);
        } else if (t < 6.15f) {
            // Walk-hop together along the hillside footpath up to the doorway!
            float u = smooth((t - 3.0f) / 3.15f);
            float uTux = smooth((t - 3.0f) / 3.00f);
            float uCow = smooth((t - 3.15f) / 3.00f);
            hillPos(uCow, 265f, 485f, 545f, 412f, 818f, 382f, posCow);
            hillPos(uTux, 430f, 498f, 650f, 420f, 868f, 378f, posTux);
            scCow = lerp(0.56f, 0.35f, uCow);
            scTux = lerp(0.56f, 0.35f, uTux);

            float stepsCow = (t - 3.15f) * 3.4f;
            float stepsTux = (t - 3.00f) * 3.4f;
            float envCow = clamp01(1f - Math.abs(uCow - 0.5f) * 1.95f) * 0.4f + 0.6f;
            float envTux = clamp01(1f - Math.abs(uTux - 0.5f) * 1.95f) * 0.4f + 0.6f;
            hopCow = uCow > 0f && uCow < 0.99f ? Math.abs((float) Math.sin(stepsCow * Math.PI)) * 28f * scCow / 0.56f * envCow : 0f;
            hopTux = uTux > 0f && uTux < 0.99f ? Math.abs((float) Math.sin(stepsTux * Math.PI)) * 28f * scTux / 0.56f * envTux : 0f;
            walkPhaseCow = stepsCow * (float) Math.PI * 2f;
            walkPhaseTux = stepsTux * (float) Math.PI * 2f;
            tuxLookDir = 1f;
            cowLookDir = 1f;
            cowBlink = (u > 0.42f && u < 0.50f);
            tuxBlink = (u > 0.68f && u < 0.76f);

            // Cute tiny dust puffs behind their paws as they hop up the hill!
            drawFootDust(c, posCow[0] - 22f * scCow, posCow[1] + 85f * scCow, stepsCow, scCow);
            drawFootDust(c, posTux[0] - 22f * scTux, posTux[1] + 85f * scTux, stepsTux, scTux);
        } else if (t < 7.25f) {
            // Arrived at doorway! Tux hops inside first (6.15-6.65), Cow waves happily then hops inside (6.55-7.15)
            float uTuxIn = smooth((t - 6.15f) / 0.50f);
            posTux[0] = lerp(868f, 874f, uTuxIn);
            posTux[1] = lerp(378f, 366f, uTuxIn);
            scTux = lerp(0.35f, 0.28f, uTuxIn);
            hopTux = (float) Math.sin(uTuxIn * Math.PI) * 18f;
            tuxAlpha = 1f - smooth((t - 6.38f) / 0.28f);
            tuxBlink = true;
            tuxLookDir = 1f;

            if (t < 6.62f) {
                posCow[0] = 818f; posCow[1] = 382f;
                scCow = 0.35f;
                cowWaving = true;
                cowBlink = true;
                hopCow = Math.abs((float) Math.sin((t - 6.15f) * 8f)) * 10f;
            } else {
                float uCowIn = smooth((t - 6.62f) / 0.52f);
                posCow[0] = lerp(818f, 872f, uCowIn);
                posCow[1] = lerp(382f, 366f, uCowIn);
                scCow = lerp(0.35f, 0.28f, uCowIn);
                hopCow = (float) Math.sin(uCowIn * Math.PI) * 20f;
                cowAlpha = 1f - smooth((t - 6.90f) / 0.26f);
                cowBlink = true;
            }
        } else {
            cowAlpha = 0f;
            tuxAlpha = 0f;
        }

        // Draw back cat first for proper depth overlap
        if (tuxAlpha > 0.01f) {
            drawCat(c, posTux[0], posTux[1] - hopTux, posTux[1], scTux, false, walkPhaseTux,
                    tuxLookDir, false, false, tuxBlink, true, tuxAlpha);
        }
        if (cowAlpha > 0.01f) {
            drawCat(c, posCow[0], posCow[1] - hopCow, posCow[1], scCow, true, walkPhaseCow,
                    cowLookDir, cowPointing, cowWaving, cowBlink, false, cowAlpha);
        }

        // 5. Hand-drawn Mewgenics speech bubble ("Let's go to the house!") during decision phase (1.3s - 2.95s)
        if (t >= 1.30f && t < 3.05f) {
            float pop = t < 1.55f ? smooth((t - 1.30f) / 0.25f)
                    : (t > 2.80f ? 1f - smooth((t - 2.80f) / 0.25f) : 1f);
            drawHouseSpeechBubble(c, posCow[0] + 22f, posCow[1] - 135f - hopCow * 0.5f, pop);
        }
        // Cute agreement '!' bubble over Grey Tuxedo Cat when it nods!
        if (t >= 1.98f && t < 2.98f) {
            float pop = t < 2.18f ? smooth((t - 1.98f) / 0.20f)
                    : (t > 2.78f ? 1f - smooth((t - 2.78f) / 0.20f) : 1f);
            drawAgreeBubble(c, posTux[0] + 18f, posTux[1] - 125f - hopTux * 0.5f, pop);
        }

        c.restore();

        if (running) postInvalidateOnAnimation();
    }

    private void drawChimneySmoke(Canvas c, float sec) {
        for (int i = 0; i < 4; i++) {
            float p = ((sec * 0.32f) + i * 0.25f) % 1f;
            float sx = 930f - p * 55f + (float) Math.sin(p * 6f + i) * 10f;
            float sy = 170f - p * 125f;
            float rx = 20f + p * 34f;
            float ry = 13f + p * 20f;
            int alpha = (int) (135 * Math.sin(p * Math.PI));
            fillP.setColor((alpha << 24) | 0x006C746F);
            tmpRect.set(sx - rx, sy - ry, sx + rx, sy + ry);
            c.drawOval(tmpRect, fillP);
        }
    }

    private void drawHouseDoorAndWindow(Canvas c, float open, float winGlow) {
        // Warm glowing window when cats enter the house
        if (winGlow > 0.01f) {
            int a = (int) (220 * winGlow);
            fillP.setColor((a << 24) | 0x00F2C96B);
            c.drawRect(751f, 307f, 809f, 357f, fillP);
            strokeP.setStrokeWidth(4.0f);
            c.drawLine(780f, 307f, 780f, 357f, strokeP);
            c.drawLine(751f, 332f, 809f, 332f, strokeP);
        }

        // Warm cozy amber interior inside doorway when open
        if (open > 0.02f) {
            int a = (int) (240 * open);
            fillP.setColor((a << 24) | 0x00EBB956);
            c.drawRect(841f, 303f, 899f, 398f, fillP);
        }

        // Swinging wooden door leaf (hinged on left edge x=841, foreshortens smoothly as it swings open!)
        float doorW = lerp(58f, 16f, open);
        float skewY = open * 12f;
        tmpPath.reset();
        tmpPath.moveTo(841f, 303f);
        tmpPath.lineTo(841f + doorW, 302f - skewY);
        tmpPath.lineTo(841f + doorW, 398f + skewY * 0.5f);
        tmpPath.lineTo(841f, 400f);
        tmpPath.close();

        fillP.setColor(0xFF6B5F54);
        c.drawPath(tmpPath, fillP);
        strokeP.setStrokeWidth(4.5f);
        c.drawPath(tmpPath, strokeP);

        // Little doorknob
        if (doorW > 22f) {
            fillP.setColor(0xFFE0B44A);
            c.drawCircle(841f + doorW * 0.78f, 354f, 4.2f, fillP);
            strokeP.setStrokeWidth(2.6f);
            c.drawCircle(841f + doorW * 0.78f, 354f, 4.2f, strokeP);
        }
    }

    private void drawFootDust(Canvas c, float x, float y, float steps, float sc) {
        float frac = steps - (float) Math.floor(steps);
        if (frac < 0.05f || frac > 0.65f) return;
        float u = (frac - 0.05f) / 0.60f;
        int alpha = (int) (130 * (1f - u));
        fillP.setColor((alpha << 24) | 0x00ECE7D8);
        float r = (8f + u * 12f) * sc / 0.5f;
        c.drawCircle(x - u * 18f, y - u * 10f, r, fillP);
        c.drawCircle(x - u * 10f - 8f, y - u * 5f + 4f, r * 0.7f, fillP);
    }

    private void drawHouseSpeechBubble(Canvas c, float cx, float cy, float pop) {
        if (pop <= 0.01f) return;
        c.save();
        c.translate(cx, cy);
        c.scale(pop, pop);

        // Hand-drawn comic speech bubble
        tmpRect.set(-46f, -38f, 46f, 26f);
        fillP.setColor(0xFFF7F4EB);
        c.drawRoundRect(tmpRect, 20f, 20f, fillP);
        // Little pointer tail
        tmpPath.reset();
        tmpPath.moveTo(-16f, 22f);
        tmpPath.lineTo(-26f, 42f);
        tmpPath.lineTo(2f, 24f);
        tmpPath.close();
        c.drawPath(tmpPath, fillP);

        strokeP.setStrokeWidth(5.0f);
        c.drawRoundRect(tmpRect, 20f, 20f, strokeP);
        c.drawLine(-16f, 25f, -26f, 42f, strokeP);
        c.drawLine(-26f, 42f, 0f, 25f, strokeP);

        // Cute mini crooked house icon inside bubble!
        fillP.setColor(0xFFCFA560);
        c.drawRect(-18f, -8f, 18f, 15f, fillP);
        strokeP.setStrokeWidth(3.6f);
        c.drawRect(-18f, -8f, 18f, 15f, strokeP);
        tmpPath.reset();
        tmpPath.moveTo(-24f, -6f);
        tmpPath.lineTo(0f, -26f);
        tmpPath.lineTo(24f, -6f);
        tmpPath.close();
        fillP.setColor(0xFF5A554E);
        c.drawPath(tmpPath, fillP);
        c.drawPath(tmpPath, strokeP);
        // Little door in mini house
        fillP.setColor(0xFF473E36);
        c.drawRect(-5f, 1f, 5f, 15f, fillP);
        c.restore();
    }

    private void drawAgreeBubble(Canvas c, float cx, float cy, float pop) {
        if (pop <= 0.01f) return;
        c.save();
        c.translate(cx, cy);
        c.scale(pop, pop);
        tmpRect.set(-28f, -28f, 28f, 22f);
        fillP.setColor(0xFFF7F4EB);
        c.drawRoundRect(tmpRect, 16f, 16f, fillP);
        strokeP.setStrokeWidth(4.8f);
        c.drawRoundRect(tmpRect, 16f, 16f, strokeP);
        // Cute chunky '!' inside
        strokeP.setStrokeWidth(6.2f);
        c.drawLine(0f, -16f, 0f, 1f, strokeP);
        fillP.setColor(INK);
        c.drawCircle(0f, 11f, 3.6f, fillP);
        c.restore();
    }

    /**
     * Draws one authentic Mewgenics Flash-vector cat (matching our exact character design!):
     * Closed fat-ink oval head, separate triangular ears behind head, wide-set bean dot eyes,
     * comma eyebrows, wide 'ω' mouth, collar & bell, wagging tail, and animated paws/mini-DS.
     */
    private void drawCat(
            Canvas c, float x, float y, float groundY, float sc, boolean isCow,
            float phase, float lookDir, boolean pointing, boolean waving, boolean blink,
            boolean holdingDs, float alpha) {
        int a = (int) (255 * clamp01(alpha));
        if (a <= 2) return;

        // Ground shadow anchored to hill surface (shrinks slightly when jumping!)
        float jumpH = Math.max(0f, groundY - y);
        float shSc = Math.max(0.65f, 1f - jumpH / 110f);
        fillP.setColor(((int) (52 * clamp01(alpha)) << 24));
        tmpRect.set(x - 108f * sc * shSc, groundY + 158f * sc - 20f * sc * shSc,
                x + 108f * sc * shSc, groundY + 158f * sc + 20f * sc * shSc);
        c.drawOval(tmpRect, fillP);

        c.save();
        c.translate(x, y);
        c.scale(sc, sc);
        if (a < 250) {
            c.saveLayerAlpha(-220f, -220f, 220f, 240f, a);
        }

        float sway = (float) Math.sin(phase);
        float rot = (isCow ? -3f : 3f) + sway * 4.5f;
        float lw = 14.5f;
        int fur = isCow ? FUR_WHITE : FUR_GREY;
        int earFur = isCow ? FUR_CHARCOAL : FUR_GREY;

        c.rotate(rot * 0.55f);

        // 1. Wagging curved noodle tail
        float tw = sway * 24f;
        tmpPath.reset();
        if (isCow) {
            tmpPath.moveTo(-64f, 124f);
            tmpPath.cubicTo(-125f, 118f + tw * 0.3f, -172f, 82f + tw, -156f, 44f + tw);
            tmpPath.cubicTo(-144f, 20f + tw, -118f, 28f + tw, -122f, 54f + tw * 0.8f);
            tmpPath.cubicTo(-128f, 76f + tw * 0.4f, -100f, 94f, -60f, 96f);
            tmpPath.close();
        } else {
            tmpPath.moveTo(64f, 124f);
            tmpPath.cubicTo(125f, 118f + tw * 0.3f, 172f, 82f + tw, 156f, 44f + tw);
            tmpPath.cubicTo(144f, 20f + tw, 118f, 28f + tw, 122f, 54f + tw * 0.8f);
            tmpPath.cubicTo(128f, 76f + tw * 0.4f, 100f, 94f, 60f, 96f);
            tmpPath.close();
        }
        fillP.setColor(earFur);
        c.drawPath(tmpPath, fillP);
        strokeP.setStrokeWidth(lw);
        c.drawPath(tmpPath, strokeP);

        // 2. Animated stubby feet (swinging opposite each other during walk-hop!)
        float legSwing = (float) Math.sin(phase) * 16f;
        drawOvalFilledStroked(c, -46f + legSwing * 0.5f, 172f - Math.max(0f, legSwing * 0.6f), 30f, 21f, -10f + legSwing, FUR_WHITE, lw);
        drawOvalFilledStroked(c, 48f - legSwing * 0.5f, 172f - Math.max(0f, -legSwing * 0.6f), 30f, 21f, 10f - legSwing, FUR_WHITE, lw);

        // 3. Stubby sausage torso + markings
        tmpRect.set(-78f, 48f, 78f, 190f);
        fillP.setColor(fur);
        c.drawOval(tmpRect, fillP);
        c.save();
        clipPath.reset();
        clipPath.addOval(tmpRect, Path.Direction.CW);
        c.clipPath(clipPath);
        if (isCow) {
            fillP.setColor(FUR_CHARCOAL);
            c.drawCircle(-62f, 124f, 34f, fillP);
            c.drawCircle(66f, 134f, 28f, fillP);
        } else {
            fillP.setColor(FUR_WHITE);
            tmpRect.set(-48f, 76f, 44f, 184f);
            c.drawOval(tmpRect, fillP);
        }
        c.restore();
        tmpRect.set(-78f, 48f, 78f, 190f);
        strokeP.setStrokeWidth(lw);
        c.drawOval(tmpRect, strokeP);

        // 4. Arms (pointing toward house / waving goodbye / idle!)
        if (isCow) {
            drawOvalFilledStroked(c, -80f, 118f, 21f, 33f, 26f + sway * 8f, FUR_WHITE, lw);
            float armAng = pointing ? -78f - sway * 16f : (waving ? -130f + sway * 24f : -108f + sway * 10f);
            float armX = pointing ? 104f : 96f;
            float armY = pointing ? 86f : 78f;
            drawOvalFilledStroked(c, armX, armY, 21f, 40f, armAng, FUR_WHITE, lw);
        } else {
            drawOvalFilledStroked(c, 78f, 118f, 21f, 33f, -22f - sway * 8f, FUR_GREY, lw);
        }

        // 5. Collar + gold bell
        tmpPath.reset();
        tmpPath.moveTo(-68f, 64f);
        tmpPath.cubicTo(-22f, 94f, 24f, 94f, 68f, 62f);
        tmpPath.cubicTo(74f, 76f, 74f, 90f, 66f, 98f);
        tmpPath.cubicTo(22f, 124f, -24f, 124f, -66f, 100f);
        tmpPath.cubicTo(-74f, 90f, -74f, 76f, -68f, 64f);
        tmpPath.close();
        fillP.setColor(isCow ? COLLAR_YELLOW : COLLAR_GREEN);
        c.drawPath(tmpPath, fillP);
        strokeP.setStrokeWidth(lw * 0.72f);
        c.drawPath(tmpPath, strokeP);
        drawOvalFilledStroked(c, 2f + sway * 4f, 114f, 16f, 15f, 0f, BELL_GOLD, lw * 0.68f);

        // 6. Head group (separate ears BEHIND complete closed bean head!)
        c.save();
        c.translate(0f, -22f);
        c.rotate(rot * 0.65f);

        // Left ear
        tmpPath.reset();
        tmpPath.moveTo(-98f, -44f);
        tmpPath.cubicTo(-120f, -86f, -116f, -126f, -98f, -130f);
        tmpPath.cubicTo(-80f, -134f, -48f, -112f, -32f, -92f);
        tmpPath.close();
        fillP.setColor(earFur);
        c.drawPath(tmpPath, fillP);
        strokeP.setStrokeWidth(lw);
        c.drawPath(tmpPath, strokeP);

        // Right ear
        tmpPath.reset();
        tmpPath.moveTo(32f, -94f);
        tmpPath.cubicTo(56f, -120f, 88f, -142f, 106f, -136f);
        tmpPath.cubicTo(122f, -130f, 118f, -80f, 98f, -40f);
        tmpPath.close();
        c.drawPath(tmpPath, fillP);
        c.drawPath(tmpPath, strokeP);

        // Closed bean head fill + fur patches clipped cleanly inside!
        tmpRect.set(-118f, -100f, 118f, 102f);
        fillP.setColor(fur);
        c.drawOval(tmpRect, fillP);

        c.save();
        clipPath.reset();
        clipPath.addOval(tmpRect, Path.Direction.CW);
        c.clipPath(clipPath);
        if (isCow) {
            fillP.setColor(FUR_CHARCOAL);
            tmpPath.reset();
            tmpPath.moveTo(-140f, -130f);
            tmpPath.cubicTo(-62f, -138f, -16f, -118f, -10f, -86f);
            tmpPath.cubicTo(-24f, -52f, -68f, -28f, -132f, -20f);
            tmpPath.close();
            c.drawPath(tmpPath, fillP);
            tmpPath.reset();
            tmpPath.moveTo(22f, -122f);
            tmpPath.cubicTo(74f, -136f, 140f, -126f, 140f, -76f);
            tmpPath.cubicTo(138f, -42f, 134f, -28f, 124f, -22f);
            tmpPath.cubicTo(72f, -30f, 34f, -60f, 22f, -122f);
            tmpPath.close();
            c.drawPath(tmpPath, fillP);
        } else {
            fillP.setColor(FUR_WHITE);
            tmpPath.reset();
            tmpPath.moveTo(0f, -62f);
            tmpPath.cubicTo(14f, -32f, 24f, -2f, 44f, 14f);
            tmpPath.cubicTo(80f, 36f, 118f, 34f, 130f, 46f);
            tmpPath.lineTo(130f, 130f);
            tmpPath.lineTo(-130f, 130f);
            tmpPath.lineTo(-130f, 44f);
            tmpPath.cubicTo(-114f, 30f, -76f, 34f, -42f, 12f);
            tmpPath.cubicTo(-20f, -4f, -12f, -34f, 0f, -62f);
            tmpPath.close();
            c.drawPath(tmpPath, fillP);
        }
        c.restore();

        // Complete jet-black head outline
        tmpRect.set(-118f, -100f, 118f, 102f);
        strokeP.setStrokeWidth(lw);
        c.drawOval(tmpRect, strokeP);

        // Authentic Mewgenics Face (shifted gently toward lookDir!)
        float fx = lookDir * 9f;
        if (blink) {
            strokeP.setStrokeWidth(lw * 0.85f);
            drawArcStroke(c, fx - 74f, 6f, fx - 58f, -10f, fx - 42f, 6f);
            drawArcStroke(c, fx + 42f, 4f, fx + 58f, -12f, fx + 74f, 4f);
        } else {
            fillP.setColor(INK);
            tmpRect.set(fx - 76f, -10f, fx - 44f, 18f);
            c.drawOval(tmpRect, fillP);
            tmpRect.set(fx + 42f, -12f, fx + 74f, 16f);
            c.drawOval(tmpRect, fillP);
        }
        // Expressive comma eyebrows
        strokeP.setStrokeWidth(lw * 0.72f);
        drawArcStroke(c, fx - 72f, -32f, fx - 54f, -40f, fx - 36f, -34f);
        drawArcStroke(c, fx + 36f, -36f, fx + 55f, -42f, fx + 74f, -32f);

        // Wide goofy floating 'ω' mouth (NO triangle nose!)
        strokeP.setStrokeWidth(lw * 0.88f);
        tmpPath.reset();
        tmpPath.moveTo(fx - 32f, 14f);
        tmpPath.cubicTo(fx - 36f, 42f, fx - 6f, 46f, fx, 24f);
        tmpPath.cubicTo(fx + 6f, 46f, fx + 36f, 42f, fx + 32f, 12f);
        c.drawPath(tmpPath, strokeP);
        c.restore();

        // 7. Mini Charcoal DS held by Grey Tuxedo Cat!
        if (holdingDs) {
            c.save();
            c.translate(-74f, 96f + sway * 4f);
            c.rotate(-14f + sway * 5f);
            // Top lid
            tmpRect.set(-48f, -46f, 46f, 12f);
            fillP.setColor(0xFF58575A);
            c.drawRoundRect(tmpRect, 8f, 8f, fillP);
            strokeP.setStrokeWidth(lw * 0.65f);
            c.drawRoundRect(tmpRect, 8f, 8f, strokeP);
            tmpRect.set(-34f, -34f, 32f, 2f);
            fillP.setColor(0xFFF3ECE0);
            c.drawRect(tmpRect, fillP);
            strokeP.setStrokeWidth(lw * 0.42f);
            c.drawRect(tmpRect, strokeP);
            // Bottom lid
            tmpRect.set(-44f, 14f, 52f, 68f);
            fillP.setColor(0xFF434245);
            c.drawRoundRect(tmpRect, 8f, 8f, fillP);
            strokeP.setStrokeWidth(lw * 0.65f);
            c.drawRoundRect(tmpRect, 8f, 8f, strokeP);
            tmpRect.set(-28f, 24f, 34f, 56f);
            fillP.setColor(0xFFF3ECE0);
            c.drawRect(tmpRect, fillP);
            strokeP.setStrokeWidth(lw * 0.42f);
            c.drawRect(tmpRect, strokeP);
            // Little white paw holding side of DS
            drawOvalFilledStroked(c, 54f, 40f, 24f, 18f, -12f, FUR_WHITE, lw * 0.78f);
            c.restore();
        }

        if (a < 250) c.restore();
        c.restore();
    }

    private void drawOvalFilledStroked(Canvas c, float cx, float cy, float rx, float ry, float rotDeg, int fc, float lw) {
        c.save();
        c.translate(cx, cy);
        if (rotDeg != 0f) c.rotate(rotDeg);
        tmpRect.set(-rx, -ry, rx, ry);
        fillP.setColor(fc);
        c.drawOval(tmpRect, fillP);
        strokeP.setStrokeWidth(lw);
        c.drawOval(tmpRect, strokeP);
        c.restore();
    }

    private void drawArcStroke(Canvas c, float x0, float y0, float cx, float cy, float x1, float y1) {
        tmpPath.reset();
        tmpPath.moveTo(x0, y0);
        tmpPath.quadTo(cx, cy, x1, y1);
        c.drawPath(tmpPath, strokeP);
    }
}
