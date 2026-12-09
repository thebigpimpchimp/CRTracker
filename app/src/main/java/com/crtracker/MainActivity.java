package com.crtracker;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.crtracker.engine.CardDb;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** Setup screen: permissions, start/stop, template import and detector settings. */
public class MainActivity extends Activity {

    private static final int REQ_CAPTURE = 10;
    private static final int REQ_IMPORT = 11;

    private TextView statusView, templatesView;
    private EditText threshold, captureWidth, templateScale, riverY, arenaTop, arenaBottom, fps;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        new Prefs(this).applyCostOverrides();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);

        root.addView(text("CR Spectator Tracker", 22));
        root.addView(text("Tracks both players' hands and elixir while you spectate. "
                + "Tap a card on a player's panel when they play it, or turn on screen reading "
                + "to log plays automatically.", 14));
        statusView = text("", 14);
        root.addView(statusView);

        root.addView(button("1. Allow drawing over other apps", v ->
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())))));
        root.addView(button("2. Start overlay", v -> startOverlay()));
        root.addView(button("Stop overlay", v -> stopService(new Intent(this, OverlayService.class))));
        root.addView(text("Drag a panel by its title, resize it with the ⤡ corner, and use the "
                + "Blue / Red buttons on the control bar to hide or show each player. "
                + "« shrinks the control bar to just the clock.", 13));
        root.addView(button("Reset overlay layout (positions, sizes, hidden panels)", v -> {
            boolean wasRunning = OverlayService.running;
            stopService(new Intent(this, OverlayService.class));
            getSharedPreferences("overlay", MODE_PRIVATE).edit().clear().apply();
            if (wasRunning) statusView.postDelayed(this::startOverlay, 300);
            toast("Overlay layout reset");
        }));

        root.addView(header("Screen reading (automatic tracking)"));
        root.addView(text("Screen reading logs cards and abilities as they're played, adjusts "
                + "elixir straight away, and starts, syncs and stops the tracker by itself. "
                + "It recognises what you teach it:", 13));
        root.addView(text("1. Tap \"3. Start screen reading\" below and allow screen capture.\n"
                + "2. Spectate a match. Right after a card or ability is used, tap Snap on the "
                + "overlay. The last ~2.5 s of the screen open.\n"
                + "3. Step to the frame where the icon that pops up is clearest, tap it, fit "
                + "the box snugly, tap Save as… and pick the card.\n"
                + "4. Do the same once for each match event: the screen at battle start (box "
                + "the 3:00 timer), the 2x elixir banner, overtime, 3x elixir, and the end "
                + "screen. With \"Match start\" taught, the tracker resets and starts on its "
                + "own. Without it, it starts at the first card it sees.\n"
                + "Each card only needs teaching once; teach a second picture of a card if it "
                + "is sometimes missed.", 13));
        root.addView(button("3. Start screen reading", v -> {
            if (!OverlayService.running) startOverlay();
            MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
        }));
        root.addView(button("Stop screen reading", v -> stopService(new Intent(this, CaptureService.class))));
        templatesView = text("", 12);
        root.addView(templatesView);
        root.addView(button("Import pictures from Gallery instead", v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("image/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, REQ_IMPORT);
        }));
        root.addView(button("Delete everything taught", v -> {
            File[] fs = CaptureService.templateDir(this).listFiles();
            if (fs != null) for (File f : fs) //noinspection ResultOfMethodCallIgnored
                f.delete();
            CaptureService.reloadTemplates();
            refresh();
        }));

        root.addView(header("Elixir costs"));
        root.addView(text("Change a cost after a balance update, or add a new Hero's ability. "
                + "One per line, e.g.\nhog_rider=5\nability_hero_valkyrie=2\n"
                + "Abilities are named ability_ + the card, e.g. ability_archer_queen.", 13));
        EditText costs = new EditText(this);
        costs.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        costs.setMinLines(2);
        costs.setText(new Prefs(this).costOverrides());
        root.addView(costs);
        root.addView(button("Save costs", v -> {
            List<String> bad = new Prefs(this).setCostOverrides(costs.getText().toString());
            toast(bad.isEmpty() ? "Costs saved" : "Saved, but didn't understand: " + bad);
        }));

        root.addView(header("Detector settings"));
        Prefs p = new Prefs(this);
        threshold = field(root, "Match threshold (0.6–0.95, higher = stricter)", p.threshold());
        captureWidth = field(root, "Capture width px (bigger = sharper but slower)", p.captureWidth());
        templateScale = field(root, "Template scale (1.0 if crops are from this phone)", p.templateScale());
        riverY = field(root, "River position (fraction of screen height)", p.riverY());
        arenaTop = field(root, "Arena top (fraction)", p.arenaTop());
        arenaBottom = field(root, "Arena bottom (fraction)", p.arenaBottom());
        fps = field(root, "Frames per second to check", p.captureFps());
        root.addView(button("Save settings (restart screen reading to apply)", v -> {
            try {
                new Prefs(this).save(f(threshold), (int) f(captureWidth), f(templateScale),
                        f(riverY), f(arenaTop), f(arenaBottom), (int) f(fps));
                toast("Saved");
            } catch (NumberFormatException e) {
                toast("Check the numbers");
            }
        }));

        root.addView(header("Fair play"));
        root.addView(text("Use this for spectating only. Supercell bans elixir/card trackers "
                + "used in your own matches.", 12));

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        boolean overlayOk = Settings.canDrawOverlays(this);
        statusView.setText("Overlay permission: " + (overlayOk ? "yes" : "NO — tap step 1")
                + "\nOverlay: " + (OverlayService.running ? "running" : "stopped")
                + "\nScreen reading: " + (CaptureService.running ? "running" : "stopped"));
        File[] fs = CaptureService.templateDir(this).listFiles();
        java.util.TreeMap<String, Integer> taught = new java.util.TreeMap<>();
        if (fs != null) for (File f : fs) {
            String id = CardDb.idFromFileName(f.getName());
            if (id == null) continue;
            String label = CardDb.isEvent(id) ? CardDb.EVENTS.get(id) : CardDb.get(id).name;
            taught.merge(label, 1, Integer::sum);
        }
        if (taught.isEmpty()) {
            templatesView.setText("Nothing taught yet.");
        } else {
            StringBuilder sb = new StringBuilder("Taught (" + taught.size() + "): ");
            for (java.util.Map.Entry<String, Integer> e : taught.entrySet()) {
                sb.append(e.getKey());
                if (e.getValue() > 1) sb.append(" ×").append(e.getValue());
                sb.append(", ");
            }
            templatesView.setText(sb.substring(0, sb.length() - 2));
        }
    }

    private void startOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            toast("Allow drawing over other apps first (step 1)");
            return;
        }
        startForegroundService(new Intent(this, OverlayService.class));
        statusView.postDelayed(this::refresh, 300);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CAPTURE) {
            if (resultCode != RESULT_OK || data == null) {
                toast("Screen reading not allowed");
                return;
            }
            Intent i = new Intent(this, CaptureService.class)
                    .putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                    .putExtra(CaptureService.EXTRA_DATA, data);
            startForegroundService(i);
            statusView.postDelayed(this::refresh, 500);
        } else if (requestCode == REQ_IMPORT && resultCode == RESULT_OK && data != null) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                for (int k = 0; k < data.getClipData().getItemCount(); k++)
                    uris.add(data.getClipData().getItemAt(k).getUri());
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            List<String> bad = new ArrayList<>();
            int ok = 0;
            for (Uri u : uris) {
                String name = displayName(u);
                String id = name == null ? null : CardDb.idFromFileName(name);
                if (id == null) { bad.add(String.valueOf(name)); continue; }
                String outName = name.toLowerCase().replace(" ", "_");
                if (!outName.endsWith(".png")) outName = outName.replaceAll("\\.[a-z]+$", "") + ".png";
                if (copy(u, new File(CaptureService.templateDir(this), outName))) ok++;
            }
            toast("Imported " + ok + (bad.isEmpty() ? "" : ". Unknown card names: " + bad));
            refresh();
        }
    }

    private boolean copy(Uri from, File to) {
        try (InputStream in = getContentResolver().openInputStream(from)) {
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeStream(in);
            if (b == null) return false;
            try (OutputStream out = new FileOutputStream(to)) {
                return b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
            }
        } catch (Exception e) {
            return false;
        }
    }

    private String displayName(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        return u.getLastPathSegment();
    }

    // ---- small UI helpers ---------------------------------------------------------------

    private EditText field(LinearLayout root, String label, Number value) {
        root.addView(text(label, 12));
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setText(String.valueOf(value));
        root.addView(e);
        return e;
    }

    private float f(EditText e) { return Float.parseFloat(e.getText().toString().trim()); }

    private TextView text(String s, float sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private TextView header(String s) {
        TextView t = text(s, 17);
        t.setPadding(0, dp(18), 0, dp(4));
        t.setTextColor(Color.rgb(120, 170, 255));
        return t;
    }

    private Button button(String s, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
