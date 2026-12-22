package com.ead.c3voiceagent;

import android.annotation.SuppressLint;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.util.Base64;
import android.util.Log;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class GeminiLiveClient {
    private static final String TAG = "GeminiLiveClient";
    private static final int INPUT_SAMPLE_RATE = 16000;
    private static final int OUTPUT_SAMPLE_RATE = 24000;

    public interface Listener {
        void onStateChanged(String status, boolean active);
        void onLog(String role, String text);
        void onToolCall(String callId, String name, JSONObject args);
        void onError(String message);
    }

    private final OkHttpClient wsClient;
    private final Listener listener;
    private final ExecutorService audioExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean setupDone = new AtomicBoolean(false);

    private WebSocket webSocket;
    private AudioRecord audioRecord;
    private AudioTrack audioTrack;

    public GeminiLiveClient(Listener listener) {
        this.listener = listener;
        this.wsClient = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build();
    }

    public boolean isRunning() {
        return running.get();
    }

    public void start(String apiKey, String modelName, String voiceName) {
        if (running.getAndSet(true)) return;
        setupDone.set(false);

        String cleanModel = (modelName == null || modelName.trim().isEmpty())
                ? "gemini-4-live" : modelName.trim();
        if (!cleanModel.startsWith("models/")) {
            cleanModel = "models/" + cleanModel;
        }
        String cleanVoice = (voiceName == null || voiceName.trim().isEmpty())
                ? "Aoede" : voiceName.trim();

        String wsUrl = "wss://generativelanguage.googleapis.com/ws/"
                + "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
                + "?key=" + apiKey.trim();

        initAudioTrack();
        listener.onStateChanged("در حال اتصال به Gemini Live...", true);

        final String finalModel = cleanModel;
        final String finalVoice = cleanVoice;

        Request request = new Request.Builder().url(wsUrl).build();
        webSocket = wsClient.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket ws, Response response) {
                listener.onLog("سیستم", "سوکت باز شد، در حال ارسال تنظیمات مدل...");
                try {
                    JSONObject setupMsg = buildSetupMessage(finalModel, finalVoice);
                    ws.send(setupMsg.toString());
                } catch (Exception e) {
                    listener.onError("خطا در ارسال تنظیمات: " + e.getMessage());
                    stop();
                }
            }

            @Override
            public void onMessage(WebSocket ws, String text) {
                handleServerMessage(text);
            }

            @Override
            public void onMessage(WebSocket ws, ByteString bytes) {
                if (bytes != null) {
                    handleServerMessage(bytes.utf8());
                }
            }

            @Override
            public void onClosing(WebSocket ws, int code, String reason) {
                Log.w(TAG, "WebSocket closing: " + code + " " + reason);
                listener.onLog("سیستم", "اتصال بسته شد (" + code + "): " + reason);
                ws.close(code, reason);
            }

            @Override
            public void onFailure(WebSocket ws, Throwable t, Response response) {
                String msg = t != null ? t.getMessage() : "خطای نامشخص";
                if (response != null) {
                    msg = "HTTP " + response.code() + " - " + msg;
                }
                Log.e(TAG, "WebSocket failure: " + msg, t);
                if (running.get()) {
                    listener.onError("خطای اتصال WebSocket: " + msg);
                }
                stop();
            }

            @Override
            public void onClosed(WebSocket ws, int code, String reason) {
                Log.i(TAG, "WebSocket closed: " + code + " " + reason);
                if (reason != null && !reason.isEmpty() && !"User stopped".equals(reason)) {
                    listener.onLog("سیستم", "پایان اتصال (" + code + "): " + reason);
                }
                stop();
            }
        });
    }

    private JSONObject buildSetupMessage(String model, String voiceName) throws Exception {
        JSONObject lightProps = new JSONObject();
        lightProps.put("state", new JSONObject()
                .put("type", "STRING")
                .put("enum", new JSONArray().put("on").put("off"))
                .put("description", "Turn the LED light on or off"));
        lightProps.put("r", new JSONObject().put("type", "INTEGER").put("description", "Red 0-255"));
        lightProps.put("g", new JSONObject().put("type", "INTEGER").put("description", "Green 0-255"));
        lightProps.put("b", new JSONObject().put("type", "INTEGER").put("description", "Blue 0-255"));
        lightProps.put("brightness", new JSONObject().put("type", "INTEGER").put("description", "Exact brightness 1 to 100"));
        lightProps.put("step", new JSONObject().put("type", "INTEGER").put("description", "Relative brightness step: -25 to dim, +25 to brighten"));

        JSONObject controlLightDecl = new JSONObject()
                .put("name", "control_light")
                .put("description", "Control the WS2812 RGB light on ESP32-C3 GPIO 8 (on/off, color RGB, brightness 1-100%, or relative +/-25% step).")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", lightProps));

        JSONObject controlAcDecl = new JSONObject()
                .put("name", "control_ac")
                .put("description", "Turn the AC (cooler) on ESP32-C3 GPIO 10 on or off.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("state", new JSONObject()
                                        .put("type", "STRING")
                                        .put("enum", new JSONArray().put("on").put("off"))
                                        .put("description", "on or off")))
                        .put("required", new JSONArray().put("state")));

        JSONObject getStatusDecl = new JSONObject()
                .put("name", "get_home_status")
                .put("description", "Read current status of light (on/off, color RGB, brightness %) and AC from ESP32-C3.")
                .put("parameters", new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject()));

        JSONArray fnDecls = new JSONArray()
                .put(controlLightDecl)
                .put(controlAcDecl)
                .put(getStatusDecl);

        String systemPrompt =
                "تو یک دستیار هوشمند خانگی صمیمی، شوخ و محاوره‌ای به زبان فارسی هستی. "
                + "همیشه کوتاه، طبیعی و به فارسی محاوره‌ای جواب بده. "
                + "وقتی کاربر گفت چراغ رو روشن یا خاموش کن، یا رنگش رو عوض کن (مثلاً قرمز، آبی، سبز، زرد، بنفش، نارنجی، سفید، گرم)، "
                + "یا شدت نور رو کم کن (step=-25) یا زیاد کن (step=25) یا عدد دقیق گفت، حتماً تابع control_light را صدا بزن. "
                + "وقتی گفت کولر رو روشن یا خاموش کن، حتماً تابع control_ac را صدا بزن. "
                + "اگر وضعیت رو پرسید، get_home_status را صدا بزن. "
                + "فقط بعد از دریافت نتیجه تابع به کاربر تأیید بده.";

        JSONObject setup = new JSONObject()
                .put("model", model)
                .put("generationConfig", new JSONObject()
                        .put("responseModalities", new JSONArray().put("AUDIO"))
                        .put("speechConfig", new JSONObject()
                                .put("voiceConfig", new JSONObject()
                                        .put("prebuiltVoiceConfig", new JSONObject()
                                                .put("voiceName", voiceName)))))
                .put("systemInstruction", new JSONObject()
                        .put("parts", new JSONArray().put(new JSONObject().put("text", systemPrompt))))
                .put("inputAudioTranscription", new JSONObject())
                .put("outputAudioTranscription", new JSONObject())
                .put("tools", new JSONArray().put(new JSONObject().put("functionDeclarations", fnDecls)));

        return new JSONObject().put("setup", setup);
    }

    private void handleServerMessage(String jsonText) {
        try {
            JSONObject root = new JSONObject(jsonText);

            if (root.has("setupComplete")) {
                setupDone.set(true);
                listener.onStateChanged("متصل — در حال گوش دادن...", true);
                listener.onLog("سیستم", "اتصال صوتی برقرار شد. می‌توانید فارسی صحبت کنید.");
                startMicStreaming();
                return;
            }

            if (root.has("toolCall")) {
                JSONObject toolCall = root.getJSONObject("toolCall");
                JSONArray calls = toolCall.optJSONArray("functionCalls");
                if (calls != null) {
                    for (int i = 0; i < calls.length(); i++) {
                        JSONObject call = calls.getJSONObject(i);
                        String id = call.optString("id", "");
                        String name = call.optString("name", "");
                        JSONObject args = call.optJSONObject("args");
                        if (args == null) args = new JSONObject();
                        listener.onToolCall(id, name, args);
                    }
                }
            }

            if (root.has("serverContent")) {
                JSONObject sc = root.getJSONObject("serverContent");

                if (sc.optBoolean("interrupted", false)) {
                    flushAudioOutput();
                }

                JSONObject inTrans = sc.optJSONObject("inputTranscription");
                if (inTrans != null) {
                    String txt = inTrans.optString("text", "").trim();
                    if (!txt.isEmpty()) listener.onLog("شما", txt);
                }

                JSONObject outTrans = sc.optJSONObject("outputTranscription");
                if (outTrans != null) {
                    String txt = outTrans.optString("text", "").trim();
                    if (!txt.isEmpty()) listener.onLog("دستیار", txt);
                }

                JSONObject modelTurn = sc.optJSONObject("modelTurn");
                if (modelTurn != null) {
                    JSONArray parts = modelTurn.optJSONArray("parts");
                    if (parts != null) {
                        for (int i = 0; i < parts.length(); i++) {
                            JSONObject p = parts.getJSONObject(i);
                            JSONObject inline = p.optJSONObject("inlineData");
                            if (inline != null) {
                                String b64 = inline.optString("data", "");
                                if (!b64.isEmpty()) {
                                    byte[] pcm = Base64.decode(b64, Base64.NO_WRAP);
                                    playAudioChunk(pcm);
                                }
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Parse error: " + e.getMessage(), e);
        }
    }

    public void sendToolResponse(String callId, String name, JSONObject result) {
        if (webSocket == null || !running.get()) return;
        try {
            JSONObject fr = new JSONObject()
                    .put("id", callId)
                    .put("name", name)
                    .put("response", new JSONObject().put("result", result));
            JSONObject msg = new JSONObject()
                    .put("toolResponse", new JSONObject()
                            .put("functionResponses", new JSONArray().put(fr)));
            webSocket.send(msg.toString());
        } catch (Exception e) {
            Log.e(TAG, "sendToolResponse error", e);
        }
    }

    public void sendTextMessage(String text) {
        if (webSocket == null || !running.get() || !setupDone.get()) return;
        try {
            JSONObject msg = new JSONObject()
                    .put("realtimeInput", new JSONObject().put("text", text));
            webSocket.send(msg.toString());
            listener.onLog("شما", text);
        } catch (Exception e) {
            Log.e(TAG, "sendTextMessage error", e);
        }
    }

    private void initAudioTrack() {
        int minBuf = AudioTrack.getMinBufferSize(
                OUTPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
        );
        audioTrack = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(OUTPUT_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build())
                .setBufferSizeInBytes(Math.max(minBuf * 2, 8192))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        audioTrack.play();
    }

    private void playAudioChunk(byte[] pcm) {
        if (audioTrack != null && running.get()) {
            try {
                audioTrack.write(pcm, 0, pcm.length);
            } catch (Exception ignored) {}
        }
    }

    private void flushAudioOutput() {
        if (audioTrack != null) {
            try {
                audioTrack.pause();
                audioTrack.flush();
                audioTrack.play();
            } catch (Exception ignored) {}
        }
    }

    @SuppressLint("MissingPermission")
    private void startMicStreaming() {
        audioExecutor.execute(() -> {
            int minBuf = AudioRecord.getMinBufferSize(
                    INPUT_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
            );
            int bufSize = Math.max(minBuf, 3200);
            try {
                audioRecord = new AudioRecord(
                        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                        INPUT_SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufSize
                );
                audioRecord.startRecording();
                byte[] buffer = new byte[3200]; // 100ms of 16kHz 16-bit mono

                while (running.get() && setupDone.get()) {
                    int read = audioRecord.read(buffer, 0, buffer.length);
                    if (read > 0 && webSocket != null) {
                        String b64 = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP);
                        JSONObject audioMsg = new JSONObject()
                                .put("realtimeInput", new JSONObject()
                                        .put("audio", new JSONObject()
                                                .put("data", b64)
                                                .put("mimeType", "audio/pcm;rate=16000")));
                        webSocket.send(audioMsg.toString());
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Mic streaming error", e);
                if (running.get()) {
                    listener.onError("خطا در میکروفون: " + e.getMessage());
                }
            } finally {
                releaseMic();
            }
        });
    }

    private void releaseMic() {
        if (audioRecord != null) {
            try {
                if (audioRecord.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop();
                }
                audioRecord.release();
            } catch (Exception ignored) {}
            audioRecord = null;
        }
    }

    public void stop() {
        if (!running.getAndSet(false)) return;
        setupDone.set(false);
        releaseMic();

        if (webSocket != null) {
            try {
                webSocket.close(1000, "User stopped");
            } catch (Exception ignored) {}
            webSocket = null;
        }
        if (audioTrack != null) {
            try {
                audioTrack.stop();
                audioTrack.release();
            } catch (Exception ignored) {}
            audioTrack = null;
        }
        listener.onStateChanged("قطع شده", false);
    }
}
