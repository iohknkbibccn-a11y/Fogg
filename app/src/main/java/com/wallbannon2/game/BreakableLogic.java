package com.wallbannon2.game;

public final class BreakableLogic {
    private final float[][] items;

    public BreakableLogic(int count) {
        items = new float[Math.max(0, count)][];
    }

    public void add(int index, float x, float y) {
        if (index < 0 || index >= items.length) return;
        items[index] = new float[]{x, y, 0};
    }

    public int nearest(float x, float y, float range) {
        int best = -1;
        float bestDistance = range;
        for (int i = 0; i < items.length; i++) {
            float[] item = items[i];
            if (item == null || item[2] >= 0.5f) continue;
            float dx = x - item[0];
            float dy = y - item[1];
            float distance = (float) Math.sqrt(dx * dx + dy * dy);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = i;
            }
        }
        return best;
    }

    public int breakNearest(float x, float y, float range) {
        int index = nearest(x, y, range);
        if (index < 0) return -1;
        items[index][2] = 1;
        return index;
    }

    public float[][] items() {
        return items;
    }
}
