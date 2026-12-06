package com.neonei.exporter.capture;

import gregtech.api.enums.Textures.InvisibleIcon;
import gregtech.api.interfaces.IGT_ItemWithMaterialRenderer;
import gregtech.api.util.GTUtility;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.entity.RenderItem;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.IIcon;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.IItemRenderer;
import net.minecraftforge.client.MinecraftForgeClient;
import net.minecraftforge.fluids.Fluid;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GLContext;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

final class IconCollector {
    private static final int SIZE = 64;
    private static final int BATCH_SIZE = 16;
    private static final int FBO_BUCKET_SIZE = 64;
    private static final long RENDER_BUDGET = TimeUnit.MILLISECONDS.toNanos(6);
    private static final String[] DYNAMIC_NAMES = {"animated", "cosmic", "halo", "spacetime", "infinity",
            "universium", "transcendent", "eternity", "magmatter"};

    enum FboProfile {
        TRANSCENDENT(36, 143),
        RAINBOW_90(18, 250),
        GAIA_180(18, 500),
        GLITCH_2000(20, 100),
        INFINITY(20, 50),
        STANDARD(12, 100);

        final int frames;
        final int intervalMs;

        FboProfile(int frames, int intervalMs) {
            this.frames = frames;
            this.intervalMs = intervalMs;
        }

        static FboProfile select(String subRendererName, String rendererName) {
            FboProfile selected = forName(subRendererName);
            return selected == STANDARD ? forName(rendererName) : selected;
        }

        private static FboProfile forName(String name) {
            if (name == null) return STANDARD;
            return switch (name) {
                case "TranscendentMetalRenderer", "TranscendentalMetaItemRenderer" -> TRANSCENDENT;
                case "RainbowOverlayRenderer", "RainbowOverlayMetaItemRenderer" -> RAINBOW_90;
                case "GaiaSpiritRenderer" -> GAIA_180;
                case "GlitchEffectRenderer", "GlitchEffectMetaItemRenderer" -> GLITCH_2000;
                case "InfinityRenderer", "InfinityMetaItemRenderer" -> INFINITY;
                default -> STANDARD;
            };
        }
    }

    private record CapturedIcon(String key, BufferedImage frame0, SpriteAnimationExtractor.ExtractedAnimation animation,
                                FboSamples samples) {
        CapturedIcon(String key, BufferedImage frame0, SpriteAnimationExtractor.ExtractedAnimation animation) {
            this(key, frame0, animation, null);
        }
    }
    private record Batch(int next, List<CapturedIcon> images) {}
    private record TimedFrame(BufferedImage image, long capturedAt) {}

    private static final class FboSamples {
        final String key;
        final int index;
        final ItemStack stack;
        final FboProfile profile;
        final List<TimedFrame> frames = new ArrayList<>();
        boolean failed;

        FboSamples(String key, int index, ItemStack stack, FboProfile profile) {
            this.key = key;
            this.index = index;
            this.stack = stack;
            this.profile = profile;
        }

        void add(BufferedImage image) {
            frames.add(new TimedFrame(image, System.nanoTime()));
        }

        SpriteAnimationExtractor.ExtractedAnimation animation() throws IOException {
            if (failed || frames.size() < 2) return null;
            int[] times = new int[frames.size()];
            Arrays.fill(times, profile.intervalMs);
            return SpriteAnimationExtractor.deduplicateFboFrames(frames.stream().map(TimedFrame::image).toList(), times);
        }
    }

