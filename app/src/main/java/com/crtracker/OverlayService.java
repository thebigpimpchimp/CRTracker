package com.crtracker;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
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
 * Floating overlay: a control bar plus one draggable panel per player.
 *
 * Each player panel shows elixir, the 4 cards in hand (or "?"), the next card, and a row of
 * that player's known cards — tap one to log that the player just played it. "+" opens a
 * searchable list of every card for cards not seen yet.
 */
public class OverlayService extends Service implements Match.Listener {

    public static final String ACTION_STOP = "com.crtracker.STOP_OVERLAY";
    private static final String CHANNEL = "overlay";
    public static boolean running = false;

    private static final int BLUE = Color.rgb(60, 140, 255);
    private static final int RED = Color.rgb(255, 75, 75);
    private static final int ELIXIR = Color.rgb(214, 80, 230);
    private static final int PANEL_BG = Color.argb(215, 16, 16, 24);

    private WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Match match = Match.get();
    private long lastTick;
    private boolean showDeckRows = true;

    private View controlBar, bluePanel, redPanel, picker;
    private TextView clockText, playPauseBtn, multBtn, statusText;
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
            if (!match.isRunning()) refresh();   // keep status text fresh while paused
            main.postDelayed(this, 100);
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;
        running = true;
        startAsForeground();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        buildControlBar();
        redPanel = buildPlayerPanel(Match.Side.RED, redViews);
        bluePanel = buildPlayerPanel(Match.Side.BLUE, blueViews);
        addFloating(controlBar, 0, dp(4), false);
        addFloating(redPanel, 0, dp(48), false);
        addFloating(bluePanel, 0, getResources().getDisplayMetrics().heightPixels - dp(220), false);
        match.addListener(this);
        lastTick = SystemClock.elapsedRealtime();
        main.post(ticker);
        refresh();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        main.removeCallbacks(ticker);
        match.removeListener(this);
        for (View v : new View[]{controlBar, bluePanel, redPanel, picker}) removeSafely(v);
        super.onDestroy();
    }

    @Override public void onMatchChanged() { refresh(); }

    // ---- foreground notification --------------------------------------------------------

    private void startAsForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Overlay",
                    NotificationManager.IMPORTANCE_LOW));
        }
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

    // ---- UI building --------------------------------------------------------------------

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

        playPauseBtn = button("▶", v -> {
            if (match.isRunning()) match.pause(); else match.start();
        });
        bar.addView(playPauseBtn);
        bar.addView(button("−1s", v -> match.shiftClock(-1)));
        bar.addView(button("+1s", v -> match.shiftClock(1)));
        multBtn = button("auto", v -> match.cycleMultiplier());
        bar.addView(multBtn);
        bar.addView(button("Undo", v -> match.undo()));
        bar.addView(button("Reset", v -> match.reset()));
        bar.addView(button("Rows", v -> {
            showDeckRows = !showDeckRows;
            blueViews.deckRow.setVisibility(showDeckRows ? View.VISIBLE : View.GONE);
            redViews.deckRow.setVisibility(showDeckRows ? View.VISIBLE : View.GONE);
        }));
        bar.addView(button("✕", v -> stopSelf()));

        LinearLayout col = column();
        col.addView(bar);
        statusText = label("", Color.LTGRAY, 10);
        statusText.setVisibility(View.GONE);
        col.addView(statusText);
        controlBar = col;
        makeDraggable(controlBar, grip);
    }

    private View buildPlayerPanel(Match.Side side, PanelViews pv) {
        int color = side == Match.Side.BLUE ? BLUE : RED;
        LinearLayout panel = column();
        GradientDrawable bg = rounded(PANEL_BG, 10);
        bg.setStroke(dp(2), color);
        panel.setBackground(bg);
        panel.setPadding(dp(6), dp(4), dp(6), dp(6));

        // header: name, elixir, bar, -1 / +1
        LinearLayout header = row();
        TextView name = label(side == Match.Side.BLUE ? "● BLUE" : "● RED", color, 13);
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
        panel.addView(header);

        // hand
        LinearLayout handRow = row();
        handRow.setPadding(0, dp(4), 0, dp(2));
        for (int i = 0; i < 4; i++) {
            TextView t = label("?", Color.WHITE, 12);
            t.setGravity(Gravity.CENTER);
            t.setBackground(rounded(Color.argb(255, 40, 40, 56), 6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(62), dp(36));
            lp.rightMargin = dp(3);
            handRow.addView(t, lp);
            pv.hand[i] = t;
        }
        pv.nextText = label("next: ?", Color.LTGRAY, 11);
        pv.nextText.setPadding(dp(4), 0, 0, 0);
        handRow.addView(pv.nextText);
        panel.addView(handRow);

        // known deck row (tap to log a play)
        pv.deckRow = row();
        pv.deckRow.setPadding(0, dp(2), 0, 0);
        panel.addView(pv.deckRow);

        makeDraggable(panel, name);
        return panel;
    }

    private void rebuildDeckRow(Match.Side side, PanelViews pv, List<String> revealed) {
        String key = String.join(",", revealed);
        if (key.equals(pv.deckKey)) return;
        pv.deckKey = key;
        pv.deckRow.removeAllViews();
        for (String id : revealed) {
            CardDb.Card c = CardDb.get(id);
            pv.deckRow.addView(button(c == null ? id : c.shortName(), v -> match.play(side, id)));
        }
        if (revealed.size() < 8) {
            pv.deckRow.addView(button(" + ", v -> openPicker(side)));
        }
    }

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
                TextView b = button(c.name + " (" + costLabel + ")", v -> {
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
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) { fill.run(); }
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
        if (clockText == null) return;
        clockText.setText(match.clockText() + "  x" + match.multiplier());
        playPauseBtn.setText(match.isRunning() ? "❚❚" : "▶");
        int f = match.getForcedMultiplier();
        multBtn.setText(f == 0 ? "auto" : "x" + f);
        String status = CaptureService.running ? CaptureService.status : "";
        statusText.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
        statusText.setText(status);
        refreshPlayer(Match.Side.BLUE, match.blue, blueViews);
        refreshPlayer(Match.Side.RED, match.red, redViews);
    }

    private void refreshPlayer(Match.Side side, PlayerTracker p, PanelViews pv) {
        double e = p.getElixir();
        pv.elixirText.setText(String.format(Locale.US, "%.1f", e));
        pv.elixirBar.setProgress((int) Math.round(e * 10));
        pv.leakText.setText(p.getLeaked() >= 0.5
                ? String.format(Locale.US, "leak %.0f", p.getLeaked()) : "");
        List<String> hand = p.hand();
        for (int i = 0; i < 4; i++) {
            String id = hand.get(i);
            CardDb.Card c = id == null ? null : CardDb.get(id);
            pv.hand[i].setText(c == null ? "?" : c.shortName() + "\n" + costLabel(side, c));
            pv.hand[i].setAlpha(c == null ? 0.5f : 1f);
        }
        String next = p.next();
        CardDb.Card nc = next == null ? null : CardDb.get(next);
        pv.nextText.setText("next: " + (nc == null ? "?" : nc.shortName()));
        rebuildDeckRow(side, pv, p.revealed());
    }

    private String costLabel(Match.Side side, CardDb.Card c) {
        if (c.id.equals(CardDb.MIRROR)) {
            double m = match.costOf(side, c.id);
            return m > 0 ? String.format(Locale.US, "%.0f", m) : "+1";
        }
        return String.valueOf(c.cost);
    }

    // ---- window helpers -----------------------------------------------------------------

    private WindowManager.LayoutParams baseParams(boolean focusable) {
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        int flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        if (!focusable) flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                type, flags, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        return lp;
    }

    private void addFloating(View v, int x, int y, boolean focusable) {
        WindowManager.LayoutParams lp = baseParams(focusable);
        lp.x = x;
        lp.y = y;
        wm.addView(v, lp);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void makeDraggable(View window, View handle) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            int startX, startY;
            float downX, downY;

            @Override public boolean onTouch(View v, MotionEvent ev) {
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) window.getLayoutParams();
                if (lp == null) return false;
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = lp.x; startY = lp.y;
                        downX = ev.getRawX(); downY = ev.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = startX + (int) (ev.getRawX() - downX);
                        lp.y = startY + (int) (ev.getRawY() - downY);
                        wm.updateViewLayout(window, lp);
                        return true;
                }
                return false;
            }
        });
    }

    private void removeSafely(View v) {
        if (v == null || wm == null) return;
        try { wm.removeView(v); } catch (Exception ignored) {}
        if (v == picker) picker = null;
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
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        return t;
    }

    private TextView button(String text, View.OnClickListener l) {
        TextView b = label(text, Color.WHITE, 11);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(6), dp(4), dp(6), dp(4));
        b.setBackground(rounded(Color.argb(255, 55, 55, 75), 6));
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

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
