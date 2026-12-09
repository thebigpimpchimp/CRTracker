package com.crtracker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.crtracker.engine.CardDb;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Teaching screen. Shows the last couple of seconds of the screen (grabbed when Snap was
 * tapped). Step through the frames, tap the card icon / ability icon / match-event graphic
 * to put the box on it, size the box, then "Save as…" and pick what it is. The crop is saved
 * at capture resolution, so screen reading recognises it from then on.
 */
public class SnapActivity extends Activity {

    /** Frames handed over by the overlay when Snap was tapped. */
    static List<CaptureService.Frame> pending;

    private List<CaptureService.Frame> frames;
    private int index;
    private CropView crop;
    private TextView frameLabel, info;
    private SharedPreferences sp;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        frames = pending != null ? pending : CaptureService.snapshot();
        pending = null;
        sp = getSharedPreferences("snap", MODE_PRIVATE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        int pad = dp(6);
        root.setPadding(pad, pad, pad, pad);

        if (frames.isEmpty()) {
            TextView t = text("No frames yet. Start screen reading in the app, then tap Snap "
                    + "on the overlay just after a card is played.");
            root.addView(t);
            root.addView(button("Back", v -> finish()));
            setContentView(root);
            return;
        }
        index = frames.size() - 1;

        info = text("Find the frame where the icon is clearest, tap it to place the box, "
                + "adjust the box to fit snugly, then Save as.");
        root.addView(info);

        LinearLayout nav = row();
        nav.addView(button("◀ Earlier", v -> showFrame(index - 1)));
        frameLabel = text("");
        frameLabel.setPadding(dp(8), 0, dp(8), 0);
        nav.addView(frameLabel);
        nav.addView(button("Later ▶", v -> showFrame(index + 1)));
        root.addView(nav);

        crop = new CropView(this);
        crop.boxW = sp.getInt("boxW", 24);
        crop.boxH = sp.getInt("boxH", 28);
        root.addView(crop, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout size = row();
        size.addView(button("W−", v -> resize(-2, 0)));
        size.addView(button("W+", v -> resize(2, 0)));
        size.addView(button("H−", v -> resize(0, -2)));
        size.addView(button("H+", v -> resize(0, 2)));
        root.addView(size);
        LinearLayout actions = row();
        actions.addView(button("Save as…", v -> chooseLabel()));
        actions.addView(button("Done", v -> finish()));
        root.addView(actions);

        setContentView(root);
        showFrame(index);
    }

    @Override
    protected void onResume() {
        super.onResume();
        OverlayService.setTemporarilyHidden(true);    // don't cover the frames
    }

    @Override
    protected void onPause() {
        OverlayService.setTemporarilyHidden(false);
        super.onPause();
    }

    private void showFrame(int i) {
        if (i < 0 || i >= frames.size()) return;
        index = i;
        CaptureService.Frame f = frames.get(i);
        crop.setFrame(f);
        long ago = frames.get(frames.size() - 1).timeMs - f.timeMs;
        frameLabel.setText(String.format(Locale.US, "Frame %d/%d  (−%.1fs)", i + 1, frames.size(), ago / 1000f));
    }

    private void resize(int dw, int dh) {
        crop.boxW = Math.max(6, Math.min(crop.frameW() / 2, crop.boxW + dw));
        crop.boxH = Math.max(6, Math.min(crop.frameH() / 3, crop.boxH + dh));
        sp.edit().putInt("boxW", crop.boxW).putInt("boxH", crop.boxH).apply();
        crop.invalidate();
    }

    // ---- choose what the crop is ---------------------------------------------------------

    private static final class Choice {
        final String id, label;
        Choice(String id, String label) { this.id = id; this.label = label; }
        @Override public String toString() { return label; }
    }

    private void chooseLabel() {
        if (!crop.hasBox()) {
            toast("Tap the icon first to place the box");
            return;
        }
        List<Choice> all = new ArrayList<>();
        for (Map.Entry<String, String> e : CardDb.EVENTS.entrySet()) all.add(new Choice(e.getKey(), e.getValue()));
        for (CardDb.Card c : CardDb.all()) {
            all.add(new Choice(c.id, c.ability ? "⚡ " + c.name + " – " + c.cost
                    : c.name + " – " + (c.id.equals(CardDb.MIRROR) ? "+1" : String.valueOf(c.cost))));
        }

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        EditText search = new EditText(this);
        search.setHint("Search card, ability or event…");
        search.setSingleLine(true);
        box.addView(search);
        ListView list = new ListView(this);
        ArrayAdapter<Choice> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>(all));
        list.setAdapter(adapter);
        box.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(380)));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("What is in the box?")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .create();
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence q, int a, int b, int c) {}
            public void onTextChanged(CharSequence q, int a, int b, int c) {}
            public void afterTextChanged(Editable e) {
                String q = e.toString().trim().toLowerCase(Locale.ROOT);
                adapter.clear();
                for (Choice ch : all) if (q.isEmpty() || ch.label.toLowerCase(Locale.ROOT).contains(q)) adapter.add(ch);
                adapter.notifyDataSetChanged();
            }
        });
        list.setOnItemClickListener((parent, view, position, idv) -> {
            Choice ch = adapter.getItem(position);
            dialog.dismiss();
            if (ch != null) save(ch);
        });
        dialog.show();
    }

    private void save(Choice ch) {
        CaptureService.Frame f = frames.get(index);
        Rect r = crop.boxInFrame();
        int[] px = new int[r.width() * r.height()];
        for (int y = 0; y < r.height(); y++)
            System.arraycopy(f.argb, (r.top + y) * f.w + r.left, px, y * r.width(), r.width());
        Bitmap b = Bitmap.createBitmap(px, r.width(), r.height(), Bitmap.Config.ARGB_8888);
        String name = ch.id + "__cw" + f.w + "_" + (System.currentTimeMillis() % 1000000) + ".png";
        File out = new File(CaptureService.templateDir(this), name);
        try (FileOutputStream os = new FileOutputStream(out)) {
            b.compress(Bitmap.CompressFormat.PNG, 100, os);
        } catch (Exception e) {
            toast("Couldn't save: " + e.getMessage());
            return;
        }
        CaptureService.reloadTemplates();
        int count = 0;
        File[] all = CaptureService.templateDir(this).listFiles();
        if (all != null) for (File x : all) if (ch.id.equals(CardDb.idFromFileName(x.getName()))) count++;
        toast("Saved " + ch.label + " (" + count + " picture" + (count == 1 ? "" : "s") + " of it)");
        info.setText("Saved " + ch.label + ". Box another thing in these frames, or tap Done.");
    }

    // ---- the frame view with the box -----------------------------------------------------

    /** Draws a frame scaled to fit, the crop box, and a zoomed preview of the box. */
    private static final class CropView extends View {
        private Bitmap bmp;
        private int fw = 1, fh = 1;
        int boxW = 24, boxH = 28;
        private int cx = -1, cy = -1;               // box centre in frame pixels
        private final Paint pixel = new Paint();
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF dst = new RectF();

        CropView(Context c) {
            super(c);
            pixel.setFilterBitmap(false);            // crisp pixels when zoomed
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(Color.YELLOW);
            stroke.setStrokeWidth(3);
        }

        void setFrame(CaptureService.Frame f) {
            bmp = Bitmap.createBitmap(f.argb, f.w, f.h, Bitmap.Config.ARGB_8888);
            fw = f.w;
            fh = f.h;
            invalidate();
        }

        int frameW() { return fw; }
        int frameH() { return fh; }
        boolean hasBox() { return cx >= 0; }

        Rect boxInFrame() {
            int left = Math.max(0, Math.min(fw - boxW, cx - boxW / 2));
            int top = Math.max(0, Math.min(fh - boxH, cy - boxH / 2));
            return new Rect(left, top, left + boxW, top + boxH);
        }

        private float scale() {
            return Math.min(getWidth() / (float) fw, getHeight() / (float) fh);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (bmp == null) return;
            float s = scale();
            float ox = (getWidth() - fw * s) / 2f;
            dst.set(ox, 0, ox + fw * s, fh * s);
            canvas.drawBitmap(bmp, null, dst, pixel);
            if (!hasBox()) return;
            Rect r = boxInFrame();
            canvas.drawRect(ox + r.left * s, r.top * s, ox + r.right * s, r.bottom * s, stroke);
            // zoomed preview in the top corner on the side away from the box
            float zoom = Math.min(getWidth() * 0.35f / boxW, getHeight() * 0.25f / boxH);
            float pw = boxW * zoom, ph = boxH * zoom;
            float px = r.centerX() * s + ox > getWidth() / 2f ? 8 : getWidth() - pw - 8;
            RectF p = new RectF(px, 8, px + pw, 8 + ph);
            canvas.drawBitmap(bmp, r, p, pixel);
            canvas.drawRect(p, stroke);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (bmp == null) return false;
            float s = scale();
            float ox = (getWidth() - fw * s) / 2f;
            cx = Math.round((e.getX() - ox) / s);
            cy = Math.round(e.getY() / s);
            cx = Math.max(0, Math.min(fw - 1, cx));
            cy = Math.max(0, Math.min(fh - 1, cy));
            invalidate();
            return true;
        }
    }

    // ---- helpers --------------------------------------------------------------------------

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(android.view.Gravity.CENTER_VERTICAL);
        return l;
    }

    private TextView text(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        return t;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setOnClickListener(l);
        return b;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
