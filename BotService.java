package com.rbx.rejoin;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;
import org.json.*;

public class BotService extends Service {
    static final long LIMIT_KB = (long) (2.7 * 1024 * 1024);
    static final long FULL_RESTART = 12 * 3600_000L, LAUNCH_GAP = 25_000, GRACE = 90_000;
    // Строки в logcat, означающие разрыв соединения (коды 26x/27x)
    static final String DISCONNECT = "Lost connection|Disconnection Notification|disconnect with reason: 2[67][0-9]";

    volatile boolean running;
    PowerManager.WakeLock lock;
    String link, token, channel, packages, lastId;
    final List<String> clients = new ArrayList<>();
    final LinkedHashSet<String> queue = new LinkedHashSet<>();
    final Map<String, Long> launched = new HashMap<>();
    long lastLaunch;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (running) return START_STICKY;
        running = true;
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("w", "Watchdog", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, new Notification.Builder(this, "w").setContentTitle("RBX Rejoin работает")
                .setSmallIcon(android.R.drawable.ic_popup_sync).build());
        lock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rbx:watch");
        lock.acquire();
        SharedPreferences p = getSharedPreferences("cfg", MODE_PRIVATE);
        link = deepLink(p.getString("link", ""));
        token = p.getString("token", "");
        channel = p.getString("channel", "");
        packages = p.getString("packages", "");
        new Thread(this::loop).start();
        return START_STICKY;
    }

    @Override public void onDestroy() {
        running = false;
        if (lock != null && lock.isHeld()) lock.release();
    }

    void loop() {
        su("dumpsys deviceidle whitelist +" + getPackageName() + "; logcat -G 8M");
        String src = packages.isEmpty()
                ? su("pm list packages | grep -i roblox").replace("package:", "") : packages;
        for (String s : src.split("[\\s,]+"))
            if (s.matches("\\w+(\\.\\w+)+")) clients.add(s);
        Collections.sort(clients);
        StringBuilder hello = new StringBuilder("Бот запущен. Клиентов: " + clients.size());
        for (int i = 0; i < clients.size(); i++) hello.append("\n").append(i + 1).append(". ").append(clients.get(i));
        send(hello.toString());
        queue.addAll(clients);
        long lastFull = SystemClock.elapsedRealtime(), lastCheck = 0;
        while (running) {
            try { poll(); } catch (Exception e) { Log.w("rbx", e); }
            long now = SystemClock.elapsedRealtime();
            if (now - lastFull >= FULL_RESTART) {
                lastFull = now;
                queue.addAll(clients);
                send("Плановый перезапуск всех клиентов (12 ч)");
            }
            if (now - lastCheck >= 10_000) { lastCheck = now; check(); }
            // по одному клиенту за раз, чтобы не перегрузить телефон
            if (running && !queue.isEmpty() && now - lastLaunch >= LAUNCH_GAP) {
                String pkg = queue.iterator().next();
                queue.remove(pkg);
                restart(pkg);
            }
            SystemClock.sleep(3000);
        }
    }

    void check() {
        for (int i = 0; i < clients.size(); i++) {
            String pkg = clients.get(i);
            Long t = launched.get(pkg);
            if (queue.contains(pkg) || t == null || SystemClock.elapsedRealtime() - t < GRACE) continue;
            String pid = su("pidof " + pkg).trim().split("\\s+")[0];
            String why = null;
            if (pid.isEmpty()) why = "закрылся или вылетел";
            else if (ramKb(pkg) > LIMIT_KB) why = "ОЗУ больше 2.7 ГБ";
            else if (!su("logcat -d --pid=" + pid + " | grep -m1 -E '" + DISCONNECT + "'").trim().isEmpty())
                why = "disconnect в игре";
            if (why != null) {
                queue.add(pkg);
                send("Клиент " + (i + 1) + ": " + why + ", перезапускаю");
            }
        }
    }

    void restart(String pkg) {
        su("am force-stop " + pkg);
        SystemClock.sleep(2000);
        su("am start -a android.intent.action.VIEW -d '" + link + "' -p " + pkg);
        lastLaunch = SystemClock.elapsedRealtime();
        launched.put(pkg, lastLaunch);
    }

    long ramKb(String pkg) {
        Matcher m = Pattern.compile("TOTAL(?: PSS:)?\\s+(\\d+)").matcher(su("dumpsys meminfo " + pkg));
        return m.find() ? Long.parseLong(m.group(1)) : 0;
    }

    void poll() throws Exception {
        if (lastId == null) { // старые команды не выполняем
            JSONArray a = new JSONArray(http("/messages?limit=1", null));
            lastId = a.length() > 0 ? a.getJSONObject(0).getString("id") : "0";
            return;
        }
        JSONArray a = new JSONArray(http("/messages?limit=20&after=" + lastId, null));
        if (a.length() > 0) lastId = a.getJSONObject(0).getString("id");
        for (int i = a.length() - 1; i >= 0; i--) {
            JSONObject m = a.getJSONObject(i);
            if (!m.getJSONObject("author").optBoolean("bot")) command(m.optString("content"));
        }
    }

    void command(String text) {
        String[] w = text.trim().toLowerCase(Locale.ROOT).split("\\s+");
        if (w[0].equals("!getramdata")) {
            StringBuilder s = new StringBuilder("ОЗУ клиентов:");
            for (int i = 0; i < clients.size(); i++) {
                long kb = ramKb(clients.get(i));
                s.append("\n").append(i + 1).append(". ").append(clients.get(i)).append(": ")
                 .append(kb == 0 ? "не запущен" : String.format(Locale.US, "%.2f ГБ", kb / 1048576.0));
            }
            send(s.toString());
        } else if (w[0].equals("!recconect") || w[0].equals("!reconnect")) {
            try {
                if (w[1].equals("all")) queue.addAll(clients);
                else queue.add(clients.get(Integer.parseInt(w[1]) - 1));
                send("Перезапуск поставлен в очередь");
            } catch (RuntimeException e) {
                send("Пример: !recconect 1 или !recconect all. Клиентов: " + clients.size());
            }
        }
    }

    void send(String text) {
        try { http("/messages", new JSONObject().put("content", text).toString()); }
        catch (Exception e) { Log.w("rbx", e); }
    }

    String http(String path, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection)
                new URL("https://discord.com/api/v10/channels/" + channel + path).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        c.setRequestProperty("Authorization", "Bot " + token);
        c.setRequestProperty("User-Agent", "DiscordBot (https://example.com, 1.0)");
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes("UTF-8")); }
        }
        if (c.getResponseCode() >= 300) throw new IOException("Discord HTTP " + c.getResponseCode());
        return read(c.getInputStream());
    }

    static String deepLink(String url) {
        String r = url.trim();
        Matcher m = Pattern.compile("roblox\\.com/(?:[a-z-]+/)?games/(\\d+)").matcher(r);
        if (m.find()) {
            String code = Uri.parse(r).getQueryParameter("privateServerLinkCode");
            r = "roblox://placeId=" + m.group(1) + (code == null ? "" : "&linkCode=" + code);
        } else if (r.contains("roblox.com/share")) {
            Uri u = Uri.parse(r);
            r = "roblox://navigation/share_links?code=" + u.getQueryParameter("code")
                    + "&type=" + u.getQueryParameter("type");
        }
        return r.replace("'", "");
    }

    static String read(InputStream in) throws IOException {
        StringBuilder s = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"))) {
            for (String line; (line = r.readLine()) != null; ) s.append(line).append('\n');
        }
        return s.toString();
    }

    static String su(String cmd) {
        try {
            Process p = new ProcessBuilder("su").redirectErrorStream(true).start();
            try (OutputStream o = p.getOutputStream()) { o.write((cmd + "\nexit\n").getBytes()); }
            String out = read(p.getInputStream());
            p.waitFor();
            return out;
        } catch (Exception e) { return ""; }
    }
}
