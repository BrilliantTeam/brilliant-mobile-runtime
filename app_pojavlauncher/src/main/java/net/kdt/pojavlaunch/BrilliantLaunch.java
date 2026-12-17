package net.kdt.pojavlaunch;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;

import net.kdt.pojavlaunch.prefs.LauncherPreferences;
import net.kdt.pojavlaunch.services.InstallerService;
import net.kdt.pojavlaunch.tasks.AsyncAssetManager;
import net.kdt.pojavlaunch.tasks.AsyncMinecraftDownloader;
import net.kdt.pojavlaunch.tasks.MinecraftDownloader;
import net.kdt.pojavlaunch.value.MinecraftAccount;
import net.kdt.pojavlaunch.value.launcherprofiles.LauncherProfiles;
import net.kdt.pojavlaunch.value.launcherprofiles.MinecraftProfile;

public final class BrilliantLaunch {
    public static final String CONTROLS = "brilliant-v6.json";
    public static final String CUSTOM_CONTROLS = "my-controls.json";

    public static java.io.File controlsFile() {
        return new java.io.File(Tools.CTRLMAP_PATH, CONTROLS);
    }

    public static final String PROFILE_KEY = java.util.UUID.nameUUIDFromBytes("brilliant".getBytes()).toString();

    public interface Callback {
        void onStarted();
        void onFailed(Throwable error);
    }

    private BrilliantLaunch() {}

    private static final com.google.gson.Gson JSON = new com.google.gson.GsonBuilder().disableHtmlEscaping().create();

    private static final class MobileData {
        int[][] memoryTiers = new int[0][];
        String[][] controlLabels = new String[0][];
    }

    private static MobileData mobileData(String json) {
        try {
            MobileData data = JSON.fromJson(json, MobileData.class);
            if (data != null && data.memoryTiers != null && data.controlLabels != null) return data;
        } catch (RuntimeException ignored) {
        }
        return new MobileData();
    }

    private static int memoryFor(int deviceRam, int[][] tiers) {
        for (int[] tier : tiers) if (tier.length == 2 && deviceRam >= tier[0]) return tier[1];
        return 0;
    }

    public static void launch(Activity activity, String versionId, String gameDir, String username, String uuid,
                              String accessToken, String xuid, int memoryMb, String language, String jvmArgs, String join, String controls, String mobile, long preparedMs, Callback callback) {
        new Thread(() -> {
            try {
                long begun = android.os.SystemClock.elapsedRealtime();
                prepare(activity, versionId, gameDir, username, uuid, accessToken, xuid, memoryMb, language, jvmArgs, controls, mobileData(mobile));
                long prepared = android.os.SystemClock.elapsedRealtime();
                new MinecraftDownloader().start(activity, null, versionId, new AsyncMinecraftDownloader.DoneListener() {
                    @Override
                    public void onDownloadDone() {
                        long checked = android.os.SystemClock.elapsedRealtime();
                        Intent intent = new Intent(activity, MainActivity.class);
                        intent.putExtra(MainActivity.INTENT_MINECRAFT_VERSION, versionId);
                        intent.putExtra(MainActivity.INTENT_QUICK_JOIN, join);
                        intent.putExtra(MainActivity.INTENT_TIMING, new long[]{preparedMs, prepared - begun, checked - prepared, checked});
                        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
                        activity.runOnUiThread(() -> activity.startActivity(intent));
                        callback.onStarted();
                    }

                    @Override
                    public void onDownloadFailed(Throwable throwable) {
                        callback.onFailed(throwable);
                    }
                });
            } catch (Throwable e) {
                callback.onFailed(e);
            }
        }, "BrilliantLaunch").start();
    }

