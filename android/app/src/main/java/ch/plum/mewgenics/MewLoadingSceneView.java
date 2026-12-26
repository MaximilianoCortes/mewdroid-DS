package ch.plum.mewgenics;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/**
 * Full-screen 60 FPS Flash-vector animated loading scene for MewDroid DS:
 * 1. The hillside world opens up and the Charcoal Cat-Eared DS lands onto the grassy hill!
 * 2. The DS wiggles excitedly, flashes its screens, and pops both cats directly OUT onto the grass,
 *    then puffs away in a comic cloud!
 * 3. Both cats chat & decide to visit the crooked house (seamless unified comic speech bubbles),
 *    hop-walk up the dirt footpath together, and hop inside through the hill-clipped wooden door.
 * 4. One-shot: once inside, holds cozy lit house window & drifting chimney smoke until the game loads.
 */
final class MewLoadingSceneView extends View {
    private static final float VW = 1280f;
    private static final float VH = 720f;

    private static final int INK = 0xFF0E0C0B;
    private static final int HILL_INK = 0xFF110F0E;
    private static final int FUR_WHITE = 0xFFF3EFE5;
    private static final int FUR_CHARCOAL = 0xFF454549;
    private static final int FUR_GREY = 0xFF6E7176;
    private static final int COLLAR_YELLOW = 0xFFE7B73A;
    private static final int COLLAR_GREEN = 0xFF4C8755;
    private static final int BELL_GOLD = 0xFFF0C442;

    // Exact starting positions on left hillside (plenty of breathing room from tree stump at x=534..646!)
    private static final float COW_HILL_X = 232f;
    private static final float COW_HILL_Y = 478f;
    private static final float TUX_HILL_X = 392f;
    private static final float TUX_HILL_Y = 488f;

    // Launcher-aligned DS start position -> grassy hillside landing spot!
    private static final float DS_START_X = 249f;
    private static final float DS_START_Y = 334f;
    private static final float DS_START_H = 300f;
    private static final float DS_LAND_X = 310f;
    private static final float DS_LAND_Y = 482f;
    private static final float DS_LAND_H = 216f;

    private final Bitmap bg;
    private final Bitmap dsEmblem;
    private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpP = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint moodyP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tmpPath = new Path();
    private final Path clipPath = new Path();
    private final Path hillAboveClip = new Path();
    private final Path hillCrestLine = new Path();
    private final RectF tmpRect = new RectF();
    private final Matrix bgMat = new Matrix();
    private final float[] posCow = new float[2];
    private final float[] posTux = new float[2];

    private long startMs;
    private boolean running;

