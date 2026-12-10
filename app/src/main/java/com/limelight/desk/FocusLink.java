package com.limelight.desk;

import android.os.Handler;
import android.os.Looper;

import com.limelight.LimeLog;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * 连电脑上的 moonlight-focus 小程序（TCP 48100，一行一个 JSON），收「输入框焦点」变化。
 *   {"f":1,"x":0.12,"y":0.40,"w":0.30,"h":0.03}   焦点进了输入框，矩形是相对主屏的 0~1 比例
 *   {"f":0}                                         焦点离开输入框
 * 断了每 3 秒重连；电脑上没装小程序就一直连不上，什么也不做，不影响串流。
 */
public class FocusLink {
    public static final int PORT = 48100;

    public interface Listener {
        /** 在主线程回调。focused=false 时矩形参数无意义。 */
        void onTextFocus(boolean focused, float x, float y, float w, float h);
    }

    private final String host;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private volatile Socket socket;
    private Thread thread;

    public FocusLink(String host, Listener listener) {
        this.host = host;
        this.listener = listener;
    }

    public void start() {
        if (running || host == null) return;
        running = true;
        thread = new Thread(this::loop, "FocusLink");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        Socket s = socket;
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
        if (thread != null) thread.interrupt();
    }

    private void loop() {
        while (running) {
            try (Socket s = new Socket()) {
                socket = s;
                s.connect(new InetSocketAddress(host, PORT), 3000);
                s.setKeepAlive(true);
                // 小程序每 10 秒发一次心跳，30 秒没消息就当断了重连
                s.setSoTimeout(30000);
                LimeLog.info("FocusLink: connected to " + host + ":" + PORT);
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                String line;
                while (running && (line = in.readLine()) != null) {
                    handle(line);
                }
            } catch (Exception e) {
                if (running) LimeLog.info("FocusLink: " + e.getMessage());
            } finally {
                socket = null;
            }
            if (!running) break;
            // 断线时当作离开输入框，免得键盘一直开着
            main.post(() -> listener.onTextFocus(false, 0, 0, 0, 0));
            try { Thread.sleep(3000); } catch (InterruptedException e) { break; }
        }
    }

    private void handle(String line) {
        try {
            JSONObject o = new JSONObject(line);
            if (!o.has("f")) return; // 心跳
            final boolean f = o.getInt("f") == 1;
            final float x = (float) o.optDouble("x", 0), y = (float) o.optDouble("y", 0);
            final float w = (float) o.optDouble("w", 0), h = (float) o.optDouble("h", 0);
            main.post(() -> listener.onTextFocus(f, x, y, w, h));
        } catch (Exception e) {
            LimeLog.warning("FocusLink: bad line " + line);
        }
    }
}
