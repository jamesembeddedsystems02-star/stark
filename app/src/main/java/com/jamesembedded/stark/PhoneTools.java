package com.jamesembedded.stark;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.provider.AlarmClock;
import android.provider.CalendarContract;

import com.jamesembedded.stark.core.Agent;
import com.jamesembedded.stark.core.LlmClient;
import com.jamesembedded.stark.core.ToolSpecs;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Carries out the tools in ToolSpecs. Runs on the agent's worker thread. */
final class PhoneTools implements Agent.Tools {
    private final Activity activity;
    private final SharedPreferences notes;

    PhoneTools(Activity a) {
        activity = a;
        notes = a.getSharedPreferences("notes", Context.MODE_PRIVATE);
    }

    @Override public JSONArray specs() throws JSONException { return ToolSpecs.all(); }

    @Override public String run(String name, JSONObject a) {
        try {
            return dispatch(name, a);
        } catch (ActivityNotFoundException e) {
            return Agent.error("No app on this phone can do that.");
        } catch (Exception e) {
            return Agent.error(e.getMessage() == null ? "That did not work." : e.getMessage());
        }
    }

    private String dispatch(String name, JSONObject a) throws Exception {
        switch (name) {
            case "set_alarm": return setAlarm(a);
            case "set_timer": return setTimer(a);
            case "open_app": return openApp(need(a, "name"));
            case "open_url": return openUrl(need(a, "url"));
            case "web_search":
                start(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(need(a, "query")))));
                return ok("Search opened in the browser. You cannot see the results.");
            case "wikipedia": return wikipedia(need(a, "query"));
            case "get_weather": return weather(need(a, "city"));
            case "get_battery": return battery();
            case "flashlight": return flashlight(a.getBoolean("on"));
            case "set_volume": return volume(range(a, "percent", 0, 100));
            case "save_note": return saveNote(need(a, "text"));
            case "list_notes": return new JSONObject().put("notes", numbered(readNotes())).toString();
            case "delete_note": return deleteNote(a.getInt("number"));
            case "add_calendar_event": return calendar(a);
            case "compose_sms": {
                Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(LlmClient.str(a, "number"))));
                i.putExtra("sms_body", need(a, "text"));
                start(i);
                return ok("Message opened but NOT sent. The user must press send.");
            }
            case "dial":
                start(new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(need(a, "number")))));
                return ok("Dialler opened but NOT calling. The user must press call.");
            case "open_map":
                start(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(need(a, "place")))));
                return ok("Map opened.");
            default: return Agent.error("Unknown tool: " + name);
        }
    }

    // ---- clock and calendar

    private String setAlarm(JSONObject a) throws Exception {
        int h = range(a, "hour", 0, 23);
        int m = range(a, "minute", 0, 59);
        Intent i = new Intent(AlarmClock.ACTION_SET_ALARM);
        i.putExtra(AlarmClock.EXTRA_HOUR, h);
        i.putExtra(AlarmClock.EXTRA_MINUTES, m);
        i.putExtra(AlarmClock.EXTRA_MESSAGE, LlmClient.str(a, "label"));
        i.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
        start(i);
        return ok(String.format(Locale.US, "Alarm request for %02d:%02d passed to the clock app.", h, m));
    }

    private String setTimer(JSONObject a) throws Exception {
        int s = range(a, "seconds", 1, 86400);
        Intent i = new Intent(AlarmClock.ACTION_SET_TIMER);
        i.putExtra(AlarmClock.EXTRA_LENGTH, s);
        i.putExtra(AlarmClock.EXTRA_MESSAGE, LlmClient.str(a, "label"));
        i.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
        start(i);
        return ok("Timer request for " + s + " seconds passed to the clock app.");
    }

    private String calendar(JSONObject a) throws Exception {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        f.setLenient(false);
        Date d;
        try {
            d = f.parse(need(a, "start").replace('T', ' '));
        } catch (java.text.ParseException e) {
            return Agent.error("start must look like 2027-01-31 09:30");
        }
        int minutes = a.has("minutes") && !a.isNull("minutes") ? range(a, "minutes", 1, 100000) : 60;
        Intent i = new Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI);
        i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, d.getTime());
        i.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, d.getTime() + minutes * 60000L);
        i.putExtra(CalendarContract.Events.TITLE, need(a, "title"));
        i.putExtra(CalendarContract.Events.EVENT_LOCATION, LlmClient.str(a, "location"));
        start(i);
        return ok("Calendar opened but NOT saved. The user must press save.");
    }

    // ---- apps and links

    private String openApp(String wanted) throws Exception {
        String w = wanted.toLowerCase(Locale.ROOT);
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        ResolveInfo best = null;
        String bestLabel = "";
        int bestScore = 0;
        for (ResolveInfo r : activity.getPackageManager().queryIntentActivities(q, 0)) {
            String label = String.valueOf(r.loadLabel(activity.getPackageManager()));
            String l = label.toLowerCase(Locale.ROOT);
            int score = l.equals(w) ? 3 : l.startsWith(w) ? 2 : l.contains(w) ? 1 : 0;
            if (score > bestScore) { best = r; bestScore = score; bestLabel = label; }
        }
        if (best == null) return Agent.error("No installed app matches " + wanted);
        Intent i = activity.getPackageManager().getLaunchIntentForPackage(best.activityInfo.packageName);
        if (i == null) return Agent.error("That app can't be opened.");
        start(i);
        return ok("Opened " + bestLabel);
    }

    private String openUrl(String url) throws Exception {
        Uri u = Uri.parse(url);
        String scheme = String.valueOf(u.getScheme()).toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) return Agent.error("Only web addresses can be opened.");
        if (!confirm("Open this page?", url)) return Agent.error("The user said no.");
        start(new Intent(Intent.ACTION_VIEW, u));
        return ok("Page opened.");
    }

    // ---- phone state

    private String battery() throws Exception {
        BatteryManager b = (BatteryManager) activity.getSystemService(Context.BATTERY_SERVICE);
        return new JSONObject().put("percent", b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
                .put("charging", b.isCharging()).toString();
    }

    private String flashlight(boolean on) throws Exception {
        CameraManager cm = (CameraManager) activity.getSystemService(Context.CAMERA_SERVICE);
        for (String id : cm.getCameraIdList()) {
            if (Boolean.TRUE.equals(cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) {
                cm.setTorchMode(id, on);
                return ok(on ? "Flashlight on." : "Flashlight off.");
            }
        }
        return Agent.error("This phone has no flashlight.");
    }

    private String volume(int percent) throws Exception {
        AudioManager am = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(max * percent / 100f), AudioManager.FLAG_SHOW_UI);
        return ok("Media volume set to " + percent + "%.");
    }

    // ---- notes

    private JSONArray readNotes() {
        try {
            return new JSONArray(notes.getString("all", "[]"));
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    private static JSONArray numbered(JSONArray all) throws JSONException {
        JSONArray out = new JSONArray();
        for (int i = 0; i < all.length(); i++) out.put(new JSONObject().put("number", i + 1).put("text", all.getString(i)));
        return out;
    }

    private String saveNote(String text) throws Exception {
        notes.edit().putString("all", readNotes().put(text).toString()).apply();
        return ok("Note saved on this phone.");
    }

    private String deleteNote(int number) throws Exception {
        JSONArray all = readNotes();
        if (number < 1 || number > all.length()) return Agent.error("There is no note " + number);
        if (!confirm("Delete this note?", all.getString(number - 1))) return Agent.error("The user said no.");
        all.remove(number - 1);
        notes.edit().putString("all", all.toString()).apply();
        return ok("Note deleted.");
    }

    // ---- lookups

    private String wikipedia(String q) throws Exception {
        JSONObject r = new JSONObject(get("https://en.wikipedia.org/w/api.php?action=query&format=json&generator=search&gsrlimit=3"
                + "&prop=extracts&exintro=1&explaintext=1&exlimit=3&exchars=900&gsrsearch=" + URLEncoder.encode(q, "UTF-8")));
        JSONObject query = r.optJSONObject("query");
        JSONObject pages = query == null ? null : query.optJSONObject("pages");
        if (pages == null) return Agent.error("Wikipedia has nothing on that.");
        JSONArray out = new JSONArray();
        java.util.Iterator<String> it = pages.keys();
        while (it.hasNext()) {
            JSONObject p = pages.getJSONObject(it.next());
            out.put(new JSONObject().put("title", LlmClient.str(p, "title")).put("extract", LlmClient.str(p, "extract")));
        }
        return new JSONObject().put("articles", out).toString();
    }

    private String weather(String city) throws Exception {
        JSONArray found = new JSONObject(get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + URLEncoder.encode(city, "UTF-8"))).optJSONArray("results");
        if (found == null || found.length() == 0) return Agent.error("No city called " + city);
        JSONObject p = found.getJSONObject(0);
        JSONObject w = new JSONObject(get("https://api.open-meteo.com/v1/forecast?timezone=auto&forecast_days=3"
                + "&latitude=" + p.getDouble("latitude") + "&longitude=" + p.getDouble("longitude")
                + "&current=temperature_2m,apparent_temperature,relative_humidity_2m,precipitation,weather_code,wind_speed_10m"
                + "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code"));
        JSONObject now = w.getJSONObject("current");
        now.put("sky", sky(now.optInt("weather_code", -1)));
        JSONObject daily = w.getJSONObject("daily");
        JSONArray codes = daily.getJSONArray("weather_code");
        JSONArray skies = new JSONArray();
        for (int i = 0; i < codes.length(); i++) skies.put(sky(codes.optInt(i, -1)));
        daily.put("sky", skies);
        return new JSONObject().put("place", LlmClient.str(p, "name") + ", " + LlmClient.str(p, "country"))
                .put("units", "Celsius, km/h, mm, percent").put("current", now).put("daily", daily).toString();
    }

    private static String sky(int c) { // WMO weather codes
        if (c < 0) return "unknown";
        if (c == 0) return "clear";
        if (c <= 3) return "partly cloudy to overcast";
        if (c <= 48) return "fog";
        if (c <= 57) return "drizzle";
        if (c <= 67) return "rain";
        if (c <= 77) return "snow";
        if (c <= 82) return "rain showers";
        if (c <= 86) return "snow showers";
        return "thunderstorm";
    }

    private static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", "StarkAssistant/1.0 (github.com/jamesembeddedsystems02-star/stark)");
            if (c.getResponseCode() != 200) throw new IOException("The lookup service answered with error " + c.getResponseCode());
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0 && out.size() < 500000) out.write(b, 0, n);
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    // ---- helpers

    private void start(Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(i);
    }

    private static String need(JSONObject a, String key) {
        String s = LlmClient.str(a, key).trim();
        if (s.isEmpty()) throw new IllegalArgumentException("Missing " + key);
        return s;
    }

    private static int range(JSONObject a, String key, int lo, int hi) throws JSONException {
        int v = a.getInt(key);
        if (v < lo || v > hi) throw new IllegalArgumentException(key + " must be between " + lo + " and " + hi);
        return v;
    }

    private static String ok(String s) throws JSONException { return new JSONObject().put("result", s).toString(); }

    /** Blocks the worker until the user answers. No answer within a minute counts as no. */
    private boolean confirm(final String title, final String detail) throws InterruptedException {
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicBoolean yes = new AtomicBoolean();
        final AlertDialog[] shown = new AlertDialog[1];
        activity.runOnUiThread(new Runnable() {
            @Override public void run() {
                if (activity.isFinishing() || activity.isDestroyed()) { done.countDown(); return; }
                shown[0] = new AlertDialog.Builder(activity).setTitle(title).setMessage(detail)
                        .setPositiveButton("Yes", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) { yes.set(true); }
                        })
                        .setNegativeButton("No", null)
                        .setOnDismissListener(new DialogInterface.OnDismissListener() {
                            @Override public void onDismiss(DialogInterface d) { done.countDown(); }
                        }).show();
            }
        });
        try {
            if (done.await(60, TimeUnit.SECONDS)) return yes.get();
            return false;
        } finally {
            activity.runOnUiThread(new Runnable() {
                @Override public void run() { if (shown[0] != null && shown[0].isShowing() && !activity.isDestroyed()) shown[0].dismiss(); }
            });
        }
    }
}