    void collect(CaptureSession session, ItemFluidCollector.CapturedCatalog catalog) throws Exception {
        int itemCount = catalog.items().size();
        int count = itemCount + catalog.fluids().size();
        Renderer renderer = new Renderer();
        Set<String> written = new HashSet<>();
        Set<String> queued = new HashSet<>();
        Map<FboProfile, List<FboSamples>> buckets = new EnumMap<>(FboProfile.class);
        try {
            session.progress("icons", 0, count);
            for (int start = 0; start < count;) {
                int from = start;
                CaptureRows rows = session.newRows();
                Batch batch = session.render(() -> {
                    List<CapturedIcon> images = new ArrayList<>();
                    long deadline = System.nanoTime() + RENDER_BUDGET;
                    int index = from;
                    do {
                        session.ctx.checkCancelled();
                        int targetIndex = index;
                        CapturedIcon icon;
                        if (index < itemCount) {
                            var target = catalog.items().get(index);
                            icon = rows.attempt("icons", target.iconKey(), index, "render_icon",
                                    () -> itemIcon(target, targetIndex, rows, renderer), null);
                        } else {
                            var target = catalog.fluids().get(index - itemCount);
                            icon = rows.attempt("icons", target.iconKey(), index, "render_icon",
                                    () -> fluidIcon(target, renderer), null);
                        }
                        if (icon != null) images.add(icon);
                        index++;
                    } while (index < count && index - from < BATCH_SIZE && System.nanoTime() < deadline);
                    return new Batch(index, images);
                });
                for (CapturedIcon icon : batch.images()) {
                    session.ctx.checkCancelled();
                    if (written.contains(icon.key())) continue;
                    FboSamples samples = icon.samples();
                    if (samples == null) {
                        writeIcon(session, rows, icon, written);
                    } else if (queued.add(icon.key())) {
                        var bucket = buckets.computeIfAbsent(samples.profile, ignored -> new ArrayList<>());
                        bucket.add(samples);
                        if (bucket.size() == FBO_BUCKET_SIZE) {
                            flushFbo(session, rows, renderer, samples.profile, bucket, written, queued);
                        }
                    }
                }
                rows.flush(session.writer);
                start = batch.next();
                if (start < count) session.progress("icons", start, count);
            }
            for (var entry : buckets.entrySet()) {
                if (entry.getValue().isEmpty()) continue;
                CaptureRows rows = session.newRows();
                flushFbo(session, rows, renderer, entry.getKey(), entry.getValue(), written, queued);
                rows.flush(session.writer);
            }
            if (count > 0) session.progress("icons", count, count);
        } finally {
            if (count > 0) session.ctx.enqueueRenderCleanup(renderer::close);
        }
    }

    private static void writeIcon(CaptureSession session, CaptureRows rows, CapturedIcon icon, Set<String> written)
            throws Exception {
        String key = icon.key();
        var animation = icon.animation();
        if (animation != null) {
            var frames = animation.uniqueFramesPng();
            for (int i = 0; i < frames.size(); i++) {
                session.ctx.checkCancelled();
                session.writer.writeIcon(animation.frameKey(key, i), frames.get(i));
            }
            session.writer.writeAnimation(key, animation.sequenceKeys(key), animation.frameTimesMs());
        } else {
            byte[] png = rows.attempt("icons", key, -1, "encode_png",
                    () -> SpriteAnimationExtractor.png(icon.frame0()), null);
            if (png == null) return;
            session.writer.writeIcon(key, png);
        }
        written.add(key);
    }

    private static void flushFbo(CaptureSession session, CaptureRows rows, Renderer renderer, FboProfile profile,
                                 List<FboSamples> bucket, Set<String> written, Set<String> queued) throws Exception {
        List<FboSamples> active = new ArrayList<>(bucket);
        active.removeIf(item -> written.contains(item.key));
        sampleFbo(session, rows, renderer, profile, active);
        for (FboSamples item : bucket) {
            session.ctx.checkCancelled();
            queued.remove(item.key);
            if (written.contains(item.key)) continue;
            var animation = rows.attempt("icons", item.key, item.index, "encode_animation", item::animation, null);
            BufferedImage frame0 = item.frames.isEmpty() ? null : item.frames.get(0).image();
            if (animation == null && (frame0 == null || !visible(frame0))) {
                frame0 = rows.attempt("icons", item.key, item.index, "render_icon",
                        () -> session.render(() -> renderer.item(item.stack)), null);
                if (frame0 == null) continue;
            }
            writeIcon(session, rows, new CapturedIcon(item.key, frame0, animation), written);
        }
        bucket.clear();
    }