    MewLoadingSceneView(Context ctx) {
        super(ctx);
        bg = BitmapFactory.decodeResource(ctx.getResources(), R.drawable.mew_loading_bg);
        dsEmblem = BitmapFactory.decodeResource(ctx.getResources(), R.drawable.mew_ds_emblem);

        fillP.setStyle(Paint.Style.FILL);
        strokeP.setStyle(Paint.Style.STROKE);
        strokeP.setStrokeCap(Paint.Cap.ROUND);
        strokeP.setStrokeJoin(Paint.Join.ROUND);
        strokeP.setColor(INK);

        moodyP.setStyle(Paint.Style.FILL);
        moodyP.setShader(new RadialGradient(
                VW * 0.35f, VH * 0.45f, VW * 0.85f,
                new int[] { 0xFF3E4741, 0xFF2B322E, 0xFF1A1F1C },
                new float[] { 0f, 0.58f, 1f }, Shader.TileMode.CLAMP));

        // Exact cubic Bezier hill crest from mew_loading_bg.jpg (clips doorway cleanly behind grass!)
        hillCrestLine.moveTo(-20f, 505f);
        hillCrestLine.cubicTo(300f, 385f, 650f, 355f, 960f, 405f);
        hillCrestLine.cubicTo(1100f, 430f, 1200f, 465f, 1300f, 495f);

        hillAboveClip.set(hillCrestLine);
        hillAboveClip.lineTo(1300f, 0f);
        hillAboveClip.lineTo(-20f, 0f);
        hillAboveClip.close();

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
        if (bg != null && !bg.isRecycled()) bg.recycle();
        if (dsEmblem != null && !dsEmblem.isRecycled()) dsEmblem.recycle();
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
        // One-shot story (NEVER restarts): holds cozy lit window & drifting smoke once cats enter!
        float t = elapsed;

        float sc = Math.max((float) w / VW, (float) h / VH);
        float dx = (w - VW * sc) * 0.5f;
        float dy = (h - VH * sc) * 0.5f;

        c.save();
        c.translate(dx, dy);
        c.scale(sc, sc);

        // 0. Dark moody Launcher backdrop underneath for seamless zero-flash entry
        c.drawRect(0f, 0f, VW, VH, moodyP);

        // 1. Hillside world opens up FIRST (0.00s..0.42s) so the DS visibly arrives INTO the world!
        float bgAlpha = smooth(t / 0.42f);
        if (bgAlpha > 0.01f) {
            if (bg != null && !bg.isRecycled()) {
                bmpP.setAlpha((int) (255 * bgAlpha));
                bgMat.reset();
                bgMat.setScale(VW / bg.getWidth(), VH / bg.getHeight());
                c.drawBitmap(bg, bgMat, bmpP);
                bmpP.setAlpha(255);
            } else {
                fillP.setColor(((int) (255 * bgAlpha) << 24) | 0x008C958E);
                c.drawRect(0f, 0f, VW, VH, fillP);
            }
        }

        // 2. Continuously drifting chimney smoke puffs
        if (bgAlpha > 0.05f) {
            drawChimneySmoke(c, elapsed, bgAlpha);
        }

        // 3. House doorway animation (clipped cleanly BEHIND exact hill crest!)
        //    Opens 6.45s..6.90s, stays open while cats enter, closes softly 7.90s..8.30s
        if (bgAlpha > 0.05f) {
            float doorOpen = 0f;
            if (t >= 6.45f && t < 6.90f) doorOpen = smooth((t - 6.45f) / 0.45f);
            else if (t >= 6.90f && t < 7.90f) doorOpen = 1f;
            else if (t >= 7.90f && t < 8.30f) doorOpen = 1f - smooth((t - 7.90f) / 0.40f);

            float winGlow = t < 7.15f ? 0f
                    : (t < 7.60f ? smooth((t - 7.15f) / 0.45f)
                    : 0.90f + 0.10f * (float) Math.sin((t - 7.60f) * 3.1f));
            drawHouseDoorAndWindow(c, doorOpen, winGlow, bgAlpha);
        }

        // 4. Phase 0: The Charcoal Cat-Eared DS glides & lands onto the hillside (0.05s..0.72s),
        //    wiggles excitedly on the grass (0.72s..1.20s), launches both cats OUT (1.20s),
        //    then pops away in a comic *POOF!* cloud (1.52s..2.05s)!
        if (t < 2.02f) {
            drawLandingDs(c, t, bgAlpha);
        }
        if (t >= 0.68f && t < 1.05f) {
            drawLandingPuff(c, DS_LAND_X, DS_LAND_Y + DS_LAND_H * 0.46f, (t - 0.68f) / 0.37f, 0.72f);
        }
        if (t >= 1.65f && t < 2.18f) {
            drawPoofCloud(c, DS_LAND_X, DS_LAND_Y, (t - 1.65f) / 0.53f, 0.92f);
        }

        // 5. Story choreography for both cats!
        //    0.00 - 1.20s : Cats travel inside the Charcoal DS as it lands & wiggles on the hill
        //    1.20 - 2.15s : Both cats leap/pop OUT of the DS onto the grassy hillside!
        //    2.15 - 3.80s : Chatting & deciding (Cow points at house w/ unified bubble; Tux agrees '!')
        //    3.80 - 6.85s : Both hop-walk together up the footpath to the house doorway
        //    6.85 - 7.95s : Tux hops inside, Cow waves goodbye then hops inside
        //    7.95s+       : One-shot cozy hold (warm lit window & chimney smoke)
        posCow[0] = 0f; posCow[1] = 0f;
        posTux[0] = 0f; posTux[1] = 0f;
        float scCow = 0.56f, scTux = 0.56f;
        float hopCow = 0f, hopTux = 0f;
        float cowGroundY = COW_HILL_Y, tuxGroundY = TUX_HILL_Y;
        float walkPhaseCow = t * 5.2f, walkPhaseTux = t * 5.2f + 1.4f;
        boolean cowPointing = false;
        boolean cowWaving = false;
        boolean cowBlink = false;
        boolean tuxBlink = false;
        float cowAlpha = 0f, tuxAlpha = 0f;
        float cowLookDir = 1f;
        float tuxLookDir = -1f;

        if (t < 1.20f) {
            cowAlpha = 0f;
            tuxAlpha = 0f;
        } else if (t < 2.18f) {
            // Bursting & leaping cleanly OUT of the DS sitting on the hill onto the grass!
            float uCow = clamp01((t - 1.20f) / 0.82f);
            float eCow = smooth(uCow);
            posCow[0] = lerp(DS_LAND_X, COW_HILL_X, eCow);
            posCow[1] = lerp(DS_LAND_Y - 46f, COW_HILL_Y, eCow);
            cowGroundY = COW_HILL_Y;
            hopCow = (float) Math.sin(uCow * Math.PI) * 140f;
            scCow = lerp(0.22f, 0.56f, eCow);
            cowAlpha = clamp01(uCow * 5f);
            cowBlink = uCow < 0.72f;
            cowWaving = uCow < 0.85f;
            cowLookDir = 1f;
            walkPhaseCow = uCow * 8f;

            if (uCow >= 0.90f) {
                drawLandingPuff(c, COW_HILL_X, COW_HILL_Y + 86f, (t - 1.94f) / 0.32f, 0.56f);
            }

            if (t >= 1.30f) {
                float uTux = clamp01((t - 1.30f) / 0.82f);
                float eTux = smooth(uTux);
                posTux[0] = lerp(DS_LAND_X, TUX_HILL_X, eTux);
                posTux[1] = lerp(DS_LAND_Y + 46f, TUX_HILL_Y, eTux);
                tuxGroundY = TUX_HILL_Y;
                hopTux = (float) Math.sin(uTux * Math.PI) * 128f;
                scTux = lerp(0.22f, 0.56f, eTux);
                tuxAlpha = clamp01(uTux * 5f);
                tuxBlink = uTux < 0.72f;
                tuxLookDir = 1f;
                walkPhaseTux = uTux * 8f + 1.2f;

                if (uTux >= 0.90f) {
                    drawLandingPuff(c, TUX_HILL_X, TUX_HILL_Y + 86f, (t - 2.04f) / 0.32f, 0.56f);
                }
            }
        } else if (t < 3.80f) {
            cowAlpha = 1f; tuxAlpha = 1f;
            posCow[0] = COW_HILL_X; posCow[1] = COW_HILL_Y;
            posTux[0] = TUX_HILL_X; posTux[1] = TUX_HILL_Y;
            scCow = 0.56f; scTux = 0.56f;

            if (t < 2.38f) {
                drawLandingPuff(c, COW_HILL_X, COW_HILL_Y + 86f, (t - 1.94f) / 0.32f, 0.56f);
                drawLandingPuff(c, TUX_HILL_X, TUX_HILL_Y + 86f, (t - 2.04f) / 0.32f, 0.56f);
            }

            if (t >= 2.38f && t < 3.75f) {
                cowPointing = true;
                hopCow = Math.abs((float) Math.sin((t - 2.38f) * 6.8f)) * 16f;
            } else {
                hopCow = (float) Math.sin(t * 3.2f) * 4f;
            }
            if (t >= 2.90f && t < 3.75f) {
                tuxBlink = true;
                tuxLookDir = 1f;
                hopTux = Math.abs((float) Math.sin((t - 2.90f) * 7.4f)) * 18f;
            } else {
                hopTux = (float) Math.sin(t * 3.0f + 1.1f) * 4f;
            }
            cowBlink = (t > 2.20f && t < 2.34f);
        } else if (t < 6.85f) {
            // Walk-hop together along the hillside footpath up to the doorway!
            cowAlpha = 1f; tuxAlpha = 1f;
            float u = smooth((t - 3.80f) / 3.05f);
            float uTux = smooth((t - 3.80f) / 2.92f);
            float uCow = smooth((t - 3.94f) / 2.92f);
            hillPos(uCow, COW_HILL_X, COW_HILL_Y, 530f, 412f, 818f, 382f, posCow);
            hillPos(uTux, TUX_HILL_X, TUX_HILL_Y, 638f, 420f, 868f, 378f, posTux);
            cowGroundY = posCow[1];
            tuxGroundY = posTux[1];
            scCow = lerp(0.56f, 0.35f, uCow);
            scTux = lerp(0.56f, 0.35f, uTux);

            float stepsCow = (t - 3.94f) * 3.4f;
            float stepsTux = (t - 3.80f) * 3.4f;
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

            drawFootDust(c, posCow[0] - 22f * scCow, posCow[1] + 85f * scCow, stepsCow, scCow);
            drawFootDust(c, posTux[0] - 22f * scTux, posTux[1] + 85f * scTux, stepsTux, scTux);
        } else if (t < 7.95f) {
            // Arrived at doorway! Tux hops inside first, Cow waves goodbye then hops inside
            float uTuxIn = smooth((t - 6.85f) / 0.50f);
            posTux[0] = lerp(868f, 874f, uTuxIn);
            posTux[1] = lerp(378f, 366f, uTuxIn);
            tuxGroundY = posTux[1];
            scTux = lerp(0.35f, 0.28f, uTuxIn);
            hopTux = (float) Math.sin(uTuxIn * Math.PI) * 18f;
            tuxAlpha = 1f - smooth((t - 7.08f) / 0.28f);
            tuxBlink = true;
            tuxLookDir = 1f;

            if (t < 7.32f) {
                posCow[0] = 818f; posCow[1] = 382f;
                cowGroundY = 382f;
                scCow = 0.35f;
                cowAlpha = 1f;
                cowWaving = true;
                cowBlink = true;
                hopCow = Math.abs((float) Math.sin((t - 6.85f) * 8f)) * 10f;
            } else {
                float uCowIn = smooth((t - 7.32f) / 0.52f);
                posCow[0] = lerp(818f, 872f, uCowIn);
                posCow[1] = lerp(382f, 366f, uCowIn);
                cowGroundY = posCow[1];
                scCow = lerp(0.35f, 0.28f, uCowIn);
                hopCow = (float) Math.sin(uCowIn * Math.PI) * 20f;
                cowAlpha = 1f - smooth((t - 7.60f) / 0.26f);
                cowBlink = true;
            }
        } else {
            cowAlpha = 0f;
            tuxAlpha = 0f;
        }

        // Draw back cat first for proper depth overlap (NO mini-DS in Grey Tuxedo Cat's paw!)
        if (tuxAlpha > 0.01f) {
            drawCat(c, posTux[0], posTux[1] - hopTux, tuxGroundY, scTux, false, walkPhaseTux,
                    tuxLookDir, false, false, tuxBlink, tuxAlpha, bgAlpha);
        }
        if (cowAlpha > 0.01f) {
            drawCat(c, posCow[0], posCow[1] - hopCow, cowGroundY, scCow, true, walkPhaseCow,
                    cowLookDir, cowPointing, cowWaving, cowBlink, cowAlpha, bgAlpha);
        }

        // 6. Seamless unified speech bubbles during decision phase (2.40s - 3.80s)
        if (t >= 2.40f && t < 3.82f) {
            float pop = t < 2.65f ? smooth((t - 2.40f) / 0.25f)
                    : (t > 3.57f ? 1f - smooth((t - 3.57f) / 0.25f) : 1f);
            drawHouseSpeechBubble(c, posCow[0] + 22f, posCow[1] - 138f - hopCow * 0.5f, pop);
        }
        if (t >= 2.92f && t < 3.80f) {
            float pop = t < 3.12f ? smooth((t - 2.92f) / 0.20f)
                    : (t > 3.60f ? 1f - smooth((t - 3.60f) / 0.20f) : 1f);
            drawAgreeBubble(c, posTux[0] + 18f, posTux[1] - 130f - hopTux * 0.5f, pop);
        }

        c.restore();

        if (running) postInvalidateOnAnimation();
    }

