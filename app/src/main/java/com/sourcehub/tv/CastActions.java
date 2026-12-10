package com.sourcehub.tv;

import android.content.Context;
import android.content.Intent;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * 投屏指令处理：配对、播放拉起、遥控命令。
 *
 * @author AI-Generated
 */
public final class CastActions {
    /** 播放指令广播：PlaybackActivity 与 CastPlayerBridge 接收 */
    public static final String ACTION_CAST_PLAY = "com.sourcehub.tv.CAST_PLAY";
    public static final String ACTION_CAST_CMD = "com.sourcehub.tv.CAST_CMD";

    private CastActions() { }

    /** 配对：校验电视端显示的 6 位码，成功换取长期 token */
    public static String pair(Context ctx, String body) {
        String code = optString(body, "code");
        if (!CastConfig.checkCode(ctx, code)) {
            return "{\"ok\":false,\"msg\":\"配对码错误，请刷新后重试\"}";
        }
        String token = CastConfig.issueToken(ctx);
        return "{\"ok\":true,\"token\":\"" + token + "\"}";
    }

    /** 手机扫码打开的直连页：展示设备名，点按钮即用 URL 内配对码完成配对 */
    public static String pairPage(Context ctx, String code) {
        String name = CastConfig.deviceName(ctx);
        StringBuilder b = new StringBuilder(2600);
        b.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,")
                .append("viewport-fit=cover\"><title>扫码配对 · Neo Video Hub</title><style>")
                .append("*{box-sizing:border-box}body{margin:0;min-height:100vh;color:#f3f6ff;")
                .append("background:#080b14;background-image:radial-gradient(700px 420px at 20% -10%,")
                .append("rgba(89,180,255,.22),transparent 60%),radial-gradient(600px 380px at 100% 0%,")
                .append("rgba(232,196,128,.16),transparent 60%);font-family:-apple-system,")
                .append("BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',sans-serif;")
                .append("padding:max(36px,env(safe-area-inset-top)) 20px 40px}")
                .append(".wrap{max-width:460px;margin:0 auto}.logo{width:56px;height:56px;border-radius:18px;")
                .append("display:grid;place-items:center;background:linear-gradient(145deg,#8be3ff,#4f7cff);")
                .append("color:#08101c;font-weight:800;font-size:26px;box-shadow:0 12px 34px rgba(79,124,255,.4)}")
                .append("h1{font-size:22px;margin:18px 0 4px}header p{margin:0;color:#8f9bb3;font-size:13px}")
                .append(".card{margin-top:24px;border-radius:24px;padding:24px;")
                .append("background:linear-gradient(160deg,rgba(30,36,54,.94),rgba(16,20,32,.94));")
                .append("border:1px solid rgba(255,255,255,.09);box-shadow:0 24px 60px rgba(0,0,0,.45)}")
                .append(".code{font-size:34px;letter-spacing:8px;color:#e8c480;text-align:center;")
                .append("font-weight:700;margin:6px 0 18px}.primary{width:100%;padding:16px;border:0;")
                .append("border-radius:16px;font-size:16px;font-weight:700;color:#08101c;cursor:pointer;")
                .append("background:linear-gradient(135deg,#8be3ff,#e8c480);box-shadow:0 12px 30px rgba(139,227,255,.22)}")
                .append(".primary:disabled{opacity:.55;cursor:default}.msg{min-height:20px;margin-top:14px;")
                .append("text-align:center;font-size:13px;color:#7fe3ff}.ok{color:#8be3ff}.err{color:#ff9a9a}")
                .append(".tip{margin-top:18px;font-size:12px;color:#8f9bb3;text-align:center;line-height:1.8}")
                .append("</style></head><body><div class=\"wrap\"><div class=\"logo\">N</div>")
                .append("<h1>扫码配对</h1><p>").append(name).append("</p>")
                .append("<section class=\"card\"><div style=\"font-size:12px;color:#9aa5bb;text-align:center\">")
                .append("电视配对码</div><div class=\"code\">").append(code).append("</div>")
                .append("<button id=\"go\" class=\"primary\">一键配对</button>")
                .append("<div id=\"msg\" class=\"msg\">确认电视屏幕显示相同配对码后点击</div></section>")
                .append("<div class=\"tip\">配对仅在本机本次启动内有效<br>同一局域网下可直接向电视推送影片</div>")
                .append("</div><script>const CODE='").append(code).append("';")
                .append("const go=document.getElementById('go'),msg=document.getElementById('msg');")
                .append("go.onclick=()=>{go.disabled=true;msg.className='msg';msg.textContent='正在配对…';")
                .append("fetch('/pair',{method:'POST',headers:{'Content-Type':'application/json'},")
                .append("body:JSON.stringify({code:CODE})}).then(r=>r.json()).then(j=>{")
                .append("if(j.ok){msg.className='msg ok';msg.textContent='配对成功，可回到播放页投屏';")
                .append("go.textContent='已配对';}else{msg.className='msg err';")
                .append("msg.textContent=j.msg||'配对失败';go.disabled=false;}})")
                .append(".catch(()=>{msg.className='msg err';msg.textContent='连接失败';go.disabled=false;});};")
                .append("</script></body></html>");
        return b.toString();
    }

