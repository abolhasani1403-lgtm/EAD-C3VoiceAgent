package com.ead.c3voiceagent;

import android.Manifest;
import android.app.KeyguardManager;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.speech.tts.*;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends AppCompatActivity {
    private static final String SECRET="api.encrypted", SHARE="live.share.notes", LEARN="live.learn.preferences";
    private static final String MODEL="google_control", IP="esp_ip", TALK="speak_reply", FAST="fast_local";
    private final ExecutorService audio=Executors.newSingleThreadExecutor(), io=Executors.newSingleThreadExecutor();
    private final PersianVoice voice=new PersianVoice();
    private final Esp32Client esp=new Esp32Client();
    private final Handler main=new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private Household household;
    private AlertDialog settings;
    private TextToSpeech tts;
    private boolean canSpeak,continuous,busy,foreground;
    private volatile int turn;
    private volatile Grant grant;
    private TextView status,hint,log,lamp,ac;
    private Button mic,loop;
    private JSONObject state=new JSONObject();
    private static final class Grant {
        final long person,until=SystemClock.elapsedRealtime()+1800000L;
        final boolean learn;
        final GeminiRestAgent agent=new GeminiRestAgent();
        String notes;
        Grant(long id,String n,boolean l){person=id;notes=n;learn=l;}
    }
    private final ActivityResultLauncher<Intent> unlock=registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),r->{
        if(r.getResultCode()==RESULT_OK&&!isFinishing()&&!isDestroyed())openSettings();
        else hint.setText("تنظیمات قفل است");
    });
    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setContentView(R.layout.activity_main);
        prefs=getSharedPreferences("c3_voice_prefs_v23",MODE_PRIVATE);
        household=new Household(this);
        if(prefs.contains("google_api_key"))try{
            String key=prefs.contains(SECRET)?prefs.getString(SECRET,""):PrivateSettings.seal(SECRET,prefs.getString("google_api_key",""));
            prefs.edit().putString(SECRET,key).remove("google_api_key").apply();
        }catch(Exception ignored){}
        status=findViewById(R.id.tvConnectionStatus);hint=findViewById(R.id.tvMicHint);log=findViewById(R.id.tvLog);
        log.setSaveEnabled(false);lamp=findViewById(R.id.tvLightStatus);ac=findViewById(R.id.tvAcStatus);
        mic=findViewById(R.id.btnMicToggle);loop=findViewById(R.id.btnLive);
        mic.setOnClickListener(v->toggle(false));loop.setOnClickListener(v->toggle(true));
        findViewById(R.id.btnSettings).setOnClickListener(v->authenticate());
        findViewById(R.id.btnClearLog).setOnClickListener(v->log.setText(""));
        hint.setOnLongClickListener(v->{lock();return true;});
        tts=new TextToSpeech(this,s->main.post(()->{
            if(s!=TextToSpeech.SUCCESS||isDestroyed()||tts==null)return;
            try{
                Set<Voice> voices=tts.getVoices();
                if(voices!=null)for(Voice v:voices)if("fa".equals(v.getLocale().getLanguage())&&!v.isNetworkConnectionRequired()&&!v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)){
                    canSpeak=tts.setVoice(v)==TextToSpeech.SUCCESS;if(canSpeak)break;
                }
            }catch(RuntimeException ignored){}
        }));
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener(){
            public void onStart(String id){}
            public void onDone(String id){main.post(()->{if(id.equals("u"+turn))finishTurn(turn);});}
            public void onError(String id){onDone(id);}
        });
        refresh();idle();
    }
    private void authenticate(){
        lock();KeyguardManager kg=getSystemService(KeyguardManager.class);
        Intent i=kg!=null&&kg.isDeviceSecure()?kg.createConfirmDeviceCredentialIntent("مدیریت خانه","قفل گوشی را تأیید کنید"):null;
        if(i==null){hint.setText("برای مدیریت، قفل امن گوشی لازم است");return;}
        unlock.launch(i);
    }
    private void lock(){
        grant=null;stopVoice();log.setText("");household.lock();
        if(settings!=null)settings.dismiss();
    }
    @Override protected void onResume(){super.onResume();foreground=true;}
    @Override protected void onPause(){foreground=false;lock();super.onPause();}
    @Override protected void onDestroy(){
        main.removeCallbacksAndMessages(null);audio.execute(voice::close);audio.shutdown();io.shutdownNow();
        tts.shutdown();super.onDestroy();
    }
    void activate(long id,String notes,boolean sharing,boolean learning){
        lock();if(!household.permits(id,new JSONArray())){hint.setText("دسترسی منقضی یا مسدود است");return;}
        boolean share=sharing&&prefs.getBoolean(SHARE,false);
        Grant g=new Grant(id,share?notes:"",share&&learning&&prefs.getBoolean(LEARN,false));
        grant=g;idle();main.postDelayed(()->{if(grant==g)lock();},1800000L);
    }
    private boolean allowed(Grant g,JSONArray actions){
        return g!=null&&grant==g&&SystemClock.elapsedRealtime()<g.until&&household.permits(g.person,actions);
    }
    boolean enrollmentReady(){return !busy&&checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED;}
    private void idle(){
        busy=false;continuous=false;mic.setEnabled(true);loop.setEnabled(true);
        mic.setText("فرمان تکی");loop.setText("گفت‌وگوی پیوسته");
        mic.setBackgroundResource(R.drawable.mic_btn_idle);loop.setBackgroundResource(R.drawable.mic_btn_idle);
        hint.setText(grant==null?"مهمان • برای کنترل، نشست کاربر را در تنظیمات فعال کنید":"نشست فعال • برای خروج این متن را نگه دارید");
    }
    private void stopVoice(){++turn;if(tts!=null)tts.stop();idle();}
    private void toggle(boolean repeat){
        if(busy){stopVoice();return;}
        if(!enrollmentReady()){requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},21);return;}
        continuous=repeat;busy=true;Button active=repeat?loop:mic;
        active.setText("توقف");active.setBackgroundResource(repeat?R.drawable.live_active:R.drawable.mic_btn_active);
        (repeat?mic:loop).setEnabled(false);listen();
    }
    @Override public void onRequestPermissionsResult(int code,String[] p,int[] r){
        super.onRequestPermissionsResult(code,p,r);
        if(code==21)hint.setText(enrollmentReady()?"میکروفون آماده است":"مجوز میکروفون داده نشد");
    }
    private void listen(){
        if(!foreground||!busy)return;
        final int t=++turn;final Grant g=grant;
        if(g!=null&&!allowed(g,new JSONArray())){lock();return;}
        hint.setText("آماده‌سازی گفتار فارسی روی گوشی…");
        main.postDelayed(()->{if(turn==t){stopVoice();hint.setText("مهلت پاسخ تمام شد");}},65000);
        audio.execute(()->{
            try{
                PersianVoice.Result r=voice.listen(getApplicationContext(),new PersianVoice.Turn(){
                    public boolean active(){return turn==t;}
                    public void ready(){main.post(()->{if(t==turn)hint.setText("در حال شنیدن • فارسی صحبت کنید");});}
                },g!=null);
                main.post(()->{
                    if(t!=turn||!foreground||r==null||grant!=g)return;
                    if(!hasWindowFocus()){stopVoice();return;}
                    if(r.text.isEmpty()){finishTurn(t);return;}
                    if(r.text.matches("(پایان گفتگو|پایان گفت و گو|توقف گفتگو|خداحافظ)")){stopVoice();return;}
                    if(g!=null&&(!allowed(g,new JSONArray())||!household.matches(g.person,r.label))){
                        reply(t,"صدا با نشست فعال تطبیق ندارد؛ درخواستی ارسال نشد");return;
                    }
                    append(r.label,r.text);handle(t,g,r.text);
                });
            }catch(Exception|LinkageError e){main.post(()->{if(t==turn){stopVoice();hint.setText("خطای موتور گفتار یا میکروفون: "+e.getClass().getSimpleName());}});}
        });
    }
    private void finishTurn(int t){
        if(turn!=t)return;int next=++turn;
        if(!continuous){idle();return;}
        hint.setText("نوبت بعدی…");main.postDelayed(()->{if(turn==next)listen();},500);
    }
    private void append(String who,String text){
        String s=log.getText()+"\n"+who+": "+text;log.setText(s.substring(Math.max(0,s.length()-3000)));
    }
    private void reply(int t,String text){
        if(turn!=t||!foreground)return;
        append("دستیار",text);hint.setText("پاسخ دستیار");
        if(canSpeak&&prefs.getBoolean(TALK,true)&&tts.speak(text,TextToSpeech.QUEUE_FLUSH,null,"u"+t)==TextToSpeech.SUCCESS)return;
        finishTurn(t);
    }
    private String key() throws Exception{return PrivateSettings.open(SECRET,prefs.getString(SECRET,""));}
    private void handle(int t,Grant g,String text){
        hint.setText("در حال پردازش…");
        boolean explicit=text.startsWith("یادت باشه ")||text.startsWith("به خاطر بسپار ");
        if(explicit||text.matches(".*(دوست دارم|ترجیح می دهم|ترجیح میدم|علاقه دارم).*")){
            if(g!=null&&g.learn&&allowed(g,new JSONArray())){
                String note=text.replaceFirst("^(یادت باشه|به خاطر بسپار) +","");
                String result=household.remember(g.person,note);
                if(result.equals("ذخیره شد"))g.notes=(g.notes+"\n"+note).trim();
                reply(t,result);return;
            }
            if(explicit){reply(t,"ذخیره ترجیحات مجاز نیست");return;}
        }
        boolean command=CommandGate.request(text);
        if(command&&g==null){reply(t,"برای کنترل تجهیزات نشست مجاز لازم است");return;}
        if(command&&prefs.getBoolean(FAST,true)){
            JSONObject local=LocalCommandParser.tryParse(text);
            if(local!=null){process(t,g,text,local);return;}
        }
        String api;
        try{api=key();}catch(Exception e){reply(t,"کلید قابل خواندن نیست");return;}
        if(api.isEmpty()){reply(t,"کلید Gemini تنظیم نشده است");return;}
        String model=prefs.getString(MODEL,"gemini-3.5-flash-lite");
        JSONObject snapshot=g==null?null:state;
        String notes=g==null?"":g.notes;
        GeminiRestAgent agent=g==null?new GeminiRestAgent():g.agent;
        io.execute(()->{
            if(turn!=t||(g!=null&&!allowed(g,new JSONArray())))return;
            try{
                JSONObject response=agent.send(notes,api,model,text,snapshot);
                main.post(()->{if(t==turn)process(t,g,text,response);});
            }catch(Exception e){main.post(()->reply(t,"پاسخ Gemini دریافت نشد؛ کلید، مدل و اینترنت را بررسی کنید"));}
        });
    }
    private void process(int t,Grant g,String text,JSONObject result){
        if(t!=turn||!foreground)return;
        if(g!=null&&!allowed(g,new JSONArray())){lock();return;}
        JSONArray actions=result.optJSONArray("actions");
        if(actions==null){reply(t,"پاسخ نامعتبر است");return;}
        if(actions.length()==0){reply(t,result.optString("reply","پاسخی دریافت نشد"));return;}
        if(!CommandGate.valid(text,actions)||!allowed(g,actions)){reply(t,"فرمان نامعتبر یا غیرمجاز است");return;}
        String ip=prefs.getString(IP,"");
        if(ip.isEmpty()){reply(t,"آدرس برد تنظیم نشده است");return;}
        io.execute(()->{
            try{
                for(int i=0;i<actions.length();i++){
                    if(turn!=t||!allowed(g,actions)||!ip.equals(prefs.getString(IP,""))){main.post(()->reply(t,"اجرا متوقف شد؛ وضعیت برد را بررسی کنید"));return;}
                    JSONObject a=actions.getJSONObject(i);
                    String power=a.optString("state","");
                    JSONObject st="ac".equals(a.optString("device"))?esp.controlAc(ip,power):esp.controlLight(ip,power,num(a,"r"),num(a,"g"),num(a,"b"),num(a,"brightness"),num(a,"step"));
                    if(!CommandGate.confirmed(a,st))throw new IllegalStateException();
                    main.post(()->{if(t==turn)update(st);});
                }
                main.post(()->reply(t,"برد اجرای فرمان را تأیید کرد"));
            }catch(Exception e){main.post(()->{if(t==turn){reply(t,"اجرای کامل تأیید نشد؛ وضعیت برد را بررسی کنید");refresh();}});}
        });
    }
    private static Integer num(JSONObject a,String k){return a.isNull(k)?null:Integer.valueOf(a.optInt(k));}
    private void refresh(){
        String ip=prefs.getString(IP,"");state=new JSONObject();lamp.setText("نامشخص");ac.setText("نامشخص");
        status.setText(ip.isEmpty()?"برد تنظیم نشده":"بررسی اتصال…");if(ip.isEmpty())return;
        io.execute(()->{try{JSONObject s=esp.getStatus(ip);main.post(()->{if(ip.equals(prefs.getString(IP,"")))update(s);});}
            catch(Exception e){main.post(()->{if(ip.equals(prefs.getString(IP,"")))status.setText("برد در دسترس نیست");});}});
    }
    private void update(JSONObject s){
        state=s;status.setText("برد متصل است");boolean on="on".equals(s.optString("light"));
        lamp.setText((on?"روشن":"خاموش")+" | "+s.optInt("brightness")+"٪");ac.setText("on".equals(s.optString("ac"))?"روشن":"خاموش");
        GradientDrawable dot=(GradientDrawable)findViewById(R.id.viewLightDot).getBackground().mutate();
        dot.setColor(on?Color.rgb(s.optInt("r"),s.optInt("g"),s.optInt("b")):Color.DKGRAY);
    }
    private void openSettings(){
        View v=getLayoutInflater().inflate(R.layout.dialog_settings,null);
        EditText api=v.findViewById(R.id.etApiKey),ip=v.findViewById(R.id.etEspIp),model=v.findViewById(R.id.etModelName);
        try{api.setText(key());}catch(Exception e){api.setHint("کلید را دوباره وارد کنید");}
        ip.setText(prefs.getString(IP,"192.168.1.50"));model.setText(prefs.getString(MODEL,"gemini-3.5-flash-lite"));
        CheckBox share=v.findViewById(R.id.shareNotes),learn=v.findViewById(R.id.learnNotes),fast=v.findViewById(R.id.cbFastLocal),talk=v.findViewById(R.id.cbSpeakReply);
        share.setChecked(prefs.getBoolean(SHARE,false));learn.setChecked(share.isChecked()&&prefs.getBoolean(LEARN,false));learn.setEnabled(share.isChecked());
        share.setOnCheckedChangeListener((b,x)->{learn.setEnabled(x);if(!x)learn.setChecked(false);});
        fast.setChecked(prefs.getBoolean(FAST,true));talk.setChecked(prefs.getBoolean(TALK,true));
        settings=new AlertDialog.Builder(this).setTitle("تنظیمات خانه").setView(v).setNegativeButton("انصراف",null).setPositiveButton("ذخیره",null).show();
        View.OnClickListener save=button->{
            String host=ip.getText().toString().trim();
            if(!host.isEmpty()&&!android.util.Patterns.IP_ADDRESS.matcher(host).matches()){ip.setError("فقط IP برد بدون http وارد شود");return;}
            try{prefs.edit().putString(SECRET,PrivateSettings.seal(SECRET,api.getText().toString().trim())).remove("google_api_key")
                .putString(IP,host).putString(MODEL,model.getText().toString().trim()).putBoolean(FAST,fast.isChecked()).putBoolean(TALK,talk.isChecked())
                .putBoolean(SHARE,share.isChecked()).putBoolean(LEARN,share.isChecked()&&learn.isChecked()).apply();}
            catch(Exception e){api.setError("خطای ذخیره امن");return;}
            settings.dismiss();refresh();if(button.getId()==R.id.managePeople)household.show();
        };
        settings.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(save);
        v.findViewById(R.id.managePeople).setOnClickListener(save);
    }
}
