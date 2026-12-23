package com.wiggle3d.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.hardware.Camera;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.sony.scalar.hardware.CameraEx;
import com.sony.scalar.sysutil.ScalarInput;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;

/**
 * Wiggle 3D for Sony a6000 (OpenMemories / PMCA app).
 *
 * READY      live view + centre box. LEFT/RIGHT = frames, UP/DOWN = seconds between shots.
 * SHOOTING   takes N shots; beeps after each one so you slide the camera.
 * PROCESSING reads the new JPEGs from DCIM at 1/8 size, lines them up on the centre box, writes WIGGLE/WIGxxxx.GIF
 * RESULT     plays the wiggle on screen. SHUTTER/ENTER = new one, TRASH = exit.
 * GALLERY    PLAY (or centre button on the ready screen) browses saved GIFs: LEFT/RIGHT or wheel,
 *            TRASH then ENTER deletes, PLAY/MENU/half-press goes back.
 */
public class WiggleActivity extends Activity implements SurfaceHolder.Callback, CameraEx.ShutterListener {

    private static final int READY = 0, SHOOTING = 1, PROCESSING = 2, RESULT = 3, ERROR = 4, GALLERY = 5;
    private static final int MIN_FRAMES = 2, MAX_FRAMES = 6;
    private static final int[] INTERVALS_MS = { 500, 1000, 1500, 2000, 3000, 4000, 5000 };
    private static final int GIF_DELAY_CS = 12;      // 0.12 s per frame
    private static final int TARGET_WIDTH = 720;     // GIF width before crop

    private final Handler handler = new Handler();

    private CameraEx cameraEx;
    private Camera camera;
    private SurfaceView surfaceView;
    private SurfaceHolder surfaceHolder;
    private boolean surfaceReady;
    private boolean previewRunning;
    private int startTries, shotRetries;

    private TextView topText, centerText, bottomText;
    private ImageView resultView;
    private BoxOverlay boxOverlay;

    private int state = READY;

    // settings bar: LEFT/RIGHT picks one, wheel / UP / DOWN changes it
    private static final int SET_FRAMES = 0, SET_INTERVAL = 1, SET_SHUTTER = 2, SET_APERTURE = 3,
            SET_ISO = 4, SET_EV = 5, SET_FOCUS = 6, SET_COUNT = 7;
    private int selected = SET_FRAMES;
    private TextView settingsText;
    private String shutterLabel = "--", apertureLabel = "--", isoLabel = "--", evLabel = "--", focusLabel = "--";
    private String focusMode = "";
    private int frames = 4;
    private int intervalIdx = 2;
    private int shotsTaken;
    private HashSet<String> baselineFiles;
    private int countdownMs;

    private Bitmap[] previewFrames;
    private int[] previewDelaysMs;   // per-frame delays (gallery); null = GIF_DELAY_CS
    private int previewPos;

