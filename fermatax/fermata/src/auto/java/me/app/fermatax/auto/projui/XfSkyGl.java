package me.app.fermatax.auto.projui;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.TextureView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import me.aap.fermata.R;
import me.aap.fermata.xf.XfLog;

/**
 * The dashboard's sky, drawn on the GPU by its own thread (the picture is res/raw/xf_sky.glsl, its numbers
 * {@link XfSkyFrame}). See-through until its first picture is there, then it fades in over whatever lies
 * below; the view's alpha belongs to it. A phone that is too slow gets fewer pixels, then a still sky; a warm
 * one fewer pictures, a hot one a still sky; a phone that cannot draw it never breaks anything: the view
 * stays see-through.
 */
final class XfSkyGl extends TextureView implements TextureView.SurfaceTextureListener {
	private static final String TAG = "XfSkyGl";
	/** The shortest time between two pictures (ms) that move by themselves, and that were asked for. */
	private static final long LIVE_MS = 45, SHOW_MS = 16;
	/** The same on a warm phone, which one that plays, sends and charges in a car nearly always is. */
	private static final long WARM_MS = 90;
	/** A new size must stand this long before the buffers follow it (the split opens over some 300 ms). */
	private static final long SETTLE_MS = 120;
	private static final long HEAT_MS = 10_000;
	/** The buffer's size against the view's. */
	private static final float[] STEPS = {1f, .75f, .5f};
	/** ms a picture: over SLOW the next step, over STILL (at the last one) no moving, under FAST back up. */
	private static final float SLOW_MS = 10, STILL_MS = 45, FAST_MS = 8;
	/** How many pictures are timed in a row, and after how many again; how often the size may go back up. */
	private static final int TIMED = 5, AGAIN = 100, UPS = 2;
	/** In the order {@link Painter#draw} sets them. */
	private static final String[] UNIFORMS = {"T0", "K", "P", "TM", "PX", "WW", "HEAD", "PHASE", "LIVE", "LEFT",
			"LAT", "BH", "OFF", "DR", "SC", "SOL", "STX", "SUN", "MOON", "GL", "LB"};

	private final Handler main = new Handler(Looper.getMainLooper());
	/** Guards what the threads share: the fields down to {@link #drift}, and the painter's sizes. */
	private final Object lock = new Object();
	private final XfSkyFrame next = new XfSkyFrame();
	private float scale = 1, off;
	private boolean shown, live, visible = true;
	/** How long the sky has moved (ms): its clock, which stands while the sky does. */
	private long lived;
	/** How far the clouds have come, and by which moment of that clock. */
	private double drift = .08;
	private long driftAt;
	// Main thread
	@Nullable
	private Painter painter;
	@Nullable
	private Runnable first, failed;

	XfSkyGl(Context c) {
		super(c);
		// Without a picture an opaque texture may be drawn black
		setOpaque(false);
		setAlpha(0f);
		setSurfaceTextureListener(this);
	}

	/**
	 * Main thread. Draws these numbers (copied; only the newest waits).
	 *
	 * @param scale view px a design px
	 * @param off   design px above the 720 px picture
	 */
	void show(XfSkyFrame f, float scale, float off) {
		if (!(scale > 0)) return; // Not laid out yet
		synchronized (lock) {
			next.set(f);
			this.scale = scale;
			this.off = off;
			shown = true;
		}
		if (painter != null) painter.wake();
	}

	/**
	 * Main thread. Rain, snow, clouds and lightning move by themselves (~20 pictures a second); off: a still
	 * picture.
	 */
	void setLive(boolean on) {
		synchronized (lock) {
			if (live == on) return;
			live = on;
		}
		if (painter != null) painter.wake();
	}

	/**
	 * Main thread callbacks, set before the view is attached. Each time the view is attached one of them comes.
	 *
	 * @param first  the first picture is on the screen, fully faded in
	 * @param failed this phone cannot draw it (then the caller's plain sky stays), or no longer can
	 */
	void setListener(@Nullable Runnable first, @Nullable Runnable failed) {
		this.first = first;
		this.failed = failed;
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		// Then no surface ever comes
		if (!isHardwareAccelerated() && (failed != null)) main.post(failed);
	}

