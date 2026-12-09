package com.crtracker;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import com.crtracker.engine.CardDb;
import com.crtracker.engine.Match;
import com.crtracker.engine.PlayerTracker;

import java.util.List;
import java.util.Locale;

/**
 * Floating overlay: a control bar plus one panel per player.
 *
 * Every window can be dragged (by its title) and resized (drag the ⤡ corner). Each player
 * panel can be hidden from the control bar, and the control bar can be shrunk to just the
 * clock. Positions, sizes and what's hidden are remembered.
 */
public class OverlayService extends Service implements Match.Listener {

    private static final String CHANNEL = "overlay";
    public static boolean running = false;
    private static OverlayService instance;
    private boolean tempHidden = false;

    private static final int BLUE = Color.rgb(60, 140, 255);
    private static final int RED = Color.rgb(255, 75, 75);
    private static final int ELIXIR = Color.rgb(214, 80, 230);
    private static final int PANEL_BG = Color.argb(215, 16, 16, 24);
    private static final int BTN_BG = Color.argb(255, 55, 55, 75);
    private static final int BTN_OFF = Color.argb(255, 35, 35, 45);

    private static final float MIN_SCALE = 0.5f, MAX_SCALE = 2.2f;

    private WindowManager wm;
    private SharedPreferences sp;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Match match = Match.get();
    private long lastTick;

    /** Scale used by the UI helpers while a window is being built. */
    private float s = 1f;

    /** One floating window: where it is, how big, whether shown. */
    private final class Win {
        final String key;
        final Runnable builder;
        View view;
        int x, y;
        float scale;
        boolean visible;

        Win(String key, Runnable builder, int defX, int defY) {
            this.key = key;
            this.builder = builder;
            x = sp.getInt(key + ".x", defX);
            y = sp.getInt(key + ".y", defY);
            scale = sp.getFloat(key + ".scale", 1f);
            visible = sp.getBoolean(key + ".visible", true);
        }

        void save() {
            sp.edit().putInt(key + ".x", x).putInt(key + ".y", y)
                    .putFloat(key + ".scale", scale).putBoolean(key + ".visible", visible).apply();
        }
    }

    private Win controlWin, blueWin, redWin;
    private View picker;
    private boolean showDeckRows, controlCollapsed;

    private TextView clockText, playPauseBtn, multBtn, statusText, blueToggle, redToggle;
    private final PanelViews blueViews = new PanelViews(), redViews = new PanelViews();

    private static final class PanelViews {
        TextView elixirText, nextText, leakText;
        ProgressBar elixirBar;
        final TextView[] hand = new TextView[4];
        LinearLayout deckRow;
        String deckKey = "";
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            long now = SystemClock.elapsedRealtime();
            match.tick((now - lastTick) / 1000.0);
            lastTick = now;
            if (!match.isRunning()) refresh();
            main.postDelayed(this, 100);
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (running) return START_NOT_STICKY;
        running = true;
        instance = this;
        new Prefs(this).applyCostOverrides();
        startAsForeground();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        sp = getSharedPreferences("overlay", MODE_PRIVATE);
        showDeckRows = sp.getBoolean("rows", true);
        controlCollapsed = sp.getBoolean("controlCollapsed", false);

        int screenH = getResources().getDisplayMetrics().heightPixels;
        // Keep clear of the game's Cards Played rows (top and bottom of the screen): screen
        // reading needs to see them.
        controlWin = new Win("control", this::buildControlBar, 0, (int) (screenH * 0.18f));
        redWin = new Win("red", () -> buildPlayerPanel(Match.Side.RED), 0, (int) (screenH * 0.24f));
        blueWin = new Win("blue", () -> buildPlayerPanel(Match.Side.BLUE), 0, (int) (screenH * 0.58f));
        for (Win w : new Win[]{controlWin, redWin, blueWin}) show(w);

        match.addListener(this);
        lastTick = SystemClock.elapsedRealtime();
        main.post(ticker);
        refresh();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        instance = null;
        main.removeCallbacks(ticker);
        match.removeListener(this);
        if (controlWin != null) for (Win w : new Win[]{controlWin, redWin, blueWin}) removeSafely(w.view);
        removeSafely(picker);
        super.onDestroy();
    }

    @Override public void onMatchChanged() { refresh(); }

