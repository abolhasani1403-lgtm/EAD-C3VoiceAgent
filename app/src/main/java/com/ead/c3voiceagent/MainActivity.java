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

import java.io.File;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private static final String PREFS_NAME = "c3_voice_prefs_v23";
    private static final String KEY_API = "google_api_key";
    private static final String SECRET = "api.encrypted";
    private static final String MEMORY = "live.notes.encrypted";
    private static final String LEARN = "live.learn.preferences";
    private boolean learningEnabled() {
        return prefs.getBoolean(SHARE,false) && prefs.getBoolean(LEARN,false);
    }
    private String rememberPreference(String raw) {
        if (!learningEnabled()) return "ذخیره خودکار غیرفعال است";
        String item = raw.trim().replaceAll("\\s+", " ");
        if (item.isEmpty() || item.length()>180) return "یادداشت نامعتبر است";
        try {
            String old = PrivateSettings.open(MEMORY,prefs.getString(MEMORY,""));
            for (String line : old.split("\\n")) if (line.trim().equals(item)) return "قبلاً ثبت شده";
            String next = old.isEmpty() ? item : old + "\n" + item;
            if (next.length()>1500) return "حافظه پر است؛ یادداشت‌ها را در تنظیمات ویرایش کنید";
            prefs.edit().putString(MEMORY,PrivateSettings.seal(MEMORY,next)).apply();
            appendLog("حافظه", "یک ترجیح به یادداشت‌های مشترک اضافه شد");
            return "در حافظه مشترک ثبت شد";
        } catch (Exception ex) { return "ثبت انجام نشد"; }
    }
    private static final String SHARE = "live.share.notes";

    private String readPrivate(String field) {
        try {
            return PrivateSettings.open(field, prefs.getString(field, ""));
        } catch (Exception ex) {
            Toast.makeText(this, "خواندن تنظیمات رمزگذاری‌شده ممکن نیست؛ قبل از ذخیره اطلاعات را دوباره وارد کنید", Toast.LENGTH_LONG).show();
            return "";
        }
    }
    private static final String KEY_ESP_IP = "esp_ip";
    private static final String KEY_MODEL = "google_control";
    private static final String KEY_TTS_MODEL = "google_live";
    private static final String KEY_VOICE_NAME = "google_voice";
    private static final String KEY_FAST_LOCAL = "fast_local";
    private static final String KEY_SPEAK_REPLY = "speak_reply";
    private static final int REQ_RECORD_AUDIO = 101;

    private SharedPreferences prefs;
    private Esp32Client espClient;
    private GeminiRestAgent aiAgent;
    private android.speech.tts.TextToSpeech ttsClient;
    private volatile GeminiLiveClient live;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private SpeechRecognizer speechRecognizer;
    private boolean isListening = false;

    private TextView tvConnectionStatus, tvLightStatus, tvAcStatus, tvMicHint, tvLog;
    private View viewLightDot;
    private AppCompatButton btnMicToggle, btnLive;
    private boolean requestLive;

    private JSONObject lastDeviceState = new JSONObject();
    private boolean currentAcOn = false;
    private final StringBuilder logBuffer = new StringBuilder();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (prefs.contains(KEY_API) && !prefs.contains(SECRET)) {
            try {
                String encrypted = PrivateSettings.seal(SECRET, prefs.getString(KEY_API, ""));
                prefs.edit().putString(SECRET, encrypted).remove(KEY_API).apply();
            } catch (Exception ex) {
                Toast.makeText(this, "انتقال کلید انجام نشد؛ تنظیمات را دوباره ذخیره کنید", Toast.LENGTH_LONG).show();
            }
        }
        espClient = new Esp32Client();
        aiAgent = new GeminiRestAgent();
        ttsClient = new android.speech.tts.TextToSpeech(this, status -> {
            if(status==0 && ttsClient!=null) ttsClient.setLanguage(new java.util.Locale("fa","IR"));
        });

        tvConnectionStatus = findViewById(R.id.tvConnectionStatus);
        tvLightStatus = findViewById(R.id.tvLightStatus);
        tvAcStatus = findViewById(R.id.tvAcStatus);
        tvMicHint = findViewById(R.id.tvMicHint);
        tvLog = findViewById(R.id.tvLog);
        viewLightDot = findViewById(R.id.viewLightDot);
        btnMicToggle = findViewById(R.id.btnMicToggle);

        findViewById(R.id.btnSettings).setOnClickListener(v -> {
            if (live != null) live.stop("برای ویرایش تنظیمات، لایو متوقف شد");
            showSettingsDialog();
        });
        findViewById(R.id.btnClearLog).setOnClickListener(v -> {
            logBuffer.setLength(0);
            tvLog.setText("گزارش پاک شد.");
        });

        btnLive = findViewById(R.id.btnLive);
        btnMicToggle.setOnClickListener(v -> onMicButtonTapped(false));
        btnLive.setEnabled(false); // Live • privacy off
        initSpeechRecognizer();
        refreshStatusIfConfigured();
    }

    private void speak(String text) {
        if (!prefs.getBoolean(KEY_SPEAK_REPLY, true)) return;
        if(live==null && ttsClient!=null)ttsClient.speak(text,0,null,"reply");
    }

    private final byte[] voiceHint = new byte[128000];
    private int hintBytes;
    private void clearHint(){ java.util.Arrays.fill(voiceHint,(byte)0); hintBytes=0; }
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
            @Override public void onBufferReceived(byte[] buffer) {
                if(buffer==null || !isListening)return;
                int n=Math.min(buffer.length,voiceHint.length-hintBytes);
                System.arraycopy(buffer,0,voiceHint,hintBytes,n);
                hintBytes+=n;
            }

            @Override
            public void onEndOfSpeech() {
                setListeningUi(false, "در حال پردازش فرمان...");
            }

            @Override
            public void onError(int error) {
                clearHint();
                setListeningUi(false, "ضربه بزنید و فرمان فارسی بگویید");
                if (error != SpeechRecognizer.ERROR_CLIENT && error != SpeechRecognizer.ERROR_NO_MATCH) {
                    appendLog("میکروفون", "کد خطا: " + error);
                }
            }

            @Override
            public void onResults(Bundle results) {
                setListeningUi(false, "ضربه بزنید و فرمان فارسی بگویید");
                ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                byte[] clip=java.util.Arrays.copyOf(voiceHint,hintBytes);
                clearHint();
                if (matches != null && !matches.isEmpty()) {
                    String text=matches.get(0);
                    ioExecutor.execute(()->{
                        String label=SpeakerTest.displayName(getApplicationContext(),clip);
                        runOnUiThread(()->{
                            if(!isDestroyed() && !isFinishing() && live==null && hasWindowFocus()){
                                appendLog(label,text);
                                handleUserCommand(text,label,grant);
                            }
                        });
                    });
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
        btnMicToggle.setText(listening ? "توقف" : "فرمان تکی");
        btnLive.setEnabled(false);
        btnMicToggle.setEnabled(live == null);
        btnLive.setBackgroundResource(live == null ? R.drawable.mic_btn_idle : R.drawable.live_active);
        btnLive.setText("لایو غیرفعال • حریم خصوصی");
        tvMicHint.setText(hint);
    }

    @Override protected void onStop(){
        if(live!=null)live.stop("پایان لایو");
        super.onStop();
    }
    private static final class Grant {
        final long person,end=android.os.SystemClock.elapsedRealtime()+1800000L;
        final boolean learn; String notes;
        Grant(long p,String n,boolean l){person=p;notes=n;learn=l;}
    }
    private volatile Grant grant;
    private boolean validGrant(Grant g){return g!=null && g==grant && android.os.SystemClock.elapsedRealtime()<g.end;}
    void activate(long profile,String notes,boolean sharing,boolean learning){
        if(household==null||!household.permits(profile,new JSONArray())){Toast.makeText(this,"دسترسی منقضی یا مسدود است",Toast.LENGTH_LONG).show();return;}
        boolean send=sharing&&prefs.getBoolean(SHARE,false);
        Grant g=new Grant(profile,send?notes:"",send&&learning&&learningEnabled());grant=g;
        tvMicHint.setText("نشست شخصی فعال • ۳۰ دقیقه • با خروج بسته می‌شود");
        tvMicHint.postDelayed(()->{if(grant==g){grant=null;if(live!=null)live.stop("اتمام نشست");tvMicHint.setText("مهمان");}},1800000L);
    }
    private void startLive(){ tvMicHint.setText("ارسال صوت غیرفعال است"); }
    private long liveEpoch,liveProfile;
    private void startLive(long profile,String notes){
        String key=readPrivate(SECRET);
        if(key.isEmpty()){appendLog("سیستم","کلید Gemini را در تنظیمات وارد کنید");return;}
        if(speechRecognizer!=null)speechRecognizer.cancel();
        ttsClient.stop();
        long epoch=++liveEpoch;
        liveProfile=profile;
        Grant activeGrant=profile==0?null:grant;
        GeminiLiveClient session=new GeminiLiveClient(new GeminiLiveClient.Events(){
            public void status(String text,boolean ended){runOnUiThread(()->{
                if(epoch!=liveEpoch)return;
                if(ended){live=null;liveProfile=0;}
                setListeningUi(false,text);
                appendLog("Live",text);
            });}
            public void remember(GeminiLiveClient source,String id,String text,byte[] audio){
                ioExecutor.execute(()->{
                    String label=SpeakerTest.displayName(getApplicationContext(),audio);
                    runOnUiThread(()->{
                        if(source!=live)return;
                        boolean ok=validGrant(activeGrant)&&activeGrant.learn&&household.matches(profile,label)&&household.permits(profile,new JSONArray());
                        String answer=ok?household.remember(profile,text):"ذخیره نشد";
                        if("ذخیره شد".equals(answer))activeGrant.notes=(activeGrant.notes+"\n"+text.trim()).trim();
                        source.replyTool(id,"remember",answer);
                    });
                });
            }
            public void command(GeminiLiveClient active,String id,String text,byte[] hint){runOnUiThread(()->{
                if(active!=live){java.util.Arrays.fill(hint,(byte)0);return;}
                ioExecutor.execute(()->{
                    String label=SpeakerTest.displayName(getApplicationContext(),hint);
                    if(live!=active)return;
                    runOnUiThread(()->{if(live==active)appendLog(label+" • Live",text);});
                    try{
                        JSONObject result=aiAgent.send("",key,prefs.getString(KEY_MODEL,"gemini-3.5-flash-lite"),text,lastDeviceState);
                        runOnUiThread(()->{if(live==active)executeAgentResult(result,System.currentTimeMillis(),"Live",active,id,label,activeGrant);});
                    }catch(Exception e){active.reply(id,"خطای مدل کنترل");runOnUiThread(()->appendLog("خطا",e.getMessage()));}
                });
            });}
        });
        live=session;setListeningUi(false,"اتصال به Live… لمس برای لغو");
        try{session.start(key,prefs.getString(KEY_TTS_MODEL,"gemini-live-1"),prefs.getString(KEY_VOICE_NAME,""), notes, validGrant(activeGrant)&&activeGrant.learn);}
        catch(Exception e){session.stop("خطای تنظیمات Live");}
    }
    private void onMicButtonTapped(boolean wantLive) {
        requestLive = wantLive;
        if(live!=null){live.stop("پایان لایو");return;}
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

    private Runnable pendingApproval;
    private long approvalDeadline;
    private final androidx.activity.result.ActivityResultLauncher<Intent> confirmAccess =
        registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(), result -> {
            Runnable action = pendingApproval;
            pendingApproval = null;
            if (action == null || isFinishing() || isDestroyed()) return;
            if (result.getResultCode() == RESULT_OK && android.os.SystemClock.elapsedRealtime() < approvalDeadline) {
                action.run();
            } else appendLog("امنیت", "درخواست رد شد یا زمان تأیید تمام شد");
        });

    private void approve(String detail, Runnable action) {
        if (pendingApproval != null || isFinishing() || isDestroyed() ||
            !getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return;
        android.app.KeyguardManager kg = getSystemService(android.app.KeyguardManager.class);
        Intent prompt = kg == null || !kg.isDeviceSecure() ? null : kg.createConfirmDeviceCredentialIntent(
            "هویت تأیید نشده؛ تأیید با قفل گوشی", detail);
        if (prompt == null) {
            Toast.makeText(this,"دسترسی رد شد؛ ابتدا قفل امن گوشی را فعال کنید",Toast.LENGTH_LONG).show();
            return;
        }
        if (live != null) live.stop("برای تأیید درخواست، لایو پایان یافت");
        pendingApproval = action;
        approvalDeadline = android.os.SystemClock.elapsedRealtime() + 60000L;
        try { confirmAccess.launch(prompt); }
        catch (RuntimeException e) {
            pendingApproval = null;
            appendLog("امنیت","تأیید در دسترس نیست؛ دسترسی رد شد");
        }
    }

    private void startVoiceListening() {
        if (requestLive) startLive(); else startSingle();
    }
    private void startSingle() {
        if (speechRecognizer == null) {
            initSpeechRecognizer();
            if (speechRecognizer == null) return;
        }
        ttsClient.stop();

        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR");
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "fa-IR");
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3500L);
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L);
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 4000L);
        setListeningUi(true, "در حال شروع تشخیص گفتار…");
        clearHint();
        speechRecognizer.startListening(intent);
    }

    private void handleUserCommand(String text,String label,Grant ticket) {
        long t0 = System.currentTimeMillis();

        if (prefs.getBoolean(KEY_FAST_LOCAL, true)) {
            JSONObject localResult = LocalCommandParser.tryParse(text);
            if (localResult != null) {
                tvConnectionStatus.setText("تشخیص فرمان محلی");
                tvConnectionStatus.setTextColor(getColor(R.color.accent_green));
                executeAgentResult(localResult,t0,"محلی",null,null,label,ticket);
                return;
            }
        }

        String apiKey = readPrivate(SECRET);
        if (apiKey.isEmpty()) {
            Toast.makeText(this, "کلید API گوگل را در تنظیمات وارد کنید", Toast.LENGTH_LONG).show();
            return;
        }

        String baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai";
        String model = prefs.getString(KEY_MODEL, "gemini-3.5-flash-lite");
        tvConnectionStatus.setText("در حال پاسخ از Gemini...");
        tvConnectionStatus.setTextColor(getColor(R.color.accent_amber));

        ioExecutor.execute(() -> {
            try {
                JSONObject result = aiAgent.send(baseUrl, apiKey, model, text, lastDeviceState);
                runOnUiThread(() -> {
                    tvConnectionStatus.setText("آماده — پاسخ در " + (System.currentTimeMillis() - t0) + "ms");
                    tvConnectionStatus.setTextColor(getColor(R.color.accent_green));
                    executeAgentResult(result,t0,"Gemini",null,null,label,ticket);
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


    private boolean valid(JSONArray list){
        if(list.length()>6)return false;
        for(int i=0;i<list.length();i++){
            JSONObject a=list.optJSONObject(i);if(a==null)return false;
            String device=a.optString("device"),s=a.optString("state","");
            if(!device.matches("light|ac"))return false;
            boolean state=s.matches("on|off");
            if(!state&&(!s.isEmpty()||device.equals("ac")))return false;
            boolean useful=state;
            for(String k:new String[]{"r","g","b","brightness","step"})if(!a.isNull(k)){
                if(!(a.opt(k) instanceof Number))return false;
                double v=a.optDouble(k);
                if(v!=Math.rint(v)||v<(k.equals("step")?-100:k.equals("brightness")?1:0)||v>(k.length()==1?255:100))return false;
                useful=true;
            }
            if(!useful)return false;
        }return true;
    }
    private void executeAgentResult(JSONObject result,long t0,String source,GeminiLiveClient session,String id,String label,Grant ticket){
        String reply = result.optString("reply", "پاسخی دریافت نشد");
        JSONArray actions = result.optJSONArray("actions");
        String ip = prefs.getString(KEY_ESP_IP, "");

        if(actions!=null && !valid(actions)){
            appendLog("خطا","فرمان نامعتبر");if(session!=null)session.reply(id,"فرمان نامعتبر");return;
        }
        if (actions != null && actions.length() > 0) {
            if (ip.isEmpty()) {
                if(session!=null)session.reply(id,"IP ثبت نشده");
                appendLog("خطا", "آدرس IP برد ESP32-C3 در تنظیمات وارد نشده است.");
                return;
            }
            if(!validGrant(ticket)||household==null||!household.matches(ticket.person,label)||!household.permits(ticket.person,actions)){
                String blocked="فرمان اجرا نشد؛ نشست، تطبیق صدا یا مجوز معتبر نیست.";
                appendLog("دستیار",blocked);if(session!=null)session.reply(id,blocked);else speak(blocked);return;
            }
            sendApproved(actions,ip,t0,source,"فرمان اجرا شد",ticket,session,id);
        } else {
            if(session!=null)session.reply(id,"فرمانی اجرا نشد");else speak(reply);
            long elapsed = System.currentTimeMillis() - t0;
            appendLog("دستیار (" + source + " " + elapsed + "ms)", reply);
        }
    }

    private void sendApproved(JSONArray actions, String ip, long t0, String source, String reply,Grant ticket,GeminiLiveClient session,String id) {
            ioExecutor.execute(() -> {
                JSONObject latestState = null;
                for (int i = 0; i < actions.length(); i++) {
                    if(!validGrant(ticket)||(session!=null&&live!=session)||!household.permits(ticket.person,actions)||!ip.equals(prefs.getString(KEY_ESP_IP,""))){if(session!=null)session.reply(id,"دسترسی پایان یافت");return;}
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
                        if(session!=null)session.reply(id,"خطای ارتباط با برد");
                        runOnUiThread(() -> appendLog("خطای ESP32", err));
                        return;
                    }
                }
                final JSONObject uiState = latestState;
                final long elapsed = System.currentTimeMillis() - t0;
                runOnUiThread(() -> {
                    if(session!=null)session.reply(id,uiState==null?"پاسخ برد خالی بود":reply);
                    if(uiState==null){appendLog("خطا","پاسخ برد خالی بود");return;}
                    updateDeviceUi(uiState);
                    if(session==null)speak(reply);
                    appendLog("دستیار (" + source + " " + elapsed + "ms)", reply);
                });
            });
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

    boolean enrollmentReady() {
        return !isListening && live == null && ContextCompat.checkSelfPermission(this,
                Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private Household household;
    private final androidx.activity.result.ActivityResultLauncher<Intent> unlockUsers =
            registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != RESULT_OK || isFinishing()) return;
                if (household == null) household = new Household(this);
                household.show();
            });

    private AlertDialog settingsDialog;
    @Override protected void onPause() {
        if(liveProfile!=0 && live!=null)live.stop("پایان لایو شخصی");
        grant=null;
        if(settingsDialog!=null)settingsDialog.dismiss();
        clearHint();
        if (household != null) household.lock();
        super.onPause();
    }

    private void showSettingsDialog() {
        grant=null;
        approve("مشاهده و تغییر تنظیمات",this::openSettings);
    }
    private void openSettings() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null);
        view.findViewById(R.id.managePeople).setOnClickListener(v -> {
            android.app.KeyguardManager kg = getSystemService(android.app.KeyguardManager.class);
            Intent prompt = kg == null ? null : kg.createConfirmDeviceCredentialIntent("مدیریت کاربران", "قفل گوشی را تأیید کنید");
            if (prompt == null) {
                Toast.makeText(this,"ابتدا برای گوشی قفل امن تنظیم کنید",Toast.LENGTH_LONG).show();
                return;
            }
            unlockUsers.launch(prompt);
        });
        EditText etBaseUrl = view.findViewById(R.id.etBaseUrl);
        EditText etApi = view.findViewById(R.id.etApiKey);
        EditText etIp = view.findViewById(R.id.etEspIp);
        EditText etModel = view.findViewById(R.id.etModelName);
        EditText etTtsModel = view.findViewById(R.id.etTtsModel);
        EditText etVoice = view.findViewById(R.id.etVoiceName);
        CheckBox cbFastLocal = view.findViewById(R.id.cbFastLocal);
        CheckBox cbSpeakReply = view.findViewById(R.id.cbSpeakReply);

        etBaseUrl.setText("https://generativelanguage.googleapis.com/v1beta/openai");etBaseUrl.setEnabled(false);
        EditText notes = view.findViewById(R.id.liveNotes);
        android.widget.CheckBox share = view.findViewById(R.id.shareNotes);
        android.widget.CheckBox learn = view.findViewById(R.id.learnNotes);
        share.setChecked(prefs.getBoolean(SHARE,false));
        learn.setChecked(learningEnabled());
        learn.setEnabled(share.isChecked());
        share.setOnCheckedChangeListener((button,enabled) -> {
            learn.setEnabled(enabled);
            if (!enabled) learn.setChecked(false);
        });
        notes.setText(readPrivate(MEMORY));
        notes.setHint("یادداشت مشترک قدیمی • فقط محلی");
        share.setText("اجازه ارسال حافظه پروفایل‌های منتخب به Gemini");
        learn.setText("اجازه ذخیره خودکار در پروفایل‌های منتخب");
        etApi.setText(readPrivate(SECRET));
        etIp.setText(prefs.getString(KEY_ESP_IP, "192.168.1.50"));
        etModel.setText(prefs.getString(KEY_MODEL, "gemini-3.5-flash-lite"));
        etTtsModel.setText(prefs.getString(KEY_TTS_MODEL, "gemini-live-1"));
        etVoice.setText(prefs.getString(KEY_VOICE_NAME, ""));
        cbFastLocal.setChecked(prefs.getBoolean(KEY_FAST_LOCAL, true));
        cbSpeakReply.setChecked(prefs.getBoolean(KEY_SPEAK_REPLY, true));

        settingsDialog=new AlertDialog.Builder(this)
                .setTitle("تنظیمات Gemini و ESP32")
                .setView(view)
                .setPositiveButton("ذخیره", (d, w) -> {
                    String encryptedApi, encryptedNotes;
                    try {
                        encryptedApi = PrivateSettings.seal(SECRET, etApi.getText().toString().trim());
                        encryptedNotes = PrivateSettings.seal(MEMORY, notes.getText().toString().trim());
                    } catch (Exception ex) {
                        Toast.makeText(this, "رمزگذاری ناموفق بود؛ تغییرات ذخیره نشد", Toast.LENGTH_LONG).show();
                        return;
                    }
                    prefs.edit().remove(KEY_API)
                            .putString(SECRET, encryptedApi)
                            .putString(MEMORY, encryptedNotes)
                            .putBoolean(SHARE,share.isChecked()).putBoolean(LEARN,share.isChecked()&&learn.isChecked())
                            .putString(KEY_ESP_IP, etIp.getText().toString().trim())
                            .putString(KEY_MODEL, etModel.getText().toString().trim())
                            .putString(KEY_TTS_MODEL, etTtsModel.getText().toString().trim())
                            .putString(KEY_VOICE_NAME, etVoice.getText().toString().trim())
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
        ttsClient.stop();
        ioExecutor.shutdownNow();
        ttsClient.shutdown();
    }
}
