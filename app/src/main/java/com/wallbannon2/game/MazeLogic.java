package com.wallbannon2.game;

import java.util.Random;

public final class MazeLogic {
    public static final int SIZE = 5;
    public static final int UP = 0;
    public static final int RIGHT = 1;
    public static final int DOWN = 2;
    public static final int LEFT = 3;
    public static final int WALL_N = 1;
    public static final int WALL_E = 2;
    public static final int WALL_S = 4;
    public static final int WALL_W = 8;

    private static final int[] DX = {0, 1, 0, -1};
    private static final int[] DY = {-1, 0, 1, 0};
    private static final int[] BIT = {WALL_N, WALL_E, WALL_S, WALL_W};
    private static final int[] OPPOSITE = {WALL_S, WALL_W, WALL_N, WALL_E};

    private final int[][] walls = new int[SIZE][SIZE];
    private int x;
    private int y;

    public MazeLogic(Random random) {
        for (int ix = 0; ix < SIZE; ix++) {
            for (int iy = 0; iy < SIZE; iy++) walls[ix][iy] = 15;
        }
        generate(0, 0, random, new boolean[SIZE][SIZE]);
    }

    private void generate(int cx, int cy, Random random, boolean[][] visited) {
        visited[cx][cy] = true;
        int[] directions = {UP, RIGHT, DOWN, LEFT};
        for (int i = directions.length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            int tmp = directions[i];
            directions[i] = directions[j];
            directions[j] = tmp;
        }
        for (int direction : directions) {
            int nx = cx + DX[direction];
            int ny = cy + DY[direction];
            if (nx < 0 || ny < 0 || nx >= SIZE || ny >= SIZE || visited[nx][ny]) continue;
            walls[cx][cy] &= ~BIT[direction];
            walls[nx][ny] &= ~OPPOSITE[direction];
            generate(nx, ny, random, visited);
        }
    }

    public boolean move(int direction) {
        if (direction < UP || direction > LEFT) return false;
        if ((walls[x][y] & BIT[direction]) != 0) return false;
        x += DX[direction];
        y += DY[direction];
        return true;
    }

    public boolean atExit() {
        return x == SIZE - 1 && y == SIZE - 1;
    }

    public int x() {
        return x;
    }

    public int y() {
        return y;
    }

    public int wall(int cx, int cy) {
        if (cx < 0 || cy < 0 || cx >= SIZE || cy >= SIZE) return 15;
        return walls[cx][cy];
    }

    public int[][] snapshot() {
        int[][] copy = new int[SIZE][SIZE];
        for (int ix = 0; ix < SIZE; ix++) {
            for (int iy = 0; iy < SIZE; iy++) copy[ix][iy] = walls[ix][iy];
        }
        return copy;
    }
}
