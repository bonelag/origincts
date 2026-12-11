package io.github.origincts;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public final class MainActivity extends Activity {
    private static final int[] TRIGGER_ACTIONS = {
            FeatureState.ACTION_CTS,
            FeatureState.ACTION_ASSISTANT,
            FeatureState.ACTION_NONE
    };
    private static final String[] ACTION_LABELS = {
            "Circle to Search",
            "Gemini / Assistant",
            "Off"
    };
    private static final String[] CHIP_LABELS = {
            "Circle to Search \u25BE",
            "Gemini / Assistant \u25BE",
            "Off \u25BE"
    };

    private final Map<Integer, Switch> switches = new LinkedHashMap<>();
    private final Map<Integer, PickerBinding> pickers = new LinkedHashMap<>();
    private SettingsUi ui;
    private int state;
    private boolean rendering;
    private Switch hideIcon;
    private Button ctsButton, geminiButton;
    private AlertDialog pickerDialog;
    private SettingsUi.SliderControl opacitySlider;
    private boolean draggingOpacity;

    private static final class PickerBinding {
        final String title, detail;
        final View row;
        final TextView value;
        PickerBinding(String title, String detail, View row, TextView value) {
            this.title = title; this.detail = detail; this.row = row; this.value = value;
        }
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        state = SettingsStore.read(this);
        ui = new SettingsUi(this, "OriginCTS", "");
        LinearLayout main = ui.card();
        addSwitch(ui, main, FeatureState.MASTER, "Use OriginCTS", "Shortcuts and translation");
        ui.section("Shortcuts");
        LinearLayout shortcuts = ui.card();
        addPicker(ui, shortcuts, FeatureState.TRIGGER_NAV,
                "Navigation bar hold", "Hold Home or the centre of the navigation bar");
        ui.divider(shortcuts);
        addPicker(ui, shortcuts, FeatureState.TRIGGER_POWER,
                "Power button hold", "Hold the power button for 0.5 seconds");
        ui.divider(shortcuts);
        addSwitch(ui, shortcuts, FeatureState.VOICE,
                "Voice Wakeup (Hey Google)", "Native Voice Match and Assistant wakeup");
        ui.section("Translation");
        LinearLayout translation = ui.card();
        addSwitch(ui, translation, FeatureState.TRANSLATE,
                "Scroll and translate", "Translate while scrolling in Circle to Search");
        ui.divider(translation);
        addOpacitySlider(ui, translation);

        ui.section("Open");
        LinearLayout actions = ui.card();
        ctsButton = ui.button(actions, "Circle to Search", false, view -> launch(false));
        geminiButton = ui.button(actions, "Gemini", false, view -> launch(true));
        ui.button(actions, "Voice Match Settings", false, view -> NativeVoiceManager.openSettings(this));
        ui.note("These buttons work even when the shortcuts are off.");

        ui.section("App");
        LinearLayout app = ui.card();
        String iconHelp = "Open hidden settings from LSPosed \u2192 OriginCTS \u2192 Module settings.";
        LinearLayout iconRow = ui.row(app, "Hide app icon", iconHelp);
        hideIcon = new Switch(this);
        hideIcon.setShowText(false);
        hideIcon.setContentDescription("Hide app icon. " + iconHelp);
        hideIcon.setMinHeight(ui.dp(48));
        hideIcon.setMinWidth(ui.dp(52));
        iconRow.addView(hideIcon);
        iconRow.setOnClickListener(view -> hideIcon.toggle());
        hideIcon.setOnCheckedChangeListener((button, hidden) -> {
            if (rendering) return;
            try {
                int requested = hidden ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                        : PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
                getPackageManager().setComponentEnabledSetting(
                        launcher(), requested, PackageManager.DONT_KILL_APP);
                if (getPackageManager().getComponentEnabledSetting(launcher()) != requested) {
                    throw new IllegalStateException("Launcher component state did not change.");
                }
                Toast.makeText(this, hidden
                        ? "Icon hidden. Refresh the launcher if it stays visible."
                        : "App icon shown.", Toast.LENGTH_LONG).show();
            } catch (RuntimeException failure) {
                Toast.makeText(this, "Could not change app icon visibility.", Toast.LENGTH_LONG).show();
            }
            render();
        });
        LinearLayout about = ui.card();
        ui.button(about, "About OriginCTS", false, view -> startActivity(new Intent(this, AboutActivity.class)));

        render();
    }

    private void addOpacitySlider(SettingsUi ui, LinearLayout parent) {
        opacitySlider = ui.slider(parent,
                "Overlay opacity",
                "Live Translate overlay opacity (default 80%, scoped without Global settings)",
                FeatureState.MIN_OVERLAY_OPACITY, FeatureState.MAX_OVERLAY_OPACITY);
        opacitySlider.seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (rendering || !fromUser) return;
                updateOpacityBadge(progress);
                if (!draggingOpacity) saveOpacity(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {
                draggingOpacity = true;
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                draggingOpacity = false;
                saveOpacity(bar.getProgress());
            }
        });
    }

    private void updateOpacityBadge(int percent) {
        String formatted = String.format(Locale.getDefault(), "%d%%", percent);
        opacitySlider.value.setText(formatted);
        opacitySlider.seekBar.setContentDescription("Overlay opacity, " + formatted);
    }

    private void saveOpacity(int percent) {
        int next = FeatureState.setOverlayOpacity(state, percent);
        if (next == state) {
            render();
            return;
        }
        if (SettingsStore.write(this, next)) {
            state = next;
        } else {
            Toast.makeText(this, "Could not save settings. Try again.", Toast.LENGTH_LONG).show();
        }
        render();
    }

    private void addPicker(SettingsUi ui, LinearLayout parent, int trigger, String title, String detail) {
        TextView value = ui.picker(parent, title, detail, view -> openActionPicker(trigger, title));
        pickers.put(trigger, new PickerBinding(title, detail, (View) value.getParent(), value));
    }

    private void openActionPicker(int trigger, String title) {
        if (!FeatureState.enabled(state, FeatureState.MASTER)) return;
        int current = FeatureState.configuredAction(state, trigger);
        int selected = indexOfAction(current);
        if (pickerDialog != null) pickerDialog.dismiss();
        pickerDialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(ACTION_LABELS, selected, (dialog, which) -> {
                    int chosen = TRIGGER_ACTIONS[which];
                    int next = FeatureState.setTriggerAction(state, trigger, chosen);
                    if (SettingsStore.write(this, next)) {
                        state = next;
                    } else {
                        Toast.makeText(this, "Could not save settings. Try again.", Toast.LENGTH_LONG).show();
                    }
                    dialog.dismiss();
                    render();
                })
                .setNegativeButton("Cancel", null)
                .create();
        pickerDialog.show();
    }

    private void addSwitch(SettingsUi ui, LinearLayout parent, int feature, String title, String detail) {
        LinearLayout row = ui.row(parent, title, detail);
        Switch control = new Switch(this);
        control.setShowText(false);
        control.setContentDescription(title + ". " + detail);
        control.setMinHeight(ui.dp(48)); control.setMinWidth(ui.dp(52));
        row.addView(control);
        switches.put(feature, control);
        row.setOnClickListener(view -> { if (control.isEnabled()) control.toggle(); });
        control.setOnCheckedChangeListener((button, checked) -> {
            if (rendering) return;
            int next = FeatureState.set(state, feature, checked);
            if (SettingsStore.write(this, next)) {
                state = next;
                if (feature == FeatureState.VOICE) {
                    NativeVoiceManager.apply(this, checked);
                }
            } else Toast.makeText(this, "Could not save settings. Try again.", Toast.LENGTH_LONG).show();
            render();
        });
    }

    private static int indexOfAction(int action) {
        for (int i = 0; i < TRIGGER_ACTIONS.length; i++) {
            if (TRIGGER_ACTIONS[i] == action) return i;
        }
        return TRIGGER_ACTIONS.length - 1;
    }

    private ComponentName launcher() {
        return new ComponentName(this, getPackageName() + ".Launcher");
    }

    private void render() {
        rendering = true;
        if (hideIcon != null) hideIcon.setChecked(getPackageManager().getComponentEnabledSetting(launcher())
                == PackageManager.COMPONENT_ENABLED_STATE_DISABLED);
        boolean enabled = FeatureState.enabled(state, FeatureState.MASTER);
        for (Map.Entry<Integer, PickerBinding> entry : pickers.entrySet()) {
            int action = FeatureState.configuredAction(state, entry.getKey());
            int index = indexOfAction(action);
            String label = ACTION_LABELS[index];
            PickerBinding binding = entry.getValue();
            boolean active = action != FeatureState.ACTION_NONE;
            binding.value.setText(CHIP_LABELS[index]);
            binding.value.setTextColor(ui.color(active ? R.color.accent : R.color.muted));
            binding.value.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            binding.value.setBackground(ui.shape(active ? R.color.accent_container : R.color.page, 8));
            binding.row.setEnabled(enabled);
            binding.row.setAlpha(enabled ? 1 : .4f);
            binding.row.setContentDescription(binding.title + ", " + label + ". " + binding.detail);
        }
        for (Map.Entry<Integer, Switch> entry : switches.entrySet()) {
            entry.getValue().setChecked((state & entry.getKey()) != 0);
            entry.getValue().setEnabled(entry.getKey() == FeatureState.MASTER || enabled);
        }
        if (opacitySlider != null) {
            int percent = FeatureState.configuredOverlayOpacity(state);
            boolean translateEnabled = FeatureState.enabled(state, FeatureState.TRANSLATE);
            opacitySlider.seekBar.setProgress(percent);
            opacitySlider.seekBar.setEnabled(translateEnabled);
            opacitySlider.row.setAlpha(translateEnabled ? 1 : .4f);
            updateOpacityBadge(percent);
        }
        if (ctsButton != null) {
            ctsButton.setEnabled(enabled); ctsButton.setAlpha(enabled ? 1 : .4f);
            geminiButton.setEnabled(enabled); geminiButton.setAlpha(enabled ? 1 : .4f);
        }
        rendering = false;
    }

    private void launch(boolean gemini) {
        startActivity(new Intent(this, LaunchActivity.class).putExtra("gemini", gemini)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK));
        moveTaskToBack(true);
    }

    @Override protected void onResume() {
        super.onResume(); state = SettingsStore.read(this); render();
    }

    @Override protected void onDestroy() {
        if (pickerDialog != null) {
            pickerDialog.dismiss();
            pickerDialog = null;
        }
        super.onDestroy();
    }
}