    private static void sampleFbo(CaptureSession session, CaptureRows rows, Renderer renderer, FboProfile profile,
                                  List<FboSamples> active) throws Exception {
        long intervalNanos = TimeUnit.MILLISECONDS.toNanos(profile.intervalMs);
        long capturedAt = 0;
        for (int sample = 0; sample < profile.frames && !active.isEmpty(); sample++) {
            session.ctx.checkCancelled();
            if (sample > 0) {
                // Only the worker waits, and each round uses frame zero to avoid cumulative drift.
                long target = capturedAt + sample * intervalNanos;
                for (long delay; (delay = target - System.nanoTime()) > 0;) {
                    session.ctx.checkCancelled();
                    TimeUnit.NANOSECONDS.sleep(Math.min(delay, TimeUnit.MILLISECONDS.toNanos(50)));
                }
            }
            for (int start = 0; start < active.size();) {
                int from = start;
                start = session.render(() -> {
                    long deadline = System.nanoTime() + RENDER_BUDGET;
                    int index = from;
                    do {
                        session.ctx.checkCancelled();
                        FboSamples item = active.get(index++);
                        BufferedImage image = rows.attempt("icons", item.key, item.index, "render_animation_frame",
                                () -> renderer.drawItem(Minecraft.getMinecraft(), item.stack.copy(), true), null);
                        if (image == null) item.failed = true;
                        else item.add(image);
                    } while (index < active.size() && System.nanoTime() < deadline);
                    return index;
                });
            }
            active.removeIf(item -> item.failed);
            if (sample == 0 && !active.isEmpty()) capturedAt = active.get(0).frames.get(0).capturedAt();
        }
    }

    private static CapturedIcon itemIcon(ItemFluidCollector.IconTarget<ItemStack> target, int index,
                                         CaptureRows rows, Renderer renderer) throws Exception {
        String key = target.iconKey();
        ItemStack stack = target.value();
        if (target.fallback() == null) {
            CapturedIcon animated = CaptureRows.isolate(() -> animatedItemIcon(stack, key, index), failure -> {}, null);
            return animated != null ? animated : new CapturedIcon(key, renderer.item(stack), null);
        }
        // Some tab stacks have no usable sprite. Keep the tab's key if its catalyst renders instead.
        BufferedImage primary = rows.attempt("icons", key, index, "category_icon_fallback",
                () -> renderer.item(stack), null);
        return new CapturedIcon(key, primary != null ? primary : renderer.item(target.fallback()), null);
    }

    private static CapturedIcon animatedItemIcon(ItemStack stack, String key, int index) throws Exception {
        Item item = stack.getItem();
        IItemRenderer renderer = inventoryRenderer(stack);
        if (renderer == null && !(item instanceof ItemBlock)) {
            var animation = CaptureRows.isolate(() -> item.requiresMultipleRenderPasses()
                    ? multiPassAnimation(stack) : flatAnimation(stack), failure -> {}, null);
            if (animation != null) return new CapturedIcon(key, null, animation);
            if (!primordialMana(stack)) return null;
        }
        boolean gtMeta = renderer != null && hasType(item.getClass(), "gregtech.api.items.MetaGeneratedItem");
        String subRenderer = renderer != null
                ? CaptureRows.isolate(() -> gtSubRendererName(renderer, stack), failure -> {}, null) : null;
        if (gtMeta && "GeneratedMaterialRenderer".equals(subRenderer)) {
            var animation = CaptureRows.isolate(() -> gtMaterialAnimation(stack), failure -> {}, null);
            if (animation != null) return new CapturedIcon(key, null, animation);
        }
        FboProfile profile = FboProfile.select(subRenderer, renderer == null ? null : renderer.getClass().getSimpleName());
        if (profile == FboProfile.STANDARD && !shouldSampleAnimatedFbo(stack, renderer, gtMeta, subRenderer)) return null;
        return new CapturedIcon(key, null, null, new FboSamples(key, index, stack, profile));
    }

    private static SpriteAnimationExtractor.ExtractedAnimation flatAnimation(ItemStack stack) {
        var item = stack.getItem();
        if (stack.getIconIndex() instanceof TextureAtlasSprite sprite && sprite.hasAnimationMetadata()
                && sprite.getFrameCount() > 1)
            return SpriteAnimationExtractor.extract(sprite, item.getColorFromItemStack(stack, 0), SIZE);
        return null;
    }

