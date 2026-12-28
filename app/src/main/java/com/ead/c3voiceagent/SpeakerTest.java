package com.ead.c3voiceagent;

import android.content.Context;
import android.database.Cursor;
import android.util.Base64;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

// Diagnostic only: no score grants permissions.
final class SpeakerTest {
    private static float[] vector(SpeakerEmbeddingExtractor model, long id, int slot, String sealed) throws Exception {
        byte[] bytes = Base64.decode(PrivateSettings.open("pcm16.v1."+id+"."+slot,sealed), Base64.NO_WRAP);
        float[] samples = new float[id==0 ? bytes.length/2 : EnrollmentClip.RATE*4];
        OnlineStream stream = model.createStream();
        try {
            if (bytes.length != samples.length*2) throw new IllegalArgumentException();
            ByteBuffer pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            for (int i=0;i<samples.length;i++) samples[i]=pcm.getShort()/32768f;
            stream.acceptWaveform(samples,EnrollmentClip.RATE);
            stream.inputFinished();
            if (!model.isReady(stream)) throw new IllegalStateException();
            float[] v=model.compute(stream);
            double norm=0;
            for(float x:v) norm+=x*x;
            if (!(norm>0) || Double.isInfinite(norm)) throw new IllegalStateException();
            norm=Math.sqrt(norm);
            for(int i=0;i<v.length;i++) v[i]/=norm;
            return v;
        } finally {
            stream.release(); Arrays.fill(bytes,(byte)0); Arrays.fill(samples,0f);
        }
    }
    static String run(Context context, EnrollmentClip job) throws Exception {
        String probe=job.record(0,0);
        if (probe==null) return "نمونه مناسب نبود؛ دوباره تلاش کنید";
        return compare(context,job,probe,false);
    }
    // Optional recognizer callback: mono big-endian PCM16, rate unspecified.
    // Assume 16 kHz for a display hint only. Never use this for access.
    static String displayName(Context context,byte[] audio) {
        try {
            if(audio.length<38400 || audio.length%2!=0 || !context.getDatabasePath("household.db").exists())return "مهمان";
            for(int i=0;i<audio.length;i+=2){byte b=audio[i];audio[i]=audio[i+1];audio[i+1]=b;}
            String sealed=PrivateSettings.seal("pcm16.v1.0.0",Base64.encodeToString(audio,Base64.NO_WRAP));
            return compare(context,new EnrollmentClip(),sealed,true);
        } catch(Exception | LinkageError ignored){return "مهمان";}
        finally {Arrays.fill(audio,(byte)0);}
    }
    private static String compare(Context context,EnrollmentClip job,String probe,boolean display) throws Exception {
        SpeakerEmbeddingExtractor model=new SpeakerEmbeddingExtractor(context.getAssets(),
                new SpeakerEmbeddingExtractorConfig("speaker.onnx",2,false,"cpu"));
        try {
            float[] query=vector(model,0,0,probe);
            double best=-2,second=-2,sum=0;
            String name=null;
            try (android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                    context.getDatabasePath("household.db").getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                 Cursor c=db.rawQuery("SELECT p.id,p.name,c.slot,c.sealed FROM people p JOIN clips c ON p.id=c.person WHERE p.id IN (SELECT person FROM clips GROUP BY person HAVING COUNT(*)=3) ORDER BY p.id,c.slot",null)) {
                while(c.moveToNext()) {
                    if(job.cancelled) return "لغو شد";
                    int slot=c.getInt(2);
                    float[] known=vector(model,c.getLong(0),slot,c.getString(3));
                    for(int i=0;i<query.length;i++) sum+=query[i]*known[i];
                    if(slot==3) {
                        double score=sum/3; sum=0;
                        if(score>best){second=best;best=score;name=c.getString(1);}
                        else second=Math.max(second,score);
                    }
                }
            }
            if(display) return name!=null && best>=0.55 && best-second>=0.10 ? name+" (احتمالی)" : "مهمان";
            if(name==null) return "ابتدا سه نمونه برای یک کاربر ذخیره کنید";
            String label=best>=0.55 && best-second>=0.10 ? "مشابه با: "+name : "ناشناس یا نامطمئن";
            return label+String.format(java.util.Locale.ROOT,"\nشباهت کسینوسی: %.3f",best)+"\nنتیجه آزمایشی است و مجوز دسترسی نیست.";
        } finally {model.release();}
    }
}
