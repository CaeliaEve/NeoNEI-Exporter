package com.neonei.exporter.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.gtnewhorizon.gtnhlib.client.renderer.CallbackTessellator;
import com.gtnewhorizon.gtnhlib.client.renderer.CapturingTessellator;
import com.gtnewhorizon.gtnhlib.client.renderer.LocalTessellator;
import com.gtnewhorizon.gtnhlib.client.renderer.TessellatorManager;
import com.gtnewhorizon.gtnhlib.client.renderer.cel.model.quad.ModelQuad;
import com.gtnewhorizon.gtnhlib.client.renderer.cel.model.quad.ModelQuadView;
import com.gtnewhorizon.gtnhlib.client.renderer.tessellator.TessellatorCallback;
import com.neonei.exporter.io.EntityKey;
import cpw.mods.fml.relauncher.ReflectionHelper;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ModelBase;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.IBlockAccess;
import net.minecraftforge.client.ForgeHooksClient;
import net.minecraftforge.client.MinecraftForgeClient;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GLContext;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.neonei.exporter.capture.CaptureRows.object;

/** Captures client render geometry and detaches it from the renderer before the worker writes the dump. */
final class BlockModelCapturer implements AutoCloseable {
    private static final int MAX_QUADS = 512;
    private static final int MAX_TESR_TEXTURE_SIDE = 1024;
    static final UvBounds FULL_TEXTURE_UV = new UvBounds(0, 1, 0, 1);
    private static final boolean LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
    private static final int[] PACK_SETTINGS = {
            GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_PIXELS, GL11.GL_PACK_SKIP_ROWS
    };

    private final Map<TextureAtlasSprite, Texture> textures = new IdentityHashMap<>();
    private final Map<Integer, Texture> tesrTextures = new HashMap<>();
    private final Set<String> queuedTextureKeys = new HashSet<>();
    private SpriteIndex atlas;
    private TextureMap atlasMap;
    private TexturePixels atlasPixels;
    private boolean atlasReadAttempted;
    private boolean closed;
    private Field worldRenderPass;

    private record ExtraFrame(String key, byte[] png) {}

    private record Texture(String key, byte[] png, List<ExtraFrame> extraFrames,
                           List<String> animSequence, int[] animTimesMs) {
        Texture(String key, byte[] png) { this(key, png, List.of(), List.of(), null); }
    }

    @FunctionalInterface
    interface AtlasFrame {
        BufferedImage read(TextureAtlasSprite sprite) throws IOException;
    }

    JsonArray capture(Block block, IBlockAccess access, int x, int y, int z, CaptureRows rows) throws Exception {
        return CaptureRows.isolate(() -> captureBlock(block, access, x, y, z, rows), failure -> {}, null);
    }

    private JsonArray captureBlock(Block block, IBlockAccess access, int x, int y, int z, CaptureRows rows)
            throws ReflectiveOperationException {
        if (TessellatorManager.isCurrentlyCapturing() || TessellatorManager.getDirectCaptureDepth() != 0
                || TessellatorManager.get() instanceof LocalTessellator) return null;

        Minecraft client = Minecraft.getMinecraft();
        if (atlas == null) {
            if (!(client.getTextureManager().getTexture(TextureMap.locationBlocksTexture) instanceof TextureMap map))
                return null;
            atlas = SpriteIndex.fromAtlas(map);
            atlasMap = map;
        }
        if (worldRenderPass == null)
            worldRenderPass = ReflectionHelper.findField(ForgeHooksClient.class, "worldRenderPass");

        var settings = client.gameSettings;
        int previousAo = settings.ambientOcclusion;
        int previousRenderPass = MinecraftForgeClient.getRenderPass();
        int previousWorldPass = ForgeHooksClient.getWorldRenderPass();
        float minX = (float) block.getBlockBoundsMinX(), minY = (float) block.getBlockBoundsMinY(),
                minZ = (float) block.getBlockBoundsMinZ(), maxX = (float) block.getBlockBoundsMaxX(),
                maxY = (float) block.getBlockBoundsMaxY(), maxZ = (float) block.getBlockBoundsMaxZ();
        JsonArray model = new JsonArray();
        Map<String, Texture> usedTextures = new LinkedHashMap<>();
        try {
            settings.ambientOcclusion = 0;
            for (int pass = 0; pass < 2 && model.size() < MAX_QUADS; pass++) {
                ForgeHooksClient.setRenderPass(pass);
                worldRenderPass.setInt(null, pass);
                if (block.canRenderInPass(pass)
                        && !capturePass(block, access, x, y, z, pass, client.getResourceManager(), model, usedTextures))
                    return null;
            }
        } finally {
            settings.ambientOcclusion = previousAo;
            block.setBlockBounds(minX, minY, minZ, maxX, maxY, maxZ);
            ForgeHooksClient.setRenderPass(previousRenderPass);
            worldRenderPass.setInt(null, previousWorldPass);
        }
        if (model.size() == 0) {
            TileEntity te = access.getTileEntity(x, y, z);
            TileEntitySpecialRenderer tesr = TileEntityRendererDispatcher.instance.getSpecialRenderer(te);
            if (tesr != null) captureTesr(te, tesr, model, usedTextures);
        }
        if (model.size() == 0) return null;
        for (Texture texture : usedTextures.values()) {
            if (!queuedTextureKeys.add(texture.key())) continue;
            rows.blockTexture(texture.key(), texture.png());
            for (ExtraFrame frame : texture.extraFrames()) rows.blockTexture(frame.key(), frame.png());
            if (!texture.animSequence().isEmpty())
                rows.animation(texture.key(), texture.animSequence(), texture.animTimesMs());
        }
        return model;
    }

