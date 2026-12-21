package com.wallbannon2.game;

import android.graphics.Canvas;
import android.graphics.Paint;

final class ScaryMonsterArt {
    private ScaryMonsterArt() { }

    static void draw(Canvas canvas, Paint paint, int x, int y, long now, int kind,
                     float walkPhase, boolean moving, boolean alert, float attack) {
        int walk = moving ? (int) (Math.sin(walkPhase * 3) * 3) : 0;
        int bob = (int) (Math.sin(now / 240.0 + kind) * 1.5f);
        int lunge = (int) (Math.sin(attack * Math.PI) * 10);
        int sway = (int) (Math.sin(now / 180.0 + kind) * 2);
        int skin = kind == 9 ? 0xff514b5c : kind == 7 ? 0xff756b58
                : kind == 8 ? 0xff8b8678 : kind == 4 ? 0xff66736f : 0xff626a62;
        int light = kind == 9 ? 0xff9a8eaa : 0xffb0b09c;
        int dark = kind == 9 ? 0xff211d29 : 0xff252b28;
        int hairLength = kind == 9 ? 25 : 20;
        int hx = x + lunge / 3;
        int hy = y - 43 + bob;

        rect(canvas, paint, x - 20, y + 20, 40, 5, 0x99000000);
        if (alert) {
            circle(canvas, paint, x, y - 12, 31, 0x22ff2a2a);
        }

        limb(canvas, paint, x - 5, y + 3, x - 8 - walk, y + 21 + bob, dark, skin);
        limb(canvas, paint, x + 5, y + 3, x + 8 + walk, y + 21 - bob, dark, skin);
        rect(canvas, paint, x - 13 - walk, y + 20 + bob, 10, 3, dark);
        rect(canvas, paint, x + 4 + walk, y + 20 - bob, 10, 3, dark);

        circle(canvas, paint, x + lunge / 3, y - 13 + bob, 14, dark);
        circle(canvas, paint, x + lunge / 3, y - 13 + bob, 12, skin);
        rect(canvas, paint, x - 8 + lunge / 3, y - 22 + bob, 16, 27, skin);
        for (int i = 0; i < 4; i++) {
            line(canvas, paint, x - 7 + lunge / 3, y - 17 + i * 5 + bob,
                    x + 7 + lunge / 3, y - 15 + i * 5 + bob, light, 1);
        }
        line(canvas, paint, x + lunge / 3, y - 23 + bob,
                x + lunge / 3, y + 2 + bob, dark, 2);

        int leftHandX = x - 20 - lunge;
        int leftHandY = y + 3 + walk + bob;
        int rightHandX = x + 20 + lunge;
        int rightHandY = y + 3 - walk + bob;
        limb(canvas, paint, x - 10, y - 23 + bob, leftHandX, leftHandY, dark, skin);
        limb(canvas, paint, x + 10, y - 23 + bob, rightHandX, rightHandY, dark, skin);
        claws(canvas, paint, leftHandX, leftHandY, -1, dark, light);
        claws(canvas, paint, rightHandX, rightHandY, 1, dark, light);

        rect(canvas, paint, hx - 3, hy + 9, 6, 10, skin);
        for (int i = 0; i < 7; i++) {
            line(canvas, paint, hx - 9 + i * 3, hy - 8,
                    hx - 12 + i * 4 + sway, hy + hairLength, 0xff050507, 2);
        }

        circle(canvas, paint, hx, hy, 12, dark);
        circle(canvas, paint, hx, hy, 10, skin);
        rect(canvas, paint, hx - 7, hy + 4, 14, 8, skin);
        line(canvas, paint, hx - 9, hy - 7, hx - 12 + sway, hy + 15, 0xff050507, 2);
        line(canvas, paint, hx + 9, hy - 7, hx + 12 + sway, hy + 15, 0xff050507, 2);

        circle(canvas, paint, hx - 4, hy - 2, 4, 0xff020204);
        circle(canvas, paint, hx + 4, hy - 2, 4, 0xff020204);
        if (alert) {
            dot(canvas, paint, hx - 4, hy - 2, 0xffc43b42);
            dot(canvas, paint, hx + 4, hy - 2, 0xffc43b42);
        } else if (kind == 4) {
            dot(canvas, paint, hx - 4, hy - 2, 0xff9fe8ff);
            dot(canvas, paint, hx + 4, hy - 2, 0xff9fe8ff);
        }
        line(canvas, paint, hx, hy + 1, hx - 1, hy + 4, dark, 1);

        rect(canvas, paint, hx - 8, hy + 5, 16, 7, 0xff16090d);
        for (int i = 0; i < 5; i++) {
            rect(canvas, paint, hx - 7 + i * 3, hy + 5, 2, 2, 0xffd8d0b8);
            rect(canvas, paint, hx - 6 + i * 3, hy + 10, 2, 2, 0xffb8a88a);
        }
        line(canvas, paint, hx - 9, hy + 4, hx - 11, hy + 1, dark, 1);
        line(canvas, paint, hx + 9, hy + 4, hx + 11, hy + 1, dark, 1);
        rect(canvas, paint, hx + 3, hy + 12, 1, 4, 0xff761c28);
        dot(canvas, paint, hx + 3, hy + 16, 0xffb52b35);

        if (kind == 7) {
            line(canvas, paint, hx - 8, hy - 9, hx - 13, hy - 17, 0xffd8d0b8, 2);
            line(canvas, paint, hx + 8, hy - 9, hx + 13, hy - 17, 0xffd8d0b8, 2);
        } else if (kind == 8) {
            for (int i = 0; i < 4; i++) {
                line(canvas, paint, hx - 7 + i * 4, hy - 9,
                        hx - 9 + i * 5, hy - 16, 0xffd8d0b8, 1);
            }
        }
    }

    private static void limb(Canvas canvas, Paint paint, int x1, int y1, int x2, int y2,
                             int dark, int skin) {
        line(canvas, paint, x1, y1, x2, y2, dark, 5);
        line(canvas, paint, x1, y1, x2, y2, skin, 2);
    }

    private static void claws(Canvas canvas, Paint paint, int x, int y, int direction,
                              int dark, int light) {
        for (int i = 0; i < 4; i++) {
            int endX = x + direction * (3 + i * 2);
            int endY = y + 7 + (i % 2) * 2;
            line(canvas, paint, x, y, endX, endY, dark, 3);
            line(canvas, paint, x, y, endX, endY, light, 1);
        }
    }

    private static void rect(Canvas canvas, Paint paint, int x, int y, int w, int h, int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawRect(x, y, x + w, y + h, paint);
    }

    private static void circle(Canvas canvas, Paint paint, int x, int y, int radius, int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(x, y, radius, paint);
    }

    private static void dot(Canvas canvas, Paint paint, int x, int y, int color) {
        rect(canvas, paint, x, y, 1, 1, color);
    }

    private static void line(Canvas canvas, Paint paint, int x1, int y1, int x2, int y2,
                             int color, int width) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        canvas.drawLine(x1, y1, x2, y2, paint);
    }
}