	@Override
	public void onVisibilityAggregated(boolean isVisible) {
		super.onVisibilityAggregated(isVisible);
		synchronized (lock) {
			visible = isVisible;
		}
		if (painter != null) painter.wake();
	}

	@Override
	public void onSurfaceTextureAvailable(@NonNull SurfaceTexture st, int w, int h) {
		if (painter != null) painter.end();
		painter = new Painter(st, w, h);
	}

	@Override
	public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture st, int w, int h) {
		if (painter != null) painter.resize(w, h);
	}

	/** False: the painter's thread may be in the middle of a picture, so it releases the texture itself. */
	@Override
	public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture st) {
		animate().cancel();
		setAlpha(0f);
		if (painter == null) return true;
		painter.end();
		painter = null;
		return false;
	}

	@Override
	public void onSurfaceTextureUpdated(@NonNull SurfaceTexture st) {
	}

	private void arrived(Painter p) {
		if (p != painter) return;
		animate().cancel();
		if (XfMotion.reduced(getContext())) {
			setAlpha(1f);
			if (first != null) first.run();
			return;
		}
		animate().alpha(1f).setDuration(XfMotion.MEDIUM).setInterpolator(XfMotion.STANDARD).withEndAction(() -> {
			if ((p == painter) && (first != null)) first.run();
		}).start();
	}

	private void lost(Painter p) {
		if (p != painter) return;
		animate().cancel();
		setAlpha(0f);
		if (failed != null) failed.run();
	}

	/**
	 * Draws on one surface, from its coming to its going. Each has its own thread and EGL context, so one that
	 * is still closing (or still compiling) shares nothing with the next but the lock.
	 */
	private final class Painter {
		private final SurfaceTexture st;
		private final HandlerThread thread = new HandlerThread("xf-sky");
		private final Handler handler;
		private final long born = SystemClock.uptimeMillis();
		private volatile boolean ended;
		// Under the lock: the view's and the buffer's size, whether toWake is on its way
		private int w, h, bufW, bufH;
		private boolean asked;

		// The painter's thread only, from here on
		private final Runnable toWake = guard(this::awake), toPlan = guard(this::plan), toDraw = guard(this::draw);
		private final Runnable toFit = guard(() -> {
			fit();
			plan();
		});
		private final XfSkyFrame f = new XfSkyFrame();
		private final int[] at = new int[UNIFORMS.length], size = new int[2];
		private final byte[] sent = new byte[f.wx.length];
		private final ByteBuffer wx = ByteBuffer.allocateDirect(f.wx.length);
		private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
		private EGLContext context = EGL14.EGL_NO_CONTEXT;
		private EGLSurface surface = EGL14.EGL_NO_SURFACE;
		private PowerManager power;
		/** Something changed since the last picture; the sky moves now, since when; the last picture's start. */
		private boolean dirty, moving;
		private long since, last;
		private boolean broken, drawn, sentOnce, warm, hot, tooSlow;
		private long heatAt;
		/** Pictures still to follow a new buffer size: the buffer in hand has the old one, whatever EGL says. */
		private int late;
		/** The size's step; the first pictures at a step follow each other at once, to know what they cost. */
		private int step, ups, count;
		private boolean tuning = true;
		private long spent, readyMs;

		/** Main thread. */
		Painter(SurfaceTexture st, int w, int h) {
			this.st = st;
			this.w = bufW = w;
			this.h = bufH = h;
			thread.start();
			handler = new Handler(thread.getLooper());
			handler.post(guard(this::open));
		}

		/** Main thread. There are new numbers, or the view came or went. */
		void wake() {
			synchronized (lock) {
				if (asked) return;
				asked = true;
			}
			handler.post(toWake);
		}

		/** Main thread. Until the size stands, the old buffer is drawn for the view's new shape. */
		void resize(int nw, int nh) {
			synchronized (lock) {
				w = nw;
				h = nh;
				st.setDefaultBufferSize(bufW, bufH); // TextureView has just set it to the view's
			}
			handler.removeCallbacks(toFit);
			handler.postDelayed(toFit, SETTLE_MS);
			wake();
		}

		/** Main thread. The surface goes: whatever still waits is dropped, what runs is let finish. */
		void end() {
			ended = true;
			handler.removeCallbacksAndMessages(null);
			handler.post(() -> {
				try {
					close();
				} catch (Throwable t) {
					XfLog.w(TAG, "sky: not closed: " + t);
				} finally {
					st.release();
					thread.quit();
				}
			});
		}

		/** Nothing that goes wrong with the sky may end the app. */
		private Runnable guard(Runnable r) {
			return () -> {
				if (ended || broken) return;
				try {
					r.run();
				} catch (Throwable t) {
					fail(t);
				}
			};
		}

		private void fail(Throwable t) {
			broken = true;
			try {
				close();
			} catch (Throwable ignore) {
			}
			if (ended) return; // The surface went under the picture
			String why = (t instanceof IllegalStateException) ? String.valueOf(t.getMessage()) : t.toString();
			XfLog.w(TAG, "sky: not drawn: " + why.substring(0, Math.min(why.length(), 240)));
			main.post(() -> lost(this));
		}

		private void open() {
			power = getContext().getSystemService(PowerManager.class);
			display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
			int[] v = new int[2];
			if (!EGL14.eglInitialize(display, v, 0, v, 1)) {
				display = EGL14.EGL_NO_DISPLAY;
				throw egl("display");
			}
			EGLConfig[] config = new EGLConfig[1];
			int[] attrs = {EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_RED_SIZE, 8,
					EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE};
			if (!EGL14.eglChooseConfig(display, attrs, 0, config, 0, 1, v, 0) || (v[0] < 1)) throw egl("config");
			context = EGL14.eglCreateContext(display, config[0], EGL14.EGL_NO_CONTEXT,
					new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
			if ((context == null) || (context == EGL14.EGL_NO_CONTEXT)) throw egl("context");
			surface = EGL14.eglCreateWindowSurface(display, config[0], st, new int[]{EGL14.EGL_NONE}, 0);
			if ((surface == null) || (surface == EGL14.EGL_NO_SURFACE)) throw egl("surface");
			if (!EGL14.eglMakeCurrent(display, surface, surface, context)) throw egl("current context");

			int program = GLES20.glCreateProgram();
			GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER,
					"attribute vec2 a;void main(){gl_Position=vec4(a,0.,1.);}"));
			GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER, source()));
			GLES20.glBindAttribLocation(program, 0, "a");
			GLES20.glLinkProgram(program);
			GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, v, 0);
			if (v[0] == 0) throw new IllegalStateException("the shader does not link: " + GLES20.glGetProgramInfoLog(program));
			GLES20.glUseProgram(program);
			for (int i = 0; i < at.length; i++) at[i] = GLES20.glGetUniformLocation(program, UNIFORMS[i]);

			// One triangle over the whole picture
			float[] corners = {-1, -1, 3, -1, -1, 3};
			ByteBuffer b = ByteBuffer.allocateDirect(corners.length * 4).order(ByteOrder.nativeOrder());
			b.asFloatBuffer().put(corners);
			GLES20.glGenBuffers(1, v, 0);
			GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, v[0]);
			GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, b.capacity(), b, GLES20.GL_STATIC_DRAW);
			GLES20.glEnableVertexAttribArray(0);
			GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, 0);

			GLES20.glGenTextures(1, v, 0);
			GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, v[0]);
			GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
			GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
			GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
			GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
			int e = GLES20.glGetError();
			if (e != GLES20.GL_NO_ERROR) throw new IllegalStateException("GL error 0x" + Integer.toHexString(e));
			awake();
		}

		private IllegalStateException egl(String what) {
			return new IllegalStateException("no EGL " + what + " (0x" + Integer.toHexString(EGL14.eglGetError()) + ")");
		}

		private int shader(int type, String source) {
			int s = GLES20.glCreateShader(type);
			GLES20.glShaderSource(s, source);
			GLES20.glCompileShader(s);
			int[] ok = new int[1];
			GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
			if (ok[0] == 0) throw new IllegalStateException("the shader does not compile: " + GLES20.glGetShaderInfoLog(s));
			return s;
		}

		private String source() {
			try (InputStream in = getResources().openRawResource(R.raw.xf_sky)) {
				ByteArrayOutputStream out = new ByteArrayOutputStream(32768);
				byte[] b = new byte[8192];
				for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
				return new String(out.toByteArray(), StandardCharsets.US_ASCII);
			} catch (IOException e) {
				throw new IllegalStateException("the shader is not readable: " + e);
			}
		}

		private void awake() {
			synchronized (lock) {
				asked = false;
			}
			dirty = true;
			plan();
		}

		/** Decides whether the sky moves now, and when the next picture is due (if any). */
		private void plan() {
			boolean wants, draws;
			synchronized (lock) {
				wants = live && visible && !tooSlow;
				draws = shown && visible;
			}
			handler.removeCallbacks(toDraw);
			handler.removeCallbacks(toPlan);
			long now = SystemClock.uptimeMillis();
			if (wants && (now >= heatAt)) {
				heatAt = now + HEAT_MS;
				int heat = ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) && (power != null)) ?
						power.getCurrentThermalStatus() : 0;
				warm = heat >= PowerManager.THERMAL_STATUS_MODERATE;
				hot = heat >= PowerManager.THERMAL_STATUS_SEVERE;
			}
			move(wants && !hot, now);
			if (wants && hot) handler.postAtTime(toPlan, heatAt);
			if (!draws) return;
			if (dirty) handler.postAtTime(toDraw, last + SHOW_MS);
			else if (moving) handler.postAtTime(toDraw, last + (warm ? WARM_MS : LIVE_MS));
		}

		private void move(boolean on, long now) {
			if (on == moving) return;
			moving = on;
			dirty = true; // Lightning stands in a still sky, and flashes in a moving one
			if (on) {
				since = now;
			} else {
				synchronized (lock) {
					lived += now - since;
				}
			}
		}

		private void draw() {
			long now = last = SystemClock.uptimeMillis();
			float scale, off, time, drifted;
			int vw, vh;
			synchronized (lock) {
				f.set(next);
				scale = XfSkyGl.this.scale;
				off = XfSkyGl.this.off;
				vw = Math.max(w, 1);
				vh = Math.max(h, 1);
				long clock = lived + (moving ? now - since : 0);
				time = 4 + clock / 1000f;
				drift = f.drift(drift, clock - driftAt);
				driftAt = Math.max(driftAt, clock); // A painter on its way out may be ahead of the next one
				drifted = (float) drift;
			}
			dirty = false;
			// The size of the buffer in hand, which a new default size does not change
			EGL14.eglQuerySurface(display, surface, EGL14.EGL_WIDTH, size, 0);
			EGL14.eglQuerySurface(display, surface, EGL14.EGL_HEIGHT, size, 1);
			int bw = size[0], bh = size[1];
			GLES20.glViewport(0, 0, bw, bh);

			if (!sentOnce || !Arrays.equals(sent, f.wx)) {
				System.arraycopy(f.wx, 0, sent, 0, sent.length);
				wx.clear();
				wx.put(sent).flip();
				GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, XfSkyFrame.N, 2, 0, GLES20.GL_RGBA,
						GLES20.GL_UNSIGNED_BYTE, wx);
				sentOnce = true;
			}
			int i = 0;
			GLES20.glUniform1f(at[i++], f.t0);
			GLES20.glUniform1f(at[i++], f.k);
			GLES20.glUniform1f(at[i++], f.p);
			GLES20.glUniform1f(at[i++], time);
			GLES20.glUniform1f(at[i++], Math.max(f.px, .001f));
			GLES20.glUniform1f(at[i++], f.ww);
			GLES20.glUniform1f(at[i++], f.head);
			GLES20.glUniform1f(at[i++], f.phase);
			GLES20.glUniform1f(at[i++], moving ? 1 : 0);
			GLES20.glUniform1f(at[i++], f.left);
			GLES20.glUniform1f(at[i++], f.lat);
			GLES20.glUniform1f(at[i++], bh);
			GLES20.glUniform1f(at[i++], off);
			GLES20.glUniform1f(at[i++], drifted);
			GLES20.glUniform2f(at[i++], scale * bw / vw, scale * bh / vh);
			GLES20.glUniform2fv(at[i++], 1, f.sol, 0);
			GLES20.glUniform2fv(at[i++], 1, f.stx, 0);
			GLES20.glUniform3fv(at[i++], 1, f.sun, 0);
			GLES20.glUniform3fv(at[i++], 1, f.moon, 0);
			GLES20.glUniform4fv(at[i++], 1, f.gl, 0);
			GLES20.glUniform4fv(at[i], XfSkyFrame.LABELS, f.labels, 0);

			long start = System.nanoTime();
			GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
			if (count <= TIMED) {
				GLES20.glFinish();
				if (count > 0) spent += System.nanoTime() - start; // The first one warms the driver up
			}
			if (!EGL14.eglSwapBuffers(display, surface)) throw egl("picture");
			if (!drawn) {
				drawn = true;
				readyMs = SystemClock.uptimeMillis() - born;
				main.post(() -> arrived(this));
			}
			if (late > 0) {
				late--;
				dirty = true;
			}
			if (count == TIMED) judge(spent / 1e6f / TIMED);
			else if (++count == AGAIN) time();
			if (tuning) dirty = true;
			plan();
		}

		/** The next pictures are timed. */
		private void time() {
			count = 0;
			spent = 0;
		}

		/** What a picture costs decides how many pixels it has. */
		private void judge(float ms) {
			int was = step;
			boolean tell = tuning;
			if ((ms > SLOW_MS) && (step < STEPS.length - 1)) {
				step++;
			} else if (ms > STILL_MS) {
				tell |= !tooSlow;
				tooSlow = true;
			} else if (!tuning && (step > 0) && (ups < UPS)) {
				// The phone may only have been busy when the car screen came up
				float more = STEPS[step - 1] / STEPS[step];
				if (ms * more * more < FAST_MS) {
					step--;
					ups++;
				}
			}
			if (tell) {
				XfLog.i(TAG, "sky: " + bufW + "x" + bufH + ((readyMs > 0) ? ", ready in " + readyMs + " ms" : "") +
						", " + Math.round(ms) + " ms a picture" + (tooSlow ? ", stands still" : ""));
				readyMs = 0;
			}
			tuning = step != was;
			if (tuning) {
				time();
				fit();
			} else {
				count++;
			}
		}

		/** The buffer takes the view's size, at the step this phone manages. */
		private void fit() {
			synchronized (lock) {
				int bw = Math.max(1, Math.round(w * STEPS[step])), bh = Math.max(1, Math.round(h * STEPS[step]));
				if ((bw == bufW) && (bh == bufH)) return;
				bufW = bw;
				bufH = bh;
				st.setDefaultBufferSize(bw, bh);
			}
			late = 2;
			dirty = true;
		}

		/** Also after an {@link #open} that stopped half way; a second time does nothing. */
		private void close() {
			move(false, SystemClock.uptimeMillis());
			EGLDisplay d = display;
			if (d == EGL14.EGL_NO_DISPLAY) return;
			display = EGL14.EGL_NO_DISPLAY;
			EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
			if ((surface != null) && (surface != EGL14.EGL_NO_SURFACE)) EGL14.eglDestroySurface(d, surface);
			if ((context != null) && (context != EGL14.EGL_NO_CONTEXT)) EGL14.eglDestroyContext(d, context);
			EGL14.eglReleaseThread();
			EGL14.eglTerminate(d); // Counted: the app's own drawing keeps the display
		}
	}
}
