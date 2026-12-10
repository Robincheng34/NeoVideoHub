package com.sourcehub.tv;

import android.content.Context;
import android.graphics.Bitmap;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.common.BitMatrix;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.UnsupportedEncodingException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URLDecoder;
import java.security.SecureRandom;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;

/**
 * 扫码搜索桥：电视端会话、二维码、手机输入页与实时文本同步。
 *
 * @author AI-Generated
 */
public final class SearchBridge {
    private static final int TTL_MS = 15 * 60 * 1000;
    private static final int POLL_MS = 12_000;
    private static final int MAX_LEN = 60;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, SearchSession> SESSIONS = new HashMap<>();

    private SearchBridge() { }

    /** 新建扫码会话，返回随机 sid */
    public static String newSession() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        String sid = hex(b);
        synchronized (SESSIONS) {
            long now = System.currentTimeMillis();
            for (Map.Entry<String, SearchSession> e : SESSIONS.entrySet()) {
                if (now - e.getValue().mTouch > TTL_MS) e.setValue(null);
            }
            SESSIONS.entrySet().removeIf(e -> e.getValue() == null);
            SESSIONS.put(sid, new SearchSession());
        }
        return sid;
    }

    /** 移除扫码会话 */
    public static void remove(String sid) {
        if (sid == null) return;
        synchronized (SESSIONS) { SESSIONS.remove(sid); }
    }

    /** 手机提交输入文本，seq 单调递增以丢弃乱序请求 */
    public static String input(String sid, int seq, String text) {
        SearchSession s = get(sid);
        if (s == null) return expired();
        String v = text == null ? "" : text;
        if (v.length() > MAX_LEN) v = v.substring(0, MAX_LEN);
        synchronized (s) {
            if (seq > s.mPhoneSeq) {
                s.mPhoneSeq = seq;
                s.mText = v;
                s.mVersion++;
                s.mTouch = System.currentTimeMillis();
                s.notifyAll();
            }
            return snapshot(s, 0);
        }
    }

    /** 手机点击「在电视上搜索」 */
    public static String go(String sid, int seq) {
        SearchSession s = get(sid);
        if (s == null) return expired();
        synchronized (s) {
            if (seq > s.mGoSeq) {
                s.mGoSeq = seq;
                s.mVersion++;
                s.mTouch = System.currentTimeMillis();
                s.notifyAll();
            }
            return snapshot(s, 0);
        }
    }

    /** 电视确认已消费搜索指令 */
    public static void ack(String sid, int seq) {
        SearchSession s = get(sid);
        if (s == null) return;
        synchronized (s) {
            if (seq > s.mAckSeq) {
                s.mAckSeq = seq;
                s.mVersion++;
                s.notifyAll();
            }
        }
    }

    /** 电视发布当前搜索结果，供手机端展示并点选 */
    public static void setResults(String sid, String results) {
        SearchSession s = get(sid);
        if (s == null) return;
        synchronized (s) {
            s.mResults = results == null ? "[]" : results;
            s.mResultVer++;
            s.mVersion++;
            s.notifyAll();
        }
    }

    /** 手机点选某条结果：index 为结果数组下标 */
    public static String pick(String sid, int seq, int index) {
        SearchSession s = get(sid);
        if (s == null) return expired();
        synchronized (s) {
            if (seq > s.mPickSeq) {
                s.mPickSeq = seq;
                s.mPickIndex = index;
                s.mVersion++;
                s.notifyAll();
            }
            return snapshot(s, 0);
        }
    }

    /** 电视确认已打开手机点选的影片 */
    public static void ackPick(String sid, int seq) {
        SearchSession s = get(sid);
        if (s == null) return;
        synchronized (s) {
            if (seq > s.mPickAck) {
                s.mPickAck = seq;
                s.mVersion++;
                s.notifyAll();
            }
        }
    }

    /** 长轮询：文本、指令或结果变化立即返回，无变化最多等待 12 秒 */
    public static String poll(String sid, int since) {
        return poll(sid, since, Integer.MAX_VALUE);
    }

    /** 手机端长轮询：附带 rv（已持有的结果版本），仅在结果更新时回传结果数组 */
    public static String poll(String sid, int since, int rv) {
        SearchSession s = get(sid);
        if (s == null) return expired();
        long end = System.currentTimeMillis() + POLL_MS;
        synchronized (s) {
            while (s.mVersion <= since && System.currentTimeMillis() < end) {
                try {
                    s.wait(Math.max(1, end - System.currentTimeMillis()));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return snapshot(s, rv);
        }
    }

    /** 手机输入页：会话有效返回完整 HTML，过期返回提示页 */
    public static String page(String sid, String deviceName) {
        if (get(sid) == null) {
            return "<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\">"
                    + "<title>二维码已过期</title><body style=\"background:#080b14;color:#f3f6ff;"
                    + "font-family:sans-serif;text-align:center;padding:80px 24px\">"
                    + "<h2>二维码已过期</h2><p style=\"color:#9aa5bb\">请回到电视重新扫码</p></body></html>";
        }
        return pageHtml(sid, deviceName);
    }

    /** 生成扫码用二维码位图 */
    public static Bitmap qrBitmap(String url, int size) {
        Map<EncodeHintType, Object> hints = new HashMap<>();
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.MARGIN, 1);
        try {
            BitMatrix m = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, size, size, hints);
            int[] px = new int[size * size];
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    px[y * size + x] = m.get(x, y) ? 0xFF111827 : 0xFFFFFFFF;
                }
            }
            return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888);
        } catch (WriterException e) {
            Api.debug("qr encode fail " + e.getMessage());
            return null;
        } catch (IllegalArgumentException e) {
            Api.debug("qr arg fail " + e.getMessage());
            return null;
        }
    }

    /** 取本机局域网 IPv4 地址，优先普通 WLAN，跳过 Wi-Fi Direct */
    public static String localIp(Context ctx) {
        android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            android.net.wifi.WifiInfo info = wm.getConnectionInfo();
            if (info != null && info.getIpAddress() != 0) {
                int ip = info.getIpAddress();
                return (ip & 0xFF) + "." + ((ip >> 8) & 0xFF) + "."
                        + ((ip >> 16) & 0xFF) + "." + ((ip >> 24) & 0xFF);
            }
        }
        String fallback = "";
        try {
            Enumeration<NetworkInterface> ens = NetworkInterface.getNetworkInterfaces();
            while (ens != null && ens.hasMoreElements()) {
                NetworkInterface ni = ens.nextElement();
                String name = ni.getName();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()
                        || name.startsWith("p2p") || name.startsWith("tun")) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()
                            || a.isLinkLocalAddress()) continue;
                    if (name.startsWith("wlan")) return a.getHostAddress();
                    if (fallback.isEmpty()) fallback = a.getHostAddress();
                }
            }
        } catch (SocketException e) {
            Api.debug("local ip enum fail " + e.getMessage());
        }
        return fallback.isEmpty() ? "127.0.0.1" : fallback;
    }

    /** 解析 URL 查询参数 */
    public static String query(String path, String key) {
        int q = path.indexOf('?');
        if (q < 0) return "";
        String[] pairs = path.substring(q + 1).split("&");
        for (String p : pairs) {
            int i = p.indexOf('=');
            if (i < 0 || !p.substring(0, i).equals(key)) continue;
            try {
                return URLDecoder.decode(p.substring(i + 1), "UTF-8");
            } catch (UnsupportedEncodingException e) {
                return p.substring(i + 1);
            }
        }
        return "";
    }

    /** 解析非负整数参数 */
    public static int intQuery(String path, String key) {
        try {
            return Math.max(0, Integer.parseInt(query(path, key)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static SearchSession get(String sid) {
        if (sid == null || sid.isEmpty()) return null;
        SearchSession s;
        synchronized (SESSIONS) { s = SESSIONS.get(sid); }
        if (s == null) return null;
        if (System.currentTimeMillis() - s.mTouch > TTL_MS) {
            remove(sid);
            return null;
        }
        return s;
    }

    private static String snapshot(SearchSession s, int rv) {
        try {
            JSONObject o = new JSONObject()
                    .put("v", s.mVersion)
                    .put("text", s.mText)
                    .put("go", s.mGoSeq)
                    .put("ack", s.mAckSeq)
                    .put("pick", s.mPickSeq)
                    .put("pickAck", s.mPickAck)
                    .put("pickIdx", s.mPickIndex)
                    .put("rv", s.mResultVer)
                    .put("expired", false);
            if (rv < s.mResultVer) o.put("results", new JSONArray(s.mResults));
            return o.toString();
        } catch (JSONException e) {
            return "{\"expired\":true}";
        }
    }

    private static String expired() {
        return "{\"expired\":true}";
    }

    private static String hex(byte[] b) {
        char[] cs = new char[b.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < b.length; i++) {
            cs[i * 2] = digits[(b[i] >> 4) & 0xF];
            cs[i * 2 + 1] = digits[b[i] & 0xF];
        }
        return new String(cs);
    }

    private static String html(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String pageHtml(String sid, String deviceName) {
        StringBuilder b = new StringBuilder(6000);
        b.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,")
                .append("viewport-fit=cover\"><title>遥控搜索 · Neo Video Hub</title><style>")
                .append("*{box-sizing:border-box}body{margin:0;min-height:100vh;color:#f3f6ff;")
                .append("background:#080b14;background-image:")
                .append("radial-gradient(900px 480px at 12% -10%,rgba(89,180,255,.20),transparent 60%),")
                .append("radial-gradient(700px 420px at 100% 0%,rgba(232,196,128,.14),transparent 60%);")
                .append("font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',")
                .append("sans-serif;padding:max(22px,env(safe-area-inset-top)) 18px 40px}")
                .append(".wrap{max-width:520px;margin:0 auto}header{display:flex;align-items:center;")
                .append("gap:12px;margin-bottom:22px}.logo{width:44px;height:44px;border-radius:14px;")
                .append("display:grid;place-items:center;background:linear-gradient(145deg,#8be3ff,#4f7cff);")
                .append("color:#08101c;font-weight:800;font-size:20px;box-shadow:0 10px 30px rgba(79,124,255,.35)}")
                .append("h1{font-size:20px;margin:0;letter-spacing:.5px}header p{margin:3px 0 0;font-size:12px;")
                .append("color:#8f9bb3}.pill{margin-left:auto;font-size:11px;padding:6px 10px;")
                .append("border-radius:999px;background:rgba(127,227,255,.12);color:#7fe3ff;")
                .append("border:1px solid rgba(127,227,255,.28);white-space:nowrap}")
                .append(".pill.off{background:rgba(255,138,138,.12);color:#ff9a9a;border-color:")
                .append("rgba(255,138,138,.3)}.card{border-radius:24px;padding:22px;")
                .append("background:linear-gradient(160deg,rgba(30,36,54,.92),rgba(16,20,32,.92));")
                .append("border:1px solid rgba(255,255,255,.09);box-shadow:0 24px 60px rgba(0,0,0,.45)}")
                .append("label{display:block;font-size:13px;color:#c7d0e2;margin-bottom:10px}")
                .append(".inputbox{display:flex;align-items:center;gap:8px;background:rgba(8,11,20,.75);")
                .append("border:1px solid rgba(255,255,255,.10);border-radius:16px;padding:6px 8px 6px 14px;")
                .append("transition:border-color .2s,box-shadow .2s}.inputbox:focus-within{")
                .append("border-color:rgba(127,227,255,.65);box-shadow:0 0 0 4px rgba(127,227,255,.09)}")
                .append("input{flex:1;min-width:0;border:0;outline:0;background:transparent;color:#fff;")
                .append("font-size:18px;line-height:44px}input::placeholder{color:#5b657c}")
                .append("button{border:0;cursor:pointer;font-family:inherit}.clear{background:")
                .append("rgba(255,255,255,.07);color:#9aa5bb;border-radius:11px;padding:8px 12px;font-size:12px}")
                .append(".meta{display:flex;justify-content:space-between;font-size:11px;color:#6f7a91;margin-top:9px}")
                .append(".mirror{margin-top:18px;padding:14px 16px;border-radius:16px;")
                .append("background:rgba(232,196,128,.08);border:1px solid rgba(232,196,128,.18)}")
                .append(".mirror small{display:block;color:#e8c480;font-size:11px;margin-bottom:6px}")
                .append(".mirror strong{font-size:17px;font-weight:600;word-break:break-all}")
                .append(".primary{width:100%;margin-top:18px;padding:15px;border-radius:16px;font-size:16px;")
                .append("font-weight:700;color:#08101c;background:linear-gradient(135deg,#8be3ff,#e8c480);")
                .append("box-shadow:0 12px 30px rgba(139,227,255,.22)}.primary:active{transform:scale(.985)}")
                .append(".msg{min-height:18px;margin:12px 2px 0;font-size:12px;color:#7fe3ff}")
                .append(".tips{margin-top:20px;display:grid;gap:10px}.tip{display:flex;gap:10px;")
                .append("align-items:flex-start;padding:13px 15px;border-radius:16px;background:")
                .append("rgba(255,255,255,.04);border:1px solid rgba(255,255,255,.06);")
                .append("font-size:12px;color:#aab4c8}.tip b{color:#e8c480}")
                .append(".results{margin-top:16px;display:none}.results.on{display:block}")
                .append(".results h2{font-size:13px;color:#e8c480;margin:0 0 12px}")
                .append(".grid{display:grid;grid-template-columns:repeat(2,1fr);gap:10px}")
                .append(".item{display:flex;gap:10px;align-items:center;padding:8px;border-radius:14px;")
                .append("background:rgba(255,255,255,.05);border:1px solid rgba(255,255,255,.07);")
                .append("cursor:pointer;text-align:left;color:#f3f6ff;width:100%}")
                .append(".item:active{background:rgba(139,227,255,.18)}")
                .append(".item img{width:46px;height:62px;object-fit:cover;border-radius:8px;")
                .append("background:#1b2233}.item .txt{min-width:0}.item b{display:block;font-size:13px;")
                .append("white-space:nowrap;overflow:hidden;text-overflow:ellipsis}")
                .append(".item small{display:block;font-size:11px;color:#8f9bb3;margin-top:4px}")
                .append("</style></head><body><div class=\"wrap\"><header><div class=\"logo\">N</div>")
                .append("<div><h1>遥控搜索</h1><p>").append(html(deviceName))
                .append(" · 电视端</p></div><span id=\"status\" class=\"pill\">连接中</span></header>")
                .append("<section class=\"card\"><label for=\"kw\">输入想看的片名 / 演员</label>")
                .append("<div class=\"inputbox\"><input id=\"kw\" maxlength=\"60\" autocomplete=\"off\" ")
                .append("enterkeyhint=\"search\" placeholder=\"电影、电视剧、演员…\"><button id=\"clear\" ")
                .append("class=\"clear\">清空</button></div><div class=\"meta\"><span>输入内容实时同步到电视搜索框")
                .append("</span><span id=\"count\">0/60</span></div><div class=\"mirror\"><small>电视端当前内容")
                .append("</small><strong id=\"mirror\">等待输入…</strong></div>")
                .append("<button id=\"go\" class=\"primary\">在电视上搜索 →</button>")
                .append("<p id=\"msg\" class=\"msg\">输入时会实时出现在电视上</p></section>")
                .append("<section class=\"results\" id=\"results\"><h2>搜索结果 · 点选即在电视打开</h2>")
                .append("<div class=\"grid\" id=\"grid\"></div></section>")
                .append("<section class=\"tips\"><div class=\"tip\"><b>01</b><span>手机输入，电视搜索框同步显示</span>")
                .append("</div><div class=\"tip\"><b>02</b><span>点击「在电视上搜索」开始播放资源检索</span></div>")
                .append("</div><div class=\"tip\"><b>03</b><span>在下方结果中点片名，电视直接打开详情</span></div>")
                .append("</div></div><script>const SID='").append(sid).append("';")
                .append("let v=0,seq=0,goSeq=0,pickSeq=0,rv=0;const $=id=>document.getElementById(id);")
                .append("const kw=$('kw'),mirror=$('mirror'),count=$('count'),status=$('status'),msg=$('msg');")
                .append("function sync(t){mirror.textContent=t||'等待输入…';count.textContent=t.length+'/60';}")
                .append("function bad(){status.textContent='未连接';status.className='pill off';}")
                .append("kw.addEventListener('input',()=>{const t=kw.value.slice(0,60);sync(t);seq++;")
                .append("fetch('/search/input?sid='+SID+'&seq='+seq+'&text='+encodeURIComponent(t),")
                .append("{cache:'no-store'}).then(r=>r.json()).then(j=>{if(j.expired)over();")
                .append("}).catch(bad);});")
                .append("$('clear').onclick=()=>{kw.value='';sync('');kw.focus();")
                .append("kw.dispatchEvent(new Event('input'));};")
                .append("$('go').onclick=()=>{if(!kw.value.trim()){msg.textContent='先输入片名再搜索';return;}")
                .append("goSeq=++seq;fetch('/search/go?sid='+SID+'&seq='+goSeq,{cache:'no-store'})")
                .append(".then(r=>r.json()).then(j=>{msg.textContent='已发送到电视';if(j.expired)over();")
                .append("}).catch(bad);};")
                .append("function draw(list){const g=$('grid');g.innerHTML='';list.forEach((m,i)=>{")
                .append("const b=document.createElement('button');b.className='item';")
                .append("const img=document.createElement('img');img.src=m.pic||'';img.alt='';")
                .append("img.onerror=()=>{img.style.visibility='hidden'};")
                .append("const t=document.createElement('div');t.className='txt';")
                .append("const n=document.createElement('b');n.textContent=m.name||'未命名';")
                .append("const s=document.createElement('small');s.textContent=m.meta||'';")
                .append("t.appendChild(n);t.appendChild(s);b.appendChild(img);b.appendChild(t);")
                .append("b.onclick=()=>{pickSeq=++seq;fetch('/search/pick?sid='+SID+'&seq='+pickSeq+'&i='+i,")
                .append("{cache:'no-store'}).then(r=>r.json()).then(j=>{")
                .append("msg.textContent='已发送到电视，正在打开…';if(j.expired)over();}).catch(bad);};")
                .append("g.appendChild(b);});$('results').className='results on';}")
                .append("async function poll(){try{const r=await fetch('/search/poll?sid='+SID+'&v='+v+'&rv='+rv,")
                .append("{cache:'no-store'});const j=await r.json();if(j.expired){over();return;}v=j.v;")
                .append("status.textContent='电视已连接';status.className='pill';")
                .append("if(j.text!==kw.value)mirror.textContent=j.text||'等待输入…';")
                .append("if(j.rv>rv){rv=j.rv;if(j.results&&j.results.length)draw(j.results);")
                .append("else $('results').className='results';}")
                .append("if(goSeq>0&&j.ack>=goSeq){msg.textContent='电视已开始搜索：'+kw.value;goSeq=0;}")
                .append("if(pickSeq>0&&j.pickAck>=pickSeq){msg.textContent='电视已打开所选影片';pickSeq=0;}")
                .append("}catch(e){bad();}setTimeout(poll,150);}")
                .append("function over(){status.textContent='二维码已过期';status.className='pill off';")
                .append("msg.textContent='请回到电视重新扫码';}")
                .append("sync('');kw.focus();poll();</script></body></html>");
        return b.toString();
    }

    private static final class SearchSession {
        private String mText = "";
        private int mVersion;
        private int mPhoneSeq;
        private int mGoSeq;
        private int mAckSeq;
        private int mPickSeq;
        private int mPickAck;
        private int mPickIndex = -1;
        private int mResultVer;
        private String mResults = "[]";
        private long mTouch = System.currentTimeMillis();
    }
}
