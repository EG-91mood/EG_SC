package com.egsc.scheduler;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 读取已安装的可启动应用，并自动识别游戏（置顶展示） */
public final class Apps {

    public static class Entry {
        public String pkg;
        public String label;
        public Drawable icon;
        public boolean game;
    }

    private Apps() {}

    private static volatile Set<String> gameCache;

    /** 游戏包名集合（应用入口声明了 GAME 分类），缓存一份供服务侧快速判断 */
    public static Set<String> gamePackages(Context c) {
        Set<String> cached = gameCache;
        if (cached != null) return cached;
        Set<String> set = new HashSet<>();
        try {
            PackageManager pm = c.getApplicationContext().getPackageManager();
            Intent gi = new Intent(Intent.ACTION_MAIN);
            gi.addCategory("android.intent.category.GAME");
            List<ResolveInfo> gr = pm.queryIntentActivities(gi, 0);
            if (gr != null) {
                for (ResolveInfo ri : gr) {
                    if (ri.activityInfo != null && ri.activityInfo.packageName != null) {
                        set.add(ri.activityInfo.packageName);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        gameCache = set;
        return set;
    }

    /** 游戏引擎特征库：很多游戏不声明 GAME 分类，只能靠原生库识别（只认典型游戏引擎，避免误判） */
    private static final String[] GAME_LIBS = {
            "libunity", "libil2cpp", "libmonobdwgc", "libmono-2.0",
            "libue4", "libunreal", "libcocos", "libcocos2d", "libgodot",
            "libfmod", "libfmodex"
    };

    private static final Map<String, Boolean> engineHit = new ConcurrentHashMap<>();

    private static ApplicationInfo infoOf(PackageManager pm, String pkg) {
        try {
            return pm.getApplicationInfo(pkg, 0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isGameFlags(ApplicationInfo ai) {
        return ai != null && ((ai.flags & ApplicationInfo.FLAG_IS_GAME) != 0
                || ai.category == ApplicationInfo.CATEGORY_GAME);
    }

    /** 按原生库判断是否像游戏（结果按包名缓存，避免每次切前台都扫目录） */
    private static boolean hasGameEngine(String pkg, ApplicationInfo ai) {
        if (ai == null) return false;
        Boolean hit = engineHit.get(pkg);
        if (hit != null) return hit;
        boolean g = false;
        String dir = ai.nativeLibraryDir;
        if (dir != null && !dir.isEmpty()) {
            File[] fs = new File(dir).listFiles();
            if (fs != null) {
                outer:
                for (File f : fs) {
                    String n = f.getName().toLowerCase(Locale.ROOT);
                    for (String k : GAME_LIBS) {
                        if (n.startsWith(k) || n.contains(k)) {
                            g = true;
                            break outer;
                        }
                    }
                }
            }
        }
        engineHit.put(pkg, g);
        return g;
    }

    /** 单个包是否为游戏：排除列表 > 手动游戏 > GAME 分类 > 应用游戏标记/分类 > 游戏引擎原生库 */
    public static boolean isGame(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (Store.isExcludedGame(c, pkg)) return false;
        if (Store.isManualGame(c, pkg)) return true;
        if (gamePackages(c).contains(pkg)) return true;
        PackageManager pm = c.getApplicationContext().getPackageManager();
        ApplicationInfo ai = infoOf(pm, pkg);
        if (isGameFlags(ai)) return true;
        return hasGameEngine(pkg, ai);
    }

    /**
     * 供模块脚本兜底识别游戏用的游戏包名集合（不加载图标/不扫原生库，开销低）：
     * GAME 分类 + 手动游戏列表 + ApplicationInfo 游戏标记/分类，排除已排除项。
     */
    public static Set<String> moduleGamePackages(Context c) {
        Set<String> out = new HashSet<>();
        try {
            out.addAll(gamePackages(c));
            out.addAll(Store.getManualGames(c));
            PackageManager pm = c.getApplicationContext().getPackageManager();
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            String self = c.getPackageName();
            if (apps != null) {
                for (ApplicationInfo ai : apps) {
                    if (ai == null || ai.packageName == null || ai.packageName.equals(self)) continue;
                    if (isGameFlags(ai)) out.add(ai.packageName);
                }
            }
            java.util.Iterator<String> it = out.iterator();
            while (it.hasNext()) {
                String p = it.next();
                if (p == null || p.isEmpty() || Store.isExcludedGame(c, p)) it.remove();
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static List<Entry> load(Context c) {
        PackageManager pm = c.getPackageManager();
        String self = c.getPackageName();

        Set<String> gamePkgs = new HashSet<>(gamePackages(c));
        Set<String> manual = Store.getManualGames(c);

        LinkedHashMap<String, Entry> map = new LinkedHashMap<>();
        try {
            Intent li = new Intent(Intent.ACTION_MAIN);
            li.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = pm.queryIntentActivities(li, 0);
            if (ris != null) {
                for (ResolveInfo ri : ris) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.equals(self) || map.containsKey(pkg)) continue;
                    try {
                        ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                        Entry e = new Entry();
                        e.pkg = pkg;
                        e.label = String.valueOf(ai.loadLabel(pm));
                        e.icon = ai.loadIcon(pm);
                        e.game = !Store.isExcludedGame(c, pkg)
                                && (manual.contains(pkg)
                                || gamePkgs.contains(pkg)
                                || isGameFlags(ai)
                                || hasGameEngine(pkg, ai));
                        map.put(pkg, e);
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }

        List<Entry> list = new ArrayList<>(map.values());
        final Collator col = Collator.getInstance(Locale.CHINA);
        Collections.sort(list, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return col.compare(a.label, b.label);
            }
        });
        return list;
    }

    public static Entry single(Context c, String pkg) {
        if (pkg == null) return null;
        try {
            PackageManager pm = c.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            Entry e = new Entry();
            e.pkg = pkg;
            e.label = String.valueOf(ai.loadLabel(pm));
            e.icon = ai.loadIcon(pm);
            e.game = isGame(c, pkg);
            return e;
        } catch (Exception e) {
            return null;
        }
    }

    public static String labelOf(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return "—";
        try {
            PackageManager pm = c.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return String.valueOf(ai.loadLabel(pm));
        } catch (Exception e) {
            return pkg;
        }
    }
}