    private void startAsForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Overlay",
                NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, CHANNEL)
                .setContentTitle("CR Tracker overlay is on")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, n);
        }
    }

    // ---- window management --------------------------------------------------------------

    /** (Re)builds a window at its current scale and adds it if visible. */
    private void show(Win w) {
        removeSafely(w.view);
        w.view = null;
        if (!w.visible || tempHidden) return;
        s = w.scale;
        w.builder.run();          // sets w.view
        s = 1f;
        WindowManager.LayoutParams lp = baseParams(false);
        lp.x = w.x;
        lp.y = w.y;
        wm.addView(w.view, lp);
        refresh();
    }

    /** Hides every overlay window while the Snap screen is open, then brings them back. */
    static void setTemporarilyHidden(boolean hidden) {
        OverlayService o = instance;
        if (o == null || o.tempHidden == hidden) return;
        o.tempHidden = hidden;
        for (Win w : new Win[]{o.controlWin, o.redWin, o.blueWin}) {
            if (hidden) {
                o.removeSafely(w.view);
                w.view = null;
            } else {
                o.show(w);
            }
        }
        if (hidden) o.removeSafely(o.picker);
    }

    private void openSnap() {
        if (!CaptureService.running) {
            android.widget.Toast.makeText(getApplicationContext(),
                    "Start screen reading in the app first", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        SnapActivity.pending = CaptureService.snapshot();   // grab the last ~2.5 s right now
        startActivity(new Intent(this, SnapActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void setVisible(Win w, boolean visible) {
        w.visible = visible;
        w.save();
        main.post(() -> show(w));   // posted: the tap may come from the window being removed
    }

    // ---- control bar --------------------------------------------------------------------

    private void buildControlBar() {
        LinearLayout bar = row();
        bar.setBackground(rounded(PANEL_BG, 10));
        bar.setPadding(dp(6), dp(4), dp(6), dp(4));

        TextView grip = label("⠿", Color.LTGRAY, 16);
        grip.setPadding(dp(2), 0, dp(6), 0);
        bar.addView(grip);
        clockText = label("3:00", Color.WHITE, 15);
        clockText.setMinWidth(dp(64));
        bar.addView(clockText);

        if (!controlCollapsed) {
            playPauseBtn = button("▶", v -> {
                if (match.isRunning()) match.pause(); else match.start();
            });
            bar.addView(playPauseBtn);
            bar.addView(button("−1s", v -> match.shiftClock(-1)));
            bar.addView(button("+1s", v -> match.shiftClock(1)));
            multBtn = button("auto", v -> match.cycleMultiplier());
            bar.addView(multBtn);
            bar.addView(button("Snap", v -> openSnap()));
            bar.addView(button("Undo", v -> match.undo()));
            bar.addView(button("Reset", v -> match.reset()));
            blueToggle = button("Blue", v -> setVisible(blueWin, !blueWin.visible));
            bar.addView(blueToggle);
            redToggle = button("Red", v -> setVisible(redWin, !redWin.visible));
            bar.addView(redToggle);
            bar.addView(button("Rows", v -> {
                showDeckRows = !showDeckRows;
                sp.edit().putBoolean("rows", showDeckRows).apply();
                applyRowVisibility();
            }));
            bar.addView(button("✕", v -> stopSelf()));
        } else {
            bar.addView(button("Snap", v -> openSnap()));
            playPauseBtn = null;
            multBtn = null;
            blueToggle = null;
            redToggle = null;
        }
        // shrink / expand the bar itself
        bar.addView(button(controlCollapsed ? "»" : "«", v -> {
            controlCollapsed = !controlCollapsed;
            sp.edit().putBoolean("controlCollapsed", controlCollapsed).apply();
            main.post(() -> show(controlWin));
        }));
        TextView corner = resizeCorner();
        bar.addView(corner);

        LinearLayout col = column();
        col.addView(bar);
        statusText = label("", Color.LTGRAY, 10);
        statusText.setVisibility(View.GONE);
        col.addView(statusText);
        controlWin.view = col;
        makeDraggable(controlWin, grip);
        makeResizable(controlWin, corner);
    }

    // ---- player panels ------------------------------------------------------------------

    private void buildPlayerPanel(Match.Side side) {
        Win win = side == Match.Side.BLUE ? blueWin : redWin;
        PanelViews pv = side == Match.Side.BLUE ? blueViews : redViews;
        int color = side == Match.Side.BLUE ? BLUE : RED;

        LinearLayout panel = column();
        GradientDrawable bg = rounded(PANEL_BG, 10);
        bg.setStroke(Math.max(1, dp(2)), color);
        panel.setBackground(bg);
        panel.setPadding(dp(6), dp(4), dp(6), dp(4));

        LinearLayout header = row();
        TextView name = label(side == Match.Side.BLUE ? "⠿ BLUE" : "⠿ RED", color, 13);
        name.setPadding(0, 0, dp(8), 0);
        header.addView(name);
        pv.elixirText = label("5.0", ELIXIR, 18);
        pv.elixirText.setMinWidth(dp(40));
        header.addView(pv.elixirText);
        pv.elixirBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pv.elixirBar.setMax(100);
        pv.elixirBar.setProgressTintList(android.content.res.ColorStateList.valueOf(ELIXIR));
        header.addView(pv.elixirBar, new LinearLayout.LayoutParams(dp(90), dp(10)));
        pv.leakText = label("", Color.GRAY, 10);
        pv.leakText.setPadding(dp(4), 0, dp(4), 0);
        header.addView(pv.leakText);
        header.addView(button("−1", v -> match.adjustElixir(side, -1)));
        header.addView(button("+1", v -> match.adjustElixir(side, 1)));
        header.addView(button("Hide", v -> setVisible(win, false)));
        panel.addView(header);

        LinearLayout handRow = row();
        handRow.setPadding(0, dp(4), 0, dp(2));
        for (int i = 0; i < 4; i++) {
            TextView t = label("?", Color.WHITE, 12);
            t.setGravity(Gravity.CENTER);
            t.setBackground(rounded(Color.argb(255, 40, 40, 56), 6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(44), dp(56));
            lp.rightMargin = dp(3);
            handRow.addView(t, lp);
            pv.hand[i] = t;
        }
        pv.nextText = label("next: ?", Color.LTGRAY, 11);
        pv.nextText.setPadding(dp(4), 0, 0, 0);
        handRow.addView(pv.nextText);
        panel.addView(handRow);

        // bottom: tap row for logging plays + resize corner
        LinearLayout bottom = row();
        pv.deckRow = row();
        pv.deckRow.setPadding(0, dp(2), 0, 0);
        pv.deckRow.setVisibility(showDeckRows ? View.VISIBLE : View.GONE);
        pv.deckKey = "";
        bottom.addView(pv.deckRow, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView corner = resizeCorner();
        bottom.addView(corner);
        panel.addView(bottom);

        win.view = panel;
        // build the tap buttons at the same scale as the rest of the panel
        rebuildDeckRow(side, pv, match.player(side), win.scale);
        makeDraggable(win, name);
        makeResizable(win, corner);
    }

    private void applyRowVisibility() {
        if (blueViews.deckRow != null) blueViews.deckRow.setVisibility(showDeckRows ? View.VISIBLE : View.GONE);
        if (redViews.deckRow != null) redViews.deckRow.setVisibility(showDeckRows ? View.VISIBLE : View.GONE);
    }

    /**
     * Tap row: one button per card seen from this player, then one ⚡ button per ability
     * they have (a champion seen, or an ability already used), then "+" for anything new.
     */
    private void rebuildDeckRow(Match.Side side, PanelViews pv, PlayerTracker p, float scale) {
        List<String> revealed = p.revealed();
        List<String> abilities = new java.util.ArrayList<>();
        for (String id : revealed) {
            String a = CardDb.abilityOf(id);
            // champions always have their ability; heroes look like normal cards, so their
            // ability button only appears once it has been used
            if (a != null && isChampion(id) && !abilities.contains(a)) abilities.add(a);
        }
        for (String a : p.abilitiesUsed()) if (!abilities.contains(a)) abilities.add(a);

        StringBuilder imgKey = new StringBuilder();
        for (String id : revealed) imgKey.append(CardImages.get(id) != null ? '1' : '0');
        String key = String.join(",", revealed) + "|" + String.join(",", abilities) + "|" + imgKey;
        if (key.equals(pv.deckKey) || pv.deckRow == null) return;
        pv.deckKey = key;
        float saved = s;
        s = scale;
        pv.deckRow.removeAllViews();
        for (String id : revealed) {
            CardDb.Card c = CardDb.get(id);
            android.graphics.Bitmap img = CardImages.get(id);
            TextView b = button(c == null ? id : c.shortName(), v -> match.play(side, id));
            if (img != null) {
                b.setBackground(new android.graphics.drawable.BitmapDrawable(getResources(), img));
                b.setText("");
                b.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(32)));
                ((LinearLayout.LayoutParams) b.getLayoutParams()).leftMargin = dp(2);
            }
            pv.deckRow.addView(b);
        }
        for (String a : abilities) {
            CardDb.Card c = CardDb.get(a);
            if (c == null) continue;
            TextView b = button(c.shortName(), v -> match.play(side, a));
            ((GradientDrawable) b.getBackground()).setColor(Color.argb(255, 90, 60, 110));
            pv.deckRow.addView(b);
        }
        pv.deckRow.addView(button(" + ", v -> openPicker(side)));
        s = saved;
    }

    private static final java.util.Set<String> CHAMPIONS = new java.util.HashSet<>(java.util.Arrays.asList(
            "archer_queen", "golden_knight", "skeleton_king", "mighty_miner", "monk",
            "little_prince", "goblinstein", "boss_bandit", "barbarian_king"));

    private static boolean isChampion(String id) { return CHAMPIONS.contains(id); }

    // ---- card picker --------------------------------------------------------------------

    private void openPicker(Match.Side side) {
        removeSafely(picker);
        LinearLayout box = column();
        GradientDrawable bg = rounded(Color.argb(240, 16, 16, 24), 12);
        bg.setStroke(dp(2), side == Match.Side.BLUE ? BLUE : RED);
        box.setBackground(bg);
        box.setPadding(dp(8), dp(8), dp(8), dp(8));

        LinearLayout top = row();
        EditText search = new EditText(this);
        search.setHint("Search card…");
        search.setTextColor(Color.WHITE);
        search.setHintTextColor(Color.GRAY);
        search.setSingleLine(true);
        top.addView(search, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        top.addView(button("Close", v -> removeSafely(picker)));
        box.addView(top);

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(3);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(grid);
        box.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(300)));

        Runnable fill = () -> {
            String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            grid.removeAllViews();
            for (CardDb.Card c : CardDb.all()) {
                if (!q.isEmpty() && !c.name.toLowerCase(Locale.ROOT).contains(q)) continue;
                String costLabel = c.id.equals(CardDb.MIRROR) ? "+1" : String.valueOf(c.cost);
                String text = c.ability ? "⚡" + c.name + " (" + costLabel + ")" : c.name + " (" + costLabel + ")";
                TextView b = button(text, v -> {
                    match.play(side, c.id);
                    removeSafely(picker);
                });
                GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
                lp.width = dp(104);
                lp.setMargins(dp(2), dp(2), dp(2), dp(2));
                grid.addView(b, lp);
            }
        };
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence q, int a, int b, int c) {}
            public void onTextChanged(CharSequence q, int a, int b, int c) {}
            public void afterTextChanged(Editable e) { fill.run(); }
        });
        fill.run();

        picker = box;
        WindowManager.LayoutParams lp = baseParams(true);
        lp.gravity = Gravity.CENTER;
        lp.width = dp(340);
        wm.addView(picker, lp);
    }

    // ---- refresh ------------------------------------------------------------------------

    private void refresh() {
        if (controlWin == null) return;
        if (controlWin.view != null && clockText != null) {
            clockText.setText(match.clockText() + "  x" + match.multiplier());
            if (playPauseBtn != null) playPauseBtn.setText(match.isRunning() ? "❚❚" : "▶");
            if (multBtn != null) {
                int f = match.getForcedMultiplier();
                multBtn.setText(f == 0 ? "auto" : "x" + f);
            }
            markToggle(blueToggle, blueWin.visible);
            markToggle(redToggle, redWin.visible);
            String status = CaptureService.running ? CaptureService.status : "";
            statusText.setVisibility(status.isEmpty() || controlCollapsed ? View.GONE : View.VISIBLE);
            statusText.setText(status);
        }
        if (blueWin.view != null) refreshPlayer(Match.Side.BLUE, match.blue, blueViews, blueWin.scale);
        if (redWin.view != null) refreshPlayer(Match.Side.RED, match.red, redViews, redWin.scale);
    }

    private void markToggle(TextView t, boolean on) {
        if (t == null) return;
        ((GradientDrawable) t.getBackground()).setColor(on ? BTN_BG : BTN_OFF);
        t.setAlpha(on ? 1f : 0.5f);
    }

    private void refreshPlayer(Match.Side side, PlayerTracker p, PanelViews pv, float scale) {
        double e = p.getElixir();
        pv.elixirText.setText(String.format(Locale.US, "%.1f", e));
        pv.elixirBar.setProgress((int) Math.round(e * 10));
        pv.leakText.setText(p.getLeaked() >= 0.5
                ? String.format(Locale.US, "leak %.0f", p.getLeaked()) : "");
        List<String> hand = p.hand();
        for (int i = 0; i < 4; i++) {
            String id = hand.get(i);
            CardDb.Card c = id == null ? null : CardDb.get(id);
            TextView t = pv.hand[i];
            android.graphics.Bitmap img = CardImages.get(id);
            Object shown = t.getTag();
            if (img != null) {
                if (shown != img) {
                    android.graphics.drawable.BitmapDrawable d =
                            new android.graphics.drawable.BitmapDrawable(getResources(), img);
                    d.setFilterBitmap(true);
                    t.setBackground(d);
                    t.setTag(img);
                    t.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
                    t.setShadowLayer(4, 0, 0, Color.BLACK);
                }
                t.setText(c != null && c.cost > 0 ? String.valueOf(c.cost) : "");
            } else {
                if (shown != null || t.getBackground() == null) {
                    t.setBackground(roundedScaled(Color.argb(255, 40, 40, 56), 6, scale));
                    t.setTag(null);
                    t.setGravity(Gravity.CENTER);
                }
                t.setText(c == null ? "?" : c.shortName() + "\n" + costLabel(side, c));
            }
            t.setAlpha(c == null ? 0.5f : 1f);
        }
        String next = p.next();
        CardDb.Card nc = next == null ? null : CardDb.get(next);
        pv.nextText.setText("next: " + (nc == null ? "?" : nc.shortName()
                + (CardDb.isDynamic(next) && nc.cost > 0 ? " (" + nc.cost + ")" : "")));
        rebuildDeckRow(side, pv, p, scale);
    }

    private String costLabel(Match.Side side, CardDb.Card c) {
        if (c.id.equals(CardDb.MIRROR)) {
            double m = match.costOf(side, c.id);
            return m > 0 ? String.format(Locale.US, "%.0f", m) : "+1";
        }
        return String.valueOf(c.cost);
    }

    // ---- touch: drag and resize ---------------------------------------------------------

    private WindowManager.LayoutParams baseParams(boolean focusable) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        if (!focusable) flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        return lp;
    }

    @SuppressLint("ClickableViewAccessibility")
    private void makeDraggable(Win w, View handle) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            int startX, startY;
            float downX, downY;

            @Override public boolean onTouch(View v, MotionEvent ev) {
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) w.view.getLayoutParams();
                if (lp == null) return false;
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = lp.x; startY = lp.y;
                        downX = ev.getRawX(); downY = ev.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = startX + (int) (ev.getRawX() - downX);
                        lp.y = startY + (int) (ev.getRawY() - downY);
                        wm.updateViewLayout(w.view, lp);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        w.x = lp.x;
                        w.y = lp.y;
                        w.save();
                        return true;
                }
                return false;
            }
        });
    }

    /**
     * Drag the corner right/down to grow the window, left/up to shrink it. While dragging,
     * the window previews the new size; on release it is rebuilt at that size so text stays
     * sharp and the window fits its contents.
     */
    @SuppressLint("ClickableViewAccessibility")
    private void makeResizable(Win w, View corner) {
        corner.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY, startScale, newScale;
            int startW;

            @Override public boolean onTouch(View v, MotionEvent ev) {
                View root = w.view;
                if (root == null) return false;
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = ev.getRawX(); downY = ev.getRawY();
                        startScale = newScale = w.scale;
                        startW = Math.max(1, root.getWidth());
                        root.setPivotX(0);
                        root.setPivotY(0);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float d = ((ev.getRawX() - downX) + (ev.getRawY() - downY)) / 2f;
                        newScale = clamp(startScale * (1f + d / startW));
                        float preview = newScale / startScale;
                        root.setScaleX(preview);
                        root.setScaleY(preview);
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        root.setScaleX(1f);
                        root.setScaleY(1f);
                        if (Math.abs(newScale - w.scale) > 0.01f) {
                            w.scale = newScale;
                            w.save();
                            main.post(() -> show(w));
                        }
                        return true;
                }
                return false;
            }
        });
    }

    private static float clamp(float v) { return Math.max(MIN_SCALE, Math.min(MAX_SCALE, v)); }

    private void removeSafely(View v) {
        if (v == null || wm == null) return;
        try { wm.removeView(v); } catch (Exception ignored) {}
        if (v == picker) picker = null;
    }

    // ---- UI helpers (scaled by s) -------------------------------------------------------

    private TextView resizeCorner() {
        TextView c = label("⤡", Color.LTGRAY, 16);
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(8), dp(2), dp(2), dp(2));
        return c;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView label(String text, int color, float sp) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * s);
        return t;
    }

    private TextView button(String text, View.OnClickListener l) {
        TextView b = label(text, Color.WHITE, 11);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(6), dp(4), dp(6), dp(4));
        b.setBackground(rounded(BTN_BG, 6));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(2);
        b.setLayoutParams(lp);
        return b;
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable roundedScaled(int color, int radiusDp, float scale) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusDp * scale * getResources().getDisplayMetrics().density);
        return d;
    }

    /** dp scaled by the window being built. */
    private int dp(float v) {
        return Math.round(v * s * getResources().getDisplayMetrics().density);
    }

    /** dp without window scale (for default positions). */
    private int dp1(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