    private static SpriteAnimationExtractor.ExtractedAnimation multiPassAnimation(ItemStack stack) throws IOException {
        Item item = stack.getItem();
        IIcon[] icons = new IIcon[item.getRenderPasses(stack.getItemDamage())];
        boolean animated = false;
        for (int pass = 0; pass < icons.length; pass++) {
            icons[pass] = item.getIcon(stack, pass);
            animated |= animatedSprite(icons[pass]);
        }
        if (!animated) return null;

        Minecraft mc = Minecraft.getMinecraft();
        List<SpriteAnimationExtractor.Layer> layers = new ArrayList<>();
        for (int pass = 0; pass < icons.length; pass++) {
            IIcon icon = icons[pass];
            if (icon == null) continue; // Forge skips passes that return no icon.
            int tint = item.getColorFromItemStack(stack, pass);
            var layer = spriteLayer(mc, icon, stack.getItemSpriteNumber() == 0, tint);
            if (layer == null) return null;
            layers.add(layer);
        }
        return SpriteAnimationExtractor.composite(layers, SIZE, SIZE);
    }

    private static SpriteAnimationExtractor.ExtractedAnimation gtMaterialAnimation(ItemStack stack) throws IOException {
        if (!(stack.getItem() instanceof IGT_ItemWithMaterialRenderer material)) return null;
        int meta = stack.getItemDamage();
        int passes = material.requiresMultipleRenderPasses() ? material.getRenderPasses(meta) : 1;
        IIcon[] icons = new IIcon[passes * 2];
        boolean animated = false;
        for (int pass = 0; pass < passes; pass++) {
            IIcon base = material.getIcon(meta, pass), overlay = material.getOverlayIcon(meta, pass);
            if (overlay == InvisibleIcon.INVISIBLE_ICON) overlay = null;
            icons[pass * 2] = base;
            icons[pass * 2 + 1] = overlay;
            animated |= animatedSprite(base) || animatedSprite(overlay);
        }
        // Filled items may render a fluid layer between the base and overlay.
        if (!animated || GTUtility.getFluidForFilledItem(stack, true) != null) return null;

        short[] rgba = material.getRGBa(stack);
        int tint = (rgba[0] & 255) << 16 | (rgba[1] & 255) << 8 | (rgba[2] & 255);
        boolean blocks = material.getSpriteNumber() == 0;
        Minecraft mc = Minecraft.getMinecraft();
        List<SpriteAnimationExtractor.Layer> layers = new ArrayList<>();
        for (int i = 0; i < icons.length; i++) {
            if (icons[i] == null) continue;
            var layer = spriteLayer(mc, icons[i], blocks, i % 2 == 0 ? tint : 0xFFFFFF);
            if (layer == null) return null;
            layers.add(layer);
        }
        return SpriteAnimationExtractor.composite(layers, SIZE, SIZE);
    }

    private static SpriteAnimationExtractor.Layer spriteLayer(Minecraft mc, IIcon icon, boolean blocks, int tint)
            throws IOException {
        return animatedSprite(icon) ? SpriteAnimationExtractor.atlasLayer((TextureAtlasSprite) icon, tint, SIZE)
                : SpriteAnimationExtractor.Layer.still(spriteFile(mc, icon, blocks, tint));
    }

    private static boolean shouldSampleAnimatedFbo(ItemStack stack, IItemRenderer renderer, boolean gtMeta,
                                                   String subRenderer) throws Exception {
        Item item = stack.getItem();
        if (primordialMana(stack)) return true;
        if (renderer == null && !(item instanceof ItemBlock)) return false;

        if (renderer != null && (hasType(item.getClass(), "ICosmicRenderItem")
                || hasType(item.getClass(), "IHaloRenderItem") || hasType(renderer.getClass(), "ICosmicRenderItem")
                || hasType(renderer.getClass(), "IHaloRenderItem")
                || renderer.getClass().getSimpleName().toLowerCase(Locale.ROOT).contains("animat"))) return true;

        if (gtMeta && (dynamicName(renderer.getClass().getSimpleName())
                || (subRenderer != null && !subRenderer.equals("GeneratedMaterialRenderer")
                        && !subRenderer.equals("DefaultItemRenderer")))) return true;

        IIcon base = CaptureRows.isolate(stack::getIconIndex, failure -> {}, null);
        if (animatedSprite(base) || (gtMeta && dynamicIcon(base))) return true;
        int passes = CaptureRows.isolate(() -> item.getRenderPasses(stack.getItemDamage()), failure -> {}, 1);
        for (int pass = 0; pass < passes; pass++) {
            int number = pass;
            IIcon icon = CaptureRows.isolate(() -> item.getIcon(stack, number), failure -> {}, null);
            if (animatedSprite(icon) || (gtMeta && dynamicIcon(icon))) return true;
        }
        if (gtMeta && (dynamicName(item.getUnlocalizedName(stack)) || gtTexturesAreDynamic(stack, passes))) return true;

        if (item instanceof ItemBlock && stack.getItemSpriteNumber() == 0) {
            Block block = Block.getBlockFromItem(item);
            if (block != null) for (int side = 0; side < 6; side++) {
                int face = side;
                if (CaptureRows.isolate(() -> animatedSprite(block.getIcon(face, stack.getItemDamage())),
                        failure -> {}, false)) return true;
            }
        }
        return false;
    }

