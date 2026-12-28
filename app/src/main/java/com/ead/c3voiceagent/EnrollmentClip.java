package com.ead.c3voiceagent;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Base64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

// Four seconds of mono PCM16, little endian. Quality checks are not identity checks.
final class EnrollmentClip {
    static final int RATE = 16000;
    interface Progress { void update(int samples); }
    Progress progress;
    volatile boolean cancelled;

    @android.annotation.SuppressLint("MissingPermission")
    String record(long person, int slot) throws Exception {
        int channel = AudioFormat.CHANNEL_IN_MONO, format = AudioFormat.ENCODING_PCM_16BIT;
        int min = AudioRecord.getMinBufferSize(RATE, channel, format);
        if (min <= 0 || cancelled) throw new IllegalStateException();
        short[] pcm = new short[4 * RATE];
        AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                RATE, channel, format, Math.max(min * 2, RATE));
        try {
            try {
                if (cancelled || mic.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException();
                mic.startRecording();
                if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException();
                if(progress!=null) progress.update(0);
                int pos = 0;
                while (pos < pcm.length && !cancelled) {
                    int n = mic.read(pcm, pos, Math.min(640, pcm.length - pos));
                    if (n <= 0) throw new IllegalStateException();
                    int before = pos;
                    pos += n;
                    if(progress!=null && (before/1600 != pos/1600)) progress.update(pos);
                }
            } finally { mic.release(); }
            if (cancelled) return null;
            int active = 0, clipped = 0;
            for (int i = 0; i < pcm.length; i += 320) {
                long energy = 0;
                for (int j = i; j < i + 320; j++) {
                    int x = pcm[j];
                    energy += x * x;
                    if (Math.abs(x) >= 32760) clipped++;
                }
                if (energy > 320L * 250 * 250) active++;
            }
            if (active < 60 || clipped > pcm.length / 100) return null;
            ByteBuffer bytes = ByteBuffer.allocate(pcm.length * 2).order(ByteOrder.LITTLE_ENDIAN);
            bytes.asShortBuffer().put(pcm);
            try {
                return PrivateSettings.seal("pcm16.v1." + person + "." + slot,
                        Base64.encodeToString(bytes.array(), Base64.NO_WRAP));
            } finally { Arrays.fill(bytes.array(), (byte)0); }
        } finally { Arrays.fill(pcm, (short)0); }
    }
}
