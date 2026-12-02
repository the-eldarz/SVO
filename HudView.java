package com.bodycamclone;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Прозрачный слой поверх 3D: bodycam-оверлей, HUD, джойстик, кнопки в стиле Standoff, зона стрельбы, обработка касаний. */
public class HudView extends View {
    private static final int R_NONE = 0, R_JOY = 1, R_LOOK = 2, R_FIRE = 3, R_BTN = 4, R_AIM = 5, R_ZONE = 6, R_WEAPON = 7, R_GREN = 8;
    /** Удержание кнопки оружия дольше этого (мс) открывает колесо; короткое нажатие - перезарядка (магазин неполон) или осмотр (полон); решает Game. */
    private static final long HOLD_MS = 280;
    /** Колесо оружия: id пальца, который его держит (-1 - закрыто), и выбранный сектор (0 АК, 1 пистолет, 2 нож, -1 - ничего). */
    private int wheelId = -1, wheelSel = -1, wheelKind;      // wheelKind: 0 - оружие (кнопка оружия), 1 - гранаты (кнопка гранат)
    private final Game game;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float d;
    private RadialGradient vig;
    private final SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd  HH:mm:ss", Locale.US);
    private final int[] role = new int[32], rbtn = new int[32];
    private final float[] lx = new float[32], ly = new float[32], wx0 = new float[32], wy0 = new float[32];
    private final long[] wt0 = new long[32];
    private final boolean[] wSwiped = new boolean[32];
    private final boolean[] pressed = new boolean[Settings.COUNT];
    private float joyOx, joyOy, joyX, joyY;
    private boolean joyOn;
    /** Кнопка меню (пауза) в углу: MainActivity ставит сюда showPause. Статистика матча (Tab) - переключатель. */
    public Runnable onMenu, onChat;
    private boolean showStats;
    private int statsId = -1;                       // палец, который держит кнопку статистики
    private static final float MM_VIEW = 40f;       // радиус миникарты в метрах
    private final android.graphics.Path mmPath = new android.graphics.Path(), mmClip = new android.graphics.Path();

