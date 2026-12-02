package com.neonei.exporter.capture;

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
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.IIcon;
import net.minecraft.util.ResourceLocation;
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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

final class IconCollector {
    private static final int SIZE = 64;
    private static final int BATCH_SIZE = 16;

    private record Icon(String key, BufferedImage image) {}
    private record Batch(int next, List<Icon> images) {}

    void collect(CaptureSession session, ItemFluidCollector.CapturedCatalog catalog) throws Exception {
        int itemCount = catalog.items().size();
        int count = itemCount + catalog.fluids().size();
        Renderer renderer = new Renderer();
        try {
            session.progress("icons", 0, count);
            for (int start = 0; start < count;) {
                int from = start;
                CaptureRows rows = session.newRows();
                Batch batch = session.render(() -> {
                    List<Icon> images = new ArrayList<>();
                    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(6);
                    int index = from;
                    do {
                        session.ctx.checkCancelled();
                        if (index < itemCount) {
                            var target = catalog.items().get(index);
                            int targetIndex = index;
                            capture(target.iconKey(), index, rows, images, () -> {
                                if (target.fallback() == null) return renderer.item(target.value());
                                // Some tab stacks have no usable sprite. Keep the category's
                                // key while rendering its catalyst, and disclose the fallback.
                                BufferedImage primary = rows.attempt("icons", target.iconKey(), targetIndex,
                                        "category_icon_fallback", () -> renderer.item(target.value()), null);
                                return primary != null ? primary : renderer.item(target.fallback());
                            });
                        } else {
                            var target = catalog.fluids().get(index - itemCount);
                            capture(target.iconKey(), index, rows, images, () -> renderer.fluid(target.value()));
                        }
                        index++;
                    } while (index < count && index - from < BATCH_SIZE && System.nanoTime() < deadline);
                    return new Batch(index, images);
                });
                for (Icon icon : batch.images()) {
                    session.ctx.checkCancelled();
                    byte[] png = rows.attempt("icons", icon.key(), -1, "encode_png", () -> png(icon.image()), null);
                    if (png != null) session.writer.writeIcon(icon.key(), png);
                }
                rows.flush(session.writer);
                start = batch.next();
                session.progress("icons", start, count);
            }
        } finally {
            if (count > 0) session.ctx.enqueueRenderCleanup(renderer::close);
        }
    }

    private static void capture(String key, int index, CaptureRows rows, List<Icon> images,
                                Callable<BufferedImage> render) throws Exception {
        BufferedImage image = rows.attempt("icons", key, index, "render_icon", render, null);
        if (image != null) images.add(new Icon(key, image));
    }

    private static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", bytes)) throw new IOException("No PNG encoder is available");
        return bytes.toByteArray();
    }

    /** Owned exclusively by the render thread, including destruction after cancellation. */
    private static final class Renderer {
        private Framebuffer fbo;
        private ByteBuffer pixels;
        private Tessellator quad;

        BufferedImage item(ItemStack stack) throws Exception {
            Minecraft mc = Minecraft.getMinecraft();
            return withFallback(() -> drawItem(mc, stack), () -> spriteFile(mc, itemSprite(stack),
                    stack.getItemSpriteNumber() == 0, stack.getItem().getColorFromItemStack(stack, 0)));
        }

        BufferedImage fluid(Fluid fluid) throws Exception {
            IIcon still = fluid.getStillIcon();
            IIcon icon = still != null ? still : fluid.getFlowingIcon();
            int color = fluid.getColor();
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

        private BufferedImage drawItem(Minecraft mc, ItemStack stack) throws IOException {
            RenderItem renderer = RenderItem.getInstance();
            return offscreen(renderer, () -> {
                renderer.zLevel = 0;
                renderer.renderWithColor = true;
                RenderHelper.enableGUIStandardItemLighting();
                GL11.glEnable(GL12.GL_RESCALE_NORMAL);
                GL11.glEnable(GL11.GL_DEPTH_TEST);
                renderer.renderItemAndEffectIntoGUI(mc.fontRenderer, mc.getTextureManager(), stack, 0, 0);
            });
        }

        private BufferedImage drawSprite(Minecraft mc, IIcon sprite, int color) throws IOException {
            if (sprite == null) throw new IOException("No atlas sprite");
            float minU = sprite.getMinU(), maxU = sprite.getMaxU();
            float minV = sprite.getMinV(), maxV = sprite.getMaxV();
            return offscreen(null, () -> {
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

        private BufferedImage offscreen(RenderItem renderer, Runnable draw) throws IOException {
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
                return readPixels();
            }
        }

        private BufferedImage readPixels() throws IOException {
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
                argb[y * SIZE + x] = alpha << 24 | (pixels.get(i) & 255) << 16
                        | (pixels.get(i + 1) & 255) << 8 | (pixels.get(i + 2) & 255);
            }
            if (!visible) throw new IOException("Renderer produced a transparent icon");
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
        int[] pixels = new int[SIZE * SIZE];
        for (int y = 0; y < SIZE; y++) for (int x = 0; x < SIZE; x++) {
            int pixel = source[(y * height / SIZE) * width + x * width / SIZE];
            int red = ((pixel >>> 16) & 255) * ((tint >>> 16) & 255) / 255;
            int green = ((pixel >>> 8) & 255) * ((tint >>> 8) & 255) / 255;
            int blue = (pixel & 255) * (tint & 255) / 255;
            pixels[y * SIZE + x] = (pixel & 0xFF000000) | red << 16 | green << 8 | blue;
        }
        return image(pixels);
    }

    private static BufferedImage image(int[] pixels) {
        BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, SIZE, SIZE, pixels, 0, SIZE);
        return image;
    }
}
