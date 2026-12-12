package com.sourcehub.tv;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.ui.PlayerView;

import com.sourcehub.tv.glass.GlassCapsule;
import com.sourcehub.tv.glass.GlassControl;

/** 全屏播放：只取蓝光/最高清晰度；播完自动下一集。 */
public class PlaybackActivity extends AppCompatActivity {
    private static final String TAG = "Playback";
    private static final java.util.regex.Pattern P_CHANNEL_DIGITS = java.util.regex.Pattern.compile("\\d+");
    // 直播首帧看门狗：起播后该时间内未真正出画面则换源/换台自救
    private static final long LIVE_FIRST_FRAME_TIMEOUT_MS = 10_000;
    // 播放中卡顿看门狗（S1+S2）：每 2s 采样一次 position，连续 2 次不前进（≈4s）判定卡住
    private static final long STALL_SAMPLE_INTERVAL_MS = 2_000;
    private static final int STALL_TICKS_TO_RECOVER = 2;      // 灵敏档：约 4s 触发
    private static final long STALL_STABLE_TICKS = 5;         // 连续前进 5 次（10s）视为稳定，复位恢复级别
    private static final long STALL_RECOVER_COOLDOWN_MS = 8_000;  // 卡顿自救冷却，防反复重建
    // 假活震荡检测：短窗口内 ready→buffering 反复（源断流震荡，实测可拖 400+ 秒）
    private static final int FAKE_ALIVE_FLAPS = 4;                // 窗口内震荡次数阈值
    private static final long FAKE_ALIVE_WINDOW_MS = 12_000;      // 震荡统计窗口
    // E1：抖动频道动态缓冲——反复卡顿的频道下次起播用更大缓冲，减少再卡
    private static final int[] BUFFER_FAST = {5000, 15000, 500, 1500};      // 秒开档（默认）
    private static final int[] BUFFER_STABLE = {15000, 45000, 2000, 5000};  // 稳定档：缓冲翻倍，抗抖
    private final java.util.Set<String> jitterChannels =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());  // 会话级抖动频道（稳定key）
    private boolean playerStableBuffer = false;    // 当前 player 是否稳定档
    private boolean saverStarted = false;          // 进度 saver 只启动一次，避免重建 player 后重复循环
    // 无声检测名单（可下发）：MIME 与解码器名双条件命中才判定，默认值来自 VIDAA/MT9655 实测
    private static final String P_SILENT_MIMES = "persist.sourcehub.live.silent_mimes";
    private static final String P_SILENT_DECODERS = "persist.sourcehub.live.silent_decoders";
    private static final String DEF_SILENT_MIMES = "audio/mpeg-L2";
    private static final String DEF_SILENT_DECODERS = "c2.mtk.mpeg.decoder";
    private ExoPlayer player;
    private PlayerView view;
    private TextView titleView;
    private String baseTitle = "";          // 片名（不含画质标签）
    private int shownQualityRes = -1;       // 当前显示的画质（真实解码画面高度，如实显示）
    private String currentNid;              // 当前点播 nid，网络质量变化时重新选源
    private int lastNetLimit = -1;          // 上次网络画质上限
    private long lastQualitySwitchTs;       // 网络换源节流
    private ConnectivityManager.NetworkCallback networkCb;
    // ================= 网络断连自愈（S3）=================
    private volatile boolean networkOffline;      // 当前是否处于断网状态（冻结卡顿检测）
    private boolean networkOfflinePending;        // 断网确认防抖：onLost 后待确认
    private boolean networkWasOffline;            // 记录曾断网，供 onAvailable 判断是否需要重播
    private long lastNetworkEventTs;              // 网络事件节流
    private Runnable mConfirmOffline;             // 稳定的 Runnable 对象（onCreate 初始化，供 removeCallbacks 匹配）
    private Runnable mReplayNetwork;
    private int vodId;
    private String[] nids;
    private int epIndex = 0;
    private int vodRetry = 0;   // 点播单集原地重试计数：源抖动时先重试当前源，消掉再换集/退出
    private String gpuFailUrl;  // 本机 GPU 无法渲染（帧处理失败）的码流，同源不反复重试
    private int gpuFailCount;
    private String fallbackNid;  // 智能档：4K源播放失败时回退的普通源URL
    private boolean fallbackUsed; // 本集是否已回退过普通源（防循环）
    private String vodName, vodPic, epName;
    private long castSeekMs;      // 投屏下发的起播进度
    private boolean fromCast;     // 是否由投屏指令拉起
    private final android.content.BroadcastReceiver castCmdReceiver = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, android.content.Intent i) {
            handleCastCmd(i.getStringExtra("action"), i.getLongExtra("value", 0));
        }
    };
    private boolean castReceiverRegistered;
    private QualityController qualityCtrl;  // 画质增强总线（基础降噪/场景切换）
    private boolean isLive;   // 直播：跳过点播的详情/历史进度逻辑
    private LiveSource.Channel liveChannel;
    private FrameLayout channelPanel;      // 左侧滑出的频道面板
    private android.app.Dialog panelDialog;
    // ================= TV 面板确定性导航（自管焦点，不依赖 Android 焦点搜索）=================
    private final java.util.List<View> tvChipViews = new java.util.ArrayList<>();
    private final java.util.List<TextView> tvChipTexts = new java.util.ArrayList<>();
    private int tvChipFocus = 0;          // 当前焦点芯片下标
    private boolean tvRowsMode;           // false=芯片导航 true=频道列表导航
    private int tvRowFocus = 0;           // 当前沿内行下标
    /** 面板行持有者：原生 LinearLayout 行带 label；GlassControl 导航行走 glass 通道重绘 */
    private static class TvRow { View v; TextView label; GlassControl glass; boolean cur; }
    private final java.util.List<TvRow> tvRows = new java.util.ArrayList<>();
    private android.widget.ScrollView panelSc;
    private android.widget.HorizontalScrollView panelHsv;
    private int panelWidth;
    private int failStreak = 0;   // 直播连续失败计数
    /** 会话级失败频道集合（稳定 key）：自动换台跳过它们，避免绕回已知坏台 */
    private final java.util.Set<String> failedChannels =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    /** 会话级曾成功起播的频道 key：全失败时优先回退到这些已验证可播的台 */
    private final java.util.Set<String> everPlayedChannels =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private long lastSourceSwitchTs;  // 换源节流：避免错误风暴下 300ms 内反复重建播放器
    /** 本次会话因「无声音轨」跳过的源，按频道 key 分组，避免跨频道误跳 */
    private final java.util.Map<String, java.util.Set<String>> silentSkippedUrls =
            java.util.Collections.synchronizedMap(new java.util.HashMap<>());
    /** 本次会话「MIME → 本机解码器名」探测缓存，避免音轨变化时反复遍历 MediaCodecList */
    private final java.util.Map<String, String> silentDecoderCache = new java.util.HashMap<>();
    private long lastBackTs;      // 返回键双击退出计时（手机触屏）
    private StringBuilder numberBuffer = new StringBuilder();  // 直播数字键选台缓冲
    private long numberTs;        // 数字键最后输入时间
    private final Runnable kidsTick = new Runnable() {
        @Override public void run() {
            if (KidsMode.isOn(PlaybackActivity.this)) {
                KidsMode.addUsedMs(PlaybackActivity.this, 30000);
                if (KidsMode.isTimeUp(PlaybackActivity.this)) {
                    KidsMode.setOn(PlaybackActivity.this, false);
                    Toast.makeText(PlaybackActivity.this, "今日观看时长已用完", Toast.LENGTH_LONG).show();
                    finish();
                    return;
                }
            }
            ui.postDelayed(this, 30000);
        }
    };
    /** TV 遥控器单次返回；手机触屏需二次确认退出 */
    private boolean isTvDevice() {
        try {
            android.app.UiModeManager um =
                    (android.app.UiModeManager) getSystemService(UI_MODE_SERVICE);
            if (um != null && um.getCurrentModeType() == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION) {
                return true;
            }
        } catch (Exception ignored) {}
        return !getPackageManager().hasSystemFeature(
                android.content.pm.PackageManager.FEATURE_TOUCHSCREEN);
    }
    /** 返回退出：TV 单次直接退出；手机 2 秒内二次确认 */
    private void exitWithConfirm() {
        if (isTvDevice()) { finish(); return; }
        long now = System.currentTimeMillis();
        if (now - lastBackTs < 2000) {
            finish();
        } else {
            lastBackTs = now;
            Toast.makeText(this, "再按一次返回退出播放", Toast.LENGTH_SHORT).show();
        }
    }
    private boolean seekApplied;  // 续播只应用一次
    private int liveUrlIndex;     // 当前频道正在使用的源序号（同频道换源）
    private int playToken;        // 播放代次：每次起播自增，延迟回调据此丢弃过期操作
    private boolean isWaitingFirstFrame;  // 本次起播是否仍在等真实首帧
    private long firstFrameStartTs;       // 本次起播发起时刻
    /** 直播首帧看门狗：超时未出画面则走换源/换台自救 */
    private final Runnable firstFrameWatchdog = () -> {
        if (isFinishing() || isDestroyed() || !isLive || !isWaitingFirstFrame) return;
        LiveMetrics.firstFrameTimeout();
        LiveMetrics.dump("liveFirstFrameTimeout");
        boolean recovering = recoverLivePlayback("长时间无画面");
        if (!recovering && isWaitingFirstFrame && !isFinishing() && !isDestroyed()) {
            scheduleFirstFrameWatchdog(LIVE_FIRST_FRAME_TIMEOUT_MS);
        }
    };

    // ================= 播放中卡顿自愈（S1 检测 + S2 分级恢复）=================
    private long stallLastPos = -1;        // 上次采样的播放位置
    private int stallTicks = 0;            // 连续停滞采样次数
    private long stallStableTicks = 0;     // 连续前进采样次数（用于复位恢复级别）
    private int stallRecoverLevel = 0;     // 当前已升级到的恢复级别（0=正常）
    // 假活震荡状态（每次起播在 resetStallSamplerForNewPlayback 复位）
    private int fakeAliveFlaps = 0;        // 窗口内 ready→buffering 次数
    private long fakeAliveWindowStart = 0; // 震荡统计窗口起点
    private boolean fakeAliveLastReady;    // 上次状态是否 READY（只统计下降沿）
    private long lastStallRecoverTs;       // 上次卡顿自救时刻（冷却）
    private boolean stallSamplerArmed;     // 采样器是否已启动
    /** 卡顿采样器：首帧已出、用户未暂停时，检测 position 是否停滞 */
    private final Runnable stallSampler = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (isLive) sampleStall();
            ui.postDelayed(this, STALL_SAMPLE_INTERVAL_MS);
        }
    };

    /** S1：采样一次，判断画面是否卡住；命中则交给 S2 分级恢复 */
    private void sampleStall() {
        if (player == null || !isLive) return;
        // 首帧未出 / 用户主动暂停 / 空闲或结束：跳过并复位。
        // STATE_BUFFERING 故意不跳过：短暂缓冲(1~2s)不会累计到 2 次 tick，
        // 但持续缓冲>4s 且 position 不动就是真卡住，应触发恢复。
        int st = player.getPlaybackState();
        boolean wantPlay = player.getPlayWhenReady();
        // S3：断网期间冻结卡顿检测——position 停滞是断网导致的，不是源的问题，
        // 若此时触发 L1/L2/L3 会把好源误判为坏源、乱换台
        if (networkOffline || isWaitingFirstFrame || !wantPlay
                || st == Player.STATE_IDLE || st == Player.STATE_ENDED) {
            stallLastPos = -1; stallTicks = 0; stallStableTicks = 0;
            return;
        }
        long pos = player.getCurrentPosition();
        if (stallLastPos < 0) { stallLastPos = pos; return; }
        // position 有明显前进（>250ms）：视为在播，累计稳定次数
        if (pos - stallLastPos > 250) {
            stallLastPos = pos;
            stallTicks = 0;
            stallStableTicks++;
            if (stallStableTicks >= STALL_STABLE_TICKS && stallRecoverLevel != 0) {
                Api.debug("stall recovered stably, reset level=" + stallRecoverLevel);
                stallRecoverLevel = 0;   // 稳定播放 10s，判定已恢复，复位级别
                stallStableTicks = 0;
            }
            return;
        }
        // position 停滞（画面定格、缓冲耗尽不抛 error 的典型卡顿）
        stallTicks++;
        stallStableTicks = 0;
        Api.debug("stall tick=" + stallTicks + " pos=" + pos + " st=" + st + " lvl=" + stallRecoverLevel);
        if (stallTicks >= STALL_TICKS_TO_RECOVER) {
            stallTicks = 0;
            stallLastPos = -1;
            recoverStalledPlayback();
        }
    }

    /** S2：卡顿分级恢复——L1 原地重播 → L2 同频道换源 → L3 换台；带冷却防死循环 */
    private void recoverStalledPlayback() {
        long now = System.currentTimeMillis();
        if (now - lastStallRecoverTs < STALL_RECOVER_COOLDOWN_MS) {
            Api.debug("stall recover cooled down, skip");
            return;
        }
        lastStallRecoverTs = now;
        stallRecoverLevel++;
        LiveMetrics.stallDetected();
        Api.debug("STALL DETECTED ch=" + vodName + " url=" + currentUrl + " -> recover L" + stallRecoverLevel);
        if (stallRecoverLevel == 1) {
            // L1：原地重播当前源（很多卡顿 stop+prepare 同 URL 即可恢复，不打扰换台）
            Api.debug("stall recover L1 replay same url");
            LiveMetrics.stallRecover(1);
            showVodOsd("画面卡顿 · 正在恢复", 1200);
            initPlayer(currentUrl, "直播");
        } else if (stallRecoverLevel == 2) {
            // L2：同频道换下一个源；同时标记该频道为抖动（E1：下次起播用大缓冲）
            Api.debug("stall recover L2 switch source");
            if (liveChannel != null) jitterChannels.add(LiveSource.channelKey(liveChannel));
            if (switchSourceInChannel("画面卡顿")) {
                LiveMetrics.stallRecover(2);
            } else {
                // 该频道无更多源，直接升到 L3
                stallRecoverLevel = 2;
                recoverStalledPlayback();
            }
        } else {
            // L3：标记失败频道并换台
            Api.debug("stall recover L3 switch channel");
            LiveMetrics.stallRecover(3);
            markCurrentFailed();
            Toast.makeText(this, "画面持续卡顿，自动切换下一台", Toast.LENGTH_SHORT).show();
            final int token = playToken;
            ui.postDelayed(() -> {
                if (!LivePlayLogic.isTokenValid(token, playToken)) return;
                switchChannelByStep(1, true);
            }, 300);
            stallRecoverLevel = 0;
        }
    }

    /** 启动卡顿采样器（进入直播时） */
    private void armStallSampler() {
        if (stallSamplerArmed) return;
        stallSamplerArmed = true;
        stallLastPos = -1; stallTicks = 0; stallStableTicks = 0; stallRecoverLevel = 0;
        // S3：进入直播时按当前连通性初始化，避免残留状态误触发重播
        networkOffline = !NetworkQuality.isOnline(this);
        networkWasOffline = networkOffline;
        networkOfflinePending = false;
        ui.removeCallbacks(mConfirmOffline);
        ui.removeCallbacks(mReplayNetwork);
        ui.removeCallbacks(stallSampler);
        ui.postDelayed(stallSampler, STALL_SAMPLE_INTERVAL_MS);
    }

    /** 切台/换源时复位卡顿采样状态，避免把新源的加载期误判为卡顿 */
    private void resetStallSamplerForNewPlayback() {
        stallLastPos = -1; stallTicks = 0; stallStableTicks = 0;
        // 假活震荡状态同步复位：新源重新统计
        fakeAliveFlaps = 0; fakeAliveWindowStart = 0; fakeAliveLastReady = false;
    }

    /**
     * 假活震荡统计：只数「READY→BUFFERING」下降沿——源断流震荡时播放器反复
     * 短暂 ready 又跌回缓冲、position 几乎不动，S1 的 position 采样会被反复复位绕过，
     * 故单独用状态沿计数。达阈值判定假活源，换源并在死链名单回写。
     */
    private void trackFakeAliveOscillation(int state) {
        boolean ready = state == Player.STATE_READY;
        if (!ready && state == Player.STATE_BUFFERING && fakeAliveLastReady) {
            long now = System.currentTimeMillis();
            if (fakeAliveWindowStart == 0 || now - fakeAliveWindowStart > FAKE_ALIVE_WINDOW_MS) {
                fakeAliveWindowStart = now;
                fakeAliveFlaps = 0;
            }
            fakeAliveFlaps++;
            Api.debug("fake-alive flap " + fakeAliveFlaps + "/" + FAKE_ALIVE_FLAPS + " ch=" + vodName);
            if (fakeAliveFlaps >= FAKE_ALIVE_FLAPS) onFakeAliveDetected();
        }
        fakeAliveLastReady = ready;
    }

    /** 判定假活源：换源 + 死链回写；无备用源则标记频道换台。与 S1 共用冷却互斥 */
    private void onFakeAliveDetected() {
        long now = System.currentTimeMillis();
        if (now - lastStallRecoverTs < STALL_RECOVER_COOLDOWN_MS) {
            Api.debug("fake-alive recover cooled down, skip");
            return;
        }
        lastStallRecoverTs = now;
        Api.debug("FAKE ALIVE DETECTED flaps=" + FAKE_ALIVE_FLAPS
                + " in " + FAKE_ALIVE_WINDOW_MS + "ms ch=" + vodName + " url=" + currentUrl);
        LiveMetrics.fakeAlive();
        fakeAliveFlaps = 0; fakeAliveWindowStart = 0;
        if (!switchSourceInChannel("假活震荡")) {
            // 同频道源耗尽：标记失败换台（fallbackToPlayableChannel 已在 recoverLivePlayback，这里直接换台）
            markCurrentFailed();
            failStreak++;
            Toast.makeText(this, "该频道源反复断流，自动切换下一台", Toast.LENGTH_SHORT).show();
            final int token = playToken;
            ui.postDelayed(() -> {
                if (!LivePlayLogic.isTokenValid(token, playToken)) return;
                switchChannelByStep(1, true);
            }, 300);
        }
    }
    private boolean sortMode;     // 频道排序模式
    private int sortIndex;        // 排序模式下当前选中行
    private java.util.List<LiveSource.Channel> sortList;   // 排序中的频道副本
    private TextView channelOsd;   // 切台时屏幕下方显示的频道名
    private TextView codecOsd;     // 解码/画质状态 OSD
    private TvCodec.Device codecDevice;
    private TextView panelCrumb;
    private String panelProvince, panelCity;   // 地方台三级导航当前层级
    private LinearLayout panelList, panelChips;
    private String panelGroup;

    // ---- 控制坞：一整条玻璃 + 焦点镜片 ----
    private FrameLayout dock;
    private FrameLayout dockInner;         // 底部 5 按钮液体玻璃坞（拖动进度条时隐藏此层，保留占位防跳动）
    private LinearLayout progRow;          // 上方时间 + 进度条行
    private GlassCapsule dockBg, dockLens;
    private LinearLayout dockRow;
    private final GlassControl[] dockItems = new GlassControl[6];
    private int dockIndex = 2;
    // 控制坞尺寸（随屏幕自适应）：镜片定位必须用同一组值，否则会和按钮行错位重叠
    private int dockItemW, dockPadX, dockRowH, dockPadY, dockTotalW;
    private boolean focusOnBar = true;     // true=焦点在进度条（左右拖进度） false=焦点在按钮行（左右切按钮）
    private ProgressView bar;
    private TextView curTimeView, durTimeView;
    private TextView vodOsd;               // 点播轻提示胶囊（倍速 / 快进退 10 秒 / 暂停继续）
    private android.animation.ValueAnimator lensAnim;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int dockAnimSeq;
    private final Runnable autoHide = () -> hideDock();
    private final Runnable vodOsdHide = () -> {
        if (vodOsd == null) return;
        vodOsd.animate().alpha(0f).setDuration(220)
                .withEndAction(() -> { if (vodOsd != null) vodOsd.setVisibility(View.GONE); })
                .start();
    };
    private Runnable pendingSingleTap;
    private Runnable longPressRun;
    private boolean speedBoosting;
    // ---- 遥控器长按左右键 2× 倍速状态 ----
    private Runnable keySpeedRun;
    private boolean keyLongSpeed;
    private int keySpeedCode;
    // ---- 手机端左侧锁屏防误触 ----
    private LockButtonView lockBtn;
    private boolean screenLocked;
    private final Runnable lockAutoHide = () -> hideLockBtn();
    private static final String[] DOCK_LABELS = {"上一集", "快退 10s", "播放", "快进 10s", "下一集", "投屏"};

    @Override protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mConfirmOffline = this::confirmOffline;   // S3：稳定 Runnable，避免初始化器前向引用
        mReplayNetwork = this::replayNetwork;
        Ui.setup(this);
        setContentView(R.layout.player);
        // 先读 isLive：直播/点播决定是否构建控制坞
        Bundle b0 = getIntent().getExtras();
        isLive = b0 != null && b0.getBoolean("isLive", false);
        EnhanceMetrics.reset();
        EnhanceMetrics.setModule("off", "none");  // P2 AI 层当前禁用，接入时改为 superres/vulkan
        view = findViewById(R.id.player_view);
        titleView = findViewById(R.id.play_title);
        // 顶部片名应用左右安全留白，避免挖孔屏/圆角屏贴边裁切；过长时末尾省略
        int safeH = Ui.safeMarginH(this, 48);
        ((FrameLayout.LayoutParams) titleView.getLayoutParams()).leftMargin = safeH;
        int screenW = getResources().getDisplayMetrics().widthPixels;
        titleView.setMaxWidth(Math.max(dp(200), screenW - safeH * 2 - dp(24)));
        // 播放时隐藏片名，仅在控制坞呼出时显示
        titleView.setVisibility(View.GONE);
        view.setUseController(false);       // 用自己的玻璃控制坞

        // 点按/滑动层：直播（面板 + 滑动换台）和点播（暂停/双击快进退/长按倍速/横滑拖进度）共用
        buildTouchLayer();
        buildDock(findViewById(R.id.play_dock));
        buildVodOsd();
        buildLockButton();
        if (isLive) {
            // 直播不需要点播控制坞
            dock.setVisibility(View.GONE);
            dock.setAlpha(0f);
        } else {
            dock.postDelayed(this::showDock, 1200);
        }

        Bundle b = getIntent().getExtras();
        vodId = b.getInt("id");
        String nid = b.getString("nid");
        String name = b.getString("name");
        String ep = b.getString("ep");
        vodName = name;
        vodPic = b.getString("pic");
        epName = ep;
        castSeekMs = b.getLong("castPosMs", 0);
        fromCast = b.getBoolean("fromCast", false);
        fallbackNid = b.getString("fallbackNid");
        fallbackUsed = false;
        setBaseTitle(name);
        codecDevice = TvCodec.detect(getApplicationContext());
        registerNetworkQualityMonitor();

        // 直播：直接播放上次频道，并构建左侧频道面板
        if (isLive) {
            LiveMetrics.reset();
            dock.setVisibility(View.GONE);
            buildChannelPanel();
            buildChannelOsd();
            playLastChannel();
        } else {
            // CMS 片（4K片库等）自带播放地址：本地建选集，跳过主站按 id 查询（大 id 会溢出查不到）
            final String carriedRaw = b.getString("playUrlRaw");
            if (carriedRaw != null && !carriedRaw.isEmpty()) {
                java.util.List<Api.Ep> eps = CmsApi.episodes(carriedRaw);
                if (!eps.isEmpty()) {
                    nids = new String[eps.size()];
                    for (int i = 0; i < eps.size(); i++) {
                        nids[i] = eps.get(i).nid;
                        if (nids[i].equals(nid)) epIndex = i;
                    }
                }
                Api.debug("vod use carried playUrlRaw eps=" + (nids == null ? 0 : nids.length));
                prepare(nid);
            } else new AsyncTask<Void, Void, Api.Movie>() {
                @Override protected Api.Movie doInBackground(Void... v) {
                    try { return Api.detail(vodId); } catch (Exception e) { return null; }
                }
                @Override protected void onPostExecute(Api.Movie m) {
                    if (m != null && !m.episodes.isEmpty()) {
                        nids = new String[m.episodes.size()];
                        for (int i = 0; i < m.episodes.size(); i++) {
                            nids[i] = m.episodes.get(i).nid;
                            if (nids[i].equals(nid)) epIndex = i;
                        }
                    }
                    prepare(nid);
                }
            }.execute();
        }
    }

    // ================= 控制坞 =================
    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    /** 圆角纯色背景 */
    private android.graphics.drawable.GradientDrawable roundedBg(int color, float radiusDp) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }
    private float dpF(double v) { return (float) (v * getResources().getDisplayMetrics().density); }

    // ================= 片名后的实时画质标签（真实解码高度：4K/2K/1080P/816P...）=================
    private void setBaseTitle(String name) {
        baseTitle = name == null ? "" : name;
        renderTitle();
    }

    private void renderTitle() {
        if (titleView == null) return;
        String name = baseTitle == null ? "" : baseTitle;
        if (shownQualityRes <= 0) { titleView.setText(name); return; }
        String label = qualityDisplayLabel(shownQualityRes);
        SpannableString s = new SpannableString(name + "  " + label);
        int start = name.length() + 2;
        s.setSpan(new QualityBadgeSpan(getResources().getDisplayMetrics().density),
                start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        titleView.setText(s);
    }

    /** 点播真实分辨率证据回填（解码高度 / 轨道声明高度）：按「码流地址 + 片名」双键写入，
     *  直播频道不适用（同一流会随时变），也不拿它污染点播条目判定。 */
    private void recordVodEvidence(int height) {
        if (isLive || height <= 0) return;
        QualityVerdict.recordDecoded(PlaybackActivity.this, currentUrl, vodName, height);
    }

    /** 按实际解码画面高度判定画质：播放中分辨率每次变化都即时刷新标签 */
    private void updateQualityLabel(int heightPx) {
        if (heightPx <= 0) return;
        int res = heightPx;                     // 如实显示真实解码高度，不再四档归并
        if (res == shownQualityRes) return;
        shownQualityRes = res;
        renderTitle();
        Api.debug("quality=" + qualityDisplayLabel(res) + " height=" + heightPx);
        // 画质变化时把片名 + 画质短暂亮出，控制坞隐藏时也能看到实时变化
        if (titleView != null && titleView.getVisibility() != View.VISIBLE) {
            titleView.setVisibility(View.VISIBLE);
            ui.removeCallbacks(qualityTitleHide);
            ui.postDelayed(qualityTitleHide, 2400);
        }
    }

    private final Runnable qualityTitleHide = () -> {
        if (titleView == null) return;
        if (dock != null && dock.getVisibility() == View.VISIBLE && dock.getAlpha() > 0.5f) return;
        titleView.setVisibility(View.GONE);
    };

    /** 画质标签显示：≥2100 显示 4K、≥1400 显示 2K，其余如实显示真实高度（如 816P / 1080P）。
     *  选源命名仍走 NetworkQuality.label 的四档归并，此处只负责如实呈现。 */
    private static String qualityDisplayLabel(int h) {
        if (h >= 2100) return "4K";
        if (h >= 1400) return "2K";
        return h + "P";
    }

    /** 片名后的胶囊画质标签：跟随片名基线，不额外占一行 */
    private static final class QualityBadgeSpan extends ReplacementSpan {
        private final int textPx, padX;
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        QualityBadgeSpan(float density) {
            textPx = Math.round(12 * density);
            padX = Math.round(8 * density);
            text.setColor(0xFF8BE3FF);
            text.setTextSize(textPx);
            text.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            text.setTextAlign(Paint.Align.CENTER);
            bg.setColor(0xE6152833);
        }

        @Override public int getSize(Paint paint, CharSequence t, int start, int end,
                                     Paint.FontMetricsInt fm) {
            if (fm != null) {
                Paint.FontMetricsInt base = paint.getFontMetricsInt();
                fm.ascent = base.ascent;
                fm.descent = base.descent;
                fm.top = base.top;
                fm.bottom = base.bottom;
            }
            return Math.round(text.measureText(t, start, end) + padX * 2f);
        }

        @Override public void draw(Canvas canvas, CharSequence t, int start, int end,
                                   float x, int top, int y, int bottom, Paint paint) {
            float w = text.measureText(t, start, end) + padX * 2f;
            Paint.FontMetricsInt base = paint.getFontMetricsInt();
            // 胶囊高度限制在行高内，避免 TextView 按行高裁剪掉底部
            float h = Math.min(textPx * 1.7f, (bottom - top) * 0.9f);
            // 与片名视觉中心对齐，并夹在行高范围内，顶部/底部都不越界
            float center = y + (base.ascent + base.descent) / 2f;
            float cy = Math.max(top + h / 2f, Math.min(bottom - h / 2f, center));
            rect.set(x, cy - h / 2f, x + w, cy + h / 2f);
            canvas.drawRoundRect(rect, h / 2f, h / 2f, bg);
            Paint.FontMetrics tf = text.getFontMetrics();
            canvas.drawText(t, start, end, x + w / 2f, cy - (tf.ascent + tf.descent) / 2f, text);
        }
    }

    /** 网络质量变化 → 重新按网络/设备能力选源，让画质真的跟着网络走 */
    private void registerNetworkQualityMonitor() {
        try {
            ConnectivityManager cm =
                    (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm == null || codecDevice == null) return;
            networkCb = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    onNetworkBack();              // S3：联网恢复 → 自动重播当前台
                    scheduleQualityRecheck();
                }
                @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities nc) {
                    // 拿到带 INTERNET 能力才视为真正联网（避免仅连上 WiFi 但未通网）
                    if (nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                        onNetworkBack();
                    }
                    scheduleQualityRecheck();
                }
                @Override public void onLinkPropertiesChanged(Network network, LinkProperties lp) {
                    scheduleQualityRecheck();
                }
                @Override public void onLost(Network network) {
                    onNetworkGone();              // S3：断网 → 冻结卡顿检测，等恢复
                    scheduleQualityRecheck();
                }
            };
            cm.registerDefaultNetworkCallback(networkCb);
            lastNetLimit = Math.min(NetworkQuality.maxResolution(this),
                    TvCodec.maxResolution(codecDevice));
        } catch (Exception e) {
            Api.debug("network monitor unavailable: " + e.getMessage());
        }
    }

    // ================= S3：网络断连自愈 =================
    /** 断网：延迟确认后冻结卡顿检测，避免断网期误判卡顿乱换源 */
    private void onNetworkGone() {
        if (!isLive) return;
        long now = System.currentTimeMillis();
        if (now - lastNetworkEventTs < 800) return;   // 网络切换抖动节流
        lastNetworkEventTs = now;
        networkOfflinePending = true;
        ui.removeCallbacks(mConfirmOffline);
        ui.postDelayed(mConfirmOffline, 2500);   // 2.5s 后复查，抗 WiFi↔以太网切换抖动
    }

    private void confirmOffline() {
        if (isFinishing() || isDestroyed() || !isLive) return;
        if (!networkOfflinePending) return;
        if (NetworkQuality.isOnline(this)) { networkOfflinePending = false; return; }  // 已恢复，取消冻结
        if (networkOffline) return;
        networkOffline = true;
        networkWasOffline = true;
        LiveMetrics.networkLost();
        Api.debug("S3 network OFFLINE: freeze stall watchdog, ch=" + vodName);
        // 冻结期间停掉首帧狗与卡顿采样，避免误杀；采样器 run 内也会因 networkOffline 跳过
        ui.removeCallbacks(firstFrameWatchdog);
        showVodOsd("网络断开 · 等待恢复", 2500);
    }

    /** 联网恢复：取消冻结并自动重播当前台（仅在之前确实断过网时） */
    private void onNetworkBack() {
        if (!isLive) return;
        if (networkOfflinePending) { networkOfflinePending = false; ui.removeCallbacks(mConfirmOffline); }
        if (!networkWasOffline) return;   // 没断过网（如首次注册回调）不重播
        networkWasOffline = false;
        networkOffline = false;
        ui.removeCallbacks(mConfirmOffline);
        Api.debug("S3 network BACK: schedule replay current channel in 1.5s, ch=" + vodName);
        ui.removeCallbacks(mReplayNetwork);
        ui.postDelayed(mReplayNetwork, 1500);   // 等网络真正稳定再重播
    }

    private void replayNetwork() {
        if (isFinishing() || isDestroyed() || !isLive) return;
        if (NetworkQuality.isOnline(this) && currentUrl != null) {
            Api.debug("S3 auto replay url=" + currentUrl);
            LiveMetrics.networkReplayed();
            showVodOsd("网络已恢复 · 正在重播", 1800);
            initPlayer(currentUrl, "直播");   // 重播当前台当前源，重新武装看门狗
        } else {
            // 网络还没真正通，稍后重试
            ui.postDelayed(this::replayNetwork, 2000);
        }
    }

    private void scheduleQualityRecheck() {
        ui.removeCallbacks(qualityRecheckRun);
        ui.postDelayed(qualityRecheckRun, 1800);
    }

    private final Runnable qualityRecheckRun = () -> {
        if (isFinishing() || isDestroyed() || codecDevice == null) return;
        int limit = Math.min(NetworkQuality.maxResolution(this),
                TvCodec.maxResolution(codecDevice));
        if (limit == lastNetLimit) return;
        if (System.currentTimeMillis() - lastQualitySwitchTs < 10000) {
            ui.postDelayed(() -> scheduleQualityRecheck(), 3000);   // 网络抖动：延后重试，避免频繁换源黑屏
            return;
        }
        lastNetLimit = limit;
        lastQualitySwitchTs = System.currentTimeMillis();
        Api.debug("network quality changed, limit=" + limit);
        if (!isLive && currentNid != null && player != null) {
            long pos = player.getCurrentPosition();
            if (pos > 5000) { castSeekMs = pos; fromCast = false; }
            prepare(currentNid);
        } else if (isLive) {
            // 直播自适应码率由 HLS 播放器完成，这里只提示网络档位变化
            showVodOsd("网络变化 · 画质自动调整 " + NetworkQuality.label(limit), 1600);
        }
    };

    private void buildDock(FrameLayout host) {
        dock = host;
        dock.setClipChildren(false);
        dock.setClipToPadding(false);

        // 控件尺寸自适应：按屏幕宽高比例计算（手机/电视统一协调、按钮绝不重叠截断）
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int shortSide = Math.min(screenW, screenH);
        final int rowH = Math.max(dp(38), Math.min(dp(50), Math.round(shortSide * 0.056f)));
        final int padX = dp(8);
        final int padY = dp(5);
        final int targetTotalW = Math.max(dp(360), Math.min(Math.round(screenW * 0.78f), dp(540)));
        final int itemW = (targetTotalW - padX * 2) / dockItems.length;
        final int w = itemW * dockItems.length + padX * 2;
        final int barH = rowH + padY * 2;
        final float labelSizePx = Math.min(dp(14), Math.max(dp(11.5f), rowH * 0.33f));

        dockRowH = rowH;
        dockPadX = padX;
        dockPadY = padY;
        dockItemW = itemW;
        dockTotalW = w;

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setClipChildren(false);
        column.setClipToPadding(false);
        dock.addView(column, new FrameLayout.LayoutParams(-2, -2));

        // ---- 上行：时间 + 进度条（与下方按钮行留足间距，彻底不重叠） ----
        progRow = new LinearLayout(this);
        progRow.setOrientation(LinearLayout.HORIZONTAL);
        progRow.setGravity(Gravity.CENTER_VERTICAL);
        progRow.setClipChildren(false);
        progRow.setPadding(dp(4), 0, dp(4), 0);

        curTimeView = new TextView(this);
        curTimeView.setText("00:00");
        curTimeView.setTextSize(12);
        curTimeView.setTextColor(0xFFEDEFF3);
        curTimeView.setShadowLayer(6f, 0, dp(1), 0xCC000000);
        curTimeView.setSingleLine(true);
        progRow.addView(curTimeView, new LinearLayout.LayoutParams(-2, -2));

        bar = new ProgressView(this);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        bLp.leftMargin = dp(10);
        bLp.rightMargin = dp(10);
        progRow.addView(bar, bLp);

        durTimeView = new TextView(this);
        durTimeView.setText("00:00");
        durTimeView.setTextSize(12);
        durTimeView.setTextColor(0xCCEDEFF3);
        durTimeView.setShadowLayer(6f, 0, dp(1), 0xCC000000);
        durTimeView.setSingleLine(true);
        progRow.addView(durTimeView, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(w, -2);
        prLp.bottomMargin = dp(12);
        column.addView(progRow, prLp);

        // ---- 下行：整条玻璃按钮坞 + 滑动镜片（上下各留 4dp 空间让镜片完整探出不被裁切） ----
        final int lensPadV = dp(4);
        FrameLayout inner = new FrameLayout(this);
        dockInner = inner;
        inner.setClipChildren(false);
        inner.setClipToPadding(false);
        column.addView(inner, new FrameLayout.LayoutParams(w, barH + lensPadV * 2));

        dockBg = new GlassCapsule(this).strength(0.42f).frost(0.55f).radius(barH / 2f);
        FrameLayout.LayoutParams bgLp = new FrameLayout.LayoutParams(w, barH);
        bgLp.topMargin = lensPadV;
        inner.addView(dockBg, bgLp);

        int lensH = barH + dp(6);
        dockLens = new GlassCapsule(this).strength(1f).frost(0.9f).radius(lensH / 2f);
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(itemW + dp(6), lensH);
        inner.addView(dockLens, llp);

        dockRow = new LinearLayout(this);
        dockRow.setOrientation(LinearLayout.HORIZONTAL);
        dockRow.setGravity(Gravity.CENTER_VERTICAL);
        dockRow.setPadding(padX, padY, padX, padY);
        dockRow.setClipChildren(false);

        for (int i = 0; i < dockItems.length; i++) {
            final int idx = i;
            GlassControl c = new GlassControl(this);
            c.setLabel(DOCK_LABELS[i]);
            c.setTextSizePx(labelSizePx);
            c.setTextColor(0xFF33383F);
            c.setLitTextColor(0xFF0B0D11);
            c.setRadiusPx(rowH / 2);
            c.setGhostMode(true);
            c.setFlatFocus(true);
            c.setFocusable(false);
            c.setClickable(false);           // 触摸统一由 inner 处理，滑动选键更连贯
            c.setOnClickListener(v -> activate(idx));
            dockRow.addView(c, new LinearLayout.LayoutParams(itemW, rowH));
            dockItems[i] = c;
        }
        FrameLayout.LayoutParams rowLp = new FrameLayout.LayoutParams(w, barH);
        rowLp.topMargin = lensPadV;
        inner.addView(dockRow, rowLp);

        // 手机触摸适配：只挂在按钮行 inner 上，不抢上方进度条的触摸事件
        inner.setClickable(true);
        inner.setOnTouchListener((v, ev) -> {
            int action = ev.getActionMasked();
            float relX = ev.getX() - dockPadX;
            int picked = Math.max(0, Math.min(dockItems.length - 1,
                    (int) (relX / Math.max(1, dockItemW))));
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                focusOnBar = false;
                if (picked != dockIndex) {
                    dockIndex = picked;
                    paintDock();
                    moveLens(true);
                } else {
                    paintDock();
                }
                bumpAutoHide();
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                focusOnBar = false;
                dockIndex = picked;
                paintDock();
                moveLens(false);
                activate(picked);
                v.performClick();
                return true;
            }
            return true;
        });

        dock.setAlpha(0f);
        dock.setFocusable(true);
        dock.setFocusableInTouchMode(false);
        dock.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
    }

    /** 点播顶部轻提示胶囊：倍速 / 双击快进退 / 暂停继续 */
    private void buildVodOsd() {
        vodOsd = new TextView(this);
        vodOsd.setTextSize(13.5f);
        vodOsd.setTextColor(0xFFF5F7FA);
        vodOsd.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
        vodOsd.setPadding(dp(20), dp(9), dp(20), dp(9));
        vodOsd.setBackground(roundedBg(0xC4101318, 20));
        vodOsd.setGravity(Gravity.CENTER);
        vodOsd.setAlpha(0f);
        vodOsd.setVisibility(View.GONE);
        FrameLayout playerRoot = findViewById(R.id.player_root);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = dp(76);
        playerRoot.addView(vodOsd, lp);
    }

    /** 显示点播提示胶囊；durationMs <= 0 表示常驻直到主动调用 hideVodOsd() */
    private void showVodOsd(String text, long durationMs) {
        if (vodOsd == null) return;
        vodOsd.setText(text);
        vodOsd.setVisibility(View.VISIBLE);
        vodOsd.bringToFront();
        vodOsd.animate().cancel();
        vodOsd.animate().alpha(1f).setDuration(140).start();
        ui.removeCallbacks(vodOsdHide);
        if (durationMs > 0) {
            ui.postDelayed(vodOsdHide, durationMs);
        }
    }

    private void hideVodOsd() {
        ui.removeCallbacks(vodOsdHide);
        if (vodOsd == null) return;
        vodOsd.animate().alpha(0f).setDuration(160)
                .withEndAction(() -> { if (vodOsd != null) vodOsd.setVisibility(View.GONE); })
                .start();
    }

    /** 手机/触屏非 TV 设备：左侧居中挂载防误触锁屏图标 */
    private boolean isPhoneTouchDevice() {
        android.app.UiModeManager um = (android.app.UiModeManager) getSystemService(UI_MODE_SERVICE);
        boolean isTv = um != null && um.getCurrentModeType() == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION;
        return !isTv && getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN);
    }

    private void buildLockButton() {
        if (!isPhoneTouchDevice()) return;
        lockBtn = new LockButtonView(this);
        lockBtn.setVisibility(View.GONE);
        lockBtn.setAlpha(0f);
        lockBtn.setOnClickListener(v -> toggleScreenLock());
        FrameLayout playerRoot = findViewById(R.id.player_root);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(44), dp(44),
                Gravity.START | Gravity.CENTER_VERTICAL);
        lp.leftMargin = Ui.safeMarginH(this, 24);
        playerRoot.addView(lockBtn, lp);
    }

    private void showLockBtn(long autoHideMs) {
        if (lockBtn == null) return;
        lockBtn.setLocked(screenLocked);
        lockBtn.setVisibility(View.VISIBLE);
        lockBtn.bringToFront();
        lockBtn.animate().withEndAction(null).cancel();
        lockBtn.animate().alpha(1f).setDuration(160).start();
        ui.removeCallbacks(lockAutoHide);
        if (autoHideMs > 0) {
            ui.postDelayed(lockAutoHide, autoHideMs);
        }
    }

    private void hideLockBtn() {
        ui.removeCallbacks(lockAutoHide);
        if (lockBtn == null) return;
        lockBtn.animate().withEndAction(null).cancel();
        lockBtn.animate().alpha(0f).setDuration(180)
                .withEndAction(() -> { if (lockBtn != null) lockBtn.setVisibility(View.GONE); })
                .start();
    }

    private void toggleScreenLock() {
        screenLocked = !screenLocked;
        if (lockBtn != null) lockBtn.setLocked(screenLocked);
        if (screenLocked) {
            // 锁定瞬间收起控制坞/频道面板，取消一切进行中的倍速或单击任务
            if (pendingSingleTap != null) { ui.removeCallbacks(pendingSingleTap); pendingSingleTap = null; }
            if (longPressRun != null) { ui.removeCallbacks(longPressRun); longPressRun = null; }
            if (speedBoosting) {
                speedBoosting = false;
                if (player != null) player.setPlaybackSpeed(1.0f);
            }
            if (!isLive) hideDock();
            else hidePanelDialog();
            showLockBtn(3000);
            showVodOsd("屏幕已锁定 · 点击左侧锁图标解锁", 1600);
        } else {
            showLockBtn(3000);
            showVodOsd("屏幕已解锁", 1100);
            if (!isLive) showDock(true);
        }
    }

    /** 自绘圆形玻璃锁屏图标（开锁 / 闭锁双态） */
    private final class LockButtonView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF bodyRect = new android.graphics.RectF();
        private final android.graphics.RectF shackleRect = new android.graphics.RectF();
        private boolean locked;

        LockButtonView(android.content.Context c) {
            super(c);
            setClickable(true);
            setFocusable(false);
            rimPaint.setStyle(Paint.Style.STROKE);
            iconPaint.setStrokeCap(Paint.Cap.ROUND);
            iconPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setLocked(boolean l) {
            if (locked == l) return;
            locked = l;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) / 2f - dp(1);

            bgPaint.setColor(locked ? 0xCC16181F : 0x9912151B);
            canvas.drawCircle(cx, cy, r, bgPaint);

            rimPaint.setStrokeWidth(dp(1.2f));
            rimPaint.setColor(locked ? 0xCCE8C480 : 0x66FFFFFF);
            canvas.drawCircle(cx, cy, r, rimPaint);

            int col = locked ? 0xFFE8C480 : 0xFFF2F5FA;
            // 锁身
            float bw = dp(15), bh = dp(12);
            bodyRect.set(cx - bw / 2f, cy - dp(1), cx + bw / 2f, cy - dp(1) + bh);
            iconPaint.setStyle(Paint.Style.FILL);
            iconPaint.setColor(col);
            canvas.drawRoundRect(bodyRect, dp(2.8f), dp(2.8f), iconPaint);

            // 锁芯小孔
            iconPaint.setColor(0xFF14171D);
            canvas.drawCircle(cx, cy + dp(5), dp(1.8f), iconPaint);

            // 锁梁（闭锁闭合 / 开锁右抬）
            iconPaint.setStyle(Paint.Style.STROKE);
            iconPaint.setStrokeWidth(dp(2.1f));
            iconPaint.setColor(col);
            float sr = dp(4.6f);
            if (locked) {
                shackleRect.set(cx - sr, cy - dp(9.5f), cx + sr, cy - dp(0.5f));
                canvas.drawArc(shackleRect, 180f, 180f, false, iconPaint);
                canvas.drawLine(cx - sr, cy - dp(5f), cx - sr, cy - dp(0.5f), iconPaint);
                canvas.drawLine(cx + sr, cy - dp(5f), cx + sr, cy - dp(0.5f), iconPaint);
            } else {
                shackleRect.set(cx - sr + dp(1.5f), cy - dp(11f), cx + sr + dp(1.5f), cy - dp(2f));
                canvas.drawArc(shackleRect, 180f, 180f, false, iconPaint);
                canvas.drawLine(cx - sr + dp(1.5f), cy - dp(6.5f), cx - sr + dp(1.5f), cy - dp(0.5f), iconPaint);
            }
        }
    }

    private void showDock() {
        showDock(true);
    }

    private void showDock(boolean barFocus) {
        if (isLive || dock == null || screenLocked) return;
        dockAnimSeq++;
        focusOnBar = barFocus;
        titleView.setVisibility(View.VISIBLE);
        if (dockInner != null) {
            dockInner.setVisibility(View.VISIBLE);
            dockInner.setAlpha(1f);
        }
        dock.animate().withEndAction(null).cancel();
        dock.setVisibility(View.VISIBLE);
        dock.bringToFront();
        dock.animate().alpha(1f).translationY(0f).setDuration(180).start();
        dock.requestFocus();
        paintDock();
        moveLens(false);
        showLockBtn(6000);
        ui.removeCallbacks(tick);
        tick.run();
        bumpAutoHide();
    }

    /** 拖动进度条时仅显示进度条与时间，不显示下方按钮控制坞（按钮层用 INVISIBLE 占位，进度条不跳动） */
    private void showProgressOnly() {
        if (isLive || dock == null) return;
        dockAnimSeq++;
        focusOnBar = true;
        titleView.setVisibility(View.GONE);
        if (dockInner != null) {
            dockInner.setVisibility(View.INVISIBLE);
        }
        dock.animate().withEndAction(null).cancel();
        dock.setVisibility(View.VISIBLE);
        dock.bringToFront();
        dock.setAlpha(1f);
        dock.setTranslationY(0f);
        if (bar != null) bar.setHighlighted(true);
        ui.removeCallbacks(tick);
        tick.run();
    }

    private void hideDock() {
        ui.removeCallbacks(autoHide);
        ui.removeCallbacks(tick);
        if (!screenLocked) hideLockBtn();
        if (dock == null) return;
        final int seq = ++dockAnimSeq;
        dock.animate().withEndAction(null).cancel();
        dock.animate().alpha(0f).translationY(dp(10)).setDuration(160)
                .withEndAction(() -> {
                    if (seq != dockAnimSeq) return;
                    dock.setVisibility(View.GONE);
                    titleView.setVisibility(View.GONE);
                    if (dockInner != null) dockInner.setVisibility(View.VISIBLE);
                }).start();
        if (view != null) view.requestFocus();
    }

    private void bumpAutoHide() {
        bumpAutoHide(6000);
    }

    private void bumpAutoHide(long delayMs) {
        ui.removeCallbacks(autoHide);
        ui.postDelayed(autoHide, delayMs);
    }

    /** 控制坞显示期间每 500ms 刷新进度条与时间 */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (dock == null || dock.getVisibility() != View.VISIBLE) return;
            updateProgress();
            ui.postDelayed(this, 500);
        }
    };

    private void updateProgress() {
        if (player == null || bar == null) return;
        long dur = player.getDuration();
        if (dur == androidx.media3.common.C.TIME_UNSET || dur < 0) dur = 0;
        long pos = Math.max(0, player.getCurrentPosition());
        bar.setProgress(pos, dur, player.getBufferedPercentage());
        if (!bar.isDragging()) {
            setTimeLabels(pos, dur);
        }
    }

    private void setTimeLabels(long pos, long dur) {
        if (curTimeView != null) curTimeView.setText(fmtTime(pos));
        if (durTimeView != null) durTimeView.setText(fmtTime(dur));
    }

    private static String fmtTime(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, sec)
                : String.format(java.util.Locale.US, "%02d:%02d", m, sec);
    }

    /** 相对快进/快退 */
    private void seekBy(long ms) {
        if (player == null) return;
        long dur = player.getDuration();
        if (dur == androidx.media3.common.C.TIME_UNSET) dur = 0;
        long pos = Math.max(0, player.getCurrentPosition() + ms);
        if (dur > 0) pos = Math.min(pos, Math.max(0, dur - 1000));
        player.seekTo(pos);
        if (bar != null) bar.setProgress(pos, dur, player.getBufferedPercentage());
        setTimeLabels(pos, dur);
    }

    /** 左右键在按钮行内移动 */
    private void moveDock(int d) {
        int n = dockItems.length;
        dockIndex = Math.max(0, Math.min(n - 1, dockIndex + d));
        paintDock();
        moveLens(true);
        bumpAutoHide();
    }

    private void paintDock() {
        for (int i = 0; i < dockItems.length; i++) {
            GlassControl c = dockItems[i];
            if (c == null) continue;
            boolean on = !focusOnBar && i == dockIndex;
            c.setTextColor(on ? 0xFF0B0D11 : 0xFF33383F);
            float s = on ? 1.08f : 1f;
            c.animate().scaleX(s).scaleY(s).setDuration(180).start();
            c.invalidate();
        }
        if (dockLens != null) {
            dockLens.animate().alpha(focusOnBar ? 0.38f : 1f).setDuration(160).start();
        }
        if (bar != null) {
            bar.setHighlighted(focusOnBar);
        }
        if (dockItems[2] != null) {
            dockItems[2].setLabel(player != null && player.isPlaying() ? "暂停" : "播放");
        }
    }

    /** 镜片滑到当前项：使用 buildDock 计算的同一套尺寸，精确居中不重叠 */
    private void moveLens(boolean animate) {
        if (dockLens == null || dockRow == null || dockItemW <= 0) return;
        final int toW = dockItemW + dp(6);
        final float rawX = dockPadX + dockIndex * dockItemW - dp(3);
        final float toX = Math.max(dp(2), Math.min(rawX, dockTotalW - toW - dp(2)));
        if (lensAnim != null) {
            lensAnim.cancel();
            lensAnim = null;
        }
        if (!animate) {
            applyLens(toX, toW);
            return;
        }
        final float fromX = dockLens.getX();
        final int fromW = dockLens.getLayoutParams().width;
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(220);
        a.setInterpolator(new android.view.animation.OvershootInterpolator(0.55f));
        a.addUpdateListener(an -> {
            float k = (float) an.getAnimatedValue();
            applyLens(fromX + (toX - fromX) * k, (int) (fromW + (toW - fromW) * k));
        });
        lensAnim = a;
        a.start();
    }

    private void applyLens(float x, int w) {
        ViewGroup.LayoutParams lp = dockLens.getLayoutParams();
        int lensH = dockRowH + dockPadY * 2 + dp(6);
        lp.width = Math.max(dp(24), w);
        lp.height = lensH;
        dockLens.setLayoutParams(lp);
        dockLens.setX(x);
        dockLens.setY(dp(1));
    }

    private void activate(int i) {
        switch (i) {
            case 0:
                if (nids != null && epIndex > 0) {
                    epIndex--;
                    prepare(nids[epIndex]);
                }
                break;
            case 1:
                seekBy(-10000);
                break;
            case 2:
                if (player != null) {
                    if (player.isPlaying()) player.pause(); else player.play();
                }
                break;
            case 3:
                seekBy(10000);
                break;
            case 4:
                nextEpisode();
                break;
            case 5:
                openCastDialog();
                break;
        }
        paintDock();
        bumpAutoHide();
    }

    /** 打开投屏面板，推送当前点播进度到电视 */
    private void openCastDialog() {
        if (isLive) {
            Toast.makeText(this, "直播暂不支持投屏推送", Toast.LENGTH_SHORT).show();
            return;
        }
        long pos = player != null ? Math.max(0, player.getCurrentPosition()) : 0;
        CastDialog d = new CastDialog(this, vodId,
                nids != null && epIndex < nids.length ? nids[epIndex] : "",
                vodName, vodPic, epName, epIndex, pos);
        d.show();
    }

    /**
     * 进度条：玻璃轨道 + 缓冲段 + 已播段 + 圆形滑钮。
     * 触摸：按下/拖动时实时预览并在松手（及拖动中）定位；TV 聚焦时轨道与滑钮高亮放大。
     */
    private final class ProgressView extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private long pos, dur;
        private int buf;
        private boolean dragging;
        private boolean highlighted;
        private long previewPos;

        ProgressView(android.content.Context c) {
            super(c);
            setFocusable(false);
            setClickable(true);
        }

        boolean isDragging() { return dragging; }

        void setHighlighted(boolean h) {
            if (highlighted == h) return;
            highlighted = h;
            invalidate();
        }

        void setProgress(long p, long d, int b) {
            pos = p;
            dur = d;
            buf = b;
            if (!dragging) invalidate();
        }

        void setGesturePreview(boolean active, long targetPos, long totalDur) {
            dragging = active;
            previewPos = targetPos;
            if (totalDur > 0) dur = totalDur;
            if (!active) pos = targetPos;
            setTimeLabels(targetPos, dur);
            invalidate();
        }

        private float frac() {
            if (dur <= 0) return 0f;
            long cur = dragging ? previewPos : pos;
            return Math.max(0f, Math.min(1f, (float) cur / dur));
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float cy = h / 2f;
            boolean active = dragging || highlighted;
            float r = dp(active ? 3.2f : 2.2f);        // 轨道半高
            float tr = dp(active ? 9.5f : 7.0f);       // 滑钮半径
            float pad = dp(12f);                       // 左右留出滑钮半径空间，避免边缘被切
            float usableW = Math.max(1f, w - pad * 2);
            float f = frac();

            // 底轨
            track.setColor(active ? 0x66FFFFFF : 0x44FFFFFF);
            canvas.drawRoundRect(pad, cy - r, pad + usableW, cy + r, r, r, track);

            // 缓冲段
            if (dur > 0 && buf > 0) {
                float bw = usableW * Math.min(100, buf) / 100f;
                fill.setColor(0x73FFFFFF);
                canvas.drawRoundRect(pad, cy - r, pad + bw, cy + r, r, r, fill);
            }

            // 已播段（聚焦/拖动时用亮暖金白区分）
            float fw = usableW * f;
            fill.setColor(active ? 0xFFE8C480 : 0xF2FFFFFF);
            canvas.drawRoundRect(pad, cy - r, pad + Math.max(fw, r * 2), cy + r, r, r, fill);

            // 滑钮位置
            float cx = pad + fw;
            if (active) {
                glow.setColor(0x55E8C480);
                canvas.drawCircle(cx, cy, tr + dp(4.5f), glow);
            }
            thumb.setColor(0x66000000);
            thumb.setMaskFilter(new android.graphics.BlurMaskFilter(dp(3),
                    android.graphics.BlurMaskFilter.Blur.NORMAL));
            canvas.drawCircle(cx, cy + dp(1.5f), tr, thumb);
            thumb.setMaskFilter(null);
            thumb.setColor(0xFFFFFFFF);
            canvas.drawCircle(cx, cy, tr, thumb);
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            long d = player != null ? player.getDuration() : dur;
            if (d == androidx.media3.common.C.TIME_UNSET || d <= 0) d = dur;
            float pad = dp(12f);
            float usableW = Math.max(1f, getWidth() - pad * 2);
            float f = Math.max(0f, Math.min(1f, (ev.getX() - pad) / usableW));
            long target = d > 0 ? Math.max(0, Math.min((long) (f * d), Math.max(0, d - 1000))) : 0;

            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    focusOnBar = true;
                    dragging = true;
                    dur = d;
                    previewPos = target;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    // 拖动进度条时隐藏下方控制坞（INVISIBLE 占位，保证进度条不向下跳动）
                    showProgressOnly();
                    setTimeLabels(target, d);
                    invalidate();
                    ui.removeCallbacks(autoHide);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    dur = d;
                    previewPos = target;
                    setTimeLabels(target, d);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                    dragging = false;
                    pos = target;
                    if (player != null && d > 0) player.seekTo(target);
                    setTimeLabels(target, d);
                    invalidate();
                    performClick();
                    // 若正在播放则短暂停留后收起进度条；若已暂停则保持简洁进度条或恢复控制坞
                    if (player != null && !player.isPlaying()) {
                        showDock(true);
                    } else {
                        bumpAutoHide(1800);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    invalidate();
                    bumpAutoHide(1800);
                    return true;
            }
            return false;
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (isLive && event.getAction() == KeyEvent.ACTION_DOWN) {
            int kc = event.getKeyCode();
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                Api.debug("live key " + kc + " panelVisible="
                        + (panelDialog != null && panelDialog.isShowing()));
            }
            // 数字键选台：0-9 / 小键盘 0-9，1.5 秒内连按组合多位数
            if (digitOf(kc) >= 0) {
                appendDigit(digitOf(kc));
                return true;
            }
            // 排序模式下按键专用于调整
            if (sortMode && handleSortKey(kc)) return true;
            // 菜单键：面板打开时进入排序模式
            if (kc == KeyEvent.KEYCODE_MENU && channelPanel != null
                    && panelDialog != null && panelDialog.isShowing() && !sortMode) {
                LiveSource.Channel cur = liveChannel;
                if (cur != null) { enterSortMode(cur); return true; }
            }
            boolean panelVisible = panelDialog != null && panelDialog.isShowing();
            if (kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER
                    || kc == KeyEvent.KEYCODE_NUMPAD_ENTER || kc == KeyEvent.KEYCODE_MENU) {
                toggleChannelPanel();
                return true;
            }
            if (kc == KeyEvent.KEYCODE_BACK) {
                // 手机：返回直达退出确认（不受面板收起动画 isShowing 残留影响，连按两次必退）
                // TV：面板开着先收面板，再按退出
                if (isTvDevice() && panelVisible) {
                    hidePanelDialog();
                } else {
                    exitWithConfirm();
                }
                return true;
            }
            if (panelVisible && kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                hidePanelDialog();
                return true;
            }
            // 面板收起时：遥控器上/下键直接换台（与触摸滑动方向一致：上=下一台）
            if (!panelVisible && (kc == KeyEvent.KEYCODE_DPAD_UP
                    || kc == KeyEvent.KEYCODE_DPAD_DOWN)) {
                switchChannelByStep(kc == KeyEvent.KEYCODE_DPAD_UP ? 1 : -1);
                return true;
            }
            // 面板收起时：遥控器左/右键换源（同频道多源循环）
            if (!panelVisible && (kc == KeyEvent.KEYCODE_DPAD_LEFT
                    || kc == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                switchSourceByStep(kc == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                return true;
            }
        }
        // ---- 点播：统一在 dispatchKeyEvent 拦截遥控器按键（含 DOWN/UP 以区分单击与长按） ----
        if (!isLive) {
            int kc = event.getKeyCode();
            boolean handledKey = kc == KeyEvent.KEYCODE_DPAD_LEFT
                    || kc == KeyEvent.KEYCODE_DPAD_RIGHT
                    || kc == KeyEvent.KEYCODE_DPAD_UP
                    || kc == KeyEvent.KEYCODE_DPAD_DOWN
                    || kc == KeyEvent.KEYCODE_DPAD_CENTER
                    || kc == KeyEvent.KEYCODE_ENTER
                    || kc == KeyEvent.KEYCODE_NUMPAD_ENTER
                    || kc == KeyEvent.KEYCODE_MENU
                    || kc == KeyEvent.KEYCODE_BACK
                    || kc == KeyEvent.KEYCODE_MEDIA_REWIND
                    || kc == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                    || kc == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            if (handledKey) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    return handleVodKeyDown(kc, event);
                }
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    return handleVodKeyUp(kc);
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /** 启动 2.0× 倍速播放（遥控器长按左右键 & 触屏长按左右两边共用） */
    private void startDoubleSpeed() {
        if (player == null) return;
        if (!player.isPlaying()) player.play();
        player.setPlaybackSpeed(2.0f);
        if (dock != null && dock.getVisibility() == View.VISIBLE) hideDock();
        showVodOsd("▶▶  2.0× 倍速播放中", 0);
    }

    /** 结束 2.0× 倍速播放，立即恢复 1.0× 原速 */
    private void stopDoubleSpeed() {
        if (player != null) player.setPlaybackSpeed(1.0f);
        hideVodOsd();
    }

    /**
     * 点播遥控器按下逻辑：
     *   - 播放态/进度条态：
     *       · 单击确认键：暂停 / 继续
     *       · 单击左/右键（松手结算）：快退 / 快进 10 秒（仅显示进度条，不弹按钮控制坞）
     *       · 长按左/右键（≥350ms）：2.0× 双倍速播放，松手恢复 1.0×
     *       · 下键：呼出下方 5 按钮控制坞（切换上下集等）
     *   - 按钮行态：左/右键切按钮，确认键执行，上键回进度条，下/返回键收起
     */
    private boolean handleVodKeyDown(int keyCode, KeyEvent event) {
        boolean shown = dock != null && dock.getVisibility() == View.VISIBLE;
        boolean buttonsShown = shown && dockInner != null && dockInner.getVisibility() == View.VISIBLE;
        boolean inButtons = buttonsShown && !focusOnBar;

        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (inButtons) {
                    moveDock(keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                    return true;
                }
                if (event.getRepeatCount() == 0) {
                    keyLongSpeed = false;
                    keySpeedCode = keyCode;
                    if (keySpeedRun != null) ui.removeCallbacks(keySpeedRun);
                    keySpeedRun = () -> {
                        keySpeedRun = null;
                        keyLongSpeed = true;
                        startDoubleSpeed();
                    };
                    ui.postDelayed(keySpeedRun, 350);
                } else if (!keyLongSpeed && event.getEventTime() - event.getDownTime() >= 320) {
                    if (keySpeedRun != null) { ui.removeCallbacks(keySpeedRun); keySpeedRun = null; }
                    keyLongSpeed = true;
                    startDoubleSpeed();
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                showProgressOnly();
                seekBy(keyCode == KeyEvent.KEYCODE_MEDIA_REWIND ? -10000 : 10000);
                bumpAutoHide(2200);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (event.getRepeatCount() > 0) return true;
                if (!inButtons) {
                    showDock(false);
                } else {
                    hideDock();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (event.getRepeatCount() > 0) return true;
                if (!shown) {
                    showDock(true);
                } else if (inButtons) {
                    focusOnBar = true;
                    paintDock();
                    bumpAutoHide();
                } else {
                    hideDock();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (event.getRepeatCount() > 0) return true;
                if (inButtons) {
                    activate(dockIndex);
                } else {
                    togglePlayPauseWithFeedback();
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (event.getRepeatCount() > 0) return true;
                if (buttonsShown) hideDock(); else showDock(false);
                return true;
            case KeyEvent.KEYCODE_BACK:
                // 手机：直达退出确认；TV：dock 开着先收，再按退出
                if (isTvDevice() && shown) {
                    hideDock();
                } else {
                    exitWithConfirm();
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (event.getRepeatCount() == 0) togglePlayPauseWithFeedback();
                return true;
        }
        return false;
    }

    /** 点播遥控器抬起逻辑：长按倍速松手恢复原速；短按左右键执行快退/快进 10 秒 */
    private boolean handleVodKeyUp(int keyCode) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (keySpeedRun != null) {
                ui.removeCallbacks(keySpeedRun);
                keySpeedRun = null;
            }
            if (keyLongSpeed) {
                keyLongSpeed = false;
                keySpeedCode = 0;
                stopDoubleSpeed();
                return true;
            }
            if (keySpeedCode == keyCode) {
                keySpeedCode = 0;
                boolean left = keyCode == KeyEvent.KEYCODE_DPAD_LEFT;
                showProgressOnly();
                seekBy(left ? -10000 : 10000);
                long curPos = player != null ? Math.max(0, player.getCurrentPosition()) : 0;
                showVodOsd(left
                        ? "«  快退 10 秒  ·  " + fmtTime(curPos)
                        : "快进 10 秒  »  ·  " + fmtTime(curPos), 1200);
                bumpAutoHide(2200);
            }
            return true;
        }
        return true;
    }

    /** 切换播放/暂停：暂停时展示控制坞方便操作，继续播放后自动收起 */
    private void togglePlayPauseWithFeedback() {
        if (player == null) return;
        if (player.isPlaying()) {
            player.pause();
            showDock(true);
            showVodOsd("⏸  已暂停", 1000);
        } else {
            player.play();
            showVodOsd("▶  继续播放", 1000);
            if (dock != null && dock.getVisibility() == View.VISIBLE) {
                paintDock();
                bumpAutoHide(2200);
            }
        }
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (isLive) {
            // 兜底：部分 TV 系统（VIDAA）方向键不派发到 dispatchKeyEvent，在 onKeyDown 处理换源
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                boolean visible = panelDialog != null && panelDialog.isShowing();
                if (!visible) {
                    switchSourceByStep(keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    return true;
                }
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                    || keyCode == KeyEvent.KEYCODE_MENU) {
                toggleChannelPanel();
                return true;
            }
            // BACK 统一由 dispatchKeyEvent 处理（手机双击确认 / TV 单次退出），此处只收面板
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                    && panelDialog != null && panelDialog.isShowing()) {
                hidePanelDialog();
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }
        return super.onKeyDown(keyCode, event);
    }

    // ================= 直播：直接播放上次频道 =================
    private void playLastChannel() {
        new AsyncTask<Void, Void, LiveSource.Channel>() {
            @Override protected LiveSource.Channel doInBackground(Void... v) {
                LiveSource.load();
                return LiveSource.lastOrDefault(PlaybackActivity.this);
            }
            @Override protected void onPostExecute(LiveSource.Channel ch) {
                // 退出后不再切台重建 player（退出残留声音的竞态根因之一）
                if (isFinishing() || isDestroyed()) return;
                if (ch == null) {
                    Toast.makeText(PlaybackActivity.this, "直播源加载失败", Toast.LENGTH_LONG).show();
                    return;
                }
                switchChannel(ch, false);
                // 后台探活：剔除超时/无法播放的死链频道（3 天一次）
                if (LiveSource.needHealthCheck()) {
                    Toast.makeText(PlaybackActivity.this,
                            "正在检测频道可用性…", Toast.LENGTH_SHORT).show();
                    LiveSource.startHealthCheck(PlaybackActivity.this, () -> {
                        if (!isFinishing() && panelDialog != null && panelDialog.isShowing()) {
                            renderPanel();
                        }
                        Toast.makeText(PlaybackActivity.this,
                                "频道检测完成，已剔除无信号频道", Toast.LENGTH_SHORT).show();
                    });
                }
            }
        }.execute();
    }

    /** 用户手动按顺序切台：step=+1 下一个，-1 上一个（不跳过失败台，尊重用户选择） */
    private void switchChannelByStep(int step) {
        switchChannelByStep(step, false);
    }

    /** 切台核心：skipFailed=true 时自动跳过会话内已知失败频道 */
    private void switchChannelByStep(int step, boolean skipFailed) {
        java.util.List<LiveSource.Channel> all = LiveSource.load();
        if (all.isEmpty()) {
            showVodOsd("暂无可用频道，请下拉刷新源", 2500);
            return;
        }
        int cur = 0;
        if (liveChannel != null) {
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).url.equals(liveChannel.url)) { cur = i; break; }
            }
        }
        int n = all.size();
        LiveSource.Channel chosen = null;
        // 自动换台最多探测 n 个候选，跳过失败台；全失败则放弃（让用户手动选）
        int tries = skipFailed ? n : 1;
        for (int k = 1; k <= tries; k++) {
            int next = (cur + step * k % n + n) % n;
            LiveSource.Channel cand = all.get(next);
            if (skipFailed && failedChannels.contains(LiveSource.channelKey(cand))) continue;
            chosen = cand;
            break;
        }
        if (chosen == null) {
            fallbackToPlayableChannel();
            return;
        }
        switchChannel(chosen, true);
        if (panelDialog != null && panelDialog.isShowing()) {
            renderPanel();
        }
    }

    /**
     * 全失败兜底：优先回到最近一个未失败且曾起播的频道；都没有则给 OSD 提示。
     */
    private void fallbackToPlayableChannel() {
        java.util.List<LiveSource.Channel> all = LiveSource.load();
        java.util.List<String> keys = new java.util.ArrayList<>();
        int curIdx = -1;
        for (int i = 0; i < all.size(); i++) {
            keys.add(LiveSource.channelKey(all.get(i)));
            if (liveChannel != null && all.get(i).url.equals(liveChannel.url)) curIdx = i;
        }
        int idx = LivePlayLogic.pickFallbackIndex(keys, curIdx, failedChannels, everPlayedChannels);
        if (idx < 0) {
            showVodOsd("暂无可用频道，请下拉刷新源", 2500);
            Api.debug("live fallback: no playable channel");
            return;
        }
        showVodOsd("已回到可播频道 · " + all.get(idx).name, 1800);
        Api.debug("live fallback to " + all.get(idx).name);
        switchChannel(all.get(idx), true);
        if (panelDialog != null && panelDialog.isShowing()) renderPanel();
    }

    /** 标记当前频道为失败（会话级），并回写最后一个失败源，自动换台会跳过它 */
    private void markCurrentFailed() {
        if (liveChannel == null) return;
        failedChannels.add(LiveSource.channelKey(liveChannel));
        String lastUrl = (liveChannel.urls != null && !liveChannel.urls.isEmpty())
                ? liveChannel.urls.get(liveUrlIndex) : liveChannel.url;
        LiveSource.setPlayingUrl(null);   // 解除保护，允许把最后失败源判死
        LiveSource.reportDeadUrl(lastUrl, liveChannel.dynamicUrls);
    }

    /** 按键对应的数字，非数字键返回 -1 */
    private int digitOf(int kc) {
        if (kc >= KeyEvent.KEYCODE_0 && kc <= KeyEvent.KEYCODE_9) return kc - KeyEvent.KEYCODE_0;
        if (kc >= KeyEvent.KEYCODE_NUMPAD_0 && kc <= KeyEvent.KEYCODE_NUMPAD_9) {
            return kc - KeyEvent.KEYCODE_NUMPAD_0;
        }
        return -1;
    }

    /** 追加数字键：1.5 秒内连按组合多位数并选台 */
    private void appendDigit(int d) {
        long now = System.currentTimeMillis();
        if (now - numberTs > 1500) numberBuffer.setLength(0);
        numberTs = now;
        numberBuffer.append(d);
        if (numberBuffer.length() > 3) numberBuffer.delete(0, numberBuffer.length() - 3);
        int n = Integer.parseInt(numberBuffer.toString());
        LiveSource.Channel ch = matchChannelByNumber(n);
        if (ch != null) {
            switchChannel(ch, true);
            showChannelOsd(ch.name, ch.group);
            numberBuffer.setLength(0);
        } else {
            showChannelOsd("#" + numberBuffer, "");
        }
    }

    /** 数字选台：先按频道名中的独立编号精确匹配，再按第 N 个频道匹配 */
    private LiveSource.Channel matchChannelByNumber(int n) {
        java.util.List<LiveSource.Channel> all = LiveSource.load();
        if (all.isEmpty()) return null;
        String target = String.valueOf(n);
        for (LiveSource.Channel c : all) {
            String name = c.name == null ? "" : c.name;
            java.util.regex.Matcher m = P_CHANNEL_DIGITS.matcher(name);
            while (m.find()) {
                if (m.group().equals(target)) return c;
            }
        }
        int idx = n - 1;
        if (idx >= 0 && idx < all.size()) return all.get(idx);
        return null;
    }

    /** 直播源记忆：只用稳定频道 key 记录「用户主动选择」的源，自动切换不写入，避免记住死源 */
    private static final String PREF_LIVE_SRC = "live_source_pick";
    private void savePickedSource(LiveSource.Channel ch, String url) {
        if (ch == null || url == null) return;
        try {
            getSharedPreferences(PREF_LIVE_SRC, MODE_PRIVATE).edit()
                    .putString(LiveSource.channelKey(ch), url).apply();
        } catch (Exception ignored) {}
    }
    private String getPickedSource(LiveSource.Channel ch) {
        if (ch == null) return null;
        try {
            return getSharedPreferences(PREF_LIVE_SRC, MODE_PRIVATE)
                    .getString(LiveSource.channelKey(ch), null);
        } catch (Exception e) { return null; }
    }
    /** 选源：尊重主动记忆源；无记忆时优先 HLS 活源（组播卡顿主因），再退回任意活源 */
    private int rememberedSourceIndex(LiveSource.Channel ch) {
        if (ch == null || ch.urls == null || ch.urls.isEmpty()) return 0;
        String picked = getPickedSource(ch);
        int idx = LivePlayLogic.pickSourceIndex(
                picked, ch.urls, LiveSource::isDead, LivePlayLogic::isHlsSource);
        Api.debug("pick source ch=" + ch.name + " idx=" + idx
                + " hls=" + LivePlayLogic.isHlsSource(ch.urls.get(idx))
                + " remembered=" + (picked != null));
        return idx;
    }

    /** 切台：更新标题、播放、记忆频道 */
    private void switchChannel(LiveSource.Channel ch, boolean remember) {
        LiveMetrics.switchedChannel();
        liveChannel = ch;
        liveUrlIndex = rememberedSourceIndex(ch);   // 用记忆源；该源无画面/报错会自动换源
        vodName = ch.name;
        setBaseTitle(ch.name);
        showChannelOsd(ch.name, ch.group);
        if (remember) LiveSource.saveLast(this, ch);
        String url = ch.urls != null && !ch.urls.isEmpty()
                ? ch.urls.get(liveUrlIndex) : ch.url;
        Api.debug("switch ch=" + ch.name + " urls=" + (ch.urls == null ? 0 : ch.urls.size())
                + " picked=" + liveUrlIndex);
        initPlayer(url, "直播");
        renderPanel();
    }

    /** 同频道换源：当前源播不出时切到该频道的下一个源（频道不变） */
    private boolean switchSourceInChannel(String reason) {
        if (liveChannel == null || liveChannel.urls == null) return false;
        if (liveUrlIndex + 1 >= liveChannel.urls.size()) return false;
        liveUrlIndex++;
        String msg = "线路自动切换 " + liveUrlIndex + "/" + liveChannel.urls.size() + " · " + reason;
        Api.debug(msg);
        showVodOsd(msg, 1800);   // 屏幕可视化，不再静默
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        String next = liveChannel.urls.get(liveUrlIndex);
        String failed = liveChannel.urls.get(liveUrlIndex - 1);
        LiveMetrics.switchedSource();
        LiveMetrics.sourceFailed();
        // 播放失败回写：探测判活只是初筛，真正播不出才是死链真相。
        // 先把 playingUrl 指向新源，再把旧源报死（避免被「正在播放不判死」保护拦截）。
        LiveSource.setPlayingUrl(next);
        LiveSource.reportDeadUrl(failed, liveChannel.dynamicUrls);
        // 自动换源不写入记忆：这个源可能也只是临时可用，记住反而会让下次优先踩死源
        initPlayer(next, "直播");
        return true;
    }

    /** 手动换源（左右滑/TV 左右键）：在当前频道多源间循环，step=+1 下一源 / -1 上一源 */
    private void switchSourceByStep(int step) {
        if (liveChannel == null || liveChannel.urls == null || liveChannel.urls.isEmpty()) {
            showVodOsd("该频道暂无备用源", 1000);
            return;
        }
        int n = liveChannel.urls.size();
        if (n == 1) {
            showVodOsd("该频道暂无备用源", 1000);
            return;
        }
        liveUrlIndex = ((liveUrlIndex + step) % n + n) % n;
        Api.debug("switch source " + liveChannel.name + " idx=" + liveUrlIndex + "/" + n);
        String url = liveChannel.urls.get(liveUrlIndex);
        savePickedSource(liveChannel, url);   // 仅用户主动换源才记忆，用稳定 key
        initPlayer(url, "直播");
        showVodOsd("换源 " + liveChannel.name + " · " + (liveUrlIndex + 1) + "/" + n, 1400);
    }

    // ================= 截图 =================
    /** 截取当前播放画面，播放原生风格快门白闪 + 左下角缩略图飞入动效，并保存到系统相册 */
    private void takeScreenshot() {
        final android.view.View decor = getWindow().getDecorView();
        final int w = decor.getWidth(), h = decor.getHeight();
        if (w <= 0 || h <= 0) return;
        decor.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        final android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            android.view.PixelCopy.request(getWindow(), bmp, code -> {
                if (code == android.view.PixelCopy.SUCCESS) {
                    playScreenshotAnimation(bmp);
                    saveScreenshot(bmp);
                } else {
                    bmp.recycle();
                    showVodOsd("截图失败，请重试", 1500);
                }
            }, ui);
        } else {
            // Android 7.x 无窗口级 PixelCopy：退化为软件绘制整窗
            synchronized (decor) {
                android.graphics.Canvas c = new android.graphics.Canvas(bmp);
                decor.draw(c);
            }
            playScreenshotAnimation(bmp);
            saveScreenshot(bmp);
        }
    }

    /** 系统风格截图动效：全屏快门白闪 + 截屏缩略图缩放落到左下角，2.2 秒后向左滑出 */
    private void playScreenshotAnimation(android.graphics.Bitmap src) {
        final FrameLayout playerRoot = findViewById(R.id.player_root);
        if (playerRoot == null || src == null || src.isRecycled()) return;

        // 1. 全屏快门白闪
        final View flash = new View(this);
        flash.setBackgroundColor(Color.WHITE);
        flash.setAlpha(0.78f);
        playerRoot.addView(flash, new FrameLayout.LayoutParams(-1, -1));
        flash.animate().alpha(0f).setDuration(220)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .withEndAction(() -> playerRoot.removeView(flash))
                .start();

        // 2. 缩略图副本（与原图生命周期解耦，原图可立即后台写盘释放）
        int tw = dp(156);
        int th = Math.max(dp(72), Math.round(tw * (src.getHeight() / (float) Math.max(1, src.getWidth()))));
        final android.graphics.Bitmap thumbBmp = android.graphics.Bitmap.createScaledBitmap(
                src, Math.max(1, tw), Math.max(1, th), true);

        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        android.graphics.drawable.GradientDrawable cardBg = new android.graphics.drawable.GradientDrawable();
        cardBg.setColor(0xE614171E);
        cardBg.setCornerRadius(dp(10));
        cardBg.setStroke(dp(1.2f), 0xCCFFFFFF);
        card.setBackground(cardBg);
        card.setPadding(dp(4), dp(4), dp(4), dp(6));
        card.setElevation(dp(12));

        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageBitmap(thumbBmp);
        iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        final float rad = dp(7);
        iv.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline out) {
                out.setRoundRect(0, 0, v.getWidth(), v.getHeight(), rad);
            }
        });
        iv.setClipToOutline(true);
        card.addView(iv, new LinearLayout.LayoutParams(tw, th));

        TextView cap = new TextView(this);
        cap.setText("已保存至相册");
        cap.setTextSize(10.5f);
        cap.setTextColor(0xFFE8ECF2);
        cap.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(-2, -2);
        capLp.topMargin = dp(4);
        card.addView(cap, capLp);

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        clp.leftMargin = Ui.safeMarginH(this, 28);
        clp.bottomMargin = dp(28);
        playerRoot.addView(card, clp);

        // 从屏幕中心偏大状态快速缩放到左下角落位（系统同款飞入缩略图动效）
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        card.setTranslationX(screenW * 0.34f);
        card.setTranslationY(-screenH * 0.32f);
        card.setScaleX(2.4f);
        card.setScaleY(2.4f);
        card.setAlpha(0.95f);

        final Runnable dismiss = () -> {
            if (card.getParent() == null) return;
            card.animate().translationX(-tw - dp(40)).alpha(0f).setDuration(240)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator())
                    .withEndAction(() -> {
                        playerRoot.removeView(card);
                        if (!thumbBmp.isRecycled()) thumbBmp.recycle();
                    }).start();
        };
        card.setOnClickListener(v -> {
            ui.removeCallbacks(dismiss);
            dismiss.run();
        });

        card.animate()
                .translationX(0f).translationY(0f)
                .scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(320)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(2.2f))
                .withEndAction(() -> ui.postDelayed(dismiss, 2200))
                .start();
    }

    private void saveScreenshot(final android.graphics.Bitmap bmp) {
        new AsyncTask<Void, Void, String>() {
            @Override protected String doInBackground(Void... v) {
                String name = "SourceHub_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",
                        java.util.Locale.US).format(new java.util.Date()) + ".png";
                try {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        android.content.ContentValues cv = new android.content.ContentValues();
                        cv.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name);
                        cv.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png");
                        cv.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Neo video Hub");
                        android.net.Uri uri = getContentResolver().insert(
                                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                        if (uri == null) return null;
                        java.io.OutputStream out = getContentResolver().openOutputStream(uri);
                        if (out == null) return null;
                        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                        out.close();
                        return "相册 / Neo video Hub";
                    }
                    java.io.File dir = new java.io.File(getExternalFilesDir(
                            android.os.Environment.DIRECTORY_PICTURES), "Neo video Hub");
                    if (!dir.exists() && !dir.mkdirs()) return null;
                    java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(dir, name));
                    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                    out.close();
                    return dir.getAbsolutePath();
                } catch (Exception e) {
                    return null;
                }
            }

            @Override protected void onPostExecute(String where) {
                if (where == null) showVodOsd("截图保存失败", 1500);
                bmp.recycle();
            }
        }.execute();
    }

    // ================= 全屏手势层 & 左侧频道面板 =================
    /**
     * 全屏手势层：插入在视频层之上、控制坞之下，确保既能手势操作，又不拦截按钮/进度条触摸。
     * 点播：
     *   - 单击屏幕：暂停 / 继续播放（暂停时展示控制坞）
     *   - 双击左/右半屏：快退 / 快进 10 秒（支持连击累加）
     *   - 长按左/右半屏：2.0× 倍速播放，松手恢复 1.0×
     *   - 左右滑动：拖动播放进度（只显示进度条与时间，不弹出底部按钮控制坞）
     *   - 任意位置三指下滑，或左半屏 + 右半屏两指同时下滑：截图并保存到相册
     * 直播：单击呼出频道面板，上下滑换台（截图手势同样可用）。
     */
    private void buildTouchLayer() {
        FrameLayout playerRoot = findViewById(R.id.player_root);
        View touchLayer = new View(this);
        touchLayer.setBackgroundColor(0x01000000);
        touchLayer.setClickable(true);
        final float[] downY = {0f}, downX = {0f};
        final boolean[] swiped = {false};
        final boolean[] gestureSeek = {false};
        final boolean[] isDoubleTap = {false};
        final boolean[] multiShot = {false};
        final float[] lastTapX = {0f};
        final float[] shotStartX = new float[8], shotStartY = new float[8];
        final long[] lastTapUpTime = {0L};
        final long[] seekOrigin = {0L}, seekDur = {0L}, seekTarget = {0L};
        touchLayer.setOnTouchListener((v, ev) -> {
            int vw = Math.max(1, v.getWidth());
            int pc = ev.getPointerCount();
            int action = ev.getActionMasked();
            // 用 pointerId 记录每根手指的起点（首指走单指分支时也要记，避免多指时位移错乱）
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                int ni = ev.getActionIndex();
                int pid = ev.getPointerId(ni);
                if (pid >= 0 && pid < shotStartX.length) {
                    shotStartX[pid] = ev.getX(ni);
                    shotStartY[pid] = ev.getY(ni);
                }
            }
            // ---- 多指手势：截图（三指下滑 / 左右两侧两指同时下滑），其余多指触摸不触发单击等逻辑 ----
            if (pc >= 2 || multiShot[0]) {
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                    swiped[0] = true;
                    gestureSeek[0] = false;
                    isDoubleTap[0] = false;
                    if (speedBoosting) {
                        speedBoosting = false;
                        stopDoubleSpeed();
                    }
                    if (longPressRun != null) { ui.removeCallbacks(longPressRun); longPressRun = null; }
                    if (pendingSingleTap != null) { ui.removeCallbacks(pendingSingleTap); pendingSingleTap = null; }
                }
                if (action == MotionEvent.ACTION_MOVE && !multiShot[0] && pc >= 2) {
                    boolean qualifies = false;
                    if (pc >= 3) {
                        qualifies = true;   // 任意位置三指下滑
                    } else if (pc == 2) {
                        int id0 = ev.getPointerId(0), id1 = ev.getPointerId(1);
                        if (id0 >= 0 && id0 < shotStartX.length && id1 >= 0 && id1 < shotStartX.length) {
                            qualifies = (shotStartX[id0] < vw / 2f) != (shotStartX[id1] < vw / 2f);
                        }
                    }
                    if (qualifies) {
                        boolean allDown = true;
                        for (int i = 0; i < pc; i++) {
                            int pid = ev.getPointerId(i);
                            if (pid < 0 || pid >= shotStartY.length) { allDown = false; break; }
                            float dy = ev.getY(i) - shotStartY[pid];
                            float dx = ev.getX(i) - shotStartX[pid];
                            if (!(dy > dp(52) && dy > Math.abs(dx) * 0.9f)) { allDown = false; break; }
                        }
                        if (allDown) {
                            multiShot[0] = true;
                            takeScreenshot();
                        }
                    }
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    multiShot[0] = false;
                }
                return true;
            }
            // 锁屏防误触：屏蔽所有画面手势，仅在抬手时短暂显现左侧锁图标供解锁
            if (screenLocked) {
                if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                    showLockBtn(3000);
                    showVodOsd("屏幕已锁定 · 点击左侧锁图标解锁", 1200);
                }
                return true;
            }
            float leftZone = vw * 0.30f;       // 左 30%：双击快退 10 秒 / 长按倍速
            float rightZone = vw * 0.70f;      // 右 30%：双击快进 10 秒 / 长按倍速
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY[0] = ev.getY();
                    downX[0] = ev.getX();
                    swiped[0] = false;
                    gestureSeek[0] = false;
                    isDoubleTap[0] = false;
                    speedBoosting = false;
                    if (longPressRun != null) {
                        ui.removeCallbacks(longPressRun);
                        longPressRun = null;
                    }
                    if (!isLive) {
                        if (player != null) {
                            long d = player.getDuration();
                            seekDur[0] = (d == androidx.media3.common.C.TIME_UNSET || d < 0) ? 0 : d;
                            seekOrigin[0] = Math.max(0, player.getCurrentPosition());
                            seekTarget[0] = seekOrigin[0];
                        }
                        boolean inSideZone = downX[0] <= leftZone || downX[0] >= rightZone;
                        long now = System.currentTimeMillis();
                        // 双击快进/快退只在左右两边区域触发，中间区域不执行
                        if (inSideZone && now - lastTapUpTime[0] <= 280
                                && Math.abs(downX[0] - lastTapX[0]) <= dp(120)) {
                            if (pendingSingleTap != null) {
                                ui.removeCallbacks(pendingSingleTap);
                                pendingSingleTap = null;
                            }
                            isDoubleTap[0] = true;
                        }
                        // 长按左右两边 ≥ 350ms：启动 2.0× 双倍速播放
                        if (downX[0] <= vw * 0.35f || downX[0] >= vw * 0.65f) {
                            longPressRun = () -> {
                                if (swiped[0] || gestureSeek[0] || player == null) return;
                                if (pendingSingleTap != null) {
                                    ui.removeCallbacks(pendingSingleTap);
                                    pendingSingleTap = null;
                                }
                                isDoubleTap[0] = false;
                                speedBoosting = true;
                                startDoubleSpeed();
                            };
                            ui.postDelayed(longPressRun, 350);
                        }
                    }
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dy = ev.getY() - downY[0];
                    float dx = ev.getX() - downX[0];
                    if (Math.hypot(dx, dy) > dp(14) && longPressRun != null) {
                        ui.removeCallbacks(longPressRun);
                        longPressRun = null;
                    }
                    if (speedBoosting) return true;
                    if (isLive) {
                        // 上下滑：切换频道（保留原逻辑）
                        if (!swiped[0] && Math.abs(dy) > dp(70) && Math.abs(dy) > Math.abs(dx) * 1.4f) {
                            swiped[0] = true;
                            if (dy < 0) switchChannelByStep(1);
                            else switchChannelByStep(-1);
                        }
                        // 左右滑：切换播放源（同频道多源循环）
                        if (!swiped[0] && Math.abs(dx) > dp(60) && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                            swiped[0] = true;
                            switchSourceByStep(dx < 0 ? 1 : -1);
                        }
                        return true;
                    }
                    // 点播：横滑屏幕拖动进度（只显示进度条与时间，不弹出按钮控制坞）
                    if (!gestureSeek[0] && seekDur[0] > 0
                            && Math.abs(dx) > dp(18) && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                        gestureSeek[0] = true;
                        swiped[0] = true;
                        isDoubleTap[0] = false;
                        if (pendingSingleTap != null) {
                            ui.removeCallbacks(pendingSingleTap);
                            pendingSingleTap = null;
                        }
                        showProgressOnly();
                        ui.removeCallbacks(autoHide);
                    }
                    if (gestureSeek[0] && seekDur[0] > 0) {
                        long spanMs = Math.min(180_000L, Math.max(60_000L, seekDur[0] / 4));
                        long delta = (long) ((dx / vw) * spanMs);
                        long tgt = Math.max(0, Math.min(seekOrigin[0] + delta, Math.max(0, seekDur[0] - 1000)));
                        seekTarget[0] = tgt;
                        if (bar != null) bar.setGesturePreview(true, tgt, seekDur[0]);
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (longPressRun != null) {
                        ui.removeCallbacks(longPressRun);
                        longPressRun = null;
                    }
                    if (speedBoosting) {
                        speedBoosting = false;
                        stopDoubleSpeed();
                        return true;
                    }
                    if (gestureSeek[0]) {
                        if (ev.getActionMasked() == MotionEvent.ACTION_UP && player != null && seekDur[0] > 0) {
                            player.seekTo(seekTarget[0]);
                        }
                        if (bar != null) bar.setGesturePreview(false, seekTarget[0], seekDur[0]);
                        bumpAutoHide(1500);
                        gestureSeek[0] = false;
                        return true;
                    }
                    if (!swiped[0] && ev.getActionMasked() == MotionEvent.ACTION_UP) {
                        if (isLive) {
                            // 手机：仅单击屏幕左边 35% 唤出频道列表；其他位置不触发
                            // TV 无触摸（由遥控 OK 键唤出），此逻辑只作用于触屏设备
                            if (downX[0] <= vw * 0.35f) {
                                toggleChannelPanel();
                                showLockBtn(5000);
                            }
                            return true;
                        }
                        boolean inSideZone = downX[0] <= leftZone || downX[0] >= rightZone;
                        if (isDoubleTap[0] && inSideZone) {
                            // 双击左侧 30% 快退 10 秒，右侧 30% 快进 10 秒
                            boolean leftSide = downX[0] <= leftZone;
                            seekBy(leftSide ? -10000 : 10000);
                            long curPos = player != null ? Math.max(0, player.getCurrentPosition()) : 0;
                            showVodOsd(leftSide
                                    ? "«  快退 10 秒  ·  " + fmtTime(curPos)
                                    : "快进 10 秒  »  ·  " + fmtTime(curPos), 1200);
                            lastTapUpTime[0] = System.currentTimeMillis();
                            lastTapX[0] = downX[0];
                            return true;
                        }
                        if (!inSideZone) {
                            // 中间区域不参与左右双击：单击零延迟立即切换暂停/继续
                            lastTapUpTime[0] = 0L;
                            togglePlayPauseWithFeedback();
                            return true;
                        }
                        // 左右区域单击：延时 230ms 等待双击窗口；超时无第二下则切换暂停/继续
                        lastTapUpTime[0] = System.currentTimeMillis();
                        lastTapX[0] = downX[0];
                        if (pendingSingleTap != null) ui.removeCallbacks(pendingSingleTap);
                        pendingSingleTap = () -> {
                            pendingSingleTap = null;
                            togglePlayPauseWithFeedback();
                        };
                        ui.postDelayed(pendingSingleTap, 230);
                    }
                    return true;
            }
            return false;
        });
        int insertIndex = Math.min(1, playerRoot.getChildCount());
        playerRoot.addView(touchLayer, insertIndex, new FrameLayout.LayoutParams(-1, -1));
    }

    private void buildChannelPanel() {
        // 全屏透明面板：左侧 320dp 深底列表
        channelPanel = new FrameLayout(this);
        channelPanel.setBackgroundColor(0x00000000);
        channelPanel.setClickable(true);
        channelPanel.setOnClickListener(v -> hidePanelDialog());

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(24), dp(28), dp(24), dp(28));
        inner.setBackgroundColor(0xF2080A0E);
        inner.setClickable(true);   // 吃掉面板内空白点击，避免关闭
        int panelW = Math.min(dp(320),
                (int) (getResources().getDisplayMetrics().widthPixels * 0.30f));
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(panelW, -1, Gravity.START);
        channelPanel.addView(inner, ilp);
        panelWidth = panelW;

        // 面包屑：地方台三级导航时显示「地方台 / 浙江 / 杭州」
        panelCrumb = new TextView(this);
        panelCrumb.setText("频道");
        panelCrumb.setTextSize(14);
        panelCrumb.setTextColor(0xFFEDEFF3);
        panelCrumb.setTypeface(android.graphics.Typeface.create("serif", android.graphics.Typeface.BOLD));
        panelCrumb.setOnClickListener(v -> {
            // 点面包屑返回上一级
            if (panelCity != null) { panelCity = null; }
            else if (panelProvince != null) { panelProvince = null; }
            else { panelGroup = null; }
            renderPanel();
        });
        inner.addView(panelCrumb, new LinearLayout.LayoutParams(-1, -2));

        // 分组横条
        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(this);
        hsv.setVerticalScrollBarEnabled(false);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setFocusable(false);   // 容器不参与焦点；TV 导航由 Dialog 按键监听统一驱动
        panelHsv = hsv;
        // 芯片行有操作 → 重置 8 秒自动收起计时（"无操作"才收起）
        hsv.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
                    || ev.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                schedulePanelAutoHide();
            }
            return false;
        });
        panelChips = new LinearLayout(this);
        panelChips.setOrientation(LinearLayout.HORIZONTAL);
        panelChips.setPadding(0, dp(10), 0, dp(6));
        hsv.addView(panelChips, new android.widget.HorizontalScrollView.LayoutParams(-2, -2));
        inner.addView(hsv, new LinearLayout.LayoutParams(-1, dp(46)));

        // 频道列表
        android.widget.ScrollView sc = new android.widget.ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        sc.setFocusable(false);   // 容器不参与焦点；TV 导航由 Dialog 按键监听统一驱动
        panelSc = sc;
        // 频道列表有操作 → 同样重置自动收起计时
        sc.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
                    || ev.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                schedulePanelAutoHide();
            }
            return false;
        });
        panelList = new LinearLayout(this);
        panelList.setOrientation(LinearLayout.VERTICAL);
        sc.addView(panelList, new android.widget.ScrollView.LayoutParams(-1, -2));
        inner.addView(sc, new LinearLayout.LayoutParams(-1, 0, 1f));
    }

    /** 解码/画质状态 OSD：起播后左上角显示片源动态范围与调优结论，4 秒后淡出 */
    private void buildCodecOsd() {
        if (codecOsd != null) return;
        codecOsd = new TextView(this);
        codecOsd.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dpF(12));
        codecOsd.setTextColor(0xFFD8ECF5);
        codecOsd.setPadding(dp(14), dp(7), dp(14), dp(7));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xB30B1119);
        bg.setCornerRadius(dp(10));
        codecOsd.setBackground(bg);
        codecOsd.setAlpha(0f);
        codecOsd.setVisibility(View.GONE);
        FrameLayout playerRoot = findViewById(R.id.player_root);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2,
                Gravity.TOP | Gravity.START);
        lp.topMargin = dp(76);   // 让开片名后的实时画质胶囊，避免重叠
        lp.leftMargin = Ui.safeMarginH(this, 24);
        playerRoot.addView(codecOsd, lp);
        codecOsd.bringToFront();
    }

    /** 轨道变化时识别 HDR/DV 片源并应用画质调优结论 */
    private void applyCodecDecision(androidx.media3.common.Tracks tracks) {
        if (tracks == null || codecDevice == null) return;
        androidx.media3.common.Format video = null;
        for (androidx.media3.common.Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != androidx.media3.common.C.TRACK_TYPE_VIDEO) continue;
            for (int i = 0; i < g.length; i++) {
                if (g.isTrackSelected(i)) { video = g.getTrackFormat(i); break; }
            }
            if (video != null) break;
        }
        if (video == null) return;
        if (video.height > 0) {
            recordVodEvidence(video.height);   // 轨道声明高度：起播即可拿到的真实码流分辨率
            updateQualityLabel(video.height);
        }
        TvCodec.Decision r = TvCodec.decide(this, video, codecDevice);
        buildCodecOsd();
        codecOsd.setText(r.tip);
        codecOsd.setVisibility(View.VISIBLE);
        codecOsd.animate().cancel();
        codecOsd.setAlpha(0f);
        codecOsd.animate().alpha(1f).setDuration(180).start();
        ui.removeCallbacks(codecOsdHide);
        ui.postDelayed(codecOsdHide, 4000);
    }

    private final Runnable codecOsdHide = () -> {
        if (codecOsd == null) return;
        codecOsd.animate().alpha(0f).setDuration(260)
                .withEndAction(() -> { if (codecOsd != null) codecOsd.setVisibility(View.GONE); })
                .start();
    };

    private void inspectAudioTracks(androidx.media3.common.Tracks tracks) {
        if (tracks == null || !isLive) return;
        java.util.Set<String> mimeList = LivePlayLogic.parseCodecList(
                SystemProps.get(P_SILENT_MIMES), DEF_SILENT_MIMES);
        java.util.Set<String> decoderList = LivePlayLogic.parseCodecList(
                SystemProps.get(P_SILENT_DECODERS), DEF_SILENT_DECODERS);
        StringBuilder sb = new StringBuilder("audio tracks[");
        boolean selectedSilent = false;
        for (androidx.media3.common.Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != androidx.media3.common.C.TRACK_TYPE_AUDIO) continue;
            for (int i = 0; i < g.length; i++) {
                androidx.media3.common.Format f = g.getTrackFormat(i);
                boolean sel = g.isTrackSelected(i);
                String sample = f.sampleMimeType == null ? "" : f.sampleMimeType;
                sb.append("{mime=").append(f.codecs == null ? "?" : f.codecs)
                        .append(" sample=").append(sample)
                        .append(" ch=").append(f.channelCount)
                        .append(" sel=").append(sel).append("}");
                // FFmpeg 软解已接管的 MP2/L1 能正常出声，不当作无声源换源
                boolean softDecoded = sel && TvCodec.isSoftDecodedByFfmpeg(sample);
                if (sel && !softDecoded
                        && LivePlayLogic.isSilentAudio(sample, decoderOf(sample), mimeList, decoderList)) {
                    selectedSilent = true;
                }
            }
        }
        sb.append("] ch=").append(vodName).append(" url=").append(currentUrl)
                .append(" silent=").append(selectedSilent);
        Api.debug(sb.toString());
        if (selectedSilent) onSilentAudioSourceDetected();
    }

    /** 查本机支持该 MIME 的解码器名，带会话级缓存；无解码器返回空串 */
    private String decoderOf(String mime) {
        if (mime == null || mime.isEmpty()) return "";
        if (silentDecoderCache.containsKey(mime)) return silentDecoderCache.get(mime);
        String name = "";
        try {
            android.media.MediaCodecList list =
                    new android.media.MediaCodecList(android.media.MediaCodecList.ALL_CODECS);
            for (android.media.MediaCodecInfo info : list.getCodecInfos()) {
                if (info.isEncoder()) continue;
                for (String type : info.getSupportedTypes()) {
                    if (type.equalsIgnoreCase(mime)) { name = info.getName(); break; }
                }
                if (!name.isEmpty()) break;
            }
        } catch (SecurityException | IllegalStateException ignored) {
            name = "";
        }
        silentDecoderCache.put(mime, name);
        return name;
    }

    /** 取当前频道对应的「无声跳过源」集合；按频道 key 隔离，切台后不继承旧台的跳过记录 */
    private java.util.Set<String> silentSkippedSetOfCurrent() {
        String key = liveChannel == null ? "" : LiveSource.channelKey(liveChannel);
        java.util.Set<String> set = silentSkippedUrls.get(key);
        if (set == null) {
            set = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
            silentSkippedUrls.put(key, set);
        }
        return set;
    }

    /** 检测到无声编码源：本次会话跳过它，自动换到下一个源（避免死循环/误杀正在播放源） */
    private void onSilentAudioSourceDetected() {
        String url = currentUrl;
        if (url == null) return;
        if (!silentSkippedSetOfCurrent().add(url)) return;   // 本频道已跳过的源，不再处理
        Api.debug("silent audio source skipped: " + url + " ch=" + vodName);
        showVodOsd("该线路无声音，自动换线…", 1500);
        final int token = playToken;
        ui.postDelayed(() -> {
            if (isFinishing() || isDestroyed() || !isLive) return;
            if (!LivePlayLogic.isTokenValid(token, playToken)) return;
            switchSourceSkippingSilent();
        }, 400);
    }

    /** 换源：循环到下一个「本频道未因无声跳过」的源；全跳过则放弃 */
    private void switchSourceSkippingSilent() {
        if (liveChannel == null || liveChannel.urls == null || liveChannel.urls.isEmpty()) return;
        java.util.Set<String> skipped = silentSkippedSetOfCurrent();
        int n = liveChannel.urls.size();
        for (int step = 1; step <= n; step++) {
            int next = (liveUrlIndex + step) % n;
            String url = liveChannel.urls.get(next);
            if (skipped.contains(url)) continue;
            liveUrlIndex = next;
            LiveSource.setPlayingUrl(url);
            Api.debug("silent-skip switch to " + url);
            initPlayer(url, "直播");
            return;
        }
    }

    /** 切台 OSD：屏幕下方居中显示频道名，3 秒后淡出 */
    private void buildChannelOsd() {
        channelOsd = new TextView(this);
        // 字号按屏幕短边自适应（手机/电视都能看清）
        int shortSide = Math.min(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels);
        channelOsd.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, shortSide * 0.042f);
        channelOsd.setTextColor(0xFFEDEFF3);
        channelOsd.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
        channelOsd.setPadding(dp(26), dp(12), dp(26), dp(12));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xB3080A0E);
        bg.setCornerRadius(dp(12));
        channelOsd.setBackground(bg);
        channelOsd.setGravity(Gravity.CENTER);
        channelOsd.setAlpha(0f);
        channelOsd.setVisibility(View.GONE);
        FrameLayout playerRoot = findViewById(R.id.player_root);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(72);
        playerRoot.addView(channelOsd, lp);
        channelOsd.bringToFront();
    }

    /** 显示切台 OSD（频道名 + 分组），3 秒后淡出 */
    private void showChannelOsd(String name, String group) {
        if (channelOsd == null) return;
        String text = name == null ? "" : name;
        channelOsd.setText(text);
        channelOsd.setVisibility(View.VISIBLE);
        channelOsd.bringToFront();
        channelOsd.animate().cancel();
        channelOsd.setAlpha(0f);
        channelOsd.animate().alpha(1f).setDuration(180).start();
        ui.removeCallbacks(osdHide);
        ui.postDelayed(osdHide, 3000);
    }

    private final Runnable osdHide = () -> {
        if (channelOsd == null) return;
        channelOsd.animate().alpha(0f).setDuration(260)
                .withEndAction(() -> { if (channelOsd != null) channelOsd.setVisibility(View.GONE); })
                .start();
    };

    /** Dialog 承载频道面板：独立 Window 层，永远浮在 SurfaceView 视频之上 */
    private void toggleChannelPanel() {
        if (channelPanel == null) return;
        if (panelDialog != null && panelDialog.isShowing()) {
            hidePanelDialog();
            return;
        }
        renderPanel();
        showPanelDialog();
    }

    private void showPanelDialog() {
        if (panelDialog == null) {
            panelDialog = new android.app.Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
            panelDialog.setContentView(channelPanel);
            panelDialog.setCanceledOnTouchOutside(false);
            panelDialog.setCancelable(false);
            Ui.fitDialog(panelDialog);
            // TV 面板导航主驱动：方向键在自管状态间移动（确定性，不依赖 Android 焦点搜索）
            // LEFT：列表回芯片 / RIGHT：芯片右移 / DOWN：芯片下进列表·列表下移 / UP：列表上移·回芯片
            panelDialog.setOnKeyListener((dlg, kc, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                schedulePanelAutoHide();   // 任何按键都是操作：重置 10 秒收起计时
                Api.debug("panel key " + kc + " rows=" + tvRowsMode);
                if (sortMode) return handleSortKey(kc);
                if (kc == KeyEvent.KEYCODE_BACK) { hidePanelDialog(); return true; }
                if (kc == KeyEvent.KEYCODE_MENU) {
                    LiveSource.Channel cur = liveChannel;
                    if (cur != null) enterSortMode(cur);
                    return true;
                }
                switch (kc) {
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                        if (tvRowsMode) { tvRowsMode = false; paintTvRows(); paintTvChips(); }
                        else moveTvChip(-1);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        if (!tvRowsMode) moveTvChip(1);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                        if (!tvRowsMode) { tvRowsMode = true; tvRowFocus = 0; paintTvChips(); paintTvRows(); }
                        else moveTvRow(1);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_UP:
                        if (tvRowsMode) {
                            if (tvRowFocus > 0) moveTvRow(-1);
                            else { tvRowsMode = false; paintTvRows(); paintTvChips(); }
                        }
                        return true;
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_NUMPAD_ENTER:
                        if (tvRowsMode) {
                            if (tvRowFocus >= 0 && tvRowFocus < tvRows.size()) {
                                tvRows.get(tvRowFocus).v.performClick();
                                if (!sortMode) hidePanelDialog();
                            }
                        } else if (tvChipFocus >= 0 && tvChipFocus < tvChipViews.size()) {
                            tvChipViews.get(tvChipFocus).performClick();
                        }
                        return true;
                }
                return false;
            });
            panelDialog.setOnDismissListener(d -> {
                if (isLive) view.requestFocus();
                // 关闭时面板复位，避免下次打开残留位移
                View inner = channelPanel.getChildCount() > 0 ? channelPanel.getChildAt(0) : null;
                if (inner != null) inner.setTranslationX(0f);
                channelPanel.setBackgroundColor(0x00000000);
            });
        }
        if (!panelDialog.isShowing()) panelDialog.show();
        channelPanel.setVisibility(View.VISIBLE);
        schedulePanelAutoHide();
        // 苹果式入场：面板从左侧滑入（decelerate + 微回弹），遮罩同步淡入
        final View inner = channelPanel.getChildCount() > 0 ? channelPanel.getChildAt(0) : null;
        if (inner != null) {
            inner.setTranslationX(-panelWidth * 0.55f);
            inner.setAlpha(0.6f);
            inner.animate().translationX(0f).alpha(1f)
                    .setDuration(320)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(2.2f))
                    .start();
        }
        channelPanel.setBackgroundColor(0x00000000);
        android.animation.ValueAnimator dim = android.animation.ValueAnimator.ofInt(0, 0x66);
        dim.setDuration(280);
        dim.addUpdateListener(a -> {
            int v = (int) a.getAnimatedValue();
            channelPanel.setBackgroundColor((v << 24));
        });
        dim.start();
        // TV 导航由 Dialog 按键监听驱动（见 setOnKeyListener），无需 requestFocus
    }

    /** 面板 10 秒无操作自动收起（任何操作都会重置计时；BACK/OK 随时手动收起） */
    private void schedulePanelAutoHide() {
        ui.removeCallbacks(panelAutoHide);
        ui.postDelayed(panelAutoHide, 10000);
    }

    private final Runnable panelAutoHide = () -> {
        if (panelDialog != null && panelDialog.isShowing() && !sortMode) hidePanelDialog();
    };

    /** 关闭面板：反向动画后 dismiss */
    private void hidePanelDialog() {
        ui.removeCallbacks(panelAutoHide);
        Api.debug("hidePanel showing=" + (panelDialog != null && panelDialog.isShowing()));
        if (panelDialog == null || !panelDialog.isShowing()) return;
        final View inner = channelPanel.getChildCount() > 0 ? channelPanel.getChildAt(0) : null;
        if (inner != null) {
            inner.animate().translationX(-panelWidth * 0.55f).alpha(0.35f)
                    .setDuration(220)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator(1.8f))
                    .withEndAction(() -> { panelDialog.dismiss(); })
                    .start();
        } else {
            panelDialog.dismiss();
        }
    }

    /** 渲染分组 chips + 当前分组频道列表 */
    /** 渲染面板：常规分组 → 地方台三级导航（省 → 市 → 频道） */
    private void renderPanel() {
        if (panelChips == null || panelList == null) return;
        if (!LiveSource.isReady()) {
            // 频道数据还没加载完：不发起主线程网络，提示稍候
            panelList.removeAllViews();
            panelList.addView(buildHintRow("频道加载中，请稍候…"));
            return;
        }
        java.util.List<String> groups = LiveSource.groups();
        java.util.List<LiveSource.Channel> all = LiveSource.load();
        if (panelGroup == null || !groups.contains(panelGroup)) {
            panelGroup = liveChannel != null && groups.contains(liveChannel.group)
                    ? liveChannel.group : (groups.isEmpty() ? null : groups.get(0));
        }

        Api.debug("renderPanel group=" + panelGroup + " prov=" + panelProvince + " city=" + panelCity);
        // 面包屑文案
        String crumb = "频道";
        if (LiveSource.CN_HD_GROUP.equals(panelGroup)) {
            crumb = "央视高清 · 4K/高清版";
        } else if (LiveSource.SAT_HD_GROUP.equals(panelGroup)) {
            crumb = "卫视高清 · 4K/高清版";
        } else if (LiveSource.ZJ_GROUP.equals(panelGroup)) {
            crumb = panelCity == null ? "浙江 / 选择频道分类"
                    : ("浙江卫视".equals(panelCity) ? "浙江 / 浙江卫视" : "浙江 / " + panelCity);
        } else if (LiveSource.LOCAL_GROUP.equals(panelGroup)) {
            if (panelCity != null) crumb = "地方台 / " + panelProvince + " / " + panelCity;
            else if (panelProvince != null) crumb = "地方台 / " + panelProvince;
            else crumb = "地方台 / 选择省份";
        }
        if (panelCrumb != null) panelCrumb.setText(crumb);

        // 分组 chips（一眼可切）
        panelChips.removeAllViews();
        tvChipViews.clear();
        tvChipTexts.clear();
        tvRows.clear();
        tvRowsMode = false;
        for (int i = 0; i < groups.size(); i++) {
            final String g = groups.get(i);
            final int gi = i;
            boolean on = g.equals(panelGroup);
            // 用原生容器 + TextView 做 chip：点击稳定，且不会拦截 HorizontalScrollView 横滑
            LinearLayout chip = new LinearLayout(this);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER);
            chip.setClickable(true);
            chip.setFocusable(false);   // TV 焦点由确定性导航驱动
            chip.setBackground(roundedBg(on ? 0xFFE2B65A : 0xFF1A1D23, 10));
            chip.setPadding(dp(10), dp(4), dp(10), dp(4));
            TextView chipText = new TextView(this);
            chipText.setText(g);
            chipText.setTextSize(10);
            chipText.setTextColor(on ? 0xFF101014 : 0xFFC9CDD4);
            chip.addView(chipText);
            chip.setOnClickListener(v -> {
                tvChipFocus = gi;
                panelGroup = g;
                panelProvince = null;
                panelCity = null;
                schedulePanelAutoHide();   // 切分组也是操作：重置收起计时
                renderPanel();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(24));
            if (i > 0) lp.leftMargin = dp(6);
            panelChips.addView(chip, lp);
            tvChipViews.add(chip);
            tvChipTexts.add(chipText);
        }
        if (tvChipFocus >= tvChipViews.size()) tvChipFocus = 0;
        paintTvChips();   // TV 确定性导航：统一重绘芯片焦点/选中态
        // 行重绘延后到所有分支行都加入完成后执行
        panelList.post(this::paintTvRows);

        panelList.removeAllViews();
        if (LiveSource.LOCAL_GROUP.equals(panelGroup)) {
            renderLocalNav();
        } else {
            if (LiveSource.CN_HD_GROUP.equals(panelGroup) || LiveSource.SAT_HD_GROUP.equals(panelGroup)) {
                boolean cctv = LiveSource.CN_HD_GROUP.equals(panelGroup);
                java.util.List<LiveSource.Channel> hd = LiveSource.hdChannels(cctv);
                sortByGroup(hd, panelGroup);
                for (LiveSource.Channel ch : hd) panelList.addView(buildChannelRow(ch));
                return;
            }
            if (LiveSource.ZJ_GROUP.equals(panelGroup)) {
                dumpZhejiang();
                renderZhejiangNav();
                return;
            }
            if (sortMode && sortList != null) {
                for (LiveSource.Channel ch : sortList) panelList.addView(buildChannelRow(ch));
            } else {
                java.util.List<LiveSource.Channel> rows = new java.util.ArrayList<>();
                for (LiveSource.Channel ch : all) {
                    if (LiveSource.isLocalGroup(ch.group)) continue;
                    if (panelGroup != null && !panelGroup.equals(ch.group)) continue;
                    rows.add(ch);
                }
                sortByGroup(rows, panelGroup);
                Api.debug("panel rows " + panelGroup + " n=" + rows.size()
                        + ("卫视频道".equals(panelGroup) ? " head=" + headNames(rows, 6) : ""));
                if ("卫视频道".equals(panelGroup) || LiveSource.ZJ_GROUP.equals(panelGroup)) dumpZhejiang();
                for (LiveSource.Channel ch : rows) panelList.addView(buildChannelRow(ch));
            }
        }
    }

    /** 浙江专项导航：浙江卫视（省级台聚合） + 各地级市 */
    private void renderZhejiangNav() {
        // 一级：浙江卫视大项 + 各市
        if (panelCity == null) {
            java.util.List<LiveSource.Channel> sat = LiveSource.zjSatelliteChannels();
            panelList.addView(buildNavRow("浙江卫视", sat.size() + " 个频道", v -> {
                panelCity = "浙江卫视";
                renderPanel();
            }));
            for (String city : LiveSource.localCities("浙江")) {
                final String cy = city;
                int count = LiveSource.localChannels("浙江", cy).size();
                panelList.addView(buildNavRow(cy, count + " 个频道", v -> {
                    panelCity = cy;
                    renderPanel();
                }));
            }
            return;
        }
        // 二级：浙江卫视 → 省级频道；其他 → 该市频道
        if ("浙江卫视".equals(panelCity)) {
            java.util.List<LiveSource.Channel> sat = LiveSource.zjSatelliteChannels();
            if (sat.isEmpty()) {
                panelList.addView(buildHintRow("暂无浙江省级频道"));
                return;
            }
            for (LiveSource.Channel ch : sat) panelList.addView(buildChannelRow(ch));
            return;
        }
        java.util.List<LiveSource.Channel> list = LiveSource.localChannels("浙江", panelCity);
        if (list.isEmpty()) {
            panelList.addView(buildHintRow("该市暂无频道"));
            return;
        }
        for (LiveSource.Channel ch : list) panelList.addView(buildChannelRow(ch));
    }

    /** 按分组决定排序：央视按 CCTV 序号、卫视浙江第一、其余按画质 */
    private void sortByGroup(java.util.List<LiveSource.Channel> rows, String group) {
        boolean cctv = "央视频道".equals(group) || LiveSource.CN_HD_GROUP.equals(group);
        boolean sat = "卫视频道".equals(group) || LiveSource.SAT_HD_GROUP.equals(group);
        if (cctv) {
            java.util.Collections.sort(rows, (a, b) -> {
                int c = Float.compare(LiveSource.cctvRank(a.name), LiveSource.cctvRank(b.name));
                if (c != 0) return c;
                return Integer.compare(LiveSource.qualityRank(b.name), LiveSource.qualityRank(a.name));
            });
        } else if (sat) {
            java.util.Collections.sort(rows, (a, b) -> {
                int s1 = satOrder(a.name), s2 = satOrder(b.name);
                if (s1 != s2) return Integer.compare(s1, s2);
                return String.valueOf(a.name).compareTo(String.valueOf(b.name));
            });
        } else {
            java.util.Collections.sort(rows, (a, b) ->
                    Integer.compare(LiveSource.qualityRank(b.name), LiveSource.qualityRank(a.name)));
        }
    }

    /** 卫视排序权重：浙江卫视 0（第一），其他浙江 1，其余 50 */
    private int satOrder(String name) {
        if (name == null) return 99;
        if (name.startsWith("浙江卫视")) return 0;
        if (name.contains("浙江")) return 1;
        return 50;
    }

    /** 诊断用：取列表前 N 个频道名 */
    private static String headNames(java.util.List<LiveSource.Channel> rows, int n) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < rows.size() && i < n; i++) {
            if (i > 0) sb.append(", ");
            sb.append(rows.get(i).name);
        }
        return sb.append("]").toString();
    }

    /** 诊断用：转储缓存中所有名字含浙江的频道（分组+源数） */
    private static void dumpZhejiang() {
        StringBuilder sb = new StringBuilder("zj chans: ");
        for (LiveSource.Channel c : LiveSource.load()) {
            if (c.name != null && (c.name.contains("浙江") || c.name.contains("杭州")
                    || c.name.contains("富阳") || c.name.contains("华数") || c.name.contains("求索"))) {
                sb.append("[").append(c.group).append("|").append(c.name)
                        .append("|").append(c.province).append("/").append(c.city)
                        .append("|urls=").append(c.urls == null ? 0 : c.urls.size())
                        .append("] ");
            }
        }
        Api.debug(sb.toString());
    }

    /** 地方台三级导航：省份列表 → 地级市列表 → 频道列表 */
    private void renderLocalNav() {
        if (panelProvince == null) {
            // 一级：省份
            for (String prov : LiveSource.localProvinces()) {
                final String p = prov;
                int count = LiveSource.localChannels(p, null).size();
                panelList.addView(buildNavRow(p, count + " 个市", v -> {
                    panelProvince = p;
                    panelCity = null;
                    renderPanel();
                }));
            }
            return;
        }
        if (panelCity == null) {
            // 二级：地级市
            java.util.List<String> cities = LiveSource.localCities(panelProvince);
            if (cities.isEmpty()) {
                panelList.addView(buildHintRow("该省暂无频道"));
                return;
            }
            for (String city : cities) {
                final String cy = city;
                int count = LiveSource.localChannels(panelProvince, cy).size();
                panelList.addView(buildNavRow(cy, count + " 个频道", v -> {
                    panelCity = cy;
                    renderPanel();
                }));
            }
            return;
        }
        // 三级：区县频道
        java.util.List<LiveSource.Channel> list =
                LiveSource.localChannels(panelProvince, panelCity);
        if (list.isEmpty()) {
            panelList.addView(buildHintRow("该市暂无频道"));
            return;
        }
        for (LiveSource.Channel ch : list) panelList.addView(buildChannelRow(ch));
    }

    /** 导航行（省份 / 城市条目）：用 GlassControl 保证点击与焦点行为可靠 */
    private View buildNavRow(String title, String sub, View.OnClickListener onClick) {
        GlassControl row = new GlassControl(this);
        row.setLabel(title + "    " + sub + "  ›");
        row.setTextSizePx(dpF(10.5));
        row.setTextColor(0xFFEDEFF3);
        row.setLitTextColor(0xFF0B0D11);
        row.setBaseColor(0xFF15181E);
        row.setActiveColor(0xFFE2B65A);
        row.setRadiusPx(dp(8));
        row.setPadH(dp(12));
        row.setFocusable(false);   // TV 焦点由确定性导航驱动
        row.setOnClickListener(onClick);
        registerTvRow(row, null, row, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(34));
        lp.bottomMargin = dp(5);
        row.setLayoutParams(lp);
        return row;
    }

    // ================= TV 确定性导航：重绘与移动 =================

    /** 注册面板行（频道行/导航行通用），供方向键高亮重绘 */
    private void registerTvRow(View v, TextView label, GlassControl glass, boolean cur) {
        TvRow r = new TvRow();
        r.v = v;
        r.label = label;
        r.glass = glass;
        r.cur = cur;
        tvRows.add(r);
    }

    /** 芯片统一重绘：焦点（TV）+ 选中（当前分组）双态 */
    private void paintTvChips() {
        for (int i = 0; i < tvChipViews.size(); i++) {
            boolean on = panelGroup != null
                    && panelGroup.equals(tvChipTexts.get(i).getText().toString());
            boolean f = !tvRowsMode && i == tvChipFocus;
            tvChipViews.get(i).setBackground(roundedBg(f || on ? 0xFFE2B65A : 0xFF1A1D23, 10));
            tvChipTexts.get(i).setTextColor(f || on ? 0xFF101014 : 0xFFC9CDD4);
        }
        if (!tvRowsMode && tvChipFocus >= 0 && tvChipFocus < tvChipViews.size()) {
            View v = tvChipViews.get(tvChipFocus);
            if (panelHsv != null) panelHsv.post(() ->
                    panelHsv.smoothScrollTo(Math.max(0, v.getLeft() - dp(20)), 0));
        }
    }

    /** 行统一重绘：焦点高亮 + 当前台标记，并滚动到可视区 */
    private void paintTvRows() {
        for (int i = 0; i < tvRows.size(); i++) {
            TvRow r = tvRows.get(i);
            boolean f = tvRowsMode && i == tvRowFocus;
            if (r.glass != null) {
                r.glass.setBaseColor(f ? 0xFF3A3018 : (r.cur ? 0xFF2A2418 : 0xFF15181E));
                r.glass.setTextColor(f || r.cur ? 0xFFE2B65A : 0xFFEDEFF3);
                r.glass.invalidate();
            } else if (r.label != null) {
                r.v.setBackground(roundedBg(f ? 0xFF3A3018
                        : (r.cur ? 0xFF2A2418 : 0xFF15181E), 7));
                r.label.setTextColor(f || r.cur ? 0xFFE2B65A : 0xFFEDEFF3);
            }
            if (f && panelSc != null) {
                View v = r.v;
                panelSc.post(() -> panelSc.smoothScrollTo(0, Math.max(0, v.getTop() - dp(30))));
            }
        }
    }

    private void moveTvChip(int d) {
        int n = tvChipViews.size();
        if (n == 0) return;
        tvChipFocus = Math.max(0, Math.min(n - 1, tvChipFocus + d));
        paintTvChips();
        schedulePanelAutoHide();
    }

    private void moveTvRow(int d) {
        int n = tvRows.size();
        if (n == 0) return;
        tvRowFocus = Math.max(0, Math.min(n - 1, tvRowFocus + d));
        paintTvRows();
        schedulePanelAutoHide();
    }

    private View buildHintRow(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(10);
        t.setTextColor(0xFF6E747E);
        t.setPadding(dp(12), dp(10), dp(12), dp(10));
        return t;
    }

    /** 频道行：点击换台；长按（手机）/ 菜单键（电视）进入排序模式 */
    private View buildChannelRow(final LiveSource.Channel ch) {
        final int rowIdx = sortMode && sortList != null ? sortList.indexOf(ch) : -1;
        boolean selected = sortMode && rowIdx == sortIndex;
        boolean cur = !sortMode && liveChannel != null && ch.url.equals(liveChannel.url);

        // 原生容器 + TextView：GlassControl 自绘行会吞触摸（手机点击换台失效）
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setClickable(true);
        item.setFocusable(false);   // TV 焦点由确定性导航驱动
        item.setBackground(roundedBg(selected ? 0xFF3A3018 : (cur ? 0xFF2A2418 : 0xFF15181E), 7));
        item.setPadding(dp(10), 0, dp(10), 0);
        TextView label = new TextView(this);
        int srcN = ch.urls == null ? 0 : ch.urls.size();
        // E2：源质量可视化——统计排除死链后的可用源数，颜色反映健康度
        int availN = 0;
        if (ch.urls != null) {
            for (String u : ch.urls) if (!LiveSource.isDead(u)) availN++;
        }
        String quality = "";
        int qColor = 0xFF8FA0B8;
        if (srcN > 0 && availN == 0) { quality = " · 死链"; qColor = 0xFFE05A5A; }
        else if (availN < srcN) { quality = " · " + availN + "/" + srcN + "源"; qColor = 0xFFE0A94A; }
        else if (srcN > 1) { quality = " · " + srcN + "源"; qColor = 0xFF5BC08A; }
        label.setText((sortMode && selected ? "≡ " : "") + ch.name + quality);
        label.setTextSize(10.5f);
        label.setTextColor(selected || cur ? 0xFFE2B65A : qColor);
        item.addView(label);
        registerTvRow(item, label, null, cur);

        if (!sortMode) {
            item.setOnClickListener(v -> {
                schedulePanelAutoHide();
                switchChannel(ch, true);
                hidePanelDialog();
            });
            // 长按 600ms 进入排序模式（手机/触屏）
            item.setOnLongClickListener(v -> {
                enterSortMode(ch);
                return true;
            });
        } else {
            item.setOnClickListener(v -> {
                sortIndex = rowIdx;
                renderPanel();
            });
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(30));
        lp.bottomMargin = dp(4);
        item.setLayoutParams(lp);
        return item;
    }

    // ================= 频道排序 =================
    /** 进入排序模式（手机长按 / 电视菜单键） */
    private void enterSortMode(LiveSource.Channel from) {
        java.util.List<LiveSource.Channel> all = LiveSource.load();
        sortList = new java.util.ArrayList<>();
        for (LiveSource.Channel c : all) {
            if (panelGroup != null && LiveSource.isLocalGroup(c.group)) continue;
            if (panelGroup != null && !panelGroup.equals(c.group)) continue;
            sortList.add(c);
        }
        if (sortList.isEmpty()) return;
        sortIndex = Math.max(0, sortList.indexOf(from));
        sortMode = true;
        renderPanel();
        Toast.makeText(this, "排序：左右键移动，确认键保存，返回键取消", Toast.LENGTH_LONG).show();
    }

    /** 排序模式按键：左右移动 / 确认保存 / 返回取消 */
    private boolean handleSortKey(int keyCode) {
        if (!sortMode) return false;
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && sortIndex > 0) {
            java.util.Collections.swap(sortList, sortIndex, sortIndex - 1);
            sortIndex--;
            renderPanel();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && sortIndex < sortList.size() - 1) {
            java.util.Collections.swap(sortList, sortIndex, sortIndex + 1);
            sortIndex++;
            renderPanel();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP && sortIndex > 0) {
            sortIndex--;
            renderPanel();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && sortIndex < sortList.size() - 1) {
            sortIndex++;
            renderPanel();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            // 保存：把当前顺序写回全局频道表。
            // load() 现返回不可变快照，不能在原列表上 remove/addAll；
            // 这里在临时列表里重排，仅把排好的 url 顺序交给 saveOrder 持久化。
            java.util.List<LiveSource.Channel> ordered = new java.util.ArrayList<>();
            ordered.addAll(sortList);
            for (LiveSource.Channel c : LiveSource.load()) {
                if (!ordered.contains(c)) ordered.add(c);
            }
            LiveSource.saveOrder(ordered);
            sortMode = false;
            sortList = null;
            renderPanel();
            Toast.makeText(this, "频道顺序已保存", Toast.LENGTH_SHORT).show();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            sortMode = false;
            sortList = null;
            renderPanel();
            Toast.makeText(this, "已取消排序", Toast.LENGTH_SHORT).show();
            return true;
        }
        return false;
    }

    /** 拉取 m3u8 主清单解析 RESOLUTION=宽x高，返回最高档垂直分辨率；
     *  媒体清单（无主档信息）或网络失败返回 0。
     *  兼容属性换行与大小写写法：按文本流扫描 RESOLUTION，遇到首个非注释行（分片地址）即停，
     *  最多读 64KB，保证不拖慢起播。 */
    private static int probeM3u8Height(String url) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(2500);
            c.setReadTimeout(3000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12; TV)");
            java.io.InputStream in = c.getInputStream();
            java.util.regex.Pattern resP = java.util.regex.Pattern.compile(
                    "RESOLUTION=(\\d{2,5})x(\\d{2,5})", java.util.regex.Pattern.CASE_INSENSITIVE);
            byte[] buf = new byte[8192];
            StringBuilder sb = new StringBuilder(65536);
            boolean manifestOnly = true;
            int total = 0, n;
            while (manifestOnly && total < 65536 && (n = in.read(buf)) > 0) {
                total += n;
                sb.append(new String(buf, 0, n, "UTF-8"));
                // 一旦进入分片列表就不再有主档分辨率，停住省流量
                int body = sb.indexOf("\n#EXTINF");
                if (body < 0) body = sb.indexOf("\n#EXT-X-TARGETDURATION");
                if (body >= 0) { sb.setLength(body); manifestOnly = false; }
            }
            in.close();
            int best = 0;
            java.util.regex.Matcher m = resP.matcher(sb);
            while (m.find()) {
                int h = Integer.parseInt(m.group(2));
                if (h > best) best = h;
            }
            return best;
        } catch (Exception e) {
            return 0;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void prepare(final String nid) {
        currentNid = nid;
        // 场景切换检测：换源/切台瞬间降低增强，1.2s 后恢复，防切台噪声放大糊块
        if (qualityCtrl != null) qualityCtrl.onSourceSwitch();
        new AsyncTask<Void, Void, Api.Source>() {
            @Override protected Api.Source doInBackground(Void... v) {
                // 采集站直链：nid 本身就是 m3u8 URL，无需签名 API
                if (nid != null && nid.startsWith("http")) {
                    Api.Source direct = new Api.Source();
                    direct.url = nid;
                    // 真实画质优先：拉 m3u8 主清单解析 RESOLUTION，杜绝"文字标 4K 实际 1080"的噱头源
                    int real = probeM3u8Height(nid);
                    if (real > 0) {
                        // 清单证据落库（不会覆盖已有的解码实测），下次进片库即可如实标注
                        QualityVerdict.recordManifest(PlaybackActivity.this, nid, null, real);
                    }
                    // 清单无分辨率信息时不再用标题/地址字样推断 2160——那正是"4K片库骗人"的源头。
                    // 宁可起播前不预显示画质（首帧 onVideoSizeChanged 会立刻给出真值），也不虚标 4K。
                    direct.resolution = real;
                    direct.name = real >= 2100 ? "4K" : real >= 1400 ? "2K" : "在线播放";
                    Api.debug("cms probe height=" + real + " " + nid);
                    return direct;
                }
                try { return Api.bestUrl(vodId, nid); }
                catch (Exception e) {
                    Log.e(TAG, "best url failed", e);
                    return null;
                }
            }
            @Override protected void onPostExecute(Api.Source src) {
                // 退出后 AsyncTask 回调不再重建 player（否则 onStop 已 release 又被拉起→后台出声）
                if (isFinishing() || isDestroyed()) return;
                if (src == null) {
                    Toast.makeText(PlaybackActivity.this, "播放源获取失败", Toast.LENGTH_LONG).show();
                    return;
                }
                Log.i(TAG, "using quality: " + src.name + " " + src.resolution + "p");
                initPlayer(src.url, src.name);
                if (src.resolution > 0) updateQualityLabel(src.resolution);
            }
        }.execute();
    }

    /** 播放器单例复用：换台/换集只换 MediaSource，免重建，秒开秒响应 */
    private long lastPlayTs;        // 发起播放的时间戳（秒开实测）
    private String currentUrl;      // 当前播放地址
    private void initPlayer(String url, String quality) {
        playToken++;   // 每次起播递增，旧延迟回调携带的旧代次随即失效
        lastPlayTs = System.currentTimeMillis();
        currentUrl = url;
        if (isLive) LiveSource.setPlayingUrl(url);   // 探活保护：绝不判死正在观看的源
        seekApplied = false;
        if (isLive) {
            armFirstFrameWatchdog();
            resetStallSamplerForNewPlayback();  // 新源从头计时，避免把加载期误判为卡顿
            armStallSampler();
        }
        // 换源期间保留上一次画质标签，等新画面尺寸回报后再更新，避免标签闪烁消失
        DefaultHttpDataSource.Factory ds = new DefaultHttpDataSource.Factory()
                .setUserAgent("Mozilla/5.0 (Linux; Android 12; TV)")
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(4000)
                .setReadTimeoutMs(8000);
        if (url.contains("hoolo.tv")) {
            // 葫芦网流必须带 Referer，否则 403
            ds.setDefaultRequestProperties(java.util.Collections
                    .singletonMap("Referer", "https://www.hoolo.tv/"));
        }
        MediaItem item = new MediaItem.Builder().setUri(url).build();
        // 按 URL 特征选源：m3u8 走 HLS（chunkless 预热免首段下载）；其余（udpxy 组播 TS/直链 mp4）走 Progressive
        MediaSource src;
        String low = url.toLowerCase();
        if (low.contains(".m3u8") || low.contains("/hls/") || low.contains("/hlslive/")) {
            src = new HlsMediaSource.Factory(ds)
                    .setAllowChunklessPreparation(true)   // 秒开关键：跳过首段下载直接准备
                    .createMediaSource(item);
        } else {
            src = new ProgressiveMediaSource.Factory(ds, new DefaultExtractorsFactory())
                    .createMediaSource(item);
        }
        // E1：抖动频道用稳定档缓冲（需重建 player，因为 LoadControl 创建后不可变）
        boolean wantStable = isLive && liveChannel != null
                && jitterChannels.contains(LiveSource.channelKey(liveChannel));
        if (player != null && isLive && wantStable != playerStableBuffer) {
            Api.debug("E1 rebuild player buffer: " + (wantStable ? "FAST->STABLE" : "STABLE->FAST")
                    + " ch=" + vodName);
            try { player.stop(); player.release(); } catch (Exception ignore) {}
            player = null;
            if (qualityCtrl != null) { qualityCtrl.release(); qualityCtrl = null; }
            if (view != null) view.setPlayer(null);
        }
        if (player == null) {
            playerStableBuffer = wantStable;
            int[] buf = wantStable ? BUFFER_STABLE : BUFFER_FAST;
            // 低初始缓冲：500ms 即起播（默认 2500ms），直播/点播都显著提速
            DefaultLoadControl lc = new DefaultLoadControl.Builder()
                    .setPrioritizeTimeOverSizeThresholds(true)
                    // (minBuffer, maxBuffer, 起播缓冲, 重缓冲后起播缓冲)
                    .setBufferDurationsMs(buf[0], buf[1], buf[2], buf[3])
                    .build();
            // 音频焦点治本：显式声明媒体用途并让 ExoPlayer 自动申请/释放 AudioFocus。
            // 之前没设置=不申请焦点，直播/电影两个 player 生命周期重叠时系统不协调 → 混音。
            AudioAttributes audioAttrs = new AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build();
            player = new ExoPlayer.Builder(this)
                    .setLoadControl(lc)
                    .setRenderersFactory(TvCodec.renderersFactory(this))
                    .setAudioAttributes(audioAttrs, true)   // true=handleAudioFocus，抢占/让出焦点
                    .build();
            view.setPlayer(player);
            // 画质增强：按设备档位/场景挂载基础降噪管线（直播轻量、点播可强）
            qualityCtrl = new QualityController(getApplicationContext(), player, isLive);
            qualityCtrl.apply();
            // 埋点 L4：渲染通路在管线初始化时写一次（用 anyActive，含直通设备判断，与实际管线一致）
            boolean hasEffects = QualitySettings.anyActive(
                    getApplicationContext(), isLive, 0);
            EnhanceMetrics.setRenderPath(hasEffects ? "effects_gl" : "surface_direct");
            player.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    if (isLive) trackFakeAliveOscillation(state);   // 假活震荡：短窗口反复 ready→buffering
                    if (state == Player.STATE_READY) {
                        long cost = System.currentTimeMillis() - lastPlayTs;
                        Api.debug("playback ready in " + cost + "ms url=" + currentUrl);
                    }
                    if (state == Player.STATE_ENDED) nextEpisode();
                    // 续播：必须等 STATE_READY（此时 duration 才有效）
                    if (state == Player.STATE_READY && !isLive && !seekApplied) {
                        seekApplied = true;
                        long target = castSeekMs;
                        String tip = "已定位到手机观看位置";
                        if (target <= 0 && !fromCast) {
                            com.sourcehub.tv.HistoryStorage.Entry h =
                                    HistoryStorage.get(PlaybackActivity.this, vodId);
                            if (h != null) {
                                target = h.positionMs;
                                tip = "已定位到上次观看位置";
                            }
                        }
                        if (target > 5000 && player != null) {
                            long dur = player.getDuration();
                            long pos = dur > 0 ? Math.min(target, Math.max(0, dur - 10000)) : target;
                            if (pos > 3000) {
                                player.seekTo(pos);
                                Toast.makeText(PlaybackActivity.this, tip, Toast.LENGTH_SHORT).show();
                            }
                        }
                    }
                }
                @Override public void onPlayerError(androidx.media3.common.PlaybackException e) {
                    Log.e(TAG, "playback error", e);
                    String ec = e.getErrorCodeName() == null ? "unknown" : e.getErrorCodeName();
                    Api.debug("vod error kind=" + ec + " isLive=" + isLive
                            + " retry=" + vodRetry + " src=" + currentUrl);
                    if (isLive) {
                        String kind = e.getErrorCodeName() == null ? "unknown" : e.getErrorCodeName();
                        Api.debug("live error kind=" + kind + " ch=" + vodName);
                        recoverLivePlayback("源错误 " + kind);
                        return;
                    }
                    // 【GPU特效运行时自适应】帧处理失败=特效管线与本GPU不兼容(BT.2020 PQ等)，
                    // 这是根因层面的信号：永久标记该设备不支持特效并重建 player 走直通，
                    // 而不是只在源层面绕。新旗舰(Adreno830)实测不触发此分支，正常开特效。
                    if (ec.contains("VIDEO_FRAME_PROCESSING")
                            && !QualitySettings.gpuEffectUnsupported(PlaybackActivity.this)) {
                        QualitySettings.markGpuEffectUnsupported(PlaybackActivity.this);
                        gpuFailUrl = currentUrl; gpuFailCount = 1;   // 同源再失败一次即熔断，不黑屏打转
                        Api.debug("GPU effects unsupported detected -> switch to direct render permanently");
                        Toast.makeText(PlaybackActivity.this, "已适配本机GPU：关闭画质增强以保证流畅", Toast.LENGTH_SHORT).show();
                        // 重建 player（LoadControl/renderers 需重新应用直通），重播当前源
                        replayWithDirectRender();
                        return;
                    }
                    // 【本机渲染不兼容熔断】同一码流反复帧处理失败（如老 Adreno 不支持
                    // BT.2020 PQ 输出），继续重试只会黑屏打转——放弃该源，转普通源或下一集。
                    if (ec.contains("VIDEO_FRAME_PROCESSING")) {
                        if (currentUrl != null && currentUrl.equals(gpuFailUrl)) gpuFailCount++;
                        else { gpuFailUrl = currentUrl; gpuFailCount = 1; }
                        if (gpuFailCount >= 2) {
                            Api.debug("device cannot render this stream (frame fail x"
                                    + gpuFailCount + ") -> give up this source");
                            gpuFailCount = 0;
                            vodRetry = 0;
                            if (fallbackNid != null && !fallbackUsed) {
                                fallbackUsed = true;
                                Api.debug("smart fallback to normal source: " + fallbackNid);
                                ui.postDelayed(() -> {
                                    if (!isFinishing() && !isDestroyed()) prepare(fallbackNid);
                                }, 400);
                                return;
                            }
                            Toast.makeText(PlaybackActivity.this,
                                    "本机GPU无法渲染该HDR片源，已跳过", Toast.LENGTH_SHORT).show();
                            nextEpisode();
                            return;
                        }
                    }
                    // 智能档：4K源本机不兼容(帧处理/解码失败)时，回退普通源一次。
                    boolean incompatible = ec.contains("VIDEO_FRAME_PROCESSING")
                            || ec.contains("DECODING") || ec.contains("FORMAT");
                    if (!isLive && incompatible && fallbackNid != null && !fallbackUsed) {
                        fallbackUsed = true;
                        vodRetry = 0;
                        Api.debug("smart fallback to normal source: " + fallbackNid);
                        Toast.makeText(PlaybackActivity.this, "4K源不兼容，已切换到普通高清源", Toast.LENGTH_SHORT).show();
                        ui.postDelayed(() -> {
                            if (!isFinishing() && !isDestroyed()) prepare(fallbackNid);
                        }, 500);
                        return;
                    }
                    // 点播：先原地重试当前集（源抖动自愈），避免单集片源一抖就 finish 退回详情。
                    // 连续失败 3 次才换下一集；真正播完(STATE_ENDED)仍走 nextEpisode 不变。
                    if (nids != null && epIndex < nids.length && vodRetry < 2) {
                        vodRetry++;
                        Api.debug("vod source retry " + vodRetry + "/2 ep=" + epIndex
                                + " url=" + nids[epIndex]);
                        ui.postDelayed(() -> {
                            if (!isFinishing() && !isDestroyed()) prepare(nids[epIndex]);
                        }, 600);
                        return;
                    }
                    vodRetry = 0;
                    nextEpisode();
                }
                @Override public void onIsPlayingChanged(boolean playing) {
                    if (playing) {
                        failStreak = 0;
                        vodRetry = 0;   // 正常出画即清零重试计数
                        if (liveChannel != null) {
                            String key = LiveSource.channelKey(liveChannel);
                            failedChannels.remove(key);
                            everPlayedChannels.add(key);
                        }
                    }
                    paintDock();
                }
                @Override public void onVideoSizeChanged(androidx.media3.common.VideoSize size) {
                    // 实测回填：真实解码高度是唯一权威，按「片名+码流地址」双键存下来，
                    // 供片库/详情如实标注，揭穿"标称4K实则1080p"
                    recordVodEvidence(size.height);
                    // HLS 自适应/换源导致的分辨率变化，在这里第一时间反映到片名后的画质标签
                    updateQualityLabel(size.height);
                    // 片源真实高度回报：降噪强度按分辨率自适应（1080P+ 降档防发雾）
                    if (qualityCtrl != null) qualityCtrl.setSourceHeight(size.height);
                }
                @Override public void onTracksChanged(androidx.media3.common.Tracks tracks) {
                    applyCodecDecision(tracks);
                    inspectAudioTracks(tracks);
                }
            });
            player.addAnalyticsListener(new AnalyticsListener() {
                @Override public void onRenderedFirstFrame(AnalyticsListener.EventTime eventTime,
                                                            Object surface, long renderTimeMs) {
                    onLiveFirstFrameRendered();
                }
            });
            // 每 5 秒记录一次进度（E1：只启动一次，重建 player 时不重复起循环）
            if (!saverStarted) {
                saverStarted = true;
                android.os.Handler save = new android.os.Handler(android.os.Looper.getMainLooper());
                Runnable saver = new Runnable() {
                    @Override public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        if (!isLive && player != null && player.isPlaying()) {
                            HistoryStorage.save(PlaybackActivity.this, vodId, vodName, vodPic,
                                    epName, player.getCurrentPosition(), player.getDuration());
                        }
                        save.postDelayed(this, 5000);
                    }
                };
                save.postDelayed(saver, 5000);
            }
        } else {
            player.stop();
        }
        // 换源/换台治本：setMediaSource 前无条件 stop 一次，清空旧源缓冲与 AudioTrack，
        // 杜绝「两个频道声音」的瞬态重叠（seek/续播场景 stop 也是幂等无害的）。
        if (player != null) {
            try { player.stop(); } catch (Exception ignore) {}
        }
        player.setMediaSource(src);
        player.prepare();
        player.play();
    }

    /** 启动本次起播的首帧看门狗 */
    private void armFirstFrameWatchdog() {
        isWaitingFirstFrame = true;
        firstFrameStartTs = System.currentTimeMillis();
        scheduleFirstFrameWatchdog(LIVE_FIRST_FRAME_TIMEOUT_MS);
    }

    /** 调度首帧看门狗 */
    private void scheduleFirstFrameWatchdog(long delayMs) {
        ui.removeCallbacks(firstFrameWatchdog);
        ui.postDelayed(firstFrameWatchdog, delayMs);
    }

    /** 真实首帧渲染：取消看门狗并按真实耗时记埋点 */
    private void onLiveFirstFrameRendered() {
        if (!isLive || !isWaitingFirstFrame) return;
        isWaitingFirstFrame = false;
        ui.removeCallbacks(firstFrameWatchdog);
        long cost = System.currentTimeMillis() - firstFrameStartTs;
        Api.debug("live first frame rendered in " + cost + "ms url=" + currentUrl);
        LiveMetrics.firstFrame(cost);
        LiveMetrics.rendered();
        LiveMetrics.played();
        LiveMetrics.dump("liveRendered");
    }

    /** 直播自救：同频道换源，源耗尽则标记失败并换台；返回是否已安排自救 */
    private boolean recoverLivePlayback(String reason) {
        long now = System.currentTimeMillis();
        if (now - lastSourceSwitchTs < 3000) {
            Api.debug("live recover throttled reason=" + reason);
            LiveMetrics.throttled();
            return false;
        }
        lastSourceSwitchTs = now;
        Api.debug("live recover reason=" + reason + " ch=" + vodName + " url=" + currentUrl);
        if (switchSourceInChannel(reason)) return true;
        markCurrentFailed();
        failStreak++;
        Api.debug("live channel exhausted, streak=" + failStreak + " ch=" + vodName);
        if (failStreak <= 6) {
            Toast.makeText(this, "该频道无信号，自动切换下一台", Toast.LENGTH_SHORT).show();
            final int token = playToken;
            ui.postDelayed(() -> {
                if (!LivePlayLogic.isTokenValid(token, playToken)) return;
                switchChannelByStep(1, true);
            }, 300);
        } else {
            failStreak = 0;
            fallbackToPlayableChannel();
        }
        return true;
    }

    /** GPU特效不兼容后：释放旧player(连带特效管线)，重建走直通并重播当前源。 */
    private void replayWithDirectRender() {
        String replayUrl = currentUrl;
        // 释放旧的 qualityCtrl 与 player，确保特效管线被彻底卸载
        try { if (qualityCtrl != null) { qualityCtrl.release(); qualityCtrl = null; } } catch (Exception ignore) {}
        try { if (player != null) { player.stop(); player.release(); player = null; } } catch (Exception ignore) {}
        if (view != null) view.setPlayer(null);
        vodRetry = 0;
        final String url = replayUrl;
        ui.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            // 直播用 initPlayer(url)；点播走 prepare(nid) 本地建选集
            if (isLive) {
                initPlayer(url, "直播");
            } else if (url != null) {
                prepare(url);
            } else {
                nextEpisode();
            }
        }, 400);
    }

    private void nextEpisode() {
        if (nids == null || epIndex + 1 >= nids.length) { finish(); return; }
        epIndex++;
        prepare(nids[epIndex]);
    }

    @Override protected void onStart() {
        super.onStart();
        ui.removeCallbacks(kidsTick);
        if (KidsMode.isOn(this)) ui.postDelayed(kidsTick, 30000);
        if (!castReceiverRegistered) {
            android.content.IntentFilter f = new android.content.IntentFilter(CastActions.ACTION_CAST_CMD);
            androidx.core.content.ContextCompat.registerReceiver(this, castCmdReceiver, f,
                    androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
            castReceiverRegistered = true;
        }
    }

    /** 处理手机端下发的遥控命令 */
    private void handleCastCmd(String action, long value) {
        if (player == null || action == null) return;
        switch (action) {
            case "play":
                player.play();
                break;
            case "pause":
                player.pause();
                break;
            case "seek":
                player.seekTo(Math.max(0, player.getCurrentPosition() + value));
                break;
            case "next":
                nextEpisode();
                break;
            case "prev":
                if (nids != null && epIndex > 0) { epIndex--; prepare(nids[epIndex]); }
                break;
            case "volume":
                float v = Math.max(0f, Math.min(1f, value / 100f));
                player.setVolume(v);
                break;
            default:
                break;
        }
        Toast.makeText(this, "手机遥控：" + action, Toast.LENGTH_SHORT).show();
        bumpAutoHide();
    }

    @Override protected void onStop() {
        super.onStop();
        if (castReceiverRegistered) {
            unregisterReceiver(castCmdReceiver);
            castReceiverRegistered = false;
        }
        ui.removeCallbacks(kidsTick);
        ui.removeCallbacks(autoHide);
        ui.removeCallbacks(tick);
        ui.removeCallbacks(vodOsdHide);
        ui.removeCallbacks(lockAutoHide);
        ui.removeCallbacks(qualityRecheckRun);
        ui.removeCallbacks(qualityTitleHide);
        if (networkCb != null) {
            try {
                ConnectivityManager cm =
                        (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
                if (cm != null) cm.unregisterNetworkCallback(networkCb);
            } catch (Exception ignored) {}
            networkCb = null;
        }
        if (pendingSingleTap != null) { ui.removeCallbacks(pendingSingleTap); pendingSingleTap = null; }
        if (longPressRun != null) { ui.removeCallbacks(longPressRun); longPressRun = null; }
        if (keySpeedRun != null) { ui.removeCallbacks(keySpeedRun); keySpeedRun = null; }
        if (stallSamplerArmed) { ui.removeCallbacks(stallSampler); stallSamplerArmed = false; }
        ui.removeCallbacks(mConfirmOffline);
        ui.removeCallbacks(mReplayNetwork);
        speedBoosting = false;
        keyLongSpeed = false;
        // 退出即作废所有携带旧代次的延迟回调（300ms换台/stall恢复等），
        // 否则 onStop release 后迟到回调会 initPlayer 重建 player → 后台残留声音。
        playToken++;
        // 画质增强管线的 GLSL Effect 绑定在旧 player 上，随 player 一起释放。
        if (qualityCtrl != null) { qualityCtrl.release(); qualityCtrl = null; }
        // 退出即停：先存进度再彻底释放播放器，避免后台继续播放/占用音频焦点
        if (player != null) {
            player.setPlaybackSpeed(1.0f);
            if (!isLive) {
                HistoryStorage.save(this, vodId, vodName, vodPic, epName,
                        player.getCurrentPosition(), player.getDuration());
            }
            player.stop();
            player.release();
            player = null;
        }
        if (view != null) view.setPlayer(null);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacks(firstFrameWatchdog);
        ui.removeCallbacks(stallSampler); stallSamplerArmed = false;
        ui.removeCallbacks(mConfirmOffline);
        ui.removeCallbacks(mReplayNetwork);
        EnhanceMetrics.dump(isLive ? "live" : "vod");
        if (qualityCtrl != null) { qualityCtrl.release(); qualityCtrl = null; }
        if (player != null) { player.release(); player = null; }
        if (view != null) view.setPlayer(null);
    }
}
