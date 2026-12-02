package com.neonei.exporter.capture;

import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.entity.RenderItem;
import org.lwjgl.opengl.ARBShaderObjects;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

/** Keeps the client's frame and fixed-function render state intact across mod renderers. */
final class GlStateGuard implements AutoCloseable {
    private final ContextCapabilities caps = GLContext.getCapabilities();
    private final boolean split = caps.OpenGL30 || caps.GL_ARB_framebuffer_object;
    private final int drawFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
    private final int readFramebuffer = split ? GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING) : drawFramebuffer;
    private final int renderbuffer = GL11.glGetInteger(GL30.GL_RENDERBUFFER_BINDING);
    private final int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
    private final int matrixMode = GL11.glGetInteger(GL11.GL_MATRIX_MODE);
    private final int program = caps.OpenGL20 ? GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM)
            : caps.GL_ARB_shader_objects ? ARBShaderObjects.glGetHandleARB(ARBShaderObjects.GL_PROGRAM_OBJECT_ARB) : 0;
    private final RenderItem renderer;
    private final float zLevel;
    private final boolean renderWithColor;

    private int projection = -1;
    private int modelview = -1;
    private int texture = -1;
    private int lightmap = -1;

    GlStateGuard(RenderItem renderer) {
        this.renderer = renderer;
        zLevel = renderer == null ? 0 : renderer.zLevel;
        renderWithColor = renderer != null && renderer.renderWithColor;
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT | GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
    }

    void gui() {
        useProgram(0);
        OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit);
        lightmap = identity(GL11.GL_TEXTURE, GL11.GL_TEXTURE_STACK_DEPTH);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
        texture = identity(GL11.GL_TEXTURE, GL11.GL_TEXTURE_STACK_DEPTH);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
        projection = identity(GL11.GL_PROJECTION, GL11.GL_PROJECTION_STACK_DEPTH);
        GL11.glOrtho(0, 16, 16, 0, -1000, 1000);
        modelview = identity(GL11.GL_MODELVIEW, GL11.GL_MODELVIEW_STACK_DEPTH);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_STENCIL_TEST);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1F);
        GL11.glEnable(GL11.GL_BLEND);
        OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE,
                GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glCullFace(GL11.GL_BACK);
        GL11.glFrontFace(GL11.GL_CCW);
        GL11.glColor4f(1, 1, 1, 1);
    }

    @Override
    public void close() {
        // Restore the exact render targets before anything affecting the caller's viewport or buffers.
        if (split) {
            OpenGlHelper.func_153171_g(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
            OpenGlHelper.func_153171_g(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
        } else {
            OpenGlHelper.func_153171_g(OpenGlHelper.field_153198_e, drawFramebuffer);
        }
        OpenGlHelper.func_153176_h(OpenGlHelper.field_153199_f, renderbuffer);
        try {
            restore(GL11.GL_MODELVIEW, GL11.GL_MODELVIEW_STACK_DEPTH, modelview);
            restore(GL11.GL_PROJECTION, GL11.GL_PROJECTION_STACK_DEPTH, projection);
            if (texture >= 0) {
                OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
                restore(GL11.GL_TEXTURE, GL11.GL_TEXTURE_STACK_DEPTH, texture);
            }
            if (lightmap >= 0) {
                OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit);
                restore(GL11.GL_TEXTURE, GL11.GL_TEXTURE_STACK_DEPTH, lightmap);
            }
        } finally {
            if (renderer != null) {
                renderer.zLevel = zLevel;
                renderer.renderWithColor = renderWithColor;
            }
            GL11.glPopClientAttrib();
            GL11.glPopAttrib();
            OpenGlHelper.setActiveTexture(activeTexture);
            GL11.glMatrixMode(matrixMode);
            useProgram(program);
        }
    }

    private static int identity(int mode, int depthQuery) {
        GL11.glMatrixMode(mode);
        int depth = GL11.glGetInteger(depthQuery);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        return depth;
    }

    private static void restore(int mode, int depthQuery, int depth) {
        if (depth < 0) return;
        GL11.glMatrixMode(mode);
        // A mod's renderer may have thrown after pushing additional matrices.
        int current = GL11.glGetInteger(depthQuery);
        if (current == 0 && depth == 0) GL11.glPopMatrix(); // Compatibility layers may not expose the depth.
        while (current-- > depth) GL11.glPopMatrix();
    }

    private void useProgram(int id) {
        if (caps.OpenGL20) GL20.glUseProgram(id);
        else if (caps.GL_ARB_shader_objects) ARBShaderObjects.glUseProgramObjectARB(id);
    }
}
