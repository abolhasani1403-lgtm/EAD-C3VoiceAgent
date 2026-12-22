package com.ead.c3voiceagent;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.AppCompatButton;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private static final String PREFS_NAME = "c3_voice_prefs";
    private static final String KEY_API = "gemini_api_key";
    private static final String KEY_ESP_IP = "esp_ip";
    private static final String KEY_MODEL = "rest_model_name";
    private static final String KEY_FAST_LOCAL = "fast_local";
    private static final String KEY_SPEAK_REPLY = "speak_reply";
    private static final int REQ_RECORD_AUDIO = 101;

    private SharedPreferences prefs;
    private Esp32Client espClient;
    private GeminiRestAgent geminiAgent;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private SpeechRecognizer speechRecognizer;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean isListening = false;

    private TextView tvConnectionStatus, tvLightStatus, tvAcStatus, tvMicHint, tvLog;
    private View viewLightDot;
    private AppCompatButton btnMicToggle;
    private EditText etTextCommand;

    private JSONObject lastDeviceState = new JSONObject();
    private boolean currentAcOn = false;
    private final StringBuilder logBuffer = new StringBuilder();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        espClient = new Esp32Client();
        geminiAgent = new GeminiRestAgent();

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

        btnMicToggle.setOnClickListener(v -> onMicButtonTapped());
        findViewById(R.id.btnSendText).setOnClickListener(v -> submitTextInput());
        etTextCommand.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitTextInput();
                return true;
            }
            return false;
        });

        // Quick manual ESP32-C3 test buttons
        findViewById(R.id.btnLightOn).setOnClickListener(v -> runDirectLight("on", null, null, null, null, null));
        findViewById(R.id.btnLightOff).setOnClickListener(v -> runDirectLight("off", null, null, null, null, null));
        findViewById(R.id.btnDimDown).setOnClickListener(v -> runDirectLight(null, null, null, null, null, -25));
        findViewById(R.id.btnDimUp).setOnClickListener(v -> runDirectLight(null, null, null, null, null, 25));
        findViewById(R.id.btnColorRed).setOnClickListener(v -> runDirectLight("on", 255, 0, 0, null, null));
        findViewById(R.id.btnColorBlue).setOnClickListener(v -> runDirectLight("on", 0, 100, 255, null, null));
        findViewById(R.id.btnAcToggle).setOnClickListener(v -> runDirectAc(currentAcOn ? "off" : "on"));

        initTts();
        initSpeechRecognizer();
        refreshStatusIfConfigured();
    }

    private void initTts() {
        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                int res = tts.setLanguage(new Locale("fa", "IR"));
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    res = tts.setLanguage(new Locale("fa"));
                }
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    ttsReady = false;
                    runOnUiThread(() -> appendLog("TTS", "صدای فارسی روی گوشی نصب نیست. از تنظیمات گوشی (Text-to-speech → Google → Install voice data) زبان فارسی را دانلود کنید."));
                } else {
                    ttsReady = true;
                    tts.setSpeechRate(1.0f);
                    tts.setPitch(1.0f);
                    runOnUiThread(() -> appendLog("TTS", "صدای فارسی دستیار آماده است."));
                }
            } else {
                ttsReady = false;
                runOnUiThread(() -> appendLog("TTS", "موتور تبدیل متن به گفتار فعال نشد."));
            }
        });
    }

    private void speak(String text) {
        if (!prefs.getBoolean(KEY_SPEAK_REPLY, true)) return;
        if (tts != null && ttsReady && text != null && !text.isEmpty()) {
            Bundle params = new Bundle();
            params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f);
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, "c3_reply");
        }
    }

    private void initSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            appendLog("سیستم", "سرویس تشخیص گفتار گوگل روی گوشی پیدا نشد.");
            return;
        }
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
        speechRecognizer.setRecognitionListener(new RecognitionListener() {
            @Override
            public void onReadyForSpeech(Bundle params) {
                setListeningUi(true, "در حال شنیدن... فارسی صحبت کنید");
            }

            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float rmsdB) {}
            @Override public void onBufferReceived(byte[] buffer) {}

            @Override
            public void onEndOfSpeech() {
                setListeningUi(false, "در حال پردازش فرمان...");
            }

            @Override
            public void onError(int error) {
                setListeningUi(false, "ضربه بزنید و فرمان فارسی بگویید");
                if (error != SpeechRecognizer.ERROR_CLIENT && error != SpeechRecognizer.ERROR_NO_MATCH) {
                    appendLog("میکروفون", "کد خطا: " + error);
                }
            }

            @Override
            public void onResults(Bundle results) {
                setListeningUi(false, "ضربه بزنید و فرمان فارسی بگویید");
                ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (matches != null && !matches.isEmpty()) {
                    String heard = matches.get(0);
                    handleUserCommand(heard);
                }
            }

            @Override
            public void onPartialResults(Bundle partialResults) {
                ArrayList<String> partial = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (partial != null && !partial.isEmpty()) {
                    tvMicHint.setText("شنیده شد: " + partial.get(0));
                }
            }
            @Override public void onEvent(int eventType, Bundle params) {}
        });
    }

    private void setListeningUi(boolean listening, String hint) {
        isListening = listening;
        btnMicToggle.setBackgroundResource(listening ? R.drawable.mic_btn_active : R.drawable.mic_btn_idle);
        btnMicToggle.setText(listening ? "گوش..." : "بگو");
        tvMicHint.setText(hint);
    }

    private void onMicButtonTapped() {
        if (isListening) {
            if (speechRecognizer != null) speechRecognizer.stopListening();
            setListeningUi(false, "ضربه بزنید و فرمان فارسی بگویید");
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
            return;
        }
        startVoiceListening();
    }

    private void startVoiceListening() {
        if (speechRecognizer == null) {
            initSpeechRecognizer();
            if (speechRecognizer == null) return;
        }
        if (tts != null) tts.stop();

        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR");
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "fa-IR");
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        // Extended silence/listening timeouts (+2 seconds more patience)
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3500L);
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L);
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 4000L);
        speechRecognizer.startListening(intent);
    }

    private void submitTextInput() {
        String text = etTextCommand.getText().toString().trim();
        if (text.isEmpty()) return;
        etTextCommand.setText("");
        handleUserCommand(text);
    }

    private void handleUserCommand(String text) {
        appendLog("شما", text);
        long t0 = System.currentTimeMillis();

        // Stage 1: Instant local bypass for direct commands (<1ms, offline-safe)
        if (prefs.getBoolean(KEY_FAST_LOCAL, true)) {
            JSONObject localResult = LocalCommandParser.tryParse(text);
            if (localResult != null) {
                tvConnectionStatus.setText("اجرای فوری محلی");
                tvConnectionStatus.setTextColor(getColor(R.color.accent_green));
                executeAgentResult(localResult, t0, "محلی");
                return;
            }
        }

        // Stage 2: Fast Gemini REST API for conversational/complex sentences
        String apiKey = prefs.getString(KEY_API, "");
        if (apiKey.isEmpty()) {
            Toast.makeText(this, "برای جملات محاوره‌ای، کلید Gemini API را در تنظیمات وارد کنید", Toast.LENGTH_LONG).show();
            showSettingsDialog();
            return;
        }

        String model = prefs.getString(KEY_MODEL, "gemini-3.5-flash-lite");
        tvConnectionStatus.setText("در حال پاسخ از Gemini...");
        tvConnectionStatus.setTextColor(getColor(R.color.accent_amber));

        ioExecutor.execute(() -> {
            try {
                JSONObject result = geminiAgent.send(apiKey, model, text, lastDeviceState);
                runOnUiThread(() -> {
                    tvConnectionStatus.setText("آماده — پاسخ در " + (System.currentTimeMillis() - t0) + "ms");
                    tvConnectionStatus.setTextColor(getColor(R.color.accent_green));
                    executeAgentResult(result, t0, "Gemini");
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    tvConnectionStatus.setText("خطا در دریافت پاسخ");
                    tvConnectionStatus.setTextColor(getColor(R.color.accent_red));
                    appendLog("خطا", e.getMessage());
                });
            }
        });
    }

    private void executeAgentResult(JSONObject result, long t0, String source) {
        String reply = result.optString("reply", "انجام شد.");
        JSONArray actions = result.optJSONArray("actions");
        String ip = prefs.getString(KEY_ESP_IP, "");

        if (actions != null && actions.length() > 0) {
            if (ip.isEmpty()) {
                appendLog("خطا", "آدرس IP برد ESP32-C3 در تنظیمات وارد نشده است.");
                return;
            }
            ioExecutor.execute(() -> {
                JSONObject latestState = null;
                for (int i = 0; i < actions.length(); i++) {
                    JSONObject act = actions.optJSONObject(i);
                    if (act == null) continue;
                    String device = act.optString("device", "");
                    try {
                        if ("light".equalsIgnoreCase(device)) {
                            String state = act.has("state") && !act.isNull("state") ? act.optString("state") : null;
                            Integer r = act.has("r") && !act.isNull("r") ? act.optInt("r") : null;
                            Integer g = act.has("g") && !act.isNull("g") ? act.optInt("g") : null;
                            Integer b = act.has("b") && !act.isNull("b") ? act.optInt("b") : null;
                            Integer bright = act.has("brightness") && !act.isNull("brightness") ? act.optInt("brightness") : null;
                            Integer step = act.has("step") && !act.isNull("step") ? act.optInt("step") : null;
                            latestState = espClient.controlLight(ip, state, r, g, b, bright, step);
                        } else if ("ac".equalsIgnoreCase(device)) {
                            String state = act.optString("state", "off");
                            latestState = espClient.controlAc(ip, state);
                        }
                    } catch (Exception e) {
                        final String err = e.getMessage();
                        runOnUiThread(() -> appendLog("خطای ESP32", err));
                    }
                }
                final JSONObject uiState = latestState;
                final long elapsed = System.currentTimeMillis() - t0;
                runOnUiThread(() -> {
                    if (uiState != null) updateDeviceUi(uiState);
                    appendLog("دستیار (" + source + " " + elapsed + "ms)", reply);
                    speak(reply);
                });
            });
        } else {
            long elapsed = System.currentTimeMillis() - t0;
            appendLog("دستیار (" + source + " " + elapsed + "ms)", reply);
            speak(reply);
        }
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
                runOnUiThread(() -> updateDeviceUi(st));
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
                runOnUiThread(() -> updateDeviceUi(st));
            } catch (Exception e) {
                runOnUiThread(() -> appendLog("خطا", "ارتباط با ESP32: " + e.getMessage()));
            }
        });
    }

    private void updateDeviceUi(JSONObject st) {
        lastDeviceState = st;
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

    private void showSettingsDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null);
        EditText etApi = view.findViewById(R.id.etApiKey);
        EditText etIp = view.findViewById(R.id.etEspIp);
        EditText etModel = view.findViewById(R.id.etModelName);
        CheckBox cbFastLocal = view.findViewById(R.id.cbFastLocal);
        CheckBox cbSpeakReply = view.findViewById(R.id.cbSpeakReply);

        etApi.setText(prefs.getString(KEY_API, ""));
        etIp.setText(prefs.getString(KEY_ESP_IP, "192.168.1.50"));
        etModel.setText(prefs.getString(KEY_MODEL, "gemini-3.5-flash-lite"));
        cbFastLocal.setChecked(prefs.getBoolean(KEY_FAST_LOCAL, true));
        cbSpeakReply.setChecked(prefs.getBoolean(KEY_SPEAK_REPLY, true));

        new AlertDialog.Builder(this)
                .setTitle("تنظیمات اتصال")
                .setView(view)
                .setPositiveButton("ذخیره", (d, w) -> {
                    prefs.edit()
                            .putString(KEY_API, etApi.getText().toString().trim())
                            .putString(KEY_ESP_IP, etIp.getText().toString().trim())
                            .putString(KEY_MODEL, etModel.getText().toString().trim())
                            .putBoolean(KEY_FAST_LOCAL, cbFastLocal.isChecked())
                            .putBoolean(KEY_SPEAK_REPLY, cbSpeakReply.isChecked())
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
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RECORD_AUDIO) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startVoiceListening();
            } else {
                Toast.makeText(this, "برای گفتگو باید مجوز میکروفون را بدهید", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (speechRecognizer != null) {
            speechRecognizer.destroy();
        }
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        ioExecutor.shutdownNow();
    }
}