    public static void runInstaller(Activity activity, String versionId, String javaArgs, Callback callback) {
        new Thread(() -> {
            try {
                if (!Tools.checkStorageRoot(activity)) throw new IllegalStateException("Game storage is not writable");
                Tools.initStorageConstants(activity);
                LauncherPreferences.loadPreferences(activity);
                AsyncAssetManager.unpackComponentsNow(activity);
                brilliantProfile();
                LauncherProfiles.write();
                if (!NewJREUtil.installNewJreIfNeeded(activity, readVersion(versionId))) throw new IllegalStateException("Java runtime install failed");
                bindInstaller(activity.getApplicationContext(), javaArgs);
                callback.onStarted();
            } catch (Throwable e) {
                callback.onFailed(e);
            }
        }, "BrilliantInstaller").start();
    }

    private static void bindInstaller(Context context, String javaArgs) {
        ServiceConnection connection = new ServiceConnection() {
            private boolean mBound = true;

            private void release() {
                if (!mBound) return;
                mBound = false;
                context.unbindService(this);
            }

            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {}

            @Override
            public void onServiceDisconnected(ComponentName name) {
                release();
            }

            @Override
            public void onBindingDied(ComponentName name) {
                release();
            }
        };
        Intent intent = new Intent(context, InstallerService.class).putExtra(InstallerService.EXTRA_ARGS, javaArgs);
        if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT)) {
            context.unbindService(connection);
            throw new IllegalStateException("Installer service unavailable");
        }
    }

    private static MinecraftProfile brilliantProfile() {
        LauncherProfiles.load();
        MinecraftProfile profile = LauncherProfiles.mainProfileJson.profiles.get(PROFILE_KEY);
        if (profile == null) profile = new MinecraftProfile();
        profile.name = "Brilliant";
        LauncherProfiles.mainProfileJson.profiles.put(PROFILE_KEY, profile);
        LauncherPreferences.DEFAULT_PREF.edit().putString(LauncherPreferences.PREF_KEY_CURRENT_PROFILE, PROFILE_KEY).commit();
        return profile;
    }

    private static void prepare(Activity activity, String versionId, String gameDir, String username, String uuid,
                                String accessToken, String xuid, int memoryMb, String language, String jvmArgs, String controls, MobileData mobile) throws Exception {
        if (!Tools.checkStorageRoot(activity)) throw new IllegalStateException("Game storage is not writable");
        Tools.initStorageConstants(activity);
        LauncherPreferences.loadPreferences(activity);
        AsyncAssetManager.unpackComponentsNow(activity);
        writeControls(language, controls, mobile.controlLabels);
        Tools.copyAssetFile(activity, "resolv.conf", Tools.DIR_DATA, false);

        MinecraftAccount account = new MinecraftAccount();
        account.username = username;
        account.profileId = uuid;
        account.accessToken = accessToken == null || accessToken.isEmpty() ? "0" : accessToken;
        account.isMicrosoft = !"0".equals(account.accessToken);
        account.xuid = xuid;
        account.save();
        PojavProfile.setCurrentProfile(activity, username);

        MinecraftProfile profile = brilliantProfile();
        profile.lastVersionId = versionId;
        profile.gameDir = Tools.LAUNCHERPROFILES_RTPREFIX + gameDir;
        profile.javaArgs = jvmArgs;
        LauncherProfiles.write();

        android.content.SharedPreferences.Editor prefs = LauncherPreferences.DEFAULT_PREF.edit()
                .putBoolean("force_english", "en".equals(language));
        int deviceRam = Tools.getTotalDeviceMemory(activity);
        int allocation = memoryMb > 0 ? memoryMb : memoryFor(deviceRam, mobile.memoryTiers);
        if (allocation > 0 && (memoryMb > 0 || !LauncherPreferences.DEFAULT_PREF.contains("allocation"))) {
            prefs.putInt("allocation", allocation);
            LauncherPreferences.PREF_RAM_ALLOCATION = allocation;
        }
        if (!LauncherPreferences.DEFAULT_PREF.contains("bigCoreAffinity")) prefs.putBoolean("bigCoreAffinity", true);
        prefs.commit();

        JMinecraftVersionList.Version info = readVersion(versionId);
        if (info.javaVersion == null && info.inheritsFrom != null) info = readVersion(info.inheritsFrom);
        if (!NewJREUtil.installNewJreIfNeeded(activity, info)) throw new IllegalStateException("Java runtime install failed");
    }

    private static void writeControls(String language, String controls, String[][] labels) throws Exception {
        if (controls == null || !controls.contains("mControlDataList")) return;
        String original = controls;
        String[] variants = new String[3];
        for (int column = 0; column < 3; column++) {
            String json = original;
            for (String[] label : labels) {
                if (label.length < 3) continue;
                json = json.replace("\"name\":" + JSON.toJson(label[0]), "\"name\":" + JSON.toJson(label[column]));
            }
            variants[column] = json;
        }
        java.io.File target = controlsFile();
        for (String old : new String[]{"brilliant-v3.json", "brilliant-v4.json", "brilliant-v5.json"}) new java.io.File(Tools.CTRLMAP_PATH, old).delete();
        String chosen = LauncherPreferences.DEFAULT_PREF.getString("defaultCtrl", Tools.CTRLDEF_FILE);
        java.io.File moved = new java.io.File(Tools.CTRLMAP_PATH, new java.io.File(chosen).getName());
        if (!new java.io.File(chosen).isFile() && moved.isFile() && !moved.getName().startsWith("brilliant")) {
            chosen = moved.getAbsolutePath();
            LauncherPreferences.DEFAULT_PREF.edit().putString("defaultCtrl", chosen).commit();
            LauncherPreferences.PREF_DEFAULTCTRL_PATH = chosen;
        }
        if (chosen.equals(Tools.CTRLDEF_FILE) || new java.io.File(chosen).getName().startsWith("brilliant") || !new java.io.File(chosen).isFile()) {
            LauncherPreferences.DEFAULT_PREF.edit().putString("defaultCtrl", target.getAbsolutePath()).commit();
            LauncherPreferences.PREF_DEFAULTCTRL_PATH = target.getAbsolutePath();
        }
        java.io.File base = new java.io.File(Tools.CTRLMAP_PATH, CONTROLS + ".base");
        if (target.exists()) {
            String current = Tools.read(target);
            boolean untouched = java.util.Arrays.asList(variants).contains(current) || (base.isFile() && Tools.read(base).equals(current));
            if (current.contains("mControlDataList") && !untouched) return;
        }
        String written = variants["zh-CN".equals(language) ? 2 : "en".equals(language) ? 0 : 1];
        Tools.write(target.getAbsolutePath(), written);
        Tools.write(base.getAbsolutePath(), written);
    }

    private static final String[] SETTING_KEYS = {
            "buttonscale", "mousescale", "mousespeed", "timeLongPressTrigger", "disableGestures", "disableDoubleTap",
            "resolutionRatio", "enableGyro", "gyroSensitivity", "gyroSampleRate", "gyroSmoothing", "gyroInvertX", "gyroInvertY",
            "always_grab_mouse", "keyboardPanning", "autoKeyboard", "gamepad_deadzone_scale", "ignoreNotch", "buttonAllCaps",
    };
    private static final long CONTROL_FILE_MAX = 1 << 20;

    private static android.content.SharedPreferences gamePrefs(android.content.Context ctx) {
        return ctx.getSharedPreferences(ctx.getPackageName() + "_preferences", android.content.Context.MODE_MULTI_PROCESS);
    }

    private static boolean controlName(String name) {
        return name != null && name.matches("[\\w .()\\-]{1,80}\\.json") && !name.equals(CONTROLS) && !name.startsWith("brilliant-v");
    }

    public static String exportSettings(android.content.Context ctx) throws Exception {
        Tools.initStorageConstants(ctx);
        java.util.Map<String, ?> all = gamePrefs(ctx).getAll();
        com.google.gson.JsonObject prefs = new com.google.gson.JsonObject();
        for (String key : SETTING_KEYS) {
            Object value = all.get(key);
            com.google.gson.JsonArray typed = new com.google.gson.JsonArray();
            if (value instanceof Boolean) { typed.add("bool"); typed.add((Boolean) value); }
            else if (value instanceof Integer) { typed.add("int"); typed.add((Integer) value); }
            else if (value instanceof Long) { typed.add("long"); typed.add((Long) value); }
            else if (value instanceof Float) { typed.add("float"); typed.add((Float) value); }
            else if (value instanceof String) { typed.add("string"); typed.add((String) value); }
            else continue;
            prefs.add(key, typed);
        }
        com.google.gson.JsonObject controls = new com.google.gson.JsonObject();
        java.io.File[] files = new java.io.File(Tools.CTRLMAP_PATH).listFiles();
        if (files != null) {
            for (java.io.File file : files) {
                if (file.isFile() && controlName(file.getName()) && file.length() <= CONTROL_FILE_MAX) controls.addProperty(file.getName(), Tools.read(file));
            }
        }
        com.google.gson.JsonObject out = new com.google.gson.JsonObject();
        out.add("prefs", prefs);
        out.add("controls", controls);
        String chosen = new java.io.File(all.get("defaultCtrl") instanceof String ? (String) all.get("defaultCtrl") : "").getName();
        if (controls.has(chosen)) out.addProperty("defaultControls", chosen);
        return JSON.toJson(out);
    }

    public static int importSettings(android.content.Context ctx, String json) throws Exception {
        Tools.initStorageConstants(ctx);
        com.google.gson.JsonObject in = JSON.fromJson(json, com.google.gson.JsonObject.class);
        android.content.SharedPreferences.Editor editor = gamePrefs(ctx).edit();
        java.util.List<String> keys = java.util.Arrays.asList(SETTING_KEYS);
        int applied = 0;
        com.google.gson.JsonObject prefs = in.has("prefs") && in.get("prefs").isJsonObject() ? in.getAsJsonObject("prefs") : new com.google.gson.JsonObject();
        for (java.util.Map.Entry<String, com.google.gson.JsonElement> entry : prefs.entrySet()) {
            if (!keys.contains(entry.getKey()) || !entry.getValue().isJsonArray() || entry.getValue().getAsJsonArray().size() != 2) continue;
            com.google.gson.JsonArray typed = entry.getValue().getAsJsonArray();
            com.google.gson.JsonElement value = typed.get(1);
            try {
                switch (typed.get(0).getAsString()) {
                    case "bool": editor.putBoolean(entry.getKey(), value.getAsBoolean()); break;
                    case "int": editor.putInt(entry.getKey(), value.getAsInt()); break;
                    case "long": editor.putLong(entry.getKey(), value.getAsLong()); break;
                    case "float": editor.putFloat(entry.getKey(), value.getAsFloat()); break;
                    case "string": editor.putString(entry.getKey(), value.getAsString()); break;
                    default: continue;
                }
                applied++;
            } catch (RuntimeException ignored) {
            }
        }
        java.io.File dir = new java.io.File(Tools.CTRLMAP_PATH);
        com.google.gson.JsonObject controls = in.has("controls") && in.get("controls").isJsonObject() ? in.getAsJsonObject("controls") : new com.google.gson.JsonObject();
        for (java.util.Map.Entry<String, com.google.gson.JsonElement> entry : controls.entrySet()) {
            if (!controlName(entry.getKey()) || !entry.getValue().isJsonPrimitive()) continue;
            String content = entry.getValue().getAsString();
            if (content.length() > CONTROL_FILE_MAX || !content.contains("mControlDataList")) continue;
            if (!dir.isDirectory() && !dir.mkdirs()) continue;
            Tools.write(new java.io.File(dir, entry.getKey()).getAbsolutePath(), content);
            applied++;
        }
        String chosen = in.has("defaultControls") ? in.get("defaultControls").getAsString() : "";
        if (controlName(chosen) && new java.io.File(dir, chosen).isFile()) editor.putString("defaultCtrl", new java.io.File(dir, chosen).getAbsolutePath());
        editor.commit();
        return applied;
    }

    private static JMinecraftVersionList.Version readVersion(String id) throws Exception {
        return Tools.GLOBAL_GSON.fromJson(Tools.read(Tools.DIR_HOME_VERSION + "/" + id + "/" + id + ".json"), JMinecraftVersionList.Version.class);
    }
}