    /**
     * Phase 0: Charcoal Cat-Eared DS glides smoothly from the Launcher spot onto the grassy hillside,
     * lands with a lively squash-bounce, wiggles excitedly, empties its screens as both cats pop out,
     * and puffs away cleanly!
     */
    private void drawLandingDs(Canvas c, float t, float bgAlpha) {
        if (dsEmblem == null || dsEmblem.isRecycled()) return;

        float aspect = (float) dsEmblem.getWidth() / Math.max(1, dsEmblem.getHeight());
        float cx, cy, dh, rot = 0f, sx = 1f, sy = 1f;

        if (t < 0.70f) {
            // Arriving into the hillside world in a gentle playful arc from the Launcher position!
            float u = smooth(t / 0.70f);
            cx = lerp(DS_START_X, DS_LAND_X, u);
            float baseY = lerp(DS_START_Y, DS_LAND_Y, u);
            float arcLift = (float) Math.sin(u * Math.PI) * 58f;
            cy = baseY - arcLift;
            dh = lerp(DS_START_H, DS_LAND_H, u);
            rot = (float) Math.sin(u * Math.PI) * -9f;
        } else if (t < 1.20f) {
            // Landed on the grassy hill: soft landing squash then excited wiggle!
            cx = DS_LAND_X;
            cy = DS_LAND_Y;
            dh = DS_LAND_H;
            float uLand = clamp01((t - 0.70f) / 0.16f);
            float squash = (float) Math.sin(uLand * Math.PI) * 0.12f;
            float uWig = clamp01((t - 0.80f) / 0.40f);
            float w = (float) Math.sin((t - 0.80f) * 38f);
            rot = w * 6.5f * uWig;
            sx = 1f + squash + w * 0.045f * uWig;
            sy = 1f - squash - w * 0.045f * uWig;
            cy += squash * 16f;
        } else if (t < 1.54f) {
            // Recoil bounce right after both cats burst out!
            cx = DS_LAND_X;
            cy = DS_LAND_Y;
            dh = DS_LAND_H;
            float u = (t - 1.20f) / 0.34f;
            float recoil = (float) Math.sin(u * Math.PI * 1.5f) * (1f - u);
            sx = 1f + recoil * 0.12f;
            sy = 1f - recoil * 0.10f;
            rot = -recoil * 5f;
        } else {
            // Shrink & pop away into comic puff cloud (1.54s..1.98s)
            cx = DS_LAND_X;
            cy = DS_LAND_Y;
            dh = DS_LAND_H;
            float u = smooth((t - 1.54f) / 0.44f);
            float sc = Math.max(0f, 1f - u);
            sx = sc;
            sy = sc;
            rot = -u * 18f;
        }
        if (sx <= 0.01f) return;

        float dw = dh * aspect;

        // Ground shadow on the grassy hill underneath the arriving/landed DS!
        if (bgAlpha > 0.15f) {
            float lift = Math.max(0f, DS_LAND_Y - cy);
            float shSc = Math.max(0.45f, 1f - lift / 220f) * sx;
            int shA = (int) (58 * clamp01(bgAlpha) * clamp01(sx));
            fillP.setColor(shA << 24);
            float gy = DS_LAND_Y + DS_LAND_H * 0.46f;
            tmpRect.set(cx - dw * 0.48f * shSc, gy - 14f * shSc, cx + dw * 0.48f * shSc, gy + 14f * shSc);
            c.drawOval(tmpRect, fillP);
        }

        c.save();
        c.translate(cx, cy);
        c.rotate(rot);
        c.scale(sx, sy);

        tmpRect.set(-dw * 0.5f, -dh * 0.5f, dw * 0.5f, dh * 0.5f);
        c.drawBitmap(dsEmblem, null, tmpRect, bmpP);

        // Once cats pop out (t >= 1.19s), cleanly paint empty glowing cream screens inside the bezels!
        if (t >= 1.19f) {
            float flash = clamp01(1f - (t - 1.19f) / 0.28f);
            fillP.setColor(flash > 0.35f ? 0xFFFFFBF0 : 0xFFEFE8D6);

            tmpRect.set(
                    -dw * 0.5f + dw * 0.192f, -dh * 0.5f + dh * 0.142f,
                    -dw * 0.5f + dw * 0.808f, -dh * 0.5f + dh * 0.450f);
            c.drawRoundRect(tmpRect, 4f, 4f, fillP);

            tmpRect.set(
                    -dw * 0.5f + dw * 0.256f, -dh * 0.5f + dh * 0.614f,
                    -dw * 0.5f + dw * 0.744f, -dh * 0.5f + dh * 0.912f);
            c.drawRoundRect(tmpRect, 4f, 4f, fillP);
        }

        // Crisp comic motion / pop sparks around the DS during wiggle & launch!
        if (t >= 0.86f && t < 1.48f) {
            float burst = t < 1.20f ? smooth((t - 0.86f) / 0.28f) : (1f - smooth((t - 1.20f) / 0.28f));
            int a = (int) (235 * burst);
            strokeP.setColor((a << 24) | 0x00FFF8E2);
            strokeP.setStrokeWidth(5.0f);
            float rad0 = dw * 0.55f + (t >= 1.20f ? (t - 1.20f) * 85f : 0f);
            float len = 20f * burst;
            float[] angs = { -150f, -125f, -55f, -30f, 30f, 150f };
            for (float deg : angs) {
                double r = Math.toRadians(deg);
                float cos = (float) Math.cos(r), sin = (float) Math.sin(r);
                c.drawLine(cos * rad0, sin * rad0, cos * (rad0 + len), sin * (rad0 + len), strokeP);
            }
            strokeP.setColor(INK);
        }
        c.restore();
    }

