package com.egsc.scheduler;

import android.Manifest;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.compose.ui.platform.ComposeView;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MainActivity extends ComponentActivity {

    private static final int REQ_NOTIF = 102;
    private static final int REQ_PICKER = 103;
    private static final int REQ_PICKER_GAME = 104;
    private static final int REQ_PICKER_REFRESH = 105;
    private static final int REQ_PICKER_DS_WHITE = 106;
    private static final int REQ_PICKER_DS_PUSH = 107;
    private static final int KIND_ACTIVE = 0;
    private static final int KIND_IDLE = 1;
    private static final int KIND_GAME = 2;
    private static final int KIND_FACTORY = 3;

    /** 关于：QQ 群邀请链接与作者酷安主页 */
    private static final String QQ_GROUP_URL = "https://qun.qq.com/universal-share/share?ac=1&authKey=M20vsVKm99lFKikNMz%2BQ7Zo8fB9HDainPj9f3G8YvwJoAU9uCVoYDPWx7ZXu8JB6&busi_data=eyJncm91cENvZGUiOiI3MjY3MjI4MzMiLCJ0b2tlbiI6IjVwL1pweEFpMDNuR0c0eTlIQmsyNEY4c3dPL2dvUjdENG94ODhveFZUeGliNGcvOEJsT0dPeFc4VTN2R1ZZS3QiLCJ1aW4iOiIyNTE2MzE0OTg5In0%3D&data=bj-yAuSKIzjcmJTc07xVD6Almhu1Xs22Kqs8c1-JX-Ypn5Er17_kiXFW3hIHTL-VmmV_qqMLSAzLkeQp6NjJ1w&svctype=4&tempid=h5_group_info";
    private static final String COOLAPK_URL = "https://www.coolapk.com/u/28440666";

    private static final int SEL_NONE = 0;
    private static final int SEL_GAME = 1;
    private static final int SEL_OTHER = 2;

    private FrameLayout container;
    private ComposeView nav;
    private View pageHome, pageApps, pageMisc, pageRefresh, pagePower, pagePerms, pageDeepSleep;
    private int tab = 0;
    /** 杂项页内部子页面：0 杂项首页 / 1 刷新率管理 / 2 耗电统计 / 3 权限 / 4 深度睡眠 */
    private static final int MISC_HOME = 0;
    private static final int MISC_REFRESH = 1;
    private static final int MISC_POWER = 2;
    private static final int MISC_PERMS = 3;
    private static final int MISC_DEEPSLEEP = 4;
    private int miscView = MISC_HOME;

    private Module.Info info = new Module.Info();
    private boolean rootOk = false;
    private String suPath = "";
    private boolean loadingModule = false;
    private boolean infoLoaded = false;
    private boolean pendingAuto = false;
    private long lastRootRetry = 0;
    private View rootGate;
    private TextView gateStatus, gateRetry;
    private boolean rootChecked = false;

    private final Handler ui = new Handler(Looper.getMainLooper());

    // 液态玻璃底栏：页面内容截图（Backdrop 库的 CanvasBackdrop 数据源）
    private View navRoot;
    private final Bitmap[] navBackdropBuffers = new Bitmap[2];
    private int navBackdropIndex = 0;
    private boolean navCapturePending = false;
    private boolean navCapturingBackdrop = false;
    private final Runnable navCaptureRunnable = new Runnable() {
        @Override
        public void run() {
            navCapturePending = false;
            captureNavBackdrop();
        }
    };

    // Home
    private TextView homePill, homeVariantBadge, homeModeName, homeModeDesc,
            homeBaseValue, homePermTip, homePermBtn;
    private LinearLayout segWalt, segCons, segCommon, segColoros;
    private TextView segWaltTitle, segWaltSub, segConsTitle, segConsSub;
    private TextView segCommonTitle, segCommonSub, segColorosTitle, segColorosSub;
    private View homePermCard;

    // Apps
    private EditText searchApps;
    private ListView appsList;
    private AppsAdapter adapter;
    private final List<Row> rows = new ArrayList<>();
    private final List<Apps.Entry> appList = new ArrayList<>();
    private final List<Apps.Entry> gameList = new ArrayList<>();
    private final Map<String, Apps.Entry> appIndex = new HashMap<>();
    private Map<String, String> rulesCache = new HashMap<>();
    private View[] globalChips;
    private LinearLayout segTakeoverApp, segTakeoverThird;
    private TextView segTakeoverAppTitle, segTakeoverAppSub, segTakeoverThirdTitle, segTakeoverThirdSub;
    private TextView homeTakeoverDesc, appsTakeoverTip;
    private LinearLayout appsSelBar;
    private TextView appsSelCount, appsSelAll, appsSelRemove, appsSelCancel;
    private int selMode = SEL_NONE;
    private final Set<String> selectedPkgs = new LinkedHashSet<>();

    // 杂项（模块信息 / 接管服务 / 关于 / 赞助）
    private TextView setModuleVal, setSocVal, setVariantVal, setBaseVal,
            setUsageVal, setNotifVal, setBattVal, setAppsVal, setServiceVal, setAppliedVal,
            setKeepVal, setThemeDark, setThemeLight;
    private Switch hideSwitch, keepSwitch;
    private boolean suppressHide = false;
    private boolean suppressKeep = false;

    // 刷新率管理
    private IosSwitch refreshSwitch;
    private TextView refreshStatusPill, refreshPanelVal, refreshCurrentVal, refreshGuardVal, refreshReapplyBtn;
    private TextView refreshFactoryHint, refreshAddAppBtn;
    private LinearLayout refreshActiveRow, refreshIdleRow, refreshGameRow, refreshFactoryRow, refreshAppsList;
    private RefreshRateManager.Info refreshInfo = new RefreshRateManager.Info();
    private RefreshRateManager.Panel refreshPanel = new RefreshRateManager.Panel();
    private final Map<String, Integer> refreshApps = new LinkedHashMap<>();

    // 深度睡眠
    private IosSwitch dsSwitch;
    private TextView dsStatus, dsWhiteAdd, dsPushAdd;
    private LinearLayout dsWhiteList, dsPushList;
    private boolean dsLoaded = false;
    private boolean dsBusy = false;
    private boolean suppressDs = false;
    private DeepSleep.Info dsInfo = new DeepSleep.Info();
    private boolean refreshLoaded = false;
    private boolean refreshBusy = false;
    private boolean refreshLoading = false;
    private boolean suppressRefresh = false;
    private int refreshSelActive = 120;
    private int refreshSelIdle = 60;
    private int refreshSelGame = 120;
    private int refreshSelFactory = 120;

    // 耗电统计
    private static final int POWER_VIEW_LIVE = 0;
    private static final int POWER_VIEW_HISTORY = 1;
    private static final int POWER_VIEW_SESSION = 2;
    private int powerView = POWER_VIEW_LIVE;
    private long powerViewSession = 0L;
    private boolean powerGameExpanded = true;
    private boolean powerAppsExpanded = true;
    private volatile boolean powerBusy = false;
    private String lastPowerDetailKey = "";
    private String lastPowerHistoryKey = "";
    private final Map<String, Drawable> powerIconCache = new HashMap<>();

    private ScrollView powerScroll;
    private LinearLayout powerHistoryPanel, powerHistoryList, powerGroupGameList, powerGroupAppsList;
    private TextView powerTitle, powerUseLevel, powerRecRange, powerRecScreenTime,
            powerRecScreenVal, powerRecOffTime, powerRecOffVal,
            powerPwAll, powerPwScreen, powerPwOff,
            powerGroupGamePower, powerGroupGameDur, powerGroupAppsPower,
            powerGroupAppsDur, powerAppsEmpty, powerHistoryEmpty;
    private IosSwitch powerDualSwitch;
    private TextView powerDualLabel;
    private boolean powerDualUpdating = false;
    private View powerGroupGameHeader, powerGroupAppsHeader;
    private ImageView powerBack, powerHistoryBtn, powerDeleteBtn, powerHistoryBack,
            powerGroupGameArrow, powerGroupAppsArrow;
    private PowerChartView powerChart;
    private final Runnable powerTicker = new Runnable() {
        @Override
        public void run() {
            if (!resumed || tab != 2 || miscView != MISC_POWER) return;
            if (powerView == POWER_VIEW_LIVE) refreshPowerAsync();
            ui.postDelayed(this, 2000);
        }
    };

    /** 刷新率页停留期间轻量刷新状态：闲置回落/触摸切换后「当前生效」及时跟随（仅页面可见时运行） */
    private final Runnable refreshTicker = new Runnable() {
        @Override
        public void run() {
            if (!resumed || tab != 2 || miscView != MISC_REFRESH) return;
            if (!refreshBusy) refreshRefreshAsync();
            ui.postDelayed(this, 1200);
        }
    };

    private BroadcastReceiver stateReceiver;
    private boolean resumed = false;
    /**
     * 仅在 Root 还没就绪时短时重试（用户可能刚在 Magisk/KernelSU 弹窗里点允许）。
     * Root 就绪后本任务立即退出，不做任何周期刷新或周期检查。
     */
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (rootOk) return;
            if (!loadingModule && System.currentTimeMillis() - lastRootRetry > 3000) {
                lastRootRetry = System.currentTimeMillis();
                RootShell.reset();
                refreshModuleAsync();
            }
            if (!rootOk) ui.postDelayed(this, 1500);
        }
    };

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(Theme.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 首次使用：先进入初始化引导（Root / 模块 / 权限 / 无障碍保护），完成后再进入主界面
        if (savedInstanceState == null && !Store.isSetupDone(this)) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        setContentView(R.layout.activity_main);
        // Android 13+ 预测性返回手势：统一走 handleBack，系统返回键/侧滑都能先逐级返回页面
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    new android.window.OnBackInvokedCallback() {
                        @Override
                        public void onBackInvoked() {
                            handleBack();
                        }
                    });
        }

        container = (FrameLayout) findViewById(R.id.page_container);
        nav = (ComposeView) findViewById(R.id.nav);
        rootGate = findViewById(R.id.root_gate);
        gateStatus = (TextView) findViewById(R.id.gate_status);
        gateRetry = (TextView) findViewById(R.id.gate_retry);
        gateRetry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (loadingModule) return;
                rootChecked = false;
                RootShell.reset();
                if (gateStatus != null) gateStatus.setText("正在检测 Root 权限…");
                refreshModuleAsync();
            }
        });
        setupEdgeToEdge();

        LayoutInflater inf = getLayoutInflater();
        pageHome = inf.inflate(R.layout.page_home, container, false);
        pageApps = inf.inflate(R.layout.page_apps, container, false);
        pageMisc = inf.inflate(R.layout.page_misc, container, false);
        pageRefresh = inf.inflate(R.layout.page_refresh, container, false);
        pagePower = inf.inflate(R.layout.page_power, container, false);
        pagePerms = inf.inflate(R.layout.page_permissions, container, false);
        pageDeepSleep = inf.inflate(R.layout.page_deepsleep, container, false);
        container.addView(pageHome);
        container.addView(pageApps);
        container.addView(pageMisc);
        container.addView(pageRefresh);
        container.addView(pagePower);
        container.addView(pagePerms);
        container.addView(pageDeepSleep);

        bindHome();
        bindApps();
        bindMisc();
        bindRefresh();
        bindPower();
        bindSettings();
        bindPerms();
        bindDeepSleep();

        NavBridge.attach(nav);
        NavBridge.setListener(new java.util.function.IntConsumer() {
            @Override
            public void accept(int index) {
                selectTab(index);
            }
        });

        // 页面每次真正重绘（切换页签 / 布局刷新 / 滚动）后节流更新玻璃底栏的背景位图
        navRoot = findViewById(R.id.root);
        if (container instanceof PageContainer) {
            ((PageContainer) container).setContentDrawListener(new PageContainer.ContentDrawListener() {
                @Override
                public void onContentDrawn() {
                    scheduleNavBackdrop();
                }
            });
        }
        container.getViewTreeObserver().addOnScrollChangedListener(new ViewTreeObserver.OnScrollChangedListener() {
            @Override
            public void onScrollChanged() {
                scheduleNavBackdrop();
            }
        });

        int startTab = savedInstanceState == null ? 0 : savedInstanceState.getInt("egsc_tab", 0);
        if (startTab < 0 || startTab > 2) startTab = 0;
        selectTab(startTab);
        applyRootGate();

        IntentFilter f = new IntentFilter(AutoSwitchService.ACTION_STATE);
        stateReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                // 只用本地状态更新界面（模式/配置类型都在 Store 里），不再每次切状态都重跑 root 查询
                if (!resumed) return;
                applyInfoUi();
                refreshSettings();
                if (tab == 1) refreshAppRows();
                if (tab == 2 && miscView == MISC_POWER) refreshPowerAsync();
            }
        };
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stateReceiver, f);
        }

        loadAppsAsync();
    }

    // ==================== 生命周期 ====================

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("egsc_tab", tab);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        Perms.invalidateAppListCache();
        applyRecentsVisibility();
        refreshKeepAlive();
        if (pendingAuto && Perms.hasUsageAccess(this)) {
            pendingAuto = false;
            requestNotifIfNeeded();
            AutoSwitchService.start(this);
            toast("自动接管已开启");
        }
        ensureAutoService();
        // 无障碍保护的检测/自愈由模块守护 egsc_guard.sh 负责，App 打开时不再检查
        if (rootOk && !Store.isThirdPartyTakeover(this)) {
            runBg(new Runnable() {
                @Override
                public void run() {
                    GpuBoost.reapply();
                }
            });
        }
        if (!rootOk) RootShell.reset();
        refreshModuleAsync();
        applyInfoUi();
        refreshSettings();
        if (tab == 1) refreshAppRows();
        if (tab == 2 && miscView == MISC_POWER) onPowerTabResume();
        if (tab == 2 && miscView == MISC_REFRESH) {
            refreshRefreshAsync();
            ui.removeCallbacks(refreshTicker);
            ui.postDelayed(refreshTicker, 1200);
        }
        if (tab == 2 && miscView == MISC_DEEPSLEEP) refreshDeepSleepAsync();
        ui.removeCallbacks(ticker);
        if (!rootOk) ui.postDelayed(ticker, 1500);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        ui.removeCallbacks(ticker);
        ui.removeCallbacks(powerTicker);
        ui.removeCallbacks(refreshTicker);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        NavBridge.setListener(null);
        if (nav != null) nav.removeCallbacks(navCaptureRunnable);
        ui.removeCallbacks(ticker);
        ui.removeCallbacks(powerTicker);
        ui.removeCallbacks(refreshTicker);
        if (stateReceiver != null) {
            try {
                unregisterReceiver(stateReceiver);
            } catch (Exception ignored) {
            }
        }
    }

    // ==================== 页面切换 ====================

    private void selectTab(int idx) {
        if (idx < 0 || idx > 2) idx = 0;
        tab = idx;
        pageHome.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        pageApps.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        if (idx == 2) {
            // 点底栏「杂项」始终回到杂项首页
            miscView = MISC_HOME;
            applyMiscVisibility();
        } else {
            hideMiscPages();
        }
        NavBridge.setSelectedTab(idx);
        scheduleNavBackdrop();
        ui.removeCallbacks(powerTicker);
        ui.removeCallbacks(refreshTicker);
        if (idx == 0) applyInfoUi();
        if (idx == 1) refreshAppRows();
        if (idx == 2) refreshSettings();
    }

    private void hideMiscPages() {
        pageMisc.setVisibility(View.GONE);
        pageRefresh.setVisibility(View.GONE);
        pagePower.setVisibility(View.GONE);
        pagePerms.setVisibility(View.GONE);
        pageDeepSleep.setVisibility(View.GONE);
    }

    private void applyMiscVisibility() {
        pageMisc.setVisibility(miscView == MISC_HOME ? View.VISIBLE : View.GONE);
        pageRefresh.setVisibility(miscView == MISC_REFRESH ? View.VISIBLE : View.GONE);
        pagePower.setVisibility(miscView == MISC_POWER ? View.VISIBLE : View.GONE);
        pagePerms.setVisibility(miscView == MISC_PERMS ? View.VISIBLE : View.GONE);
        pageDeepSleep.setVisibility(miscView == MISC_DEEPSLEEP ? View.VISIBLE : View.GONE);
    }

    /** 切换杂项页内部子页面（刷新率 / 耗电 / 权限 / 深度睡眠）或返回杂项首页 */
    private void showMiscPage(int view) {
        if (tab != 2) {
            tab = 2;
            NavBridge.setSelectedTab(2);
            pageHome.setVisibility(View.GONE);
            pageApps.setVisibility(View.GONE);
        }
        ui.removeCallbacks(powerTicker);
        ui.removeCallbacks(refreshTicker);
        miscView = view;
        applyMiscVisibility();
        scheduleNavBackdrop();
        if (view == MISC_REFRESH) {
            refreshRefreshAsync();
            ui.postDelayed(refreshTicker, 1200);
        }
        else if (view == MISC_POWER) onPowerTabResume();
        else if (view == MISC_PERMS) refreshSettings();
        else if (view == MISC_DEEPSLEEP) refreshDeepSleepAsync();
    }

    // ==================== 模块交互 ====================

    private void refreshModuleAsync() {
        if (loadingModule) return;
        loadingModule = true;
        runBg(new Runnable() {
            @Override
            public void run() {
                boolean r0 = RootShell.isRoot();
                if (!r0) {
                    // 用户可能在授权弹窗中刚允许，重新探测一次
                    RootShell.reset();
                    r0 = RootShell.isRoot();
                }
                final boolean root = r0;
                final String sp = RootShell.findSu();
                final Module.Info ni = Module.loadInfo();
                if (ni.present) {
                    Store.ensureDefaults(getApplicationContext(), ni.base);
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        loadingModule = false;
                        infoLoaded = true;
                        rootOk = root;
                        rootChecked = true;
                        suPath = sp == null ? "" : sp;
                        info = ni;
                        applyRootGate();
                        applyInfoUi();
                        refreshSettings();
                        if (tab == 2 && miscView == MISC_REFRESH) refreshRefreshAsync();
                        if (tab == 2 && miscView == MISC_POWER) refreshPowerAsync();
                        if (tab == 2 && miscView == MISC_DEEPSLEEP) refreshDeepSleepAsync();
                        if (globalChips != null) updateGlobalHeader();
                        ensureAutoService();
                    }
                });
            }
        });
    }

    private String displayMode() {
        String a = Store.getApplied(this);
        if (Store.isValidMode(a)) return a;
        return Store.getGlobal(this);
    }

    /** 自动接管强制开启：只要服务没在运行就拉起（启动失败只记日志，不影响界面） */
    private void ensureAutoService() {
        if (AutoSwitchService.RUNNING) return;
        try {
            AutoSwitchService.start(this);
        } catch (Exception ignored) {
        }
    }

    /** Root 门禁：没有 Root 权限时只显示授权引导页，进入主页面被强制拦截 */
    private void applyRootGate() {
        if (rootGate == null) return;
        boolean unlocked = rootOk;
        rootGate.setVisibility(unlocked ? View.GONE : View.VISIBLE);
        container.setVisibility(unlocked ? View.VISIBLE : View.GONE);
        nav.setVisibility(unlocked ? View.VISIBLE : View.GONE);
        if (!unlocked && gateStatus != null) {
            gateStatus.setText(rootChecked
                    ? "未获取到 Root 权限\n请在弹出的授权窗口中允许本应用，或点击下方按钮重新检测"
                    : "正在检测 Root 权限…");
        }
    }

    private void applyInfoUi() {
        if (pageHome == null) return;
        applyRootGate();

        // 模块状态胶囊
        if (!infoLoaded) {
            homePill.setText("检测中…");
            Ui.pillNeutral(homePill, this);
        } else if (!rootOk) {
            homePill.setText("无 Root 权限");
            Ui.pillErr(homePill, this);
        } else if (!info.present) {
            homePill.setText("未检测到模块");
            Ui.pillErr(homePill, this);
        } else if (info.disabled) {
            homePill.setText("模块已禁用");
            Ui.pillWarn(homePill, this);
        } else {
            homePill.setText("模块已连接");
            Ui.pillOk(homePill, this);
        }

        String baseName = Store.baseName(info.base);
        homeVariantBadge.setText(Store.baseShortName(info.base) + " · " + Store.govName(info.gov));
        // 绿色状态卡上的标签：浅色半透明白/深色透明白底 + 对应绿色文字（参考 HookStatusBadge）
        Ui.pill(homeVariantBadge, this, getColor(R.color.status_chip_bg), 0,
                getColor(R.color.status_chip_text));

        updateBaseUi(baseName);

        String cur = displayMode();
        if (!infoLoaded) {
            homeModeName.setText("—");
            homeModeDesc.setText("正在检测 Root 与模块状态…");
        } else if (!rootOk) {
            homeModeName.setText("无 Root");
            homeModeDesc.setText("请确认手机已 Root，并在授权弹窗中允许本 App");
        } else if (!info.present) {
            homeModeName.setText("无模块");
            homeModeDesc.setText("未检测到 EG_SC 模块，请先在 Magisk/KernelSU 刷入");
        } else if (Store.isThirdPartyTakeover(this)) {
            homeModeName.setText("第三方接管");
            homeModeDesc.setText("EG_SC 自动切档已停用 · 由 Scene 等第三方调度接管");
        } else {
            String prof = Store.getAppliedProfile(this);
            if ("game".equals(prof)) {
                homeModeName.setText("游戏配置");
                homeModeDesc.setText("识别到的游戏自动使用游戏配置 · "
                        + Store.modeName("game", info.base, cur));
            } else {
                homeModeName.setText(Store.modeName("daily", info.base, cur));
                homeModeDesc.setText(Store.modeDesc(cur));
            }
        }

        // 调度器分段
        boolean walt = "walt".equals(info.gov);
        segWalt.setBackgroundResource(walt ? R.drawable.bg_seg_on : android.R.color.transparent);
        segCons.setBackgroundResource(!walt ? R.drawable.bg_seg_on : android.R.color.transparent);
        segWaltTitle.setTextColor(getColor(walt ? R.color.accent : R.color.sub));
        segWaltSub.setTextColor(getColor(walt ? R.color.sub : R.color.muted));
        segConsTitle.setTextColor(getColor(!walt ? R.color.accent : R.color.sub));
        segConsSub.setTextColor(getColor(!walt ? R.color.sub : R.color.muted));

        if (globalChips != null) updateGlobalHeader();
        updateAutoUi();
        updateTakeoverUi();
    }

    /** 刷新「接管方式」分段卡片：本 App 自动接管 / 第三方（Scene 等）接管 */
    private void updateTakeoverUi() {
        boolean third = Store.isThirdPartyTakeover(this);
        if (segTakeoverApp != null && segTakeoverThird != null) {
            segTakeoverApp.setBackgroundResource(!third ? R.drawable.bg_seg_on : android.R.color.transparent);
            segTakeoverThird.setBackgroundResource(third ? R.drawable.bg_seg_on : android.R.color.transparent);
            segTakeoverAppTitle.setTextColor(getColor(!third ? R.color.accent : R.color.sub));
            segTakeoverAppSub.setTextColor(getColor(!third ? R.color.sub : R.color.muted));
            segTakeoverThirdTitle.setTextColor(getColor(third ? R.color.accent : R.color.sub));
            segTakeoverThirdSub.setTextColor(getColor(third ? R.color.sub : R.color.muted));
        }
        if (homeTakeoverDesc != null) {
            homeTakeoverDesc.setText(third
                    ? "第三方接管：停用本 App 的自动切档、游戏配置与日用静止，应用规则不再生效；档位交给 Scene 等第三方调度（刷新率、耗电统计、深度睡眠仍可使用）。"
                    : "本 App 接管：自动识别前台应用，游戏走游戏配置、指定应用走单独档位、其他走全局默认。");
        }
        if (appsTakeoverTip != null) {
            appsTakeoverTip.setVisibility(third ? View.VISIBLE : View.GONE);
        }
    }

    /** 切换接管方式：同步到模块标记文件；第三方模式停用静止守护并还原 GPU Boost */
    private void setTakeoverMode(final String mode) {
        if (mode == null) return;
        if (mode.equals(Store.getTakeover(this))) return;
        final boolean third = Store.TAKEOVER_THIRD.equals(mode);
        Store.setTakeover(this, mode);
        updateTakeoverUi();
        applyInfoUi();
        refreshSettings();
        runBg(new Runnable() {
            @Override
            public void run() {
                try {
                    Module.setTakeoverFlag(Store.getTakeover(MainActivity.this));
                    if (third) {
                        Module.stopIdle();
                        GpuBoost.restore();
                    }
                } catch (Throwable ignored) {
                }
            }
        });
        AutoSwitchService.reevaluate(this);
        toast(third ? "已切换为第三方接管：停用自动切档" : "已切换为本 App 接管：恢复自动切档");
    }

    private void updateBaseUi(String baseName) {
        if (segCommon == null) return;
        boolean common = "common".equals(info.base);
        segCommon.setBackgroundResource(common ? R.drawable.bg_seg_on : android.R.color.transparent);
        segColoros.setBackgroundResource(!common ? R.drawable.bg_seg_on : android.R.color.transparent);
        segCommonTitle.setTextColor(getColor(common ? R.color.accent : R.color.sub));
        segCommonSub.setTextColor(getColor(common ? R.color.sub : R.color.muted));
        segColorosTitle.setTextColor(getColor(!common ? R.color.accent : R.color.sub));
        segColorosSub.setTextColor(getColor(!common ? R.color.sub : R.color.muted));
        if (homeBaseValue != null) {
            homeBaseValue.setText("当前游戏配置：" + baseName + " · 点击切换");
        }
    }

    private void updateAutoUi() {
        if (Store.isThirdPartyTakeover(this)) {
            if (homePermCard != null) homePermCard.setVisibility(View.GONE);
            return;
        }
        boolean usage = Perms.hasUsageAccess(this);
        if (homePermCard != null) {
            homePermCard.setVisibility(usage ? View.GONE : View.VISIBLE);
        }
        if (!usage) {
            homePermTip.setVisibility(View.VISIBLE);
            homePermBtn.setVisibility(View.VISIBLE);
            homePermTip.setText("自动接管已开启，需要授予「使用情况访问」权限才能识别前台应用并自动切换。");
        }
    }

    private String appLabel(String pkg) {
        Apps.Entry e = appIndex.get(pkg);
        if (e != null) return e.label;
        return Apps.labelOf(this, pkg);
    }

    private void switchGovernor(final String gov) {
        switchVariant(info.base, gov);
    }

    private void switchBase(final String base) {
        if (base == null || base.equals(info.base)) return;
        if (!info.present) {
            toast("未检测到 EG_SC 模块，无法切换游戏配置版本");
            return;
        }
        // 日用配置已统一，切换只影响游戏配置版本；保留已选日用模式
        Store.ensureDefaults(MainActivity.this, base);
        switchVariant(base, info.gov);
    }

    private void switchVariant(final String newBase, final String newGov) {
        if (!info.present) {
            toast("未检测到 EG_SC 模块，无法切换版本");
            return;
        }
        if (newBase.equals(info.base) && newGov.equals(info.gov)) return;
        final String nb = newBase;
        final String ng = newGov;
        runBg(new Runnable() {
            @Override
            public void run() {
                String fg = Foreground.currentPackage(MainActivity.this);
                // 自动接管跳过本 App 自身，停留在 EG_SC 界面时沿用上一个真实前台应用，
                // 避免从游戏切过来换游戏配置版本时被当成日用配置
                String target = fg;
                if (target == null || target.equals(getPackageName())) {
                    String last = Store.getAppliedApp(MainActivity.this);
                    target = (last == null || last.isEmpty()) ? null : last;
                }
                String mode;
                String profile;
                if (target != null) {
                    mode = Store.resolveMode(MainActivity.this, target, nb);
                    profile = Store.resolveProfile(MainActivity.this, target);
                } else {
                    mode = Store.getApplied(MainActivity.this);
                    profile = Store.getAppliedProfile(MainActivity.this);
                }
                if (!Store.isValidMode(mode)) mode = Store.getGlobal(MainActivity.this);
                final RootShell.Result r = Module.switchGovernor(nb, ng, mode, profile);
                final Module.Info ni = Module.loadInfo();
                final boolean ok = r.ok() && !r.output.contains("NO_MODULE");
                if (ok) {
                    Store.setApplied(MainActivity.this, mode);
                    Store.setAppliedProfile(MainActivity.this, profile);
                    Store.setAppliedApp(MainActivity.this, target == null ? "" : target);
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        info = ni;
                        applyInfoUi();
                        refreshSettings();
                        if (tab == 1) refreshAppRows();
                        if (ok) {
                            toast("已切换：" + Store.baseName(ni.base) + " · "
                                    + Store.govName(ni.gov) + " · "
                                    + Store.modeName(profile, ni.base, Store.getApplied(MainActivity.this)));
                            AutoSwitchService.reevaluate(MainActivity.this);
                        } else {
                            toast("切换失败：" + firstLine(r.output));
                        }
                    }
                });
            }
        });
    }

    // ==================== Home 绑定 ====================

    private void bindHome() {
        homePill = (TextView) pageHome.findViewById(R.id.home_module_pill);
        homeVariantBadge = (TextView) pageHome.findViewById(R.id.home_variant_badge);
        homeModeName = (TextView) pageHome.findViewById(R.id.home_mode_name);
        homeModeDesc = (TextView) pageHome.findViewById(R.id.home_mode_desc);
        // 当前生效模式卡片：浅绿状态卡 + 右下角绿色对勾（参考 MiuixGuiTemplate StatusCard）
        GlassCard statusCard = (GlassCard) pageHome.findViewById(R.id.home_status_card);
        if (statusCard != null) {
            statusCard.setFillColor(getColor(R.color.status_card_bg));
            statusCard.setCheckMark(true, getColor(R.color.status_check));
        }
        homeBaseValue = (TextView) pageHome.findViewById(R.id.home_base_value);
        segWalt = (LinearLayout) pageHome.findViewById(R.id.home_seg_walt);
        segCons = (LinearLayout) pageHome.findViewById(R.id.home_seg_cons);
        segWaltTitle = (TextView) pageHome.findViewById(R.id.home_seg_walt_title);
        segWaltSub = (TextView) pageHome.findViewById(R.id.home_seg_walt_sub);
        segConsTitle = (TextView) pageHome.findViewById(R.id.home_seg_cons_title);
        segConsSub = (TextView) pageHome.findViewById(R.id.home_seg_cons_sub);
        homePermCard = pageHome.findViewById(R.id.home_perm_card);
        homePermTip = (TextView) pageHome.findViewById(R.id.home_perm_tip);
        homePermBtn = (TextView) pageHome.findViewById(R.id.home_perm_btn);
        segCommon = (LinearLayout) pageHome.findViewById(R.id.home_seg_common);
        segColoros = (LinearLayout) pageHome.findViewById(R.id.home_seg_coloros);
        segCommonTitle = (TextView) pageHome.findViewById(R.id.home_seg_common_title);
        segCommonSub = (TextView) pageHome.findViewById(R.id.home_seg_common_sub);
        segColorosTitle = (TextView) pageHome.findViewById(R.id.home_seg_coloros_title);
        segColorosSub = (TextView) pageHome.findViewById(R.id.home_seg_coloros_sub);
        segCommon.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchBase("common");
            }
        });
        segColoros.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchBase("coloros");
            }
        });

        segWalt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchGovernor("walt");
            }
        });
        segCons.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchGovernor("conservative");
            }
        });

        homePermBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Perms.openUsageSettings(MainActivity.this);
            }
        });

        // 接管方式：本 App / 第三方（Scene 等）
        segTakeoverApp = (LinearLayout) pageHome.findViewById(R.id.home_takeover_app);
        segTakeoverThird = (LinearLayout) pageHome.findViewById(R.id.home_takeover_third);
        segTakeoverAppTitle = (TextView) pageHome.findViewById(R.id.home_takeover_app_title);
        segTakeoverAppSub = (TextView) pageHome.findViewById(R.id.home_takeover_app_sub);
        segTakeoverThirdTitle = (TextView) pageHome.findViewById(R.id.home_takeover_third_title);
        segTakeoverThirdSub = (TextView) pageHome.findViewById(R.id.home_takeover_third_sub);
        homeTakeoverDesc = (TextView) pageHome.findViewById(R.id.home_takeover_desc);
        segTakeoverApp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setTakeoverMode(Store.TAKEOVER_APP);
            }
        });
        segTakeoverThird.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setTakeoverMode(Store.TAKEOVER_THIRD);
            }
        });

        // 日用全局默认模式（日用配置已统一，四档均可选）
        final int[] chipIds = {R.id.chip_global_ps, R.id.chip_global_bal,
                R.id.chip_global_perf, R.id.chip_global_fast};
        globalChips = new View[4];
        for (int i = 0; i < 4; i++) {
            final String mode = Store.MODES[i];
            globalChips[i] = pageHome.findViewById(chipIds[i]);
            globalChips[i].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onGlobalChipClicked(mode);
                }
            });
        }
    }

    // ==================== Apps 页 ====================

    private void bindApps() {
        searchApps = (EditText) pageApps.findViewById(R.id.apps_search);
        appsTakeoverTip = (TextView) pageApps.findViewById(R.id.apps_takeover_tip);
        appsList = (ListView) pageApps.findViewById(R.id.apps_list);

        appsSelBar = (LinearLayout) pageApps.findViewById(R.id.apps_sel_bar);
        appsSelCount = (TextView) pageApps.findViewById(R.id.apps_sel_count);
        appsSelAll = (TextView) pageApps.findViewById(R.id.apps_sel_all);
        appsSelRemove = (TextView) pageApps.findViewById(R.id.apps_sel_remove);
        appsSelCancel = (TextView) pageApps.findViewById(R.id.apps_sel_cancel);
        appsSelAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSelectAllOther();
            }
        });
        appsSelRemove.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                removeSelected();
            }
        });
        appsSelCancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exitSelection();
            }
        });

        adapter = new AppsAdapter();
        appsList.setAdapter(adapter);
        appsList.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                int idx = position - appsList.getHeaderViewsCount();
                if (idx < 0 || idx >= rows.size()) return;
                Row r = rows.get(idx);
                if (r.type != Row.TYPE_APP || r.entry == null) return;
                if (selMode != SEL_NONE) {
                    if (isSelectable(r)) {
                        toggleSelected(r.entry.pkg);
                    } else {
                        toast(selMode == SEL_GAME ? "当前仅可选择游戏应用" : "当前仅可选择其他指定应用");
                    }
                    return;
                }
                showModeDialog(r.entry);
            }
        });
        appsList.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(android.widget.AdapterView<?> parent, View view,
                                           int position, long id) {
                int idx = position - appsList.getHeaderViewsCount();
                if (idx < 0 || idx >= rows.size()) return false;
                Row r = rows.get(idx);
                if (r.type != Row.TYPE_APP || r.entry == null) return false;
                if (r.kind == Row.KIND_SEARCH) return false;
                int want = r.kind == Row.KIND_GAME ? SEL_GAME : SEL_OTHER;
                if (selMode == SEL_NONE) {
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    enterSelection(want, r.entry.pkg);
                    return true;
                }
                if (selMode == want) {
                    toggleSelected(r.entry.pkg);
                    return true;
                }
                return false;
            }
        });

        searchApps.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (selMode != SEL_NONE) exitSelection();
                buildRows();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
    }

    // ---------- 长按多选移除 ----------

    private boolean isSelectable(Row r) {
        if (r == null || r.type != Row.TYPE_APP || r.entry == null) return false;
        if (selMode == SEL_GAME) return r.kind == Row.KIND_GAME;
        if (selMode == SEL_OTHER) return r.kind == Row.KIND_OTHER;
        return false;
    }

    private void enterSelection(int mode, String pkg) {
        selMode = mode;
        selectedPkgs.clear();
        if (pkg != null) selectedPkgs.add(pkg);
        updateSelectionUi();
    }

    private void exitSelection() {
        if (selMode == SEL_NONE && selectedPkgs.isEmpty()) return;
        selMode = SEL_NONE;
        selectedPkgs.clear();
        updateSelectionUi();
    }

    private void toggleSelected(String pkg) {
        if (pkg == null) return;
        if (!selectedPkgs.remove(pkg)) selectedPkgs.add(pkg);
        updateSelectionUi();
    }

    private List<String> currentOtherPkgs() {
        List<String> out = new ArrayList<>();
        for (Row r : rows) {
            if (r.type == Row.TYPE_APP && r.kind == Row.KIND_OTHER && r.entry != null) {
                out.add(r.entry.pkg);
            }
        }
        return out;
    }

    /** 「其他指定应用」的全选 / 取消全选 */
    private void toggleSelectAllOther() {
        if (selMode != SEL_OTHER) return;
        List<String> all = currentOtherPkgs();
        if (all.isEmpty()) return;
        if (selectedPkgs.size() >= all.size() && selectedPkgs.containsAll(all)) {
            selectedPkgs.clear();
        } else {
            selectedPkgs.clear();
            selectedPkgs.addAll(all);
        }
        updateSelectionUi();
    }

    private void removeSelected() {
        if (selectedPkgs.isEmpty()) {
            toast("请先选择要移除的应用");
            return;
        }
        final List<String> pkgs = new ArrayList<>(selectedPkgs);
        int n = pkgs.size();
        if (selMode == SEL_GAME) {
            Store.removeGames(this, pkgs);
            exitSelection();
            loadAppsAsync();
            toast("已移除 " + n + " 个游戏应用");
        } else if (selMode == SEL_OTHER) {
            for (String pkg : pkgs) Store.setRule(this, pkg, null);
            exitSelection();
            refreshAppRows();
            toast("已移除 " + n + " 个指定应用");
        } else {
            exitSelection();
            return;
        }
        AutoSwitchService.reevaluate(this);
    }

    private void updateSelectionUi() {
        if (appsSelBar == null) return;
        boolean on = selMode != SEL_NONE;
        appsSelBar.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on) {
            appsSelCount.setText("已选 " + selectedPkgs.size() + " 项");
            boolean showAll = selMode == SEL_OTHER;
            appsSelAll.setVisibility(showAll ? View.VISIBLE : View.GONE);
            if (showAll) {
                List<String> all = currentOtherPkgs();
                boolean allSel = !all.isEmpty() && selectedPkgs.size() >= all.size()
                        && selectedPkgs.containsAll(all);
                appsSelAll.setText(allSel ? "取消全选" : "全选");
            }
            appsSelRemove.setAlpha(selectedPkgs.isEmpty() ? 0.45f : 1f);
        }
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private void openGamePicker() {
        exitSelection();
        Intent it = new Intent(this, AppPickerActivity.class);
        it.putExtra("for_game", true);
        ArrayList<String> excl = new ArrayList<>();
        for (Apps.Entry e : gameList) excl.add(e.pkg);
        it.putStringArrayListExtra("exclude", excl);
        startActivityForResult(it, REQ_PICKER_GAME);
    }

    /** 手动添加「其他指定应用」：排除已在游戏列表和已指定模式的应用 */
    private void openOtherPicker() {
        exitSelection();
        Intent it = new Intent(this, AppPickerActivity.class);
        it.putExtra("picker_title", "手动添加应用");
        it.putExtra("picker_sub", "选中后为其指定调度模式");
        ArrayList<String> excl = new ArrayList<>();
        for (Apps.Entry e : gameList) excl.add(e.pkg);
        excl.addAll(rulesCache.keySet());
        excl.add(getPackageName());
        it.putStringArrayListExtra("exclude", excl);
        startActivityForResult(it, REQ_PICKER);
    }

    private void onGlobalChipClicked(String mode) {
        setGlobalMode(mode);
    }

    private void setGlobalMode(String mode) {
        if (!Store.globalAllowed(info.base, mode)) return;
        if (mode.equals(Store.getGlobal(this))) return;
        Store.setGlobal(this, mode);
        updateGlobalHeader();
        applyInfoUi();
        refreshSettings();
        if (tab == 1) refreshAppRows();
        if (Store.isThirdPartyTakeover(this)) {
            applyManualGlobalMode(mode);
        } else {
            AutoSwitchService.reevaluate(this);
        }
        toast("日用全局默认已设为：" + Store.modeName(mode));
    }

    /** 第三方接管时的全局基础档：不恢复自动切档，只把用户手动选择的档位应用一次 */
    private void applyManualGlobalMode(final String mode) {
        runBg(new Runnable() {
            @Override
            public void run() {
                final RootShell.Result r = Module.applyMode(mode, "daily", false);
                final boolean ok = r.ok() && !r.output.contains("NO_MODULE");
                if (ok) {
                    Store.setApplied(MainActivity.this, mode);
                    Store.setAppliedProfile(MainActivity.this, "daily");
                    Store.setAppliedApp(MainActivity.this, "");
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        applyInfoUi();
                        refreshSettings();
                        if (!ok) toast("切换失败：" + firstLine(r.output));
                    }
                });
            }
        });
    }

    private void updateGlobalHeader() {
        if (globalChips == null) return;
        String base = info.base;

        String global = Store.getGlobal(this);
        // 日用配置统一，可选四档：省电 / 均衡 / 性能 / 极速
        for (int i = 0; i < 4; i++) {
            boolean allowed = Store.globalAllowed(base, Store.MODES[i]);
            View chip = globalChips[i];
            chip.setVisibility(allowed ? View.VISIBLE : View.GONE);
            if (!allowed) continue;
            boolean sel = Store.MODES[i].equals(global);
            chip.setBackgroundResource(sel ? R.drawable.bg_chip_selected : R.drawable.bg_chip);
            TextView title = (TextView) ((ViewGroup) chip).getChildAt(0);
            TextView sub = (TextView) ((ViewGroup) chip).getChildAt(1);
            String nm = Store.modeName(Store.MODES[i]);
            title.setText(nm);
            title.setTextColor(getColor(sel ? R.color.accent_dark : R.color.text));
            sub.setTextColor(getColor(sel ? R.color.accent : R.color.sub));
            sub.setText("日用" + nm);
        }
    }

    private void refreshAppRows() {
        rulesCache = Store.getRules(this);
        updateGlobalHeader();
        buildRows();
    }

    private void buildRows() {
        rows.clear();
        if (adapter == null) return;
        String q = searchApps == null ? "" : searchApps.getText().toString().trim().toLowerCase(Locale.ROOT);
        Comparator<Apps.Entry> cmp = new Comparator<Apps.Entry>() {
            @Override
            public int compare(Apps.Entry a, Apps.Entry b) {
                boolean ra = rulesCache.containsKey(a.pkg);
                boolean rb = rulesCache.containsKey(b.pkg);
                if (ra != rb) return ra ? -1 : 1;
                return a.label.compareToIgnoreCase(b.label);
            }
        };

        if (!q.isEmpty()) {
            List<Apps.Entry> matches = new ArrayList<>();
            for (Apps.Entry e : appList) {
                if (e.label.toLowerCase(Locale.ROOT).contains(q)
                        || e.pkg.toLowerCase(Locale.ROOT).contains(q)) {
                    matches.add(e);
                }
            }
            Collections.sort(matches, cmp);
            if (matches.size() > 60) matches = new ArrayList<>(matches.subList(0, 60));
            rows.add(Row.section("搜索结果 · " + matches.size() + " 个", Row.KIND_SEARCH));
            for (Apps.Entry e : matches) rows.add(Row.app(e, Row.KIND_SEARCH));
        } else {
            List<Apps.Entry> games = new ArrayList<>(gameList);
            Collections.sort(games, cmp);
            rows.add(Row.section("游戏应用 · " + games.size() + " 个", Row.KIND_GAME));
            for (Apps.Entry e : games) rows.add(Row.app(e, Row.KIND_GAME));

            List<Apps.Entry> others = new ArrayList<>();
            for (String pkg : rulesCache.keySet()) {
                Apps.Entry e = appIndex.get(pkg);
                if (e != null && !e.game) others.add(e);
            }
            Collections.sort(others, cmp);
            rows.add(Row.section("其他指定应用 · " + others.size() + " 个", Row.KIND_OTHER));
            for (Apps.Entry e : others) rows.add(Row.app(e, Row.KIND_OTHER));
        }
        adapter.notifyDataSetChanged();
    }

    private void showModeDialog(final Apps.Entry e) {
        final String follow;
        if (e.game) {
            follow = "跟随游戏配置（自动" + Store.modeName("game", info.base, Store.defaultGameMode(info.base, e.pkg)) + "）";
        } else {
            follow = "跟随日用全局默认（" + Store.modeName("daily", info.base, Store.getGlobal(this)) + "）";
        }
        // 游戏应用与日用应用均开放全部四档：省电 / 均衡 / 性能 / 极速
        java.util.List<String> valList = new java.util.ArrayList<>();
        java.util.List<String> labelList = new java.util.ArrayList<>();
        valList.add(null);
        labelList.add(follow);
        for (String m : Store.MODES) {
            valList.add(m);
            labelList.add(Store.modeName(e.game ? "game" : "daily", info.base, m));
        }
        final String[] values = valList.toArray(new String[0]);
        final String[] labels = labelList.toArray(new String[0]);
        String cur = Store.getRule(this, e.pkg);
        int checked = 0;
        for (int i = 1; i < values.length; i++) {
            if (values[i].equals(cur)) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle(e.label)
                .setSingleChoiceItems(labels, checked, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        String mode = values[which];
                        Store.setRule(MainActivity.this, e.pkg, mode);
                        dialog.dismiss();
                        refreshAppRows();
                        if (mode == null) {
                            toast(e.label + (e.game ? "：跟随游戏配置" : "：跟随日用全局默认"));
                        } else {
                            toast(e.label + " → " + Store.modeName(e.game ? "game" : "daily", info.base, mode));
                        }
                        AutoSwitchService.reevaluate(MainActivity.this);
                    }
                })
                .show();
    }

    private void loadAppsAsync() {
        runBg(new Runnable() {
            @Override
            public void run() {
                // 自动给相机写默认「极速」规则（写入后展示在「其他指定应用」分组）
                Store.ensureDefaultRules(MainActivity.this);
                final List<Apps.Entry> loaded = Apps.load(MainActivity.this);
                final List<Apps.Entry> games = new ArrayList<>();
                final Map<String, Apps.Entry> idx = new HashMap<>();
                for (Apps.Entry e : loaded) {
                    idx.put(e.pkg, e);
                    if (e.game) games.add(e);
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        appList.clear();
                        appList.addAll(loaded);
                        gameList.clear();
                        gameList.addAll(games);
                        appIndex.clear();
                        appIndex.putAll(idx);
                        refreshAppRows();
                    }
                });
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICKER && resultCode == RESULT_OK && data != null) {
            String pkg = data.getStringExtra("pkg");
            if (pkg == null) return;
            Apps.Entry e = appIndex.get(pkg);
            if (e == null) e = Apps.single(this, pkg);
            if (e != null) showModeDialog(e);
        } else if (requestCode == REQ_PICKER_GAME && resultCode == RESULT_OK && data != null) {
            String pkg = data.getStringExtra("pkg");
            if (pkg == null || pkg.isEmpty()) return;
            if (Apps.isGame(this, pkg)) {
                toast("该应用已在游戏列表中");
                return;
            }
            Store.addManualGame(this, pkg);
            loadAppsAsync();
            toast("已添加到游戏应用：" + Apps.labelOf(this, pkg));
            AutoSwitchService.reevaluate(this);
        } else if (requestCode == REQ_PICKER_REFRESH && resultCode == RESULT_OK && data != null) {
            String pkg = data.getStringExtra("pkg");
            if (pkg == null || pkg.isEmpty()) return;
            showRefreshAppDialog(pkg);
        } else if (requestCode == REQ_PICKER_DS_WHITE && resultCode == RESULT_OK && data != null) {
            String pkg = data.getStringExtra("pkg");
            if (pkg != null && !pkg.isEmpty()) addDsEntry("white", pkg);
        } else if (requestCode == REQ_PICKER_DS_PUSH && resultCode == RESULT_OK && data != null) {
            String pkg = data.getStringExtra("pkg");
            if (pkg != null && !pkg.isEmpty()) addDsEntry("push", pkg);
        }
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    /** 统一返回逻辑：先退出多选 / 耗电详情 / 杂项子页，回到根页面才退出 App */
    private void handleBack() {
        if (selMode != SEL_NONE) {
            exitSelection();
            return;
        }
        if (tab == 2) {
            if (miscView == MISC_POWER && powerView != POWER_VIEW_LIVE) {
                navigatePowerBack();
                return;
            }
            if (miscView != MISC_HOME) {
                showMiscPage(MISC_HOME);
                return;
            }
        }
        if (isFinishing()) return;
        finish();
    }

    private static class Row {
        static final int TYPE_SECTION = 0;
        static final int TYPE_APP = 1;
        static final int KIND_SEARCH = 0;
        static final int KIND_GAME = 1;
        static final int KIND_OTHER = 2;
        int type;
        int kind;
        String section;
        Apps.Entry entry;

        static Row section(String s, int kind) {
            Row r = new Row();
            r.type = TYPE_SECTION;
            r.kind = kind;
            r.section = s;
            return r;
        }

        static Row app(Apps.Entry e, int kind) {
            Row r = new Row();
            r.type = TYPE_APP;
            r.kind = kind;
            r.entry = e;
            return r;
        }
    }

    private class AppsAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).type;
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int position) {
            return rows.get(position).type == Row.TYPE_APP;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Row r = rows.get(position);
            if (r.type == Row.TYPE_SECTION) {
                View v = convertView;
                if (v == null || v.findViewById(R.id.section_title) == null) {
                    v = LayoutInflater.from(MainActivity.this)
                            .inflate(R.layout.item_section, parent, false);
                }
                TextView tv = (TextView) v.findViewById(R.id.section_title);
                TextView action = (TextView) v.findViewById(R.id.section_action);
                tv.setText(r.section);
                if (r.kind == Row.KIND_GAME) {
                    action.setVisibility(View.VISIBLE);
                    action.setText("＋ 手动添加");
                    action.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v2) {
                            openGamePicker();
                        }
                    });
                } else if (r.kind == Row.KIND_OTHER) {
                    action.setVisibility(View.VISIBLE);
                    action.setText("＋ 手动添加");
                    action.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v2) {
                            openOtherPicker();
                        }
                    });
                } else {
                    action.setVisibility(View.GONE);
                    action.setOnClickListener(null);
                }
                return v;
            }
            if (convertView == null || !(convertView.findViewById(R.id.item_name) != null)) {
                convertView = LayoutInflater.from(MainActivity.this)
                        .inflate(R.layout.item_app, parent, false);
            }
            Apps.Entry e = r.entry;
            ImageView icon = (ImageView) convertView.findViewById(R.id.item_icon);
            TextView name = (TextView) convertView.findViewById(R.id.item_name);
            TextView pkg = (TextView) convertView.findViewById(R.id.item_pkg);
            TextView badge = (TextView) convertView.findViewById(R.id.item_badge);
            TextView check = (TextView) convertView.findViewById(R.id.item_check);
            if (e.icon != null) icon.setImageDrawable(e.icon);
            name.setText(e.label);
            pkg.setText(e.pkg);

            if (selMode != SEL_NONE) {
                boolean selectable = isSelectable(r);
                if (selectable) {
                    boolean sel = selectedPkgs.contains(e.pkg);
                    check.setVisibility(View.VISIBLE);
                    check.setBackgroundResource(sel ? R.drawable.bg_check_on : R.drawable.bg_check_off);
                    check.setText(sel ? "✓" : "");
                } else {
                    check.setVisibility(View.GONE);
                }
                convertView.setAlpha(selectable ? 1f : 0.45f);
            } else {
                check.setVisibility(View.GONE);
                convertView.setAlpha(1f);
            }

            String rule = rulesCache.get(e.pkg);
            if (rule != null) {
                badge.setText(Store.modeName(e.game ? "game" : "daily", info.base, rule));
                Ui.pillAccent(badge, MainActivity.this);
            } else if (e.game) {
                badge.setText("游戏 · " + Store.modeName("game", info.base, Store.defaultGameMode(info.base, e.pkg)));
                Ui.pillAccent(badge, MainActivity.this);
            } else {
                badge.setText("跟随日用默认");
                Ui.badgeMuted(badge, MainActivity.this);
            }
            return convertView;
        }
    }

    // ==================== 刷新率管理页 ====================

    private void bindRefresh() {
        refreshSwitch = (IosSwitch) pageRefresh.findViewById(R.id.refresh_switch);
        refreshStatusPill = (TextView) pageRefresh.findViewById(R.id.refresh_status_pill);
        refreshPanelVal = (TextView) pageRefresh.findViewById(R.id.refresh_panel_val);
        refreshCurrentVal = (TextView) pageRefresh.findViewById(R.id.refresh_current_val);
        refreshGuardVal = (TextView) pageRefresh.findViewById(R.id.refresh_guard_val);
        refreshReapplyBtn = (TextView) pageRefresh.findViewById(R.id.refresh_reapply_btn);
        refreshFactoryHint = (TextView) pageRefresh.findViewById(R.id.refresh_factory_hint);
        refreshAddAppBtn = (TextView) pageRefresh.findViewById(R.id.refresh_add_app_btn);
        refreshActiveRow = (LinearLayout) pageRefresh.findViewById(R.id.refresh_active_chips);
        refreshIdleRow = (LinearLayout) pageRefresh.findViewById(R.id.refresh_idle_chips);
        refreshGameRow = (LinearLayout) pageRefresh.findViewById(R.id.refresh_game_chips);
        refreshFactoryRow = (LinearLayout) pageRefresh.findViewById(R.id.refresh_factory_chips);
        refreshAppsList = (LinearLayout) pageRefresh.findViewById(R.id.refresh_apps_list);

        refreshSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                if (suppressRefresh) return;
                if (refreshBusy) {
                    setRefreshSwitchSilently(refreshInfo.enabled);
                    return;
                }
                if (!info.present) {
                    setRefreshSwitchSilently(refreshInfo.enabled);
                    toast("未检测到 EG_SC 模块");
                    return;
                }
                toggleRefreshEnabled(isChecked);
            }
        });

        refreshReapplyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (refreshBusy) return;
                if (!refreshInfo.enabled) {
                    toast("请先开启刷新率管理");
                    return;
                }
                applyRefreshConfig(true);
            }
        });

        refreshAddAppBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (refreshBusy) return;
                if (!info.present) {
                    toast("未检测到 EG_SC 模块");
                    return;
                }
                Intent it = new Intent(MainActivity.this, AppPickerActivity.class);
                it.putExtra("for_refresh", true);
                it.putExtra("picker_title", "选择指定应用");
                it.putExtra("picker_sub", "为该应用固定刷新率（优先于游戏默认）");
                ArrayList<String> excl = new ArrayList<>(refreshApps.keySet());
                it.putStringArrayListExtra("exclude", excl);
                startActivityForResult(it, REQ_PICKER_REFRESH);
            }
        });

        refreshRefreshUi();
        pageRefresh.findViewById(R.id.refresh_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMiscPage(MISC_HOME);
            }
        });
    }

    private void setRefreshSwitchSilently(boolean checked) {
        suppressRefresh = true;
        refreshSwitch.setChecked(checked);
        suppressRefresh = false;
    }

    /** 从模块读取刷新率状态/指定应用 + 自动识别面板档位（后台线程，回主线程刷新界面） */
    private void refreshRefreshAsync() {
        if (refreshSwitch == null || refreshLoading) return;
        if (!rootOk) {
            refreshLoaded = true;
            refreshRefreshUi();
            return;
        }
        refreshLoading = true;
        runBg(new Runnable() {
            @Override
            public void run() {
                RefreshRateManager.Info ni = RefreshRateManager.status();
                if (ni.available && ni.enabled && !ni.daemon) {
                    // 守护意外退出时补拉一次（配置启用状态下）
                    RefreshRateManager.boot();
                    ni = RefreshRateManager.status();
                }
                final RefreshRateManager.Info fi = ni;
                final RefreshRateManager.Panel np = RefreshRateManager.panel(MainActivity.this);
                final Map<String, Integer> na = RefreshRateManager.readApps();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        refreshLoading = false;
                        refreshPanel = np;
                        refreshInfo = fi;
                        refreshApps.clear();
                        refreshApps.putAll(na);
                        refreshLoaded = true;
                        if (!refreshBusy) {
                            refreshSelActive = fi.activeHz;
                            refreshSelIdle = fi.idleHz;
                            refreshSelGame = fi.gameHz;
                            refreshSelFactory = fi.factoryHz;
                        }
                        refreshRefreshUi();
                    }
                });
            }
        });
    }

    private void scheduleRefreshPoll() {
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                refreshRefreshAsync();
            }
        }, 900);
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                refreshRefreshAsync();
            }
        }, 2400);
    }

    private int[] refreshRateChoices() {
        java.util.TreeSet<Integer> set = new java.util.TreeSet<>();
        if (refreshPanel != null && refreshPanel.rates != null) {
            for (int hz : refreshPanel.rates) set.add(hz);
        }
        set.add(refreshSelActive);
        set.add(refreshSelIdle);
        set.add(refreshSelGame);
        set.add(60);
        set.add(120);
        int[] choices = new int[set.size()];
        int n = 0;
        for (int hz : set) choices[n++] = hz;
        return choices;
    }

    /** 出厂刷新率（超频阈值）档位：面板档位之外固定提供 185Hz 选项 */
    private int[] refreshFactoryChoices() {
        java.util.TreeSet<Integer> set = new java.util.TreeSet<>();
        for (int hz : refreshRateChoices()) set.add(hz);
        set.add(refreshSelFactory);
        set.add(185);
        int[] choices = new int[set.size()];
        int n = 0;
        for (int hz : set) choices[n++] = hz;
        return choices;
    }

    private String refreshStateShort(String state) {
        if ("active".equals(state)) return "活动";
        if ("idle".equals(state)) return "闲置";
        if ("game".equals(state)) return "游戏";
        if ("app".equals(state)) return "应用";
        return "";
    }

    private String refreshStateLong(String state) {
        if ("active".equals(state)) return "活动档";
        if ("idle".equals(state)) return "闲置档";
        if ("game".equals(state)) return "游戏默认";
        if ("app".equals(state)) return "指定应用";
        return "当前档";
    }

    private void refreshRefreshUi() {
        if (refreshSwitch == null) return;

        // 面板识别信息
        StringBuilder rates = new StringBuilder();
        if (refreshPanel != null && refreshPanel.rates != null) {
            for (int hz : refreshPanel.rates) {
                if (rates.length() > 0) rates.append('/');
                rates.append(hz);
            }
        }
        if (rates.length() == 0) rates.append("60/90/120");
        String res = "";
        if (refreshPanel != null && refreshPanel.width > 0 && refreshPanel.height > 0) {
            res = " · " + refreshPanel.width + "×" + refreshPanel.height;
        }
        refreshPanelVal.setText(rates + "Hz" + res);

        // 总开关 / 按钮
        setRefreshSwitchSilently(refreshInfo.enabled);
        refreshSwitch.setEnabled(!refreshBusy && info.present);
        boolean canReapply = !refreshBusy && refreshInfo.enabled && info.present;
        refreshReapplyBtn.setEnabled(canReapply);
        refreshReapplyBtn.setAlpha(canReapply ? 1f : 0.45f);
        boolean canEdit = !refreshBusy && info.present;
        refreshAddAppBtn.setEnabled(canEdit);
        refreshAddAppBtn.setAlpha(canEdit ? 1f : 0.45f);

        boolean overclock = refreshInfo.enabled && refreshInfo.hz > refreshInfo.factoryHz;

        // 状态胶囊
        if (!refreshLoaded) {
            refreshStatusPill.setText("检测中…");
            Ui.pillNeutral(refreshStatusPill, this);
        } else if (!info.present) {
            refreshStatusPill.setText("未检测到模块");
            Ui.pillErr(refreshStatusPill, this);
        } else if (refreshBusy) {
            refreshStatusPill.setText("处理中…");
            Ui.pillWarn(refreshStatusPill, this);
        } else if (!refreshInfo.enabled) {
            refreshStatusPill.setText("已关闭");
            Ui.pillNeutral(refreshStatusPill, this);
        } else if (!refreshInfo.daemon) {
            refreshStatusPill.setText("守护启动中…");
            Ui.pillWarn(refreshStatusPill, this);
        } else if (refreshInfo.hz > 0) {
            String shortSt = refreshStateShort(refreshInfo.state);
            String prefix = overclock ? "超频 · " : "运行中 · ";
            String mid = shortSt.isEmpty() ? "" : shortSt + " ";
            refreshStatusPill.setText(prefix + mid + refreshInfo.hz + "Hz");
            if (overclock) Ui.pillWarn(refreshStatusPill, this);
            else Ui.pillOk(refreshStatusPill, this);
        } else {
            refreshStatusPill.setText("运行中");
            Ui.pillOk(refreshStatusPill, this);
        }

        // 当前生效
        if (refreshInfo.enabled) {
            if (refreshInfo.hz > 0) {
                String st = refreshStateLong(refreshInfo.state);
                if ("app".equals(refreshInfo.state) && refreshInfo.pkg != null && !refreshInfo.pkg.isEmpty()) {
                    st = st + " · " + appLabel(refreshInfo.pkg);
                }
                String oc = overclock ? " · 超频" : "";
                refreshCurrentVal.setText(refreshInfo.hz + "Hz（" + st + oc + "）");
            } else {
                refreshCurrentVal.setText("应用中…");
            }
            refreshCurrentVal.setTextColor(getColor(overclock ? R.color.amber : R.color.accent));
        } else {
            int cur = refreshPanel == null ? 0 : refreshPanel.currentHz;
            refreshCurrentVal.setText(cur > 0 ? "系统自动 · 当前 " + cur + "Hz" : "系统自动");
            refreshCurrentVal.setTextColor(getColor(R.color.text));
        }

        // 守护状态
        if (!refreshInfo.enabled) {
            refreshGuardVal.setText("未启用");
            refreshGuardVal.setTextColor(getColor(R.color.sub));
        } else if (refreshInfo.daemon) {
            refreshGuardVal.setText("运行中 · 5s/20s 强制重发");
            refreshGuardVal.setTextColor(getColor(R.color.green));
        } else {
            refreshGuardVal.setText("未运行");
            refreshGuardVal.setTextColor(getColor(R.color.amber));
        }

        int[] choices = refreshRateChoices();
        boolean chipsEnabled = !refreshBusy && info.present;

        // 出厂阈值提示：高于该档位的面板档位识别为超频
        StringBuilder ocRates = new StringBuilder();
        for (int hz : choices) {
            if (hz <= refreshSelFactory) continue;
            if (ocRates.length() > 0) ocRates.append(" / ");
            ocRates.append(hz);
        }
        String fh = "当前出厂 " + refreshSelFactory + "Hz · ";
        if (ocRates.length() == 0) {
            fh = fh + "当前面板档位均未超过出厂，无超频档位";
        } else {
            fh = fh + "高于该档位的 " + ocRates + "Hz 识别为超频模式，升降按面板档位逐档切换，每步 700ms";
        }
        refreshFactoryHint.setText(fh);

        populateHzChips(refreshActiveRow, choices, refreshSelActive, KIND_ACTIVE, chipsEnabled);
        populateHzChips(refreshIdleRow, choices, refreshSelIdle, KIND_IDLE, chipsEnabled);
        populateHzChips(refreshGameRow, choices, refreshSelGame, KIND_GAME, chipsEnabled);
        populateHzChips(refreshFactoryRow, refreshFactoryChoices(), refreshSelFactory, KIND_FACTORY, chipsEnabled);
        populateRefreshApps(chipsEnabled);
    }

    private void populateHzChips(final LinearLayout row, int[] rates, int selected,
                                 final int kind, boolean enabled) {
        if (row == null) return;
        row.removeAllViews();
        for (final int hz : rates) {
            boolean sel = hz == selected;
            boolean overclock = kind != KIND_FACTORY && hz > refreshSelFactory;
            TextView tv = new TextView(this);
            tv.setText(hz + "Hz" + (overclock ? " 超频" : ""));
            tv.setTextSize(13.5f);
            tv.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            if (sel) tv.setTextColor(getColor(R.color.accent));
            else if (overclock) tv.setTextColor(getColor(R.color.amber));
            else tv.setTextColor(getColor(R.color.text));
            tv.setBackgroundResource(sel ? R.drawable.bg_chip_selected : R.drawable.bg_chip);
            int ph = Ui.dp(this, 15), pv = Ui.dp(this, 10);
            tv.setPadding(ph, pv, ph, pv);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Ui.dp(this, 8);
            tv.setLayoutParams(lp);
            tv.setClickable(true);
            tv.setFocusable(true);
            tv.setEnabled(enabled);
            tv.setAlpha(enabled ? 1f : 0.45f);
            tv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onRefreshChipClicked(kind, hz);
                }
            });
            row.addView(tv);
        }
    }

    private void populateRefreshApps(boolean enabled) {
        if (refreshAppsList == null) return;
        refreshAppsList.removeAllViews();
        if (refreshApps.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("未指定应用（前台应用按游戏默认或活动/闲置档运行）");
            empty.setTextColor(getColor(R.color.muted));
            empty.setTextSize(11.5f);
            empty.setPadding(Ui.dp(this, 2), Ui.dp(this, 4), Ui.dp(this, 2), Ui.dp(this, 4));
            refreshAppsList.addView(empty);
            return;
        }
        for (Map.Entry<String, Integer> ent : refreshApps.entrySet()) {
            final String pkg = ent.getKey();
            final int hz = ent.getValue();
            final boolean oc = hz > refreshSelFactory;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = Ui.dp(this, 8);
            row.setLayoutParams(rlp);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            info.setLayoutParams(ilp);
            TextView name = new TextView(this);
            name.setText(appLabel(pkg));
            name.setTextColor(getColor(R.color.text));
            name.setTextSize(13.5f);
            name.setTypeface(null, Typeface.BOLD);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            info.addView(name);
            TextView sub = new TextView(this);
            sub.setText(pkg);
            sub.setTextColor(getColor(R.color.sub));
            sub.setTextSize(10.5f);
            sub.setSingleLine(true);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            info.addView(sub);
            row.addView(info);

            TextView rate = new TextView(this);
            rate.setText(hz + "Hz" + (oc ? " 超频" : ""));
            rate.setTextSize(12.5f);
            rate.setTypeface(null, Typeface.BOLD);
            rate.setTextColor(getColor(oc ? R.color.amber : R.color.accent));
            rate.setBackgroundResource(R.drawable.bg_chip);
            int ph = Ui.dp(this, 12), pv = Ui.dp(this, 7);
            rate.setPadding(ph, pv, ph, pv);
            rate.setClickable(true);
            rate.setFocusable(true);
            rate.setEnabled(enabled);
            rate.setAlpha(enabled ? 1f : 0.45f);
            rate.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showRefreshAppDialog(pkg);
                }
            });
            row.addView(rate);

            TextView remove = new TextView(this);
            remove.setText("移除");
            remove.setTextSize(12f);
            remove.setTextColor(getColor(R.color.red));
            int rph = Ui.dp(this, 10);
            remove.setPadding(rph, pv, 0, pv);
            remove.setClickable(true);
            remove.setFocusable(true);
            remove.setEnabled(enabled);
            remove.setAlpha(enabled ? 1f : 0.45f);
            remove.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    updateRefreshApp(pkg, 0);
                }
            });
            row.addView(remove);
            refreshAppsList.addView(row);
        }
    }

    private void onRefreshChipClicked(int kind, int hz) {
        if (refreshBusy) return;
        if (!info.present) {
            toast("未检测到 EG_SC 模块");
            return;
        }
        if (kind == KIND_ACTIVE) {
            if (hz == refreshSelActive) return;
            refreshSelActive = hz;
        } else if (kind == KIND_IDLE) {
            if (hz == refreshSelIdle) return;
            refreshSelIdle = hz;
        } else if (kind == KIND_GAME) {
            if (hz == refreshSelGame) return;
            refreshSelGame = hz;
        } else if (kind == KIND_FACTORY) {
            if (hz == refreshSelFactory) return;
            refreshSelFactory = hz;
        } else {
            return;
        }
        applyRefreshConfig(false);
    }

    /** 保存档位配置；$force=true（立即强制重发）走 on 立即整套下发 */
    private void applyRefreshConfig(boolean forceApply) {
        if (refreshBusy) return;
        final int a = refreshSelActive;
        final int i = refreshSelIdle;
        final int g = refreshSelGame;
        final int f = refreshSelFactory;
        final boolean force = forceApply;
        refreshBusy = true;
        refreshRefreshUi();
        runBg(new Runnable() {
            @Override
            public void run() {
                final RootShell.Result r = force
                        ? RefreshRateManager.on(a, i, g, f)
                        : RefreshRateManager.save(a, i, g, f);
                final boolean ok = r.ok() && r.output != null
                        && !r.output.contains("ERR_");
                final String msg = firstLine(r.output);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        refreshBusy = false;
                        if (ok) {
                            refreshInfo.activeHz = a;
                            refreshInfo.idleHz = i;
                            refreshInfo.gameHz = g;
                            refreshInfo.factoryHz = f;
                            if (force) refreshInfo.enabled = true;
                            refreshSelActive = a;
                            refreshSelIdle = i;
                            refreshSelGame = g;
                            refreshSelFactory = f;
                        }
                        refreshRefreshUi();
                        if (!ok) {
                            toast("刷新率设置失败：" + msg);
                        } else if (force) {
                            toast("已强制重发刷新率设置");
                        } else {
                            toast("已保存：活动 " + a + " / 闲置 " + i
                                    + " / 游戏 " + g + " / 出厂 " + f + " Hz");
                        }
                        if (ok) scheduleRefreshPoll();
                    }
                });
            }
        });
    }

    private void showRefreshAppDialog(final String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        final int[] choices = refreshRateChoices();
        String[] labels = new String[choices.length + 1];
        labels[0] = "跟随默认（移除指定）";
        for (int idx = 0; idx < choices.length; idx++) {
            int hz = choices[idx];
            labels[idx + 1] = hz + "Hz" + (hz > refreshSelFactory ? " 超频" : "");
        }
        new AlertDialog.Builder(this)
                .setTitle("指定应用刷新率 · " + appLabel(pkg))
                .setItems(labels, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        if (which == 0) updateRefreshApp(pkg, 0);
                        else updateRefreshApp(pkg, choices[which - 1]);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void updateRefreshApp(final String pkg, final int hz) {
        if (refreshBusy) return;
        if (!info.present) {
            toast("未检测到 EG_SC 模块");
            return;
        }
        refreshBusy = true;
        refreshRefreshUi();
        runBg(new Runnable() {
            @Override
            public void run() {
                final RootShell.Result r = RefreshRateManager.setApp(pkg, hz);
                final boolean ok = r.ok() && r.output != null && !r.output.contains("ERR_");
                final String msg = firstLine(r.output);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        refreshBusy = false;
                        if (ok) {
                            if (hz == 0) refreshApps.remove(pkg);
                            else refreshApps.put(pkg, hz);
                        }
                        refreshRefreshUi();
                        if (!ok) {
                            toast("指定应用刷新率设置失败：" + msg);
                        } else if (hz == 0) {
                            toast("已移除指定应用：" + appLabel(pkg));
                        } else {
                            toast("已指定 " + appLabel(pkg) + "：" + hz + "Hz"
                                    + (hz > refreshInfo.factoryHz ? "（超频）" : ""));
                        }
                        if (ok) scheduleRefreshPoll();
                    }
                });
            }
        });
    }

    private void toggleRefreshEnabled(final boolean enable) {
        if (refreshBusy) return;
        refreshBusy = true;
        final int a = refreshSelActive;
        final int i = refreshSelIdle;
        final int g = refreshSelGame;
        final int f = refreshSelFactory;
        refreshInfo.enabled = enable;
        refreshRefreshUi();
        runBg(new Runnable() {
            @Override
            public void run() {
                final RootShell.Result r = enable
                        ? RefreshRateManager.on(a, i, g, f)
                        : RefreshRateManager.off();
                final boolean ok = r.ok() && r.output != null && !r.output.contains("ERR_");
                final RefreshRateManager.Info ni = RefreshRateManager.status();
                final Map<String, Integer> na = RefreshRateManager.readApps();
                final String msg = firstLine(r.output);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        refreshBusy = false;
                        refreshInfo = ni;
                        refreshApps.clear();
                        refreshApps.putAll(na);
                        refreshSelActive = ni.activeHz;
                        refreshSelIdle = ni.idleHz;
                        refreshSelGame = ni.gameHz;
                        refreshSelFactory = ni.factoryHz;
                        refreshLoaded = true;
                        refreshRefreshUi();
                        if (!ok) {
                            toast((enable ? "开启失败：" : "关闭失败：") + msg);
                        } else {
                            toast(enable ? "刷新率管理已开启" : "已关闭，已恢复系统自动刷新率");
                        }
                        if (ok && enable) scheduleRefreshPoll();
                    }
                });
            }
        });
    }

    // ==================== 杂项页 ====================

    private void bindMisc() {
        pageMisc.findViewById(R.id.misc_refresh_row).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMiscPage(MISC_REFRESH);
            }
        });
        pageMisc.findViewById(R.id.misc_power_row).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMiscPage(MISC_POWER);
            }
        });
        pageMisc.findViewById(R.id.misc_perm_row).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMiscPage(MISC_PERMS);
            }
        });
        pageMisc.findViewById(R.id.misc_deepsleep_row).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMiscPage(MISC_DEEPSLEEP);
            }
        });
    }

    // ==================== 深度睡眠页（杂项 → 深度睡眠） ====================

    private void bindDeepSleep() {
        dsSwitch = (IosSwitch) pageDeepSleep.findViewById(R.id.ds_switch);
        dsStatus = (TextView) pageDeepSleep.findViewById(R.id.ds_status);
        dsWhiteList = (LinearLayout) pageDeepSleep.findViewById(R.id.ds_white_list);
        dsPushList = (LinearLayout) pageDeepSleep.findViewById(R.id.ds_push_list);
        dsWhiteAdd = (TextView) pageDeepSleep.findViewById(R.id.ds_white_add);
        dsPushAdd = (TextView) pageDeepSleep.findViewById(R.id.ds_push_add);

        pageDeepSleep.findViewById(R.id.ds_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMiscPage(MISC_HOME);
            }
        });
        dsSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                if (suppressDs) return;
                setDsEnabled(isChecked);
            }
        });
        dsWhiteAdd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickDsApp("white");
            }
        });
        dsPushAdd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickDsApp("push");
            }
        });
        applyDsUi();
    }

    private void setDsSwitchSilently(boolean checked) {
        suppressDs = true;
        if (dsSwitch != null) dsSwitch.setChecked(checked);
        suppressDs = false;
    }

    /** 读取深度睡眠配置/守护状态（后台 root 读取，回主线程刷新） */
    private void refreshDeepSleepAsync() {
        if (dsSwitch == null) return;
        if (!rootOk || !info.present) {
            dsLoaded = true;
            applyDsUi();
            return;
        }
        runBg(new Runnable() {
            @Override
            public void run() {
                final DeepSleep.Info ni = DeepSleep.get();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        dsInfo = ni;
                        dsLoaded = true;
                        applyDsUi();
                    }
                });
            }
        });
    }

    private void applyDsUi() {
        if (dsSwitch == null) return;
        setDsSwitchSilently(dsInfo != null && dsInfo.enable);
        boolean canEdit = !dsBusy && info.present;
        dsSwitch.setEnabled(canEdit);
        if (dsWhiteAdd != null) {
            dsWhiteAdd.setEnabled(canEdit);
            dsWhiteAdd.setAlpha(canEdit ? 1f : 0.45f);
        }
        if (dsPushAdd != null) {
            dsPushAdd.setEnabled(canEdit);
            dsPushAdd.setAlpha(canEdit ? 1f : 0.45f);
        }
        if (dsStatus != null) {
            String st;
            int color = R.color.sub;
            if (!info.present) {
                st = "未检测到 EG_SC 模块";
            } else if (!dsLoaded) {
                st = "读取中…";
            } else if (dsInfo == null || !dsInfo.enable) {
                st = "当前已关闭（不启动守护，不修改系统 Doze）";
            } else if ("dozing".equals(dsInfo.state) || dsInfo.idle) {
                st = "当前：深睡中（deep=IDLE，已确认深度空闲）";
                color = R.color.green;
            } else if ("starting".equals(dsInfo.state) || !dsInfo.running) {
                st = "当前：守护启动中…";
                color = R.color.amber;
            } else if ("alarm".equals(dsInfo.phase)) {
                st = "当前：守候中（临近闹钟/提醒，暂不进入深度空闲）";
                color = R.color.accent;
            } else if ("busy".equals(dsInfo.phase)) {
                st = "当前：守候中（游戏 / 媒体 / 通话 / 热点 / 投屏占用，暂不收口）";
                color = R.color.accent;
            } else if ("system".equals(dsInfo.phase) || "maintenance".equals(dsInfo.phase)) {
                st = "当前：等待系统深度空闲（系统处于活动 / 维护状态）";
                color = R.color.accent;
            } else if ("prepare".equals(dsInfo.phase)) {
                st = "当前：已准备白名单，等待熄屏满 60 秒收口";
                color = R.color.accent;
            } else if (dsInfo.active) {
                st = "当前：守候中（已准备白名单，等待收口）";
                color = R.color.accent;
            } else {
                st = "当前：守候中（亮屏、充电时不收口）";
                color = R.color.green;
            }
            dsStatus.setText(st);
            dsStatus.setTextColor(getColor(color));
        }
        populateDsList(dsWhiteList, dsInfo == null ? null : dsInfo.white, "white");
        populateDsList(dsPushList, dsInfo == null ? null : dsInfo.push, "push");
    }

    private void populateDsList(LinearLayout container, List<String> pkgs, final String key) {
        if (container == null) return;
        container.removeAllViews();
        if (pkgs == null || pkgs.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("（空）");
            empty.setTextColor(getColor(R.color.muted));
            empty.setTextSize(11.5f);
            empty.setPadding(Ui.dp(this, 2), Ui.dp(this, 4), Ui.dp(this, 2), Ui.dp(this, 4));
            container.addView(empty);
            return;
        }
        for (final String pkg : pkgs) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = Ui.dp(this, 8);
            row.setLayoutParams(rlp);

            LinearLayout infoBox = new LinearLayout(this);
            infoBox.setOrientation(LinearLayout.VERTICAL);
            infoBox.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView name = new TextView(this);
            name.setText(Apps.labelOf(this, pkg));
            name.setTextColor(getColor(R.color.text));
            name.setTextSize(13.5f);
            name.setTypeface(null, Typeface.BOLD);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            infoBox.addView(name);
            TextView sub = new TextView(this);
            sub.setText(pkg);
            sub.setTextColor(getColor(R.color.sub));
            sub.setTextSize(10.5f);
            sub.setSingleLine(true);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            infoBox.addView(sub);
            row.addView(infoBox);

            TextView remove = new TextView(this);
            remove.setText("移除");
            remove.setTextSize(12f);
            remove.setTextColor(getColor(R.color.red));
            int ph = Ui.dp(this, 8), pv = Ui.dp(this, 7);
            remove.setPadding(ph, pv, 0, pv);
            remove.setClickable(true);
            remove.setFocusable(true);
            remove.setEnabled(!dsBusy && info.present);
            remove.setAlpha((!dsBusy && info.present) ? 1f : 0.45f);
            remove.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    delDsEntry(key, pkg);
                }
            });
            row.addView(remove);
            container.addView(row);
        }
    }

    private void pickDsApp(String key) {
        if (dsBusy) return;
        if (!info.present) {
            toast("未检测到 EG_SC 模块");
            return;
        }
        Intent it = new Intent(MainActivity.this, AppPickerActivity.class);
        it.putExtra("picker_title", "选择应用");
        it.putExtra("picker_sub", "white".equals(key)
                ? "加入 Doze 白名单（永久豁免）"
                : "加入推送白名单（深睡期间临时豁免）");
        ArrayList<String> excl = new ArrayList<>();
        if (dsInfo != null) {
            if ("white".equals(key)) excl.addAll(dsInfo.white);
            else excl.addAll(dsInfo.push);
        }
        it.putStringArrayListExtra("exclude", excl);
        startActivityForResult(it, "white".equals(key) ? REQ_PICKER_DS_WHITE : REQ_PICKER_DS_PUSH);
    }

    private void setDsEnabled(final boolean on) {
        if (dsBusy) {
            setDsSwitchSilently(!on);
            return;
        }
        if (!info.present) {
            setDsSwitchSilently(!on);
            toast("未检测到 EG_SC 模块");
            return;
        }
        dsBusy = true;
        applyDsUi();
        runBg(new Runnable() {
            @Override
            public void run() {
                final boolean ok = DeepSleep.setEnable(on);
                final DeepSleep.Info ni = DeepSleep.get();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        dsBusy = false;
                        dsInfo = ni;
                        dsLoaded = true;
                        applyDsUi();
                        if (!ok) toast((on ? "开启" : "关闭") + "深度睡眠失败");
                        else toast(on ? "已开启深度睡眠" : "已关闭深度睡眠并还原");
                        if (ok) {
                            ui.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    if (tab == 2 && miscView == MISC_DEEPSLEEP) refreshDeepSleepAsync();
                                }
                            }, 1200);
                        }
                    }
                });
            }
        });
    }

    private void addDsEntry(final String key, final String pkg) {
        if (dsBusy || pkg == null || pkg.isEmpty()) return;
        dsBusy = true;
        applyDsUi();
        runBg(new Runnable() {
            @Override
            public void run() {
                final boolean ok = DeepSleep.add(key, pkg);
                final DeepSleep.Info ni = DeepSleep.get();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        dsBusy = false;
                        dsInfo = ni;
                        applyDsUi();
                        if (!ok) toast("添加失败");
                        else toast("已加入" + ("white".equals(key) ? " Doze 白名单：" : "推送白名单：")
                                + Apps.labelOf(MainActivity.this, pkg));
                    }
                });
            }
        });
    }

    private void delDsEntry(final String key, final String pkg) {
        if (dsBusy) return;
        dsBusy = true;
        applyDsUi();
        runBg(new Runnable() {
            @Override
            public void run() {
                final boolean ok = DeepSleep.del(key, pkg);
                final DeepSleep.Info ni = DeepSleep.get();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        dsBusy = false;
                        dsInfo = ni;
                        applyDsUi();
                        if (!ok) toast("移除失败");
                        else toast("已移除：" + Apps.labelOf(MainActivity.this, pkg));
                    }
                });
            }
        });
    }

    // ==================== 权限页（杂项 → 权限） ====================

    private void bindPerms() {
        setUsageVal = (TextView) pagePerms.findViewById(R.id.set_usage_val);
        setNotifVal = (TextView) pagePerms.findViewById(R.id.set_notif_val);
        setBattVal = (TextView) pagePerms.findViewById(R.id.set_batt_val);
        setAppsVal = (TextView) pagePerms.findViewById(R.id.set_apps_val);
        setKeepVal = (TextView) pagePerms.findViewById(R.id.set_keep_val);
        keepSwitch = (Switch) pagePerms.findViewById(R.id.set_keep_switch);
        hideSwitch = (Switch) pagePerms.findViewById(R.id.set_hide_switch);

        pagePerms.findViewById(R.id.perm_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMiscPage(MISC_HOME);
            }
        });
        pagePerms.findViewById(R.id.set_usage_row).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Perms.openUsageSettings(MainActivity.this);
            }
        });
        pagePerms.findViewById(R.id.set_notif_row).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openNotifSettings();
            }
        });
        pagePerms.findViewById(R.id.set_apps_row).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Perms.openAppDetails(MainActivity.this);
            }
        });
        pagePerms.findViewById(R.id.set_batt_row).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Perms.openBatterySettings(MainActivity.this);
            }
        });
        pagePerms.findViewById(R.id.set_keep_row).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (keepSwitch == null) return;
                keepSwitch.setChecked(!keepSwitch.isChecked());
            }
        });
        pagePerms.findViewById(R.id.set_hide_row).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (hideSwitch == null) return;
                hideSwitch.setChecked(!hideSwitch.isChecked());
            }
        });
        if (keepSwitch != null) {
            keepSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                    if (suppressKeep) return;
                    if (isChecked) enableKeepAlive();
                    else disableKeepAlive();
                }
            });
        }
        if (hideSwitch != null) {
            hideSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                    if (suppressHide) return;
                    Recents.set(MainActivity.this, isChecked);
                    toast(isChecked ? "已从最近任务中隐藏本应用" : "已恢复显示在最近任务中");
                }
            });
        }
    }

    // ==================== 杂项页绑定（关于 / 赞助 / 权限入口） ====================

    private void bindSettings() {
        setModuleVal = (TextView) pageMisc.findViewById(R.id.set_module_val);
        setSocVal = (TextView) pageMisc.findViewById(R.id.set_soc_val);
        setVariantVal = (TextView) pageMisc.findViewById(R.id.set_variant_val);
        setBaseVal = (TextView) pageMisc.findViewById(R.id.set_base_val);
        setServiceVal = (TextView) pageMisc.findViewById(R.id.set_service_val);
        setAppliedVal = (TextView) pageMisc.findViewById(R.id.set_applied_val);
        setThemeDark = (TextView) pageMisc.findViewById(R.id.set_theme_dark);
        setThemeLight = (TextView) pageMisc.findViewById(R.id.set_theme_light);
        setThemeDark.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTheme(true);
            }
        });
        setThemeLight.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTheme(false);
            }
        });

        // 赞助支持（杂项页最底）
        pageMisc.findViewById(R.id.set_sponsor_btn).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSponsorChoose();
            }
        });

        pageMisc.findViewById(R.id.set_about_row).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAboutDialog();
            }
        });
    }

    // ==================== 关于 ====================

    private void showAboutDialog() {
        new AlertDialog.Builder(this)
                .setTitle("关于")
                .setItems(new String[]{"加入 QQ 群", "作者酷安主页"}, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        openExternal(which == 0 ? QQ_GROUP_URL : COOLAPK_URL);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void openExternal(String url) {
        try {
            Intent it = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(it);
        } catch (Exception e) {
            toast("未找到可打开该链接的应用");
        }
    }

    // ==================== 后台保活 / 后台隐藏 ====================

    /** 开启无障碍保护：只写入开关文件，激活、检测与自愈由模块守护 egsc_guard.sh 负责 */
    private void enableKeepAlive() {
        Store.setKeepAliveEditing(this, 0L);
        KeepAlive.markWanted(this, true);
        toast("无障碍保护已开启 · 由模块守护自动激活与维护");
        refreshKeepAlive();
        // 守护每几秒轮询一次，稍后刷新状态文案
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                refreshKeepAlive();
            }
        }, 3000L);
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                refreshKeepAlive();
            }
        }, 8000L);
    }

    /** 关闭无障碍保护：删除开关文件，由模块守护把服务从系统列表移除并待命 */
    private void disableKeepAlive() {
        Store.setKeepAliveEditing(this, System.currentTimeMillis());
        KeepAlive.markWanted(this, false);
        toast("无障碍保护已关闭");
        refreshKeepAlive();
    }

    /** 刷新无障碍保护状态；开关以 App 记录为准，状态读取自模块守护写出的 keepalive.state */
    private void refreshKeepAlive() {
        if (setKeepVal == null) return;
        final boolean wanted = Store.isKeepAliveWanted(this);
        if (!wanted) {
            setKeepVal.setText("未开启");
            setKeepVal.setTextColor(getColor(R.color.sub));
        } else {
            setKeepVal.setText("已开启 · 守护接管中");
            setKeepVal.setTextColor(getColor(R.color.amber));
            KeepAlive.queryState(new KeepAlive.StateCallback() {
                @Override
                public void done(String state) {
                    if (isFinishing() || isDestroyed()) return;
                    if (!Store.isKeepAliveWanted(MainActivity.this)) return;
                    if (KeepAlive.STATE_OK.equals(state)) {
                        setKeepVal.setText("已开启 · 已激活");
                        setKeepVal.setTextColor(getColor(R.color.green));
                    } else if (KeepAlive.STATE_FIX.equals(state) || KeepAlive.STATE_FAULT.equals(state)) {
                        setKeepVal.setText("已开启 · 守护修复中");
                        setKeepVal.setTextColor(getColor(R.color.amber));
                    } else if (KeepAlive.STATE_OFF.equals(state) || KeepAlive.STATE_NOAPP.equals(state)) {
                        setKeepVal.setText("已开启 · 等待守护");
                        setKeepVal.setTextColor(getColor(R.color.amber));
                    }
                }
            });
        }
        if (keepSwitch != null && keepSwitch.isChecked() != wanted) {
            suppressKeep = true;
            keepSwitch.setChecked(wanted);
            suppressKeep = false;
        }

        boolean hide = Store.isHideRecents(this);
        if (hideSwitch != null && hideSwitch.isChecked() != hide) {
            suppressHide = true;
            hideSwitch.setChecked(hide);
            suppressHide = false;
        }
    }

    /** 从最近任务列表隐藏 / 恢复本应用卡片（AppTask.setExcludeFromRecents） */
    private void applyRecentsVisibility() {
        Recents.apply(this);
    }

    // ==================== 赞助 ====================

    private void showSponsorChoose() {
        new AlertDialog.Builder(this)
                .setTitle("选择赞助方式")
                .setItems(new String[]{"支付宝", "微信支付"}, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        showSponsorQr(which);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showSponsorQr(final int which) {
        View content = getLayoutInflater().inflate(R.layout.dialog_sponsor_qr, null);
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(content);

        TextView title = (TextView) content.findViewById(R.id.sponsor_title);
        ImageView qr = (ImageView) content.findViewById(R.id.sponsor_qr);
        title.setText(which == 0 ? "支付宝收款码" : "微信收款码");
        qr.setImageResource(which == 0 ? R.drawable.qr_alipay : R.drawable.qr_wechat);

        content.findViewById(R.id.sponsor_close).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        content.findViewById(R.id.sponsor_save).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveQrToGallery(which);
            }
        });

        dialog.show();
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(0x00000000));
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.92f);
            win.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 把收款码保存到系统相册 Pictures/EG_SC（Android 10+ 媒体库，无需存储权限） */
    private void saveQrToGallery(final int which) {
        runBg(new Runnable() {
            @Override
            public void run() {
                final int res = which == 0 ? R.drawable.qr_alipay : R.drawable.qr_wechat;
                final boolean jpeg = which == 0;
                String name = "EG_SC_" + (jpeg ? "alipay" : "wechat") + "_"
                        + System.currentTimeMillis() + (jpeg ? ".jpg" : ".png");
                Bitmap bmp;
                try {
                    bmp = BitmapFactory.decodeResource(getResources(), res);
                } catch (Exception e) {
                    bmp = null;
                }
                if (bmp == null) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast("读取图片失败");
                        }
                    });
                    return;
                }
                OutputStream os = null;
                try {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                    cv.put(MediaStore.Images.Media.MIME_TYPE, jpeg ? "image/jpeg" : "image/png");
                    cv.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/EG_SC");
                    Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                    if (uri == null) throw new Exception("无法创建文件");
                    os = getContentResolver().openOutputStream(uri);
                    if (os == null) throw new Exception("无法写入文件");
                    if (jpeg) bmp.compress(Bitmap.CompressFormat.JPEG, 95, os);
                    else bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
                    os.flush();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast("已保存到相册 Pictures/EG_SC");
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast("保存失败：" + e.getMessage());
                        }
                    });
                } finally {
                    try {
                        if (os != null) os.close();
                    } catch (Exception ignored) {
                    }
                    bmp.recycle();
                }
            }
        });
    }

    private void refreshSettings() {
        if (setModuleVal == null) return;
        if (!info.present) {
            setModuleVal.setText("未检测到模块");
            setModuleVal.setTextColor(getColor(R.color.red));
        } else if (info.disabled) {
            setModuleVal.setText("已安装 · 被禁用");
            setModuleVal.setTextColor(getColor(R.color.amber));
        } else {
            setModuleVal.setText(rootOk ? "已连接 · Root 正常" : "已连接 · 未授予 Root");
            setModuleVal.setTextColor(getColor(rootOk ? R.color.green : R.color.amber));
        }
        setSocVal.setText(info.soc == null || info.soc.isEmpty() ? "—" : info.soc);
        setVariantVal.setText(info.variant);
        setBaseVal.setText(Store.baseName(info.base) + " · 可切换");

        boolean usage = Perms.hasUsageAccess(this);
        setUsageVal.setText(usage ? "已授权" : "未授权");
        setUsageVal.setTextColor(getColor(usage ? R.color.green : R.color.amber));

        boolean notif = Perms.notificationsEnabled(this);
        setNotifVal.setText(notif ? "已开启" : "未开启");
        setNotifVal.setTextColor(getColor(notif ? R.color.green : R.color.amber));

        boolean batt = Perms.ignoringBattery(this);
        setBattVal.setText(batt ? "已忽略" : "未设置");
        setBattVal.setTextColor(getColor(batt ? R.color.green : R.color.sub));

        if (setAppsVal != null) {
            boolean apps = Perms.hasAppListAccess(this);
            setAppsVal.setText(apps ? "已授权" : "未授权");
            setAppsVal.setTextColor(getColor(apps ? R.color.green : R.color.amber));
        }

        boolean third = Store.isThirdPartyTakeover(this);
        if (third) {
            setServiceVal.setText("第三方接管中");
            setServiceVal.setTextColor(getColor(R.color.amber));
        } else {
            setServiceVal.setText(AutoSwitchService.RUNNING ? "运行中" : "已开启");
            setServiceVal.setTextColor(getColor(R.color.green));
        }

        String applied = Store.getApplied(this);
        String app = Store.getAppliedApp(this);
        String appliedProfile = Store.getAppliedProfile(this);
        StringBuilder sb = new StringBuilder();
        sb.append("最近应用：");
        if ("game".equals(appliedProfile)) sb.append("游戏配置 · ");
        sb.append(Store.modeName(appliedProfile, info.base, applied));
        if (!app.isEmpty()) sb.append(" · ").append(appLabel(app));
        sb.append("\n当前配置：").append(info.variant);
        sb.append("\n接管方式：").append(third ? "第三方（Scene 等）" : "本 App");
        sb.append("\nRoot：").append(rootOk ? "正常" : "未检测到");
        if (suPath != null && !suPath.isEmpty()) sb.append("（su = ").append(suPath).append("）");
        setAppliedVal.setText(sb.toString());
        refreshKeepAlive();
        refreshThemeToggle();
    }

    // ==================== 深色 / 浅色模式 ====================

    private void refreshThemeToggle() {
        if (setThemeDark == null) return;
        boolean dark = Store.isDarkTheme(this);
        setThemeDark.setBackgroundResource(dark ? R.drawable.bg_seg_on : android.R.color.transparent);
        setThemeDark.setTextColor(getColor(dark ? R.color.accent : R.color.sub));
        setThemeLight.setBackgroundResource(!dark ? R.drawable.bg_seg_on : android.R.color.transparent);
        setThemeLight.setTextColor(getColor(!dark ? R.color.accent : R.color.sub));
    }

    private void switchTheme(boolean dark) {
        if (Store.isDarkTheme(this) == dark) return;
        Store.setDarkTheme(this, dark);
        recreate();
    }

    // ==================== 权限与系统设置 ====================

    private void openNotifSettings() {
        if (Perms.openNotifSettings(this)) return;
        requestNotifIfNeeded();
    }

    void requestNotifIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refreshSettings();
    }

    // ==================== 液态玻璃底栏背景 ====================

    private void scheduleNavBackdrop() {
        if (navCapturingBackdrop || navCapturePending || nav == null || navRoot == null || container == null) return;
        navCapturePending = true;
        nav.postDelayed(navCaptureRunnable, 1);
    }

    /**
     * 只截取底栏所在的那一条区域（半分辨率），供 Glasmio 玻璃折射/模糊采样。
     * 玻璃只覆盖底部一小块，没必要每次重绘整屏；截整屏既慢（主线程卡顿会让底栏附近
     * 跟着一抽一抽），又会因为截图滞后在玻璃外露出旧画面。
     */
    private void captureNavBackdrop() {
        if (navRoot == null || container == null || nav == null) return;
        int w = navRoot.getWidth();
        int h = navRoot.getHeight();
        if (w <= 0 || h <= 0) return;
        int navTop = Math.max(0, nav.getTop());
        int navH = nav.getHeight();
        if (navH <= 0 || navTop + navH > h) navH = h - navTop;
        if (navH <= 0) return;
        int bw = Math.max(2, w / 2);
        int bh = Math.max(2, navH / 2);
        int next = navBackdropIndex ^ 1;
        Bitmap target = navBackdropBuffers[next];
        if (target == null || target.getWidth() != bw || target.getHeight() != bh) {
            target = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            navBackdropBuffers[next] = target;
        }
        Canvas canvas = new Canvas(target);
        canvas.scale(bw / (float) w, bh / (float) navH);
        canvas.drawColor(getColor(R.color.bg));
        canvas.translate(0f, -navTop);
        navCapturingBackdrop = true;
        try {
            container.draw(canvas);
        } finally {
            navCapturingBackdrop = false;
        }
        navBackdropIndex = next;
        NavBridge.setBackdrop(target, w, navH, 0f);
    }

    // ==================== 系统栏 / Miuix 底栏适配 ====================

    /** 沉浸式：状态栏 / 导航栏透明，页面内容避让系统栏，底栏贴底并避让系统导航栏 */
    private void setupEdgeToEdge() {
        Window w = getWindow();
        w.setStatusBarColor(0);
        w.setNavigationBarColor(0);
        w.setDecorFitsSystemWindows(false);
        WindowInsetsController ctrl = w.getInsetsController();
        if (ctrl != null) {
            int flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            // 浅色主题用深色图标；深色主题用浅色图标
            boolean dark = Ui.isDark(this);
            ctrl.setSystemBarsAppearance(dark ? 0 : flags, flags);
        }
        final View root = findViewById(R.id.root);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                // 页面内容避开状态栏与系统导航栏（手势条 / 三键栏）
                if (container.getPaddingTop() != bars.top || container.getPaddingBottom() != bars.bottom) {
                    container.setPadding(0, bars.top, 0, bars.bottom);
                }
                if (rootGate != null) {
                    rootGate.setPadding(0, bars.top, 0, bars.bottom);
                }
                // 液态玻璃悬浮底栏：底部扩展系统导航栏高度，玻璃胶囊悬浮在安全区上方
                NavBridge.setBottomInset(bars.bottom);
                ViewGroup.LayoutParams lp = nav.getLayoutParams();
                if (lp != null) {
                    int targetH = Ui.dp(MainActivity.this, 94) + bars.bottom;
                    if (lp.height != targetH) {
                        lp.height = targetH;
                        nav.setLayoutParams(lp);
                    }
                }
                return insets;
            }
        });
    }

    // ==================== 耗电统计 ====================

    private void bindPower() {
        powerScroll = (ScrollView) pagePower.findViewById(R.id.power_scroll);
        powerHistoryPanel = (LinearLayout) pagePower.findViewById(R.id.power_history_panel);
        powerHistoryList = (LinearLayout) pagePower.findViewById(R.id.power_history_list);
        powerHistoryEmpty = (TextView) pagePower.findViewById(R.id.power_history_empty);
        powerTitle = (TextView) pagePower.findViewById(R.id.power_title);
        powerBack = (ImageView) pagePower.findViewById(R.id.power_back);
        powerHistoryBtn = (ImageView) pagePower.findViewById(R.id.power_history_btn);
        powerDeleteBtn = (ImageView) pagePower.findViewById(R.id.power_delete_btn);
        powerHistoryBack = (ImageView) pagePower.findViewById(R.id.power_history_back);
        powerUseLevel = (TextView) pagePower.findViewById(R.id.power_use_level);
        powerChart = (PowerChartView) pagePower.findViewById(R.id.power_chart);
        powerRecRange = (TextView) pagePower.findViewById(R.id.power_rec_range);
        powerRecScreenTime = (TextView) pagePower.findViewById(R.id.power_rec_screen_time);
        powerRecScreenVal = (TextView) pagePower.findViewById(R.id.power_rec_screen_val);
        powerRecOffTime = (TextView) pagePower.findViewById(R.id.power_rec_off_time);
        powerRecOffVal = (TextView) pagePower.findViewById(R.id.power_rec_off_val);
        powerPwAll = (TextView) pagePower.findViewById(R.id.power_pw_all);
        powerPwScreen = (TextView) pagePower.findViewById(R.id.power_pw_screen);
        powerPwOff = (TextView) pagePower.findViewById(R.id.power_pw_off);
        powerDualSwitch = (IosSwitch) pagePower.findViewById(R.id.power_dual_switch);
        powerDualLabel = (TextView) pagePower.findViewById(R.id.power_dual_label);
        powerGroupGameHeader = pagePower.findViewById(R.id.power_group_game_header);
        powerGroupGamePower = (TextView) pagePower.findViewById(R.id.power_group_game_power);
        powerGroupGameDur = (TextView) pagePower.findViewById(R.id.power_group_game_dur);
        powerGroupGameArrow = (ImageView) pagePower.findViewById(R.id.power_group_game_arrow);
        powerGroupGameList = (LinearLayout) pagePower.findViewById(R.id.power_group_game_list);
        powerGroupAppsHeader = pagePower.findViewById(R.id.power_group_apps_header);
        powerGroupAppsPower = (TextView) pagePower.findViewById(R.id.power_group_apps_power);
        powerGroupAppsDur = (TextView) pagePower.findViewById(R.id.power_group_apps_dur);
        powerGroupAppsArrow = (ImageView) pagePower.findViewById(R.id.power_group_apps_arrow);
        powerGroupAppsList = (LinearLayout) pagePower.findViewById(R.id.power_group_apps_list);
        powerAppsEmpty = (TextView) pagePower.findViewById(R.id.power_apps_empty);

        powerBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                navigatePowerBack();
            }
        });
        powerHistoryBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPowerLive();
            }
        });
        powerHistoryBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPowerHistory();
            }
        });
        powerDeleteBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onPowerDeleteClicked();
            }
        });
        powerDualSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                if (powerDualUpdating) return;
                Store.setPowerDualMode(MainActivity.this,
                        isChecked ? BatteryReader.DUAL_DOUBLE : BatteryReader.DUAL_SINGLE);
                lastPowerDetailKey = "";
                updatePowerDualChip();
                toast(isChecked ? "双电芯计算：开启（电流 ×2）" : "双电芯计算：关闭（单电芯）");
                refreshPowerAsync();
                ui.removeCallbacks(powerTicker);
                ui.post(powerTicker);
            }
        });
        powerGroupGameHeader.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                powerGameExpanded = !powerGameExpanded;
                applyPowerGroupState();
            }
        });
        powerGroupAppsHeader.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                powerAppsExpanded = !powerAppsExpanded;
                applyPowerGroupState();
            }
        });
        updatePowerDualChip();
        applyPowerGroupState();
    }

    /** 进入耗电页签时回到实时页面并开始刷新 */
    private void onPowerTabResume() {
        if (powerView != POWER_VIEW_LIVE) showPowerLive(false);
        else applyPowerViewState();
        updatePowerDualChip();
        // 进入耗电页立即从模块守护采样文件增量同步一次（采样本身由守护 EG_D 独立进行）
        runBg(new Runnable() {
            @Override
            public void run() {
                try {
                    PowerStats.syncFromDaemon(MainActivity.this, true);
                } catch (Exception ignored) {
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        refreshPowerAsync();
                    }
                });
            }
        });
        refreshPowerAsync();
        ui.removeCallbacks(powerTicker);
        ui.post(powerTicker);
    }

    private void updatePowerDualChip() {
        if (powerDualSwitch == null) return;
        boolean on = Store.getPowerDualMode(this) == BatteryReader.DUAL_DOUBLE;
        if (powerDualLabel != null) powerDualLabel.setText(on ? "双电芯" : "单电芯");
        if (powerDualSwitch.isChecked() == on) return;
        powerDualUpdating = true;
        powerDualSwitch.setChecked(on);
        powerDualUpdating = false;
    }

    private void applyPowerGroupState() {
        if (powerGroupGameArrow != null) {
            powerGroupGameArrow.setRotation(powerGameExpanded ? 90f : 0f);
            powerGroupGameList.setVisibility(powerGameExpanded ? View.VISIBLE : View.GONE);
        }
        if (powerGroupAppsArrow != null) {
            powerGroupAppsArrow.setRotation(powerAppsExpanded ? 90f : 0f);
            powerGroupAppsList.setVisibility(powerAppsExpanded ? View.VISIBLE : View.GONE);
            powerAppsEmpty.setVisibility(powerAppsExpanded
                    && powerGroupAppsList.getChildCount() == 0 ? View.VISIBLE : View.GONE);
        }
    }

    private void applyPowerViewState() {
        boolean live = powerView == POWER_VIEW_LIVE;
        boolean history = powerView == POWER_VIEW_HISTORY;
        powerScroll.setVisibility(history ? View.GONE : View.VISIBLE);
        powerHistoryPanel.setVisibility(history ? View.VISIBLE : View.GONE);
        powerBack.setVisibility(View.VISIBLE);
        powerHistoryBtn.setVisibility(history ? View.GONE : View.VISIBLE);
        powerDeleteBtn.setVisibility(history ? View.GONE : View.VISIBLE);
        if (live) powerTitle.setText("耗电统计");
        else if (powerView == POWER_VIEW_SESSION) powerTitle.setText(fmtDateTime(powerViewSession));
    }

    private void showPowerLive() {
        showPowerLive(true);
    }

    private void showPowerLive(boolean refresh) {
        powerView = POWER_VIEW_LIVE;
        powerViewSession = 0L;
        lastPowerDetailKey = "";
        applyPowerViewState();
        updatePowerDualChip();
        if (refresh) refreshPowerAsync();
        ui.removeCallbacks(powerTicker);
        ui.post(powerTicker);
    }

    private void showPowerHistory() {
        powerView = POWER_VIEW_HISTORY;
        lastPowerHistoryKey = "";
        applyPowerViewState();
        ui.removeCallbacks(powerTicker);
        refreshPowerAsync();
    }

    private void openPowerSession(long session) {
        powerView = POWER_VIEW_SESSION;
        powerViewSession = session;
        lastPowerDetailKey = "";
        applyPowerViewState();
        ui.removeCallbacks(powerTicker);
        refreshPowerAsync();
    }

    private void navigatePowerBack() {
        if (powerView == POWER_VIEW_SESSION) showPowerHistory();
        else if (powerView == POWER_VIEW_HISTORY) showPowerLive();
        else showMiscPage(MISC_HOME);
    }

    private void onPowerDeleteClicked() {
        if (powerView == POWER_VIEW_LIVE) {
            new AlertDialog.Builder(this)
                    .setTitle("重置统计")
                    .setMessage("将开始新的统计周期，当前数据会保留在历史记录中。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("重置", new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface dialog, int which) {
                            PowerStats.resetSession(MainActivity.this);
                            lastPowerDetailKey = "";
                            toast("已开始新的统计周期");
                            refreshPowerAsync();
                        }
                    }).show();
        } else if (powerView == POWER_VIEW_SESSION) {
            final long s = powerViewSession;
            new AlertDialog.Builder(this)
                    .setTitle("删除记录")
                    .setMessage("确定删除 " + fmtDateTime(s) + " 这条耗电记录？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除", new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface dialog, int which) {
                            PowerStats.deleteSession(MainActivity.this, s);
                            if (s == Store.getPowerSession(MainActivity.this)) {
                                PowerStats.resetSession(MainActivity.this);
                            }
                            toast("已删除该条记录");
                            showPowerHistory();
                        }
                    }).show();
        }
    }

    private void refreshPowerAsync() {
        if (powerBusy) return;
        powerBusy = true;
        final int view = powerView;
        final long vs = powerViewSession;
        runBg(new Runnable() {
            @Override
            public void run() {
                try {
                    // 顺带增量导入守护新样本（内部 5 秒节流，开销低）
                    PowerStats.syncFromDaemon(MainActivity.this, false);
                    if (view == POWER_VIEW_HISTORY) {
                        final List<PowerStats.SessionInfo> list = PowerStats.sessions(MainActivity.this);
                        final long cur = Store.getPowerSession(MainActivity.this);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                powerBusy = false;
                                if (isFinishing() || isDestroyed()) return;
                                if (powerView != POWER_VIEW_HISTORY) return;
                                renderPowerHistory(list, cur);
                            }
                        });
                        return;
                    }
                    final long session = view == POWER_VIEW_SESSION ? vs
                            : Store.getPowerSession(MainActivity.this);
                    final BatteryReader.Snapshot snap = BatteryReader.read(MainActivity.this);
                    final PowerStats.Summary sum = session > 0
                            ? PowerStats.summary(MainActivity.this, session) : new PowerStats.Summary();
                    final List<PowerStats.AppRow> rows = session > 0
                            ? PowerStats.apps(MainActivity.this, session) : new ArrayList<PowerStats.AppRow>();
                    final List<PowerStats.Point> pts = session > 0
                            ? PowerStats.timeline(MainActivity.this, session) : new ArrayList<PowerStats.Point>();
                    final Map<String, Drawable> icons = new HashMap<>();
                    for (PowerStats.AppRow r : rows) {
                        Drawable d = loadPowerIcon(r.pkg);
                        if (d != null) icons.put(r.pkg, d);
                    }
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            powerBusy = false;
                            if (isFinishing() || isDestroyed()) return;
                            if (powerView != view) return;
                            if (view == POWER_VIEW_SESSION && powerViewSession != vs) return;
                            updatePowerDetail(view == POWER_VIEW_LIVE, session, snap, sum, rows, pts, icons);
                        }
                    });
                } catch (Throwable t) {
                    powerBusy = false;
                }
            }
        });
    }

    private Drawable loadPowerIcon(String pkg) {
        if (pkg == null || pkg.isEmpty() || "unknown".equals(pkg)) return null;
        synchronized (powerIconCache) {
            if (powerIconCache.containsKey(pkg)) return powerIconCache.get(pkg);
        }
        Drawable d = null;
        try {
            d = getPackageManager().getApplicationIcon(pkg);
        } catch (Exception ignored) {
        }
        synchronized (powerIconCache) {
            powerIconCache.put(pkg, d);
        }
        return d;
    }

    private void updatePowerDetail(boolean live, long session, BatteryReader.Snapshot snap,
                                   PowerStats.Summary sum, List<PowerStats.AppRow> rows,
                                   List<PowerStats.Point> pts, Map<String, Drawable> icons) {
        if (powerChart == null) return;

        int level = live && snap.level >= 0 ? snap.level : sum.endLevel;

        // 放电记录（参考 BatteryRecorder）：时间段 + 亮屏/息屏时长、电量 Wh 与掉电占比
        String rangeText = "—";
        if (sum.startTs > 0 && sum.endTs >= sum.startTs && sum.samples > 0) {
            SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.getDefault());
            long durSec = Math.max(0, (sum.endTs - sum.startTs) / 1000);
            rangeText = hm.format(new Date(sum.startTs)) + " - " + hm.format(new Date(sum.endTs))
                    + " (" + fmtDurShort(durSec) + ")";
        }
        String scrTimeText = sum.samples > 0 ? "(" + fmtDurShort(sum.screenSec) + ")" : "(—)";
        String offTimeText = sum.samples > 0 ? "(" + fmtDurShort(sum.idleSec) + ")" : "(—)";
        String scrValText = sum.samples > 0
                ? String.format(Locale.US, "%.3fWh (%d%%)", sum.screenWh, sum.screenDropPct)
                : "--Wh (—%)";
        String offValText = sum.samples > 0
                ? String.format(Locale.US, "%.3fWh (%d%%)", sum.offWh, sum.offDropPct)
                : "--Wh (—%)";
        // 功耗（参考 BatteryRecorder）：全局平均 = 总放电电量 / 总放电时长；亮屏/息屏各自 电量 / 对应时长
        String pwAllText = "--W";
        if (sum.dischargeSec > 0 && sum.wh > 0) {
            pwAllText = String.format(Locale.US, "%.2fW", sum.wh / (sum.dischargeSec / 3600.0));
        }
        String pwScrText = "--W";
        if (sum.screenSec > 0) {
            double w = sum.screenWh > 0 ? sum.screenWh / (sum.screenSec / 3600.0) : sum.screenAvgWatts;
            if (w > 0) pwScrText = String.format(Locale.US, "%.2fW", w);
        }
        String pwOffText = "--W";
        if (sum.idleSec > 0) {
            double w = sum.offWh / (sum.idleSec / 3600.0);
            pwOffText = String.format(Locale.US, "%.2fW", w);
        }

        StringBuilder key = new StringBuilder();
        key.append(live ? "L" : "H").append(session)
                .append('|').append(level)
                .append('|').append(sum.samples)
                .append('|').append(pts.isEmpty() ? 0 : pts.get(pts.size() - 1).ts)
                .append('|').append(sum.screenSec)
                .append('|').append(sum.idleSec)
                .append('|').append(sum.startTs).append('|').append(sum.endTs)
                .append('|').append(Math.round(sum.screenWh * 1000))
                .append('|').append(Math.round(sum.offWh * 1000))
                .append('|').append(sum.screenDropPct).append('|').append(sum.offDropPct)
                .append('|').append(sum.dischargeSec).append('|').append(Math.round(sum.wh * 1000))
                .append('|').append(Math.round(sum.avgWatts * 100))
                .append('|').append(pwAllText).append('|').append(pwScrText).append('|').append(pwOffText)
                .append('|').append(powerGameExpanded ? 1 : 0).append(powerAppsExpanded ? 1 : 0);
        for (PowerStats.AppRow r : rows) {
            key.append(';').append(r.pkg).append(',').append(r.sec / 5)
                    .append(',').append(Math.round(r.watts * 100))
                    .append(',').append(Double.isNaN(r.avgTempC) ? -1 : Math.round(r.avgTempC))
                    .append(',').append(Double.isNaN(r.maxTempC) ? -1 : Math.round(r.maxTempC))
                    .append(',').append(r.game ? 1 : 0);
        }
        String k = key.toString();
        if (k.equals(lastPowerDetailKey)) return;
        lastPowerDetailKey = k;

        powerUseLevel.setText(level >= 0 ? level + "%" : "—");

        powerRecRange.setText(rangeText);
        powerRecScreenTime.setText(scrTimeText);
        powerRecScreenVal.setText(scrValText);
        powerRecOffTime.setText(offTimeText);
        powerRecOffVal.setText(offValText);
        powerPwAll.setText(pwAllText);
        powerPwScreen.setText(pwScrText);
        powerPwOff.setText(pwOffText);
        powerChart.setData(pts);

        List<PowerStats.AppRow> gameRows = new ArrayList<>();
        List<PowerStats.AppRow> appRows = new ArrayList<>();
        for (PowerStats.AppRow r : rows) {
            if (r.game) gameRows.add(r);
            else appRows.add(r);
        }
        renderPowerGroup(gameRows, powerGroupGameList, powerGroupGamePower, powerGroupGameDur, icons);
        renderPowerGroup(appRows, powerGroupAppsList, powerGroupAppsPower, powerGroupAppsDur, icons);
        powerAppsEmpty.setVisibility(rows.isEmpty() && powerAppsExpanded ? View.VISIBLE : View.GONE);
    }

    private void renderPowerGroup(List<PowerStats.AppRow> list, LinearLayout container,
                                  TextView powerTv, TextView durTv, Map<String, Drawable> icons) {
        if (container == null) return;
        container.removeAllViews();
        if (list == null || list.isEmpty()) {
            powerTv.setText("--W");
            durTv.setText("0");
            return;
        }
        long secSum = 0;
        double wSum = 0;
        for (PowerStats.AppRow r : list) {
            secSum += r.sec;
            wSum += r.watts * r.sec;
        }
        double avgW = secSum > 0 ? wSum / secSum : 0;
        powerTv.setText(avgW > 0 ? String.format(Locale.US, "%.2fW", avgW) : "--W");
        durTv.setText(fmtDurShort(secSum));

        int n = list.size();
        for (int i = 0; i < n; i++) {
            PowerStats.AppRow r = list.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = Ui.dp(this, i == 0 ? 10 : 14);
            row.setLayoutParams(rlp);

            ImageView iv = new ImageView(this);
            int isz = Ui.dp(this, 38);
            iv.setLayoutParams(new LinearLayout.LayoutParams(isz, isz));
            Drawable d = icons == null ? null : icons.get(r.pkg);
            if (d != null) iv.setImageDrawable(d);
            else iv.setImageResource(R.mipmap.ic_launcher);
            row.addView(iv);

            LinearLayout mid = new LinearLayout(this);
            mid.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            mlp.leftMargin = Ui.dp(this, 12);
            mid.setLayoutParams(mlp);

            TextView name = new TextView(this);
            name.setText(r.label == null || r.label.isEmpty() ? r.pkg : r.label);
            name.setTextColor(getColor(R.color.text));
            name.setTextSize(15f);
            name.setTypeface(null, Typeface.BOLD);
            name.setMaxLines(1);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            mid.addView(name);

            StringBuilder sb = new StringBuilder("AVG: ");
            sb.append(r.watts > 0 ? String.format(Locale.US, "%.2fW", r.watts) : "--W");
            if (!Double.isNaN(r.avgTempC) && r.avgTempC > 0) {
                sb.append(String.format(Locale.US, ", %.0f°C", r.avgTempC));
            }
            if (!Double.isNaN(r.maxTempC) && r.maxTempC > 0) {
                sb.append("   MAX: ").append(String.format(Locale.US, "%.0f°C", r.maxTempC));
            }
            TextView sub = new TextView(this);
            sub.setText(sb.toString());
            sub.setTextColor(getColor(R.color.sub));
            sub.setTextSize(12f);
            sub.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            mid.addView(sub);
            row.addView(mid);

            TextView dur = new TextView(this);
            dur.setText(fmtDurShort(r.sec));
            dur.setTextColor(getColor(R.color.text));
            dur.setTextSize(13f);
            dur.setTypeface(null, Typeface.BOLD);
            dur.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(dur);

            container.addView(row);
        }
    }

    private void renderPowerHistory(List<PowerStats.SessionInfo> list, long currentSession) {
        if (powerHistoryList == null) return;
        StringBuilder key = new StringBuilder();
        key.append(list.size()).append('|').append(currentSession);
        for (PowerStats.SessionInfo si : list) {
            key.append(';').append(si.session).append(',').append(si.sec / 5)
                    .append(',').append(Math.round(si.avgWatts * 100))
                    .append(',').append(Math.round(si.mah * 10));
        }
        String k = key.toString();
        if (k.equals(lastPowerHistoryKey)) return;
        lastPowerHistoryKey = k;

        powerHistoryList.removeAllViews();
        powerHistoryEmpty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);

        SimpleDateFormat dayFmt = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
        SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        int n = Math.min(list.size(), 40);
        for (int i = 0; i < n; i++) {
            final PowerStats.SessionInfo si = list.get(i);
            final boolean isCurrent = si.session == currentSession;

            GlassCard card = new GlassCard(this);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.topMargin = Ui.dp(this, 10);
            card.setLayoutParams(clp);
            int padH = Ui.dp(this, 14), padV = Ui.dp(this, 13);
            card.setPadding(padH, padV, padH, padV);
            card.setClickable(true);
            card.setFocusable(true);

            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            TextView title = new TextView(this);
            String range = dayFmt.format(new Date(si.startTs))
                    + (si.endTs - si.startTs > 12 * 3600 * 1000L
                    ? " → " + dayFmt.format(new Date(si.endTs)) : "");
            title.setText(range);
            title.setTextColor(getColor(R.color.text));
            title.setTextSize(15f);
            title.setTypeface(null, Typeface.BOLD);
            title.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(title);

            if (isCurrent) {
                TextView tag = new TextView(this);
                tag.setText("当前");
                tag.setTextSize(10.5f);
                tag.setTypeface(null, Typeface.BOLD);
                Ui.pillAccent(tag, this);
                tag.setPadding(Ui.dp(this, 8), Ui.dp(this, 2), Ui.dp(this, 8), Ui.dp(this, 2));
                top.addView(tag);
            }
            ImageView chevron = new ImageView(this);
            int csz = Ui.dp(this, 16);
            LinearLayout.LayoutParams chlp = new LinearLayout.LayoutParams(csz, csz);
            chlp.leftMargin = Ui.dp(this, 4);
            chevron.setLayoutParams(chlp);
            chevron.setImageResource(R.drawable.ic_chevron);
            top.addView(chevron);
            card.addView(top);

            TextView sub = new TextView(this);
            StringBuilder sb = new StringBuilder();
            sb.append("时长 ").append(fmtDurShort(si.sec));
            if (si.avgWatts > 0) sb.append(" · 平均 ").append(String.format(Locale.US, "%.2fW", si.avgWatts));
            if (si.mah > 0.01) sb.append(" · 耗电 ").append(String.format(Locale.US, "%.0fmAh", si.mah));
            if (si.startLevel >= 0 && si.endLevel >= 0) {
                sb.append(" · 电量 ").append(si.startLevel).append("%→").append(si.endLevel).append('%');
            }
            if (si.endTs > si.startTs && si.endTs - si.startTs < 12 * 3600 * 1000L) {
                sb.append(" · ").append(timeFmt.format(new Date(si.startTs)))
                        .append("–").append(timeFmt.format(new Date(si.endTs)));
            }
            sub.setText(sb.toString());
            sub.setTextColor(getColor(R.color.sub));
            sub.setTextSize(12f);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = Ui.dp(this, 5);
            sub.setLayoutParams(slp);
            card.addView(sub);

            card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (isCurrent) showPowerLive();
                    else openPowerSession(si.session);
                }
            });
            powerHistoryList.addView(card);
        }
    }

    private static String fmtDateTime(long ts) {
        if (ts <= 0) return "—";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date(ts));
    }

    private static String fmtDurShort(long sec) {
        if (sec < 0) sec = 0;
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        if (h > 0) return h + "h" + m + "m";
        if (m > 0) return s > 0 ? m + "m" + s + "s" : m + "m";
        return s + "s";
    }

    // ==================== 工具 ====================

    private void runBg(Runnable r) {
        Thread t = new Thread(r, "egsc-bg");
        t.start();
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private String firstLine(String s) {
        if (s == null) return "";
        String t = s.trim();
        int i = t.indexOf('\n');
        return i < 0 ? t : t.substring(0, i);
    }
}
