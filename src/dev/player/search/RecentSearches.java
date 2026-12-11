package dev.player.search;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;

/** The last searches the user made, newest first, kept across restarts. */
public final class RecentSearches {
    private static final int MAX = 12;
    private final SharedPreferences p;

    public RecentSearches(Context c) {
        p = c.getApplicationContext().getSharedPreferences("search", Context.MODE_PRIVATE);
    }

    public List<String> list() {
        ArrayList<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(p.getString("recent", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (Exception ignored) { }
        return out;
    }

    /** Puts a query on top (moving it if it was there already). */
    public void add(String query) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return;
        List<String> l = list();
        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).equalsIgnoreCase(q)) l.remove(i);
        l.add(0, q);
        while (l.size() > MAX) l.remove(l.size() - 1);
        save(l);
    }

    public void remove(String query) {
        List<String> l = list();
        if (l.remove(query)) save(l);
    }

    public void clear() { p.edit().remove("recent").apply(); }

    private void save(List<String> l) {
        JSONArray a = new JSONArray();
        for (String s : l) a.put(s);
        p.edit().putString("recent", a.toString()).apply();
    }
}
