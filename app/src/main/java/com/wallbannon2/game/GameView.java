package com.wallbannon2.game;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.os.SystemClock;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import java.util.HashMap;
import java.util.Random;

/*
 * WALLBANNON2 — pixel-art horror with 14 biomes, puzzles and level progression.
 * Logical render target: 480x270. Nearest-neighbour scaling keeps pixels crisp.
 * All graphics and sounds are generated in code; no external assets required.
 *
 * AUDIO LIFECYCLE: every sound lives in GameAudio. Call releaseAudio() from
 * Activity.onPause() and resumeAudio() from Activity.onResume(). The view also
 * releases sound itself in onDetachedFromWindow() and on window hide, so the
 * ambience never keeps playing after the player leaves the game.
 */
public class GameView extends View {
    private static final int VW = 480, VH = 270;
    private final Bitmap frame = Bitmap.createBitmap(VW, VH, Bitmap.Config.ARGB_8888);
    private final Canvas g = new Canvas(frame);
    private final Paint p = new Paint();
    private final GameAudio audio = new GameAudio();
    private final SaveManager saveManager;

    // Game states.
    private static final int ST_INTRO = 0, ST_PLAY = 1, ST_DEAD = 2,
            ST_LEVEL_DONE = 3, ST_WON = 4;
    private int state = ST_INTRO;
    private long stateAt = 0;

    // Progression.
    private final LevelData[] levels = LevelData.createLevels();
    private int levelIndex = 0;
    private LevelData level = levels[0];
    private float levelTime = 0;
    private int notes = 0;
    private int bestiaryMask = 0;
    private int photos = 0;
    private boolean cameraMode = false;
    private long nextPhotoAt = 0;

    // Player.
    private static final float PLAYER_RADIUS = 12;
    private float px = 240, py = 178, vx, vy;
    private float battery = 100;
    private boolean lamp = true, hiding, bag, running;
    private boolean hasItem, noteFound, puzzleSolved;
    private long hideEnd, noticeEnd, invulnUntil, hurtFlash, flareUntil, itemPickAt;
    private long nextLightningAt, lightningAt;
    private long nextHorrorScareAt, horrorScareUntil;
    private int horrorScareKind;
    private int health = 3, batteries = 1, flares = 1;
    private float sanity = 100;
    private int sanityStage = 100;
    private boolean nightmare;
    private long nextSanityWhisperAt, nextNightmareLureAt;
    private float flareX, flareY;
    private boolean paused, muted, wasAlert;
    private String notice = "";

    // World objects.
    private Monster monster;
    private Monster[] monsters;
    private float[][] meatPatches;
    private float[][] sanityPickups;
    private BreakableLogic breakables;
    private Puzzle puzzle;
    private Puzzle[] puzzles;
    private int puzzleCursor;
    private long lastMonsterSpeechAt;
    private boolean usePixelMonsterModels = true;
    private boolean useHorrorMonsterModels = true;
    private boolean useFleshMonsterModels = true;
    private boolean useDetailedPlayerModel = true;
    private boolean usePixelPlayerModel = true;
    private boolean usePixelItemModels = true;

    // Multi-touch input: one finger steers, another holds RUN or taps actions.
    private final HashMap<Integer, float[]> activeTouches = new HashMap<>();
    private float joyX, joyY;
    private boolean joystickActive;
    private int joystickPointer = -1;
    private boolean runHeld;
    private boolean up, down, left, right;
    private int animFrame;
    private float idleBob;
    private float noise = 0;
    private float stepTime;
    private long nextFootstepAt;
    private boolean interactionHint = true;

    public GameView(Context c) {
        super(c);
        setFocusable(true);
        p.setAntiAlias(false);
        p.setFilterBitmap(false);
        p.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        saveManager = new SaveManager(c);
        notes = saveManager.getNotes();
        bestiaryMask = saveManager.getBestiaryMask();
        photos = saveManager.getPhotos();
        startLevel(saveManager.getLevel(levels.length));
    }

    // ------------------------------------------------------------------
    // Audio lifecycle. Wire these to the Activity as well:
    //   onPause()  -> releaseAudio()
    //   onResume() -> resumeAudio()
    // ------------------------------------------------------------------

    public void releaseAudio() {
        audio.release();
    }

    public void resumeAudio() {
        audio.start(levelIndex);
    }

    @Override
    public void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) {
            audio.start(levelIndex);
        } else {
            paused = true;
            saveProgress(state == ST_LEVEL_DONE || state == ST_WON);
            audio.release();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        saveProgress(state == ST_LEVEL_DONE || state == ST_WON);
        audio.release();
        super.onDetachedFromWindow();
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    private void fill(int color) { p.setColor(color); p.setStyle(Paint.Style.FILL); }

    private void rect(int x, int y, int w, int h, int color) {
        fill(color);
        g.drawRect(x, y, x + w, y + h, p);
    }

    private void line(int x1, int y1, int x2, int y2, int color) {
        fill(color);
        p.setStrokeWidth(1);
        g.drawLine(x1, y1, x2, y2, p);
    }

    private void dot(int x, int y, int color) { rect(x, y, 1, 1, color); }

    private void text(String s, int x, int y, int size, int color) {
        fill(color);
        p.setAntiAlias(true);
        p.setSubpixelText(true);
        p.setTextSize(size * 1.2f);
        g.drawText(s, x, y, p);
        p.setAntiAlias(false);
        p.setSubpixelText(false);
    }

    private void textShadow(String s, int x, int y, int size, int color) {
        text(s, x + 1, y + 1, size, 0xff000000);
        text(s, x, y, size, color);
    }

    private void box(int x, int y, int w, int h, int bg, int edge) {
        rect(x, y, w, h, edge);
        rect(x + 1, y + 1, w - 2, h - 2, bg);
        line(x + 2, y + 2, x + w - 3, y + 2, edge);
    }

    private void say(String s) {
        notice = s;
        noticeEnd = SystemClock.uptimeMillis() + 3200;
    }

    private float clamp(float v, float a, float b) { return Math.max(a, Math.min(b, v)); }

    private float dist(float x1, float y1, float x2, float y2) {
        float dx = x1 - x2, dy = y1 - y2;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    // Inner wall segments as AABBs: x1, y1, x2, y2. Used for collision.
    private static final float[][] WALLS = {
            {126, 58, 133, 128}, {126, 124, 217, 131}, {316, 58, 323, 136},
            {316, 132, 407, 139}, {217, 190, 224, 254}, {217, 190, 300, 197},
            {400, 170, 407, 254}
    };

    private static boolean blocked(float x, float y, float r) {
        for (float[] w : WALLS) {
            if (x + r > w[0] && x - r < w[2] && y + r > w[1] && y - r < w[3]) return true;
        }
        return false;
    }

    private static float clampValue(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static boolean positionBlocked(float x, float y, float radius,
                                           float minX, float maxX, float minY, float maxY) {
        return x < minX || x > maxX || y < minY || y > maxY || blocked(x, y, radius);
    }

    private static float[] nearestSafePosition(float x, float y, float radius,
                                               float minX, float maxX, float minY, float maxY) {
        float cx = clampValue(x, minX, maxX);
        float cy = clampValue(y, minY, maxY);
        if (!positionBlocked(cx, cy, radius, minX, maxX, minY, maxY)) {
            return new float[]{cx, cy};
        }
        for (int ring = 1; ring <= 16; ring++) {
            for (int i = 0; i < 24; i++) {
                double angle = i * Math.PI * 2.0 / 24.0;
                float nx = clampValue(cx + (float) Math.cos(angle) * ring * 4.0f,
                        minX, maxX);
                float ny = clampValue(cy + (float) Math.sin(angle) * ring * 4.0f,
                        minY, maxY);
                if (!positionBlocked(nx, ny, radius, minX, maxX, minY, maxY)) {
                    return new float[]{nx, ny};
                }
            }
        }
        if (!positionBlocked(240, 178, radius, minX, maxX, minY, maxY)) {
            return new float[]{240, 178};
        }
        for (float gy = minY; gy <= maxY; gy += 12) {
            for (float gx = minX; gx <= maxX; gx += 12) {
                if (!positionBlocked(gx, gy, radius, minX, maxX, minY, maxY)) {
                    return new float[]{gx, gy};
                }
            }
        }
        return new float[]{cx, cy};
    }

    private void recoverPlayerPosition() {
        if (!positionBlocked(px, py, PLAYER_RADIUS, 26, 454, 66, 196)) return;
        float[] safe = nearestSafePosition(px, py, PLAYER_RADIUS, 26, 454, 66, 196);
        px = safe[0];
        py = safe[1];
        vx = 0;
        vy = 0;
    }

    private void movePlayerWithCollision(float dx, float dy) {
        recoverPlayerPosition();
        int steps = Math.max(1, (int) Math.ceil(Math.max(Math.abs(dx), Math.abs(dy)) / 3.0f));
        float stepX = dx / steps;
        float stepY = dy / steps;
        for (int i = 0; i < steps; i++) {
            float nx = px + stepX;
            if (!positionBlocked(nx, py, PLAYER_RADIUS, 26, 454, 66, 196)) px = nx;
            float ny = py + stepY;
            if (!positionBlocked(px, ny, PLAYER_RADIUS, 26, 454, 66, 196)) py = ny;
        }
        recoverPlayerPosition();
    }

    private boolean hit(float x, float y, int l, int t, int r, int b) {
        return x >= l && x <= r && y >= t && y <= b;
    }

    // ------------------------------------------------------------------
    // Level / game flow
    // ------------------------------------------------------------------

    private void startLevel(int index) {
        levelIndex = index;
        level = levels[index];
        float[] safeSpawn = nearestSafePosition(240, 178, PLAYER_RADIUS, 26, 454, 66, 196);
        px = safeSpawn[0]; py = safeSpawn[1]; vx = 0; vy = 0;
        battery = 100; lamp = true;
        hiding = false; bag = false; running = false;
        hasItem = false; noteFound = false; puzzleSolved = false;
        noise = 0; stepTime = 0; idleBob = 0;
        health = 3; batteries = 1; flares = 1;
        sanity = 100; sanityStage = 100; nightmare = false;
        nextSanityWhisperAt = SystemClock.uptimeMillis() + 5000;
        nextNightmareLureAt = 0;
        invulnUntil = 0; hurtFlash = 0; flareUntil = 0; itemPickAt = 0; paused = false;
        wasAlert = false;
        nextLightningAt = SystemClock.uptimeMillis() + 5000 + levelIndex * 1700;
        lightningAt = 0;
        nextHorrorScareAt = SystemClock.uptimeMillis() + 6500 + levelIndex * 613;
        horrorScareUntil = 0;
        horrorScareKind = levelIndex;
        levelTime = 0;
        int monsterCount = 1 + (index >= 4 ? 1 : 0) + (index >= 9 ? 1 : 0);
        monsters = new Monster[monsterCount];
        meatPatches = createMeatPatches(index);
        sanityPickups = createSanityPickups(index);
        breakables = createBreakables(index);
        cameraMode = false;
        nextPhotoAt = 0;
        float[][] spawns = {{405, 86}, {70, 100}, {250, 110}};
        for (int i = 0; i < monsters.length; i++) {
            int kind = i == 0 ? level.monsterKind : (level.monsterKind + i * 3 + index) % 11;
            monsters[i] = new Monster(level, 7219 + index * 131 + i * 997, kind);
            monsters[i].setPosition(spawns[i % spawns.length][0], spawns[i % spawns.length][1]);
            float[] patch = meatPatches[i % meatPatches.length];
            monsters[i].setFeedSite(patch[0], patch[1]);
        }
        monster = monsters[0];
        lastMonsterSpeechAt = 0;
        long puzzleSeed = SystemClock.uptimeMillis() * 31L
                + new Random().nextLong() + index * 7919L;
        puzzles = new Puzzle[level.puzzleCount];
        for (int i = 0; i < puzzles.length; i++) {
            puzzles[i] = new Puzzle(level, puzzleSeed + i * 104729L, level.puzzleTypes[i]);
        }
        puzzleCursor = 0;
        puzzle = puzzles[0];
        left = right = up = down = false;
        activeTouches.clear();
        joystickPointer = -1;
        state = ST_INTRO;
        stateAt = SystemClock.uptimeMillis();
        audio.start(index);
        say(level.intro);
    }

    private float[][] createMeatPatches(int index) {
        int count = 2 + index % 3;
        float[][] patches = new float[count][];
        Random random = new Random(SystemClock.uptimeMillis() * 31L + index * 7919L);
        int[][] objects = {level.itemPos, level.notePos, level.terminalPos,
                new int[]{level.lockerPos[0] + 20, level.lockerPos[1] + 30}};
        for (int i = 0; i < count; i++) {
            float x = 70;
            float y = 120;
            boolean found = false;
            for (int attempt = 0; attempt < 100 && !found; attempt++) {
                float candidateX = 45 + random.nextInt(391);
                float candidateY = 82 + random.nextInt(104);
                if (positionBlocked(candidateX, candidateY, 13, 26, 454, 66, 196)) continue;
                if (dist(candidateX, candidateY, 240, 178) < 62) continue;
                boolean crowded = false;
                for (int[] object : objects) {
                    if (dist(candidateX, candidateY, object[0], object[1]) < 34) {
                        crowded = true;
                        break;
                    }
                }
                if (level.terminalPositions != null) {
                    for (int[] terminal : level.terminalPositions) {
                        if (dist(candidateX, candidateY, terminal[0], terminal[1]) < 34) {
                            crowded = true;
                            break;
                        }
                    }
                }
                if (crowded) continue;
                x = candidateX;
                y = candidateY;
                found = true;
            }
            if (!found) {
                float[] safe = nearestSafePosition(70 + i * 120, 120, 13, 26, 454, 66, 196);
                x = safe[0];
                y = safe[1];
            }
            patches[i] = new float[]{x, y, random.nextInt(1000000)};
        }
        return patches;
    }

    private float[][] createSanityPickups(int index) {
        int count = 1 + index % 2;
        float[][] result = new float[count][];
        Random random = new Random(SystemClock.uptimeMillis() * 17L + index * 3571L);
        for (int i = 0; i < count; i++) {
            float x = 70;
            float y = 120;
            boolean found = false;
            for (int attempt = 0; attempt < 80 && !found; attempt++) {
                float candidateX = 50 + random.nextInt(381);
                float candidateY = 82 + random.nextInt(100);
                if (positionBlocked(candidateX, candidateY, 10, 26, 454, 66, 196)) continue;
                if (dist(candidateX, candidateY, 240, 178) < 50) continue;
                x = candidateX;
                y = candidateY;
                found = true;
            }
            if (!found) {
                float[] safe = nearestSafePosition(70 + i * 300, 120, 10, 26, 454, 66, 196);
                x = safe[0];
                y = safe[1];
            }
            result[i] = new float[]{x, y, 0};
        }
        return result;
    }

    private BreakableLogic createBreakables(int index) {
        int count = 3 + index % 2;
        BreakableLogic result = new BreakableLogic(count);
        Random random = new Random(SystemClock.uptimeMillis() * 23L + index * 4211L);
        int[][] objects = {level.itemPos, level.notePos, level.terminalPos,
                new int[]{level.lockerPos[0] + 20, level.lockerPos[1] + 30}};
        for (int i = 0; i < count; i++) {
            float x = 70 + i * 110;
            float y = 120;
            boolean found = false;
            for (int attempt = 0; attempt < 90 && !found; attempt++) {
                float candidateX = 48 + random.nextInt(384);
                float candidateY = 82 + random.nextInt(102);
                if (positionBlocked(candidateX, candidateY, 12, 26, 454, 66, 196)) continue;
                if (dist(candidateX, candidateY, 240, 178) < 58) continue;
                boolean crowded = false;
                for (int[] object : objects) {
                    if (dist(candidateX, candidateY, object[0], object[1]) < 38) {
                        crowded = true;
                        break;
                    }
                }
                if (level.terminalPositions != null) {
                    for (int[] terminal : level.terminalPositions) {
                        if (dist(candidateX, candidateY, terminal[0], terminal[1]) < 38) {
                            crowded = true;
                            break;
                        }
                    }
                }
                if (crowded) continue;
                for (int j = 0; j < i; j++) {
                    float[] previous = result.items()[j];
                    if (previous != null && dist(candidateX, candidateY, previous[0], previous[1]) < 34) {
                        crowded = true;
                        break;
                    }
                }
                if (crowded) continue;
                x = candidateX;
                y = candidateY;
                found = true;
            }
            if (!found) {
                float[] safe = nearestSafePosition(60 + i * 120, 120, 12, 26, 454, 66, 196);
                x = safe[0];
                y = safe[1];
            }
            result.add(i, x, y);
        }
        return result;
    }

    private void restartLevel() {
        startLevel(levelIndex);
    }

    private void restartGame() {
        notes = 0;
        bestiaryMask = 0;
        photos = 0;
        saveManager.clear();
        startLevel(0);
    }

    private void saveProgress(boolean completed) {
        if (saveManager == null) return;
        saveManager.save(completed ? levelIndex + 1 : levelIndex, notes, bestiaryMask, photos);
    }

    private void completeLevel() {
        state = ST_LEVEL_DONE;
        stateAt = SystemClock.uptimeMillis();
        saveProgress(true);
        audio.sting(0.5f);
        audio.setTension(0);
    }

    private void nextLevel() {
        if (levelIndex + 1 < levels.length) {
            startLevel(levelIndex + 1);
        } else {
            state = ST_WON;
            stateAt = SystemClock.uptimeMillis();
            audio.sting(0.6f);
        }
    }

    private void onPuzzleSolved() {
        int solvedNumber = puzzleCursor + 1;
        if (puzzles != null) {
            for (int i = 0; i < puzzles.length; i++) if (puzzles[i] == puzzle) solvedNumber = i + 1;
        }
        audio.sting(0.4f);
        puzzleSolved = allPuzzlesSolved();
        if (puzzleSolved) {
            say("ВСЕ МЕХАНИЗМЫ РАЗБЛОКИРОВАНЫ. " +
                    (hasItem ? "ДВЕРЬ ОТКРЫТА — ИДИ К ВЫХОДУ!" : "ТЕПЕРЬ НАЙДИ " + level.itemName));
            return;
        }
        int next = nextUnsolvedPuzzle();
        if (next >= 0) {
            puzzleCursor = next;
            puzzle = puzzles[next];
        }
        say("МЕХАНИЗМ " + solvedNumber + " ГОТОВ. ОСТАЛОСЬ: "
                + (puzzles.length - solvedPuzzleCount()) + " ИЗ " + puzzles.length);
    }

    private int solvedPuzzleCount() {
        if (puzzles == null) return puzzle != null && puzzle.solved ? 1 : 0;
        int count = 0;
        for (Puzzle item : puzzles) if (item.solved) count++;
        return count;
    }

    private boolean allPuzzlesSolved() {
        if (puzzles == null || puzzles.length == 0) return puzzle != null && puzzle.solved;
        for (Puzzle item : puzzles) if (!item.solved) return false;
        return true;
    }

    private int nextUnsolvedPuzzle() {
        if (puzzles == null) return -1;
        for (int i = 0; i < puzzles.length; i++) if (!puzzles[i].solved) return i;
        return -1;
    }

    private Puzzle findCodePuzzle() {
        if (puzzles != null) {
            for (Puzzle item : puzzles) if (item.isCode() || item.isDecode()) return item;
        }
        return puzzle != null && (puzzle.isCode() || puzzle.isDecode()) ? puzzle : null;
    }

    private int[] currentTerminalPosition() {
        if (level.terminalPositions != null && puzzleCursor >= 0
                && puzzleCursor < level.terminalPositions.length) {
            return level.terminalPositions[puzzleCursor];
        }
        return level.terminalPos;
    }

    private int nearestTerminal() {
        if (level.terminalPositions == null || puzzles == null) {
            return dist(px, py, level.terminalPos[0], level.terminalPos[1]) < 36 ? 0 : -1;
        }
        int best = -1;
        float bestDistance = 36;
        for (int i = 0; i < level.terminalPositions.length; i++) {
            int[] position = level.terminalPositions[i];
            float distance = dist(px, py, position[0], position[1]);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = i;
            }
        }
        return best;
    }

    private void die() {
        state = ST_DEAD;
        stateAt = SystemClock.uptimeMillis();
        audio.sting(0.9f);
        audio.setTension(0);
    }

    // ------------------------------------------------------------------
    // Main loop
    // ------------------------------------------------------------------

    private long lastFrame = 0;

    @Override
    protected void onDraw(Canvas canvas) {
        long now = SystemClock.uptimeMillis();
        update(now);
        drawScene(now);
        float scale = Math.min(getWidth() / (float) VW, getHeight() / (float) VH);
        float ox = (getWidth() - VW * scale) * 0.5f;
        float oy = (getHeight() - VH * scale) * 0.5f;
        canvas.drawColor(Color.BLACK);
        Paint screen = new Paint();
        screen.setFilterBitmap(false);
        canvas.drawBitmap(frame, null, new RectF(ox, oy, ox + VW * scale, oy + VH * scale), screen);
        postInvalidateDelayed(16);
    }

    private void update(long now) {
        if (lastFrame == 0) lastFrame = now;
        float dt = Math.min(0.045f, (now - lastFrame) / 1000f);
        lastFrame = now;

        if (state == ST_PLAY && !paused) {
            levelTime += dt;
            updatePlay(dt, now);
        }
        if (!paused && puzzles != null) {
            for (Puzzle item : puzzles) item.tick(now);
        } else if (puzzle != null && !paused) {
            puzzle.tick(now);
        }
        if (state == ST_PLAY && !paused && now >= nextHorrorScareAt) {
            horrorScareKind = (horrorScareKind + 1 + levelIndex) % levels.length;
            horrorScareUntil = now + 850 + (levelIndex % 3) * 150;
            nextHorrorScareAt = now + 9000 + (levelIndex * 977) % 6500;
            audio.sting(0.16f);
        }
        if (state == ST_PLAY && !paused && levelIndex == levels.length - 1 && now >= nextLightningAt) {
            lightningAt = now;
            nextLightningAt = now + 12000 + (levelIndex * 977) % 5000;
            audio.sting(0.3f);
        }
    }

    private Monster nearestMonster() {
        if (monsters == null || monsters.length == 0) return monster;
        Monster nearest = monsters[0];
        float best = nearest.distanceTo(px, py);
        for (int i = 1; i < monsters.length; i++) {
            float distance = monsters[i].distanceTo(px, py);
            if (distance < best) {
                best = distance;
                nearest = monsters[i];
            }
        }
        return nearest;
    }

    private float nearestMonsterDistance() {
        Monster nearest = nearestMonster();
        return nearest == null ? 9999 : nearest.distanceTo(px, py);
    }

    private boolean anyMonsterAlert() {
        if (monsters == null) return monster != null && monster.alert;
        for (Monster item : monsters) if (item.alert) return true;
        return false;
    }

    private void updateMonsterPack(float dt, long now, float noise, boolean lit, boolean hiding) {
        if (monsters == null || monsters.length == 0) {
            if (now < flareUntil && monster.distanceTo(flareX, flareY) < 52) {
                monster.startDeath(now);
            }
            monster.aggression = sanityAggression();
            monster.senseMultiplier = sanitySenses();
            boolean caught = monster.update(dt, now, px, py, noise, lit, hiding);
            if (monster.pollEatSound()) audio.monsterEating();
            if (monster.speechStartedAt > 0 && monster.speechStartedAt != lastMonsterSpeechAt) {
                lastMonsterSpeechAt = monster.speechStartedAt;
                audio.monsterVoice(monster.getKind());
            }
            if (caught) hurt(now);
            if (monster.alert && !wasAlert) {
                audio.alert();
                audio.monsterVoice(monster.getKind());
            }
            wasAlert = monster.alert;
            return;
        }
        Monster nearest = nearestMonster();
        Monster catcher = null;
        boolean anyAlert = false;
        for (Monster item : monsters) {
            if (now < flareUntil && item.distanceTo(flareX, flareY) < 52) {
                item.startDeath(now);
            }
            item.aggression = sanityAggression();
            item.senseMultiplier = sanitySenses();
            boolean caught = item.update(dt, now, px, py, noise, lit, hiding);
            if (item.pollEatSound()) audio.monsterEating();
            if (caught && catcher == null) catcher = item;
            if (item.alert) anyAlert = true;
            if (item.speechStartedAt > 0 && item.speechStartedAt != lastMonsterSpeechAt) {
                lastMonsterSpeechAt = item.speechStartedAt;
                audio.monsterVoice(item.getKind());
            }
        }
        monster = catcher != null ? catcher : nearest;
        if (catcher != null) hurt(now);
        monster = nearestMonster();
        if (anyAlert && !wasAlert) {
            audio.alert();
            audio.monsterVoice(monster.getKind());
        }
        wasAlert = anyAlert;
    }

    private void drawSanityPickups(long now) {
        if (sanityPickups == null) return;
        for (float[] pickup : sanityPickups) {
            if (pickup[2] >= 0.5) continue;
            int x = Math.round(pickup[0]);
            int y = (int) Math.round(pickup[1] + Math.sin(now / 300.0 + pickup[0]) * 2);
            fill(0x22d46a7a);
            g.drawCircle(x, y, 12, p);
            rect(x - 6, y - 3, 12, 6, 0xffd8d0b8);
            rect(x, y - 3, 6, 6, 0xff8c1f28);
            dot(x - 3, y - 1, 0xff5a1820);
            dot(x - 1, y - 1, 0xff5a1820);
            dot(x - 2, y + 1, 0xff5a1820);
        }
    }

    private void drawMonsterBloodTrails(long now) {
        if (monsters != null) {
            for (Monster item : monsters) drawMonsterBloodTrail(item, now);
        } else if (monster != null) {
            drawMonsterBloodTrail(monster, now);
        }
    }

    private void drawMonsterBloodTrail(Monster item, long now) {
        for (int i = 0; i < item.bloodLife.length; i++) {
            float life = item.bloodLife[i];
            if (life <= 0) continue;
            int alpha = (int) (150 * Math.min(1, life / 3));
            int x = Math.round(item.bloodX[i]);
            int y = Math.round(item.bloodY[i]);
            rect(x - 2 - i % 2, y, 5 + i % 3, 2, (alpha << 24) | 0x4a1018);
            dot(x, y - 1, (alpha << 24) | 0x8c1f28);
            if ((now / 200 + i) % 5 == 0) dot(x + 2, y + 2, (alpha << 24) | 0xb52b35);
        }
    }

    private void drawMonsters(long now) {
        if (monsters == null || monsters.length == 0) {
            drawMonster(now);
            return;
        }
        Monster original = monster;
        for (Monster item : monsters) {
            monster = item;
            drawMonster(now);
        }
        monster = original;
    }

    private int getSanityStage() {
        if (sanity <= 0) return 0;
        if (sanity <= 5) return 5;
        if (sanity <= 15) return 15;
        if (sanity <= 30) return 30;
        if (sanity <= 50) return 50;
        if (sanity <= 80) return 80;
        return 100;
    }

    private float sanityAggression() {
        switch (getSanityStage()) {
            case 0: return 1.5f;
            case 5: return 1.35f;
            case 15: return 1.2f;
            case 30: return 1.12f;
            case 50: return 1.05f;
            case 80: return 1.02f;
            default: return 1f;
        }
    }

    private float sanitySenses() {
        switch (getSanityStage()) {
            case 0: return 1.6f;
            case 5: return 1.4f;
            case 15: return 1.25f;
            case 30: return 1.15f;
            case 50: return 1.1f;
            case 80: return 1.05f;
            default: return 1f;
        }
    }

    private void onSanityStage(int stage, long now) {
        nightmare = stage == 0;
        switch (stage) {
            case 80:
                say("80%: ТИХИЙ ШЕПОТ И ЛЕГКОЕ МЕРЦАНИЕ");
                audio.sting(0.12f);
                break;
            case 50:
                say("50%: КРОВЬ КАПАЕТ С ПОТОЛКА. МОНСТРЫ СЛЫШАТ ЛУЧШЕ");
                audio.sting(0.18f);
                break;
            case 30:
                say("30%: ГЛАЗА В СТЕНАХ. МОНСТРЫ СТАНОВЯТСЯ ЗЛЫ");
                audio.sting(0.28f);
                break;
            case 15:
                say("15%: ГАЛЛЮЦИНАЦИИ РЯДОМ. НЕ ДОВЕРЯЙ ТЕНЯМ");
                audio.sting(0.38f);
                break;
            case 5:
                say("5%: КРИТИЧЕСКОЕ ПОМУТНЕНИЕ. БЕГИ ИЛИ СПРЯЧЬСЯ");
                audio.sting(0.55f);
                break;
            case 0:
                nextNightmareLureAt = now;
                say("0%: ПОЛНАЯ ПОТЕРЯ РАССУДКА. СПРЯЧЬСЯ, ЧТОБЫ ВЕРНУТЬСЯ");
                audio.sting(0.85f);
                break;
            default:
                break;
        }
    }

    private void updateSanity(float dt, long now) {
        float distance = nearestMonsterDistance();
        float delta;
        if (hiding) {
            delta = 6;
        } else if (lamp && battery > 0 && distance > 200) {
            delta = 1.4f;
        } else {
            float danger = clamp((220 - distance) / 220, 0, 1);
            delta = -(0.2f + danger * 2.2f);
            if (!lamp || battery <= 0) delta -= 0.35f;
        }
        if (nightmare && !hiding) delta -= 0.8f;
        sanity = clamp(sanity + delta * dt, 0, 100);
        int stage = getSanityStage();
        int previousStage = sanityStage;
        if (stage != previousStage) {
            sanityStage = stage;
            if (stage < previousStage) onSanityStage(stage, now);
        }
        if (nightmare && sanity >= 20) {
            nightmare = false;
            say("ТЫ ВЕРНУЛСЯ К СЕБЕ. РАССУДОК СТАБИЛИЗИРОВАЛСЯ");
        }
        if (sanity < 80 && now >= nextSanityWhisperAt) {
            audio.monsterVoice((levelIndex + stage) % 11);
            nextSanityWhisperAt = now + Math.max(1800, 5000 - (int) (100 - sanity) * 35);
        }
        if (nightmare && now >= nextNightmareLureAt) {
            if (monsters != null) {
                for (Monster item : monsters) item.lure(px, py);
            } else if (monster != null) {
                monster.lure(px, py);
            }
            nextNightmareLureAt = now + 2400;
        }
    }

    private void updatePlay(float dt, long now) {
        updateSanity(dt, now);
        if (hiding && now > hideEnd) {
            hiding = false;
            say("ТЫ ВЫЛЕЗ ИЗ УКРЫТИЯ");
        }

        float dx = (right ? 1 : 0) - (left ? 1 : 0);
        float dy = (down ? 1 : 0) - (up ? 1 : 0);
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len > 0 && !hiding && !bag && !cameraMode && puzzle != null && !puzzle.active) {
            dx /= len; dy /= len;
            float speed = (running ? 100 : 66) * (level.particleKind == 6 ? 0.82f : 1f);
            vx = dx * speed; vy = dy * speed;
            movePlayerWithCollision(dx * speed * dt, dy * speed * dt);
            stepTime += dt * (running ? 13 : 7);
            noise = running ? 1 : 0.25f;
            long stepGap = running ? 285 : 465;
            if (now >= nextFootstepAt) {
                if (!bag && !hiding) audio.footstep(running, level.particleKind == 6);
                nextFootstepAt = now + stepGap;
            }
        } else {
            vx = 0; vy = 0;
            noise = Math.max(0, noise - dt * 2.2f);
        }
        px = clamp(px, 26, 454);
        py = clamp(py, 66, 196);
        recoverPlayerPosition();
        if (running && len > 0) smashBreakable(20);

        if (lamp && battery > 0) battery -= dt * 1.25f;
        if (battery <= 0) {
            battery = 0;
            if (lamp) say("БАТАРЕЯ ФОНАРЯ СЕЛА");
            lamp = false;
        }
        idleBob += dt * (len > 0 ? 10f : 2.4f);
        animFrame = (int) (stepTime * 2) % 4;

        boolean lit = lamp && battery > 0 && !hiding && nearestMonsterDistance() < 172;
        updateMonsterPack(dt, now, noise, lit, hiding || bag
                || (puzzle != null && puzzle.active));

        float md = nearestMonsterDistance();
        float proximity = clamp(1f - md / 240f, 0, 1);
        float sanityTension = clamp(1f - sanity / 100f, 0, 1);
        if ((md < 140 || sanity < 30) && !hiding) {
            audio.heartbeat(Math.max(proximity, sanityTension * 0.8f), now);
        }
        audio.setTension(Math.max(anyMonsterAlert() ? 1f : 0f,
                Math.max(proximity * 0.65f, sanityTension)));

        // Walking into the open portal finishes the level.
        if (hasItem && puzzleSolved && py < 80 && px > 218 && px < 294) {
            completeLevel();
        }
    }

    // ------------------------------------------------------------------
    // Interaction
    // ------------------------------------------------------------------

    private boolean smashBreakable(float range) {
        if (breakables == null) return false;
        int index = breakables.breakNearest(px, py, range);
        if (index < 0) return false;
        noise = 1;
        audio.sting(0.35f);
        String reward;
        if (index % 3 == 0) {
            batteries++;
            reward = "+1 БАТАРЕЯ";
        } else if (index % 3 == 1) {
            sanity = clamp(sanity + 12, 0, 100);
            sanityStage = getSanityStage();
            reward = "+12 РАССУДКА";
        } else {
            flares++;
            reward = "+1 ФАКЕЛ";
        }
        say("ПРЕДМЕТ РАЗБИТ. " + reward + ". МОНСТРЫ УСЛЫШАЛИ!");
        return true;
    }

    private void interact() {
        long now = SystemClock.uptimeMillis();
        if (sanityPickups != null) {
            for (float[] pickup : sanityPickups) {
                if (pickup[2] < 0.5 && dist(px, py, pickup[0], pickup[1]) < 28) {
                    if (sanity >= 100) {
                        say("РАССУДОК УЖЕ ПОЛНЫЙ");
                        return;
                    }
                    pickup[2] = 1;
                    sanity = clamp(sanity + 30, 0, 100);
                    sanityStage = getSanityStage();
                    say("ТАБЛЕТКА РАССУДКА: +30%. ТЫ СНОВА СОБРАЛСЯ");
                    audio.sting(0.2f);
                    return;
                }
            }
        }
        if (!hasItem && dist(px, py, level.itemPos[0], level.itemPos[1]) < 30) {
            hasItem = true;
            itemPickAt = now;
            audio.sting(0.25f);
            say("ТЫ ВЗЯЛ: " + level.itemName);
            return;
        }
        if (!noteFound && dist(px, py, level.notePos[0], level.notePos[1]) < 32) {
            noteFound = true;
            notes++;
            Puzzle codePuzzle = findCodePuzzle();
            if (codePuzzle != null && codePuzzle.isDecode()) {
                say("ЗАПИСКА: " + codePuzzle.encodedCodeText()
                        + " — ВЫЧТИ 3 ИЗ КАЖДОЙ ЦИФРЫ");
            } else if (codePuzzle != null) {
                say("ЗАПИСКА: КОД " + codePuzzle.codeText());
            } else {
                say("ЗАПИСКА: " + level.puzzleHint);
            }
            return;
        }
        if (smashBreakable(34)) return;
        int terminal = nearestTerminal();
        if (terminal >= 0 && puzzles != null) {
            puzzleCursor = terminal;
            puzzle = puzzles[terminal];
            if (puzzle.solved) {
                say("МЕХАНИЗМ " + (terminal + 1) + " УЖЕ РАЗБЛОКИРОВАН");
            } else {
                puzzle.open(now);
                say("МЕХАНИЗМ " + (terminal + 1) + ": " + level.puzzleHint);
            }
            return;
        }
        if (dist(px, py, level.lockerPos[0] + 20, level.lockerPos[1] + 30) < 38) {
            hiding = true;
            hideEnd = now + 9000;
            say("ТЫ СПРЯТАЛСЯ В ШКАФУ");
            return;
        }
        if (dist(px, py, 256, 66) < 44) {
            if (!hasItem) {
                say("ДВЕРЬ ЗАПЕРТА. НУЖЕН: " + level.itemName);
            } else if (!puzzleSolved) {
                say("ДВЕРЬ ЗАПЕРТА. РАЗБЛОКИРУЙ ВСЕ МЕХАНИЗМЫ.");
            } else {
                completeLevel();
            }
            return;
        }
        say("ЗДЕСЬ НЕТ НИЧЕГО ПОЛЕЗНОГО");
    }

    private String contextHint() {
        if (breakables != null && breakables.nearest(px, py, 34) >= 0) {
            return "ДЕЙСТВИЕ: РАЗБИТЬ ПРЕДМЕТ";
        }
        if (sanityPickups != null) {
            for (float[] pickup : sanityPickups) {
                if (pickup[2] < 0.5 && dist(px, py, pickup[0], pickup[1]) < 28) {
                    return sanity >= 100 ? "РАССУДОК ПОЛНЫЙ" : "ДЕЙСТВИЕ: ТАБЛЕТКА РАССУДКА +30%";
                }
            }
        }
        if (!hasItem && dist(px, py, level.itemPos[0], level.itemPos[1]) < 30) {
            return "ДЕЙСТВИЕ: ВЗЯТЬ " + level.itemName;
        }
        if (!noteFound && dist(px, py, level.notePos[0], level.notePos[1]) < 32) {
            return "ДЕЙСТВИЕ: ПРОЧИТАТЬ ЗАПИСКУ";
        }
        int terminal = nearestTerminal();
        if (terminal >= 0 && puzzles != null) {
            return puzzles[terminal].solved ? "МЕХАНИЗМ РАЗБЛОКИРОВАН"
                    : "ДЕЙСТВИЕ: МЕХАНИЗМ " + (terminal + 1);
        }
        if (dist(px, py, 256, 66) < 44) {
            return hasItem && puzzleSolved ? "ПОРТАЛ ОТКРИТ — ЗАХОДИ!" : "ПОРТАЛ ЗАПЕРТ";
        }
        if (dist(px, py, level.lockerPos[0] + 20, level.lockerPos[1] + 30) < 38) {
            return "ДЕЙСТВИЕ: СПРЯТАТЬСЯ";
        }
        return "ПРЕДМЕТЫ: ПОДОЙДИ БЛИЖЕ -> ДЕЙСТВИЕ";
    }

    private void hurt(long now) {
        if (now < invulnUntil || state != ST_PLAY) return;
        health--;
        monster.startAttack(now);
        hurtFlash = now + 450;
        invulnUntil = now + 1600;
        audio.sting(0.7f);
        if (health <= 0) {
            die();
            return;
        }
        say("ТЕБЯ ЦАПНУЛИ! ОСТАЛОСЬ ЖИЗНЕЙ: " + health);
        float dx = px - monster.x, dy = py - monster.y;
        float d = (float) Math.sqrt(dx * dx + dy * dy);
        if (d > 0.1f) movePlayerWithCollision(dx / d * 26, dy / d * 26);
        recoverPlayerPosition();
    }

    private void useBattery() {
        if (batteries <= 0) { say("БАТАРЕЙ НЕТ"); return; }
        batteries--;
        battery = 100;
        say("ФОНАРЬ ЗАРЯЖЁН");
    }

    private void useFlare() {
        if (flares <= 0) { say("ФАКЕЛОВ НЕТ"); return; }
        flares--;
        flareX = px; flareY = py;
        flareUntil = SystemClock.uptimeMillis() + 8000;
        if (monsters != null) {
            for (Monster item : monsters) item.lure(px, py);
        } else {
            monster.lure(px, py);
        }
        say("ФАКЕЛ ОТВЛЕКАЕТ МОНСТРОВ!");
    }

    private void takePhoto() {
        long now = SystemClock.uptimeMillis();
        if (now < nextPhotoAt) return;
        nextPhotoAt = now + 700;
        Monster target = nearestMonster();
        if (target != null && !target.isDead(now) && target.distanceTo(px, py) < 190) {
            int kind = target.getKind();
            boolean isNew = !Bestiary.has(bestiaryMask, kind);
            bestiaryMask = Bestiary.mark(bestiaryMask, kind);
            photos++;
            say((isNew ? "НОВАЯ ЗАПИСЬ: " : "ФОТО: ") + Bestiary.name(kind));
            audio.sting(0.2f);
        } else {
            say("В КАДРЕ НЕТ МОНСТРА — ПОДОЙДИ БЛИЖЕ");
        }
        saveProgress(false);
    }

    private void drawHeart(int x, int y, boolean full) {
        int c = full ? 0xffff5a5a : 0xff3a3f3a;
        rect(x + 1, y, 3, 2, c);
        rect(x + 7, y, 3, 2, c);
        rect(x, y + 2, 11, 3, c);
        rect(x + 1, y + 5, 9, 2, c);
        rect(x + 2, y + 7, 7, 2, c);
        rect(x + 4, y + 9, 3, 2, c);
        if (full) dot(x + 2, y + 2, 0xffffc0c0);
    }

    private void drawRadar(long now) {
        if (state != ST_PLAY || bag || cameraMode || paused || (puzzle != null && puzzle.active)) return;
        int rx = 96, ry = 62, rw = 44, rh = 28;
        rect(rx, ry, rw, rh, 0x990a120e);
        rect(rx, ry, rw, 1, level.wallColor(3));
        rect(rx, ry + rh - 1, rw, 1, level.wallColor(3));
        float ox, oy;
        if (!hasItem) { ox = level.itemPos[0]; oy = level.itemPos[1]; }
        else if (!puzzleSolved) { ox = currentTerminalPosition()[0]; oy = currentTerminalPosition()[1]; }
        else { ox = 256; oy = 82; }
        if ((now / 400) % 2 == 0) {
            dot(rx + (int) (ox / 480f * rw), ry + (int) ((oy - 58) / 196f * rh), level.accent);
        }
        if (monster.distanceTo(px, py) < 130) {
            dot(rx + (int) (monster.x / 480f * rw), ry + (int) ((monster.y - 58) / 196f * rh), 0xffff5a4a);
        }
        dot(rx + (int) (px / 480f * rw), ry + (int) ((py - 58) / 196f * rh), 0xffffffff);
    }

    private void drawBiomeDetails(long now) {
        switch (levelIndex) {
            case 0: // Basement: rusty pipe and a blinking bulb.
                rect(150, 58, 3, 40, 0xff5a4a34);
                rect(148, 96, 7, 4, 0xff6a5a40);
                dot(151, 100, (now / 400) % 2 == 0 ? 0xffffd36a : 0xff6a5a40);
                drawCrateSingle(380, 180);
                drawBarrel(230, 120);
                break;
            case 1: // Boiler room: pressure gauges with needles.
                for (int i = 0; i < 2; i++) {
                    int gx = 180 + i * 120;
                    fill(0xffd8d0b8);
                    g.drawCircle(gx, 100, 8, p);
                    fill(0xff2a241c);
                    g.drawCircle(gx, 100, 6, p);
                    double a = -2.2 + Math.sin(now / 700.0 + i) * 0.4 + 1.2;
                    line(gx, 100, gx + (int) (Math.cos(a) * 5), 100 + (int) (Math.sin(a) * 5), 0xffd24c3f);
                }
                drawBarrel(250, 170);
                drawCrateSingle(100, 120);
                break;
            case 2: // Archive: scattered papers.
                for (int i = 0; i < 6; i++) {
                    int px2 = 60 + (i * 73) % 360;
                    int py2 = 100 + (i * 41) % 80;
                    rect(px2, py2, 8, 5, 0xffb1a98b);
                    rect(px2 + 1, py2 + 1, 5, 1, 0xff4b5145);
                }
                drawCrateSingle(250, 170);
                break;
            case 3: // Laboratory: glowing flasks and bio hazard sign.
                for (int i = 0; i < 3; i++) {
                    int tx = 60 + i * 40;
                    int glow = (now / 300 + i) % 2 == 0 ? 0xff6ad2a0 : 0xff3a7a5a;
                    rect(tx, 100, 8, 14, 0xff16241c);
                    rect(tx + 2, 104, 4, 8, glow);
                    dot(tx + 3, 102, 0xffd8ffe8);
                }
                text("BIO", 380, 70, 6, 0xff6ad2a0);
                drawBarrel(250, 170);
                break;
            case 4: // Machine hall: hot grate with sparks.
                rect(180, 200, 40, 6, 0xff2a1a12);
                for (int i = 0; i < 8; i++) rect(182 + i * 5, 201, 3, 4, 0xff7a2f14);
                if ((now / 200) % 2 == 0) {
                    dot(190 + (int) ((now / 100) % 20), 196, 0xffffa04a);
                    dot(210 + (int) ((now / 130) % 14), 194, 0xffffd36a);
                }
                drawCrateSingle(250, 120);
                break;
            case 5: // Catacombs: wall niches with skulls.
                for (int i = 0; i < 3; i++) {
                    int nx = 180 + i * 90;
                    rect(nx, 110, 24, 18, 0xff14100e);
                    drawSkull(nx + 8, 116);
                    rect(nx, 110, 24, 2, level.wallColor(1));
                }
                for (int i = 0; i < 2; i++) {
                    int cx = 220 + i * 120;
                    int sway = (int) (Math.sin(now / 350.0 + i) * 2);
                    line(cx, 58, cx + sway, 76, 0xff4a5148);
                    rect(cx + sway - 6, 76, 12, 14, 0xff1a1612);
                    for (int b = 0; b < 3; b++) rect(cx + sway - 5 + b * 4, 77, 1, 12, 0xff4a5148);
                    drawSkull(cx + sway - 3, 82);
                }
                break;
            case 6: // Flooded basement: water line and moving reflections.
                rect(18, 150, 444, 2, 0x553a6a90);
                rect(18, 152, 444, 1, 0x332a4a70);
                for (int i = 0; i < 5; i++) {
                    int wx = 40 + i * 90 + (int) (Math.sin(now / 500.0 + i) * 4);
                    line(wx, 154, wx + 12, 154, 0x554a90a8);
                }
                drawBarrel(250, 170);
                break;
            case 7: // Mycelium: luminous mushrooms, roots and spore shelves.
                for (int i = 0; i < 5; i++) {
                    int mx = 55 + i * 88;
                    int mh = 18 + (i * 13) % 24;
                    rect(mx, 150 - mh, 5, mh, 0xffb8c8a0);
                    rect(mx - 10, 142 - mh, 25, 7, 0xff4f7848);
                    rect(mx - 7, 139 - mh, 19, 4, 0xff8ad26a);
                    dot(mx - 3, 141 - mh, 0xffd8f4b0);
                    dot(mx + 7, 143 - mh, 0xffd8f4b0);
                    for (int r = 0; r < 3; r++) {
                        line(mx + 2, 150 - mh + r * 5, mx - 5 + r * 4, 158,
                                0xff385444);
                    }
                }
                for (int i = 0; i < 8; i++) {
                    int sx = 35 + (i * 67 + (int) (now / 100)) % 410;
                    int sy = 80 + (i * 31 + (int) (now / 170)) % 120;
                    dot(sx, sy, 0x998ad26a);
                }
                drawSpecimenJars(220, 200);
                break;
            case 8: // Server hall: racks, blinking LEDs and digital rain.
                for (int i = 0; i < 4; i++) {
                    int rx = 48 + i * 100;
                    rect(rx, 82,  60, 92, 0xff101a22);
                    rect(rx + 3, 85, 54, 86, 0xff263d4c);
                    for (int row = 0; row < 8; row++) {
                        rect(rx + 7, 89 + row * 9, 46, 6, 0xff101a22);
                        for (int led = 0; led < 4; led++) {
                            int on = (int) ((now / 180 + row * 3 + led + i) % 5);
                            dot(rx + 11 + led * 10, 92 + row * 9,
                                    on == 0 ? 0xff6ad2e0 : on == 1 ? 0xffa9d987 : 0xff3a5a6a);
                        }
                    }
                    line(rx + 27, 174, rx + 27, 202, 0xff1b2a34);
                    line(rx + 27, 202, rx + 45, 214, 0xff1b2a34);
                }
                for (int i = 0; i < 12; i++) {
                    int dx = 30 + (i * 43) % 420;
                    int dy = 62 + (int) ((now / 55 + i * 17) % 180);
                    rect(dx, dy, 2, 5, 0x666ad2e0);
                }
                break;
            case 9: // Reactor core: molten channels, pistons and heat vents.
                for (int i = 0; i < 4; i++) {
                    int cx = 70 + i * 105;
                    rect(cx, 100, 58, 74, 0xff241816);
                    rect(cx + 4, 104, 50, 66, 0xff3b2520);
                    fill(0xff7a2f14);
                    g.drawCircle(cx + 29, 137, 20, p);
                    fill(0xffff7a3c);
                    g.drawCircle(cx + 29, 137, 13 + (int) (Math.sin(now / 180.0 + i) * 2), p);
                    fill(0xffffd36a);
                    g.drawCircle(cx + 29, 137, 6, p);
                    for (int b = 0; b < 6; b++) {
                        double a = b * Math.PI / 3 + now / 1800.0;
                        line(cx + 29, 137, cx + 29 + (int) (Math.cos(a) * 25),
                                137 + (int) (Math.sin(a) * 25), 0xff684238);
                    }
                    rect(cx + 8, 184, 42, 5, 0xff160e0c);
                }
                for (int i = 0; i < 9; i++) {
                    int fx = 35 + (i * 59 + (int) (now / 100)) % 410;
                    int fy = 220 - (int) ((now / 65 + i * 13) % 130);
                    dot(fx, fy, 0xffff7a3c);
                    dot(fx + 1, fy + 2, 0xff7a2f14);
                }
                break;
            case 10:
                drawBoneGardenDetails(now);
                break;
            case 11:
                drawShadowTheaterDetails(now);
                break;
            case 12:
                drawIceCathedralDetails(now);
                break;
            default: // Attic: roof beams and moonlight.
                for (int i = 0; i < 3; i++) {
                    rect(60 + i * 150, 58, 8, 130, 0xff2a2a36);
                    rect(60 + i * 150, 58, 8, 3, 0xff4a4a5a);
                }
                fill(0x0c9ab0d8);
                g.drawCircle(145, 75, 26, p);
                rect(320, 62, 50, 30, 0xff14141c);
                rect(322, 64, 46, 26, 0xff2a3a4a);
                fill(0xff8a3a2a);
                g.drawCircle(345, 76, 8, p);
                fill(0xffc86a4a);
                g.drawCircle(345, 76, 5, p);
                line(345, 64, 345, 90, 0xff14141c);
                line(322, 77, 368, 77, 0xff14141c);
                drawCrateSingle(120, 170);
                drawBarrel(430, 170);
                break;
        }
    }

    private void drawBoneGardenDetails(long now) {
        for (int i = 0; i < 5; i++) {
            int tx = 55 + i * 88;
            int th = 28 + (i * 11) % 25;
            line(tx, 158, tx + 3, 158 - th, 0xffd8d0b8);
            line(tx + 3, 158 - th, tx - 12, 145 - th, 0xffd8d0b8);
            line(tx + 3, 158 - th, tx + 18, 143 - th, 0xffd8d0b8);
            for (int b = 0; b < 4; b++) {
                line(tx - 8 + b * 5, 150 - th / 2, tx - 15 + b * 6, 158 - th / 2,
                        0xffb8b098);
            }
            drawSkull(tx - 4, 151 - th);
            dot(tx + 4, 154 - th, 0xff8ad26a);
        }
        for (int i = 0; i < 12; i++) {
            int x = 30 + (i * 47 + (int) (now / 120)) % 420;
            int y = 80 + (i * 29 + (int) (now / 170)) % 130;
            dot(x, y, 0x998ad26a);
        }
        drawBonePile(210, 214);
        drawBonePile(390, 214);
    }

    private void drawShadowTheaterDetails(long now) {
        rect(35, 62, 410, 8, 0xff120c18);
        for (int i = 0; i < 8; i++) {
            int cx = 45 + i * 52;
            rect(cx, 70, 24, 62 + (i % 3) * 9, i % 2 == 0 ? 0xff2a1832 : 0xff201428);
            line(cx + 4, 72, cx + 4, 128, 0xff4e425e);
        }
        for (int i = 0; i < 3; i++) {
            int mx = 120 + i * 120;
            rect(mx, 92, 28, 34, 0xff101016);
            rect(mx + 4, 96, 20, 25, 0xffd8d0e8);
            rect(mx + 8, 103, 4, 3, 0xff08080c);
            rect(mx + 17, 103, 4, 3, 0xff08080c);
            rect(mx + 10, 115, 9, 3, 0xff5b2824);
        }
        for (int i = 0; i < 4; i++) {
            int sx = 80 + i * 100;
            line(sx, 62, sx + 35, 150, 0x221a2430);
            line(sx + 35, 62, sx, 150, 0x221a2430);
        }
        if ((now / 700) % 3 == 0) text("АПЛОД...", 205, 160, 7, 0xffb48ae0);
    }

    private void drawIceCathedralDetails(long now) {
        for (int i = 0; i < 5; i++) {
            int px = 55 + i * 88;
            rect(px, 82, 18, 92, 0xff1a2430);
            rect(px + 3, 85, 12, 86, 0xff47606e);
            line(px + 9, 85, px + 9, 171, 0xff9fe8ff);
            for (int b = 0; b < 4; b++) {
                line(px + 3, 96 + b * 17, px + 15, 91 + b * 17, 0xff6ad2ff);
            }
        }
        for (int i = 0; i < 4; i++) {
            int ox = 105 + i * 70;
            rect(ox, 72, 10, 58, 0xff232f3d);
            rect(ox + 2, 75, 6, 52, 0xff6ad2ff);
            dot(ox + 5, 72, 0xffd8f4ff);
        }
        for (int i = 0; i < 18; i++) {
            int sx = 28 + (i * 41 + (int) (now / 90)) % 425;
            int sy = 64 + (i * 31 + (int) (now / 140)) % 180;
            dot(sx, sy, 0xffd8f4ff);
        }
        fill(0x226ad2ff);
        g.drawCircle(240, 118, 34 + (int) (Math.sin(now / 400.0) * 4), p);
    }

    private void drawBoneGardenDecor(long now) {
        drawBonePile(90, 214);
        drawBonePile(350, 214);
        for (int i = 0; i < 4; i++) {
            int x = 120 + i * 75;
            line(x, 204, x + 4, 178, 0xffd8d0b8);
            line(x + 4, 178, x - 8, 166, 0xffd8d0b8);
            line(x + 4, 178, x + 17, 166, 0xffd8d0b8);
            drawSkull(x, 174);
        }
        drawCandles(250, 214);
        if ((now / 600) % 4 == 0) dot(240, 160, 0xff8ad26a);
    }

    private void drawShadowStageDecor(long now) {
        drawCabinet(55, 82);
        drawCrates(350, 190);
        for (int i = 0; i < 3; i++) {
            int x = 130 + i * 105;
            rect(x, 190, 54, 18, 0xff101016);
            rect(x + 3, 193, 48, 12, 0xff2a1832);
            for (int s = 0; s < 4; s++) dot(x + 8 + s * 11, 199, 0xffb48ae0);
        }
        if ((now / 500) % 3 == 0) {
            line(240, 70, 220, 150, 0x334a3a50);
            line(240, 70, 260, 150, 0x334a3a50);
        }
    }

    private void drawIceCathedralDecor(long now) {
        drawTank(70, 150, now);
        drawTank(330, 150, now);
        for (int i = 0; i < 4; i++) {
            int x = 130 + i * 70;
            rect(x, 202, 42, 12, 0xff1a2430);
            rect(x + 3, 205, 36, 6, 0xff47606e);
            dot(x + 20, 204, 0xffd8f4ff);
        }
        drawCandles(240, 214);
        if ((now / 700) % 3 == 0) dot(240, 170, 0xff9fe8ff);
    }

    private void drawCreepyDecals(long now) {
        switch (levelIndex) {
            case 0: // A rat scurrying across the floor.
                int rx = 30 + (int) ((now / 30) % 400);
                int ry = 200 + (int) (Math.sin(now / 200.0) * 4);
                rect(rx, ry, 6, 3, 0xff1a1612);
                dot(rx + 6, ry + 1, 0xff1a1612);
                dot(rx + 7, ry, 0xffff5a4a);
                line(rx - 3, ry + 1, rx, ry + 1, 0xff3a3028);
                break;
            case 1: // Rust streaks from the ceiling pipes.
                for (int i = 0; i < 4; i++) {
                    int sx = 60 + i * 100;
                    rect(sx, 60, 1, 10 + (i % 3) * 6, 0xff5a3a24);
                    dot(sx, 72 + (i % 3) * 6, 0xff7a4a2a);
                }
                break;
            case 2: // Whispers on the archive wall.
                if ((now / 900) % 3 == 0) text("ТИХО...", 200, 140, 6, 0xff6a6278);
                if ((now / 1300) % 4 == 0) text("ОН СЛЫШИТ", 300, 160, 6, 0xff6a6278);
                // Crawling bugs.
                for (int i = 0; i < 5; i++) {
                    int bx = 40 + (i * 83 + (int) (now / 120)) % 390;
                    int by = 90 + (i * 37) % 90;
                    dot(bx, by, 0xff14100e);
                    dot(bx + 1, by - 1, 0xff14100e);
                    dot(bx + 1, by + 1, 0xff14100e);
                }
                break;
            case 3: // Green ichor dripping from the ceiling.
                for (int i = 0; i < 3; i++) {
                    int dx = 120 + i * 110;
                    int fall = (int) ((now / 90 + i * 11) % 50);
                    rect(dx, 58, 2, 4, 0xff3a7a5a);
                    if (fall < 40) {
                        rect(dx, 62 + fall, 1, 4, 0xff6ad2a0);
                        dot(dx, 62 + fall + 4, 0xffd8ffe8);
                    }
                }
                break;
            case 4: // Heat shimmer and embers near the grate.
                for (int i = 0; i < 4; i++) {
                    int ex = 180 + (i * 11 + (int) (now / 150)) % 40;
                    dot(ex, 196 - (int) ((now / 100 + i * 7) % 20), 0xffffa04a);
                }
                break;
            case 5: // Bone dust and a whisper in the catacombs.
                for (int i = 0; i < 6; i++) {
                    int bx = 60 + (i * 71 + (int) (now / 200)) % 350;
                    int by = 100 + (i * 29) % 80;
                    dot(bx, by, 0xffc8c0a8);
                }
                if ((now / 1100) % 3 == 0) text("КОСТИ...", 200, 140, 6, 0xff8a8070);
                break;
            case 6: // A shadow swimming under the water.
                int fx = 40 + (int) ((now / 40) % 380);
                rect(fx, 176, 14, 4, 0xff1a2a30);
                dot(fx + 14, 177, 0xff1a2a30);
                line(fx - 4, 178, fx, 178, 0xff1a2a30);
                break;
            case 7: // Spores whisper and drift through the mycelium.
                for (int i = 0; i < 9; i++) {
                    int sx = 35 + (i * 61 + (int) (now / 80)) % 410;
                    int sy = 90 + (i * 23 + (int) (now / 130)) % 110;
                    dot(sx, sy, 0xffb4e88a);
                    dot(sx + 1, sy + 1, 0x554f7848);
                }
                if ((now / 1200) % 3 == 0) text("ОН ДЫШИТ...", 190, 140, 6, 0xff8ad26a);
                break;
            case 8: // Digital glitches and a watching scan line.
                if ((now / 700) % 4 == 0) text("ACCESS?", 190, 140, 7, 0xff6ad2e0);
                for (int i = 0; i < 5; i++) {
                    int gy = 82 + i * 27;
                    int gx = 40 + (int) ((now / 90 + i * 31) % 350);
                    rect(gx, gy, 24 + i * 5, 1, 0x556ad2e0);
                }
                line(30, 110 + (int) ((now / 40) % 120), 450,
                        110 + (int) ((now / 40) % 120), 0x334ad2e0);
                break;
            case 9: // Heat distortion and sparks around the reactor.
                for (int i = 0; i < 8; i++) {
                    int hx = 40 + (i * 71 + (int) (now / 120)) % 400;
                    int hy = 200 - (int) ((now / 90 + i * 11) % 100);
                    dot(hx, hy, 0xffffa04a);
                }
                if ((now / 500) % 3 == 0) text("ЖАРКО", 210, 140, 7, 0xff7a2f14);
                break;
            case 10:
                for (int i = 0; i < 7; i++) {
                    int bx = 45 + (i * 67 + (int) (now / 160)) % 390;
                    dot(bx, 110 + (i * 17) % 80, 0xffd8d0b8);
                }
                if ((now / 1100) % 3 == 0) text("Расти...", 200, 140, 6, 0xff8ad26a);
                break;
            case 11:
                for (int i = 0; i < 5; i++) {
                    int sx = 60 + (i * 83 + (int) (now / 100)) % 350;
                    rect(sx, 100 + i * 13, 18, 2, 0x333a2a48);
                }
                if ((now / 900) % 4 == 0) text("Аплод...", 205, 140, 6, 0xffb48ae0);
                break;
            case 12:
                for (int i = 0; i < 8; i++) {
                    int sx = 35 + (i * 53 + (int) (now / 100)) % 410;
                    dot(sx, 75 + (i * 29 + (int) (now / 150)) % 150, 0xffd8f4ff);
                }
                break;
            default: // Fresh scratches on the attic walls.
                for (int i = 0; i < 4; i++) {
                    line(360 + i * 4, 110, 354 + i * 4, 126, 0xff5a2420);
                    line(100 + i * 4, 110, 94 + i * 4, 126, 0xff5a2420);
                }
                break;
        }
    }

    private void drawFlare(long now) {
        if (now >= flareUntil) return;
        int fx = (int) flareX, fy = (int) flareY;
        int f = (int) ((now / 80) % 3);
        rect(fx - 2, fy - 6 - f, 4, 8 + f, 0xffff5a2f);
        dot(fx, fy - 8 - f, 0xffffe0a0);
        dot(fx + 3, fy - 12 - (int) ((now / 100) % 6), 0xff8a8a8a);
    }

    private void drawHurtFlash(long now) {
        if (now >= hurtFlash) return;
        rect(18, 58, 462, 5, 0x66ff2020);
        rect(18, 248, 462, 5, 0x66ff2020);
        rect(18, 58, 5, 195, 0x66ff2020);
        rect(475, 58, 5, 195, 0x66ff2020);
    }

    // ------------------------------------------------------------------
    // Scene rendering
    // ------------------------------------------------------------------

    private void drawLightGlow(long now) {
        // Warm torch glow painted over the darkness.
        for (int i = 0; i < 2; i++) {
            int tx = i == 0 ? 70 : 410;
            int flick = (int) (Math.sin(now / 90.0 + i * 2) * 3);
            fill(0x14ff7a2f);
            g.drawCircle(tx, 74, 26 + flick, p);
            fill(0x1affb45a);
            g.drawCircle(tx, 74, 14 + flick, p);
        }
        if (lamp && battery > 0 && !hiding) {
            fill(0x0dffe9a0);
            g.drawCircle(px, py, 34, p);
            for (int i = 0; i < 6; i++) {
                int mx = (int) px + (i * 13) % 50 - 25;
                int my = (int) py + (i * 7) % 40 - 20 + (int) (Math.sin(now / 300.0 + i) * 3);
                dot(mx, my, 0x66fff0c0);
            }
        }
        if (hasItem && puzzleSolved) {
            fill(0x22ffffff);
            g.drawCircle(256, 82, 24 + (int) (Math.sin(now / 200.0) * 3), p);
            fill((0x18 << 24) | (level.accent & 0x00ffffff));
            g.drawCircle(256, 82, 34, p);
        }
        if (now < flareUntil) {
            fill(0x22ff5a2f);
            g.drawCircle((int) flareX, (int) flareY, 30, p);
        }
    }

    private void drawGrimeAndDecals(long now) {
        // Wall cracks.
        int[][] cracks = {{150, 70}, {340, 90}, {230, 150}, {60, 120}, {420, 100}};
        for (int i = 0; i < cracks.length; i++) {
            int cx = cracks[i][0], cy = cracks[i][1];
            line(cx, cy, cx + 4, cy + 6, 0xff14100e);
            line(cx + 4, cy + 6, cx + 2, cy + 12, 0xff14100e);
            line(cx + 4, cy + 6, cx + 9, cy + 9, 0xff14100e);
        }
        // Old blood smears.
        int[][] blood = {{180, 200}, {320, 160}, {90, 140}};
        for (int i = 0; i < blood.length; i++) {
            int bx = blood[i][0], by = blood[i][1];
            rect(bx, by, 9, 2, 0xff4a1f1c);
            rect(bx + 3, by + 2, 5, 2, 0xff4a1f1c);
            dot(bx + 10, by + 1, 0xff5a2420);
        }
        // Skulls on the floor.
        int[][] skulls = {{150, 180}, {350, 170}, {260, 120}};
        for (int i = 0; i < skulls.length; i++) drawSkull(skulls[i][0], skulls[i][1]);
        // Hanging chains with hooks.
        for (int i = 0; i < 3; i++) {
            int cx = 170 + i * 70;
            int sway = (int) (Math.sin(now / 300.0 + i) * 2);
            line(cx, 58, cx + sway, 74, 0xff4a5148);
            line(cx + sway, 74, cx + sway, 82, 0xff4a5148);
            rect(cx + sway - 2, 82, 5, 3, 0xff6a7160);
            dot(cx + sway, 85, 0xff8a9078);
        }
        // Blood dripping from the ceiling.
        for (int i = 0; i < 2; i++) {
            int dx = 200 + i * 90;
            int fall = (int) ((now / 60 + i * 13) % 40);
            rect(dx, 58, 2, 3, 0xff5a2420);
            if (fall < 30) rect(dx, 62 + fall, 1, 3, 0xff6a2a24);
        }
        // Scratch marks and a desperate wall message.
        for (int i = 0; i < 3; i++) line(390 + i * 3, 150, 386 + i * 3, 162, 0xff3a1f1c);
        text("ПОМОГИ", 146, 100, 6, 0xff5a2420);
        // Moss in damp biomes.
        if (level.particleKind == 2 || level.particleKind == 6 || level.particleKind == 7) {
            for (int i = 0; i < 20; i++) {
                int mx = 24 + (i * 71) % 430;
                int my = 64 + (i * 37) % 120;
                dot(mx, my, 0xff3a5a3a);
                dot(mx + 1, my + 1, 0xff2a4a2a);
            }
        }
        // Cobwebs in the corners.
        for (int i = 0; i < 4; i++) {
            int cx = (i % 2 == 0) ? 20 : 460;
            int cy = (i < 2) ? 60 : 250;
            int sx = (i % 2 == 0) ? 1 : -1;
            int sy = (i < 2) ? 1 : -1;
            for (int r = 4; r <= 16; r += 4) {
                line(cx, cy, cx + sx * r, cy + sy * (r / 2), 0x66a0a098);
                line(cx, cy, cx + sx * (r / 2), cy + sy * r, 0x66a0a098);
            }
            line(cx + sx * 16, cy, cx, cy + sy * 16, 0x66a0a098);
        }
    }

    private void drawSkull(int x, int y) {
        rect(x, y, 7, 5, 0xffc8c0a8);
        rect(x + 1, y + 5, 5, 2, 0xffb8b098);
        dot(x + 1, y + 2, 0xff1a1612);
        dot(x + 5, y + 2, 0xff1a1612);
        dot(x + 3, y + 5, 0xff1a1612);
    }

    private void drawWallDetails(long now) {
        rect(176, 66, 34, 24, 0xff1a1512);
        rect(178, 68, 30, 20, 0xffb1a98b);
        for (int i = 0; i < 4; i++) rect(181, 72 + i * 4, 20 - i * 3, 1, 0xff4b5145);
        dot(204, 70, 0xff9a3931);
        for (int i = 0; i < 6; i++) {
            rect(196 + i * 4, 56, 2, 4, (i % 2 == 0) ? level.accent : 0xff252a24);
        }
        rect(452, 70, 3, 60, level.wallColor(0));
        rect(450, 96, 7, 4, level.wallColor(2));
        fill(level.wallColor(1));
        g.drawCircle(453, 98, 5, p);
        rect(36, 100, 22, 28, 0xff201a16);
        rect(38, 102, 18, 24, 0xff8a7a5a);
        rect(40, 106, 14, 2, 0xff3a2f24);
        rect(40, 111, 10, 1, 0xff5a4a34);
        rect(40, 115, 12, 1, 0xff5a4a34);
        if ((now / 700) % 3 == 0) dot(52, 104, 0xffc8b88a);
        rect(140, 220, 20, 3, 0xff3a1512);
        rect(146, 218, 8, 2, 0xff4a1f1c);
        line(142, 219, 156, 219, 0xff6a3a30);
        rect(330, 100, 16, 3, 0xff3a1512);
        line(332, 101, 344, 101, 0xff6a3a30);
        // Bloody handprints.
        int[][] hands = {{160, 84}, {370, 110}};
        for (int i = 0; i < hands.length; i++) {
            int hx = hands[i][0], hy = hands[i][1];
            rect(hx, hy, 5, 6, 0xff4a1f1c);
            for (int f = 0; f < 4; f++) rect(hx + f * 2, hy - 3, 1, 3, 0xff4a1f1c);
        }
        // Graffiti and a blood trail towards the exit.
        text("БЕГИ", 300, 100, 7, 0xff5a2420);
        text("ОН ТУТ", 60, 170, 6, 0xff4a1f1c);
        text("НЕ ВЕРЬ", 200, 140, 6, 0xff4a1f1c);
        text("007", 420, 140, 6, 0xff5a2420);
        for (int i = 0; i < 6; i++) {
            dot(250 + (i % 2) * 3, 180 - i * 12, 0xff4a1f1c);
        }
        // Peeling paint patches.
        rect(140, 80, 8, 3, level.accent);
        rect(142, 83, 4, 2, 0xff272f29);
        rect(330, 120, 7, 3, level.wallColor(3));
        rect(332, 123, 3, 2, 0xff242c27);
    }

    private void drawBigSkull(int x, int y) {
        rect(x + 4, y, 20, 4, 0xffc8c0a8);
        rect(x, y + 4, 28, 14, 0xffc8c0a8);
        rect(x + 4, y + 18, 20, 6, 0xffb8b098);
        rect(x + 5, y + 8, 7, 6, 0xff1a1612);
        rect(x + 16, y + 8, 7, 6, 0xff1a1612);
        dot(x + 7, y + 10, 0xffff5a4a);
        dot(x + 18, y + 10, 0xffff5a4a);
        rect(x + 12, y + 15, 4, 3, 0xff1a1612);
        for (int i = 0; i < 4; i++) rect(x + 6 + i * 5, y + 19, 2, 4, 0xff1a1612);
    }

    private void drawCeilingStains(long now) {
        for (int i = 0; i < 6; i++) {
            int sx = 40 + i * 74;
            int sw = 18 + (i * 11) % 20;
            rect(sx, 44, sw, 3, 0x22000000);
            rect(sx + 3, 47, sw - 6, 2, 0x1a000000);
            dot(sx + sw / 2, 49, 0x14000000);
        }
        switch (levelIndex) {
            case 0:
                for (int i = 0; i < 4; i++) {
                    int dx = 60 + i * 110;
                    rect(dx, 50, 2, 8 + (i % 3) * 4, 0x33241a12);
                    if ((now / 400 + i) % 4 == 0) dot(dx, 58 + (i % 3) * 4, 0xff6a5a3a);
                }
                break;
            case 1:
                for (int i = 0; i < 5; i++) {
                    int rx = 50 + i * 88;
                    line(rx, 46, rx + 2, 60, 0xff6a3a1a);
                    line(rx + 2, 60, rx + 1, 62, 0xff8a4a1a);
                    dot(rx + 1, 62, 0xff8a4a1a);
                }
                break;
            case 2:
                for (int i = 0; i < 7; i++) {
                    int mx = 36 + i * 62;
                    dot(mx, 46 + (i % 3) * 3, 0x22343a2a);
                    dot(mx + 2, 48 + (i % 3) * 3, 0x1a2a1a1a);
                    dot(mx + 1, 50 + (i % 2) * 2, 0x141a141a);
                }
                break;
            case 3:
                for (int i = 0; i < 4; i++) {
                    int cx = 70 + i * 100;
                    line(cx, 44, cx + 6, 52, 0xff2a4a2a);
                    line(cx + 6, 52, cx + 3, 60, 0xff2a4a2a);
                    if ((now / 500 + i) % 3 == 0) dot(cx + 3, 60, level.accent);
                }
                break;
            case 4:
                for (int i = 0; i < 5; i++) {
                    int hx = 46 + i * 92;
                    rect(hx, 46, 10, 2, 0x1a0f08);
                    if ((now / 300 + i) % 5 == 0) dot(hx + 5, 48, 0xff7a2f14);
                }
                break;
            case 5:
                for (int i = 0; i < 6; i++) {
                    int rx = 40 + i * 76;
                    line(rx, 42, rx + 3, 56, 0xff1c1a12);
                    line(rx + 3, 56, rx + 1, 62, 0xff1c1a12);
                    dot(rx + 1, 62, 0xff2a2418);
                }
                break;
            case 6:
                for (int i = 0; i < 5; i++) {
                    int wx = 50 + i * 90;
                    rect(wx, 56, 24, 2, 0x22343a44);
                    if ((now / 600 + i) % 3 == 0) line(wx + 4, 58, wx + 20, 58, 0x334a5a6a);
                }
                break;
            case 7:
                for (int i = 0; i < 7; i++) {
                    int rx = 35 + i * 65;
                    line(rx, 42, rx + 8, 58, 0xff385444);
                    line(rx + 8, 58, rx + 3, 64, 0xff54734f);
                    dot(rx + 3, 64, 0xff8ad26a);
                }
                break;
            case 8:
                for (int i = 0; i < 7; i++) {
                    int cx = 40 + i * 62;
                    line(cx, 44, cx + 20, 52, 0xff1b2a34);
                    line(cx + 20, 52, cx + 20, 62, 0xff405a70);
                    dot(cx + 20, 62, 0xff6ad2e0);
                }
                break;
            case 9:
                for (int i = 0; i < 6; i++) {
                    int hx = 45 + i * 72;
                    line(hx, 44, hx + 12, 54, 0xff7a2f14);
                    line(hx + 12, 54, hx + 5, 62, 0xffff7a3c);
                    if ((now / 300 + i) % 4 == 0) dot(hx + 5, 62, 0xffffd36a);
                }
                break;
            case 10:
                for (int i = 0; i < 6; i++) {
                    int rx = 45 + i * 72;
                    line(rx, 43, rx + 8, 59, 0xffd8d0b8);
                    dot(rx + 8, 59, 0xff8ad26a);
                }
                break;
            case 11:
                for (int i = 0; i < 6; i++) {
                    int cx = 40 + i * 72;
                    rect(cx, 44, 34, 5, 0xff2a1832);
                    line(cx + 4, 49, cx + 4, 62, 0xff4e425e);
                }
                break;
            case 12:
                for (int i = 0; i < 6; i++) {
                    int ix = 45 + i * 72;
                    line(ix, 43, ix + 12, 58, 0xff6ad2ff);
                    line(ix + 12, 58, ix + 5, 63, 0xffd8f4ff);
                }
                break;
            default:
                for (int i = 0; i < 5; i++) {
                    int tx = 44 + i * 94;
                    line(tx, 44, tx + 8, 50, 0xff3a3a34);
                    line(tx + 8, 50, tx + 4, 58, 0xff3a3a34);
                    line(tx + 4, 58, tx + 10, 62, 0xff3a3a34);
                }
                if ((now / 900) % 4 == 0) {
                    dot(250, 46, 0xffd8e0ff);
                    dot(252, 48, 0x88d8e0ff);
                }
                break;
        }
    }

    private void drawTrails(long now) {
        int drag = 0xff3a1414;
        int dragDark = 0x661a0a0a;
        for (int i = 0; i < 16; i++) {
            int tx = 70 + i * 22;
            int ty = 236 - (i % 4) * 6;
            rect(tx, ty, 5, 2, dragDark);
            if (i % 3 == 0) rect(tx + 1, ty - 1, 2, 1, drag);
        }
        int[][] prints = {{96, 74}, {388, 70}, {120, 206}, {360, 214}};
        for (int i = 0; i < prints.length; i++) {
            int px = prints[i][0], py = prints[i][1];
            rect(px, py, 4, 5, dragDark);
            for (int f = 0; f < 4; f++) dot(px + f, py - 2 - (f % 2), dragDark);
            dot(px - 1, py + 2, dragDark);
        }
        for (int i = 0; i < 4; i++) {
            int tx = 276 + i * 7;
            line(tx, 96, tx, 104, 0xff2a2418);
        }
        line(274, 100, 304, 100, 0xff2a2418);
        for (int i = 0; i < 3; i++) {
            line(280 + i * 9, 110, 284 + i * 9, 116, 0x221a140e);
        }
        if (levelIndex == 5 || levelIndex == levels.length - 1) {
            for (int i = 0; i < 10; i++) {
                int bx = 90 + i * 30;
                int by = 224 - (i % 3) * 9;
                line(bx, by, bx + 4, by + 2, 0xffc8c0a8);
                dot(bx + 4, by + 2, 0xfff0e8d0);
            }
        }
        if ((now / 800) % 6 == 0) {
            dot(150, 232, drag);
            dot(151, 232, dragDark);
        }
    }

    private void drawFog(long now) {
        for (int i = 0; i < 3; i++) {
            int y = 100 + i * 45;
            int off = (int) (Math.sin(now / 1200.0 + i * 2) * 30);
            int alpha = 8 + i * 4;
            rect(18 + off, y, 444, 10, (alpha << 24) | 0x8a9a90);
            rect(18 - off, y + 12, 444, 6, ((alpha / 2) << 24) | 0x8a9a90);
        }
    }

    private void drawCRT(long now) {
        // Subtle scanlines and corner vignette for a retro monitor feel.
        for (int y = 0; y < VH; y += 4) {
            rect(0, y, VW, 1, 0x06000000);
        }
        for (int i = 0; i < 4; i++) {
            int a = 0x18 + i * 0x10;
            rect(i * 2, i * 2, VW - i * 4, 2, a << 24);
            rect(i * 2, VH - i * 2 - 2, VW - i * 4, 2, a << 24);
            rect(i * 2, i * 2, 2, VH - i * 4, a << 24);
            rect(VW - i * 2 - 2, i * 2, 2, VH - i * 4, a << 24);
        }
    }

    private void drawLightning(long now) {
        if (lightningAt == 0 || now - lightningAt > 400) return;
        int a = (int) ((1 - (now - lightningAt) / 400.0) * 0x50);
        rect(0, 0, VW, VH, a << 24);
        int bx = 60 + (int) ((lightningAt / 1000) % 5) * 80;
        line(bx, 0, bx + 10, 40, 0xccfff0c0);
        line(bx + 10, 40, bx - 5, 70, 0xccfff0c0);
        line(bx - 5, 70, bx + 8, 110, 0xccfff0c0);
        line(bx + 8, 110, bx - 2, 150, 0xccfff0c0);
    }

    private void drawBreakables(long now) {
        if (breakables == null) return;
        float[][] items = breakables.items();
        for (int i = 0; i < items.length; i++) {
            float[] item = items[i];
            if (item == null) continue;
            int x = Math.round(item[0]);
            int y = Math.round(item[1]);
            if (item[2] >= 0.5f) {
                rect(x - 10, y + 5, 20, 3, 0xff241a14);
                line(x - 9, y + 3, x + 7, y + 8, 0xff6a4a32);
                line(x - 5, y + 8, x + 10, y + 1, 0xff4a3428);
                dot(x + 4, y + 6, 0xff8c1f28);
                continue;
            }
            int pulse = (int) (Math.sin(now / 240.0 + i) * 1);
            box(x - 10, y - 10 + pulse, 20, 20, 0xff3a2a20, 0xff8a6a42);
            line(x - 8, y - 8 + pulse, x + 8, y + 8 + pulse, 0xffa47a48);
            line(x + 8, y - 8 + pulse, x - 8, y + 8 + pulse, 0xffa47a48);
            dot(x + 5, y - 5 + pulse, 0xffd2ad55);
        }
    }

    private void drawScene(long now) {
        g.drawColor(0xff101613);
        drawFloor(now);
        drawBiomeFloorArt(now);
        drawWalls(now);
        drawDecor();
        drawClutter(now);
        drawProps(now);
        drawBreakables(now);
        drawGrimeAndDecals(now);
        drawWallDetails(now);
        drawBiomeWallArt(now);
        drawBiomeDetails(now);
        drawFleshBiomeLayer(now);
        drawCreepyDecals(now);
        drawCeilingStains(now);
        drawTrails(now);
        drawFlare(now);
        drawPickupBurst(now);
        drawFog(now);
        drawParticles(now);
        drawMeatPatches(now);
        drawSanityPickups(now);
        drawMonsterBloodTrails(now);
        drawMonsters(now);
        drawBanana();
        drawWaterFx(now);
        drawAmbientFx(now);
        drawDarkness(now);
        drawOrganicBiomeOverlay(now);
        drawFleshBiomeGlow(now);
        drawBiomeHorrorFx(now);
        drawHorrorArtLayers(now);
        drawHorrorScare(now);
        drawSanityEffects(now);
        drawFeedingAtmosphere(now);
        drawWallVisibilityOverlay(now);
        drawLightGlow(now);
        drawObjectiveArrow(now);
        drawHurtFlash(now);
        drawDangerVignette(now);
        drawHUD(now);
        if (cameraMode) drawCameraOverlay(now);
        if (bag) drawInventory();
        if (puzzle != null && puzzle.active && state == ST_PLAY) drawPuzzlePanel(now);
        drawOverlays(now);
        drawCRT(now);
        drawLightning(now);
    }

    private void drawFloor(long now) {
        for (int y = 62; y < 254; y += 12) {
            for (int x = 20; x < 462; x += 12) {
                int tx = x / 12, ty = y / 12;
                rect(x, y, 11, 11, level.floorColor(tx, ty));
                rect(x + 1, y + 1, 2, 1, level.wallColor(3));
                rect(x, y + 10, 11, 1, 0x33000000);
                rect(x + 10, y, 1, 11, 0x22000000);
                if ((tx * 7 + ty * 13) % 11 == 0) {
                    line(x + 2, y + 2, x + 6, y + 6, 0xff14100e);
                    line(x + 6, y + 6, x + 4, y + 9, 0xff14100e);
                    line(x + 6, y + 6, x + 9, y + 8, 0xff14100e);
                }
                if ((tx + ty) % 7 == 0) rect(x + 2, y + 2, 7, 1, level.wallColor(1));
                if (((tx + ty) % 5) == 0) {
                    dot(x + 8, y + 3, level.wallColor(2));
                    dot(x + 7, y + 4, level.wallColor(2));
                }
                if ((x * 3 + y * 7) % 19 == 0) rect(x + 4, y + 8, 2, 1, level.wallColor(1));
            }
        }
        for (int i = 0; i < 85; i++) {
            int x = (i * 73 + 19) % 455, y = 65 + (i * 47) % 185;
            rect(x, y, 1 + (i % 3), 1, i % 2 == 0 ? level.wallColor(2) : level.wallColor(3));
        }
        for (int i = 0; i < 14; i++) {
            int x = 30 + i * 29, y = 90 + (i * 37) % 135;
            line(x, y, x + 3, y + 2, level.wallColor(2));
            line(x + 3, y + 2, x + 5, y + 1, level.wallColor(2));
        }
        // Puddles / stains tinted by the biome accent.
        for (int i = 0; i < 5; i++) {
            int x = 40 + i * 87, y = 235 - (i % 3) * 31;
            rect(x, y, 17, 3, level.wallColor(2));
            rect(x + 3, y - 1, 10, 1, level.wallColor(1));
            rect(x + 5, y, 3, 1, level.accent);
            if ((now / 300 + i) % 3 == 0) line(x + 4, y - 1, x + 12, y - 1, 0xff9ab0a8);
        }
        // Floor drains.
        rect(200, 210, 30, 6, 0xff14100e);
        for (int i = 0; i < 6; i++) rect(202 + i * 5, 211, 2, 4, 0xff3a443d);
        rect(380, 210, 30, 6, 0xff14100e);
        for (int i = 0; i < 6; i++) rect(382 + i * 5, 211, 2, 4, 0xff3a443d);
        for (int i = 0; i < 22; i++) {
            int dx = 26 + (i * 97) % 440;
            int dy = 70 + (i * 53) % 176;
            switch (i % 4) {
                case 0:
                    rect(dx, dy, 4, 3, 0xffb8b098);
                    line(dx, dy + 1, dx + 3, dy + 1, 0xff8a8266);
                    break;
                case 1:
                    line(dx, dy, dx + 3, dy + 1, 0xff6a6250);
                    dot(dx + 3, dy + 1, 0xff8a8266);
                    break;
                case 2:
                    rect(dx, dy, 2, 2, 0x223a4a4a);
                    dot(dx + 1, dy, 0x335a6a6a);
                    break;
                default:
                    rect(dx, dy, 3, 1, level.wallColor(2));
                    dot(dx + 1, dy + 1, level.wallColor(1));
                    break;
            }
        }
        if (levelIndex == 2 || levelIndex == 3) {
            for (int i = 0; i < 8; i++) {
                int px = 34 + i * 55;
                int py = 96 + (i * 41) % 130;
                rect(px, py, 5, 4, 0xffc8c0a8);
                line(px + 1, py + 1, px + 3, py + 1, 0xff6a6250);
                line(px + 1, py + 2, px + 4, py + 2, 0xff6a6250);
            }
        }
        if (levelIndex == 5 || levelIndex == levels.length - 1) {
            for (int i = 0; i < 6; i++) {
                int bx = 44 + i * 72;
                int by = 100 + (i * 37) % 120;
                line(bx, by, bx + 6, by + 2, 0xffc8c0a8);
                dot(bx, by, 0xfff0e8d0);
                dot(bx + 6, by + 2, 0xfff0e8d0);
            }
        }
    }

    private void drawWallSegment(int x, int y, int w, int h) {
        rect(x, y, w, h, level.wallColor(0));
        rect(x, y, w, 2, level.wallColor(3));
        rect(x, y, 2, h, level.wallColor(1));
        rect(x, y + h - 2, w, 2, 0x33000000);
        rect(x + w - 2, y, 2, h, 0x22000000);
        for (int by = y + 6; by < y + h - 4; by += 8) {
            rect(x + 2, by, w - 4, 1, level.wallColor(2));
        }
        for (int bx = x + 10; bx < x + w - 4; bx += 16) {
            rect(bx, y + 2, 1, h - 4, level.wallColor(2));
        }
        for (int i = 0; i < 3; i++) {
            int gx = x + 4 + (i * 37 + x * 3) % Math.max(1, w - 10);
            int gy = y + 4 + (i * 13 + y) % Math.max(1, h - 10);
            rect(gx, gy, 3 + i, 2, 0x18000000);
        }
        if (w > 30 && h > 24) {
            int px = x + 6 + (x * 7) % (w - 16);
            int py = y + 5 + (y * 5) % (h - 14);
            rect(px, py, 5, 4, level.wallColor(2));
            rect(px + 1, py + 1, 3, 2, level.wallColor(0));
            line(px + 5, py + 4, px + 8, py + 8, 0x18000000);
        }
        if (w > 40) {
            int sx = x + 8 + (x * 11) % (w - 20);
            line(sx, y + 6, sx + 3, y + 12, 0x22000000);
            line(sx + 3, y + 12, sx + 1, y + 18, 0x22000000);
        }
    }

    private void drawWalls(long now) {
        rect(0, 0, 480, 58, level.wallColor(2));
        rect(0, 58, 18, 212, level.wallColor(2));
        rect(462, 58, 18, 212, level.wallColor(2));
        rect(0, 254, 480, 16, level.wallColor(2));
        for (int x = 0; x < 480; x += 16) {
            rect(x, 5, 15, 3, level.wallColor(0));
            rect(x + 2, 50, 12, 2, level.wallColor(3));
        }
        for (int y = 64; y < 252; y += 18) {
            rect(4, y, 10, 1, level.wallColor(1));
            rect(466, y, 10, 1, level.wallColor(1));
        }
        // Inner wall segments (same geometry in every biome).
        drawWallSegment(126, 58, 7, 70);
        drawWallSegment(126, 124, 91, 7);
        drawWallSegment(316, 58, 7, 78);
        drawWallSegment(316, 132, 91, 7);
        drawWallSegment(217, 190, 7, 64);
        drawWallSegment(217, 190, 83, 7);
        drawWallSegment(400, 170, 7, 84);
        // Chipped plaster.
        rect(134, 63, 3, 8, level.wallColor(1));
        rect(134, 83, 2, 5, level.wallColor(2));
        rect(323, 65, 3, 10, level.wallColor(1));
        rect(224, 197, 3, 8, level.wallColor(1));
        drawDoor(now);
        // Pipes along the walls.
        rect(25, 65, 4, 150, level.wallColor(0));
        rect(26, 65, 2, 150, level.wallColor(3));
        rect(29, 88, 15, 3, level.wallColor(2));
        rect(430, 65, 4, 90, level.wallColor(0));
        rect(420, 150, 14, 3, level.wallColor(2));
        for (int i = 0; i < 9; i++) {
            dot(23 + i * 50, 55, level.accent);
            dot(23 + i * 50, 257, level.accent);
        }
        // Brick pattern on the top wall.
        for (int row = 0; row < 5; row++) {
            int by = 8 + row * 9;
            for (int bx = -12; bx < 480; bx += 24) {
                int ox = (row % 2) * 12;
                rect(bx + ox, by, 22, 7, level.wallColor((row + bx / 24) & 3));
                rect(bx + ox, by, 22, 1, level.wallColor(3));
            }
        }
        // Baseboard along the floor and wall torches.
        rect(18, 250, 444, 4, level.wallColor(1));
        rect(18, 250, 444, 1, level.accent);
        drawTorch(70, 70, now);
        drawTorch(410, 70, now);
        // Ceiling pipes with clamps (left and right of the door).
        rect(30, 56, 170, 3, level.wallColor(0));
        rect(30, 56, 170, 1, level.wallColor(3));
        rect(310, 56, 140, 3, level.wallColor(0));
        rect(310, 56, 140, 1, level.wallColor(3));
        for (int x = 60; x < 190; x += 60) {
            rect(x, 54, 5, 7, level.wallColor(1));
            dot(x + 2, 57, level.accent);
        }
        for (int x = 330; x < 440; x += 60) {
            rect(x, 54, 5, 7, level.wallColor(1));
            dot(x + 2, 57, level.accent);
        }
    }

    private void drawTorch(int x, int y, long now) {
        rect(x - 2, y, 4, 12, level.wallColor(2));
        rect(x - 4, y - 4, 8, 5, 0xff2a211a);
        int f = (int) ((now / 90) % 3);
        rect(x - 3, y - 10 - f, 6, 7 + f, 0xffff7a2f);
        rect(x - 2, y - 12 - f, 4, 6, level.accent);
        dot(x - 1, y - 14 - f, 0xfffff0c0);
        if ((now / 300) % 2 == 0) dot(x + 5, y - 8, level.accent);
        dot(x + 2, y - 16 - (int) ((now / 120) % 5), 0x448a8a8a);
        dot(x - 2, y - 20 - (int) ((now / 150) % 6), 0x338a8a8a);
    }

    private void drawDoor(long now) {
        boolean open = hasItem && puzzleSolved;
        // Stone arch around the doorway.
        rect(214, 40, 8, 34, level.wallColor(1));
        rect(290, 40, 8, 34, level.wallColor(1));
        rect(214, 36, 84, 6, level.wallColor(3));
        rect(222, 42, 4, 28, level.accent);
        rect(286, 42, 4, 28, level.accent);
        rect(226, 58, 60, 5, level.wallColor(3));
        rect(229, 62, 54, 3, 0xff242b27);
        if (open) {
            // Swirling portal: pulsing rings and orbiting sparks.
            for (int i = 3; i >= 0; i--) {
                int r = 20 - i * 4 + (int) (Math.sin(now / 180.0 + i) * 2);
                fill(((0x40 + i * 0x20) << 24) | (level.accent & 0x00ffffff));
                g.drawCircle(256, 82, r, p);
            }
            fill(level.accent);
            g.drawCircle(256, 82, 7, p);
            for (int i = 0; i < 6; i++) {
                double a = now / 300.0 + i * Math.PI / 3;
                dot(256 + (int) (Math.cos(a) * 22), 82 + (int) (Math.sin(a) * 14), 0xffffffff);
            }
            for (int i = 0; i < 4; i++) {
                int py2 = 100 - (int) ((now / 60 + i * 11) % 40);
                dot(246 + i * 7, py2, level.accent);
            }
            textShadow("ПОРТАЛ", 236, 50, 8, 0xffd8ffe8);
        } else {
            rect(230, 65, 52, 3, 0xff713d35);
            for (int x = 230; x < 282; x += 8) {
                rect(x, 66, 4, 2, level.accent);
            }
            text("ЗАКРЫТО", 234, 50, 7, 0xffe0c9a0);
        }
    }

    /** Biome-specific decorative props. */
    private void drawDecor() {
        switch (level.propKind) {
            case 0:
                drawDesk(55, 88);
                drawCabinet(345, 75);
                drawGeneratorDecor(48, 194);
                drawMattress(250, 202);
                drawBoxes(406, 218);
                break;
            case 1:
                drawBoiler(40, 90);
                drawPipeRun(120, 70, 360, 70);
                drawValveWheel(410, 200);
                drawCoalPile(120, 220);
                drawToolRack(230, 196);
                break;
            case 2:
                drawShelfRow(30, 80);
                drawShelfRow(30, 120);
                drawShelfRow(330, 80);
                drawCardCatalog(180, 182);
                drawBoxes(414, 218);
                break;
            case 3:
                drawTank(70, 150, now0());
                drawTank(140, 150, now0());
                drawTank(330, 150, now0());
                drawSpecimenJars(220, 200);
                drawBoxes(406, 218);
                break;
            case 4:
                drawFurnace(40, 90);
                drawCrates(340, 190);
                drawPipeRun(120, 70, 360, 70);
                drawCoalPile(140, 220);
                drawToolRack(240, 200);
                break;
            case 5:
                drawGeneratorDecor(60, 180);
                drawCrates(330, 190);
                drawPipeRun(120, 70, 360, 70);
                drawBonePile(150, 222);
                drawCandles(230, 206);
                break;
            case 6:
                drawSarcophagus(60, 150);
                drawSarcophagus(320, 150);
                drawBonePile(200, 170);
                drawBonePile(380, 110);
                drawCandles(200, 220);
                drawDebris(130, 222);
                break;
            case 7:
                drawShelfRow(30, 80);
                drawSpecimenJars(220, 200);
                drawMattress(250, 202);
                drawCandles(390, 210);
                drawMushroomCluster(105, 184, now0());
                drawMushroomCluster(385, 184, now0());
                drawFungalLamp(180, 72, now0());
                break;
            case 8:
                drawGeneratorDecor(48, 194);
                drawCabinet(345, 75);
                drawCrates(340, 190);
                drawToolRack(220, 196);
                drawServerRack(105, 82, now0());
                drawServerRack(250, 82, now0());
                drawServerCable(150, 176, 310, 214, now0());
                break;
            case 9:
                drawFurnace(40, 90);
                drawCoalPile(140, 220);
                drawToolRack(240, 200);
                drawCrates(340, 190);
                drawReactor(175, 102, now0());
                drawLavaCrack(70, 218);
                drawLavaCrack(300, 224);
                break;
            case 10:
                drawBoneGardenDecor(now0());
                break;
            case 11:
                drawShadowStageDecor(now0());
                break;
            case 12:
                drawIceCathedralDecor(now0());
                break;
            default:
                drawMattress(60, 218);
                drawBoxes(360, 200);
                drawCandles(240, 206);
                drawDebris(230, 224);
                break;
        }
    }

    private void drawMattress(int x, int y) {
        rect(x - 2, y + 14, 54, 3, 0x44000000);
        rect(x, y, 50, 14, 0xff2a2620);
        rect(x + 2, y + 2, 46, 10, 0xff4a4438);
        rect(x + 2, y + 2, 46, 2, 0xff5a5244);
        for (int i = 0; i < 4; i++) line(x + 6 + i * 11, y + 4, x + 6 + i * 11, y + 11, 0xff3a342a);
        rect(x + 20, y + 5, 12, 5, 0xff6a1f1f);
        dot(x + 24, y + 7, 0xff8a2f2f);
        line(x + 4, y + 12, x + 12, y + 13, 0xff1c1a16);
        line(x + 34, y + 3, x + 44, y + 4, 0xff1c1a16);
        dot(x + 8, y + 6, 0xff2a2418);
        dot(x + 40, y + 9, 0xff2a2418);
    }

    private void drawBoxes(int x, int y) {
        rect(x - 2, y + 16, 30, 3, 0x44000000);
        rect(x, y + 4, 14, 12, level.wallColor(0));
        rect(x + 1, y + 5, 12, 10, level.wallColor(1));
        line(x + 1, y + 5, x + 13, y + 15, level.wallColor(2));
        rect(x + 16, y, 14, 16, level.wallColor(0));
        rect(x + 17, y + 1, 12, 14, level.wallColor(1));
        rect(x + 16, y + 7, 14, 2, level.wallColor(2));
        dot(x + 19, y + 3, 0xff0e0c0a);
        dot(x + 27, y + 13, 0xff0e0c0a);
        rect(x + 19, y + 9, 6, 3, 0xffd8cfb0);
        line(x + 2, y + 8, x + 8, y + 8, 0xff6a6250);
    }

    private void drawCoalPile(int x, int y) {
        rect(x - 2, y + 8, 34, 3, 0x44000000);
        for (int i = 0; i < 9; i++) {
            int cx = x + (i * 7) % 28;
            int cy = y + 6 - (i % 3) * 2;
            rect(cx, cy, 4, 3, 0xff14161a);
            dot(cx + 1, cy, 0xff2a2e34);
        }
        rect(x + 2, y + 6, 26, 3, 0xff101216);
        dot(x + 6, y + 4, 0xff3a3e44);
        dot(x + 18, y + 3, 0xff3a3e44);
        if ((now0() / 700) % 4 == 0) dot(x + 12, y + 2, 0xff7a2f14);
        line(x + 24, y + 2, x + 32, y - 4, 0xff4a3a2a);
        rect(x + 30, y - 7, 5, 4, 0xff2a2e34);
    }

    private void drawToolRack(int x, int y) {
        rect(x - 2, y + 22, 46, 3, 0x44000000);
        rect(x, y, 42, 4, level.wallColor(0));
        rect(x, y, 42, 1, level.wallColor(3));
        rect(x + 2, y + 4, 3, 18, level.wallColor(1));
        rect(x + 37, y + 4, 3, 18, level.wallColor(1));
        line(x + 8, y + 4, x + 8, y + 14, 0xff6a6250);
        rect(x + 5, y + 14, 7, 4, 0xff4a4a44);
        line(x + 18, y + 4, x + 18, y + 16, 0xff6a4a2a);
        rect(x + 15, y + 16, 7, 3, 0xff3a3a34);
        line(x + 28, y + 4, x + 28, y + 12, 0xff8a8266);
        fill(level.wallColor(2));
        g.drawCircle(x + 28, y + 15, 4, p);
        fill(0xff171d1a);
        g.drawCircle(x + 28, y + 15, 2, p);
        line(x + 34, y + 4, x + 36, y + 12, 0xff6a3a1a);
        dot(x + 36, y + 13, 0xff8a4a1a);
        dot(x + 8, y + 2, 0xff0e0c0a);
        dot(x + 34, y + 2, 0xff0e0c0a);
    }

    private void drawCardCatalog(int x, int y) {
        rect(x - 2, y + 26, 42, 3, 0x44000000);
        rect(x, y, 38, 26, 0xff1c1812);
        rect(x + 2, y + 2, 34, 22, level.wallColor(0));
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) {
                int dx = x + 4 + c * 11;
                int dy = y + 4 + r * 7;
                rect(dx, dy, 9, 5, level.wallColor(1));
                rect(dx + 3, dy + 2, 3, 1, level.accent);
            }
        }
        rect(x + 14, y + 24, 10, 2, 0xff0e0c0a);
        rect(x + 24, y - 4, 8, 5, 0xffd8cfb0);
        line(x + 25, y - 3, x + 30, y - 3, 0xff6a6250);
        line(x + 25, y - 1, x + 29, y - 1, 0xff6a6250);
        dot(x + 6, y + 25, 0xff0e0c0a);
        dot(x + 31, y + 25, 0xff0e0c0a);
    }

    private void drawSpecimenJars(int x, int y) {
        rect(x - 2, y + 18, 50, 3, 0x44000000);
        rect(x, y + 14, 46, 4, level.wallColor(0));
        for (int i = 0; i < 4; i++) {
            int jx = x + 2 + i * 11;
            int jh = 10 + (i * 5) % 6;
            rect(jx, y + 14 - jh, 9, jh, 0x332a3a2a);
            rect(jx + 1, y + 16 - jh, 7, jh - 4, i % 2 == 0 ? 0x444a6a3a : 0x444a3a2a);
            rect(jx, y + 12 - jh, 9, 2, level.wallColor(2));
            dot(jx + 3, y + 13 - (jh / 2), level.accent);
            dot(jx + 5, y + 15 - (jh / 3), 0xffd8ffe8);
            if ((now0() / 400 + i) % 3 == 0) dot(jx + 4, y + 14 - jh + 2, 0x99d8ffe8);
        }
        line(x + 6, y + 16, x + 10, y + 17, 0xff3a5a3a);
        dot(x + 40, y + 16, level.accent);
    }

    private void drawCandles(int x, int y) {
        rect(x - 2, y + 10, 30, 2, 0x33000000);
        for (int i = 0; i < 3; i++) {
            int cx = x + i * 10;
            int ch = 6 + i * 2;
            rect(cx, y + 10 - ch, 3, ch, 0xffd8cfb0);
            rect(cx, y + 10 - ch, 1, ch, 0xfff0e8d0);
            dot(cx + 1, y + 8 - ch, 0xff0e0c0a);
            int flick = (int) (Math.sin(now0() / 130.0 + i * 2) * 1);
            rect(cx, y + 5 - ch + flick, 3, 3, 0xffffd36a);
            dot(cx + 1, y + 4 - ch + flick, 0xffffedc9);
            fill(0x22ffd36a);
            g.drawCircle(cx + 1, y + 6 - ch, 5, p);
        }
        rect(x - 2, y + 10, 26, 2, level.wallColor(1));
        dot(x + 24, y + 8, 0xffc8c0a8);
        dot(x + 26, y + 9, 0xffb8b098);
    }

    private void drawDebris(int x, int y) {
        rect(x - 2, y + 8, 40, 2, 0x33000000);
        for (int i = 0; i < 7; i++) {
            int dx = x + (i * 13) % 34;
            int dy = y + (i * 5) % 7;
            line(dx, dy, dx + 4, dy + 2, level.wallColor(1));
            dot(dx + 4, dy + 2, level.wallColor(3));
        }
        rect(x + 6, y + 2, 8, 4, level.wallColor(0));
        rect(x + 7, y + 3, 6, 2, level.wallColor(2));
        line(x + 20, y + 6, x + 26, y + 1, 0xff4a3a2a);
        dot(x + 26, y + 1, 0xff6a5a3a);
        if ((now0() / 500) % 3 == 0) dot(x + 14, y + 6, 0x334a5a6a);
        dot(x + 30, y + 5, 0xff2a2418);
    }

    private void drawMushroomCluster(int x, int y, long now) {
        rect(x - 18, y + 17, 42, 4, 0x44000000);
        for (int i = 0; i < 4; i++) {
            int mx = x - 13 + i * 9;
            int mh = 12 + (i * 7) % 17;
            int sway = (int) (Math.sin(now / 500.0 + i) * 2);
            rect(mx + sway, y + 15 - mh, 4, mh, 0xffc8d8b0);
            rect(mx + 1 + sway, y + 15 - mh, 2, mh, 0xff8aa878);
            int cap = 7 + i % 3;
            rect(mx - cap + sway, y + 12 - mh, cap * 2, 4, 0xff4f7848);
            rect(mx - cap + 2 + sway, y + 9 - mh, cap * 2 - 4, 3, 0xff8ad26a);
            dot(mx - 2 + sway, y + 10 - mh, 0xffd8f4b0);
            dot(mx + 3 + sway, y + 11 - mh, 0xffb4e88a);
            line(mx + 2 + sway, y + 16 - mh, mx - 4, y + 20, 0xff385444);
            line(mx + 2 + sway, y + 16 - mh, mx + 8, y + 20, 0xff385444);
        }
        for (int i = 0; i < 6; i++) {
            int sx = x - 20 + (i * 13 + (int) (now / 120)) % 42;
            int sy = y - 12 - (int) ((now / 170 + i * 7) % 24);
            dot(sx, sy, 0x998ad26a);
        }
        rect(x - 20, y + 19, 40, 2, 0xff26382b);
        dot(x - 15, y + 18, 0xff8ad26a);
        dot(x + 13, y + 18, 0xff8ad26a);
    }

    private void drawFungalLamp(int x, int y, long now) {
        line(x, 58, x, y, 0xff385444);
        int glow = (now / 350) % 2 == 0 ? 0xffb4e88a : 0xff6a9a5a;
        rect(x - 9, y, 19, 5, 0xff26382b);
        rect(x - 6, y + 2, 13, 3, glow);
        fill(0x226ad26a);
        g.drawCircle(x, y + 5, 17 + (int) (Math.sin(now / 300.0) * 2), p);
        for (int i = 0; i < 4; i++) {
            dot(x - 12 + i * 8, y + 12 + (i % 2) * 4, 0x668ad26a);
        }
    }

    private void drawServerRack(int x, int y, long now) {
        rect(x - 3, y + 91, 62, 4, 0x44000000);
        rect(x, y, 56, 91, 0xff101a22);
        rect(x + 3, y + 3, 50, 85, 0xff263d4c);
        rect(x + 6, y + 6, 44, 79, 0xff101a22);
        for (int row = 0; row < 9; row++) {
            int ry = y + 9 + row * 8;
            rect(x + 8, ry, 40, 6, 0xff1b2a34);
            rect(x + 10, ry + 1, 23, 2, 0xff405a70);
            for (int led = 0; led < 3; led++) {
                int state = (int) ((now / 160 + row * 5 + led * 3) % 7);
                int color = state == 0 ? 0xff6ad2e0 : state == 1 ? 0xffa9d987 : 0xff3a5a6a;
                dot(x + 36 + led * 4, ry + 3, color);
            }
        }
        rect(x + 8, y + 82, 40, 3, 0xff405a70);
        for (int i = 0; i < 4; i++) {
            line(x + 12 + i * 10, y + 91, x + 8 + i * 12, y + 101,
                    0xff1b2a34);
        }
        if ((now / 600) % 4 == 0) {
            rect(x + 12, y + 22, 30, 1, 0x886ad2e0);
            rect(x + 18, y + 50, 22, 1, 0x886ad2e0);
        }
    }

    private void drawServerCable(int x1, int y1, int x2, int y2, long now) {
        line(x1, y1, x2, y2, 0xff101a22);
        line(x1 + 1, y1 + 1, x2 + 1, y2 + 1, 0xff405a70);
        for (int i = 0; i < 5; i++) {
            int t = i * 20;
            int cx = x1 + (x2 - x1) * t / 100;
            int cy = y1 + (y2 - y1) * t / 100;
            rect(cx - 2, cy - 2, 5, 5, 0xff263d4c);
            dot(cx, cy, (now / 200 + i) % 3 == 0 ? 0xff6ad2e0 : 0xff3a5a6a);
        }
    }

    private void drawReactor(int x, int y, long now) {
        rect(x - 35, y + 78, 74, 5, 0x44000000);
        rect(x - 30, y, 64, 78, 0xff241816);
        rect(x - 26, y + 4, 56, 70, 0xff3b2520);
        fill(0xff160e0c);
        g.drawCircle(x + 2, y + 38, 25, p);
        fill(0xff7a2f14);
        g.drawCircle(x + 2, y + 38, 19, p);
        fill(0xffff7a3c);
        g.drawCircle(x + 2, y + 38, 12 + (int) (Math.sin(now / 160.0) * 2), p);
        fill(0xffffd36a);
        g.drawCircle(x + 2, y + 38, 5, p);
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4 + now / 2200.0;
            int ex = x + 2 + (int) (Math.cos(a) * 27);
            int ey = y + 38 + (int) (Math.sin(a) * 27);
            line(x + 2, y + 38, ex, ey, 0xff684238);
            dot(ex, ey, 0xffa06a48);
        }
        for (int i = 0; i < 4; i++) {
            rect(x - 25 + i * 15, y + 5, 8, 4, 0xff684238);
            dot(x - 22 + i * 15, y + 6, 0xffa06a48);
        }
        rect(x - 20, y + 68, 48, 5, 0xff160e0c);
        for (int i = 0; i < 5; i++) {
            int fx = x - 17 + i * 9;
            int fh = 3 + (int) (Math.abs(Math.sin(now / 180.0 + i)) * 5);
            rect(fx, y + 68 - fh, 3, fh, 0xffff7a3c);
        }
    }

    private void drawLavaCrack(int x, int y) {
        line(x, y, x + 9, y - 4, 0xff7a2f14);
        line(x + 9, y - 4, x + 17, y + 2, 0xffff7a3c);
        line(x + 17, y + 2, x + 25, y - 2, 0xff7a2f14);
        line(x + 9, y - 4, x + 12, y + 7, 0xff7a2f14);
        dot(x + 17, y + 2, 0xffffd36a);
        dot(x + 12, y + 7, 0xffff7a3c);
        rect(x - 3, y + 3, 32, 2, 0x551a0f0c);
    }

    private void drawSporeKeySprite(int cx, int cy, long now) {
        rect(cx - 7, cy - 2, 12, 4, 0xff8ad26a);
        rect(cx - 5, cy - 5, 8, 4, 0xffb4e88a);
        rect(cx - 3, cy - 7, 4, 3, 0xffd8f4b0);
        rect(cx + 3, cy + 1, 8, 2, 0xff6a9a5a);
        rect(cx + 8, cy + 3, 2, 3, 0xff6a9a5a);
        rect(cx + 5, cy + 3, 2, 2, 0xff6a9a5a);
        dot(cx - 4, cy - 4, 0xffffffff);
        dot(cx + 1, cy - 2, 0xff385444);
        if ((now / 250) % 2 == 0) dot(cx - 8, cy - 6, 0xffb4e88a);
    }

    private void drawDigitalKeySprite(int cx, int cy, long now) {
        rect(cx - 8, cy - 6, 16, 12, 0xff263d4c);
        rect(cx - 6, cy - 4, 12, 8, 0xff6ad2e0);
        rect(cx - 4, cy - 2, 5, 4, 0xffd8f4ff);
        for (int i = 0; i < 4; i++) {
            rect(cx - 5 + i * 3, cy + 3, 2, 1, 0xff101a22);
        }
        line(cx + 2, cy - 4, cx + 5, cy - 1, 0xff101a22);
        line(cx + 5, cy - 1, cx + 2, cy + 2, 0xff101a22);
        if ((now / 180) % 3 == 0) dot(cx + 7, cy - 7, 0xffffffff);
    }

    private void drawTitanKeySprite(int cx, int cy, long now) {
        rect(cx - 9, cy - 4, 14, 8, 0xff684238);
        rect(cx - 7, cy - 6, 10, 4, 0xff8a5c48);
        rect(cx - 5, cy - 3, 6, 6, 0xff241816);
        rect(cx + 3, cy - 2, 10, 4, 0xffa06a48);
        rect(cx + 10, cy + 2, 3, 4, 0xff7a2f14);
        rect(cx + 6, cy + 2, 3, 3, 0xff7a2f14);
        dot(cx - 4, cy - 4, 0xffffd36a);
        dot(cx + 5, cy - 1, 0xffff7a3c);
        if ((now / 130) % 2 == 0) dot(cx + 1, cy - 7, 0xffff7a3c);
    }

    private void drawSarcophagus(int x, int y) {
        rect(x - 2, y + 24, 50, 4, 0x44000000);
        rect(x, y, 46, 26, 0xff1c1a16);
        rect(x + 2, y + 2, 42, 22, level.wallColor(0));
        rect(x + 4, y + 4, 38, 18, level.wallColor(1));
        rect(x + 20, y + 6, 4, 14, level.wallColor(3));
        rect(x + 15, y + 10, 14, 4, level.wallColor(3));
        dot(x + 6, y + 6, level.accent);
        rect(x + 4, y + 4, 38, 1, level.wallColor(3));
        rect(x + 4, y + 21, 38, 1, 0x66000000);
        line(x + 8, y + 6, x + 12, y + 12, 0xff0e0c0a);
        line(x + 12, y + 12, x + 10, y + 18, 0xff0e0c0a);
        line(x + 34, y + 8, x + 30, y + 14, 0xff0e0c0a);
        for (int i = 0; i < 5; i++) {
            dot(x + 7 + i * 7, y + 19, level.wallColor(2));
        }
        rect(x + 17, y + 8, 10, 2, 0xff2a2620);
        rect(x + 17, y + 16, 10, 2, 0xff2a2620);
        dot(x + 21, y + 12, level.accent);
        dot(x + 23, y + 12, level.accent);
        if ((now0() / 500) % 4 == 0) dot(x + 24, y + 5, 0xff5a6a5a);
    }

    private void drawBonePile(int x, int y) {
        rect(x - 2, y + 7, 22, 2, 0x33000000);
        rect(x, y + 4, 18, 3, 0xffc8c0a8);
        rect(x + 4, y, 3, 8, 0xffd8d0b8);
        rect(x + 11, y + 1, 3, 7, 0xffb8b098);
        dot(x + 2, y + 3, 0xfff0e8d0);
        dot(x + 15, y + 2, 0xfff0e8d0);
        dot(x + 5, y + 1, 0xfff0e8d0);
        dot(x + 6, y + 1, 0xfff0e8d0);
        dot(x + 5, y + 2, 0xff0e0c0a);
        dot(x + 7, y + 2, 0xff0e0c0a);
        line(x + 14, y + 5, x + 18, y + 7, 0xffb8b098);
        dot(x + 18, y + 7, 0xfff0e8d0);
        dot(x + 9, y + 6, 0xffb8b098);
        dot(x + 1, y + 6, 0xffb8b098);
        if ((now0() / 600) % 5 == 0) dot(x + 12, y - 1, 0x555a4a3a);
    }

    // Particle animation uses the frame clock; kept separate for clarity.
    private long now0() {
        return SystemClock.uptimeMillis();
    }

    private void drawDesk(int x, int y) {
        rect(x - 2, y + 38, 58, 4, 0x44000000);
        rect(x, y + 7, 54, 24, 0xff211e19);
        rect(x + 3, y + 3, 48, 22, level.wallColor(0));
        rect(x + 5, y + 5, 44, 17, level.wallColor(1));
        rect(x + 8, y + 7, 15, 2, level.accent);
        rect(x + 5, y + 25, 5, 14, level.wallColor(2));
        rect(x + 45, y + 25, 5, 14, level.wallColor(2));
        rect(x + 5, y + 38, 5, 2, 0xff0e0c0a);
        rect(x + 45, y + 38, 5, 2, 0xff0e0c0a);
        rect(x + 19, y + 12, 14, 5, 0xff343b35);
        rect(x + 21, y + 13, 9, 1, 0xffd3c8a2);
        rect(x + 22, y + 15, 6, 1, 0xff8a8266);
        rect(x + 6, y + 9, 10, 7, 0xffd8cfb0);
        rect(x + 7, y + 10, 8, 1, 0xff8a8266);
        rect(x + 7, y + 12, 8, 1, 0xff8a8266);
        rect(x + 7, y + 14, 5, 1, 0xff8a8266);
        rect(x + 34, y + 8, 8, 6, 0xff1c2420);
        rect(x + 35, y + 9, 6, 4, puzzleSolved ? 0xff69c77b : 0xff7a2f14);
        line(x + 38, y + 14, x + 38, y + 17, 0xff0e0c0a);
        rect(x + 30, y + 17, 16, 2, 0xff15100c);
        dot(x + 32, y + 18, level.accent);
        dot(x + 36, y + 18, level.accent);
        dot(x + 40, y + 18, level.accent);
        rect(x + 26, y + 20, 12, 3, 0xffc8c0a8);
        line(x + 27, y + 21, x + 36, y + 21, 0xff6a6250);
        rect(x + 12, y + 20, 6, 4, 0xff2a352e);
        dot(x + 13, y + 20, 0xff9ab0a8);
    }

    private void drawCabinet(int x, int y) {
        rect(x - 2, y + 39, 47, 3, 0x44000000);
        rect(x, y, 43, 39, 0xff1b211e);
        rect(x + 2, y + 2, 39, 35, level.wallColor(0));
        rect(x + 5, y + 5, 15, 29, level.wallColor(2));
        rect(x + 22, y + 5, 15, 29, level.wallColor(1));
        rect(x + 17, y + 19, 3, 5, level.accent);
        rect(x + 21, y + 19, 3, 5, level.accent);
        for (int i = 0; i + 5 < 15; i += 3) {
            rect(x + 7 + i, y + 8, 2, 1, 0xff101613);
            rect(x + 24 + i, y + 8, 2, 1, 0xff101613);
        }
        rect(x + 5, y + 29, 15, 1, 0xff101613);
        rect(x + 22, y + 29, 15, 1, 0xff101613);
        dot(x + 18, y + 20, 0xff0e0c0a);
        dot(x + 22, y + 20, 0xff0e0c0a);
        line(x + 30, y + 12, x + 33, y + 20, 0xff6a3a1a);
        line(x + 33, y + 20, x + 31, y + 28, 0xff6a3a1a);
        dot(x + 31, y + 28, 0xff8a4a1a);
        rect(x + 8, y + 33, 4, 4, 0xff14100e);
        rect(x + 25, y + 33, 4, 4, 0xff14100e);
        rect(x + 2, y + 2, 39, 1, level.wallColor(3));
        text("13", x + 26, y + 24, 5, 0xff5a4a3a);
    }

    private void drawGeneratorDecor(int x, int y) {
        rect(x - 2, y + 47, 58, 3, 0x44000000);
        rect(x, y, 54, 47, 0xff171d1b);
        rect(x + 2, y + 2, 50, 43, level.wallColor(0));
        rect(x + 5, y + 5, 44, 37, level.wallColor(2));
        rect(x + 9, y + 9, 25, 18, 0xff151d1a);
        for (int i = 0; i < 5; i++) rect(x + 12 + i * 4, y + 12, 2, 12, level.wallColor(3));
        rect(x + 9, y + 24, 25, 2, 0xff0e1512);
        rect(x + 37, y + 8, 8, 8, puzzleSolved ? 0xff69c77b : 0xffa73530);
        rect(x + 38, y + 9, 6, 2, 0x66ffffff);
        rect(x + 8, y + 32, 36, 3, 0xff111916);
        for (int i = 0; i < 6; i++) dot(x + 10 + i * 6, y + 33, level.wallColor(3));
        text("GEN", x + 16, y + 40, 5, 0xffd5d0ae);
        for (int i = 0; i < 4; i++) dot(x + 4 + i * 14, y + 4, 0xff0e0c0a);
        line(x + 50, y + 40, x + 58, y + 46, 0xff0e0c0a);
        line(x + 58, y + 46, x + 66, y + 44, 0xff0e0c0a);
        dot(x + 66, y + 44, level.accent);
        if (!puzzleSolved && (now0() / 240) % 3 == 0) {
            dot(x + 20 + (int) (Math.sin(now0() / 200.0) * 6), y - 2, 0x554a4a44);
            dot(x + 24, y - 5, 0x334a4a44);
        }
    }

    private void drawBoiler(int x, int y) {
        rect(x - 2, y + 60, 50, 3, 0x44000000);
        rect(x, y, 46, 60, 0xff1a1512);
        rect(x + 2, y + 2, 42, 56, level.wallColor(0));
        rect(x + 6, y + 6, 34, 30, level.wallColor(2));
        rect(x + 10, y + 10, 26, 22, 0xff241c16);
        fill(level.wallColor(3));
        g.drawCircle(x + 23, y + 20, 8, p);
        fill(0xffd8cfb0);
        g.drawCircle(x + 23, y + 20, 6, p);
        double ga = -2.4 + level.difficulty * 0.35 + Math.sin(now0() / 700.0) * 0.12;
        line(x + 23, y + 20, x + 23 + (int) (Math.cos(ga) * 5), y + 20 + (int) (Math.sin(ga) * 5), 0xff7a1f14);
        dot(x + 23, y + 20, 0xff0e0c0a);
        rect(x + 12, y + 44, 22, 4, level.accent);
        if ((now0() / 300) % 2 == 0) rect(x + 14, y + 45, 18, 2, 0xffffd36a);
        for (int i = 0; i < 4; i++) dot(x + 8 + i * 10, y + 54, level.wallColor(3));
        for (int i = 0; i < 6; i++) {
            dot(x + 4 + (i % 2) * 38, y + 8 + i * 9, 0xff0e0c0a);
        }
        line(x + 6, y + 36, x + 10, y + 42, 0xff6a3a1a);
        line(x + 40, y + 34, x + 36, y + 42, 0xff6a3a1a);
        rect(x + 18, y + 2, 10, 4, level.wallColor(1));
        rect(x + 20, y - 3, 6, 5, level.wallColor(2));
        if ((now0() / 400) % 3 == 0) dot(x + 23, y - 5, 0x555a5a5a);
    }

    private void drawPipeRun(int x1, int y1, int x2, int y2) {
        line(x1, y1, x2, y2, level.wallColor(0));
        line(x1, y1 + 1, x2, y2 + 1, level.wallColor(3));
        line(x1, y1 + 3, x2, y2 + 3, 0x33000000);
        for (int x = x1; x < x2; x += 40) {
            rect(x, y1 - 2, 4, 6, level.wallColor(1));
            dot(x + 1, y1 - 1, level.accent);
            rect(x - 1, y1 - 3, 6, 2, level.wallColor(2));
            dot(x, y1 + 4, 0xff0e0c0a);
            dot(x + 3, y1 + 4, 0xff0e0c0a);
        }
        for (int x = x1 + 18; x < x2; x += 80) {
            rect(x, y1 - 1, 3, 4, 0xff6a3a1a);
            dot(x + 1, y1 + 3, 0xff8a4a1a);
        }
        if ((now0() / 350) % 4 == 0 && x2 > x1) {
            int sx = x1 + (int) ((now0() / 35) % (x2 - x1));
            dot(sx, y1 + 4, 0xff8a4a1a);
        }
    }

    private void drawValveWheel(int x, int y) {
        rect(x - 14, y + 14, 28, 3, 0x44000000);
        fill(level.wallColor(1));
        g.drawCircle(x, y, 12, p);
        fill(0xff171d1a);
        g.drawCircle(x, y, 8, p);
        line(x - 12, y, x + 12, y, level.accent);
        line(x, y - 12, x, y + 12, level.accent);
        line(x - 8, y - 8, x + 8, y + 8, level.wallColor(3));
        line(x - 8, y + 8, x + 8, y - 8, level.wallColor(3));
        fill(level.wallColor(3));
        g.drawCircle(x, y, 3, p);
        dot(x, y, 0xff0e0c0a);
        dot(x - 9, y - 3, 0xff6a3a1a);
        dot(x + 7, y + 6, 0xff6a3a1a);
        rect(x - 2, y + 12, 4, 8, level.wallColor(2));
        dot(x - 1, y + 13, 0xff0e0c0a);
        dot(x + 1, y + 13, 0xff0e0c0a);
    }

    private void drawShelfRow(int x, int y) {
        rect(x - 2, y + 28, 94, 3, 0x44000000);
        rect(x, y, 90, 4, level.wallColor(0));
        rect(x, y + 24, 90, 4, level.wallColor(0));
        rect(x, y, 90, 1, level.wallColor(3));
        rect(x, y + 24, 90, 1, level.wallColor(3));
        rect(x, y + 4, 3, 20, level.wallColor(1));
        rect(x + 87, y + 4, 3, 20, level.wallColor(1));
        for (int i = 0; i < 7; i++) {
            int bx = x + 4 + i * 12;
            int bh = 8 + (i * 7) % 12;
            rect(bx, y + 24 - bh, 9, bh, (i % 3 == 0) ? level.accent : level.wallColor(1));
            rect(bx + 1, y + 24 - bh + 1, 7, 2, level.wallColor(3));
            rect(bx + 1, y + 22, 7, 1, 0x33000000);
            if (i % 2 == 0) rect(bx + 2, y + 24 - bh + 4, 5, 1, 0xffd8cfb0);
        }
        for (int i = 0; i < 4; i++) {
            int jx = x + 10 + i * 21;
            rect(jx, y - 9, 8, 9, 0xff16211c);
            rect(jx + 1, y - 6, 6, 5, i % 2 == 0 ? level.accent : 0xff3a4a3a);
            rect(jx, y - 10, 8, 2, level.wallColor(2));
            dot(jx + 2, y - 4, 0xffd8ffe8);
        }
        line(x + 40, y + 6, x + 44, y + 14, 0xffd8cfb0);
        line(x + 44, y + 14, x + 42, y + 22, 0xffd8cfb0);
        dot(x + 42, y + 23, 0xffb8b098);
    }

    private void drawTank(int x, int y, long now) {
        rect(x - 2, y + 58, 34, 3, 0x44000000);
        rect(x, y, 30, 54, 0xff101815);
        rect(x + 2, y + 2, 26, 50, level.wallColor(0));
        rect(x + 5, y + 6, 20, 42, 0xff0d1a14);
        int glow = (now / 300) % 2 == 0 ? level.accent : level.wallColor(3);
        rect(x + 7, y + 30, 16, 16, glow);
        rect(x + 9, y + 12, 4, 14, level.wallColor(3));
        dot(x + 18, y + 20 + (int) (Math.sin(now / 400.0) * 4), 0xffd8ffe8);
        for (int i = 0; i < 3; i++) {
            int by = y + 44 - (int) ((now / 30 + i * 13) % 30);
            dot(x + 10 + i * 5, by, 0x99d8ffe8);
        }
        rect(x + 7, y + 30, 16, 1, 0x66ffffff);
        rect(x, y + 54, 30, 4, level.wallColor(1));
        rect(x + 3, y + 56, 4, 3, 0xff0e0c0a);
        rect(x + 23, y + 56, 4, 3, 0xff0e0c0a);
        rect(x + 12, y, 6, 3, level.wallColor(2));
        fill(level.wallColor(3));
        g.drawCircle(x + 24, y + 10, 4, p);
        fill(0xffd8cfb0);
        g.drawCircle(x + 24, y + 10, 3, p);
        line(x + 24, y + 10, x + 26, y + 8, 0xff7a1f14);
        line(x + 2, y + 40, x + 4, y + 48, 0xff3a5a3a);
        dot(x + 4, y + 48, level.accent);
    }

    private void drawFurnace(int x, int y) {
        rect(x - 2, y + 56, 54, 3, 0x44000000);
        rect(x, y, 50, 56, 0xff160f0c);
        rect(x + 2, y + 2, 46, 52, level.wallColor(0));
        rect(x + 8, y + 20, 34, 26, 0xff1c0f08);
        rect(x + 10, y + 30, 30, 14, 0xff7a2f14);
        rect(x + 14, y + 34, 22, 8, level.accent);
        if ((now0() / 150) % 2 == 0) {
            rect(x + 16, y + 36, 18, 4, 0xffffd36a);
            dot(x + 20 + (int) (Math.sin(now0() / 120.0) * 6), y + 32, 0xffffedc9);
        }
        for (int i = 0; i < 5; i++) {
            int fx = x + 14 + i * 5;
            int fh = 2 + (int) (Math.abs(Math.sin(now0() / 200.0 + i)) * 4);
            rect(fx, y + 30 - fh, 2, fh, 0xff7a2f14);
        }
        rect(x + 8, y + 8, 34, 6, level.wallColor(2));
        for (int i = 0; i < 5; i++) dot(x + 10 + i * 7, y + 11, 0xff0e0c0a);
        rect(x + 20, y + 2, 10, 6, 0xff0e0c0a);
        if ((now0() / 500) % 3 == 0) {
            dot(x + 24, y - 2, 0x554a4a44);
            dot(x + 27, y - 5, 0x334a4a44);
        }
        line(x + 4, y + 44, x + 7, y + 52, 0xff6a3a1a);
        dot(x + 44, y + 18, level.wallColor(3));
    }

    private void drawCrates(int x, int y) {
        rect(x - 2, y + 20, 50, 3, 0x44000000);
        rect(x, y, 24, 20, level.wallColor(0));
        rect(x + 2, y + 2, 20, 16, level.wallColor(1));
        line(x + 2, y + 2, x + 22, y + 18, level.wallColor(2));
        line(x + 22, y + 2, x + 2, y + 18, level.wallColor(2));
        rect(x, y + 8, 24, 3, level.wallColor(2));
        dot(x + 3, y + 3, 0xff0e0c0a);
        dot(x + 20, y + 3, 0xff0e0c0a);
        dot(x + 3, y + 16, 0xff0e0c0a);
        dot(x + 20, y + 16, 0xff0e0c0a);
        rect(x + 26, y + 6, 20, 16, level.wallColor(0));
        rect(x + 28, y + 8, 16, 12, level.wallColor(1));
        line(x + 28, y + 8, x + 44, y + 20, level.wallColor(2));
        rect(x + 26, y + 12, 20, 2, level.wallColor(2));
        rect(x + 30, y + 14, 8, 4, 0xffd8cfb0);
        line(x + 31, y + 15, x + 36, y + 15, 0xff6a6250);
        line(x + 31, y + 17, x + 35, y + 17, 0xff6a6250);
        dot(x + 4, y + 4, level.accent);
        rect(x + 6, y - 5, 12, 5, level.wallColor(0));
        rect(x + 7, y - 4, 10, 3, level.wallColor(1));
        line(x + 7, y - 4, x + 17, y - 1, level.wallColor(2));
    }

    private void drawItem(int x, int y, long now) {
        if (usePixelItemModels) {
            drawPixelItem(x, y, now);
            return;
        }
        float bob = (float) (Math.sin(now / 400.0) * 2);
        int cx = x, cy = (int) (y + bob);
        fill(0x22ffffff);
        g.drawCircle(cx, cy, 13, p);
        fill((0x18 << 24) | (level.accent & 0x00ffffff));
        g.drawCircle(cx, cy, 17, p);
        for (int i = 0; i < 3; i++) {
            double a = now / 500.0 + i * 2.1;
            dot(cx + (int) (Math.cos(a) * 14), cy + (int) (Math.sin(a) * 10), level.accent);
        }
        switch (levelIndex) {
            case 0: drawKeySprite(cx, cy, 0xffc89a5a); break;
            case 1: drawHandleSprite(cx, cy); break;
            case 2: drawMapSprite(cx, cy); break;
            case 3: drawCardSprite(cx, cy); break;
            case 4: drawKeySprite(cx, cy, 0xffb0b8c0); break;
            case 5: drawBoneKeySprite(cx, cy); break;
            case 6: drawCrankSprite(cx, cy); break;
            case 7: drawSporeKeySprite(cx, cy, now); break;
            case 8: drawDigitalKeySprite(cx, cy, now); break;
            case 9: drawTitanKeySprite(cx, cy, now); break;
            default: drawKeySprite(cx, cy, 0xffe8c45c); break;
        }
    }

    private void drawPixelItem(int x, int y, long now) {
        float bob = (float) (Math.sin(now / 400.0) * 2);
        int cx = x, cy = (int) (y + bob);
        fill(0x22ffffff);
        g.drawCircle(cx, cy, 13, p);
        fill((0x18 << 24) | (level.accent & 0x00ffffff));
        g.drawCircle(cx, cy, 17, p);
        boolean extraItem = levelIndex >= 10 && levelIndex <= 12;
        int itemKind = extraItem ? levelIndex - 10 : levelIndex > 12 ? 10 : levelIndex;
        String[][][] itemSet = extraItem ? ITEM_SPRITES_EXTRA : ITEM_SPRITES;
        int[] itemPalette = extraItem ? ITEM_PALETTES_EXTRA[itemKind] : ITEM_PALETTES[itemKind];
        int frame = (int) ((now / 240) % 4);
        drawPixelSprite(itemSet[itemKind][frame], cx - 12, cy - 12, itemPalette);
        for (int i = 0; i < 3; i++) {
            double a = now / 500.0 + i * 2.1;
            dot(cx + (int) (Math.cos(a) * 14), cy + (int) (Math.sin(a) * 10),
                    level.accent);
        }
    }

    private void drawKeySprite(int cx, int cy, int metal) {
        rect(cx - 7, cy - 3, 6, 6, metal);
        rect(cx - 5, cy - 1, 2, 2, 0xff30352c);
        rect(cx - 1, cy - 1, 9, 2, metal);
        rect(cx + 5, cy + 1, 2, 3, metal);
        rect(cx + 2, cy + 1, 2, 2, metal);
        dot(cx - 6, cy - 2, 0xfffff0c0);
        dot(cx + 6, cy - 1, 0xfffff0c0);
    }

    private void drawHandleSprite(int cx, int cy) {
        fill(0xff8a9078);
        g.drawCircle(cx, cy, 7, p);
        fill(0xff2a302a);
        g.drawCircle(cx, cy, 4, p);
        line(cx - 7, cy, cx + 7, cy, 0xffc8d0b8);
        line(cx, cy - 7, cx, cy + 7, 0xffc8d0b8);
        dot(cx - 1, cy - 1, 0xfffff0c0);
    }

    private void drawMapSprite(int cx, int cy) {
        rect(cx - 7, cy - 5, 14, 10, 0xffd8cba0);
        rect(cx - 7, cy - 5, 14, 1, 0xfffff0d0);
        line(cx - 2, cy - 5, cx - 2, cy + 5, 0xffa89870);
        line(cx + 3, cy - 5, cx + 3, cy + 5, 0xffa89870);
        line(cx - 5, cy - 2, cx - 3, cy + 1, 0xff6a5a40);
        line(cx + 1, cy + 2, cx + 5, cy - 1, 0xff6a5a40);
        dot(cx + 4, cy - 3, 0xff9a3931);
    }

    private void drawCardSprite(int cx, int cy) {
        rect(cx - 7, cy - 5, 14, 10, 0xff3a5a6a);
        rect(cx - 6, cy - 4, 12, 8, 0xff6ad2e0);
        rect(cx - 5, cy - 3, 5, 4, 0xffd8f4ff);
        rect(cx - 5, cy + 2, 10, 1, 0xff2a4a5a);
        dot(cx + 4, cy - 3, 0xffffffff);
    }

    private void drawBoneKeySprite(int cx, int cy) {
        rect(cx - 6, cy - 2, 12, 3, 0xffd8d0b8);
        rect(cx - 8, cy - 4, 4, 7, 0xffc8c0a8);
        dot(cx - 7, cy - 3, 0xff8a8070);
        dot(cx - 7, cy + 1, 0xff8a8070);
        rect(cx + 4, cy + 1, 2, 3, 0xffd8d0b8);
        rect(cx + 1, cy + 1, 2, 2, 0xffd8d0b8);
        dot(cx - 4, cy - 1, 0xfffff0d0);
    }

    private void drawCrankSprite(int cx, int cy) {
        line(cx - 6, cy + 5, cx + 4, cy - 5, 0xff8a9078);
        rect(cx + 2, cy - 8, 5, 5, 0xffb0b8a8);
        rect(cx - 9, cy + 3, 5, 5, 0xff6a7160);
        dot(cx + 4, cy - 6, 0xfffff0c0);
    }

    private void drawObjectiveArrow(long now) {
        if (state != ST_PLAY || bag || paused) return;
        float tx, ty;
        if (!hasItem) { tx = level.itemPos[0]; ty = level.itemPos[1]; }
        else if (!puzzleSolved) { tx = currentTerminalPosition()[0]; ty = currentTerminalPosition()[1]; }
        else { tx = 256; ty = 82; }
        int bob = (int) (Math.sin(now / 250.0) * 3);
        int ax = (int) tx - 4, ay = (int) ty - 22 + bob;
        rect(ax, ay, 8, 3, level.accent);
        rect(ax + 1, ay + 3, 6, 2, level.accent);
        rect(ax + 2, ay + 5, 4, 2, level.accent);
        rect(ax + 3, ay + 7, 2, 2, level.accent);
        dot(ax + 3, ay - 2, 0xfffff0c0);
    }

    private void drawPickupBurst(long now) {
        long passed = now - itemPickAt;
        if (itemPickAt == 0 || passed > 600) return;
        int r = 6 + (int) (passed / 40);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1);
        p.setColor(0x80ffe9a0);
        g.drawCircle(level.itemPos[0], level.itemPos[1], r, p);
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 6; i++) {
            double a = i * Math.PI / 3;
            dot(level.itemPos[0] + (int) (Math.cos(a) * r),
                    level.itemPos[1] + (int) (Math.sin(a) * r), 0xfffff0c0);
        }
    }

    private void drawWaterFx(long now) {
        if (level.particleKind != 6) return;
        if (Math.abs(vx) + Math.abs(vy) > 0.1f) {
            int r = 6 + (int) ((now / 100) % 8);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1);
            p.setColor(0x664a90a8);
            g.drawCircle(px, py + 10, r, p);
            p.setStyle(Paint.Style.FILL);
        }
        fill(0x1a3a6a90);
        g.drawCircle(px, py + 12, 10, p);
    }

    private void drawDangerVignette(long now) {
        if (state != ST_PLAY) return;
        float d = monster.distanceTo(px, py);
        if (d > 110) return;
        int a = 0x20 + (int) ((1 - d / 110) * 0x40 + Math.sin(now / 150.0) * 0x10);
        rect(18, 58, 462, 4, (a << 24) | 0x800020);
        rect(18, 250, 462, 4, (a << 24) | 0x800020);
        rect(18, 58, 4, 196, (a << 24) | 0x800020);
        rect(476, 58, 4, 196, (a << 24) | 0x800020);
    }

    private void drawClutter(long now) {
        drawBarrel(110, 170);
        drawBarrel(420, 120);
        drawCrateSingle(250, 140);
        drawChair(160, 160);
        for (int i = 0; i < 2; i++) {
            int x1 = 120 + i * 200;
            int sway = (int) (Math.sin(now / 400.0 + i) * 3);
            line(x1, 62, x1 + 40, 66 + sway, 0xff14100e);
            line(x1 + 40, 66 + sway, x1 + 80, 62, 0xff14100e);
        }
    }

    private void drawBarrel(int x, int y) {
        rect(x, y, 14, 18, 0xff1a1612);
        rect(x + 1, y + 1, 12, 16, level.wallColor(0));
        rect(x + 1, y + 4, 12, 2, level.wallColor(2));
        rect(x + 1, y + 12, 12, 2, level.wallColor(2));
        rect(x + 3, y + 1, 2, 16, level.wallColor(1));
        dot(x + 10, y + 2, level.accent);
    }

    private void drawCrateSingle(int x, int y) {
        rect(x, y, 20, 16, level.wallColor(0));
        rect(x + 2, y + 2, 16, 12, level.wallColor(1));
        line(x + 2, y + 2, x + 18, y + 14, level.wallColor(2));
        line(x + 18, y + 2, x + 2, y + 14, level.wallColor(2));
        dot(x + 3, y + 3, level.accent);
    }

    private void drawChair(int x, int y) {
        rect(x, y, 12, 4, level.wallColor(0));
        rect(x + 1, y - 10, 3, 10, level.wallColor(1));
        rect(x + 8, y - 10, 3, 10, level.wallColor(1));
        rect(x + 1, y + 4, 2, 8, level.wallColor(2));
        rect(x + 9, y + 4, 2, 8, level.wallColor(2));
    }

    private void drawTerminal(int tx, int ty, int index, long now) {
        boolean solved = puzzles != null && index < puzzles.length
                ? puzzles[index].solved : puzzleSolved;
        rect(tx - 2, ty + 34, 29, 3, 0x44000000);
        rect(tx, ty, 25, 34, 0xff171d19);
        rect(tx + 2, ty + 2, 21, 30, level.wallColor(1));
        rect(tx + 4, ty + 4, 17, 26, 0xff242e28);
        rect(tx + 7, ty + 7, 11, 8, 0xff101714);
        for (int i = 0; i < 3; i++) rect(tx + 8 + i * 3, ty + 9, 1, 4, level.wallColor(3));
        rect(tx + 7, ty + 18, 11, 2, 0xff6a3a31);
        int led = solved ? 0xff69c77b : ((now / 400 + index) % 2 == 0 ? 0xffb74b3c : 0xff57352e);
        rect(tx + 15, ty + 23, 4, 4, led);
        text(String.valueOf(index + 1), tx + 9, ty + 31, 6, solved ? 0xffa9d987 : 0xffffd36a);
        for (int i = 0; i < 3; i++) dot(tx + 3 + i * 7, ty + 2, level.wallColor(3));
        if (!solved && (now / 500 + index) % 3 == 0) dot(tx + 20, ty + 5, level.accent);
    }

    private void drawProps(long now) {
        // Hiding locker.
        int lx = level.lockerPos[0], ly = level.lockerPos[1];
        rect(lx, ly, 42, 63, 0xff171e1d);
        rect(lx + 2, ly + 2, 38, 59, level.wallColor(1));
        rect(lx + 5, ly + 5, 32, 52, level.wallColor(2));
        rect(lx + 7, ly + 7, 28, 48, level.wallColor(0));
        for (int yy = 14; yy < 45; yy += 5) rect(lx + 13, ly + yy, 16, 2, level.wallColor(3));
        rect(lx + 32, ly + 28, 3, 7, level.accent);

        // Puzzle terminals.
        if (level.terminalPositions != null) {
            for (int i = 0; i < level.terminalPositions.length; i++) {
                int[] position = level.terminalPositions[i];
                drawTerminal(position[0], position[1], i, now);
            }
        } else {
            drawTerminal(level.terminalPos[0], level.terminalPos[1], 0, now);
        }

        // Collectible item with a gentle glow.
        if (!hasItem) drawItem(level.itemPos[0], level.itemPos[1], now);
        if (!noteFound) {
            int nx = level.notePos[0], ny = level.notePos[1];
            rect(nx, ny, 12, 9, 0xffc8bea0);
            rect(nx + 2, ny + 2, 8, 1, 0xff756e5b);
            rect(nx + 2, ny + 4, 7, 1, 0xff756e5b);
            rect(nx + 2, ny + 6, 5, 1, 0xff756e5b);
        }
        // Flickering ceiling lamps.
        boolean flicker = ((now / 170) % 11) != 0;
        int swayL = (int) (Math.sin(now / 600.0) * 2);
        int swayR = (int) (Math.sin(now / 700.0 + 2) * 2);
        rect(72 + swayL, 24, 35, 5, level.wallColor(2));
        rect(75 + swayL, 25, 29, 2, flicker ? level.accent : level.wallColor(1));
        rect(365 + swayR, 24, 35, 5, level.wallColor(2));
        rect(368 + swayR, 25, 29, 2, flicker ? level.accent : level.wallColor(1));
        line(89 + swayL, 20, 89 + swayL, 24, level.wallColor(1));
        line(382 + swayR, 20, 382 + swayR, 24, level.wallColor(1));
        line(89 + swayL, 29, 89 + swayL, 40, level.wallColor(1));
        line(382 + swayR, 29, 382 + swayR, 40, level.wallColor(1));
        if (flicker) {
            fill(0x10ffe9c0);
            g.drawCircle(89 + swayL, 46, 20, p);
            g.drawCircle(382 + swayR, 46, 20, p);
        }
    }

    /** Ambient particles unique to each biome. */
    private void drawParticles(long now) {
        switch (level.particleKind) {
            case 1: // steam
                for (int i = 0; i < 6; i++) {
                    int x = 60 + i * 70;
                    int rise = (int) ((now / 70 + i * 13) % 30);
                    int alpha = 26 + (int) (Math.sin(now / 350.0 + i) * 10 + 10);
                    rect(x + rise / 4, 200 - rise, 3, 4, (alpha << 24) | 0xffc0b8a8);
                    dot(x + 4 + rise / 3, 206 - rise, (alpha << 24) | 0xffc0b8a8);
                }
                break;
            case 2: // drips
                for (int i = 0; i < 10; i++) {
                    int x = 32 + (i * 37) % 410;
                    int y = 60 + (int) ((now / 40 + i * 17) % 150);
                    rect(x, y, 1, 3, 0xff52665b);
                    dot(x, y + 3, 0xff82907a);
                }
                for (int i = 0; i < 4; i++) {
                    int rx = 60 + i * 100;
                    int rr = 2 + (int) ((now / 150 + i * 3) % 6);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(1);
                    p.setColor(0x44526665);
                    g.drawCircle(rx, 220, rr, p);
                    p.setStyle(Paint.Style.FILL);
                }
                break;
            case 3: // spores
                for (int i = 0; i < 14; i++) {
                    int x = 30 + (int) ((i * 31 + now / 120 * (i % 2 + 1)) % 420);
                    int y = 70 + (int) ((i * 17 + now / 200) % 130);
                    if ((now / 300 + i) % 3 == 0) {
                        dot(x, y, level.accent);
                        dot(x + 1, y, level.wallColor(3));
                    }
                }
                break;
            case 4: // embers
                for (int i = 0; i < 12; i++) {
                    int x = 40 + (i * 53) % 400;
                    int y = 240 - (int) ((now / 50 + i * 23) % 170);
                    if ((now / 200 + i) % 2 == 0) {
                        dot(x, y, level.accent);
                        dot(x, y + 1, 0xff7a2f14);
                    }
                }
                break;
            case 5: // ash
                for (int i = 0; i < 16; i++) {
                    int x = 30 + (int) ((i * 41 + now / 300 * (i % 2 + 1)) % 420);
                    int y = 60 + (int) ((now / 90 + i * 19) % 180);
                    dot(x, y, 0xff8a8a96);
                }
                break;
            case 6: // water ripples
                for (int i = 0; i < 8; i++) {
                    int x = 40 + (i * 57) % 400;
                    int y = 90 + (i * 29) % 100;
                    int r = 3 + (int) ((now / 120 + i * 5) % 8);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(1);
                    p.setColor(0x554a90a8);
                    g.drawCircle(x, y, r, p);
                    p.setStyle(Paint.Style.FILL);
                }
                break;
            case 7: // Luminous spores.
                for (int i = 0; i < 22; i++) {
                    int x = 28 + (int) ((i * 37 + now / 100 * (i % 2 + 1)) % 425);
                    int y = 66 + (int) ((i * 29 + now / 160) % 180);
                    dot(x, y, 0x998ad26a);
                    if (i % 4 == 0) dot(x + 1, y, 0xffd8f4b0);
                }
                break;
            case 8: // Digital rain.
                for (int i = 0; i < 24; i++) {
                    int x = 25 + (i * 41) % 430;
                    int y = 58 + (int) ((now / 45 + i * 19) % 190);
                    rect(x, y, 2, 4 + i % 4, 0x556ad2e0);
                    if (i % 5 == 0) dot(x, y + 5, 0xffd8f4ff);
                }
                break;
            case 9: // Reactor embers and heat ash.
                for (int i = 0; i < 26; i++) {
                    int x = 25 + (i * 53 + (int) (now / 70)) % 430;
                    int y = 248 - (int) ((now / 55 + i * 23) % 185);
                    dot(x, y, i % 3 == 0 ? 0xffffd36a : 0xffff7a3c);
                    if (i % 4 == 0) dot(x + 1, y + 2, 0xff7a2f14);
                }
                break;
            case 10:
                for (int i = 0; i < 18; i++) {
                    int x = 28 + (i * 43 + (int) (now / 110)) % 425;
                    int y = 68 + (i * 31 + (int) (now / 170)) % 175;
                    dot(x, y, i % 3 == 0 ? 0xffd8d0b8 : 0x998ad26a);
                }
                break;
            case 11:
                for (int i = 0; i < 18; i++) {
                    int x = 28 + (i * 47 + (int) (now / 100)) % 425;
                    int y = 68 + (i * 37 + (int) (now / 150)) % 175;
                    rect(x, y, 3, 2, 0x332a1832);
                    if (i % 4 == 0) dot(x + 1, y, 0xffb48ae0);
                }
                break;
            case 12:
                for (int i = 0; i < 24; i++) {
                    int x = 25 + (i * 41 + (int) (now / 80)) % 430;
                    int y = 58 + (i * 29 + (int) (now / 120)) % 190;
                    dot(x, y, i % 3 == 0 ? 0xffffffff : 0xff9fe8ff);
                }
                break;
            default: // dust
                for (int i = 0; i < 15; i++) {
                    int x = 30 + (int) ((i * 31 + now / 160 * (i % 2 + 1)) % 420);
                    int y = 70 + (i * 17) % 130;
                    if ((now / 220 + i * 3) % 7 == 0) dot(x, y, 0xffa4a58a);
                }
                break;
        }
    }

    private void drawHorrorArtLayers(long now) {
        int frame = (int) ((now / 170 + levelIndex * 3) % 12);
        String[] wall = HorrorArtRegistry.WALLS[levelIndex][frame];
        drawPixelSprite(wall, 30, 7, HorrorPalettes.WALLS[levelIndex]);
        if (!lamp || (now / 3600 + levelIndex) % 4 == 0) {
            String[] echo = HorrorArtRegistry.BIOMES[levelIndex][(frame + levelIndex) % 12];
            drawPixelSprite(echo, 216, 82, HorrorPalettes.BIOMES[levelIndex]);
        }
    }

    private void drawHorrorScare(long now) {
        if (state != ST_PLAY || horrorScareUntil == 0 || now >= horrorScareUntil) return;
        float progress = clamp(1f - (horrorScareUntil - now) / 1000f, 0f, 1f);
        int alpha = (int) (70 * (1f - progress));
        rect(18, 58, 462, 196, alpha << 24);
        int cx = 240 + (horrorScareKind % 3 - 1) * 35;
        int cy = 128;
        int pulse = (int) (Math.sin(now / 55.0) * 3);
        int eye = horrorScareKind % 2 == 0 ? 0x99ff3b2f : 0x99b48ae0;
        fill(0x66d8d0b8);
        g.drawCircle(cx, cy, 25 + pulse, p);
        fill(0xff090b0a);
        g.drawCircle(cx, cy, 14 + pulse, p);
        dot(cx - 5, cy - 5, eye);
        dot(cx + 5, cy - 5, eye);
        for (int i = 0; i < 8; i++) {
            double angle = i * Math.PI / 4.0 + now / 900.0;
            line(cx, cy, cx + (int) (Math.cos(angle) * 38),
                    cy + (int) (Math.sin(angle) * 30), 0x66651b22);
        }
        for (int i = 0; i < 7; i++) {
            int bx = 48 + i * 61;
            rect(bx, 58, 2, 12 + (i * 7 + (int) (now / 80)) % 34, 0x66651b22);
            dot(bx, 72 + (i * 7 + (int) (now / 80)) % 34, 0x99a42b32);
        }
        textShadow("НЕ СМОТРИ ЕМУ В ГЛАЗА", 125, 190, 8, 0xffd8b8a8);
    }

    private void bloodPool(int x, int y, int width, long now) {
        rect(x - width / 2, y, width, 4, 0x66180909);
        rect(x - width / 2 + 3, y - 2, width - 6, 3, 0xff4a1018);
        for (int i = 0; i < 5; i++) {
            int bx = x - width / 2 + 5 + (i * 13) % Math.max(1, width - 10);
            dot(bx, y - 1, 0xff8c1f28);
            if ((now / 300 + i) % 4 == 0) dot(bx, y - 3, 0xffc43b3b);
        }
    }

    private void bodyBag(int x, int y, long now) {
        rect(x - 10, y - 24, 20, 36, 0xff252d25);
        rect(x - 8, y - 22, 16, 32, 0xff4a5148);
        line(x, y - 20, x, y + 8, 0xff8a9078);
        for (int i = 0; i < 6; i++) rect(x - 2, y - 17 + i * 4, 4, 1, 0xffb8b098);
        drawSkull(x - 3, y - 31);
        rect(x + 7, y - 12, 5, 3, 0xffb8a88a);
        fleshBlood(x - 7, y + 5, now, x);
    }

    private void organJar(int x, int y, long now) {
        rect(x - 9, y - 18, 18, 28, 0xff1a2420);
        rect(x - 7, y - 16, 14, 24, 0x553a6a70);
        rect(x - 10, y - 20, 20, 3, 0xff6a7160);
        fleshOrgan(x, y - 4, x + y, now);
        line(x - 5, y - 14, x - 5, y + 5, 0x66d8f4ff);
        dot(x + 4, y - 11, 0xffd8f4ff);
    }

    private void fleshTree(int x, int y, long now) {
        line(x, y, x + 3, y - 30, 0xff4a2a28);
        line(x + 3, y - 30, x - 12, y - 43, 0xff4a2a28);
        line(x + 3, y - 30, x + 18, y - 45, 0xff4a2a28);
        for (int i = 0; i < 4; i++) {
            int fx = x - 12 + i * 10;
            int fy = y - 43 - (i % 2) * 5;
            fill(0xff5a1820);
            g.drawCircle(fx, fy, 5, p);
            fill(0xffa43b45);
            g.drawCircle(fx, fy, 3, p);
            dot(fx, fy, 0xffd8cba0);
        }
        bloodPool(x, y + 2, 28, now);
    }

    private void hangingCage(int x, int y, long now) {
        line(x, y - 34, x, y - 12, 0xff6a7160);
        rect(x - 12, y - 12, 24, 28, 0xff1a1512);
        for (int i = 0; i < 4; i++) line(x - 10 + i * 7, y - 10, x - 10 + i * 7, y + 14, 0xff6a7160);
        line(x - 12, y - 12, x + 12, y - 12, 0xff8a9078);
        line(x - 12, y + 16, x + 12, y + 16, 0xff8a9078);
        drawSkull(x - 3, y - 2);
        fleshBlood(x + 5, y + 8, now, x);
    }

    private void organicVein(int x1, int y1, int x2, int y2, int seed, long now) {
        int pulse = (int) (Math.sin(now / 300.0 + seed) * 1.5f);
        line(x1, y1, x2, y2, 0xff4a1018);
        line(x1 + 1, y1, x2 + 1, y2, 0xff8c1f28);
        int mx = (x1 + x2) / 2;
        int my = (y1 + y2) / 2 + pulse;
        dot(mx, my, 0xffc43b3b);
        line(mx, my, mx + (seed % 2 == 0 ? 7 : -7), my + 8, 0xff6f1620);
    }

    private void fleshSac(int x, int y, int radius, long now, int seed) {
        int pulse = (int) (Math.sin(now / 240.0 + seed) * 2);
        fill(0xff3a1018);
        g.drawCircle(x, y, radius + 2, p);
        fill(0xff8c1f28);
        g.drawCircle(x, y, radius + pulse, p);
        fill(0xffc45a5a);
        g.drawCircle(x - 2, y - 2, Math.max(1, radius / 3), p);
        line(x - radius, y, x + radius, y, 0xff5a1820);
        dot(x + radius - 1, y + 2, 0xffd8cba0);
    }

    private void drawOrganicBiomeOverlay(long now) {
        for (int i = 0; i < 7; i++) {
            int x = 28 + (i * 79 + levelIndex * 17) % 420;
            int y = 64 + (i * 37 + levelIndex * 11) % 168;
            organicVein(x, y, x + 18 + i % 3 * 8, y + 12 + i % 2 * 9, i + levelIndex, now);
        }
        switch (levelIndex) {
            case 0:
                fleshSac(48, 92, 7, now, 1);
                fleshSac(430, 178, 9, now, 2);
                break;
            case 1:
                organicVein(40, 80, 120, 130, 3, now);
                organicVein(440, 80, 360, 140, 4, now);
                fleshSac(116, 142, 6, now, 5);
                break;
            case 2:
                fleshSocket(82, 112, 2);
                fleshSocket(398, 112, 3);
                fleshSac(240, 82, 6, now, 4);
                break;
            case 3:
                fleshSac(80, 176, 8, now, 6);
                fleshSac(400, 176, 8, now, 7);
                organicVein(120, 70, 180, 110, 8, now);
                break;
            case 4:
                fleshSac(200, 198, 10, now, 9);
                organicVein(160, 70, 220, 120, 10, now);
                break;
            case 5:
                for (int i = 0; i < 4; i++) {
                    line(100 + i * 80, 76, 120 + i * 80, 104, 0xffd8cba0);
                    line(120 + i * 80, 104, 100 + i * 80, 132, 0xffd8cba0);
                }
                fleshSac(240, 184, 7, now, 11);
                break;
            case 6:
                fleshSac(120, 190, 8, now, 12);
                fleshSac(360, 190, 8, now, 13);
                organicVein(60, 160, 160, 190, 14, now);
                break;
            case 7:
                fleshSac(80, 142, 9, now, 15);
                fleshSac(400, 142, 9, now, 16);
                organicVein(160, 80, 220, 130, 17, now);
                break;
            case 8:
                for (int i = 0; i < 5; i++) {
                    organicVein(60 + i * 85, 76, 90 + i * 85, 160, i + 18, now);
                    dot(90 + i * 85, 160, 0xff6ad2e0);
                }
                break;
            case 9:
                fleshSac(240, 132, 24, now, 19);
                organicVein(160, 70, 220, 110, 20, now);
                organicVein(320, 70, 260, 110, 21, now);
                break;
            case 10:
                fleshSac(82, 138, 8, now, 22);
                fleshSac(238, 138, 8, now, 23);
                fleshSac(394, 138, 8, now, 24);
                break;
            case 11:
                fleshSocket(120, 106, 4);
                fleshSocket(240, 106, 5);
                fleshSocket(360, 106, 6);
                organicVein(60, 70, 120, 160, 25, now);
                break;
            case 12:
                fleshSac(96, 152, 7, now, 26);
                fleshSac(384, 152, 7, now, 27);
                organicVein(160, 80, 220, 120, 28, now);
                break;
            default:
                fleshSac(240, 104, 10, now, 29);
                organicVein(100, 70, 160, 130, 30, now);
                organicVein(380, 70, 320, 130, 31, now);
                break;
        }
    }

    private void drawFleshBiomeLayer(long now) {
        switch (levelIndex) {
            case 0:
                bodyBag(70, 112, now);
                bodyBag(402, 154, now);
                bloodPool(240, 198, 54, now);
                break;
            case 1:
                organJar(102, 132, now);
                organJar(378, 132, now);
                bloodPool(244, 202, 42, now);
                break;
            case 2:
                for (int i = 0; i < 4; i++) {
                    int x = 70 + i * 105;
                    rect(x, 92, 56, 70, 0xff1a1512);
                    for (int j = 0; j < 3; j++) {
                        rect(x + 5, 99 + j * 20, 46, 3, 0xff5f5b6e);
                        fleshEye(x + 18 + j * 10, 108 + j * 20, 3, now, i + j);
                    }
                }
                bloodPool(250, 202, 36, now);
                break;
            case 3:
                organJar(92, 130, now);
                organJar(238, 130, now);
                organJar(384, 130, now);
                bodyBag(150, 196, now);
                bloodPool(330, 202, 48, now);
                break;
            case 4:
                hangingCage(92, 122, now);
                hangingCage(388, 122, now);
                bloodPool(240, 204, 70, now);
                break;
            case 5:
                for (int i = 0; i < 5; i++) {
                    drawSkull(70 + i * 82, 150 + (i % 2) * 24);
                    line(74 + i * 82, 170, 94 + i * 82, 184, 0xffd8cba0);
                }
                bloodPool(250, 204, 58, now);
                break;
            case 6:
                bloodPool(240, 190, 300, now);
                bodyBag(92, 174, now);
                for (int i = 0; i < 4; i++) {
                    line(310 + i * 8, 184, 304 + i * 10, 168, 0xff6f7862);
                    dot(304 + i * 10, 167, 0xff8c1f28);
                }
                break;
            case 7:
                fleshTree(92, 184, now);
                fleshTree(388, 184, now);
                organJar(240, 142, now);
                break;
            case 8:
                for (int i = 0; i < 4; i++) {
                    int x = 62 + i * 105;
                    rect(x, 88, 64, 92, 0xff101a22);
                    for (int j = 0; j < 3; j++) fleshEye(x + 16 + j * 16, 110 + j * 22, 3, now, i + j);
                    line(x + 32, 180, x + 32, 208, 0xff8c1f28);
                }
                break;
            case 9:
                fill(0xff5a1820);
                g.drawCircle(240, 132, 30 + (int) (Math.sin(now / 180.0) * 3), p);
                fill(0xffa43b45);
                g.drawCircle(240, 132, 22, p);
                fleshOrgan(240, 132, 9, now);
                bloodPool(240, 204, 90, now);
                break;
            case 10:
                fleshTree(82, 184, now);
                fleshTree(238, 184, now);
                fleshTree(394, 184, now);
                bodyBag(150, 132, now);
                break;
            case 11:
                for (int i = 0; i < 4; i++) {
                    int x = 62 + i * 108;
                    rect(x, 70, 18, 112, 0xff3a1018);
                    fleshEye(x + 9, 102, 5, now, i);
                    line(x + 9, 70, x + 9, 182, 0xff8c1f28);
                }
                hangingCage(240, 136, now);
                break;
            case 12:
                bodyBag(96, 152, now);
                bodyBag(384, 152, now);
                organJar(240, 134, now);
                for (int i = 0; i < 6; i++) dot(70 + i * 65, 90 + (i % 3) * 20, 0xffd8f4ff);
                break;
            default:
                hangingCage(94, 126, now);
                hangingCage(386, 126, now);
                bloodPool(240, 204, 64, now);
                fleshEye(240, 104, 8, now, 13);
                break;
        }
    }

    private void drawFleshBiomeGlow(long now) {
        int x = 58 + (levelIndex * 73) % 350;
        int y = 88 + (levelIndex * 37) % 68;
        fleshEye(x, y, 3, now, levelIndex);
        fleshEye(462 - x, 202 - y / 2, 3, now, levelIndex + 1);
        fill(0x18ff2a2a);
        g.drawCircle(x, y, 12 + (int) (Math.sin(now / 200.0) * 2), p);
    }

    private void drawBiomeHorrorFx(long now) {
        switch (levelIndex) {
            case 0:
                drawHorrorGlow(151, 100, 18 + (int) (Math.sin(now / 130.0) * 3), 0x18d2ad55);
                for (int i = 0; i < 6; i++) line(148 + i * 3, 112, 144 + i * 4, 132, 0x66392a24);
                if ((now / 1600) % 3 == 0) textShadow("ТИХО...", 188, 150, 6, 0x88a4a58a);
                break;
            case 1:
                for (int i = 0; i < 5; i++) {
                    int sx = 70 + i * 82 + (int) (Math.sin(now / 400.0 + i) * 8);
                    drawHorrorGlow(sx, 176 - (int) ((now / 90 + i * 13) % 45), 10, 0x16c0b8a8);
                }
                for (int i = 0; i < 4; i++) rect(62 + i * 104, 60, 2, 14 + i * 5, 0x66543024);
                break;
            case 2:
                for (int i = 0; i < 7; i++) {
                    int wx = 48 + (i * 61 + (int) (now / 180)) % 360;
                    int wy = 92 + (i * 29) % 82;
                    rect(wx, wy, 7, 4, 0x66b1a98b);
                    line(wx + 1, wy + 1, wx + 5, wy + 1, 0x66484b45);
                }
                dot(206, 112, 0x88ff5a4a);
                dot(218, 112, 0x88ff5a4a);
                break;
            case 3:
                drawHorrorGlow(110, 142, 28 + (int) (Math.sin(now / 240.0) * 4), 0x1c6ad2a0);
                for (int i = 0; i < 9; i++) {
                    int bx = 52 + (i * 43 + (int) (now / 140)) % 350;
                    int by = 180 - (int) ((now / 100 + i * 11) % 70);
                    dot(bx, by, 0x886ad2a0);
                }
                break;
            case 4:
                drawHorrorGlow(200, 202, 30 + (int) (Math.sin(now / 150.0) * 5), 0x24ff5a2f);
                for (int i = 0; i < 7; i++) {
                    int hx = 176 + (i * 13 + (int) (now / 90)) % 48;
                    line(hx, 194, hx + 3, 184 - (i % 3) * 4, 0x88ffa04a);
                }
                break;
            case 5:
                for (int i = 0; i < 3; i++) {
                    int nx = 180 + i * 90;
                    dot(nx + 10, 118, 0xaa5a2420);
                    dot(nx + 16, 118, 0xaa5a2420);
                }
                for (int i = 0; i < 10; i++) dot(55 + i * 37, 170 + (i * 17) % 45, 0x66c8c0a8);
                break;
            case 6:
                for (int i = 0; i < 6; i++) {
                    int wx = 38 + i * 72 + (int) (Math.sin(now / 360.0 + i) * 7);
                    line(wx, 174 + i % 3 * 9, wx + 24, 174 + i % 3 * 9, 0x554a90a8);
                }
                rect(292, 188, 4, 15, 0x553a5a62);
                for (int i = 0; i < 4; i++) line(292 + i * 3, 188, 289 + i * 4, 178, 0x553a5a62);
                break;
            case 7:
                for (int i = 0; i < 5; i++) {
                    int mx = 55 + i * 88;
                    drawHorrorGlow(mx, 137 - (i * 13) % 24, 13, 0x218ad26a);
                }
                for (int i = 0; i < 14; i++) {
                    int sx = 35 + (i * 61 + (int) (now / 90)) % 410;
                    int sy = 82 + (i * 23 + (int) (now / 130)) % 110;
                    dot(sx, sy, 0x88b4e88a);
                }
                break;
            case 8:
                for (int i = 0; i < 5; i++) {
                    int gy = 82 + i * 27;
                    int gx = 40 + (int) ((now / 80 + i * 31) % 350);
                    rect(gx, gy, 28 + i * 5, 2, 0x444ad2e0);
                }
                if ((now / 900) % 4 == 0) textShadow("ERROR // ОН В СЕТИ", 154, 150, 7, 0x99ff5a4a);
                break;
            case 9:
                drawHorrorGlow(240, 144, 70 + (int) (Math.sin(now / 170.0) * 8), 0x16ff5a2f);
                for (int i = 0; i < 12; i++) {
                    int ex = 35 + (i * 59 + (int) (now / 80)) % 410;
                    int ey = 230 - (int) ((now / 60 + i * 13) % 140);
                    dot(ex, ey, i % 2 == 0 ? 0xffffa04a : 0xff7a2f14);
                }
                break;
            case 10:
                for (int i = 0; i < 6; i++) {
                    int sx = 62 + i * 67;
                    int sy = 102 + (int) (Math.sin(now / 280.0 + i) * 12);
                    drawSoulWisp(sx, sy, now, i, 0x998ad26a);
                }
                dot(206, 112, 0xaa8ad26a);
                dot(218, 112, 0xaa8ad26a);
                break;
            case 11:
                for (int i = 0; i < 4; i++) {
                    int sx = 70 + i * 105 + (int) (Math.sin(now / 420.0 + i) * 5);
                    line(sx, 64, sx + 22, 154, 0x332a1832);
                    line(sx + 22, 64, sx, 154, 0x332a1832);
                }
                dot(128, 105, 0xaa5a2420);
                dot(248, 105, 0xaa5a2420);
                dot(368, 105, 0xaa5a2420);
                break;
            case 12:
                for (int i = 0; i < 5; i++) {
                    int ax = 45 + i * 88;
                    line(ax, 72, ax + 35, 62 + (i % 2) * 8, 0x224ad2ff);
                    line(ax + 35, 62 + (i % 2) * 8, ax + 62, 76, 0x224ad2ff);
                }
                for (int i = 0; i < 4; i++) drawSoulWisp(90 + i * 100, 154, now, i, 0x669fe8ff);
                break;
            default:
                fill(0x120a1428);
                g.drawCircle(145, 75, 42, p);
                line(130, 58, 102, 174, 0x18a0b8d8);
                line(160, 58, 188, 174, 0x18a0b8d8);
                rect(350, 92, 8, 42, 0x66101018);
                dot(352, 98, 0x99ff5a4a);
                dot(356, 98, 0x99ff5a4a);
                break;
        }
        for (int i = 0; i < 12; i++) {
            int x = 28 + (i * 47 + (int) (now / 130)) % 425;
            int y = 68 + (i * 31 + (int) (now / 170)) % 172;
            int alpha = 20 + (int) (Math.sin(now / 300.0 + i) * 8 + 8);
            dot(x, y, (alpha << 24) | (level.accent & 0x00ffffff));
        }
    }

    private void drawHorrorGlow(int x, int y, int radius, int color) {
        fill(color);
        g.drawCircle(x, y, Math.max(1, radius), p);
    }

    private void drawSoulWisp(int x, int y, long now, int index, int color) {
        int drift = (int) (Math.sin(now / 300.0 + index) * 4);
        dot(x + drift, y, color);
        dot(x + drift + 1, y - 1, color);
        dot(x + drift - 1, y + 2, 0x66000000);
    }

    private void drawMeatPatches(long now) {
        if (meatPatches == null) return;
        for (float[] patch : meatPatches) {
            drawMeatPatch(Math.round(patch[0]), Math.round(patch[1]), (long) patch[2], now);
        }
    }

    private void drawMeatPatch(int x, int y, long seed, long now) {
        long phase = seed & 0x7fffffffL;
        int pulse = (int) (Math.sin(now / 170.0 + phase) * 1.5f);
        rect(x - 15, y + 5, 31, 4, 0x66180909);
        rect(x - 11, y + 3, 23, 3, 0xff3a1014);
        rect(x - 7, y + 1, 15, 3, 0xff651b22);
        rect(x - 5, y - 4 + pulse, 12, 8, 0xff7e2529);
        rect(x - 3, y - 6 + pulse, 8, 4, 0xffb34a4a);
        rect(x - 1, y - 5 + pulse, 3, 2, 0xffe07a6a);
        line(x + 5, y - 2, x + 13, y - 6, 0xffd8d0b8);
        line(x + 12, y - 7, x + 16, y - 4, 0xffd8d0b8);
        dot(x - 8, y + 7, 0xff8c2528);
        dot(x + 9, y + 6, 0xff8c2528);
        for (int i = 0; i < 5; i++) {
            int fx = x - 18 + (int) ((now / 55 + i * 17 + phase) % 37);
            int fy = y - 12 - (int) ((now / 75 + i * 11 + phase) % 18);
            drawFly(fx, fy, now, i);
        }
    }

    private void drawFly(int x, int y, long now, int index) {
        int wing = (int) ((now / 45 + index) % 2);
        dot(x, y, 0xff11100d);
        dot(x + 1, y, 0xff11100d);
        dot(x - 1, y - wing, 0xa8c8c0);
        dot(x + 2, y - wing, 0xa8c8c0);
        if ((now / 90 + index) % 5 == 0) dot(x + 1, y - 1, 0xff5a2420);
    }

    private void drawFeedingAtmosphere(long now) {
        if (meatPatches != null) {
            for (float[] patch : meatPatches) {
                long phase = (long) patch[2];
                int x = Math.round(patch[0]);
                int y = Math.round(patch[1]);
                rect(x - 3, y - 4, 7, 3, 0x88b34a4a);
                dot(x - 1, y - 3, 0xffe07a6a);
                rect(x - 8, y + 4, 15, 2, 0x66651b22);
                for (int i = 0; i < 3; i++) {
                    int fx = x - 20 + (int) ((now / 48 + i * 13 + phase) % 41);
                    int fy = y - 18 - (int) ((now / 67 + i * 7 + phase) % 22);
                    drawFly(fx, fy, now, i + 7);
                }
                if ((now / 240 + phase) % 4 == 0) dot(x + 5, y + 4, 0xffff6a5a);
            }
        }
        if (monsters != null) {
            for (Monster item : monsters) drawMonsterFeedingFx(item, now);
        } else if (monster != null) {
            drawMonsterFeedingFx(monster, now);
        }
    }

    private void drawMonsterFeedingFx(Monster item, long now) {
        int x = Math.round(item.x);
        int y = Math.round(item.y);
        rect(x - 15, y + 3, 7, 2, 0x77651b22);
        dot(x - 12, y + 5 + (int) ((now / 130 + item.getKind() * 7) % 8), 0xff8c2528);
        line(x + 8, y - 8, x + 13, y - 3, 0xff651b22);
        dot(x + 13, y - 2, 0xffb34a4a);
        boolean eating = item.isFeeding(now);
        int count = eating ? 9 : 4;
        for (int i = 0; i < count; i++) {
            double angle = now / (eating ? 180.0 : 300.0) + i * 2.399 + item.getKind();
            int radius = 18 + i % 3 * 5;
            int fx = x + (int) (Math.cos(angle) * radius);
            int fy = y - 12 + (int) (Math.sin(angle) * radius * 0.65);
            drawFly(fx, fy, now, i + item.getKind());
        }
        if (eating) {
            int bx = (int) clamp(x - 42, 24, 370);
            int by = Math.max(26, y - 66);
            textShadow("ЧАВ... ЧАВ...", bx, by, 6, 0xffffb0a0);
            rect(bx, by + 4, 76, 3, 0x99180d0d);
            float progress = clamp(1f - (item.feedUntil - now) / 8000f, 0f, 1f);
            rect(bx, by + 4, (int) (76 * progress), 2, 0xffa43b3b);
        }
    }

    private void drawFeedingOverlay(long now) {
        if (monster == null || !monster.isFeeding(now)) return;
        int x = Math.round(monster.x);
        int y = Math.round(monster.y);
        int chew = (int) (Math.sin((now - monster.feedStartedAt) / 65.0) * 2);
        rect(x - 6, y - 15 + chew, 13, 5, 0xff240b0d);
        rect(x - 4, y - 14 + chew, 9, 3, 0xffa43b3b);
        dot(x - 2, y - 13 + chew, 0xffe07a6a);
        for (int i = 0; i < 4; i++) {
            dot(x - 8 + i * 4, y - 8 + (int) ((now / 100 + i) % 5), 0xff8c2528);
        }
    }

    private void drawMonsterDeath(long now) {
        if (monster == null || monster.isGone(now)) return;
        int x = Math.round(monster.x);
        int y = Math.round(monster.y);
        float progress = monster.getDeathProgress(now);
        int alpha = (int) (190 * (1 - progress));
        rect(x - 20, y + 8, 40, 5, (alpha << 24) | 0x4a1018);
        rect(x - 13, y + 3, 26, 7, (alpha << 24) | 0x6f1620);
        rect(x - 8, y - 2, 16, 7, (alpha << 24) | 0x8c1f28);
        line(x - 18, y + 4, x + 17, y + 12, (alpha << 24) | 0xb52b35);
        line(x - 15, y + 12, x + 15, y + 2, (alpha << 24) | 0x6f1620);
        if (progress < 0.65f) {
            for (int i = 0; i < 5; i++) {
                int fx = x - 14 + (i * 7 + (int) (now / 90)) % 29;
                int fy = y - 12 - (i % 3) * 4 + (int) (Math.sin(now / 120.0 + i) * 3);
                dot(fx, fy, 0xff242b25);
            }
        }
    }

    private void drawMonster(long now) {
        if (monster == null) return;
        if (monster.isDead(now)) {
            drawMonsterDeath(now);
            return;
        }
        if (useFleshMonsterModels) {
            drawFleshMonster(now);
            drawMonsterAttackFx(now);
            drawMonsterPixelEffects(now);
            drawFeedingOverlay(now);
            return;
        }
        if (!usePixelMonsterModels) {
            drawMonsterProcedural(now);
            drawMonsterAttackFx(now);
            drawFeedingOverlay(now);
            return;
        }
        drawPixelMonsterModel(now);
        drawMonsterAttackFx(now);
        drawMonsterPixelEffects(now);
        drawFeedingOverlay(now);
    }

    private void drawPixelSprite(String[] rows, int x, int y, int[] palette) {
        for (int row = 0; row < rows.length; row++) {
            String source = rows[row];
            int col = 0;
            while (col < source.length()) {
                char c = source.charAt(col);
                if (c == '.' || c == ' ') {
                    col++;
                    continue;
                }
                int index = c - 'a';
                if (index < 0 || index >= palette.length) {
                    col++;
                    continue;
                }
                int start = col;
                while (col < source.length() && source.charAt(col) == c) col++;
                rect(x + start, y + row, col - start, 1, palette[index]);
            }
        }
    }

    private void drawPixelSpriteFlipped(String[] rows, int x, int y, int[] palette) {
        for (int row = 0; row < rows.length; row++) {
            String source = rows[row];
            int col = 0;
            while (col < source.length()) {
                char c = source.charAt(col);
                if (c == '.' || c == ' ') {
                    col++;
                    continue;
                }
                int index = c - 'a';
                if (index < 0 || index >= palette.length) {
                    col++;
                    continue;
                }
                int start = col;
                while (col < source.length() && source.charAt(col) == c) col++;
                int destination = source.length() - col;
                rect(x + destination, y + row, col - start, 1, palette[index]);
            }
        }
    }

    private void drawPixelSpriteScaled(String[] rows, int x, int y, int[] palette,
                                       int scaleX, int scaleY) {
        for (int row = 0; row < rows.length; row++) {
            String source = rows[row];
            int col = 0;
            while (col < source.length()) {
                char c = source.charAt(col);
                if (c == '.' || c == ' ') {
                    col++;
                    continue;
                }
                int index = c - 'a';
                if (index < 0 || index >= palette.length) {
                    col++;
                    continue;
                }
                int start = col;
                while (col < source.length() && source.charAt(col) == c) col++;
                rect(x + start * scaleX, y + row * scaleY,
                        (col - start) * scaleX, scaleY, palette[index]);
            }
        }
    }

    private int[] biomePalette() {
        return new int[]{
                0x18000000,
                0x20000000,
                (0x30 << 24) | (level.accent & 0x00ffffff),
                0x44c8bea0,
                (0x55 << 24) | (level.accent & 0x00ffffff),
                0x334a90a8,
                0x44708090,
                0x44602020
        };
    }

    private void drawBiomeFloorArt(long now) {
        String[] rows;
        if (levelIndex >= 10 && levelIndex <= 12) {
            rows = BIOME_FLOOR_ART_EXTRA[levelIndex - 10];
        } else if (levelIndex > 12) {
            rows = BIOME_FLOOR_ART[10];
        } else {
            rows = BIOME_FLOOR_ART[levelIndex];
        }
        drawPixelSpriteScaled(rows, 18, 64, biomePalette(), 14, 9);
    }

    private void drawBiomeWallArt(long now) {
        String[] rows;
        if (levelIndex >= 10 && levelIndex <= 12) {
            rows = BIOME_WALL_ART_EXTRA[levelIndex - 10];
        } else if (levelIndex > 12) {
            rows = BIOME_WALL_ART[10];
        } else {
            rows = BIOME_WALL_ART[levelIndex];
        }
        drawPixelSpriteScaled(rows, 18, 58, biomePalette(), 14, 3);
    }

    private void drawFleshMonster(long now) {
        int kind = monster.getKind();
        if (kind == 1 || kind == 3 || kind == 5) {
            drawFleshCrawler(now);
        } else if (kind == 2 || kind == 6 || kind == 9 || kind == 10) {
            drawFleshEyeMonster(now);
        } else {
            drawFleshZombie(now);
        }
    }

    private void fleshLimb(int x1, int y1, int x2, int y2, int color) {
        line(x1, y1, x2, y2, color);
        line(x1 + 1, y1, x2 + 1, y2, color);
    }

    private void fleshBlood(int x, int y, long now, int seed) {
        int drip = (int) ((now / 110 + seed) % 9);
        rect(x, y, 2, 3, 0xff6f1620);
        dot(x, y + 3 + drip, 0xffb52b35);
        dot(x + 1, y + 5 + drip, 0xff6f1620);
    }

    private void fleshOrgan(int x, int y, int seed, long now) {
        int pulse = (int) (Math.sin(now / 170.0 + seed) * 1.5f);
        fill(0xff5a1820);
        g.drawCircle(x, y, 6 + pulse, p);
        fill(0xffa43b45);
        g.drawCircle(x, y, 4 + pulse, p);
        dot(x - 1, y - 1, 0xffe08a7a);
        line(x - 4, y + 4, x + 4, y + 4, 0xff6f1620);
    }

    private void fleshEye(int cx, int cy, int radius, long now, int seed) {
        if ((now / 500 + seed) % 11 == 0) {
            line(cx - radius, cy, cx + radius, cy, 0xffd8cba0);
            return;
        }
        fill(0xff5a1820);
        g.drawCircle(cx, cy, radius + 3, p);
        fill(0xffd8cba0);
        g.drawCircle(cx, cy, radius, p);
        int iris = seed % 3 == 0 ? 0xff8c1f28 : seed % 3 == 1 ? 0xff6a7a45 : 0xff3a6a78;
        fill(iris);
        g.drawCircle(cx, cy, Math.max(2, radius / 2), p);
        int lookX = (int) clamp((px - cx) / 45f, -2, 2);
        int lookY = (int) clamp((py - cy) / 45f, -2, 2);
        fill(0xff050505);
        g.drawCircle(cx + lookX, cy + lookY, Math.max(1, radius / 3), p);
        dot(cx - 2, cy - 2, 0xffffffff);
        for (int i = 0; i < 4; i++) {
            double angle = i * Math.PI / 2.0 + seed;
            line(cx + (int) (Math.cos(angle) * (radius + 1)),
                    cy + (int) (Math.sin(angle) * (radius + 1)),
                    cx + (int) (Math.cos(angle) * (radius + 5)),
                    cy + (int) (Math.sin(angle) * (radius + 5)), 0xff8c1f28);
        }
    }

    private void fleshSocket(int x, int y, int seed) {
        fill(0xff1a0d0d);
        g.drawCircle(x, y, 4 + seed % 2, p);
        dot(x - 1, y, 0xff3a1018);
        dot(x + 2, y + 1, 0xff6f1620);
        line(x - 4, y - 3, x + 3, y - 4, 0xff4a2a28);
    }

    private void fleshMouth(int x, int y, int width, boolean open) {
        rect(x - width / 2, y, width, open ? 8 : 3, 0xff16090b);
        if (open) {
            for (int i = 0; i < width / 3; i++) {
                rect(x - width / 2 + 1 + i * 3, y, 2, 3, 0xffd8cba0);
                rect(x - width / 2 + 2 + i * 3, y + 5, 2, 3, 0xffb8a88a);
            }
            rect(x - 3, y + 2, 6, 3, 0xff8c1f28);
        } else {
            line(x - width / 2, y + 1, x + width / 2, y + 1, 0xff6f1620);
        }
    }

    private void drawFleshZombie(long now) {
        int kind = monster.getKind();
        int x = Math.round(monster.x);
        int y = Math.round(monster.y);
        int walk = monster.moving ? (int) (Math.sin(monster.walkPhase * 3) * 3) : 0;
        int bob = (int) (Math.sin(monster.breath) * 1.5f);
        int breath = (int) (Math.sin(monster.breath) * 2);
        float attack = monster.getAttackProgress(now);
        int lunge = (int) (Math.sin(attack * Math.PI) * 12);
        int skin = kind == 7 ? 0xff71654f : kind == 8 ? 0xff8a8068 : 0xff6f7862;
        int dark = kind == 7 ? 0xff352a24 : 0xff252d25;
        int light = kind == 8 ? 0xffc8c0a8 : 0xff9a9a78;
        rect(x - 20, y + 15, 40, 5, 0x99000000);
        fleshLimb(x - 8, y + 4, x - 12 - walk, y + 18 + bob, dark);
        fleshLimb(x + 8, y + 4, x + 12 + walk, y + 18 + bob, dark);
        rect(x - 16 - walk, y + 17 + bob, 9, 3, dark);
        rect(x + 8 + walk, y + 17 + bob, 9, 3, dark);
        fill(0xff1a1110);
        g.drawCircle(x + lunge / 3, y - 9 + bob, 17 + breath, p);
        fill(skin);
        g.drawCircle(x + lunge / 3, y - 9 + bob, 14 + breath, p);
        rect(x - 10 + lunge / 3, y - 2 + bob, 20, 10, skin);
        rect(x - 8 + lunge / 3, y - 5 + bob, 16, 12, 0xff3a1018);
        line(x - 9 + lunge / 3, y - 17 + breath + bob, x + 8 + lunge / 3, y - 14 + breath + bob, 0xff8c1f28);
        line(x - 7 + lunge / 3, y - 11 + bob, x + 5 + lunge / 3, y - 7 + bob, 0xff4a2a28);
        fleshOrgan(x - 3 + lunge / 3, y + bob, kind, now);
        fleshOrgan(x + 4 + lunge / 3, y + 3 + bob, kind + 2, now);
        for (int i = 0; i < 4; i++) {
            line(x - 10 + lunge / 3, y - 17 + i * 4 + bob,
                    x + 10 + lunge / 3, y - 15 + i * 4 + bob, light);
        }
        line(x + lunge / 3, y - 20 + bob, x + lunge / 3, y + 3 + bob, 0xffd8cba0);
        fleshLimb(x - 12, y - 17 + bob, x - 23 - lunge, y - 2 + walk + bob, skin);
        fleshLimb(x + 12, y - 17 + bob, x + 23 + lunge, y - 2 - walk + bob, skin);
        for (int i = 0; i < 4; i++) {
            line(x - 23 - lunge, y - 2 + walk + bob,
                    x - 28 - lunge + i * 2, y + 5 + walk + bob, light);
            line(x + 23 + lunge, y - 2 - walk + bob,
                    x + 28 + lunge - i * 2, y + 5 - walk + bob, light);
        }
        fill(dark);
        g.drawCircle(x, y - 31 + bob, 11, p);
        fill(skin);
        g.drawCircle(x, y - 31 + bob, 9, p);
        rect(x - 7, y - 25 + bob, 14, 5, skin);
        fleshSocket(x - 5, y - 32 + bob, kind);
        fleshSocket(x + 5, y - 32 + bob, kind + 1);
        line(x - 7, y - 36 + bob, x - 2, y - 34 + bob, dark);
        line(x + 7, y - 36 + bob, x + 2, y - 34 + bob, dark);
        fleshMouth(x, y - 25 + bob, 14, monster.isFeeding(now) || attack > 0.15f);
        if (kind == 7) {
            line(x - 17, y - 20 + bob, x - 26, y - 33 + bob, 0xffd8cba0);
            line(x + 17, y - 20 + bob, x + 26, y - 33 + bob, 0xffd8cba0);
            fleshOrgan(x - 15, y - 12 + bob, kind + 4, now);
            fleshOrgan(x + 15, y - 12 + bob, kind + 5, now);
        } else if (kind == 8) {
            for (int i = 0; i < 5; i++) {
                line(x - 12 + i * 6, y - 20 + bob, x - 16 + i * 7, y - 31 + bob, 0xffd8cba0);
            }
        } else if (kind == 4) {
            line(x - 5, y - 29 + bob, x - 7, y - 17 + bob, 0xff9fe8ff);
            line(x + 5, y - 29 + bob, x + 7, y - 17 + bob, 0xff9fe8ff);
        }
        fleshBlood(x - 10, y - 12 + bob, now, kind);
        fleshBlood(x + 11, y - 4 + bob, now, kind + 3);
        if (monster.alert) {
            fill(0x22ff2a2a);
            g.drawCircle(x, y - 10, 30, p);
        }
    }

    private void drawFleshCrawler(long now) {
        int kind = monster.getKind();
        int x = Math.round(monster.x);
        int y = Math.round(monster.y);
        int dir = px < monster.x ? -1 : 1;
        int walk = monster.moving ? (int) (Math.sin(monster.walkPhase * 4) * 3) : 0;
        int bob = (int) (Math.sin(monster.breath) * 2);
        int breath = (int) (Math.sin(monster.breath) * 1.5f);
        int skin = kind == 5 ? 0xff54734f : 0xff8c8b76;
        rect(x - 25, y + 14, 50, 5, 0x99000000);
        for (int i = 0; i < 6; i++) {
            int lx = x - 22 + i * 9;
            int ly = y + 3 + (i % 2) * 3 + bob;
            fleshLimb(lx, ly, lx - 7 + walk, y + 17 + (i % 3) * 2, 0xff252d25);
            fleshLimb(lx + 2, ly, lx + 9 - walk, y + 16 + (i % 2) * 3, 0xff252d25);
        }
        for (int i = 0; i < 5; i++) {
            int bx = x - 20 + i * 10;
            int by = y + 2 + (i % 2) * 3 + bob;
            fill(0xff1a1512);
            g.drawCircle(bx, by, 8 + breath, p);
            fill(skin);
            g.drawCircle(bx, by, 6 + breath, p);
            if (i % 2 == 0) fleshOrgan(bx, by, kind + i, now);
        }
        int hx = x + dir * 23;
        int hy = y - 5 + bob;
        fill(0xff1a1512);
        g.drawCircle(hx, hy, 10, p);
        fill(skin);
        g.drawCircle(hx, hy, 8, p);
        fleshEye(hx - 3, hy - 2, 3, now, kind);
        fleshEye(hx + 4, hy - 2, 3, now, kind + 1);
        fleshMouth(hx + dir * 5, hy + 5, 10, true);
        for (int i = 0; i < 4; i++) {
            line(x - 16 + i * 10, y - 5 + bob, x - 20 + i * 11, y - 15 + bob, 0xffd8cba0);
        }
        fleshBlood(x - 12, y + 7 + bob, now, kind);
        fleshBlood(x + 13, y + 5 + bob, now, kind + 2);
    }

    private void drawFleshEyeMonster(long now) {
        int kind = monster.getKind();
        int x = Math.round(monster.x);
        int y = Math.round(monster.y);
        int bob = (int) (Math.sin(monster.breath) * 2);
        int breath = (int) (Math.sin(monster.breath) * 2);
        int skin = kind == 10 ? 0xff47606e : kind == 9 ? 0xff29232f : 0xff6a4a50;
        rect(x - 22, y + 17, 44, 5, 0x99000000);
        for (int i = 0; i < 6; i++) {
            int tx = x - 20 + i * 8;
            int wave = (int) (Math.sin(now / 250.0 + i) * 4);
            fleshLimb(tx, y + 4 + bob, tx + wave, y + 22 + (i % 3) * 3, 0xff252d25);
            dot(tx + wave, y + 23 + (i % 3) * 3, 0xff8c1f28);
        }
        fill(0xff1a1012);
        g.drawCircle(x, y - 8 + bob, 23 + breath, p);
        fill(skin);
        g.drawCircle(x, y - 8 + bob, 20 + breath, p);
        fleshOrgan(x - 11, y + 2 + bob, kind, now);
        fleshOrgan(x + 10, y + 3 + bob, kind + 2, now);
        fleshOrgan(x, y + 9 + bob, kind + 4, now);
        fleshEye(x, y - 13 + bob, 12, now, kind);
        line(x - 15, y - 25 + bob, x - 22, y - 36 + bob, skin);
        line(x + 15, y - 25 + bob, x + 22, y - 36 + bob, skin);
        fleshEye(x - 22, y - 37 + bob, 4, now, kind + 1);
        fleshEye(x + 22, y - 37 + bob, 4, now, kind + 2);
        fleshMouth(x, y + 7 + bob, 18, monster.isFeeding(now) || monster.alert);
        for (int i = 0; i < 5; i++) {
            line(x - 15 + i * 7, y - 4 + bob, x - 11 + i * 6, y + 12 + bob, 0xff8c1f28);
        }
        if (kind == 6) {
            for (int i = 0; i < 5; i++) {
                line(x - 16 + i * 8, y - 25 + bob,
                        x - 20 + i * 10, y - 39 - (i % 2) * 4 + bob, skin);
                dot(x - 20 + i * 10, y - 40 - (i % 2) * 4 + bob, 0xff8c1f28);
            }
            fleshOrgan(x, y - 37 + bob, kind + 6, now);
        } else if (kind == 9) {
            for (int i = 0; i < 4; i++) {
                line(x - 18 + i * 12, y - 25 + bob, x - 25 + i * 16, y - 39 + bob, 0xff101016);
            }
        } else if (kind == 10) {
            for (int i = 0; i < 5; i++) {
                line(x - 18 + i * 9, y - 26 + bob, x - 22 + i * 10, y - 42 + bob, 0xff9fe8ff);
            }
        }
        fleshBlood(x - 17, y - 2 + bob, now, kind);
        fleshBlood(x + 17, y + 5 + bob, now, kind + 3);
    }

    private void drawPixelMonsterModel(long now) {
        int kind = Math.max(0, Math.min(MONSTER_SPRITES.length + MONSTER_SPRITES_EXTRA.length - 1,
                monster.getKind()));
        int frame = monster.getRenderFrame(now);
        boolean nightmare = levelIndex >= 9;
        boolean horror = nightmare && useHorrorMonsterModels;
        boolean extra = !nightmare && kind >= MONSTER_SPRITES.length;
        String[] rows;
        int[] palette;
        if (horror) {
            rows = HorrorArtRegistry.MONSTERS[kind][frame % 12];
            palette = HorrorPalettes.MONSTERS[kind];
        } else {
            boolean legacyNightmare = nightmare && kind < NightmareArt.NIGHTMARE_SPRITES.length;
            int spriteKind = extra ? kind - MONSTER_SPRITES.length : kind;
            String[][][] spriteSet = legacyNightmare ? NightmareArt.NIGHTMARE_SPRITES
                    : extra ? MONSTER_SPRITES_EXTRA : MONSTER_SPRITES;
            palette = legacyNightmare ? NightmareArt.NIGHTMARE_PALETTES[spriteKind]
                    : extra ? MONSTER_PALETTES_EXTRA[spriteKind] : MONSTER_PALETTES[spriteKind];
            rows = spriteSet[spriteKind][frame];
        }
        if (nightmare) {
            fill(0x33ff2020);
            g.drawCircle(Math.round(monster.x), Math.round(monster.y) - 8, 31, p);
        }
        float attack = monster.getAttackProgress(now);
        int direction = px < monster.x ? -1 : 1;
        int lunge = (int) (Math.sin(attack * Math.PI) * 15);
        int pace = kind == 3 ? 5 : kind == 7 ? 2 : kind == 6 ? 3 : kind == 1 ? 4 : 3;
        int walkBob = monster.moving
                ? (int) (Math.sin(monster.walkPhase * pace) * 2)
                : (int) (Math.sin(monster.pulse) * 1);
        int attackLift = (int) (Math.sin(attack * Math.PI) * 5);
        int ox = Math.round(monster.x) - 24 + direction * lunge;
        int oy = Math.round(monster.y) - 40 + walkBob - attackLift;
        rect(Math.round(monster.x) - 19, Math.round(monster.y) + 13, 39, 5, 0x99000000);
        if (monster.alert) {
            fill(0x22ff4a3a);
            g.drawCircle(Math.round(monster.x), Math.round(monster.y) - 8, 28, p);
        }
        if (monster.facing < 0) {
            drawPixelSpriteFlipped(rows, ox, oy, palette);
        } else {
            drawPixelSprite(rows, ox, oy, palette);
        }
        drawMonsterDetailOverlay(now, ox, oy, frame);
        if ((now / 180) % 2 == 0) {
            dot(Math.round(monster.x) - 12, Math.round(monster.y) - 4, 0xff8a332b);
            dot(Math.round(monster.x) + 12, Math.round(monster.y) - 3, 0xff8a332b);
        }
    }

    private void drawMonsterDetailOverlay(long now, int ox, int oy, int frame) {
        int x = ox + 24, y = oy + 24;
        int kind = monster.getKind();
        int step = frame % 4;
        int dir = monster.facing < 0 ? -1 : 1;
        int glow = monster.alert ? 0xffff5a4a : 0xffd2ad55;
        switch (kind) {
            case 0: {
                line(x - 9, y - 17, x - 3, y - 10, 0xff5a6a5a);
                line(x + 8, y - 16, x + 3, y - 8, 0xff5a6a5a);
                rect(x - 7, y - 14, 3, 2, glow);
                rect(x + 4, y - 14, 3, 2, glow);
                dot(x - 6, y - 14, 0xffffe0c0);
                dot(x + 5, y - 14, 0xffffe0c0);
                for (int i = 0; i < 5; i++) {
                    rect(x - 5 + i * 3, y - 5, 1, 3, 0xffd6c8a8);
                    rect(x - 4 + i * 3, y - 1, 1, 2, 0xffb8a88a);
                }
                int finger = (step % 2) * 2;
                for (int i = 0; i < 3; i++) {
                    line(x - 17, y + 4 + i * 3, x - 23 - finger, y + 11 + i * 2,
                            0xff4b5144);
                    line(x + 17, y + 4 + i * 3, x + 23 + finger, y + 11 + i * 2,
                            0xff555a48);
                }
                int drip = (int) ((now / 120) % 6);
                rect(x, y - 4 + drip, 1, 3, 0xff8c3328);
                for (int i = 0; i < 4; i++) {
                    line(x - 7, y + 3 + i * 2, x + 7, y + 3 + i * 2, 0xff242d28);
                }
                break;
            }
            case 1: {
                for (int i = 0; i < 4; i++) {
                    int yy = y + 1 + i * 3;
                    int kick = (step + i) % 2 * 3;
                    line(x - 11, yy, x - 20 - kick, yy + 8, 0xff8c8b76);
                    line(x + 11, yy, x + 20 + kick, yy + 8, 0xff8c8b76);
                    dot(x - 20 - kick, yy + 8, 0xffddd0a9);
                    dot(x + 20 + kick, yy + 8, 0xffddd0a9);
                }
                int sac = (int) (Math.sin(monster.pulse * 2) * 2);
                rect(x - 4, y + 3 - sac, 9, 6 + sac, 0xff9a8f70);
                dot(x - 1, y + 5, 0xff6e3b34);
                line(x - 7, y - 12, x - 12, y - 18 - step, 0xff8d8975);
                line(x + 7, y - 12, x + 12, y - 18 + step, 0xff8d8975);
                rect(x - 6, y - 14, 3, 2, glow);
                rect(x + 3, y - 14, 3, 2, glow);
                for (int i = 0; i < 5; i++) rect(x - 4 + i * 2, y - 7, 1, 3, 0xffddd0a9);
                int slime = (int) ((now / 100) % 5);
                rect(x - 13, y + 5 + slime, 1, 3, 0xffc1b99b);
                break;
            }
            case 2: {
                for (int i = 0; i < 6; i++) {
                    int ex = x - 12 + (i * 7) % 25;
                    int ey = y - 15 + (i * 5) % 19;
                    boolean blink = (now / 350 + i * 3) % 7 != 0;
                    if (blink) {
                        rect(ex, ey, 3, 2, i % 2 == 0 ? glow : 0xff6ad2ff);
                        dot(ex + 1, ey, 0xffffffff);
                    }
                }
                for (int i = 0; i < 5; i++) {
                    int wave = (int) (Math.sin(now / 300.0 + i * 2) * 3);
                    line(x - 12 + i * 6, y + 8, x - 15 + i * 7 + wave, y + 21,
                            0xff202824);
                    dot(x - 15 + i * 7 + wave, y + 21, 0xff8a332b);
                }
                rect(x - 5, y - 4, 11, 4, 0xff060908);
                for (int i = 0; i < 5; i++) rect(x - 4 + i * 2, y - 4, 1, 2, 0xffc4b99a);
                if (monster.alert) {
                    fill(0x33ff4438);
                    g.drawCircle(x, y - 8, 18, p);
                }
                break;
            }
            case 3: {
                int run = step % 2 == 0 ? 3 : -3;
                for (int i = 0; i < 4; i++) {
                    int lx = x - 12 + i * 8;
                    line(lx, y + 7, lx - run + i * 2, y + 19, 0xff1a1210);
                    line(lx + 1, y + 7, lx - run + i * 2 + 1, y + 18, 0xff4a3a30);
                }
                for (int i = 0; i < 5; i++) {
                    line(x - 10 + i * 5, y - 8, x - 8 + i * 5, y - 15, 0xff4a3a30);
                }
                rect(x - 19 * dir, y - 12, 8, 5, 0xff120c0a);
                for (int i = 0; i < 4; i++) {
                    rect(x - 18 * dir + i * 3 * dir, y - 12, 1, 3, 0xffddd0a9);
                    rect(x - 18 * dir + i * 3 * dir, y - 7, 1, 3, 0xffddd0a9);
                }
                for (int i = 0; i < 3; i++) line(x - 6 + i * 5, y - 2, x - 6 + i * 5, y + 4,
                        0xff8c3328);
                line(x + 15 * dir, y - 2, x + 24 * dir, y - 10 + step, 0xff2e211b);
                break;
            }
            case 4: {
                for (int i = 0; i < 4; i++) {
                    int ty = y - 13 + (int) ((now / 120 + i * 7) % 19);
                    rect(x - 7 + i * 5, ty, 1, 4, 0xff9fe8ff);
                }
                int flame = (int) (Math.sin(monster.pulse * 2) * 2);
                rect(x - 2, y - 27 - flame, 4, 7, 0xff6ad2ff);
                dot(x, y - 29 - flame, 0xffd8f4ff);
                for (int i = 0; i < 2; i++) {
                    int hx = x - 17 + i * 34;
                    int hy = y + 5 + (int) (Math.sin(monster.pulse + i * 3) * 2);
                    line(hx, hy, hx + (i == 0 ? -5 : 5), hy + 7, 0xff232f3d);
                    for (int f = 0; f < 3; f++) {
                        line(hx + (i == 0 ? -5 : 5), hy + 7,
                                hx + (i == 0 ? -9 : 9) + f * 2, hy + 12, 0xff9fe8ff);
                    }
                }
                for (int i = 0; i < 4; i++) line(x - 7 + i * 4, y + 2, x - 7 + i * 4, y + 9,
                        0xff141d28);
                fill(0x334ad2ff);
                g.drawCircle(x - 6, y - 13, 4, p);
                g.drawCircle(x + 6, y - 13, 4, p);
                break;
            }
            case 5: {
                for (int i = 0; i < 8; i++) {
                    int sx = x - 17 + (i * 11) % 35;
                    int sy = y - 18 + (i * 5) % 13;
                    dot(sx, sy, i % 2 == 0 ? 0xffd8f4b0 : 0xff385444);
                }
                for (int i = 0; i < 6; i++) {
                    int wave = (int) (Math.sin(monster.pulse + i) * 3);
                    line(x - 15 + i * 6, y + 7, x - 18 + i * 7 + wave, y + 20,
                            0xff54734f);
                }
                int spore = (int) ((now / 130) % 20);
                dot(x - 20 + spore, y - 25 - spore / 2, 0xffb4e88a);
                dot(x + 17 - spore / 2, y - 20 - spore / 3, 0xff8ad26a);
                rect(x - 5, y - 7, 4, 3, glow);
                rect(x + 3, y - 7, 4, 3, glow);
                for (int i = 0; i < 4; i++) rect(x - 3 + i * 2, y - 1, 1, 3, 0xffd8d0b8);
                break;
            }
            case 6: {
                line(x, y - 23, x + step - 1, y - 34, 0xff6a8a9a);
                dot(x + step - 1, y - 35, 0xff6ad2e0);
                rect(x - 10, y - 17, 21, 14, 0xff0b151d);
                for (int i = 0; i < 3; i++) {
                    rect(x - 7 + i * 6, y - 13, 4, 3, monster.alert ? 0xffff7a3c : 0xff6ad2e0);
                    dot(x - 6 + i * 6, y - 13, 0xffffffff);
                }
                int scan = y - 20 + (int) ((now / 45) % 35);
                line(x - 13, scan, x + 13, scan, 0x556ad2e0);
                for (int i = 0; i < 4; i++) {
                    line(x - 10 + i * 7, y - 2, x - 13 + i * 8, y + 17, 0xff1b2a34);
                    dot(x - 13 + i * 8, y + 17, 0xff6ad2e0);
                }
                for (int i = 0; i < 3; i++) {
                    int gx = x - 15 + (i * 13 + (int) (now / 70)) % 31;
                    rect(gx, y - 20 + i * 8, 9, 1, 0x886ad2e0);
                }
                if (monster.alert) {
                    line(x - 15, y - 5, x + 15, y + 9, 0xffd8f4ff);
                    line(x - 15, y + 9, x + 15, y - 5, 0xff6ad2e0);
                }
                break;
            }
            case 8: {
                line(x - 10, y - 20, x - 20, y - 31, 0xffd8d0b8);
                line(x + 10, y - 20, x + 20, y - 31, 0xffd8d0b8);
                line(x - 15, y - 26, x - 20, y - 20, 0xffd8d0b8);
                line(x + 15, y - 26, x + 20, y - 20, 0xffd8d0b8);
                rect(x - 7, y - 17, 4, 3, glow);
                rect(x + 4, y - 17, 4, 3, glow);
                for (int i = 0; i < 5; i++) {
                    line(x - 8, y - 5 + i * 3, x - 17 + i, y + 1 + i * 3, 0xffd8d0b8);
                    line(x + 8, y - 5 + i * 3, x + 17 - i, y + 1 + i * 3, 0xffd8d0b8);
                }
                for (int i = 0; i < 5; i++) rect(x - 5 + i * 3, y - 8, 1, 4, 0xfffff0d0);
                for (int i = 0; i < 3; i++) {
                    line(x - 18, y + 5 + i * 4, x - 25, y + 13 + i * 3, 0xffd8d0b8);
                    line(x + 18, y + 5 + i * 4, x + 25, y + 13 + i * 3, 0xffd8d0b8);
                }
                if (monster.alert) {
                    fill(0x338ad26a);
                    g.drawCircle(x, y - 8, 25, p);
                }
                break;
            }
            case 9: {
                rect(x - 8, y - 18, 5, 3, 0xff08080c);
                rect(x + 4, y - 18, 5, 3, 0xff08080c);
                rect(x - 7, y - 18, 3, 2, glow);
                rect(x + 5, y - 18, 3, 2, glow);
                for (int i = 0; i < 4; i++) {
                    int wave = (int) (Math.sin(now / 250.0 + i) * 3);
                    line(x - 13, y - 4 + i * 4, x - 25 - wave, y + 7 + i * 4, 0xff202a26);
                    line(x + 13, y - 4 + i * 4, x + 25 + wave, y + 7 + i * 4, 0xff202a26);
                }
                for (int i = 0; i < 5; i++) {
                    line(x - 12 + i * 6, y + 10, x - 15 + i * 7 + step, y + 22, 0xff101016);
                }
                rect(x - 5, y - 8, 11, 3, 0xff5b2824);
                for (int i = 0; i < 4; i++) rect(x - 4 + i * 3, y - 8, 1, 2, 0xffffffff);
                if (monster.alert) {
                    fill(0x33b48ae0);
                    g.drawCircle(x, y - 8, 27, p);
                }
                break;
            }
            case 10: {
                line(x - 9, y - 21, x - 14, y - 31, 0xff9fe8ff);
                line(x, y - 23, x, y - 34, 0xff9fe8ff);
                line(x + 9, y - 21, x + 14, y - 31, 0xff9fe8ff);
                for (int i = 0; i < 3; i++) {
                    rect(x - 7 + i * 6, y - 7 + (i % 2) * 2, 4, 5, 0xff0d141c);
                    dot(x - 5 + i * 6, y - 5 + (i % 2) * 2, 0xffffffff);
                }
                for (int i = 0; i < 5; i++) {
                    int wave = (int) (Math.sin(now / 300.0 + i) * 3);
                    line(x - 12 + i * 6, y + 9, x - 16 + i * 7 + wave, y + 22, 0xff6ad2ff);
                }
                for (int i = 0; i < 4; i++) {
                    int ty = y - 15 + (int) ((now / 120 + i * 5) % 18);
                    rect(x - 8 + i * 5, ty, 1, 4, 0xffd8f4ff);
                }
                if (monster.alert) {
                    fill(0x339fe8ff);
                    g.drawCircle(x, y - 8, 27, p);
                }
                break;
            }
            default: {
                for (int i = 0; i < 4; i++) {
                    rect(x - 13 + i * 8, y - 15, 5, 3, 0xff684238);
                    dot(x - 11 + i * 8, y - 14, 0xffa06a48);
                }
                line(x - 11, y - 22, x - 21, y - 32, 0xff8a5c48);
                line(x + 11, y - 22, x + 21, y - 32, 0xff8a5c48);
                rect(x - 7, y - 5, 15, 12, 0xff160e0c);
                rect(x - 4, y - 2 + (int) (Math.sin(now / 150.0) * 2), 9, 7, 0xffff7a3c);
                dot(x, y, 0xffffd36a);
                for (int i = 0; i < 5; i++) {
                    line(x - 20 + i * 10, y - 13, x - 17 + i * 9, y + 15, 0xff6a5a48);
                    dot(x - 17 + i * 9, y + 15, 0xffa08a68);
                }
                for (int i = 0; i < 5; i++) {
                    rect(x - 5 + i * 3, y - 17, 1, 3, 0xffd8d0b8);
                    rect(x - 5 + i * 3, y - 11, 1, 3, 0xffd8d0b8);
                }
                if (monster.alert) {
                    fill(0x33ff5a2f);
                    g.drawCircle(x, y, 27, p);
                }
                break;
            }
        }
    }

    private void drawMonsterAttackFx(long now) {
        if (!monster.isAttacking(now)) return;
        float t = monster.getAttackProgress(now);
        int x = Math.round(monster.x), y = Math.round(monster.y);
        int direction = px < monster.x ? -1 : 1;
        int reach = 10 + (int) (Math.sin(t * Math.PI) * 25);
        int hx = x + direction * reach, hy = y - 8;
        int[] colors = {0xff8c3328, 0xffc1b99b, 0xff9a7ad2, 0xffddd0a9,
                0xff9fe8ff, 0xff8ad26a, 0xff6ad2e0, 0xffff7a3c,
                0xffd8d0b8, 0xffb48ae0, 0xff9fe8ff};
        int color = colors[Math.max(0, Math.min(colors.length - 1, monster.getKind()))];
        switch (monster.getKind()) {
            case 0:
                for (int i = 0; i < 3; i++) {
                    line(hx - direction * 8, hy - 8 + i * 5,
                            hx + direction * 10, hy + 5 + i * 3, color);
                }
                for (int i = 0; i < 4; i++) rect(hx + i * 3, hy - 3, 1, 4, 0xffd6c8a8);
                break;
            case 1:
                line(hx - direction * 10, hy - 7, hx, hy + 5, color);
                line(hx + direction * 10, hy - 7, hx, hy + 5, color);
                for (int i = 0; i < 4; i++) {
                    rect(hx - 5 + i * 3, hy, 1, 4, 0xffddd0a9);
                }
                break;
            case 2:
                for (int i = 0; i < 4; i++) {
                    line(x, y - 12, hx + (i - 2) * 5, hy + 8, color);
                }
                fill(0x449a7ad2);
                g.drawCircle(hx, hy, 10, p);
                break;
            case 3:
                rect(hx - 7, hy - 4, 15, 8, 0xff120c0a);
                for (int i = 0; i < 5; i++) {
                    rect(hx - 6 + i * 3, hy - 4, 1, 3, 0xffddd0a9);
                    rect(hx - 6 + i * 3, hy + 2, 1, 3, 0xffddd0a9);
                }
                break;
            case 4:
                for (int i = 0; i < 3; i++) {
                    line(hx - 8 + i * 7, hy - 10, hx - 4 + i * 6, hy + 10, color);
                }
                fill(0x339fe8ff);
                g.drawCircle(hx, hy, 13, p);
                break;
            case 5:
                for (int i = 0; i < 5; i++) {
                    line(x - 12 + i * 6, y - 4, hx + (i - 2) * 4, hy + 7, color);
                }
                for (int i = 0; i < 4; i++) dot(hx - 6 + i * 4, hy, 0xffd8f4b0);
                break;
            case 6:
                line(hx - 12, hy - 8, hx + 12, hy + 8, color);
                line(hx - 12, hy + 8, hx + 12, hy - 8, color);
                for (int i = 0; i < 4; i++) {
                    rect(hx - 9 + i * 6, hy - 2, 3, 4, 0xffd8f4ff);
                }
                break;
            case 8:
                for (int i = 0; i < 5; i++) {
                    line(hx - 12 + i * 6, hy - 10, hx - 8 + i * 5, hy + 10, color);
                }
                for (int i = 0; i < 4; i++) rect(hx - 6 + i * 4, hy - 3, 2, 6, 0xfffff0d0);
                break;
            case 9:
                for (int i = 0; i < 4; i++) {
                    line(x, y - 15, hx + (i - 2) * 7, hy + 9, color);
                }
                fill(0x44b48ae0);
                g.drawCircle(hx, hy, 14, p);
                break;
            case 10:
                for (int i = 0; i < 5; i++) {
                    line(hx - 12 + i * 6, hy - 10, hx - 8 + i * 5, hy + 10, color);
                }
                fill(0x439fe8ff);
                g.drawCircle(hx, hy, 15, p);
                break;
            default:
                rect(hx - 12, hy - 8, 25, 16, 0xff241816);
                for (int i = 0; i < 5; i++) {
                    rect(hx - 10 + i * 5, hy - 8, 2, 5, 0xffd8d0b8);
                    rect(hx - 10 + i * 5, hy + 4, 2, 5, 0xffd8d0b8);
                }
                fill(0x55ff7a3c);
                g.drawCircle(hx, hy, 17, p);
                break;
        }
        if (t > 0.2f && t < 0.85f) {
            int ix = Math.round(px), iy = Math.round(py);
            fill(0x33ff3030);
            g.drawCircle(ix, iy, 8 + (int) (Math.sin(t * Math.PI) * 8), p);
            for (int i = 0; i < 5; i++) {
                double a = i * Math.PI / 2.5 + t * 4;
                line(ix, iy, ix + (int) (Math.cos(a) * 18),
                        iy + (int) (Math.sin(a) * 18), color);
            }
        }
    }

    private void drawMonsterPixelEffects(long now) {
        int x = Math.round(monster.x);
        int y = Math.round(monster.y);
        int kind = monster.getKind();
        if (kind == 5) {
            for (int i = 0; i < 9; i++) {
                int sx = x - 25 + (i * 13 + (int) (now / 90)) % 51;
                int sy = y - 35 - (int) ((now / 130 + i * 7) % 24);
                dot(sx, sy, 0x998ad26a);
            }
        } else if (kind == 6) {
            int scanY = y - 30 + (int) ((now / 45) % 55);
            line(x - 25, scanY, x + 25, scanY, 0x556ad2e0);
            if (monster.alert) line(x, y - 15, Math.round(px), Math.round(py), 0x336ad2e0);
        } else if (kind == 7) {
            for (int i = 0; i < 8; i++) {
                int fx = x - 27 + (i * 11 + (int) (now / 80)) % 55;
                int fy = y + 18 - (int) ((now / 70 + i * 5) % 28);
                dot(fx, fy, i % 2 == 0 ? 0xffff7a3c : 0xffffd36a);
            }
        } else if (kind == 4) {
            for (int i = 0; i < 4; i++) {
                int ty = y - 20 + (int) ((now / 120 + i * 7) % 25);
                dot(x - 8 + i * 5, ty, 0xff9fe8ff);
            }
        } else {
            for (int i = 0; i < 4; i++) {
                int dx = x - 18 + (i * 13 + (int) (now / 150)) % 37;
                dot(dx, y + 14, 0x554a4438);
            }
        }
        if (monster.alert) {
            textShadow(monster.getName(), x - 24, y - 47, 6, 0xffff8a75);
        } else if (monster.state == 3) {
            textShadow("?", x - 2, y - 43, 10, 0xffffd36a);
        } else if (monster.state == 2) {
            textShadow("!", x - 2, y - 43, 10, 0xffff5948);
        }
        if (monster.isSpeaking(now)) {
            int bx = (int) clamp(x - 48, 22, 360);
            int by = Math.max(24, y - 70);
            rect(bx, by, 104, 15, 0xe8080f0c);
            rect(bx, by, 104, 1, level.accent);
            text(monster.speechText, bx + 4, by + 11, 6, 0xfff0e8c9);
            line(bx + 48, by + 15, x, y - 45, level.accent);
        }
    }

    private void drawMonsterProcedural(long now) {
        int x = Math.round(monster.x), y = Math.round(monster.y);
        int pulse = (int) (Math.sin(monster.pulse) * 2);
        int sway = (int) (Math.sin(monster.pulse * 0.7f) * 2);
        int breath = (int) (Math.sin(monster.breath) * 1.5f);
        rect(x - 16, y + 10, 33, 5, 0x99000000);

        switch (monster.getKind()) {
            case 0: {
                // THE STALKER — tall crooked humanoid with a split jaw.
                rect(x - 8, y - 18 + breath, 17, 25, 0xff101513);
                rect(x - 11, y - 15, 5, 18, 0xff171e1a);
                rect(x + 7, y - 14, 6, 17, 0xff171e1a);
                rect(x - 6, y - 25, 13, 10, 0xff090d0b);
                rect(x - 4, y - 29, 9, 6, 0xff242b26);
                rect(x - 15 + sway, y - 12, 6, 17, 0xff1a211d);
                rect(x + 9 - sway, y - 10, 6, 18, 0xff151c18);
                rect(x - 17 + sway, y + 3, 4, 8, 0xff4b5144);
                rect(x + 11 - sway, y + 5, 4, 7, 0xff555a48);
                rect(x - 12, y + 6, 5, 7, 0xff111714);
                rect(x + 7, y + 6, 5, 7, 0xff111714);
                for (int i = 0; i < 4; i++) {
                    rect(x - 5, y - 7 + i * 3, 11, 1, 0xff566052);
                    rect(x - 4, y - 6 + i * 3, 2, 1, 0xff242d28);
                }
                rect(x - 6, y - 23, 13, 8, 0xff050807);
                rect(x - 5, y - 20 + pulse, 3, 2, 0xffff3c32);
                rect(x + 3, y - 20 - pulse, 3, 2, 0xffff3c32);
                dot(x - 5, y - 20, 0xffffb59b);
                dot(x + 3, y - 20, 0xffffb59b);
                rect(x - 3, y - 14, 7, 3, 0xff8c3328);
                rect(x - 2, y - 13, 2, 2, 0xffd6b89b);
                rect(x + 2, y - 13, 2, 2, 0xffd6b89b);
                line(x - 11, y + 1, x - 19, y + 14, 0xff090d0b);
                line(x + 11, y + 1, x + 18, y + 14, 0xff090d0b);
                // Animated fingers, drool and tattered cloth.
                int finger = (int) (Math.sin(monster.pulse * 2) * 2);
                for (int i = 0; i < 3; i++) {
                    line(x - 17 + sway, y + 10 + i * 2, x - 20 + sway + finger, y + 15 + i * 2, 0xff4b5144);
                    line(x + 11 - sway, y + 11 + i * 2, x + 14 - sway - finger, y + 16 + i * 2, 0xff555a48);
                }
                int drip = (int) ((SystemClock.uptimeMillis() / 120) % 6);
                rect(x, y - 12 + drip, 1, 3, 0xff8c3328);
                for (int i = 0; i < 3; i++) {
                    int sway2 = (int) (Math.sin(monster.pulse + i) * 2);
                    rect(x - 9 + i * 7 + sway2, y + 4, 2, 8, 0xff1a211d);
                }
                fill(0x30000000);
                g.drawCircle(x, y - 6, 22, p);
                fill(0x44ff3c32);
                g.drawCircle(x - 4, y - 19, 5, p);
                g.drawCircle(x + 4, y - 19, 5, p);
                int jaw = monster.alert ? 4 : 1;
                rect(x - 4, y - 14, 9, 3 + jaw, 0xff050807);
                for (int i = 0; i < 4; i++) {
                    rect(x - 3 + i * 2, y - 14, 1, 2, 0xffd6c8a8);
                    rect(x - 3 + i * 2, y - 12 + jaw, 1, 2, 0xffd6c8a8);
                }
                rect(x - 13 + sway, y - 14, 3, 4, 0xff4b5144);
                rect(x + 10 - sway, y - 13, 3, 4, 0xff555a48);
                dot(x - 20 + sway + finger, y + 18, 0xffd6c8a8);
                dot(x + 14 - sway - finger, y + 19, 0xffd6c8a8);
                break;
            }
            case 1: {
                // THE CRAWLER — low pale creature with many jointed limbs.
                rect(x - 14, y - 8 + breath, 29, 14, 0xffb0aa8a);
                rect(x - 11, y - 11, 22, 5, 0xffd0c7a2);
                rect(x - 7, y - 14, 15, 7, 0xffc4b998);
                rect(x - 4, y - 17, 9, 6, 0xff8d8975);
                rect(x - 2, y - 16, 3, 2, 0xff090b0a);
                rect(x + 3, y - 16, 3, 2, 0xff090b0a);
                rect(x - 2, y - 15, 2, 1, 0xffff4034);
                rect(x + 3, y - 15, 2, 1, 0xffff4034);
                for (int i = 0; i < 3; i++) {
                    int yy = y - 5 + i * 4;
                    line(x - 10, yy, x - 17, yy + 5, 0xff8c8b76);
                    line(x - 17, yy + 5, x - 21, yy + 10, 0xffc1b99b);
                    line(x + 10, yy, x + 17, yy + 5, 0xff8c8b76);
                    line(x + 17, yy + 5, x + 21, yy + 10, 0xffc1b99b);
                }
                rect(x - 5, y - 4, 11, 2, 0xff6e3b34);
                rect(x - 3, y - 2, 7, 2, 0xff171b18);
                dot(x - 8, y - 5, 0xff777968);
                dot(x + 6, y - 4, 0xff777968);
                line(x - 13, y + 4, x - 19, y + 13, 0xffddd0a9);
                line(x + 13, y + 4, x + 19, y + 13, 0xffddd0a9);
                // Mandibles, slime and pulsing egg sac.
                int mand = (int) (Math.sin(monster.pulse * 3) * 2);
                line(x - 6, y - 12, x - 9 - mand, y - 16, 0xff8d8975);
                line(x + 6, y - 12, x + 9 + mand, y - 16, 0xff8d8975);
                int sac = (int) (Math.sin(monster.pulse) * 1.5f);
                rect(x - 3, y - 6 - sac, 7, 5 + sac, 0xff9a8f70);
                dot(x - 1, y - 4, 0xff6e3b34);
                int slime = (int) ((SystemClock.uptimeMillis() / 100) % 5);
                rect(x - 12, y + 2 + slime, 1, 2, 0xffc1b99b);
                rect(x + 10, y + 3 + ((slime + 2) % 5), 1, 2, 0xffc1b99b);
                fill(0x28241a);
                g.drawCircle(x, y - 4, 20, p);
                for (int i = 0; i < 2; i++) {
                    int yy = y - 2 + i * 5;
                    int wig = (int) (Math.sin(monster.pulse * 3 + i) * 2);
                    line(x - 12, yy, x - 20, yy + 6 + wig, 0xff8c8b76);
                    line(x + 12, yy, x + 20, yy + 6 - wig, 0xff8c8b76);
                }
                rect(x - 5, y - 3, 11, 4, 0xff171b18);
                for (int i = 0; i < 5; i++) {
                    rect(x - 4 + i * 2, y - 3, 1, 2, 0xffddd0a9);
                    rect(x - 4 + i * 2, y, 1, 2, 0xffddd0a9);
                }
                rect(x - 8, y + 1, 4, 2, 0xff6e2a24);
                fill(0x44ff4034);
                g.drawCircle(x - 2, y - 15, 3, p);
                g.drawCircle(x + 3, y - 15, 3, p);
                if (monster.alert) {
                    for (int i = 0; i < 3; i++) {
                        line(x - 21 - i, y + 8 + i * 2, x - 25 - i, y + 12 + i * 2, 0xffddd0a9);
                        line(x + 21 + i, y + 8 + i * 2, x + 25 + i, y + 12 + i * 2, 0xffddd0a9);
                    }
                }
                break;
            }
            case 2: {
                // THE WATCHER — floating hooded shape with many eyes.
                rect(x - 11, y - 15 + breath, 23, 22, 0xff101716);
                rect(x - 8, y - 21, 17, 10, 0xff202a26);
                rect(x - 5, y - 26, 11, 8, 0xff080c0b);
                rect(x - 3, y - 23, 7, 3, 0xff343d35);
                rect(x - 7, y - 14, 15, 10, 0xff060908);
                for (int i = 0; i < 3; i++) {
                    int ex = x - 5 + i * 5;
                    rect(ex, y - 12 + (i == 1 ? 2 : 0), 3, 3, 0xffff4438);
                    dot(ex, y - 12 + (i == 1 ? 2 : 0), 0xffffc2a0);
                }
                rect(x - 5, y - 2, 11, 5, 0xff5b2824);
                rect(x - 3, y + 1, 7, 2, 0xffc4b99a);
                rect(x - 13, y - 7, 4, 16, 0xff202824);
                rect(x + 10, y - 8, 4, 17, 0xff202824);
                line(x - 10, y + 5, x - 17, y + 17, 0xff090e0c);
                line(x - 4, y + 6, x - 8, y + 20, 0xff171f1b);
                line(x + 5, y + 6, x + 9, y + 20, 0xff171f1b);
                line(x + 11, y + 5, x + 18, y + 16, 0xff090e0c);
                rect(x - 7, y + 6, 14, 2, 0xff3c453b);
                // Blinking extra eyes and waving tendrils.
                for (int i = 0; i < 4; i++) {
                    boolean blink = ((SystemClock.uptimeMillis() / 400 + i * 3) % 7) != 0;
                    if (blink) dot(x - 9 + i * 6, y - 6 + (i % 2) * 3, 0xffff6a4a);
                }
                for (int i = 0; i < 3; i++) {
                    int wave = (int) (Math.sin(monster.pulse * 0.8f + i * 2) * 3);
                    line(x - 8 + i * 8, y + 8, x - 10 + i * 8 + wave, y + 20, 0xff202824);
                }
                fill(0x28101a);
                g.drawCircle(x, y - 8, 22, p);
                rect(x - 4, y - 1, 9, 4, 0xff060908);
                for (int i = 0; i < 4; i++) {
                    rect(x - 3 + i * 2, y - 1, 1, 2, 0xffc4b99a);
                    rect(x - 3 + i * 2, y + 1, 1, 2, 0xffc4b99a);
                }
                fill(0x44ff4438);
                g.drawCircle(x - 4, y - 12, 4, p);
                g.drawCircle(x + 1, y - 10, 4, p);
                g.drawCircle(x + 6, y - 12, 4, p);
                for (int i = 0; i < 3; i++) {
                    int wave = (int) (Math.sin(monster.pulse * 0.8f + i * 2) * 3);
                    dot(x - 10 + i * 8 + wave, y + 21, 0xff8a332b);
                }
                if (monster.alert) {
                    fill(0x33ff4438);
                    g.drawCircle(x, y - 12, 16, p);
                }
                break;
            }
            case 3: {
                // THE HOUND — fast quadruped with a spiked back.
                rect(x - 14, y - 2 + breath, 26, 10, 0xff241a16);
                rect(x - 16, y - 6 + breath, 8, 8, 0xff2e211b);
                rect(x - 18, y - 4, 4, 3, 0xff120c0a);
                rect(x - 15, y - 8, 2, 3, 0xff3a2a22);
                rect(x - 14, y - 5, 2, 2, 0xffff4034);
                for (int i = 0; i < 4; i++) rect(x - 10 + i * 6, y - 6 + breath, 2, 4, 0xff4a3a30);
                int lp = (int) (Math.sin(monster.pulse * 2) * 2);
                rect(x - 12, y + 6, 4, 6 + lp, 0xff1a1210);
                rect(x + 6, y + 6, 4, 6 - lp, 0xff1a1210);
                rect(x - 16, y + 11 + lp, 6, 2, 0xff0d0908);
                rect(x + 4, y + 11 - lp, 6, 2, 0xff0d0908);
                line(x + 12, y - 2, x + 20, y - 8 + sway, 0xff2e211b);
                // Running legs, drool and exposed ribs when chasing.
                int run = monster.alert ? (int) (Math.sin(monster.pulse * 4) * 3) : lp;
                rect(x - 12, y + 6, 4, 6 + run, 0xff1a1210);
                rect(x + 6, y + 6, 4, 6 - run, 0xff1a1210);
                rect(x - 17, y - 3, 2, 2, 0xff8c3328);
                fill(0x30140e);
                g.drawCircle(x - 4, y - 2, 16, p);
                rect(x - 19, y - 5, 8, 5, 0xff120c0a);
                for (int i = 0; i < 3; i++) {
                    rect(x - 18 + i * 3, y - 5, 1, 2, 0xffddd0a9);
                    rect(x - 18 + i * 3, y - 1, 1, 2, 0xffddd0a9);
                }
                rect(x - 16, y, 5, 2, 0xff6e2a24);
                fill(0x44ff4034);
                g.drawCircle(x - 13, y - 5, 3, p);
                rect(x - 12, y - 9, 3, 5, 0xff4a3a30);
                rect(x - 4, y - 8, 3, 5, 0xff4a3a30);
                if (monster.alert) {
                    for (int i = 0; i < 3; i++) rect(x - 6 + i * 5, y - 1, 3, 1, 0xff6a5a48);
                    line(x + 20, y - 8 + sway, x + 24, y - 4 + sway, 0xff2e211b);
                }
                break;
            }
            case 4: {
                // THE WEEPER — slow floating spirit with glowing tears.
                rect(x - 10, y - 20 + breath, 21, 24, 0xff1a2430);
                rect(x - 7, y - 26, 15, 9, 0xff232f3d);
                rect(x - 4, y - 28, 9, 5, 0xff0d141c);
                rect(x - 6, y - 18, 4, 3, 0xff6ad2ff);
                rect(x + 2, y - 18, 4, 3, 0xff6ad2ff);
                int ty = (int) ((now / 120) % 10);
                rect(x - 5, y - 14 + ty, 1, 4, 0xff9fe8ff);
                rect(x + 3, y - 14 + ((ty + 5) % 10), 1, 4, 0xff9fe8ff);
                for (int i = 0; i < 4; i++) rect(x - 9 + i * 5, y + 2, 3, 6 + (i % 2) * 3, 0xff141d28);
                line(x - 12, y - 6, x - 18, y + 8 + sway, 0xff1a2430);
                line(x + 12, y - 6, x + 18, y + 8 - sway, 0xff1a2430);
                // Soul flame, reaching hands and fresh tears.
                int flame = (int) (Math.sin(monster.pulse * 2) * 2);
                rect(x - 2, y - 34 - flame, 4, 6, 0xff6ad2ff);
                dot(x, y - 36 - flame, 0xffd8f4ff);
                if (monster.alert) {
                    line(x - 12, y - 2, x - 20, y - 8 + sway, 0xff232f3d);
                    line(x + 12, y - 2, x + 20, y - 8 - sway, 0xff232f3d);
                    dot(x - 21, y - 9 + sway, 0xff9fe8ff);
                    dot(x + 21, y - 9 - sway, 0xff9fe8ff);
                }
                fill(0x101a2a);
                g.drawCircle(x, y - 10, 22, p);
                rect(x - 3, y - 4, 7, 5, 0xff060a10);
                for (int i = 0; i < 3; i++) {
                    rect(x - 2 + i * 2, y - 4, 1, 2, 0xffd8f4ff);
                    rect(x - 2 + i * 2, y, 1, 2, 0xffd8f4ff);
                }
                fill(0x334ad2ff);
                g.drawCircle(x - 4, y - 18, 4, p);
                g.drawCircle(x + 4, y - 18, 4, p);
                for (int i = 0; i < 2; i++) {
                    int hx = x - 16 + i * 30;
                    int hy = y + 4 + (int) (Math.sin(monster.pulse + i * 3) * 2);
                    line(hx, hy, hx + (i == 0 ? -4 : 4), hy + 6, 0xff232f3d);
                    for (int f = 0; f < 3; f++) {
                        line(hx + (i == 0 ? -4 : 4), hy + 6,
                                hx + (i == 0 ? -7 : 7) + f * 2, hy + 10, 0xff9fe8ff);
                    }
                }
                for (int i = 0; i < 2; i++) {
                    int ty2 = (int) ((SystemClock.uptimeMillis() / 150 + i * 4) % 8);
                    rect(x - 5 + i * 8, y - 12 + ty2, 1, 3, 0xff9fe8ff);
                }
                break;
            }
            case 5: {
                // SPORE — a floating fungal colossus with a living cap.
                int hover = (int) (Math.sin(monster.pulse * 0.8f) * 3);
                int capPulse = (int) (Math.sin(monster.pulse * 1.7f) * 2);
                rect(x - 22, y + 12, 45, 5, 0x99000000);
                for (int i = 0; i < 6; i++) {
                    int tx = x - 18 + i * 7;
                    int wave = (int) (Math.sin(monster.pulse + i * 1.7f) * 4);
                    line(tx, y + 2 + hover, tx + wave, y + 19, 0xff314b38);
                    line(tx + wave, y + 19, tx + wave / 2, y + 25, 0xff54734f);
                    dot(tx + wave / 2, y + 25, 0xff8ad26a);
                }
                rect(x - 9, y - 8 + hover, 19, 24, 0xff26382b);
                rect(x - 6, y - 5 + hover, 13, 18, 0xff3e5a40);
                rect(x - 3, y - 2 + hover, 7, 12, 0xff58744f);
                for (int row = 0; row < 8; row++) {
                    int half = 20 - Math.abs(row - 3) * 3 + capPulse;
                    int cy = y - 22 + hover + row * 2;
                    rect(x - half, cy, half * 2, 2,
                            row < 2 ? 0xff6a9a5a : row < 5 ? 0xff4f7848 : 0xff35543a);
                }
                rect(x - 17, y - 17 + hover, 34, 3, 0xff8ab86a);
                for (int i = 0; i < 7; i++) {
                    int sx = x - 15 + (i * 11) % 31;
                    int sy = y - 20 + hover + (i * 5) % 12;
                    dot(sx, sy, i % 2 == 0 ? 0xffb4e88a : 0xff2b442f);
                    if (i % 3 == 0) dot(sx + 1, sy + 1, 0xffd8f4b0);
                }
                rect(x - 7, y - 10 + hover, 5, 4, 0xff101a12);
                rect(x + 3, y - 10 + hover, 5, 4, 0xff101a12);
                rect(x - 6, y - 9 + hover, 3, 2, 0xffd8ff8a);
                rect(x + 4, y - 9 + hover, 3, 2, 0xffd8ff8a);
                dot(x - 5, y - 9 + hover, 0xffffffff);
                dot(x + 5, y - 9 + hover, 0xffffffff);
                rect(x - 4, y - 3 + hover, 9, 3, 0xff1b2a1e);
                for (int i = 0; i < 4; i++) {
                    rect(x - 3 + i * 2, y - 3 + hover, 1, 2, 0xffd8d0b8);
                }
                for (int i = 0; i < 4; i++) {
                    int sx = x - 25 + (i * 17 + (int) (now / 90)) % 51;
                    int sy = y - 28 + hover - (int) ((now / 130 + i * 9) % 22);
                    dot(sx, sy, 0x998ad26a);
                    dot(sx + 1, sy, 0x554f9a5a);
                }
                fill(0x221a3a24);
                g.drawCircle(x, y - 8 + hover, 29 + capPulse, p);
                if (monster.alert) {
                    fill(0x334ad26a);
                    g.drawCircle(x, y - 10 + hover, 23, p);
                    for (int i = 0; i < 5; i++) {
                        line(x - 24 + i * 12, y + 8, x - 29 + i * 14, y + 17,
                                0xff8ad26a);
                    }
                }
                break;
            }
            case 6: {
                // SCANNER — a floating surveillance machine with a CRT face.
                int hover = (int) (Math.sin(monster.pulse * 1.2f) * 2);
                int glitch = monster.alert ? (int) (Math.sin(now / 45.0) * 3) : 0;
                rect(x - 20, y + 13, 41, 4, 0x99000000);
                line(x, y - 31 + hover, x + glitch, y - 43 + hover, 0xff6a8a9a);
                dot(x + glitch, y - 44 + hover, 0xff6ad2e0);
                rect(x - 15, y - 24 + hover, 31, 25, 0xff17232d);
                rect(x - 12, y - 21 + hover, 25, 18, 0xff263d4c);
                rect(x - 9, y - 18 + hover, 19, 12, 0xff0b151d);
                for (int i = 0; i < 3; i++) {
                    int eyeX = x - 6 + i * 6 + glitch;
                    rect(eyeX, y - 15 + hover, 4, 3, 0xff6ad2e0);
                    dot(eyeX + 1, y - 15 + hover, 0xffffffff);
                }
                rect(x - 7, y - 8 + hover, 15, 2, 0xff3a5a6a);
                for (int i = 0; i < 5; i++) {
                    rect(x - 6 + i * 3, y - 8 + hover, 2, 1,
                            (i + (int) (now / 100)) % 3 == 0 ? 0xff6ad2e0 : 0xff1b2a34);
                }
                rect(x - 20, y - 17 + hover, 5, 15, 0xff2c4352);
                rect(x + 16, y - 17 + hover, 5, 15, 0xff2c4352);
                rect(x - 22, y - 13 + hover, 3, 7, 0xff6ad2e0);
                rect(x + 20, y - 13 + hover, 3, 7, 0xff6ad2e0);
                for (int i = 0; i < 4; i++) {
                    int cx = x - 12 + i * 8;
                    line(cx, y + 1 + hover, cx + (i % 2 == 0 ? -4 : 4), y + 17,
                            0xff1b2a34);
                    dot(cx + (i % 2 == 0 ? -4 : 4), y + 17, 0xff6ad2e0);
                }
                rect(x - 10, y + 4 + hover, 21, 7, 0xff101a22);
                for (int i = 0; i < 4; i++) {
                    rect(x - 8 + i * 5, y + 6 + hover, 3, 3,
                            monster.alert ? 0xffff7a3c : 0xff3a5a6a);
                }
                if (monster.alert) {
                    line(x, y - 12 + hover, Math.round(px), Math.round(py), 0x336ad2e0);
                    fill(0x226ad2e0);
                    g.drawCircle(x, y - 10 + hover, 25, p);
                    for (int i = 0; i < 4; i++) {
                        int gx = x - 18 + (i * 13 + (int) (now / 70)) % 37;
                        rect(gx, y - 27 + hover + i * 7, 8, 1, 0x886ad2e0);
                    }
                }
                fill(0x221a2a38);
                g.drawCircle(x, y - 9 + hover, 24, p);
                break;
            }
            case 7: {
                // TITAN — an armoured furnace giant with chains and a molten core.
                int stomp = (int) (Math.sin(monster.pulse * 2.2f) * 2);
                int fire = (int) (Math.sin(monster.pulse * 3.1f) * 2);
                rect(x - 28, y + 14, 57, 6, 0xaa000000);
                rect(x - 17, y - 19 + stomp, 35, 31, 0xff241816);
                rect(x - 13, y - 16 + stomp, 27, 25, 0xff3b2520);
                rect(x - 10, y - 12 + stomp, 21, 17, 0xff51302a);
                rect(x - 7, y - 8 + stomp, 15, 11, 0xff160e0c);
                rect(x - 5, y - 5 + stomp, 11, 7, 0xff7a2f14);
                rect(x - 3, y - 3 + fire, 7, 5, 0xffff7a3c);
                dot(x, y - 2 + fire, 0xffffd36a);
                for (int i = 0; i < 4; i++) {
                    rect(x - 14 + i * 8, y - 17 + stomp, 5, 3, 0xff684238);
                    dot(x - 12 + i * 8, y - 16 + stomp, 0xffa06a48);
                }
                rect(x - 12, y - 31 + stomp, 25, 13, 0xff2b1b18);
                rect(x - 9, y - 29 + stomp, 19, 9, 0xff3b2520);
                line(x - 10, y - 30 + stomp, x - 20, y - 40 + stomp, 0xff684238);
                line(x + 10, y - 30 + stomp, x + 20, y - 40 + stomp, 0xff684238);
                line(x - 20, y - 40 + stomp, x - 25, y - 36 + stomp, 0xff8a5c48);
                line(x + 20, y - 40 + stomp, x + 25, y - 36 + stomp, 0xff8a5c48);
                rect(x - 7, y - 26 + stomp, 5, 3, 0xffff7a3c);
                rect(x + 3, y - 26 + stomp, 5, 3, 0xffff7a3c);
                dot(x - 5, y - 25 + stomp, 0xffffedc9);
                dot(x + 5, y - 25 + stomp, 0xffffedc9);
                rect(x - 5, y - 20 + stomp, 11, 3, 0xff120c0a);
                for (int i = 0; i < 5; i++) {
                    rect(x - 4 + i * 2, y - 20 + stomp, 1, 2, 0xffd8d0b8);
                }
                int arm = monster.alert ? (int) (Math.sin(monster.pulse * 4) * 5) : stomp;
                rect(x - 29, y - 14 + arm, 12, 25, 0xff2b1b18);
                rect(x + 18, y - 14 - arm, 12, 25, 0xff2b1b18);
                rect(x - 32, y + 7 + arm, 15, 10, 0xff51302a);
                rect(x + 18, y + 7 - arm, 15, 10, 0xff51302a);
                for (int i = 0; i < 3; i++) {
                    line(x - 29 + i * 4, y + 15 + arm, x - 33 + i * 5, y + 23 + arm,
                            0xff8a5c48);
                    line(x + 20 + i * 4, y + 15 - arm, x + 24 + i * 5, y + 23 - arm,
                            0xff8a5c48);
                }
                rect(x - 14, y + 10 + stomp, 10, 10, 0xff2b1b18);
                rect(x + 5, y + 10 - stomp, 10, 10, 0xff2b1b18);
                rect(x - 17, y + 18 + stomp, 14, 4, 0xff160e0c);
                rect(x + 4, y + 18 - stomp, 14, 4, 0xff160e0c);
                for (int i = 0; i < 5; i++) {
                    int cx = x - 24 + i * 12;
                    line(cx, y - 18 + stomp, cx + 3, y + 12, 0xff6a5a48);
                    dot(cx + 3, y + 12, 0xffa08a68);
                }
                if (monster.alert) {
                    fill(0x33ff5a2f);
                    g.drawCircle(x, y - 5, 35, p);
                    for (int i = 0; i < 6; i++) {
                        dot(x - 25 + i * 10, y + 22 - (int) ((now / 80 + i * 7) % 15),
                                0xffff7a3c);
                    }
                }
                break;
            }
            default:
                break;
        }
        if ((now / 180) % 2 == 0) {
            dot(x - 12, y - 4, 0xff8a332b);
            dot(x + 12, y - 3, 0xff8a332b);
        }
    }

    private void drawDetailedBanana() {
        int x = Math.round(px);
        int y = Math.round(py + (float) Math.sin(idleBob) * 1.2f);
        int walk = (int) (Math.sin(stepTime * 1.8f) * 2);
        int breath = (int) (Math.sin(idleBob * 0.7f) * 1.5f);
        int look = vx < -0.1f ? -1 : 1;
        rect(x - 12, y + 13, 25, 4, 0x99000000);
        line(x - 5, y + 6 + walk, x - 7 - walk, y + 14 + walk, 0xff33271f);
        line(x + 5, y + 6 - walk, x + 7 + walk, y + 14 - walk, 0xff33271f);
        rect(x - 11 - walk, y + 13 + walk, 9, 3, 0xff1a1410);
        rect(x + 3 + walk, y + 13 - walk, 9, 3, 0xff1a1410);
        int packX = x + look * 11;
        rect(packX - 7, y - 16, 14, 25, 0xff2a241c);
        rect(packX - 5, y - 14, 10, 21, 0xff4a4133);
        rect(packX - 4, y - 5, 8, 7, 0xff59483a);
        line(packX - 5, y - 12, packX + 5, y - 12, 0xff815019);
        dot(packX, y - 2, 0xffb18a50);
        rect(x - 4, y - 25 - breath, 9, 5, 0xff83501b);
        rect(x - 7, y - 21 - breath, 15, 5, 0xffbd7c20);
        rect(x - 10, y - 17 - breath, 21, 7, 0xffe6a91f);
        rect(x - 12, y - 11 - breath, 25, 9 + breath, 0xffffc928);
        rect(x - 12, y - 3, 24, 9, 0xffffd83b);
        rect(x - 9, y + 5, 18, 6, 0xffeab12a);
        rect(x - 6, y + 10, 12, 3, 0xffb87922);
        line(x - 11, y - 8, x - 15, y + 1, 0xffe8ad25);
        line(x + 11, y - 8, x + 15, y + 1, 0xffffcf35);
        line(x - 9, y - 15, x + 7, y - 13, 0xffffe36a);
        line(x - 10, y - 5, x + 8, y - 3, 0xffe0a020);
        dot(x - 7, y - 8, 0xffc78621);
        dot(x + 6, y - 1, 0xffc78621);
        dot(x - 3, y + 3, 0xffd79b24);
        int armSwing = (int) (Math.sin(stepTime * 1.8f) * 2);
        line(x - 11, y - 7, x - 17 - armSwing, y + 2, 0xffe8ad25);
        line(x + 11, y - 7, x + 17 + armSwing, y + 2, 0xffffcf35);
        for (int i = 0; i < 3; i++) {
            line(x - 17 - armSwing, y + 2, x - 20 - armSwing + i * 2, y + 6, 0xffd79b24);
            line(x + 17 + armSwing, y + 2, x + 20 + armSwing - i * 2, y + 6, 0xffd99c26);
        }
        boolean blink = (SystemClock.uptimeMillis() / 2400) % 6 == 0;
        if (blink) {
            line(x - 7, y - 12, x - 3, y - 12, 0xff211b17);
            line(x + 2, y - 12, x + 6, y - 12, 0xff211b17);
        } else {
            rect(x - 7, y - 14, 5, 5, 0xff211b17);
            rect(x + 2, y - 14, 5, 5, 0xff211b17);
            rect(x - 6, y - 13, 3, 3, 0xffffffff);
            rect(x + 3, y - 13, 3, 3, 0xffffffff);
            dot(x - 5 + look, y - 12, 0xff211b17);
            dot(x + 4 + look, y - 12, 0xff211b17);
        }
        line(x - 7, y - 16, x - 3, y - 15, 0xff8e541d);
        line(x + 2, y - 15, x + 6, y - 16, 0xff8e541d);
        if (running) {
            rect(x - 3, y - 7, 7, 3, 0xff71301e);
            dot(x - 2, y - 6, 0xffff9b62);
        } else {
            line(x - 3, y - 7, x + 3, y - 7, 0xff71301e);
            dot(x, y - 6, 0xff9c621f);
        }
        int mood = getSanityStage();
        if (mood <= 80) {
            line(x - 7, y - 17, x - 3, y - 15, 0xff5a2a14);
            line(x + 2, y - 15, x + 6, y - 17, 0xff5a2a14);
        }
        if (mood <= 50) {
            line(x - 3, y - 6, x, y - 8, 0xff71301e);
            line(x, y - 8, x + 3, y - 6, 0xff71301e);
            dot(x + 8, y - 10 + (int) ((SystemClock.uptimeMillis() / 150) % 4), 0xff9fe8ff);
        }
        if (mood <= 30) {
            line(x - 7, y - 13, x - 3, y - 11, 0xff211b17);
            line(x + 2, y - 11, x + 6, y - 13, 0xff211b17);
        }
        if (mood <= 15) {
            rect(x - 8, y - 15, 6, 6, 0xffffffff);
            rect(x + 2, y - 15, 6, 6, 0xffffffff);
            dot(x - 5 + look, y - 12, 0xff211b17);
            dot(x + 4 + look, y - 12, 0xff211b17);
            rect(x - 3, y - 8, 7, 5, 0xff71301e);
            rect(x - 2, y - 7, 5, 2, 0xff211b17);
        }
        if (mood <= 5) {
            rect(x - 9, y - 17, 18, 14, 0x66808078);
            rect(x - 7, y - 14, 5, 5, 0xff111111);
            rect(x + 2, y - 14, 5, 5, 0xff111111);
            dot(x - 5, y - 12, 0xffff3b3b);
            dot(x + 4, y - 12, 0xffff3b3b);
            line(x - 5, y - 9, x - 6, y - 2, 0xff8c1f28);
            line(x + 4, y - 9, x + 5, y - 2, 0xff8c1f28);
        }
        if (mood <= 0) {
            rect(x - 10, y - 18, 20, 16, 0x66303030);
            rect(x - 7, y - 14, 5, 5, 0xff000000);
            rect(x + 2, y - 14, 5, 5, 0xff000000);
            line(x - 4, y - 7, x + 4, y - 5, 0xff000000);
            line(x - 11, y - 8, x - 15, y + 3, 0xff83501b);
            line(x + 11, y - 8, x + 15, y + 3, 0xffbd7c20);
        }
        line(x - 8, y - 18, x - 5, y + 5, 0xff4a4133);
        line(x + 8, y - 18, x + 5, y + 5, 0xff4a4133);
        rect(x - 6, y + 1, 12, 5, 0xff4a4133);
        rect(x - 4, y + 2, 8, 2, 0xff6a5a44);
        if (lamp && battery > 0 && !hiding) {
            int fx = x + look * 18;
            rect(fx - 2, y - 2 - armSwing, 6, 3, 0xff59645a);
            dot(fx + look * 4, y - 1 - armSwing, 0xfffff0a0);
            dot(x + look * 7, y - 18 - breath, 0xfffff2a1);
        }
    }

    /** The player: a little banana in a backpack. Hand-drawn pixel by pixel. */
    private void drawBanana() {
        if (useDetailedPlayerModel) {
            drawDetailedBanana();
            return;
        }
        if (!usePixelPlayerModel) {
            drawBananaProcedural();
            return;
        }
        int direction = 0;
        if (Math.abs(vx) > Math.abs(vy) && Math.abs(vx) > 0.1f) {
            direction = vx < 0 ? 1 : 2;
        } else if (Math.abs(vy) > 0.1f) {
            direction = vy < 0 ? 3 : 0;
        }
        int frame = animFrame & 3;
        int bob = (int) (Math.sin(idleBob) * 1.2f);
        int ox = Math.round(px) - 20;
        int oy = Math.round(py) - 32 + bob;
        rect(Math.round(px) - 11, Math.round(py) + 11, 23, 4, 0x99000000);
        drawPixelSprite(PLAYER_SPRITES[direction][frame], ox, oy, PLAYER_PALETTE);
        if (lamp && battery > 0 && !hiding) {
            int fx = direction == 1 ? ox + 3 : ox + 36;
            dot(fx, oy + 24, 0xfffff0a0);
        }
    }

    private void drawBananaProcedural() {
        int x = Math.round(px);
        int y = Math.round(py + (float) Math.sin(idleBob) * 1.2f);
        int walk = (int) (Math.sin(stepTime * 1.8f) * 2);
        rect(x - 10, y + 11, 21, 4, 0x99000000);
        if (Math.abs(vx) + Math.abs(vy) > 0.1f && (animFrame % 2 == 0)) {
            dot(x - 13, y + 12, 0xff777866);
            dot(x + 12, y + 13, 0xff5d6657);
        }
        rect(x - 7, y + 7 + walk, 5, 5, 0xff33271f);
        rect(x + 3, y + 7 - walk, 5, 5, 0xff33271f);
        rect(x - 8, y + 10 + walk, 5, 1, 0xff9c7440);
        rect(x + 2, y + 10 - walk, 5, 1, 0xff9c7440);

        rect(x - 4, y - 23, 10, 4, 0xff83501b);
        rect(x - 7, y - 20, 14, 4, 0xffbd7c20);
        rect(x - 10, y - 16, 18, 6, 0xffe6a91f);
        rect(x - 12, y - 10, 21, 8, 0xffffc928);
        rect(x - 12, y - 2, 20, 8, 0xffffd83b);
        rect(x - 10, y + 6, 16, 6, 0xffeab12a);
        rect(x - 7, y + 11, 10, 3, 0xffb87922);

        rect(x - 7, y - 19, 4, 3, 0xffffe36a);
        rect(x - 10, y - 14, 3, 5, 0xffffe66b);
        rect(x - 11, y - 7, 2, 8, 0xffffe46a);
        rect(x - 9, y + 1, 2, 5, 0xffffe36a);
        rect(x - 6, y + 7, 3, 3, 0xffffd75a);
        rect(x + 6, y - 14, 2, 12, 0xffa9651c);
        rect(x + 7, y - 3, 2, 9, 0xffbd781d);
        rect(x + 4, y + 7, 3, 3, 0xffc78621);
        rect(x - 2, y - 22, 5, 2, 0xffffdf68);

        rect(x - 1, y - 28, 5, 6, 0xff536d31);
        rect(x + 1, y - 30, 4, 3, 0xff789544);
        rect(x - 4, y - 27, 4, 2, 0xff91a64b);
        rect(x + 8, y + 8, 5, 2, 0xff815019);
        rect(x + 11, y + 6, 3, 2, 0xff9d641d);

        rect(x - 15, y - 6, 4, 7, 0xffe8ad25);
        rect(x - 17, y, 4, 3, 0xffd79b24);
        rect(x + 8, y - 7, 5, 7, 0xffffcf35);
        rect(x + 12, y - 2, 4, 3, 0xffd99c26);
        rect(x + 7, y - 2, 3, 9, 0xff59483a);
        rect(x + 8, y, 2, 5, 0xffb18a50);
        rect(x + 5, y + 4, 4, 4, 0xff4a4133);

        boolean blink = (SystemClock.uptimeMillis() / 2600) % 5 == 0;
        rect(x - 7, y - 11, 5, 5, 0xff211b17);
        rect(x + 1, y - 11, 5, 5, 0xff211b17);
        if (blink) {
            rect(x - 6, y - 9, 3, 1, 0xffffffff);
            rect(x + 2, y - 9, 3, 1, 0xffffffff);
        } else {
            rect(x - 6, y - 10, 2, 2, 0xffffffff);
            rect(x + 2, y - 10, 2, 2, 0xffffffff);
        }
        dot(x - 3, y - 7, 0xff6b4324);
        dot(x + 4, y - 7, 0xff6b4324);
        rect(x - 7, y - 14, 5, 2, 0xff8e541d);
        rect(x + 1, y - 14, 5, 2, 0xff8e541d);
        rect(x - 3, y - 2, 6, 2, 0xff71301e);
        dot(x - 2, y - 1, 0xffff9b62);
        dot(x - 7, y + 3, 0xff9c621f);
        dot(x - 4, y + 5, 0xffa56b20);
        dot(x + 3, y + 2, 0xffa56b20);
        // Backpack pocket and straps.
        rect(x + 5, y + 2, 6, 6, 0xff4a4133);
        rect(x + 6, y + 3, 4, 2, 0xff6a5a44);
        line(x + 6, y - 2, x + 6, y + 2, 0xff2a241c);
        line(x - 6, y - 2, x - 6, y + 2, 0xff2a241c);
        // Boot soles and laces.
        rect(x - 8, y + 11 + walk, 5, 1, 0xff1a1410);
        rect(x + 2, y + 11 - walk, 5, 1, 0xff1a1410);
        dot(x - 6, y + 8 + walk, 0xffd8b88a);
        dot(x + 4, y + 8 - walk, 0xffd8b88a);
        // Peel segments.
        line(x - 10, y - 4, x + 8, y - 4, 0xffe0a020);
        line(x - 9, y + 4, x + 7, y + 4, 0xffe0a020);
        // Angry brows when running.
        if (running) {
            line(x - 7, y - 14, x - 3, y - 12, 0xff5a2a14);
            line(x + 5, y - 14, x + 1, y - 12, 0xff5a2a14);
        }
        if ((animFrame & 1) == 0) dot(x - 8, y - 15, 0xfffff2a1);
        // Swinging arms while walking.
        int armSwing = (int) (Math.sin(stepTime * 1.8f) * 2);
        rect(x - 16, y - 4 + armSwing, 3, 6, 0xffe8ad25);
        rect(x + 11, y - 5 - armSwing, 3, 6, 0xffffcf35);
        // Flashlight in the right hand.
        if (lamp && battery > 0) {
            rect(x + 13, y - 3 - armSwing, 6, 3, 0xff59645a);
            dot(x + 19, y - 2 - armSwing, 0xfffff0a0);
        }
        // Sweat drop when the monster is near.
        if (monster.alert) dot(x + 8, y - 16 + (int) ((SystemClock.uptimeMillis() / 150) % 4), 0xff9fe8ff);
    }

    private void drawAmbientFx(long now) {
        if (monster.alert && state == ST_PLAY) {
            text("!", (int) monster.x - 2, (int) monster.y - 33, 10, 0xffff5948);
        }
        if (monster.state == 3 && state == ST_PLAY) {
            text("?", (int) monster.x - 2, (int) monster.y - 33, 10, 0xffffd36a);
        }
        if (noise > 0.03f && !hiding) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1);
            for (int i = 0; i < 3; i++) {
                int radius = 10 + i * 10 + (int) ((now / 90) % 9);
                int alpha = (int) (30 + noise * 75) / (i + 1);
                p.setColor((alpha << 24) | 0x7f9a78);
                g.drawCircle(px, py, radius, p);
            }
            p.setStyle(Paint.Style.FILL);
        }
        for (int i = 0; i < 5; i++) {
            int x = (int) monster.x - ((i * 7) % 19) - 5;
            int y = (int) monster.y + 10 + (i % 2) * 3;
            rect(x, y, 3, 2, 0xff242b25);
            dot(x + 1, y, 0xff5a5140);
        }
        if (monster.alert) {
            int puff = (int) (monster.pulse * 3) % 4;
            dot((int) monster.x - 14 - puff, (int) monster.y + 12, 0x554a4438);
            dot((int) monster.x + 12 + puff, (int) monster.y + 12, 0x554a4438);
        }
        if (hiding) textShadow("ТЫ В УКРЫТИИ — НЕ ШУМИ", 150, 56, 8, 0xffa9d9a1);
        else if (monster.alert && state == ST_PLAY) {
            textShadow("ОПАСНОСТЬ: ОН ЗНАЕТ, ГДЕ ТЫ", 132, 55, 7, 0xffff8a75);
        }
    }

    private void drawWallVisibilityOverlay(long now) {
        int edge = (0x88 << 24) | (level.wallColor(3) & 0x00ffffff);
        int highlight = (0xaa << 24) | (level.wallColor(2) & 0x00ffffff);
        for (float[] wall : WALLS) {
            int x = Math.round(wall[0]), y = Math.round(wall[1]);
            int w = Math.round(wall[2] - wall[0]), h = Math.round(wall[3] - wall[1]);
            rect(x, y, w, 2, highlight);
            rect(x, y, 2, h, edge);
            rect(x, y + h - 2, w, 2, 0x66000000);
            rect(x + w - 2, y, 2, h, 0x66000000);
            for (int yy = y + 5; yy < y + h - 4; yy += 9) {
                dot(x + 3, yy, edge);
                dot(x + w - 4, yy + 2, edge);
            }
        }
        rect(18, 58, 462, 2, highlight);
        rect(18, 58, 2, 196, edge);
        rect(478, 58, 2, 196, edge);
        rect(18, 252, 462, 2, 0x66000000);
    }

    private void drawDarkness(long now) {
        int layer = g.saveLayer(18, 58, 480, 254, null);
        fill((Math.min(level.darkness, 0xbf) << 24) | 0x000000);
        g.drawRect(18, 58, 480, 254, p);

        if (lamp && battery > 0 && !hiding) {
            float dx = right ? 1 : left ? -1 : 0;
            float dy = down ? 1 : up ? -1 : 0;
            if (dx == 0 && dy == 0) { dx = 0.45f; dy = 0.15f; }
            float length = (float) Math.sqrt(dx * dx + dy * dy);
            dx /= length; dy /= length;
            float cx = px + dx * 22, cy = py + dy * 18;

            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
            p.setColor(Color.WHITE);
            g.drawCircle(px, py, 29, p);
            g.drawCircle(cx + dx * 12, cy + dy * 12, 48, p);
            g.drawCircle(cx + dx * 31, cy + dy * 31, 39, p);
            g.drawCircle(cx + dx * 53, cy + dy * 53, 27, p);
            g.drawCircle(cx + dx * 69, cy + dy * 69, 15, p);
            p.setXfermode(null);
        } else if (!hiding) {
            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
            p.setColor(Color.WHITE);
            g.drawCircle(px, py, 19, p);
            p.setXfermode(null);
        }
        // Torch light pools and the open portal glow through the darkness.
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        p.setColor(Color.WHITE);
        for (int i = 0; i < 2; i++) {
            int tx = i == 0 ? 70 : 410;
            int flick = 20 + (int) (Math.sin(now / 90.0 + i * 2) * 3);
            g.drawCircle(tx, 74, flick, p);
        }
        if (hasItem && puzzleSolved) {
            g.drawCircle(256, 82, 26, p);
        }
        if (now < flareUntil) {
            g.drawCircle((int) flareX, (int) flareY, 34, p);
        }
        p.setXfermode(null);
        g.restoreToCount(layer);

        rect(18, 58, 462, 2, 0x55000000);
        rect(18, 252, 462, 2, 0x66000000);
        rect(18, 58, 2, 196, 0x66000000);
        rect(478, 58, 2, 196, 0x66000000);
    }

    // ------------------------------------------------------------------
    // HUD, inventory, puzzle panels and state overlays
    // ------------------------------------------------------------------

    private void drawSanityBrain(int x, int y, long now) {
        String[] rows = {".aa.aa.", "aaaaaaa", "aaaaaaa", ".aaaaa.", "..a.a.."};
        int total = 0;
        for (String row : rows) for (int i = 0; i < row.length(); i++) if (row.charAt(i) != '.') total++;
        int filled = (int) Math.round(total * clamp(sanity / 100, 0, 1));
        int color = sanity > 50 ? 0xffd46a7a : sanity > 15 ? 0xffc43b3b : 0xffff3b3b;
        int index = 0;
        for (int row = 0; row < rows.length; row++) {
            for (int col = 0; col < rows[row].length(); col++) {
                if (rows[row].charAt(col) == '.') continue;
                rect(x + col * 2, y + row * 2, 2, 2, index < filled ? color : 0xff252a28);
                index++;
            }
        }
        text(String.valueOf(Math.round(sanity)), x + 17, y + 9, 6, color);
        if (nightmare && (now / 200) % 2 == 0) line(x - 1, y - 1, x + 15, y + 11, 0xffff3b3b);
    }

    private void drawHallucinations(long now) {
        int stage = getSanityStage();
        int count = stage == 0 ? 6 : stage == 5 ? 4 : 2;
        for (int i = 0; i < count; i++) {
            int hx = 55 + (i * 97 + levelIndex * 31 + (int) (now / 1100)) % 365;
            int hy = 88 + (i * 43) % 92;
            int alpha = 35 + i * 8;
            fill((alpha << 24) | 0x101010);
            g.drawCircle(hx, hy - 8, 13, p);
            rect(hx - 5, hy - 20, 10, 24, (alpha << 24) | 0x101010);
            dot(hx - 3, hy - 11, (alpha << 24) | 0xff3b3b);
            dot(hx + 3, hy - 11, (alpha << 24) | 0xff3b3b);
            line(hx - 5, hy + 3, hx - 12, hy + 14, (alpha << 24) | 0x101010);
            line(hx + 5, hy + 3, hx + 12, hy + 14, (alpha << 24) | 0x101010);
        }
    }

    private void drawSanityEffects(long now) {
        int stage = getSanityStage();
        if (stage == 100) return;
        if (stage == 80) {
            for (int i = 0; i < 12; i++) {
                int x = 30 + (i * 41 + (int) (now / 120)) % 420;
                int y = 70 + (i * 29) % 150;
                dot(x, y, 0x33d8d0b8);
            }
            if ((now / 900) % 4 == 0) textShadow("ШШШ...", 190, 150, 7, 0x88a4a58a);
        } else if (stage == 50) {
            for (int i = 0; i < 6; i++) {
                int x = 48 + i * 76;
                int fall = (int) ((now / 100 + i * 13) % 48);
                rect(x, 58, 1, 3, 0xff6f1620);
                dot(x, 62 + fall, 0xffb52b35);
            }
        } else if (stage == 30) {
            for (int i = 0; i < 6; i++) {
                if ((now / 500 + i) % 4 == 0) continue;
                int x = 45 + (i * 83 + levelIndex * 17) % 390;
                int y = 75 + (i * 29) % 110;
                fleshEye(x, y, 3, now, i + levelIndex);
            }
        } else if (stage == 15) {
            drawHallucinations(now);
            for (int i = 0; i < 4; i++) {
                int x = 35 + (i * 101 + (int) (now / 90)) % 390;
                rect(x, 82 + i * 27, 28, 1, 0x334ad2e0);
            }
        } else if (stage == 5) {
            drawHallucinations(now);
            int alpha = 20 + (int) (Math.sin(now / 100.0) * 10 + 10);
            rect(18, 58, 462, 5, alpha << 24);
            rect(18, 248, 462, 5, alpha << 24);
            rect(18, 58, 5, 196, alpha << 24);
            rect(475, 58, 5, 196, alpha << 24);
            if ((now / 700) % 3 == 0) textShadow("НЕ ДОВЕРЯЙ ТЕНЯМ", 142, 158, 8, 0xffd46a6a);
        } else {
            rect(18, 58, 462, 196, 0x33000000);
            for (int i = 0; i < 10; i++) {
                int x = 38 + (i * 71 + levelIndex * 13) % 400;
                int y = 72 + (i * 37) % 150;
                fleshEye(x, y, 4, now, i + 40);
            }
            textShadow("0% — ТЫ УЖЕ НЕ ТОЙ", 132, 174, 9, 0xffff3b3b);
        }
    }

    private void drawHUD(long now) {
        rect(0, 0, 480, 20, 0xff090e0c);
        rect(0, 19, 480, 1, level.wallColor(3));
        drawSanityBrain(196, 3, now);
        textShadow("WALLBANNON2", 7, 14, 9, 0xfff0edcf);
        textShadow("УР. " + (levelIndex + 1), 132, 14, 8,
                monster.alert ? 0xffff7869 : 0xffc0c7ad);
        text("БАТАРЕЯ", 374, 8, 6, 0xffe0ddc4);
        rect(374, 11, 88, 6, 0xff343c35);
        rect(375, 12, (int) (86 * clamp(battery / 100, 0, 1)), 4,
                battery > 25 ? 0xffa4c96b : 0xffe05a49);
        if (battery < 25 && (now / 300) % 2 == 0) {
            line(373, 10, 463, 10, 0xffff5a4a);
            line(373, 18, 463, 18, 0xffff5a4a);
        }
        for (int i = 0; i < 3; i++) drawHeart(262 + i * 18, 5, i < health);
        rect(316, 3, 14, 14, cameraMode ? 0xff66885c : 0xff1a2821);
        rect(319, 6, 8, 7, 0xffe0dfc5);
        dot(323, 9, cameraMode ? 0xffff5a4a : 0xff34483b);
        // Pause and mute buttons.
        rect(352, 3, 14, 14, 0xff1a2821);
        rect(356, 6, 2, 8, 0xffe0dfc5);
        rect(361, 6, 2, 8, 0xffe0dfc5);
        rect(330, 3, 14, 14, 0xff1a2821);
        rect(333, 7, 3, 6, 0xffe0dfc5);
        rect(336, 6, 2, 8, 0xffe0dfc5);
        if (muted) {
            line(339, 6, 343, 13, 0xffff5a4a);
            line(343, 6, 339, 13, 0xffff5a4a);
        }

        textShadow(hasItem ? "ПРЕДМЕТ: " + level.itemName : "ПРЕДМЕТ: НЕ НАЙДЕН", 8, 32, 7,
                hasItem ? 0xffa9d987 : 0xffffd36a);
        int puzzleTotal = puzzles == null ? 1 : puzzles.length;
        textShadow("МЕХАНИЗМЫ: " + solvedPuzzleCount() + "/" + puzzleTotal, 8, 43, 7,
                puzzleSolved ? 0xff8bd58b : 0xffdc7967);
        textShadow("ЗАПИСКИ: " + notes, 374, 32, 7, 0xffc0c7ad);
        int nextPuzzle = nextUnsolvedPuzzle();
        String objective = !hasItem ? "ЦЕЛЬ: НАЙТИ " + level.itemName
                : !puzzleSolved ? "ЦЕЛЬ: МЕХАНИЗМ " + (nextPuzzle >= 0 ? nextPuzzle + 1 : 1)
                : "ЦЕЛЬ: ВОЙТИ В ПОРТАЛ";
        textShadow(objective, 196, 43, 7, level.accent);

        rect(0, 214, 480, 56, 0x3308100d);
        rect(0, 214, 480, 1, level.wallColor(3));
        text("ШУМ", 8, 211, 5, noise > 0.65f ? 0xffff7869 : 0xffa9b29c);
        rect(32, 205, 64, 4, 0xff343c35);
        rect(33, 206, (int) (62 * clamp(noise, 0, 1)), 2,
                noise > 0.65f ? 0xffff5a49 : 0xffa4c96b);

        fill(0x6c070d0b);
        g.drawCircle(54, 240, 25, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2);
        p.setColor(0xff89947a);
        g.drawCircle(54, 240, 23, p);
        p.setStyle(Paint.Style.FILL);
        line(54, 219, 54, 261, 0xff465348);
        line(33, 240, 75, 240, 0xff465348);
        float knobX = joystickActive ? 54 + joyX * 15 : 54;
        float knobY = joystickActive ? 240 + joyY * 15 : 240;
        fill(0xff697b60);
        g.drawCircle(knobX, knobY, 9, p);
        fill(0xffd0d4ae);
        g.drawCircle(knobX - 2, knobY - 2, 2, p);

        actionButton(112, 220, 181, 243, "ПРЯТАТЬ", hiding);
        actionButton(187, 220, 252, 243, "БЕГ", runHeld);
        actionButton(258, 220, 323, 243, "СВЕТ", lamp);
        actionButton(329, 220, 394, 243, "СУМКА", bag);
        actionButton(400, 220, 474, 243, "ДЕЙСТВИЕ", false);

        if (interactionHint && !bag && state == ST_PLAY
                && (puzzle == null || !puzzle.active) && now >= noticeEnd) {
            textShadow(contextHint(), 116, 204, 7, 0xffd4d5b7);
        }
        if (now < noticeEnd && state == ST_PLAY) {
            rect(54, 22, 372, 26, 0xec080f0c);
            rect(54, 22, 372, 1, level.accent);
            textShadow(notice, 61, 40, 8, 0xffffedc9);
        }
        drawCodeHint();
        drawRadar(now);
    }

    private void drawCodeHint() {
        Puzzle codePuzzle = findCodePuzzle();
        if (state != ST_PLAY || bag || paused || codePuzzle == null || !noteFound) return;
        rect(250, 22, 176, 14, 0xe8080f0c);
        rect(250, 22, 176, 1, level.accent);
        if (codePuzzle.isDecode()) {
            textShadow("ШИФР: " + codePuzzle.encodedCodeText() + "  -3", 258, 33, 7, 0xffffedc9);
        } else {
            textShadow("КОД: " + codePuzzle.codeText(), 258, 33, 8, 0xffffedc9);
        }
    }

    private void actionButton(int x, int y, int r, int b, String label, boolean active) {
        rect(x + 1, y + 2, r - x, b - y, 0x66070b09);
        rect(x, y, r - x, b - y, active ? 0xaa66885c : 0x801a2821);
        rect(x + 2, y + 2, r - x - 4, b - y - 4, active ? 0xaa405c42 : 0x8034483c);
        line(x + 3, y + 3, r - 4, y + 3, 0xffa0aa86);
        line(x + 3, b - 4, r - 4, b - 4, 0xff18231d);
        int size = label.length() > 7 ? 7 : 9;
        p.setTextSize(size * 1.2f);
        float width = p.measureText(label);
        textShadow(label, (int) (x + ((r - x) - width) / 2), y + 16, size, 0xfffff1d5);
    }

    private void button(int x, int y, int w, int h, String label) {
        rect(x, y, w - x, h - y, 0xff101916);
        rect(x + 1, y + 1, w - x - 2, h - y - 2, 0xff39483f);
        line(x + 2, y + 2, w - 3, y + 2, 0xff78836d);
        int size = label.length() > 12 ? 7 : 10;
        text(label, x + 8, y + ((h - y) + size) / 2 - 1, size, 0xffe0dfc5);
    }

    private void drawCameraOverlay(long now) {
        rect(18, 58, 462, 156, 0x55000000);
        box(60, 68, 360, 132, 0xaa101914, 0xff78806a);
        line(68, 76, 92, 76, 0xffff5a4a);
        line(68, 76, 68, 92, 0xffff5a4a);
        line(412, 76, 388, 76, 0xffff5a4a);
        line(412, 76, 412, 92, 0xffff5a4a);
        textShadow("КАМЕРА / БЕСТИАРИЙ", 76, 86, 9, 0xfff0edcf);
        if ((now / 400) % 2 == 0) dot(398, 82, 0xffff5a4a);
        Monster target = nearestMonster();
        if (target != null && !target.isDead(now) && target.distanceTo(px, py) < 190) {
            text("В КАДРЕ: " + Bestiary.name(target.getKind()), 76, 102, 7, 0xffffd36a);
        } else {
            text("В КАДРЕ НЕТ МОНСТРА", 76, 102, 7, 0xffa9b29c);
        }
        text("СОБРАНО: " + Bestiary.count(bestiaryMask) + "/" + Bestiary.COUNT
                + "   ФОТО: " + photos, 76, 116, 7, 0xffa9d987);
        for (int i = 0; i < Bestiary.COUNT; i++) {
            int column = i / 6;
            int row = i % 6;
            boolean found = Bestiary.has(bestiaryMask, i);
            text((found ? "+ " : "- ") + Bestiary.name(i), 76 + column * 166, 132 + row * 10,
                    5, found ? 0xffd5d9bd : 0xff5a6a5a);
        }
        text("ДЕЙСТВИЕ — ФОТО   КАМЕРА — ВЫХОД", 76, 192, 6, 0xffffedc9);
    }

    private void drawInventory() {
        rect(75, 30, 330, 220, 0xd9000000);
        rect(82, 34, 316, 212, 0xff78806a);
        rect(84, 36, 312, 208, 0xff101914);
        rect(88, 40, 304, 200, 0xff202b24);
        rect(91, 43, 298, 194, 0xff151e19);
        text("РЮКЗАК / УРОВЕНЬ " + (levelIndex + 1), 105, 63, 12, 0xfff0e8c9);
        box(360, 44, 28, 23, 0xff34483b, 0xffaab28e);
        text("X", 370, 61, 13, 0xfffff0cf);
        line(101, 71, 379, 71, 0xff7c876c);

        inventorySlot(103, 80, level.itemName, hasItem, "ПРЕДМЕТ УРОВНЯ");
        inventorySlot(103, 106, "МЕХАНИЗМЫ: " + solvedPuzzleCount() + "/" + (puzzles == null ? 1 : puzzles.length),
                puzzleSolved, "РЕШИ ВСЕ ТЕРМИНАЛЫ УРОВНЯ");
        inventorySlot(103, 132, "ЗАПИСКИ: " + notes, true, "ПОДСКАЗКИ УРОВНЯ");
        inventorySlot(103, 158, "БАТАРЕЯ x" + batteries, batteries > 0, "НАЖМИ — ЗАРЯДИТЬ ФОНАРЬ");
        inventorySlot(103, 184, "ФАКЕЛ x" + flares, flares > 0, "НАЖМИ — ОТВЛЕЧЬ МОНСТРА");
        if (batteries > 0) {
            rect(110, 162, 10, 5, 0xffa4c96b);
            rect(120, 163, 2, 3, 0xffa4c96b);
        }
        if (flares > 0) {
            rect(110, 188, 3, 8, 0xff815019);
            dot(112, 186, 0xffff5a2f);
        }
        rect(100, 214, 280, 1, 0xff52604e);
        text("БЕСТИАРИЙ: " + Bestiary.count(bestiaryMask) + "/" + Bestiary.COUNT
                + "   ФОТО: " + photos, 104, 225, 7, 0xffd5d9bd);
        text("X ИЛИ СУМКА — ЗАКРЫТЬ", 104, 240, 6, 0xffa9b29c);
    }

    private void inventorySlot(int x, int y, String name, boolean obtained, String description) {
        rect(x, y, 274, 24, 0xff0b120e);
        rect(x + 1, y + 1, 272, 22, 0xff29372d);
        rect(x + 4, y + 4, 15, 15, obtained ? 0xffa7a66c : 0xff424b40);
        if (obtained) {
            rect(x + 8, y + 7, 7, 2, 0xfff1d27c);
            rect(x + 10, y + 9, 2, 6, 0xfff1d27c);
        } else text("?", x + 8, y + 16, 10, 0xff9ba18a);
        text(name, x + 26, y + 11, 8, obtained ? 0xffeee4bd : 0xff8b9584);
        text(obtained ? "ЕСТЬ" : "НЕТ", x + 230, y + 10, 7,
                obtained ? 0xffa9d987 : 0xffd47b68);
        text(description, x + 26, y + 20, 5, 0xffa9b29c);
    }

    // ---------------- Puzzle panel ----------------

    private void drawPuzzleOrgan(int type, int x, int y) {
        switch (type % 4) {
            case 0:
                fill(0xff8c1f28);
                g.drawCircle(x - 3, y - 2, 5, p);
                g.drawCircle(x + 3, y - 2, 5, p);
                rect(x - 7, y - 1, 14, 6, 0xff8c1f28);
                line(x, y + 4, x, y + 9, 0xffd8cba0);
                dot(x - 2, y - 3, 0xffd46a6a);
                break;
            case 1:
                fill(0xff6a7a45);
                g.drawCircle(x - 4, y, 5, p);
                g.drawCircle(x + 4, y, 5, p);
                rect(x - 1, y - 8, 2, 8, 0xffd8cba0);
                line(x - 7, y + 4, x + 7, y + 4, 0xff3a4a28);
                break;
            case 2:
                fill(0xffd8cba0);
                g.drawCircle(x, y, 7, p);
                fill(0xff3a6a78);
                g.drawCircle(x, y, 4, p);
                fill(0xff050505);
                g.drawCircle(x, y, 2, p);
                dot(x - 2, y - 2, 0xffffffff);
                break;
            default:
                fill(0xffa46a78);
                g.drawCircle(x - 4, y - 2, 5, p);
                g.drawCircle(x + 4, y - 2, 5, p);
                g.drawCircle(x, y + 3, 5, p);
                line(x - 6, y, x + 6, y, 0xff5a2a38);
                line(x, y - 7, x, y + 7, 0xff5a2a38);
                break;
        }
    }

    private void drawPuzzlePanel(long now) {
        rect(0, 0, 480, 270, 0xb8000000);
        box(60, 30, 360, 210, 0xff101914, level.wallColor(3));
        rect(60, 30, 360, 2, level.accent);
        for (int sy = 34; sy < 236; sy += 4) rect(62, sy, 356, 1, 0x14000000);
        if ((now / 500) % 2 == 0) rect(414, 36, 4, 4, level.accent);
        text("ESC", 68, 228, 6, 0xff5a6a5a);

        if (puzzle.isCode() || puzzle.isDecode()) {
            text(puzzle.isDecode() ? "РАСШИФРОВКА" : "КОДОВЫЙ ЗАМОК", 150, 50, 11, 0xfff0e8c9);
            if (puzzle.isDecode()) {
                text("ЗАШИФРОВАНО: " + puzzle.encodedCodeText() + " — ВЫЧТИ 3 ИЗ КАЖДОЙ ЦИФРЫ",
                        82, 64, 6, 0xffa9b29c);
            } else {
                text(level.puzzleHint, 82, 64, 6, 0xffa9b29c);
            }
            for (int i = 0; i < 4; i++) {
                int cx = 167 + i * 40;
                smallButton(cx, 76, 26, 16, "+", i);
                box(cx, 96, 26, 26, 0xff1c2822, level.wallColor(3));
                rect(cx + 2, 98, 22, 2, 0xff3c4a40);
                text(String.valueOf(puzzle.entry[i]), cx + 9, 115, 14, 0xffffedc9);
                smallButton(cx, 126, 26, 16, "-", 4 + i);
            }
            bigButton(150, 160, 330, 182, "ОТКРЫТЬ", Puzzle.BTN_ENTER);
        } else if (puzzle.isMaze()) {
            text("ЛАБИРИНТ", 170, 50, 11, 0xfff0e8c9);
            text("ДОЙДИ ДО ЗЕЛЁНОГО ВЫХОДА", 105, 66, 6, 0xffa9b29c);
            MazeLogic maze = puzzle.mazeLogic();
            int mx = 90, my = 82, cell = 22;
            for (int yy = 0; yy < MazeLogic.SIZE; yy++) {
                for (int xx = 0; xx < MazeLogic.SIZE; xx++) {
                    int gx = mx + xx * cell, gy = my + yy * cell;
                    rect(gx, gy, cell - 1, cell - 1, (xx + yy) % 2 == 0 ? 0xff1c2822 : 0xff18221d);
                    int walls = maze.wall(xx, yy);
                    if ((walls & MazeLogic.WALL_N) != 0) line(gx, gy, gx + cell - 1, gy, 0xffa9b29c);
                    if ((walls & MazeLogic.WALL_E) != 0) line(gx + cell - 1, gy, gx + cell - 1, gy + cell - 1, 0xffa9b29c);
                    if ((walls & MazeLogic.WALL_S) != 0) line(gx, gy + cell - 1, gx + cell - 1, gy + cell - 1, 0xffa9b29c);
                    if ((walls & MazeLogic.WALL_W) != 0) line(gx, gy, gx, gy + cell - 1, 0xffa9b29c);
                    if (xx == MazeLogic.SIZE - 1 && yy == MazeLogic.SIZE - 1) {
                        rect(gx + 6, gy + 6, 9, 9, 0xff6ad2a0);
                    }
                    if (xx == maze.x() && yy == maze.y()) {
                        rect(gx + 7, gy + 7, 7, 7, 0xffe0a020);
                        dot(gx + 9, gy + 8, 0xfffff2a1);
                    }
                }
            }
            smallButton(280, 76, 64, 18, "^", MazeLogic.UP);
            smallButton(280, 100, 64, 18, ">", MazeLogic.RIGHT);
            smallButton(280, 124, 64, 18, "v", MazeLogic.DOWN);
            smallButton(280, 148, 64, 18, "<", MazeLogic.LEFT);
            text("ST -> EXIT", 90, 204, 5, 0xffa9b29c);
        } else if (puzzle.isValves()) {
            text("ВЕНТИЛИ ДАВЛЕНИЯ", 140, 50, 11, 0xfff0e8c9);
            text("ЦЕЛЬ: " + puzzle.targetValve(0) + " - " + puzzle.targetValve(1)
                    + " - " + puzzle.targetValve(2), 170, 68, 8, level.accent);
            for (int i = 0; i < 3; i++) {
                int cx = 150 + i * 90;
                fill(level.wallColor(1));
                g.drawCircle(cx, 110, 18, p);
                fill(0xff101914);
                g.drawCircle(cx, 110, 13, p);
                text(String.valueOf(puzzle.valves[i]), cx - 4, 116, 12, 0xffffedc9);
                for (int s = 0; s < 4; s++) {
                    double a = puzzle.valves[i] * Math.PI / 2 + s * Math.PI / 2;
                    line(cx, 110, cx + (int) (Math.cos(a) * 12), 110 + (int) (Math.sin(a) * 12), level.accent);
                }
                rect(cx - 14, 162, 28, 4, 0xff101914);
                rect(cx - 14, 162, 7 * puzzle.valves[i], 4, level.accent);
                smallButton(cx - 18, 140, 36, 20, "+", i);
            }
            text("КАЖДЫЙ + ЦИКЛИТ ДАВЛЕНИЕ 0-1-2-3", 118, 176, 6, 0xffa9b29c);
        } else if (puzzle.isSimon()) {
            text("ПОСЛЕДОВАТЕЛЬНОСТЬ", 132, 50, 11, 0xfff0e8c9);
            text(puzzle.simonStatus(), 140, 68, 8,
                    puzzle.awaitingInput() ? 0xffa9d987 : 0xffffd36a);
            int lit = puzzle.litTile();
            for (int i = 0; i < 4; i++) {
                int tx = 180 + (i % 2) * 60, ty = 84 + (i / 2) * 44;
                boolean on = lit == i;
                int[] tileColors = {0xffd25a4a, 0xff5aa0d2, 0xff7ac85a, 0xffd2a04a};
                if (on) {
                    fill(0x33ffffff);
                    g.drawCircle(tx + 22, ty + 17, 26 + (int) (Math.sin(now / 90.0) * 3), p);
                }
                rect(tx, ty, 44, 34, on ? tileColors[i] : 0xff1c2822);
                rect(tx + 2, ty + 2, 40, 30, on ? 0xfffff0c0 : 0xff2c3a32);
                rect(tx + 2, ty + 2, 40, 2, on ? 0xffffffff : 0xff3c4a40);
                text(String.valueOf(i + 1), tx + 18, ty + 22, 12,
                        on ? 0xff101914 : 0xff8b9584);
            }
            text("НАЖМИ ПЛИТКИ В ТОМ ЖЕ ПОРЯДКЕ", 118, 176, 6, 0xffa9b29c);
        } else if (puzzle.isFuses()) {
            text("ЩИТОК ПРЕДОХРАНИТЕЛЕЙ", 125, 50, 11, 0xfff0e8c9);
            text("КАЖДЫЙ ТУМБЛЕР ПЕРЕКЛЮЧАЕТ СОСЕДЕЙ", 105, 66, 6, 0xffa9b29c);
            for (int i = 0; i < 5; i++) {
                int fx = 95 + i * 58;
                boolean on = puzzle.fuseOn[i];
                box(fx, 84, 42, 58, 0xff15231c, level.wallColor(3));
                rect(fx + 7, 92, 28, 24, on ? level.accent : 0xff26332c);
                rect(fx + 9, 94, 24, 3, on ? 0xfffff0c0 : 0xff3c4a40);
                text(on ? "ON" : "OFF", fx + 10, 111, 8,
                        on ? 0xff101914 : 0xff8b9584);
                for (int b = 0; b < 3; b++) {
                    dot(fx + 12 + b * 7, 124, on ? 0xffffd36a : 0xff46544a);
                }
                smallButton(fx, 150, 42, 20, "ТУР", i);
                if (i < 4) line(fx + 42, 113, fx + 58, 113, 0xff52665b);
            }
            text("ВКЛЮЧИ ВСЕ 5: " + puzzle.fuseCount() + "/5", 170, 180, 7,
                    puzzle.fuseCount() == 5 ? 0xffa9d987 : 0xffa9b29c);
        } else if (puzzle.isCircuit()) {
            text("ВРАЩЕНИЕ ТРУБ", 145, 50, 11, 0xfff0e8c9);
            text("СОВПАДИ ПОВОРОТЫ С ЦЕЛЬЮ", 125, 66, 6, 0xffa9b29c);
            for (int i = 0; i < 4; i++) {
                int cx = 100 + i * 70;
                text("ЦЕЛЬ " + puzzle.pipeTarget(i), cx + 5, 82, 6, level.accent);
                box(cx, 90, 50, 48, 0xff15231c, level.wallColor(3));
                int rotation = puzzle.pipes[i];
                line(cx + 25, 114, cx + 25, 94, level.accent);
                line(cx + 25, 114, cx + 45, 114, level.accent);
                line(cx + 25, 114, cx + 25, 134, level.accent);
                line(cx + 25, 114, cx + 5, 114, level.accent);
                if (rotation == 1) line(cx + 25, 94, cx + 45, 114, 0xffd8f4ff);
                if (rotation == 2) line(cx + 45, 114, cx + 25, 134, 0xffd8f4ff);
                if (rotation == 3) line(cx + 25, 134, cx + 5, 114, 0xffd8f4ff);
                dot(cx + 25, 114, 0xfffff0c0);
                smallButton(cx, 148, 50, 20, "+", i);
                smallButton(cx, 172, 50, 16, "-", 4 + i);
            }
        } else if (puzzle.isRunes()) {
            text("РУННЫЙ ЗАМОК", 155, 50, 11, 0xfff0e8c9);
            text("ЦЕЛЬ СВЕРХУ — ПОВТОРИ ЗНАЧЕНИЯ", 125, 66, 6, 0xffa9b29c);
            for (int i = 0; i < 5; i++) {
                int rx = 95 + i * 58;
                text("ЦЕЛЬ " + puzzle.runeSymbol(puzzle.runeTarget(i)), rx + 2, 82, 6, level.accent);
                box(rx, 92, 42, 40, 0xff1c2822, level.wallColor(3));
                text(puzzle.runeSymbol(puzzle.runes[i]), rx + 10, 118, 11, 0xffffedc9);
                smallButton(rx, 140, 42, 20, "+", i);
            }
            text("КАЖДЫЙ + ЦИКЛИТ РУНЫ 0-5", 135, 176, 6, 0xffa9b29c);
        } else if (puzzle.isOrgans()) {
            text("СОЕДИНИ ОРГАНЫ", 150, 50, 11, 0xfff0e8c9);
            text("СЛЕВА, ПОТОМ СПРАВА ОДИНАКОВОЙ ФОРМЫ", 100, 66, 6, 0xffa9b29c);
            int[] organColors = {0xffd25a4a, 0xff7ac85a, 0xff5aa0d2, 0xffd2a04a};
            for (int i = 0; i < 4; i++) {
                int wy = 80 + i * 24;
                boolean selected = puzzle.selectedWire == i;
                rect(110, wy, 50, 18, selected ? 0xfff0e8c9 : 0xff1c2822);
                drawPuzzleOrgan(i, 135, wy + 9);
                rect(320, wy, 50, 18, 0xff1c2822);
                drawPuzzleOrgan(puzzle.rightColors[i], 345, wy + 9);
                if (puzzle.linkedLeft[i]) line(160, wy + 9, 320, wy + 9, organColors[i]);
            }
            text("СОЕДИНЕНО: " + puzzle.linkedCount() + "/4", 200, 180, 7, 0xffa9b29c);
        } else if (puzzle.isPulse()) {
            text("ОСТАНОВИ СЕРДЦЕ", 155, 50, 11, 0xfff0e8c9);
            text("НАЖМИ ЦЕЛЬ, КОГДА МЕТКА НА НЁМ", 105, 66, 6, 0xffa9b29c);
            int marker = puzzle.pulsePosition(now);
            for (int i = 0; i < 5; i++) {
                int cx = 100 + i * 70;
                boolean target = i == puzzle.pulseTarget();
                box(cx - 22, 86, 44, 46, 0xff1c2822,
                        target ? level.accent : level.wallColor(3));
                drawPuzzleOrgan(i % 4, cx, 108);
                smallButton(cx - 22, 140, 44, 20, String.valueOf(i + 1), i);
            }
            int markerX = 100 + marker * 70;
            line(markerX, 76, markerX, 84, 0xffff5a4a);
            dot(markerX, 75, 0xffffd36a);
            text("МЕТКА " + (marker + 1) + " / ЦЕЛЬ " + (puzzle.pulseTarget() + 1),
                    140, 176, 7, 0xffa9b29c);
        } else {
            text("СОЕДИНИ ПРОВОДА", 168, 50, 11, 0xfff0e8c9);
            text("СЛЕВА, ПОТОМ СПРАВА ОДНОГО ЦВЕТА", 110, 66, 6, 0xffa9b29c);
            int[] wireColors = {0xffd25a4a, 0xff5aa0d2, 0xff7ac85a, 0xffd2a04a};
            for (int i = 0; i < 4; i++) {
                int wy = 80 + i * 24;
                boolean sel = puzzle.selectedWire == i;
                rect(110, wy, 50, 18, sel ? 0xfff0e8c9 : 0xff1c2822);
                rect(112, wy + 2, 46, 14, puzzle.linkedLeft[i] ? 0xff39483f : wireColors[i]);
                rect(320, wy, 50, 18, 0xff1c2822);
                rect(322, wy + 2, 46, 14, puzzle.linkedRight[i] ? 0xff39483f : wireColors[puzzle.rightColors[i]]);
                if (puzzle.linkedLeft[i]) line(160, wy + 9, 320, wy + 9, wireColors[i]);
            }
            text("СОЕДИНЕНО: " + puzzle.linkedCount() + "/4", 200, 180, 7, 0xffa9b29c);
        }

        bigButton(150, 190, 330, 212, "ЗАКРЫТЬ (X)", Puzzle.BTN_CLOSE);
        text("ОШИБОК: " + puzzle.mistakes, 200, 228, 7, 0xff8b9584);
    }

    private void smallButton(int x, int y, int w, int h, String label, int id) {
        rect(x, y, w, h, 0xff39483f);
        rect(x + 1, y + 1, w - 2, h - 2, 0xff4c5f52);
        text(label, x + w / 2 - 3, y + h - 4, 10, 0xfffff1d5);
    }

    private void bigButton(int l, int t, int r, int b, String label, int id) {
        rect(l, t, r - l, b - t, 0xff39483f);
        rect(l + 2, t + 2, r - l - 4, b - t - 4, 0xff4c5f52);
        text(label, l + 12, t + 15, 9, 0xfffff1d5);
    }

    /** Maps a tap to a puzzle button id, or -1 when outside every button. */
    private int puzzleButtonAt(float x, float y) {
        if (puzzle == null) return -1;
        if (puzzle.isCode() || puzzle.isDecode()) {
            for (int i = 0; i < 4; i++) {
                int cx = 167 + i * 40;
                if (hit(x, y, cx, 76, cx + 26, 92)) return i;
                if (hit(x, y, cx, 126, cx + 26, 142)) return 4 + i;
            }
            if (hit(x, y, 150, 160, 330, 182)) return Puzzle.BTN_ENTER;
        } else if (puzzle.isMaze()) {
            if (hit(x, y, 280, 76, 344, 94)) return MazeLogic.UP;
            if (hit(x, y, 280, 100, 344, 118)) return MazeLogic.RIGHT;
            if (hit(x, y, 280, 124, 344, 142)) return MazeLogic.DOWN;
            if (hit(x, y, 280, 148, 344, 166)) return MazeLogic.LEFT;
        } else if (puzzle.isValves()) {
            for (int i = 0; i < 3; i++) {
                int cx = 150 + i * 90;
                if (hit(x, y, cx - 18, 140, cx + 18, 160)) return i;
            }
        } else if (puzzle.isSimon()) {
            for (int i = 0; i < 4; i++) {
                int tx = 180 + (i % 2) * 60, ty = 84 + (i / 2) * 44;
                if (hit(x, y, tx, ty, tx + 44, ty + 34)) return i;
            }
        } else if (puzzle.isFuses()) {
            for (int i = 0; i < 5; i++) {
                int fx = 95 + i * 58;
                if (hit(x, y, fx, 150, fx + 42, 170)) return i;
            }
        } else if (puzzle.isCircuit()) {
            for (int i = 0; i < 4; i++) {
                int cx = 100 + i * 70;
                if (hit(x, y, cx, 148, cx + 50, 168)) return i;
                if (hit(x, y, cx, 172, cx + 50, 188)) return 4 + i;
            }
        } else if (puzzle.isRunes()) {
            for (int i = 0; i < 5; i++) {
                int rx = 95 + i * 58;
                if (hit(x, y, rx, 140, rx + 42, 160)) return i;
            }
        } else if (puzzle.isPulse()) {
            for (int i = 0; i < 5; i++) {
                int cx = 100 + i * 70;
                if (hit(x, y, cx - 22, 140, cx + 22, 160)) return i;
            }
        } else if (puzzle.isWires() || puzzle.isOrgans()) {
            for (int i = 0; i < 4; i++) {
                int wy = 80 + i * 24;
                if (hit(x, y, 110, wy, 160, wy + 18)) return i;
                if (hit(x, y, 320, wy, 370, wy + 18)) return 4 + i;
            }
        }
        if (hit(x, y, 150, 190, 330, 212)) return Puzzle.BTN_CLOSE;
        return -1;
    }

    // ---------------- State overlays ----------------

    private void drawOverlays(long now) {
        if (paused && state == ST_PLAY) {
            rect(0, 0, 480, 270, 0xb0000000);
            textShadow("ПАУЗА", 200, 110, 20, 0xfff0edcf);
            bigButton(150, 150, 330, 172, "ПРОДОЛЖИТЬ", 0);
            bigButton(150, 182, 330, 204, "НАЧАТЬ ЗАНОВО", 0);
            return;
        }
        switch (state) {
            case ST_INTRO: {
                rect(0, 0, 480, 270, 0xe0000000);
                textShadow("УРОВЕНЬ " + (levelIndex + 1), 170, 70, 22, level.accent);
                text(level.name, 190, 96, 16, 0xfff0edcf);
                text(level.subtitle, 190, 114, 8, 0xffa9b29c);
                text(level.intro, 40, 142, 7, 0xffd5d9bd);
                text("НАЙДИ: " + level.itemName + "  +  РАЗБЛОКИРУЙ ВСЕ МЕХАНИЗМЫ",
                        40, 160, 7, 0xffffd36a);
                text("ЗАПИСКА ПОДСКАЖЕТ: " + level.puzzleHint, 40, 176, 6, 0xffa9b29c);
                if ((now / 500) % 2 == 0) {
                    text("НАЖМИ, ЧТОБЫ НАЧАТЬ", 150, 214, 10, 0xfff0edcf);
                }
                break;
            }
            case ST_DEAD: {
                rect(0, 0, 480, 270, 0xe9000000);
                drawBigSkull(226, 36);
                textShadow("ТЕБЯ НАШЛИ", 177, 100, 20, 0xffd94c42);
                text("УРОВЕНЬ " + (levelIndex + 1) + ": " + level.name,
                        150, 122, 8, 0xffd7d1b8);
                text("БАНАН НЕ ПЕРЕЖИЛ ЭТУ НОЧЬ", 142, 138, 7, 0xffd7d1b8);
                if ((now / 500) % 2 == 0) {
                    text("НАЖМИ, ЧТОБЫ ПОВТОРИТЬ УРОВЕНЬ", 110, 176, 9, 0xfff0edcf);
                }
                break;
            }
            case ST_LEVEL_DONE: {
                rect(0, 0, 480, 270, 0xe0000000);
                textShadow("УРОВЕНЬ " + (levelIndex + 1) + " ПРОЙДЕН", 110, 92, 18, 0xffa9d987);
                for (int i = 0; i < levels.length; i++) {
                    int sx = 80 + (i * 47) % 320;
                    int sy = 220 - (int) ((now / 50 + i * 19) % 140);
                    dot(sx, sy, level.accent);
                }
                text(level.name, 200, 116, 12, 0xfff0edcf);
                int secs = (int) levelTime;
                text("ВРЕМЯ: " + secs / 60 + ":" + (secs % 60 < 10 ? "0" : "") + secs % 60,
                        190, 136, 8, 0xffc0c7ad);
                text("ЗАПИСОК НАЙДЕНО: " + notes, 180, 152, 8, 0xffc0c7ad);
                if ((now / 500) % 2 == 0) {
                    text(levelIndex + 1 < levels.length
                                    ? "НАЖМИ — УРОВЕНЬ " + (levelIndex + 2)
                                    : "НАЖМИ — ФИНАЛ",
                            140, 196, 10, 0xffffd36a);
                }
                break;
            }
            case ST_WON: {
                rect(0, 0, 480, 270, 0xe8000000);
                textShadow("ТЫ ВЫБРАЛСЯ ИЗ ЗДАНИЯ!", 96, 92, 17, 0xffa9d987);
                for (int i = 0; i < 12; i++) {
                    int sx = 60 + (i * 37) % 360;
                    int sy = 230 - (int) ((now / 40 + i * 17) % 180);
                    dot(sx, sy, 0xffa9d9a1);
                }
                text("ИГРА ПРОЙДЕНА", 180, 118, 12, 0xfff0edcf);
                text("ВСЕ " + levels.length + " БИОМА ПРОЙДЕНЫ. ЗАПИСОК: " + notes,
                        96, 142, 8, 0xffc0c7ad);
                if ((now / 500) % 2 == 0) {
                    text("НАЖМИ — ПРОЙТИ ЗАНОВО", 150, 190, 10, 0xffffd36a);
                }
                break;
            }
            default:
                break;
        }
    }

    // ------------------------------------------------------------------
    // Touch input
    // ------------------------------------------------------------------

    private float[] mapTouch(float sx, float sy) {
        float scale = Math.min(getWidth() / (float) VW, getHeight() / (float) VH);
        float ox = (getWidth() - VW * scale) * 0.5f;
        float oy = (getHeight() - VH * scale) * 0.5f;
        return new float[]{(sx - ox) / scale, (sy - oy) / scale};
    }

    private void tapControl(float x, float y) {
        long now = SystemClock.uptimeMillis();
        if (hit(x, y, 112, 220, 181, 243)) {
            hiding = !hiding;
            if (hiding) {
                hideEnd = now + 9000;
                left = right = up = down = false;
                say("ТЫ СПРЯТАЛСЯ. НЕ ДВИГАЙСЯ.");
            } else {
                say("ТЫ ВЫШЕЛ ИЗ УКРЫТИЯ");
            }
            return;
        }
        if (hit(x, y, 258, 220, 323, 243)) {
            if (battery > 0) {
                lamp = !lamp;
                say(lamp ? "ФОНАРИК ВКЛЮЧЁН" : "ФОНАРИК ВЫКЛЮЧЕН");
            } else {
                say("БАТАРЕЯ РАЗРЯЖЕНА");
            }
            return;
        }
        if (hit(x, y, 329, 220, 394, 243)) {
            bag = true;
            return;
        }
        if (hit(x, y, 400, 220, 474, 243)) {
            interact();
        }
    }

    private void updateTouchControls() {
        left = right = up = down = false;
        runHeld = false;
        joystickActive = false;
        joyX = joyY = 0;

        boolean modal = bag || cameraMode || (puzzle != null && puzzle.active) || state != ST_PLAY;
        if (modal) {
            running = false;
            return;
        }

        // Keep tracking the same finger even outside the joystick base.
        if (joystickPointer != -1) {
            float[] pos = activeTouches.get(joystickPointer);
            if (pos != null) {
                float dx = (pos[0] - 54) / 29f;
                float dy = (pos[1] - 240) / 29f;
                float len = (float) Math.sqrt(dx * dx + dy * dy);
                if (len > 1f) { dx /= len; dy /= len; }
                float deadZone = 0.13f;
                if (Math.abs(dx) < deadZone) dx = 0;
                if (Math.abs(dy) < deadZone) dy = 0;
                joyX = dx; joyY = dy;
                joystickActive = (dx != 0 || dy != 0);
                left = dx < -0.18f; right = dx > 0.18f;
                up = dy < -0.18f; down = dy > 0.18f;
            }
        }

        for (Integer id : activeTouches.keySet()) {
            if (id == joystickPointer) continue;
            float[] pos = activeTouches.get(id);
            if (hit(pos[0], pos[1], 187, 220, 252, 243)) runHeld = true;
        }
        running = runHeld;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        int index = e.getActionIndex();
        int pointer = e.getPointerId(index);
        long now = SystemClock.uptimeMillis();

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            float[] q = mapTouch(e.getX(index), e.getY(index));
            float x = q[0], y = q[1];
            activeTouches.put(pointer, new float[]{x, y});

            if (state != ST_PLAY) {
                // Any tap advances intro / death / level-complete / win screens.
                if (state == ST_INTRO) {
                    state = ST_PLAY;
                    stateAt = now;
                    say(level.intro);
                } else if (state == ST_DEAD) {
                    restartLevel();
                } else if (state == ST_LEVEL_DONE) {
                    nextLevel();
                } else if (state == ST_WON) {
                    restartGame();
                }
                activeTouches.clear();
                joystickPointer = -1;
                invalidate();
                return true;
            }

            if (paused) {
                if (hit(x, y, 150, 150, 330, 172)) {
                    paused = false;
                } else if (hit(x, y, 150, 182, 330, 204)) {
                    restartLevel();
                }
                invalidate();
                return true;
            }
            if (hit(x, y, 352, 3, 366, 17)) {
                paused = true;
                invalidate();
                return true;
            }
            if (hit(x, y, 330, 3, 344, 17)) {
                muted = !muted;
                if (muted) audio.release(); else audio.start(levelIndex);
                invalidate();
                return true;
            }
            if (hit(x, y, 316, 3, 330, 17)) {
                cameraMode = !cameraMode;
                bag = false;
                left = right = up = down = false;
                say(cameraMode ? "КАМЕРА: НАЖМИ ДЕЙСТВИЕ ДЛЯ ФОТО" : "КАМЕРА ВЫКЛЮЧЕНА");
                invalidate();
                return true;
            }
            if (cameraMode) {
                if (hit(x, y, 400, 220, 474, 243)) takePhoto();
                invalidate();
                return true;
            }

            if (bag) {
                if (hit(x, y, 360, 44, 388, 67) || hit(x, y, 329, 220, 394, 243)) {
                    bag = false;
                    say("РЮКЗАК ЗАКРЫТ");
                } else if (hit(x, y, 103, 158, 377, 182)) {
                    useBattery();
                } else if (hit(x, y, 103, 184, 377, 208)) {
                    useFlare();
                }
                invalidate();
                return true;
            }

            if (puzzle != null && puzzle.active) {
                int id = puzzleButtonAt(x, y);
                if (id == Puzzle.BTN_CLOSE) {
                    puzzle.close();
                } else if (id >= 0) {
                    if (puzzle.tap(id, now)) onPuzzleSolved();
                } else if (!hit(x, y, 60, 30, 420, 240)) {
                    puzzle.close();
                }
                invalidate();
                return true;
            }

            if (x < 91 && y > 210 && joystickPointer == -1) {
                joystickPointer = pointer;
            } else if (!hit(x, y, 187, 220, 252, 243)) {
                tapControl(x, y);
            }
            updateTouchControls();
            invalidate();
            return true;
        }

        if (action == MotionEvent.ACTION_MOVE) {
            for (int i = 0; i < e.getPointerCount(); i++) {
                int id = e.getPointerId(i);
                float[] q = mapTouch(e.getX(i), e.getY(i));
                activeTouches.put(id, new float[]{q[0], q[1]});
            }
            updateTouchControls();
            invalidate();
            return true;
        }

        if (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL) {
            activeTouches.remove(pointer);
            if (pointer == joystickPointer) joystickPointer = -1;
            if (action == MotionEvent.ACTION_CANCEL) {
                activeTouches.clear();
                joystickPointer = -1;
            }
            updateTouchControls();
            invalidate();
            return true;
        }
        return true;
    }


    private static final String[][][] MONSTER_SPRITES = {
        {
            {
                "........................a.......................",
                ".....................aaaaaaa....................",
                "...................aaaaacaaaaa..................",
                "..................aaacccccccaaa.................",
                ".................aaacccccccccaaa................",
                ".................aacccccccccccaa................",
                "................aacccccccccccccaa...............",
                "................aadddddddddddddaa...............",
                "................aadddddddddddddaa...............",
                "................aadddddddddddddaa...............",
                "...............aacfggffddddfggffaa..............",
                "................aafffffddddfffffa...............",
                "................aafffffccccfffffa...............",
                "................aacccccccccccccaa...............",
                "................aacccccccccccccaa...............",
                ".................aacccccccccccaa................",
                ".................aaaagagagagaaaa................",
                ".................aaaaaaaaaaaaaaa................",
                "...............caacaaaaaaaaaaacaac..............",
                "...............caacccaaaaaaacccaac..............",
                "..............caabccddddaddddccbaac.............",
                "..............caabccdddddddddccbaac.............",
                ".............c.aabcchddddddddccbaa.c............",
                ".............c.aabccdhhddddddccbaa.c............",
                "............c..aabccdddhdddddccbaa..c...........",
                "............c.aabbccddddhddddccbbaa.c...........",
                "...........c...aabccdddddhhddccbaa...c..........",
                "...........c...aabccdddddddhdccbaa...c..........",
                "..........c....aabccdddddddddccbaa....c.........",
                "..........c....aabacddadddaddcabaa....c.........",
                ".........c.....aabacddadddaddcabaa.....c........",
                ".........c......aaacddadddaddcaaa......c........",
                "........a.......aaacccacccacccaaa.......a.......",
                ".................acccacccacccaca................",
                ".................acccacccacccaca................",
                ".................aaaaabbbabbaaab................",
                ".................a.aaaaabaaaaa.b................",
                ".................b...aaaaaaa...b................",
                "................ab......a......ba...............",
                "................ab.............ba...............",
                "................b...............b...............",
                "................b...............b...............",
                "...............ab...............ba..............",
                "...............a.................a..............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "........................a.......................",
                ".....................aaaaaaa....................",
                "...................aaaaacaaaaa..................",
                "..................aaacccccccaaa.................",
                ".................aaacccccccccaaa................",
                ".................aacccccccccccaa................",
                "................aacccccccccccccaa...............",
                "................aadddddddddddddaa...............",
                "................aadddddddddddddaa...............",
                "................aadddddddddddddaa...............",
                "...............aacfggffddddfggffaa..............",
                "................aafffffddddfffffa...............",
                "................aafffffccccfffffa...............",
                "................aacccccccccccccaa...............",
                "................aacccccccccccccaa...............",
                ".................aacccccccccccaa................",
                ".................aaaagagagagaaaa................",
                ".................aaaaaaaaaaaaaaa................",
                "...............caacaaaaaaaaaaacaac..............",
                "..............c.aacccaaaaaaacccaa.c.............",
                "..............caabccddddaddddccbaac.............",
                ".............c.aabccdddddddddccbaa.c............",
                "............c..aabcchddddddddccbaa..c...........",
                "............c..aabccdhhddddddccbaa..c...........",
                "...........c...aabccdddhdddddccbaa...c..........",
                "..........c...aabbccddddhddddccbbaa...c.........",
                ".........ac....aabccdddddhhddccbaa....ca........",
                ".........c.....aabccdddddddhdccbaa.....c........",
                "........c......aabccdddddddddccbaa......c.......",
                ".......ac......aabacddadddaddcabaa......ca......",
                ".......c.......aabacddadddaddcabaa.......c......",
                "......a.........aaacddadddaddcaaa.........a.....",
                "................aaacccacccacccaaa...............",
                ".................acccacccacccaca................",
                ".................acccacccacccaca................",
                "................baaaaabbbabbaaa.b...............",
                "................ba.aaaaabaaaaa..b...............",
                "...............ab....aaaaaaa....ba..............",
                "...............b........a........b..............",
                "..............ab.................ba.............",
                "..............b...................b.............",
                ".............ab...................ba............",
                ".............a.....................a............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "........................a.......................",
                ".....................aaaaaaa....................",
                "...................aaaaacaaaaa..................",
                "..................aaacccccccaaa.................",
                ".................aaacccccccccaaa................",
                ".................aacccccccccccaa................",
                "................aacccccccccccccaa...............",
                "................aadddddddddddddaa...............",
                "................aadddddddddddddaa...............",
                "................aadddddddddddddaa...............",
                "...............aacfggffddddfggffaa..............",
                "................aafffffddddfffffa...............",
                "................aafffffccccfffffa...............",
                "................aacccccccccccccaa...............",
                "................aacccccccccccccaa...............",
                ".................aacccccccccccaa................",
                ".................aaaagagagagaaaa................",
                ".................aaaaaaaaaaaaaaa................",
                "...............caacaaaaaaaaaaacaac..............",
                "...............caacccaaaaaaacccaac..............",
                "..............caabccddddaddddccbaac.............",
                "..............caabccdddddddddccbaac.............",
                ".............c.aabcchddddddddccbaa.c............",
                ".............c.aabccdhhddddddccbaa.c............",
                "............c..aabccdddhdddddccbaa..c...........",
                "............c.aabbccddddhddddccbbaa.c...........",
                "...........c...aabccdddddhhddccbaa...c..........",
                "...........c...aabccdddddddhdccbaa...c..........",
                "..........c....aabccdddddddddccbaa....c.........",
                "..........c....aabacddadddaddcabaa....c.........",
                ".........c.....aabacddadddaddcabaa.....c........",
                ".........c......aaacddadddaddcaaa......c........",
                "........a.......aaacccacccacccaaa.......a.......",
                ".................acccacccacccaca................",
                ".................acccacccacccaca................",
                ".................aaaaabbbabbaaab................",
                ".................a.aaaaabaaaaa.b................",
                ".................b...aaaaaaa...b................",
                "................ab......a......ba...............",
                "................ab.............ba...............",
                "................b...............b...............",
                "................b...............b...............",
                "...............ab...............ba..............",
                "...............a.................a..............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                ".....................aaaaaaa....................",
                "...................aaaaacaaaaa..................",
                "..................aaacccccccaaa.................",
                ".................aaacccccccccaaa................",
                ".................aacccccccccccaa................",
                "................aacccccccccccccaa...............",
                "................aadddddddddddddaa...............",
                "................aadddddddddddddaa...............",
                "................aadddddddddddddaa...............",
                "...............aacfggffddddfggffaa..............",
                "................aafffffddddfffffa...............",
                "................aafffffccccfffffa...............",
                "................aacccccccccccccaa...............",
                "................aacccccccccccccaa...............",
                ".................aacccccccccccaa................",
                ".................aaaagagagagaaaa................",
                ".................aaaaaaaaaaaaaaa................",
                "...............caacaaaaaaaaaaacaac..............",
                "...............caacccaaaaaaacccaac..............",
                "..............caabccddddaddddccbaac.............",
                "..............caabccdddddddddccbaac.............",
                "..............caabcchddddddddccbaac.............",
                ".............acaabccdhhddddddccbaaca............",
                ".............c.aabccdddhdddddccbaa.c............",
                ".............caabbccddddhddddccbbaac............",
                "............ac.aabccdddddhhddccbaa.ca...........",
                "............c..aabccdddddddhdccbaa..c...........",
                "............c..aabccdddddddddccbaa..c...........",
                "...........ac..aabacddadddaddcabaa..ca..........",
                "...........ac..aabacddadddaddcabaa..ca..........",
                "...........c....aaacddadddaddcaaa....c..........",
                "..........ac....aaacccacccacccaaa....ca.........",
                "..........a......acccacccacccaca......a.........",
                ".................acccacccacccaca................",
                ".................aaaaabbbabbaaa.................",
                ".................abaaaaabaaaaab.................",
                "..................b..aaaaaaa..b.................",
                ".................ab.....a.....ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................a.............a................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "....................eeeeeeeee...................",
                "..................eeeeeaaaeeeee.................",
                ".................eeeaaaacaaaaeee................",
                "................eeeaacccccccaaeee...............",
                "................eeacccccccccccaee...............",
                "...............eeaacccccccccccaaee..............",
                "...............eaacccccccccccccaae..............",
                "..............eeacccccccccccccccaee.............",
                "..............eeacccccccccccccccaee.............",
                "..............e.accccccccccccccca.e.............",
                "..............eaachhhhhcccchhhhhaae.............",
                ".............ee.cchhhhhcccchhhhhc.ee............",
                "..............e.achhhhhcccchhhhha.e.............",
                "..............e.accccccccccccccca.e.............",
                "..............eeacccccccccccccccaee.............",
                "..............ee.ccccccccccccccc.ee.............",
                "...............e.accccccccccccca.e..............",
                "...............eeaacccccccccccaaee..............",
                "...............ceeccccccccccccceec..............",
                "...............ceeeccccccccccceeec..............",
                "..............caaeeeddddcddddeeeaac.............",
                "..............caabeeeeedddeeeeebaac.............",
                ".............c.aabcceeeeeeeeeccbaa.c............",
                ".............c.aabccdhhdeddddccbaa.c............",
                "............c..aabccdddhdddddccbaa..c...........",
                "............c.aabbccddddhddddccbbaa.c...........",
                "...........c...aabccdddddhhddccbaa...c..........",
                "...........c...aabccdddddddhdccbaa...c..........",
                "..........c....aabccdddddddddccbaa....c.........",
                "..........c....aabacddadddaddcabaa....c.........",
                ".........c.....aabacddadddaddcabaa.....c........",
                ".........c......aaacddadddaddcaaa......c........",
                "........a.......aaacccacccacccaaa.......a.......",
                ".................acccacccacccaca................",
                ".................acccacccacccaca................",
                ".................aaaaabbbabbaaab................",
                ".................a.aaaaabaaaaa.b................",
                ".................b...aaaaaaa...b................",
                "................ab......a......ba...............",
                "................ab.............ba...............",
                "................b...............b...............",
                "................b...............b...............",
                "...............ab...............ba..............",
                "...............a.................a..............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "........................e.......................",
                "....................eeeeeeeee...................",
                "..................eeeeeaaaeeeee.................",
                ".................eeeaaaacaaaaeee................",
                "................eeeaacccccccaaeee...............",
                "................eeacccccccccccaee...............",
                "...............eeaacccccccccccaaee..............",
                "...............eaacccccccccccccaae..............",
                "..............eeacccccccccccccccaee.............",
                "..............eeacccccccccccccccaee.............",
                "..............e.accccccccccccccca.e.............",
                "..............eaachhhhhcccchhhhhaae.............",
                ".............ee.cchhhhhcccchhhhhc.ee............",
                "..............e.achhhhhcccchhhhha.e.............",
                "..............e.accccccccccccccca.e.............",
                "..............eeacccccccccccccccaee.............",
                "..............ee.ccccccccccccccc.ee.............",
                "...............e.accccccccccccca.e..............",
                "...............eeaacccccccccccaaee..............",
                "...............ceeccccccccccccceec..............",
                "..............c.eeeccccccccccceee.c.............",
                "..............caaeeeddddcddddeeeaac.............",
                ".............c.aabeeeeedddeeeeebaa.c............",
                "............c..aabcceeeeeeeeeccbaa..c...........",
                "............c..aabccdhhdeddddccbaa..c...........",
                "...........c...aabccdddhdddddccbaa...c..........",
                "..........c...aabbccddddhddddccbbaa...c.........",
                ".........ac....aabccdddddhhddccbaa....ca........",
                ".........c.....aabccdddddddhdccbaa.....c........",
                "........c......aabccdddddddddccbaa......c.......",
                ".......ac......aabacddadddaddcabaa......ca......",
                ".......c.......aabacddadddaddcabaa.......c......",
                "......a.........aaacddadddaddcaaa.........a.....",
                "................aaacccacccacccaaa...............",
                ".................acccacccacccaca................",
                ".................acccacccacccaca................",
                "................baaaaabbbabbaaa.b...............",
                "................ba.aaaaabaaaaa..b...............",
                "...............ab....aaaaaaa....ba..............",
                "...............b........a........b..............",
                "..............ab.................ba.............",
                "..............b...................b.............",
                ".............ab...................ba............",
                ".............a.....................a............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "....................eeeeeeeee...................",
                "..................eeeeeaaaeeeee.................",
                ".................eeeaaaacaaaaeee................",
                "................eeeaacccccccaaeee...............",
                "................eeacccccccccccaee...............",
                "...............eeaacccccccccccaaee..............",
                "...............eaacccccccccccccaae..............",
                "..............eeacccccccccccccccaee.............",
                "..............eeacccccccccccccccaee.............",
                "..............e.accccccccccccccca.e.............",
                "..............eaachhhhhcccchhhhhaae.............",
                ".............ee.cchhhhhcccchhhhhc.ee............",
                "..............e.achhhhhcccchhhhha.e.............",
                "..............e.accccccccccccccca.e.............",
                "..............eeacccccccccccccccaee.............",
                "..............ee.ccccccccccccccc.ee.............",
                "...............e.accccccccccccca.e..............",
                "...............eeaacccccccccccaaee..............",
                "...............ceeccccccccccccceec..............",
                "...............ceeeccccccccccceeec..............",
                "..............caaeeeddddcddddeeeaac.............",
                "..............caabeeeeedddeeeeebaac.............",
                ".............c.aabcceeeeeeeeeccbaa.c............",
                ".............c.aabccdhhdeddddccbaa.c............",
                "............c..aabccdddhdddddccbaa..c...........",
                "............c.aabbccddddhddddccbbaa.c...........",
                "...........c...aabccdddddhhddccbaa...c..........",
                "...........c...aabccdddddddhdccbaa...c..........",
                "..........c....aabccdddddddddccbaa....c.........",
                "..........c....aabacddadddaddcabaa....c.........",
                ".........c.....aabacddadddaddcabaa.....c........",
                ".........c......aaacddadddaddcaaa......c........",
                "........a.......aaacccacccacccaaa.......a.......",
                ".................acccacccacccaca................",
                ".................acccacccacccaca................",
                ".................aaaaabbbabbaaab................",
                ".................a.aaaaabaaaaa.b................",
                ".................b...aaaaaaa...b................",
                "................ab......a......ba...............",
                "................ab.............ba...............",
                "................b...............b...............",
                "................b...............b...............",
                "...............ab...............ba..............",
                "...............a.................a..............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "..................eeeeeaaaeeeee.................",
                ".................eeeaaaacaaaaeee................",
                "................eeeaacccccccaaeee...............",
                "................eeacccccccccccaee...............",
                "...............eeaacccccccccccaaee..............",
                "...............eaacccccccccccccaae..............",
                "..............eeacccccccccccccccaee.............",
                "..............eeacccccccccccccccaee.............",
                "..............e.accccccccccccccca.e.............",
                "..............eaachhhhhcccchhhhhaae.............",
                ".............ee.cchhhhhcccchhhhhc.ee............",
                "..............e.achhhhhcccchhhhha.e.............",
                "..............e.accccccccccccccca.e.............",
                "..............eeacccccccccccccccaee.............",
                "..............ee.ccccccccccccccc.ee.............",
                "...............e.accccccccccccca.e..............",
                "...............eeaacccccccccccaaee..............",
                "...............ceeccccccccccccceec..............",
                "...............ceeeccccccccccceeec..............",
                "..............caaeeeddddcddddeeeaac.............",
                "..............caabeeeeedddeeeeebaac.............",
                "..............caabcceeeeeeeeeccbaac.............",
                ".............acaabccdhhdeddddccbaaca............",
                ".............c.aabccdddhdddddccbaa.c............",
                ".............caabbccddddhddddccbbaac............",
                "............ac.aabccdddddhhddccbaa.ca...........",
                "............c..aabccdddddddhdccbaa..c...........",
                "............c..aabccdddddddddccbaa..c...........",
                "...........ac..aabacddadddaddcabaa..ca..........",
                "...........ac..aabacddadddaddcabaa..ca..........",
                "...........c....aaacddadddaddcaaa....c..........",
                "..........ac....aaacccacccacccaaa....ca.........",
                "..........a......acccacccacccaca......a.........",
                ".................acccacccacccaca................",
                ".................aaaaabbbabbaaa.................",
                ".................abaaaaabaaaaab.................",
                "..................b..aaaaaaa..b.................",
                ".................ab.....a.....ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................a.............a................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..........d...........................d.........",
                "...........d............b............d..........",
                "...........d........bbbbbbbbb........d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....ffffbbbbffffb....d............",
                "..............d...ffffbbbbffffb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadddddad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........daaccddddaaaaaaaaaaaddddccaad.........",
                ".........daaccccddddddddhddddddddccccaad........",
                "........d.aacccccddddhhhhhhhddddcccccaa.d.......",
                "........daaccccccccdhhhhhhhhhdccccccccaad.......",
                ".......dd.aacccccccchhhhhhhhhccccccccaa.dd......",
                "......dd..aaccccccchhhhhhhhhhhcccccccaa..dd.....",
                ".....dd.dd.aaccccccchhhhhhhhhcccccccaa.dd.dd....",
                "....dddd...daaaccccchhhhhhhhhcccccaaad...dddd...",
                "...dada..dd..aaaacccchhhhhhhccccaaaa..dd..adad..",
                "..ddd..dd......aaaaaaaaahaaaaaaaaa......dd..ddd.",
                ".ddaddd..........aaaaaaaaaaaaaaa..........dddadd",
                "dadda...................a...................adda",
                "dda...........................................ad",
                "a...............................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..........d...........................d.........",
                "...........d............b............d..........",
                "...........d........bbbbbbbbb........d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....ffffbbbbffffb....d............",
                "..............d...ffffbbbbffffb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadddddad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........daaccddddaaaaaaaaaaaddddccaad.........",
                ".........daaccccddddddddhddddddddccccaad........",
                "........d.aacccccddddhhhhhhhddddcccccaa.d.......",
                ".......d.aaccccccccdhhhhhhhhhdccccccccaa.d......",
                "......ddd.aacccccccchhhhhhhhhccccccccaa.ddd.....",
                ".....dda.daaccccccchhhhhhhhhhhcccccccaad.add....",
                "....dd.dda.aaccccccchhhhhhhhhcccccccaa.add.dd...",
                "...dddda...daaaccccchhhhhhhhhcccccaaad...adddd..",
                "..ddda..ddd..aaaacccchhhhhhhccccaaaa..ddd..addd.",
                ".dda.ddda......aaaaaaaaahaaaaaaaaa......addd.add",
                "da.dda...........aaaaaaaaaaaaaaa...........add.a",
                "ddda....................a....................add",
                "a...............................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..........d...........................d.........",
                "...........d............b............d..........",
                "...........d........bbbbbbbbb........d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....ffffbbbbffffb....d............",
                "..............d...ffffbbbbffffb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadddddad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........daaccddddaaaaaaaaaaaddddccaad.........",
                ".........daaccccddddddddhddddddddccccaad........",
                "........d.aacccccddddhhhhhhhddddcccccaa.d.......",
                "........daaccccccccdhhhhhhhhhdccccccccaad.......",
                ".......dd.aacccccccchhhhhhhhhccccccccaa.dd......",
                "......dd..aaccccccchhhhhhhhhhhcccccccaa..dd.....",
                ".....dd.dd.aaccccccchhhhhhhhhcccccccaa.dd.dd....",
                "....dddd...daaaccccchhhhhhhhhcccccaaad...dddd...",
                "...dada..dd..aaaacccchhhhhhhccccaaaa..dd..adad..",
                "..ddd..dd......aaaaaaaaahaaaaaaaaa......dd..ddd.",
                ".ddaddd..........aaaaaaaaaaaaaaa..........dddadd",
                "dadda...................a...................adda",
                "dda...........................................ad",
                "a...............................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..........d...........................d.........",
                "...........d............b............d..........",
                "...........d........bbbbbbbbb........d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....ffffbbbbffffb....d............",
                "..............d...ffffbbbbffffb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadddddad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........daaccddddaaaaaaaaaaaddddccaad.........",
                "..........aaccccddddddddhddddddddccccaa.........",
                ".........daacccccddddhhhhhhhddddcccccaad........",
                "........daaccccccccdhhhhhhhhhdccccccccaad.......",
                ".......d.daacccccccchhhhhhhhhccccccccaad.d......",
                "......ddd.aaccccccchhhhhhhhhhhcccccccaa.ddd.....",
                ".....ada.d.aaccccccchhhhhhhhhcccccccaa.d.ada....",
                ".....d.dd..daaaccccchhhhhhhhhcccccaaad..dd.d....",
                "....d.d..dda.aaaacccchhhhhhhccccaaaa.add..d.d...",
                "...ddd.dda.....aaaaaaaaahaaaaaaaaa.....add.ddd..",
                "..ddadda.........aaaaaaaaaaaaaaa.........addadd.",
                ".dddda..................a..................adddd",
                "ddda.........................................add",
                "da.............................................a",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..........d...........................d.........",
                "...........d............b............d..........",
                "...........d........bbbbbbbbb........d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....hhhhbbbbhhhhb....d............",
                "..............d...hhhhbbbbhhhhb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadddddad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........daaccddddaaaaaaaaaaaddddccaad.........",
                ".........daaccccddddddddhddddddddccccaad........",
                "........d.aacccccddddhhhhhhhddddcccccaa.d.......",
                "........daaccccccccdhhhhhhhhhdccccccccaad.......",
                ".......dd.aacccccccchhhhhhhhhccccccccaa.dd......",
                "......dd..aaccccccchhhhhhhhhhhcccccccaa..dd.....",
                ".....dd.dd.aaccccccchhhhhhhhhcccccccaa.dd.dd....",
                "....dddd...daaaccccchhhhhhhhhcccccaaad...dddd...",
                "...dada..dd..aaaacccchhhhhhhccccaaaa..dd..adad..",
                "..ddd..dd......aaaaaaaaahaaaaaaaaa......dd..ddd.",
                ".ddaddd..........aaaaaaaaaaaaaaa..........dddadd",
                "dadda...................a...................adda",
                "dda...........................................ad",
                "a...............................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..........d...........................d.........",
                "...........d............b............d..........",
                "...........d........bbbbbbbbb........d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....hhhhbbbbhhhhb....d............",
                "..............d...hhhhbbbbhhhhb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadddddad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........daaccddddaaaaaaaaaaaddddccaad.........",
                ".........daaccccddddddddhddddddddccccaad........",
                "........d.aacccccddddhhhhhhhddddcccccaa.d.......",
                ".......d.aaccccccccdhhhhhhhhhdccccccccaa.d......",
                "......ddd.aacccccccchhhhhhhhhccccccccaa.ddd.....",
                ".....dda.daaccccccchhhhhhhhhhhcccccccaad.add....",
                "....dd.dda.aaccccccchhhhhhhhhcccccccaa.add.dd...",
                "...dddda...daaaccccchhhhhhhhhcccccaaad...adddd..",
                "..ddda..ddd..aaaacccchhhhhhhccccaaaa..ddd..addd.",
                ".dda.ddda......aaaaaaaaahaaaaaaaaa......addd.add",
                "da.dda...........aaaaaaaaaaaaaaa...........add.a",
                "ddda....................a....................add",
                "a...............................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..........d...........................d.........",
                "...........d............b............d..........",
                "...........d........bbbbbbbbb........d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....hhhhbbbbhhhhb....d............",
                "..............d...hhhhbbbbhhhhb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadddddad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........daaccddddaaaaaaaaaaaddddccaad.........",
                ".........daaccccddddddddhddddddddccccaad........",
                "........d.aacccccddddhhhhhhhddddcccccaa.d.......",
                "........daaccccccccdhhhhhhhhhdccccccccaad.......",
                ".......dd.aacccccccchhhhhhhhhccccccccaa.dd......",
                "......dd..aaccccccchhhhhhhhhhhcccccccaa..dd.....",
                ".....dd.dd.aaccccccchhhhhhhhhcccccccaa.dd.dd....",
                "....dddd...daaaccccchhhhhhhhhcccccaaad...dddd...",
                "...dada..dd..aaaacccchhhhhhhccccaaaa..dd..adad..",
                "..ddd..dd......aaaaaaaaahaaaaaaaaa......dd..ddd.",
                ".ddaddd..........aaaaaaaaaaaaaaa..........dddadd",
                "dadda...................a...................adda",
                "dda...........................................ad",
                "a...............................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..........d...........................d.........",
                "...........d............b............d..........",
                "...........d........bbbbbbbbb........d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....hhhhbbbbhhhhb....d............",
                "..............d...hhhhbbbbhhhhb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadddddad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........daaccddddaaaaaaaaaaaddddccaad.........",
                "..........aaccccddddddddhddddddddccccaa.........",
                ".........daacccccddddhhhhhhhddddcccccaad........",
                "........daaccccccccdhhhhhhhhhdccccccccaad.......",
                ".......d.daacccccccchhhhhhhhhccccccccaad.d......",
                "......ddd.aaccccccchhhhhhhhhhhcccccccaa.ddd.....",
                ".....ada.d.aaccccccchhhhhhhhhcccccccaa.d.ada....",
                ".....d.dd..daaaccccchhhhhhhhhcccccaaad..dd.d....",
                "....d.d..dda.aaaacccchhhhhhhccccaaaa.add..d.d...",
                "...ddd.dda.....aaaaaaaaahaaaaaaaaa.....add.ddd..",
                "..ddadda.........aaaaaaaaaaaaaaa.........addadd.",
                ".dddda..................a..................adddd",
                "ddda.........................................add",
                "da.............................................a",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                "................................................",
                "........................c.......................",
                ".....................ccccccc....................",
                "...................ccccccccccc..................",
                "..................ccccccccccccc.................",
                ".................ccccccccccccccc................",
                ".................ccccccccccccccc................",
                "................cdddddddddddddddc...............",
                "................cdddddddddddddddc...............",
                "...............acdddddddddddddddca..............",
                "...............acdddddddddddddddca..............",
                "..............accdddddddddddddddcca.............",
                ".............aaacdddddddddddddddcaaa............",
                ".............aabcdddddddddddddddcbaa............",
                ".............aabcddaaaaaaaaaaaddcbaa............",
                "............aabbcccaaaaaaaaaaacccbbaa...........",
                "............aabbbfgfaaaaaaafgfccbbbaa...........",
                "............aabbbfffaafgfaafffccfgfaa...........",
                "............aabbbfffaafffaafffcbfffaa...........",
                "............aabbbbbaaafffaaaaabbfffaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "...........aabbbbbbaaaaaaaaaaabbbbbbaa..........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbhghghghghbbbbbbaa...........",
                "............aabbbbbbhhhhhhhhhbbbbbbaa...........",
                ".............aabbbbbhhhhhhhhhbbbbbaa............",
                ".............aabbbbbbbbbbbbbbbbbbbaa............",
                "............caaabbcbbbbbcbbbbbcbbaaac...........",
                "............c.aabbcbbbbbcbbbbbcbbaa.c...........",
                "............c..aabcbbbbbacbbbbcbaa..c...........",
                "...........c...aaacbbbbbbcbbbcbaaa..c...........",
                "...........c....aacbbbbbbcbbbcaaa...c...........",
                "...........c.....acaabbbbacbacaa....c...........",
                "...........c......acaaaabacaaca.....ac..........",
                "..........ac......acaaaaaaacac......ac..........",
                "..........ac......ac....a.acac......ac..........",
                "..........c.......ac......acc.......ac..........",
                "..........c.......ac......a.c.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "........................c.......................",
                ".....................ccccccc....................",
                "...................ccccccccccc..................",
                "..................ccccccccccccc.................",
                ".................ccccccccccccccc................",
                ".................ccccccccccccccc................",
                "................cdddddddddddddddc...............",
                "................cdddddddddddddddc...............",
                "...............acdddddddddddddddca..............",
                "...............acdddddddddddddddca..............",
                "..............accdddddddddddddddcca.............",
                ".............aaacdddddddddddddddcaaa............",
                ".............aabcdddddddddddddddcbaa............",
                ".............aabcddaaaaaaaaaaaddcbaa............",
                "............aabbcccaaaaaaaaaaacccbbaa...........",
                "............aabbbfgfaaaaaaafgfccbbbaa...........",
                "............aabbbfffaafgfaafffccfgfaa...........",
                "............aabbbfffaafffaafffcbfffaa...........",
                "............aabbbbbaaafffaaaaabbfffaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "...........aabbbbbbaaaaaaaaaaabbbbbbaa..........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbhghghghghbbbbbbaa...........",
                "............aabbbbbbhhhhhhhhhbbbbbbaa...........",
                ".............aabbbbbhhhhhhhhhbbbbbaa............",
                ".............aabbbbbbbbbbbbbbbbbbbaa............",
                "............caaabbcbbbbbcbbbbbcbbaaac...........",
                "............c.aabbcbbbbbcbbbbbcbbaa.c...........",
                "...........ac..aabcbbbbbbcbbbacbaa..c...........",
                "...........c...aaacbbbbbbcbbbcbaaa..c...........",
                "...........c....aacbbbbbbacbbcaaa...c...........",
                "...........c.....aacabbbbacbacaa....ac..........",
                "..........ac......acaaaabaacaca.....ac..........",
                "..........c.......acaaaaaaacc.......ac..........",
                "..........c.......ac....a.a.c.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................c.......................",
                ".....................ccccccc....................",
                "...................ccccccccccc..................",
                "..................ccccccccccccc.................",
                ".................ccccccccccccccc................",
                ".................ccccccccccccccc................",
                "................cdddddddddddddddc...............",
                "................cdddddddddddddddc...............",
                "...............acdddddddddddddddca..............",
                "...............acdddddddddddddddca..............",
                "..............accdddddddddddddddcca.............",
                ".............aaacdddddddddddddddcaaa............",
                ".............aabcdddddddddddddddcbaa............",
                ".............aabcddaaaaaaaaaaaddcbaa............",
                "............aabbcccaaaaaaaaaaacccbbaa...........",
                "............aabbbfgfaaaaaaafgfccbbbaa...........",
                "............aabbbfffaafgfaafffccfgfaa...........",
                "............aabbbfffaafffaafffcbfffaa...........",
                "............aabbbbbaaafffaaaaabbfffaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "...........aabbbbbbaaaaaaaaaaabbbbbbaa..........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbhghghghghbbbbbbaa...........",
                "............aabbbbbbhhhhhhhhhbbbbbbaa...........",
                ".............aabbbbbhhhhhhhhhbbbbbaa............",
                ".............aabbbbbbbbbbbbbbbbbbbaa............",
                "............caaabbcbbbbbcbbbbbcbbaaac...........",
                "............c.aabbcbbbbbcbbbbbcbbaa.c...........",
                "............c..aabcbbbbbacbbbbcbaa..c...........",
                "...........c...aaacbbbbbbcbbbcbaaa..c...........",
                "...........c....aacbbbbbbcbbbcaaa...c...........",
                "...........c.....acaabbbbacbacaa....c...........",
                "...........c......acaaaabacaaca.....ac..........",
                "..........ac......acaaaaaaacac......ac..........",
                "..........ac......ac....a.acac......ac..........",
                "..........c.......ac......acc.......ac..........",
                "..........c.......ac......a.c.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "........................c.......................",
                ".....................ccccccc....................",
                "...................ccccccccccc..................",
                "..................ccccccccccccc.................",
                ".................ccccccccccccccc................",
                ".................ccccccccccccccc................",
                "................cdddddddddddddddc...............",
                "................cdddddddddddddddc...............",
                "...............acdddddddddddddddca..............",
                "...............acdddddddddddddddca..............",
                "..............accdddddddddddddddcca.............",
                ".............aaacdddddddddddddddcaaa............",
                ".............aabcdddddddddddddddcbaa............",
                ".............aabcddaaaaaaaaaaaddcbaa............",
                "............aabbcccaaaaaaaaaaacccbbaa...........",
                "............aabbbfgfaaaaaaafgfccbbbaa...........",
                "............aabbbfffaafgfaafffccfgfaa...........",
                "............aabbbfffaafffaafffcbfffaa...........",
                "............aabbbbbaaafffaaaaabbfffaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "...........aabbbbbbaaaaaaaaaaabbbbbbaa..........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbhghghghghbbbbbbaa...........",
                "............aabbbbbbhhhhhhhhhbbbbbbaa...........",
                ".............aabbbbbhhhhhhhhhbbbbbaa............",
                ".............aabbbbbbbbbbbbbbbbbbbaa............",
                "............caaabbcbbbbbcbbbbbcbbaaac...........",
                "............c.aabbcbbbbbcbbbbbcbbaa.c...........",
                "............c..aabcbbbbbacbbbbcbaa..c...........",
                "...........ac..aaacbbbbbbcbbbacaaa..c...........",
                "...........c....aacbbbbbbcbbbcaaa...c...........",
                "...........c.....acaabbbbacbacaa....c...........",
                "...........c......caaaaabacaaca.....c...........",
                "...........c......acaaaaaacaac......ac..........",
                "..........ac......ac....a.c.ac......ac..........",
                "..........ac......ac......acac......ac..........",
                "..........c.......ac......acc.......ac..........",
                "..........c.......ac......acc.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................e.......................",
                "....................eeeeeeeee...................",
                "..................eeeeeeeeeeeee.................",
                "................eeeeeeccccceeeeee...............",
                "...............eeeeccccccccccceeee..............",
                "..............eeeeccccccccccccceeee.............",
                ".............eeeedddddddddddddddeeee............",
                ".............eeecdddddddddddddddceee............",
                "............eeeacdddddddddddddddcaeee...........",
                "............ee.acdddddddddddddddca.ee...........",
                "...........eeeaccdddddddddddddddccaeee..........",
                "...........eeaaacdddddddddddddddcaaaee..........",
                "..........eeeaabcdddddddddddddddcbaaeee.........",
                "..........ee.aabcddaaaaaaaaaaaddcbaa.ee.........",
                "..........eeaabbcccaaaaaaaaaaacccbbaaee.........",
                "..........eeaabbbhghaaaaaaahghccbbbaaee.........",
                "..........eeaabbbhhhaahghaahhhcchghaaee.........",
                "..........eeaabbbhhhaahhhaahhhcbhhhaaee.........",
                ".........eeeaabbbbbaaahhhaaaaabbhhhaaeee........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeabbbbbbaaaaaaaaaaabbbbbbaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbbbbbbbbbbbbbbbbbaaee.........",
                "..........eeeabbbbbbbbbbbbbbbbbbbbbaeee.........",
                "...........eeabbbbbbhghghghghbbbbbbaee..........",
                "...........eeebbbbbbhhhhhhhhhbbbbbbeee..........",
                "............eeabbbbbhhhhhhhhhbbbbbaee...........",
                "............eeebbbbbbbbbbbbbbbbbbbeee...........",
                "............ceeebbcbbbbbcbbbbbcbbeeec...........",
                "............ceeeebcbbbbbcbbbbbcbeeeec...........",
                "............c.eeeecbbbbbacbbbbceeee.c...........",
                "...........c...eeeebbbbbbcbbbceeee..c...........",
                "...........c....eeeeeebbbcbeeeeee...c...........",
                "...........c.....aeeeeeeeeeeeeea....c...........",
                "...........c......aceeeeeeeeeca.....ac..........",
                "..........ac......acaaaaeaacac......ac..........",
                "..........ac......ac....a.acac......ac..........",
                "..........c.......ac......acc.......ac..........",
                "..........c.......ac......a.c.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "........................e.......................",
                "....................eeeeeeeee...................",
                "..................eeeeeeeeeeeee.................",
                "................eeeeeeccccceeeeee...............",
                "...............eeeeccccccccccceeee..............",
                "..............eeeeccccccccccccceeee.............",
                ".............eeeedddddddddddddddeeee............",
                ".............eeecdddddddddddddddceee............",
                "............eeeacdddddddddddddddcaeee...........",
                "............ee.acdddddddddddddddca.ee...........",
                "...........eeeaccdddddddddddddddccaeee..........",
                "...........eeaaacdddddddddddddddcaaaee..........",
                "..........eeeaabcdddddddddddddddcbaaeee.........",
                "..........ee.aabcddaaaaaaaaaaaddcbaa.ee.........",
                "..........eeaabbcccaaaaaaaaaaacccbbaaee.........",
                "..........eeaabbbhghaaaaaaahghccbbbaaee.........",
                "..........eeaabbbhhhaahghaahhhcchghaaee.........",
                "..........eeaabbbhhhaahhhaahhhcbhhhaaee.........",
                ".........eeeaabbbbbaaahhhaaaaabbhhhaaeee........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeabbbbbbaaaaaaaaaaabbbbbbaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbbbbbbbbbbbbbbbbbaaee.........",
                "..........eeeabbbbbbbbbbbbbbbbbbbbbaeee.........",
                "...........eeabbbbbbhghghghghbbbbbbaee..........",
                "...........eeebbbbbbhhhhhhhhhbbbbbbeee..........",
                "............eeabbbbbhhhhhhhhhbbbbbaee...........",
                "............eeebbbbbbbbbbbbbbbbbbbeee...........",
                "............ceeebbcbbbbbcbbbbbcbbeeec...........",
                "............ceeeebcbbbbbcbbbbbcbeeeec...........",
                "...........ac.eeeecbbbbbbcbbbaceeee.c...........",
                "...........c...eeeebbbbbbcbbbceeee..c...........",
                "...........c....eeeeeebbbaceeeeee...c...........",
                "...........c.....aeeeeeeeeeeeeea....ac..........",
                "..........ac......aceeeeeeeeeca.....ac..........",
                "..........c.......acaaaaeaacc.......ac..........",
                "..........c.......ac....a.a.c.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................e.......................",
                "....................eeeeeeeee...................",
                "..................eeeeeeeeeeeee.................",
                "................eeeeeeccccceeeeee...............",
                "...............eeeeccccccccccceeee..............",
                "..............eeeeccccccccccccceeee.............",
                ".............eeeedddddddddddddddeeee............",
                ".............eeecdddddddddddddddceee............",
                "............eeeacdddddddddddddddcaeee...........",
                "............ee.acdddddddddddddddca.ee...........",
                "...........eeeaccdddddddddddddddccaeee..........",
                "...........eeaaacdddddddddddddddcaaaee..........",
                "..........eeeaabcdddddddddddddddcbaaeee.........",
                "..........ee.aabcddaaaaaaaaaaaddcbaa.ee.........",
                "..........eeaabbcccaaaaaaaaaaacccbbaaee.........",
                "..........eeaabbbhghaaaaaaahghccbbbaaee.........",
                "..........eeaabbbhhhaahghaahhhcchghaaee.........",
                "..........eeaabbbhhhaahhhaahhhcbhhhaaee.........",
                ".........eeeaabbbbbaaahhhaaaaabbhhhaaeee........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeabbbbbbaaaaaaaaaaabbbbbbaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbbbbbbbbbbbbbbbbbaaee.........",
                "..........eeeabbbbbbbbbbbbbbbbbbbbbaeee.........",
                "...........eeabbbbbbhghghghghbbbbbbaee..........",
                "...........eeebbbbbbhhhhhhhhhbbbbbbeee..........",
                "............eeabbbbbhhhhhhhhhbbbbbaee...........",
                "............eeebbbbbbbbbbbbbbbbbbbeee...........",
                "............ceeebbcbbbbbcbbbbbcbbeeec...........",
                "............ceeeebcbbbbbcbbbbbcbeeeec...........",
                "............c.eeeecbbbbbacbbbbceeee.c...........",
                "...........c...eeeebbbbbbcbbbceeee..c...........",
                "...........c....eeeeeebbbcbeeeeee...c...........",
                "...........c.....aeeeeeeeeeeeeea....c...........",
                "...........c......aceeeeeeeeeca.....ac..........",
                "..........ac......acaaaaeaacac......ac..........",
                "..........ac......ac....a.acac......ac..........",
                "..........c.......ac......acc.......ac..........",
                "..........c.......ac......a.c.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "........................e.......................",
                "....................eeeeeeeee...................",
                "..................eeeeeeeeeeeee.................",
                "................eeeeeeccccceeeeee...............",
                "...............eeeeccccccccccceeee..............",
                "..............eeeeccccccccccccceeee.............",
                ".............eeeedddddddddddddddeeee............",
                ".............eeecdddddddddddddddceee............",
                "............eeeacdddddddddddddddcaeee...........",
                "............ee.acdddddddddddddddca.ee...........",
                "...........eeeaccdddddddddddddddccaeee..........",
                "...........eeaaacdddddddddddddddcaaaee..........",
                "..........eeeaabcdddddddddddddddcbaaeee.........",
                "..........ee.aabcddaaaaaaaaaaaddcbaa.ee.........",
                "..........eeaabbcccaaaaaaaaaaacccbbaaee.........",
                "..........eeaabbbhghaaaaaaahghccbbbaaee.........",
                "..........eeaabbbhhhaahghaahhhcchghaaee.........",
                "..........eeaabbbhhhaahhhaahhhcbhhhaaee.........",
                ".........eeeaabbbbbaaahhhaaaaabbhhhaaeee........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeabbbbbbaaaaaaaaaaabbbbbbaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbbbbbbbbbbbbbbbbbaaee.........",
                "..........eeeabbbbbbbbbbbbbbbbbbbbbaeee.........",
                "...........eeabbbbbbhghghghghbbbbbbaee..........",
                "...........eeebbbbbbhhhhhhhhhbbbbbbeee..........",
                "............eeabbbbbhhhhhhhhhbbbbbaee...........",
                "............eeebbbbbbbbbbbbbbbbbbbeee...........",
                "............ceeebbcbbbbbcbbbbbcbbeeec...........",
                "............ceeeebcbbbbbcbbbbbcbeeeec...........",
                "............c.eeeecbbbbbacbbbbceeee.c...........",
                "...........ac..eeeebbbbbbcbbbaeeee..c...........",
                "...........c....eeeeeebbbcbeeeeee...c...........",
                "...........c.....aeeeeeeeeeeeeea....c...........",
                "...........c......caeeeeeeeeeca.....c...........",
                "...........c......acaaaaeacaac......ac..........",
                "..........ac......ac....a.c.ac......ac..........",
                "..........ac......ac......acac......ac..........",
                "..........c.......ac......acc.......ac..........",
                "..........c.......ac......acc.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..................d...d...d...d...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaaccccccccccccccccc......c......",
                "...bfffbbbbbaaaaaaaccccccccccccccccaa...c.......",
                "...bfffbbbbbaaaaaacccccccccccccccccaaa.c........",
                "...bbbbbbbbbaaaaaacccccccccccccccccbbac.........",
                "...bbbbbbbbbaaaaaacccccccccccccccccbbcaa........",
                ".....ghghghghaaaaccccccccccccccccccbbbaa........",
                ".....hhhhhhhhaaccccccccccccccccccccbbbbaa.......",
                "...........aabbccccccccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaabaaaa...ab........",
                "..............b...aaaaabaaaaaaaba......b........",
                "..............b.......ab.a.....b.......ab.......",
                "..............b........b.......ab.......ab......",
                "..............b........b........b.......ab......",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab........ab.......ab....",
                "..............ab.......ab........ab.......a.b...",
                "..............ab........ab.......a.b.......ab...",
                "..............ab........ab........ab.......a.b..",
                "..............a.........a.........a.........a...",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..................d...d...d...d...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaaccccccccccccccccc......c......",
                "...bfffbbbbbaaaaaaaccccccccccccccccaa...c.......",
                "...bfffbbbbbaaaaaacccccccccccccccccaaa.c........",
                "...bbbbbbbbbaaaaaacccccccccccccccccbbac.........",
                "...bbbbbbbbbaaaaaacccccccccccccccccbbcaa........",
                ".....ghghghghaaaaccccccccccccccccccbbbaa........",
                ".....hhhhhhhhaaccccccccccccccccccccbbbbaa.......",
                "...........aabbccccccccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaabaaaa...b.........",
                ".............ab...aaaabaaaaaaabaa......b........",
                ".............b........b..a....ab.......b........",
                ".............b........b.......ab.......ab.......",
                ".............b........b.......ab.......ab.......",
                "............ab.......ab........b........b.......",
                "............ab.......ab........b........ab......",
                "............b........ab........ab.......ab......",
                "............b........ab........ab.......a.b.....",
                "...........ab........ab........ab........ab.....",
                "...........a.........a.........a.........a......",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..................d...d...d...d...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaaccccccccccccccccc......c......",
                "...bfffbbbbbaaaaaaaccccccccccccccccaa...c.......",
                "...bfffbbbbbaaaaaacccccccccccccccccaaa.c........",
                "...bbbbbbbbbaaaaaacccccccccccccccccbbac.........",
                "...bbbbbbbbbaaaaaacccccccccccccccccbbcaa........",
                ".....ghghghghaaaaccccccccccccccccccbbbaa........",
                ".....hhhhhhhhaaccccccccccccccccccccbbbbaa.......",
                "...........aabbccccccccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaabaaaa...ab........",
                "..............b...aaaaabaaaaaaaba......b........",
                "..............b.......ab.a.....b.......ab.......",
                "..............b........b.......ab.......ab......",
                "..............b........b........b.......ab......",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab........ab.......ab....",
                "..............ab.......ab........ab.......a.b...",
                "..............ab........ab.......a.b.......ab...",
                "..............ab........ab........ab.......a.b..",
                "..............a.........a.........a.........a...",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..................d...d...d...d...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaaccccccccccccccccc......c......",
                "...bfffbbbbbaaaaaaaccccccccccccccccaa...c.......",
                "...bfffbbbbbaaaaaacccccccccccccccccaaa.c........",
                "...bbbbbbbbbaaaaaacccccccccccccccccbbac.........",
                "...bbbbbbbbbaaaaaacccccccccccccccccbbcaa........",
                ".....ghghghghaaaaccccccccccccccccccbbbaa........",
                ".....hhhhhhhhaaccccccccccccccccccccbbbbaa.......",
                "...........aabbccccccccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaaabaaa....b........",
                "..............ab..aaaaabaaaaaaaba......ab.......",
                "...............b.......b.a......b.......b.......",
                "...............b........b.......ab.......b......",
                "...............ab.......b........b.......ab.....",
                "...............ab.......ab.......ab.......ab....",
                "................b........b........ab.......ab...",
                "................ab.......ab.......ab........ab..",
                "................ab.......ab........ab.......ab..",
                "................ab........ab.......a.b.......ab.",
                ".................ab.......ab........ab........ab",
                ".................ab........ab.......a.b.......a.",
                ".................a.........a.........a.........a",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..................d...d...d...d...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaaccccccccccccccccc......c......",
                "...bhhhbbbbbaaaaagacccgccccgcccccccaa...c.......",
                "...bhhhbbbbbaaaaagccccgccccgcccccccaaa.c........",
                "...bbbbbbbbbaaaaagccccgccccgcccccccbbac.........",
                "...bbbbbbbbbaaaaagccccgccccgcccccccbbcaa........",
                ".....ghghghghaaaagccccgccccgcccccccbbbaa........",
                ".....hhhhhhhhaaccgccccgccccgcccccccbbbbaa.......",
                "...........aabbccccccccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaabaaaa...ab........",
                "..............b...aaaaabaaaaaaaba......b........",
                "..............b.......ab.a.....b.......ab.......",
                "..............b........b.......ab.......ab......",
                "..............b........b........b.......ab......",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab........ab.......ab....",
                "..............ab.......ab........ab.......a.b...",
                "..............ab........ab.......a.b.......ab...",
                "..............ab........ab........ab.......a.b..",
                "..............a.........a.........a.........a...",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..................d...d...d...d...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaaccccccccccccccccc......c......",
                "...bhhhbbbbbaaaaagacccgccccgcccccccaa...c.......",
                "...bhhhbbbbbaaaaagccccgccccgcccccccaaa.c........",
                "...bbbbbbbbbaaaaagccccgccccgcccccccbbac.........",
                "...bbbbbbbbbaaaaagccccgccccgcccccccbbcaa........",
                ".....ghghghghaaaagccccgccccgcccccccbbbaa........",
                ".....hhhhhhhhaaccgccccgccccgcccccccbbbbaa.......",
                "...........aabbccccccccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaabaaaa...b.........",
                ".............ab...aaaabaaaaaaabaa......b........",
                ".............b........b..a....ab.......b........",
                ".............b........b.......ab.......ab.......",
                ".............b........b.......ab.......ab.......",
                "............ab.......ab........b........b.......",
                "............ab.......ab........b........ab......",
                "............b........ab........ab.......ab......",
                "............b........ab........ab.......a.b.....",
                "...........ab........ab........ab........ab.....",
                "...........a.........a.........a.........a......",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..................d...d...d...d...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaaccccccccccccccccc......c......",
                "...bhhhbbbbbaaaaagacccgccccgcccccccaa...c.......",
                "...bhhhbbbbbaaaaagccccgccccgcccccccaaa.c........",
                "...bbbbbbbbbaaaaagccccgccccgcccccccbbac.........",
                "...bbbbbbbbbaaaaagccccgccccgcccccccbbcaa........",
                ".....ghghghghaaaagccccgccccgcccccccbbbaa........",
                ".....hhhhhhhhaaccgccccgccccgcccccccbbbbaa.......",
                "...........aabbccccccccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaabaaaa...ab........",
                "..............b...aaaaabaaaaaaaba......b........",
                "..............b.......ab.a.....b.......ab.......",
                "..............b........b.......ab.......ab......",
                "..............b........b........b.......ab......",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab........ab.......ab....",
                "..............ab.......ab........ab.......a.b...",
                "..............ab........ab.......a.b.......ab...",
                "..............ab........ab........ab.......a.b..",
                "..............a.........a.........a.........a...",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..................d...d...d...d...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaaccccccccccccccccc......c......",
                "...bhhhbbbbbaaaaagacccgccccgcccccccaa...c.......",
                "...bhhhbbbbbaaaaagccccgccccgcccccccaaa.c........",
                "...bbbbbbbbbaaaaagccccgccccgcccccccbbac.........",
                "...bbbbbbbbbaaaaagccccgccccgcccccccbbcaa........",
                ".....ghghghghaaaagccccgccccgcccccccbbbaa........",
                ".....hhhhhhhhaaccgccccgccccgcccccccbbbbaa.......",
                "...........aabbccccccccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaaabaaa....b........",
                "..............ab..aaaaabaaaaaaaba......ab.......",
                "...............b.......b.a......b.......b.......",
                "...............b........b.......ab.......b......",
                "...............ab.......b........b.......ab.....",
                "...............ab.......ab.......ab.......ab....",
                "................b........b........ab.......ab...",
                "................ab.......ab.......ab........ab..",
                "................ab.......ab........ab.......ab..",
                "................ab........ab.......a.b.......ab.",
                ".................ab.......ab........ab........ab",
                ".................ab........ab.......a.b.......a.",
                ".................a.........a.........a.........a",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                "................................................",
                "........................g.......................",
                ".....................ciiiicc....................",
                "...................ccciiiicccc..................",
                "...................ccciiiicccc..................",
                "..................cccciiiiccccc.................",
                ".................ccccciiiicccccc................",
                "................acddddiiiidddddca...............",
                "................acddddiiiidddddca...............",
                "...............aacdddddddddddddcaa..............",
                "...............accdddddddddddddcca..............",
                "..............aabcdddddddddddddcbaa.............",
                "..............aabcdddddddddddddcbaa.............",
                ".............aaabcccccccccccccccbaaa............",
                ".............aabbciiiiicccciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbbiccccccccccbbbbaa............",
                ".............aabbbbibcccccccbbbbbbaa............",
                ".............aacbbbibbbbcbbbbbbbbcaa............",
                "............aacbbbbibbbbbbbbbbbbbbcaa...........",
                ".............acbbbbbbbbbbbbbbbbbbbca............",
                ".............cabbbbbbbbbibbbbbbbbbac............",
                "............caabbbbbbbbbibbbbbbbbbaac...........",
                "...........c.aabbbbbbbbbibbbbbbbbbaa.c..........",
                "...........c.aabbbbbbbbbibbbbbbbbbaa.c..........",
                "..........c..aabbbbbbbbbbbbbbbbbbbaa..c.........",
                ".........c...aaabbcbbbcbbbcbbicbbaaa...c........",
                "........c.....aabbcbbbcbbbcbbicbbaa.....c.......",
                "........c.....aabbcbbbcbbbcbbicbbaa.....c.......",
                ".......c.......aabcbbbacbbcbbiacaa.......c......",
                "...............aaacbbbbcbacbbbbcaa..............",
                "................aacbbbbcbacbbbbca...............",
                "................aacbbbbcbacbbbaca...............",
                ".................acabbbcbacbbaac................",
                ".................caaabbaccbbaaaac...............",
                ".................c.aaaaaccaaaa.ac...............",
                ".................c...aaaccaa...ac...............",
                ".................c.....acc.....ac...............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "........................g.......................",
                ".....................ciiiicc....................",
                "...................ccciiiicccc..................",
                "...................ccciiiicccc..................",
                "..................cccciiiiccccc.................",
                ".................ccccciiiicccccc................",
                "................acddddiiiidddddca...............",
                "................acddddiiiidddddca...............",
                "...............aacdddddddddddddcaa..............",
                "...............accdddddddddddddcca..............",
                "..............aabcdddddddddddddcbaa.............",
                "..............aabcdddddddddddddcbaa.............",
                ".............aaabcccccccccccccccbaaa............",
                ".............aabbciiiiicccciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbbcccccccccccbbbbaa............",
                ".............aabbbbbbcccccccbibbbbaa............",
                ".............aacbbbbbbbbcbbbbibbbcaa............",
                "............aacbbbbibbbbbbbbbibbbbcaa...........",
                ".............acbbbbibbbbbbbbbibbbbca............",
                ".............cabbbbibbbbbbbbbbbbbbac............",
                "............caabbbbibbbbbbbbbbbbbbaac...........",
                "...........c.aabbbbbbbbbbbbbbbbbbbaa.c..........",
                "...........c.aabbbbbbbbbibbbbbbbbbaa.c..........",
                "..........c..aabbbbbbbbbibbbbbbbbbaa..c.........",
                ".........c...aaabbcbbbcbibcbbbcbbaaa...c........",
                "........c.....aabbcbbbcbibcbbbcbbaa.....c.......",
                "........c.....aabbcbbbcbbbcbbbcbbaa.....c.......",
                ".......c.......aabcbbbacbbcbbbacaa.......c......",
                "...............aaacbbbbcbacbbbbcaa..............",
                "................aacbbbbcbacbbbbca...............",
                "................aacbbbbcbacbbbaca...............",
                ".................caabbbaccbbbaaac...............",
                ".................caaabbaccbbaaaac...............",
                ".................c.aaaaaccaaaa.ac...............",
                "................ac...aaaacaa....c...............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................g.......................",
                ".....................ciiiicc....................",
                "...................ccciiiicccc..................",
                "...................ccciiiicccc..................",
                "..................cccciiiiccccc.................",
                ".................ccccciiiicccccc................",
                "................acddddiiiidddddca...............",
                "................acddddiiiidddddca...............",
                "...............aacdddddddddddddcaa..............",
                "...............accdddddddddddddcca..............",
                "..............aabcdddddddddddddcbaa.............",
                "..............aabcdddddddddddddcbaa.............",
                ".............aaabcccccccccccccccbaaa............",
                ".............aabbciiiiicccciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbbcccccccccccbbbbaa............",
                ".............aabbbbbbcccccccbbbbbbaa............",
                ".............aacbbbbbbbbcbbbbbbbbcaa............",
                "............aacbbbbbbbbbbbbbbbbbbbcaa...........",
                ".............acbbbbbbbbbbbbbbibbbbca............",
                ".............cabbbbbbbbbbbbbbibbbbac............",
                "............caabbbbibbbbbbbbbibbbbaac...........",
                "...........c.aabbbbibbbbbbbbbibbbbaa.c..........",
                "...........c.aabbbbibbbbbbbbbbbbbbaa.c..........",
                "..........c..aabbbbibbbbbbbbbbbbbbaa..c.........",
                ".........c...aaabbcbbbcbbbcbbbcbbaaa...c........",
                "........c.....aabbcbbbcbibcbbbcbbaa.....c.......",
                "........c.....aabbcbbbcbibcbbbcbbaa.....c.......",
                ".......c.......aabcbbbacibcbbbacaa.......c......",
                "...............aaacbbbbciacbbbbcaa..............",
                "................aacbbbbcbacbbbbca...............",
                "................aacbbbbcbacbbbaca...............",
                ".................acabbbcbacbbaac................",
                ".................caaabbaccbbaaaac...............",
                ".................c.aaaaaccaaaa.ac...............",
                ".................c...aaaccaa...ac...............",
                ".................c.....acc.....ac...............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "........................g.......................",
                ".....................ciiiicc....................",
                "...................ccciiiicccc..................",
                "...................ccciiiicccc..................",
                "..................cccciiiiccccc.................",
                ".................ccccciiiicccccc................",
                "................acddddiiiidddddca...............",
                "................acddddiiiidddddca...............",
                "...............aacdddddddddddddcaa..............",
                "...............accdddddddddddddcca..............",
                "..............aabcdddddddddddddcbaa.............",
                "..............aabcdddddddddddddcbaa.............",
                ".............aaabcccccccccccccccbaaa............",
                ".............aabbciiiiicccciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbbcccccccccccbbbbaa............",
                ".............aabbbbbbcccccccbbbbbbaa............",
                ".............aacbbbbbbbbibbbbbbbbcaa............",
                "............aacbbbbbbbbbibbbbbbbbbcaa...........",
                ".............acbbbbbbbbbibbbbbbbbbca............",
                ".............cabbbbbbbbbibbbbbbbbbac............",
                "............caabbbbbbbbbbbbbbbbbbbaac...........",
                "...........c.aabbbbbbbbbbbbbbibbbbaa.c..........",
                "...........c.aabbbbbbbbbbbbbbibbbbaa.c..........",
                "..........c..aabbbbibbbbbbbbbibbbbaa..c.........",
                ".........c...aaabbcibbcbbbcbbicbbaaa...c........",
                "........c.....aabbcibbcbbbcbbbcbbaa.....c.......",
                "........c.....aabbcibbcbbbcbbbcbbaa.....c.......",
                ".......c.......aabcbbbacbbcbbbacaa.......c......",
                "...............aabcbbbacbbcbbbacaa..............",
                "................aacbbbbcbacbbbbca...............",
                "................aacbbbbcbacbbbaca...............",
                ".................acabbbcbacbbaac................",
                ".................acaabbcbacbaaac................",
                ".................c.aaaaaccaaaa.ac...............",
                ".................c...aaaccaa...ac...............",
                ".................c.....acc.....ac...............",
                ".................c.....acc.....ac...............",
                "................ac......ac......c...............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "........................e.......................",
                "....................eeeeeeeee...................",
                "..................eeeeeeeeeeeee.................",
                ".................eeeeeeiiieeeeee................",
                "................eeeecciiiiccceeee...............",
                "...............eeeeccciiiicccceeee..............",
                "..............eeeccccciiiicccccceee.............",
                "..............eeecddddiiiidddddceee.............",
                ".............eeeacddddiiiidddddcaeee............",
                ".............eeaacdddddddddddddcaaee............",
                "............eeeaccdddddddddddddccaeee...........",
                "............eeaabcdddddddddddddcbaaee...........",
                "...........eeeaabcdddddddddddddcbaaeee..........",
                "...........eeaaabcccccccccccccccbaaaee..........",
                "...........eeaabbciiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbbiccccccccccbbbbaaee..........",
                "...........eeaabbbbibcccccccbbbbbbaaee..........",
                "..........eeeaacbbbibbbbcbbbbbbbbcaaeee.........",
                "...........eeacbbbbibbbbbbbbbbbbbbcaee..........",
                "...........eeacbbbbbbbbbbbbbbbbbbbcaee..........",
                "...........eecabbbbbbbbbibbbbbbbbbacee..........",
                "...........eeaabbbbbbbbbibbbbbbbbbaaee..........",
                "...........eeaabbbbbbbbbibbbbbbbbbaaee..........",
                "...........eeaabbbbbbbbbibbbbbbbbbaaee..........",
                "..........ceeeabbbbbbbbbbbbbbbbbbbaeeec.........",
                ".........c..eeaabbcbbbcbbbcbbicbbaaee..c........",
                "........c...eeeabbcbbbcbbbcbbicbbaeee...c.......",
                "........c....eeabbcbbbcbbbcbbicbbaee....c.......",
                ".......c.....eeeabcbbbacbbcbbiacaeee.....c......",
                "..............eeeacbbbbcbacbbbbceee.............",
                "..............eeeacbbbbcbacbbbbceee.............",
                "...............eeeebbbbcbacbbbeeee..............",
                "................eeeebbbcbacbbeeee...............",
                ".................eeeeeeacceeeeeec...............",
                ".................ceeeeeeeeeeeeeac...............",
                ".................c..eeeeeeeee..ac...............",
                ".................c.....aec.....ac...............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "........................e.......................",
                "....................eeeeeeeee...................",
                "..................eeeeeeeeeeeee.................",
                ".................eeeeeeiiieeeeee................",
                "................eeeecciiiiccceeee...............",
                "...............eeeeccciiiicccceeee..............",
                "..............eeeccccciiiicccccceee.............",
                "..............eeecddddiiiidddddceee.............",
                ".............eeeacddddiiiidddddcaeee............",
                ".............eeaacdddddddddddddcaaee............",
                "............eeeaccdddddddddddddccaeee...........",
                "............eeaabcdddddddddddddcbaaee...........",
                "...........eeeaabcdddddddddddddcbaaeee..........",
                "...........eeaaabcccccccccccccccbaaaee..........",
                "...........eeaabbciiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbbcccccccccccbbbbaaee..........",
                "...........eeaabbbbbbcccccccbibbbbaaee..........",
                "..........eeeaacbbbbbbbbcbbbbibbbcaaeee.........",
                "...........eeacbbbbibbbbbbbbbibbbbcaee..........",
                "...........eeacbbbbibbbbbbbbbibbbbcaee..........",
                "...........eecabbbbibbbbbbbbbbbbbbacee..........",
                "...........eeaabbbbibbbbbbbbbbbbbbaaee..........",
                "...........eeaabbbbbbbbbbbbbbbbbbbaaee..........",
                "...........eeaabbbbbbbbbibbbbbbbbbaaee..........",
                "..........ceeeabbbbbbbbbibbbbbbbbbaeeec.........",
                ".........c..eeaabbcbbbcbibcbbbcbbaaee..c........",
                "........c...eeeabbcbbbcbibcbbbcbbaeee...c.......",
                "........c....eeabbcbbbcbbbcbbbcbbaee....c.......",
                ".......c.....eeeabcbbbacbbcbbbacaeee.....c......",
                "..............eeeacbbbbcbacbbbbceee.............",
                "..............eeeacbbbbcbacbbbbceee.............",
                "...............eeeebbbbcbacbbbeeee..............",
                "................eeeebbbaccbbbeeee...............",
                ".................eeeeeeacceeeeeec...............",
                ".................ceeeeeeeeeeeeeac...............",
                "................ac..eeeeeeeee...c...............",
                "................ac......ec......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "........................e.......................",
                "....................eeeeeeeee...................",
                "..................eeeeeeeeeeeee.................",
                ".................eeeeeeiiieeeeee................",
                "................eeeecciiiiccceeee...............",
                "...............eeeeccciiiicccceeee..............",
                "..............eeeccccciiiicccccceee.............",
                "..............eeecddddiiiidddddceee.............",
                ".............eeeacddddiiiidddddcaeee............",
                ".............eeaacdddddddddddddcaaee............",
                "............eeeaccdddddddddddddccaeee...........",
                "............eeaabcdddddddddddddcbaaee...........",
                "...........eeeaabcdddddddddddddcbaaeee..........",
                "...........eeaaabcccccccccccccccbaaaee..........",
                "...........eeaabbciiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbbcccccccccccbbbbaaee..........",
                "...........eeaabbbbbbcccccccbbbbbbaaee..........",
                "..........eeeaacbbbbbbbbcbbbbbbbbcaaeee.........",
                "...........eeacbbbbbbbbbbbbbbbbbbbcaee..........",
                "...........eeacbbbbbbbbbbbbbbibbbbcaee..........",
                "...........eecabbbbbbbbbbbbbbibbbbacee..........",
                "...........eeaabbbbibbbbbbbbbibbbbaaee..........",
                "...........eeaabbbbibbbbbbbbbibbbbaaee..........",
                "...........eeaabbbbibbbbbbbbbbbbbbaaee..........",
                "..........ceeeabbbbibbbbbbbbbbbbbbaeeec.........",
                ".........c..eeaabbcbbbcbbbcbbbcbbaaee..c........",
                "........c...eeeabbcbbbcbibcbbbcbbaeee...c.......",
                "........c....eeabbcbbbcbibcbbbcbbaee....c.......",
                ".......c.....eeeabcbbbacibcbbbacaeee.....c......",
                "..............eeeacbbbbciacbbbbceee.............",
                "..............eeeacbbbbcbacbbbbceee.............",
                "...............eeeebbbbcbacbbbeeee..............",
                "................eeeebbbcbacbbeeee...............",
                ".................eeeeeeacceeeeeec...............",
                ".................ceeeeeeeeeeeeeac...............",
                ".................c..eeeeeeeee..ac...............",
                ".................c.....aec.....ac...............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "....................eeeeeeeee...................",
                "..................eeeeeeeeeeeee.................",
                ".................eeeeeeiiieeeeee................",
                "................eeeecciiiiccceeee...............",
                "...............eeeeccciiiicccceeee..............",
                "..............eeeccccciiiicccccceee.............",
                "..............eeecddddiiiidddddceee.............",
                ".............eeeacddddiiiidddddcaeee............",
                ".............eeaacdddddddddddddcaaee............",
                "............eeeaccdddddddddddddccaeee...........",
                "............eeaabcdddddddddddddcbaaee...........",
                "...........eeeaabcdddddddddddddcbaaeee..........",
                "...........eeaaabcccccccccccccccbaaaee..........",
                "...........eeaabbciiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbbcccccccccccbbbbaaee..........",
                "...........eeaabbbbbbcccccccbbbbbbaaee..........",
                "..........eeeaacbbbbbbbbibbbbbbbbcaaeee.........",
                "...........eeacbbbbbbbbbibbbbbbbbbcaee..........",
                "...........eeacbbbbbbbbbibbbbbbbbbcaee..........",
                "...........eecabbbbbbbbbibbbbbbbbbacee..........",
                "...........eeaabbbbbbbbbbbbbbbbbbbaaee..........",
                "...........eeaabbbbbbbbbbbbbbibbbbaaee..........",
                "...........eeaabbbbbbbbbbbbbbibbbbaaee..........",
                "..........ceeeabbbbibbbbbbbbbibbbbaeeec.........",
                ".........c..eeaabbcibbcbbbcbbicbbaaee..c........",
                "........c...eeeabbcibbcbbbcbbbcbbaeee...c.......",
                "........c....eeabbcibbcbbbcbbbcbbaee....c.......",
                ".......c.....eeeabcbbbacbbcbbbacaeee.....c......",
                "..............eeebcbbbacbbcbbbaceee.............",
                "..............eeeacbbbbcbacbbbbceee.............",
                "...............eeeebbbbcbacbbbeeee..............",
                "................eeeebbbcbacbbeeee...............",
                ".................eeeeeecbaeeeeee................",
                ".................ceeeeeeeeeeeeeac...............",
                ".................c..eeeeeeeee..ac...............",
                ".................c.....aec.....ac...............",
                ".................c.....acc.....ac...............",
                "................ac......ac......c...............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                ".....f..................a.......................",
                "................aaaaaaaacaaaaaaaa...............",
                ".............aaacccccccfcccccccccaaa............",
                "...........aacccccccccccccccccccccccaa..........",
                "..........agcccccccccccccccccccccccccca..f......",
                "........aaccccccccccccccccccccccfccccccaa.......",
                "........acddddddddddddddddgddddddddddddca.......",
                ".......aacddddfdddfddddddddddddddddddddcaa......",
                ".......accddgddddddddddddddddddddddddddcca......",
                "......aaacddddddddddddddddddddddfddddddcaaa.....",
                ".......aaccccccccccccccccgccccccccccccccaa......",
                ".......aaacccccccccfcccccccccccccccccccaaa......",
                "........aaacccccccccccccccccccccccccccaaa.......",
                "........aaaaacccccccccccccccccccccccaaaaa.......",
                "..........aaaaaacccccccccccccccccaaaaaa.........",
                "...........aaaaaaaaaaaaacaaaaaaaaaaaaa..........",
                ".............aaaaaffffaaaaaffffaaaaa............",
                "................aaffffaaaaaffffaa...............",
                "..................ffffddaddffff.................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "...................aaagagagaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "............c....c.aadddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........ac....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....ca.c....ac......a.c.....",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "........f...............a.......................",
                "................aaaaaaaacaaaaaaaa...............",
                ".............aaaccccccccccfccccccaaa............",
                "...........aacccccccccccccccccccccccaa..........",
                "......f...agcccccccccccccccccccccccccca.........",
                "........aaccccccccccccccccccccccfccccccaa.......",
                "........acddddddddddddddddgddddddddddddca.......",
                ".......aacdddddddffddddddddddddddddddddcaa......",
                ".......accddgddddddddddddddddddddddddddcca......",
                "......aaacdddddddddddddddddddddddddfdddcaaa.....",
                ".......aaccccccccccccccccgccccccccccccccaa......",
                ".......aaacccccccccfcccccccccccccccccccaaa......",
                "........aaacccccccccccccccccccccccccccaaa.......",
                "........aaaaacccccccccccccccccccccccaaaaa.......",
                "..........aaaaaacccccccccccccccccaaaaaa.........",
                "...........aaaaaaaaaaaaacaaaaaaaaaaaaa..........",
                ".............aaaaaffffaaaaaffffaaaaa............",
                "................aaffffaaaaaffffaa...............",
                "..................ffffddaddffff.................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "...................aaagagagaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "............c....c.aadddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........c.....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....ac......ac......c.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....cac.....ac......ac......",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "........................a.......................",
                "................aaaaaaaacaaaaaaaa.....f.........",
                ".............aaacccccccccccccccccaaa............",
                "...........aacccccccccccccccccccccccaa..........",
                "..........afcccccccccccccccccccccccccca.........",
                "........aaccccccccccccccccccccccfccccccaa.......",
                "........acddddddddddddddddgddfdddddddddca.......",
                ".......aacddddddddfddddddddddddddddddddcaa......",
                ".......acfddgddddddddddddddddddddddddddcca......",
                "......aaacdddddddddddddddddddddddddddddcaaa.....",
                ".......aaccccccccccccccccgccccccccccccccaa......",
                ".......aaacccccccccffccccccccccccccccccaaa......",
                "........aaacccccccccccccccccccccccccccaaa.......",
                "........aaaaacccccccccccccccccccccccaaaaa.......",
                "..........aaaaaacccccccccccccccccaaaaaa.........",
                "...........aaaaaaaaaaaaacaaaaaaaaaaaaa..........",
                ".............aaaaaffffaaaaaffffaaaaa............",
                "................aaffffaaaaaffffaa...............",
                "..................ffffddaddffff.................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "...................aaagagagaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "............c....c.aadddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........ac....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....ca.c....ac......a.c.....",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................a.......................",
                "................aaaaaaaacaaaaaaaa...............",
                ".............aaacccccccccccccccccaaa............",
                "...........aaccccccccccfccccccccccccaa..........",
                "..........agcccccccccccccccccccccccccca.........",
                "........aaccccccccccccccccccccccfccccccaaf......",
                "........acddddddddddddddddgddddddddddddca.......",
                ".......aacddddddddfddddddddddddddddddddcaa......",
                ".......accddgdfddddddddddddddddddddddddcca......",
                "......aaacdddddddddddddddddddddddddddddcaaa.....",
                ".......aaccccccccccccccccgccccccfcccccccaa......",
                ".......aaacccccccccfcccccccccccccccccccaaa......",
                "........aaacfcccccccccccccccccccccccccaaa.......",
                "........aaaaacccccccccccccccccccccccaaaaa.......",
                "..........aaaaaacccccccccccccccccaaaaaa.........",
                "...........aaaaaaaaaaaaacaaaaaaaaaaaaa..........",
                ".............aaaaaffffaaaaaffffaaaaa............",
                "................aaffffaaaaaffffaa...............",
                "..................ffffddaddffff.................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "...................aaagagagaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "............c....c.aadddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........ac....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....cac.....ac......ac......",
                ".........c.......ac.....ca.c....ac......a.c.....",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................e.......................",
                ".................eeeeeeeeeeeeeee................",
                ".....f........eeeeeeeee.a.eeeeeeeee.............",
                "............eeeeeaaaaaaacaaaaaaaeeeee...........",
                "..........eeeeeacccccccfcccccccccaeeeee.........",
                ".........eeeeccccccccccccccccccccccceeee........",
                "........eeegcccccccccccccccccccccccccceeef......",
                ".......eeeccccccccccccccccccccccfcccccceee......",
                "......eeecddddddddddddddddgddddddddddddceee.....",
                ".....eeeecddddfdddfddddddddddddddddddddceeee....",
                ".....eeeccddgddddddddddddddddddddddddddcceee....",
                ".....eeeacddddddddddddddddddddddfddddddcaeee....",
                ".....eeeaccccccccccccccccgccccccccccccccaeee....",
                "....eeeeaacccccccccfcccccccccccccccccccaaeeee...",
                ".....eeeaaacccccccccccccccccccccccccccaaaeee....",
                ".....eeeaaaaacccccccccccccccccccccccaaaaaeee....",
                ".....eee..aaaaaacccccccccccccccccaaaaaa..eee....",
                ".....eeee..aaaaaaaaaaaaacaaaaaaaaaaaaa..eeee....",
                "......eee....aaaaaffffaaaaaffffaaaaa....eee.....",
                ".......eee......aaffffaaaaaffffaa......eee......",
                "........eee.......ffffddaddffff.......eee.......",
                ".........eeee......aadddddddaa......eeee........",
                "..........eeeee....aadddddddaa....eeeee.........",
                "............eeeee..aaagagagaaa..eeeee...........",
                "..............eeeeeeeeeaaaeeeeeeeee.............",
                ".................eeeeeeeeeeeeeee................",
                "...................aadddedddaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "............c....c.aadddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........ac....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....ca.c....ac......a.c.....",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "........................e.......................",
                ".................eeeeeeeeeeeeeee................",
                "........f.....eeeeeeeee.a.eeeeeeeee.............",
                "............eeeeeaaaaaaacaaaaaaaeeeee...........",
                "..........eeeeeaccccccccccfccccccaeeeee.........",
                ".........eeeeccccccccccccccccccccccceeee........",
                "......f.eeegcccccccccccccccccccccccccceee.......",
                ".......eeeccccccccccccccccccccccfcccccceee......",
                "......eeecddddddddddddddddgddddddddddddceee.....",
                ".....eeeecdddddddffddddddddddddddddddddceeee....",
                ".....eeeccddgddddddddddddddddddddddddddcceee....",
                ".....eeeacdddddddddddddddddddddddddfdddcaeee....",
                ".....eeeaccccccccccccccccgccccccccccccccaeee....",
                "....eeeeaacccccccccfcccccccccccccccccccaaeeee...",
                ".....eeeaaacccccccccccccccccccccccccccaaaeee....",
                ".....eeeaaaaacccccccccccccccccccccccaaaaaeee....",
                ".....eee..aaaaaacccccccccccccccccaaaaaa..eee....",
                ".....eeee..aaaaaaaaaaaaacaaaaaaaaaaaaa..eeee....",
                "......eee....aaaaaffffaaaaaffffaaaaa....eee.....",
                ".......eee......aaffffaaaaaffffaa......eee......",
                "........eee.......ffffddaddffff.......eee.......",
                ".........eeee......aadddddddaa......eeee........",
                "..........eeeee....aadddddddaa....eeeee.........",
                "............eeeee..aaagagagaaa..eeeee...........",
                "..............eeeeeeeeeaaaeeeeeeeee.............",
                ".................eeeeeeeeeeeeeee................",
                "...................aadddedddaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "............c....c.aadddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........c.....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....ac......ac......c.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....cac.....ac......ac......",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................e.......................",
                ".................eeeeeeeeeeeeeee................",
                "..............eeeeeeeee.a.eeeeeeeee.............",
                "............eeeeeaaaaaaacaaaaaaaeeeee.f.........",
                "..........eeeeeacccccccccccccccccaeeeee.........",
                ".........eeeeccccccccccccccccccccccceeee........",
                "........eeefcccccccccccccccccccccccccceee.......",
                ".......eeeccccccccccccccccccccccfcccccceee......",
                "......eeecddddddddddddddddgddfdddddddddceee.....",
                ".....eeeecddddddddfddddddddddddddddddddceeee....",
                ".....eeecfddgddddddddddddddddddddddddddcceee....",
                ".....eeeacdddddddddddddddddddddddddddddcaeee....",
                ".....eeeaccccccccccccccccgccccccccccccccaeee....",
                "....eeeeaacccccccccffccccccccccccccccccaaeeee...",
                ".....eeeaaacccccccccccccccccccccccccccaaaeee....",
                ".....eeeaaaaacccccccccccccccccccccccaaaaaeee....",
                ".....eee..aaaaaacccccccccccccccccaaaaaa..eee....",
                ".....eeee..aaaaaaaaaaaaacaaaaaaaaaaaaa..eeee....",
                "......eee....aaaaaffffaaaaaffffaaaaa....eee.....",
                ".......eee......aaffffaaaaaffffaa......eee......",
                "........eee.......ffffddaddffff.......eee.......",
                ".........eeee......aadddddddaa......eeee........",
                "..........eeeee....aadddddddaa....eeeee.........",
                "............eeeee..aaagagagaaa..eeeee...........",
                "..............eeeeeeeeeaaaeeeeeeeee.............",
                ".................eeeeeeeeeeeeeee................",
                "...................aadddedddaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "............c....c.aadddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........ac....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....ca.c....ac......a.c.....",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "........................e.......................",
                ".................eeeeeeeeeeeeeee................",
                "..............eeeeeeeee.a.eeeeeeeee.............",
                "............eeeeeaaaaaaacaaaaaaaeeeee...........",
                "..........eeeeeacccccccccccccccccaeeeee.........",
                ".........eeeeccccccccccfcccccccccccceeee........",
                "........eeegcccccccccccccccccccccccccceee.......",
                ".......eeeccccccccccccccccccccccfcccccceee......",
                "......eeecddddddddddddddddgddddddddddddceee.....",
                ".....eeeecddddddddfddddddddddddddddddddceeee....",
                ".....eeeccddgdfddddddddddddddddddddddddcceee....",
                ".....eeeacdddddddddddddddddddddddddddddcaeee....",
                ".....eeeaccccccccccccccccgccccccfcccccccaeee....",
                "....eeeeaacccccccccfcccccccccccccccccccaaeeee...",
                ".....eeeaaacfcccccccccccccccccccccccccaaaeee....",
                ".....eeeaaaaacccccccccccccccccccccccaaaaaeee....",
                ".....eee..aaaaaacccccccccccccccccaaaaaa..eee....",
                ".....eeee..aaaaaaaaaaaaacaaaaaaaaaaaaa..eeee....",
                "......eee....aaaaaffffaaaaaffffaaaaa....eee.....",
                ".......eee......aaffffaaaaaffffaa......eee......",
                "........eee.......ffffddaddffff.......eee.......",
                ".........eeee......aadddddddaa......eeee........",
                "..........eeeee....aadddddddaa....eeeee.........",
                "............eeeee..aaagagagaaa..eeeee...........",
                "..............eeeeeeeeeaaaeeeeeeeee.............",
                ".................eeeeeeeeeeeeeee................",
                "...................aadddedddaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "............c....c.aadddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........ac....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....cac.....ac......ac......",
                ".........c.......ac.....ca.c....ac......a.c.....",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                ".......................f........................",
                ".......................i........................",
                ".......................i........................",
                ".......................i........................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "................................................",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaacccccccccccccccccccaaa...........",
                "............aaacccccccccccccccccccaaa...........",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaigiaigiaigiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaacccccccccccccccccccaabbbbb.......",
                "........bbbbbaaccciiiiiiiiiiiiicccaabbbbb.......",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaabbbbbbbbbbbbbbbaaaaa...........",
                "............aaaaabbiibiibiibiibbaaaaa...........",
                "...............i.bbiibiibiibiibb.i..............",
                "...............i.bbbbbbbbbbbbbbb.i..............",
                "..............ai.bbbbbbbbbbbbbbb..i.............",
                "..............i.......i...i.......i.............",
                "..............i.......ai..i.......ai............",
                "..............i.......ai..i.......ai............",
                ".............ai........i.ai........i............",
                ".............ai........aiai........ai...........",
                ".............i.........aii.........ai...........",
                ".............i.........a.i.........a.i..........",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "........................f.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "................................................",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaacccccccccccccccccccaaa...........",
                "............aaacccccccccccccccccccaaa...........",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaigiaigiaigiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaacccccccccccccccccccaabbbbb.......",
                "........bbbbbaaccciiiiiiiiiiiiicccaabbbbb.......",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaabbbbbbbbbbbbbbbaaaaa...........",
                "............aaaaabbiibiibiibiibbaaaaa...........",
                "...............i.bbiibiibiibiibb.i..............",
                "...............i.bbbbbbbbbbbbbbb.i..............",
                "..............ai.bbbbbbbbbbbbbbb..i.............",
                "..............i.......i...i.......i.............",
                "..............i.......ai..i.......ai............",
                "..............i.......ai..i.......ai............",
                ".............ai........aiai........ai...........",
                ".............i.........aii.........ai...........",
                ".............i.........a.i.........a.i..........",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                ".........................f......................",
                ".........................i......................",
                ".........................i......................",
                ".........................i......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "................................................",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaacccccccccccccccccccaaa...........",
                "............aaacccccccccccccccccccaaa...........",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaigiaigiaigiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaacccccccccccccccccccaabbbbb.......",
                "........bbbbbaaccciiiiiiiiiiiiicccaabbbbb.......",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaabbbbbbbbbbbbbbbaaaaa...........",
                "............aaaaabbiibiibiibiibbaaaaa...........",
                "...............i.bbiibiibiibiibb.i..............",
                "...............i.bbbbbbbbbbbbbbb.i..............",
                "..............ai.bbbbbbbbbbbbbbb..i.............",
                "..............i.......i...i.......i.............",
                "..............i.......ai..i.......ai............",
                "..............i.......ai..i.......ai............",
                ".............ai........i.ai........i............",
                ".............ai........aiai........ai...........",
                ".............i.........aii.........ai...........",
                ".............i.........a.i.........a.i..........",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "..........................f.....................",
                "..........................i.....................",
                ".........................i......................",
                ".........................i......................",
                ".........................i......................",
                "........................i.......................",
                "........................i.......................",
                "................................................",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaacccccccccccccccccccaaa...........",
                "............aaacccccccccccccccccccaaa...........",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaigiaigiaigiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaacccccccccccccccccccaabbbbb.......",
                "........bbbbbaaccciiiiiiiiiiiiicccaabbbbb.......",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaabbbbbbbbbbbbbbbaaaaa...........",
                "............aaaaabbiibiibiibiibbaaaaa...........",
                "...............i.bbiibiibiibiibb.i..............",
                "...............i.bbbbbbbbbbbbbbb.i..............",
                "...............i.bbbbbbbbbbbbbbb.ai.............",
                "..............i.......i...i.......i.............",
                "..............i.......i...i.......i.............",
                "..............i.......ai..i.......ai............",
                "..............i.......ai..i.......ai............",
                ".............ai........aiai........ai...........",
                ".............ai........aiai........ai...........",
                ".............i.........aii.........ai...........",
                ".............i.........a.i.........a.i..........",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                ".......................f........................",
                ".......................i........................",
                ".......................i........................",
                ".......................i........................",
                "........................i.......................",
                "........................i.......................",
                "........................e.......................",
                "...................eeeeeeeeeee..................",
                ".................eeeeeeeeeeeeeee................",
                "............aaaeeeeeaaaaaaaaaeeeeeaaa...........",
                "............aaeeeeaaaaaaaaaaaaaeeeeaa...........",
                "............aeeeaaaaaaaaaaaaaaaaaeeea...........",
                "............eeeccccccccccccccccccceee...........",
                "...........eeeacccccccccccccccccccaeee..........",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........beeebaaccaaaaaaaaaaaaaaaccaabeeeb.......",
                "........beeebaaccaahghahghahghaaccaabeeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaaaaaaccaabbeeb.......",
                "........eeebbaaccaaaaaaaiaaaaaaaccaabbeee.......",
                "........beebbaaccaaaaaaaaiaaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaiaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaiaaaaccaabbeeb.......",
                "........beeebaacccccccccccccicccccaabeeeb.......",
                "........beeebaaccciiiiiiiiiiiiicccaabeeeb.......",
                "..........eeeaaccciiiiiiiiiiiiicccaaeee.........",
                "..........eeeaaccciiiiiiiiiiiiiiccaaeee.........",
                "...........eeeaaaaaaaaaaaaaaaaaaiaaeee..........",
                "............eeeaabbbbbbbbbbbbbbbaieee...........",
                "............aeeeabbhhbhhbhhbhhbbaeeea...........",
                "..............eeeebhhbhhbhhbhhbeeee.i...........",
                "...............eeeeebbbbbbbbbeeeee...i..........",
                "..............ai.eeeeeeeeeeeeeee..i...i.........",
                "..............i....eeeeeeeeeee....i....i........",
                "..............i.......aie.i.......ai....i.......",
                "..............i.......ai..i.......ai.....i......",
                ".............ai........i.ai........i......i.....",
                ".............ai........aiai........ai......i....",
                ".............i.........aii.........ai.......i...",
                ".............i.........a.i.........a.i.......i..",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "........................f.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "........................e.......................",
                "...................eeeeeeeeeee..................",
                ".................eeeeeeeeeeeeeee................",
                "............aaaeeeeeaaaaaaaaaeeeeeaaa...........",
                "............aaeeeeaaaaaaaaaaaaaeeeeaa...........",
                "............aeeeaaaaaaaaaaaaaaaaaeeea...........",
                "............eeeccccccccccccccccccceee...........",
                "...........eeeacccccccccccccccccccaeee..........",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........beeebaaccaaaaaaaaaaaaaaaccaabeeeb.......",
                "........beeebaaccaahghahghahghaaccaabeeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaaaaaaccaabbeeb.......",
                "........eeebbaaccaaaaaaaiaaaaaaaccaabbeee.......",
                "........beebbaaccaaaaaaaaiaaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaiaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaiaaaaccaabbeeb.......",
                "........beeebaacccccccccccccicccccaabeeeb.......",
                "........beeebaaccciiiiiiiiiiiiicccaabeeeb.......",
                "..........eeeaaccciiiiiiiiiiiiiiccaaeee.........",
                "..........eeeaaccciiiiiiiiiiiiicicaaeee.........",
                "...........eeeaaaaaaaaaaaaaaaaaaaiaeee..........",
                "............eeeaabbbbbbbbbbbbbbbaaeee...........",
                "............aeeeabbhhbhhbhhbhhbbaeeea...........",
                "..............eeeebhhbhhbhhbhhbeeee.i...........",
                "...............eeeeebbbbbbbbbeeeee...i..........",
                "..............ai.eeeeeeeeeeeeeee..i...i.........",
                "..............i....eeeeeeeeeee....i....ii.......",
                "..............i.......aie.i.......ai.....i......",
                "..............i.......ai..i.......ai......i.....",
                ".............ai........aiai........ai......i....",
                ".............i.........aii.........ai.......i...",
                ".............i.........a.i.........a.i.......i..",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                ".........................f......................",
                ".........................i......................",
                ".........................i......................",
                ".........................i......................",
                "........................i.......................",
                "........................i.......................",
                "........................e.......................",
                "...................eeeeeeeeeee..................",
                ".................eeeeeeeeeeeeeee................",
                "............aaaeeeeeaaaaaaaaaeeeeeaaa...........",
                "............aaeeeeaaaaaaaaaaaaaeeeeaa...........",
                "............aeeeaaaaaaaaaaaaaaaaaeeea...........",
                "............eeeccccccccccccccccccceee...........",
                "...........eeeacccccccccccccccccccaeee..........",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........beeebaaccaaaaaaaaaaaaaaaccaabeeeb.......",
                "........beeebaaccaahghahghahghaaccaabeeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaaaaaaccaabbeeb.......",
                "........eeebbaaccaaaaaaaiaaaaaaaccaabbeee.......",
                "........beebbaaccaaaaaaaaiaaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaiaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaiaaaaccaabbeeb.......",
                "........beeebaacccccccccccccicccccaabeeeb.......",
                "........beeebaaccciiiiiiiiiiiiicccaabeeeb.......",
                "..........eeeaaccciiiiiiiiiiiiicccaaeee.........",
                "..........eeeaaccciiiiiiiiiiiiiiccaaeee.........",
                "...........eeeaaaaaaaaaaaaaaaaaaiaaeee..........",
                "............eeeaabbbbbbbbbbbbbbbaieee...........",
                "............aeeeabbhhbhhbhhbhhbbaeeea...........",
                "..............eeeebhhbhhbhhbhhbeeee.i...........",
                "...............eeeeebbbbbbbbbeeeee...i..........",
                "..............ai.eeeeeeeeeeeeeee..i...i.........",
                "..............i....eeeeeeeeeee....i....i........",
                "..............i.......aie.i.......ai....i.......",
                "..............i.......ai..i.......ai.....i......",
                ".............ai........i.ai........i......i.....",
                ".............ai........aiai........ai......i....",
                ".............i.........aii.........ai.......i...",
                ".............i.........a.i.........a.i.......i..",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "..........................f.....................",
                "..........................i.....................",
                ".........................i......................",
                ".........................i......................",
                ".........................i......................",
                "........................e.......................",
                "...................eeeeeeeeeee..................",
                ".................eeeeeeeeeeeeeee................",
                "............aaaeeeeeaaaaaaaaaeeeeeaaa...........",
                "............aaeeeeaaaaaaaaaaaaaeeeeaa...........",
                "............aeeeaaaaaaaaaaaaaaaaaeeea...........",
                "............eeeccccccccccccccccccceee...........",
                "...........eeeacccccccccccccccccccaeee..........",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........beeebaaccaaaaaaaaaaaaaaaccaabeeeb.......",
                "........beeebaaccaahghahghahghaaccaabeeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaaaaaaccaabbeeb.......",
                "........eeebbaaccaaaaaaaiaaaaaaaccaabbeee.......",
                "........beebbaaccaaaaaaaaiaaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaiaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaiaaaaccaabbeeb.......",
                "........beeebaacccccccccccccicccccaabeeeb.......",
                "........beeebaaccciiiiiiiiiiiiicccaabeeeb.......",
                "..........eeeaaccciiiiiiiiiiiiicccaaeee.........",
                "..........eeeaaccciiiiiiiiiiiiiiccaaeee.........",
                "...........eeeaaaaaaaaaaaaaaaaaaiaaeee..........",
                "............eeeaabbbbbbbbbbbbbbbaieee...........",
                "............aeeeabbhhbhhbhhbhhbbaeeea...........",
                "..............eeeebhhbhhbhhbhhbeeeei............",
                "...............eeeeebbbbbbbbbeeeee..i...........",
                "...............i.eeeeeeeeeeeeeee.ai..i..........",
                "..............i....eeeeeeeeeee....i...i.........",
                "..............i.......i.e.i.......i....i........",
                "..............i.......ai..i.......ai....i.......",
                "..............i.......ai..i.......ai.....i......",
                ".............ai........aiai........ai.....i.....",
                ".............ai........aiai........ai......i....",
                ".............i.........aii.........ai.......i...",
                ".............i.........a.i.........a.i.......i..",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d...........",
                ".............dd...................dd............",
                "...............daaaaaaaaaaaaaaaaad..............",
                "...............adaaaaaaaaaaaaaaada..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "............aaaaaacccccccccccccaaaaaa...........",
                "............akaaaackccccckccccckaaaaak..........",
                "....aaaaaaaaakaaaaakagagakagaaakaaaaakaaaaaaa...",
                "....aaaaaaaaakaaaaakaaaaakaaaaakaaaaakaaaaaaa...",
                "....aaccccccckabbbbkaaaaakaaabbkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbaaaakaaaaakaaaaakaabbbkbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaaaaaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d...........",
                ".............dd...................dd............",
                "...............daaaaaaaaaaaaaaaaad..............",
                "...............adaaaaaaaaaaaaaaada..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "............aaaaaacccccccccccccaaaaaa...........",
                "............akaaaackccccckccccckaaaaak..........",
                "....aaaaaaaaakaaaaakagagakagaaakaaaaakaaaaaaa...",
                "....aaaaaaaaakaaaaakaaaaakaaaaakaaaaakaaaaaaa...",
                "....aaccccccckabbbbkaaaaakaaabbkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbaaaakaaaaakaaaaakaabbbkbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaaaaaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d...........",
                ".............dd...................dd............",
                "...............daaaaaaaaaaaaaaaaad..............",
                "...............adaaaaaaaaaaaaaaada..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "............aaaaaacccccccccccccaaaaaa...........",
                "............akaaaackccccckccccckaaaaak..........",
                "....aaaaaaaaakaaaaakagagakagaaakaaaaakaaaaaaa...",
                "....aaaaaaaaakaaaaakaaaaakaaaaakaaaaakaaaaaaa...",
                "....aaccccccckabbbbkaaaaakaaabbkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbaaaakaaaaakaaaaakaabbbkbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaaaaaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d...........",
                ".............dd...................dd............",
                "...............daaaaaaaaaaaaaaaaad..............",
                "...............adaaaaaaaaaaaaaaada..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "............aaaaaacccccccccccccaaaaaa...........",
                "............akaaaackccccckccccckaaaaak..........",
                "....aaaaaaaaakaaaaakagagakagaaakaaaaakaaaaaaa...",
                "....aaaaaaaaakaaaaakaaaaakaaaaakaaaaakaaaaaaa...",
                "....aaccccccckabbbbkaaaaakaaabbkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbaaaakaaaaakaaaaakaabbbkbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaaaaaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d...........",
                ".............dd...................dd............",
                "...............daaaaaaaaaaaaaaaaad..............",
                "...............adaaaaaaaaaaaaaaada..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaacccccceccccccaaa..............",
                "...............aaaeeeeeeeeeeeeeaaa..............",
                "...............aeeeeeeeeeeeeeeeeea..............",
                "..............eeeeeeehhccccheeeeeee.............",
                ".............eeeeehhhhhcccchhhheeeee............",
                "............eeeeaacccccccccccccaaeeee...........",
                "...........eeeeaaackccccckccccckaaeeee..........",
                "....aaaaaaeeekaaaaakagagakagaaakaaaaeeeaaaaaa...",
                "....aaaaaeeeekaaaaakaaaaakaaaaakaaaaeeeeaaaaa...",
                "....aaccceeeckabbbbkaaaaakaaabbkbbaaceeecccaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aacceeecckabbbckccccckccccckbbaackeeeccaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaeeecccckabbbckaahhhhhaacckbbaackcceeeaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aacceeecckabbbckccccckccccckbbaackeeeccaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aaccceeeckabbbbkbbbbbkbbbbbkbbaaceeecccaa...",
                "...bbbbbbeeeekbbbbbkbbbbbkbbbbbkbbbbeeeebbbbbb..",
                "...bbbbbbbeeekbbbbbkbbbbbkbbbbbkbbbbeeebbbbbbb..",
                "...bbbbbbbbeeeeaaaakaaaaakaaaaakaaeeeebbbbbbbb..",
                "...bbbbbbbbbeeeeaaaaaaaaaaaaaaaaaeeeebbbbbbbbb..",
                "...bbbbbbbbbbeeeeeaaaaaa.aaaaaaeeeeebbbbbbbbbb..",
                "...bbbbbbbbbbbeeeeeeeaaa.aaaeeeeeeebbbbbbbbbbb..",
                "...bbbbbbbbbbbbaeeeeeeeeeeeeeeeeeabbbbbbbbbbbb..",
                "...............aaaeeeeeeeeeeeeeaaa..............",
                "...............aaaaaaaaaeaaaaaaaaa..............",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d...........",
                ".............dd...................dd............",
                "...............daaaaaaaaaaaaaaaaad..............",
                "...............adaaaaaaaaaaaaaaada..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaacccccceccccccaaa..............",
                "...............aaaeeeeeeeeeeeeeaaa..............",
                "...............aeeeeeeeeeeeeeeeeea..............",
                "..............eeeeeeehhccccheeeeeee.............",
                ".............eeeeehhhhhcccchhhheeeee............",
                "............eeeeaacccccccccccccaaeeee...........",
                "...........eeeeaaackccccckccccckaaeeee..........",
                "....aaaaaaeeekaaaaakagagakagaaakaaaaeeeaaaaaa...",
                "....aaaaaeeeekaaaaakaaaaakaaaaakaaaaeeeeaaaaa...",
                "....aaccceeeckabbbbkaaaaakaaabbkbbaaceeecccaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aacceeecckabbbckccccckccccckbbaackeeeccaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaeeecccckabbbckaahhhhhaacckbbaackcceeeaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aacceeecckabbbckccccckccccckbbaackeeeccaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aaccceeeckabbbbkbbbbbkbbbbbkbbaaceeecccaa...",
                "...bbbbbbeeeekbbbbbkbbbbbkbbbbbkbbbbeeeebbbbbb..",
                "...bbbbbbbeeekbbbbbkbbbbbkbbbbbkbbbbeeebbbbbbb..",
                "...bbbbbbbbeeeeaaaakaaaaakaaaaakaaeeeebbbbbbbb..",
                "...bbbbbbbbbeeeeaaaaaaaaaaaaaaaaaeeeebbbbbbbbb..",
                "...bbbbbbbbbbeeeeeaaaaaa.aaaaaaeeeeebbbbbbbbbb..",
                "...bbbbbbbbbbbeeeeeeeaaa.aaaeeeeeeebbbbbbbbbbb..",
                "...bbbbbbbbbbbbaeeeeeeeeeeeeeeeeeabbbbbbbbbbbb..",
                "...............aaaeeeeeeeeeeeeeaaa..............",
                "...............aaaaaaaaaeaaaaaaaaa..............",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d...........",
                ".............dd...................dd............",
                "...............daaaaaaaaaaaaaaaaad..............",
                "...............adaaaaaaaaaaaaaaada..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaacccccceccccccaaa..............",
                "...............aaaeeeeeeeeeeeeeaaa..............",
                "...............aeeeeeeeeeeeeeeeeea..............",
                "..............eeeeeeehhccccheeeeeee.............",
                ".............eeeeehhhhhcccchhhheeeee............",
                "............eeeeaacccccccccccccaaeeee...........",
                "...........eeeeaaackccccckccccckaaeeee..........",
                "....aaaaaaeeekaaaaakagagakagaaakaaaaeeeaaaaaa...",
                "....aaaaaeeeekaaaaakaaaaakaaaaakaaaaeeeeaaaaa...",
                "....aaccceeeckabbbbkaaaaakaaabbkbbaaceeecccaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aacceeecckabbbckccccckccccckbbaackeeeccaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaeeecccckabbbckaahhhhhaacckbbaackcceeeaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aacceeecckabbbckccccckccccckbbaackeeeccaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aaccceeeckabbbbkbbbbbkbbbbbkbbaaceeecccaa...",
                "...bbbbbbeeeekbbbbbkbbbbbkbbbbbkbbbbeeeebbbbbb..",
                "...bbbbbbbeeekbbbbbkbbbbbkbbbbbkbbbbeeebbbbbbb..",
                "...bbbbbbbbeeeeaaaakaaaaakaaaaakaaeeeebbbbbbbb..",
                "...bbbbbbbbbeeeeaaaaaaaaaaaaaaaaaeeeebbbbbbbbb..",
                "...bbbbbbbbbbeeeeeaaaaaa.aaaaaaeeeeebbbbbbbbbb..",
                "...bbbbbbbbbbbeeeeeeeaaa.aaaeeeeeeebbbbbbbbbbb..",
                "...bbbbbbbbbbbbaeeeeeeeeeeeeeeeeeabbbbbbbbbbbb..",
                "...............aaaeeeeeeeeeeeeeaaa..............",
                "...............aaaaaaaaaeaaaaaaaaa..............",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d...........",
                ".............dd...................dd............",
                "...............daaaaaaaaaaaaaaaaad..............",
                "...............adaaaaaaaaaaaaaaada..............",
                "...............aaacccccccccccccaaa..............",
                "...............aaacccccceccccccaaa..............",
                "...............aaaeeeeeeeeeeeeeaaa..............",
                "...............aeeeeeeeeeeeeeeeeea..............",
                "..............eeeeeeehhccccheeeeeee.............",
                ".............eeeeehhhhhcccchhhheeeee............",
                "............eeeeaacccccccccccccaaeeee...........",
                "...........eeeeaaackccccckccccckaaeeee..........",
                "....aaaaaaeeekaaaaakagagakagaaakaaaaeeeaaaaaa...",
                "....aaaaaeeeekaaaaakaaaaakaaaaakaaaaeeeeaaaaa...",
                "....aaccceeeckabbbbkaaaaakaaabbkbbaaceeecccaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aacceeecckabbbckccccckccccckbbaackeeeccaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaeeecccckabbbckaahhhhhaacckbbaackcceeeaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aacceeecckabbbckccccckccccckbbaackeeeccaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aaccceeeckabbbbkbbbbbkbbbbbkbbaaceeecccaa...",
                "...bbbbbbeeeekbbbbbkbbbbbkbbbbbkbbbbeeeebbbbbb..",
                "...bbbbbbbeeekbbbbbkbbbbbkbbbbbkbbbbeeebbbbbbb..",
                "...bbbbbbbbeeeeaaaakaaaaakaaaaakaaeeeebbbbbbbb..",
                "...bbbbbbbbbeeeeaaaaaaaaaaaaaaaaaeeeebbbbbbbbb..",
                "...bbbbbbbbbbeeeeeaaaaaa.aaaaaaeeeeebbbbbbbbbb..",
                "...bbbbbbbbbbbeeeeeeeaaa.aaaeeeeeeebbbbbbbbbbb..",
                "...bbbbbbbbbbbbaeeeeeeeeeeeeeeeeeabbbbbbbbbbbb..",
                "...............aaaeeeeeeeeeeeeeaaa..............",
                "...............aaaaaaaaaeaaaaaaaaa..............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            }
        }
    };

    private static final int[][] MONSTER_PALETTES = {
        {0xff090d0b, 0xff101513, 0xff242b26, 0xff4b5144, 0xffd2ad55, 0xffffb59b, 0xffd6c8a8, 0xffff3c32, 0xff6ad2ff, 0xffffd36a, 0xff566052},
        {0xff090b0a, 0xff171b18, 0xff8d8975, 0xffd0c7a2, 0xffc1b99b, 0xffff4034, 0xffddd0a9, 0xff6e3b34, 0xff6ad2ff, 0xffffd36a, 0xff777968},
        {0xff080c0b, 0xff101716, 0xff202a26, 0xff343d35, 0xff9a7ad2, 0xffff6a4a, 0xffc4b99a, 0xff5b2824, 0xff6ad2ff, 0xffffd36a, 0xff8a332b},
        {0xff120c0a, 0xff1a1210, 0xff2e211b, 0xff4a3a30, 0xff8c3328, 0xffff4034, 0xffddd0a9, 0xff6e2a24, 0xff6ad2ff, 0xffffd36a, 0xff4a3a30},
        {0xff0d141c, 0xff141d28, 0xff1a2430, 0xff232f3d, 0xff6ad2ff, 0xff9fe8ff, 0xffd8f4ff, 0xff5b2824, 0xff6ad2ff, 0xffffd36a, 0xff141d28},
        {0xff101a12, 0xff26382b, 0xff4f7848, 0xff8ad26a, 0xffb4e88a, 0xffd8f4b0, 0xffd8d0b8, 0xff6e3b34, 0xff6ad2ff, 0xffffd36a, 0xff385444},
        {0xff0b151d, 0xff101a22, 0xff263d4c, 0xff405a70, 0xff6ad2e0, 0xffd8f4ff, 0xffffffff, 0xffff7a3c, 0xff6ad2e0, 0xffffd36a, 0xff1b2a34},
        {0xff160e0c, 0xff241816, 0xff3b2520, 0xff684238, 0xffff7a3c, 0xffffd36a, 0xffd8d0b8, 0xffff3c32, 0xff6ad2ff, 0xffffd36a, 0xff6a5a48}
    };

    private static final String[][][] PLAYER_SPRITES = {
        {
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aaccaccacccaa.............",
                ".............aaacaeeeeaecaaa............",
                ".............aadaeeeeeeaddaa............",
                ".............aaddeeeeeeeddaa............",
                "............aabddeeeeeeeddbaa...........",
                "............aabdafadddafadbaa...........",
                "...........aaabdaaadddaaadbaa...........",
                "...........adabdaaadddaaadbad...........",
                "...........adabdddddddddddbada..........",
                "...........dacbdddddddddddbcad..........",
                "..........adaabdddddddddddbaada.........",
                "..........daabcdddafaafdddcba.d.........",
                ".........adaabccccaaaaaccccba.diiiiiff..",
                ".........d.aabcccccccccccccba..iiiiiff..",
                "........ad.aabbbbbbjjjbbbbbba..iiiiiff..",
                "........d..aabbbbbbjjjbbbbbba...d.......",
                ".......a...aabadddddddddddaba....a......",
                "...........aaaadddddddddddaaa...........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "...............a.aaaaaaa.a..............",
                "...............a....a....a..............",
                "...............a.........a..............",
                "...............a.........a..............",
                "...........abbbbba.....abbbbba..........",
                "...........abbbbba.....abbbbba..........",
                "...........aaaaaaa.....aaaaaaa..........",
                "...........aaaaaaa.....aaaaaaa.........."
            },
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aaccaccacccaa.............",
                ".............aaacaeeeeaecaaa............",
                ".............aadaeeeeeeaddaa............",
                ".............aaddeeeeeeeddaa............",
                "............aabddeeeeeeeddbaa...........",
                "............aabdafadddafadbaa...........",
                "...........aaabdaaadddaaadbaa...........",
                "...........adabdaaadddaaadbad...........",
                "...........daabdddddddddddbaad..........",
                "..........daacbdddddddddddbcaad.........",
                ".........d.aaabdddddddddddbaa..d........",
                ".........d.aabcdddafaafdddcba..d........",
                "........d..aabccccaaaaaccccba...diiiiiff",
                ".......d...aabcccccccccccccba....iiiiiff",
                "......d....aabbbbbbjjjbbbbbba....iiiiiff",
                ".....a.....aabbbbbbjjjbbbbbba......a....",
                "...........aabadddddddddddaba...........",
                "...........aaaadddddddddddaaa...........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "..............a..aaaaaaa..a.............",
                "..............a.....a.....a.............",
                ".............a.............a............",
                ".........abbbbba.........abbbbba........",
                ".........abbbbba.........abbbbba........",
                ".........aaaaaaa.........aaaaaaa........",
                ".........aaaaaaa.........aaaaaaa........"
            },
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aaccaccacccaa.............",
                ".............aaacaeeeeaecaaa............",
                ".............aadaeeeeeeaddaa............",
                ".............aaddeeeeeeeddaa............",
                "............aabddeeeeeeeddbaa...........",
                "............aabdafadddafadbaa...........",
                "...........aaabdaaadddaaadbaa...........",
                "...........adabdaaadddaaadbad...........",
                "...........adabdddddddddddbada..........",
                "...........dacbdddddddddddbcad..........",
                "..........adaabdddddddddddbaada.........",
                "..........daabcdddafaafdddcba.d.........",
                ".........adaabccccaaaaaccccba.diiiiiff..",
                ".........d.aabcccccccccccccba..iiiiiff..",
                "........ad.aabbbbbbjjjbbbbbba..iiiiiff..",
                "........d..aabbbbbbjjjbbbbbba...d.......",
                ".......a...aabadddddddddddaba....a......",
                "...........aaaadddddddddddaaa...........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "...............a.aaaaaaa.a..............",
                "...............a....a....a..............",
                "...............a.........a..............",
                "...............a.........a..............",
                "...........abbbbba.....abbbbba..........",
                "...........abbbbba.....abbbbba..........",
                "...........aaaaaaa.....aaaaaaa..........",
                "...........aaaaaaa.....aaaaaaa.........."
            },
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aaccaccacccaa.............",
                ".............aaacaeeeeaecaaa............",
                ".............aadaeeeeeeaddaa............",
                ".............aaddeeeeeeeddaa............",
                "............aabddeeeeeeeddbaa...........",
                "............aabdafadddafadbaa...........",
                "...........aaabdaaadddaaadbaa...........",
                "...........adabdaaadddaaadbad...........",
                "...........adabdddddddddddbad...........",
                "...........adcbdddddddddddbcda..........",
                "...........daabdddddddddddbaad..........",
                "...........dabcdddafaafdddcbad..........",
                "...........dabccccaaaaaccccbaiiiiiff....",
                "..........adabcccccccccccccbaiiiiiff....",
                "..........daabbbbbbjjjbbbbbbaiiiiiff....",
                "..........daabbbbbbjjjbbbbbba.d.........",
                ".........adaabadddddddddddaba.da........",
                ".........a.aaaadddddddddddaaa..a........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "................aaaaaaaaa...............",
                "................a...a...a...............",
                "................a.......a...............",
                "................a.......a...............",
                "................a.......a...............",
                ".............abbbbba.abbbbba............",
                ".............abbbbba.abbbbba............",
                ".............aaaaaaa.aaaaaaa............",
                ".............aaaaaaa.aaaaaaa............"
            }
        },
        {
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aacccccccccaa.............",
                ".............aaaceeeeeeecaaaa...........",
                ".............aaddeeeeeeeddaa............",
                ".............aaddeeeeeeedaaa............",
                "............aabddeeeeeeeddbaa...........",
                "............aaafaaddddddddbaa...........",
                "...........aaaaaaaddddddddbaa...........",
                "...........adaaaaaddddddddbad...........",
                "...........adabdddddddddddbada..........",
                "...........dacbdddddddddddbcad..........",
                "..........adaabdddddddddddbaada.........",
                "..........daaafaaaddddddddcba.d.........",
                ".........adaaaaaaacccccccccba.da........",
                "...ffiiiii.aabcccccccccccccba..d........",
                "...ffiiiii.aabbbbbbjjjbbbbbba..da.......",
                "...ffiiiii.aabbbbbbjjjbbbbbba...d.......",
                ".......a...aabadddddddddddaba....a......",
                "...........aaaadddddddddddaaa...........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "...............a.aaaaaaa.a..............",
                "...............a....a....a..............",
                "...............a.........a..............",
                "...............a.........a..............",
                "...........abbbbba.....abbbbba..........",
                "...........abbbbba.....abbbbba..........",
                "...........aaaaaaa.....aaaaaaa..........",
                "...........aaaaaaa.....aaaaaaa.........."
            },
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aacccccccccaa.............",
                ".............aaaceeeeeeecaaaa...........",
                ".............aaddeeeeeeeddaa............",
                ".............aaddeeeeeeedaaa............",
                "............aabddeeeeeeeddbaa...........",
                "............aaafaaddddddddbaa...........",
                "...........aaaaaaaddddddddbaa...........",
                "...........adaaaaaddddddddbad...........",
                "...........daabdddddddddddbaad..........",
                "..........daacbdddddddddddbcaad.........",
                ".........d.aaabdddddddddddbaa..d........",
                ".........d.aaafaaaddddddddcba..d........",
                "........d..aaaaaaacccccccccba...d.......",
                ".ffiiiii...aabcccccccccccccba....d......",
                ".ffiiiii...aabbbbbbjjjbbbbbba.....d.....",
                ".ffiiiii...aabbbbbbjjjbbbbbba......a....",
                "...........aabadddddddddddaba...........",
                "...........aaaadddddddddddaaa...........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "..............a..aaaaaaa..a.............",
                "..............a.....a.....a.............",
                ".............a.............a............",
                ".........abbbbba.........abbbbba........",
                ".........abbbbba.........abbbbba........",
                ".........aaaaaaa.........aaaaaaa........",
                ".........aaaaaaa.........aaaaaaa........"
            },
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aacccccccccaa.............",
                ".............aaaceeeeeeecaaaa...........",
                ".............aaddeeeeeeeddaa............",
                ".............aaddeeeeeeedaaa............",
                "............aabddeeeeeeeddbaa...........",
                "............aaafaaddddddddbaa...........",
                "...........aaaaaaaddddddddbaa...........",
                "...........adaaaaaddddddddbad...........",
                "...........adabdddddddddddbada..........",
                "...........dacbdddddddddddbcad..........",
                "..........adaabdddddddddddbaada.........",
                "..........daaafaaaddddddddcba.d.........",
                ".........adaaaaaaacccccccccba.da........",
                "...ffiiiii.aabcccccccccccccba..d........",
                "...ffiiiii.aabbbbbbjjjbbbbbba..da.......",
                "...ffiiiii.aabbbbbbjjjbbbbbba...d.......",
                ".......a...aabadddddddddddaba....a......",
                "...........aaaadddddddddddaaa...........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "...............a.aaaaaaa.a..............",
                "...............a....a....a..............",
                "...............a.........a..............",
                "...............a.........a..............",
                "...........abbbbba.....abbbbba..........",
                "...........abbbbba.....abbbbba..........",
                "...........aaaaaaa.....aaaaaaa..........",
                "...........aaaaaaa.....aaaaaaa.........."
            },
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aacccccccccaa.............",
                ".............aaaceeeeeeecaaaa...........",
                ".............aaddeeeeeeeddaa............",
                ".............aaddeeeeeeedaaa............",
                "............aabddeeeeeeeddbaa...........",
                "............aaafaaddddddddbaa...........",
                "...........aaaaaaaddddddddbaa...........",
                "...........adaaaaaddddddddbad...........",
                "...........adabdddddddddddbad...........",
                "...........adcbdddddddddddbcda..........",
                "...........daabdddddddddddbaad..........",
                "...........daafaaaddddddddcbad..........",
                "...........daaaaaacccccccccbad..........",
                ".....ffiiiiiabcccccccccccccbada.........",
                ".....ffiiiiiabbbbbbjjjbbbbbba.d.........",
                ".....ffiiiiiabbbbbbjjjbbbbbba.d.........",
                ".........adaabadddddddddddaba.da........",
                ".........a.aaaadddddddddddaaa..a........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "................aaaaaaaaa...............",
                "................a...a...a...............",
                "................a.......a...............",
                "................a.......a...............",
                "................a.......a...............",
                ".............abbbbba.abbbbba............",
                ".............abbbbba.abbbbba............",
                ".............aaaaaaa.aaaaaaa............",
                ".............aaaaaaa.aaaaaaa............"
            }
        },
        {
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aacccccccccaa.............",
                "............aaaaceeeeeeecaaa............",
                ".............aaddeeeeeeeddaa............",
                ".............aaadeeeeeeeddaa............",
                "............aabddeeeeeeeddbaa...........",
                "............aabddddddddaafaaa...........",
                "...........aaabddddddddaaaaaa...........",
                "...........adabddddddddaaaaad...........",
                "...........adabdddddddddddbada..........",
                "...........dacbdddddddddddbcad..........",
                "..........adaabdddddddddddbaada.........",
                "..........daabcddddddddaafaaa.d.........",
                ".........adaabcccccccccaaaaaa.diiiiiff..",
                ".........d.aabcccccccccccccba..iiiiiff..",
                "........ad.aabbbbbbjjjbbbbbba..iiiiiff..",
                "........d..aabbbbbbjjjbbbbbba...d.......",
                ".......a...aabadddddddddddaba....a......",
                "...........aaaadddddddddddaaa...........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "...............a.aaaaaaa.a..............",
                "...............a....a....a..............",
                "...............a.........a..............",
                "...............a.........a..............",
                "...........abbbbba.....abbbbba..........",
                "...........abbbbba.....abbbbba..........",
                "...........aaaaaaa.....aaaaaaa..........",
                "...........aaaaaaa.....aaaaaaa.........."
            },
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aacccccccccaa.............",
                "............aaaaceeeeeeecaaa............",
                ".............aaddeeeeeeeddaa............",
                ".............aaadeeeeeeeddaa............",
                "............aabddeeeeeeeddbaa...........",
                "............aabddddddddaafaaa...........",
                "...........aaabddddddddaaaaaa...........",
                "...........adabddddddddaaaaad...........",
                "...........daabdddddddddddbaad..........",
                "..........daacbdddddddddddbcaad.........",
                ".........d.aaabdddddddddddbaa..d........",
                ".........d.aabcddddddddaafaaa..d........",
                "........d..aabcccccccccaaaaaa...diiiiiff",
                ".......d...aabcccccccccccccba....iiiiiff",
                "......d....aabbbbbbjjjbbbbbba....iiiiiff",
                ".....a.....aabbbbbbjjjbbbbbba......a....",
                "...........aabadddddddddddaba...........",
                "...........aaaadddddddddddaaa...........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "..............a..aaaaaaa..a.............",
                "..............a.....a.....a.............",
                ".............a.............a............",
                ".........abbbbba.........abbbbba........",
                ".........abbbbba.........abbbbba........",
                ".........aaaaaaa.........aaaaaaa........",
                ".........aaaaaaa.........aaaaaaa........"
            },
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aacccccccccaa.............",
                "............aaaaceeeeeeecaaa............",
                ".............aaddeeeeeeeddaa............",
                ".............aaadeeeeeeeddaa............",
                "............aabddeeeeeeeddbaa...........",
                "............aabddddddddaafaaa...........",
                "...........aaabddddddddaaaaaa...........",
                "...........adabddddddddaaaaad...........",
                "...........adabdddddddddddbada..........",
                "...........dacbdddddddddddbcad..........",
                "..........adaabdddddddddddbaada.........",
                "..........daabcddddddddaafaaa.d.........",
                ".........adaabcccccccccaaaaaa.diiiiiff..",
                ".........d.aabcccccccccccccba..iiiiiff..",
                "........ad.aabbbbbbjjjbbbbbba..iiiiiff..",
                "........d..aabbbbbbjjjbbbbbba...d.......",
                ".......a...aabadddddddddddaba....a......",
                "...........aaaadddddddddddaaa...........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "...............a.aaaaaaa.a..............",
                "...............a....a....a..............",
                "...............a.........a..............",
                "...............a.........a..............",
                "...........abbbbba.....abbbbba..........",
                "...........abbbbba.....abbbbba..........",
                "...........aaaaaaa.....aaaaaaa..........",
                "...........aaaaaaa.....aaaaaaa.........."
            },
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aacccccccccaa.............",
                "............aaaaceeeeeeecaaa............",
                ".............aaddeeeeeeeddaa............",
                ".............aaadeeeeeeeddaa............",
                "............aabddeeeeeeeddbaa...........",
                "............aabddddddddaafaaa...........",
                "...........aaabddddddddaaaaaa...........",
                "...........adabddddddddaaaaad...........",
                "...........adabdddddddddddbad...........",
                "...........adcbdddddddddddbcda..........",
                "...........daabdddddddddddbaad..........",
                "...........dabcddddddddaafaaad..........",
                "...........dabcccccccccaaaaaaiiiiiff....",
                "..........adabcccccccccccccbaiiiiiff....",
                "..........daabbbbbbjjjbbbbbbaiiiiiff....",
                "..........daabbbbbbjjjbbbbbba.d.........",
                ".........adaabadddddddddddaba.da........",
                ".........a.aaaadddddddddddaaa..a........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "................aaaaaaaaa...............",
                "................a...a...a...............",
                "................a.......a...............",
                "................a.......a...............",
                "................a.......a...............",
                ".............abbbbba.abbbbba............",
                ".............abbbbba.abbbbba............",
                ".............aaaaaaa.aaaaaaa............",
                ".............aaaaaaa.aaaaaaa............"
            }
        },
        {
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aacccccccccaa.............",
                ".............aaaceeeeeeecaaa............",
                ".............aaaaaaaaaaaaaaa............",
                ".............aaddeeeeeeeddaa............",
                "............aabbbbbbbbbbbbbaa...........",
                "............aabbbbbbbbbbbbbaa...........",
                "...........aaabbbkkkkkkkbbbaa...........",
                "...........adabbbkkkkkkkbbbad...........",
                "...........adabbbkkkkkkkbbbada..........",
                "...........dacbbbkkkkkkkbbbcad..........",
                "..........adaabbbbbbbbbbbbbaada.........",
                "..........daabcbbbbbbbbbbbcba.d.........",
                ".........adaabcccccccccccccba.da........",
                "...ffiiiii.aabcccccccccccccba..d........",
                "...ffiiiii.aabbbbbbjjjbbbbbba..da.......",
                "...ffiiiii.aabbbbbbjjjbbbbbba...d.......",
                ".......a...aabadddddddddddaba....a......",
                "...........aaaadddddddddddaaa...........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "...............a.aaaaaaa.a..............",
                "...............a....a....a..............",
                "...............a.........a..............",
                "...............a.........a..............",
                "...........abbbbba.....abbbbba..........",
                "...........abbbbba.....abbbbba..........",
                "...........aaaaaaa.....aaaaaaa..........",
                "...........aaaaaaa.....aaaaaaa.........."
            },
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aacccccccccaa.............",
                ".............aaaceeeeeeecaaa............",
                ".............aaaaaaaaaaaaaaa............",
                ".............aaddeeeeeeeddaa............",
                "............aabbbbbbbbbbbbbaa...........",
                "............aabbbbbbbbbbbbbaa...........",
                "...........aaabbbkkkkkkkbbbaa...........",
                "...........adabbbkkkkkkkbbbad...........",
                "...........daabbbkkkkkkkbbbaad..........",
                "..........daacbbbkkkkkkkbbbcaad.........",
                ".........d.aaabbbbbbbbbbbbbaa..d........",
                ".........d.aabcbbbbbbbbbbbcba..d........",
                "........d..aabcccccccccccccba...d.......",
                ".ffiiiii...aabcccccccccccccba....d......",
                ".ffiiiii...aabbbbbbjjjbbbbbba.....d.....",
                ".ffiiiii...aabbbbbbjjjbbbbbba......a....",
                "...........aabadddddddddddaba...........",
                "...........aaaadddddddddddaaa...........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "..............a..aaaaaaa..a.............",
                "..............a.....a.....a.............",
                ".............a.............a............",
                ".........abbbbba.........abbbbba........",
                ".........abbbbba.........abbbbba........",
                ".........aaaaaaa.........aaaaaaa........",
                ".........aaaaaaa.........aaaaaaa........"
            },
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aacccccccccaa.............",
                ".............aaaceeeeeeecaaa............",
                ".............aaaaaaaaaaaaaaa............",
                ".............aaddeeeeeeeddaa............",
                "............aabbbbbbbbbbbbbaa...........",
                "............aabbbbbbbbbbbbbaa...........",
                "...........aaabbbkkkkkkkbbbaa...........",
                "...........adabbbkkkkkkkbbbad...........",
                "...........adabbbkkkkkkkbbbada..........",
                "...........dacbbbkkkkkkkbbbcad..........",
                "..........adaabbbbbbbbbbbbbaada.........",
                "..........daabcbbbbbbbbbbbcba.d.........",
                ".........adaabcccccccccccccba.da........",
                "...ffiiiii.aabcccccccccccccba..d........",
                "...ffiiiii.aabbbbbbjjjbbbbbba..da.......",
                "...ffiiiii.aabbbbbbjjjbbbbbba...d.......",
                ".......a...aabadddddddddddaba....a......",
                "...........aaaadddddddddddaaa...........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "...............a.aaaaaaa.a..............",
                "...............a....a....a..............",
                "...............a.........a..............",
                "...............a.........a..............",
                "...........abbbbba.....abbbbba..........",
                "...........abbbbba.....abbbbba..........",
                "...........aaaaaaa.....aaaaaaa..........",
                "...........aaaaaaa.....aaaaaaa.........."
            },
            {
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "........................................",
                "....................a...................",
                ".................aaaaaaa................",
                "................aaaacaaaa...............",
                "...............aaacccccaaa..............",
                "..............aacccccccccaa.............",
                ".............aaaceeeeeeecaaa............",
                ".............aaaaaaaaaaaaaaa............",
                ".............aaddeeeeeeeddaa............",
                "............aabbbbbbbbbbbbbaa...........",
                "............aabbbbbbbbbbbbbaa...........",
                "...........aaabbbkkkkkkkbbbaa...........",
                "...........adabbbkkkkkkkbbbad...........",
                "...........adabbbkkkkkkkbbbad...........",
                "...........adcbbbkkkkkkkbbbcda..........",
                "...........daabbbbbbbbbbbbbaad..........",
                "...........dabcbbbbbbbbbbbcbad..........",
                "...........dabcccccccccccccbad..........",
                ".....ffiiiiiabcccccccccccccbada.........",
                ".....ffiiiiiabbbbbbjjjbbbbbba.d.........",
                ".....ffiiiiiabbbbbbjjjbbbbbba.d.........",
                ".........adaabadddddddddddaba.da........",
                ".........a.aaaadddddddddddaaa..a........",
                "...........aaiadddjdddjdddaia...........",
                "...........aaaaaaacccccaaaaaa...........",
                "...........aaaaaaaaacaaaaaaaa...........",
                "................aaaaaaaaa...............",
                "................a...a...a...............",
                "................a.......a...............",
                "................a.......a...............",
                "................a.......a...............",
                ".............abbbbba.abbbbba............",
                ".............abbbbba.abbbbba............",
                ".............aaaaaaa.aaaaaaa............",
                ".............aaaaaaa.aaaaaaa............"
            }
        }
    };

    private static final int[] PLAYER_PALETTE = {0xff171b18, 0xff6a4a2a, 0xffb87a18, 0xffE8ad25, 0xffffcf35, 0xfffff2a1, 0xff59645a, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a};

    private static final String[][] BIOME_FLOOR_ART = {
        {
            "....c...........................",
            "..................b....b........",
            "................a.............c.",
            "................................",
            ".......................b......a.",
            "....a..................ba.......",
            ".............b................a.",
            "...cc..........................a",
            "........dd.dd...................",
            ".....b........a.................",
            "...................a..a.........",
            "......c.....c...........b....c..",
            ".......a........................",
            ".........b............a........a",
            ".....b.....b.............bb..a.b",
            ".aa........bb...................",
            "...aa..........a................",
            "..c..aa...a.......a.............",
            ".b.....a.dd..b.....a............",
            "......aaaa....b.....a..........."
        },
        {
            "..c....c....ca...c....c....c....",
            "..c....c....c....c..a.c....c....",
            "b.c....c....c....c....c....c....",
            "a.c...ac....c....c....c..b.c....",
            "..c....c....c....c....c....c.a..",
            "..c....c....c....c.a..c....caa..",
            "..cb...ca...c.........c....c.aa.",
            "..c....c....c.........c....cbaa.",
            "..cb..ac....c....g.........c..aa",
            "..c....c....c..............g...a",
            "..ca...c....c.b...b......g.g...a",
            "..c....c...................c.b.a",
            "..c....ca...........b......c....",
            ".........a......................",
            "............................a...",
            ".b......................a...a...",
            "................................",
            "............b............aa.....",
            "...........a...............aa...",
            ".....ba..............g.......aa."
        },
        {
            "................................",
            "......aa.......................a",
            ".......aa........dd...........b.",
            ".b..........b.....dd....a.....b.",
            "................................",
            "................................",
            "...........ha...........b.......",
            "............a...................",
            "a....a....hb.....b....a.........",
            ".....a..........................",
            ".dd...a.............a...........",
            "..a.a.a.......dd................",
            "..b....a....dd..b............dd.",
            "...a.........ha.................",
            "......a......a.dd.....a.........",
            "b.......b..............dd.dd....",
            "aa.........b.....a........b.....",
            "..aa.............dd.............",
            "..........................b.....",
            "..aaaaa.....h...............b..."
        },
        {
            "........c.ae.ac......cc...a.....",
            ".........c..aac....be.cc.....b..",
            "..........c....ca....bcc..a.....",
            "...........cc..c.aa....cc.......",
            ".............c..c..aa...c.......",
            "..b....e......c.c...aa...c......",
            "...............c.c..b.a.bcc.....",
            "..a..............ca.....a.c.....",
            "..................c......a.c..a.",
            "..b...............c.......acc...",
            "..............a...c........ac...",
            "...........e.......c........ec..",
            "...a..a.........b..c.........c..",
            "...................ec........ec.",
            "...a...........a.e..c.........c.",
            "...a....e...e..b.....c..b.....ac",
            "...e.................c.....b..aa",
            "......................c.......aa",
            "......a...............ca.......a",
            "..................e............a"
        },
        {
            "...............b........a.....aa",
            "..a....b.....e................a.",
            ".............aa........ab.b....a",
            ".............e.aa....e..........",
            ".e......b........aa.............",
            "...ba...e..........a.......b.bh.",
            "............................hh..",
            "...........................h..hh",
            "....a...............hhhhhhhhhhhb",
            "................a......hh.hh....",
            "....aa..b.......e.....hhhh......",
            "......aa.........aaahhh.......b.",
            "......a.aa.........hhaa.........",
            "..e..............hh.....b.......",
            "..............hhh...............",
            "............hhh.................",
            "..........hh..........ae........",
            "........hh.....e...hhhhh........",
            "..b................a....hhhhh...",
            "......................b........."
        },
        {
            "...............................a",
            "...b...b.....addb.......b.....b.",
            "................................",
            "...........a........b...........",
            "a....b.a....a.....a.............",
            ".............a..a...............",
            ".b........aaa.a..b.a............",
            "........b....aaa................",
            "..dd.........bb...........a.....",
            "................................",
            "..................a..b.......dd.",
            "........dd..........a.ddb.......",
            "...........b............dd......",
            ".....b....................dd...b",
            ".........a......................",
            "..........aaaa..................",
            "..a...........aaa.........dd....",
            "...a.....b..............a.......",
            "...a..............b.............",
            "....a.......a..................."
        },
        {
            ".b...................a.........a",
            ".........e...aaaa.e.............",
            ".............b...aaa............",
            "..af..f..f..faaf..f..f..f..f..f.",
            "................................",
            "................................",
            "..............b....a............",
            "f..f..f..f..f.bf..f.af..f..fb.fa",
            "........a...........ba.........a",
            "......................a......bba",
            "...............b...............a",
            "....fb.f..f..fe.faaf..f.bf..f..f",
            "a...................aaa..a...e..",
            "................................",
            "...a.........b..................",
            ".f.af..f..f..f..f..f..f..f..f..e",
            "................................",
            "..........b.a...................",
            "...............................a",
            ".....f..f..f..f..f..f..f..f..f.."
        },
        {
            "...b........bbbbb.b.....bbbbbbbb",
            "...b.bbbbbbbbbbbbbbbbbbb........",
            ".bbbbbbbbb....b....b............",
            "...b...........b.abab...........",
            "...b....a.......b...bb....b.....",
            "a.b..a....e......be...b.........",
            ".ab...ae...b......b...b.........",
            ".ab....aa..........b...b......b.",
            "..be................b...b......b",
            "..b.......be.........b..b.......",
            "..b...................b..b...b..",
            "..bb...............b...b..bb....",
            "..b.....................b.b.....",
            ".b....b............a.......b....",
            ".b......b.....b.e...aa......b...",
            ".b.....ae.............aae....bb.",
            ".b...a..e...............a.ee.b..",
            ".b.a.....b....................b.",
            "..........b.....b..........b....",
            ".....aaa........................"
        },
        {
            ".........a....b.................",
            "...................b.........b..",
            ".ge...ge...ge...ge...ge...ge...e",
            "........b.....................a.",
            ".......a......a..a........ba....",
            "....a....aa.....................",
            ".ge..age..age...ge...ge...ge...e",
            ".....a......a............aaaa...",
            "......a......aa..............aaa",
            ".a.....a.......a............a.ba",
            ".ge...ge..bge...ge..age...ge...e",
            "...............................a",
            "..........b...............b.....",
            "......e.........................",
            ".ge...gee.ege...ge..bge...ge...e",
            "................................",
            ".a..b...........................",
            "..........a...e........e........",
            ".ge...gea..gea..gea..ge...ge...e",
            "............b...........a......."
        },
        {
            "a..b......b..........a..e.......",
            "..hba............aaa............",
            ".ehhhhh............eaaa.h.......",
            "...h...hhhhhhhhhhhh....h........",
            "..a.h...h.eb......ehhhhhhh......",
            ".h...h.h.............ahaa.....b.",
            "..h..h.h...a.....b....h..aaa....",
            ".h.h..h.....a.....abbha.e.......",
            ".h..hh.h.....a......h...........",
            ".h...h.h.....ba.....h...........",
            ".h..h.hhh..........h..........e.",
            "..hh.h..h.a........h............",
            ".ehhh....h........h.............",
            "e.h......eh......h..............",
            ".h........hh.....h.....b.a.e....",
            "h..........hhb..h.e.............",
            "................h......b.a......",
            "............a..h..aa............",
            "....................aa.....b.b..",
            "......................aaa..b...."
        },
        {
            ".....a.........a.....b..........",
            "..........a.........b...........",
            "..............................ab",
            "...............b............b.b.",
            ".......b...b....a...........b...",
            "...........................b...b",
            "................................",
            ".......................b........",
            "....a....eaa.................b..",
            "............aaa..a.b............",
            ".a..............................",
            "....b.b...............a......a..",
            "............a..........e.....a..",
            ".............a.............a..a.",
            ".b............b....a..........aa",
            "......................e........a",
            ".....................b.....a...a",
            "....................a.......a..a",
            "............a................a..",
            "...................b...e......a."
        }
    };

    private static final String[][] BIOME_WALL_ART = {
        {
            ".......a.....bg.....g...........",
            "..............g..b..g.dd........",
            "..............g.....g...........",
            "....dd........g.a...g.a..dd.....",
            ".............cg..a..g..........b",
            "............c.g.ddaag......c....",
            ".......b......g.d...g...........",
            "..............g.....ga...a..b...",
            "...b..........g.....g...........",
            "..b........b....................",
            "..................dd............",
            "........a....c....d.............",
            ".......a.a......................",
            "..........a.......ab............",
            "...........a....................",
            "..........c.a...c....dd.........",
            "..............aa.....d.bb.......",
            "................aa..............",
            "....b.............a.............",
            "................................"
        },
        {
            "..g....c....c..g.c....c...bc....",
            "..gdd..c....c..g.c....cb.a.c....",
            "..gd...c..a.c..g.c....c....c..b.",
            "..g....c....c..g.c....c....c....",
            "..g.a..c..a.c..g.c....c....c....",
            ".ag....c....c..g.c..a.c....c...b",
            "..g....g....c..g.c..b.c....c....",
            "..gg...c....c..g......c.........",
            "ddg.........c..g......c.........",
            "d...........c.........c.........",
            "................g.....c....b....",
            "......................c..a......",
            "................................",
            ".........................a......",
            "................................",
            "........a.dd.............b......",
            ".........ad.....................",
            ".......b..aa......a....g........",
            ".........gaaa...................",
            "............aaaaaa.......b......"
        },
        {
            ".........gg......a.....dd.......",
            ".........gg............dd.....a.",
            "........agg.....................",
            ".....h...gg.....................",
            ".........gga..a.dd.....dd.......",
            "dd...dd..gg.aab........d........",
            ".....d...gg..a..b......b....h...",
            "....b.a..gg........a............",
            ".........gg...........dd........",
            ".......b..............a.....dd.a",
            "...............a.......aa...dd.a",
            ".........................aa....a",
            "............h..........a...a...a",
            "..b..................a.........a",
            ".............h..................",
            "................................",
            "................................",
            ".....dd...dd........b....a......",
            "dd.................dd...........",
            ".............a.................."
        },
        {
            "...............c.....c....ccg.g.",
            "e.......a.....c...e.c....c.cg.g.",
            ".............c.....c....c.c.g.g.",
            "a............dd...c....c..c.g.g.",
            "........e.eacd...ca...c..c..g.g.",
            ".........b.c.a..c....cdd.c..g.g.",
            "..........c....cb...ced.c...g.g.",
            "..a...be......c....c....c...g.g.",
            ".............c....c....c....g.g.",
            ".....e......c..........c.....a.b",
            "............c.........c.........",
            "....e......c...dd.....c.........",
            "..........c....d.....c..........",
            "....a....c...........c........e.",
            ".....a..c...........c.........b.",
            ".....a.c............c...........",
            "a.....c............ca.b.........",
            "....bc.a...........c........e...",
            ".aaacaaa..........c.............",
            "...c.aaaaaa...e.............a..."
        },
        {
            "..h.e.e.g...a...b.b........g....",
            "..h.....g.................bg....",
            "..h.....g..................g....",
            "..haa...g..................g....",
            "..h..aa.g..................g....",
            "...h.aaag..................g....",
            "...hh..ag..e...............g...a",
            "...h.hhhgh......a..........ga...",
            "...h.a..ghhh...........b.a.g.b..",
            "...ha.......hhhdd...............",
            "...h..dd......hdhh....hhhh......",
            "...he.d.........hhhhhh..........",
            ".b.h.........hhh..hh.hhhh.......",
            "...h................hh...hhh....",
            "...h...a.......e......hh....hh.e",
            "....h...a..b............hh......",
            "....h...a..............e..hh....",
            "....h....a..........e....dd.hh..",
            "....h....................d....hh",
            "....h........b........a........."
        },
        {
            ".........g.....ag..dd.dd.....b..",
            ".........g.....dgb.dd...........",
            "a........g......g..d............",
            ".........g......g.a.aaa.......b.",
            ".....b...g......g......aa...b...",
            "...a.....g......g..a.dd.....dd..",
            ".........g......ga.......a..d...",
            ".........g...dd.g...dd...b......",
            ".........g......g......b...dd...",
            ".b...b.......aaaa..........d....",
            ".................aaa............",
            "...............b................",
            "...............dd...............",
            "................................",
            "................................",
            ".dd..b..........................",
            "...............................a",
            ".......b........................",
            "....b.............aa............",
            "......b...b.........a..........."
        },
        {
            "......a...g.....g...............",
            "..........g.....g...............",
            ".b..a.....g.....g..a............",
            "...f..f..fg.f..fg.f..faaf..f..f.",
            "..........g.....g...............",
            "dd........g....aga..............",
            "d........ag.....g.aaa..........e",
            "f..f..f..fgaf..fg.f..f..f..f..f.",
            ".......dd.g.a...g..b...dd.......",
            ".......d.....a.........d........",
            "..b......a.a.....a..............",
            "....f..f..f..f..f..f..f.ef..f..f",
            "................................",
            "................................",
            "...........................e....",
            ".f..f..f..f..eb.f..f..f..f.af..f",
            ".....................b..........",
            "................................",
            "..............................a.",
            ".....f..f..f..f..fa.f..f.afaafa."
        },
        {
            ".b...b................gbbbe.b...",
            ".b......e.....a......bg.b.ab....",
            ".bb.....b.e.......bbb.g.b.b.....",
            ".bba..e.........bb..e.gb.dd.....",
            "b..bb.........bb......g..d...b..",
            "b.......b...bbb.......g.b.......",
            "b.........e.....dd...bgb........",
            "b...............d....bgb........",
            "....................b.g.......a.",
            "...................b.b....b.....",
            "..e......e.........bb...........",
            "..................bb........b...",
            "........a........b.b........aba.",
            ".........a.......bb.........a...",
            "..........a.....bb...a..........",
            ".........a.a..ddb.....a.........",
            "..............dbb.....a.........",
            "...........aa.bb.......a...b....",
            "........a.e.eaba................",
            ".............b..aa.....e........"
        },
        {
            "......g..bb.g.....dd............",
            "......g.....g.....d.............",
            ".ge...ge..ddg...ge...ge...ge...e",
            "......g...d.ge.......e.e.....b..",
            "..e.a.g.....g......a............",
            "..b...g.....g......a............",
            ".ge...ge...gg...ge...ge...gea..e",
            "......g.....g............a......",
            "......g.....g.........b...a.....",
            "............e....e........a.....",
            ".ge...ge...ge...geb..ge...ge..ae",
            "..........a.......a......b....a.",
            "...a...........................a",
            ".........dd.............a.......",
            ".ge...ge.d.gea..ge...ge.a.ge...e",
            ".........................a..b...",
            ".........................a......",
            "..........................a.....",
            ".ge.b.ge...ge...ge...ge...ge...e",
            "................................"
        },
        {
            "...g.................g....a.....",
            "..eg.................g..e.......",
            "...g.................g.....h....",
            "...g..............b..g.....h....",
            "..agab.a.........e...g.....h.e.b",
            "...g.aa..............g...a.h..e.",
            "...g.....h...........g.....h....",
            "...g....h............g.....h....",
            "...g...h......dd.....g.....ha...",
            "......h..h....dhhb.........h....",
            "..e..h...h.....ddhhh....e..h....",
            "....h....h..dd.d....hhhh.e.h.hh.",
            ".........h.ad.aaa....hhhhhhhh...",
            "........hhhhhhhhhhhhhhhhh..h....",
            ".hhhhhhh.......a.hhhh....a.h....",
            ".............hhhh..e.......h.b..",
            ".........hhhh..........b...h....",
            ".....hhhh...........b...e..hh...",
            "..hhh.....................eh....",
            ".....................e..hh......"
        },
        {
            "....g...................e..bg...",
            "...bg.......................g...",
            "..a.g................a......g...",
            "....g......a................g..b",
            "....gb.......b....a.dd......g...",
            "....g..b..b.........d.......g...",
            "..a.g....a...........b......g...",
            "....g.....a..........a......g...",
            "....g........dd.b....ab.....g.b.",
            "...b...a.....d........a.........",
            "........aa............a.........",
            "..........aa...........aba.ba...",
            ".........b..a.............aa....",
            "...............dd.b.........aa..",
            "...............d.e............a.",
            "................................",
            "..........a.....................",
            ".........e...............b......",
            "............e...................",
            ".....b.........................."
        }
    };

    private static final String[][][] ITEM_SPRITES = {
        {
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "..e.....................",
                "........................",
                ".....................e..",
                "........................",
                "....aaaaaaa.............",
                "....adeddda.............",
                "....addaadadddddddea....",
                "....addaadaaaaaaaaaa....",
                "....adddddaaaaaaaaaa....",
                "....addddda..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "....aaaaaaa.............",
                "....adeddda.............",
                "....addaadadddddddea....",
                "....addaadaaaaaaaaaa....",
                "....adddddaaaaaaaaaa....",
                "....addddda..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "..e.....................",
                "........................",
                ".....................e..",
                "........................",
                "....aaaaaaa.............",
                "....adeddda.............",
                "....addaadadddddddea....",
                "....addaadaaaaaaaaaa....",
                "....adddddaaaaaaaaaa....",
                "....addddda..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "....aaaaaaa.............",
                "....adeddda.............",
                "....addaadadddddddea....",
                "....addaadaaaaaaaaaa....",
                "....adddddaaaaaaaaaa....",
                "....addddda..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            }
        },
        {
            {
                "........................",
                "........................",
                "........................",
                "............e...........",
                "............e...........",
                ".....aaaaaaaeaaaaaa.....",
                ".....aaaaaaaeaaaaaa.....",
                ".....aadddddeddddaa.....",
                ".....aadddddeddddaa.....",
                ".....aaddaaaeaaddaa.....",
                ".....aaddafaeaaddaa.....",
                ".....aaddaaaeaaddaa.....",
                "...eeeeeeeeeeeeeeeeeee..",
                ".....aaddaaaeaaddaa.....",
                ".....aaddaaaeaaddaa.....",
                ".....aadddddeddddaa.....",
                ".....aadddddeddddaa.....",
                ".....aaaaaaaeaaaaaa.....",
                ".....aaaaaaaeaaaaaa.....",
                "............e...........",
                "............e...........",
                "............e...........",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "..e.........e...........",
                "............e...........",
                ".....aaaaaaaeaaaaaa.....",
                ".....aaaaaaaeaaaaaa.....",
                ".....aadddddeddddaa.....",
                ".....aadddddeddddaa.....",
                ".....aaddaaaeaaddaa.....",
                ".....aaddafaeaaddaa.....",
                ".....aaddaaaeaaddaa.....",
                "...eeeeeeeeeeeeeeeeeee..",
                ".....aaddaaaeaaddaa.....",
                ".....aaddaaaeaaddaa.....",
                ".....aadddddeddddaa.....",
                ".....aadddddeddddaa.....",
                ".....aaaaaaaeaaaaaa.....",
                ".....aaaaaaaeaaaaaa.....",
                "............e...........",
                "............e........e..",
                "............e...........",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "............e...........",
                "............e...........",
                ".....aaaaaaaeaaaaaa.....",
                ".....aaaaaaaeaaaaaa.....",
                ".....aadddddeddddaa.....",
                ".....aadddddeddddaa.....",
                ".....aaddaaaeaaddaa.....",
                ".....aaddafaeaaddaa.....",
                ".....aaddaaaeaaddaa.....",
                "...eeeeeeeeeeeeeeeeeee..",
                ".....aaddaaaeaaddaa.....",
                ".....aaddaaaeaaddaa.....",
                ".....aadddddeddddaa.....",
                ".....aadddddeddddaa.....",
                ".....aaaaaaaeaaaaaa.....",
                ".....aaaaaaaeaaaaaa.....",
                "............e...........",
                "............e...........",
                "............e...........",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "..e.........e...........",
                "............e...........",
                ".....aaaaaaaeaaaaaa.....",
                ".....aaaaaaaeaaaaaa.....",
                ".....aadddddeddddaa.....",
                ".....aadddddeddddaa.....",
                ".....aaddaaaeaaddaa.....",
                ".....aaddafaeaaddaa.....",
                ".....aaddaaaeaaddaa.....",
                "...eeeeeeeeeeeeeeeeeee..",
                ".....aaddaaaeaaddaa.....",
                ".....aaddaaaeaaddaa.....",
                ".....aadddddeddddaa.....",
                ".....aadddddeddddaa.....",
                ".....aaaaaaaeaaaaaa.....",
                ".....aaaaaaaeaaaaaa.....",
                "............e...........",
                "............e........e..",
                "............e...........",
                "........................",
                "........................"
            }
        },
        {
            {
                "........................",
                "........................",
                "........................",
                ".e......................",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...adddddbdddddbdddda...",
                "...adddddbdddddbddhda...",
                "...adddddbdddddbhddda...",
                "...adddddbdddddbdhdda...",
                "...adhdddbddddhbdhdda...",
                "...addhddbdddhdbddhda...",
                "...adddhdbddhddbdddha...",
                "...addddhbddhddbdddda...",
                "...adddddbdhdddbdddda...",
                "...addbddbdddddbdddda...",
                "...adddddbdddddbdddda...",
                "...adddddbdddddbdddda...",
                "...aaaaaaaaaaaaaaaaaa...",
                "......................e.",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...adddddbdddddbdddda...",
                "...adddddbdddddbddhda...",
                "...adddddbdddddbhddda...",
                "...adddddbdddddbdhdda...",
                "...adhdddbddddhbdhdda...",
                "...addhddbdddhdbddhda...",
                "...adddhdbddhddbdddha...",
                "...addddhbddhddbdddda...",
                "...adddddbdhdddbdddda...",
                "...addbddbdddddbdddda...",
                "...adddddbdddddbdddda...",
                "...adddddbdddddbdddda...",
                "...aaaaaaaaaaaaaaaaaa...",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                ".e......................",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...adddddbdddddbdddda...",
                "...adddddbdddddbddhda...",
                "...adddddbdddddbhddda...",
                "...adddddbdddddbdhdda...",
                "...adhdddbddddhbdhdda...",
                "...addhddbdddhdbddhda...",
                "...adddhdbddhddbdddha...",
                "...addddhbddhddbdddda...",
                "...adddddbdhdddbdddda...",
                "...addbddbdddddbdddda...",
                "...adddddbdddddbdddda...",
                "...adddddbdddddbdddda...",
                "...aaaaaaaaaaaaaaaaaa...",
                "......................e.",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...adddddbdddddbdddda...",
                "...adddddbdddddbddhda...",
                "...adddddbdddddbhddda...",
                "...adddddbdddddbdhdda...",
                "...adhdddbddddhbdhdda...",
                "...addhddbdddhdbddhda...",
                "...adddhdbddhddbdddha...",
                "...addddhbddhddbdddda...",
                "...adddddbdhdddbdddda...",
                "...addbddbdddddbdddda...",
                "...adddddbdddddbdddda...",
                "...adddddbdddddbdddda...",
                "...aaaaaaaaaaaaaaaaaa...",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            }
        },
        {
            {
                "........................",
                "........................",
                "........................",
                "........................",
                ".....................f..",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaiiiiiiiiiaiiiiaa...",
                "...aaiifffffiiiaiiiaa...",
                "...aaiifffffiiiiaiiaa...",
                "...aaiifffffiiiiiaiaa...",
                "...aaiifffffiiiiiiaaa...",
                "...aaiiiiiiiiiiiaaiaa...",
                "...aaiiaaiaaiaaaaaiaa...",
                "...aaiiiiiiiiiaiiiiaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "........................",
                "..i.....................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaiiiiiiiiiaiiiiaa...",
                "...aaiifffffiiiaiiiaa...",
                "...aaiifffffiiiiaiiaa...",
                "...aaiifffffiiiiiaiaa...",
                "...aaiifffffiiiiiiaaa...",
                "...aaiiiiiiiiiiiaaiaa...",
                "...aaiiaaiaaiaaaaaiaa...",
                "...aaiiiiiiiiiaiiiiaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                ".....................f..",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaiiiiiiiiiaiiiiaa...",
                "...aaiifffffiiiaiiiaa...",
                "...aaiifffffiiiiaiiaa...",
                "...aaiifffffiiiiiaiaa...",
                "...aaiifffffiiiiiiaaa...",
                "...aaiiiiiiiiiiiaaiaa...",
                "...aaiiaaiaaiaaaaaiaa...",
                "...aaiiiiiiiiiaiiiiaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "........................",
                "..i.....................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaiiiiiiiiiaiiiiaa...",
                "...aaiifffffiiiaiiiaa...",
                "...aaiifffffiiiiaiiaa...",
                "...aaiifffffiiiiiaiaa...",
                "...aaiifffffiiiiiiaaa...",
                "...aaiiiiiiiiiiiaaiaa...",
                "...aaiiaaiaaiaaaaaiaa...",
                "...aaiiiiiiiiiaiiiiaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            }
        },
        {
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "..f.....................",
                "........................",
                ".....................f..",
                "........................",
                "....aaaaaaa.............",
                "....aifiiia.............",
                "....aiiaaiaiiiiiiifa....",
                "....aiiaaiaaaaaaaaaa....",
                "....aiiiiiaaaaaaaaaa....",
                "....aiiiiia..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "....aaaaaaa.............",
                "....aifiiia.............",
                "....aiiaaiaiiiiiiifa....",
                "....aiiaaiaaaaaaaaaa....",
                "....aiiiiiaaaaaaaaaa....",
                "....aiiiiia..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "..f.....................",
                "........................",
                ".....................f..",
                "........................",
                "....aaaaaaa.............",
                "....aifiiia.............",
                "....aiiaaiaiiiiiiifa....",
                "....aiiaaiaaaaaaaaaa....",
                "....aiiiiiaaaaaaaaaa....",
                "....aiiiiia..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "....aaaaaaa.............",
                "....aifiiia.............",
                "....aiiaaiaiiiiiiifa....",
                "....aiiaaiaaaaaaaaaa....",
                "....aiiiiiaaaaaaaaaa....",
                "....aiiiiia..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            }
        },
        {
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "....................f...",
                "........................",
                "..ddddd.................",
                "..ddddd.................",
                "..ddadd.................",
                "..ddddddddddddddddd.....",
                "..ddddfdddddddddddd.....",
                "..ddddddddddddddddd.....",
                "..ddddddddddddddddddd...",
                "..ddadd....ddd...dddd...",
                "..ddddd....ddd...dddd...",
                "..ddddd....ddd...dddd...",
                ".................dddd...",
                ".d......................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "..ddddd.................",
                "..ddddd.................",
                "..ddadd.................",
                "..ddddddddddddddddd.....",
                "..ddddfdddddddddddd.....",
                "..ddddddddddddddddd.....",
                "..ddddddddddddddddddd...",
                "..ddadd....ddd...dddd...",
                "..ddddd....ddd...dddd...",
                "..ddddd....ddd...dddd...",
                ".................dddd...",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "....................f...",
                "........................",
                "..ddddd.................",
                "..ddddd.................",
                "..ddadd.................",
                "..ddddddddddddddddd.....",
                "..ddddfdddddddddddd.....",
                "..ddddddddddddddddd.....",
                "..ddddddddddddddddddd...",
                "..ddadd....ddd...dddd...",
                "..ddddd....ddd...dddd...",
                "..ddddd....ddd...dddd...",
                ".................dddd...",
                ".d......................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "..ddddd.................",
                "..ddddd.................",
                "..ddadd.................",
                "..ddddddddddddddddd.....",
                "..ddddfdddddddddddd.....",
                "..ddddddddddddddddd.....",
                "..ddddddddddddddddddd...",
                "..ddadd....ddd...dddd...",
                "..ddddd....ddd...dddd...",
                "..ddddd....ddd...dddd...",
                ".................dddd...",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            }
        },
        {
            {
                "........................",
                "........................",
                "........................",
                "...............aaaaaa...",
                "...............aeefea...",
                "...............aeeeea...",
                "...............aeeeea...",
                "...............aeeeea...",
                "...............aaaaaa...",
                "..............d.........",
                ".............d..........",
                "............d...........",
                "...........d............",
                "..........d.............",
                ".........d..............",
                "........d...............",
                ".......d................",
                "..aaaaaa................",
                "..adddda................",
                "..adddda................",
                "..adddda................",
                "..adddda................",
                "..aaaaaa................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "...............aaaaaa...",
                "...e...........aeefea...",
                "...............aeeeea...",
                "...............aeeeea...",
                "...............aeeeea...",
                "...............aaaaaa...",
                "..............d.........",
                ".............d..........",
                "............d...........",
                "...........d............",
                "..........d.............",
                ".........d..............",
                "........d...............",
                ".......d................",
                "..aaaaaa................",
                "..adddda.............e..",
                "..adddda................",
                "..adddda................",
                "..adddda................",
                "..aaaaaa................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "...............aaaaaa...",
                "...............aeefea...",
                "...............aeeeea...",
                "...............aeeeea...",
                "...............aeeeea...",
                "...............aaaaaa...",
                "..............d.........",
                ".............d..........",
                "............d...........",
                "...........d............",
                "..........d.............",
                ".........d..............",
                "........d...............",
                ".......d................",
                "..aaaaaa................",
                "..adddda................",
                "..adddda................",
                "..adddda................",
                "..adddda................",
                "..aaaaaa................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "...............aaaaaa...",
                "...e...........aeefea...",
                "...............aeeeea...",
                "...............aeeeea...",
                "...............aeeeea...",
                "...............aaaaaa...",
                "..............d.........",
                ".............d..........",
                "............d...........",
                "...........d............",
                "..........d.............",
                ".........d..............",
                "........d...............",
                ".......d................",
                "..aaaaaa................",
                "..adddda.............e..",
                "..adddda................",
                "..adddda................",
                "..adddda................",
                "..aaaaaa................",
                "........................"
            }
        },
        {
            {
                "........................",
                "........................",
                "........................",
                ".......eeee.........f...",
                ".......eeee.............",
                "..f..cfeeeec............",
                ".....ccccccf............",
                ".....ccccccc.........f..",
                ".....ccccccc............",
                "....aaaaaaa.............",
                "....aefeeea.............",
                "....aeeaaeaeeeeeeefa....",
                "....aeeaaeaaaaaaaaaa....",
                "....aeeeeeaaaaaaaaaa....",
                "....aeeeeea..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "..e.............aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                ".......eeee.............",
                ".......eeee.............",
                ".....cfeeeec............",
                ".....ccccccf............",
                ".....ccccccc............",
                ".....ccccccc............",
                "....aaaaaaa.............",
                "....aefeeea.............",
                "....aeeaaeaeeeeeeefa....",
                "....aeeaaeaaaaaaaaaa....",
                "....aeeeeeaaaaaaaaaa....",
                "....aeeeeea..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                ".......eeee.........f...",
                ".......eeee.............",
                "..f..cfeeeec............",
                ".....ccccccf............",
                ".....ccccccc.........f..",
                ".....ccccccc............",
                "....aaaaaaa.............",
                "....aefeeea.............",
                "....aeeaaeaeeeeeeefa....",
                "....aeeaaeaaaaaaaaaa....",
                "....aeeeeeaaaaaaaaaa....",
                "....aeeeeea..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "..e.............aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                ".......eeee.............",
                ".......eeee.............",
                ".....cfeeeec............",
                ".....ccccccf............",
                ".....ccccccc............",
                ".....ccccccc............",
                "....aaaaaaa.............",
                "....aefeeea.............",
                "....aeeaaeaeeeeeeefa....",
                "....aeeaaeaaaaaaaaaa....",
                "....aeeeeeaaaaaaaaaa....",
                "....aeeeeea..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            }
        },
        {
            {
                "........................",
                "........................",
                "........................",
                "........................",
                ".....................f..",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaiiiiiiiiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiiiiiiiiiiiiiiaa...",
                "...aaiiaaiaaiaaiaaiaa...",
                "...aaiiiiiiiiiiiiiiaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "........................",
                "..i.....................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaiiiiiiiiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiiiiiiiiiiiiiiaa...",
                "...aaiiaaiaaiaaiaaiaa...",
                "...aaiiiiiiiiiiiiiiaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                ".....................f..",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaiiiiiiiiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiiiiiiiiiiiiiiaa...",
                "...aaiiaaiaaiaaiaaiaa...",
                "...aaiiiiiiiiiiiiiiaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "........................",
                "..i.....................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaiiiiiiiiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiifffffiiiiiiiaa...",
                "...aaiiiiiiiiiiiiiiaa...",
                "...aaiiaaiaaiaaiaaiaa...",
                "...aaiiiiiiiiiiiiiiaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            }
        },
        {
            {
                "........................",
                "........................",
                "........................",
                "....................j...",
                "........................",
                "..j.....................",
                "........................",
                "...aaaaaaaaa.........j..",
                "...aaaaaaaaa............",
                "...aacccccaa............",
                "...aacchhcaa............",
                "...aacchhcaaccccccja....",
                "...aacchhcaaaaaaaaaa....",
                "...aacccccaaaaaaahhhh...",
                "...aacccccaa.aaaahjhh...",
                "...aaaaaaaaa.aaaahhhh...",
                "...aaaaaaaaa.aaaahhhh...",
                "................ahhhh...",
                "..h.....................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "...aaaaaaaaa............",
                "...aaaaaaaaa............",
                "...aacccccaa............",
                "...aacchhcaa............",
                "...aacchhcaaccccccja....",
                "...aacchhcaaaaaaaaaa....",
                "...aacccccaaaaaaahhhh...",
                "...aacccccaa.aaaahjhh...",
                "...aaaaaaaaa.aaaahhhh...",
                "...aaaaaaaaa.aaaahhhh...",
                "................ahhhh...",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "....................j...",
                "........................",
                "..j.....................",
                "........................",
                "...aaaaaaaaa.........j..",
                "...aaaaaaaaa............",
                "...aacccccaa............",
                "...aacchhcaa............",
                "...aacchhcaaccccccja....",
                "...aacchhcaaaaaaaaaa....",
                "...aacccccaaaaaaahhhh...",
                "...aacccccaa.aaaahjhh...",
                "...aaaaaaaaa.aaaahhhh...",
                "...aaaaaaaaa.aaaahhhh...",
                "................ahhhh...",
                "..h.....................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "...aaaaaaaaa............",
                "...aaaaaaaaa............",
                "...aacccccaa............",
                "...aacchhcaa............",
                "...aacchhcaaccccccja....",
                "...aacchhcaaaaaaaaaa....",
                "...aacccccaaaaaaahhhh...",
                "...aacccccaa.aaaahjhh...",
                "...aaaaaaaaa.aaaahhhh...",
                "...aaaaaaaaa.aaaahhhh...",
                "................ahhhh...",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            }
        },
        {
            {
                "........................",
                "........................",
                "........................",
                "........................",
                ".....................f..",
                "..f....f................",
                ".....ddddddd............",
                ".....dddddad.........f..",
                ".....ddddddd............",
                "....aaaaaaa.............",
                "....aefeeea.............",
                "....aeeaaeaeeeeeeefa....",
                "....aeeaaeaaaaaaaaaa....",
                "....aeeeeeaaaaaaaaaa....",
                "....aeeeeea..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "..e.....................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                ".......f................",
                ".....ddddddd............",
                ".....dddddad............",
                ".....ddddddd............",
                "....aaaaaaa.............",
                "....aefeeea.............",
                "....aeeaaeaeeeeeeefa....",
                "....aeeaaeaaaaaaaaaa....",
                "....aeeeeeaaaaaaaaaa....",
                "....aeeeeea..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                ".....................f..",
                "..f....f................",
                ".....ddddddd............",
                ".....dddddad.........f..",
                ".....ddddddd............",
                "....aaaaaaa.............",
                "....aefeeea.............",
                "....aeeaaeaeeeeeeefa....",
                "....aeeaaeaaaaaaaaaa....",
                "....aeeeeeaaaaaaaaaa....",
                "....aeeeeea..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "..e.....................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                ".......f................",
                ".....ddddddd............",
                ".....dddddad............",
                ".....ddddddd............",
                "....aaaaaaa.............",
                "....aefeeea.............",
                "....aeeaaeaeeeeeeefa....",
                "....aeeaaeaaaaaaaaaa....",
                "....aeeeeeaaaaaaaaaa....",
                "....aeeeeea..aaaaaa.....",
                "....aaaaaaa..aaaaaa.....",
                ".............aaaaaa.....",
                "................aaa.....",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            }
        }
    };

    private static final int[][] ITEM_PALETTES = {
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8cba0, 0xffc89a5a, 0xfffff0c0, 0xff6ad2e0, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a},
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8cba0, 0xffc89a5a, 0xfffff0c0, 0xff6ad2e0, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a},
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8cba0, 0xffc89a5a, 0xfffff0c0, 0xff6ad2e0, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a},
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8cba0, 0xffc89a5a, 0xfffff0c0, 0xff6ad2e0, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a},
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8cba0, 0xffc89a5a, 0xfffff0c0, 0xff6ad2e0, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a},
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8cba0, 0xffc89a5a, 0xfffff0c0, 0xff6ad2e0, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a},
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8cba0, 0xffc89a5a, 0xfffff0c0, 0xff6ad2e0, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a},
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8cba0, 0xff8ad26a, 0xffd8f4b0, 0xff6ad2e0, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a},
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8cba0, 0xffc89a5a, 0xfffff0c0, 0xff6ad2e0, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a},
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8cba0, 0xffff7a3c, 0xffffd36a, 0xff6ad2e0, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a},
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8cba0, 0xffc89a5a, 0xfffff0c0, 0xff6ad2e0, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a}
    };

    private static final String[][][] MONSTER_SPRITES_EXTRA = {
        {
            {
                "................................................",
                "........d...............................d.......",
                ".........d.............................d........",
                "..........d.............a.............d.........",
                "...........d........aaaaaaaaa........d..........",
                "............d.....aaaaaadaaaaaa.....d...........",
                "...........d.dd..aaaadddddddaaaa..dd.d..........",
                "..........d....daaadddddddddddaaad....d.........",
                ".........d......aadddddddddddddaa......d........",
                "........d......aaadddddddddddddaaa......d.......",
                ".......d.......aadddddddddddddddaa.......d......",
                "...............aadddddddddddddddaa..............",
                "...............aaafffadddddafffaaa..............",
                "..............aadafffadddddafffadaa.............",
                "...............aaaaaaadddddaaaaaaa..............",
                "...............aaaaaaadddddaaaaaaa..............",
                "...............aadddddddddddddddaa..............",
                "...............aaadddddddddddddaaa..............",
                "................aadddddddddddddaa...............",
                "................aaadddddddddddaaa...............",
                ".................aaaagagagagaaaa................",
                "..................aaaaaaaaaaaaa.................",
                "....................aaaaaaaaa...................",
                "....................aaaaaaaaa...................",
                ".....................ddddddd....................",
                "..............d.....dddddddddd....d.............",
                ".............d....dd.ddddddd..dd...d............",
                ".............d.ddd...ddddddd....dddd............",
                "............ddd.....dddddddddd.....dd...........",
                "...........ad....ddd.ddddddd..ddd...dad.........",
                "...........d...dd....ddddddd.....dd..d..........",
                "..........d.ddd.....dddddddddd.....dddd.........",
                "..........dd.....ddd.ddddddd..ddd.....dd........",
                ".........d....ddd....ddddddd.....ddd...d........",
                "........d..ddd......dddddddddd......ddd.d.......",
                "........ddd......ddd.ddddddd..ddd......dd.......",
                ".......d.....dddd....ddddddd.....dddd....d......",
                "......ad..ddd.......dddddddddd.......ddd.da.....",
                "......d.dd......dddd.ddddddd..dddd......ddd.....",
                ".....a.......ddd....addddddd.a....ddd......a....",
                ".........dddd.......addddddd.a.......dddd.......",
                ".......dd..........a..........a..........dd.....",
                "...................a..........a.................",
                "..................a............a................",
                "..................a............a................",
                ".................a..............a...............",
                ".................a..............a...............",
                "................a................a.............."
            },
            {
                "................................................",
                "................................................",
                "........d...............................d.......",
                ".........d.............................d........",
                "..........d.............a.............d.........",
                "...........d........aaaaaaaaa........d..........",
                "............d.....aaaaaadaaaaaa.....d...........",
                "...........d.dd..aaaadddddddaaaa..dd.d..........",
                "..........d....daaadddddddddddaaad....d.........",
                ".........d......aadddddddddddddaa......d........",
                "........d......aaadddddddddddddaaa......d.......",
                ".......d.......aadddddddddddddddaa.......d......",
                "...............aadddddddddddddddaa..............",
                "...............aaafffadddddafffaaa..............",
                "..............aadafffadddddafffadaa.............",
                "...............aaaaaaadddddaaaaaaa..............",
                "...............aaaaaaadddddaaaaaaa..............",
                "...............aadddddddddddddddaa..............",
                "...............aaadddddddddddddaaa..............",
                "................aadddddddddddddaa...............",
                "................aaadddddddddddaaa...............",
                ".................aaaagagagagaaaa................",
                "..................aaaaaaaaaaaaa.................",
                "....................aaaaaaaaa...................",
                "....................aaaaaaaaa...................",
                ".....................ddddddd....................",
                "..............d.....dddddddddd....d.............",
                ".............d....dd.ddddddd..dd...d............",
                "............d..ddd...ddddddd....ddd.d...........",
                "...........d.dd.....dddddddddd.....ddd..........",
                "..........ddd....ddd.ddddddd..ddd....dd.........",
                ".........d.....dd....ddddddd.....dd....d........",
                "........ad..ddd.....dddddddddd.....ddd.da.......",
                "........d.dd.....ddd.ddddddd..ddd.....ddd.......",
                ".......d......ddd....ddddddd.....ddd.....d......",
                "......d....ddd......dddddddddd......ddd...d.....",
                ".....d...dd......ddd.ddddddd..ddd......dd..d....",
                "....d........dddd....ddddddd.....dddd.......d...",
                "...d......ddd.......dddddddddd.......ddd.....d..",
                "..a.....dd......dddd.ddddddd..dddd......dd....a.",
                ".............ddd....addddddd.a....ddd...........",
                ".........dddd.......addddddd.a.......dddd.......",
                ".......dd...........a........a...........dd.....",
                "....................a........a..................",
                "...................a..........a.................",
                "...................a..........a.................",
                "...................a..........a.................",
                "...................a..........a................."
            },
            {
                "................................................",
                "........d...............................d.......",
                ".........d.............................d........",
                "..........d.............a.............d.........",
                "...........d........aaaaaaaaa........d..........",
                "............d.....aaaaaadaaaaaa.....d...........",
                "...........d.dd..aaaadddddddaaaa..dd.d..........",
                "..........d....daaadddddddddddaaad....d.........",
                ".........d......aadddddddddddddaa......d........",
                "........d......aaadddddddddddddaaa......d.......",
                ".......d.......aadddddddddddddddaa.......d......",
                "...............aadddddddddddddddaa..............",
                "...............aaafffadddddafffaaa..............",
                "..............aadafffadddddafffadaa.............",
                "...............aaaaaaadddddaaaaaaa..............",
                "...............aaaaaaadddddaaaaaaa..............",
                "...............aadddddddddddddddaa..............",
                "...............aaadddddddddddddaaa..............",
                "................aadddddddddddddaa...............",
                "................aaadddddddddddaaa...............",
                ".................aaaagagagagaaaa................",
                "..................aaaaaaaaaaaaa.................",
                "....................aaaaaaaaa...................",
                "....................aaaaaaaaa...................",
                ".....................ddddddd....................",
                "..............d.....dddddddddd....d.............",
                ".............d....dd.ddddddd..dd...d............",
                ".............d.ddd...ddddddd....dddd............",
                "............ddd.....dddddddddd.....dd...........",
                "...........ad....ddd.ddddddd..ddd...dad.........",
                "...........d...dd....ddddddd.....dd..d..........",
                "..........d.ddd.....dddddddddd.....dddd.........",
                "..........dd.....ddd.ddddddd..ddd.....dd........",
                ".........d....ddd....ddddddd.....ddd...d........",
                "........d..ddd......dddddddddd......ddd.d.......",
                "........ddd......ddd.ddddddd..ddd......dd.......",
                ".......d.....dddd....ddddddd.....dddd....d......",
                "......ad..ddd.......dddddddddd.......ddd.da.....",
                "......d.dd......dddd.ddddddd..dddd......ddd.....",
                ".....a.......ddd....addddddd.a....ddd......a....",
                ".........dddd.......addddddd.a.......dddd.......",
                ".......dd..........a..........a..........dd.....",
                "...................a..........a.................",
                "..................a............a................",
                "..................a............a................",
                ".................a..............a...............",
                ".................a..............a...............",
                "................a................a.............."
            },
            {
                "........d...............................d.......",
                ".........d.............................d........",
                "..........d.............a.............d.........",
                "...........d........aaaaaaaaa........d..........",
                "............d.....aaaaaadaaaaaa.....d...........",
                "...........d.dd..aaaadddddddaaaa..dd.d..........",
                "..........d....daaadddddddddddaaad....d.........",
                ".........d......aadddddddddddddaa......d........",
                "........d......aaadddddddddddddaaa......d.......",
                ".......d.......aadddddddddddddddaa.......d......",
                "...............aadddddddddddddddaa..............",
                "...............aaafffadddddafffaaa..............",
                "..............aadafffadddddafffadaa.............",
                "...............aaaaaaadddddaaaaaaa..............",
                "...............aaaaaaadddddaaaaaaa..............",
                "...............aadddddddddddddddaa..............",
                "...............aaadddddddddddddaaa..............",
                "................aadddddddddddddaa...............",
                "................aaadddddddddddaaa...............",
                ".................aaaagagagagaaaa................",
                "..................aaaaaaaaaaaaa.................",
                "....................aaaaaaaaa...................",
                "....................aaaaaaaaa...................",
                ".....................ddddddd....................",
                "..............d.....dddddddddd....d.............",
                "..............d...dd.ddddddd..dd..d.............",
                ".............d.ddd...ddddddd....dddd............",
                ".............dd.....dddddddddd.....dd...........",
                "...........dad...ddd.ddddddd..ddd..dadd.........",
                "............d..dd....ddddddd.....dd.d...........",
                "............ddd.....dddddddddd.....ddd..........",
                "..........dad....ddd.ddddddd..ddd...dadd........",
                "...........d..ddd....ddddddd.....ddd.d..........",
                "..........addd......dddddddddd......dda.........",
                ".........dd......ddd.ddddddd..ddd.....ddd.......",
                "..........d..dddd....ddddddd.....dddd.d.........",
                ".........addd.......dddddddddd.......dda........",
                "........dd......dddd.ddddddd..dddd.....ddd......",
                "........ad...ddd....addddddd.a....ddd..da.......",
                "........adddd......a.ddddddd..a......ddda.......",
                ".......dd.........a............a.........dd.....",
                "..................a............a................",
                ".................a..............a...............",
                "................a................a..............",
                "...............a..................a.............",
                "...............a..................a.............",
                "..............a....................a............",
                ".............a......................a..........."
            },
            {
                "................................................",
                "........d...............e...............d.......",
                ".........d.........eeeeeeeeeee.........d........",
                "..........d.....eeeeeeeeeeeeeeeee.....d.........",
                "...........d...eeeeeeeeeeeeeeeeeee...d..........",
                "............deeeeeeeeaaadaaaeeeeeeeed...........",
                "...........deeeeeeaaadddddddaaaeeeeeed..........",
                "..........deeeeeaaadddddddddddaaaeeeeed.........",
                ".........deeeee.aadddddddddddddaa.eeeeed........",
                "........deeeee.aaadddddddddddddaaa.eeeeed.......",
                ".......d.eeee..aadddddddddddddddaa..eeee.d......",
                "........eeee...aadddddddddddddddaa...eeee.......",
                ".......eeee....aaahhhadddddahhhaaa....eeee......",
                ".......eee....aadahhhadddddahhhadaa....eee......",
                "......eeee.....aaaaaaadddddaaaaaaa.....eeee.....",
                "......eee......aaaaaaadddddaaaaaaa......eee.....",
                "......eee......aadddddddddddddddaa......eee.....",
                ".....eeee......aaadddddddddddddaaa......eeee....",
                ".....eee........aadddddddddddddaa........eee....",
                ".....eee........aaadddddddddddaaa........eee....",
                ".....eee.........aaaagagagagaaaa.........eee....",
                ".....eee..........aaaaaaaaaaaaa..........eee....",
                ".....eee............aaaaaaaaa............eee....",
                ".....eee............aaaaaaaaa............eee....",
                "....eeee.............ddddddd.............eeee...",
                ".....eee......d.....dddddddddd....d......eee....",
                ".....eee.....d....dd.ddddddd..dd...d.....eee....",
                ".....eee.....d.ddd...ddddddd....dddd.....eee....",
                ".....eee....ddd.....dddddddddd.....dd....eee....",
                ".....eee...ad....ddd.ddddddd..ddd...dad..eee....",
                ".....eee...d...dd....ddddddd.....dd..d...eee....",
                ".....eeee.d.ddd.....dddddddddd.....dddd.eeee....",
                "......eee.dd.....ddd.ddddddd..ddd.....ddeee.....",
                "......eeed....ddd....ddddddd.....ddd...deee.....",
                "......eeee.ddd......dddddddddd......dddeeee.....",
                ".......eeed......ddd.ddddddd..ddd......eee......",
                ".......eeee..dddd....ddddddd.....dddd.eeee......",
                "......adeeeed.......dddddddddd.......eeeeda.....",
                "......d.deeee...dddd.ddddddd..dddd..eeeeddd.....",
                ".....a...eeeeedd....addddddd.a....deeeee...a....",
                ".........deeeee.....addddddd.a....eeeeedd.......",
                ".......dd..eeeee...a..........a..eeeee...dd.....",
                "............eeeeee.a..........aeeeeee...........",
                ".............eeeeeeee.......eeeeeeee............",
                "...............eeeeeeeeeeeeeeeeeee..............",
                "................eeeeeeeeeeeeeeeee...............",
                ".................a.eeeeeeeeeee..a...............",
                "................a.......e........a.............."
            },
            {
                "................................................",
                "................................................",
                "........d...............e...............d.......",
                ".........d.........eeeeeeeeeee.........d........",
                "..........d.....eeeeeeeeeeeeeeeee.....d.........",
                "...........d...eeeeeeeeeeeeeeeeeee...d..........",
                "............deeeeeeeeaaadaaaeeeeeeeed...........",
                "...........deeeeeeaaadddddddaaaeeeeeed..........",
                "..........deeeeeaaadddddddddddaaaeeeeed.........",
                ".........deeeee.aadddddddddddddaa.eeeeed........",
                "........deeeee.aaadddddddddddddaaa.eeeeed.......",
                ".......d.eeee..aadddddddddddddddaa..eeee.d......",
                "........eeee...aadddddddddddddddaa...eeee.......",
                ".......eeee....aaahhhadddddahhhaaa....eeee......",
                ".......eee....aadahhhadddddahhhadaa....eee......",
                "......eeee.....aaaaaaadddddaaaaaaa.....eeee.....",
                "......eee......aaaaaaadddddaaaaaaa......eee.....",
                "......eee......aadddddddddddddddaa......eee.....",
                ".....eeee......aaadddddddddddddaaa......eeee....",
                ".....eee........aadddddddddddddaa........eee....",
                ".....eee........aaadddddddddddaaa........eee....",
                ".....eee.........aaaagagagagaaaa.........eee....",
                ".....eee..........aaaaaaaaaaaaa..........eee....",
                ".....eee............aaaaaaaaa............eee....",
                ".....eee............aaaaaaaaa............eee....",
                "....eeee.............ddddddd.............eeee...",
                ".....eee......d.....dddddddddd....d......eee....",
                ".....eee.....d....dd.ddddddd..dd...d.....eee....",
                ".....eee....d..ddd...ddddddd....ddd.d....eee....",
                ".....eee...d.dd.....dddddddddd.....ddd...eee....",
                ".....eee..ddd....ddd.ddddddd..ddd....dd..eee....",
                ".....eee.d.....dd....ddddddd.....dd....d.eee....",
                ".....eeeed..ddd.....dddddddddd.....ddd.deeee....",
                "......eee.dd.....ddd.ddddddd..ddd.....ddeee.....",
                "......eee.....ddd....ddddddd.....ddd....eee.....",
                "......eeee.ddd......dddddddddd......dddeeee.....",
                ".....d.eeed......ddd.ddddddd..ddd......eee.d....",
                "....d..eeee..dddd....ddddddd.....dddd.eeee..d...",
                "...d....eeeed.......dddddddddd.......eeee....d..",
                "..a.....deeee...dddd.ddddddd..dddd..eeeedd....a.",
                ".........eeeeedd....addddddd.a....deeeee........",
                ".........deeeee.....addddddd.a....eeeeedd.......",
                ".......dd..eeeee....a........a...eeeee...dd.....",
                "............eeeeee..a........a.eeeeee...........",
                ".............eeeeeeee.......eeeeeeee............",
                "...............eeeeeeeeeeeeeeeeeee..............",
                "................eeeeeeeeeeeeeeeee...............",
                "...................eeeeeeeeeeea................."
            },
            {
                "................................................",
                "........d...............e...............d.......",
                ".........d.........eeeeeeeeeee.........d........",
                "..........d.....eeeeeeeeeeeeeeeee.....d.........",
                "...........d...eeeeeeeeeeeeeeeeeee...d..........",
                "............deeeeeeeeaaadaaaeeeeeeeed...........",
                "...........deeeeeeaaadddddddaaaeeeeeed..........",
                "..........deeeeeaaadddddddddddaaaeeeeed.........",
                ".........deeeee.aadddddddddddddaa.eeeeed........",
                "........deeeee.aaadddddddddddddaaa.eeeeed.......",
                ".......d.eeee..aadddddddddddddddaa..eeee.d......",
                "........eeee...aadddddddddddddddaa...eeee.......",
                ".......eeee....aaahhhadddddahhhaaa....eeee......",
                ".......eee....aadahhhadddddahhhadaa....eee......",
                "......eeee.....aaaaaaadddddaaaaaaa.....eeee.....",
                "......eee......aaaaaaadddddaaaaaaa......eee.....",
                "......eee......aadddddddddddddddaa......eee.....",
                ".....eeee......aaadddddddddddddaaa......eeee....",
                ".....eee........aadddddddddddddaa........eee....",
                ".....eee........aaadddddddddddaaa........eee....",
                ".....eee.........aaaagagagagaaaa.........eee....",
                ".....eee..........aaaaaaaaaaaaa..........eee....",
                ".....eee............aaaaaaaaa............eee....",
                ".....eee............aaaaaaaaa............eee....",
                "....eeee.............ddddddd.............eeee...",
                ".....eee......d.....dddddddddd....d......eee....",
                ".....eee.....d....dd.ddddddd..dd...d.....eee....",
                ".....eee.....d.ddd...ddddddd....dddd.....eee....",
                ".....eee....ddd.....dddddddddd.....dd....eee....",
                ".....eee...ad....ddd.ddddddd..ddd...dad..eee....",
                ".....eee...d...dd....ddddddd.....dd..d...eee....",
                ".....eeee.d.ddd.....dddddddddd.....dddd.eeee....",
                "......eee.dd.....ddd.ddddddd..ddd.....ddeee.....",
                "......eeed....ddd....ddddddd.....ddd...deee.....",
                "......eeee.ddd......dddddddddd......dddeeee.....",
                ".......eeed......ddd.ddddddd..ddd......eee......",
                ".......eeee..dddd....ddddddd.....dddd.eeee......",
                "......adeeeed.......dddddddddd.......eeeeda.....",
                "......d.deeee...dddd.ddddddd..dddd..eeeeddd.....",
                ".....a...eeeeedd....addddddd.a....deeeee...a....",
                ".........deeeee.....addddddd.a....eeeeedd.......",
                ".......dd..eeeee...a..........a..eeeee...dd.....",
                "............eeeeee.a..........aeeeeee...........",
                ".............eeeeeeee.......eeeeeeee............",
                "...............eeeeeeeeeeeeeeeeeee..............",
                "................eeeeeeeeeeeeeeeee...............",
                ".................a.eeeeeeeeeee..a...............",
                "................a.......e........a.............."
            },
            {
                "........d...............e...............d.......",
                ".........d.........eeeeeeeeeee.........d........",
                "..........d.....eeeeeeeeeeeeeeeee.....d.........",
                "...........d...eeeeeeeeeeeeeeeeeee...d..........",
                "............deeeeeeeeaaadaaaeeeeeeeed...........",
                "...........deeeeeeaaadddddddaaaeeeeeed..........",
                "..........deeeeeaaadddddddddddaaaeeeeed.........",
                ".........deeeee.aadddddddddddddaa.eeeeed........",
                "........deeeee.aaadddddddddddddaaa.eeeeed.......",
                ".......d.eeee..aadddddddddddddddaa..eeee.d......",
                "........eeee...aadddddddddddddddaa...eeee.......",
                ".......eeee....aaahhhadddddahhhaaa....eeee......",
                ".......eee....aadahhhadddddahhhadaa....eee......",
                "......eeee.....aaaaaaadddddaaaaaaa.....eeee.....",
                "......eee......aaaaaaadddddaaaaaaa......eee.....",
                "......eee......aadddddddddddddddaa......eee.....",
                ".....eeee......aaadddddddddddddaaa......eeee....",
                ".....eee........aadddddddddddddaa........eee....",
                ".....eee........aaadddddddddddaaa........eee....",
                ".....eee.........aaaagagagagaaaa.........eee....",
                ".....eee..........aaaaaaaaaaaaa..........eee....",
                ".....eee............aaaaaaaaa............eee....",
                ".....eee............aaaaaaaaa............eee....",
                "....eeee.............ddddddd.............eeee...",
                ".....eee......d.....dddddddddd....d......eee....",
                ".....eee......d...dd.ddddddd..dd..d......eee....",
                ".....eee.....d.ddd...ddddddd....dddd.....eee....",
                ".....eee.....dd.....dddddddddd.....dd....eee....",
                ".....eee...dad...ddd.ddddddd..ddd..dadd..eee....",
                ".....eee....d..dd....ddddddd.....dd.d....eee....",
                ".....eeee...ddd.....dddddddddd.....ddd..eeee....",
                "......eee.dad....ddd.ddddddd..ddd...daddeee.....",
                "......eee..d..ddd....ddddddd.....ddd.d..eee.....",
                "......eeeeaddd......dddddddddd......ddaeeee.....",
                ".......eeed......ddd.ddddddd..ddd.....deee......",
                ".......eeee..dddd....ddddddd.....dddd.eeee......",
                "........eeeed.......dddddddddd.......eeee.......",
                "........deeee...dddd.ddddddd..dddd..eeeedd......",
                "........aeeeeedd....addddddd.a....deeeeea.......",
                "........adeeeee....a.ddddddd..a...eeeeeda.......",
                ".......dd..eeeee..a............a.eeeee...dd.....",
                "............eeeeeea............eeeeee...........",
                ".............eeeeeeee.......eeeeeeee............",
                "...............eeeeeeeeeeeeeeeeeee..............",
                "...............aeeeeeeeeeeeeeeeee.a.............",
                "...............a...eeeeeeeeeee....a.............",
                "..............a.........e..........a............",
                ".............a......................a..........."
            }
        },
        {
            {
                "........................a.......................",
                "....................aaaaaaaaa...................",
                "...................aaaaadaaaaa..................",
                "..................aaadddddddaaa.................",
                ".................aadddddddddddaa................",
                "................aaadddddddddddaaa...............",
                "................aadddddddddddddaa...............",
                "...............aadddddddddddddddaa..............",
                "...............aadddddddddddddddaa..............",
                "...............aadddddddddddddddaa..............",
                "...............aaafffadddddafffaaa..............",
                "..............aadafffadddddafffadaa.............",
                "..............aaaaaaaadddddaaaaaaaa.............",
                ".............aaaadddddddddddddddaaaa............",
                ".............aaaadddddddddddddddaaaa............",
                "............aaaaadddddddddddddddaaaaa...........",
                "............aabbaadddddddddddddaabbaa...........",
                "............aabbaaadagagagagadaaabbaa...........",
                "...........aabbccaadaaaaaaaaadaaccbbaa..........",
                "...........aabbcccaaaaaaaaaaaaacccbbaa..........",
                "...........aacbccccaaaaadaaaaaccccbcaa..........",
                "...........acbbcccccaaaaaaaaacccccbbca..........",
                "...........cabbcccccccccacccccccccbbac..........",
                "..........caabbcccccccccccccccccccbbaac.........",
                "........cc.aacbcccccccccccccccccccbcaa.cc.......",
                ".......c..accbbcccccccccccccccccccbbcca..c......",
                "......c...caabbcccccccccccccccccccbbaac...c.....",
                ".....c...c.aabbcccccccccccccccccccbbaa.c...c....",
                "....c..cc..aacbcccccccccccccccccccbcaa..cc..c...",
                "...a..c....ccbbcccccccccccccccccccbbcc....c..a..",
                ".....c...ccaabbcccccccccccccccccccbbaacc...c....",
                "...cc...ca.aabbcccccccccccccccccccbbaa.ac...cc..",
                "..c...cc...aabbcccccccccccccccccccbbaa...cc...c.",
                ".a...c......aabcccccccccccccccccccbaa......c...a",
                "...cc.......aabcccccccccccccccccccbaa.......cc..",
                ".cc.........aaacccccccccccccccccccaaa.........cc",
                "ca...........aacccccccccccccccccccaa...........a",
                ".............aacccccccccccccccccccaa............",
                "..............acacccacccacccacccaca.............",
                "...............cacccacccacccacccac..............",
                "...............aaabbabbbabbbabbaaa..............",
                "...............aaaaabbbabbbabbaaa...............",
                "...............a.aaaabbabbbaaaaa................",
                "...............a..aaaaaabaaaaaaa................",
                "...............a...aaaaaaaaaa..a................",
                "..............a...a...a.a.a...a.................",
                "..............a...a...a...a...a.................",
                "..............a...a...a...a...a................."
            },
            {
                "................................................",
                "................................................",
                "........................a.......................",
                "....................aaaaaaaaa...................",
                "...................aaaaadaaaaa..................",
                "..................aaadddddddaaa.................",
                ".................aadddddddddddaa................",
                "................aaadddddddddddaaa...............",
                "................aadddddddddddddaa...............",
                "...............aadddddddddddddddaa..............",
                "...............aadddddddddddddddaa..............",
                "...............aadddddddddddddddaa..............",
                "...............aaafffadddddafffaaa..............",
                "..............aadafffadddddafffadaa.............",
                "..............aaaaaaaadddddaaaaaaaa.............",
                ".............aaaadddddddddddddddaaaa............",
                ".............aaaadddddddddddddddaaaa............",
                "............aaaaadddddddddddddddaaaaa...........",
                "............aabbaadddddddddddddaabbaa...........",
                "............aabbaaadagagagagadaaabbaa...........",
                "...........aabbccaadaaaaaaaaadaaccbbaa..........",
                "...........aabbcccaaaaaaaaaaaaacccbbaa..........",
                "...........accbccccaaaaadaaaaaccccbcca..........",
                "..........ccabbcccccaaaaaaaaacccccbbacc.........",
                "........ccaaabbcccccccccacccccccccbbaaacc.......",
                "......cca..aabbcccccccccccccccccccbbaa..acc.....",
                "....cca....accbcccccccccccccccccccbcca....acc...",
                "..cca.....ccbbbcccccccccccccccccccbbbcc.....acc.",
                ".ca.....cc.aabbcccccccccccccccccccbbaa.cc.....ac",
                "a....ccc...aabbcccccccccccccccccccbbaa...ccc....",
                "...cca.....accbcccccccccccccccccccbcca.....acc..",
                ".cca.....cccabbcccccccccccccccccccbbaccc.....acc",
                "ca.....cca.aabbcccccccccccccccccccbbaa.acc.....a",
                "....ccc....aabbcccccccccccccccccccbbaa....ccc...",
                ".ccca......aabbcccccccccccccccccccbbaa......accc",
                "caa.........aabcccccccccccccccccccbaa.........aa",
                "............aabcccccccccccccccccccbaa...........",
                "............aaacccccccccccccccccccaaa...........",
                ".............aacccccccccccccccccccaa............",
                ".............aacccccccccccccccccccaa............",
                "..............acacccacccacccacccaca.............",
                "...............cacccacccacccacccac..............",
                "...............aaabbabbbabbbabbaaa..............",
                "................aaababbbabbbabaaa...............",
                ".................aaaaabbbabbaaaa.a..............",
                ".................aaaaaaabaaaaaa..a..............",
                ".................a..aaaaaaaaaa...a..............",
                ".................a...a..aa...a...a.............."
            },
            {
                "........................a.......................",
                "....................aaaaaaaaa...................",
                "...................aaaaadaaaaa..................",
                "..................aaadddddddaaa.................",
                ".................aadddddddddddaa................",
                "................aaadddddddddddaaa...............",
                "................aadddddddddddddaa...............",
                "...............aadddddddddddddddaa..............",
                "...............aadddddddddddddddaa..............",
                "...............aadddddddddddddddaa..............",
                "...............aaafffadddddafffaaa..............",
                "..............aadafffadddddafffadaa.............",
                "..............aaaaaaaadddddaaaaaaaa.............",
                ".............aaaadddddddddddddddaaaa............",
                ".............aaaadddddddddddddddaaaa............",
                "............aaaaadddddddddddddddaaaaa...........",
                "............aabbaadddddddddddddaabbaa...........",
                "............aabbaaadagagagagadaaabbaa...........",
                "...........aabbccaadaaaaaaaaadaaccbbaa..........",
                "...........aabbcccaaaaaaaaaaaaacccbbaa..........",
                "...........aacbccccaaaaadaaaaaccccbcaa..........",
                "...........acbbcccccaaaaaaaaacccccbbca..........",
                "...........cabbcccccccccacccccccccbbac..........",
                "..........caabbcccccccccccccccccccbbaac.........",
                "........cc.aacbcccccccccccccccccccbcaa.cc.......",
                ".......c..accbbcccccccccccccccccccbbcca..c......",
                "......c...caabbcccccccccccccccccccbbaac...c.....",
                ".....c...c.aabbcccccccccccccccccccbbaa.c...c....",
                "....c..cc..aacbcccccccccccccccccccbcaa..cc..c...",
                "...a..c....ccbbcccccccccccccccccccbbcc....c..a..",
                ".....c...ccaabbcccccccccccccccccccbbaacc...c....",
                "...cc...ca.aabbcccccccccccccccccccbbaa.ac...cc..",
                "..c...cc...aabbcccccccccccccccccccbbaa...cc...c.",
                ".a...c......aabcccccccccccccccccccbaa......c...a",
                "...cc.......aabcccccccccccccccccccbaa.......cc..",
                ".cc.........aaacccccccccccccccccccaaa.........cc",
                "ca...........aacccccccccccccccccccaa...........a",
                ".............aacccccccccccccccccccaa............",
                "..............acacccacccacccacccaca.............",
                "...............cacccacccacccacccac..............",
                "...............aaabbabbbabbbabbaaa..............",
                "...............aaaaabbbabbbabbaaa...............",
                "...............a.aaaabbabbbaaaaa................",
                "...............a..aaaaaabaaaaaaa................",
                "...............a...aaaaaaaaaa..a................",
                "..............a...a...a.a.a...a.................",
                "..............a...a...a...a...a.................",
                "..............a...a...a...a...a................."
            },
            {
                "...................aaaaadaaaaa..................",
                "..................aaadddddddaaa.................",
                ".................aadddddddddddaa................",
                "................aaadddddddddddaaa...............",
                "................aadddddddddddddaa...............",
                "...............aadddddddddddddddaa..............",
                "...............aadddddddddddddddaa..............",
                "...............aadddddddddddddddaa..............",
                "...............aaafffadddddafffaaa..............",
                "..............aadafffadddddafffadaa.............",
                "..............aaaaaaaadddddaaaaaaaa.............",
                ".............aaaadddddddddddddddaaaa............",
                ".............aaaadddddddddddddddaaaa............",
                "............aaaaadddddddddddddddaaaaa...........",
                "............aabbaadddddddddddddaabbaa...........",
                "............aabbaaadagagagagadaaabbaa...........",
                "...........aabbccaadaaaaaaaaadaaccbbaa..........",
                "...........aabbcccaaaaaaaaaaaaacccbbaa..........",
                "...........aacbccccaaaaadaaaaaccccbcaa..........",
                "...........acbbcccccaaaaaaaaacccccbbca..........",
                "...........acbbcccccccccacccccccccbbca..........",
                "...........cabbcccccccccccccccccccbbac..........",
                "..........acacbcccccccccccccccccccbcaca.........",
                "..........cacbbcccccccccccccccccccbbcac.........",
                ".........c.cabbcccccccccccccccccccbbac.c........",
                ".........c.cabbcccccccccccccccccccbbac.c........",
                "........c.caacbcccccccccccccccccccbcaac.c.......",
                ".......acc.acbbcccccccccccccccccccbbca.cca......",
                ".......cc..cabbcccccccccccccccccccbbac..cc......",
                "......ac..caabbcccccccccccccccccccbbaac..ca.....",
                "......ac.c.aabbcccccccccccccccccccbbaa.c.ca.....",
                "......c.c...aabcccccccccccccccccccbaa...c.c.....",
                ".....c.c....aabcccccccccccccccccccbaa....c.c....",
                "....a.c.....aaacccccccccccccccccccaaa.....c.a...",
                ".....c.......aacccccccccccccccccccaa.......c....",
                "....c........aacccccccccccccccccccaa........c...",
                "...c..........acacccacccacccacccaca..........c..",
                "..a............cacccacccacccacccac............a.",
                "...............aaababbbabbbabbbaaa..............",
                "...............aaaaabbbabbbabbaaa...............",
                "..............a..aaaababbbabaaaa................",
                "..............a...aaaaaabaaaaaa.................",
                ".............a...a..aaaaaaaaaa..................",
                ".............a...a...a..aa...a..................",
                "............a...a...a...a...a...................",
                "............a...a...a...a...a...................",
                "...........a...a...a...a...a....................",
                "...........a...a...a...a...a...................."
            },
            {
                "........................a.......................",
                "....................aaaaaaaaa...................",
                "...................aaaaaeaaaaa..................",
                "..................aeeeeeeeeeeea.................",
                ".................eeeeeeeeeeeeeee................",
                "...............eeeeeeeeeeeeeeeeeee..............",
                "..............eeeeeedddddddddeeeeee.............",
                "............eeeeeedddddddddddddeeeeee...........",
                "...........eeeeeadddddddddddddddaeeeee..........",
                "...........eeeeaadddddddddddddddaaeeee..........",
                "..........eeee.aaahhhadddddahhhaaa.eeee.........",
                ".........eeee.aadahhhadddddahhhadaa.eeee........",
                ".........eee..aaaaaaaadddddaaaaaaaa..eee........",
                "........eee..aaaadddddddddddddddaaaa..eee.......",
                "........eee..aaaadddddddddddddddaaaa..eee.......",
                ".......eee..aaaaadddddddddddddddaaaaa..eee......",
                ".......eee..aabbaadddddddddddddaabbaa..eee......",
                "......eeee..aabbaaadagagagagadaaabbaa..eeee.....",
                "......eee..aabbccaadaaaaaaaaadaaccbbaa..eee.....",
                "......eee..aabbcccaaaaaaaaaaaaacccbbaa..eee.....",
                "......eee..aacbccccaaaaadaaaaaccccbcaa..eee.....",
                "......eee..acbbcccccaaaaaaaaacccccbbca..eee.....",
                "......ee...cabbcccccccccacccccccccbbac...ee.....",
                "......ee..caabbcccccccccccccccccccbbaac..ee.....",
                ".....eeecc.aacbcccccccccccccccccccbcaa.cceee....",
                "......ee..accbbcccccccccccccccccccbbcca..ee.....",
                "......ee..caabbcccccccccccccccccccbbaac..ee.....",
                ".....ceeec.aabbcccccccccccccccccccbbaa.ceeec....",
                "....c.eee..aacbcccccccccccccccccccbcaa..eee.c...",
                "...a..eee..ccbbcccccccccccccccccccbbcc..eee..a..",
                ".....ceeeccaabbcccccccccccccccccccbbaacceeec....",
                "...cc.eeee.aabbcccccccccccccccccccbbaa.eeee.cc..",
                "..c...ceee.aabbcccccccccccccccccccbbaa.eeec...c.",
                ".a...c.eee..aabcccccccccccccccccccbaa..eee.c...a",
                "...cc...eee.aabcccccccccccccccccccbaa.eee...cc..",
                ".cc.....eee.aaacccccccccccccccccccaaa.eee.....cc",
                "ca.......eee.aacccccccccccccccccccaa.eee.......a",
                ".........eeeeaacccccccccccccccccccaaeeee........",
                "..........eeeeacacccacccacccacccacaeeee.........",
                "...........eeeecacccacccacccacccaceeee..........",
                "...........eeeeeaabbabbbabbbabbaaeeeee..........",
                "............eeeeeeaabbbabbbabbaeeeeee...........",
                "..............eeeeeeabbabbbaaeeeeee.............",
                "...............eeeeeeeeeeeeeeeeeee..............",
                "...............a.eeeeeeeeeeeeeee................",
                "..............a...aeeeeeeeeeeea.................",
                "..............a...a...a.e.a...a.................",
                "..............a...a...a...a...a................."
            },
            {
                "................................................",
                "................................................",
                "........................a.......................",
                "....................aaaaaaaaa...................",
                "...................aaaaaeaaaaa..................",
                "..................aeeeeeeeeeeea.................",
                ".................eeeeeeeeeeeeeee................",
                "...............eeeeeeeeeeeeeeeeeee..............",
                "..............eeeeeedddddddddeeeeee.............",
                "............eeeeeedddddddddddddeeeeee...........",
                "...........eeeeeadddddddddddddddaeeeee..........",
                "...........eeeeaadddddddddddddddaaeeee..........",
                "..........eeee.aaahhhadddddahhhaaa.eeee.........",
                ".........eeee.aadahhhadddddahhhadaa.eeee........",
                ".........eee..aaaaaaaadddddaaaaaaaa..eee........",
                "........eee..aaaadddddddddddddddaaaa..eee.......",
                "........eee..aaaadddddddddddddddaaaa..eee.......",
                ".......eee..aaaaadddddddddddddddaaaaa..eee......",
                ".......eee..aabbaadddddddddddddaabbaa..eee......",
                "......eeee..aabbaaadagagagagadaaabbaa..eeee.....",
                "......eee..aabbccaadaaaaaaaaadaaccbbaa..eee.....",
                "......eee..aabbcccaaaaaaaaaaaaacccbbaa..eee.....",
                "......eee..accbccccaaaaadaaaaaccccbcca..eee.....",
                "......eee.ccabbcccccaaaaaaaaacccccbbacc.eee.....",
                "......eeccaaabbcccccccccacccccccccbbaaaccee.....",
                "......eea..aabbcccccccccccccccccccbbaa..aee.....",
                "....ceee...accbcccccccccccccccccccbcca...eeec...",
                "..cca.ee..ccbbbcccccccccccccccccccbbbcc..ee.acc.",
                ".ca...eecc.aabbcccccccccccccccccccbbaa.ccee...ac",
                "a....ceee..aabbcccccccccccccccccccbbaa..eeec....",
                "...ccaeee..accbcccccccccccccccccccbcca..eeeacc..",
                ".cca..eeecccabbcccccccccccccccccccbbaccceee..acc",
                "ca....eeea.aabbcccccccccccccccccccbbaa.aeee....a",
                "....cceeee.aabbcccccccccccccccccccbbaa.eeeecc...",
                ".ccca..eee.aabbcccccccccccccccccccbbaa.eee..accc",
                "caa....eee..aabcccccccccccccccccccbaa..eee....aa",
                "........eee.aabcccccccccccccccccccbaa.eee.......",
                "........eee.aaacccccccccccccccccccaaa.eee.......",
                ".........eee.aacccccccccccccccccccaa.eee........",
                ".........eeeeaacccccccccccccccccccaaeeee........",
                "..........eeeeacacccacccacccacccacaeeee.........",
                "...........eeeecacccacccacccacccaceeee..........",
                "...........eeeeeaabbabbbabbbabbaaeeeee..........",
                "............eeeeeeababbbabbbabaeeeeee...........",
                "..............eeeeeeaabbbabbaeeeeee.............",
                "...............eeeeeeeeeeeeeeeeeee..............",
                ".................eeeeeeeeeeeeeee.a..............",
                ".................a.eeeeeeeeeee...a.............."
            },
            {
                "........................a.......................",
                "....................aaaaaaaaa...................",
                "...................aaaaaeaaaaa..................",
                "..................aeeeeeeeeeeea.................",
                ".................eeeeeeeeeeeeeee................",
                "...............eeeeeeeeeeeeeeeeeee..............",
                "..............eeeeeedddddddddeeeeee.............",
                "............eeeeeedddddddddddddeeeeee...........",
                "...........eeeeeadddddddddddddddaeeeee..........",
                "...........eeeeaadddddddddddddddaaeeee..........",
                "..........eeee.aaahhhadddddahhhaaa.eeee.........",
                ".........eeee.aadahhhadddddahhhadaa.eeee........",
                ".........eee..aaaaaaaadddddaaaaaaaa..eee........",
                "........eee..aaaadddddddddddddddaaaa..eee.......",
                "........eee..aaaadddddddddddddddaaaa..eee.......",
                ".......eee..aaaaadddddddddddddddaaaaa..eee......",
                ".......eee..aabbaadddddddddddddaabbaa..eee......",
                "......eeee..aabbaaadagagagagadaaabbaa..eeee.....",
                "......eee..aabbccaadaaaaaaaaadaaccbbaa..eee.....",
                "......eee..aabbcccaaaaaaaaaaaaacccbbaa..eee.....",
                "......eee..aacbccccaaaaadaaaaaccccbcaa..eee.....",
                "......eee..acbbcccccaaaaaaaaacccccbbca..eee.....",
                "......ee...cabbcccccccccacccccccccbbac...ee.....",
                "......ee..caabbcccccccccccccccccccbbaac..ee.....",
                ".....eeecc.aacbcccccccccccccccccccbcaa.cceee....",
                "......ee..accbbcccccccccccccccccccbbcca..ee.....",
                "......ee..caabbcccccccccccccccccccbbaac..ee.....",
                ".....ceeec.aabbcccccccccccccccccccbbaa.ceeec....",
                "....c.eee..aacbcccccccccccccccccccbcaa..eee.c...",
                "...a..eee..ccbbcccccccccccccccccccbbcc..eee..a..",
                ".....ceeeccaabbcccccccccccccccccccbbaacceeec....",
                "...cc.eeee.aabbcccccccccccccccccccbbaa.eeee.cc..",
                "..c...ceee.aabbcccccccccccccccccccbbaa.eeec...c.",
                ".a...c.eee..aabcccccccccccccccccccbaa..eee.c...a",
                "...cc...eee.aabcccccccccccccccccccbaa.eee...cc..",
                ".cc.....eee.aaacccccccccccccccccccaaa.eee.....cc",
                "ca.......eee.aacccccccccccccccccccaa.eee.......a",
                ".........eeeeaacccccccccccccccccccaaeeee........",
                "..........eeeeacacccacccacccacccacaeeee.........",
                "...........eeeecacccacccacccacccaceeee..........",
                "...........eeeeeaabbabbbabbbabbaaeeeee..........",
                "............eeeeeeaabbbabbbabbaeeeeee...........",
                "..............eeeeeeabbabbbaaeeeeee.............",
                "...............eeeeeeeeeeeeeeeeeee..............",
                "...............a.eeeeeeeeeeeeeee................",
                "..............a...aeeeeeeeeeeea.................",
                "..............a...a...a.e.a...a.................",
                "..............a...a...a...a...a................."
            },
            {
                "...................aaaaaeaaaaa..................",
                "..................aeeeeeeeeeeea.................",
                ".................eeeeeeeeeeeeeee................",
                "...............eeeeeeeeeeeeeeeeeee..............",
                "..............eeeeeedddddddddeeeeee.............",
                "............eeeeeedddddddddddddeeeeee...........",
                "...........eeeeeadddddddddddddddaeeeee..........",
                "...........eeeeaadddddddddddddddaaeeee..........",
                "..........eeee.aaahhhadddddahhhaaa.eeee.........",
                ".........eeee.aadahhhadddddahhhadaa.eeee........",
                ".........eee..aaaaaaaadddddaaaaaaaa..eee........",
                "........eee..aaaadddddddddddddddaaaa..eee.......",
                "........eee..aaaadddddddddddddddaaaa..eee.......",
                ".......eee..aaaaadddddddddddddddaaaaa..eee......",
                ".......eee..aabbaadddddddddddddaabbaa..eee......",
                "......eeee..aabbaaadagagagagadaaabbaa..eeee.....",
                "......eee..aabbccaadaaaaaaaaadaaccbbaa..eee.....",
                "......eee..aabbcccaaaaaaaaaaaaacccbbaa..eee.....",
                "......eee..aacbccccaaaaadaaaaaccccbcaa..eee.....",
                "......eee..acbbcccccaaaaaaaaacccccbbca..eee.....",
                "......ee...acbbcccccccccacccccccccbbca...ee.....",
                "......ee...cabbcccccccccccccccccccbbac...ee.....",
                ".....eee..acacbcccccccccccccccccccbcaca..eee....",
                "......ee..cacbbcccccccccccccccccccbbcac..ee.....",
                "......ee.c.cabbcccccccccccccccccccbbac.c.ee.....",
                "......eeec.cabbcccccccccccccccccccbbac.ceee.....",
                "......eee.caacbcccccccccccccccccccbcaac.eee.....",
                "......eeec.acbbcccccccccccccccccccbbca.ceee.....",
                "......eee..cabbcccccccccccccccccccbbac..eee.....",
                "......eeeecaabbcccccccccccccccccccbbaaceeee.....",
                "......aeee.aabbcccccccccccccccccccbbaa.eeea.....",
                "......ceee..aabcccccccccccccccccccbaa..eeec.....",
                ".....c.ceee.aabcccccccccccccccccccbaa.eeec.c....",
                "....a.c.eee.aaacccccccccccccccccccaaa.eee.c.a...",
                ".....c...eee.aacccccccccccccccccccaa.eee...c....",
                "....c....eeeeaacccccccccccccccccccaaeeee....c...",
                "...c......eeeeacacccacccacccacccacaeeee......c..",
                "..a........eeeecacccacccacccacccaceeee........a.",
                "...........eeeeeaababbbabbbabbbaaeeeee..........",
                "............eeeeeeaabbbabbbabbaeeeeee...........",
                "..............eeeeeeababbbabaeeeeee.............",
                "..............aeeeeeeeeeeeeeeeeeee..............",
                ".............a...eeeeeeeeeeeeeee................",
                ".............a...a.eeeeeeeeeee..................",
                "............a...a...a...e...a...................",
                "............a...a...a...a...a...................",
                "...........a...a...a...a...a....................",
                "...........a...a...a...a...a...................."
            }
        },
        {
            {
                "........................i.......................",
                "...........i............i............i..........",
                "............i...........i...........i...........",
                "............i...........i...........i...........",
                ".............i..........a..........i............",
                ".............i......aaaaaaaaa......i............",
                "..............i...aaaaaacaaaaaa...i.............",
                "..............i..aaacccccccccaaa..i.............",
                "...............iaaacccccccccccaaai..............",
                "...............aaacccccccccccccaaa..............",
                "...............aacccccccccccccccaa..............",
                "..............aacccccccccccccccccaa.............",
                "..............aacccccccccccccccccaa.............",
                "..............aaciffficcccciffficaa.............",
                "..............aaciffficcccciffficaa.............",
                ".............aacciiiiiccccciiiiiccaa............",
                "..............aacccccccccccccccccaa.............",
                "..............aacccccccccccccccccaa.............",
                "..............aaccccccccaccccccccaa.............",
                "..............aacccaaaaaaaaaaacccaa.............",
                "...............aaaaaaaaabaaaaaaaaa..............",
                "...............aaaaabbbbbbbbbaaaaa..............",
                "...............aaabbbbbbbbbbbbbaaa..............",
                "..............aaabbbbbbbbbbbbbbbaaa.............",
                ".............aaabbbbbbbbbbbbbbbbbaaa............",
                "..........i.aaabbbbibbbbbbbbibbbbbaaai..........",
                ".........i..aabbbbibbbbbbbbibbbbbbbai...........",
                ".........i.aaabbbbibbbbbbbbibbbbbbbaia..........",
                "........i..aabbbbibbbbbbbbibbbbbbbbiaa..........",
                "........i..aabbbbibbbbbbbbibbbbbbbbiaa..........",
                ".......i...aabbbibbbbbbbbibbbbbbbbibaa..........",
                ".......i...aabbbibbbbbbbbibbbbbbbbibaa..........",
                "......i...aabbbibbbbbbbbibbbbbbbbibbbaa.........",
                "......i....aabbibbbbbbbbibbbbbbbbibbaa..........",
                ".....i.....aabibbbbbbbbibbbbbbbbibbbaa..........",
                "...........aacbbbbbcbbbbbcbbbbbcbbbbac..........",
                "...........aacbbbbbcbbbbbcbbbbbcbbbbac..........",
                "...........acabbbbbcbbbbbbcbbbcbbbbaac..........",
                "............cabbbbbcbbbbbbcbbbcbbbbaac..........",
                "............caabbbbcbbbbbbicbbcbbbaaac..........",
                "...........icaaabbbcbbbbbbbcbicbbaaa.c..........",
                "...........c..aaabbicbbbbbbiccbbaaa..ic.........",
                "...........c...aaabicbbbbbbiccbaaa...ic.........",
                "..........ic....aaaicbbbbbbbicaaa....ic.........",
                "..........ic.....aaicaaabaaaicaa.....ic.........",
                "..........c........icaaaaaaacac......ic.........",
                ".........ic........ic...a..icic......ic.........",
                ".........i.........i.......i.i.......i.........."
            },
            {
                "................................................",
                "................................................",
                "........................i.......................",
                "...........i............i............i..........",
                "............i...........i...........i...........",
                "............i...........i...........i...........",
                ".............i..........a..........i............",
                ".............i......aaaaaaaaa......i............",
                "..............i...aaaaaacaaaaaa...i.............",
                "..............i..aaacccccccccaaa..i.............",
                "...............iaaacccccccccccaaai..............",
                "...............aaacccccccccccccaaa..............",
                "...............aacccccccccccccccaa..............",
                "..............aacccccccccccccccccaa.............",
                "..............aacccccccccccccccccaa.............",
                "..............aaciffficcccciffficaa.............",
                "..............aaciffficcccciffficaa.............",
                ".............aacciiiiiccccciiiiiccaa............",
                "..............aacccccccccccccccccaa.............",
                "..............aacccccccccccccccccaa.............",
                "..............aaccccccccaccccccccaa.............",
                "..............aacccaaaaaaaaaaacccaa.............",
                "...............aaaaaaaaabaaaaaaaaa..............",
                "...............aaaaabbbbbbbbbaaaaa..............",
                "...............aaabbbbbbbbbbbbbaaa..............",
                "..............aaabbbbbbbbbbbbbbbaaa.............",
                ".............aaabbbbbbbbbbbbbbbbbaaa............",
                "..........i.aaabbbbibbbbbbbbibbbbbaaai..........",
                "..........i.aabbbbbibbbbbbbbibbbbbbaai..........",
                ".........i.aaabbbbibbbbbbbbibbbbbbbaia..........",
                ".........i.aabbbbbibbbbbbbbibbbbbbbbia..........",
                "........i..aabbbbibbbbbbbbibbbbbbbbiaa..........",
                "........i..aabbbbibbbbbbbbibbbbbbbbiaa..........",
                ".......i...aabbbibbbbbbbbibbbbbbbbibaa..........",
                ".......i..aabbbbibbbbbbbbibbbbbbbbibbaa.........",
                "......i....aabbibbbbbbbbibbbbbbbbibbaa..........",
                "......i....aabbibbbbbbbbibbbbbbbbibbaa..........",
                ".....i.....aacibbbbcbbbibcbbbbbcibbbac..........",
                ".....i.....aacibbbbcbbbibicbbbbcibbbac..........",
                "...........acabbbbbcbbbbbbcbbbcbbbbaac..........",
                "............cabbbbbcbbbbbbicbbcbbbbaac..........",
                "...........icaabbbbcbbbbbbbcbicbbbaaac..........",
                "...........c.aaabbbicbbbbbbiccbbbaaa.ic.........",
                "...........c..aaabbicbbbbbbiccbbaaa..ic.........",
                "..........ic...aaabicbbbbbbbicbaaa...ic.........",
                "..........c.....aaaicbbbbbbbccaaa....ic.........",
                ".........ic......aaicaaabaaicica.....ic.........",
                ".........i.........iaaaaaaaiai.......i.........."
            },
            {
                "........................i.......................",
                "...........i............i............i..........",
                "............i...........i...........i...........",
                "............i...........i...........i...........",
                ".............i..........a..........i............",
                ".............i......aaaaaaaaa......i............",
                "..............i...aaaaaacaaaaaa...i.............",
                "..............i..aaacccccccccaaa..i.............",
                "...............iaaacccccccccccaaai..............",
                "...............aaacccccccccccccaaa..............",
                "...............aacccccccccccccccaa..............",
                "..............aacccccccccccccccccaa.............",
                "..............aacccccccccccccccccaa.............",
                "..............aaciffficcccciffficaa.............",
                "..............aaciffficcccciffficaa.............",
                ".............aacciiiiiccccciiiiiccaa............",
                "..............aacccccccccccccccccaa.............",
                "..............aacccccccccccccccccaa.............",
                "..............aaccccccccaccccccccaa.............",
                "..............aacccaaaaaaaaaaacccaa.............",
                "...............aaaaaaaaabaaaaaaaaa..............",
                "...............aaaaabbbbbbbbbaaaaa..............",
                "...............aaabbbbbbbbbbbbbaaa..............",
                "..............aaabbbbbbbbbbbbbbbaaa.............",
                ".............aaabbbbbbbbbbbbbbbbbaaa............",
                "..........i.aaabbbbibbbbbbbbibbbbbaaai..........",
                ".........i..aabbbbibbbbbbbbibbbbbbbai...........",
                ".........i.aaabbbbibbbbbbbbibbbbbbbaia..........",
                "........i..aabbbbibbbbbbbbibbbbbbbbiaa..........",
                "........i..aabbbbibbbbbbbbibbbbbbbbiaa..........",
                ".......i...aabbbibbbbbbbbibbbbbbbbibaa..........",
                ".......i...aabbbibbbbbbbbibbbbbbbbibaa..........",
                "......i...aabbbibbbbbbbbibbbbbbbbibbbaa.........",
                "......i....aabbibbbbbbbbibbbbbbbbibbaa..........",
                ".....i.....aabibbbbbbbbibbbbbbbbibbbaa..........",
                "...........aacbbbbbcbbbbbcbbbbbcbbbbac..........",
                "...........aacbbbbbcbbbbbcbbbbbcbbbbac..........",
                "...........acabbbbbcbbbbbbcbbbcbbbbaac..........",
                "............cabbbbbcbbbbbbcbbbcbbbbaac..........",
                "............caabbbbcbbbbbbicbbcbbbaaac..........",
                "...........icaaabbbcbbbbbbbcbicbbaaa.c..........",
                "...........c..aaabbicbbbbbbiccbbaaa..ic.........",
                "...........c...aaabicbbbbbbiccbaaa...ic.........",
                "..........ic....aaaicbbbbbbbicaaa....ic.........",
                "..........ic.....aaicaaabaaaicaa.....ic.........",
                "..........c........icaaaaaaacac......ic.........",
                ".........ic........ic...a..icic......ic.........",
                ".........i.........i.......i.i.......i.........."
            },
            {
                "............i...........i...........i...........",
                "............i...........i...........i...........",
                ".............i..........a..........i............",
                ".............i......aaaaaaaaa......i............",
                "..............i...aaaaaacaaaaaa...i.............",
                "..............i..aaacccccccccaaa..i.............",
                "...............iaaacccccccccccaaai..............",
                "...............aaacccccccccccccaaa..............",
                "...............aacccccccccccccccaa..............",
                "..............aacccccccccccccccccaa.............",
                "..............aacccccccccccccccccaa.............",
                "..............aaciffficcccciffficaa.............",
                "..............aaciffficcccciffficaa.............",
                ".............aacciiiiiccccciiiiiccaa............",
                "..............aacccccccccccccccccaa.............",
                "..............aacccccccccccccccccaa.............",
                "..............aaccccccccaccccccccaa.............",
                "..............aacccaaaaaaaaaaacccaa.............",
                "...............aaaaaaaaabaaaaaaaaa..............",
                "...............aaaaabbbbbbbbbaaaaa..............",
                "...............aaabbbbbbbbbbbbbaaa..............",
                "..............aaabbbbbbbbbbbbbbbaaa.............",
                ".............aaabbbbbbbbbbbbbbbbbaaa............",
                "..........i.aaabbbbibbbbbbbbibbbbbaaai..........",
                ".........i..aabbbbibbbbbbbbibbbbbbbai...........",
                ".........i.aaabbbbibbbbbbbbibbbbbbbaia..........",
                "........i..aabbbbibbbbbbbbibbbbbbbbiaa..........",
                ".......i...aabbbibbbbbbbbibbbbbbbbibaa..........",
                "......i....aabbibbbbbbbbibbbbbbbbibbaa..........",
                "......i....aabbibbbbbbbbibbbbbbbbibbaa..........",
                ".....i....aabbibbbbbbbbibbbbbbbbibbbbaa.........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbaa..........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbaa..........",
                "...........aacbbbbbcbbbbbcbbbbbcbbbbac..........",
                "...........aacbbbbbcbbbbbcbbbbbcbbbbac..........",
                "...........aicbbbbbcbbbbbbcbbbicbbbaac..........",
                "............cabbbbbcbbbbbbcbbbcbbbbaac..........",
                "............caabbbbcbbbbbbicbbcbbbaaac..........",
                "............caaabbbcbbbbbbicbbcbbaaa.c..........",
                "...........ic.aaabbcbbbbbbbcbicbaaa..c..........",
                "...........c...aaabicbbbbbbiccbaaa...ic.........",
                "...........c....aaaicbbbbbbiccaaa....ic.........",
                "..........ic.....aaicaaabaaaicaa.....ic.........",
                "..........ic.......icaaaaaaaic.......ic.........",
                "..........c........ic...a...cc.......ic.........",
                "..........c........ic.......c.c......ic.........",
                ".........ic........ic......icic......ic.........",
                ".........i.........i.......i.i.......i.........."
            },
            {
                "........................i.......................",
                "...........i............i............i..........",
                "............i...........e...........i...........",
                "............i......eeeeeeeeeee......i...........",
                ".............i..eeeeeeeeeeeeeeeee..i............",
                ".............i.eeeeeeeeeeeeeeeeeee.i............",
                ".............eeeeeeeeaaacaaaeeeeeeee............",
                "............eeeeeeaacccccccccaaeeeeee...........",
                "...........eeeeeaaacccccccccccaaaeeeee..........",
                "..........eeeeeaaacccccccccccccaaaeeeee.........",
                ".........eeeee.aacccccccccccccccaa.eeeee........",
                ".........eeee.aacccccccccccccccccaa.eeee........",
                "........eeee..aacccccccccccccccccaa..eeee.......",
                ".......eeee...aaciffficcccciffficaa...eeee......",
                ".......eee....aaciffficcccciffficaa....eee......",
                "......eeee...aacciiiiiccccciiiiiccaa...eeee.....",
                "......eee.....aacccccccccccccccccaa.....eee.....",
                "......eee.....aacccccccccccccccccaa.....eee.....",
                ".....eeee.....aaccccccccaccccccccaa.....eeee....",
                ".....eee......aacccaaaaaaaaaaacccaa......eee....",
                ".....eee.......aaaaaaaaabaaaaaaaaa.......eee....",
                ".....eee.......aaaaabbbbbbbbbaaaaa.......eee....",
                ".....eee.......aaabbbbbbbbbbbbbaaa.......eee....",
                ".....eee......aaabbbbbbbbbbbbbbbaaa......eee....",
                ".....eee.....aaabbbbbbbbbbbbbbbbbaaa.....eee....",
                "....eeee..i.aaabbbbibbbbbbbbibbbbbaaai...eeee...",
                ".....eee.i..aabbbbibbbbbbbbibbbbbbbai....eee....",
                ".....eee.i.aaabbbbibbbbbbbbibbbbbbbaia...eee....",
                ".....eeei..aabbbbibbbbbbbbibbbbbbbbiaa...eee....",
                ".....eeei..aabbbbibbbbbbbbibbbbbbbbiaa...eee....",
                ".....eee...aabbbibbbbbbbbibbbbbbbbibaa...eee....",
                ".....eee...aabbbibbbbbbbbibbbbbbbbibaa...eee....",
                ".....eeee.aabbbibbbbbbbbibbbbbbbbibbbaa.eeee....",
                "......eee..aabbibbbbbbbbibbbbbbbbibbaa..eee.....",
                ".....ieee..aabibbbbbbbbibbbbbbbbibbbaa..eee.....",
                "......eeee.aacbbbbbcbbbbbcbbbbbcbbbbac.eeee.....",
                ".......eee.aacbbbbbcbbbbbcbbbbbcbbbbac.eee......",
                ".......eeeeacabbbbbcbbbbbbcbbbcbbbbaaceeee......",
                "........eeeecabbbbbcbbbbbbcbbbcbbbbaaeeee.......",
                ".........eeeeaabbbbcbbbbbbicbbcbbbaaeeee........",
                ".........eeeeeaabbbcbbbbbbbcbicbbaaeeeee........",
                "..........eeeeeaabbicbbbbbbiccbbaaeeeee.........",
                "...........eeeeeaabicbbbbbbiccbaaeeeeec.........",
                "..........iceeeeeeaicbbbbbbbicaeeeeeeic.........",
                "..........ic.eeeeeeeeaaabaaaeeeeeeee.ic.........",
                "..........c....eeeeeeeeeeeeeeeeeee...ic.........",
                ".........ic.....eeeeeeeeeeeeeeeee....ic.........",
                ".........i.........eeeeeeeeeee.......i.........."
            },
            {
                "................................................",
                "................................................",
                "........................i.......................",
                "...........i............i............i..........",
                "............i...........e...........i...........",
                "............i......eeeeeeeeeee......i...........",
                ".............i..eeeeeeeeeeeeeeeee..i............",
                ".............i.eeeeeeeeeeeeeeeeeee.i............",
                ".............eeeeeeeeaaacaaaeeeeeeee............",
                "............eeeeeeaacccccccccaaeeeeee...........",
                "...........eeeeeaaacccccccccccaaaeeeee..........",
                "..........eeeeeaaacccccccccccccaaaeeeee.........",
                ".........eeeee.aacccccccccccccccaa.eeeee........",
                ".........eeee.aacccccccccccccccccaa.eeee........",
                "........eeee..aacccccccccccccccccaa..eeee.......",
                ".......eeee...aaciffficcccciffficaa...eeee......",
                ".......eee....aaciffficcccciffficaa....eee......",
                "......eeee...aacciiiiiccccciiiiiccaa...eeee.....",
                "......eee.....aacccccccccccccccccaa.....eee.....",
                "......eee.....aacccccccccccccccccaa.....eee.....",
                ".....eeee.....aaccccccccaccccccccaa.....eeee....",
                ".....eee......aacccaaaaaaaaaaacccaa......eee....",
                ".....eee.......aaaaaaaaabaaaaaaaaa.......eee....",
                ".....eee.......aaaaabbbbbbbbbaaaaa.......eee....",
                ".....eee.......aaabbbbbbbbbbbbbaaa.......eee....",
                ".....eee......aaabbbbbbbbbbbbbbbaaa......eee....",
                ".....eee.....aaabbbbbbbbbbbbbbbbbaaa.....eee....",
                "....eeee..i.aaabbbbibbbbbbbbibbbbbaaai...eeee...",
                ".....eee..i.aabbbbbibbbbbbbbibbbbbbaai...eee....",
                ".....eee.i.aaabbbbibbbbbbbbibbbbbbbaia...eee....",
                ".....eee.i.aabbbbbibbbbbbbbibbbbbbbbia...eee....",
                ".....eeei..aabbbbibbbbbbbbibbbbbbbbiaa...eee....",
                ".....eeei..aabbbbibbbbbbbbibbbbbbbbiaa...eee....",
                ".....eee...aabbbibbbbbbbbibbbbbbbbibaa...eee....",
                ".....eeee.aabbbbibbbbbbbbibbbbbbbbibbaa.eeee....",
                "......eee..aabbibbbbbbbbibbbbbbbbibbaa..eee.....",
                "......eee..aabbibbbbbbbbibbbbbbbbibbaa..eee.....",
                ".....ieeee.aacibbbbcbbbibcbbbbbcibbbac.eeee.....",
                ".....i.eee.aacibbbbcbbbibicbbbbcibbbac.eee......",
                ".......eeeeacabbbbbcbbbbbbcbbbcbbbbaaceeee......",
                "........eeeecabbbbbcbbbbbbicbbcbbbbaaeeee.......",
                ".........eeeeaabbbbcbbbbbbbcbicbbbaaeeee........",
                ".........eeeeeaabbbicbbbbbbiccbbbaaeeeee........",
                "..........eeeeeaabbicbbbbbbiccbbaaeeeee.........",
                "..........ieeeeeaabicbbbbbbbicbaaeeeeec.........",
                "..........c.eeeeeeaicbbbbbbbccaeeeeeeic.........",
                ".........ic..eeeeeeeeaaabaaieeeeeeee.ic.........",
                ".........i.....eeeeeeeeeeeeeeeeeee...i.........."
            },
            {
                "........................i.......................",
                "...........i............i............i..........",
                "............i...........e...........i...........",
                "............i......eeeeeeeeeee......i...........",
                ".............i..eeeeeeeeeeeeeeeee..i............",
                ".............i.eeeeeeeeeeeeeeeeeee.i............",
                ".............eeeeeeeeaaacaaaeeeeeeee............",
                "............eeeeeeaacccccccccaaeeeeee...........",
                "...........eeeeeaaacccccccccccaaaeeeee..........",
                "..........eeeeeaaacccccccccccccaaaeeeee.........",
                ".........eeeee.aacccccccccccccccaa.eeeee........",
                ".........eeee.aacccccccccccccccccaa.eeee........",
                "........eeee..aacccccccccccccccccaa..eeee.......",
                ".......eeee...aaciffficcccciffficaa...eeee......",
                ".......eee....aaciffficcccciffficaa....eee......",
                "......eeee...aacciiiiiccccciiiiiccaa...eeee.....",
                "......eee.....aacccccccccccccccccaa.....eee.....",
                "......eee.....aacccccccccccccccccaa.....eee.....",
                ".....eeee.....aaccccccccaccccccccaa.....eeee....",
                ".....eee......aacccaaaaaaaaaaacccaa......eee....",
                ".....eee.......aaaaaaaaabaaaaaaaaa.......eee....",
                ".....eee.......aaaaabbbbbbbbbaaaaa.......eee....",
                ".....eee.......aaabbbbbbbbbbbbbaaa.......eee....",
                ".....eee......aaabbbbbbbbbbbbbbbaaa......eee....",
                ".....eee.....aaabbbbbbbbbbbbbbbbbaaa.....eee....",
                "....eeee..i.aaabbbbibbbbbbbbibbbbbaaai...eeee...",
                ".....eee.i..aabbbbibbbbbbbbibbbbbbbai....eee....",
                ".....eee.i.aaabbbbibbbbbbbbibbbbbbbaia...eee....",
                ".....eeei..aabbbbibbbbbbbbibbbbbbbbiaa...eee....",
                ".....eeei..aabbbbibbbbbbbbibbbbbbbbiaa...eee....",
                ".....eee...aabbbibbbbbbbbibbbbbbbbibaa...eee....",
                ".....eee...aabbbibbbbbbbbibbbbbbbbibaa...eee....",
                ".....eeee.aabbbibbbbbbbbibbbbbbbbibbbaa.eeee....",
                "......eee..aabbibbbbbbbbibbbbbbbbibbaa..eee.....",
                ".....ieee..aabibbbbbbbbibbbbbbbbibbbaa..eee.....",
                "......eeee.aacbbbbbcbbbbbcbbbbbcbbbbac.eeee.....",
                ".......eee.aacbbbbbcbbbbbcbbbbbcbbbbac.eee......",
                ".......eeeeacabbbbbcbbbbbbcbbbcbbbbaaceeee......",
                "........eeeecabbbbbcbbbbbbcbbbcbbbbaaeeee.......",
                ".........eeeeaabbbbcbbbbbbicbbcbbbaaeeee........",
                ".........eeeeeaabbbcbbbbbbbcbicbbaaeeeee........",
                "..........eeeeeaabbicbbbbbbiccbbaaeeeee.........",
                "...........eeeeeaabicbbbbbbiccbaaeeeeec.........",
                "..........iceeeeeeaicbbbbbbbicaeeeeeeic.........",
                "..........ic.eeeeeeeeaaabaaaeeeeeeee.ic.........",
                "..........c....eeeeeeeeeeeeeeeeeee...ic.........",
                ".........ic.....eeeeeeeeeeeeeeeee....ic.........",
                ".........i.........eeeeeeeeeee.......i.........."
            },
            {
                "............i...........e...........i...........",
                "............i......eeeeeeeeeee......i...........",
                ".............i..eeeeeeeeeeeeeeeee..i............",
                ".............i.eeeeeeeeeeeeeeeeeee.i............",
                ".............eeeeeeeeaaacaaaeeeeeeee............",
                "............eeeeeeaacccccccccaaeeeeee...........",
                "...........eeeeeaaacccccccccccaaaeeeee..........",
                "..........eeeeeaaacccccccccccccaaaeeeee.........",
                ".........eeeee.aacccccccccccccccaa.eeeee........",
                ".........eeee.aacccccccccccccccccaa.eeee........",
                "........eeee..aacccccccccccccccccaa..eeee.......",
                ".......eeee...aaciffficcccciffficaa...eeee......",
                ".......eee....aaciffficcccciffficaa....eee......",
                "......eeee...aacciiiiiccccciiiiiccaa...eeee.....",
                "......eee.....aacccccccccccccccccaa.....eee.....",
                "......eee.....aacccccccccccccccccaa.....eee.....",
                ".....eeee.....aaccccccccaccccccccaa.....eeee....",
                ".....eee......aacccaaaaaaaaaaacccaa......eee....",
                ".....eee.......aaaaaaaaabaaaaaaaaa.......eee....",
                ".....eee.......aaaaabbbbbbbbbaaaaa.......eee....",
                ".....eee.......aaabbbbbbbbbbbbbaaa.......eee....",
                ".....eee......aaabbbbbbbbbbbbbbbaaa......eee....",
                ".....eee.....aaabbbbbbbbbbbbbbbbbaaa.....eee....",
                "....eeee..i.aaabbbbibbbbbbbbibbbbbaaai...eeee...",
                ".....eee.i..aabbbbibbbbbbbbibbbbbbbai....eee....",
                ".....eee.i.aaabbbbibbbbbbbbibbbbbbbaia...eee....",
                ".....eeei..aabbbbibbbbbbbbibbbbbbbbiaa...eee....",
                ".....eee...aabbbibbbbbbbbibbbbbbbbibaa...eee....",
                ".....eee...aabbibbbbbbbbibbbbbbbbibbaa...eee....",
                ".....eee...aabbibbbbbbbbibbbbbbbbibbaa...eee....",
                ".....eeee.aabbibbbbbbbbibbbbbbbbibbbbaa.eeee....",
                "......eee..aabbbbbbbbbbbbbbbbbbbbbbbaa..eee.....",
                "......eee..aabbbbbbbbbbbbbbbbbbbbbbbaa..eee.....",
                "......eeee.aacbbbbbcbbbbbcbbbbbcbbbbac.eeee.....",
                ".......eee.aacbbbbbcbbbbbcbbbbbcbbbbac.eee......",
                ".......eeeeaicbbbbbcbbbbbbcbbbicbbbaaceeee......",
                "........eeeecabbbbbcbbbbbbcbbbcbbbbaaeeee.......",
                ".........eeeeaabbbbcbbbbbbicbbcbbbaaeeee........",
                ".........eeeeeaabbbcbbbbbbicbbcbbaaeeeee........",
                "..........eeeeeaabbcbbbbbbbcbicbaaeeeee.........",
                "...........eeeeeaabicbbbbbbiccbaaeeeeec.........",
                "...........ceeeeeeaicbbbbbbiccaeeeeeeic.........",
                "..........ic.eeeeeeeeaaabaaaeeeeeeee.ic.........",
                "..........ic...eeeeeeeeeeeeeeeeeee...ic.........",
                "..........c.....eeeeeeeeeeeeeeeee....ic.........",
                "..........c........eeeeeeeeeeec......ic.........",
                ".........ic........ic...e..icic......ic.........",
                ".........i.........i.......i.i.......i.........."
            }
        }
    };

    private static final int[][] MONSTER_PALETTES_EXTRA = {
        {0xff0e0c0a, 0xff1c1a16, 0xff5f5847, 0xffd8d0b8, 0xff8ad26a, 0xffd8f4b0, 0xfffff0d0, 0xffff3c32, 0xff6ad2ff, 0xffffd36a, 0xff7a7260},
        {0xff08080c, 0xff101016, 0xff202a26, 0xffd8d0e8, 0xff9a7ad2, 0xffff6a4a, 0xffffffff, 0xff5b2824, 0xff6ad2ff, 0xffffd36a, 0xff343d35},
        {0xff0d141c, 0xff141d28, 0xff1a2430, 0xff232f3d, 0xff6ad2ff, 0xffd8f4ff, 0xffffffff, 0xff5b2824, 0xff6ad2ff, 0xffffd36a, 0xff9fe8ff}
    };





    private static final String[][][] ITEM_SPRITES_EXTRA = {
        {
            {
                "........................",
                "........................",
                "....................f...",
                ".e......................",
                "........................",
                "........................",
                "........................",
                "..ddddd.................",
                "..ddddd.................",
                "..ddadd.................",
                "..dddddddddddddddd......",
                "..dddddfdddddddddd......",
                "..dddddddddddddddd......",
                "..ddddddddddddddddddd...",
                "..ddadd...ddd...ddddd...",
                "..ddddd...ddd...ddddd...",
                "..ddddd...ddd...ddddd...",
                "..........ddd...ddddd...",
                "..........ddd...........",
                "......................e.",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "..ddddd.................",
                "..ddddd.................",
                "..ddadd.................",
                "..dddddddddddddddd......",
                "..dddddfdddddddddd......",
                "..dddddddddddddddd......",
                "..ddddddddddddddddddd...",
                "..ddadd...ddd...ddddd...",
                "..ddddd...ddd...ddddd...",
                "..ddddd...ddd...ddddd...",
                "..........ddd...ddddd...",
                "..........ddd...........",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "....................f...",
                ".e......................",
                "........................",
                "........................",
                "........................",
                "..ddddd.................",
                "..ddddd.................",
                "..ddadd.................",
                "..dddddddddddddddd......",
                "..dddddfdddddddddd......",
                "..dddddddddddddddd......",
                "..ddddddddddddddddddd...",
                "..ddadd...ddd...ddddd...",
                "..ddddd...ddd...ddddd...",
                "..ddddd...ddd...ddddd...",
                "..........ddd...ddddd...",
                "..........ddd...........",
                "......................e.",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "..ddddd.................",
                "..ddddd.................",
                "..ddadd.................",
                "..dddddddddddddddd......",
                "..dddddfdddddddddd......",
                "..dddddddddddddddd......",
                "..ddddddddddddddddddd...",
                "..ddadd...ddd...ddddd...",
                "..ddddd...ddd...ddddd...",
                "..ddddd...ddd...ddddd...",
                "..........ddd...ddddd...",
                "..........ddd...........",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            }
        },
        {
            {
                "........................",
                "........................",
                "....................f...",
                ".e......................",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaccccccccchccccaa...",
                "...aacccccccccchcccaa...",
                "...aaccfffffcccchccaa...",
                "...aaccfffffccccchcaa...",
                "...aaccfffffcccccchaa...",
                "...aaccfffffcccccccha...",
                "...aaccccccccccccchaa...",
                "...aaccaacaacaachhcaa...",
                "...aacccccccccchcccaa...",
                "...aaccccccccchccccaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "......................e.",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaccccccccchccccaa...",
                "...aacccccccccchcccaa...",
                "...aaccfffffcccchccaa...",
                "...aaccfffffccccchcaa...",
                "...aaccfffffcccccchaa...",
                "...aaccfffffcccccccha...",
                "...aaccccccccccccchaa...",
                "...aaccaacaacaachhcaa...",
                "...aacccccccccchcccaa...",
                "...aaccccccccchccccaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "....................f...",
                ".e......................",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaccccccccchccccaa...",
                "...aacccccccccchcccaa...",
                "...aaccfffffcccchccaa...",
                "...aaccfffffccccchcaa...",
                "...aaccfffffcccccchaa...",
                "...aaccfffffcccccccha...",
                "...aaccccccccccccchaa...",
                "...aaccaacaacaachhcaa...",
                "...aacccccccccchcccaa...",
                "...aaccccccccchccccaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "......................e.",
                "........................",
                "........................",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "........................",
                "........................",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaccccccccchccccaa...",
                "...aacccccccccchcccaa...",
                "...aaccfffffcccchccaa...",
                "...aaccfffffccccchcaa...",
                "...aaccfffffcccccchaa...",
                "...aaccfffffcccccccha...",
                "...aaccccccccccccchaa...",
                "...aaccaacaacaachhcaa...",
                "...aacccccccccchcccaa...",
                "...aaccccccccchccccaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "...aaaaaaaaaaaaaaaaaa...",
                "........................",
                "........................",
                "........................",
                "........................",
                "........................"
            }
        },
        {
            {
                "........................",
                "........................",
                "....................f...",
                ".e..........i...........",
                ".....aaaaaaaiaaaaaa.....",
                ".....aaaaaaaiaaaaaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiifffiffiiaa.....",
                ".....aaiifffiffiiaa.....",
                ".....aaiifffiffiiaa.....",
                ".....aaiifffiffiiaa.....",
                "....iiiiiiiifiiiiiiii...",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaaaaaaiaaaaaa.....",
                ".....aaaaaaaiaaaaaa...e.",
                "............i...........",
                "............i...........",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "............i...........",
                ".....aaaaaaaiaaaaaa.....",
                ".....aaaaaaaiaaaaaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiifffiffiiaa.....",
                ".....aaiifffiffiiaa.....",
                ".....aaiifffiffiiaa.....",
                ".....aaiifffiffiiaa.....",
                "....iiiiiiiifiiiiiiii...",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaaaaaaiaaaaaa.....",
                ".....aaaaaaaiaaaaaa.....",
                "............i...........",
                "............i...........",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "....................f...",
                ".e..........i...........",
                ".....aaaaaaaiaaaaaa.....",
                ".....aaaaaaaiaaaaaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiifffiffiiaa.....",
                ".....aaiifffiffiiaa.....",
                ".....aaiifffiffiiaa.....",
                ".....aaiifffiffiiaa.....",
                "....iiiiiiiifiiiiiiii...",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaaaaaaiaaaaaa.....",
                ".....aaaaaaaiaaaaaa...e.",
                "............i...........",
                "............i...........",
                "........................",
                "........................"
            },
            {
                "........................",
                "........................",
                "........................",
                "............i...........",
                ".....aaaaaaaiaaaaaa.....",
                ".....aaaaaaaiaaaaaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiifffiffiiaa.....",
                ".....aaiifffiffiiaa.....",
                ".....aaiifffiffiiaa.....",
                ".....aaiifffiffiiaa.....",
                "....iiiiiiiifiiiiiiii...",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaiiiiiiiiiiaa.....",
                ".....aaaaaaaiaaaaaa.....",
                ".....aaaaaaaiaaaaaa.....",
                "............i...........",
                "............i...........",
                "........................",
                "........................"
            }
        }
    };

    private static final int[][] ITEM_PALETTES_EXTRA = {
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8d0b8, 0xff8ad26a, 0xfffff0d0, 0xff6ad2e0, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a},
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8d0b8, 0xffb48ae0, 0xfff0e8ff, 0xff6ad2e0, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a},
        {0xff171b18, 0xff6a4a2a, 0xff8a8266, 0xffd8d0b8, 0xff9fe8ff, 0xffffffff, 0xff6ad2ff, 0xffa73530, 0xff8a9078, 0xff69c77b, 0xff0e0c0a}
    };

    private static final String[][] BIOME_FLOOR_ART_EXTRA = {
        {
            "................................",
            ".....dd.....................a...",
            ".......................dd.......",
            ".......................b........",
            ".b...................b..........",
            "................................",
            "..b.....b.......b.dd............",
            "..........................b.....",
            ".......................dd.......",
            ".............a..........cdc...dc",
            ".a.b................a........b..",
            "........ddd.....................",
            "..bdc............b..............",
            "..............b.................",
            ".......cddddd...................",
            "....a...dd......................",
            "...........a.........a..........",
            ".........bdd....................",
            "..........a.....a...dd..........",
            ".b..........b.....b...a........."
        },
        {
            "................................",
            "...........b....................",
            "ccccd...c.....c....cccddd.c.....",
            "...............a.......b........",
            "................................",
            "...a............................",
            "..c.....c..b..c.....c.....c.....",
            "................b.......a.......",
            "b........a.........b............",
            ".........................a......",
            ".bc.....c.ba..c.....c...a.c.....",
            ".......................a......a.",
            ".....................a..........",
            "a.............a.................",
            "..c.....c....ccdddc.c.....c.....",
            "....b...............a.a...a.....",
            "..................a.............",
            "............a................dcd",
            "..c.....c.....cc....c.....c.....",
            "................................"
        },
        {
            "......dc.....a..............e...",
            "........................ea......",
            ".e...................b..........",
            "...........e.e..............b...",
            ".............a..................",
            ".................a.........b....",
            "................................",
            "............................a...",
            "......a........a.....b.....a....",
            "............b........b..........",
            "............ddd..............b..",
            "..........e......b.....e.b......",
            "........ddddc...................",
            "......cdc.......a....ba.........",
            "......................b.........",
            "...............b....cd..........",
            ".............b.......b..........",
            "........b.......................",
            "................e.....e....b....",
            "..a..........ee.............b..e"
        }
    };

    private static final String[][] BIOME_WALL_ART_EXTRA = {
        {
            "................................",
            ".................a.......a......",
            "......a......................a.b",
            "................................",
            "...dd...........................",
            ".......a..dd....................",
            ".......dccd.....................",
            "................b...............",
            "..............b........dd.......",
            "................................",
            ".....dd.........................",
            "..................dd............",
            "................................",
            ".......dc.dd...............a....",
            "a............add...a............",
            "...b..........cc................",
            ".....................dd.........",
            "......ddda...b..................",
            "................................",
            ".a.........b..........cd........"
        },
        {
            "....a...........................",
            "................cccd............",
            "..c.....c.....c.....c.....c.....",
            "......................a.........",
            "ab..............................",
            "................................",
            "..c.....c.....c.....c...b.ccd...",
            "................................",
            ".................a..............",
            "...............................a",
            "..c.....c.....c.....c.....c.....",
            ".............a...............a..",
            "...............................b",
            "...............b....a...........",
            "..c....dc.....c.....c....bc.....",
            ".......................b........",
            "...........................cdcd.",
            "....a...........................",
            "..c.....c.....c.....c...b.c.....",
            "................cdddc.....a....."
        },
        {
            ".....b....a.....................",
            "..........................a...e.",
            "................................",
            ".e.....b..................a.....",
            "....................cc..........",
            "....................e..........a",
            ".a.......e........a.............",
            "...........e...................b",
            "...........e....................",
            "..............e.................",
            "....e....e......................",
            "................................",
            ".......a.........b......e.......",
            ".......a.........ddd....eccc....",
            "........................e.......",
            "ccdcdc............a......b......",
            "................................",
            "...ab...........................",
            "...........................a....",
            "......................ccc..b...."
        }
    };

    /**
     * Procedural sound engine for WALLBANNON2.
     *
     * All sounds are synthesized at runtime: no external audio assets required.
     *
     * LIFECYCLE (important):
     * Every AudioTrack is created lazily in start() and must be released with
     * release() when the player leaves the game. release() is idempotent and
     * start() can be called again afterwards, so the Activity can simply call:
     *
     *   onPause  -> gameView.releaseAudio()
     *   onResume -> gameView.resumeAudio()
     *
     * The View also releases itself from onDetachedFromWindow() and when its
     * window becomes invisible, which covers navigation and backgrounding.
     */
    static class NightmareArt {

    public static final String[][][] NIGHTMARE_SPRITES = {
        {
            {
                "........................a.......................",
                ".....................aaaaaaa....................",
                "...................aaaaacaaaaa..................",
                "....a.............aaacccccccaaa.................",
                "....h............aaacccccccccaaa................",
                ".................aacccccccccccaa................",
                "................aacccccccccccccaa...............",
                "................aahddddddddddddaa.......a.......",
                "................aahfdddddddddddaa.......h.......",
                "................aadhddaddddddddha...............",
                ".............a.aacfggfhddddfggffaa..............",
                ".............h..aafffffddddffhffa...............",
                "................aafffffccccfffffa...............",
                "................aaccchcccccccccaa...............",
                "................aacccccccccccccaa...............",
                ".................aaccchcccccccaa................",
                ".................aaaagagagagaaaa................",
                ".................aaaaaaaaaaaaaaa................",
                "...............caacaaaaaaaaaaacaac..............",
                "...............caacccaaaaaaacccaac..............",
                "..............caabccddddaddddccbaac.............",
                "..............caabccdddddhdddccbaac.............",
                ".............c.aabcchddddddddccbaa.c............",
                ".............c.aabccdhhdddhddccbaa.c............",
                "............h..aabccdddhdddddccbaa..c...........",
                "............c.aabbccddddhddhdccbbaa.c...........",
                "...........c...aabccdddddhhddccbaa...c..........",
                "...........c...aabccdddddddhhccbaa...c..........",
                "..........c....aabccdddddddddccbaa....c.........",
                "..........c....aabacddadddaddhabaa....c.........",
                ".........c.....aabacddadddaddcabaa.....c........",
                ".........c......aaacddadddaddcaaa......c........",
                "........a.......aaacccacccacccaaa.......a.......",
                ".................acccacccacccaca................",
                ".................acccacccacccaca................",
                ".................aaaaabbbabbaaab................",
                ".................a.aaaaabaaaaa.b................",
                ".................b...aaaaaaa...b................",
                "................ab......a......ba...............",
                "................ab.............ba...............",
                "................b...............b...............",
                "................b...............b...............",
                "...............ab...............ba..............",
                "...............a.................a..............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "........................a.......................",
                ".....................aaaaaaa....................",
                "......a............aaaaacaaaaa..................",
                "......h...........aaacccccccaaa.................",
                ".................aaacccccccccaaa................",
                ".................aacccccccccccaa................",
                "................aacccccccccccchaa.........a.....",
                "................aadddddddddddddaaa........h.....",
                "................aahfddddaddddddaah..............",
                "...............aaaddddddhddddddaa...............",
                "...............hacfggffddddfggffaa..............",
                "................aafffffddddffhffa...............",
                "................aafffffccccfffffa...............",
                "................aachcccccccccccaa...............",
                "................aacccccccccccccaa...............",
                ".................aachcccccccccaa................",
                ".................aaaagagagagaaaa................",
                ".................aaaaaaaaaaaaaaa................",
                "...............caacaaaaaaaaaaacaac..............",
                "..............c.aacccaaaaaaacccaa.c.............",
                "..............caabccddddaddddccbaac.............",
                ".............c.aabccdddhdddddccbaa.c............",
                "............c..aabcchddddddddccbaa..c...........",
                "............c..aabccdhhdhddddccbaa..c...........",
                "...........c...aabccdddhdddddccbaa...c..........",
                "..........c...aabbccddddhhdddccbbaa...c.........",
                ".........ac....aabccdddddhhddccbaa....ca........",
                ".........c.....aabccddddddhhdccbaa.....c........",
                "........c......aabccdddddddddccbaa......c.......",
                ".......ac......aabacddadddahdcabaa......ca......",
                ".......c.......aabacddadddaddcabaa.......c......",
                "......a.........aaacddadddadhcaaa.........a.....",
                "................aaacccacccacccaaa...............",
                ".................acccacccacccaca................",
                ".................acccacccacccaca................",
                "................baaaaabbbabbaaa.b...............",
                "................ba.aaaaabaaaaa..b...............",
                "...............ab....aaaaaaa....ba..............",
                "...............b........a........b..............",
                "..............ab.................ba.............",
                "..............b...................b.............",
                ".............ab...................ba............",
                ".............a.....................a............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "........................a.......................",
                ".....................aaaaaaa....................",
                "...................aaaaacaaaaa..................",
                "........a.........aaacccccccaaa.................",
                "........h........aaacccccchccaaa................",
                ".................aacccccccccccaa................",
                "................aaccccccccchcccaa...............",
                "....a...........aadddddddddddddaa...............",
                "....h...........aaddddddddddhddaa..a............",
                "................aaddddddddaddddaa..h............",
                "...............aaahfgffdddhfghffaa..............",
                "................ahfffffddddfffffa...............",
                "................aafffffccccfffffa...............",
                "................aacccccccccccccaa...............",
                "................aacccccccccccccaa...............",
                ".................aacccccccccccaa................",
                ".................aaaagagagagaaaa................",
                ".................aaaaaaaaaaaaaaa................",
                "...............caacaaaaaaaaaaacaah..............",
                "...............caachcaaaaaaacccaac..............",
                "..............caabccddddaddddccbaah.............",
                "..............caabcchddddddddccbaac.............",
                ".............c.aabcchddddddddccbaa.h............",
                ".............c.aabccdhhddddddccbaa.c............",
                "............c..aabccdddhdddddccbaa..h...........",
                "............c.aabbccddhdhddddccbbaa.c...........",
                "...........c...aabccdddddhhddccbaa...h..........",
                "...........c...aabccdddhdddhdccbaa...c..........",
                "..........c....aabccdddddddddccbaa....h.........",
                "..........c....aabacddadhdaddcabaa....c.........",
                ".........c.....aabacddadddaddcabaa.....h........",
                ".........c......aaacddaddhaddcaaa......c........",
                "........a.......aaacccacccacccaaa.......a.......",
                ".................acccacccahccaca................",
                ".................acccacccacccaca................",
                ".................aaaaabbbabbaaab................",
                ".................a.aaaaabaaaaa.b................",
                ".................b...aaaaaaa...b................",
                "................ab......a......ba...............",
                "................ab.............ba...............",
                "................b...............b...............",
                "................b...............b...............",
                "...............ab...............ba..............",
                "...............a.................a..............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                ".....................aaaaaaa....................",
                "...................aaaaacaaaaa..................",
                "..................aaacccccccaaa.................",
                "..........a......aaaccchcccccaaa................",
                "..........h......aacccccccccccaa................",
                "................aacccccchccccccaa...............",
                "................aadddddddddddddaa...............",
                "......a.........aadddddddhdddddaa...............",
                "......h.........aahfdddddddddddaa....a..........",
                "...............aacfggffdddhfagffaa...h..........",
                "................aafafffddddfhfffa...............",
                "................aafhfffccccffhffa...............",
                "................aacccccccccccccaa...............",
                "................aacccccccccchccaa...............",
                ".................aacccccccccccaa................",
                ".................aaaagagagagaaaa................",
                ".................aaaaaaaaaaaaaaa................",
                "...............caacaaaaaaaaaaahaac..............",
                "...............caacccaaaaaaacccaac..............",
                "..............caabccddddaddddccbaac.............",
                "..............caabccdddddddddccbaac.............",
                "..............caabcchddddddddccbaac.............",
                ".............acaabhcdhhddddddccbaaca............",
                ".............c.aabccdddhdddddccbaa.c............",
                ".............caabbchddddhddddccbbaac............",
                "............ac.aabccdddddhhddccbaa.ca...........",
                "............c..aabcchddddddhdccbaa..c...........",
                "............c..aabccdddddddddccbaa..c...........",
                "...........ac..aabacdhadddaddcabaa..ca..........",
                "...........ac..aabacddadddaddcabaa..ha..........",
                "...........c....aaacddadddaddcaaa....c..........",
                "..........ac....aaacccacccacccaaa....ha.........",
                "..........a......acccachcacccaca......a.........",
                ".................acccacccacccaca................",
                ".................aaaaabbbabbaaa.................",
                ".................abaaaaabaaaaab.................",
                "..................b..aaaaaaa..b.................",
                ".................ab.....a.....ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................a.............a................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "....................eeeeeeeee...................",
                "..................eeeeeaaaeeeee.................",
                ".................eeeaaaacaaaaeee................",
                "............a...eeeaacccccccaaeee...............",
                "............h...eeacchccccccccaee...............",
                "...............eeaacccccccccccaaee..............",
                "...............eaacccchccccccccaae..............",
                "........a.....eeacccccccccccccccaee.............",
                "........h.....eeacccccchccccccccaee....a........",
                "..............e.achfccccccccccaca.e....h........",
                "..............eaachhhahchcchhhhhaae.............",
                ".............ee.cchhhhhcccchhhhhc.ee............",
                "..............e.achhhhhcchchhhfha.e.............",
                "..............e.accccccccccccccca.e.............",
                "..............eeaccccccccchcccccaee.............",
                "..............ee.ccccccccccccccc.ee.............",
                "...............e.accccccccchccca.e..............",
                "...............eeaacccccccccccaaee..............",
                "...............ceecccccccccchcceec..............",
                "...............ceeeccccccccccceeec..............",
                "..............caaeeeddddcddddeeeaac.............",
                "..............caabeeeeedddeeeeebaac.............",
                ".............c.aabcceeeeeeeeechbaa.c............",
                ".............c.aabccdhhdeddddccbaa.c............",
                "............c..aabccdddhdddddccbaa..c...........",
                "............c.aabbccddddhddddccbbaa.c...........",
                "...........c...aabccdddddhhddccbaa...c..........",
                "...........c...aabhcdddddddhdccbaa...c..........",
                "..........c....aabccdddddddddccbaa....c.........",
                "..........c....aabahddadddaddcabaa....c.........",
                ".........c.....aabacddadddaddcabaa.....c........",
                ".........c......aaachdadddaddcaaa......c........",
                "........a.......aaacccacccacccaaa.......a.......",
                ".................acccacccacccaca................",
                ".................acccacccacccaca................",
                ".................aaaaabbbabbaaab................",
                ".................a.aaaaabaaaaa.b................",
                ".................b...aaaaaaa...b................",
                "................ab......a......ba...............",
                "................ab.............ba...............",
                "................b...............b...............",
                "................b...............b...............",
                "...............ab...............ba..............",
                "...............a.................a..............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "........................e.......................",
                "....................eeeeeeeee...................",
                "..................eeeeeaaaeeeee.................",
                "..............a..eeeaaaacaaaaeee................",
                "..............h.eeeaacccccccaaeee...............",
                "................eeahccccccccccaee...............",
                "...............eeaacccccccccccaaee..............",
                "..........a....eaacchccccccccccaae..............",
                "..........h...eeacccccccccccccccaee......a......",
                "..............eeacccchccccccccccaee......h......",
                "..............e.achfcccaccccchfch.e.............",
                "..............eaachhhhhhccchhhhhaae.............",
                ".............ee.cchhhhhcccchhhhhc.ee............",
                "..............e.achhhhhhccchhhhha.e.............",
                "..............e.accccccccccccccca.e.............",
                "..............eeaccccccchcccccccaee.............",
                "..............ee.ccccccccccccccc.ee.............",
                "...............e.accccccchccccca.e..............",
                "...............eeaacccccccccccaaee..............",
                "...............ceecccccccchcccceec..............",
                "..............c.eeeccccccccccceee.c.............",
                "..............caaeeeddddcddhdeeeaac.............",
                ".............h.aabeeeeedddeeeeebaa.c............",
                "............c..aabcceeeeeeeeeccbaa..c...........",
                "............c..aabccdhhdeddddccbaa..c...........",
                "...........c...aabccdddhdddddhcbaa...c..........",
                "..........c...aabbccddddhddddccbbaa...c.........",
                ".........ac....aabccdddddhhddchbaa....ca........",
                ".........c.....aabccdddddddhdccbaa.....c........",
                "........c......aabccdddddddddccbaa......c.......",
                ".......ac......aabacddadddaddcabaa......ca......",
                ".......c.......aabacddadddaddcabaa.......c......",
                "......a.........aaacddadddaddcaaa.........a.....",
                "................aaacccacccacccaaa...............",
                ".................achcacccacccaca................",
                ".................acccacccacccaca................",
                "................baaaaabbbabbaaa.b...............",
                "................ba.aaaaabaaaaa..b...............",
                "...............ab....aaaaaaa....ba..............",
                "...............b........a........b..............",
                "..............ab.................ba.............",
                "..............b...................b.............",
                ".............ab...................ba............",
                ".............a.....................a............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "....................eeeeeeeee...................",
                "..................eeeeeaaaeeeee.................",
                ".................eeeaaaacaaaaeee................",
                "................aeeaacccccccaaeee...............",
                "................heacccccccccccaee...............",
                "...............eeaacccccccccccaaee..............",
                "...............eaacccccccccccccaae..............",
                "............a.eeacccccccccccccccaee.............",
                "............h.eeachfccccccccccccaee........a....",
                "..............e.accccccccccccccca.a........h....",
                "..............eaachhhhhccachhhhhaah.............",
                ".............ee.cchhhhhcchchhhfhc.ee............",
                "..............e.achhhhhcccchhhhha.e.............",
                "..............e.accccccccccccccca.e.............",
                "..............eeacccchccccccccccaee.............",
                "..............ee.ccccccccccccccc.ee.............",
                "...............e.acccchcccccccca.e..............",
                "...............eeaacccccccccccaaee..............",
                "...............ceeccccchccccccceec..............",
                "...............ceeeccccccccccceeec..............",
                "..............caaeeeddddhddddeeeaac.............",
                "..............caabeeeeedddeeeeebaac.............",
                ".............c.aabcceeeeeeeeeccbaa.c............",
                ".............c.aabccdhhdeddddccbaa.c............",
                "............c..aabccdddhddhddccbaa..c...........",
                "............h.aabbccddddhddddccbbaa.c...........",
                "...........c...aabccdddddhhhdccbaa...c..........",
                "...........c...aabccdddddddhdccbaa...c..........",
                "..........c....aabccddddddddhccbaa....c.........",
                "..........c....aabacddadddaddcabaa....c.........",
                ".........c.....aabacddadddaddhabaa.....c........",
                ".........c......aaacddadddaddcaaa......c........",
                "........a.......aaacccacccacccaaa.......a.......",
                ".................acccacccacccaca................",
                ".................acccacccacccaca................",
                ".................aaaaabbbabbaaab................",
                ".................a.aaaaabaaaaa.b................",
                ".................b...aaaaaaa...b................",
                "................ab......a......ba...............",
                "................ab.............ba...............",
                "................b...............b...............",
                "................b...............b...............",
                "...............ab...............ba..............",
                "...............a.................a..............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "..................eeeeeaaaeeeee.................",
                ".................eeeaaaacaaaaeee................",
                "................eeeaacccccchaaeee...............",
                "................eeacccccccccccaee...............",
                "...............eeahccccccccchcaaee..............",
                "...............eaacccccccccccccaae..............",
                "..............eeacccccccccccchccaee.............",
                "..............aeacccccccccccccccaee.............",
                ".....a........h.accccccccccccchca.e.............",
                ".....h........eaachfhhhcccchhhhhaae.a...........",
                ".............ee.cchhhhhccccahhhhc.eeh...........",
                "..............e.ahhhhhhcccchhhhha.e.............",
                "..............e.acccccccccccchfca.e.............",
                "..............eeachcccccccccccccaee.............",
                "..............ee.ccccccccccccccc.ee.............",
                "...............e.achccccccccccca.e..............",
                "...............eeaacccccccccccaaee..............",
                "...............ceecchcccccccccceec..............",
                "...............ceeeccccccccccceeec..............",
                "..............caaeeedhddcddddeeeaac.............",
                "..............caabeeeeedddeeeeebaac.............",
                "..............caabcceeeeeeeeeccbaac.............",
                ".............acaabccdhhdeddddccbaaca............",
                ".............c.aabccdddhdddddccbaa.c............",
                ".............caabbccddddhddddccbbaac............",
                "............ac.aabccddddhhhddccbaa.ca...........",
                "............c..aabccdddddddhdccbaa..c...........",
                "............c..aabccdddddhdddccbaa..c...........",
                "...........ac..aabacddadddaddcabaa..ca..........",
                "...........ac..aabacddadddaddcabaa..ca..........",
                "...........c....aaacddadddaddcaaa....c..........",
                "..........ac....aaacccacccahccaaa....ca.........",
                "..........a......acccacccacccaca......a.........",
                ".................acccacccacchaca................",
                ".................aaaaabbbabbaaa.................",
                ".................abaaaaabaaaaab.................",
                "..................b..aaaaaaa..b.................",
                ".................ab.....a.....ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................ab...........ba................",
                ".................a.............a................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                "................................................",
                "................................................",
                ".............a..................................",
                "....a........h..................................",
                "....h...........................................",
                "................................................",
                "................................................",
                "...................hf...................a.......",
                "...............................a........h.......",
                "..........d...........a........h......h.........",
                "...........d..........h.b....hf......d..........",
                "...........d........bbbbbbbbb........d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....ffffbbbbffffb....d............",
                "..............d...ffffbbbbffffb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............dahddddagagagagagadddddad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........daacchdddaaaaaaaaaaaddddccaad.........",
                ".........daaccccddddddddhdddddhddccccaad........",
                "........d.aacccchddddhhhhhhhddddcccccaa.d.......",
                "........daaccccccccdhhhhhhhhhdchccccccaad.......",
                ".......dd.aaccccchcchhhhhhhhhccccccccaa.dd......",
                "......dd..aaccccccchhhhhhhhhhhcchccccaa..dd.....",
                ".....dd.dd.aaccccchchhhhhhhhhcccccccaa.dd.dd....",
                "....hddd...daaaccccchhhhhhhhhcccchaaad...dddd...",
                "...dada..dd..aaaacchchhhhhhhccccaaaa..dd..adad..",
                "..ddd..dd......aaaaaaaaahaaaaaaaaa......dd..ddd.",
                ".ddaddd..........aaaaaaaaaaaaaaa..........dddadd",
                "dadda...................a...................adda",
                "dda...........................................ad",
                "a...............................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "...............a................................",
                "......a........h................................",
                "......h.........................................",
                "................................................",
                "................................................",
                "..........................................a.....",
                "...................hf............a........h.....",
                "........................a........h..............",
                "..........d.............h.............d.........",
                "...........d............b....hf......d..........",
                "...........d........bbbbbbbbb........h..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....ffffbbbbffffb....d............",
                "..............d...ffffbbbbffffb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............hadddddagagagagagadddddad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........daahcddddaaaaaaaaaaaddddccaad.........",
                ".........daaccccddddddddhdddhddddccccaad........",
                "........d.aacchccddddhhhhhhhddddcccccaa.d.......",
                ".......d.aaccccccccdhhhhhhhhhhccccccccaa.d......",
                "......ddd.aaccchcccchhhhhhhhhccccccccaa.ddd.....",
                ".....dda.daaccccccchhhhhhhhhhhhccccccaad.add....",
                "....dd.dda.aaccchccchhhhhhhhhcccccccaa.add.dd...",
                "...dddda...daaaccccchhhhhhhhhcchccaaad...adddd..",
                "..ddda..ddd..aaaahccchhhhhhhccccaaaa..ddd..addh.",
                ".dda.ddda......aaaaaaaaahaaaaaaaaa......addd.add",
                "da.dda...........aaaaaaaaaaaaaaa...........add.a",
                "ddda....................a....................add",
                "a...............................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                ".................a..............................",
                "........a........h..............................",
                "........h.......................................",
                "................................................",
                "................................................",
                "....a...........................................",
                "....h..............................a............",
                "..........d........hf.....a..hf....h..d.........",
                "...........d............b.h..........d..........",
                "...........d........bbbbbbbbb........d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....ffffbbbbffffb....h............",
                "..............d...ffffbbbbffffb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadddddad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........haaccddddaaaaaaaaaaaddddccaad.........",
                ".........daaccccddddddddhhdddddddccccaad........",
                "........d.aacccccddddhhhhhhhddddcccccaa.h.......",
                "........daaccccccccdhhhhhhhhhdccccccccaad.......",
                ".......dd.aahccccccchhhhhhhhhccccccccaa.dh......",
                "......dd..aaccccccchhhhhhhhhhhcccccccaa..dd.....",
                ".....dd.dd.aahcccccchhhhhhhhhcccccccaa.dd.hd....",
                "....dddd...daaaccccchhhhhhhhhcccccaaad...dddd...",
                "...dada..dd..aaaacccchhhhhhhccccaaaa..dd..ahad..",
                "..ddd..dd......aaaaaaaaahaaaaaaaaa......dd..ddd.",
                ".ddaddd..........aaaaaaaaaaaaaaa..........ddhadd",
                "dadda...................a...................adda",
                "dda...........................................ad",
                "a...............................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "...................a............................",
                "..........a........h............................",
                "..........h.....................................",
                "................................................",
                "................................................",
                "......a............hf...........................",
                "......h...d..........................ad.........",
                "...........d............b...a........h..........",
                "...........d........bbbbbbbbhhf......d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....ffffbbbbffffb....d............",
                "..............d...ffffbbbbffffb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadddddad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........daaccddddaaaaaaaaaaaddddccaad.........",
                "..........aaccccddddddhdhddddddddccccaa.........",
                ".........daacccccddddhhhhhhhddddcccccaad........",
                "........daaccccccccdhhhhhhhhhdccccccccaad.......",
                ".......d.haacccccccchhhhhhhhhccccccccaad.d......",
                "......ddd.aaccccccchhhhhhhhhhhcccccccaa.ddd.....",
                ".....ada.d.aaccccccchhhhhhhhhcccccccaa.h.ada....",
                ".....d.dd..daaaccccchhhhhhhhhcccccaaad..dd.d....",
                "....d.d..dda.aaaacccchhhhhhhccccaaaa.add..d.d...",
                "...ddd.dda.....aaaaaaaaahaaaaaaaaa.....add.ddd..",
                "..ddadda.........aaaaaaaaaaaaaaa.........addadd.",
                ".dddda..................a..................adddd",
                "ddda.........................................add",
                "da.............................................a",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                ".....................a..........................",
                "............a........h..........................",
                "............h...................................",
                "................................................",
                "................................................",
                "........a.......................................",
                "........h..........hf..................a........",
                "..........d...................a.......dh........",
                "...........d............b.....h......d..........",
                "...........d........bbbbbbbbbhf......d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....hhhhbbbbhhhhb....d............",
                "..............d...hhhhbbbbhhhhb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............ddhbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbdhd..............",
                "...............dddhbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadddhdad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........daaccddddaaaaaaaaaaaddddhcaad.........",
                ".........daaccccddddhdddhddddddddccccaad........",
                "........d.aacccccddddhhhhhhhddddccchcaa.d.......",
                "........daaccccccccdhhhhhhhhhdccccccccaad.......",
                ".......hd.aacccccccchhhhhhhhhccccccchaa.dd......",
                "......dd..aaccccccchhhhhhhhhhhcccccccaa..dd.....",
                ".....dd.hd.aaccccccchhhhhhhhhcccccccaa.dd.dd....",
                "....dddd...daaaccccchhhhhhhhhcccccaaad...dddd...",
                "...dada..hd..aaaacccchhhhhhhccccaaaa..hd..adad..",
                "..ddd..dd......aaaaaaaaahaaaaaaaaa......dd..ddd.",
                ".ddaddd..........aaaaaaaaaaaaaaa..........dddadd",
                "dadda...................a...................adda",
                "dda...........................................ad",
                "a...............................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                ".......................a........................",
                "..............a........h........................",
                "..............h.................................",
                "................................................",
                "................................................",
                "..........a.....................................",
                "..........h..............................a......",
                "...................hf........hf.a........h......",
                "..........d.....................h.....d.........",
                "...........d............b............d..........",
                "...........d........bbbbbbbbb........d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....hhhhbbbbhhhhb....d............",
                "..............h...hhhhbbbbhhhhb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............hddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dhddbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadhdddad...........",
                "...........daaaddhdaaaaaaaaaaaddddaaad..........",
                "..........daaccddddaaaaaaaaaaaddhdccaad.........",
                ".........daaccccddhdddddhddddddddccccaad........",
                "........d.aacccccddddhhhhhhhddddchcccaa.d.......",
                ".......d.aacccccccchhhhhhhhhhdccccccccaa.d......",
                "......ddd.aacccccccchhhhhhhhhccccchccaa.ddd.....",
                ".....dda.daaccccccchhhhhhhhhhhcccccccaad.add....",
                "....dd.dda.aaccccccchhhhhhhhhcccccchaa.add.dd...",
                "...dddda...daaaccccchhhhhhhhhcccccaaad...adddd..",
                "..ddda..ddd..aaaacccchhhhhhhccccaaaa..ddd..addd.",
                ".dda.ddda......aaaaaaaaahaaaaaaaaa......addd.add",
                "da.dda...........aaaaaaaaaaaaaaa...........add.a",
                "ddda....................a....................add",
                "a...............................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                ".........................a......................",
                "................a........h......................",
                "................h...............................",
                "................................................",
                "................................................",
                "............a......hf...........................",
                "............h..............................a....",
                "..........d.......................a...d....h....",
                "...........d............b....hf...h..d..........",
                "...........d........bbbbbbbbb........d..........",
                "............d......bbbbbbbbbbb......d...........",
                ".............d....hhhhbbbbhhhhb....d............",
                "..............d...hhhhbbbbhhhhb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadddddad...........",
                "...........daaaddddaaaaaaaaaaaddddaaad..........",
                "..........daaccddddaaaaaaaaaaaddddccaad.........",
                ".........daaccchddddddddhddddddddccccaad........",
                "........d.aacccccddddhhhhhhhddhdcccccaa.d.......",
                "........daaccccchccdhhhhhhhhhdccccccccaad.......",
                ".......dd.aacccccccchhhhhhhhhcchcccccaa.dd......",
                "......dd..aaccccchchhhhhhhhhhhcccccccaa..dd.....",
                ".....dd.dd.aaccccccchhhhhhhhhccchcccaa.dd.dd....",
                "....dddd...daaaccchchhhhhhhhhcccccaaad...dddd...",
                "...dada..dd..aaaacccchhhhhhhccccaaaa..dd..adad..",
                "..ddd..dd......aaaaaaaaahaaaaaaaaa......dd..ddd.",
                ".ddadhd..........aaaaaaaaaaaaaaa..........dddadd",
                "dadda...................a...................adda",
                "dda...........................................ad",
                "a...............................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "...........................a....................",
                "..................a........h....................",
                "..................h.............................",
                "................................................",
                "................................................",
                "..............a.................................",
                ".....a....d...h....hf.................d.........",
                ".....h.....d............b...........ad..........",
                "...........d........bbbbbbbbb.......hd..........",
                "............d......bbbbbbbbbbhf.....h...........",
                ".............d....hhhhbbbbhhhhb....d............",
                "..............d...hhhhbbbbhhhhb...d.............",
                "..............d..bbbbbbbbbbbbbbb..d.............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............dddbbbbbbbbbbbbbddd..............",
                "...............ddddbbbbbbbbbbbdddd..............",
                "............dadddddagagagagagadddddad...........",
                "...........haaaddddaaaaaaaaaaaddddaaad..........",
                "..........daaccddddaaaaaaaaaaaddddccaad.........",
                "..........aahcccddddddddhddddddddccccaa.........",
                ".........daacccccddddhhhhhhhddddcccccaad........",
                "........daacchcccccdhhhhhhhhhdccccccccaad.......",
                ".......d.daacccccccchhhhhhhhhccccccccaad.d......",
                "......ddd.aacchcccchhhhhhhhhhhcccccccaa.ddd.....",
                ".....ada.d.aaccccccchhhhhhhhhhccccccaa.d.ada....",
                ".....d.dd..daaahcccchhhhhhhhhcccccaaad..dd.d....",
                "....d.d..dda.aaaacccchhhhhhhcchcaaaa.add..d.d...",
                "...ddd.dda.....aaaaaaaaahaaaaaaaaa.....add.ddh..",
                "..hdadda.........aaaaaaaaaaaaaaa.........addadd.",
                ".dddda..................a..................addhd",
                "ddda.........................................add",
                "da.............................................a",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                "................................................",
                "........................c.......................",
                ".....................cachccc....................",
                ".............a.....ccchccccccc..................",
                "....a........h....ccccccchccccc.................",
                "....h............ccccccccccccccc................",
                ".................ccccccccchccccc................",
                "................cdddhfddddddddddc...............",
                "................cddddddddddhddddc.......a.......",
                "...............acddddddddddddddaca......h.......",
                "...............acdddddddddddhhfhca..............",
                "..............accdddddddddddddddcca.............",
                ".............aaacddddddddddddhddcaaa............",
                ".............aabcdddddddddddddddcbaa............",
                ".............aabcddaaaaaaaaaaahdcbaa............",
                "............aabbhccaaaaaaaaaaacccbbaa...........",
                "............aabbbfgfaaaaaaafgfchbbbaa...........",
                "............aabbbfffaafgfaafffccfgfaa...........",
                "............aabbbfffaafffaafffcbfffaa...........",
                "............aabbbbbaaafffaaaaabbfffaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "...........aabbbbbbaaaaaaaaaaabbbbbbaa..........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbhghghghghbbbbbbaa...........",
                "............aabbbbbbhhhhhhhhhbbbbbbaa...........",
                ".............aabbbbbhhhhhhhhhbbbbbaa............",
                ".............aabbbbbbbbbbbbbbbbbbbaa............",
                "............caaabbcbbbbbcbbbbbcbbaaac...........",
                "............c.aabbcbbbbbhbbbbbcbbaa.c...........",
                "............c..aabcbbbbbacbbbbcbaa..c...........",
                "...........c...aaacbbbbbbhbbbcbaaa..c...........",
                "...........h....aacbbbbbbcbbbcaaa...c...........",
                "...........c.....acaabbbbahbacaa....c...........",
                "...........c......acaaaabacaaca.....ac..........",
                "..........ac......acaaaaaaahac......ac..........",
                "..........ac......ac....a.acac......ac..........",
                "..........c.......ac......ach.......ac..........",
                "..........c.......ac......a.c.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "........................a.......................",
                "...............a........h.......................",
                "......a........h.....ccccccc....................",
                "......h............cccchcccccc..................",
                "..................ccccccccccccc.................",
                ".................ccccccchccccccc................",
                ".................ccchfcccccccccc..........a.....",
                "................cddddddddhddddddca........h.....",
                "................cdddddddddddddddch..............",
                "...............acdddddddddhddhfdca..............",
                "...............acdddddddddddddddca..............",
                "..............accddddddddddhddddcca.............",
                ".............aaacdddddddddddddddcaaa............",
                ".............aabcdddddddddddhdddcbaa............",
                ".............aabcddaaaaaaaaaaaddcbaa............",
                "............aabbcccaaaaaaaaaaacccbbaa...........",
                "............aabbbfgfaaaaaaafgfccbbbaa...........",
                "............aabbbfffaafgfaafffhcfgfaa...........",
                "............aabbbfffaafffaafffcbfffaa...........",
                "............aabbbbbaaafffaaaaabbfffaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "...........aabbbbbbaaaaaaaaaaabbbbbbaa..........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbhghghghghbbbbbbaa...........",
                "............aabbbbbbhhhhhhhhhbbbbbbaa...........",
                ".............aabbbbbhhhhhhhhhbbbbbaa............",
                ".............aabbbbbbbbbbbbbbbbbbbaa............",
                "............caaabbcbbbbbcbbbbbcbbaaac...........",
                "............c.aabbcbbbbbcbbbbbcbbaa.c...........",
                "...........ac..aabcbbbbbbcbbbacbaa..c...........",
                "...........c...aaacbbbbbbcbbbcbaaa..c...........",
                "...........c....aacbbbbbbacbbcaaa...c...........",
                "...........c.....aacabbbbacbacaa....ac..........",
                "..........ac......acaaaabaacaca.....ac..........",
                "..........c.......acaaaaaaacc.......ac..........",
                "..........c.......ac....a.a.c.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................c.......................",
                ".....................cccccac....................",
                ".................a.ccccccchccc..................",
                "........a........hcchcccccccccc.................",
                "........h........ccccccccccccccc................",
                ".................cccchcccccccccc................",
                "................cdddddddddddddddc...............",
                "....a...........cdddddhdddddddddc...............",
                "....h..........acdddhfdddddddhfdca.a............",
                "...............acddddddhddddddddca.h............",
                "..............accdddddddddddddddcca.............",
                ".............aaacdddddddhdddddddcaaa............",
                ".............aabcdddddddddddddddcbaa............",
                ".............aabcddaaaaaaaaaaaddcbaa............",
                "............aabbcccaaaaaaaaaaacccbbaa...........",
                "............aabbbfgfaaaaaaafgfccbbbaa...........",
                "............aabbbfffaafgfaafffccfgfaa...........",
                "............aabbbfffaafffaafffcbfffaa...........",
                "............aabbbbbaaafffaaaaabbfffaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "...........aabbbbbbaaaaaaaaaaabbbbbbaa..........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbhghghghghbbbbbbaa...........",
                "............aabbbbbbhhhhhhhhhbbbbbbaa...........",
                ".............aabbbbbhhhhhhhhhbbbbbaa............",
                ".............aabbbbbbbbbbbbbbbbbbbaa............",
                "............caaabbcbbbbbcbbbbbcbbaaac...........",
                "............c.aabbcbbbbbcbbbbbcbbaa.c...........",
                "............c..aabcbbbbbacbbbbcbaa..c...........",
                "...........c...aaacbbbbbbcbbbcbaaa..c...........",
                "...........c....aacbbbbbbcbbbcaaa...c...........",
                "...........c.....acaabbbbacbacaa....c...........",
                "...........c......acaaaabacaaca.....ac..........",
                "..........ac......acaaaaaaacac......ac..........",
                "..........ac......ac....a.acac......ah..........",
                "..........c.......ac......acc.......ac..........",
                "..........c.......ac......a.c.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "........................c.......................",
                ".....................ccccccc....................",
                "...................ccccccccccc..................",
                "..................ccccccccccacc.................",
                ".................hcacccccccchccc................",
                "..........a......cchcccccccccccc................",
                "..........h.....cdhdddddddddddddc...............",
                "................cdddddddddddddddc...............",
                "...............acddhhfddddddddddca..............",
                "......a........acdddddddddddddddca..............",
                "......h.......accdddhdddddddddddcca..a..........",
                ".............aaacddddddddddddhfdcaaa.h..........",
                ".............aabcddddhddddddddddcbaa............",
                ".............aabcddaaaaaaaaaaaddcbaa............",
                "............aabbcccaaaaaaaaaaacccbbaa...........",
                "............aabbbfgfaaaaaaafgfccbbbaa...........",
                "............aabbbfffaafgfaafffccfgfaa...........",
                "............aabbbfffaafffaafffcbfffaa...........",
                "............aabbbbbaaafffaaaaabbfffaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "...........aabbbbbbaaaaaaaaaaabbbbbbaa..........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbaaaaaaaaaaabbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbbbbbbbbbbbbbbbbaa...........",
                "............aabbbbbbhghghghghbbbbbbaa...........",
                "............aabbbbbbhhhhhhhhhbbbbbbaa...........",
                ".............aabbbbbhhhhhhhhhbbbbbaa............",
                ".............aabbbbbbbbbbbbbbbbbbbaa............",
                "............caaabbcbbbbbcbbbbbcbbaaac...........",
                "............c.aabbcbbbbbcbbbbbhbbaa.c...........",
                "............c..aabcbbbbbacbbbbcbaa..c...........",
                "...........ac..aaacbbbbbbcbbbacaaa..c...........",
                "...........c....aacbbbbbbcbbbcaaa...c...........",
                "...........c.....acaabbbbacbacaa....c...........",
                "...........c......haaaaabacaaca.....c...........",
                "...........c......acaaaaaacaac......ac..........",
                "..........ac......ah....a.c.ac......ac..........",
                "..........ac......ac......acac......ac..........",
                "..........c.......ac......acc.......ac..........",
                "..........c.......ac......acc.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................e.......................",
                "....................eeeeeeeee.a.................",
                "..................eeeaeeeeeeeeh.................",
                "............a...eeeeehccccceeeeee...............",
                "............h..eeeeccccccccccceeee..............",
                "..............eeeeccccccccccccceeee.............",
                ".............eeeeddddddddddddddheeee............",
                "........a....eeechddhfddddddddddceee............",
                "........h...eeeacdddddddddddddddhaeee..a........",
                "............ee.acdhdddddddddddddca.ee..h........",
                "...........eeeaccddddddddddddhfdchaeee..........",
                "...........eeaaacddhddddddddddddcaaaee..........",
                "..........eeeaabcdddddddddddddddcbaaeee.........",
                "..........ee.aabcddaaaaaaaaaaaddcbaa.ee.........",
                "..........eeaabbcccaaaaaaaaaaacccbbaaee.........",
                "..........eeaabbbhghaaaaaaahghccbbbaaee.........",
                "..........eeaabbbhhhaahghaahhhcchghaaee.........",
                "..........eeaabbbhhhaahhhaahhhcbhhhaaee.........",
                ".........eeeaabbbbbaaahhhaaaaabbhhhaaeee........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeabbbbbbaaaaaaaaaaabbbbbbaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbbbbbbbbbbbbbbbbbaaee.........",
                "..........eeeabbbbbbbbbbbbbbbbbbbbbaeee.........",
                "...........eeabbbbbbhghghghghbbbbbbaee..........",
                "...........eeebbbbbbhhhhhhhhhbbbbbbeee..........",
                "............eeabbbbbhhhhhhhhhbbbbbaee...........",
                "............eeebbbbbbbbbbbbbbbbbbbeee...........",
                "............ceeebbcbbbbbcbbbbbcbbeeec...........",
                "............ceeeebcbbbbbcbbbbbcbeeeec...........",
                "............c.eeeecbbbbbacbbbbceeee.c...........",
                "...........c...eeeebbbbbbcbbbceeee..c...........",
                "...........c....eeeeeebbbcbeeeeee...c...........",
                "...........c.....aeeeeeeeeeeeeea....c...........",
                "...........c......aceeeeeeeeeca.....ac..........",
                "..........ac......acaaaaeaacac......ac..........",
                "..........ac......ac....a.acac......ac..........",
                "..........c.......ac......acc.......ac..........",
                "..........c.......ac......a.c.......ac..........",
                ".........ac.......ah.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................a...............",
                ".......................ae.......h...............",
                "..............a.....eeeheeeee...................",
                "..............h...eeeeeeeeeeeee.................",
                "................eeeeeeccccceeeeee...............",
                "...............eeeeccccccccccceeee..............",
                "..........a...eeeeccccccccccchceeee.............",
                "..........h..eeeedddhfdddddddhfdeeee.....a......",
                ".............eeecdddddddddddddhdceee.....h......",
                "............eeeahdddddddddddddddcaeee...........",
                "............ee.acddddddddddddddhca.ee...........",
                "...........eeeacchddddddddddddddccaeee..........",
                "...........eeaaacdddddddddddddddhaaaee..........",
                "..........eeeaabcdhdddddddddddddcbaaeee.........",
                "..........ee.aabcddaaaaaaaaaaaddcbaa.ee.........",
                "..........eeaabbcccaaaaaaaaaaacccbbaaee.........",
                "..........eeaabbbhghaaaaaaahghccbbbaaee.........",
                "..........eeaabbbhhhaahghaahhhcchghaaee.........",
                "..........eeaabbbhhhaahhhaahhhcbhhhaaee.........",
                ".........eeeaabbbbbaaahhhaaaaabbhhhaaeee........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeabbbbbbaaaaaaaaaaabbbbbbaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbbbbbbbbbbbbbbbbbaaee.........",
                "..........eeeabbbbbbbbbbbbbbbbbbbbbaeee.........",
                "...........eeabbbbbbhghghghghbbbbbbaee..........",
                "...........eeebbbbbbhhhhhhhhhbbbbbbeee..........",
                "............eeabbbbbhhhhhhhhhbbbbbaee...........",
                "............eeebbbbbbbbbbbbbbbbbbbeee...........",
                "............heeebbcbbbbbcbbbbbcbbeeec...........",
                "............ceeeebcbbbbbcbbbbbcbeeeec...........",
                "...........ac.eeeecbbbbbbcbbbaceeee.c...........",
                "...........c...eeeebbbbbbcbbbceeee..c...........",
                "...........c....eeeeeebbbaceeeeee...c...........",
                "...........c.....aeeeeeeeeeeeeea....ac..........",
                "..........ac......aceeeeeeeeeca.....ac..........",
                "..........c.......acaaaaeaacc.......ac..........",
                "..........c.......ac....a.a.c.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................e.......................",
                "....................eeeeeeeee.....a.............",
                "..................eeeeeeeaeeeee...h.............",
                "................aeeeeeccchceeeeee...............",
                "...............eheecccccchcccceeee..............",
                "..............eeeeccccccccccccceeee.............",
                ".............eeeedddhfddddhdddddeeee............",
                "............aeeecdddddddddddddddceee............",
                "............heeacddddddddddhddddcaeee......a....",
                "............ee.acddddddddddddhfdca.ee......h....",
                "...........eeeaccdddddddddddhdddccaeee..........",
                "...........eeaaacdddddddddddddddcaaaee..........",
                "..........eeeaabcddddddddddddhddcbaaeee.........",
                "..........ee.aabcddaaaaaaaaaaaddcbaa.ee.........",
                "..........eeaabbcccaaaaaaaaaaahccbbaaee.........",
                "..........eeaabbbhghaaaaaaahghccbbbaaee.........",
                "..........eeaabbbhhhaahghaahhhchhghaaee.........",
                "..........eeaabbbhhhaahhhaahhhcbhhhaaee.........",
                ".........eeeaabbbbbaaahhhaaaaabbhhhaaeee........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeabbbbbbaaaaaaaaaaabbbbbbaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbbbbbbbbbbbbbbbbbaaee.........",
                "..........eeeabbbbbbbbbbbbbbbbbbbbbaeee.........",
                "...........eeabbbbbbhghghghghbbbbbbaee..........",
                "...........eeebbbbbbhhhhhhhhhbbbbbbeee..........",
                "............eeabbbbbhhhhhhhhhbbbbbaee...........",
                "............eeebbbbbbbbbbbbbbbbbbbeee...........",
                "............ceeebbcbbbbbcbbbbbcbbeeec...........",
                "............ceeeebcbbbbbcbbbbbcbeeeec...........",
                "............c.eeeecbbbbbacbbbbceeee.c...........",
                "...........c...eeeebbbbbbcbbbceeee..c...........",
                "...........c....eeeeeebbbhbeeeeee...c...........",
                "...........h.....aeeeeeeeeeeeeea....c...........",
                "...........c......aceeeeeeeeeca.....ac..........",
                "..........ac......acaaaaeaacac......ac..........",
                "..........ac......ac....a.ahac......ac..........",
                "..........c.......ac......acc.......ac..........",
                "..........c.......ac......a.h.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "........................e.......................",
                "....................eeeeeeeee...................",
                "..................eeeeeeeeeeeee.................",
                "................eeeeeeccccceeeeee...a...........",
                "...............eeeeccccccccacceeee..h...........",
                "..............eeeeaccchcccchccceeee.............",
                ".............eeeedhdddddddddddddeeee............",
                ".............eeecddddddhddddddddceee............",
                "............eeeacdddddddddddddddcaeee...........",
                "............eeaacdddhfddhdddddddca.ee...........",
                ".....a.....eeehccdddddddddddddddccaeee..........",
                ".....h.....eeaaacddddddddhddddddcaaaee..........",
                "..........eeeaabcddddddddddddhfdcbaaeee.........",
                "..........ee.aabcddaaaaaaaaaaaddcbaa.ee.........",
                "..........eeaabbcccaaaaaaaaaaacccbbaaee.........",
                "..........eeaabbbhghaaaaaaahghccbbbaaee.........",
                "..........eeaabbbhhhaahghaahhhcchghaaee.........",
                "..........eeaabbbhhhaahhhaahhhcbhhhaaee.........",
                ".........eeeaabbbbbaaahhhaaaaabbhhhaaeee........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeabbbbbbaaaaaaaaaaabbbbbbaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbaaaaaaaaaaabbbbbaaee.........",
                "..........eeaabbbbbbbbbbbbbbbbbbbbbaaee.........",
                "..........eeeabbbbbbbbbbbbbbbbbbbbbaeee.........",
                "...........eeabbbbbbhghghghghbbbbbbaee..........",
                "...........eeebbbbbbhhhhhhhhhbbbbbbeee..........",
                "............eeabbbbbhhhhhhhhhbbbbbaee...........",
                "............eeebbbbbbbbbbbbbbbbbbbeee...........",
                "............ceeebbcbbbbbcbbbbbcbbeeec...........",
                "............ceeeebcbbbbbcbbbbbcbeeeec...........",
                "............c.eeeecbbbbbacbbbbceeee.c...........",
                "...........ac..eeeebbbbbbcbbbaeeee..c...........",
                "...........c....eeeeeebbbcbeeeeee...h...........",
                "...........c.....aeeeeeeeeeeeeea....c...........",
                "...........c......caeeeeeeeeeca.....c...........",
                "...........c......acaaaaeacaac......ac..........",
                "..........ac......ac....a.c.ac......ac..........",
                "..........ac......ac......acac......ac..........",
                "..........h.......ac......acc.......ac..........",
                "..........c.......ac......acc.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........ac.......ac.......ac.......ac..........",
                ".........a........a........a........a...........",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                "................................................",
                "................................................",
                "...............................a................",
                "......................a........h................",
                ".............a........h.........................",
                "....a........h..................................",
                "....h...........................................",
                "..................hf............................",
                "................................................",
                "........................................a.......",
                ".............................hf.........h.......",
                "..................h...d...d...d...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadccchcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaaccccccccccccccccc......c......",
                "...bfffbbbbbaaaaaaaccchccccccccccccaa...c.......",
                "...bfffbbbbbaaaaaacccccccccccccccccaaa.c........",
                "...bbbbbbbbbaaaaaaccccchcccccccccccbbac.........",
                "...bbbbbbbbbaaaaaacccccccccccccccccbbcaa........",
                ".....ghghghghaaaaccccccchccccccccccbbbaa........",
                ".....hhhhhhhhaaccccccccccccccccccccbbbbaa.......",
                "...........aabbcccccccccchcccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaabaaaa...ab........",
                "..............b...aaaaabaaaaaaaba......b........",
                "..............b.......ab.a.....b.......ab.......",
                "..............b........b.......ab.......ab......",
                "..............b........b........b.......ab......",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab........ab.......ab....",
                "..............ab.......ab........ab.......a.b...",
                "..............ab........ab.......a.b.......ab...",
                "..............ab........ab........ab.......a.b..",
                "..............a.........a.........a.........a...",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                ".................................a..............",
                "........................a........h..............",
                "...............a........h.......................",
                "......a........h................................",
                "......h.........................................",
                "................................................",
                "..................hf............................",
                "..........................................a.....",
                "..........................................h.....",
                ".............................hf.................",
                "..................d...d...d...d...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...d...d...h.........c....",
                ".....aaaaaaaaaaaadchcdcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaacccccccccccccccch......c......",
                "...bfffbbbbbaaaaaaachccccccccccccccaa...c.......",
                "...bfffbbbbbaaaaaacccccccccccccccccaaa.c........",
                "...bbbbbbbbbaaaaaaccchcccccccccccccbbac.........",
                "...bbbbbbbbbaaaaaacccccccccccccccccbbcaa........",
                ".....ghghghghaaaaccccchccccccccccccbbbaa........",
                ".....hhhhhhhhaaccccccccccccccccccccbbbbaa.......",
                "...........aabbcccccccchcccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaabaaaa...b.........",
                ".............ab...aaaabaaaaaaabaa......b........",
                ".............b........b..a....ab.......b........",
                ".............b........b.......ab.......ab.......",
                ".............b........b.......ab.......ab.......",
                "............ab.......ab........b........b.......",
                "............ab.......ab........b........ab......",
                "............b........ab........ab.......ab......",
                "............b........ab........ab.......a.b.....",
                "...........ab........ab........ab........ab.....",
                "...........a.........a.........a.........a......",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "...................................a............",
                "..........................a........h............",
                ".................a........h.....................",
                "........a........h..............................",
                "........h.......................................",
                "................................................",
                "................................................",
                "....a.............hf.........hf.................",
                "....h...........................................",
                "..................d...d...d...d...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...h...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........h...",
                ".....aaaaaaaaaaaad...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaaccccccccccccchccc......c......",
                "...bfffbbbbbaaaaaaaccccccccccccccccaa...c.......",
                "...bfffbbbbbaaaaaacccccccccccccchccaaa.c........",
                "...bbbbbbbbbaaaaaahccccccccccccccccbbac.........",
                "...bbbbbbbbbaaaaaaccccccccccccccchcbbcaa........",
                ".....ghghghghaaaacchcccccccccccccccbbbaa........",
                ".....hhhhhhhhaaccccccccccccccccccchbbbbaa.......",
                "...........aabbccccchccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaabaaaa...ab........",
                "..............b...aaaaabaaaaaaaba......b........",
                "..............b.......ab.a.....b.......ab.......",
                "..............b........b.......ab.......ab......",
                "..............b........b........b.......ab......",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab........ab.......ab....",
                "..............ab.......ab........ab.......a.b...",
                "..............ab........ab.......a.b.......ab...",
                "..............ab........ab........ab.......a.b..",
                "..............a.........a.........a.........a...",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                ".....................................a..........",
                "............................a........h..........",
                "...................a........h...................",
                "..........a........h............................",
                "..........h.....................................",
                "..................hf............................",
                "................................................",
                "......a.........................................",
                "......h...........d...d...d..hf...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcccdc.......h.....",
                "...bbbbbbbbbaaaaaacccccccccchcccccc......c......",
                "...bfffbbbbbaaaaaaaccccccccccccccccaa...c.......",
                "...bfffbbbbbaaaaaaccccccccccchcccccaaa.c........",
                "...bbbbbbbbbaaaaaacccccccccccccccccbbac.........",
                "...bbbbbbbbbaaaaaacccccccccccchccccbbcaa........",
                ".....ghghghghaaaaccccccccccccccccccbbbaa........",
                ".....hhhhhhhhaacccccccccccccccchcccbbbbaa.......",
                "...........aabbcchcccccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaaabaaa....b........",
                "..............ab..aaaaabaaaaaaaba......ab.......",
                "...............b.......b.a......b.......b.......",
                "...............b........b.......ab.......b......",
                "...............ab.......b........b.......ab.....",
                "...............ab.......ab.......ab.......ab....",
                "................b........b........ab.......ab...",
                "................ab.......ab.......ab........ab..",
                "................ab.......ab........ab.......ab..",
                "................ab........ab.......a.b.......ab.",
                ".................ab.......ab........ab........ab",
                ".................ab........ab.......a.b.......a.",
                ".................a.........a.........a.........a",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                ".......................................a........",
                "..............................a........h........",
                ".....................a........h.................",
                "............a........h..........................",
                "............h...................................",
                "................................................",
                "..................hf............................",
                "........a.......................................",
                "........h.......................................",
                "..................d...d...d..hf...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...h...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaacccccccchcccccccc......c......",
                "...bhhhbbbbbaaaaagacccgccccgcccccccaa...c.......",
                "...bhhhbbbbbaaaaagccccgccccgcccccccaaa.c........",
                "...bbbbbbbbbaaaaagccccgccccgcccccccbbac.........",
                "...bbbbbbbbbaaaaagccccgccccghccccccbbcaa........",
                ".....ghghghghaaaagccccgccccgcccccccbbbaa........",
                ".....hhhhhhhhaaccgccccgccccgchcccccbbbbaa.......",
                "...........aabbhcccccccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaabaaaa...ab........",
                "..............b...aaaaabaaaaaaaba......b........",
                "..............b.......ab.a.....b.......ab.......",
                "..............b........b.......ab.......ab......",
                "..............b........b........b.......ab......",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab........ab.......ab....",
                "..............ab.......ab........ab.......a.b...",
                "..............ab........ab.......a.b.......ab...",
                "..............ab........ab........ab.......a.b..",
                "..............a.........a.........a.........a...",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                ".........................................a......",
                "................................a........h......",
                ".......................a........h...............",
                "..............a........h........................",
                "..............h.................................",
                "................................................",
                "................................................",
                "..........a.......hf.........hf.................",
                "..........h.....................................",
                "................................................",
                "..................d...d...d...d...d.............",
                "..................d...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaacccccchcccccccccc......c......",
                "...bhhhbbbbbaaaaagacccgccccgcccccccaa...c.......",
                "...bhhhbbbbbaaaaagccccgcchcgcccccccaaa.c........",
                "...bbbbbbbbbaaaaagccccgccccgcccccccbbac.........",
                "...bbbbbbbbbaaaaagccccgccchgcccccccbbcaa........",
                ".....ghghghghaaaagccccgccccgcccccccbbbaa........",
                ".....hhhhhhhhaaccgccccgccccgcccccccbbbbaa.......",
                "...........aabbccccccccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaabaaaa...b.........",
                ".............ab...aaaabaaaaaaabaa......b........",
                ".............b........b..a....ab.......b........",
                ".............b........b.......ab.......ab.......",
                ".............b........b.......ab.......ab.......",
                "............ab.......ab........b........b.......",
                "............ab.......ab........b........ab......",
                "............b........ab........ab.......ab......",
                "............b........ab........ab.......a.b.....",
                "...........ab........ab........ab........ab.....",
                "...........a.........a.........a.........a......",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "...........................................a....",
                "..................................a........h....",
                ".........................a........h.............",
                "................a........h......................",
                "................h...............................",
                "..................hf............................",
                "................................................",
                "............a...................................",
                "............h................hf.................",
                "..................d...d...d...d...d.............",
                "..................h...d...d...d...d.............",
                "...........a......d...d...d...d...d.............",
                "........aaaaaaa..d...d...d...d...d...........c..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaad...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcccdc.......c.....",
                "...bbbbbbbbbaaaaaaccchccccccccccccc......c......",
                "...bhhhbbbbbaaaaagacccgccccgcccccccaa...c.......",
                "...bhhhbbbbbaaaaagccccgccccgcccccccaaa.c........",
                "...bbbbbbbbbaaaaagccccgccccgcccccccbbac.........",
                "...bbbbbbbbbaaaaagccccghcccgcccccccbbcaa........",
                ".....ghghghghaaaagccccgccccgcccccccbbbaa........",
                ".....hhhhhhhhaaccgccccgchccgcccccccbbbbaa.......",
                "...........aabbccccccccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaabaaaa...ab........",
                "..............b...aaaaabaaaaaaaba......b........",
                "..............b.......ab.a.....b.......ab.......",
                "..............b........b.......ab.......ab......",
                "..............b........b........b.......ab......",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab.......ab.......ab.....",
                "..............ab.......ab........ab.......ab....",
                "..............ab.......ab........ab.......a.b...",
                "..............ab........ab.......a.b.......ab...",
                "..............ab........ab........ab.......a.b..",
                "..............a.........a.........a.........a...",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                ".....a..........................................",
                ".....h..............................a...........",
                "...........................a........h...........",
                "..................a........h....................",
                "..................h.............................",
                "................................................",
                "..................hf............................",
                "..............a.................................",
                "..............h...d...d...d...d...d.............",
                "..................d...d...d..hf...d.............",
                "...........a......d...d...d...h...d.............",
                "........aaaaaaa..d...d...d...d...d...........h..",
                "......aaaaaaaaaaad...d...d...d...d..........c...",
                ".....aaaaaaaaaaaah...d...d...d...d.........c....",
                ".....aaaaaaaaaaaadcccdcccdcccdcchdc.......c.....",
                "...bbbbbbbbbaaaaaahcccccccccccccccc......c......",
                "...bhhhbbbbbaaaaagacccgccccgccccchcaa...c.......",
                "...bhhhbbbbbaaaaagchccgccccgcccccccaaa.c........",
                "...bbbbbbbbbaaaaagccccgccccgcccccchbbac.........",
                "...bbbbbbbbbaaaaagcchcgccccgcccccccbbcaa........",
                ".....ghghghghaaaagccccgccccgcccccccbbbaa........",
                ".....hhhhhhhhaaccgccchgccccgcccccccbbbbaa.......",
                "...........aabbccccccccccccccccccccbbbaa........",
                "...........aabbbbbbbbbbbbbbbbbbbbbbbbbaa........",
                "............aabbbbbbbbbbbbbbbbbbbbbbbaa.........",
                ".............aaabbbbbbbbbbbbbbbbbbbaaa..........",
                "..............baaabbbbbbbbbbbbbbbaaaa.b.........",
                "..............b.aaaaaabaabaaaaabaaa....b........",
                "..............ab..aaaaabaaaaaaaba......ab.......",
                "...............b.......b.a......b.......b.......",
                "...............b........b.......ab.......b......",
                "...............ab.......b........b.......ab.....",
                "...............ab.......ab.......ab.......ab....",
                "................b........b........ab.......ab...",
                "................ab.......ab.......ab........ab..",
                "................ab.......ab........ab.......ab..",
                "................ab........ab.......a.b.......ab.",
                ".................ab.......ab........ab........ab",
                ".................ab........ab.......a.b.......a.",
                ".................a.........a.........a.........a",
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                "................................................",
                "........................g.......................",
                ".....................ciiiicc............a.......",
                "...................ccciiiicccc.a........h.......",
                "...................cccaiiicccc.h................",
                ".............a....chcchiiiccccc.................",
                "....a........h...ccccciiiicccccc................",
                "....h...........acdhfdiiiidddddca...............",
                "................acddddiiiidddddca...............",
                "...............aacdddhdddddddddcaa..............",
                "...............accdddddddddddhfcca..............",
                "..............aabcddddhddddddddcbaa.............",
                "..............aabcdddddddddddddcbaa.............",
                ".............aaabcccccchccccccccbaaa............",
                ".............aabbciiiiicccciiiiibbaa............",
                ".............aabbbiiiiichcciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbbiccccchccccbbbbaa............",
                ".............aabbbbibcccccccbbbbbbaa............",
                ".............aacbbbibbbbcbbbbbbbbcaa............",
                "............aacbbbbibbbbbbbbbbbbbbcaa...........",
                ".............acbbbbbbbbbbbbbbbbbbbca............",
                ".............habbbbbbbbbibbbbbbbbbac............",
                "............caabbbbbbbbbibbbbbbbbbaac...........",
                "...........c.aabbbbbbbbbibbbbbbbbbaa.c..........",
                "...........c.aabbbbbbbbbibbbbbbbbbaa.c..........",
                "..........c..aabbbbbbbbbbbbbbbbbbbaa..c.........",
                ".........c...aaabbcbbbcbbbcbbihbbaaa...c........",
                "........c.....aabbcbbbcbbbcbbicbbaa.....c.......",
                "........c.....aabbcbbbcbbbcbbicbbaa.....c.......",
                ".......c.......aabcbbbacbbcbbiacaa.......c......",
                "...............aaacbbbbcbacbbbbcaa..............",
                "................aahbbbbcbacbbbbca...............",
                "................aacbbbbcbacbbbaca...............",
                ".................acabbbcbacbbaac................",
                ".................caaabbaccbbaaaac...............",
                ".................c.aaaaaccaaaa.ac...............",
                ".................c...aaaccaa...ac...............",
                ".................c.....acc.....ac...............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "..........................................a.....",
                "........................g........a........h.....",
                ".....................ciiaicc.....h..............",
                "...............a...ccciihicccc..................",
                "......a........h...ccciiiicccc..................",
                "......h...........cccciiiiccccc.................",
                ".................chhfciiiicccccc................",
                "................acddddiiiidddddca...............",
                "................acdhddiiiidddddca...............",
                "...............aacdddddddddddhfcaa..............",
                "...............accddhddddddddddcca..............",
                "..............aabcdddddddddddddcbaa.............",
                "..............aabcdddhdddddddddcbaa.............",
                ".............aaabcccccccccccccccbaaa............",
                ".............aabbciiiiicccciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbiiiiihccciiiiibbaa............",
                ".............aabbbbcccccccccccbbbbaa............",
                ".............aabbbbbbccchcccbibbbbaa............",
                ".............aacbbbbbbbbcbbbbibbbcaa............",
                "............aacbbbbibbbbbbbbbibbbbcaa...........",
                ".............acbbbbibbbbbbbbbibbbbca............",
                ".............cabbbbibbbbbbbbbbbbbbac............",
                "............haabbbbibbbbbbbbbbbbbbaac...........",
                "...........c.aabbbbbbbbbbbbbbbbbbbaa.c..........",
                "...........c.aabbbbbbbbbibbbbbbbbbaa.c..........",
                "..........c..aabbbbbbbbbibbbbbbbbbaa..c.........",
                ".........c...aaabbcbbbcbibcbbbcbbaaa...c........",
                "........c.....aabbcbbbcbibcbbbcbbaa.....c.......",
                "........c.....aabbcbbbcbbbcbbbcbbaa.....c.......",
                ".......c.......aabcbbbacbbcbbbacaa.......c......",
                "...............aaacbbbbcbacbbbbcaa..............",
                "................aacbbbbcbacbbbbha...............",
                "................aacbbbbcbacbbbaca...............",
                ".................caabbbaccbbbaaah...............",
                ".................caaabbaccbbaaaac...............",
                ".................c.aaaaaccaaaa.ac...............",
                "................ac...aaaacaa....c...............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................g.......................",
                "....a................ciiiich....................",
                "....h..............ccciiiicccc.....a............",
                "...................ccciiiiachc.....h............",
                ".................acccciiiihcccc.................",
                "........a........hcccciiiiccchcc................",
                "........h.......acddddiiiidddddca...............",
                "................acddddiiiiddddhca...............",
                "...............aacdhfddddddddhfcaa..............",
                "...............accdddddddddddddhca..............",
                "..............aabhdddddddddddddcbaa.............",
                "..............aabcdddddddddddddcbaa.............",
                ".............aaabchcccccccccccccbaaa............",
                ".............aabbciiiiicccciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbbchcccccccccbbbbaa............",
                ".............aabbbbbbcccccccbbbbbbaa............",
                ".............aacbbbbbbbbcbbbbbbbbcaa............",
                "............aacbbbbbbbbbbbbbbbbbbbcaa...........",
                ".............acbbbbbbbbbbbbbbibbbbca............",
                ".............cabbbbbbbbbbbbbbibbbbac............",
                "............caabbbbibbbbbbbbbibbbbaac...........",
                "...........c.aabbbbibbbbbbbbbibbbbaa.c..........",
                "...........c.aabbbbibbbbbbbbbbbbbbaa.c..........",
                "..........h..aabbbbibbbbbbbbbbbbbbaa..c.........",
                ".........c...aaabbcbbbcbbbcbbbcbbaaa...c........",
                "........c.....aabbcbbbcbibcbbbcbbaa.....h.......",
                "........c.....aabbcbbbcbibhbbbcbbaa.....c.......",
                ".......c.......aabcbbbacibcbbbacaa.......h......",
                "...............aaacbbbbciacbbbbcaa..............",
                "................aacbbbbcbacbbbbca...............",
                "................aacbbbbcbacbbbaca...............",
                ".................acabbbcbacbbaac................",
                ".................caaabbaccbbaaaac...............",
                ".................c.aaaaaccaaaa.ac...............",
                ".................c...aaaccaa...ac...............",
                ".................c.....acc.....ac...............",
                "................ac......ac......ac..............",
                "................ah......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "........................g.......................",
                ".....................ciiiicc....................",
                "...................ccciiiicccc..................",
                "......a............ccciiiicccc..................",
                "......h...........cccciiiiccccc......a..........",
                ".................ccccciiiiccaccc.....h..........",
                "................acdaddiiiihdhddca...............",
                "..........a.....acdhddiiiidddddca...............",
                "..........h....aacdhfddddddhdddcaa..............",
                "...............accdddddddddddddcca..............",
                "..............aabcddddddddddhddcbaa.............",
                "..............aabcdddddddddddhfcbaa.............",
                ".............aaabcccccccccccchccbaaa............",
                ".............aabbciiiiicccciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbiiiiicccciiiiibbaa............",
                ".............aabbbbcccccccccccbbbbaa............",
                ".............aabbbbbbcccccccbbbbbbaa............",
                ".............aacbbbbbbbbibbbbbbbbcaa............",
                "............aacbbbbbbbbbibbbbbbbbbcaa...........",
                ".............acbbbbbbbbbibbbbbbbbbca............",
                ".............cabbbbbbbbbibbbbbbbbbac............",
                "............caabbbbbbbbbbbbbbbbbbbaac...........",
                "...........c.aabbbbbbbbbbbbbbibbbbaa.c..........",
                "...........c.aabbbbbbbbbbbbbbibbbbaa.c..........",
                "..........c..aabbbbibbbbbbbbbibbbbaa..c.........",
                ".........c...aaabbcibbcbbbcbbicbbaaa...c........",
                "........c.....aabbcibbhbbbcbbbcbbaa.....c.......",
                "........h.....aabbcibbcbbbcbbbcbbaa.....c.......",
                ".......c.......aabcbbbahbbcbbbacaa.......c......",
                "...............aabcbbbacbbcbbbacaa..............",
                "................aacbbbbcbacbbbbca...............",
                "................aacbbbbcbacbbbaca...............",
                ".................acabbbcbacbbaac................",
                ".................acaabbcbacbaaac................",
                ".................c.aaaaaccaaaa.ac...............",
                ".................c...aaaccaa...ac...............",
                ".................c.....acc.....ac...............",
                ".................c.....acc.....ac...............",
                "................ac......ac......c...............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "........................e.......................",
                "....................eeeeeeeee...................",
                "........a.........eeeeeeeeeeeee.................",
                "........h........eeeeeeiiieeeeee.......a........",
                "................eeeecciiiiccceaee......h........",
                "...............eeeeccaiiiiccccheee..............",
                "............a.eeecccchiiiicccccceee.............",
                "............h.eeecddddiiiidddddceee.............",
                ".............eeeacdhfdiiiidddddcaeee............",
                ".............eeaacdddddddddddddcaaee............",
                "............eeeaccddddddddhddddccaeee...........",
                "............eeaabcdddddddddddhfcbaaee...........",
                "...........eeeaabcdddddddddhdddcbaaeee..........",
                "...........eeaaabcccccccccccccccbaaaee..........",
                "...........eeaabbciiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbbiccccccccccbbbbaaee..........",
                "...........eeaabbbbibcccccccbbbbbbaaee..........",
                "..........eeeaacbbbibbbbcbbbbbbbbcaaeee.........",
                "...........eeacbbbbibbbbbbbbbbbbbbcaee..........",
                "...........eeacbbbbbbbbbbbbbbbbbbbcaee..........",
                "...........eecabbbbbbbbbibbbbbbbbbacee..........",
                "...........eeaabbbbbbbbbibbbbbbbbbaaee..........",
                "...........eeaabbbbbbbbbibbbbbbbbbaaee..........",
                "...........eeaabbbbbbbbbibbbbbbbbbaaee..........",
                "..........ceeeabbbbbbbbbbbbbbbbbbbaeeec.........",
                ".........c..eeaabbcbbbcbbbcbbicbbaaee..c........",
                "........c...eeeabbcbbbcbbbcbbicbbaeee...c.......",
                "........c....eeabbcbbbcbbbcbbicbbaee....c.......",
                ".......h.....eeeabcbbbacbbcbbiacaeee.....c......",
                "..............eeeacbbbbcbacbbbbceee.............",
                "..............eeeacbbbbcbacbbbbceee.............",
                "...............eeeebbbbhbacbbbeeee..............",
                "................eeeebbbcbacbbeeee...............",
                ".................eeeeeeahceeeeeec...............",
                ".................ceeeeeeeeeeeeeac...............",
                ".................c..eeeeeeeee..ac...............",
                ".................c.....aec.....ac...............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "..........a.............e.......................",
                "..........h.........eeeeeeeee............a......",
                "..................eeeeeeeeeeeee.a........h......",
                ".................eeeeeeaiieeeeeeh...............",
                "..............a.eeeeccihiiccceeee...............",
                "..............heeeeccciiiicccceeee..............",
                "..............eeeccccciiiicccccceee.............",
                "..............eeecdhfdiiiidddhfceee.............",
                ".............eeeacddddiiiidddddcaeee............",
                ".............eeaacddddddhddddddcaaee............",
                "............eeeaccdddddddddddddccaeee...........",
                "............eeaabcdddddddhdddddcbaaee...........",
                "...........eeeaabcdddddddddddddcbaaeee..........",
                "...........eeaaabccccccccchcccccbaaaee..........",
                "...........eeaabbciiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbbccccccccchcbbbbaaee..........",
                "...........eeaabbbbbbcccccccbibbbbaaee..........",
                "..........eeeaacbbbbbbbbcbbbbibbbcaaeee.........",
                "...........eeacbbbbibbbbbbbbbibbbbcaee..........",
                "...........eeacbbbbibbbbbbbbbibbbbcaee..........",
                "...........eecabbbbibbbbbbbbbbbbbbacee..........",
                "...........eeaabbbbibbbbbbbbbbbbbbaaee..........",
                "...........eeaabbbbbbbbbbbbbbbbbbbaaee..........",
                "...........eeaabbbbbbbbbibbbbbbbbbaaee..........",
                "..........ceeeabbbbbbbbbibbbbbbbbbaeeec.........",
                ".........c..eeaabbcbbbcbibcbbbcbbaaee..c........",
                "........c...eeeabbcbbbcbibcbbbcbbaeee...c.......",
                "........c....eeabbcbbbcbbbcbbbcbbaee....c.......",
                ".......c.....eeeabcbbbacbbcbbbacaeee.....c......",
                "..............eeeacbbbbcbacbbbbceee.............",
                "..............eeeacbbbbcbacbbbbceee.............",
                "...............eeeebbbbcbacbbbeeee..............",
                "................eeeebbbaccbbbeeee...............",
                ".................eeeeeeacceeeeeec...............",
                ".................ceeeeeeeeeeeeeac...............",
                "................ac..eeeeeeeee...c...............",
                "................ac......ec......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "........................e.......................",
                "....................eeeeeeeee...................",
                "............a.....eeeeeeeeeeeee.................",
                "............h....eeeeeeiiieeeeee...........a....",
                "................eeeecciiiiccceeee.a........h....",
                "...............eeeeccciiiacccceeeeh.............",
                "..............eeacchcciiihcccccceee.............",
                "..............eehcdhfdiiiidddddceee.............",
                ".............eeeacddhdiiiidddddcaeee............",
                ".............eeaacdddddddddddddcaaee............",
                "............eeeaccdddhdddddddhfccaeee...........",
                "............eeaabcdddddddddddddcbaaee...........",
                "...........eeeaabcddddhddddddddcbaaeee..........",
                "...........eeaaabcccccccccccccccbaaaee..........",
                "...........eeaabbciiiiihccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiichcciiiiibbaaee..........",
                "...........eeaabbbbcccccccccccbbbbaaee..........",
                "...........eeaabbbbbbcccchccbbbbbbaaee..........",
                "..........eeeaacbbbbbbbbcbbbbbbbbcaaeee.........",
                "...........eeacbbbbbbbbbbbbbbbbbbbcaee..........",
                "...........eeacbbbbbbbbbbbbbbibbbbcaee..........",
                "...........eecabbbbbbbbbbbbbbibbbbacee..........",
                "...........eeaabbbbibbbbbbbbbibbbbaaee..........",
                "...........eeaabbbbibbbbbbbbbibbbbaaee..........",
                "...........eeaabbbbibbbbbbbbbbbbbbaaee..........",
                "..........ceeeabbbbibbbbbbbbbbbbbbaeeec.........",
                ".........c..eeaabbcbbbcbbbcbbbcbbaaee..c........",
                "........c...eeeabbcbbbcbibcbbbhbbaeee...c.......",
                "........c....eeabbcbbbcbibcbbbcbbaee....c.......",
                ".......c.....eeeabcbbbacibcbbbahaeee.....c......",
                "..............eeeacbbbbciacbbbbceee.............",
                "..............eeeacbbbbcbacbbbbceee.............",
                "...............eeeebbbbcbacbbbeeee..............",
                "................eeeebbbcbacbbeeee...............",
                ".................eeeeeeacceeeeeec...............",
                ".................ceeeeeeeeeeeeeac...............",
                ".................c..eeeeeeeee..ac...............",
                ".................c.....aec.....ac...............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "....................eeeeeeeee...................",
                "..................eeeeeeeeeeeee.................",
                ".................eeeeeeiiieeeeee................",
                "..............a.eeeecciiiiccceeee...............",
                ".....a........heeeeccciiiicccceeee..............",
                ".....h........eeeccccciiiicccchceee.a...........",
                "..............eeecddddiiiidadddceee.h...........",
                ".............eeeacadddiiiidhdddhaeee............",
                ".............eeaahhddddddddddddcaaee............",
                "............eeeaccdhfddddddddddchaeee...........",
                "............eeaabchddddddddddddcbaaee...........",
                "...........eeeaabcdddddddddddddcbaaeee..........",
                "...........eeaaabcchccccccccchfcbaaaee..........",
                "...........eeaabbciiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbiiiiicccciiiiibbaaee..........",
                "...........eeaabbbbcchccccccccbbbbaaee..........",
                "...........eeaabbbbbbcccccccbbbbbbaaee..........",
                "..........eeeaacbbbbbbbbibbbbbbbbcaaeee.........",
                "...........eeacbbbbbbbbbibbbbbbbbbcaee..........",
                "...........eeacbbbbbbbbbibbbbbbbbbcaee..........",
                "...........eecabbbbbbbbbibbbbbbbbbacee..........",
                "...........eeaabbbbbbbbbbbbbbbbbbbaaee..........",
                "...........eeaabbbbbbbbbbbbbbibbbbaaee..........",
                "...........eeaabbbbbbbbbbbbbbibbbbaaee..........",
                "..........ceeeabbbbibbbbbbbbbibbbbaeeec.........",
                ".........c..eeaabbcibbcbbbhbbicbbaaee..c........",
                "........c...eeeabbcibbcbbbcbbbcbbaeee...c.......",
                "........c....eeabbcibbcbbbcbbbcbbaee....c.......",
                ".......c.....eeeabcbbbacbbcbbbacaeee.....c......",
                "..............eeebcbbbacbbcbbbaceee.............",
                "..............eeeacbbbbcbacbbbbceee.............",
                "...............eeeebbbbcbacbbbeeee..............",
                "................eeeebbbcbacbbeeee...............",
                ".................eeeeeecbaeeeeee................",
                ".................ceeeeeeeeeeeeeac...............",
                ".................c..eeeeeeeee..ac...............",
                ".................h.....aec.....ac...............",
                ".................c.....acc.....ah...............",
                "................ac......ac......c...............",
                "................ac......ac......ah..............",
                "................ac......ac......ac..............",
                "................ac......ac......ac..............",
                "................a.......a.......a...............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                ".....f..................a...............a.......",
                "................aaaaaaaacaaaaaaaa.......h.......",
                ".............aaaccccccafccccccchcaaa............",
                "...........aaacccccccchcccccccccccccaa..........",
                "....a.....agchcccccchfcchccccccccccccca..f......",
                "....h...aahcccccccccccccccccccccfccccccaa.......",
                "........acdddddddddddddddhgddddddddddddca.......",
                ".......aacdhddfdddfddddddddddhfddddddddcaa......",
                ".......accddgdddddddddddddhddddddddddddcca......",
                "......aaacddhdddddddddddddddddddfddddddcaaa.....",
                ".......aaccccccccccccccccgchccccccccccccaa......",
                ".......aaaccchcccccfcccccccccccccccccccaaa......",
                "........aaaccccccccccccccccchcccccccccaaa.......",
                "........aaaaachcccccccccccccccccccccaaaaa.......",
                "..........aaaaaaccccccccccccchcccaaaaaa.........",
                "...........aaaaaaaaaaaaacaaaaaaaaaaaaa..........",
                ".............aaaaaffffaaaaaffffaaaaa............",
                "................aaffffaaaaaffffaa...............",
                "..................ffffddaddffff.................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "...................aaagagagaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "............c....c.aahddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........ac....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........ac.....c......hac.....c......c........",
                "..........h......ac.....ac......ac.....ac.......",
                "..........c......ac.....ah......ac.....ac.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........ac......ac.....ach.....ac......ac......",
                ".........c.......ac.....ca.c....ac......a.c.....",
                "........ac.......ac....ac.ah....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..........................................a.....",
                ".................................a........h.....",
                "........f...............a........h..............",
                "...............aaaaaaaaahaaaaaaaa...............",
                "......a......aahccccccccccfccccccaaa............",
                "......h....aaccccccchfhcccccccccccccaa..........",
                "......f...agcccccccccccccccccccccccccha.........",
                "........aaccccccccccccchccccccccfccccccaa.......",
                "........ahddddddddddddddddgddhfdddddddhca.......",
                ".......aacdddddddffdddddhddddddddddddddcaa......",
                ".......acchdgddddddddddddddddddddddddddhca......",
                "......aaacdddddddddddddddhdddddddddfdddcaaa.....",
                ".......aacchcccccccccccccgccccccccccccccaa......",
                ".......aaacccccccccfcccccchccccccccccccaaa......",
                "........aaachcccccccccccccccccccccccccaaa.......",
                "........aaaaacccccccccccccchccccccccaaaaa.......",
                "..........aaaaaacccccccccccccccccaaaaaa.........",
                "...........aaaaaaaaaaaaacaaaaaaaaaaaaa..........",
                ".............aaaaaffffaaaaaffffaaaaa............",
                "................aaffffaaaaaffffaa...............",
                "..................ffffddaddffff.................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "...................aaagagagaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "............c....c.aadddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........c.....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....ac......ac......c.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....hac.....ac......ac......",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "....a...................a.......................",
                "....h...........aaaaaaaacaaaaaaaa..a..f.........",
                ".............aaacchcccccccaccccccaah............",
                "...........aaccccacccccccchcccccchccaa..........",
                "........a.afccccchchcccccccccccccccccca.........",
                "........haccccccccccccccccccccccfchccccaa.......",
                "........acddddddddddhfddddgddhfddddddddca.......",
                ".......aacddddddddfddddddddddddddddhdddcaa......",
                ".......acfddgddddddddhdddddddddddddddddcca......",
                "......aaacddddddddddddddddddddddddddhddcaaa.....",
                ".......aaccccccccccccchccgccccccccccccccaa......",
                ".......aaacccccccccffcccccccccccccccchcaaa......",
                "........aaacccccccccccchccccccccccccccaaa.......",
                "........aaaaacccccccccccccccccccccccaaaaa.......",
                "..........aaaaaacccccccchccccccccaaaaaa.........",
                "...........aaaaaaaaaaaaacaaaaaaaaaaaaa..........",
                ".............aaaaaffffaaaaaffffaaaaa............",
                "................aaffffaaaaaffffaa...............",
                "..................ffffddadhffff.................",
                "...................aadddddddaa..................",
                "...................aaddddddhaa..................",
                "...................aaagagagaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "............c....c.aadddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........ac....h.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....h.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....ca.c....ac......a.c.....",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................a.......................",
                "................aaaaaaaacaaaaaaaa...............",
                "......a......aaaccccccccccccchcccaaa............",
                "......h....aacchcccccccfccccccccccccaa..........",
                "..........agccccccccccccccccachccccccha.........",
                "........aacccccchccacccccccchcccfccccccaaf......",
                "........acaddddddddhhfddddgddddhdddddddca.......",
                ".......aachddddddhfddddddddddddddddddddcaa......",
                ".......accddgdfdddddddddddddddddhddddddcca......",
                "......aaacddddddddhddddddddddhfddddddddcaaa.....",
                ".......aaccccccccccccccccgccccccfhccccccaa......",
                ".......aaacccccccccfcccccccccccccccccccaaa......",
                "........aaacfccccccccccccccccccccchcccaaa.......",
                "........aaaaaccccccchcccccccccccccccaaaaa.......",
                "..........aaaaaacccccccccccccccccaaaaaa.........",
                "...........aaaaaaaaaaaaacaaaaaaaaaaaaa..........",
                ".............aaaaaffffaaaaaffffaaaaa............",
                "................aaffffaaaaaffffaa...............",
                "..................ffffddaddffff.................",
                "...................aaddhddddaa..................",
                "...................aadddddddaa..................",
                "...................aaagagagaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aaaaaaaaaaa..................",
                "...................aadddddddaa..................",
                "...................aadddddhdaa..................",
                "...................aadddddddaa..................",
                "............c....c.aaddddddhaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........ac....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........ac......ah.....acc.....ac......ac......",
                ".........c.......ac.....cac.....ah......ac......",
                ".........c.......ac.....ca.c....ac......a.c.....",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................e.......................",
                ".................eeeeeeeeeeeeeee................",
                ".....f..a.....eeeeeeeee.a.eeeeeeeee.............",
                "........h...eeeeeaaaaaaacaaaaaaaeeeee..a........",
                "..........eeeeeacccccccfccccccaccaeeeeeh........",
                ".........eeeeccccccccacccccchchccccceeee........",
                "........eeegachcccccchcccccccccccccccceeef......",
                ".......eeecchccccccchfccccccchccfcccccceee......",
                "......eeecdddddhddddddddddgddddddddddddceee.....",
                ".....eeeecddddfdddfdddddddddddhddddddddceeee....",
                ".....eeeccddgdddhddddddddddddhfddddddddcceee....",
                ".....eeeacdddddddddddddddddddddhfddddddcaeee....",
                ".....eeeacccccccchcccccccgccccccccccccccaeee....",
                "....eeeeaacccccccccfcccccccccccchccccccaaeeee...",
                ".....eeeaaaccccccchcccccccccccccccccccaaaeee....",
                ".....eeeaaaaacccccccccccccccccccchccaaaaaeee....",
                ".....eee..aaaaaaccchcccccccccccccaaaaaa..eee....",
                ".....eeee..aaaaaaaaaaaaacaaaaaaaaaaaaa..eeee....",
                "......eee....aaaaaffffaaaaaffffaaaaa....eee.....",
                ".......eee......aaffffaaaaaffffaa......eee......",
                "........eee.......ffffddaddffff.......eee.......",
                ".........eeee......aadddddddaa......eeee........",
                "..........eeeee....aadhdddddaa....eeeee.........",
                "............eeeee..aaagagagaaa..eeeee...........",
                "..............eeeeeeeeeaaaeeeeeeeee.............",
                ".................eeeeeeeeeeeeeee................",
                "...................aadddedddaa..................",
                "...................aadddddddaa..................",
                "...................aaddddhddaa..................",
                "............c....c.aadddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........ah....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....ca.c....ac......a.c.....",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "................................................",
                "................................................",
                "..........a.............e.......................",
                "..........h......eeeeeeeeeeeeeee.........a......",
                "........f.....eeeeeeeee.a.eeeeeeaee......h......",
                "............eeeeeaaaaaaacaaaaaaaheeee...........",
                "..........eeeeaaccccccchccfccccccaeeeee.........",
                ".........eeeechccccccccccccccccccccceeee........",
                "......f.eeegcccccccchfccccchchfccccccceee.......",
                ".......eeeccchccccccccccccccccccfcccccceee......",
                "......eeecddddddddddddddddgdhddddddddddceee.....",
                ".....eeeecddddhddffddddddddddddddddddddceeee....",
                ".....eeeccddgddddddddddddddddhdddddddddcceee....",
                ".....eeeacdddddhdddddddddddddddddddfdddcaeee....",
                ".....eeeaccccccccccccccccgcccchcccccccccaeee....",
                "....eeeeaacccccchccfcccccccccccccccccccaaeeee...",
                ".....eeeaaacccccccccccccccccccchccccccaaaeee....",
                ".....eeeaaaaacccchccccccccccccccccccaaaaaeee....",
                ".....eee..aaaaaacccccccccccccccchaaaaaa..eee....",
                ".....eeee..aaaaaaaaaaaaacaaaaaaaaaaaaa..eeee....",
                "......eee....aaaaaffffaaaaaffffaaaaa....eee.....",
                ".......eee......aaffffaaaaaffffaa......eee......",
                "........eee.......ffffddaddffff.......eee.......",
                ".........eeee......aadddddddaa......eeee........",
                "..........eeeee....aadddddddaa....eeeee.........",
                "............eeeee..aaagagagaaa..eeeee...........",
                "..............eeeeeeeeeaaaeeeeeeeee.............",
                ".................eeeeeeeeeeeeeee................",
                "...................aadddedddaa..................",
                "...................aaddhddddaa..................",
                "...................aadddddddaa..................",
                "............c....c.aadddhdddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........c.....c.aaaaaaaaaaa..c.....c.........",
                "...........h.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.h.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....ac......ac......c.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....cac.....ac......ac......",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                "........................e.......................",
                ".................eeeeeeeeeeeeeee................",
                "............a.eeeeeeeee.a.eeeeeeeee.............",
                "............heeeeaaaaaaacaaaaaaaeeeee.f....a....",
                "..........eeeeeacccccccccccccccccaaeeee....h....",
                ".........eeeecccccccccchcacccccccchceeee........",
                "........eeefccccaccchfccchcccccccccccceee.......",
                ".......eeecccccchccccccchcccccccfcccccceee......",
                "......eeechdddddddddddddddgddfdddddddddheee.....",
                ".....eeeecddddddddfddddddhdddhfddddddddceeee....",
                ".....eeecfdhgddddddddddddddddddddddddddcheee....",
                ".....eeeacddddddddddddddddhddddddddddddcaeee....",
                ".....eeeaccchccccccccccccgccccccccccccccaeee....",
                "....eeeeaacccccccccffcccccchcccccccccccaaeeee...",
                ".....eeeaaacchccccccccccccccccccccccccaaaeee....",
                ".....eeeaaaaaccccccccccccccchcccccccaaaaaeee....",
                ".....eee..aaaaaacccccccccccccccccaaaaaa..eee....",
                ".....eeee..aaaaaaaaaaaaacaaaaaaaaaaaaa..eeee....",
                "......eee....aaaaaffffaaaaaffffaaaaa....eee.....",
                ".......eee......aaffffaaaaaffffaa......eee......",
                "........eee.......ffffddaddffff.......eee.......",
                ".........eeee......aadddddddaa......eeee........",
                "..........eeeee....aadddddddaa....eeeee.........",
                "............eeeee..aaagagagaaa..eeeee...........",
                "..............eeeeeeeeeaaaeeeeeeeee.............",
                ".................eeeeeeeeeeeeeee................",
                "...................aadddedddaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "............c....c.aadddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..c....c..........",
                "...........ac....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                "..........h......ac.....ac......ac.....ac.......",
                ".........ac......ac.....ahc.....ac......ac......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....ca.c....ac......a.c.....",
                "........ac.......ac....ac.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "........................e.......................",
                ".................eeeeeeeeeeeeeee................",
                "..............eeeeeeeee.a.eeeeeeeee.............",
                "............eeeeeaaaaaaacaaaaaaaeeeee...........",
                "..........eeeeaaccchcccccccccccccaeeeee.........",
                ".....a...eeeechccccccccfcccccccccchceeee........",
                ".....h..eeegcccccccchcccccccccccccccaceee.......",
                ".......eeecccccccccccccccccaccccfcchhcceee......",
                "......eeecddddddddaddhddddghdddddddddddceee.....",
                ".....eeeecddddddddhdhfddddddddddddddhddceeee....",
                ".....eeeccddgdfdddddddhddddddddddddddddcceee....",
                ".....eeeacdddddddddddddddddddddddddddhdcaeee....",
                ".....eeeacccccccccccccchcgccchfcfcccccccaeee....",
                "....eeeeaacccccccccfcccccccccccccccccchaaeeee...",
                ".....eeeaaacfccccccccccchcccccccccccccaaaeee....",
                ".....eeeaaaaacccccccccccccccccccccccaaaaaeee....",
                ".....eee..aaaaaaccccccccchcccccccaaaaaa..eee....",
                ".....eeee..aaaaaaaaaaaaacaaaaaaaaaaaaa..eeee....",
                "......eee....aaaaaffffaaaaaffffaaaaa....eee.....",
                ".......eee......aaffffaaaaaffffaa......eee......",
                "........eee.......ffffddaddffff.......eee.......",
                ".........eeee......aadddddddaa......eeee........",
                "..........eeeee....aadddddddaa....eeeee.........",
                "............eeeee..aaagagagaaa..eeeee...........",
                "..............eeeeeeeeeaaaeeeeeeeee.............",
                ".................eeeeeeeeeeeeeee................",
                "...................aadddedddaa..................",
                "...................aadddddddaa..................",
                "...................aadddddddaa..................",
                "............c....h.aadddddddaa..c....c..........",
                "............c....c.aaaaaaaaaaa..h....c..........",
                "...........ac....c.aaaaaaaaaaa..c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....c..c.....c.....c.........",
                "...........c.....c.....ac.c.....c.....ac........",
                "..........ac.....c......cac.....c......c........",
                "..........ac.....c......cac.....c......c........",
                "..........c......ac.....ac......ac.....ac.......",
                "..........c......ac.....ac......ac.....ac.......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........ac......ac.....acc.....ac......ac......",
                ".........c.......ac.....cac.....ac......ac......",
                ".........h.......ac.....ca.c....ac......a.c.....",
                "........ac.......ac....ah.ac....ac.......ac.....",
                "........a........a.....a..a.....a........a......",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                ".......................f........................",
                ".......................i........................",
                ".......................i........................",
                ".......................i........................",
                "........................i...............a.......",
                "........................i......a........h.......",
                "......................a.i......h................",
                ".............a....hf..h.i.......................",
                "....a........h..................................",
                "....h.......aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaaaaaaaaaaaaaahfaaaaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaachcccccccccccccccccaaa...........",
                "............aaacccccccccccccccchccaaa...........",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaahcaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaigiaigiaigiaachaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaacccccccccccccccccccaabbbbb.......",
                "........bbbbbaaccciiiiiiiiiiiiicccaabbbbb.......",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaabbbbbbbbbbbbbbbaaaaa...........",
                "............aaaaabbiibiibiibiibbaaaaa...........",
                "...............i.bbiibiibiibiibb.i..............",
                "...............i.bbbbbbbbbbbbbbb.i..............",
                "..............ai.bbbbbbbbbbbbbbb..i.............",
                "..............i.......i...i.......i.............",
                "..............i.......ai..i.......ai............",
                "..............i.......ai..i.......ai............",
                ".............ai........i.ai........i............",
                ".............ai........aiai........ai...........",
                ".............i.........aii.........ai...........",
                ".............i.........a.i.........a.i..........",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "........................f.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.................a.....",
                "........................i........a........h.....",
                "........................a........h..............",
                "...............a........h.......................",
                "......a........h..hf....i.......................",
                "......h.........................................",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaaaaaaaaaaaaaahfaaaaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaacccccccccccccccccccaaa...........",
                "............aaacccccccccccccchccccaaa...........",
                "........bbbbbaahcaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaachaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaigiaigiaigiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaahcaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaachaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaacccccccccccccccccccaabbbbb.......",
                "........bbbbbaaccciiiiiiiiiiiiicccaabbbbb.......",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaabbbbbbbbbbbbbbbaaaaa...........",
                "............aaaaabbiibiibiibiibbaaaaa...........",
                "...............i.bbiibiibiibiibb.i..............",
                "...............i.bbbbbbbbbbbbbbb.i..............",
                "..............ai.bbbbbbbbbbbbbbb..i.............",
                "..............i.......i...i.......i.............",
                "..............i.......ai..i.......ai............",
                "..............i.......ai..i.......ai............",
                ".............ai........aiai........ai...........",
                ".............i.........aii.........ai...........",
                ".............i.........a.i.........a.i..........",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                ".........................f......................",
                ".........................i......................",
                ".........................i......................",
                ".........................i......................",
                "....a...................i.......................",
                "....h...................i..........a............",
                "........................i.a........h............",
                ".................a......i.h.....................",
                "........a........h..............................",
                "........h...aaaaaahfaaaaaaaaahfaaaaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaacccccccccccccccccccaaa...........",
                "............aaaccccccccccchcccccccaaa...........",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaigiaigiaigiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaahcaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaachaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccccccccccccccccchcaabbbbb.......",
                "........bbbbbaaccciiiiiiiiiiiiicccaabbbbb.......",
                "............aaaccciiiiiiiiiiiiicchaaa...........",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaabbbbbbbbbbbbbbbaaaaa...........",
                "............aaaaabbiibiibiibiibbaaaaa...........",
                "...............i.bbiibiibiibiibb.i..............",
                "...............i.bbbbbbbbbbbbbbb.i..............",
                "..............ai.bbbbbbbbbbbbbbb..i.............",
                "..............i.......i...i.......i.............",
                "..............i.......ai..i.......ai............",
                "..............i.......ai..i.......ai............",
                ".............ai........i.ai........i............",
                ".............ai........aiai........ai...........",
                ".............i.........aii.........ai...........",
                ".............i.........a.i.........a.i..........",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "..........................f.....................",
                "..........................i.....................",
                ".........................i......................",
                ".........................i......................",
                "......a..................i......................",
                "......h.................i............a..........",
                "........................i...a........h..........",
                "..................ha........h...................",
                "..........a.aaaaaaahaaaaaaaaaaaaaaaaa...........",
                "..........h.aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaaaaaaaaaaaaaahfaaaaaa...........",
                "............aaacccccccccccccccccccaaa...........",
                "............aaacccccccchccccccccccaaa...........",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaigiaigiaigiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaiiiaiiiaiiiaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaaccaaaaaaaaaaaaaaaccaabbbbb.......",
                "........bbbbbaacccccccccccccchccccaabbbbb.......",
                "........bbbbbaahcciiiiiiiiiiiiicccaabbbbb.......",
                "............aaaccciiiiiiiiiiiiicccaaa...........",
                "............aaachciiiiiiiiiiiiicccaaa...........",
                "............aaaaaaaaaaaaaaaaaaaaaaaaa...........",
                "............aaaaabbbbbbbbbbbbbbbaaaaa...........",
                "............aaaaabbiibiibiibiibbaaaaa...........",
                "...............i.bbiibiibiibiibb.i..............",
                "...............i.bbbbbbbbbbbbbbb.i..............",
                "...............i.bbbbbbbbbbbbbbb.ai.............",
                "..............i.......i...i.......i.............",
                "..............i.......i...i.......i.............",
                "..............i.......ai..i.......ai............",
                "..............i.......ai..i.......ai............",
                ".............ai........aiai........ai...........",
                ".............ai........aiai........ai...........",
                ".............i.........aii.........ai...........",
                ".............i.........a.i.........a.i..........",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                ".......................f........................",
                ".......................i........................",
                ".......................i........................",
                ".......................i........................",
                "........a...............i.......................",
                "........h...............i..............a........",
                "........................e.....a........h........",
                "...................eeaeeeeeeeeh.................",
                "............a....ehfeheeeeeeeeee................",
                "............haaeeeeeaaaaaaaaaeeeeeaaa...........",
                "............aaeeeeaaaaaaaaaaaaaeeeeaa...........",
                "............aeeeaaaaaaaaaaaaahfaaeeea...........",
                "............eeeccccccccccccccccccceee...........",
                "...........eeeacccccchccccccccccccaeee..........",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........beeebaaccaaaaaaaaaaaaaaaccaabeeeb.......",
                "........beeebaaccaahghahghahghaaccaabeeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaaaaaaccaabbeeb.......",
                "........eeebbaaccaaaaaaaiaaaaaaaccaabbeee.......",
                "........beebbaaccaaaaaaaaiaaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaiaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaiaaaaccaabbeeb.......",
                "........beeebaacccccccccccchicccccaabeeeb.......",
                "........beeebaaccciiiiiiiiiiiiicccaabeeeb.......",
                "..........eeeaaccciiiiiiiiiiiiicccaaeee.........",
                "..........eeeaaccciiiiiiiiiiiiiiccaaeee.........",
                "...........eeeaaaaaaaaaaaaaaaaaaiaaeee..........",
                "............eeeaabbbbbbbbbbbbbbbaieee...........",
                "............aeeeabbhhbhhbhhbhhbbaeeea...........",
                "..............eeeebhhbhhbhhbhhbeeee.i...........",
                "...............eeeeebbbbbbbbbeeeee...i..........",
                "..............ai.eeeeeeeeeeeeeee..i...i.........",
                "..............i....eeeeeeeeeee....i....i........",
                "..............i.......aie.i.......ai....i.......",
                "..............i.......ai..i.......ai.....i......",
                ".............ai........i.ai........i......i.....",
                ".............ai........aiai........ai......i....",
                ".............i.........aii.........ai.......i...",
                ".............i.........a.i.........a.i.......i..",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "........................f.......................",
                "........................i.......................",
                "........................i.......................",
                "........................i.......................",
                "..........a.............i.......................",
                "..........h.............i................a......",
                "........................i.......a........h......",
                ".......................ae.......h...............",
                "..............a....eeeeheeeeee..................",
                "..............h..ehfeeeeeeeeehfe................",
                "............aaaeeeeeaaaaaaaaaeeeeeaaa...........",
                "............aaeeeeaaaaaaaaaaaaaeeeeaa...........",
                "............aeeeaaaaaaaaaaaaaaaaaeeea...........",
                "............eeeccccccccccccccccccheee...........",
                "...........eeeacccchccccccccccccccaeee..........",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........beeebaaccaaaaaaaaaaaaaaaccaabeeeb.......",
                "........beeebaaccaahghahghahghaaccaabeeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaaaaaaccaabbeeb.......",
                "........eeebbaaccaaaaaaaiaaaaaaaccaabbeee.......",
                "........beebbaaccaaaaaaaaiaaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaiaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaiaaaaccaabbeeb.......",
                "........beeebaacccccccccchccicccccaabeeeb.......",
                "........beeebaaccciiiiiiiiiiiiicccaabeeeb.......",
                "..........eeeaaccciiiiiiiiiiiiiiccaaeee.........",
                "..........eeeaaccciiiiiiiiiiiiicicaaeee.........",
                "...........eeeaaaaaaaaaaaaaaaaaaaiaeee..........",
                "............eeeaabbbbbbbbbbbbbbbaaeee...........",
                "............aeeeabbhhbhhbhhbhhbbaeeea...........",
                "..............eeeebhhbhhbhhbhhbeeee.i...........",
                "...............eeeeebbbbbbbbbeeeee...i..........",
                "..............ai.eeeeeeeeeeeeeee..i...i.........",
                "..............i....eeeeeeeeeee....i....ii.......",
                "..............i.......aie.i.......ai.....i......",
                "..............i.......ai..i.......ai......i.....",
                ".............ai........aiai........ai......i....",
                ".............i.........aii.........ai.......i...",
                ".............i.........a.i.........a.i.......i..",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                ".........................f......................",
                ".........................i......................",
                ".........................i......................",
                ".........................i......................",
                "............a...........i.......................",
                "............h...........i..................a....",
                "........................e.........a........h....",
                "..................hfeeeeeaeeee....h.............",
                "................aeeeeeeeeheeeeee................",
                "............aaaeheeeaaaaaaaaaeeeeeaaa...........",
                "............aaeeeeaaaaaaaaaaahfeeeeaa...........",
                "............aeeeaaaaaaaaaaaaaaaaaeeea...........",
                "............eeeccccccccccccccchccceee...........",
                "...........eeeachcccccccccccccccccaeee..........",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........beeebaaccaaaaaaaaaaaaaaahcaabeeeb.......",
                "........beeebaaccaahghahghahghaaccaabeeeb.......",
                "........beebbaaccaahhhahhhahhhaachaabbeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaaaaaaccaabbeeb.......",
                "........eeebbaaccaaaaaaaiaaaaaaaccaabbeee.......",
                "........beebbaaccaaaaaaaaiaaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaiaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaiaaaaccaabbeeb.......",
                "........beeebaaccccccchcccccicccccaabeeeb.......",
                "........beeebaaccciiiiiiiiiiiiicccaabeeeb.......",
                "..........eeeaaccciiiiiiiiiiiiicccaaeee.........",
                "..........eeeaaccciiiiiiiiiiiiiiccaaeee.........",
                "...........eeeaaaaaaaaaaaaaaaaaaiaaeee..........",
                "............eeeaabbbbbbbbbbbbbbbaieee...........",
                "............aeeeabbhhbhhbhhbhhbbaeeea...........",
                "..............eeeebhhbhhbhhbhhbeeee.i...........",
                "...............eeeeebbbbbbbbbeeeee...i..........",
                "..............ai.eeeeeeeeeeeeeee..i...i.........",
                "..............i....eeeeeeeeeee....i....i........",
                "..............i.......aie.i.......ai....i.......",
                "..............i.......ai..i.......ai.....i......",
                ".............ai........i.ai........i......i.....",
                ".............ai........aiai........ai......i....",
                ".............i.........aii.........ai.......i...",
                ".............i.........a.i.........a.i.......i..",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "..........................f.....................",
                "..........................i.....................",
                ".........................i......................",
                ".........................i......................",
                "..............a..........i......................",
                ".....a........h.........e.......................",
                ".....h.............eeeeeeeeeee......a...........",
                ".................eeeeeeeeeeaeeee....h...........",
                "............aaaeeeafaaaaaaahaeeeeeaaa...........",
                "............aaeeeehaaaaaaaaaaaaeeeeaa...........",
                "............aeeeaaaaaaaaaaaaaaaaaeeea...........",
                "............eeecccccccccccchchfccceee...........",
                "...........eeeacccccccccccccccccccaeee..........",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........bbeeeaaccaaaaaaaaaaaaaaaccaaeeebb.......",
                "........beeebaaccaaaaaaaaaaaaaaaccaabeeeb.......",
                "........beeebaahcaahghahghahghaaccaabeeeb.......",
                "........beebbaaccaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaachaahhhahhhahhhaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaaaaaaccaabbeeb.......",
                "........eeebbaaccaaaaaaaiaaaaaaaccaabbeee.......",
                "........beebbaaccaaaaaaaaiaaaaaahcaabbeeb.......",
                "........beebbaaccaaaaaaaaaiaaaaaccaabbeeb.......",
                "........beebbaaccaaaaaaaaaaiaaaachaabbeeb.......",
                "........beeebaacccchccccccccicccccaabeeeb.......",
                "........beeebaaccciiiiiiiiiiiiicccaabeeeb.......",
                "..........eeeaaccciiiiiiiiiiiiicccaaeee.........",
                "..........eeeaaccciiiiiiiiiiiiiiccaaeee.........",
                "...........eeeaaaaaaaaaaaaaaaaaaiaaeee..........",
                "............eeeaabbbbbbbbbbbbbbbaieee...........",
                "............aeeeabbhhbhhbhhbhhbbaeeea...........",
                "..............eeeebhhbhhbhhbhhbeeeei............",
                "...............eeeeebbbbbbbbbeeeee..i...........",
                "...............i.eeeeeeeeeeeeeee.ai..i..........",
                "..............i....eeeeeeeeeee....i...i.........",
                "..............i.......i.e.i.......i....i........",
                "..............i.......ai..i.......ai....i.......",
                "..............i.......ai..i.......ai.....i......",
                ".............ai........aiai........ai.....i.....",
                ".............ai........aiai........ai......i....",
                ".............i.........aii.........ai.......i...",
                ".............i.........a.i.........a.i.......i..",
                "............ai..........ai..........ai..........",
                "............a...........a...........a...........",
                "................................................",
                "................................................",
                "................................................"
            }
        },
        {
            {
                "................................................",
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d...........",
                ".............dd...................dd....a.......",
                "...............daaaaaaaaaaaaaaaaad......h.......",
                "...............adaahfaaaaaaaaaahha..............",
                ".............a.aaahccchccccccccaaa..............",
                "....a........h.aaacccccccccccccaaa..............",
                "....h..........aaachccccccccchfaaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "............aaaaaaccchcccccccccaaaaaa...........",
                "............akaaaackccccckccccckaaaaak..........",
                "....aaaaaaaaakaaaaakagagakagaaakaaaaakaaaaaaa...",
                "....aaaaaaaaakaaaaakaaaaakaaaaakaaaaakaaaaaaa...",
                "....aaccccccckabbbbkaaaaakaaabbkbbaackcccccaa...",
                "....aaccchccckabbbbkbbbbbkbbbbbkbbaackhccccaa...",
                "....aaccccccckabbbckcccchkccccckbbaackcccccaa...",
                "....aacccchcckabbbckccccckccccckbbaackchcccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccchckabbbckaaaaakaaacckbbaackcchccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aacccccchkabbbckaajffkjaacckbbaackccchcaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccchaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaahckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckcccchkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbaaaakaaaaakaaaaakaabbbkbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaaaaaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                ".......d.................................h......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d.....a.....",
                ".............dd..................add......h.....",
                "...............haaaaaaaaaaaaaaaaah..............",
                "...............adaahfaaahaaaaaaada..............",
                "......a........haacccccccccccccaaa..............",
                "......h........aaacccccccccccccaaa..............",
                "...............aaaccccccccccchfaaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "............aaaaaachcccccccccccaaaaaa...........",
                "............akaaaackccccckccccckaaaaak..........",
                "....aaaaaaaaakaaaaakagagakagaaakaaaaakaaaaaaa...",
                "....aaaaaaaaakaaaaakaaaaakaaaaakaaaaakaaaaaaa...",
                "....aaccccccckabbbbkaaaaakaaabbkbbaackcccccaa...",
                "....aachccccckabbbbkbbbbbkbbbbbkbbaahkcccccaa...",
                "....aaccccccckabbbckcchcckccccckbbaackcccccaa...",
                "....aacchcccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccchckccccckbbaackcccccaa...",
                "....aaccchccckabbbckaaaaakaaacckbbaackhccccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aacccchcckabbbckaajffkjaacckbbaackchcccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccchckabbbckaajffkjaacckbbaackcchccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aacccccchkabbbckaaaaakaaacckbbaackccchcaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccchaa...",
                "....aaccccccckabbbckccccckcchcckbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbaaaakaaaaakaaaaakaabbbkbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaaaaaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dh...........................dh........",
                "...........d.........................d..........",
                "............d.......................d...........",
                "....a........dd...................dd............",
                "....h..........daaaaaaaaaaaaaaaaad.a............",
                "...............adaaaaaaaaaaaaaaada.h............",
                "...............aaacccccccchccccaaa..............",
                "........a......aahchfccccccchhfaaa..............",
                "........h......aaacccccccccccccaaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "............aaaaaacccccccccccccaaaaaa...........",
                "............akaaaackccccckccccckaaaaak..........",
                "....aaaaaaaaakaaaaakagagakagaaakaaaaakaaaaaaa...",
                "....aaaaaaaaakaaaaakaaaaakaaaaakaaaaakaaaaaaa...",
                "....aaccccccckabbbbkaaaaakaaabbkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckhcccckccccckbbaackcccccaa...",
                "....aahcccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aachccccckabbbckaajffkjaacckbbaahkcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aacchcccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aaccchccckabbbckaaaaakaaacckbbaackhccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aacccchcckabbbckccccckccccckbbaackchcccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccchckabbbbkbbbbbkbbbbbkbbaackcchccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbaaaakaaaaakaaaaakaabbbkbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaaaaaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d...........",
                ".............dd...................dd............",
                "......a........daaaaaaaaaaaaaaaaad..............",
                "......h........adaaaaaaaaaaaaaaada...a..........",
                "...............aaachfcccccccaccaaa...h..........",
                "...............aaacaccccchcchccaaa..............",
                "..........a....aaachcccccccccccaaa..............",
                "..........h....aaajjjjjccchjjhfjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "...............aaajjjjjccccjjjjjaa..............",
                "............aaaaaacccccccccccccaaaaaa...........",
                "............akaaaackccccckcchcckaaaaak..........",
                "....aaaaaaaaakaaaaakagagakagaaakaaaaakaaaaaaa...",
                "....aaaaaaaaakaaaaakaaaaakaaaaakaaaaakaaaaaaa...",
                "....aaccccccckabbbbkaaaaakaaabbkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckccccckccccckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbhkaajjjkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajffkjaacckbbaackcccccaa...",
                "....aaccccccckabbbckaajjjkjaacckbbaackcccccaa...",
                "....aahcccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aaccccccckabbbckaaaaakaaacckbbaackcccccaa...",
                "....aachccccckabbbckccccckccccckbbaahkcccccaa...",
                "....aaccccccckabbbckcchcckccccckbbaackcccccaa...",
                "....aacchcccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "....aaccccccckabbbbkbbbbbkbbbbbkbbaackcccccaa...",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbbbbbkbbbbbkbbbbbkbbbbbkbbbbbbbb..",
                "...bbbbbbbbbbkbaaaakaaaaakaaaaakaabbbkbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaaaaaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...bbbbbbbbbbbbaaaaaaaaa.aaaaaaaaabbbbbbbbbbbb..",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "...............aaaaaaaaa.aaaaaaaaa..............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d...........",
                "........a....dd...................dd............",
                "........h......daaaaaaaaaaaaaaaaad.....a........",
                "...............adaaaaaaaaaaaaaaada.....h........",
                "...............aaachfacccccccchaaa..............",
                "............a..aaaccchcheccccccaaa..............",
                "............h..aaaeeeeeeeeeeeeeaaa..............",
                "...............aeeeeeeeeeeeeehfeea..............",
                "..............eeeeeeehhccccheeeeeee.............",
                ".............eeeeehhhhhcchchhhheeeee............",
                "............eeeeaacccccccccccccaaeeee...........",
                "...........eeeeaaackccccckhcccckaaeeee..........",
                "....aaaaaaeeekaaaaakagagakagaaakaaaaeeeaaaaaa...",
                "....aaaaaeeeekaaaaakaaaaakaaaaakaaaaeeeeaaaaa...",
                "....aaccceeeckabbbbkaaaaakaaabbkbbaaceeecchaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aacceeecckabbbckccccckccccckbbaackeeeccaa...",
                "....aaceeeccckabbbckccccckccchckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aaceeeccckabbbckaaaaakaaachkbbaackceeecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaeeecccckabbbckaahhhhhaacckbbaackcceeeaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbhkaahhhhhaacckbbaackcceecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aacceeecckabbbckhcccckccccckbbaackeeeccaa...",
                "....aahceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aaccceeeckabbbbkbbbbbkbbbbbkbbaaceeecccaa...",
                "...bbbbbbeeeekbbbbbkbbbbbkbbbbbkbbbbeeeebbbbbb..",
                "...bbbbbbbeeekbbbbbkbbbbbkbbbbbkbbbbeeebbbbbbb..",
                "...bbbbbbbbeeeeaaaakaaaaakaaaaakaaeeeebbbbbbbb..",
                "...bbbbbbbbbeeeeaaaaaaaaaaaaaaaaaeeeebbbbbbbbb..",
                "...bbbbbbbbbbeeeeeaaaaaa.aaaaaaeeeeebbbbbbbbbb..",
                "...bbbbbbbbbbbeeeeeeeaaa.aaaeeeeeeebbbbbbbbbbb..",
                "...bbbbbbbbbbbbaeeeeeeeeeeeeeeeeeabbbbbbbbbbbb..",
                "...............aaaeeeeeeeeeeeeeaaa..............",
                "...............aaaaaaaaaeaaaaaaaaa..............",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                "................................................",
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "..........a.d.......................d...........",
                "..........h..dd...................dd.....a......",
                "...............daaaaaaaaaaaaaaaaad.......h......",
                "...............adaaaaaaaaaaaaaaaha..............",
                "..............aaaachfcchccccchfaaa..............",
                "..............haaaccchcceccccccaaa..............",
                "...............aaaeeeeeeeeeeeeeaaa..............",
                "...............aeeeeeeeeeeeeeeeeea..............",
                "..............eeeeeeehhccccheeeeeee.............",
                ".............eeeeehhhhhhccchhhheeeee............",
                "............eeeeaacccccccccccccaaeeee...........",
                "...........eeeeaaackcccchkccccckaaeeee..........",
                "....aaaaaaeeekaaaaakagagakagaaakaaaaeeeaaaaaa...",
                "....aaaaaeeeekaaaaakaaaaakaaaaakaaaaeeeeaaaaa...",
                "....aaccceeeckabbbbkaaaaakaaabbkbbaaceeehccaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aacceeechkabbbckccccckccccckbbaackeeehcaa...",
                "....aaceeeccckabbbckccccckchccckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeehaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaahckbbaackcceecaa...",
                "....aaeeecccckabbbckaahhhhhaacckbbaackcceeeaa...",
                "....aaceecccckabbbckaahhhhhaachkbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccccckbbaackceeecaa...",
                "....aacceeecckabbbhkccccckccccckbbaackeeeccaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aaccceeeckabbbbkbbbbbkbbbbbkbbaaceeecccaa...",
                "...bbbbbbeeeekbbbbbkbbbbbkbbbbbkbbbbeeeebbbbbb..",
                "...bbbbbbbeeekbbbbbkbbbbbkbbbbbkbbbbeeebbbbbbb..",
                "...bbbbbbbbeeeeaaaakaaaaakaaaaakaaeeeebbbbbbbb..",
                "...bbbbbbbbbeeeeaaaaaaaaaaaaaaaaaeeeebbbbbbbbb..",
                "...bbbbbbbbbbeeeeeaaaaaa.aaaaaaeeeeebbbbbbbbbb..",
                "...bbbbbbbbbbbeeeeeeeaaa.aaaeeeeeeebbbbbbbbbbb..",
                "...bbbbbbbbbbbbaeeeeeeeeeeeeeeeeeabbbbbbbbbbbb..",
                "...............aaaeeeeeeeeeeeeeaaa..............",
                "...............aaaaaaaaaeaaaaaaaaa..............",
                "................................................",
                "................................................"
            },
            {
                "................................................",
                ".......d.................................d......",
                "........d...............................d.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d...........",
                "............add...................dd............",
                "............h..daaaaaaaaaaaaaaaaad.........a....",
                "...............adaahfaaaaaaaaaaadaa........h....",
                "...............aaacccccccacccccaaah.............",
                "...............aaahcccccehcccccaaa..............",
                "...............ahaeeeeeeeeeeehfaaa..............",
                "...............aeeeeeeeeeeeeeeeeea..............",
                "..............eeeeeeehhccccheeeeeee.............",
                ".............eeeeehhhhhcccchhhheeeee............",
                "............eeeeaacccccccccccccaaeeee...........",
                "...........eeeeaaackchccckccccckaaeeee..........",
                "....aaaaaaeeekaaaaakagagakagaaakaaaaeeeaaaaaa...",
                "....aaaaaeeeekaaaaakaaaaakaaaaakaaaaeeeeaaaaa...",
                "....aaccheeeckabbbbkaaaaakaaabbkbbaaceeecccaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aacceeecckabbbckccccckccccckbbaackeeeccaa...",
                "....aaceeeccckabbbckcccchkccccckbbaackceeecaa...",
                "....aaceeehcckabbbckccccckccccckbbaackceeecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceecchckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaeeeccchkabbbckaahhhhhaacckbbaackcceeeaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceehaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccchckbbaackceeecaa...",
                "....aacceeecckabbbckccccckccccckbbaackeeeccaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aaccceeeckabbbbkbbbbbkbbbbbkbbaaceeecccaa...",
                "...bbbbbbeeeekbbbbbkbbbbbkbbbbbkbbbbeeeebbbbbb..",
                "...bbbbbbbeeekbbbbbkbbbbbkbbbbbkbbbbeeebbbbbbb..",
                "...bbbbbbbbeeeeaaaakaaaaakaaaaakaaeeeebbbbbbbb..",
                "...bbbbbbbbbeeeeaaaaaaaaaaaaaaaaaeeeebbbbbbbbb..",
                "...bbbbbbbbbbeeeeeaaaaaa.aaaaaaeeeeebbbbbbbbbb..",
                "...bbbbbbbbbbbeeeeeeeaaa.aaaeeeeeeebbbbbbbbbbb..",
                "...bbbbbbbbbbbbaeeeeeeeeeeeeeeeeeabbbbbbbbbbbb..",
                "...............aaaeeeeeeeeeeeeeaaa..............",
                "...............aaaaaaaaaeaaaaaaaaa..............",
                "................................................",
                "................................................",
                "................................................"
            },
            {
                ".......d.................................d......",
                "........d...............................h.......",
                ".........dd...........................dd........",
                "...........d.........................d..........",
                "............d.......................d...........",
                ".............hd...................dd............",
                "..............adaaaaaaaaaaaaaaaaad..............",
                ".....a........hadaaaaaaaaaaaaaaada..............",
                ".....h.........aaaccccccccccchcaaa..a...........",
                "...............aaachfccceccacccaaa..h...........",
                "...............aaaaeeeeeeeeheeeaaa..............",
                "...............aeeheeeeeeeeeeeeeea..............",
                "..............eeeeeeehhcccchehfeeee.............",
                ".............eeeeehhhhhcccchhhheeeee............",
                "............eeeeaacccccccccccccaaeeee...........",
                "...........eeeeaaahkccccckccccckaaeeee..........",
                "....aaaaaaeeekaaaaakagagakagaaakaaaaeeeaaaaaa...",
                "....aaaaaeeeekaaaaakaaaaakaaaaakaaaaeeeeaaaaa...",
                "....aaccceeeckabbbbkaaaaakaaabbkbbaaceeecccaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aahceeecckabbbckccccckccccckbbaackeeeccaa...",
                "....aaceeeccckabbbckchccckccccckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckccccckbbaahkceeecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaeeehccckabbbckaahhhhhaacckbbaackhceeeaa...",
                "....aaceecccckabbbckaahhhhhaacckbbaackcceecaa...",
                "....aaceechcckabbbckaahhhhhaacckbbaackcheecaa...",
                "....aaceeeccckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeechckabbbckaaaaakaaacckbbaackceeecaa...",
                "....aaceeeccckabbbckccccckhcccckbbaackceeecaa...",
                "....aacceeechkabbbckccccckccccckbbaackeeehcaa...",
                "....aacceeecckabbbbkbbbbbkbbbbbkbbaackeeeccaa...",
                "....aaccceeeckabbbbkbbbbbkbbbbbkbbaaceeecchaa...",
                "...bbbbbbeeeekbbbbbkbbbbbkbbbbbkbbbbeeeebbbbbb..",
                "...bbbbbbbeeekbbbbbkbbbbbkbbbbbkbbbbeeebbbbbbb..",
                "...bbbbbbbbeeeeaaaakaaaaakaaaaakaaeeeebbbbbbbb..",
                "...bbbbbbbbbeeeeaaaaaaaaaaaaaaaaaeeeebbbbbbbbb..",
                "...bbbbbbbbbbeeeeeaaaaaa.aaaaaaeeeeebbbbbbbbbb..",
                "...bbbbbbbbbbbeeeeeeeaaa.aaaeeeeeeebbbbbbbbbbb..",
                "...bbbbbbbbbbbbaeeeeeeeeeeeeeeeeeabbbbbbbbbbbb..",
                "...............aaaeeeeeeeeeeeeeaaa..............",
                "...............aaaaaaaaaeaaaaaaaaa..............",
                "................................................",
                "................................................",
                "................................................",
                "................................................"
            }
        }
    };

    public static final int[][] NIGHTMARE_PALETTES = {
        {0xff040505, 0xff080909, 0xff131313, 0xff292422, 0xffff3c15, 0xffff3f26, 0xff755a54, 0xffff150c, 0xff3a5e7f, 0xff8c5e35, 0xff2f2b29},
        {0xff040405, 0xff0c0c0c, 0xff4d3d3a, 0xff725951, 0xffff4026, 0xffff160d, 0xff795d54, 0xffb4140d, 0xff3a5e7f, 0xff8c5e35, 0xff413634},
        {0xff040505, 0xff080a0b, 0xff111213, 0xff1c1b1a, 0xffe02a34, 0xffff2512, 0xff6b534d, 0xffa10e09, 0xff3a5e7f, 0xff8c5e35, 0xff4b1615},
        {0xff090505, 0xff0e0808, 0xff190e0d, 0xff281a18, 0xffd2110a, 0xffff160d, 0xff795d54, 0xffb40e09, 0xff3a5e7f, 0xff8c5e35, 0xff281a18},
        {0xff07090e, 0xff0b0d14, 0xff0e1018, 0xff13151e, 0xffb0493f, 0xffe5513f, 0xff766d7f, 0xffa10e09, 0xff3a5e7f, 0xff8c5e35, 0xff0b0d14},
        {0xff080b09, 0xff141915, 0xff2b3624, 0xff4b5e35, 0xfffa5122, 0xffff552c, 0xff765d5c, 0xffb4140d, 0xff3a5e7f, 0xff8c5e35, 0xff1e2522},
        {0xff06090e, 0xff080b11, 0xff141b26, 0xff232838, 0xffb04938, 0xffff553f, 0xff8c727f, 0xffff2a0f, 0xff3a5e70, 0xff8c5e35, 0xff0e121a},
        {0xff0c0606, 0xff130a0b, 0xff201010, 0xff391d1c, 0xffff2a0f, 0xffff491a, 0xff765d5c, 0xffff150c, 0xff3a5e7f, 0xff8c5e35, 0xff3a2824}
    };
    }

    static class GameAudio {

        private static final int RATE = 22050;

        private AudioTrack ambience;
        private AudioTrack[] footstepTracks;
        private AudioTrack splashTrack;
        private AudioTrack alertTrack;
        private AudioTrack heartbeatTrack;
        private AudioTrack stingTrack;
        private AudioTrack biomeLayer;
        private AudioTrack[] monsterVoices;
        private AudioTrack eatingTrack;
        private int footstepIndex = 0;

        private long nextHeartbeatAt = 0;
        private int currentMood = -1;

        /** Creates all tracks. Safe to call repeatedly; existing tracks are kept. */
        public synchronized void start(int mood) {
            if (mood != currentMood) {
                releaseAmbience();
                currentMood = mood;
                releaseTrack(biomeLayer);
                biomeLayer = null;
                ambience = buildAmbience(mood);
                biomeLayer = buildBiomeLayer(mood);
                if (ambience != null) {
                    try {
                        ambience.play();
                    } catch (Throwable ignored) { }
                }
                if (biomeLayer != null) {
                    try {
                        biomeLayer.play();
                    } catch (Throwable ignored) { }
                }
            }
            if (footstepTracks == null) {
                footstepTracks = new AudioTrack[]{
                        buildFootstep(31415, 72), buildFootstep(27182, 66), buildFootstep(16180, 80)
                };
            }
            if (splashTrack == null) splashTrack = buildSplash();
            if (alertTrack == null) alertTrack = buildAlert();
            if (heartbeatTrack == null) heartbeatTrack = buildHeartbeat();
            if (stingTrack == null) stingTrack = buildSting();
            if (monsterVoices == null) {
                monsterVoices = new AudioTrack[11];
                for (int i = 0; i < monsterVoices.length; i++) {
                    monsterVoices[i] = buildMonsterVoice(i);
                }
            }
            if (eatingTrack == null) eatingTrack = buildEating();
        }

        /** Stops and releases every track. Safe to call many times. */
        public synchronized void release() {
            releaseAmbience();
            if (footstepTracks != null) {
                for (AudioTrack t : footstepTracks) releaseTrack(t);
                footstepTracks = null;
            }
            releaseTrack(splashTrack);
            splashTrack = null;
            releaseTrack(alertTrack);
            alertTrack = null;
            releaseTrack(heartbeatTrack);
            heartbeatTrack = null;
            releaseTrack(stingTrack);
            stingTrack = null;
            releaseTrack(biomeLayer);
            biomeLayer = null;
            if (monsterVoices != null) {
                for (AudioTrack voice : monsterVoices) releaseTrack(voice);
                monsterVoices = null;
            }
            releaseTrack(eatingTrack);
            eatingTrack = null;
            currentMood = -1;
            nextHeartbeatAt = 0;
        }

        public synchronized boolean isRunning() {
            return ambience != null;
        }

        private void releaseAmbience() {
            releaseTrack(ambience);
            ambience = null;
        }

        private static void releaseTrack(AudioTrack track) {
            if (track == null) return;
            try { track.stop(); } catch (Throwable ignored) { }
            try { track.release(); } catch (Throwable ignored) { }
        }

        /** Low looping drone. Mood changes the root frequency and the volume. */
        private AudioTrack buildAmbience(int mood) {
            try {
                final int seconds = 4;
                short[] samples = new short[RATE * seconds];
                Random wave = new Random(90210 + mood * 77);
                double root = 55.0 * Math.pow(2.0, (mood % 6) / 12.0);
                float volume = 0.20f + 0.02f * (mood % 3);
                for (int i = 0; i < samples.length; i++) {
                    double t = i / (double) RATE;
                    double fade = 0.72 + 0.28 * Math.sin(2.0 * Math.PI * t / seconds);
                    double drone = Math.sin(2.0 * Math.PI * root * t) * 0.17
                            + Math.sin(2.0 * Math.PI * root * 1.5 * t) * 0.085
                            + Math.sin(2.0 * Math.PI * root * 2.0 * t) * 0.035;
                    double distantBell = Math.sin(2.0 * Math.PI * root * 3.0 * t
                            + Math.sin(t * 0.7) * 0.4) * 0.018;
                    double pulse = Math.sin(2.0 * Math.PI * (0.22 + mood * 0.03) * t) * 0.025;
                    double heartbeat = Math.pow(Math.max(0, Math.sin(2.0 * Math.PI * 0.48 * t)), 8) * 0.035;
                    double hiss = (wave.nextDouble() - 0.5) * (0.009 + 0.002 * mood);
                    samples[i] = (short) (Math.max(-1, Math.min(1,
                            (drone + distantBell + pulse + heartbeat + hiss) * fade)) * 32767);
                }
                AudioTrack track = newTrack(samples.length * 2);
                if (track == null) return null;
                track.write(samples, 0, samples.length);
                track.setLoopPoints(0, samples.length, -1);
                track.setVolume(volume);
                return track;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private AudioTrack buildBiomeLayer(int mood) {
            try {
                final int seconds = 2;
                short[] samples = new short[RATE * seconds];
                Random noise = new Random(7717 + mood * 131);
                double root = 42.0 + (mood % 11) * 7.0;
                for (int i = 0; i < samples.length; i++) {
                    double t = i / (double) RATE;
                    double envelope = 0.65 + 0.35 * Math.sin(2.0 * Math.PI * t / seconds);
                    double layer = Math.sin(2.0 * Math.PI * root * t) * 0.055;
                    layer += Math.sin(2.0 * Math.PI * root * 2.01 * t) * 0.025;
                    if (mood == 1 || mood == 4 || mood == 9) {
                        layer += (noise.nextDouble() - 0.5) * 0.045;
                        layer += Math.sin(2.0 * Math.PI * 7.0 * t) * 0.018;
                    } else if (mood == 2 || mood == 6) {
                        double drip = Math.sin(2.0 * Math.PI * (620.0 - 280.0 * t) * t);
                        layer += drip * Math.exp(-((t * 3.0) % 1.0) * 9.0) * 0.055;
                    } else if (mood == 3 || mood == 7) {
                        layer += Math.sin(2.0 * Math.PI * 190.0 * t
                                + Math.sin(t * 4.0) * 2.0) * 0.025;
                        layer += (noise.nextDouble() - 0.5) * 0.018;
                    } else if (mood == 8) {
                        int step = (int) (t * 8.0) % 4;
                        if (step == 0) layer += Math.sin(2.0 * Math.PI * 880.0 * t) * 0.035;
                        if (step == 2) layer += Math.sin(2.0 * Math.PI * 1320.0 * t) * 0.022;
                    } else if (mood == 10) {
                        layer += Math.sin(2.0 * Math.PI * 36.0 * t) * 0.045;
                        layer += (noise.nextDouble() - 0.5) * 0.025;
                    } else {
                        layer += (noise.nextDouble() - 0.5) * 0.012;
                    }
                    samples[i] = (short) (Math.max(-1, Math.min(1, layer * envelope)) * 18000);
                }
                AudioTrack track = newTrack(samples.length * 2);
                if (track == null) return null;
                track.write(samples, 0, samples.length);
                track.setLoopPoints(0, samples.length, -1);
                track.setVolume(0.24f);
                return track;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private AudioTrack buildMonsterVoice(int kind) {
            try {
                int length = RATE / 2;
                short[] samples = new short[length];
                Random noise = new Random(4400 + kind * 97);
                double base = 62.0 + kind * 19.0;
                for (int i = 0; i < length; i++) {
                    double t = i / (double) RATE;
                    double envelope = Math.min(1.0, t * 14.0) * Math.exp(-t * 3.2);
                    double voice = Math.sin(2.0 * Math.PI * base * t) * 0.28;
                    voice += Math.sin(2.0 * Math.PI * base * 1.51 * t) * 0.16;
                    if (kind == 0) {
                        voice += Math.sin(2.0 * Math.PI * 43.0 * t) * 0.22;
                        voice += (noise.nextDouble() - 0.5) * 0.18;
                    } else if (kind == 1) {
                        voice += Math.sin(2.0 * Math.PI * 170.0 * t
                                + Math.sin(t * 31.0) * 3.0) * 0.18;
                        voice += (noise.nextDouble() - 0.5) * 0.22;
                    } else if (kind == 2) {
                        voice += Math.sin(2.0 * Math.PI * 330.0 * t) * 0.12;
                        voice += Math.sin(2.0 * Math.PI * 477.0 * t) * 0.08;
                    } else if (kind == 3) {
                        voice += Math.sin(2.0 * Math.PI * (base + 90.0 * t) * t) * 0.25;
                        voice += (noise.nextDouble() - 0.5) * 0.25;
                    } else if (kind == 4) {
                        voice += Math.sin(2.0 * Math.PI * 520.0 * t
                                + Math.sin(t * 8.0) * 2.0) * 0.13;
                        voice += Math.sin(2.0 * Math.PI * 780.0 * t) * 0.06;
                    } else if (kind == 5) {
                        voice += (noise.nextDouble() - 0.5) * 0.28;
                        voice += Math.sin(2.0 * Math.PI * 95.0 * t) * 0.16;
                    } else if (kind == 6) {
                        voice += Math.sin(2.0 * Math.PI * 990.0 * t) * 0.12;
                        voice += Math.sin(2.0 * Math.PI * 1480.0 * t) * 0.08;
                        if ((int) (t * 20.0) % 3 == 0) voice += 0.12;
                    } else if (kind == 8) {
                        voice += Math.sin(2.0 * Math.PI * 48.0 * t) * 0.25;
                        voice += (noise.nextDouble() - 0.5) * 0.28;
                    } else if (kind == 9) {
                        voice += Math.sin(2.0 * Math.PI * 210.0 * t
                                + Math.sin(t * 17.0) * 3.0) * 0.16;
                        voice += (noise.nextDouble() - 0.5) * 0.16;
                    } else if (kind == 10) {
                        voice += Math.sin(2.0 * Math.PI * 620.0 * t) * 0.13;
                        voice += Math.sin(2.0 * Math.PI * 930.0 * t) * 0.08;
                    } else {
                        voice += Math.sin(2.0 * Math.PI * 34.0 * t) * 0.32;
                        voice += (noise.nextDouble() - 0.5) * 0.24;
                    }
                    samples[i] = (short) (Math.max(-1, Math.min(1, voice * envelope)) * 21000);
                }
                AudioTrack track = newTrack(length * 2);
                if (track == null) return null;
                track.write(samples, 0, samples.length);
                track.setVolume(0.48f);
                return track;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private AudioTrack buildEating() {
            try {
                int length = RATE * 3 / 4;
                short[] samples = new short[length];
                Random noise = new Random(8128);
                for (int i = 0; i < length; i++) {
                    double t = i / (double) RATE;
                    double phase = (t * 3.7) % 1.0;
                    double burst = phase < 0.42 ? Math.exp(-phase * 10.0) : 0.0;
                    double squelch = Math.sin(2.0 * Math.PI * (150.0 - 85.0 * phase) * t)
                            * 0.26 * burst;
                    double wet = (noise.nextDouble() - 0.5) * 0.52 * burst;
                    double low = Math.sin(2.0 * Math.PI * 52.0 * t) * 0.07;
                    double envelope = Math.min(1.0, t * 20.0) * Math.min(1.0, (0.75 - t) * 20.0);
                    samples[i] = (short) (Math.max(-1, Math.min(1,
                            (squelch + wet + low) * envelope)) * 19000);
                }
                AudioTrack track = newTrack(length * 2);
                if (track == null) return null;
                track.write(samples, 0, samples.length);
                track.setVolume(0.68f);
                return track;
            } catch (Throwable ignored) {
                return null;
            }
        }

        /** Single footstep, replayed from the header on every step. */
        private AudioTrack buildFootstep(int seed, double baseFreq) {
            try {
                int length = RATE / 6;
                short[] step = new short[length];
                Random noise = new Random(seed);
                double phase = noise.nextDouble() * 6.28;
                for (int i = 0; i < length; i++) {
                    double t = i / (double) RATE;
                    double env = Math.exp(-t * 30.0);
                    double thump = Math.sin(2 * Math.PI * (baseFreq - 20 * t) * t + phase) * 0.5;
                    double crunchEnv = Math.exp(-t * 55.0);
                    double crunch = (noise.nextDouble() - 0.5) * 0.55 * crunchEnv;
                    double grit = Math.sin(2 * Math.PI * 1400 * t)
                            * (noise.nextDouble() - 0.5) * 0.12 * crunchEnv;
                    double tail = Math.sin(2 * Math.PI * 120 * t) * Math.exp(-t * 12.0) * 0.08;
                    step[i] = (short) (Math.max(-1, Math.min(1,
                            thump * env + crunch + grit + tail)) * 16000);
                }
                AudioTrack track = newTrack(length * 2);
                if (track == null) return null;
                track.write(step, 0, step.length);
                track.setVolume(0.5f);
                return track;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private AudioTrack buildSplash() {
            try {
                int length = RATE / 4;
                short[] splash = new short[length];
                Random noise = new Random(999);
                for (int i = 0; i < length; i++) {
                    double t = i / (double) RATE;
                    double env = Math.exp(-t * 16.0);
                    double water = (noise.nextDouble() - 0.5) * 0.5 * env;
                    double bloop = Math.sin(2 * Math.PI * (500 - 300 * t) * t)
                            * 0.25 * Math.exp(-t * 25.0);
                    splash[i] = (short) (Math.max(-1, Math.min(1, water + bloop)) * 14000);
                }
                AudioTrack track = newTrack(length * 2);
                if (track == null) return null;
                track.write(splash, 0, splash.length);
                track.setVolume(0.45f);
                return track;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private AudioTrack buildAlert() {
            try {
                int length = RATE / 2;
                short[] growl = new short[length];
                Random noise = new Random(31337);
                for (int i = 0; i < length; i++) {
                    double t = i / (double) RATE;
                    double env = Math.min(1, t * 8) * Math.exp(-t * 3.5);
                    double sound = Math.sin(2 * Math.PI * (70 - 25 * t) * t) * 0.4
                            + Math.sin(2 * Math.PI * 105 * t) * 0.2
                            + (noise.nextDouble() - 0.5) * 0.25;
                    growl[i] = (short) (Math.max(-1, Math.min(1, sound * env)) * 18000);
                }
                AudioTrack track = newTrack(length * 2);
                if (track == null) return null;
                track.write(growl, 0, growl.length);
                track.setVolume(0.5f);
                return track;
            } catch (Throwable ignored) {
                return null;
            }
        }

        /** Two low thumps used as a proximity heartbeat. */
        private AudioTrack buildHeartbeat() {
            try {
                int length = RATE / 2;
                short[] beat = new short[length];
                for (int i = 0; i < length; i++) {
                    double t = i / (double) RATE;
                    double env1 = Math.exp(-t * 18.0);
                    double env2 = t > 0.22 ? Math.exp(-(t - 0.22) * 20.0) : 0;
                    double s = Math.sin(2 * Math.PI * 48.0 * t) * env1 * 0.8
                            + Math.sin(2 * Math.PI * 42.0 * t) * env2 * 0.6;
                    beat[i] = (short) (Math.max(-1, Math.min(1, s)) * 20000);
                }
                AudioTrack track = newTrack(beat.length * 2);
                if (track == null) return null;
                track.write(beat, 0, beat.length);
                track.setVolume(0.5f);
                return track;
            } catch (Throwable ignored) {
                return null;
            }
        }

        /** Short dissonant screech for alerts and deaths. */
        private AudioTrack buildSting() {
            try {
                int length = RATE / 2;
                short[] sting = new short[length];
                Random noise = new Random(666);
                for (int i = 0; i < length; i++) {
                    double t = i / (double) RATE;
                    double env = Math.exp(-t * 5.0);
                    double screech = Math.sin(2 * Math.PI * (900.0 - 600.0 * t) * t) * 0.25
                            + Math.sin(2 * Math.PI * 1313.0 * t) * 0.15
                            + (noise.nextDouble() - 0.5) * 0.2;
                    sting[i] = (short) (Math.max(-1, Math.min(1, screech * env)) * 22000);
                }
                AudioTrack track = newTrack(sting.length * 2);
                if (track == null) return null;
                track.write(sting, 0, sting.length);
                track.setVolume(0.6f);
                return track;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static AudioTrack newTrack(int bufferBytes) {
            try {
                int min = AudioTrack.getMinBufferSize(RATE,
                        AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
                return new AudioTrack(AudioManager.STREAM_MUSIC, RATE,
                        AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        Math.max(min, bufferBytes), AudioTrack.MODE_STATIC);
            } catch (Throwable ignored) {
                return null;
            }
        }

        /** Plays a footstep from the beginning. */
        public synchronized void footstep(boolean sprint, boolean water) {
            AudioTrack track = null;
            if (water && splashTrack != null) {
                track = splashTrack;
            } else if (footstepTracks != null && footstepTracks.length > 0) {
                track = footstepTracks[footstepIndex % footstepTracks.length];
                footstepIndex++;
            }
            if (track == null) return;
            try {
                track.pause();
                track.flush();
                track.setPlaybackHeadPosition(0);
                track.setVolume((sprint ? 0.70f : 0.42f) * (0.9f + (footstepIndex % 3) * 0.08f));
                track.play();
            } catch (Throwable ignored) { }
        }

        /** Low growl played when the monster first spots the player. */
        public synchronized void alert() {
            if (alertTrack == null) return;
            try {
                alertTrack.pause();
                alertTrack.flush();
                alertTrack.setPlaybackHeadPosition(0);
                alertTrack.setVolume(0.5f);
                alertTrack.play();
            } catch (Throwable ignored) { }
        }

        public synchronized void monsterVoice(int kind) {
            if (kind < 0 || kind > 10) return;
            if (monsterVoices == null) return;
            AudioTrack track = monsterVoices[kind];
            if (track == null) return;
            try {
                track.pause();
                track.flush();
                track.setPlaybackHeadPosition(0);
                track.setVolume(0.55f);
                track.play();
            } catch (Throwable ignored) { }
        }

        public synchronized void monsterEating() {
            if (eatingTrack == null) return;
            try {
                eatingTrack.pause();
                eatingTrack.flush();
                eatingTrack.setPlaybackHeadPosition(0);
                eatingTrack.setVolume(0.62f);
                eatingTrack.play();
            } catch (Throwable ignored) { }
        }

        /** Heartbeat throttled internally; intensity 0..1 scales the volume. */
        public synchronized void heartbeat(float intensity, long now) {
            if (heartbeatTrack == null || intensity <= 0.05f) return;
            if (now < nextHeartbeatAt) return;
            nextHeartbeatAt = now + (long) (900 - 550 * Math.min(1, intensity));
            try {
                heartbeatTrack.pause();
                heartbeatTrack.flush();
                heartbeatTrack.setPlaybackHeadPosition(0);
                heartbeatTrack.setVolume(0.25f + 0.55f * Math.min(1, intensity));
                heartbeatTrack.play();
            } catch (Throwable ignored) { }
        }

        /** One-shot sting for alerts, deaths and level completion. */
        public synchronized void sting(float volume) {
            if (stingTrack == null) return;
            try {
                stingTrack.pause();
                stingTrack.flush();
                stingTrack.setPlaybackHeadPosition(0);
                stingTrack.setVolume(Math.max(0, Math.min(1, volume)));
                stingTrack.play();
            } catch (Throwable ignored) { }
        }

        /** Ducks the ambience while the monster is chasing. */
        public synchronized void setTension(float tension) {
            if (ambience == null) return;
            try {
                ambience.setVolume(0.16f + 0.14f * (1f - Math.min(1, tension)));
                if (biomeLayer != null) {
                    biomeLayer.setVolume(0.24f - 0.10f * Math.min(1, tension));
                }
            } catch (Throwable ignored) { }
        }
    }

    /**
     * Static definitions of every biome / level in WALLBANNON2.
     *
     * A level changes: the color palette of the room, the ambient particles,
     * the darkness, the monster (kind and speed), the collectible item, the
     * note with a hint and the puzzle that unlocks the exit door.
     */
    static class LevelData {

        public final String name;
        public final String subtitle;
        public final String intro;
        public final String itemName;
        public final String puzzleHint;

        public final int[] floorColors;
        public final int[] wallColors;
        public final int accent;

        /** 0 dust, 1 steam, 2 drips, 3 spores, 4 embers, 5 ash,
         *  6 water, 7 mycelium, 8 digital rain, 9 reactor embers,
         *  10 bone dust, 11 shadow motes, 12 ice snow */
        public final int particleKind;
        /** Base darkness alpha applied over the room. */
        public final int darkness;

        public final int monsterKind;
        public final float monsterSpeed;

        public final int puzzleType;
        public String code;
        public int[] valveTarget;

        public final int[] itemPos;
        public final int[] notePos;
        public final int[] lockerPos;
        public final int[] terminalPos;
        public int puzzleCount = 1;
        public int[] puzzleTypes;
        public int[][] terminalPositions;

        /** 0 desk, 1 pipes, 2 shelves, 3 tanks, 4 crates, 5 machinery */
        public final int propKind;
        public int difficulty = 1;
        public int[] lastSequence;
        public int[] lastWireOrder;
        public boolean[] lastFuseState;

        public LevelData(String name, String subtitle, String intro, String itemName,
                         String puzzleHint, int[] floorColors, int[] wallColors, int accent,
                         int particleKind, int darkness, int monsterKind, float monsterSpeed,
                         int puzzleType, String code, int[] valveTarget,
                         int[] itemPos, int[] notePos, int[] lockerPos, int[] terminalPos,
                         int propKind) {
            this.name = name;
            this.subtitle = subtitle;
            this.intro = intro;
            this.itemName = itemName;
            this.puzzleHint = puzzleHint;
            this.floorColors = floorColors;
            this.wallColors = wallColors;
            this.accent = accent;
            this.particleKind = particleKind;
            this.darkness = darkness;
            this.monsterKind = monsterKind;
            this.monsterSpeed = monsterSpeed;
            this.puzzleType = puzzleType;
            this.code = code;
            this.valveTarget = valveTarget;
            this.itemPos = itemPos;
            this.notePos = notePos;
            this.lockerPos = lockerPos;
            this.terminalPos = terminalPos;
            this.propKind = propKind;
        }

        public static LevelData[] createLevels() {
            LevelData[] levels = new LevelData[]{
                    new LevelData(
                            "ПОДВАЛ", "НОЧНАЯ СМЕНА 01",
                            "НАЙДИ КЛЮЧ И РАЗБЕРИСЬ С ЩИТКОМ. НЕ ДАЙ ЕМУ ТЕБЯ УВИДЕТЬ.",
                            "РЖАВЫЙ КЛЮЧ",
                            "ПОСЛЕДОВАТЕЛЬНОСТЬ ЛАМПОЧЕК НА ЩИТКЕ",
                            new int[]{0xff303a35, 0xff29332f, 0xff343d37, 0xff2b3531},
                            new int[]{0xff55604f, 0xff616a58, 0xff46524a, 0xff6f7a66},
                            0xffd2ad55, 0, 0xd9,
                            0, 31f,
                            Puzzle.TYPE_SIMON, "", new int[]{0, 0, 0},
                            new int[]{276, 176}, new int[]{86, 166}, new int[]{348, 140},
                            new int[]{421, 158}, 0),
                    new LevelData(
                            "КОТЕЛЬНАЯ", "НОЧНАЯ СМЕНА 02",
                            "ПАР ИДЁТ ИЗ ТРУБ. ОТРЕГУЛИРУЙ ВЕНТИЛИ ПО ДАВЛЕНИЮ.",
                            "СТАЛЬНАЯ РУКОЯТКА",
                            "ТАБЛИЧКА ОКОЛО ВЕНТИЛЕЙ: ЦЕЛЕВОЕ ДАВЛЕНИЕ",
                            new int[]{0xff3f3a2c, 0xff37332a, 0xff454030, 0xff3a362b},
                            new int[]{0xff6a5f49, 0xff776c55, 0xff574e3e, 0xff857a60},
                            0xffb56a3c, 1, 0xe2,
                            1, 36f,
                            Puzzle.TYPE_VALVES, "", new int[]{2, 0, 3},
                            new int[]{96, 188}, new int[]{180, 150}, new int[]{360, 140},
                            new int[]{430, 120}, 1),
                    new LevelData(
                            "АРХИВ", "НОЧНАЯ СМЕНА 03",
                            "СТЕЛЛАЖИ ДО ПОТОЛКА. КОД ОТ ДВЕРИ НАПИСАН В ЗАПИСКЕ.",
                            "АРХИВНАЯ КАРТА",
                            "ЗАПИСКА СОДЕРЖИТ 4-ЗНАЧНЫЙ КОД",
                            new int[]{0xff33313a, 0xff2c2a33, 0xff3a3742, 0xff302e38},
                            new int[]{0xff5f5b6e, 0xff6b6779, 0xff4e4a5c, 0xff7a7688},
                            0xff9a7ad2, 2, 0xe6,
                            2, 34f,
                            Puzzle.TYPE_CODE, "3147", new int[]{0, 0, 0},
                            new int[]{70, 186}, new int[]{110, 150}, new int[]{350, 140},
                            new int[]{420, 158}, 2),
                    new LevelData(
                            "ЛАБОРАТОРИЯ", "НОЧНАЯ СМЕНА 04",
                            "СПОРЫ В ВОЗДУХЕ. ТУТ ОН БЫСТРЕЕ. НУЖНА КАРТА ДОСТУПА.",
                            "КАРТА ДОСТУПА",
                            "СОЕДИНИ ОДНОЦВЕТНЫЕ ПРОВОДА НА ПАНЕЛИ",
                            new int[]{0xff2c3a33, 0xff26332d, 0xff33443a, 0xff2a3831},
                            new int[]{0xff4f6a58, 0xff5c7a66, 0xff445c4e, 0xff6a8a72},
                            0xff6ad2a0, 3, 0xe9,
                            3, 46f,
                            Puzzle.TYPE_WIRES, "", new int[]{0, 0, 0},
                            new int[]{380, 188}, new int[]{260, 160}, new int[]{200, 140},
                            new int[]{430, 90}, 3),
                    new LevelData(
                            "МАШИННЫЙ ЗАЛ", "НОЧНАЯ СМЕНА 05",
                            "ЖАР ОТ ПЕЧЕЙ. ВЕНТИЛИ И КОД — ВСЁ ПРИГОДИТСЯ.",
                            "ИНЖЕНЕРНЫЙ КЛЮЧ",
                            "ПОСЛЕДОВАТЕЛЬНОСТЬ НА ЩИТКЕ",
                            new int[]{0xff3a2f2c, 0xff332a27, 0xff443632, 0xff382e2b},
                            new int[]{0xff6a554a, 0xff7a6456, 0xff5a483e, 0xff867062},
                            0xffff7a3c, 4, 0xec,
                            4, 32f,
                            Puzzle.TYPE_SIMON, "", new int[]{0, 0, 0},
                            new int[]{60, 188}, new int[]{240, 160}, new int[]{330, 140},
                            new int[]{430, 130}, 4),
                    new LevelData(
                            "КАТАКОМБЫ", "НОЧНАЯ СМЕНА 07",
                            "КОСТИ В НИШАХ. ТИХО СЛИШКОМ. НУЖЕН КОСТЯНЫЙ КЛЮЧ.",
                            "КОСТЯНЫЙ КЛЮЧ",
                            "КОД ВЫЦАРАПАН НА НАДГРОБИИ",
                            new int[]{0xff35322c, 0xff2e2b26, 0xff3c3831, 0xff322f29},
                            new int[]{0xff5f5847, 0xff6a6250, 0xff524c3e, 0xff7a7260},
                            0xffd8c89a, 0, 0xee,
                            0, 42f,
                            Puzzle.TYPE_CODE, "6420", new int[]{0, 0, 0},
                            new int[]{300, 170}, new int[]{200, 150}, new int[]{120, 140},
                            new int[]{430, 158}, 6),
                    new LevelData(
                            "ЗАТОПЛЕННЫЙ ПОДВАЛ", "НОЧНАЯ СМЕНА 08",
                            "ВОДА ПО КОЛЕНО. ДВИЖЕНИЕ МЕДЛЕННЕЕ. НУЖНА РУКОЯТКА.",
                            "ВЕНТИЛЬНАЯ РУКОЯТКА",
                            "ЦЕЛЕВОЕ ДАВЛЕНИЕ НА ЩИТКЕ",
                            new int[]{0xff24343a, 0xff1f2e34, 0xff2a3d44, 0xff223238},
                            new int[]{0xff47606a, 0xff55707a, 0xff3d545c, 0xff648490},
                            0xff6ac8e0, 6, 0xe6,
                            1, 42f,
                            Puzzle.TYPE_VALVES, "", new int[]{1, 3, 0},
                            new int[]{70, 186}, new int[]{180, 150}, new int[]{360, 140},
                            new int[]{430, 120}, 1),
                    new LevelData(
                            "ГРИБНИЦА", "НОЧНАЯ СМЕНА 09",
                            "СПОРЫ В ТЕМНОТЕ. ВКЛЮЧИ ВСЕ ПРЕДОХРАНИТЕЛИ.",
                            "СПОРОВЫЙ КЛЮЧ",
                            "КАЖДЫЙ ТУМБЛЕР ПЕРЕКЛЮЧАЕТ СОСЕДЕЙ. ЦЕЛЬ — ВСЕ ON",
                            new int[]{0xff26352b, 0xff203027, 0xff2d4032, 0xff24352b},
                            new int[]{0xff45634c, 0xff527a58, 0xff385444, 0xff629068},
                            0xff8ad26a, 7, 0xe8,
                            5, 38f,
                            Puzzle.TYPE_FUSES, "", new int[]{0, 0, 0},
                            new int[]{80, 180}, new int[]{180, 150}, new int[]{350, 140},
                            new int[]{430, 90}, 7),
                    new LevelData(
                            "СЕРВЕРНАЯ", "НОЧНАЯ СМЕНА 10",
                            "ЦИФРОВОЙ ДОЖДЬ И ХОЛОДНЫЙ СКАНЕР. КОД МЕНЯЕТСЯ КАЖДЫЙ РАЗ.",
                            "ЦИФРОВОЙ КЛЮЧ",
                            "ЗАПИСКА СОДЕРЖИТ СВЕЖИЙ 4-ЗНАЧНЫЙ КОД",
                            new int[]{0xff202b38, 0xff1b2732, 0xff273746, 0xff202e3a},
                            new int[]{0xff405a70, 0xff4e6c84, 0xff344c60, 0xff5c7c94},
                            0xff6ad2e0, 8, 0xe9,
                            6, 44f,
                            Puzzle.TYPE_CODE, "", new int[]{0, 0, 0},
                            new int[]{70, 180}, new int[]{240, 150}, new int[]{350, 140},
                            new int[]{430, 90}, 8),
                    new LevelData(
                            "ЯДРО", "НОЧНАЯ СМЕНА 11",
                            "ЖАР, ПЕПЕЛ И ТИТАН. ОТРЕГУЛИРУЙ ДАВЛЕНИЕ ПОСЛЕДНИЙ РАЗ.",
                            "ТИТАНОВЫЙ КЛЮЧ",
                            "ЦЕЛЕВОЕ ДАВЛЕНИЕ ГЕНЕРИРУЕТСЯ ЗАНОВО",
                            new int[]{0xff382724, 0xff30211f, 0xff402d28, 0xff35231f},
                            new int[]{0xff684238, 0xff7a5040, 0xff54362f, 0xff8a5c48},
                            0xffff7a3c, 9, 0xef,
                            7, 34f,
                            Puzzle.TYPE_VALVES, "", new int[]{0, 0, 0},
                            new int[]{300, 170}, new int[]{180, 150}, new int[]{120, 140},
                            new int[]{430, 158}, 9),
                    new LevelData(
                            "КОСТЯНОЙ САД", "НОЧНАЯ СМЕНА 12",
                            "КОСТИ РАСТУТ КАК ЦВЕТЫ. ХОЗЯИН УЖЕ ИДЁТ.",
                            "КОСТЯНОЙ КЛЮЧ",
                            "РУНЫ И ПОВОРОТЫ ТРУБ ОТКРОЮТ САД",
                            new int[]{0xff302e26, 0xff29271f, 0xff38352b, 0xff2d2b23},
                            new int[]{0xff5f5847, 0xff6a6250, 0xff524c3e, 0xff7a7260},
                            0xffd8c89a, 10, 0xee,
                            8, 40f,
                            Puzzle.TYPE_RUNES, "", new int[]{0, 0, 0},
                            new int[]{300, 170}, new int[]{180, 150}, new int[]{120, 140},
                            new int[]{430, 158}, 10),
                    new LevelData(
                            "ТЕНЕВОЙ ТЕАТР", "НОЧНАЯ СМЕНА 13",
                            "ЗРИТЕЛИ АПЛОДИРУЮТ ТЕНЯМ. НЕ СМОТРИ В ЗАЛ.",
                            "ТЕНЕВОЙ КЛЮЧ",
                            "ПРОВОДА И ПРЕДОХРАНИТЕЛИ УПРАВЛЯЮТ СЦЕНОЙ",
                            new int[]{0xff29232f, 0xff231e29, 0xff302837, 0xff27212e},
                            new int[]{0xff4e425e, 0xff5c4e6e, 0xff403650, 0xff6a5a7e},
                            0xffb48ae0, 11, 0xf0,
                            9, 46f,
                            Puzzle.TYPE_WIRES, "", new int[]{0, 0, 0},
                            new int[]{70, 180}, new int[]{240, 150}, new int[]{350, 140},
                            new int[]{430, 90}, 11),
                    new LevelData(
                            "ЛЕДЯНОЙ СОБОР", "НОЧНАЯ СМЕНА 14",
                            "ЛЕДЯНОЙ ХОР поёт без слов. НЕ ПОДХОДИ К АЛТАРЮ.",
                            "ЛЕДЯНОЙ КЛЮЧ",
                            "ТРУБЫ И РУНЫ УТИХОМИРЯТ ХОР",
                            new int[]{0xff24333e, 0xff1f2d38, 0xff2a3c48, 0xff22323d},
                            new int[]{0xff47606e, 0xff55707e, 0xff3d5560, 0xff648490},
                            0xff9fe8ff, 12, 0xe9,
                            10, 38f,
                            Puzzle.TYPE_CIRCUIT, "", new int[]{0, 0, 0},
                            new int[]{80, 180}, new int[]{180, 150}, new int[]{350, 140},
                            new int[]{430, 90}, 12),
                    new LevelData(
                            "ЧЕРДАК", "ФИНАЛЬНЫЙ ВЫХОД",
                            "ПОСЛЕДНЯЯ ДВЕРЬ. КОД ИЗ АРХИВА ОТКРОЕТ ЕЁ. БЕГИ.",
                            "КЛЮЧ ОТ ЧЕРДАКА",
                            "КОД ОТ ФИНАЛЬНОЙ ДВЕРИ",
                            new int[]{0xff2e2e38, 0xff282833, 0xff353542, 0xff2c2c36},
                            new int[]{0xff565668, 0xff626278, 0xff4a4a5c, 0xff727490},
                            0xffd2d2ff, 5, 0xf0,
                            2, 48f,
                            Puzzle.TYPE_CODE, "7259", new int[]{0, 0, 0},
                            new int[]{240, 176}, new int[]{120, 150}, new int[]{360, 140},
                            new int[]{430, 158}, 5)
            };
            levels[0].difficulty = 1;
            levels[1].difficulty = 1;
            levels[2].difficulty = 2;
            levels[3].difficulty = 2;
            levels[4].difficulty = 2;
            levels[5].difficulty = 2;
            levels[6].difficulty = 3;
            levels[7].difficulty = 3;
            levels[8].difficulty = 3;
            levels[9].difficulty = 4;
            levels[10].difficulty = 4;
            levels[11].difficulty = 4;
            levels[12].difficulty = 4;
            levels[13].difficulty = 4;
            int[] extraTypes = {Puzzle.TYPE_VALVES, Puzzle.TYPE_SIMON, Puzzle.TYPE_WIRES,
                    Puzzle.TYPE_FUSES, Puzzle.TYPE_CIRCUIT, Puzzle.TYPE_RUNES,
                    Puzzle.TYPE_ORGANS, Puzzle.TYPE_PULSE};
            int[][] spots = {{70, 100}, {390, 100}, {250, 110}, {100, 220},
                    {380, 220}, {250, 160}, {70, 150}, {430, 220}};
            for (int i = 0; i < levels.length; i++) {
                LevelData item = levels[i];
                item.puzzleCount = 2 + (item.difficulty >= 3 ? 1 : 0);
                item.puzzleTypes = new int[item.puzzleCount];
                item.terminalPositions = new int[item.puzzleCount][];
                item.puzzleTypes[0] = item.puzzleType;
                item.terminalPositions[0] = item.terminalPos;
                for (int j = 1; j < item.puzzleCount; j++) {
                    item.puzzleTypes[j] = j == 1
                            ? (i % 2 == 0 ? Puzzle.TYPE_MAZE : Puzzle.TYPE_DECODE)
                            : extraTypes[(i + j * 2) % extraTypes.length];
                    int[] candidate = spots[(i + j * 2) % spots.length].clone();
                    for (int attempt = 0; attempt < spots.length
                            && item.terminalSpotBlocked(candidate); attempt++) {
                        candidate = spots[(i + j * 2 + attempt + 1) % spots.length].clone();
                    }
                    item.terminalPositions[j] = candidate;
                }
            }
            return levels;
        }

        public void randomizePuzzle(Random rng) {
            randomizePuzzle(rng, puzzleType);
        }

        public void randomizePuzzle(Random rng, int type) {
            if (type == Puzzle.TYPE_CODE || type == Puzzle.TYPE_DECODE) {
                String previous = code;
                String generated;
                do {
                    StringBuilder builder = new StringBuilder();
                    for (int i = 0; i < 4; i++) builder.append(rng.nextInt(10));
                    generated = builder.toString();
                } while (generated.equals(previous));
                code = generated;
            } else if (type == Puzzle.TYPE_VALVES) {
                int[] previous = valveTarget;
                int[] generated;
                do {
                    generated = new int[]{rng.nextInt(4), rng.nextInt(4), rng.nextInt(4)};
                } while (java.util.Arrays.equals(generated, previous)
                        || java.util.Arrays.equals(generated, new int[]{0, 0, 0}));
                valveTarget = generated;
            }
        }

        private boolean terminalSpotBlocked(int[] candidate) {
            if (GameView.blocked(candidate[0], candidate[1], PLAYER_RADIUS)) return true;
            int[][] objects = {itemPos, notePos, terminalPos,
                    new int[]{lockerPos[0] + 20, lockerPos[1] + 30}};
            for (int[] object : objects) {
                if (Math.abs(candidate[0] - object[0]) < 42
                        && Math.abs(candidate[1] - object[1]) < 42) return true;
            }
            return false;
        }

        public int floorColor(int tx, int ty) {
            return floorColors[((tx * 17 + ty * 31) % floorColors.length + floorColors.length)
                    % floorColors.length];
        }

        public int wallColor(int i) {
            return wallColors[i % wallColors.length];
        }
    }

    /**
     * Monster AI: wanders, sees the flashlight beam, hears running footsteps
     * and chases the player. Hiding breaks direct detection.
     */
    static class Monster {
        public float x, y;
        public boolean alert;
        public float pulse, breath;
        public int state; // 0 wander, 1 investigate, 2 chase, 3 search
        public float walkPhase;
        public boolean moving;
        public float aggression = 1f;
        public float senseMultiplier = 1f;
        public int facing = -1;
        public long attackStartedAt;
        public long attackUntil;
        public long deathStartedAt;
        private boolean dead;
        public long speechStartedAt;
        public long speechUntil;
        public int speechSerial;
        public String speechText = "";
        private long nextSpeechAt;
        public boolean feeding;
        public long feedStartedAt;
        public long feedUntil;
        public float feedSiteX = -999;
        public float feedSiteY = -999;
        private boolean feedApproach;
        private long nextFeedAt = -1;
        private long nextEatSoundAt;
        private boolean eatSoundPending;
        public final float[] bloodX = new float[28];
        public final float[] bloodY = new float[28];
        public final float[] bloodLife = new float[28];
        private int bloodCursor;
        private float bloodDistance;

        private static final int WANDER = 0, INVESTIGATE = 1, CHASE = 2, SEARCH = 3;

        private final int kind;
        private final float baseSpeed;
        private final Random rng;
        private final float visionLit, visionDark, hearRange;

        private float targetX, targetY;
        private float lastKnownX, lastKnownY;
        private float lostSight, searchTimer, wanderTimer;
        private long nextWanderAt;
        private float[] path;
        private int pathIndex;
        private long nextPathAt;
        private float pathTargetX = -999, pathTargetY = -999;
        private float stuckX = -999, stuckY = -999;
        private long stuckAt;
        private static final int CELL = 16, COLS = 30, ROWS = 17;
        private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        private static final String[][] SPEECH_LINES = {
                {"КРР... ШШШ", "БЛБ... НЕ-НЕ", "СКР... ТИК", "ГРР... КДА"},
                {"ЧИТ-ЧИТ... БЛБ", "ХРЮ... КДА", "СКРЕ... ШШ", "БУ-БУ... ГР"},
                {"ВВВ... ГДЕ", "МММ... ТИХО", "ШКР... ОНО", "БЛБ... НЕ-НЕ"},
                {"ГАВ... ХРР", "РРР... БЕГИ", "ЧАВ... ГРР", "СКВ... КДА"},
                {"ВОО... ШШШ", "МММ... ПЛАЧ", "ВВВ... НЕ-НЕ", "ХИ... ГРР"},
                {"БЛБ... СПОР", "ФФФ... ДЫШИ", "КРР... ГРИБ", "ШШ... НЕ-НЕ"},
                {"ТИК... ТАК", "БИП... ОНО", "СКАН... ГДЕ", "БЛБ... 01"},
                {"ГРР... БУМ", "РРР... КДА", "БОМ... ТИТ", "ГРР... НЕ-НЕ"},
                {"КЛЦ... КОСТИ", "ХРЯ... РАСТИ", "БЛБ... ХОЗЯИН", "СКР... НЕ-НЕ"},
                {"ШШ... СЦЕНА", "МММ... АПЛОД", "ВВВ... ТЕНЬ", "БЛБ... НЕ-НЕ"},
                {"ВОО... ЛЕД", "МММ... ХОР", "ШИ... КДА", "ВВВ... НЕ-НЕ"}
        };

        public Monster(LevelData level, long seed) {
            this(level, seed, level.monsterKind);
        }

        public Monster(LevelData level, long seed, int monsterKind) {
            this.kind = monsterKind;
            this.baseSpeed = level.monsterSpeed;
            this.rng = new Random(seed);
            if (kind == 1) {        // Crawler: hearing is better than eyes
                visionLit = 130; visionDark = 55; hearRange = 265;
            } else if (kind == 2) { // Watcher: balanced senses
                visionLit = 175; visionDark = 90; hearRange = 215;
            } else if (kind == 3) { // Hound: fast, sees well in the dark
                visionLit = 150; visionDark = 110; hearRange = 180;
            } else if (kind == 4) { // Weeper: slow but tracks everything
                visionLit = 190; visionDark = 140; hearRange = 240;
            } else if (kind == 5) { // Spore: enormous hearing, poor eyesight
                visionLit = 125; visionDark = 75; hearRange = 310;
            } else if (kind == 6) { // Scanner: sees through darkness
                visionLit = 220; visionDark = 165; hearRange = 255;
            } else if (kind == 7) { // Titan: powerful senses and a wide catch radius
                visionLit = 230; visionDark = 125; hearRange = 290;
            } else if (kind == 8) { // Bone Lord: relentless tracker
                visionLit = 200; visionDark = 110; hearRange = 230;
            } else if (kind == 9) { // Shadow Actor: sees in darkness
                visionLit = 180; visionDark = 160; hearRange = 200;
            } else if (kind == 10) { // Ice Choir: wide hearing
                visionLit = 160; visionDark = 130; hearRange = 280;
            } else {                // Stalker: sharp eyes
                visionLit = 205; visionDark = 80; hearRange = 170;
            }
            this.x = 405; this.y = 86;
            this.targetX = x; this.targetY = y;
            this.lastKnownX = x; this.lastKnownY = y;
            this.state = WANDER;
        }

        public void setPosition(float newX, float newY) {
            float[] safe = GameView.nearestSafePosition(newX, newY, 7, 25, 455, 67, 196);
            x = safe[0];
            y = safe[1];
            targetX = x;
            targetY = y;
            lastKnownX = x;
            lastKnownY = y;
            path = null;
            state = WANDER;
            dead = false;
            deathStartedAt = 0;
            for (int i = 0; i < bloodLife.length; i++) bloodLife[i] = 0;
            bloodDistance = 0;
        }

        public void setFeedSite(float siteX, float siteY) {
            feedSiteX = siteX;
            feedSiteY = siteY;
            nextFeedAt = -1;
            feedApproach = false;
            feeding = false;
        }

        public boolean isFeeding(long now) {
            return feeding && now < feedUntil;
        }

        public boolean pollEatSound() {
            boolean pending = eatSoundPending;
            eatSoundPending = false;
            return pending;
        }

        private void startFeeding(long now) {
            feeding = true;
            feedApproach = false;
            feedStartedAt = now;
            feedUntil = now + 5200 + rng.nextInt(2801);
            nextEatSoundAt = now;
            eatSoundPending = true;
            moving = false;
            alert = false;
            state = WANDER;
            speechText = kind % 2 == 0 ? "ЧАВ... МЯСО..." : "ХРЮ... КРОВЬ...";
            speechStartedAt = now;
            speechUntil = now + 1400;
            speechSerial++;
        }

        public int getKind() {
            return kind;
        }

        public String getName() {
            return Bestiary.name(kind);
        }

        public float getCatchRadius() {
            if (kind == 7) return 20f;
            if (kind == 8) return 18f;
            if (kind == 10) return 17f;
            if (kind == 6) return 16f;
            if (kind == 9) return 15f;
            return 14f;
        }

        public int getRenderFrame(long now) {
            if (isAttacking(now)) {
                int attackFrame = (int) ((now - attackStartedAt) / 90) % 4;
                if (attackFrame < 0) attackFrame = 0;
                return 4 + attackFrame;
            }
            if (isFeeding(now)) {
                int chewFrame = (int) ((now - feedStartedAt) / 160) % 4;
                return chewFrame < 0 ? 0 : chewFrame;
            }
            int phase;
            if (moving) {
                int pace = kind == 3 ? 5 : kind == 7 ? 2 : kind == 6 ? 3 : kind == 1 ? 4 : 3;
                phase = (int) (walkPhase * pace);
            } else {
                phase = (int) (pulse * 1.5f);
            }
            phase = (phase % 4 + 4) % 4;
            return (alert ? 4 : 0) + phase;
        }

        public boolean isAttacking(long now) {
            return now < attackUntil;
        }

        public void startDeath(long now) {
            if (dead) return;
            dead = true;
            deathStartedAt = now;
            moving = false;
            alert = false;
            feeding = false;
            state = WANDER;
            speechStartedAt = 0;
        }

        public boolean isDead(long now) {
            return dead && now >= deathStartedAt;
        }

        public boolean isGone(long now) {
            return dead && now - deathStartedAt > 1400;
        }

        public float getDeathProgress(long now) {
            if (!dead) return 0;
            return clamp((now - deathStartedAt) / 1400f, 0, 1);
        }

        public float getAttackProgress(long now) {
            if (!isAttacking(now)) return 0f;
            float progress = 1f - (attackUntil - now) / 450f;
            return Math.max(0f, Math.min(1f, progress));
        }

        public void startAttack(long now) {
            attackStartedAt = now;
            attackUntil = now + 450;
            moving = false;
            if (!isSpeaking(now)) speak(now);
        }

        public void speak(long now) {
            int speechKind = Math.max(0, Math.min(SPEECH_LINES.length - 1, kind));
            String[] lines = SPEECH_LINES[speechKind];
            speechText = lines[rng.nextInt(lines.length)];
            speechStartedAt = now;
            speechUntil = now + 1900;
            speechSerial++;
            nextSpeechAt = now + 3600 + rng.nextInt(2600);
        }

        public boolean isSpeaking(long now) {
            return now < speechUntil && speechText.length() > 0;
        }

        public float distanceTo(float px, float py) {
            return distTo(px, py);
        }

        /** Distract the monster with a flare. */
        public void lure(float lx, float ly) {
            lastKnownX = lx;
            lastKnownY = ly;
            targetX = lx;
            targetY = ly;
            state = INVESTIGATE;
            alert = true;
        }

        private float distTo(float tx, float ty) {
            float dx = tx - x, dy = ty - y;
            return (float) Math.sqrt(dx * dx + dy * dy);
        }

        private void ageBlood(float dt) {
            for (int i = 0; i < bloodLife.length; i++) {
                if (bloodLife[i] > 0) bloodLife[i] = Math.max(0, bloodLife[i] - dt);
            }
        }

        /**
         * Senses the player, picks a state and moves. Returns true on a catch.
         */
        public boolean update(float dt, long now, float px, float py, float noise,
                              boolean lit, boolean hiding) {
            moving = false;
            pulse += dt * 3;
            ageBlood(dt);
            breath += dt * (alert ? 4.5f : 1.6f);
            if (isDead(now)) {
                alert = false;
                moving = false;
                return false;
            }
            float playerDistance = distanceTo(px, py);
            if (feeding) {
                if (now < feedUntil) {
                    alert = false;
                    moving = false;
                    if (now >= nextEatSoundAt) {
                        eatSoundPending = true;
                        nextEatSoundAt = now + 560 + rng.nextInt(460);
                    }
                    return false;
                }
                feeding = false;
                feedApproach = false;
                nextFeedAt = now + 7000 + rng.nextInt(6001);
                state = WANDER;
                nextWanderAt = 0;
                wanderTimer = 0;
            }
            if (feedSiteX > -100) {
                if (nextFeedAt < 0) nextFeedAt = now + 3500 + rng.nextInt(5001);
                if (feedApproach) {
                    if (playerDistance < 72 && !hiding) {
                        feedApproach = false;
                        nextFeedAt = now + 2500;
                    } else if (distTo(feedSiteX, feedSiteY) < 20) {
                        startFeeding(now);
                        return false;
                    } else {
                        alert = false;
                        navigateTo(feedSiteX, feedSiteY, baseSpeed * 0.45f, dt, now);
                        x = clamp(x, 25, 455);
                        y = clamp(y, 67, 196);
                        return false;
                    }
                }
                if (now >= nextFeedAt && state == WANDER && !alert && playerDistance > 100) {
                    feedApproach = true;
                    targetX = feedSiteX;
                    targetY = feedSiteY;
                    state = INVESTIGATE;
                    alert = false;
                    return false;
                }
            }
            if (now >= nextSpeechAt && (state != WANDER || playerDistance < 180)) {
                speak(now);
            }

            if (hiding) {
                // Hiding breaks detection; the monster searches nearby then wanders.
                if (state == CHASE) {
                    state = SEARCH;
                    searchTimer = 2.5f;
                }
                alert = state != WANDER;
                wanderStep(dt, now);
                navigateTo(targetX, targetY, baseSpeed * 0.3f, dt, now);
                return false;
            }

            float d = playerDistance;
            boolean canSee = (lit && d < visionLit * senseMultiplier) || d < visionDark * senseMultiplier;
            boolean canHear = (noise > 0.42f && d < hearRange * senseMultiplier)
                    || (noise > 0.15f && d < hearRange * 0.45f * senseMultiplier);

            if (canSee || canHear) {
                lastKnownX = px;
                lastKnownY = py;
                lostSight = 0;
                if (canSee || state == CHASE || state == SEARCH) {
                    state = CHASE;
                } else {
                    // Heard something: go and investigate instead of instant chase.
                    state = INVESTIGATE;
                    targetX = px;
                    targetY = py;
                }
            } else {
                lostSight += dt;
                if (state == CHASE && lostSight > 0.8f) {
                    state = SEARCH;
                    searchTimer = 3.5f;
                }
            }

            float speed;
            switch (state) {
                case CHASE:
                    targetX = lastKnownX;
                    targetY = lastKnownY;
                    speed = baseSpeed * (canHear ? 1.3f : 1.12f);
                    if (kind == 7) speed *= 1.35f;
                    if (kind == 5 && d < 70) speed *= 0.9f;
                    if (d < 60) speed *= 1.25f;
                    break;
                case SEARCH:
                    targetX = lastKnownX;
                    targetY = lastKnownY;
                    speed = baseSpeed * 0.8f;
                    searchTimer -= dt;
                    if (searchTimer <= 0 || distTo(targetX, targetY) < 6) {
                        state = WANDER;
                        wanderTimer = 0;
                        nextWanderAt = 0;
                    }
                    break;
                case INVESTIGATE:
                    speed = baseSpeed * 0.7f;
                    if (distTo(targetX, targetY) < 6) {
                        state = SEARCH;
                        searchTimer = 2.5f;
                    }
                    break;
                default:
                    wanderStep(dt, now);
                    speed = baseSpeed * 0.34f;
                    break;
            }
            alert = state != WANDER;
            speed *= aggression;
            navigateTo(targetX, targetY, speed, dt, now);
            x = clamp(x, 25, 455);
            y = clamp(y, 67, 196);

            float catchRadius = getCatchRadius();
            if (d < catchRadius) return true;
            return state == CHASE && d < catchRadius + 8 && canHear;
        }

        private static int cellIndex(float x, float y) {
            int cx = Math.max(0, Math.min(COLS - 1, (int) (x / CELL)));
            int cy = Math.max(0, Math.min(ROWS - 1, (int) (y / CELL)));
            return cy * COLS + cx;
        }

        private static boolean cellFree(int cx, int cy) {
            float x = cx * CELL + CELL / 2f;
            float y = cy * CELL + CELL / 2f;
            if (x < 30 || x > 450 || y < 70 || y > 192) return false;
            return !blocked(x, y, 7);
        }

        private static boolean lineClear(float x1, float y1, float x2, float y2) {
            float dx = x2 - x1, dy = y2 - y1;
            float d = (float) Math.sqrt(dx * dx + dy * dy);
            int steps = (int) (d / 8) + 1;
            for (int i = 1; i <= steps; i++) {
                float t = i / (float) steps;
                if (blocked(x1 + dx * t, y1 + dy * t, 7)) return false;
            }
            return true;
        }

        /** BFS over the room grid; returns waypoints or null when unreachable. */
        private float[] findPath(float sx, float sy, float tx, float ty) {
            int start = cellIndex(sx, sy);
            int goal = cellIndex(tx, ty);
            if (!cellFree(goal % COLS, goal / COLS)) {
                int gcx = goal % COLS, gcy = goal / COLS;
                goal = -1;
                for (int r = 1; r <= 3 && goal < 0; r++) {
                    for (int dy = -r; dy <= r && goal < 0; dy++) {
                        for (int dx = -r; dx <= r; dx++) {
                            int nx = gcx + dx, ny = gcy + dy;
                            if (nx < 0 || ny < 0 || nx >= COLS || ny >= ROWS) continue;
                            if (cellFree(nx, ny)) {
                                goal = ny * COLS + nx;
                                break;
                            }
                        }
                    }
                }
                if (goal < 0) return null;
            }
            int[] prev = new int[COLS * ROWS];
            java.util.Arrays.fill(prev, -2);
            int[] queue = new int[COLS * ROWS];
            int qh = 0, qt = 0;
            prev[start] = -1;
            queue[qt++] = start;
            while (qh < qt) {
                int cur = queue[qh++];
                if (cur == goal) break;
                int cx = cur % COLS, cy = cur / COLS;
                for (int[] d : DIRS) {
                    int nx = cx + d[0], ny = cy + d[1];
                    if (nx < 0 || ny < 0 || nx >= COLS || ny >= ROWS) continue;
                    int ni = ny * COLS + nx;
                    if (prev[ni] != -2 || !cellFree(nx, ny)) continue;
                    prev[ni] = cur;
                    queue[qt++] = ni;
                }
            }
            if (prev[goal] == -2) return null;
            int[] rev = new int[COLS * ROWS];
            int n = 0;
            for (int cur = goal; cur != -1; cur = prev[cur]) rev[n++] = cur;
            float[] result = new float[n * 2 + 2];
            int k = 0;
            for (int i = n - 1; i >= 0; i--) {
                int cell = rev[i];
                result[k++] = (cell % COLS) * CELL + CELL / 2f;
                result[k++] = (cell / COLS) * CELL + CELL / 2f;
            }
            result[k++] = tx;
            result[k++] = ty;
            return result;
        }

        private void navigateTo(float tx, float ty, float speed, float dt, long now) {
            if (blocked(x, y, 7)) {
                float[] safe = GameView.nearestSafePosition(x, y, 7, 25, 455, 67, 196);
                x = safe[0];
                y = safe[1];
                path = null;
            }
            tx = GameView.clampValue(tx, 25, 455);
            ty = GameView.clampValue(ty, 67, 196);
            if (blocked(tx, ty, 7)) {
                float[] safeTarget = GameView.nearestSafePosition(tx, ty, 7, 25, 455, 67, 196);
                tx = safeTarget[0];
                ty = safeTarget[1];
            }
            if (lineClear(x, y, tx, ty)) {
                path = null;
                moveToward(tx, ty, speed, dt);
                checkStuck(now);
                return;
            }
            if (path == null || now >= nextPathAt || distTo(pathTargetX, pathTargetY) > 32) {
                path = findPath(x, y, tx, ty);
                pathIndex = 0;
                pathTargetX = tx;
                pathTargetY = ty;
                nextPathAt = now + 450;
            }
            if (path == null) {
                float[] safe = GameView.nearestSafePosition(x, y, 7, 25, 455, 67, 196);
                if (distTo(safe[0], safe[1]) > 2) moveToward(safe[0], safe[1], speed, dt);
                checkStuck(now);
                return;
            }
            while (pathIndex < path.length / 2 - 1
                    && distTo(path[pathIndex * 2], path[pathIndex * 2 + 1]) < 7) {
                pathIndex++;
            }
            while (pathIndex < path.length / 2 - 2
                    && lineClear(x, y, path[pathIndex * 2 + 2], path[pathIndex * 2 + 3])) {
                pathIndex++;
            }
            moveToward(path[pathIndex * 2], path[pathIndex * 2 + 1], speed, dt);
            checkStuck(now);
        }

        private void checkStuck(long now) {
            if (stuckX < -100) {
                stuckX = x; stuckY = y; stuckAt = now;
                return;
            }
            if (distTo(stuckX, stuckY) > 4) {
                stuckX = x; stuckY = y; stuckAt = now;
            } else if (now - stuckAt > 1000) {
                path = null;
                nextPathAt = 0;
                stuckAt = now;
                int[][] esc = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                for (int[] d : esc) {
                    float ex = x + d[0] * 24, ey = y + d[1] * 24;
                    if (!blocked(ex, ey, 7)) {
                        moveToward(ex, ey, 26, 0.3f);
                        break;
                    }
                }
            }
        }

        private void wanderStep(float dt, long now) {
            if (now >= nextWanderAt || wanderTimer <= 0) {
                targetX = clamp(x + (rng.nextFloat() - 0.5f) * 190, 35, 445);
                targetY = clamp(y + (rng.nextFloat() - 0.5f) * 110, 78, 185);
                wanderTimer = 2.0f + rng.nextFloat() * 2.8f;
                nextWanderAt = now + (long) (wanderTimer * 1000);
            }
            wanderTimer -= dt;
        }

        private void moveToward(float tx, float ty, float speed, float dt) {
            if (blocked(x, y, 7)) {
                float[] safe = GameView.nearestSafePosition(x, y, 7, 25, 455, 67, 196);
                x = safe[0];
                y = safe[1];
                path = null;
            }
            float gx = tx - x, gy = ty - y;
            float gd = (float) Math.sqrt(gx * gx + gy * gy);
            float oldX = x, oldY = y;
            if (gd > 2) {
                float distance = speed * dt;
                int steps = Math.max(1, (int) Math.ceil(distance / 3.0f));
                float stepX = gx / gd * distance / steps;
                float stepY = gy / gd * distance / steps;
                for (int i = 0; i < steps; i++) {
                    float nx = x + stepX;
                    if (!GameView.positionBlocked(nx, y, 7, 25, 455, 67, 196)) x = nx;
                    float ny = y + stepY;
                    if (!GameView.positionBlocked(x, ny, 7, 25, 455, 67, 196)) y = ny;
                }
            }
            float movedX = x - oldX, movedY = y - oldY;
            float moved = (float) Math.sqrt(movedX * movedX + movedY * movedY);
            if (moved > 0.001f) {
                moving = true;
                walkPhase += moved;
                if (Math.abs(gx) > 1f) facing = gx < 0 ? -1 : 1;
                bloodDistance += moved;
                if (bloodDistance >= 5) {
                    bloodDistance = 0;
                    bloodX[bloodCursor] = x - movedX * 2;
                    bloodY[bloodCursor] = y - movedY * 2 + 11;
                    bloodLife[bloodCursor] = 10;
                    bloodCursor = (bloodCursor + 1) % bloodX.length;
                }
            }
        }

        private static float clamp(float v, float a, float b) {
            return Math.max(a, Math.min(b, v));
        }
    }

    static class Puzzle {

        public static final int TYPE_CODE = 1;
        public static final int TYPE_VALVES = 2;
        public static final int TYPE_SIMON = 3;
        public static final int TYPE_WIRES = 4;
        public static final int TYPE_FUSES = 5;
        public static final int TYPE_CIRCUIT = 6;
        public static final int TYPE_RUNES = 7;
        public static final int TYPE_ORGANS = 8;
        public static final int TYPE_PULSE = 9;
        public static final int TYPE_MAZE = 10;
        public static final int TYPE_DECODE = 11;

        public static final int BTN_ENTER = 8;
        public static final int BTN_CLOSE = 9;

        public final int type;
        public boolean active = false;
        public boolean solved = false;
        public int mistakes = 0;

        // Code lock state.
        public int[] entry = new int[4];
        private String code;
        private String encodedCode = "";
        private MazeLogic maze;

        // Valve state.
        public int[] valves = new int[3];
        private int[] target;

        // Simon state.
        public int[] rightColors = new int[4];
        public boolean[] linkedLeft = new boolean[4];
        public boolean[] linkedRight = new boolean[4];
        public int selectedWire = -1;

        // Fuse box state: every switch also toggles its immediate neighbours.
        public boolean[] fuseOn = new boolean[]{true, true, true, true, true};

        public int[] pipes = new int[4];
        public int[] pipeTarget = new int[4];
        public int[] runes = new int[5];
        public int[] runeTarget = new int[5];
        private int pulseTarget;

        private int[] sequence;
        private boolean showing = false;
        private long phaseAt = 0;
        private int showIndex = -1;
        private int inputIndex = 0;
        private final Random rng;

        public Puzzle(LevelData level) {
            this(level, new Random().nextLong());
        }

        public Puzzle(LevelData level, long seed) {
            this(level, seed, level.puzzleType);
        }

        public Puzzle(LevelData level, long seed, int puzzleType) {
            this.type = puzzleType;
            this.rng = new Random(seed);
            level.randomizePuzzle(rng, puzzleType);
            this.code = level.code;
            if (type == TYPE_DECODE) encodedCode = encodeCode(this.code);
            if (type == TYPE_MAZE) maze = new MazeLogic(rng);
            this.target = level.valveTarget == null
                    ? new int[]{0, 0, 0} : level.valveTarget.clone();
            if (type == TYPE_SIMON) {
                do {
                    sequence = new int[3 + level.difficulty];
                    for (int i = 0; i < sequence.length; i++) {
                        sequence[i] = rng.nextInt(4);
                    }
                } while (java.util.Arrays.equals(sequence, level.lastSequence));
                level.lastSequence = sequence.clone();
            }
            if (type == TYPE_FUSES) {
                do {
                    for (int i = 0; i < 5; i++) fuseOn[i] = true;
                    int scrambles = 4 + level.difficulty;
                    for (int i = 0; i < scrambles; i++) toggleFuses(rng.nextInt(5));
                    if (allFusesOn()) toggleFuses(rng.nextInt(5));
                } while (java.util.Arrays.equals(fuseOn, level.lastFuseState));
                level.lastFuseState = fuseOn.clone();
            }
            if (type == TYPE_CIRCUIT) {
                do {
                    for (int i = 0; i < pipeTarget.length; i++) pipeTarget[i] = rng.nextInt(4);
                } while (java.util.Arrays.equals(pipeTarget, pipes));
            }
            if (type == TYPE_RUNES) {
                do {
                    for (int i = 0; i < runeTarget.length; i++) runeTarget[i] = rng.nextInt(6);
                } while (java.util.Arrays.equals(runeTarget, new int[]{0, 0, 0, 0, 0}));
            }
            if (type == TYPE_PULSE) {
                pulseTarget = rng.nextInt(5);
            }
            if (type == TYPE_WIRES || type == TYPE_ORGANS) {
                do {
                    rightColors = new int[]{0, 1, 2, 3};
                    for (int i = 3; i > 0; i--) {
                        int j = rng.nextInt(i + 1);
                        int tmp = rightColors[i];
                        rightColors[i] = rightColors[j];
                        rightColors[j] = tmp;
                    }
                    boolean same = true;
                    for (int i = 0; i < 4; i++) if (rightColors[i] != i) same = false;
                    if (same) {
                        int tmp = rightColors[0];
                        rightColors[0] = rightColors[1];
                        rightColors[1] = tmp;
                    }
                } while (java.util.Arrays.equals(rightColors, level.lastWireOrder));
                level.lastWireOrder = rightColors.clone();
            }
        }

        public String codeText() {
            return code == null ? "" : code;
        }

        private static String encodeCode(String value) {
            if (value == null) return "";
            StringBuilder result = new StringBuilder(value.length());
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                result.append(c >= '0' && c <= '9' ? (char) ('0' + (c - '0' + 3) % 10) : c);
            }
            return result.toString();
        }

        public String encodedCodeText() {
            return encodedCode;
        }

        public MazeLogic mazeLogic() {
            return maze;
        }

        public int[] targetSnapshot() {
            return target == null ? new int[0] : target.clone();
        }

        public int[] sequenceSnapshot() {
            return sequence == null ? new int[0] : sequence.clone();
        }

        public void open(long now) {
            active = true;
            if (type == TYPE_SIMON && !solved) startShowing(now);
        }

        public void close() {
            active = false;
        }

        public boolean isCode() {
            return type == TYPE_CODE;
        }

        public boolean isValves() {
            return type == TYPE_VALVES;
        }

        public boolean isSimon() {
            return type == TYPE_SIMON;
        }

        public boolean isWires() {
            return type == TYPE_WIRES;
        }

        public boolean isFuses() {
            return type == TYPE_FUSES;
        }

        public boolean isCircuit() {
            return type == TYPE_CIRCUIT;
        }

        public boolean isRunes() {
            return type == TYPE_RUNES;
        }

        public boolean isOrgans() {
            return type == TYPE_ORGANS;
        }

        public boolean isPulse() {
            return type == TYPE_PULSE;
        }

        public boolean isMaze() {
            return type == TYPE_MAZE;
        }

        public boolean isDecode() {
            return type == TYPE_DECODE;
        }

        public int pulseTarget() {
            return pulseTarget;
        }

        public int pulsePosition(long now) {
            int step = (int) ((Math.max(0, now) / 280) % 8);
            return step <= 4 ? step : 8 - step;
        }

        public int pipeTarget(int i) {
            return pipeTarget != null && i < pipeTarget.length ? pipeTarget[i] : 0;
        }

        public int runeTarget(int i) {
            return runeTarget != null && i < runeTarget.length ? runeTarget[i] : 0;
        }

        public String runeSymbol(int value) {
            String[] symbols = {"I", "II", "III", "IV", "V", "VI"};
            return symbols[Math.max(0, Math.min(symbols.length - 1, value))];
        }

        public int[] pipeTargetSnapshot() {
            return pipeTarget == null ? new int[0] : pipeTarget.clone();
        }

        public int[] runeTargetSnapshot() {
            return runeTarget == null ? new int[0] : runeTarget.clone();
        }

        public int fuseCount() {
            int n = 0;
            for (boolean on : fuseOn) if (on) n++;
            return n;
        }

        private boolean allFusesOn() {
            return fuseCount() == fuseOn.length;
        }

        private void toggleFuses(int button) {
            for (int d = -1; d <= 1; d++) {
                int i = button + d;
                if (i >= 0 && i < fuseOn.length) fuseOn[i] = !fuseOn[i];
            }
        }

        public int linkedCount() {
            int n = 0;
            for (boolean b : linkedLeft) if (b) n++;
            return n;
        }

        public int codeDigit(int i) {
            return code != null && i < code.length() ? code.charAt(i) - '0' : 0;
        }

        public int targetValve(int i) {
            return target != null && i < target.length ? target[i] : 0;
        }

        /** Called every frame so the Simon sequence can advance. */
        public void tick(long now) {
            if (!active || solved || type != TYPE_SIMON || !showing) {
                showIndex = -1;
                return;
            }
            long elapsed = now - phaseAt;
            long frameIndex = elapsed / 620;
            if (elapsed < 0 || frameIndex >= sequence.length) {
                showing = false;
                showIndex = -1;
                inputIndex = 0;
            } else {
                showIndex = sequence[(int) frameIndex];
            }
        }

        /** Tile that should glow right now, or -1. Used by the renderer. */
        public int litTile() {
            return showing ? showIndex : -1;
        }

        public boolean awaitingInput() {
            return type == TYPE_SIMON && !showing && !solved;
        }

        public String simonStatus() {
            if (solved) return "ВЕРНО";
            return showing ? "СМОТРИ ВНИМАТЕЛЬНО..." : "ПОВТОРИ ПОСЛЕДОВАТЕЛЬНОСТЬ";
        }

        private void startShowing(long now) {
            showing = true;
            phaseAt = now;
            inputIndex = 0;
            showIndex = -1;
        }

        /**
         * Handles a button tap. Returns true when this tap solved the puzzle.
         */
        public boolean tap(int button, long now) {
            if (!active || solved) return false;
            switch (type) {
                case TYPE_CODE:
                case TYPE_DECODE:
                    return tapCode(button);
                case TYPE_MAZE:
                    return tapMaze(button);
                case TYPE_VALVES:
                    return tapValves(button);
                case TYPE_SIMON:
                    return tapSimon(button, now);
                case TYPE_WIRES:
                case TYPE_ORGANS:
                    return tapWires(button);
                case TYPE_PULSE:
                    return tapPulse(button, now);
                case TYPE_FUSES:
                    return tapFuses(button);
                case TYPE_CIRCUIT:
                    return tapCircuit(button);
                case TYPE_RUNES:
                    return tapRunes(button);
                default:
                    return false;
            }
        }

        private boolean tapMaze(int button) {
            if (maze == null || button < MazeLogic.UP || button > MazeLogic.LEFT) return false;
            if (!maze.move(button)) {
                mistakes++;
                return false;
            }
            if (!maze.atExit()) return false;
            solved = true;
            active = false;
            return true;
        }

        private boolean tapCode(int button) {
            if (button >= 0 && button < 4) {
                entry[button] = (entry[button] + 1) % 10;
                return false;
            }
            if (button >= 4 && button < 8) {
                int d = button - 4;
                entry[d] = (entry[d] + 9) % 10;
                return false;
            }
            if (button == BTN_ENTER) {
                for (int i = 0; i < 4; i++) {
                    if (entry[i] != codeDigit(i)) {
                        mistakes++;
                        entry = new int[4];
                        return false;
                    }
                }
                solved = true;
                active = false;
                return true;
            }
            return false;
        }

        private boolean tapValves(int button) {
            if (button >= 0 && button < 3) {
                valves[button] = (valves[button] + 1) % 4;
                for (int i = 0; i < 3; i++) {
                    if (valves[i] != targetValve(i)) return false;
                }
                solved = true;
                active = false;
                return true;
            }
            return false;
        }

        private boolean tapPulse(int button, long now) {
            if (button < 0 || button >= 5) return false;
            if (button == pulseTarget && pulsePosition(now) == pulseTarget) {
                solved = true;
                active = false;
                return true;
            }
            mistakes++;
            return false;
        }

        private boolean tapWires(int button) {
            if (button >= 0 && button < 4) {
                if (!linkedLeft[button]) selectedWire = button;
                return false;
            }
            if (button >= 4 && button < 8) {
                int j = button - 4;
                if (selectedWire < 0 || linkedRight[j]) return false;
                if (rightColors[j] == selectedWire) {
                    linkedLeft[selectedWire] = true;
                    linkedRight[j] = true;
                    selectedWire = -1;
                    if (linkedCount() < 4) return false;
                    solved = true;
                    active = false;
                    return true;
                }
                mistakes++;
                selectedWire = -1;
                return false;
            }
            return false;
        }

        private boolean tapFuses(int button) {
            if (button < 0 || button >= fuseOn.length) return false;
            toggleFuses(button);
            if (!allFusesOn()) return false;
            solved = true;
            active = false;
            return true;
        }

        private boolean tapCircuit(int button) {
            if (button >= 0 && button < 4) {
                pipes[button] = (pipes[button] + 1) % 4;
            } else if (button >= 4 && button < 8) {
                int i = button - 4;
                pipes[i] = (pipes[i] + 3) % 4;
            } else {
                return false;
            }
            if (!java.util.Arrays.equals(pipes, pipeTarget)) return false;
            solved = true;
            active = false;
            return true;
        }

        private boolean tapRunes(int button) {
            if (button < 0 || button >= runes.length) return false;
            runes[button] = (runes[button] + 1) % 6;
            if (!java.util.Arrays.equals(runes, runeTarget)) return false;
            solved = true;
            active = false;
            return true;
        }

        private boolean tapSimon(int button, long now) {
            if (button == BTN_CLOSE) return false;
            if (showing || button < 0 || button > 3) return false;
            if (button == sequence[inputIndex]) {
                inputIndex++;
                if (inputIndex >= sequence.length) {
                    solved = true;
                    active = false;
                    return true;
                }
            } else {
                mistakes++;
                startShowing(now);
            }
            return false;
        }
    }
}
