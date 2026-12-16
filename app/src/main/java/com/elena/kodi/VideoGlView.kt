package com.elena.kodi

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Paparan video melalui OpenGL. Boleh lukis satu gambar (biasa) atau dua gambar (VR),
 * dengan sokongan video 3D SBS / TAB.
 */
class VideoGlView(ctx: Context) : GLSurfaceView(ctx) {
    var surfaceListener: ((Surface) -> Unit)? = null

    /** The texture the video is drawn into (VLC needs it directly and needs its buffer size set). */
    @Volatile var surfaceTexture: SurfaceTexture? = null
        private set

    fun setBufferSize(w: Int, h: Int) {
        try {
            if (w > 0 && h > 0) surfaceTexture?.setDefaultBufferSize(w, h)
        } catch (e: Exception) {
        }
    }

    @Volatile private var vrOn = false
    @Volatile private var input = 0
    @Volatile private var ratio = 0f
    @Volatile private var zoom = 1f
    @Volatile private var off = intArrayOf(0, 0, 0, 0)
    @Volatile private var eyeFrame = floatArrayOf(0f, 0f, 1f, 1f)
    @Volatile private var fillMode = 0
    @Volatile private var vw = 0
    @Volatile private var vh = 0
    @Volatile private var par = 1f

    private val main = Handler(Looper.getMainLooper())
    private val renderer = R()

    init {
        setEGLContextClientVersion(2)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun configure(vr: Boolean, input: Int, ratio: Float, zoom: Float, off: IntArray, frame: FloatArray, fill: Int) {
        this.eyeFrame = frame.copyOf()
        this.vrOn = vr
        this.input = input
        this.ratio = if (vr) ratio else 0f
        this.zoom = zoom
        this.off = off
        this.fillMode = fill
        requestRender()
    }

    fun setVideoSize(w: Int, h: Int, pixelRatio: Float) {
        vw = w
        vh = h
        par = if (pixelRatio > 0f) pixelRatio else 1f
        requestRender()
    }

    private inner class R : Renderer, SurfaceTexture.OnFrameAvailableListener {
        private var prog = 0
        private var texId = 0
        private var st: SurfaceTexture? = null
        private val frame = AtomicBoolean(false)
        private val mtx = FloatArray(16)
        private var sw = 1
        private var sh = 1
        private var aPos = 0
        private var aTex = 0
        private var uMat = 0
        private var uOff = 0
        private var uScale = 0
        private val verts: FloatBuffer = fb(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        private val tex: FloatBuffer = fb(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))

        init {
            android.opengl.Matrix.setIdentityM(mtx, 0)
        }

        private fun fb(a: FloatArray): FloatBuffer {
            val b = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            b.put(a)
            b.position(0)
            return b
        }

        private fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            return s
        }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            val vs = shader(
                GLES20.GL_VERTEX_SHADER,
                "attribute vec4 aPos; attribute vec2 aTex; uniform mat4 uMat; uniform vec2 uOff; uniform vec2 uScale;" +
                    "varying vec2 vTex; void main(){ gl_Position = aPos; vec2 t = aTex * uScale + uOff;" +
                    "vTex = (uMat * vec4(t, 0.0, 1.0)).xy; }"
            )
            val fs = shader(
                GLES20.GL_FRAGMENT_SHADER,
                "#extension GL_OES_EGL_image_external : require\n" +
                    "precision mediump float; varying vec2 vTex; uniform samplerExternalOES uTex;" +
                    "void main(){ gl_FragColor = texture2D(uTex, vTex); }"
            )
            prog = GLES20.glCreateProgram()
            GLES20.glAttachShader(prog, vs)
            GLES20.glAttachShader(prog, fs)
            GLES20.glLinkProgram(prog)
            aPos = GLES20.glGetAttribLocation(prog, "aPos")
            aTex = GLES20.glGetAttribLocation(prog, "aTex")
            uMat = GLES20.glGetUniformLocation(prog, "uMat")
            uOff = GLES20.glGetUniformLocation(prog, "uOff")
            uScale = GLES20.glGetUniformLocation(prog, "uScale")

            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            texId = t[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            try {
                st?.release()
            } catch (e: Exception) {
            }
            val s = SurfaceTexture(texId)
            s.setOnFrameAvailableListener(this)
            st = s
            surfaceTexture = s
            android.opengl.Matrix.setIdentityM(mtx, 0)
            val surface = Surface(s)
            main.post { surfaceListener?.invoke(surface) }
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            sw = width
            sh = height
        }

        override fun onFrameAvailable(s: SurfaceTexture?) {
            frame.set(true)
            requestRender()
        }

        override fun onDrawFrame(gl: GL10?) {
            val s = st ?: return
            if (frame.getAndSet(false)) {
                try {
                    s.updateTexImage()
                    s.getTransformMatrix(mtx)
                } catch (e: Exception) {
                }
            }
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            GLES20.glViewport(0, 0, sw, sh)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            val w = vw
            val h = vh
            if (w <= 0 || h <= 0) return

            GLES20.glUseProgram(prog)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glUniformMatrix4fv(uMat, 1, false, mtx, 0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, verts)
            GLES20.glEnableVertexAttribArray(aTex)
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, tex)
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST)