    private File[] galleryFiles;     // newest first
    private int galleryIdx;
    private volatile int galleryToken; // bumps on every switch so stale loads are dropped
    private boolean deleteArmed;
    private ToneGenerator tone;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Log.i("onCreate");
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            private final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
            public void uncaughtException(Thread t, Throwable e) {
                Log.e("CRASH in " + t.getName(), e);
                if (prev != null) prev.uncaughtException(t, e);
            }
        });

        SharedPreferences sp = getSharedPreferences("wiggle", Context.MODE_PRIVATE);
        frames = clamp(sp.getInt("frames", 4), MIN_FRAMES, MAX_FRAMES);
        intervalIdx = clamp(sp.getInt("interval", 2), 0, INTERVALS_MS.length - 1);
        selected = clamp(sp.getInt("selected", SET_FRAMES), 0, SET_COUNT - 1);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surfaceView = new SurfaceView(this);
        surfaceHolder = surfaceView.getHolder();
        surfaceHolder.setType(SurfaceHolder.SURFACE_TYPE_PUSH_BUFFERS);
        root.addView(surfaceView, match());

        resultView = new ImageView(this);
        resultView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        resultView.setBackgroundColor(Color.BLACK);
        resultView.setVisibility(View.GONE);
        root.addView(resultView, match());

        boxOverlay = new BoxOverlay(this);
        root.addView(boxOverlay, match());

        topText = label(18, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        root.addView(topText, wrap(Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        centerText = label(40, Gravity.CENTER);
        root.addView(centerText, wrap(Gravity.CENTER));
        android.widget.LinearLayout bottom = new android.widget.LinearLayout(this);
        bottom.setOrientation(android.widget.LinearLayout.VERTICAL);
        bottom.setGravity(Gravity.CENTER_HORIZONTAL);
        settingsText = label(16, Gravity.CENTER_HORIZONTAL);
        settingsText.setBackgroundColor(0x99000000);
        bottom.addView(settingsText, new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bottomText = label(13, Gravity.CENTER_HORIZONTAL);
        bottom.addView(bottomText, new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(bottom, wrap(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Log.i("onResume");
        notifyAppInfo();
        setAutoPowerOff(false);
        try {
            cameraEx = CameraEx.open(0, null);
            cameraEx.setShutterListener(this);
            camera = cameraEx.getNormalCamera();
            try {
                CameraEx.AutoPictureReviewControl review = new CameraEx.AutoPictureReviewControl();
                cameraEx.setAutoPictureReviewControl(review);
                review.setPictureReviewTime(0);
            } catch (Throwable t) {
                Log.e("review control", t);
            }
            try {
                Camera.Parameters params = camera.getParameters();
                CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(params);
                mod.setDriveMode(CameraEx.ParametersModifier.DRIVE_MODE_SINGLE);
                camera.setParameters(params);
            } catch (Throwable t) {
                Log.e("drive mode", t);
            }
        } catch (Throwable t) {
            Log.e("camera open", t);
            showError("Camera could not be opened");
            return;
        }
        surfaceHolder.addCallback(this);
        if (surfaceReady) startPreview();
        try {
            tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 90);
        } catch (Throwable t) {
            Log.e("tone", t);
        }
        if (state != PROCESSING && state != RESULT && state != GALLERY) setState(READY);
    }

    @Override
    protected void onPause() {
        super.onPause();
        Log.i("onPause");
        handler.removeCallbacksAndMessages(null);
        if (state == SHOOTING) state = READY;
        surfaceHolder.removeCallback(this);
        stopPreview();
        camera = null;
        if (cameraEx != null) {
            try {
                cameraEx.setShutterListener(null);
                cameraEx.setAutoPictureReviewControl(null);
                cameraEx.release();
            } catch (Throwable t) {
                Log.e("release", t);
            }
            cameraEx = null;
        }
        if (tone != null) { tone.release(); tone = null; }
        setAutoPowerOff(true);
    }

    // ------------------------------------------------------------------ surface

    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (state == READY || state == SHOOTING) startPreview();
    }

    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

    public void surfaceDestroyed(SurfaceHolder holder) { surfaceReady = false; previewRunning = false; }

    private void startPreview() {
        if (camera == null || !surfaceReady) return;
        try {
            camera.setPreviewDisplay(surfaceHolder);
            camera.startPreview();
            previewRunning = true;
        } catch (Throwable t) {
            Log.e("startPreview", t);
        }
    }

    private void stopPreview() {
        previewRunning = false;
        if (camera == null) return;
        try { camera.stopPreview(); } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------ keys

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        int sc = event.getScanCode();
        switch (sc) {
            case ScalarInput.ISV_KEY_DELETE:
            case ScalarInput.ISV_KEY_SK2:
            case ScalarInput.ISV_KEY_MENU:
            case ScalarInput.ISV_KEY_SK1:
                return true; // handled on key up
            case ScalarInput.ISV_KEY_PLAY:
                if (event.getRepeatCount() == 0) {
                    if (state == GALLERY) closeGallery();
                    else if (state == READY || state == RESULT || state == ERROR) openGallery();
                }
                return true;
            case ScalarInput.ISV_KEY_S1_1:
                if (state == GALLERY) { closeGallery(); return true; }
                if (state == READY && event.getRepeatCount() == 0) startAutoFocus();
                return true;
            case ScalarInput.ISV_KEY_S1_2:
                return true;
            case ScalarInput.ISV_KEY_S2:
                if (event.getRepeatCount() == 0) {
                    if (state == READY) startSequence();
                    else if (state == RESULT || state == ERROR) backToReady();
                }
                return true;
            case ScalarInput.ISV_KEY_ENTER:
                if (state == RESULT || state == ERROR) backToReady();
                else if (state == READY) openGallery();          // backup in case PLAY is taken by the camera
                else if (state == GALLERY && deleteArmed) deleteCurrentGif();
                return true;
            case ScalarInput.ISV_KEY_LEFT:
                if (state == READY) { selected = (selected + SET_COUNT - 1) % SET_COUNT; saveSettings(); updateSettingsBar(); }
                else if (state == GALLERY) showGalleryItem(galleryIdx - 1);
                return true;
            case ScalarInput.ISV_KEY_RIGHT:
                if (state == READY) { selected = (selected + 1) % SET_COUNT; saveSettings(); updateSettingsBar(); }
                else if (state == GALLERY) showGalleryItem(galleryIdx + 1);
                return true;
            case ScalarInput.ISV_KEY_UP:
            case ScalarInput.ISV_DIAL_1_CLOCKWISE:
            case ScalarInput.ISV_DIAL_2_CLOCKWISE:
                if (state == READY) changeSetting(+1);
                else if (state == GALLERY && sc != ScalarInput.ISV_KEY_UP) showGalleryItem(galleryIdx + 1);
                return true;
            case ScalarInput.ISV_KEY_DOWN:
            case ScalarInput.ISV_DIAL_1_COUNTERCW:
            case ScalarInput.ISV_DIAL_2_COUNTERCW:
                if (state == READY) changeSetting(-1);
                else if (state == GALLERY && sc != ScalarInput.ISV_KEY_DOWN) showGalleryItem(galleryIdx - 1);
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        int sc = event.getScanCode();
        switch (sc) {
            case ScalarInput.ISV_KEY_DELETE:
            case ScalarInput.ISV_KEY_SK2:
            case ScalarInput.ISV_KEY_MENU:
            case ScalarInput.ISV_KEY_SK1:
                if (state == SHOOTING) {
                    abortSequence("Cancelled");
                } else if (state == GALLERY) {
                    if (sc == ScalarInput.ISV_KEY_DELETE || sc == ScalarInput.ISV_KEY_SK2) armDelete();
                    else closeGallery();
                } else if (state != PROCESSING) {
                    finish();
                }
                return true;
            case ScalarInput.ISV_KEY_S1_1:
                if (state == READY) stopAutoFocus();
                return true;
            case ScalarInput.ISV_KEY_PLAY:
            case ScalarInput.ISV_KEY_S1_2:
            case ScalarInput.ISV_KEY_S2:
            case ScalarInput.ISV_KEY_ENTER:
            case ScalarInput.ISV_KEY_LEFT:
            case ScalarInput.ISV_KEY_RIGHT:
            case ScalarInput.ISV_KEY_UP:
            case ScalarInput.ISV_KEY_DOWN:
            case ScalarInput.ISV_DIAL_1_CLOCKWISE:
            case ScalarInput.ISV_DIAL_1_COUNTERCW:
            case ScalarInput.ISV_DIAL_2_CLOCKWISE:
            case ScalarInput.ISV_DIAL_2_COUNTERCW:
                return true;
            default:
                return super.onKeyUp(keyCode, event);
        }
    }

    // ------------------------------------------------------------------ shooting

    private void startSequence() {
        if (cameraEx == null) return;
        if (!previewRunning) {
            // live view not back yet (e.g. right after the gallery or a result): start it and retry
            startPreview();
            if (startTries++ < 15) {
                topText.setText("Starting camera...");
                handler.postDelayed(new Runnable() {
                    public void run() { if (state == READY) startSequence(); }
                }, previewRunning ? 400 : 200);
            } else {
                Log.i("live view did not start");
                startTries = 0;
                topText.setText("Camera not ready - press the shutter again");
            }
            return;
        }
        startTries = 0;
        shotRetries = 0;
        logMem("start");
        Log.i("free space on card: " + freeSpaceMb() + " MB");
        Log.i("start sequence: frames=" + frames + " interval=" + INTERVALS_MS[intervalIdx]);
        baselineFiles = listJpegs();
        Log.i("DCIM has " + baselineFiles.size() + " JPEGs before shooting");
        shotsTaken = 0;
        setState(SHOOTING);
        takeShot();
    }

    private void takeShot() {
        if (state != SHOOTING || cameraEx == null) return;
        centerText.setText("SHOT " + (shotsTaken + 1) + "/" + frames);
        bottomText.setText("hold still...   TRASH = cancel");
        shotsTaken++;
        try {
            cameraEx.burstableTakePicture();
            previewRunning = false;
        } catch (Throwable t) {
            Log.e("takePicture (try " + (shotRetries + 1) + ")", t);
            shotsTaken--;
            if (shotRetries++ < 3) {
                // usually live view wasn't running yet: restart it and try again
                startPreview();
                handler.postDelayed(new Runnable() {
                    public void run() { takeShot(); }
                }, 600);
            } else {
                logCameraState();
                long freeMb = freeSpaceMb();
                abortSequence(freeMb >= 0 && freeMb < 100
                        ? "Memory card is full (" + freeMb + " MB free)"
                        : "Camera refused the shot - set the mode dial to P/A/S/M and drive mode to Single");
            }
        }
    }

    /** Called by the camera after each exposure (may be on another thread). */
    public void onShutter(final int status, CameraEx cam) {
        handler.post(new Runnable() {
            public void run() { afterShot(status); }
        });
    }

    private void afterShot(int status) {
        Log.i("onShutter status=" + status + " shot=" + shotsTaken);
        if (cameraEx != null) {
            try { cameraEx.cancelTakePicture(); } catch (Throwable t) { Log.e("cancelTakePicture", t); }
        }
        if (state != SHOOTING) return;
        if (status != CameraEx.ShutterListener.STATUS_OK) {
            abortSequence("Shot failed (status " + status + ")");
            return;
        }
        if (shotsTaken >= frames) {
            beep(ToneGenerator.TONE_PROP_ACK, 400);
            startProcessing();
            return;
        }
        shotRetries = 0;
        beep(ToneGenerator.TONE_PROP_BEEP, 150);
        handler.postDelayed(new Runnable() {
            public void run() { startPreview(); }
        }, 150);
        countdownMs = INTERVALS_MS[intervalIdx];
        tickCountdown();
    }

    private void tickCountdown() {
        if (state != SHOOTING) return;
        if (countdownMs <= 0) {
            takeShot();
            return;
        }
        centerText.setText("SLIDE  >>>\n" + (shotsTaken + 1) + "/" + frames + "   "
                + String.format(Locale.US, "%.1f", countdownMs / 1000f) + "s");
        bottomText.setText("move the camera sideways, then hold still");
        int step = Math.min(100, countdownMs);
        countdownMs -= step;
        handler.postDelayed(new Runnable() {
            public void run() { tickCountdown(); }
        }, step);
    }

    private void abortSequence(String why) {
        Log.i("abort: " + why);
        handler.removeCallbacksAndMessages(null);
        if (cameraEx != null) {
            try { cameraEx.cancelTakePicture(); } catch (Throwable ignored) { }
        }
        startPreview();
        setState(READY);
        topText.setText(why);
    }

    // ------------------------------------------------------------------ processing

    private void startProcessing() {
        setState(PROCESSING);
        stopPreview();
        final int n = frames;
        new Thread(new Runnable() {
            public void run() {
                try {
                    process(n);
                } catch (final Throwable t) {
                    Log.e("processing", t);
                    handler.post(new Runnable() {
                        public void run() {
                            showError(t instanceof OutOfMemoryError ? "Out of memory - try fewer frames" : "Processing failed - see WIGGLE/LOG.TXT");
                        }
                    });
                }
            }
        }, "wiggle-process").start();
    }

    private void process(int n) throws Exception {
        long t0 = System.currentTimeMillis();
        progress("Waiting for photos...");

        // 1. find the n new JPEG files in DCIM
        ArrayList<String> fresh = new ArrayList<String>();
        long deadline = System.currentTimeMillis() + 20000;
        while (true) {
            fresh.clear();
            for (String f : listJpegs()) if (!baselineFiles.contains(f)) fresh.add(f);
            if (fresh.size() >= n || System.currentTimeMillis() > deadline) break;
            Thread.sleep(400);
        }
        Collections.sort(fresh);
        Log.i("new JPEGs: " + fresh);
        if (fresh.size() < n) throw new IllegalStateException("only " + fresh.size() + " of " + n
                + " new JPEGs in DCIM - is the camera set to JPEG or RAW+JPEG?");
        while (fresh.size() > n) fresh.remove(0);  // keep the newest n, oldest first
        Thread.sleep(500);                          // let the last file finish writing

        // 2. load small versions, stored as 16-bit RGB555 (half the memory of ARGB)
        int w = 0, h = 0;
        short[][] px = new short[n][];
        for (int i = 0; i < n; i++) {
            progress("Loading " + (i + 1) + "/" + n);
            System.gc();
            Bitmap b = loadSmall(fresh.get(i));
            if (b == null) throw new IllegalStateException("could not read picture " + fresh.get(i));
            if (i == 0) { w = b.getWidth(); h = b.getHeight(); }
            if (b.getWidth() != w || b.getHeight() != h) {
                Bitmap s = Bitmap.createScaledBitmap(b, w, h, true);
                b.recycle();
                b = s;
            }
            px[i] = new short[w * h];
            int[] row = new int[w];
            for (int y = 0; y < h; y++) {
                b.getPixels(row, 0, w, 0, y, w, 1);
                int o = y * w;
                for (int x = 0; x < w; x++) px[i][o + x] = Aligner.pack(row[x]);
            }
            b.recycle();
            logMem("frame " + (i + 1));
        }
        Log.i("loaded " + n + " frames " + w + "x" + h + " in " + (System.currentTimeMillis() - t0) + "ms");

        // 3. align on the centre box
        progress("Lining up...");
        System.gc();
        Aligner.Result r = Aligner.align(px, w, h);
        StringBuilder sb = new StringBuilder("shifts:");
        for (int i = 0; i < n; i++) sb.append(" (").append(r.dx[i]).append(",").append(r.dy[i]).append(")");
        Log.i(sb + " crop=" + r.cropW + "x" + r.cropH);

        // 4. bounce order 1-2-3-4-3-2
        int len = n > 2 ? 2 * n - 2 : n;
        int[] order = new int[len];
        for (int i = 0; i < len; i++) order[i] = i < n ? i : 2 * n - 2 - i;
        int[] ox = new int[n], oy = new int[n];
        for (int i = 0; i < n; i++) { ox[i] = r.offX(i); oy[i] = r.offY(i); }

        // 5. write GIF
        progress("Saving GIF...");
        System.gc();
        File out = nextFile();
        OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 16384);
        try {
            GifEncoder.write(os, px, w, ox, oy, r.cropW, r.cropH, order, GIF_DELAY_CS);
        } finally {
            os.close();
        }
        Log.i("saved " + out + " (" + out.length() / 1024 + " KB) total " + (System.currentTimeMillis() - t0) + "ms");
        logMem("after gif");

        // 6. half-size on-screen preview (RGB_565)
        int pw = r.cropW / 2, ph = r.cropH / 2;
        Bitmap[] unique = new Bitmap[n];
        int[] row = new int[pw];
        for (int i = 0; i < n; i++) {
            Bitmap bm = Bitmap.createBitmap(pw, ph, Bitmap.Config.RGB_565);
            for (int y = 0; y < ph; y++) {
                int o = (oy[i] + y * 2) * w + ox[i];
                for (int x = 0; x < pw; x++) row[x] = Aligner.unpack(px[i][o + x * 2]);
                bm.setPixels(row, 0, pw, 0, y, pw, 1);
            }
            unique[i] = bm;
            px[i] = null;
        }
        final Bitmap[] prev = new Bitmap[len];
        for (int i = 0; i < len; i++) prev[i] = unique[order[i]];
        final String name = out.getName();
        handler.post(new Runnable() {
            public void run() { showResult(prev, name); }
        });
    }

    private static void logMem(String where) {
        Runtime rt = Runtime.getRuntime();
        Log.i("mem " + where + ": used " + (rt.totalMemory() - rt.freeMemory()) / 1024 + " KB of max "
                + rt.maxMemory() / 1024 + " KB");
    }

    /** Decodes a JPEG from the card at about TARGET_WIDTH (1/8 of 24 MP) as RGB_565. */
    private Bitmap loadSmall(String path) throws InterruptedException {
        for (int attempt = 0; attempt < 8; attempt++) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            if (o.outWidth > 0) {
                BitmapFactory.Options d = decodeOptions(o.outWidth);
                Log.i("decoding " + path + " " + o.outWidth + "x" + o.outHeight + " at 1/" + d.inSampleSize);
                Bitmap b = BitmapFactory.decodeFile(path, d);
                if (b != null) return fitWidth(b);
            }
            Thread.sleep(500); // file may still be being written
        }
        return null;
    }

    private HashSet<String> listJpegs() {
        HashSet<String> out = new HashSet<String>();
        File dcim = new File(Environment.getExternalStorageDirectory(), "DCIM");
        File[] dirs = dcim.listFiles();
        if (dirs == null) {
            Log.i("cannot list " + dcim);
            return out;
        }
        for (File d : dirs) {
            if (!d.isDirectory()) continue;
            String[] names = d.list();
            if (names == null) continue;
            for (String name : names)
                if (name.toUpperCase(Locale.US).endsWith(".JPG")) out.add(new File(d, name).getAbsolutePath());
        }
        return out;
    }

    private static BitmapFactory.Options decodeOptions(int srcWidth) {
        int sample = 1;
        while (srcWidth / (sample * 2) >= TARGET_WIDTH && sample < 8) sample *= 2;
        BitmapFactory.Options d = new BitmapFactory.Options();
        d.inSampleSize = sample;
        d.inPreferredConfig = Bitmap.Config.RGB_565;
        d.inPurgeable = true;
        d.inInputShareable = true;
        return d;
    }

    private static Bitmap fitWidth(Bitmap b) {
        if (b.getWidth() <= TARGET_WIDTH * 5 / 4) return b;
        int nh = b.getHeight() * TARGET_WIDTH / b.getWidth();
        Bitmap s = Bitmap.createScaledBitmap(b, TARGET_WIDTH, nh, true);
        b.recycle();
        return s;
    }

    private static long freeSpaceMb() {
        try {
            android.os.StatFs st = new android.os.StatFs(Environment.getExternalStorageDirectory().getPath());
            return (long) st.getAvailableBlocks() * st.getBlockSize() / (1024 * 1024);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Writes everything useful about why the camera might refuse to shoot. */
    private void logCameraState() {
        Log.i("free space on card: " + freeSpaceMb() + " MB, live view running=" + previewRunning
                + ", surface ready=" + surfaceReady);
        try {
            if (camera != null) {
                String flat = camera.getParameters().flatten();
                // one key=value per line so it's readable
                Log.i("camera parameters:\n    " + flat.replace(";", "\n    "));
            }
        } catch (Throwable t) {
            Log.e("getParameters", t);
        }
    }

    private File nextFile() {
        File dir = Log.dir();
        for (int i = 1; i < 10000; i++) {
            File f = new File(dir, String.format(Locale.US, "WIG%04d.GIF", i));
            if (!f.exists()) return f;
        }
        return new File(dir, "WIG" + System.currentTimeMillis() + ".GIF");
    }

    private void progress(final String msg) {
        handler.post(new Runnable() {
            public void run() { if (state == PROCESSING) centerText.setText(msg); }
        });
    }

    // ------------------------------------------------------------------ result

    private final Runnable animate = new Runnable() {
        public void run() {
            if ((state != RESULT && state != GALLERY) || previewFrames == null) return;
            resultView.setImageBitmap(previewFrames[previewPos]);
            int delay = previewDelaysMs != null ? previewDelaysMs[previewPos] : GIF_DELAY_CS * 10;
            previewPos = (previewPos + 1) % previewFrames.length;
            handler.postDelayed(this, Math.max(40, delay));
        }
    };

    private void showResult(Bitmap[] prev, String name) {
        previewFrames = prev;
        previewPos = 0;
        setState(RESULT);
        topText.setText("Saved WIGGLE/" + name);
        handler.post(animate);
    }

    private void backToReady() {
        clearPreview();
        setState(READY);
        startPreview();
    }

    private void clearPreview() {
        handler.removeCallbacks(animate);
        resultView.setImageBitmap(null);
        recycleAll(previewFrames);
        previewFrames = null;
        previewDelaysMs = null;
    }

    private static void recycleAll(Bitmap[] frames) {
        if (frames == null) return;
        HashSet<Bitmap> done = new HashSet<Bitmap>();
        for (Bitmap b : frames) if (b != null && done.add(b)) b.recycle();
    }

    // ------------------------------------------------------------------ gallery

    private void openGallery() { openGallery(0); }

    private void openGallery(int startIdx) {
        clearPreview();
        File[] list = Log.dir().listFiles();
        ArrayList<File> gifs = new ArrayList<File>();
        if (list != null)
            for (File f : list) if (f.isFile() && f.getName().toUpperCase(Locale.US).endsWith(".GIF")) gifs.add(f);
        Collections.sort(gifs, new java.util.Comparator<File>() {
            public int compare(File a, File b) { return b.getName().compareToIgnoreCase(a.getName()); }
        });
        galleryFiles = gifs.toArray(new File[gifs.size()]);
        Log.i("gallery: " + galleryFiles.length + " GIFs");
        setState(GALLERY);
        if (galleryFiles.length == 0) {
            topText.setText("GALLERY");
            centerText.setText("No wiggles yet");
            bottomText.setText("PLAY / MENU = back");
            return;
        }
        galleryIdx = -1;
        showGalleryItem(startIdx);
    }

    private void closeGallery() {
        galleryToken++;
        galleryFiles = null;
        deleteArmed = false;
        backToReady();
    }

    private void showGalleryItem(int idx) {
        if (galleryFiles == null || galleryFiles.length == 0) return;
        idx = clamp(idx, 0, galleryFiles.length - 1);
        if (idx == galleryIdx && previewFrames != null && !deleteArmed) return;
        galleryIdx = idx;
        deleteArmed = false;
        clearPreview();
        final File f = galleryFiles[idx];
        topText.setText("GALLERY  " + (idx + 1) + "/" + galleryFiles.length + "   " + f.getName());
        centerText.setText("Loading...");
        bottomText.setText("\u25C0\u25B6 browse \u2022 TRASH = delete \u2022 PLAY = back");
        final int token = ++galleryToken;
        new Thread(new Runnable() {
            public void run() { loadGalleryGif(f, token); }
        }, "wiggle-gallery").start();
    }

    private void loadGalleryGif(File f, final int token) {
        final ArrayList<Bitmap> bitmaps = new ArrayList<Bitmap>();
        final ArrayList<Integer> delays = new ArrayList<Integer>();
        String error = null;
        try {
            int[] size = GifDecoder.size(f);
            int scale = 1;
            if (size != null) while (size[0] / scale > 400 || size[1] / scale > 300) scale++;
            GifDecoder.decode(f, scale, 16, new GifDecoder.FrameSink() {
                public boolean frame(int[] argb, int w, int h, int delayCs, int index) {
                    if (token != galleryToken) return false;
                    bitmaps.add(Bitmap.createBitmap(argb, w, h, Bitmap.Config.RGB_565));
                    delays.add(delayCs * 10);
                    return true;
                }
            });
            if (bitmaps.isEmpty()) error = "Empty GIF";
        } catch (Throwable t) {
            Log.e("gallery load " + f, t);
            error = t instanceof OutOfMemoryError ? "Too big to preview" : "Can't open this GIF";
        }
        final Bitmap[] frames = bitmaps.toArray(new Bitmap[bitmaps.size()]);
        final int[] ms = new int[delays.size()];
        for (int i = 0; i < ms.length; i++) ms[i] = delays.get(i);
        final String err = error;
        handler.post(new Runnable() {
            public void run() {
                if (token != galleryToken || state != GALLERY) { recycleAll(frames); return; }
                if (err != null) { recycleAll(frames); centerText.setText(err); return; }
                centerText.setText("");
                previewFrames = frames;
                previewDelaysMs = ms;
                previewPos = 0;
                handler.post(animate);
            }
        });
    }

    private void armDelete() {
        if (galleryFiles == null || galleryFiles.length == 0) return;
        deleteArmed = true;
        bottomText.setText("Delete " + galleryFiles[galleryIdx].getName() + "?   ENTER = yes   \u25C0\u25B6 = no");
    }

    private void deleteCurrentGif() {
        File f = galleryFiles[galleryIdx];
        boolean ok = f.delete();
        Log.i("delete " + f + " -> " + ok);
        deleteArmed = false;
        openGallery(galleryIdx);
        if (!ok) bottomText.setText("Could not delete " + f.getName());
    }

    private void showError(String msg) {
        setState(ERROR);
        centerText.setText(msg);
    }

    // ------------------------------------------------------------------ ui

    private void setState(int s) {
        state = s;
        if (settingsText != null && s != READY) settingsText.setVisibility(View.GONE);
        if (boxOverlay != null) boxOverlay.setColor(Color.YELLOW);
        boolean live = s == READY || s == SHOOTING;
        surfaceView.setVisibility(live || s == GALLERY ? View.VISIBLE : View.INVISIBLE);
        boxOverlay.setVisibility(live ? View.VISIBLE : View.GONE);
        resultView.setVisibility(s == RESULT || s == GALLERY ? View.VISIBLE : View.GONE);
        switch (s) {
            case READY:
                centerText.setText("");
                updateReadyText();
                break;
            case SHOOTING:
                topText.setText("WIGGLE 3D");
                break;
            case PROCESSING:
                topText.setText("WIGGLE 3D");
                centerText.setText("Working...");
                bottomText.setText("please wait");
                break;
            case RESULT:
                centerText.setText("");
                bottomText.setText("SHUTTER = new wiggle    PLAY = gallery    TRASH = exit");
                break;
            case ERROR:
                topText.setText("WIGGLE 3D");
                bottomText.setText("SHUTTER = try again    TRASH = exit");
                break;
        }
    }

    private void updateReadyText() {
        topText.setText("WIGGLE 3D");
        bottomText.setText("\u25C0\u25B6 pick \u2022 wheel/\u25B2\u25BC change \u2022 half-press = focus \u2022 PLAY = gallery \u2022 TRASH = exit");
        readCameraSettings();
        updateSettingsBar();
    }

    // ------------------------------------------------------------------ camera settings

    private void updateSettingsBar() {
        if (settingsText == null) return;
        if (state != READY) { settingsText.setVisibility(View.GONE); return; }
        settingsText.setVisibility(View.VISIBLE);
        String[] items = {
                frames + " frames",
                String.format(Locale.US, "%.1fs", INTERVALS_MS[intervalIdx] / 1000f),
                shutterLabel, apertureLabel, isoLabel, evLabel, focusLabel };
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        for (int i = 0; i < items.length; i++) {
            if (i > 0) sb.append("   ");
            int start = sb.length();
            sb.append(" ").append(items[i]).append(" ");
            if (i == selected) {
                sb.setSpan(new android.text.style.BackgroundColorSpan(0xFFFFB300), start, sb.length(), 0);
                sb.setSpan(new android.text.style.ForegroundColorSpan(Color.BLACK), start, sb.length(), 0);
            }
        }
        settingsText.setText(sb);
    }

    /** Reads shutter / aperture / ISO / EV / focus from the camera for the settings bar. */
    private void readCameraSettings() {
        if (camera == null || cameraEx == null) return;
        try {
            Camera.Parameters params = camera.getParameters();
            CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(params);
            try {
                android.util.Pair ss = mod.getShutterSpeed();
                int num = (Integer) ss.first, den = (Integer) ss.second;
                if (num == 1 && den > 1) shutterLabel = "1/" + den;
                else if (den == 1) shutterLabel = num + "\"";
                else shutterLabel = String.format(Locale.US, "%.1f\"", num / (float) den);
            } catch (Throwable t) { shutterLabel = "--"; }
            try {
                int a = mod.getAperture();
                apertureLabel = a > 0 ? "f/" + (a % 100 == 0 ? String.valueOf(a / 100)
                        : String.format(Locale.US, "%.1f", a / 100f)) : "f/--";
            } catch (Throwable t) { apertureLabel = "f/--"; }
            try {
                int iso = mod.getISOSensitivity();
                isoLabel = iso == 0 ? "ISO AUTO" : "ISO " + iso;
            } catch (Throwable t) { isoLabel = "ISO --"; }
            try {
                float ev = params.getExposureCompensation() * params.getExposureCompensationStep();
                evLabel = String.format(Locale.US, "%s%.1f EV", ev > 0 ? "+" : (ev < 0 ? "" : "\u00B1"), ev);
            } catch (Throwable t) { evLabel = "EV --"; }
            try {
                focusMode = params.getFocusMode();
                focusLabel = focusName(focusMode);
            } catch (Throwable t) { focusLabel = "--"; }
        } catch (Throwable t) {
            Log.e("readCameraSettings", t);
        }
    }

    private static String focusName(String mode) {
        if (mode == null) return "--";
        if (mode.equals("manual")) return "MF";
        if (mode.equals("dmf")) return "DMF";
        if (mode.equals("auto")) return "AF-S";
        if (mode.equals("continuous-picture") || mode.equals("continuous-video")) return "AF-C";
        return mode.toUpperCase(Locale.US);
    }

    private boolean isManualFocus() {
        return "manual".equals(focusMode);
    }

    private void changeSetting(int dir) {
        switch (selected) {
            case SET_FRAMES:
                frames = clamp(frames + dir, MIN_FRAMES, MAX_FRAMES);
                saveSettings();
                break;
            case SET_INTERVAL:
                intervalIdx = clamp(intervalIdx + dir, 0, INTERVALS_MS.length - 1);
                saveSettings();
                break;
            default:
                changeCameraSetting(dir);
                return;
        }
        updateSettingsBar();
    }

    private void changeCameraSetting(int dir) {
        if (camera == null || cameraEx == null) return;
        String what = "";
        try {
            switch (selected) {
                case SET_SHUTTER:
                    what = "shutter speed";
                    if (dir > 0) cameraEx.decrementShutterSpeed(); else cameraEx.incrementShutterSpeed();
                    break;
                case SET_APERTURE:
                    what = "aperture";
                    if (dir > 0) cameraEx.incrementAperture(); else cameraEx.decrementAperture();
                    break;
                case SET_ISO: {
                    what = "ISO";
                    Camera.Parameters params = camera.getParameters();
                    CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(params);
                    java.util.List list = mod.getSupportedISOSensitivities();
                    int cur = mod.getISOSensitivity();
                    int idx = list.indexOf(Integer.valueOf(cur));
                    int next = clamp((idx < 0 ? 0 : idx) + dir, 0, list.size() - 1);
                    mod.setISOSensitivity((Integer) list.get(next));
                    camera.setParameters(params);
                    break;
                }
                case SET_EV: {
                    what = "exposure compensation";
                    Camera.Parameters params = camera.getParameters();
                    params.setExposureCompensation(clamp(params.getExposureCompensation() + dir,
                            params.getMinExposureCompensation(), params.getMaxExposureCompensation()));
                    camera.setParameters(params);
                    break;
                }
                case SET_FOCUS: {
                    what = "focus mode";
                    Camera.Parameters params = camera.getParameters();
                    java.util.List<String> modes = params.getSupportedFocusModes();
                    java.util.ArrayList<String> useful = new java.util.ArrayList<String>();
                    for (String m : modes) if (m.equals("auto") || m.equals("manual") || m.equals("dmf")) useful.add(m);
                    if (useful.isEmpty()) useful.addAll(modes);
                    int idx = useful.indexOf(params.getFocusMode());
                    params.setFocusMode(useful.get(((idx < 0 ? 0 : idx) + dir + useful.size()) % useful.size()));
                    camera.setParameters(params);
                    break;
                }
            }
        } catch (Throwable t) {
            Log.e("change " + what, t);
            topText.setText("Can't change " + what + " here - try mode dial M");
        }
        // the camera applies changes asynchronously, so read them back a moment later
        handler.postDelayed(new Runnable() {
            public void run() {
                if (state == READY) { readCameraSettings(); updateSettingsBar(); }
            }
        }, 150);
    }

    // ------------------------------------------------------------------ focus

    private void startAutoFocus() {
        if (camera == null) return;
        readCameraSettings();
        if (isManualFocus()) {
            boxOverlay.setColor(Color.YELLOW);
            topText.setText("MF - turn the focus ring (or switch focus to AF-S in the bar)");
            return;
        }
        boxOverlay.setColor(Color.WHITE);
        topText.setText("Focusing...");
        try {
            camera.autoFocus(new Camera.AutoFocusCallback() {
                public void onAutoFocus(final boolean success, Camera cam) {
                    handler.post(new Runnable() {
                        public void run() {
                            if (state != READY) return;
                            boxOverlay.setColor(success ? Color.GREEN : Color.RED);
                            topText.setText(success ? "\u25CF FOCUSED" : "\u2715 Could not focus - try a spot with more contrast");
                            if (success) beep(ToneGenerator.TONE_PROP_BEEP, 60);
                        }
                    });
                }
            });
        } catch (Throwable t) {
            Log.e("autoFocus", t);
            topText.setText("Autofocus not available");
        }
    }

    private void stopAutoFocus() {
        if (camera != null) {
            try { camera.cancelAutoFocus(); } catch (Throwable ignored) { }
        }
        boxOverlay.setColor(Color.YELLOW);
        if (state == READY) topText.setText("WIGGLE 3D");
    }

    private void beep(int toneType, int ms) {
        try {
            if (tone != null) tone.startTone(toneType, ms);
        } catch (Throwable ignored) {
        }
    }

    private void saveSettings() {
        getSharedPreferences("wiggle", Context.MODE_PRIVATE).edit()
                .putInt("frames", frames).putInt("interval", intervalIdx).putInt("selected", selected).commit();
    }

    private TextView label(int sizeSp, int gravity) {
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(sizeSp);
        t.setGravity(gravity);
        t.setShadowLayer(3, 1, 1, Color.BLACK);
        t.setPadding(12, 8, 12, 8);
        return t;
    }

    private static FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.FILL_PARENT);
    }

    private static FrameLayout.LayoutParams wrap(int gravity) {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, gravity);
    }

    private static int clamp(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

    // ------------------------------------------------------------------ Sony system glue

    private void notifyAppInfo() {
        try {
            Intent intent = new Intent("com.android.server.DAConnectionManagerService.AppInfoReceive");
            intent.putExtra("package_name", getComponentName().getPackageName());
            intent.putExtra("class_name", getComponentName().getClassName());
            sendBroadcast(intent);
        } catch (Throwable t) {
            Log.e("appinfo", t);
        }
    }

    private void setAutoPowerOff(boolean enable) {
        try {
            Intent intent = new Intent();
            intent.setAction("com.android.server.DAConnectionManagerService.apo");
            intent.putExtra("apo_info", enable ? "APO/NORMAL" : "APO/NO");
            sendBroadcast(intent);
        } catch (Throwable t) {
            Log.e("apo", t);
        }
    }

    /** Draws the subject box in the middle of the live view. */
    private static class BoxOverlay extends View {
        private final Paint p = new Paint();

        void setColor(int c) {
            if (p.getColor() != c) { p.setColor(c); invalidate(); }
        }

        BoxOverlay(Context c) {
            super(c);
            p.setColor(Color.YELLOW);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3);
            p.setAntiAlias(true);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            // live view on the a6000 is 3:2 inside the panel; box is relative to the view
            float bw = w * Aligner.BOX_W, bh = h * Aligner.BOX_H;
            float l = (w - bw) / 2, t = (h - bh) / 2;
            float c = Math.min(bw, bh) / 4;
            // corner brackets
            canvas.drawLine(l, t, l + c, t, p); canvas.drawLine(l, t, l, t + c, p);
            canvas.drawLine(l + bw, t, l + bw - c, t, p); canvas.drawLine(l + bw, t, l + bw, t + c, p);
            canvas.drawLine(l, t + bh, l + c, t + bh, p); canvas.drawLine(l, t + bh, l, t + bh - c, p);
            canvas.drawLine(l + bw, t + bh, l + bw - c, t + bh, p); canvas.drawLine(l + bw, t + bh, l + bw, t + bh - c, p);
            // centre cross
            canvas.drawLine(w / 2f - 10, h / 2f, w / 2f + 10, h / 2f, p);
            canvas.drawLine(w / 2f, h / 2f - 10, w / 2f, h / 2f + 10, p);
        }
    }
}
