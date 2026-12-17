package net.kdt.pojavlaunch.services;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.util.Log;

import net.kdt.pojavlaunch.JavaGUILauncherActivity;
import net.kdt.pojavlaunch.Logger;
import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.multirt.MultiRTUtils;
import net.kdt.pojavlaunch.multirt.Runtime;
import net.kdt.pojavlaunch.prefs.LauncherPreferences;
import net.kdt.pojavlaunch.utils.JREUtils;

import org.lwjgl.glfw.CallbackBridge;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class InstallerService extends Service {
    public static final String EXTRA_ARGS = "javaArgs";
    private boolean mStarted;

    @Override
    public IBinder onBind(Intent intent) {
        String args = intent.getStringExtra(EXTRA_ARGS);
        if (!mStarted && args != null) {
            mStarted = true;
            new Thread(() -> run(Arrays.asList(args.split(" "))), "JREMainThread").start();
        }
        return new Binder();
    }

    private void run(List<String> installerArgs) {
        try {
            File log = new File(Tools.DIR_GAME_HOME, "latestlog.txt");
            if (!log.exists() && !log.createNewFile()) throw new IOException("Failed to create a new log file");
            Logger.start(log.getAbsolutePath());
            Tools.currentDisplayMetrics = getResources().getDisplayMetrics();
            CallbackBridge.physicalWidth = Tools.currentDisplayMetrics.widthPixels;
            CallbackBridge.physicalHeight = Tools.currentDisplayMetrics.heightPixels;

            File jar = new File(installerArgs.get(installerArgs.indexOf("-jar") + 1));
            int javaVersion = JavaGUILauncherActivity.getJavaVersion(jar);
            String runtimeName = javaVersion == -1 ? null : MultiRTUtils.getNearestJreName(javaVersion);
            if (runtimeName == null) throw new IOException("No Java runtime can run " + jar + " (Java " + javaVersion + ")");
            Runtime runtime = MultiRTUtils.forceReread(runtimeName);

            JREUtils.redirectAndPrintJRELog();
            List<String> javaArgs = new ArrayList<>();
            Tools.getCacioJavaArgs(javaArgs, runtime.javaVersion == 8, this);
            javaArgs.addAll(installerArgs);
            JREUtils.launchJavaVM(this, runtime, null, javaArgs, LauncherPreferences.PREF_CUSTOM_JAVA_ARGS);
        } catch (Throwable e) {
            Log.e("InstallerService", "Installer failed", e);
            Logger.appendToLog(Log.getStackTraceString(e));
            Tools.fullyExit();
        }
    }
}
