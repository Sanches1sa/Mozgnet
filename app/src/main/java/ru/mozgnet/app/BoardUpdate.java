package ru.mozgnet.app;

import android.content.Context;
import android.net.Uri;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * v1.5: обновление платы из ZIP с телефона — тем же путём, что лаунчер на компьютере.
 * 1) Проверяем ZIP на телефоне: в нём должно быть приложение платы (app.yaml, python/main.py, sketch/sketch.ino),
 *    в корне или в одной папке (как в neuro12-board-*.zip — папка board/); версия — APP_VERSION из main.py.
 * 2) По SSH (логин/пароль платы, как для MAC) кладём ZIP и скрипты n12_deploy.sh, n12_setcfg.py в ~/ArduinoApps.
 * 3) На плате: распаковка в ~/ArduinoApps/neuro_12.new (с нужной папки), затем n12_deploy.sh — стоп приложения,
 *    замена папки с переносом памяти платы (*.json), прежние адрес облака и токен, сборка и заливка скетча, запуск.
 * Ход — строками в window.onBoardUpd(ip, {stage, text, ok, done}).
 */
public class BoardUpdate {
    interface Out {
        void put(JSONObject o);
    }

    static JSONObject msg(String stage, String text, boolean done, boolean ok) {
        JSONObject o = new JSONObject();
        try {
            o.put("stage", stage);
            o.put("text", text);
            o.put("done", done);
            o.put("ok", ok);
        } catch (Exception ignored) {
        }
        return o;
    }

