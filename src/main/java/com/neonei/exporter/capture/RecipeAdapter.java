package com.neonei.exporter.capture;

import codechicken.nei.recipe.ICraftingHandler;

interface RecipeAdapter {
    String name();
    boolean supports(ICraftingHandler handler);
    String categoryId(ICraftingHandler handler);
    void collect(ICraftingHandler handler, RecipeEmitContext emit) throws Exception;
}