    private static boolean primordialMana(ItemStack stack) {
        return stack.getItemDamage() == 15 && hasType(stack.getItem().getClass(), "thaumcraft.common.items.ItemResource");
    }

    private static String gtSubRendererName(IItemRenderer renderer, ItemStack stack) throws ReflectiveOperationException {
        // GT's Forge renderer dispatches to a different renderer for each metadata value.
        if (!renderer.getClass().getName().equals("gregtech.common.render.items.MetaGeneratedItemRenderer")) return null;
        var lookup = renderer.getClass().getDeclaredMethod("getRendererForItemStack", ItemStack.class);
        lookup.setAccessible(true);
        Object selected = lookup.invoke(renderer, stack);
        return selected == null ? null : selected.getClass().getSimpleName();
    }

    private static boolean gtTexturesAreDynamic(ItemStack stack, int passes) throws Exception {
        Item item = stack.getItem();
        Class<?> type = item.getClass();
        int meta = stack.getItemDamage();
        // Generated GT renderers can bypass the Forge icon hooks for both variants and material overlays.
        IIcon[] variants = CaptureRows.isolate(() -> {
            int index = meta - type.getField("mOffset").getShort(item);
            IIcon[][] icons = (IIcon[][]) type.getField("mIconList").get(item);
            return index >= 0 && index < icons.length ? icons[index] : null;
        }, failure -> {}, null);
        if (variants != null) for (IIcon icon : variants) {
            if (animatedSprite(icon) || dynamicIcon(icon)) return true;
        }
        for (String getter : List.of("getIcon", "getOverlayIcon")) {
            for (int pass = 0; pass < Math.max(1, passes); pass++) {
                int number = pass;
                IIcon icon = CaptureRows.isolate(() -> (IIcon) type.getMethod(getter, int.class, int.class)
                        .invoke(item, meta, number), failure -> {}, null);
                if (animatedSprite(icon) || dynamicIcon(icon)) return true;
            }
        }
        return false;
    }

    private static boolean hasType(Class<?> type, String name) {
        if (type == null) return false;
        if (type.getName().equals(name) || type.getSimpleName().equals(name)) return true;
        for (Class<?> iface : type.getInterfaces()) if (hasType(iface, name)) return true;
        return hasType(type.getSuperclass(), name);
    }

    private static boolean animatedSprite(IIcon icon) {
        return icon instanceof TextureAtlasSprite sprite && sprite.hasAnimationMetadata();
    }

    private static boolean dynamicIcon(IIcon icon) {
        return icon != null && dynamicName(icon.getIconName());
    }

    private static boolean dynamicName(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        for (String hint : DYNAMIC_NAMES) if (lower.contains(hint)) return true;
        return false;
    }

    private static CapturedIcon fluidIcon(ItemFluidCollector.IconTarget<Fluid> target, Renderer renderer)
            throws Exception {
        Fluid fluid = target.value();
        IIcon still = fluid.getStillIcon();
        IIcon icon = still != null ? still : fluid.getFlowingIcon();
        int color = fluid.getColor();
        var animation = icon instanceof TextureAtlasSprite sprite
                ? SpriteAnimationExtractor.extract(sprite, color, SIZE) : null;
        return new CapturedIcon(target.iconKey(), animation == null ? renderer.fluid(icon, color) : null, animation);
    }

    private static boolean customRenderer(ItemStack stack) {
        return inventoryRenderer(stack) != null;
    }

    private static IItemRenderer inventoryRenderer(ItemStack stack) {
        return MinecraftForgeClient.getItemRenderer(stack, IItemRenderer.ItemRenderType.INVENTORY);
    }

    /** Owned exclusively by the render thread, including destruction after cancellation. */
    private static final class Renderer {
        private Framebuffer fbo;
        private ByteBuffer pixels;
        private Tessellator quad;

