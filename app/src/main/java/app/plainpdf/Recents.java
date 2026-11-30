package app.plainpdf;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Recently opened files, and where you left off in each. */
final class Recents {
    private static final int MAX = 30;
    private static final int MAX_POSITIONS = 300;

    static final class Item {
        final Uri uri;
        final String name;
        final long time;

        Item(Uri uri, String name, long time) {
            this.uri = uri;
            this.name = name;
            this.time = time;
        }
    }

    private Recents() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("recents", Context.MODE_PRIVATE);
    }

    static List<Item> load(Context c) {
        ArrayList<Item> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("items", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Item(Uri.parse(o.getString("u")), o.optString("n", ""), o.optLong("t")));
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    private static void store(Context c, List<Item> items) {
        JSONArray a = new JSONArray();
        try {
            for (Item it : items) {
                a.put(new JSONObject().put("u", it.uri.toString()).put("n", it.name).put("t", it.time));
            }
        } catch (JSONException ignored) {
        }
        prefs(c).edit().putString("items", a.toString()).apply();
    }

    static void add(Context c, Uri uri, String name) {
        List<Item> items = load(c);
        String keep = name;
        for (Iterator<Item> it = items.iterator(); it.hasNext(); ) {
            Item i = it.next();
            if (i.uri.equals(uri)) {
                if (keep == null || keep.isEmpty()) keep = i.name;
                it.remove();
            }
        }
        items.add(0, new Item(uri, keep == null ? "" : keep, System.currentTimeMillis()));
        while (items.size() > MAX) {
            Item dropped = items.remove(items.size() - 1);
            release(c, dropped.uri);
        }
        store(c, items);
    }

    static void remove(Context c, Uri uri) {
        List<Item> items = load(c);
        items.removeIf(i -> i.uri.equals(uri));
        store(c, items);
        release(c, uri);
    }

    private static void release(Context c, Uri uri) {
        try {
            c.getContentResolver().releasePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException ignored) {
        }
    }

    // ---- reading position -----------------------------------------------------

    /** @return {page, fraction} or null */
    static float[] position(Context c, Uri uri) {
        String v = c.getSharedPreferences("positions", Context.MODE_PRIVATE).getString(uri.toString(), null);
        if (v == null) return null;
        String[] p = v.split(":");
        try {
            return new float[]{Integer.parseInt(p[0]), Float.parseFloat(p[1])};
        } catch (RuntimeException e) {
            return null;
        }
    }

    static void savePosition(Context c, Uri uri, int page, float frac) {
        SharedPreferences sp = c.getSharedPreferences("positions", Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = sp.edit();
        Map<String, ?> all = sp.getAll();
        if (all.size() > MAX_POSITIONS) {
            // Forget the oldest third.
            ArrayList<Map.Entry<String, ?>> list = new ArrayList<>(all.entrySet());
            list.sort((a, b) -> Long.compare(time(a.getValue()), time(b.getValue())));
            for (int i = 0; i < list.size() / 3; i++) ed.remove(list.get(i).getKey());
        }
        ed.putString(uri.toString(), page + ":" + frac + ":" + System.currentTimeMillis()).apply();
    }

    private static long time(Object v) {
        try {
            return Long.parseLong(String.valueOf(v).split(":")[2]);
        } catch (RuntimeException e) {
            return 0;
        }
    }
}
