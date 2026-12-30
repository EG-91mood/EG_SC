package com.egsc.scheduler;

import android.content.Context;
import android.content.res.Configuration;

/**
 * 应用内深色 / 浅色主题。
 * 在 Activity.attachBaseContext 时按用户偏好覆写 uiMode 的夜间位，
 * 让系统自动选用 values-night / drawable-night 资源；默认浅色。
 * 不依赖系统全局深色开关，切换后只需 recreate()。
 */
public final class Theme {
    private Theme() {}

    public static Context wrap(Context base) {
        try {
            boolean dark = Store.isDarkTheme(base);
            Configuration cfg = new Configuration(base.getResources().getConfiguration());
            int mask = Configuration.UI_MODE_NIGHT_MASK;
            cfg.uiMode = (cfg.uiMode & ~mask)
                    | (dark ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
            return base.createConfigurationContext(cfg);
        } catch (Exception e) {
            return base;
        }
    }
}
