package com.ead.c3voiceagent;

import android.Manifest;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity implements GeminiLiveClient.Listener {

    private static final String PREFS_NAME = "c3_voice_prefs";
    private static final String KEY_API = "gemini_api_key";
    private static final String KEY_ESP_IP = "esp_ip";
    private static final String KEY_MODEL = "model_name";
    private static final String KEY_VOICE = "voice_name";
    private static final int REQ_RECORD_AUDIO = 101;

    private SharedPreferences prefs;
    private Esp32Client espClient;
    private GeminiLiveClient liveClient;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private TextView tvConnectionStatus, tvLightStatus, tvAcStatus, tvMicHint, tvLog;
    private View viewLightDot;
    private Button btnMicToggle;
    private EditText etTextCommand;

    private boolean currentAcOn = false;
    private final StringBuilder logBuffer = new StringBuilder();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        espClient = new Esp32Client();
        liveClient = new GeminiLiveClient(this);

        tvConnectionStatus = findViewById(R.id.tvConnectionStatus);
        tvLightStatus = findViewById(R.id.tvLightStatus);
        tvAcStatus = findViewById(R.id.tvAcStatus);
        tvMicHint = findViewById(R.id.tvMicHint);
        tvLog = findViewById(R.id.tvLog);
        viewLightDot = findViewById(R.id.viewLightDot);
        btnMicToggle = findViewById(R.id.btnMicToggle);
        etTextCommand = findViewById(R.id.etTextCommand);

        findViewById(R.id.btnSettings).setOnClickListener(v -> showSettingsDialog());
        findViewById(R.id.btnClearLog).setOnClickListener(v -> {
            logBuffer.setLength(0);
            tvLog.setText("گزارش پاک شد.");
        });

        btnMicToggle.setOnClickListener(v -> toggleLiveSession());
        findViewById(R.id.btnSendText).setOnClickListener(v -> sendText());

        // Quick manual ESP32-C3 test buttons
        findViewById(R.id.btnLightOn).setOnClickListener(v -> runDirectLight("on", null, null, null, null, null));
        findViewById(R.id.btnLightOff).setOnClickListener(v -> runDirectLight("off", null, null, null, null, null));
        findViewById(R.id.btnDimDown).setOnClickListener(v -> runDirectLight(null, null, null, null, null, -25));
        findViewById(R.id.btnDimUp).setOnClickListener(v -> runDirectLight(null, null, null, null, null, 25));
        findViewById(R.id.btnColorRed).setOnClickListener(v -> runDirectLight("on", 255, 0, 0, null, null));
        findViewById(R.id.btnColorBlue).setOnClickListener(v -> runDirectLight("on", 0, 100, 255, null, null));
        findViewById(R.id.btnAcToggle).setOnClickListener(v -> runDirectAc(currentAcOn ? "off" : "on"));

        refreshStatusIfConfigured();
    }

    private void refreshStatusIfConfigured() {
        String ip = prefs.getString(KEY_ESP_IP, "");
        if (ip.isEmpty()) return;
        ioExecutor.execute(() -> {
            try {
                JSONObject st = espClient.getStatus(ip);
                runOnUiThread(() -> updateDeviceUi(st));
            } catch (Exception ignored) {}
        });
    }

    private void runDirectLight(String state, Integer r, Integer g, Integer b, Integer bright, Integer step) {
        String ip = prefs.getString(KEY_ESP_IP, "");
        if (ip.isEmpty()) {
            Toast.makeText(this, "اول IP برد ESP32-C3 را در تنظیمات وارد کنید", Toast.LENGTH_SHORT).show();
            showSettingsDialog();
            return;
        }
        ioExecutor.execute(() -> {
            try {
                JSONObject st = espClient.controlLight(ip, state, r, g, b, bright, step);
                runOnUiThread(() -> {
                    updateDeviceUi(st);
                    appendLog("تست", "فرمان چراغ اجرا شد: " + st.toString());
                });
            } catch (Exception e) {
                runOnUiThread(() -> appendLog("خطا", "ارتباط با ESP32: " + e.getMessage()));
            }
        });
    }

    private void runDirectAc(String state) {
        String ip = prefs.getString(KEY_ESP_IP, "");
        if (ip.isEmpty()) {
            Toast.makeText(this, "اول IP برد ESP32-C3 را در تنظیمات وارد کنید", Toast.LENGTH_SHORT).show();
            showSettingsDialog();
            return;
        }
        ioExecutor.execute(() -> {
            try {
                JSONObject st = espClient.controlAc(ip, state);
                runOnUiThread(() -> {
                    updateDeviceUi(st);
                    appendLog("تست", "فرمان کولر اجرا شد: " + st.toString());
                });
            } catch (Exception e) {
                runOnUiThread(() -> appendLog("خطا", "ارتباط با ESP32: " + e.getMessage()));
            }
        });
    }

    private void updateDeviceUi(JSONObject st) {
        boolean lightOn = "on".equalsIgnoreCase(st.optString("light", "off"));
        int r = st.optInt("r", 255);
        int g = st.optInt("g", 255);
        int b = st.optInt("b", 255);
        int brightness = st.optInt("brightness", 100);
        currentAcOn = "on".equalsIgnoreCase(st.optString("ac", "off"));

        tvLightStatus.setText((lightOn ? "روشن" : "خاموش") + " | " + brightness + "٪");
        tvLightStatus.setTextColor(getColor(lightOn ? R.color.accent_amber : R.color.text_secondary));

        GradientDrawable dot = (GradientDrawable) viewLightDot.getBackground().mutate();
        dot.setColor(lightOn ? Color.rgb(r, g, b) : Color.rgb(51, 65, 85));

        tvAcStatus.setText(currentAcOn ? "روشن" : "خاموش");
        tvAcStatus.setTextColor(getColor(currentAcOn ? R.color.accent_cyan : R.color.text_secondary));
    }

    private void toggleLiveSession() {
        if (liveClient.isRunning()) {
            liveClient.stop();
            return;
        }
        String apiKey = prefs.getString(KEY_API, "");
        if (apiKey.isEmpty()) {
            Toast.makeText(this, "اول کلید Gemini API را در تنظیمات وارد کنید", Toast.LENGTH_LONG).show();
            showSettingsDialog();
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
            return;
        }
        startLiveSession();
    }

    private void startLiveSession() {
        String apiKey = prefs.getString(KEY_API, "");
        String model = prefs.getString(KEY_MODEL, "gemini-4-live");
        String voice = prefs.getString(KEY_VOICE, "Aoede");
        liveClient.start(apiKey, model, voice);
    }

    private void sendText() {
        String text = etTextCommand.getText().toString().trim();
        if (text.isEmpty()) return;
        if (!liveClient.isRunning()) {
            Toast.makeText(this, "ابتدا دکمه «شروع» را بزنید تا اتصال زنده برقرار شود", Toast.LENGTH_SHORT).show();
            return;
        }
        liveClient.sendTextMessage(text);
        etTextCommand.setText("");
    }

    private void showSettingsDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null);
        EditText etApi = view.findViewById(R.id.etApiKey);
        EditText etIp = view.findViewById(R.id.etEspIp);
        EditText etModel = view.findViewById(R.id.etModelName);
        EditText etVoice = view.findViewById(R.id.etVoiceName);

        etApi.setText(prefs.getString(KEY_API, ""));
        etIp.setText(prefs.getString(KEY_ESP_IP, "192.168.1.50"));
        etModel.setText(prefs.getString(KEY_MODEL, "gemini-4-live"));
        etVoice.setText(prefs.getString(KEY_VOICE, "Aoede"));

        new AlertDialog.Builder(this)
                .setTitle("تنظیمات اتصال")
                .setView(view)
                .setPositiveButton("ذخیره", (d, w) -> {
                    prefs.edit()
                            .putString(KEY_API, etApi.getText().toString().trim())
                            .putString(KEY_ESP_IP, etIp.getText().toString().trim())
                            .putString(KEY_MODEL, etModel.getText().toString().trim())
                            .putString(KEY_VOICE, etVoice.getText().toString().trim())
                            .apply();
                    Toast.makeText(this, "تنظیمات ذخیره شد", Toast.LENGTH_SHORT).show();
                    refreshStatusIfConfigured();
                })
                .setNegativeButton("انصراف", null)
                .show();
    }

    private void appendLog(String role, String text) {
        if (logBuffer.length() > 3500) {
            logBuffer.delete(0, 1500);
        }
        if (logBuffer.length() > 0) logBuffer.append("\n");
        logBuffer.append("[").append(role).append("] ").append(text);
        tvLog.setText(logBuffer.toString());
    }

    @Override
    public void onStateChanged(String status, boolean active) {
        runOnUiThread(() -> {
            tvConnectionStatus.setText(status);
            btnMicToggle.setBackgroundResource(active ? R.drawable.mic_btn_active : R.drawable.mic_btn_idle);
            btnMicToggle.setText(active ? "توقف" : "شروع");
            tvMicHint.setText(active ? "در حال مکالمه زنده — می‌توانید حرف بزنید" : "برای شروع مکالمه زنده ضربه بزنید");
        });
    }

    @Override
    public void onLog(String role, String text) {
        runOnUiThread(() -> appendLog(role, text));
    }

    @Override
    public void onToolCall(String callId, String name, JSONObject args) {
        String ip = prefs.getString(KEY_ESP_IP, "");
        ioExecutor.execute(() -> {
            JSONObject result;
            try {
                if ("control_light".equals(name)) {
                    String state = args.has("state") && !args.isNull("state") ? args.optString("state") : null;
                    Integer r = args.has("r") && !args.isNull("r") ? args.optInt("r") : null;
                    Integer g = args.has("g") && !args.isNull("g") ? args.optInt("g") : null;
                    Integer b = args.has("b") && !args.isNull("b") ? args.optInt("b") : null;
                    Integer bright = args.has("brightness") && !args.isNull("brightness") ? args.optInt("brightness") : null;
                    Integer step = args.has("step") && !args.isNull("step") ? args.optInt("step") : null;
                    result = espClient.controlLight(ip, state, r, g, b, bright, step);
                } else if ("control_ac".equals(name)) {
                    String state = args.optString("state", "off");
                    result = espClient.controlAc(ip, state);
                } else if ("get_home_status".equals(name)) {
                    result = espClient.getStatus(ip);
                } else {
                    result = new JSONObject().put("error", "unknown_tool: " + name);
                }
                final JSONObject uiState = result;
                runOnUiThread(() -> {
                    if (uiState.has("light")) updateDeviceUi(uiState);
                    appendLog("ابزار", name + " → " + uiState.toString());
                });
            } catch (Exception e) {
                result = new JSONObject();
                try { result.put("error", e.getMessage()); } catch (Exception ignored) {}
                final String err = e.getMessage();
                runOnUiThread(() -> appendLog("خطا", name + " ناموفق: " + err));
            }
            liveClient.sendToolResponse(callId, name, result);
        });
    }

    @Override
    public void onError(String message) {
        runOnUiThread(() -> {
            appendLog("خطا", message);
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RECORD_AUDIO) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startLiveSession();
            } else {
                Toast.makeText(this, "برای گفتگو باید مجوز میکروفون را بدهید", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        liveClient.stop();
        ioExecutor.shutdownNow();
    }
}
