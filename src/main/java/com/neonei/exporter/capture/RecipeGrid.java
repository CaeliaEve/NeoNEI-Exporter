package com.neonei.exporter.capture;

import codechicken.nei.PositionedStack;

import java.util.List;

final class RecipeGrid {
    private RecipeGrid() {}

    static Integer[] slots(List<PositionedStack> stacks, int left, int top, int dx, int dy) {
        if (stacks.isEmpty() || stacks.size() > 9) return null;
        Integer[] slots = new Integer[9];
        for (int i = 0; i < stacks.size(); i++) {
            PositionedStack stack = stacks.get(i);
            int x = stack.relx - left, y = stack.rely - top;
            if (x < 0 || y < 0 || x > 2 * dx || y > 2 * dy || x % dx != 0 || y % dy != 0) return null;
            int cell = y / dy * 3 + x / dx;
            if (slots[cell] != null) return null;
            slots[cell] = i;
        }
        return slots;
    }
}
