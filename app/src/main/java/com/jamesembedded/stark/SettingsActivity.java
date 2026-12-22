package com.jamesembedded.stark;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Toast;

import com.jamesembedded.stark.core.LlmClient;
import com.jamesembedded.stark.core.UrlPolicy;

import java.util.List;

public final class SettingsActivity extends Activity {
    private static final String[] PRESETS = {"Kimi (2.8 trillion parameters)", "OpenAI", "Google Gemini", "Groq", "OpenRouter", "Anthropic", "Other (OpenAI-compatible)"};
    private static final String KIMI_MODEL = "kimi-k3.1-pro";
    private static final String[] URLS = {
            "https://api.moonshot.ai/v1",
            "https://api.openai.com/v1",
            "https://generativelanguage.googleapis.com/v1beta/openai",
            "https://api.groq.com/openai/v1",
            "https://openrouter.ai/api/v1",
            "https://api.anthropic.com/v1",
            ""};
    private static final String[] ACCENTS = {"India", "United States", "United Kingdom"};
    private static final String[] ACCENT_TAGS = {"en-IN", "en-US", "en-GB"};

    private Prefs prefs;
    private EditText cloudUrl, cloudKey, cloudModel, localUrl, localModel;
    private Spinner accent;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.settings);
        prefs = new Prefs(this);
        cloudUrl = (EditText) findViewById(R.id.cloud_url);
        cloudKey = (EditText) findViewById(R.id.cloud_key);
        cloudModel = (EditText) findViewById(R.id.cloud_model);
        localUrl = (EditText) findViewById(R.id.local_url);
        localModel = (EditText) findViewById(R.id.local_model);
        accent = (Spinner) findViewById(R.id.accent);
        Spinner preset = (Spinner) findViewById(R.id.preset);

        cloudUrl.setText(prefs.get("cloud_url").isEmpty() ? URLS[0] : prefs.get("cloud_url"));
        cloudModel.setText(prefs.get("cloud_url").isEmpty() ? KIMI_MODEL : prefs.get("cloud_model"));
        localUrl.setText(prefs.get("local_url"));
        localModel.setText(prefs.get("local_model"));

        fill(accent, ACCENTS, indexOf(ACCENT_TAGS, prefs.accent(), 0));
        final int current = indexOf(URLS, cloudUrl.getText().toString(), URLS.length - 1);
        fill(preset, PRESETS, current);
        showKeyHint();
        preset.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            private int last = current;
            @Override public void onItemSelected(AdapterView<?> p, View v, int i, long id) {
                if (i == last) return;
                last = i;
                cloudUrl.setText(URLS[i]);
                cloudKey.setText("");
                cloudModel.setText(i == 0 ? KIMI_MODEL : "");
                showKeyHint();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });

        findViewById(R.id.cloud_list).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String url = text(cloudUrl);
                String key = text(cloudKey);
                pickModel(url, key.isEmpty() ? prefs.apiKey(url) : key, cloudModel);
            }
        });
        findViewById(R.id.local_list).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickModel(text(localUrl), "", localModel); }
        });
        findViewById(R.id.save).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { save(); }
        });
    }

    private void showKeyHint() {
        cloudKey.setHint(prefs.apiKey(text(cloudUrl)).isEmpty() ? "Paste your key" : "Saved. Paste a new key to replace it");
    }

    private void fill(Spinner s, String[] items, int selected) {
        ArrayAdapter<String> a = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(a);
        s.setSelection(selected);
    }

    private static int indexOf(String[] a, String v, int fallback) {
        for (int i = 0; i < a.length; i++) if (!v.isEmpty() && a[i].equals(v)) return i;
        return fallback;
    }

    private static String text(EditText e) { return e.getText().toString().trim(); }

    private void pickModel(final String url, final String key, final EditText target) {
        toast("Loading models…");
        new Thread() {
            @Override public void run() {
                String[] items = new String[0];
                String problem = "The server lists no models.";
                try {
                    List<String> found = new LlmClient(url, key, "").listModels();
                    items = found.toArray(new String[0]);
                } catch (Exception e) {
                    problem = e.getMessage();
                }
                final String[] models = items;
                final String why = problem;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        if (models.length == 0) { toast(why); return; }
                        new AlertDialog.Builder(SettingsActivity.this).setTitle("Choose a model")
                                .setItems(models, new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface d, int i) { target.setText(models[i]); }
                                }).show();
                    }
                });
            }
        }.start();
    }

    private void save() {
        try {
            String cu = text(cloudUrl).isEmpty() ? "" : UrlPolicy.normalise(text(cloudUrl));
            String lu = text(localUrl).isEmpty() ? "" : UrlPolicy.normalise(text(localUrl));
            if (!text(cloudKey).isEmpty()) prefs.saveApiKey(cu, text(cloudKey));
            prefs.sp.edit().putString("cloud_url", cu).putString("cloud_model", text(cloudModel))
                    .putString("local_url", lu).putString("local_model", text(localModel))
                    .putString("accent", ACCENT_TAGS[accent.getSelectedItemPosition()]).apply();
            toast("Settings saved");
            finish();
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
        } catch (Exception e) {
            toast("The API key could not be stored securely on this phone.");
        }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