    private boolean capturePass(Block block, IBlockAccess access, int x, int y, int z, int pass,
                                IResourceManager resources, JsonArray model, Map<String, Texture> usedTextures) {
        RenderBlocks renderer = new RenderBlocks(access);
        renderer.renderAllFaces = true;
        CapturingTessellator tess = TessellatorManager.startCapturingAndGet();
        try {
            List<? extends ModelQuadView> quads;
            boolean rendered = false;
            try {
                tess.resetOffset();
                tess.setTranslation(-x, -y, -z);
                tess.startDrawingQuads();
                renderer.renderBlockByRenderType(block, x, y, z);
                rendered = true;
            } finally {
                if (!rendered) tess.discard();
                // GTNHLib draws only if the renderer left a batch open. Its list is valid until clearQuads().
                quads = TessellatorManager.stopCapturingToPooledQuads();
            }
            for (ModelQuadView quad : quads) {
                if (model.size() == MAX_QUADS) break;
                SpriteRegion sprite = atlas.resolve(quad);
                if (sprite == null) continue;
                JsonArray coordinates = quadCoordinates(quad, sprite.uv());
                if (coordinates == null) continue;
                Texture texture = texture(sprite.sprite(), resources);
                if (texture == null) return false;
                usedTextures.putIfAbsent(texture.key(), texture);
                model.add(encodeQuad(quad, texture.key(), pass, coordinates));
            }
            return true;
        } finally {
            try {
                tess.discard();
                // If flushing threw before GTNHLib popped the capture, unwind it with the draw discarded.
                if (TessellatorManager.isCurrentlyCapturing()) TessellatorManager.stopCapturingToPooledQuads();
            } finally {
                tess.clearQuads();
                tess.clearPrimitives();
                tess.resetOffset();
            }
        }
    }

    private void captureTesr(TileEntity te, TileEntitySpecialRenderer tesr, JsonArray model,
                             Map<String, Texture> usedTextures) throws ReflectiveOperationException {
        if (GL11.glGetInteger(GL11.GL_LIST_INDEX) != 0) return;
        Set<ModelRenderer> parts = Collections.newSetFromMap(new IdentityHashMap<>());
        // Even the initial attempt can compile a cold part; don't leave an empty list in the renderer.
        findModelParts(tesr, 2, parts);
        var callback = new TesrCapture(Minecraft.getMinecraft().getResourceManager(), model, usedTextures);
        if (parts.isEmpty()) {
            renderTesr(te, tesr, callback);
            return;
        }
        Field compiled = ReflectionHelper.findField(ModelRenderer.class, "compiled", "field_78812_q");
        Field displayList = ReflectionHelper.findField(ModelRenderer.class, "displayList", "field_78811_r");
        List<ModelList> lists = new ArrayList<>(parts.size());
        for (ModelRenderer part : parts)
            lists.add(new ModelList(part, compiled.getBoolean(part), displayList.getInt(part)));

        renderTesrWithModelLists(te, tesr, callback, lists, compiled, displayList, false);
        if (model.size() == 0 && lists.stream().anyMatch(ModelList::compiled))
            renderTesrWithModelLists(te, tesr, callback, lists, compiled, displayList, true);
    }

