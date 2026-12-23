package com.ead.c3voiceagent;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.util.Base64;
import android.util.Log;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.TimeUnit;

/**
 * Natural Persian Text-to-Speech via Gemini 3.8 Flash-Lite TTS REST API.
 * Works on devices without local Persian TTS packs (e.g. Samsung Galaxy S23 FE).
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
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build();
    }

    public File synthesizeToWav(String apiKey, String ttsModel, String voiceName, String text) throws Exception {
        String model = (ttsModel == null || ttsModel.trim().isEmpty())
                ? "gemini-3.8-flash-lite-tts" : ttsModel.trim();
        String voice = (voiceName == null || voiceName.trim().isEmpty())
                ? "Aoede" : voiceName.trim();

        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + model + ":generateContent?key=" + apiKey.trim();

        JSONObject part = new JSONObject()
                .put("text", text)
                .put("speechMetadata", new JSONObject()
                        .put("style", "friendly, warm, cheerful, natural colloquial Persian"));

        JSONObject body = new JSONObject()
                .put("contents", new JSONArray().put(new JSONObject()
                        .put("parts", new JSONArray().put(part))))
                .put("generationConfig", new JSONObject()
                        .put("responseModalities", new JSONArray().put("AUDIO"))
                        .put("speechConfig", new JSONObject()
                                .put("voiceConfig", new JSONObject()
                                        .put("prebuiltVoiceConfig", new JSONObject()
                                                .put("voiceName", voice)))));

        Request req = new Request.Builder()
                .url(url)
                .post(RequestBody.create(body.toString(), JSON_TYPE))
                .build();

        try (Response resp = httpClient.newCall(req).execute()) {
            String respStr = resp.body() != null ? resp.body().string() : "";
            if (!resp.isSuccessful()) {
                throw new Exception("TTS HTTP " + resp.code() + ": " + respStr);
            }
            JSONObject root = new JSONObject(respStr);
            JSONArray candidates = root.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                throw new Exception("TTS empty response");
            }
            JSONArray parts = candidates.getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts");
            String b64 = null;
            for (int i = 0; i < parts.length(); i++) {
                JSONObject inline = parts.getJSONObject(i).optJSONObject("inlineData");
                if (inline != null && inline.has("data")) {
                    b64 = inline.getString("data");
                    break;
                }
            }
            if (b64 == null || b64.isEmpty()) {
                throw new Exception("TTS audio data missing");
            }
            byte[] audioBytes = Base64.decode(b64, Base64.DEFAULT);
            File outFile = new File(appContext.getCacheDir(), "gemini_reply.wav");
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(audioBytes);
            }
            return outFile;
        }
    }

    public synchronized void playWavFile(File wavFile) {
        stop();
        try {
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            mediaPlayer.setDataSource(wavFile.getAbsolutePath());
            mediaPlayer.setOnCompletionListener(mp -> stop());
            mediaPlayer.setOnErrorListener((mp, what, extra) -> {
                Log.e(TAG, "MediaPlayer error: " + what + "/" + extra);
                stop();
                return true;
            });
            mediaPlayer.prepare();
            mediaPlayer.start();
        } catch (Exception e) {
            Log.e(TAG, "playWavFile error", e);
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