        BufferedImage item(ItemStack stack) throws Exception {
            Minecraft mc = Minecraft.getMinecraft();
            return withFallback(() -> drawItem(mc, stack, false), () -> spriteFile(mc, itemSprite(stack),
                    stack.getItemSpriteNumber() == 0, stack.getItem().getColorFromItemStack(stack, 0)));
        }

        BufferedImage fluid(IIcon icon, int color) throws Exception {
            Minecraft mc = Minecraft.getMinecraft();
            return withFallback(() -> drawSprite(mc, icon, color), () -> spriteFile(mc, icon, true, color));
        }

        private static BufferedImage withFallback(Callable<BufferedImage> primary, Callable<BufferedImage> fallback)
                throws Exception {
            Throwable[] renderFailure = new Throwable[1];
            BufferedImage rendered = CaptureRows.isolate(primary, failure -> renderFailure[0] = failure, null);
            if (rendered != null) return rendered;
            return CaptureRows.isolate(fallback, failure -> {
                throw new IOException(CaptureRows.describe(renderFailure[0]) + "; sprite fallback failed: "
                        + CaptureRows.describe(failure), failure);
            }, null);
        }

        private BufferedImage drawItem(Minecraft mc, ItemStack stack, boolean allowTransparent) throws Exception {
            RenderItem renderer = RenderItem.getInstance();
            boolean cleanBase = CaptureRows.isolate(() -> stack.hasEffect(0) && !customRenderer(stack),
                    failure -> {}, false);
            return offscreen(renderer, allowTransparent, () -> {
                renderer.zLevel = 0;
                renderer.renderWithColor = true;
                RenderHelper.enableGUIStandardItemLighting();
                GL11.glEnable(GL12.GL_RESCALE_NORMAL);
                GL11.glEnable(GL11.GL_DEPTH_TEST);
                if (cleanBase) renderer.renderItemIntoGUI(mc.fontRenderer, mc.getTextureManager(), stack, 0, 0, false);
                else renderer.renderItemAndEffectIntoGUI(mc.fontRenderer, mc.getTextureManager(), stack, 0, 0);
            });
        }

        private BufferedImage drawSprite(Minecraft mc, IIcon sprite, int color) throws IOException {
            if (sprite == null) throw new IOException("No atlas sprite");
            float minU = sprite.getMinU(), maxU = sprite.getMaxU();
            float minV = sprite.getMinV(), maxV = sprite.getMaxV();
            return offscreen(null, false, () -> {
                mc.getTextureManager().bindTexture(TextureMap.locationBlocksTexture);
                GL11.glDisable(GL11.GL_LIGHTING);
                GL11.glDisable(GL11.GL_ALPHA_TEST);
                GL11.glDisable(GL11.GL_DEPTH_TEST);
                GL11.glDisable(GL11.GL_CULL_FACE);
                GL11.glDisable(GL11.GL_BLEND);
                GL11.glColor4f(((color >>> 16) & 255) / 255F, ((color >>> 8) & 255) / 255F, (color & 255) / 255F, 1);
                if (quad == null) quad = new Tessellator();
                quad.startDrawingQuads();
                quad.addVertexWithUV(0, 16, 0, minU, maxV);
                quad.addVertexWithUV(16, 16, 0, maxU, maxV);
                quad.addVertexWithUV(16, 0, 0, maxU, minV);
                quad.addVertexWithUV(0, 0, 0, minU, minV);
                quad.draw();
            });
        }

        private BufferedImage offscreen(RenderItem renderer, boolean allowTransparent, Runnable draw) throws IOException {
            if (!OpenGlHelper.isFramebufferEnabled()) throw new IOException("Framebuffer rendering is disabled");
            try (GlStateGuard guard = new GlStateGuard(renderer)) {
                if (fbo == null) fbo = new Framebuffer(SIZE, SIZE, true);
                fbo.bindFramebuffer(true);
                guard.gui();
                GL11.glColorMask(true, true, true, true);
                GL11.glDepthMask(true);
                GL11.glClearColor(0, 0, 0, 0);
                GL11.glClearDepth(1);
                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
                draw.run();
                fbo.bindFramebuffer(false);
                return readPixels(allowTransparent);
            }
        }

