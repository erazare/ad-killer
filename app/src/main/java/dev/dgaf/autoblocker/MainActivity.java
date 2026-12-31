package dev.dgaf.autoblocker;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.provider.Settings;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public class MainActivity extends Activity {

    private TextView statusView;
    private TextView logView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        statusView = findViewById(R.id.status);
        logView = findViewById(R.id.log);

        Switch toggle = findViewById(R.id.master_switch);
        SharedPreferences prefs = getSharedPreferences(AdBlockService.PREFS, MODE_PRIVATE);
        toggle.setChecked(prefs.getBoolean(AdBlockService.PREF_ENABLED, true));
        toggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs.edit().putBoolean(AdBlockService.PREF_ENABLED, isChecked).apply();
            LogStore.log(this, "Master switch " + (isChecked ? "ON" : "OFF"));
            refresh();
        });

        Button settingsBtn = findViewById(R.id.open_settings);
        settingsBtn.setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        Button refreshBtn = findViewById(R.id.refresh_log);
        refreshBtn.setOnClickListener(v -> refresh());

        Button clearBtn = findViewById(R.id.clear_log);
        clearBtn.setOnClickListener(v -> {
            LogStore.clear(this);
            refresh();
        });

        Button shareBtn = findViewById(R.id.share_log);
        shareBtn.setOnClickListener(v -> {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, "Ad Killer log");
            send.putExtra(Intent.EXTRA_TEXT, LogStore.read(this));
            startActivity(Intent.createChooser(send, "Share Ad Killer log"));
        });

        Button copyBtn = findViewById(R.id.copy_log);
        copyBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Ad Killer log", LogStore.read(this)));
                Toast.makeText(this, "Log copied to clipboard", Toast.LENGTH_SHORT).show();
            }
        });

        LogStore.log(this, "Ad Killer app opened.");
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        boolean serviceOn = isServiceEnabled();
        boolean masterOn = getSharedPreferences(AdBlockService.PREFS, MODE_PRIVATE)
                .getBoolean(AdBlockService.PREF_ENABLED, true);
        String s;
        if (!serviceOn) {
            s = "STATUS: Accessibility service is NOT enabled yet.\n"
                    + "Tap the button below, find 'Ad Killer' in the list, and turn it on. "
                    + "That is the one manual step.";
        } else if (!masterOn) {
            s = "STATUS: Service enabled, but the master switch is OFF.";
        } else {
            s = "STATUS: Armed. Open YouTube and play a video — when an ad starts, "
                    + "Ad Killer will open My Ad Center, block the ad, and close the panel.";
        }
        statusView.setText(s);
        logView.setText(LogStore.read(this));
    }

    private boolean isServiceEnabled() {
        AccessibilityManager am = (AccessibilityManager) getSystemService(ACCESSIBILITY_SERVICE);
        if (am == null) return false;
        List<AccessibilityServiceInfo> list =
                am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
        for (AccessibilityServiceInfo info : list) {
            if (info.getResolveInfo() != null
                    && info.getResolveInfo().serviceInfo != null
                    && getPackageName().equals(info.getResolveInfo().serviceInfo.packageName)) {
                return true;
            }
        }
        return false;
    }
}