    private static void findModelParts(Object owner, int depth, Set<ModelRenderer> parts)
            throws IllegalAccessException {
        if (owner instanceof ModelRenderer part) {
            if (!parts.add(part) || depth == 0 || part.childModels == null) return;
            for (Object child : part.childModels)
                if (child instanceof ModelRenderer) findModelParts(child, depth - 1, parts);
            return;
        }
        if (depth == 0) return;
        if (owner instanceof ModelBase base && base.boxList != null) {
            // boxList also holds child parts registered with this model.
            for (Object part : base.boxList)
                if (part instanceof ModelRenderer renderer) parts.add(renderer);
        }
        for (Class<?> type = owner.getClass(); type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                Class<?> fieldType = field.getType();
                boolean array = fieldType.isArray();
                Class<?> modelType = array ? fieldType.getComponentType() : fieldType;
                if (!ModelBase.class.isAssignableFrom(modelType) && !ModelRenderer.class.isAssignableFrom(modelType))
                    continue;
                try {
                    field.setAccessible(true);
                } catch (RuntimeException inaccessible) {
                    continue;
                }
                Object value = field.get(Modifier.isStatic(field.getModifiers()) ? null : owner);
                if (value instanceof Object[] models) {
                    for (Object part : models) if (part != null) findModelParts(part, depth - 1, parts);
                } else if (value != null) {
                    findModelParts(value, depth - 1, parts);
                }
            }
        }
    }

    private record ModelList(ModelRenderer part, boolean compiled, int id) {}

    private void renderTesrWithModelLists(TileEntity te, TileEntitySpecialRenderer tesr, TesrCapture callback,
                                         List<ModelList> lists, Field compiled, Field displayList, boolean retry)
            throws IllegalAccessException {
        try {
            if (retry) {
                for (ModelList list : lists) {
                    // ModelRenderer allocates a fresh scratch ID on recompilation.
                    displayList.setInt(list.part(), 0);
                    compiled.setBoolean(list.part(), false);
                }
            }
            renderTesr(te, tesr, callback);
        } finally {
            Set<Integer> scratchLists = new HashSet<>();
            for (ModelList list : lists) {
                int scratch = displayList.getInt(list.part());
                compiled.setBoolean(list.part(), list.compiled());
                displayList.setInt(list.part(), list.id());
                if (scratch > 0 && scratch != list.id()) scratchLists.add(scratch);
            }
            for (ModelList list : lists) scratchLists.remove(list.id());
            for (int scratch : scratchLists) {
                try {
                    GLAllocation.deleteDisplayLists(scratch);
                } catch (NullPointerException untracked) {
                    // Some modded parts allocate a GL list without registering it with GLAllocation.
                    GL11.glDeleteLists(scratch, 1);
                }
            }
        }
    }

    private void renderTesr(TileEntity te, TileEntitySpecialRenderer tesr, TesrCapture callback) {
        try (GlStateGuard guard = new GlStateGuard(null)) {
            Framebuffer scratch = null;
            try {
                guard.gui(); // Push the matrices, including an identity modelview, and set white.
                if (OpenGlHelper.isFramebufferEnabled()) {
                    scratch = new Framebuffer(1, 1, true);
                    scratch.bindFramebuffer(true);
                } else {
                    GL11.glViewport(0, 0, 0, 0);
                }
                GL11.glColorMask(false, false, false, false);
                GL11.glDepthMask(false);
                GL11.glStencilMask(0);
                GL11.glDisable(GL11.GL_BLEND);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, atlasMap.getGlTextureId());
                TessellatorManager.startCapturingDirect(callback);
                try {
                    tesr.renderTileEntityAt(te, 0, 0, 0, 0);
                } finally {
                    try {
                        TessellatorManager.stopCapturingDirect();
                    } finally {
                        // A ModelBox or mod renderer can throw after starting a list.
                        if (GL11.glGetInteger(GL11.GL_LIST_INDEX) != 0) GL11.glEndList();
                    }
                }
            } finally {
                if (scratch != null) scratch.deleteFramebuffer();
            }
        }
    }

    record TesrVertex(double x, double y, double z, double u, double v, Integer color) {}

    private final class TesrCapture implements TessellatorCallback {
        private final IResourceManager resources;
        private final JsonArray model;
        private final Map<String, Texture> usedTextures;
        private final List<TesrVertex> vertices = new ArrayList<>();
        private final FloatBuffer glValues = BufferUtils.createFloatBuffer(16);
        private final float[] matrix = new float[16];
        private int stride;
        private double u, v;
        private Integer color;

        TesrCapture(IResourceManager resources, JsonArray model, Map<String, Texture> usedTextures) {
            this.resources = resources;
            this.model = model;
            this.usedTextures = usedTextures;
        }

        @Override public boolean onStartDrawing(CallbackTessellator tess, int mode) {
            vertices.clear();
            stride = mode == GL11.GL_QUADS ? 4 : mode == GL11.GL_TRIANGLES ? 3 : 0;
            u = v = Double.NaN;
            color = null;
            return true;
        }

        @Override public void onTextureUV(CallbackTessellator tess, double u, double v) {
            this.u = u;
            this.v = v;
        }

        @Override public void onColor(CallbackTessellator tess, int r, int g, int b, int a) {
            color = nativeColor(r, g, b, a);
        }

        @Override public void onVertex(CallbackTessellator tess, double x, double y, double z) {
            if (stride != 0 && model.size() < MAX_QUADS && vertices.size() < MAX_QUADS * stride) {
                vertices.add(new TesrVertex(x + tess.getXOffset(), y + tess.getYOffset(), z + tess.getZOffset(),
                        u, v, color));
            }
        }

        @Override public boolean onDraw(CallbackTessellator tess) {
            try {
                if (stride != 0 && vertices.size() >= stride && model.size() < MAX_QUADS) {
                    glValues.clear();
                    GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, glValues);
                    glValues.get(matrix);
                    glValues.clear();
                    GL11.glGetFloat(GL11.GL_CURRENT_COLOR, glValues);
                    int glColor = nativeColor(colorByte(0), colorByte(1), colorByte(2), colorByte(3));
                    int textureId = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
                    int pass = GL11.glIsEnabled(GL11.GL_BLEND) ? 1 : 0;
                    if (textureId > 0) {
                        boolean inAtlas = textureId == atlasMap.getGlTextureId();
                        for (int i = 0; i + stride <= vertices.size() && model.size() < MAX_QUADS; i += stride) {
                            ModelQuad quad = tesrQuad(vertices.subList(i, i + stride), matrix, glColor);
                            if (quad == null) continue;
                            SpriteRegion sprite = inAtlas ? atlas.resolve(quad) : null;
                            if (inAtlas && sprite == null) continue;
                            JsonArray coordinates = quadCoordinates(quad, inAtlas ? sprite.uv() : FULL_TEXTURE_UV);
                            if (coordinates == null) continue;
                            Texture texture = inAtlas ? texture(sprite.sprite(), resources) : tesrTexture(textureId);
                            if (texture == null) continue;
                            usedTextures.putIfAbsent(texture.key(), texture);
                            model.add(encodeQuad(quad, texture.key(), pass, coordinates));
                        }
                    }
                }
                return false;
            } finally {
                // Returning false bypasses DirectTessellator.draw() and its reset.
                tess.reset();
            }
        }

        private int colorByte(int index) {
            return Math.round(Math.max(0, Math.min(1, glValues.get(index))) * 255);
        }
    }

    static double[] transformTesrVertex(float[] m, double x, double y, double z) {
        double w = m[3] * x + m[7] * y + m[11] * z + m[15];
        if (!Double.isFinite(w) || w == 0) w = Double.NaN;
        return new double[]{
                (m[0] * x + m[4] * y + m[8] * z + m[12]) / w,
                (m[1] * x + m[5] * y + m[9] * z + m[13]) / w,
                (m[2] * x + m[6] * y + m[10] * z + m[14]) / w
        };
    }

    static ModelQuad tesrQuad(List<TesrVertex> vertices, float[] matrix, int glColor) {
        if (vertices.size() != 3 && vertices.size() != 4) return null;
        ModelQuad quad = new ModelQuad();
        for (int i = 0; i < 4; i++) {
            TesrVertex vertex = vertices.get(Math.min(i, vertices.size() - 1));
            double[] pos = transformTesrVertex(matrix, vertex.x(), vertex.y(), vertex.z());
            // Allow overhanging models, but reject vertices more than four blocks past a cube face.
            for (double axis : pos) if (!Double.isFinite(axis) || axis < -4 || axis > 5) return null;
            if (!Double.isFinite(vertex.u()) || !Double.isFinite(vertex.v())) return null;
            quad.setX(i, (float) pos[0]);
            quad.setY(i, (float) pos[1]);
            quad.setZ(i, (float) pos[2]);
            quad.setTexU(i, (float) vertex.u());
            quad.setTexV(i, (float) vertex.v());
            quad.setColor(i, vertex.color() == null ? glColor : vertex.color());
        }
        return quad;
    }

    private static int nativeColor(int r, int g, int b, int a) {
        int rgba = r << 24 | g << 16 | b << 8 | a;
        return LITTLE_ENDIAN ? Integer.reverseBytes(rgba) : rgba;
    }

    private Texture tesrTexture(int textureId) {
        if (!tesrTextures.containsKey(textureId)) {
            Texture texture = null;
            try (TexturePixels pixels = readTexture(textureId, MAX_TESR_TEXTURE_SIDE)) {
                if (pixels != null) {
                    var image = sliceAtlas(pixels.rgba(), pixels.width(), pixels.height(), 0, 0,
                            pixels.width(), pixels.height());
                    texture = pngTexture(image);
                }
            } catch (IOException unavailable) {
                // Cache unavailable bindings along with textures that exceed the size cap.
            }
            tesrTextures.put(textureId, texture);
        }
        return tesrTextures.get(textureId);
    }

    private Texture texture(TextureAtlasSprite sprite, IResourceManager resources) {
        if (!textures.containsKey(sprite)) {
            var animation = SpriteAnimationExtractor.extract(sprite, 0xFFFFFF, 0);
            Texture texture = animation == null ? null : animatedTexture(animation);
            if (texture == null) {
                try {
                    texture = pngTexture(firstFrame(sprite, resources, sprite == atlas.missing, this::readAtlasFrame));
                } catch (IOException unavailable) {
                    // Cache unavailable sprites too; many blocks can use the same texture.
                }
            }
            textures.put(sprite, texture);
        }
        return textures.get(sprite);
    }

    private static Texture pngTexture(BufferedImage image) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", bytes)) return null;
        byte[] png = bytes.toByteArray();
        return new Texture(EntityKey.blockTextureKey(png), png);
    }

    private static Texture animatedTexture(SpriteAnimationExtractor.ExtractedAnimation animation) {
        String key = animatedTextureKey(animation);
        var pngs = animation.uniqueFramesPng();
        List<ExtraFrame> extra = new ArrayList<>(pngs.size() - 1);
        for (int i = 1; i < pngs.size(); i++) extra.add(new ExtraFrame(animation.frameKey(key, i), pngs.get(i)));
        return new Texture(key, pngs.get(0), extra, animation.sequenceKeys(key), animation.frameTimesMs());
    }

    static String animatedTextureKey(SpriteAnimationExtractor.ExtractedAnimation animation) {
        var digest = SpriteAnimationExtractor.sha256();
        var number = ByteBuffer.allocate(Integer.BYTES);
        digest.update(number.putInt(0, animation.uniqueFramesPng().size()).array());
        for (byte[] frame : animation.uniqueFramesPng()) {
            digest.update(number.putInt(0, frame.length).array());
            digest.update(frame);
        }
        digest.update(number.putInt(0, animation.sequenceToUniqueIndex().length).array());
        for (int i = 0; i < animation.sequenceToUniqueIndex().length; i++) {
            digest.update(number.putInt(0, animation.sequenceToUniqueIndex()[i]).array());
            digest.update(number.putInt(0, animation.frameTimesMs()[i]).array());
        }
        return EntityKey.blockTextureKey(digest.digest());
    }

    static BufferedImage firstFrame(TextureAtlasSprite sprite, IResourceManager resources, boolean missing,
                                    AtlasFrame atlasFrame) throws IOException {
        int width = sprite.getIconWidth(), height = sprite.getIconHeight();
        if (width > 0 && height > 0 && sprite.getFrameCount() > 0) {
            int[][] frame = sprite.getFrameTextureData(0);
            if (frame != null && frame.length > 0 && frame[0] != null && frame[0].length == (long) width * height)
                return image(width, height, frame[0]);
        }
        // Static and generated sprites can lose their CPU copies after stitching.
        if (atlasFrame != null) {
            BufferedImage stitched = atlasFrame.read(sprite);
            if (stitched != null) return stitched;
        }
        if (missing) return image(16, 16, TextureUtil.missingTextureData);
        ResourceLocation name = new ResourceLocation(sprite.getIconName());
        String path = name.getResourcePath();
        if (!path.contains("mcpatcher/") && !path.contains("textures/")) path = "textures/blocks/" + path;
        if (!path.endsWith(".png")) path += ".png";
        ResourceLocation png = new ResourceLocation(name.getResourceDomain(), path);
        try (InputStream input = resources.getResource(png).getInputStream()) {
            BufferedImage source = ImageIO.read(input);
            if (source == null) throw new IOException("Invalid block texture: " + png);
            int side = Math.min(source.getWidth(), source.getHeight());
            return image(side, side, source.getRGB(0, 0, side, side, null, 0, side));
        }
    }

    // Cancellation can close the capturer on the worker while a client tick is still running.
    private synchronized BufferedImage readAtlasFrame(TextureAtlasSprite sprite) throws IOException {
        if (closed) throw new IOException("Block model capturer is closed");
        if (!atlasReadAttempted) {
            atlasReadAttempted = true;
            atlasPixels = readTexture(atlasMap.getGlTextureId(), Integer.MAX_VALUE);
        }
        return atlasPixels == null ? null : sliceAtlas(atlasPixels.rgba(), atlasPixels.width(), atlasPixels.height(),
                sprite.getOriginX(), sprite.getOriginY(), sprite.getIconWidth(), sprite.getIconHeight());
    }

    @Override
    public synchronized void close() {
        closed = true;
        TexturePixels pixels = atlasPixels;
        atlasPixels = null;
        if (pixels != null) pixels.close();
    }

    private static TexturePixels readTexture(int textureId, int maxSide) {
        TexturePixels pixels = null;
        boolean success = false;
        try {
            var caps = GLContext.getCapabilities();
            int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            int boundTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            int[] pack = new int[PACK_SETTINGS.length];
            for (int i = 0; i < pack.length; i++) pack[i] = GL11.glGetInteger(PACK_SETTINGS[i]);
            boolean usePbo = caps.OpenGL21 || caps.GL_ARB_pixel_buffer_object;
            int pbo = usePbo ? GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING) : 0;
            try {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
                int width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
                int height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
                long texels = (long) width * height;
                if (width <= 0 || height <= 0 || width > maxSide || height > maxSide
                        || texels > Integer.MAX_VALUE / 4) return null;
                BufferRelease release = BufferRelease.forDirectBuffer();
                pixels = new TexturePixels(ByteBuffer.allocateDirect((int) texels * 4), width, height, release);
                if (pbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
                for (int i = 0; i < pack.length; i++) GL11.glPixelStorei(PACK_SETTINGS[i], i == 0 ? 1 : 0);
                GL11.glGetError(); // Ignore a previously reported error when checking this read.
                GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels.rgba());
                if (GL11.glGetError() != GL11.GL_NO_ERROR) return null;
            } finally {
                if (pbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbo);
                for (int i = 0; i < pack.length; i++) GL11.glPixelStorei(PACK_SETTINGS[i], pack[i]);
                OpenGlHelper.setActiveTexture(activeTexture);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, boundTexture);
            }
            success = true;
            return pixels;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        } finally {
            if (!success && pixels != null) pixels.close();
        }
    }

    static BufferedImage sliceAtlas(ByteBuffer rgba, int atlasWidth, int atlasHeight,
                                    int originX, int originY, int width, int height) throws IOException {
        if (atlasWidth <= 0 || atlasHeight <= 0 || (long) atlasWidth * atlasHeight > rgba.limit() / 4
                || originX < 0 || originY < 0 || width <= 0 || height <= 0
                || originX > atlasWidth - width || originY > atlasHeight - height)
            throw new IOException("Invalid block atlas sprite bounds");

        int[] argb = new int[width * height];
        // Texture rows come back in upload order, the same order used by sprite origins.
        for (int y = 0; y < height; y++) {
            int offset = ((originY + y) * atlasWidth + originX) * 4;
            for (int x = 0; x < width; x++, offset += 4) {
                argb[y * width + x] = (rgba.get(offset + 3) & 255) << 24 | (rgba.get(offset) & 255) << 16
                        | (rgba.get(offset + 1) & 255) << 8 | (rgba.get(offset + 2) & 255);
            }
        }
        return image(width, height, argb);
    }

    private record TexturePixels(ByteBuffer rgba, int width, int height, BufferRelease release)
            implements AutoCloseable {
        @Override public void close() {
            try {
                release.free(rgba);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Could not free the block texture snapshot", failure);
            }
        }
    }

    @FunctionalInterface
    private interface BufferRelease {
        void free(ByteBuffer buffer) throws ReflectiveOperationException;

        // LWJGL 2 has no explicit buffer free API; resolve the JDK cleaner before allocating.
        static BufferRelease forDirectBuffer() throws ReflectiveOperationException {
            Class<?> unsafe = Class.forName("sun.misc.Unsafe");
            try {
                var invokeCleaner = unsafe.getMethod("invokeCleaner", ByteBuffer.class);
                Field field = unsafe.getDeclaredField("theUnsafe");
                field.setAccessible(true);
                Object instance = field.get(null);
                return buffer -> invokeCleaner.invoke(instance, buffer);
            } catch (NoSuchMethodException java8) {
                var getCleaner = Class.forName("sun.nio.ch.DirectBuffer").getMethod("cleaner");
                var clean = getCleaner.getReturnType().getMethod("clean");
                return buffer -> clean.invoke(getCleaner.invoke(buffer));
            }
        }
    }

    private static BufferedImage image(int width, int height, int[] argb) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, width, height, argb, 0, width);
        return image;
    }

    static JsonArray quadCoordinates(ModelQuadView quad, UvBounds uv) {
        if (!uv.valid()) return null;
        double[] values = new double[20];
        for (int i = 0; i < 4; i++) {
            int j = 5 * i;
            values[j] = quad.getX(i);
            values[j + 1] = quad.getY(i);
            values[j + 2] = quad.getZ(i);
            values[j + 3] = uv.localU(quad.getTexU(i));
            values[j + 4] = uv.localV(quad.getTexV(i));
        }
        for (int i = 0; i < values.length; i++) {
            if (!Double.isFinite(values[i])) return null;
            values[i] = Math.round(values[i] * 100_000) / 100_000.0;
        }
        if (!hasArea(values, 5, 10) && !hasArea(values, 10, 15)) return null;
        JsonArray coordinates = new JsonArray();
        for (double value : values) coordinates.add(new JsonPrimitive(value));
        return coordinates;
    }

    private static boolean hasArea(double[] q, int b, int c) {
        double bx = q[b] - q[0], by = q[b + 1] - q[1], bz = q[b + 2] - q[2];
        double cx = q[c] - q[0], cy = q[c + 1] - q[1], cz = q[c + 2] - q[2];
        // The tolerance also absorbs roundoff in the cross product of collinear vertices.
        return Math.abs(by * cz - bz * cy) > 1e-12 || Math.abs(bz * cx - bx * cz) > 1e-12
                || Math.abs(bx * cy - by * cx) > 1e-12;
    }

    static JsonObject encodeQuad(ModelQuadView quad, String texture, int pass, JsonArray coordinates) {
        JsonObject result = object("t", texture, "p", pass, "q", coordinates);
        int color = quad.getColor(0);
        if (color == quad.getColor(1) && color == quad.getColor(2) && color == quad.getColor(3)) {
            if (color != -1) result.addProperty("c", rgba(color, LITTLE_ENDIAN));
        } else {
            JsonArray colors = new JsonArray();
            for (int i = 0; i < 4; i++) colors.add(new JsonPrimitive(rgba(quad.getColor(i), LITTLE_ENDIAN)));
            result.add("vc", colors);
        }
        return result;
    }

    static long rgba(int nativeColor, boolean littleEndian) {
        return Integer.toUnsignedLong(littleEndian ? Integer.reverseBytes(nativeColor) : nativeColor);
    }

    record UvBounds(float minU, float maxU, float minV, float maxV) {
        private static final float EPSILON = 0.000002f;

        boolean valid() {
            return minU >= 0 && maxU <= 1 && maxU > minU && minV >= 0 && maxV <= 1 && maxV > minV;
        }

        boolean contains(float u, float v) {
            return u >= minU - EPSILON && u <= maxU + EPSILON && v >= minV - EPSILON && v <= maxV + EPSILON;
        }

        double localU(float u) { return normalize(u, minU, maxU); }
        double localV(float v) { return normalize(v, minV, maxV); }

        private static double normalize(float value, float min, float max) {
            return Float.isFinite(value) ? Math.max(0, Math.min(1, ((double) value - min) / ((double) max - min)))
                    : Double.NaN;
        }
    }

    record SpriteRegion(TextureAtlasSprite sprite, UvBounds uv) {
        SpriteRegion(TextureAtlasSprite sprite) {
            this(sprite, new UvBounds(sprite.getMinU(), sprite.getMaxU(), sprite.getMinV(), sprite.getMaxV()));
        }
    }

    static final class SpriteIndex {
        private static final int SIZE = 128;
        private final List<List<SpriteRegion>> bins = new ArrayList<>(Collections.nCopies(SIZE * SIZE, null));
        private final TextureAtlasSprite missing;

        SpriteIndex(TextureAtlasSprite missing, Collection<?> uploaded) {
            this.missing = missing;
            uploaded.stream().filter(TextureAtlasSprite.class::isInstance).map(TextureAtlasSprite.class::cast)
                    .filter(sprite -> sprite != missing).sorted(Comparator.comparing(TextureAtlasSprite::getIconName))
                    .forEach(this::add);
            add(missing);
        }

        static SpriteIndex fromAtlas(TextureMap atlas) throws IllegalAccessException {
            Field field = ReflectionHelper.findField(TextureMap.class, "mapUploadedSprites", "field_94252_e");
            Map<?, ?> uploaded = (Map<?, ?>) field.get(atlas);
            return new SpriteIndex(atlas.getAtlasSprite("missingno"), uploaded.values());
        }

        private void add(TextureAtlasSprite sprite) {
            SpriteRegion region = new SpriteRegion(sprite);
            UvBounds uv = region.uv();
            if (!uv.valid()) return;
            int minU = bin(uv.minU() - UvBounds.EPSILON), maxU = bin(uv.maxU() + UvBounds.EPSILON);
            int minV = bin(uv.minV() - UvBounds.EPSILON), maxV = bin(uv.maxV() + UvBounds.EPSILON);
            for (int v = minV; v <= maxV; v++) {
                for (int u = minU; u <= maxU; u++) {
                    int bucket = v * SIZE + u;
                    List<SpriteRegion> entries = bins.get(bucket);
                    if (entries == null) {
                        entries = new ArrayList<>();
                        bins.set(bucket, entries);
                    }
                    entries.add(region);
                }
            }
        }

        SpriteRegion resolve(ModelQuadView quad) {
            if (quad.celeritas$getSprite() instanceof TextureAtlasSprite sprite) {
                SpriteRegion region = new SpriteRegion(sprite);
                if (region.uv().valid()) return region;
            }
            float minU = Float.POSITIVE_INFINITY, minV = minU, maxU = Float.NEGATIVE_INFINITY, maxV = maxU;
            for (int i = 0; i < 4; i++) {
                float u = quad.getTexU(i), v = quad.getTexV(i);
                if (!Float.isFinite(u) || !Float.isFinite(v)) return null;
                minU = Math.min(minU, u); maxU = Math.max(maxU, u);
                minV = Math.min(minV, v); maxV = Math.max(maxV, v);
            }
            float u = (minU + maxU) * 0.5f, v = (minV + maxV) * 0.5f;
            List<SpriteRegion> candidates = bins.get(bin(v) * SIZE + bin(u));
            if (candidates == null) return null;
            SpriteRegion centerMatch = null;
            for (SpriteRegion candidate : candidates) {
                UvBounds uv = candidate.uv();
                if (uv.contains(u, v)) {
                    if (uv.contains(minU, minV) && uv.contains(maxU, maxV)) return candidate;
                    if (centerMatch == null) centerMatch = candidate;
                }
            }
            return centerMatch;
        }

        private static int bin(float uv) {
            return Math.max(0, Math.min(SIZE - 1, (int) (uv * SIZE)));
        }
    }
}
