package com.ead.c3voiceagent;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.text.InputFilter;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import java.util.ArrayList;

final class Household extends SQLiteOpenHelper {
    private final MainActivity activity;
    private AlertDialog current;
    private static final String[] ROLES = {"مالک", "عضو خانواده", "فرزند", "مهمان"};
    Household(MainActivity a) {
        super(a.getApplicationContext(), "household.db", null, 4);
        activity = a;
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE people (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE COLLATE NOCASE, role INTEGER NOT NULL CHECK(role BETWEEN 0 AND 3), lamp INTEGER NOT NULL, ac INTEGER NOT NULL)");
        db.execSQL("CREATE UNIQUE INDEX single_owner ON people(role) WHERE role=0");
        createClips(db);
        addProfiles(db); addMemory(db);
    }
    private void addMemory(SQLiteDatabase db){
        db.execSQL("ALTER TABLE people ADD COLUMN sharing INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE people ADD COLUMN learning INTEGER NOT NULL DEFAULT 0");
    }
    boolean matches(long id,String label){
        try(Cursor c=getReadableDatabase().rawQuery("SELECT name FROM people WHERE id=? AND role<>3",new String[]{""+id})){
            return c.moveToFirst() && (c.getString(0)+" (احتمالی)").equals(label);
        }catch(Exception e){return false;}
    }
    String remember(long id,String raw){
        String[] args={""+id};
        try(Cursor c=getReadableDatabase().rawQuery("SELECT notes FROM people WHERE id=? AND role<>3 AND sharing=1 AND learning=1",args)){
            String text=raw.trim();
            if(!c.moveToFirst()||text.isEmpty()||text.length()>150)return "ذخیره نشد";
            String field="profile."+id;
            String old=c.getString(0).isEmpty()?"":PrivateSettings.open(field,c.getString(0));
            if(old.contains(text))return "قبلا ثبت شده";
            String next=(old+"\n"+text).trim();
            if(next.length()>700)return "حافظه پر است";
            ContentValues values=new ContentValues();values.put("notes",PrivateSettings.seal(field,next));
            return getWritableDatabase().update("people",values,"id=?",args)==1?"ذخیره شد":"ذخیره نشد";
        }catch(Exception e){return "خطای حافظه";}
    }
    private void addProfiles(SQLiteDatabase db){
        db.execSQL("ALTER TABLE people ADD COLUMN notes TEXT NOT NULL DEFAULT ''");
        db.execSQL("ALTER TABLE people ADD COLUMN untilMs INTEGER NOT NULL DEFAULT 0");
    }
    private void createClips(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE clips (person INTEGER NOT NULL REFERENCES people(id) ON DELETE CASCADE, slot INTEGER NOT NULL CHECK(slot BETWEEN 1 AND 3), sealed TEXT NOT NULL, PRIMARY KEY(person,slot))");
    }
    @Override public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }
    @Override public void onUpgrade(SQLiteDatabase db,int from,int to) {
        if(from<2)createClips(db);
        if(from<3)addProfiles(db);
        if(from<4)addMemory(db);
    }
    private EnrollmentClip recording;
    private void cancelRecording() {
        if (recording != null) recording.cancelled = true;
        recording = null;
    }
    void lock() {
        cancelRecording();
        if (current != null) current.dismiss();
        current = null;
        close();
    }
    void show() {
        ArrayList<Long> ids = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery("SELECT id,name,role,(SELECT COUNT(*) FROM clips WHERE person=people.id) FROM people ORDER BY role,id",null)) {
            while (rows.moveToNext()) {
                ids.add(rows.getLong(0));
                labels.add(rows.getString(1) + " — " + ROLES[rows.getInt(2)] + " • صدا: " + rows.getInt(3) + "/۳");
            }
        }
        labels.add(ids.isEmpty() ? "＋ ثبت مالک" : "＋ افزودن کاربر");
        current = new AlertDialog.Builder(activity).setTitle("کاربران و دسترسی نشست صوتی")
            .setItems(labels.toArray(new String[0]), (d,i) -> {
                if(i==ids.size()){edit(0,ids.isEmpty());return;}
                long person=ids.get(i);
                current=new AlertDialog.Builder(activity).setTitle(labels.get(i))
                    .setItems(new String[]{"ثبت و مدیریت صدا","مشخصات و مجوزها"},(a,b)->{
                        if(b==0) clips(person); else edit(person,false);
                    }).setNegativeButton("بازگشت",(a,b)->show()).show();
            })
            .setNeutralButton("آزمون صدا",(d,i)->testVoice())
            .setNegativeButton("بستن",null).show();
    }
    private void testVoice() {
        current = new AlertDialog.Builder(activity).setTitle("مقایسه آفلاین صدا")
            .setMessage("با رضایت گوینده، پس از شروع چهار ثانیه صحبت کنید. صدای آزمایش ذخیره نمی‌شود. فقط کاربران با سه نمونه بررسی می‌شوند.")
            .setNegativeButton("بازگشت",(d,i)->show())
            .setPositiveButton("شروع",(d,i)-> {
                if (!activity.enrollmentReady()) {
                    Toast.makeText(activity,"دسترسی میکروفون را بررسی کنید",Toast.LENGTH_LONG).show(); show(); return;
                }
                EnrollmentClip job = new EnrollmentClip(); recording=job;
                current=new AlertDialog.Builder(activity).setMessage("چهار ثانیه صحبت کنید، سپس منتظر نتیجه بمانید…")
                    .setCancelable(false).setNegativeButton("لغو",(a,b)->{cancelRecording();show();}).show();
                new Thread(()->{
                    String outcome;
                    try {outcome=SpeakerTest.run(activity.getApplicationContext(),job);}
                    catch(Exception | LinkageError e){outcome="خطای آزمون: "+e.getClass().getSimpleName();}
                    final String message=outcome;
                    activity.runOnUiThread(()->{
                        if(recording!=job || job.cancelled || activity.isFinishing() || activity.isDestroyed())return;
                        recording=null;current.dismiss();
                        current=new AlertDialog.Builder(activity).setMessage(message)
                            .setPositiveButton("بازگشت",(x,y)->show()).show();
                    });
                },"speaker-test").start();
            }).show();
    }
    private String personName(long id) {
        return android.database.DatabaseUtils.stringForQuery(getReadableDatabase(),
            "SELECT name FROM people WHERE id=?",new String[]{Long.toString(id)});
    }
    private void clips(long id) {
        String[] args = {Long.toString(id)};
        int count = (int)android.database.DatabaseUtils.longForQuery(getReadableDatabase(),
                "SELECT COUNT(*) FROM clips WHERE person=?", args);
        String[] prompts = {"امروز برای ثبت صدای خودم این جمله را می‌خوانم.",
                "لطفاً چراغ اتاق را روشن کن و رنگ آن را تغییر بده.",
                "وقتی به خانه رسیدم هوا کمی گرم بود و پنجره را باز کردم."};
        String message = "نمونه‌ها: " + count + " از ۳\nصدای خام به‌صورت رمزگذاری‌شده روی گوشی می‌ماند. فقط با رضایت گوینده ضبط کنید. این مرحله تشخیص هویت نیست.";
        AlertDialog.Builder dialog = new AlertDialog.Builder(activity).setTitle("نمونه‌های صدا • "+personName(id))
                .setNegativeButton("بازگشت", (d,i)->show());
        if (count < 3) {
            message += "\n\nپس از شمارش معکوس، طی چهار ثانیه بخوانید:\n" + prompts[count];
            dialog.setPositiveButton("ضبط با رضایت", (d,i)->capture(id,count+1,prompts[count]));
        }
        if (count > 0) dialog.setNeutralButton("حذف نمونه‌ها", (d,i)-> {
            current = new AlertDialog.Builder(activity).setMessage("همه نمونه‌های این کاربر حذف شوند؟")
                .setNegativeButton("انصراف",(a,b)->clips(id))
                .setPositiveButton("حذف",(a,b)-> {
                    getWritableDatabase().delete("clips","person=?",args);
                    clips(id);
                }).show();
        });
        current = dialog.setMessage(message).show();
    }
    private void capture(long id, int slot, String prompt) {
        if (!activity.enrollmentReady()) {
            Toast.makeText(activity,"میکروفون را آزاد کنید و مجوز ضبط صدا را در تنظیمات اندروید بدهید",Toast.LENGTH_LONG).show();
            clips(id); return;
        }
        EnrollmentClip job = new EnrollmentClip();
        recording = job;
        String title=personName(id)+" • نمونه "+slot+" از ۳";
        ProgressBar bar=new ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(4*EnrollmentClip.RATE);
        current = new AlertDialog.Builder(activity).setTitle(title).setView(bar)
                .setMessage("آماده باشید…\n"+prompt).setCancelable(false)
                .setNegativeButton("لغو",(d,i)-> {cancelRecording(); clips(id);}).show();
        job.progress=n->activity.runOnUiThread(()->{
            if(recording!=job || job.cancelled)return;
            bar.setProgress(n);
            String status=n==0?"شروع ضبط • اکنون صحبت کنید":n==bar.getMax()?"پایان ضبط • بررسی کیفیت…":
                String.format(java.util.Locale.getDefault(),"در حال ضبط • %.1f ثانیه مانده",(bar.getMax()-n)/16000.0);
            current.setMessage(status+"\n\n"+prompt);
        });
        new Thread(() -> {
            String result;
            try {
                for(int i=3;i>0;i--){
                    if(job.cancelled)return;
                    final int left=i;
                    activity.runOnUiThread(()->{
                        if(recording==job)current.setMessage("آماده باشید • "+left+"\n\n"+prompt);
                    });
                    Thread.sleep(1000);
                }
                result = job.record(id,slot); } catch (Exception error) { result = null; }
            final String sealed = result;
            activity.runOnUiThread(() -> {
                if (recording != job || job.cancelled || activity.isFinishing() || activity.isDestroyed()) return;
                recording = null;
                current.dismiss();
                boolean saved = false;
                if (sealed != null) {
                    ContentValues row = new ContentValues();
                    row.put("person",id); row.put("slot",slot); row.put("sealed",sealed);
                    try {
                        saved = getWritableDatabase().insertWithOnConflict("clips",null,row,SQLiteDatabase.CONFLICT_REPLACE) != -1;
                    } catch (android.database.sqlite.SQLiteException ignored) { }
                }
                AlertDialog.Builder end=new AlertDialog.Builder(activity).setTitle(title)
                    .setMessage(saved?"ضبط پایان یافت. نمونه ذخیره شد.":"نمونه ذخیره نشد؛ صدا و دسترسی میکروفون را بررسی کنید.")
                    .setPositiveButton(saved && slot<3?"نمونه بعدی":"بازگشت",(d,i)->clips(id));
                end.setNeutralButton("ضبط مجدد",(d,i)->capture(id,slot,prompt));
                current=end.show();
            });
        },"voice-enrollment").start();
    }
    boolean permits(long id,org.json.JSONArray actions){
        try(Cursor c=getReadableDatabase().rawQuery("SELECT role,lamp,ac,untilMs FROM people WHERE id=?",new String[]{String.valueOf(id)})){
            if(!c.moveToFirst()||c.getInt(0)==3)return false;
            long end=c.getLong(3);
            if(end!=0 && System.currentTimeMillis()>=end)return false;
            for(int i=0;i<actions.length();i++){
                String device=actions.optJSONObject(i).optString("device");
                if(c.getInt("light".equals(device)?1:2)!=1)return false;
            }
            return true;
        }catch(Exception e){return false;}
    }
    private void edit(long id,boolean first) {
        String[] args = {String.valueOf(id)};
        int initial = first ? 0 : 3;
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        int p = (int)(20 * activity.getResources().getDisplayMetrics().density);
        panel.setPadding(p,p,p,p);
        EditText name = new EditText(activity);
        name.setHint("نام کاربر");
        name.setSingleLine();
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(48)});
        panel.addView(name);
        Spinner role = new Spinner(activity);
        panel.addView(role);
        CheckBox lamp = new CheckBox(activity), ac = new CheckBox(activity);
        lamp.setText("کنترل چراغ"); ac.setText("کنترل کولر");
        panel.addView(lamp); panel.addView(ac);
        if (id != 0) {
            try (Cursor c = getReadableDatabase().rawQuery("SELECT name,role,lamp,ac FROM people WHERE id=?",args)) {
                if (!c.moveToFirst()) {show(); return;}
                name.setText(c.getString(0)); initial=c.getInt(1);
                lamp.setChecked(c.getInt(2)!=0); ac.setChecked(c.getInt(3)!=0);
            }
        }
        boolean owner = initial==0;
        String[] options = owner ? new String[]{ROLES[0]} : new String[]{ROLES[1],ROLES[2],ROLES[3]};
        role.setAdapter(new ArrayAdapter<>(activity,android.R.layout.simple_spinner_dropdown_item,options));
        role.setSelection(owner ? 0 : initial-1);
        if (owner) {
            lamp.setChecked(true); ac.setChecked(true);
            lamp.setEnabled(false); ac.setEnabled(false);
        }
        if (id != 0) {
            Button voice = new Button(activity);
            voice.setText("مدیریت نمونه‌های صدا • ابتدا تغییرات را ذخیره کنید");
            voice.setOnClickListener(v -> { current.dismiss(); clips(id); });
            panel.addView(voice);
        }
        Spinner duration=new Spinner(activity);
        duration.setAdapter(new ArrayAdapter<>(activity,android.R.layout.simple_spinner_dropdown_item,new String[]{"اعتبار تجهیزات: بدون تغییر","۱۵ دقیقه از زمان ذخیره","یک ساعت از زمان ذخیره","۲۴ ساعت از زمان ذخیره","بدون انقضا","قطع دسترسی"}));
        if(!owner)panel.addView(duration);
        EditText memo=new EditText(activity);
        memo.setHint("ترجیحات شخصی گفتگو • بدون اطلاعات حساس");
        memo.setFilters(new InputFilter[]{new InputFilter.LengthFilter(700)});
        CheckBox share=new CheckBox(activity),learn=new CheckBox(activity);
        share.setText("ارسال ترجیحات به Gemini فقط پس از تطبیق صدا");learn.setText("ذخیره خودکار ترجیحات این کاربر");
        if(id!=0){
            try(Cursor c=getReadableDatabase().rawQuery("SELECT notes,untilMs,sharing,learning FROM people WHERE id=?",args)){
                if(!c.moveToFirst())return;
                if(!c.getString(0).isEmpty())memo.setText(PrivateSettings.open("profile."+id,c.getString(0)));
                share.setChecked(c.getInt(2)==1);learn.setChecked(c.getInt(3)==1);
                TextView expiry=new TextView(activity);
                expiry.setText(c.getLong(1)==0?"بدون انقضا":"پایان اعتبار: "+java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(c.getLong(1))));
                if(!owner)panel.addView(expiry);
            }catch(Exception e){Toast.makeText(activity,"خطای خواندن حافظه",Toast.LENGTH_LONG).show();show();return;}
            panel.addView(memo);panel.addView(share);panel.addView(learn);
            Button personal=new Button(activity);
            personal.setText("فعال‌سازی نشست ۳۰ دقیقه‌ای با تنظیمات ذخیره‌شده • تطبیق صدا آزمایشی است و امکان جعل دارد");
            personal.setOnClickListener(v->{
                try(Cursor c=getReadableDatabase().rawQuery("SELECT notes,role,sharing,learning FROM people WHERE id=?",args)){
                    if(!c.moveToFirst()||c.getInt(1)==3){Toast.makeText(activity,"مهمان حافظه شخصی ندارد",Toast.LENGTH_SHORT).show();return;}
                    String notes=c.getString(0).isEmpty()?"":PrivateSettings.open("profile."+id,c.getString(0));
                    current.dismiss(); activity.activate(id,notes,c.getInt(2)==1,c.getInt(3)==1);
                }catch(Exception e){Toast.makeText(activity,"خطای حافظه",Toast.LENGTH_SHORT).show();}
            });panel.addView(personal);
        }
        ScrollView scroll = new ScrollView(activity); scroll.addView(panel);
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle(owner ? "مالک" : "مشخصات کاربر")
            .setView(scroll).setNegativeButton("بازگشت",(d,i)->show()).setPositiveButton("ذخیره",null);
        if (!owner && id!=0) builder.setNeutralButton("حذف",(d,i)-> {
            current = new AlertDialog.Builder(activity).setMessage("این کاربر حذف شود؟")
                .setPositiveButton("حذف",(dialog,n)-> {getWritableDatabase().delete("people","id=? AND role<>0",args); show();})
                .setNegativeButton("انصراف",(dialog,n)->show()).show();
        });
        AlertDialog form = builder.show(); current=form;
        form.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String text=name.getText().toString().trim();
            if (text.isEmpty()) {name.setError("نام وارد کنید");return;}
            ContentValues values=new ContentValues();
            values.put("name",text); values.put("role",owner ? 0 : role.getSelectedItemPosition()+1);
            boolean allowed=owner||role.getSelectedItemPosition()!=2;
            values.put("sharing",allowed&&share.isChecked());values.put("learning",allowed&&learn.isChecked());
            int period=owner?0:duration.getSelectedItemPosition();
            if(period>0)values.put("untilMs",period==4?0L:period==5?1L:System.currentTimeMillis()+new long[]{0,900000,3600000,86400000}[period]);
            if(id!=0)try{
                String note=memo.getText().toString().trim();
                values.put("notes",note.isEmpty()||(!owner && role.getSelectedItemPosition()==2)?"":PrivateSettings.seal("profile."+id,note));
            }catch(Exception e){memo.setError("خطای رمزگذاری");return;}
            values.put("lamp",lamp.isChecked()); values.put("ac",ac.isChecked());
            try {
                if (id==0) getWritableDatabase().insertOrThrow("people",null,values);
                else getWritableDatabase().update("people",values,"id=?",args);
            } catch (android.database.sqlite.SQLiteConstraintException ex) {
                name.setError("این نام قبلاً ثبت شده است"); return;
            }
            form.dismiss(); show();
        });
    }
}
