package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;

import java.util.List;

final class RecipeGrid {
    private RecipeGrid() {}

    static Integer[] slots(List<?> stacks, int left, int top, int dx, int dy) {
        return slots(stacks, 3, 3, left, top, dx, dy);
    }

    static Integer[] slots(List<?> stacks, int width, int height, int left, int top, int dx, int dy) {
        int count = cellCount(width, height);
        if (stacks.isEmpty() || stacks.size() > count || dx <= 0 || dy <= 0) return null;
        Integer[] slots = new Integer[count];
        for (int i = 0; i < stacks.size(); i++) {
            if (!(stacks.get(i) instanceof PositionedStack stack)) return null;
            int x = stack.relx - left, y = stack.rely - top;
            if (x < 0 || y < 0 || x / dx >= width || y / dy >= height || x % dx != 0 || y % dy != 0)
                return null;
            int cell = y / dy * width + x / dx;
            if (slots[cell] != null) return null;
            slots[cell] = i;
        }
        return slots;
    }

    static int cellCount(int width, int height) {
        if (width <= 0 || height <= 0 || (long) width * height > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid crafting grid dimensions");
        return width * height;
    }
}