    /** Comic multi-puff *POOF!* cloud when the DS vanishes after releasing the cats. */
    private void drawPoofCloud(Canvas c, float cx, float cy, float u, float sc) {
        if (u <= 0f || u >= 1f) return;
        float alpha = (float) Math.sin(u * Math.PI);
        int a = (int) (215 * alpha);
        if (a <= 2) return;
        float spread = u * 44f * sc;
        float rad = (24f + u * 22f) * sc;
        fillP.setColor((a << 24) | 0x00F4F0E4);
        float[][] offs = { { -1f, -0.5f }, { 0.9f, -0.6f }, { -0.8f, 0.7f }, { 0.85f, 0.65f }, { 0f, -1.0f } };
        for (float[] o : offs) {
            c.drawCircle(cx + o[0] * spread, cy + o[1] * spread, rad * 0.82f, fillP);
        }
        fillP.setColor((a << 24) | 0x00FAF8F0);
        c.drawCircle(cx, cy, rad * 0.95f, fillP);
    }

    private void drawLandingPuff(Canvas c, float x, float y, float u, float sc) {
        if (u <= 0f || u >= 1f) return;
        int alpha = (int) (155 * (1f - u));
        if (alpha <= 2) return;
        fillP.setColor((alpha << 24) | 0x00EFECE0);
        float r = (10f + u * 16f) * sc / 0.56f;
        float sp = (18f + u * 36f) * sc / 0.56f;
        c.drawCircle(x - sp, y - u * 8f, r, fillP);
        c.drawCircle(x + sp, y - u * 8f, r, fillP);
        c.drawCircle(x - sp * 0.45f, y - u * 14f, r * 0.72f, fillP);
        c.drawCircle(x + sp * 0.45f, y - u * 14f, r * 0.72f, fillP);
    }