    public HudView(Context c, Game g) {
        super(c);
        game = g;
        d = c.getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float r = (float) Math.hypot(w, h) / 2f;
        vig = new RadialGradient(w / 2f, h / 2f, r, new int[]{0x00000000, 0x00000000, 0x88000000},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
    }

    private final java.util.Random nr = new java.util.Random();

    /** Дрон в воздухе (взлёт или полёт): оружейные кнопки скрыты, работают только огонь (подрыв), дрон, «вверх» (прыжок) и «вниз» (присесть). */
    private boolean skipBtn(int i) {
        return game.drone.phase != 0 && !(i == Settings.B_DRONE || i == Settings.B_FIRE || i == Settings.B_JUMP || i == Settings.B_CROUCH);
    }

    private float joyR() { return Settings.joyRad(d); }
    private float joyBaseX() { return Settings.joyCx(getWidth(), d); }
    private float joyBaseY() { return Settings.joyCy(getHeight(), d); }

    private boolean zoneActive() { return Settings.fireMode != Settings.FIRE_BTN_ONLY; }

    private boolean inZone(float x, float y) {
        int w = getWidth(), h = getHeight();
        return x >= Settings.zx * w && x <= (Settings.zx + Settings.zw) * w && y >= Settings.zy * h && y <= (Settings.zy + Settings.zh) * h;
    }

    /** Огонь идёт, пока удерживается кнопка огня или палец в зоне стрельбы. */
    private void updateFire() {
        boolean f = false;
        for (int k = 0; k < 32; k++) if (role[k] == R_FIRE || role[k] == R_ZONE) { f = true; break; }
        game.input.fire = f;
    }

    /** Сбросить все касания (при паузе). Вызывать из UI-потока. */
    public void releaseInput() {
        for (int k = 0; k < 32; k++) role[k] = R_NONE;
        Game.Input in = game.input;
        in.fire = false; in.moveX = 0; in.moveY = 0; joyOn = false;
        in.crouchHeld = false; in.proneHeld = false; in.leanL = false; in.leanR = false; in.droneUp = false; in.droneDown = false;
        wheelId = -1; wheelSel = -1;
        showStats = false; statsId = -1;
    }

    // ---------- миникарта, меню, статистика: положение как в Standoff 2 (доли экрана) ----------
    private float mmCx() { return getWidth() * 0.873f; }
    private float mmCy() { return getHeight() * 0.157f; }
    private float mmR() { return getHeight() * 0.13f; }
    private float pauseX() { return getWidth() * 0.949f; }
    private float pauseY() { return getHeight() * 0.037f; }
    private float statsX() { return getWidth() * 0.949f; }
    private float statsY() { return getHeight() * 0.25f; }

    private float chatX() { return getWidth() * 0.949f; }
    private float chatY() { return getHeight() * 0.107f; }

    /** 1 - кнопка меню, 2 - кнопка статистики, 3 - чат (только по сети), 0 - мимо. Берётся ближайшая. */
    private int hitUi(float x, float y) {
        float h = getHeight();
        int best = 0; float bd = Float.MAX_VALUE;
        float dm = (float) Math.hypot(x - pauseX(), y - pauseY());
        if (dm <= h * 0.05f && dm < bd) { bd = dm; best = 1; }
        float ds = (float) Math.hypot(x - statsX(), y - statsY());
        if (ds <= h * 0.05f && ds < bd) { bd = ds; best = 2; }
        if (game.net != null) {
            float dc = (float) Math.hypot(x - chatX(), y - chatY());
            if (dc <= h * 0.045f && dc < bd) { bd = dc; best = 3; }
        }
        return best;
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        Game.Player pl = game.p;
        p.setStyle(Paint.Style.FILL);
        if (vig != null) { p.setShader(vig); c.drawRect(0, 0, w, h, p); p.setShader(null); }
        if (game.blastFlash > 0f) { p.setColor(Color.argb((int) (230 * Math.min(1f, game.blastFlash)), 255, 245, 220)); c.drawRect(0, 0, w, h, p); }
        if (pl.hurtT > 0f) { p.setColor(Color.argb((int) (160 * Math.min(1f, pl.hurtT / 0.4f)), 200, 0, 0)); c.drawRect(0, 0, w, h, p); }

        // bodycam: REC и время
        p.setTextSize(16 * d); p.setTypeface(android.graphics.Typeface.MONOSPACE);
        if (((int) (game.time * 1.5f)) % 2 == 0) { p.setColor(Color.RED); c.drawCircle(24 * d, 26 * d, 6 * d, p); }
        p.setColor(Color.WHITE);
        c.drawText("REC", 36 * d, 32 * d, p);
        p.setTextSize(13 * d);
        c.drawText(sdf.format(new Date()), 16 * d, h - 14 * d, p);
        int t = (int) game.time;
        c.drawText(String.format(Locale.US, "%02d:%02d:%02d", t / 3600, (t / 60) % 60, t % 60), 16 * d, 52 * d, p);
        p.setTypeface(android.graphics.Typeface.DEFAULT);

        // верх справа: волна/счёт
        p.setTextAlign(Paint.Align.RIGHT);
        p.setTextSize(14 * d);
        float rx = mmCx() - mmR() - 12 * d;         // текст справа от центра, но левее миникарты
        if (game.net == null) {
            c.drawText("Удержание " + fmtT(game.holdTime) + "   Убито " + game.kills, rx, 28 * d, p);
            c.drawText("Враги " + game.enemiesLeft + "   Наши " + game.alliesLeft, rx, 48 * d, p);
        } else drawNetScore(c, rx);
        p.setTextAlign(Paint.Align.LEFT);
        if (game.net != null) { drawFeed(c); drawChatFeed(c, h); }

        // частота кадров (настройки -> Видео)
        if (Settings.showFps) {
            p.setTypeface(android.graphics.Typeface.MONOSPACE);
            p.setTextSize(13 * d);
            p.setColor(game.fps >= Settings.fpsTarget() * 0.9f ? 0xFF8CFF8C : (game.fps >= Settings.fpsTarget() * 0.6f ? 0xFFFFD060 : 0xFFFF7060));
            c.drawText(String.format(Locale.US, "%d FPS", Math.round(game.fps)), 92 * d, 31 * d, p);
            p.setTypeface(android.graphics.Typeface.DEFAULT);
            p.setColor(Color.WHITE);
        }

        drawPoints(c, w, h);
        drawMinimap(c, w, h);
        drawMenuButtons(c, w, h);

        // перекрестие (от бедра / в прицеле) и маркер попадания
        if (pl.binoc < 0.5f && game.drone.phase != 2) ControlsUi.drawCrosshair(c, p, w / 2f, h / 2f, d, pl.aimT > 0.5f ? 1 : 0);
        p.setStyle(Paint.Style.FILL);
        if (pl.hitT > 0f) {
            p.setColor(Color.WHITE); p.setStrokeWidth(2 * d); float a = 8 * d, b = 14 * d;
            for (int sx = -1; sx <= 1; sx += 2) for (int sy = -1; sy <= 1; sy += 2)
                c.drawLine(w / 2f + sx * a, h / 2f + sy * a, w / 2f + sx * b, h / 2f + sy * b, p);
        }

        drawBinocularView(c, w, h);
        drawDroneOsd(c, w, h);
        drawHealBar(c, w, h);
        drawThrowBar(c, w, h);

        // здоровье
        float bw = 180 * d, bh = 10 * d, bx = w / 2f - bw / 2f, by = h - 28 * d;
        p.setColor(0x66000000); c.drawRect(bx, by, bx + bw, by + bh, p);
        p.setColor(pl.hp > 35 ? Color.rgb(90, 200, 90) : Color.rgb(220, 60, 50));
        c.drawRect(bx, by, bx + bw * Math.max(0f, pl.hp) / 100f, by + bh, p);

        drawSupplyHint(c, w, by);

        // кнопки: что сейчас нажато пальцем
        java.util.Arrays.fill(pressed, false);
        for (int k = 0; k < 32; k++) if ((role[k] == R_FIRE || role[k] == R_AIM || role[k] == R_BTN || role[k] == R_WEAPON || role[k] == R_GREN) && rbtn[k] >= 0 && rbtn[k] < Settings.COUNT) pressed[rbtn[k]] = true;
        if (zoneActive()) for (int k = 0; k < 32; k++) if (role[k] == R_ZONE) { pressed[Settings.B_FIRE] = true; pressed[Settings.B_FIRE2] = true; }

        // джойстик: основание всегда видно, как в Standoff
        float jx = joyOn ? joyOx : joyBaseX(), jy = joyOn ? joyOy : joyBaseY();
        ControlsUi.drawJoystick(c, p, jx, jy, joyR(), joyOn ? joyX : 0f, joyOn ? joyY : 0f, joyOn, Settings.joyAlpha);

        // колесо оружия: открывается, когда палец держит кнопку оружия и не ушёл в сторону
        if (!pl.alive) { wheelId = -1; wheelSel = -1; }
        else if (wheelId < 0) {
            long now = SystemClock.uptimeMillis();
            for (int k = 0; k < 32; k++) if ((role[k] == R_WEAPON || role[k] == R_GREN) && !wSwiped[k] && now - wt0[k] >= HOLD_MS) { wheelId = k; wheelSel = -1; wheelKind = role[k] == R_GREN ? 1 : 0; break; }
        }
        for (int i = 0; i < Settings.COUNT; i++) {
            if (Settings.hidden(i) || skipBtn(i)) continue;
            boolean active = (i == Settings.B_DRONE && game.drone.phase != 0) || (i == Settings.B_AIM && game.input.ads) || (i == Settings.B_ZOOM && pl.zoom > 0) || (i == Settings.B_MEDKIT && pl.healT > 0f)
                    || (i == Settings.B_CROUCH && pl.crouched) || (i == Settings.B_PRONE && pl.prone)
                    || (i == Settings.B_LEAN_L && pl.leanOff < -0.02f) || (i == Settings.B_LEAN_R && pl.leanOff > 0.02f) || (i == Settings.B_GRENADE && pl.grenOut);
            ControlsUi.drawButton(c, p, i, Settings.cx(i, w, d), Settings.cy(i, h, d), d, active, pressed[i], 1f, pl);
        }
        p.setTextAlign(Paint.Align.LEFT);
        drawWheel(c, w, h, pl);
        if (showStats) drawScoreboard(c, w, h);

        if (!pl.alive) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xAA000000); c.drawRect(0, 0, w, h, p);
            p.setColor(Color.rgb(230, 60, 50)); p.setTextAlign(Paint.Align.CENTER); p.setTextSize(48 * d);
            c.drawText("УБИТ", w / 2f, h / 2f - 10 * d, p);
            p.setColor(Color.WHITE); p.setTextSize(16 * d);
            float total = game.net != null ? 4f : game.respawnTotal;
            c.drawText("Возрождение через " + Math.max(1, (int) Math.ceil(total - pl.deadT)), w / 2f, h / 2f + 22 * d, p);
            if (game.net == null) c.drawText("Удержание: " + fmtT(game.holdTime) + "   Убито: " + game.kills, w / 2f, h / 2f + 52 * d, p);
            p.setTextAlign(Paint.Align.LEFT);
        }
        postInvalidateOnAnimation();
    }

    /** Кнопка под пальцем (с запасом на промах) или -1. Скрытые кнопки не считаются. */
    private int hitButton(float x, float y) {
        int hit = -1;
        float best = 1.15f;
        for (int k = 0; k < Settings.COUNT; k++) {
            if (Settings.hidden(k) || skipBtn(k)) continue;
            float ratio = Settings.ratio(k, x, y, getWidth(), getHeight(), d);
            if (ratio < best) { best = ratio; hit = k; }
        }
        return hit;
    }


    // ---------- колесо оружия ----------

    /**
     * Сектор по направлению пальца от точки, где он лёг на кнопку: вниз - автомат (0), вправо - пистолет (1), влево - нож (2).
     * -1, если палец ещё в «мёртвой зоне». swipe = true: прямо вверх ничего не выбирает (случайный жест).
     */
    private int wheelSector(float dx, float dy, boolean swipe) {
        if (Math.hypot(dx, dy) < 20f * d) return -1;
        float a = (float) Math.toDegrees(Math.atan2(dy, dx));      // 0 - вправо, 90 - вниз, 180/-180 - влево, -90 - вверх
        if (swipe && Math.abs(a + 90f) < 25f) return -1;
        if (a >= 35f && a < 145f) return Game.W_RIFLE;
        if (a >= -90f && a < 35f) return Game.W_PISTOL;
        return Game.W_KNIFE;
    }

    /** Отдаёт выбор игре: кнопка оружия - оружие (0 АК, 1 пистолет, 2 нож), кнопка гранат - тип гранаты (0 Ф-1, 1 РГД-5, 2 дымовая). */
    private void choose(int r, int sel, Game.Input in) {
        synchronized (in) { if (r == R_GREN) in.grenPick = sel; else in.pick = sel; }
    }

    /** Колесо в центре экрана, как в Standoff 2: выбранный сектор темнее, текущее подчёркнуто. У гранат под значком число штук, пустые тусклые. */
    private void drawWheel(Canvas c, int w, int h, Game.Player pl) {
        if (wheelId < 0) return;
        boolean gr = wheelKind == 1;
        float cx = w / 2f, cy = h / 2f, R = h * 0.32f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x55000000); c.drawCircle(cx, cy, R, p);
        if (wheelSel >= 0 && (!gr || pl.gren[wheelSel] > 0)) {
            float start = wheelSel == 0 ? 35f : wheelSel == 1 ? -90f : 145f;
            float sweep = wheelSel == 0 ? 110f : 125f;
            arc.set(cx - R, cy - R, cx + R, cy + R);
            p.setColor(0x99000000); c.drawArc(arc, start, sweep, true, p);
        }
        float[][] pos = {{0f, 0.62f}, {0.62f, -0.04f}, {-0.62f, -0.02f}};     // снизу, справа, слева (автомат / Ф-1, пистолет / РГД-5, нож / дымовая)
        float[] size = gr ? new float[]{0.17f, 0.17f, 0.17f} : new float[]{0.26f, 0.16f, 0.19f};
        int curW = pl.swapTo >= 0 && pl.swapTo < 3 ? pl.swapTo : pl.weapon;
        for (int k = 0; k < 3; k++) {
            int cnt = gr ? pl.gren[k] : 1;
            boolean sel = k == wheelSel && cnt > 0, cur = gr ? k == pl.grenSel : (!pl.grenOut && k == curW);
            float ix = cx + pos[k][0] * R, iy = cy + pos[k][1] * R;
            p.setColor(cnt == 0 ? 0x55C9CCD6 : (sel ? 0xFFFFFFFF : (cur ? 0xFFE6E9F2 : 0xAAC9CCD6)));
            if (gr) ControlsUi.grenadeIcon(c, p, k, ix, iy, R * size[k] * (sel ? 1.08f : 1f));
            else ControlsUi.weaponIcon(c, p, k, ix, iy, R * size[k] * (sel ? 1.08f : 1f));
            if (gr) {
                p.setTextAlign(Paint.Align.CENTER); p.setTextSize(R * 0.12f); p.setFakeBoldText(true);
                p.setColor(cnt == 0 ? 0x66FF6A6A : 0xFFFFFFFF);
                c.drawText("\u00D7" + cnt, ix, iy + R * 0.34f, p);
                p.setFakeBoldText(false); p.setTextAlign(Paint.Align.LEFT);
            }
            if (cur) {                                                           // линия под текущим
                p.setColor(0xFFEE3A4C);
                float ly = iy + (gr ? R * 0.38f : R * 0.22f);
                c.drawRect(ix - R * 0.14f, ly, ix + R * 0.14f, ly + R * 0.015f, p);
            }
        }
        p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE);
    }

    /** Миникарта: круг справа сверху, вращается по взгляду игрока. Стены, точки A/B/C, свои бойцы (синие) и ты в центре. */
    private void drawMinimap(Canvas c, int w, int h) {
        Game.Player pl = game.p;
        float cx = mmCx(), cy = mmCy(), R = mmR(), sc = R / MM_VIEW;
        float sy = (float) Math.sin(pl.yaw), cs = (float) Math.cos(pl.yaw);
        p.setStyle(Paint.Style.FILL); p.setColor(0x99181C26);
        c.drawCircle(cx, cy, R, p);
        c.save();
        mmClip.reset(); mmClip.addCircle(cx, cy, R, android.graphics.Path.Direction.CW);
        c.clipPath(mmClip);
        // стены и укрытия
        p.setColor(0xCC9AA2B4);
        for (WorldMap.Box b : game.map.solid) {
            float mx = (b.x0 + b.x1) * 0.5f - pl.x, mz = (b.z0 + b.z1) * 0.5f - pl.z;
            float hd = (float) Math.hypot(b.x1 - b.x0, b.z1 - b.z0) * 0.5f;
            if (Math.hypot(mx, mz) > MM_VIEW + hd) continue;
            mmPath.reset();
            for (int k = 0; k < 4; k++) {
                float wx = (k == 0 || k == 3 ? b.x0 : b.x1) - pl.x, wz = (k < 2 ? b.z0 : b.z1) - pl.z;
                float u = wx * cs + wz * sy, v = wx * sy - wz * cs;      // u - вправо, v - вперёд
                float px = cx + u * sc, py = cy - v * sc;
                if (k == 0) mmPath.moveTo(px, py); else mmPath.lineTo(px, py);
            }
            mmPath.close();
            c.drawPath(mmPath, p);
        }
        // свои бойцы
        p.setColor(C_ALLY);
        for (Soldier s : game.soldiers) {
            if (s.team != 0 || s.dead) continue;
            float wx = s.x - pl.x, wz = s.z - pl.z;
            c.drawCircle(cx + (wx * cs + wz * sy) * sc, cy - (wx * sy - wz * cs) * sc, 3.2f * d, p);
        }
        c.restore();
        // точки захвата: за краем круга прижимаются к кромке, как A/B на скриншоте
        p.setTextAlign(Paint.Align.CENTER); p.setTextSize(13 * d); p.setFakeBoldText(true);
        for (WorldMap.Point pt : game.map.points) {
            float wx = pt.x - pl.x, wz = pt.z - pl.z;
            float px = (wx * cs + wz * sy) * sc, py = -(wx * sy - wz * cs) * sc;
            float l = (float) Math.hypot(px, py), lim = R - 9 * d;
            if (l > lim) { px *= lim / l; py *= lim / l; }
            p.setColor(0x88000000); c.drawCircle(cx + px, cy + py, 9 * d, p);
            p.setColor(pt.owner < 0 ? 0xFFF0C419 : ownerColor(pt.owner));
            c.drawText(String.valueOf(pt.letter()), cx + px, cy + py + 4.5f * d, p);
        }
        p.setFakeBoldText(false); p.setTextAlign(Paint.Align.LEFT);
        // ты: конус обзора и стрелка вверх
        p.setStyle(Paint.Style.FILL); p.setColor(0x33FFFFFF);
        arc.set(cx - R * 0.55f, cy - R * 0.55f, cx + R * 0.55f, cy + R * 0.55f);
        c.drawArc(arc, -90f - 35f, 70f, true, p);
        p.setColor(Color.WHITE);
        mmPath.reset();
        mmPath.moveTo(cx, cy - 6 * d); mmPath.lineTo(cx + 4.5f * d, cy + 5 * d); mmPath.lineTo(cx, cy + 2.5f * d); mmPath.lineTo(cx - 4.5f * d, cy + 5 * d); mmPath.close();
        c.drawPath(mmPath, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * d); p.setColor(0xCC000000);
        c.drawCircle(cx, cy, R, p);
        p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE);
    }

    /** Кнопка меню (пауза) в правом верхнем углу и кнопка статистики матча под ней. */
    private void drawMenuButtons(Canvas c, int w, int h) {
        p.setStyle(Paint.Style.FILL);
        float r = h * 0.032f;
        float bx = pauseX(), by = pauseY();
        p.setColor(0x55000000); c.drawCircle(bx, by, r, p);
        p.setColor(0xFFFFFFFF);
        c.drawRoundRect(bx - r * 0.42f, by - r * 0.42f, bx - r * 0.10f, by + r * 0.42f, 2 * d, 2 * d, p);
        c.drawRoundRect(bx + r * 0.10f, by - r * 0.42f, bx + r * 0.42f, by + r * 0.42f, 2 * d, 2 * d, p);
        float sx = statsX(), syy = statsY(), sr = h * 0.036f;
        if (game.net != null) {
            float cx2 = chatX(), cy2 = chatY(), cr = h * 0.036f;
            p.setColor(0x55000000); c.drawCircle(cx2, cy2, cr, p);
            p.setColor(0xE6C9CCD6);
            c.drawRoundRect(cx2 - cr * 0.52f, cy2 - cr * 0.40f, cx2 + cr * 0.52f, cy2 + cr * 0.30f, 4 * d, 4 * d, p);
            mmPath.reset();
            mmPath.moveTo(cx2 - cr * 0.25f, cy2 + cr * 0.25f); mmPath.lineTo(cx2 - cr * 0.35f, cy2 + cr * 0.58f); mmPath.lineTo(cx2 + cr * 0.05f, cy2 + cr * 0.25f); mmPath.close();
            c.drawPath(mmPath, p);
            p.setColor(0xFF2A2C36);
            for (int k = -1; k <= 1; k++) c.drawCircle(cx2 + k * cr * 0.28f, cy2 - cr * 0.05f, cr * 0.075f, p);
        }
        p.setColor(showStats ? 0xCC4C5678 : 0x55000000); c.drawCircle(sx, syy, sr, p);
        p.setColor(showStats ? 0xFFFFFFFF : 0xE6C9CCD6);
        float bw = sr * 0.28f, g = sr * 0.12f, base = syy + sr * 0.42f;
        c.drawRect(sx - bw * 1.5f - g, base - sr * 0.45f, sx - bw * 0.5f - g, base, p);
        c.drawRect(sx - bw * 0.5f, base - sr * 0.85f, sx + bw * 0.5f, base, p);
        c.drawRect(sx + bw * 0.5f + g, base - sr * 0.65f, sx + bw * 1.5f + g, base, p);
        p.setColor(Color.WHITE);
    }

    /** Одна строка таблицы: имя, убийства, смерти. */
    private static final class Row {
        String name; int kills = -1, deaths = -1; boolean me, dead;
    }

    /** Статистика матча (Tab): слева моя команда, справа противник, как в Standoff 2. */
    private void drawScoreboard(Canvas c, int w, int h) {
        Net net = game.net;
        java.util.List<Row> mine = new java.util.ArrayList<>(), foes = new java.util.ArrayList<>();
        int scoreL = 0, scoreR = 0;
        String footer;
        if (net != null) {
            java.util.List<Net.PInfo> list = new java.util.ArrayList<>(net.roster.values());
            java.util.Collections.sort(list, (a, b) -> b.kills != a.kills ? b.kills - a.kills : a.deaths - b.deaths);
            for (Net.PInfo pi : list) {
                Row r = new Row(); r.name = pi.name; r.kills = pi.kills; r.deaths = pi.deaths; r.me = pi.id == net.myId;
                if (pi.team == net.myTeam) { mine.add(r); scoreL += pi.kills; } else { foes.add(r); scoreR += pi.kills; }
            }
            footer = net.roomName + "  |  " + mapTitle();
        } else {
            Row me = new Row(); me.name = "Вы"; me.kills = game.kills; me.me = true; me.dead = !game.p.alive;
            mine.add(me);
            int a = 0, e = 0;
            for (Soldier s : game.soldiers) {
                Row r = new Row();
                if (s.team == 0) { r.name = "Боец " + (++a); mine.add(r); } else { r.name = "Противник " + (++e); foes.add(r); }
                r.dead = s.dead;
            }
            scoreL = game.kills;
            footer = "Удержание " + fmtT(game.holdTime) + "  |  " + mapTitle();
        }
        float L = w * 0.05f, T = h * 0.22f, W = w * 0.90f, mid = L + W / 2f;
        float headH = h * 0.11f, colH = h * 0.065f, rowH = h * 0.079f, footH = h * 0.05f;
        int n = Math.max(5, Math.min(8, Math.max(mine.size(), foes.size())));
        rowH = Math.min(rowH, h * 0.5f / n);
        float H = headH + colH + n * rowH + footH;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xDD12161F); c.drawRect(L, T, L + W, T + H, p);
        p.setColor(0x33FFFFFF); c.drawRect(mid - d, T, mid + d, T + H - footH, p);
        for (int side = 0; side < 2; side++) {
            java.util.List<Row> rows = side == 0 ? mine : foes;
            float x0 = side == 0 ? L : mid, x1 = side == 0 ? mid : L + W;
            int col = side == 0 ? 0xFF8FB4FF : 0xFFE8A24A;
            p.setFakeBoldText(true); p.setTextSize(h * 0.075f); p.setColor(col);
            p.setTextAlign(side == 0 ? Paint.Align.LEFT : Paint.Align.RIGHT);
            c.drawText(side == 0 ? "НАША КОМАНДА" : "ПРОТИВНИК", side == 0 ? x0 + 14 * d : x1 - 14 * d, T + headH * 0.72f, p);
            p.setTextAlign(side == 0 ? Paint.Align.RIGHT : Paint.Align.LEFT); p.setTextSize(h * 0.09f);
            c.drawText(String.valueOf(side == 0 ? scoreL : scoreR), side == 0 ? x1 - 14 * d : x0 + 14 * d, T + headH * 0.80f, p);
            p.setFakeBoldText(false);
            // заголовки колонок
            float cy0 = T + headH + colH * 0.72f, cK = x1 - 90 * d, cD = x1 - 40 * d;
            p.setTextSize(h * 0.034f); p.setColor(0xAAC9CCD6);
            p.setTextAlign(Paint.Align.LEFT); c.drawText("#", x0 + 14 * d, cy0, p); c.drawText("Имя", x0 + 44 * d, cy0, p);
            p.setTextAlign(Paint.Align.CENTER); c.drawText("У", cK, cy0, p); c.drawText("П", cD, cy0, p);
            for (int i = 0; i < n && i < rows.size(); i++) {
                Row r = rows.get(i);
                float ty = T + headH + colH + i * rowH, my = ty + rowH * 0.64f;
                if (r.me) { p.setColor(0x22FFFFFF); c.drawRect(x0, ty, x1, ty + rowH, p); }
                p.setTextSize(h * 0.05f);
                p.setColor(r.dead ? 0x88C9CCD6 : (r.me ? 0xFFFFFFFF : col));
                p.setFakeBoldText(r.me);
                p.setTextAlign(Paint.Align.LEFT);
                c.drawText(String.valueOf(i + 1), x0 + 14 * d, my, p);
                String nm = r.name + (r.dead && net == null ? " (убит)" : "");
                float maxW = cK - 22 * d - (x0 + 44 * d);
                int cut = p.breakText(nm, true, maxW, null);
                c.drawText(cut < nm.length() ? nm.substring(0, Math.max(0, cut - 1)) + "…" : nm, x0 + 44 * d, my, p);
                p.setTextAlign(Paint.Align.CENTER);
                c.drawText(r.kills >= 0 ? String.valueOf(r.kills) : "-", cK, my, p);
                c.drawText(r.deaths >= 0 ? String.valueOf(r.deaths) : "-", cD, my, p);
                p.setFakeBoldText(false);
            }
        }
        p.setColor(0x22FFFFFF); c.drawRect(L, T + H - footH, L + W, T + H, p);
        p.setColor(0xFFC9CCD6); p.setTextAlign(Paint.Align.LEFT); p.setTextSize(h * 0.038f);
        c.drawText(footer, L + 14 * d, T + H - footH * 0.3f, p);
        p.setTextAlign(Paint.Align.LEFT); p.setColor(Color.WHITE); p.setStyle(Paint.Style.FILL);
    }

    private String mapTitle() {
        int i = game.map.index;
        return i >= 0 && i < Config.MAP_NAMES.length ? Config.MAP_NAMES[i] : "";
    }

    /** Мультиплеер: название комнаты, мой счёт и таблица игроков (зелёные - моя команда, красные - враги). */
    private static final int C_NEUTRAL = 0xFFB4B4B4, C_ALLY = 0xFF3D8BFF, C_ENEMY = 0xFFE04646;
    private final android.graphics.RectF arc = new android.graphics.RectF();

    private static int ownerColor(int owner) { return owner == 0 ? C_ALLY : owner == 1 ? C_ENEMY : C_NEUTRAL; }

    private final String[] distCache = new String[1000];
    private String distText(int m) {
        if (m < 0) m = 0;
        if (m >= distCache.length) return m + " м";
        String s = distCache[m];
        if (s == null) distCache[m] = s = m + " м";
        return s;
    }

    /** Верхняя панель A/B/C (кто владеет, ход захвата), метки точек в мире и надпись о захвате. */
    private void drawPoints(Canvas c, int w, int h) {
        java.util.List<WorldMap.Point> pts = game.map.points;
        if (pts.isEmpty()) return;
        p.setTextAlign(Paint.Align.CENTER);
        // панель
        float py = 50 * d, r = 14 * d;
        for (int i = 0; i < pts.size(); i++) {
            WorldMap.Point pt = pts.get(i);
            float px = w / 2f + (i - (pts.size() - 1) / 2f) * 42 * d;
            p.setStyle(Paint.Style.FILL); p.setColor(0xAA000000); c.drawCircle(px, py, r + 2 * d, p);
            p.setColor((ownerColor(pt.owner) & 0x00FFFFFF) | 0x77000000); c.drawCircle(px, py, r - 3 * d, p);
            boolean capturing = (pt.cap > 0.01f && pt.owner != 0) || (pt.cap < -0.01f && pt.owner != 1);
            if (capturing) {
                arc.set(px - r, py - r, px + r, py + r);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3.5f * d);
                p.setColor(pt.cap > 0 ? C_ALLY : C_ENEMY);
                c.drawArc(arc, -90f, Math.abs(pt.cap) * 360f, false, p);
                p.setStyle(Paint.Style.FILL);
            }
            p.setColor(Color.WHITE); p.setTextSize(14 * d); p.setFakeBoldText(true);
            c.drawText(String.valueOf(pt.letter()), px, py + 5 * d, p);
            p.setFakeBoldText(false);
        }
        // метки точек в мире: куда бежать
        Game.Player pl = game.p;
        if (pl.alive) {
            float sy = (float) Math.sin(pl.yaw), cy = (float) Math.cos(pl.yaw), cp = (float) Math.cos(pl.pitch), sp = (float) Math.sin(pl.pitch);
            float ex = pl.x + game.leanDX(), ez = pl.z + game.leanDZ(), ey = 1.6f;
            float tanV = (float) Math.tan(Math.toRadians(game.curFov() / 2.0)), tanH = tanV * w / h;
            for (WorldMap.Point pt : pts) {
                float vx = pt.x - ex, vy = 3.8f - ey, vz = pt.z - ez;
                float xc = vx * cy + vz * sy;
                float yc = vx * (-sp * sy) + vy * cp + vz * (sp * cy);
                float zc = vx * (cp * sy) + vy * sp + vz * (-cp * cy);
                if (zc < 0.5f) continue;
                float sx = w / 2f + (xc / zc) / tanH * (w / 2f), syy = h / 2f - (yc / zc) / tanV * (h / 2f);
                if (sx < 24 * d || sx > w - 24 * d || syy < 70 * d || syy > h - 70 * d) continue;
                float dist = (float) Math.hypot(pt.x - pl.x, pt.z - pl.z);
                p.setStyle(Paint.Style.FILL); p.setColor(0x88000000); c.drawCircle(sx, syy, 11 * d, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * d); p.setColor(ownerColor(pt.owner)); c.drawCircle(sx, syy, 11 * d, p);
                p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE); p.setTextSize(13 * d); p.setFakeBoldText(true);
                c.drawText(String.valueOf(pt.letter()), sx, syy + 4.5f * d, p);
                p.setFakeBoldText(false); p.setTextSize(11 * d);
                c.drawText(distText((int) dist), sx, syy + 24 * d, p);
            }
        }
        // «Точка B захвачена»
        if (game.toastT > 0f && game.toast != null && game.toast.length() > 0) {
            int a = (int) (255 * Math.min(1f, game.toastT / 0.6f));
            p.setTextSize(19 * d); p.setFakeBoldText(true);
            p.setColor(Color.argb(a, 0, 0, 0)); c.drawText(game.toast, w / 2f + 1.5f * d, 92 * d + 1.5f * d, p);
            p.setColor(Color.argb(a, 255, 255, 255)); c.drawText(game.toast, w / 2f, 92 * d, p);
            p.setFakeBoldText(false);
        }
        p.setTextAlign(Paint.Align.LEFT); p.setColor(Color.WHITE); p.setStyle(Paint.Style.FILL);
    }

    /** Подсказка над полоской здоровья, когда игрок в блиндаже. */
    private android.graphics.Path binocPath;
    private int binocW, binocH;

    /** Вид в бинокль (только у командира): тёмная рамка с двумя пересекающимися кругами, тонкая сетка и приближение. */
    private void drawBinocularView(Canvas c, int w, int h) {
        float k = game.p.binoc;
        if (k < 0.02f) return;
        if (binocPath == null || binocW != w || binocH != h) {
            binocW = w; binocH = h;
            float rr = h * 0.47f, off = rr * 0.80f;
            android.graphics.Path circles = new android.graphics.Path();
            circles.addCircle(w / 2f - off, h / 2f, rr, android.graphics.Path.Direction.CW);
            android.graphics.Path right = new android.graphics.Path();
            right.addCircle(w / 2f + off, h / 2f, rr, android.graphics.Path.Direction.CW);
            circles.op(right, android.graphics.Path.Op.UNION);
            android.graphics.Path full = new android.graphics.Path();
            full.addRect(0, 0, w, h, android.graphics.Path.Direction.CW);
            full.op(circles, android.graphics.Path.Op.DIFFERENCE);
            binocPath = full;
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(((int) (255 * Math.min(1f, k)) << 24) | 0x000000);
        c.drawPath(binocPath, p);
        int a = (int) (200 * Math.min(1f, k));
        p.setColor((a << 24) | 0xFFFFFF);
        p.setStrokeWidth(1.2f * d);
        float cx = w / 2f, cy = h / 2f;
        c.drawLine(cx - 70 * d, cy, cx - 10 * d, cy, p);
        c.drawLine(cx + 10 * d, cy, cx + 70 * d, cy, p);
        c.drawLine(cx, cy + 10 * d, cx, cy + 70 * d, p);
        for (int i = 1; i <= 4; i++) c.drawLine(cx - 6 * d, cy + (10 + i * 14) * d, cx + 6 * d, cy + (10 + i * 14) * d, p);
        p.setTextAlign(Paint.Align.CENTER); p.setTextSize(13 * d);
        c.drawText("БИНОКЛЬ  x" + (int) Config.BINOC_ZOOM, cx, h - 60 * d, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setColor(Color.WHITE);
    }

    /** Картинка с FPV-дрона: помехи, горизонт, прицел, батарея, сигнал, скорость, высота, расстояние. После подрыва - помехи и надпись. */
    private void drawDroneOsd(Canvas c, int w, int h) {
        Game.Drone dn = game.drone;
        if (dn.phase == 0 && dn.lostT <= 0f) return;
        p.setStyle(Paint.Style.FILL);
        if (dn.phase == 0) {                                   // сигнал пропал: сплошные помехи, к концу рассеиваются
            float k = Math.min(1f, dn.lostT / 0.9f);
            drawStatic(c, w, h, 0.55f + 0.45f * k, 0.5f * k + 0.1f);
            p.setTextAlign(Paint.Align.CENTER); p.setTypeface(android.graphics.Typeface.MONOSPACE); p.setFakeBoldText(true);
            p.setTextSize(22 * d); p.setColor(Color.argb((int) (255 * k), 255, 80, 70));
            c.drawText(dn.lostMsg.length() > 0 ? dn.lostMsg : "СИГНАЛ ПОТЕРЯН", w / 2f, h / 2f, p);
            p.setFakeBoldText(false); p.setTypeface(android.graphics.Typeface.DEFAULT); p.setTextAlign(Paint.Align.LEFT); p.setColor(Color.WHITE);
            return;
        }
        if (dn.phase != 2) return;
        float weak = 1f - dn.signal;
        drawStatic(c, w, h, 0.04f + 0.9f * weak * weak, 0.05f + 0.3f * weak);
        // зелёный оттенок аналогового видео
        p.setColor(0x1A20FF50); c.drawRect(0, 0, w, h, p);
        float cx = w / 2f, cy = h / 2f;
        // искусственный горизонт: линия по горизонту мира, поворачивается против крена камеры
        c.save();
        c.rotate(-dn.roll * 57.29578f, cx, cy);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.6f * d); p.setColor(0xAA9CFFB0);
        c.drawLine(cx - 150 * d, cy, cx - 40 * d, cy, p); c.drawLine(cx + 40 * d, cy, cx + 150 * d, cy, p);
        c.restore();
        // перекрестие
        p.setStrokeWidth(2f * d); p.setColor(0xDDFFFFFF);
        c.drawLine(cx - 14 * d, cy, cx - 5 * d, cy, p); c.drawLine(cx + 5 * d, cy, cx + 14 * d, cy, p);
        c.drawLine(cx, cy - 14 * d, cx, cy - 5 * d, p); c.drawLine(cx, cy + 5 * d, cx, cy + 14 * d, p);
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(android.graphics.Typeface.MONOSPACE); p.setTextSize(14 * d); p.setColor(0xFFA8FFB8);
        // верх по центру: батарея
        float bw = 130 * d, bh = 8 * d, bx = cx - bw / 2f, by = 20 * d;
        float bat = Math.max(0f, Math.min(1f, dn.battery / Config.DRONE_FLIGHT_TIME));
        p.setColor(0x66000000); c.drawRect(bx, by, bx + bw, by + bh, p);
        p.setColor(bat > 0.25f ? 0xFFA8FFB8 : (((int) (game.time * 4f)) % 2 == 0 ? 0xFFFF5A4A : 0xFF802A24));
        c.drawRect(bx, by, bx + bw * bat, by + bh, p);
        p.setTextAlign(Paint.Align.CENTER); p.setColor(0xFFA8FFB8);
        c.drawText("АКБ " + Math.max(0, (int) Math.ceil(dn.battery)) + " с", cx, by + bh + 16 * d, p);
        // слева внизу: скорость, высота, расстояние до оператора
        p.setTextAlign(Paint.Align.LEFT);
        float tx = 16 * d, ty = h * 0.62f;
        c.drawText(String.format(Locale.US, "СКОРОСТЬ %3d км/ч", Math.round(dn.speed * 3.6f)), tx, ty, p);
        c.drawText(String.format(Locale.US, "ВЫСОТА   %3d м", Math.max(0, Math.round(dn.y))), tx, ty + 18 * d, p);
        c.drawText(String.format(Locale.US, "ДИСТАНЦИЯ %3d м", Math.round(dn.dist)), tx, ty + 36 * d, p);
        // справа внизу: уровень сигнала
        int bars = Math.round(dn.signal * 5f);
        float sx0 = w - 120 * d, sy0 = h * 0.62f + 36 * d;
        for (int i = 0; i < 5; i++) {
            p.setColor(i < bars ? (bars <= 1 ? 0xFFFF5A4A : 0xFFA8FFB8) : 0x44A8FFB8);
            float bh2 = (6 + i * 4) * d;
            c.drawRect(sx0 + i * 12 * d, sy0 - bh2, sx0 + i * 12 * d + 8 * d, sy0, p);
        }
        p.setColor(0xFFA8FFB8); p.setTextAlign(Paint.Align.RIGHT);
        c.drawText("СИГНАЛ", sx0 - 6 * d, sy0, p);
        if (dn.signal < 0.35f) {
            p.setTextAlign(Paint.Align.CENTER); p.setColor(((int) (game.time * 4f)) % 2 == 0 ? 0xFFFF5A4A : 0x00000000);
            c.drawText("СЛАБЫЙ СИГНАЛ: вернись ближе к оператору", cx, h * 0.30f, p);
        }
        // подсказка внизу: взвод или подрыв
        p.setTextAlign(Paint.Align.CENTER);
        if (dn.travel < Config.DRONE_ARM_DIST) {
            p.setColor(0xFFFFD060);
            c.drawText(String.format(Locale.US, "ВЗВОД БОЕЧАСТИ %d/%d м", Math.round(dn.travel), Math.round(Config.DRONE_ARM_DIST)), cx, h - 66 * d, p);
        } else {
            p.setColor(0xFFFF8A7A);
            c.drawText("ВЗВЕДЁН · ОГОНЬ / ДРОН - подрыв", cx, h - 66 * d, p);
        }
        p.setTypeface(android.graphics.Typeface.DEFAULT); p.setTextAlign(Paint.Align.LEFT); p.setColor(Color.WHITE);
    }

    /** Аналоговые помехи: серые «снежинки» и горизонтальные полосы. amount 0..1 - сколько экрана засорено, bright - яркость. */
    private void drawStatic(Canvas c, int w, int h, float amount, float bright) {
        if (amount <= 0.01f) return;
        p.setStyle(Paint.Style.FILL);
        int n = (int) (40 + 260 * Math.min(1f, amount));
        for (int i = 0; i < n; i++) {
            float x = nr.nextFloat() * w, y = nr.nextFloat() * h;
            float sw = (6 + nr.nextFloat() * 70) * d * (0.4f + amount), sh = (1 + nr.nextFloat() * 3) * d;
            int g = 120 + nr.nextInt(135);
            p.setColor(Color.argb((int) (255 * Math.min(1f, bright) * (0.3f + 0.7f * nr.nextFloat())), g, g, g));
            c.drawRect(x, y, x + sw, y + sh, p);
        }
        if (amount > 0.5f) {                                    // сплошной фон при сильных помехах
            p.setColor(Color.argb((int) (190 * (amount - 0.5f) * 2f), 70, 72, 74));
            c.drawRect(0, 0, w, h, p);
        }
    }

    /** Сила броска гранаты: полоска над здоровьем, пока удерживается кнопка/зона огня. */
    private void drawThrowBar(Canvas c, int w, int h) {
        Game.Player pl = game.p;
        if (!pl.gCharging) return;
        float bw = 140 * d, bh = 7 * d, bx = w / 2f - bw / 2f, by = h - 52 * d;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x88000000); c.drawRect(bx, by, bx + bw, by + bh, p);
        p.setColor(pl.gCharge < 0.5f ? 0xFFE8F0E8 : (pl.gCharge < 0.85f ? 0xFFFFD060 : 0xFFFF7060));
        c.drawRect(bx, by, bx + bw * pl.gCharge, by + bh, p);
        p.setTextAlign(Paint.Align.CENTER); p.setTextSize(12 * d); p.setColor(Color.WHITE);
        c.drawText("Сила броска", w / 2f, by - 5 * d, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    /** Полоска лечения аптечкой над здоровьем. */
    private void drawHealBar(Canvas c, int w, int h) {
        Game.Player pl = game.p;
        if (pl.healT <= 0f) return;
        float bw = 140 * d, bh = 7 * d, bx = w / 2f - bw / 2f, by = h - 52 * d;
        float prog = 1f - pl.healT / Config.MEDKIT_TIME;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x88000000); c.drawRect(bx, by, bx + bw, by + bh, p);
        p.setColor(0xFFE8F0E8); c.drawRect(bx, by, bx + bw * Math.max(0f, Math.min(1f, prog)), by + bh, p);
        p.setTextAlign(Paint.Align.CENTER); p.setTextSize(12 * d); p.setColor(Color.WHITE);
        c.drawText("Лечение...", w / 2f, by - 5 * d, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    private void drawSupplyHint(Canvas c, int w, float healthY) {
        int st = game.supplyState;
        if (st == 0) return;
        String t; int col;
        if (st == 1) { t = "Блиндаж: пополнение припасов и здоровья..."; col = Color.rgb(120, 230, 120); }
        else if (st == 2) { t = "Блиндаж: припасы полные"; col = Color.rgb(200, 235, 200); }
        else { t = "Чужой блиндаж: захвати точку, чтобы пополнять припасы"; col = Color.rgb(255, 215, 90); }
        p.setTextAlign(Paint.Align.CENTER); p.setTextSize(13 * d); p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF000000); c.drawText(t, w / 2f + 1f * d, healthY - 10 * d + 1f * d, p);
        p.setColor(col); c.drawText(t, w / 2f, healthY - 10 * d, p);
        p.setTextAlign(Paint.Align.LEFT); p.setColor(Color.WHITE);
    }

    private void drawNetScore(Canvas c, float rx) {
        Net net = game.net;
        p.setTextAlign(Paint.Align.RIGHT);
        p.setTextSize(13 * d);
        p.setColor(Color.LTGRAY);
        c.drawText(net.roomName + "  ·  " + net.playerCount() + "/" + Net.MAX_PLAYERS, rx, 28 * d, p);
        java.util.List<Net.PInfo> list = new java.util.ArrayList<>(net.roster.values());
        java.util.Collections.sort(list, (a, b) -> b.kills != a.kills ? b.kills - a.kills : a.deaths - b.deaths);
        float y = 48 * d;
        for (Net.PInfo pl : list) {
            p.setColor(pl.id == net.myId ? Color.WHITE : (pl.team == net.myTeam ? Color.rgb(130, 220, 120) : Color.rgb(235, 100, 90)));
            c.drawText(pl.name + "   " + pl.kills + " / " + pl.deaths, rx, y, p);
            y += 17 * d;
        }
        p.setColor(Color.WHITE);
    }

    /** Последние сообщения чата слева (как в Standoff 2): исчезают через 8 секунд. */
    private void drawChatFeed(Canvas c, int h) {
        java.util.List<Game.ChatMsg> list = game.chat;
        float y = h * 0.64f;
        int shown = 0;
        p.setTextSize(15 * d); p.setTextAlign(Paint.Align.LEFT);
        for (int i = list.size() - 1; i >= 0 && shown < 5; i--) {
            Game.ChatMsg m = list.get(i);
            if (game.time - m.at > 8f) break;
            String head = (m.scope == 1 ? "[К] " : "") + m.name + ": ";
            float hw = p.measureText(head), tw = p.measureText(m.text);
            float x = getWidth() * 0.05f;
            p.setColor(0x66000000); c.drawRect(x - 6 * d, y - 16 * d, x + hw + tw + 6 * d, y + 5 * d, p);
            p.setColor(m.ally ? 0xFF8FB4FF : 0xFFE8A24A); c.drawText(head, x, y, p);
            p.setColor(Color.WHITE); c.drawText(m.text, x + hw, y, p);
            y -= 24 * d; shown++;
        }
        p.setColor(Color.WHITE);
    }

    /** Лента убийств слева под таймером. */
    private void drawFeed(Canvas c) {
        p.setTextAlign(Paint.Align.LEFT);
        p.setTextSize(13 * d);
        float y = 78 * d;
        for (Game.Feed f : game.feed) {
            p.setColor(Color.argb((int) (255 * Math.min(1f, f.life / 1.5f)), 255, 255, 255));
            c.drawText(f.text, 16 * d, y, p);
            y += 17 * d;
        }
        p.setColor(Color.WHITE);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int act = e.getActionMasked();
        Game.Input in = game.input;
        if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_POINTER_DOWN) {
            int i = e.getActionIndex(), id = e.getPointerId(i);
            if (id >= 32) return true;
            if (act == MotionEvent.ACTION_DOWN && Settings.precise) requestUnbufferedDispatch(e);
            float x = e.getX(i), y = e.getY(i);
            lx[id] = x; ly[id] = y; rbtn[id] = -1;
            int ui = hitUi(x, y);
            if (ui != 0) {
                role[id] = R_NONE;
                if (ui == 1) { Runnable r = onMenu; if (r != null) post(r); }
                else if (ui == 3) { Runnable r = onChat; if (r != null) post(r); }
                else { showStats = true; statsId = id; }          // статистика видна, пока палец на кнопке
                return true;
            }
            if (!game.p.alive) { synchronized (in) { in.restart = true; } role[id] = R_NONE; return true; }
            int hit = hitButton(x, y);
            if (hit == Settings.B_FIRE || hit == Settings.B_FIRE2) { role[id] = R_FIRE; rbtn[id] = hit; }
            else if (hit == Settings.B_AIM) { role[id] = R_AIM; rbtn[id] = hit; in.ads = Settings.adsToggle ? !in.ads : true; }
            else if (hit == Settings.B_WEAPON || hit == Settings.B_GRENADE) {
                role[id] = hit == Settings.B_WEAPON ? R_WEAPON : R_GREN; rbtn[id] = hit;
                wx0[id] = x; wy0[id] = y; wt0[id] = SystemClock.uptimeMillis(); wSwiped[id] = false;
                if (wheelId == id) { wheelId = -1; wheelSel = -1; }
            }
            else if (hit >= 0) {
                role[id] = R_BTN; rbtn[id] = hit;
                synchronized (in) {
                    if (hit == Settings.B_ZOOM) in.zoom = true;
                    else if (hit == Settings.B_JUMP) { if (game.drone.phase != 0) in.droneUp = true; else in.jump = true; }     // в полёте дрона прыжок = «вверх»
                    else if (hit == Settings.B_MEDKIT) in.medkit = true;
                    else if (hit == Settings.B_DRONE) in.droneBtn = true;
                    else if (hit == Settings.B_LEAN_L) {
                        if (Settings.leanHold) in.leanL = true;
                        else { in.leanL = !in.leanL; in.leanR = false; }            // режим «нажатие»: включает/выключает наклон
                    } else if (hit == Settings.B_LEAN_R) {
                        if (Settings.leanHold) in.leanR = true;
                        else { in.leanR = !in.leanR; in.leanL = false; }
                    }
                    else if (hit == Settings.B_CROUCH) {
                        if (game.drone.phase != 0) in.droneDown = true;                                                     // в полёте дрона присесть = «вниз»
                        else if (Settings.crouchHold) in.crouchHeld = true; else in.crouchToggle = true;
                    }
                    else if (hit == Settings.B_PRONE) { if (Settings.proneHold) in.proneHeld = true; else in.proneToggle = true; }
                }
            }
            else if (zoneActive() && inZone(x, y) && game.drone.phase == 0) role[id] = R_ZONE;     // в полёте дрона зона огня - обычный обзор, подрыв только кнопкой
            else if (startJoy(id, x, y, in)) { /* джойстик взят */ }
            else role[id] = R_LOOK;
            updateFire();
        } else if (act == MotionEvent.ACTION_MOVE) {
            for (int i = 0; i < e.getPointerCount(); i++) {
                int id = e.getPointerId(i);
                if (id >= 32) continue;
                float x = e.getX(i), y = e.getY(i);
                if (role[id] == R_JOY) {
                    moveJoy(x, y, in);
                } else if (role[id] == R_LOOK) {
                    // палец в зоне стрельбы (R_ZONE) камеру НЕ двигает - там только огонь
                    // берём все накопленные промежуточные точки - поворот не теряет ни пикселя
                    for (int hs = 0; hs < e.getHistorySize(); hs++) {
                        float hx = e.getHistoricalX(i, hs), hy = e.getHistoricalY(i, hs);
                        synchronized (in) { in.lookDX += hx - lx[id]; in.lookDY += hy - ly[id]; }
                        lx[id] = hx; ly[id] = hy;
                    }
                    synchronized (in) { in.lookDX += x - lx[id]; in.lookDY += y - ly[id]; }
                    lx[id] = x; ly[id] = y;
                } else if (role[id] == R_WEAPON || role[id] == R_GREN) {
                    float ddx = x - wx0[id], ddy = y - wy0[id];
                    if (wheelId == id) {
                        wheelSel = wheelSector(ddx, ddy, false);          // колесо открыто: не отпуская палец выбираем сектор
                    } else if (!wSwiped[id] && Math.hypot(ddx, ddy) > 24f * d) {
                        wSwiped[id] = true;                               // быстрый свайп: вправо - пистолет, вниз - автомат, влево - нож
                        int sel = wheelSector(ddx, ddy, true);
                        if (sel >= 0) choose(role[id], sel, in);
                    }
                }
            }
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_POINTER_UP || act == MotionEvent.ACTION_CANCEL) {
            int i = e.getActionIndex(), id = e.getPointerId(i);
            if (act == MotionEvent.ACTION_CANCEL) {
                showStats = false; statsId = -1;
                for (int k = 0; k < 32; k++) role[k] = R_NONE;
                in.fire = false; in.moveX = 0; in.moveY = 0; joyOn = false;
                in.crouchHeld = false; in.proneHeld = false; in.leanL = false; in.leanR = false; in.droneUp = false; in.droneDown = false;
                wheelId = -1; wheelSel = -1;
                if (!Settings.adsToggle) in.ads = false;
                return true;
            }
            if (id < 32) {
                if (id == statsId) { showStats = false; statsId = -1; }
                if (role[id] == R_JOY) { joyOn = false; in.moveX = 0; in.moveY = 0; }
                if (role[id] == R_AIM && !Settings.adsToggle) in.ads = false;
                if (role[id] == R_BTN && rbtn[id] == Settings.B_CROUCH) { in.crouchHeld = false; in.droneDown = false; }
                if (role[id] == R_BTN && rbtn[id] == Settings.B_JUMP) in.droneUp = false;
                if (role[id] == R_BTN && rbtn[id] == Settings.B_PRONE) in.proneHeld = false;
                if (Settings.leanHold && role[id] == R_BTN && rbtn[id] == Settings.B_LEAN_L) in.leanL = false;
                if (Settings.leanHold && role[id] == R_BTN && rbtn[id] == Settings.B_LEAN_R) in.leanR = false;
                if (role[id] == R_WEAPON || role[id] == R_GREN) {
                    if (wheelId == id) {                       // колесо закрывается, когда палец снят: выбираем то, что было под пальцем
                        if (wheelSel >= 0) choose(role[id], wheelSel, in);
                        wheelId = -1; wheelSel = -1;
                    } else if (!wSwiped[id] && SystemClock.uptimeMillis() - wt0[id] < HOLD_MS) {
                        if (role[id] == R_GREN) { synchronized (in) { in.grenTap = true; } }      // короткое нажатие: достать / убрать гранату
                        else synchronized (in) { in.inspect = true; }   // короткое нажатие - перезарядка (магазин неполон) или осмотр (полон); решает Game
                    }
                }
                role[id] = R_NONE; rbtn[id] = -1;
                updateFire();
            }
        }
        return true;
    }


    /** Берёт джойстик под палец по правилам выбранного режима: статичный / плавающий / свободный. */
    private boolean startJoy(int id, float x, float y, Game.Input in) {
        boolean inBase = Math.hypot(x - joyBaseX(), y - joyBaseY()) <= joyR() * 1.5f;
        boolean inRegion = Settings.joyRight ? x > getWidth() * 0.6f : x < getWidth() * 0.4f;
        if (inBase) { joyOx = joyBaseX(); joyOy = joyBaseY(); }
        else if (Settings.joyMode == Settings.JOY_FREE && inRegion) { joyOx = x; joyOy = y; }
        else return false;
        role[id] = R_JOY; joyOn = true; joyX = 0; joyY = 0;
        moveJoy(x, y, in);
        return true;
    }

    private void moveJoy(float x, float y, Game.Input in) {
        float R = joyR(), dx = x - joyOx, dy = y - joyOy;
        float l = (float) Math.hypot(dx, dy);
        if (l > R) {
            if (Settings.joyMode == Settings.JOY_FLOAT) {          // плавающий: основание едет за пальцем
                joyOx += dx * (l - R) / l; joyOy += dy * (l - R) / l;
                dx = x - joyOx; dy = y - joyOy;
            } else { dx *= R / l; dy *= R / l; }
        }
        joyX = dx; joyY = dy;
        in.moveX = dx / R; in.moveY = -dy / R;
    }

    /** Время в виде м:сс. */
    static String fmtT(float t) {
        int s = (int) t;
        return (s / 60) + ":" + (s % 60 < 10 ? "0" : "") + (s % 60);
    }
}
