package net.kdt.pojavlaunch;

import android.app.Activity;
import android.content.Intent;

import net.kdt.pojavlaunch.prefs.LauncherPreferences;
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
                              String accessToken, String xuid, int memoryMb, String language, String jvmArgs, String join, String controls, String mobile, Callback callback) {
        new Thread(() -> {
            try {
                prepare(activity, versionId, gameDir, username, uuid, accessToken, xuid, memoryMb, language, jvmArgs, controls, mobileData(mobile));
                new MinecraftDownloader().start(activity, null, versionId, new AsyncMinecraftDownloader.DoneListener() {
                    @Override
                    public void onDownloadDone() {
                        Intent intent = new Intent(activity, MainActivity.class);
                        intent.putExtra(MainActivity.INTENT_MINECRAFT_VERSION, versionId);
                        intent.putExtra(MainActivity.INTENT_QUICK_JOIN, join);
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
                if (!NewJREUtil.installNewJreIfNeeded(activity, readVersion(versionId))) throw new IllegalStateException("Java runtime install failed");
                Intent intent = new Intent(activity, JavaGUILauncherActivity.class)
                        .putExtra("javaArgs", javaArgs)
                        .putExtra("openLogOutput", true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.runOnUiThread(() -> activity.startActivity(intent));
                callback.onStarted();
            } catch (Throwable e) {
                callback.onFailed(e);
            }
        }, "BrilliantInstaller").start();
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

        LauncherProfiles.load();
        MinecraftProfile profile = LauncherProfiles.mainProfileJson.profiles.get(PROFILE_KEY);
        if (profile == null) profile = new MinecraftProfile();
        profile.name = "Brilliant";
        profile.lastVersionId = versionId;
        profile.gameDir = Tools.LAUNCHERPROFILES_RTPREFIX + gameDir;
        profile.javaArgs = jvmArgs;
        LauncherProfiles.mainProfileJson.profiles.put(PROFILE_KEY, profile);
        LauncherProfiles.write();

        android.content.SharedPreferences.Editor prefs = LauncherPreferences.DEFAULT_PREF.edit()
                .putString(LauncherPreferences.PREF_KEY_CURRENT_PROFILE, PROFILE_KEY)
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

    private static JMinecraftVersionList.Version readVersion(String id) throws Exception {
        return Tools.GLOBAL_GSON.fromJson(Tools.read(Tools.DIR_HOME_VERSION + "/" + id + "/" + id + ".json"), JMinecraftVersionList.Version.class);
    }
}