    private void drawChimneySmoke(Canvas c, float sec, float sceneAlpha) {
        for (int i = 0; i < 4; i++) {
            float p = ((sec * 0.32f) + i * 0.25f) % 1f;
            float sx = 930f - p * 55f + (float) Math.sin(p * 6f + i) * 10f;
            float sy = 170f - p * 125f;
            float rx = 20f + p * 34f;
            float ry = 13f + p * 20f;
            int alpha = (int) (135 * sceneAlpha * Math.sin(p * Math.PI));
            fillP.setColor((alpha << 24) | 0x006C746F);
            tmpRect.set(sx - rx, sy - ry, sx + rx, sy + ry);
            c.drawOval(tmpRect, fillP);
        }
    }

    private void drawHouseDoorAndWindow(Canvas c, float open, float winGlow, float sceneAlpha) {
        int sa = (int) (255 * clamp01(sceneAlpha));

        if (winGlow > 0.01f) {
            int a = (int) (220 * winGlow * sceneAlpha);
            fillP.setColor((a << 24) | 0x00F2C96B);
            c.drawRect(751f, 307f, 809f, 357f, fillP);
            strokeP.setColor((sa << 24) | (INK & 0x00FFFFFF));
            strokeP.setStrokeWidth(4.0f);
            c.drawLine(780f, 307f, 780f, 357f, strokeP);
            c.drawLine(751f, 332f, 809f, 332f, strokeP);
        }

        // Door interior & swinging wooden door leaf clipped strictly ABOVE the hill crest curve!
        c.save();
        c.clipPath(hillAboveClip);

        if (open > 0.02f) {
            int a = (int) (240 * open * sceneAlpha);
            fillP.setColor((a << 24) | 0x00EBB956);
            c.drawRect(841f, 303f, 899f, 412f, fillP);
        }

        float doorW = lerp(58f, 16f, open);
        float skewY = open * 12f;
        tmpPath.reset();
        tmpPath.moveTo(841f, 303f);
        tmpPath.lineTo(841f + doorW, 302f - skewY);
        tmpPath.lineTo(841f + doorW, 408f + skewY * 0.4f);
        tmpPath.lineTo(841f, 410f);
        tmpPath.close();

        fillP.setColor((sa << 24) | 0x006B5F54);
        c.drawPath(tmpPath, fillP);
        strokeP.setColor((sa << 24) | (INK & 0x00FFFFFF));
        strokeP.setStrokeWidth(4.5f);
        c.drawPath(tmpPath, strokeP);

        if (doorW > 22f) {
            fillP.setColor((sa << 24) | 0x00E0B44A);
            c.drawCircle(841f + doorW * 0.78f, 354f, 4.2f, fillP);
            strokeP.setStrokeWidth(2.6f);
            c.drawCircle(841f + doorW * 0.78f, 354f, 4.2f, strokeP);
        }
        c.restore();

        // Re-stroke exact hill crest contour across doorway width so grass edge cleanly overlaps door base!
        c.save();
        c.clipRect(824f, 370f, 920f, 418f);
        strokeP.setColor((sa << 24) | (HILL_INK & 0x00FFFFFF));
        strokeP.setStrokeWidth(6.0f);
        c.drawPath(hillCrestLine, strokeP);
        c.restore();

        strokeP.setColor(INK);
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

    /** Single unified closed rounded speech-bubble Path with integrated pointer tail (zero overlap!). */
    private void buildUnifiedSpeechBubble(Path out, float l, float t, float r, float b, float rad,
                                          float tailL, float tailR, float tipX, float tipY) {
        out.reset();
        out.moveTo(l + rad, t);
        out.lineTo(r - rad, t);
        out.quadTo(r, t, r, t + rad);
        out.lineTo(r, b - rad);
        out.quadTo(r, b, r - rad, b);
        out.lineTo(tailR, b);
        out.lineTo(tipX, tipY);
        out.lineTo(tailL, b);
        out.lineTo(l + rad, b);
        out.quadTo(l, b, l, b - rad);
        out.lineTo(l, t + rad);
        out.quadTo(l, t, l + rad, t);
        out.close();
    }

    private void drawHouseSpeechBubble(Canvas c, float cx, float cy, float pop) {
        if (pop <= 0.01f) return;
        c.save();
        c.translate(cx, cy);
        c.scale(pop, pop);

        buildUnifiedSpeechBubble(tmpPath, -46f, -38f, 46f, 26f, 20f, -18f, 2f, -26f, 43f);
        fillP.setColor(0xFFF7F4EB);
        c.drawPath(tmpPath, fillP);
        strokeP.setColor(INK);
        strokeP.setStrokeWidth(5.0f);
        c.drawPath(tmpPath, strokeP);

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
        fillP.setColor(0xFF473E36);
        c.drawRect(-5f, 1f, 5f, 15f, fillP);
        c.restore();
    }

    private void drawAgreeBubble(Canvas c, float cx, float cy, float pop) {
        if (pop <= 0.01f) return;
        c.save();
        c.translate(cx, cy);
        c.scale(pop, pop);

        buildUnifiedSpeechBubble(tmpPath, -28f, -28f, 28f, 22f, 15f, -12f, 2f, -16f, 35f);
        fillP.setColor(0xFFF7F4EB);
        c.drawPath(tmpPath, fillP);
        strokeP.setColor(INK);
        strokeP.setStrokeWidth(4.8f);
        c.drawPath(tmpPath, strokeP);

        strokeP.setStrokeWidth(6.2f);
        c.drawLine(0f, -16f, 0f, 1f, strokeP);
        fillP.setColor(INK);
        c.drawCircle(0f, 11f, 3.6f, fillP);
        c.restore();
    }

    /**
     * Draws one authentic Mewgenics Flash-vector cat (clean silhouette, zero mini-DS clutter!):
     * Closed fat-ink oval head, separate triangular ears behind head, wide-set bean dot eyes,
     * comma eyebrows, wide 'ω' mouth, collar & bell, wagging tail, and animated stubby paws.
     */
    private void drawCat(
            Canvas c, float x, float y, float groundY, float sc, boolean isCow,
            float phase, float lookDir, boolean pointing, boolean waving, boolean blink,
            float alpha, float shadowAlpha) {
        int a = (int) (255 * clamp01(alpha));
        if (a <= 2) return;

        if (shadowAlpha > 0.05f) {
            float jumpH = Math.max(0f, groundY - y);
            float shSc = Math.max(0.45f, 1f - jumpH / 160f);
            fillP.setColor(((int) (52 * clamp01(alpha) * clamp01(shadowAlpha)) << 24));
            tmpRect.set(x - 108f * sc * shSc, groundY + 158f * sc - 20f * sc * shSc,
                    x + 108f * sc * shSc, groundY + 158f * sc + 20f * sc * shSc);
            c.drawOval(tmpRect, fillP);
        }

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

        strokeP.setColor(INK);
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

        // 2. Animated stubby feet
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

        // 4. Expressive stubby arms (clean natural cat paws on BOTH cats!)
        if (isCow) {
            drawOvalFilledStroked(c, -80f, 118f, 21f, 33f, 26f + sway * 8f, FUR_WHITE, lw);
            float armAng = pointing ? -78f - sway * 16f : (waving ? -130f + sway * 24f : -108f + sway * 10f);
            float armX = pointing ? 104f : 96f;
            float armY = pointing ? 86f : 78f;
            drawOvalFilledStroked(c, armX, armY, 21f, 40f, armAng, FUR_WHITE, lw);
        } else {
            drawOvalFilledStroked(c, -80f, 118f, 21f, 33f, 24f + sway * 10f, FUR_GREY, lw);
            drawOvalFilledStroked(c, 80f, 118f, 21f, 33f, -24f - sway * 10f, FUR_GREY, lw);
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

        tmpPath.reset();
        tmpPath.moveTo(-98f, -44f);
        tmpPath.cubicTo(-120f, -86f, -116f, -126f, -98f, -130f);
        tmpPath.cubicTo(-80f, -134f, -48f, -112f, -32f, -92f);
        tmpPath.close();
        fillP.setColor(earFur);
        c.drawPath(tmpPath, fillP);
        strokeP.setStrokeWidth(lw);
        c.drawPath(tmpPath, strokeP);

        tmpPath.reset();
        tmpPath.moveTo(32f, -94f);
        tmpPath.cubicTo(56f, -120f, 88f, -142f, 106f, -136f);
        tmpPath.cubicTo(122f, -130f, 118f, -80f, 98f, -40f);
        tmpPath.close();
        c.drawPath(tmpPath, fillP);
        c.drawPath(tmpPath, strokeP);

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

        tmpRect.set(-118f, -100f, 118f, 102f);
        strokeP.setStrokeWidth(lw);
        c.drawOval(tmpRect, strokeP);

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
        strokeP.setStrokeWidth(lw * 0.72f);
        drawArcStroke(c, fx - 72f, -32f, fx - 54f, -40f, fx - 36f, -34f);
        drawArcStroke(c, fx + 36f, -36f, fx + 55f, -42f, fx + 74f, -32f);

        strokeP.setStrokeWidth(lw * 0.88f);
        tmpPath.reset();
        tmpPath.moveTo(fx - 32f, 14f);
        tmpPath.cubicTo(fx - 36f, 42f, fx - 6f, 46f, fx, 24f);
        tmpPath.cubicTo(fx + 6f, 46f, fx + 36f, 42f, fx + 32f, 12f);
        c.drawPath(tmpPath, strokeP);
        c.restore();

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