        private BufferedImage readPixels(boolean allowTransparent) throws IOException {
            if (pixels == null) pixels = BufferUtils.createByteBuffer(SIZE * SIZE * 4);
            pixels.clear();
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
            var caps = GLContext.getCapabilities();
            boolean usePbo = caps.OpenGL21 || caps.GL_ARB_pixel_buffer_object;
            int pbo = usePbo ? GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING) : 0;
            if (pbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            try {
                GL11.glReadPixels(0, 0, SIZE, SIZE, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            } finally {
                if (pbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbo);
            }
            int[] argb = new int[SIZE * SIZE];
            boolean visible = false;
            for (int y = 0; y < SIZE; y++) for (int x = 0; x < SIZE; x++) {
                int i = ((SIZE - 1 - y) * SIZE + x) * 4;
                int alpha = pixels.get(i + 3) & 255;
                if (alpha != 0) visible = true;
                if (alpha != 0) argb[y * SIZE + x] = alpha << 24 | (pixels.get(i) & 255) << 16
                        | (pixels.get(i + 1) & 255) << 8 | (pixels.get(i + 2) & 255);
            }
            if (!visible && !allowTransparent) throw new IOException("Renderer produced a transparent icon");
            return image(argb);
        }

        private void close() {
            if (fbo == null || !Display.isCreated()) return;
            try (GlStateGuard ignored = new GlStateGuard(null)) {
                if (OpenGlHelper.isFramebufferEnabled()) fbo.deleteFramebuffer();
                else {
                    OpenGlHelper.func_153184_g(fbo.depthBuffer);
                    TextureUtil.deleteTexture(fbo.framebufferTexture);
                    OpenGlHelper.func_153174_h(fbo.framebufferObject);
                }
            } finally {
                fbo = null;
            }
        }
    }

    private static IIcon itemSprite(ItemStack stack) {
        if (stack.getItem() instanceof ItemBlock && stack.getItemSpriteNumber() == 0) {
            Block block = Block.getBlockFromItem(stack.getItem());
            if (block != null && RenderBlocks.renderItemIn3d(block.getRenderType())) {
                IIcon face = block.getIcon(2, stack.getItemDamage());
                if (face != null) return face;
            }
        }
        return stack.getIconIndex();
    }

    private static BufferedImage spriteFile(Minecraft mc, IIcon icon, boolean blocks, int tint) throws IOException {
        if (icon == null || icon.getIconName() == null) throw new IOException("No fallback sprite");
        int width = icon.getIconWidth();
        int height = icon.getIconHeight();
        if (icon instanceof TextureAtlasSprite sprite) {
            for (int frame = 0; frame < sprite.getFrameCount(); frame++) {
                int[][] mipmaps = sprite.getFrameTextureData(frame);
                if (mipmaps != null && mipmaps.length > 0 && mipmaps[0] != null && width > 0 && height > 0
                        && mipmaps[0].length == (long) width * height) {
                    return scale(mipmaps[0], width, height, tint);
                }
            }
        }
        // Static atlas sprites may no longer have their CPU frames after stitching.
        ResourceLocation name = new ResourceLocation(icon.getIconName());
        String path = name.getResourcePath();
        if (!path.startsWith("textures/")) path = (blocks ? "textures/blocks/" : "textures/items/") + path;
        if (!path.endsWith(".png")) path += ".png";
        ResourceLocation resource = new ResourceLocation(name.getResourceDomain(), path);
        try (var in = mc.getResourceManager().getResource(resource).getInputStream()) {
            BufferedImage sprite = ImageIO.read(in);
            if (sprite == null) throw new IOException("Unreadable sprite: " + resource);
            width = sprite.getWidth();
            height = height > 0 && height <= sprite.getHeight() ? height : Math.min(width, sprite.getHeight());
            return scale(sprite.getRGB(0, 0, width, height, null, 0, width), width, height, tint);
        }
    }

    private static BufferedImage scale(int[] source, int width, int height, int tint) {
        return SpriteAnimationExtractor.image(source, width, height, tint, SIZE);
    }

    private static boolean visible(BufferedImage image) {
        for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
            if ((image.getRGB(x, y) >>> 24) != 0) return true;
        }
        return false;
    }

    private static BufferedImage image(int[] pixels) {
        BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, SIZE, SIZE, pixels, 0, SIZE);
        return image;
    }
}
