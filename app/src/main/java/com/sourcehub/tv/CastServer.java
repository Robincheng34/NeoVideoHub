package com.sourcehub.tv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 电视端投屏前台服务：UDP 广播应答发现请求，HTTP 接收配对与播放/遥控指令。
 *
 * @author AI-Generated
 */
public class CastServer extends Service {
    private static final String TAG = "CastServer";
    public static final int UDP_PORT = 8898;
    public static final int HTTP_PORT = 8899;
    public static final String DISCOVER_MAGIC = "SH-CAST-DISCOVER";
    public static final String DEVICE_MAGIC = "SH-CAST-DEVICE";
    private static final String CHANNEL_ID = "cast_server";
    private static final String ACTION_STOP = "com.sourcehub.tv.STOP_CAST";
    private static final int POLL_SOCKET_TIMEOUT = 20_000;

    private static volatile boolean sRunning;

    private ExecutorService mPool;
    private DatagramSocket mUdpSocket;
    private ServerSocket mHttpSocket;
    private volatile boolean mRunning;

    /** 服务是否已在运行 */
    public static boolean isRunning() { return sRunning; }

    @Override public void onCreate() {
        super.onCreate();
        Api.appContext = getApplicationContext();
        startForegroundNotify();
        mRunning = true;
        sRunning = true;
        mPool = Executors.newFixedThreadPool(8);
        mPool.execute(this::udpLoop);
        mPool.execute(this::httpLoop);
        Api.debug("cast server started udp=" + UDP_PORT + " http=" + HTTP_PORT);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
        }
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        mRunning = false;
        sRunning = false;
        if (mUdpSocket != null) mUdpSocket.close();
        if (mHttpSocket != null) {
            try { mHttpSocket.close(); } catch (IOException ignored) { }
        }
        if (mPool != null) mPool.shutdownNow();
        super.onDestroy();
    }

    /** 启动前台服务，常驻通知提示用户服务在运行 */
    private void startForegroundNotify() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "投屏服务",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("局域网投屏常驻服务");
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        int flag = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flag);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        Notification n = b.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("投屏服务已开启")
                .setContentText("手机可在同一局域网发送视频到本机")
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1001, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(1001, n);
        }
    }

    /** UDP 循环：应答手机端广播的发现请求 */
    private void udpLoop() {
        try {
            mUdpSocket = new DatagramSocket(UDP_PORT);
            mUdpSocket.setBroadcast(true);
            byte[] buf = new byte[256];
            while (mRunning) {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                mUdpSocket.receive(pkt);
                String req = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                if (!req.startsWith(DISCOVER_MAGIC)) continue;
                String paired = CastConfig.token(this).isEmpty() ? "0" : "1";
                String reply = DEVICE_MAGIC + "|" + CastConfig.deviceName(this) + "|" + paired;
                byte[] out = reply.getBytes(StandardCharsets.UTF_8);
                DatagramPacket resp = new DatagramPacket(out, out.length,
                        pkt.getAddress(), pkt.getPort());
                mUdpSocket.send(resp);
                Api.debug("cast discover reply to " + pkt.getAddress().getHostAddress());
            }
        } catch (IOException e) {
            if (mRunning) Log.e(TAG, "udp loop error", e);
        }
    }

    /** HTTP 循环：处理配对、播放、遥控与状态查询 */
    private void httpLoop() {
        try {
            mHttpSocket = new ServerSocket(HTTP_PORT);
            mHttpSocket.setReuseAddress(true);
            while (mRunning) {
                Socket client = mHttpSocket.accept();
                client.setSoTimeout(8000);
                mPool.execute(() -> handleClient(client));
            }
        } catch (IOException e) {
            if (mRunning) Log.e(TAG, "http loop error", e);
        }
    }

    /** 处理单个 HTTP 请求 */
    private void handleClient(Socket client) {
        try (Socket s = client) {
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = reader.readLine();
            if (line == null) return;
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            String path = parts[1];
            int contentLen = 0;
            String header;
            while ((header = reader.readLine()) != null && !header.isEmpty()) {
                if (header.toLowerCase().startsWith("content-length:")) {
                    contentLen = Integer.parseInt(header.substring(15).trim());
                }
            }
            char[] body = new char[contentLen];
            if (contentLen > 0) reader.read(body, 0, contentLen);
            String bodyStr = new String(body);
            if (path.startsWith("/search/poll")) s.setSoTimeout(POLL_SOCKET_TIMEOUT);
            Reply reply = route(path, bodyStr);
            send(s, reply);
        } catch (NumberFormatException e) {
            Api.debug("cast bad content-length");
        } catch (SocketTimeoutException ignored) {
        } catch (IOException e) {
            Log.e(TAG, "handle client error", e);
        }
    }

    /** 路由分发到具体接口 */
    private Reply route(String path, String body) {
        if (path.startsWith("/pairpage")) {
            return Reply.html(CastActions.pairPage(this, SearchBridge.query(path, "code")));
        }
        if (path.startsWith("/searchpage")) {
            return Reply.html(SearchBridge.page(SearchBridge.query(path, "sid"),
                    CastConfig.deviceName(this)));
        }
        if (path.startsWith("/search/poll")) {
            return Reply.json(SearchBridge.poll(SearchBridge.query(path, "sid"),
                    SearchBridge.intQuery(path, "v"), SearchBridge.intQuery(path, "rv")));
        }
        if (path.startsWith("/search/pick")) {
            return Reply.json(SearchBridge.pick(SearchBridge.query(path, "sid"),
                    SearchBridge.intQuery(path, "seq"), SearchBridge.intQuery(path, "i")));
        }
        if (path.startsWith("/search/input")) {
            return Reply.json(SearchBridge.input(SearchBridge.query(path, "sid"),
                    SearchBridge.intQuery(path, "seq"), SearchBridge.query(path, "text")));
        }
        if (path.startsWith("/search/go")) {
            return Reply.json(SearchBridge.go(SearchBridge.query(path, "sid"),
                    SearchBridge.intQuery(path, "seq")));
        }
        Api.debug("cast http " + path + " body=" + body);
        if (path.startsWith("/pair")) return Reply.json(CastActions.pair(this, body));
        if (path.startsWith("/play")) return Reply.json(CastActions.play(this, body));
        if (path.startsWith("/cmd")) return Reply.json(CastActions.cmd(this, body));
        if (path.startsWith("/ping")) {
            return Reply.json("{\"ok\":true,\"name\":\"" + CastConfig.deviceName(this) + "\"}");
        }
        return Reply.json("{\"ok\":false,\"msg\":\"unknown\"}");
    }

    /** 输出 HTTP 响应 */
    private void send(Socket s, Reply reply) throws IOException {
        byte[] data = reply.mBody.getBytes(StandardCharsets.UTF_8);
        OutputStream os = s.getOutputStream();
        String head = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: " + reply.mType + "; charset=UTF-8\r\n"
                + "Cache-Control: no-store\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Connection: close\r\n\r\n";
        os.write(head.getBytes(StandardCharsets.US_ASCII));
        os.write(data);
        os.flush();
    }

    /** HTTP 响应体与类型 */
    private static final class Reply {
        private final String mBody;
        private final String mType;

        private Reply(String body, String type) {
            mBody = body;
            mType = type;
        }

        private static Reply json(String body) {
            return new Reply(body, "application/json");
        }

        private static Reply html(String body) {
            return new Reply(body, "text/html");
        }
    }
}