    /** Проверка ZIP: корень приложения (префикс папки) и версия. -> {ok, prefix, version, files, sketch} */
    static JSONObject inspect(byte[] zip) {
        JSONObject r = new JSONObject();
        String prefix = null, version = "?";
        boolean yaml = false, sketch = false;
        int files = 0;
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            byte[] mainPy = null;
            String mainName = null;
            while ((e = zin.getNextEntry()) != null) {
                String n = e.getName().replace('\\', '/');
                if (n.contains("..") || n.startsWith("/")) throw new Exception("в архиве опасный путь: " + n);
                if (!e.isDirectory()) files++;
                if (n.endsWith("python/main.py") && (mainName == null || n.length() < mainName.length())) {
                    mainName = n;
                    mainPy = CloudService.readAll(zin);
                }
            }
            if (mainName == null) throw new Exception("в ZIP нет python/main.py — это не приложение платы neuro_12");
            prefix = mainName.substring(0, mainName.length() - "python/main.py".length());
            if (!prefix.matches("[A-Za-z0-9._ -]*/?"))
                throw new Exception("странное имя папки в архиве: " + prefix);
            if (prefix.split("/").length > 1 && !prefix.isEmpty())
                throw new Exception("приложение лежит слишком глубоко в архиве: " + prefix);
            String src = new String(mainPy, StandardCharsets.UTF_8);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("APP_VERSION\\s*=\\s*\"([^\"]+)\"").matcher(src);
            if (m.find()) version = m.group(1);
            try (ZipInputStream z2 = new ZipInputStream(new ByteArrayInputStream(zip))) {
                ZipEntry e2;
                while ((e2 = z2.getNextEntry()) != null) {
                    String n = e2.getName().replace('\\', '/');
                    if (n.equals(prefix + "app.yaml")) yaml = true;
                    if (n.equals(prefix + "sketch/sketch.ino")) sketch = true;
                }
            }
            if (!yaml) throw new Exception("в ZIP нет app.yaml рядом с python/ — это не приложение App Lab");
            r.put("ok", true);
            r.put("prefix", prefix);
            r.put("version", version);
            r.put("files", files);
            r.put("sketch", sketch);
        } catch (Exception e) {
            try {
                r.put("ok", false);
                r.put("error", String.valueOf(e.getMessage()));
            } catch (Exception ignored) {
            }
        }
        return r;
    }

    private static Session open(String host, String user, String pass) throws Exception {
        JSch j = new JSch();
        Session s = j.getSession(user, host, 22);
        s.setPassword(pass);
        Properties p = new Properties();
        p.put("StrictHostKeyChecking", "no");
        p.put("PreferredAuthentications", "password,keyboard-interactive");
        s.setConfig(p);
        s.setServerAliveInterval(5000);
        s.connect(10000);
        return s;
    }

    private static int exec(Session s, String cmd, Out out, String stage, String pass, long timeoutMs) throws Exception {
        ChannelExec ch = (ChannelExec) s.openChannel("exec");
        ch.setCommand(cmd);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        ch.setOutputStream(buf);
        ch.setErrStream(buf);
        ch.connect(10000);
        long t0 = System.currentTimeMillis();
        int shown = 0;
        while (!ch.isClosed() && System.currentTimeMillis() - t0 < timeoutMs) {
            Thread.sleep(400);
            String all = new String(buf.toByteArray(), StandardCharsets.UTF_8);
            int nl = all.lastIndexOf('\n');
            if (nl > shown) {                                  // новые строки хода — сразу на экран
                for (String ln : all.substring(shown, nl).split("\n")) {
                    String t = ln.trim();
                    if (!t.isEmpty()) out.put(msg(stage, pass.isEmpty() ? t : t.replace(pass, "•••"), false, true));
                }
                shown = nl + 1;
            }
        }
        int code = ch.isClosed() ? ch.getExitStatus() : -2;
        String rest = new String(buf.toByteArray(), StandardCharsets.UTF_8);
        if (rest.length() > shown) {
            for (String ln : rest.substring(shown).split("\n")) {
                String t = ln.trim();
                if (!t.isEmpty()) out.put(msg(stage, pass.isEmpty() ? t : t.replace(pass, "•••"), false, true));
            }
        }
        ch.disconnect();
        return code;
    }

    static class Res {
        int code = -1;
        String out = "";
    }

    private static Res execRes(Session s, String cmd) throws Exception {
        ChannelExec ch = (ChannelExec) s.openChannel("exec");
        ch.setCommand(cmd);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        ch.setOutputStream(buf);
        ch.connect(10000);
        long t0 = System.currentTimeMillis();
        while (!ch.isClosed() && System.currentTimeMillis() - t0 < 15000) Thread.sleep(100);
        Res r = new Res();
        r.code = ch.getExitStatus();
        r.out = new String(buf.toByteArray(), StandardCharsets.UTF_8);
        ch.disconnect();
        return r;
    }

    private static byte[] asset(Context c, String name) throws Exception {
        try (InputStream in = c.getAssets().open(name)) {
            return CloudService.readAll(in);
        }
    }

    static void run(Context c, Uri uri, String host, String user, String pass, Out out) {
        Session s = null;
        try {
            out.put(msg("zip", "читаю ZIP с телефона…", false, true));
            byte[] zip;
            try (InputStream in = c.getContentResolver().openInputStream(uri)) {
                zip = CloudService.readAll(in);
            }
            if (zip.length > 200L * 1024 * 1024) throw new Exception("ZIP больше 200 МБ");
            JSONObject ins = inspect(zip);
            if (!ins.optBoolean("ok")) throw new Exception(ins.optString("error"));
            String prefix = ins.optString("prefix");
            out.put(msg("zip", "в ZIP приложение платы v" + ins.optString("version") + " (" + ins.optInt("files")
                    + " файлов" + (ins.optBoolean("sketch") ? ", со скетчем" : ", без скетча") + ")", false, true));
            out.put(msg("ssh", "подключаюсь к плате " + host + " по SSH…", false, true));
            s = open(host, user, pass);
            ChannelSftp sf = (ChannelSftp) s.openChannel("sftp");
            sf.connect(10000);
            String home = sf.getHome();
            String A = home + "/ArduinoApps";
            try { sf.mkdir(A); } catch (Exception ignored) { }
            out.put(msg("copy", "копирую на плату " + (zip.length / 1024) + " КБ…", false, true));
            sf.put(new ByteArrayInputStream(zip), A + "/n12_update.zip");
            sf.put(new ByteArrayInputStream(asset(c, "board/n12_deploy.sh")), A + "/n12_deploy.sh");
            sf.put(new ByteArrayInputStream(asset(c, "board/n12_setcfg.py")), A + "/n12_setcfg.py");
            sf.disconnect();
            // распаковка в neuro_12.new (python3 есть на плате всегда; unzip — не всегда)
            String unpack = "cd ~/ArduinoApps && rm -rf neuro_12.new && python3 - <<'PY'\n"
                    + "import zipfile, os\n"
                    + "pre = '" + prefix + "'\n"            // v1.5.1: без JSON-экранирования (было 'board\\/' — 0 файлов)
                    + "z = zipfile.ZipFile('n12_update.zip')\n"
                    + "n = 0\n"
                    + "for i in z.infolist():\n"
                    + "    name = i.filename.replace('\\\\', '/')\n"
                    + "    if not name.startswith(pre) or name.endswith('/') or '..' in name:\n"
                    + "        continue\n"
                    + "    dst = os.path.join('neuro_12.new', name[len(pre):])\n"
                    + "    os.makedirs(os.path.dirname(dst) or '.', exist_ok=True)\n"
                    + "    with open(dst, 'wb') as f:\n"
                    + "        f.write(z.read(i))\n"
                    + "    n += 1\n"
                    + "print('распаковано файлов:', n)\n"
                    + "raise SystemExit(0 if n else 3)\n"
                    + "PY\n";
            if (exec(s, unpack, out, "unpack", pass, 120000) != 0)
                throw new Exception("ZIP не распаковался на плате — плата не тронута, работает прежняя версия");
            // прежние адрес облака и токен платы — те же (n12_setcfg иначе сотрёт адрес)
            String cfg = "APP=~/ArduinoApps/neuro_12; C=\"$APP/neuro12_config.json\"; [ -f \"$C\" ] || C=\"$APP/python/neuro12_config.json\"; "
                    + "URL=$(python3 -c \"import json,sys;print(json.load(open(sys.argv[1])).get('cloud_url',''))\" \"$C\" 2>/dev/null); "
                    + "TOK=$(python3 -c \"import json,sys;print(json.load(open(sys.argv[1])).get('token',''))\" \"$C\" 2>/dev/null); ";
            out.put(msg("deploy", "ставлю: стоп приложения, замена с переносом памяти платы, сборка и заливка скетча (несколько минут)…", false, true));
            // v1.5.2: установка идёт НА ПЛАТЕ отдельно от SSH (setsid nohup) — обрыв связи, блокировка экрана или
            // смена сети телефона её не прерывают. Ход читаем из ~/ArduinoApps/n12_update.log, переподключаясь.
            String start = "cd ~/ArduinoApps && rm -f n12_update.log && " + cfg
                    + "setsid nohup bash -c 'bash ~/ArduinoApps/n12_deploy.sh \"$0\" \"$1\"; echo \"N12_EXIT:$?\"' \"$URL\" \"$TOK\" "
                    + "> ~/ArduinoApps/n12_update.log 2>&1 < /dev/null & echo started";
            if (exec(s, start, new Out() { public void put(JSONObject o) { } }, "deploy", pass, 20000) != 0)
                throw new Exception("установка не запустилась на плате");
            long off = 0, t0 = System.currentTimeMillis();
            int drops = 0;
            Integer exit = null;
            while (System.currentTimeMillis() - t0 < 30L * 60 * 1000) {
                Thread.sleep(3000);
                try {
                    if (s == null || !s.isConnected()) {
                        s = open(host, user, pass);
                        out.put(msg("deploy", "…связь с платой восстановлена, установка шла сама", false, true));
                    }
                    Res r = execRes(s, "cat ~/ArduinoApps/n12_update.log 2>/dev/null | tail -c +" + (off + 1) + " | head -c 200000");
                    String chunk = r.out;
                    int nl = chunk.lastIndexOf('\n');
                    if (nl >= 0) {
                        chunk = chunk.substring(0, nl + 1);                  // только целые строки
                        off += chunk.getBytes(StandardCharsets.UTF_8).length;
                        for (String ln : chunk.split("\n")) {
                            String t = ln.trim();
                            if (t.startsWith("N12_EXIT:")) {
                                try { exit = Integer.parseInt(t.substring(9).trim()); } catch (Exception e) { exit = -9; }
                            } else if (!t.isEmpty()) {
                                out.put(msg("deploy", pass.isEmpty() ? t : t.replace(pass, "•••"), false, true));
                            }
                        }
                    }
                    drops = 0;
                    if (exit != null) break;
                } catch (Exception e) {
                    drops++;
                    if (s != null) s.disconnect();
                    s = null;
                    if (drops == 1)
                        out.put(msg("deploy", "…связь с платой прервалась — установка идёт на самой плате, переподключаюсь", false, true));
                    if (drops > 60) throw new Exception("плата не отвечает по SSH больше 3 минут — установка, скорее всего, "
                            + "идёт или закончилась на плате; через несколько минут нажми «Сканировать сеть»");
                }
            }
            if (exit == null) throw new Exception("установка идёт дольше 30 минут — проверь плату в App Lab (журнал ~/ArduinoApps/n12_update.log)");
            if (exit != 0) throw new Exception("установка не прошла (код " + exit + ") — строки выше подскажут причину");
            out.put(msg("done", "✅ плата обновлена до v" + ins.optString("version") + " и запущена", true, true));
        } catch (Exception e) {
            String m = String.valueOf(e.getMessage());
            if (m.contains("Auth fail") || m.contains("Auth cancel")) m = "неверный логин или пароль платы";
            if (m.contains("timeout") || m.contains("Connection refused")) m = "плата не отвечает по SSH (" + m + ")";
            out.put(msg("error", "⚠️ " + m, true, false));
        } finally {
            if (s != null) s.disconnect();
        }
    }
}
