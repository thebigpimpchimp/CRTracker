package com.crtracker;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import com.crtracker.detect.SpectateReader;
import com.crtracker.detect.TemplateDetector;
import com.crtracker.engine.CardDb;
import com.crtracker.engine.Match;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reads the screen (MediaProjection) at a small resolution and runs the TemplateDetector.
 * Detected deploys are sent to the Match on the main thread, exactly like a manual tap.
 */
public class CaptureService extends Service {

    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_DATA = "data";
    private static final String CHANNEL = "capture";
    private static final String TAG = "CRTracker";

    public static volatile boolean running = false;
    /** Shown under the overlay's control bar. */
    public static volatile String status = "";
    private static CaptureService instance;

    /** A captured frame, kept for teaching (Snap). */
    public static final class Frame {
        public final int[] argb;
        public final int w, h;
        public final long timeMs;
        Frame(int[] argb, int w, int h, long timeMs) {
            this.argb = argb; this.w = w; this.h = h; this.timeMs = timeMs;
        }
    }

    /** About the last 2.5 seconds of frames, oldest first. */
    private static final int RING = 16;
    private final java.util.ArrayDeque<Frame> ring = new java.util.ArrayDeque<>();
    private Handler bg;
    private int captureW;
    private float fullResScale;

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread worker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final TemplateDetector detector = new TemplateDetector();
    private SpectateReader spectate;
    private String taughtStatus = "";
    private long lastStatusMs = 0;
    private long lastFrame = 0;
    private long minFrameGapMs = 160;
    private int[] pixels;

    @Override public IBinder onBind(Intent i) { return null; }