    /** 生成新的配对码并返回给电视端界面显示 */
    public static String newCode(Context ctx) {
        String code = CastConfig.newCode(ctx);
        return "{\"code\":\"" + code + "\"}";
    }

    /** 播放指令：鉴权后拉起播放页，携带影片 id/集数/进度 */
    public static String play(Context ctx, String body) {
        String token = optString(body, "token");
        if (!checkToken(ctx, token)) return deny();
        int id = optInt(body, "id", 0);
        String nid = optString(body, "nid");
        String name = optString(body, "name");
        String pic = optString(body, "pic");
        String ep = optString(body, "ep");
        int epIndex = optInt(body, "epIndex", 0);
        long posMs = optLong(body, "posMs", 0);
        if (id <= 0) return "{\"ok\":false,\"msg\":\"缺少影片 id\"}";

        Intent i = new Intent(ctx, PlaybackActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        i.putExtra("id", id);
        i.putExtra("nid", nid);
        i.putExtra("name", name);
        i.putExtra("pic", pic);
        i.putExtra("ep", ep);
        i.putExtra("epIndex", epIndex);
        i.putExtra("castPosMs", posMs);
        i.putExtra("fromCast", true);
        ctx.startActivity(i);
        Api.debug("cast play id=" + id + " ep=" + epIndex + " pos=" + posMs);
        return "{\"ok\":true}";
    }

    /** 遥控指令：鉴权后广播给播放页处理（播放/暂停/进度/音量/上下集） */
    public static String cmd(Context ctx, String body) {
        String token = optString(body, "token");
        if (!checkToken(ctx, token)) return deny();
        String action = optString(body, "action");
        long value = optLong(body, "value", 0);
        Intent i = new Intent(ACTION_CAST_CMD);
        i.setPackage(ctx.getPackageName());
        i.putExtra("action", action);
        i.putExtra("value", value);
        ctx.sendBroadcast(i);
        Api.debug("cast cmd " + action + " value=" + value);
        return "{\"ok\":true}";
    }

    /** 校验 token（未配对时拒绝） */
    private static boolean checkToken(Context ctx, String token) {
        String expect = CastConfig.token(ctx);
        return !expect.isEmpty() && expect.equals(token);
    }

    private static String deny() {
        return "{\"ok\":false,\"msg\":\"未配对或配对已失效\"}";
    }

    private static String optString(String body, String key) {
        try { return new JSONObject(body).optString(key, ""); }
        catch (JSONException e) { return ""; }
    }

    private static int optInt(String body, String key, int def) {
        try { return new JSONObject(body).optInt(key, def); }
        catch (JSONException e) { return def; }
    }

    private static long optLong(String body, String key, long def) {
        try { return new JSONObject(body).optLong(key, def); }
        catch (JSONException e) { return def; }
    }
}
