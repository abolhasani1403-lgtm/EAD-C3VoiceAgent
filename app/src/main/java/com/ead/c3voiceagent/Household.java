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
        super(a.getApplicationContext(), "household.db", null, 1);
        activity = a;
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE people (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE COLLATE NOCASE, role INTEGER NOT NULL CHECK(role BETWEEN 0 AND 3), lamp INTEGER NOT NULL, ac INTEGER NOT NULL)");
        db.execSQL("CREATE UNIQUE INDEX single_owner ON people(role) WHERE role=0");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int from,int to) {
        throw new IllegalStateException("Migration required");
    }
    void lock() {
        if (current != null) current.dismiss();
        current = null;
        close();
    }
    void show() {
        ArrayList<Long> ids = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery("SELECT id,name,role FROM people ORDER BY role,id",null)) {
            while (rows.moveToNext()) {
                ids.add(rows.getLong(0));
                labels.add(rows.getString(1) + " — " + ROLES[rows.getInt(2)]);
            }
        }
        labels.add(ids.isEmpty() ? "＋ ثبت مالک" : "＋ افزودن کاربر");
        current = new AlertDialog.Builder(activity).setTitle("کاربران • مجوزها هنوز اجرا نمی‌شوند")
            .setItems(labels.toArray(new String[0]), (d,i) -> edit(i==ids.size()?0:ids.get(i),ids.isEmpty()))
            .setNegativeButton("بستن",null).show();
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