            if (vrOn) {
                val half = sw / 2
                drawEye(0, 0, 0, half, sh, w, h)
                drawEye(1, half, 0, sw - half, sh, w, h)
            } else {
                drawEye(0, 0, 0, sw, sh, w, h)
            }
            GLES20.glDisableVertexAttribArray(aPos)
            GLES20.glDisableVertexAttribArray(aTex)
        }

        private fun drawEye(eye: Int, rx0: Int, ry0: Int, rw0: Int, rh0: Int, w: Int, h: Int) {
            val fr = eyeFrame
            val rw = (rw0 * (fr[2] - fr[0])).toInt().coerceAtLeast(1)
            val rh = (rh0 * (fr[3] - fr[1])).toInt().coerceAtLeast(1)
            val rx = rx0 + (rw0 * fr[0]).toInt()
            val ry = ry0 + (rh0 * (1f - fr[3])).toInt()
            var uo = 0f
            var vo = 0f
            var us = 1f
            var vs = 1f
            var ca = w * par / h
            when (input) {
                1 -> {
                    us = 0.5f
                    uo = if (eye == 0) 0f else 0.5f
                    ca = (w / 2f) * par / h
                }
                2 -> {
                    vs = 0.5f
                    vo = if (eye == 0) 0.5f else 0f
                    ca = w * par / (h / 2f)
                }
            }
            val r = ratio
            val stretch = (r < 0f) || fillMode == 2
            val aspect = if (r > 0f) r else ca
            var dw: Float
            var dh: Float
            val rwf = rw.toFloat()
            val rhf = rh.toFloat()
            if (stretch) {
                dw = rwf
                dh = rhf
            } else if (fillMode == 1) {
                if (rwf / rhf > aspect) {
                    dw = rwf
                    dh = dw / aspect
                } else {
                    dh = rhf
                    dw = dh * aspect
                }
            } else {
                if (rwf / rhf > aspect) {
                    dh = rhf
                    dw = dh * aspect
                } else {
                    dw = rwf
                    dh = dw / aspect
                }
            }
            dw *= zoom
            dh *= zoom
            val o = off
            val x = rx + (rwf - dw) / 2f + o[eye * 2]
            val y = ry + (rhf - dh) / 2f - o[eye * 2 + 1]
            val sx = maxOf(rx0, rx + o[eye * 2])
            val sy = maxOf(ry0, ry - o[eye * 2 + 1])
            val sx2 = minOf(rx0 + rw0, rx + rw + o[eye * 2])
            val sy2 = minOf(ry0 + rh0, ry + rh - o[eye * 2 + 1])
            GLES20.glScissor(sx, sy, (sx2 - sx).coerceAtLeast(0), (sy2 - sy).coerceAtLeast(0))
            GLES20.glViewport(x.toInt(), y.toInt(), dw.toInt().coerceAtLeast(1), dh.toInt().coerceAtLeast(1))
            GLES20.glUniform2f(uOff, uo, vo)
            GLES20.glUniform2f(uScale, us, vs)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
    }
}
