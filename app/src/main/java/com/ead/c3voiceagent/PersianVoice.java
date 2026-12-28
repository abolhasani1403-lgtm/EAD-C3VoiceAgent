package com.ead.c3voiceagent;

import android.content.Context;
import android.media.*;
import java.io.*;
import java.util.Arrays;
import java.util.zip.*;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

/** Called on a single worker. One microphone and one PCM source for both engines. */
final class PersianVoice {
    interface Turn { boolean active(); void ready(); }
    static final class Result {
        final String text, label;
        Result(String t,String l){text=t;label=l;}
    }
    private Model model;
    private static synchronized File install(Context ctx) throws IOException {
        File root=ctx.getNoBackupFilesDir();
        File dest=new File(root,"fa042");
        if(new File(dest,"am/final.mdl").isFile())return dest;
        File stage=new File(root,"fa042.tmp");
        if(!stage.isDirectory()&&!stage.mkdirs())throw new IOException();
        String prefix=stage.getCanonicalPath()+File.separator;
        byte[] buf=new byte[32768];
        try(ZipInputStream zip=new ZipInputStream(new BufferedInputStream(ctx.getAssets().open("fa042.zip")))){
            ZipEntry entry;
            while((entry=zip.getNextEntry())!=null){
                if(entry.isDirectory())continue;
                File f=new File(stage,entry.getName().replaceFirst("^[^/]+/",""));
                if(!f.getCanonicalPath().startsWith(prefix))throw new IOException();
                File dir=f.getParentFile();
                if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
                try(OutputStream out=new FileOutputStream(f)){
                    int n;while((n=zip.read(buf))!=-1)out.write(buf,0,n);
                }
            }
        }
        if(!new File(stage,"am/final.mdl").isFile()||!stage.renameTo(dest))throw new IOException();
        return dest;
    }
    @android.annotation.SuppressLint("MissingPermission")
    Result listen(Context ctx, Turn turn, boolean identify) throws Exception {
        if(model==null)model=new Model(install(ctx).getAbsolutePath());
        if(!turn.active())return null;
        final int rate=16000, channel=AudioFormat.CHANNEL_IN_MONO, format=AudioFormat.ENCODING_PCM_16BIT;
        int min=AudioRecord.getMinBufferSize(rate,channel,format);
        if(min<0)throw new IOException();
        byte[] pcm=new byte[rate*2*14],block=new byte[3200];
        int count=0;
        try(Recognizer recognizer=new Recognizer(model,rate)){
            AudioRecord mic=new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,rate,channel,format,Math.max(16000,min*2));
            String text="";
            try{
                if(!turn.active())return null;
                mic.startRecording();turn.ready();
                while(turn.active()&&count+block.length<=pcm.length){
                    int n=mic.read(block,0,block.length);
                    if(n<=0)throw new IOException();
                    System.arraycopy(block,0,pcm,count,n);count+=n;
                    if(recognizer.acceptWaveForm(block,n)){
                        text=new JSONObject(recognizer.getResult()).optString("text").trim();
                        if(!text.isEmpty())break;
                        count=0;
                        if(!turn.active())return null;
                    }
                }
            }finally{mic.release();}
            if(!turn.active())return null;
            // Never act on a truncated sentence at the recording limit.
            if(text.isEmpty())return new Result("","مهمان");
            int begin=0,end=count;
            while(begin+6400<count && silent(pcm,begin))begin+=3200;
            begin=Math.max(0,begin-3200);
            while(end-begin>41600 && silent(pcm,end-3200))end-=3200;
            String label=identify?SpeakerTest.displayName(ctx,Arrays.copyOfRange(pcm,begin,end)):"مهمان";
            return new Result(text,label);
        }finally{Arrays.fill(pcm,(byte)0);Arrays.fill(block,(byte)0);}
    }
    private static boolean silent(byte[] pcm,int start){
        long energy=0;
        for(int i=start;i<start+3200;i+=2){int x=(pcm[i]&255)|(pcm[i+1]<<8);energy+=(long)x*x;}
        return energy<1600L*100*100;
    }
    void close(){if(model!=null){model.close();model=null;}}
}
