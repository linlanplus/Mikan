package top.niunaijun.blackbox.media;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;

/**
 * Per-clone answer to a clone's request for photos and videos, like Android's own permission dialog.
 * Written by the host UI, read by guest processes through a multi-process preferences file.
 */
public final class CloneMediaAccess {
    public static final int ASK = 0, SELECTED = 1, ALL = 2;

    public static final String ACTION_REQUEST_PERMISSIONS = "android.content.pm.action.REQUEST_PERMISSIONS";
    public static final String EXTRA_NAMES = "android.content.pm.extra.REQUEST_PERMISSIONS_NAMES";
    public static final String EXTRA_RESULTS = "android.content.pm.extra.REQUEST_PERMISSIONS_RESULTS";

    private static final String PREFS = "clone_media_access";
    private static final String GALLERY_STUB = "com.onebitmonochrome.blackboxgallery";
    private static final String LEGACY_PREFS = "gallery_access", LEGACY_KEY = "system_gallery";
    private static final String VISUAL_USER_SELECTED = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED";
    private static final Set<String> MEDIA = new HashSet<>(Arrays.asList(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            VISUAL_USER_SELECTED,
            "android.permission.READ_MEDIA_IMAGES_USER_SELECTED",
            "android.permission.READ_MEDIA_VIDEO_USER_SELECTED",
            "android.permission.READ_MEDIA_VISUAL",
            Manifest.permission.ACCESS_MEDIA_LOCATION));

    private CloneMediaAccess() {}

    public static boolean isMediaPermission(String permission) {
        return permission != null && MEDIA.contains(permission);
    }

    private static String key(int user, String pkg) {
        return user + ":" + pkg;
    }

    private static SharedPreferences prefs(Context context, String name) {
        // MULTI_PROCESS makes guest processes reload the file after the host writes it.
        return context.getSharedPreferences(name, Context.MODE_PRIVATE | Context.MODE_MULTI_PROCESS);
    }

    public static int state(int user, String pkg) {
        if (pkg == null || user < 0) return ASK;
        Context context = BlackBoxCore.getContext();
        SharedPreferences prefs = prefs(context, PREFS);
        int state = -1;
        if (GALLERY_STUB.equals(pkg)) {
            // The bundled gallery is the picker for the clone in its engine user, so it follows that clone.
            String prefix = user + ":";
            for (java.util.Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
                if (entry.getKey().startsWith(prefix) && entry.getValue() instanceof Integer) {
                    state = Math.max(state, (Integer) entry.getValue());
                }
            }
        } else {
            state = prefs.getInt(key(user, pkg), -1);
        }
        if (state >= ASK && state <= ALL) return state;
        // Before per-clone answers, one switch let every clone see the whole gallery.
        return prefs(context, LEGACY_PREFS).getBoolean(LEGACY_KEY, false) ? ALL : ASK;
    }

    /** Host process only. */
    public static void set(int user, String pkg, int state) {
        if (pkg == null || user < 0) return;
        Context context = BlackBoxCore.getContext();
        prefs(context, PREFS).edit().putInt(key(user, pkg), state).commit();
        BlackBoxMediaProvider.notifyGalleries(context);
    }

    public static void forget(int user, String pkg) {
        if (pkg == null) return;
        prefs(BlackBoxCore.getContext(), PREFS).edit().remove(key(user, pkg)).commit();
    }

    /** What a clone with the given answer sees for a media permission. Matches Android 14's partial access. */
    public static int result(int state, String permission, int targetSdk) {
        if (state == ALL) return PackageManager.PERMISSION_GRANTED;
        if (state == ASK) return PackageManager.PERMISSION_DENIED;
        boolean partialAware = Build.VERSION.SDK_INT >= 34 && targetSdk >= 34;
        if (partialAware && ("android.permission.READ_MEDIA_IMAGES".equals(permission)
                || "android.permission.READ_MEDIA_VIDEO".equals(permission))) {
            return PackageManager.PERMISSION_DENIED;
        }
        return PackageManager.PERMISSION_GRANTED;
    }

    private static int guestTargetSdk() {
        try {
            ApplicationInfo info = BActivityThread.getApplication().getApplicationInfo();
            return info.targetSdkVersion;
        } catch (Throwable e) {
            return Build.VERSION.SDK_INT;
        }
    }

    /** The answer for the current guest process, or null when the permission is not a media one. */
    public static Integer guestResult(String permission) {
        if (!isMediaPermission(permission) || !BlackBoxCore.get().isBlackProcess()) return null;
        String pkg = BActivityThread.getAppPackageName();
        if (pkg == null) return null;
        return result(state(BActivityThread.getUserId(), pkg), permission, guestTargetSdk());
    }

    /** Sends a guest's permission request that includes media to Mikan's own dialog. */
    public static Intent redirectPermissionRequest(Intent request) {
        if (request == null || !ACTION_REQUEST_PERMISSIONS.equals(request.getAction())
                || !BlackBoxCore.get().isBlackProcess()) return null;
        String[] names = request.getStringArrayExtra(EXTRA_NAMES);
        if (names == null) return null;
        boolean media = false;
        for (String name : names) media |= isMediaPermission(name);
        String pkg = BActivityThread.getAppPackageName();
        if (!media || pkg == null) return null;
        // What the clone already sees for the rest. Only those it lacks are asked of the host.
        int[] current = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            current[i] = isMediaPermission(names[i]) ? PackageManager.PERMISSION_DENIED
                    : BActivityThread.getApplication().checkSelfPermission(names[i]);
        }
        String label = pkg;
        try {
            ApplicationInfo info = BActivityThread.getApplication().getApplicationInfo();
            label = String.valueOf(info.loadLabel(BActivityThread.getApplication().getPackageManager()));
        } catch (Throwable ignored) {
        }
        return new Intent()
                .setComponent(new ComponentName(BlackBoxCore.getHostPkg(), MediaPermissionActivity.class.getName()))
                .putExtra(EXTRA_NAMES, names)
                .putExtra(MediaPermissionActivity.EXTRA_CURRENT, current)
                .putExtra(MediaPermissionActivity.EXTRA_USER, BActivityThread.getUserId())
                .putExtra(MediaPermissionActivity.EXTRA_PACKAGE, pkg)
                .putExtra(MediaPermissionActivity.EXTRA_LABEL, label)
                .putExtra(MediaPermissionActivity.EXTRA_TARGET_SDK, guestTargetSdk());
    }

    /** Guest process. The framework caches permission checks, but a clone's answer changes without the system knowing. */
    public static void disableClientPermissionCache() {
        if (Build.VERSION.SDK_INT < 30) return;
        for (String method : new String[]{"disablePermissionCache", "disablePackageNamePermissionCache"}) {
            try {
                Class.forName("android.permission.PermissionManager").getMethod(method).invoke(null);
            } catch (Throwable ignored) {
            }
        }
    }
}
