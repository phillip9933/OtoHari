package app.otohari.listening;

import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.view.Surface;

import static android.opengl.EGL14.*;
import static android.opengl.GLES30.*;

/** Owns a single GLES context. All calls, including teardown, run on the scene thread. */
final class VisualSceneRenderer implements AutoCloseable {
    private static final int EGL_OPENGL_ES3_BIT_KHR = 0x0040;
    private static final String VERTEX = "#version 300 es\n" +
            "void main(){ vec2 v=vec2((gl_VertexID<<1)&2,gl_VertexID&2);" +
            "gl_Position=vec4(v*2.0-1.0,0.0,1.0); }";
    private EGLDisplay display = EGL_NO_DISPLAY;
    private EGLContext context = EGL_NO_CONTEXT;
    private EGLSurface surface = EGL_NO_SURFACE;
    private final int[] textures = new int[2];
    private final int[] targets = new int[2];
    private int uniforms;
    private int width, height, front;
    private int maxSide = 768;
    private int slowFrames;
    private long lastFrame;

    void open(Surface window, int index, String source) {
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        check(display != EGL_NO_DISPLAY && eglInitialize(display, null, 0, null, 0));
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        int[] attributes = { EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
                EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE };
        check(eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0);
        context = eglCreateContext(display, configs[0], EGL_NO_CONTEXT,
                new int[] { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE }, 0);
        check(context != EGL_NO_CONTEXT);
        surface = eglCreateWindowSurface(display, configs[0], window, new int[] { EGL_NONE }, 0);
        check(surface != EGL_NO_SURFACE && eglMakeCurrent(display, surface, surface, context));

        int program = glCreateProgram();
        attach(program, GL_VERTEX_SHADER, VERTEX);
        attach(program, GL_FRAGMENT_SHADER, "#version 300 es\n#define SCENE " + index + "\n" + source);
        glLinkProgram(program);
        glGetProgramiv(program, GL_LINK_STATUS, count, 0);
        check(count[0] == GL_TRUE);
        glUseProgram(program);
        glUniform1i(glGetUniformLocation(program, "previousFrame"), 0);
        uniforms = glGetUniformLocation(program, "u[0]");
        check(uniforms >= 0);
        glGenTextures(2, textures, 0);
        glGenFramebuffers(2, targets, 0);
    }

    private static void check(boolean ok) {
        if (!ok) throw new IllegalStateException("Scene renderer unavailable");
    }

    private static void attach(int program, int type, String source) {
        int shader = glCreateShader(type);
        glShaderSource(shader, source);
        glCompileShader(shader);
        int[] status = new int[1];
        glGetShaderiv(shader, GL_COMPILE_STATUS, status, 0);
        check(status[0] == GL_TRUE);
        glAttachShader(program, shader);
        glDeleteShader(shader);
    }

    private void resize(int w, int h) {
        width = w;
        height = h;
        front = 0;
        lastFrame = 0;
        for (int i = 0; i < 2; ++i) {
            glBindTexture(GL_TEXTURE_2D, textures[i]);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null);
            glBindFramebuffer(GL_FRAMEBUFFER, targets[i]);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, textures[i], 0);
            check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE);
            glClearColor(0, 0, 0, 1);
            glClear(GL_COLOR_BUFFER_BIT);
        }
    }

    void draw(int viewWidth, int viewHeight, float[] u) {
        long start = System.nanoTime();
        float scale = Math.min(1f, (float) maxSide / Math.max(viewWidth, viewHeight));
        int w = Math.max(1, Math.round(viewWidth * scale));
        int h = Math.max(1, Math.round(viewHeight * scale));
        if (w != width || h != height) resize(w, h);

        // u matches the ten vec4 registers in visuals/scenes.glsl. Feedback always
        // reads the last completed image, never the texture we are drawing into.
        u[0] = w;
        u[1] = h;
        u[3] = lastFrame == 0 ? 1f / 60f : Math.min(.08f, (start - lastFrame) * 1e-9f);
        u[11] = lastFrame != 0 && u[23] == 0 ? 1 : 0;
        glViewport(0, 0, w, h);
        glUniform4fv(uniforms, 10, u, 0);
        glBindTexture(GL_TEXTURE_2D, textures[front]);
        front ^= 1;
        glBindFramebuffer(GL_FRAMEBUFFER, targets[front]);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0);
        glBlitFramebuffer(0, 0, w, h, 0, 0, viewWidth, viewHeight, GL_COLOR_BUFFER_BIT, GL_LINEAR);
        check(glGetError() == GL_NO_ERROR && eglSwapBuffers(display, surface));
        lastFrame = u[23] == 0 ? start : 0;

        // Back off once a device consistently misses 30 fps. Don't oscillate
        // between sizes or reset the feedback textures for isolated event spikes.
        if (System.nanoTime() - start > 34_000_000L) {
            if (++slowFrames >= 16 && maxSide > 384) {
                maxSide = Math.max(384, maxSide * 3 / 4);
                slowFrames = 0;
            }
        } else slowFrames = Math.max(0, slowFrames - 1);
    }

    @Override public void close() {
        if (display != EGL_NO_DISPLAY) {
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface);
            // No sharing. Releasing this context also frees programs, framebuffer
            // objects and textures when setup failed part way through.
            if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
            eglTerminate(display);
            display = EGL_NO_DISPLAY;
            eglReleaseThread();
        }
    }
}
