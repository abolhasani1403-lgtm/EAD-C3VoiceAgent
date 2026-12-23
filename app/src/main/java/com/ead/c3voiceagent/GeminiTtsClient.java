package com.ead.c3voiceagent;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.util.Log;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.concurrent.TimeUnit;

/**
 * Natural Persian TTS via GapGPT OpenAI-compatible /v1/audio/speech endpoint.
 * Supports WAV/MP3 automatically and caches repeated replies locally to save API credit.
 */
public class GeminiTtsClient {
    private static final String TAG = "GeminiTtsClient";
    private static final MediaType JSON_TYPE = MediaType.get("application/json; charset=utf-8");

    private final OkHttpClient httpClient;
    private final Context appContext;
    private MediaPlayer mediaPlayer;

    public GeminiTtsClient(Context context) {
        this.appContext = context.getApplicationContext();
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build();
    }

    private String hashKey(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(input.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", dig[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(input.hashCode());
        }
    }

    private static String shortError(int code, String body) {
        if (code == 401 || code == 403) return "کلید API برای TTS نامعتبر است (" + code + ")";
        if (code == 404) { String c = body == null ? "" : body.replaceAll("\\s+", " ").trim(); if (c.length() > 140) c = c.substring(0, 140); return "404: " + c; }
        if (code == 429) return "سهمیه/محدودیت TTS پر شده (429)";
        String clean = body == null ? "" : body.replaceAll("\\s+", " ").trim();
        if (clean.length() > 160) clean = clean.substring(0, 160) + "...";
        return "TTS HTTP " + code + (clean.isEmpty() ? "" : ": " + clean);
    }

    public File synthesize(String baseUrl, String apiKey, String ttsModel, String voiceName, String text) throws Exception {
        String base = GeminiRestAgent.normalizeBaseUrl(baseUrl);
        String model = (ttsModel == null || ttsModel.trim().isEmpty())
                ? "gemini-3.8-flash-tts" : ttsModel.trim();
        String voice = (voiceName == null || voiceName.trim().isEmpty())
                ? "Aoede" : voiceName.trim();

        // Check local cache first (0ms playback & zero API cost for repeated phrases)
        File cacheDir = new File(appContext.getCacheDir(), "tts_cache");
        if (!cacheDir.exists()) cacheDir.mkdirs();
        File cachedFile = new File(cacheDir, hashKey(model + "|" + voice + "|" + text) + ".audio");
        if (cachedFile.exists() && cachedFile.length() > 256) {
            return cachedFile;
        }

        String url = base + "/audio/speech";
        JSONObject body = new JSONObject()
                .put("model", model)
                .put("voice", voice)
                .put("input", text)
                .put("response_format", "wav");

        Request req = new Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer " + apiKey.trim())
                .addHeader("Content-Type", "application/json")
                .post(RequestBody.create(body.toString(), JSON_TYPE))
                .build();

        try (Response resp = httpClient.newCall(req).execute()) {
            if (!resp.isSuccessful()) {
                String errBody = resp.body() != null ? resp.body().string() : "";
                throw new Exception(shortError(resp.code(), errBody));
            }
            byte[] audioBytes = resp.body() != null ? resp.body().bytes() : new byte[0];
            if (audioBytes.length < 100) {
                throw new Exception("فایل صوتی دریافت‌شده خالی است");
            }
            try (FileOutputStream fos = new FileOutputStream(cachedFile)) {
                fos.write(audioBytes);
            }
            return cachedFile;
        }
    }

    public synchronized void playAudioFile(File audioFile) {
        stop();
        try {
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            mediaPlayer.setDataSource(audioFile.getAbsolutePath());
            mediaPlayer.setOnCompletionListener(mp -> stop());
            mediaPlayer.setOnErrorListener((mp, what, extra) -> {
                Log.e(TAG, "MediaPlayer error: " + what + "/" + extra);
                stop();
                return true;
            });
            mediaPlayer.prepare();
            mediaPlayer.start();
        } catch (Exception e) {
            Log.e(TAG, "playAudioFile error", e);
            stop();
        }
    }

    public synchronized void stop() {
        if (mediaPlayer != null) {
            try {
                if (mediaPlayer.isPlaying()) mediaPlayer.stop();
                mediaPlayer.release();
            } catch (Exception ignored) {}
            mediaPlayer = null;
        }
    }
}
