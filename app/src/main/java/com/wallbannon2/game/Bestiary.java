package com.wallbannon2.game;

public final class Bestiary {
    public static final int COUNT = 11;

    private Bestiary() {
    }

    public static String name(int kind) {
        switch (kind) {
            case 1: return "ПОЛЗУН";
            case 2: return "НАБЛЮДАТЕЛЬ";
            case 3: return "ПЁС";
            case 4: return "ПЛАКСИВА";
            case 5: return "СПОРОВИК";
            case 6: return "СКАНЕР";
            case 7: return "ТИТАН";
            case 8: return "КОСТЯНОЙ ХОЗЯИН";
            case 9: return "ТЕНЕВОЙ АКТЁР";
            case 10: return "ЛЕДЯНОЙ ХОР";
            default: return "СТАЛКЕР";
        }
    }

    public static boolean has(int mask, int kind) {
        return kind >= 0 && kind < COUNT && (mask & (1 << kind)) != 0;
    }

    public static int mark(int mask, int kind) {
        if (kind < 0 || kind >= COUNT) return mask;
        return mask | (1 << kind);
    }

    public static int count(int mask) {
        return Integer.bitCount(mask & 0x7ff);
    }
}
