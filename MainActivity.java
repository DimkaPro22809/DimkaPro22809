package com.rbx.rejoin;

import android.app.Activity;
import android.content.*;
import android.os.Bundle;
import android.text.InputType;
import android.widget.*;

public class MainActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        SharedPreferences p = getSharedPreferences("cfg", MODE_PRIVATE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 32, 32, 32);
        String[] keys = {"link", "token", "channel", "packages"};
        String[] hints = {"Link (игра / приватный сервер)", "Discord bot token", "Channel ID",
                "Пакеты через запятую (пусто = найти самому)"};
        EditText[] f = new EditText[keys.length];
        for (int i = 0; i < keys.length; i++) {
            f[i] = new EditText(this);
            f[i].setHint(hints[i]);
            f[i].setSingleLine();
            if (i == 1) f[i].setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            f[i].setText(p.getString(keys[i], ""));
            root.addView(f[i]);
        }
        Button start = new Button(this), stop = new Button(this);
        start.setText("Старт");
        stop.setText("Стоп");
        root.addView(start);
        root.addView(stop);
        Intent service = new Intent(this, BotService.class);
        start.setOnClickListener(v -> {
            SharedPreferences.Editor e = p.edit();
            for (int i = 0; i < keys.length; i++) e.putString(keys[i], f[i].getText().toString().trim());
            e.apply();
            new Thread(() -> {
                boolean ok = BotService.su("id").contains("uid=0");
                runOnUiThread(() -> {
                    if (ok) { stopService(service); startForegroundService(service); }
                    toast(ok ? "Запущено" : "Нет root-доступа");
                });
            }).start();
        });
        stop.setOnClickListener(v -> { stopService(service); toast("Остановлено"); });
        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
