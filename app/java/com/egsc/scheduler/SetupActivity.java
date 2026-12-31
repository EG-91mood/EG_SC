package com.egsc.scheduler;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;

/**
 * 首次使用初始化引导（参考 Kin 的 SetupScreen）：
 *   1) Root 授权
 *   2) 调度模块检测
 *   3) 接管方式（本 App 自动接管 / 第三方 Scene 等接管）
 *   4) 使用情况访问权限
 *   5) 应用列表权限（ColorOS 等系统的「读取应用列表」隐私开关）
 *   6) 通知权限
 *   7) 忽略电池优化
 *   8) 无障碍保护（可选，由模块守护自动激活）
 *   9) 隐藏后台卡片（从最近任务移除本应用卡片）
 * 从系统设置返回时自动重新检测；完成后写 setup_done 标记，之后不再显示。
 */
public class SetupActivity extends ComponentActivity {

    private static final int REQ_NOTIF = 211;

    private TextView rootState, rootDesc, rootBtn;
    private TextView moduleState, moduleDesc, moduleBtn;
    private TextView takeoverState, takeoverApp, takeoverThird;
    private TextView usageState, usageDesc, usageBtn;
    private TextView appsState, appsDesc, appsBtn;
    private TextView notifState, notifDesc, notifBtn;
    private TextView battState, battDesc, battBtn;
    private TextView keepState, keepDesc, keepBtn;
    private TextView hideState, hideDesc, hideBtn;
    private TextView doneBtn, laterBtn, tip;

    private boolean rootOk = false;
    private boolean moduleOk = false;
    private boolean rootChecking = false;
    private boolean rootCheckedOnce = false;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(Theme.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_setup);
        setupEdgeToEdge();

        rootState = (TextView) findViewById(R.id.setup_root_state);
        rootDesc = (TextView) findViewById(R.id.setup_root_desc);
        rootBtn = (TextView) findViewById(R.id.setup_root_btn);
        moduleState = (TextView) findViewById(R.id.setup_module_state);
        moduleDesc = (TextView) findViewById(R.id.setup_module_desc);
        moduleBtn = (TextView) findViewById(R.id.setup_module_btn);
        takeoverState = (TextView) findViewById(R.id.setup_takeover_state);
        takeoverApp = (TextView) findViewById(R.id.setup_takeover_app);
        takeoverThird = (TextView) findViewById(R.id.setup_takeover_third);
        usageState = (TextView) findViewById(R.id.setup_usage_state);
        usageDesc = (TextView) findViewById(R.id.setup_usage_desc);
        usageBtn = (TextView) findViewById(R.id.setup_usage_btn);
        appsState = (TextView) findViewById(R.id.setup_apps_state);
        appsDesc = (TextView) findViewById(R.id.setup_apps_desc);
        appsBtn = (TextView) findViewById(R.id.setup_apps_btn);
        notifState = (TextView) findViewById(R.id.setup_notif_state);
        notifDesc = (TextView) findViewById(R.id.setup_notif_desc);
        notifBtn = (TextView) findViewById(R.id.setup_notif_btn);
        battState = (TextView) findViewById(R.id.setup_batt_state);
        battDesc = (TextView) findViewById(R.id.setup_batt_desc);
        battBtn = (TextView) findViewById(R.id.setup_batt_btn);
        keepState = (TextView) findViewById(R.id.setup_keep_state);
        keepDesc = (TextView) findViewById(R.id.setup_keep_desc);
        keepBtn = (TextView) findViewById(R.id.setup_keep_btn);
        hideState = (TextView) findViewById(R.id.setup_hide_state);
        hideDesc = (TextView) findViewById(R.id.setup_hide_desc);
        hideBtn = (TextView) findViewById(R.id.setup_hide_btn);
        doneBtn = (TextView) findViewById(R.id.setup_done_btn);
        laterBtn = (TextView) findViewById(R.id.setup_later_btn);
        tip = (TextView) findViewById(R.id.setup_tip);

        rootBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshState(true);
            }
        });
        moduleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshState(false);
            }
        });
        takeoverApp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setSetupTakeover(Store.TAKEOVER_APP);
            }
        });
        takeoverThird.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setSetupTakeover(Store.TAKEOVER_THIRD);
            }
        });
        updateTakeoverUi();
        usageBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openUsageSettings();
            }
        });
        appsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Perms.openAppDetails(SetupActivity.this);
            }
        });
        notifBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openNotifSettings();
            }
        });
        battBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openBatterySettings();
            }
        });
        keepBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enableKeepAlive();
            }
        });
        hideBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleHideRecents();
            }
        });
        doneBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!rootOk || !moduleOk) {
                    toast("请先完成 Root 授权并刷入模块");
                    return;
                }
                finishSetup();
            }
        });
        laterBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finishSetup();
            }
        });

        // 首次进入即检测 Root（会触发 su 授权弹窗）
        refreshState(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从系统设置/权限页返回：刷新本地权限与模块状态；
        // Root 未授权时不自动重复弹窗，点「授权 / 重新检测」再请求
        Perms.invalidateAppListCache();
        Recents.apply(this);
        updateTakeoverUi();
        refreshState(false);
    }

    private void setupEdgeToEdge() {
        Window w = getWindow();
        w.setStatusBarColor(0);
        w.setNavigationBarColor(0);
        w.setDecorFitsSystemWindows(false);
        WindowInsetsController ctrl = w.getInsetsController();
        if (ctrl != null) {
            int flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            boolean dark = Ui.isDark(this);
            ctrl.setSystemBarsAppearance(dark ? 0 : flags, flags);
        }
        final FrameLayout root = (FrameLayout) findViewById(R.id.setup_root);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                if (root.getPaddingTop() != bars.top || root.getPaddingBottom() != bars.bottom) {
                    root.setPadding(0, bars.top, 0, bars.bottom);
                }
                return insets;
            }
        });
    }

    private void refreshState(final boolean retryRoot) {
        refreshLocalPermissions();
        if (rootChecking) return;
        rootChecking = true;
        if (rootState != null) {
            rootState.setText("检测中…");
            rootState.setTextColor(getColor(R.color.sub));
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean root = false;
                boolean mod = false;
                try {
                    if (retryRoot) RootShell.reset();
                    root = RootShell.isRoot();
                    if (root) {
                        Module.Info inf = Module.loadInfo();
                        mod = inf != null && inf.present && !inf.disabled;
                    }
                } catch (Exception ignored) {
                }
                final boolean fr = root;
                final boolean fm = mod;
                rootChecking = false;
                rootCheckedOnce = true;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        rootOk = fr;
                        moduleOk = fm;
                        applyRootModuleUi();
                    }
                });
            }
        }, "egsc-setup-check").start();
    }

    private void applyRootModuleUi() {
        if (rootState == null) return;
        rootState.setText(rootOk ? "已完成" : "待处理");
        rootState.setTextColor(getColor(rootOk ? R.color.green : R.color.amber));
        rootDesc.setText(rootOk
                ? "已获得 Root 权限，调频与调度可正常使用。"
                : "调频与调度需要 Root 权限，弹窗时请选择「允许」；被拒后可点击下方按钮重新请求。");
        rootBtn.setVisibility(rootOk ? View.GONE : View.VISIBLE);

        moduleState.setText(moduleOk ? "已完成" : "待处理");
        moduleState.setTextColor(getColor(moduleOk ? R.color.green : R.color.amber));
        moduleDesc.setText(moduleOk
                ? "调度模块已安装并启用。"
                : "未检测到调度模块，请先在 Magisk / KernelSU / APatch 中刷入 EG_SC 模块并重启手机。");
        moduleBtn.setVisibility(moduleOk ? View.GONE : View.VISIBLE);

        boolean ready = rootOk && moduleOk;
        doneBtn.setEnabled(ready);
        doneBtn.setAlpha(ready ? 1f : 0.45f);
        tip.setText(ready
                ? "初始化完成，可以进入应用；权限项后续可在「杂项 → 权限」中调整"
                : "完成 Root 授权与模块检测后即可进入应用");
    }

    private void refreshLocalPermissions() {
        boolean usage = Perms.hasUsageAccess(this);
        usageState.setText(usage ? "已授权" : "未授权");
        usageState.setTextColor(getColor(usage ? R.color.green : R.color.amber));
        usageDesc.setText(usage
                ? "已授权，可识别当前前台应用。"
                : "用于识别当前前台应用，按应用自动切换调度与刷新率。");
        usageBtn.setVisibility(usage ? View.GONE : View.VISIBLE);

        boolean apps = Perms.hasAppListAccess(this);
        appsState.setText(apps ? "已授权" : "未授权");
        appsState.setTextColor(getColor(apps ? R.color.green : R.color.amber));
        appsDesc.setText(apps
                ? "已授权，可读取已安装应用。"
                : "用于读取已安装应用，展示应用规则、识别游戏及耗电统计的应用分组；点「去开启」后在应用详情的权限里允许「读取应用列表」。");
        appsBtn.setVisibility(apps ? View.GONE : View.VISIBLE);

        boolean notif = Perms.notificationsEnabled(this);
        notifState.setText(notif ? "已开启" : "未开启");
        notifState.setTextColor(getColor(notif ? R.color.green : R.color.amber));
        notifDesc.setText(notif
                ? "通知权限已开启。"
                : "用于常驻通知显示当前档位与实时功耗，并保持后台接管服务稳定运行。");
        notifBtn.setVisibility(notif ? View.GONE : View.VISIBLE);

        boolean batt = Perms.ignoringBattery(this);
        battState.setText(batt ? "已忽略" : "未设置");
        battState.setTextColor(getColor(batt ? R.color.green : R.color.amber));
        battDesc.setText(batt
                ? "已忽略电池优化。"
                : "允许后台运行，避免系统休眠时冻结自动接管服务。");
        battBtn.setVisibility(batt ? View.GONE : View.VISIBLE);

        boolean hide = Store.isHideRecents(this);
        hideState.setText(hide ? "已开启" : "未开启");
        hideState.setTextColor(getColor(hide ? R.color.green : R.color.sub));
        hideDesc.setText(hide
                ? "已从最近任务列表中隐藏本应用卡片，上滑清理不会再带走接管服务。"
                : "从最近任务列表中移除本应用卡片，避免后台卡片被上滑清理时连带停止接管服务（不隐藏通知）。");
        hideBtn.setText(hide ? "关闭" : "开启");

        boolean wanted = Store.isKeepAliveWanted(this);
        if (!wanted) {
            keepState.setText("未开启");
            keepState.setTextColor(getColor(R.color.sub));
            keepDesc.setText("开启后由模块守护自动绑定并修复无障碍服务，提升后台存活率（不读取屏幕内容）。");
            keepBtn.setVisibility(View.VISIBLE);
        } else {
            keepState.setText("已开启 · 守护维护中");
            keepState.setTextColor(getColor(R.color.green));
            keepDesc.setText("已开启：模块守护会自动激活无障碍服务并处理故障重绑，无需手动去系统设置绑定。");
            keepBtn.setVisibility(View.GONE);
            KeepAlive.queryState(new KeepAlive.StateCallback() {
                @Override
                public void done(String state) {
                    if (isFinishing() || isDestroyed()) return;
                    if (!Store.isKeepAliveWanted(SetupActivity.this)) return;
                    if (KeepAlive.STATE_OK.equals(state)) {
                        keepState.setText("已开启 · 已激活");
                    } else if (KeepAlive.STATE_FIX.equals(state) || KeepAlive.STATE_FAULT.equals(state)) {
                        keepState.setText("已开启 · 守护修复中");
                    }
                }
            });
        }
    }

    /** 切换「隐藏后台卡片」：写入开关并立即对当前任务生效 */
    private void toggleHideRecents() {
        boolean hide = !Store.isHideRecents(this);
        Recents.set(this, hide);
        toast(hide ? "已从最近任务中隐藏本应用" : "已恢复显示在最近任务中");
        refreshLocalPermissions();
    }

    private void enableKeepAlive() {
        Store.setKeepAliveEditing(this, 0L);
        KeepAlive.markWanted(this, true);
        toast("已开启无障碍保护，模块守护会自动激活");
        refreshLocalPermissions();
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && !isDestroyed()) refreshLocalPermissions();
            }
        }, 3000L);
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && !isDestroyed()) refreshLocalPermissions();
            }
        }, 8000L);
    }

    private void updateTakeoverUi() {
        boolean third = Store.isThirdPartyTakeover(this);
        if (takeoverState != null) takeoverState.setText(third ? "第三方" : "本 App");
        if (takeoverApp != null) {
            takeoverApp.setBackgroundResource(!third ? R.drawable.bg_seg_on : android.R.color.transparent);
            takeoverApp.setTextColor(getColor(!third ? R.color.accent : R.color.sub));
        }
        if (takeoverThird != null) {
            takeoverThird.setBackgroundResource(third ? R.drawable.bg_seg_on : android.R.color.transparent);
            takeoverThird.setTextColor(getColor(third ? R.color.accent : R.color.sub));
        }
    }

    private void setSetupTakeover(final String mode) {
        if (mode == null || mode.equals(Store.getTakeover(this))) return;
        final boolean third = Store.TAKEOVER_THIRD.equals(mode);
        Store.setTakeover(this, mode);
        updateTakeoverUi();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Module.setTakeoverFlag(Store.getTakeover(SetupActivity.this));
                    if (third) {
                        Module.stopIdle();
                        GpuBoost.restore();
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "egsc-setup-takeover").start();
        if (!third) AutoSwitchService.reevaluate(this);
        toast(third ? "已选择第三方接管：停用自动切档" : "已选择本 App 接管");
    }

    private void finishSetup() {
        if (isFinishing()) return;
        Store.setSetupDone(this, true);
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }

    // ==================== 权限检测与跳转 ====================

    private void openUsageSettings() {
        Perms.openUsageSettings(this);
    }

    private void openNotifSettings() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            return;
        }
        if (!Perms.openNotifSettings(this)) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }

    private void openBatterySettings() {
        Perms.openBatterySettings(this);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refreshLocalPermissions();
    }
}
