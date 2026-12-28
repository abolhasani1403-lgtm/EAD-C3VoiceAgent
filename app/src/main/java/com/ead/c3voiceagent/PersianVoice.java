package com.ead.c3voiceagent;

import android.content.Context;
import android.media.*;
import java.io.*;
import java.util.Arrays;
import java.util.zip.*;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

/** Offline speech recognition only. */
final class PersianVoice {
    interface Turn { boolean active(); void ready(); }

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
    String listen(Context ctx, Turn turn) throws Exception {
        if(model==null)model=new Model(install(ctx).getAbsolutePath());
        if(!turn.active())return null;
        final int rate=16000, channel=AudioFormat.CHANNEL_IN_MONO, format=AudioFormat.ENCODING_PCM_16BIT;
        int min=AudioRecord.getMinBufferSize(rate,channel,format);
        if(min<0)throw new IOException();
        byte[] block=new byte[3200];
        int count=0;
        try(Recognizer recognizer=new Recognizer(model,rate)){
            AudioRecord mic=new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,rate,channel,format,Math.max(16000,min*2));
            String text="";
            try{
                if(!turn.active())return null;
                mic.startRecording();turn.ready();
                while(turn.active()&&count+block.length<=rate*2*14){
                    int n=mic.read(block,0,block.length);
                    if(n<=0)throw new IOException();
                    count+=n;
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
            return text;
        }finally{Arrays.fill(block,(byte)0);}
    }
    void close(){if(model!=null){model.close();model=null;}}
}
