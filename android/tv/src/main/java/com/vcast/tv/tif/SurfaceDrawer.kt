package com.vcast.tv.tif

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Draws one still frame (a Bitmap, letterboxed) onto a Surface with EGL, then fully disconnects
 * from it, so a MediaCodec / ExoPlayer can use the same Surface afterwards (a Surface locked
 * with lockCanvas stays connected as a CPU producer and could not be handed over).
 */
object SurfaceDrawer {
    private const val TAG = "VcastTif"

    private const val VERTEX = """
        attribute vec2 aPos;
        attribute vec2 aTex;
        varying vec2 vTex;
        void main() { gl_Position = vec4(aPos, 0.0, 1.0); vTex = aTex; }
    """
    private const val FRAGMENT = """
        precision mediump float;
        varying vec2 vTex;
        uniform sampler2D uTex;
        void main() { gl_FragColor = texture2D(uTex, vTex); }
    """

    /** Returns false if EGL is unavailable or the surface was rejected. */
    fun draw(surface: Surface, bitmap: Bitmap): Boolean {
        if (!surface.isValid) return false
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return false
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return false
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_NONE,
        )
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) || count[0] == 0) return false
        val config = configs[0]
        val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        if (context == EGL14.EGL_NO_CONTEXT) return false
        val eglSurface = try {
            EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        } catch (e: Exception) {
            EGL14.EGL_NO_SURFACE
        }
        if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroyContext(display, context)
            return false
        }
        var ok = false
        try {
            if (EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) {
                val size = IntArray(2)
                EGL14.eglQuerySurface(display, eglSurface, EGL14.EGL_WIDTH, size, 0)
                EGL14.eglQuerySurface(display, eglSurface, EGL14.EGL_HEIGHT, size, 1)
                render(bitmap, size[0], size[1])
                ok = EGL14.eglSwapBuffers(display, eglSurface)
            }
        } catch (e: Exception) {
            Log.w(TAG, "idle frame failed", e)
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, eglSurface) // disconnects from the Surface
            EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
        }
        return ok
    }

    private fun render(bitmap: Bitmap, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val program = GLES20.glCreateProgram()
        val vs = shader(GLES20.GL_VERTEX_SHADER, VERTEX)
        val fs = shader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT)
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        GLES20.glUseProgram(program)

        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)

        // Letterbox the bitmap into the surface.
        val sa = width.toFloat() / height.coerceAtLeast(1)
        val ba = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)
        val sx = if (ba > sa) 1f else ba / sa
        val sy = if (ba > sa) sa / ba else 1f
        val quad = floatArrayOf(
            -sx, -sy, 0f, 1f,
            sx, -sy, 1f, 1f,
            -sx, sy, 0f, 0f,
            sx, sy, 1f, 0f,
        )
        val buf = ByteBuffer.allocateDirect(quad.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(quad)
        val pos = GLES20.glGetAttribLocation(program, "aPos")
        val uv = GLES20.glGetAttribLocation(program, "aTex")
        buf.position(0)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, buf)
        GLES20.glEnableVertexAttribArray(pos)
        buf.position(2)
        GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, buf)
        GLES20.glEnableVertexAttribArray(uv)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTex"), 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDeleteTextures(1, tex, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        GLES20.glDeleteProgram(program)
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        return s
    }
}
