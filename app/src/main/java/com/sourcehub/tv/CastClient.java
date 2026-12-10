package com.sourcehub.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 投屏客户端：UDP 广播发现电视，HTTP 发送配对与播放/遥控指令。
 *
 * @author AI-Generated
 */
public final class CastClient {
    private static final String PREF = "sourcehub_cast_client";
    private static final String KEY_TOKEN_PREFIX = "token_";
    private static final int TIMEOUT = 1500;

    /** 发现到的电视设备 */
    public static class Device {
        public String ip;
        public String name;
        public boolean paired;
        Device(String ip, String name, boolean paired) {
            this.ip = ip;
            this.name = name;
            this.paired = paired;
        }
    }

    /** 发现回调 */
    public interface DiscoverCb {
        void onFound(Device device);
        void onDone(List<Device> devices);
    }

    private CastClient() { }

    /** UDP 广播发现局域网电视，同步等待 TIMEOUT 毫秒 */
    public static List<Device> discover() {
        List<Device> out = new CopyOnWriteArrayList<>();
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.setBroadcast(true);
            socket.setSoTimeout(TIMEOUT);
            byte[] req = CastServer.DISCOVER_MAGIC.getBytes(StandardCharsets.UTF_8);
            DatagramPacket pkt = new DatagramPacket(req, req.length,
                    InetAddress.getByName("255.255.255.255"), CastServer.UDP_PORT);
            socket.send(pkt);
            long end = System.currentTimeMillis() + TIMEOUT;
            byte[] buf = new byte[256];
            while (System.currentTimeMillis() < end) {
                try {
                    DatagramPacket resp = new DatagramPacket(buf, buf.length);
                    socket.receive(resp);
                    String msg = new String(resp.getData(), 0, resp.getLength(), StandardCharsets.UTF_8);
                    if (!msg.startsWith(CastServer.DEVICE_MAGIC)) continue;
                    String[] seg = msg.split("\\|");
                    if (seg.length < 3) continue;
                    String ip = resp.getAddress().getHostAddress();
                    boolean exists = false;
                    for (Device d : out) if (d.ip.equals(ip)) exists = true;
                    if (!exists) out.add(new Device(ip, seg[1], "1".equals(seg[2])));
                } catch (java.net.SocketTimeoutException e) {
                    break;
                }
            }
        } catch (IOException e) {
            Api.debug("cast discover error " + e.getMessage());
        } finally {
            if (socket != null) socket.close();
        }
        return new ArrayList<>(out);
    }

    /** 异步发现：回调逐个上报并在结束时返回完整列表 */
    public static void discoverAsync(final DiscoverCb cb) {
        new Thread(() -> {
            List<Device> list = discover();
            for (Device d : list) if (cb != null) cb.onFound(d);
            if (cb != null) cb.onDone(list);
        }, "cast-discover").start();
    }

    /** 读取本机为某电视保存的配对 token */
    public static String token(Context ctx, String ip) {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .getString(KEY_TOKEN_PREFIX + ip, "");
    }

    /** 保存配对 token */
    public static void saveToken(Context ctx, String ip, String token) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(KEY_TOKEN_PREFIX + ip, token).apply();
    }

    /** 发送配对码校验；成功返回 token，失败返回空串 */
    public static String pair(Context ctx, String ip, String code) {
        String json = post(ip, "/pair", "{\"code\":\"" + code + "\"}");
        try {
            JSONObject o = new JSONObject(json);
            if (!o.optBoolean("ok", false)) return "";
            String token = o.optString("token", "");
            if (!TextUtils.isEmpty(token)) saveToken(ctx, ip, token);
            return token;
        } catch (JSONException e) {
            return "";
        }
    }

    /** 推送播放指令 */
    public static boolean play(Context ctx, String ip, int id, String nid, String name,
                               String pic, String ep, int epIndex, long posMs) {
        String token = token(ctx, ip);
        JSONObject o = new JSONObject();
        try {
            o.put("token", token);
            o.put("id", id);
            o.put("nid", nid);
            o.put("name", name);
            o.put("pic", pic);
            o.put("ep", ep);
            o.put("epIndex", epIndex);
            o.put("posMs", posMs);
        } catch (JSONException ignored) { }
        String resp = post(ip, "/play", o.toString());
        try { return new JSONObject(resp).optBoolean("ok", false); }
        catch (JSONException e) { return false; }
    }

    /** 发送遥控指令：action=play/pause/seek/volume/next/prev */
    public static boolean command(Context ctx, String ip, String action, long value) {
        String token = token(ctx, ip);
        JSONObject o = new JSONObject();
        try {
            o.put("token", token);
            o.put("action", action);
            o.put("value", value);
        } catch (JSONException ignored) { }
        String resp = post(ip, "/cmd", o.toString());
        try { return new JSONObject(resp).optBoolean("ok", false); }
        catch (JSONException e) { return false; }
    }

    /** POST JSON 到电视 HTTP 服务 */
    private static String post(String ip, String path, String body) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + ip + ":" + CastServer.HTTP_PORT + path);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(TIMEOUT * 2);
            conn.setReadTimeout(TIMEOUT * 2);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            OutputStream os = conn.getOutputStream();
            os.write(body.getBytes(StandardCharsets.UTF_8));
            os.flush();
            os.close();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line);
            reader.close();
            return sb.toString();
        } catch (IOException e) {
            Api.debug("cast post " + path + " error " + e.getMessage());
            return "{\"ok\":false}";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
