package dev.player.fx;

import android.content.Context;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import dev.player.ui.Icons;
import dev.player.ui.Palette;
import dev.player.ui.Ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen search list of AutoEq headphone models. Picking one downloads its correction and puts
 * it under the EQ of the profile being edited. "None" removes it. Shows a short line when offline.
 */
final class HeadphonePicker extends FrameLayout {
    private static final int MAX_ROWS = 400;

    private final Eq eq;
    private final Runnable onClose;
    private final EditText search;
    private final TextView status;
    private final ListView list;
    private final Adapter adapter = new Adapter();
    private List<AutoEq.Model> all = new ArrayList<>();
    private final ArrayList<AutoEq.Model> shown = new ArrayList<>();
    private boolean busy;

    HeadphonePicker(Context c, Runnable onClose) {
        super(c);
        this.eq = Eq.get(c);
        this.onClose = onClose;
        setBackgroundColor(Palette.get(c).background);
        setClickable(true);

        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        addView(root, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout header = new LinearLayout(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dpi(6), 0, Ui.dpi(14), 0);
        ImageView back = new ImageView(c);
        back.setImageDrawable(Icons.make(c, Icons.BACK, Ui.TEXT_PRIMARY, 24));
        back.setScaleType(ImageView.ScaleType.CENTER);
        back.setBackground(FxStyle.pressable(null, 24));
        back.setContentDescription("Back");
        back.setOnClickListener(v -> close());
        header.addView(back, new LinearLayout.LayoutParams(Ui.dpi(48), Ui.dpi(48)));
        LinearLayout titles = new LinearLayout(c);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Ui.dpi(4), 0, 0, 0);
        TextView title = FxStyle.text(c, 22, Ui.TEXT_PRIMARY, true);
        title.setText("Headphones");
        titles.addView(title);
        TextView sub = FxStyle.text(c, 13, Ui.TEXT_SECONDARY, false);
        sub.setText("For " + AudioOutputs.label(eq.editingProfile()) + "  ·  AutoEq corrections");
        sub.setPadding(0, Ui.dpi(5), 0, 0);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(sub);
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(72)));

        search = new EditText(c);
        search.setSingleLine(true);
        search.setHint("Search headphones");
        search.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        search.setTextColor(Ui.TEXT_PRIMARY);
        search.setHintTextColor(Ui.TEXT_DISABLED);
        search.setBackground(FxStyle.round(FxStyle.CARD_HI, 22));
        search.setPadding(Ui.dpi(18), 0, Ui.dpi(18), 0);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setCompoundDrawablesRelativeWithIntrinsicBounds(Icons.make(c, Icons.SEARCH, Ui.TEXT_META, 18), null, null, null);
        search.setCompoundDrawablePadding(Ui.dpi(10));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int d) { }
            @Override public void afterTextChanged(Editable s) { filter(); }
        });
        search.setOnEditorActionListener((v, id, ev) -> { hideKeyboard(); return true; });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(44));
        slp.setMargins(Ui.dpi(16), Ui.dpi(4), Ui.dpi(16), Ui.dpi(8));
        root.addView(search, slp);

        status = FxStyle.text(c, 14, Ui.TEXT_SECONDARY, false);
        status.setPadding(Ui.dpi(24), Ui.dpi(10), Ui.dpi(24), Ui.dpi(10));
        status.setLineSpacing(Ui.dp(3), 1f);
        root.addView(status);

        list = new ListView(c);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setClipToPadding(false);
        list.setPadding(Ui.dpi(8), 0, Ui.dpi(8), Ui.dpi(16));
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> pick(pos));
        list.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(android.widget.AbsListView v, int s) { if (s != SCROLL_STATE_IDLE) hideKeyboard(); }
            @Override public void onScroll(android.widget.AbsListView v, int a, int b, int t) { }
        });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        load();
    }

    /** Top and bottom padding for the system bars. */
    void setInsets(int top, int bottom) { getChildAt(0).setPadding(0, top, 0, bottom); }

    boolean onBack() { close(); return true; }

    private void close() {
        hideKeyboard();
        if (onClose != null) onClose.run();
    }

    private void load() {
        showStatus("Loading the headphone list…", false);
        AutoEq.index(getContext(), models -> {
            all = models;
            filter();
        }, err -> {
            all = new ArrayList<>();
            filter();
            showStatus(err + "\nTap here to try again.", true);
        });
    }

    private void showStatus(String s, boolean retry) {
        status.setText(s);
        status.setVisibility(s == null ? GONE : VISIBLE);
        status.setTextColor(retry ? FxStyle.DANGER : Ui.TEXT_SECONDARY);
        status.setOnClickListener(retry ? v -> load() : null);
    }

    private void filter() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        String[] words = q.isEmpty() ? new String[0] : q.split("\\s+");
        shown.clear();
        shown.add(null);    // "None" row
        int total = 0;
        for (AutoEq.Model m : all) {
            boolean ok = true;
            for (String w : words) if (!m.lower.contains(w) && !m.source.toLowerCase(Locale.ROOT).contains(w)) { ok = false; break; }
            if (!ok) continue;
            total++;
            if (shown.size() <= MAX_ROWS) shown.add(m);
        }
        adapter.notifyDataSetChanged();
        if (!all.isEmpty()) {
            if (total == 0) showStatus("No headphones match “" + q + "”.", false);
            else if (total > MAX_ROWS) showStatus(total + " models. Type to narrow it down.", false);
            else showStatus(null, false);
        }
    }

    private void pick(int pos) {
        if (busy || pos < 0 || pos >= shown.size()) return;
        AutoEq.Model m = shown.get(pos);
        hideKeyboard();
        if (m == null) {
            eq.setHeadphone(null, null, null);
            toast("Headphone correction off");
            close();
            return;
        }
        busy = true;
        showStatus("Getting the correction for " + m.name + "…", false);
        AutoEq.curve(getContext(), m, curve -> {
            busy = false;
            if (!isAttachedToWindow()) return;
            eq.setHeadphone(m.name, m.path, curve);
            if (!eq.isEnabled()) eq.setEnabled(true);
            toast(m.name + " correction on");
            close();
        }, err -> {
            busy = false;
            showStatus(err, false);
            status.setTextColor(FxStyle.DANGER);
        });
    }

    private void hideKeyboard() {
        InputMethodManager im = getContext().getSystemService(InputMethodManager.class);
        if (im != null) im.hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.clearFocus();
    }

    private void toast(String s) { android.widget.Toast.makeText(getContext(), s, android.widget.Toast.LENGTH_SHORT).show(); }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View v, ViewGroup parent) {
            Context c = parent.getContext();
            LinearLayout row = (LinearLayout) v;
            if (row == null) {
                row = new LinearLayout(c);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(Ui.dpi(56));
                row.setPadding(Ui.dpi(16), Ui.dpi(8), Ui.dpi(16), Ui.dpi(8));
                TextView name = FxStyle.text(c, 15, Ui.TEXT_PRIMARY, false);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(name);
                TextView src = FxStyle.text(c, 12, Ui.TEXT_META, false);
                src.setSingleLine(true);
                src.setEllipsize(TextUtils.TruncateAt.END);
                src.setPadding(0, Ui.dpi(5), 0, 0);
                row.addView(src);
            }
            AutoEq.Model m = shown.get(i);
            TextView name = (TextView) row.getChildAt(0), src = (TextView) row.getChildAt(1);
            boolean chosen = m == null ? eq.headphone().isEmpty() : m.path.equals(eq.headphonePath());
            name.setText(m == null ? "None" : m.name);
            name.setTextColor(chosen ? FxStyle.ACCENT : Ui.TEXT_PRIMARY);
            src.setText(m == null ? "No headphone correction" : "Measured by " + m.source);
            row.setBackground(FxStyle.pressable(chosen ? FxStyle.round(FxStyle.CARD_HI, 14) : null, 14));
            return row;
        }
    }
}