    public static File templateDir(android.content.Context c) {
        File d = new File(c.getFilesDir(), "templates");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (running || intent == null) return START_NOT_STICKY;
        startAsForeground();   // must come before getMediaProjection on Android 14+

        int code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED);
        Intent data = Build.VERSION.SDK_INT >= 33
                ? intent.getParcelableExtra(EXTRA_DATA, Intent.class)
                : intent.getParcelableExtra(EXTRA_DATA);
        MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
        if (data == null || (projection = mpm.getMediaProjection(code, data)) == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        running = true;

        worker = new HandlerThread("capture");
        worker.start();
        bg = new Handler(worker.getLooper());
        instance = this;

        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(CaptureService.this::stopSelf); }
        }, main);

        Prefs prefs = new Prefs(this);
        prefs.applyCostOverrides();
        prefs.applyTo(detector);
        minFrameGapMs = 1000 / Math.max(1, prefs.captureFps());

        try {
            spectate = new SpectateReader(getAssets().open("cards_played_label.txt"),
                    getAssets().open("cost_digits.txt"));
        } catch (java.io.IOException e) {
            Log.w(TAG, "spectator data missing", e);
        }

        DisplayMetrics real = realMetrics();
        // Portrait-sized capture at the width the spectator reader was built for;
        // the system scales the screen down for us.
        int w = SpectateReader.CANON_W;
        int h = Math.round(w * (float) Math.max(real.widthPixels, real.heightPixels)
                / Math.min(real.widthPixels, real.heightPixels));
        captureW = w;
        fullResScale = w / (float) Math.min(real.widthPixels, real.heightPixels) * prefs.templateScale();
        bg.post(this::reloadTemplatesNow);

        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onFrame, bg);
        display = projection.createVirtualDisplay("crtracker", w, h, real.densityDpi / 4,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
        return START_NOT_STICKY;
    }

    private void onFrame(ImageReader r) {
        Image img;
        try { img = r.acquireLatestImage(); } catch (Exception e) { return; }
        if (img == null) return;
        try {
            long now = SystemClock.elapsedRealtime();
            if (now - lastFrame < minFrameGapMs) return;
            lastFrame = now;
            int w = img.getWidth(), h = img.getHeight();
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            int rowStride = plane.getRowStride(), pixStride = plane.getPixelStride();
            // fresh array each frame: frames are kept in the ring for Snap
            pixels = new int[w * h];
            for (int y = 0; y < h; y++) {
                int rowStart = y * rowStride;
                for (int x = 0; x < w; x++) {
                    int o = rowStart + x * pixStride;
                    int rr = buf.get(o) & 255, gg = buf.get(o + 1) & 255, bb = buf.get(o + 2) & 255;
                    pixels[y * w + x] = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
                }
            }
            synchronized (ring) {
                ring.addLast(new Frame(pixels, w, h, now));
                while (ring.size() > RING) ring.removeFirst();
            }
            if (spectate != null) {
                List<SpectateReader.Event> evs = spectate.process(pixels, w, h, now);
                for (SpectateReader.Event e : evs) main.post(() -> onSpectate(e));
                if (now - lastStatusMs > 1000 && evs.isEmpty()) {
                    lastStatusMs = now;
                    boolean found = spectate.rowsFound();
                    String rows = found
                            ? "Reading the Cards Played rows ✓" + (spectate.scale() != 1f
                                ? String.format(Locale.US, " (size %.0f%%)", 100 / spectate.scale()) : "")
                            : "Looking for the Cards Played rows…";
                    status = rows + (taughtStatus.isEmpty() ? "" : " · " + taughtStatus);
                }
            }
            List<TemplateDetector.Detection> hits = detector.process(pixels, w, h, now);
            long took = SystemClock.elapsedRealtime() - now;
            for (TemplateDetector.Detection d : hits) {
                main.post(() -> {
                    if (d.isEvent()) {
                        boolean used = Match.get().handleEvent(d.cardId);
                        String label = CardDb.EVENTS.get(d.cardId);
                        status = String.format(Locale.US, "%s %s (%.2f)",
                                used ? "Event:" : "Event (no change):", label, d.score);
                        return;
                    }
                    boolean recorded = Match.get().autoPlay(d.side, d.cardId);
                    CardDb.Card c = CardDb.get(d.cardId);
                    status = String.format(Locale.US, "%s %s %s (%.2f, %dms)",
                            recorded ? "Auto:" : "Skipped repeat:", d.side,
                            c == null ? d.cardId : c.name, d.score, took);
                });
            }
        } catch (Exception e) {
            Log.w(TAG, "frame failed", e);
        } finally {
            img.close();
        }
    }

    /** Spectator rows: new match, card played, cost read, card picture. (Main thread.) */
    private void onSpectate(SpectateReader.Event e) {
        Match m = Match.get();
        switch (e.kind) {
            case NEW_MATCH:
                CardDb.clearDynamic();
                CardImages.clear();
                m.newMatchFromScreen();
                status = e.midMatch
                        ? "Joined a match in progress: elixir is a guess until the next match"
                        : "New match: tracking started";
                return;
            case PLAY: {
                String id = slotId(e.side, e.slot);
                CardDb.dynamic(id, slotName(e.side, e.slot), e.cost);
                m.play(e.side, id);
                CardDb.Card c = CardDb.get(id);
                status = String.format(Locale.US, "Auto: %s played card %d (%s)", e.side,
                        e.slot + 1, c != null && c.cost > 0 ? c.cost + " elixir" : "cost not read yet");
                return;
            }
            case COST: {
                String id = slotId(e.side, e.slot);
                CardDb.dynamic(id, slotName(e.side, e.slot), e.cost);
                if (e.cost > 0) m.resolveCost(e.side, id, e.cost);
                return;
            }
            case CARD_IMAGE: {
                Bitmap b = Bitmap.createBitmap(e.image, e.imageW, e.imageH, Bitmap.Config.ARGB_8888);
                String id = slotId(e.side, e.slot);
                CardDb.dynamic(id, slotName(e.side, e.slot), 0);
                CardImages.put(id, b);
                m.notifyChanged();                // redraw the overlay with the picture
                return;
            }
        }
    }

    static String slotId(Match.Side side, int slot) {
        return (side == Match.Side.RED ? "r" : "b") + slot;
    }

    static String slotName(Match.Side side, int slot) {
        return (side == Match.Side.RED ? "R" : "B") + (slot + 1);
    }

    /** Copy of the recent frames (oldest first), for the Snap teaching screen. */
    public static List<Frame> snapshot() {
        CaptureService c = instance;
        if (c == null) return new ArrayList<>();
        synchronized (c.ring) {
            return new ArrayList<>(c.ring);
        }
    }

    /** Re-reads the templates folder (after teaching a new card). */
    public static void reloadTemplates() {
        CaptureService c = instance;
        if (c != null && c.bg != null) c.bg.post(c::reloadTemplatesNow);
    }

    private void reloadTemplatesNow() {
        int loaded = loadTemplates();
        taughtStatus = loaded == 0 ? "" : loaded + " taught pictures";
    }

    /**
     * Loads every PNG in the templates folder at capture resolution. Crops made in the app
     * ("..__cw270..") are already at a capture width; imported full-size crops are scaled.
     */
    private int loadTemplates() {
        List<TemplateDetector.Template> list = new ArrayList<>();
        File[] files = templateDir(this).listFiles();
        if (files != null) {
            for (File f : files) {
                String id = CardDb.idFromFileName(f.getName());
                if (id == null) continue;
                Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
                if (b == null) continue;
                int madeAt = CardDb.captureWidthFromFileName(f.getName());
                float scale = madeAt > 0 ? captureW / (float) madeAt : fullResScale;
                int tw = Math.max(6, Math.round(b.getWidth() * scale));
                int th = Math.max(6, Math.round(b.getHeight() * scale));
                Bitmap s = (tw == b.getWidth() && th == b.getHeight())
                        ? b : Bitmap.createScaledBitmap(b, tw, th, true);
                int[] px = new int[tw * th];
                s.getPixels(px, 0, tw, 0, 0, tw, th);
                list.add(new TemplateDetector.Template(id, px, tw, th));
            }
        }
        detector.setTemplates(list);
        return list.size();
    }

    private DisplayMetrics realMetrics() {
        DisplayMetrics m = new DisplayMetrics();
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        //noinspection deprecation
        wm.getDefaultDisplay().getRealMetrics(m);
        return m;
    }

    private void startAsForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Screen reading",
                NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, CHANNEL)
                .setContentTitle("CR Tracker is reading the screen")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(2, n);
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        instance = null;
        status = "";
        if (display != null) display.release();
        if (reader != null) reader.close();
        if (projection != null) projection.stop();
        if (worker != null) worker.quitSafely();
        super.onDestroy();
    }
}
