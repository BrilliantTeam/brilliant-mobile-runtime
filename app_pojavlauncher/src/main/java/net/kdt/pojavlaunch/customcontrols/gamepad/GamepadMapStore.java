package net.kdt.pojavlaunch.customcontrols.gamepad;

import android.util.Log;

import com.google.gson.JsonParseException;

import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.utils.FileUtils;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

public class GamepadMapStore {
    private static final File STORE_FILE = new File(Tools.DIR_DATA, "gamepad_map.json");
    private static GamepadMapStore sMapStore;
    private GamepadMap mInMenuMap;
    private GamepadMap mInGameMap;
    private static GamepadMapStore createDefault() {
        GamepadMapStore mapStore = new GamepadMapStore();
        mapStore.mInGameMap = GamepadMap.getDefaultGameMap();
        mapStore.mInMenuMap = GamepadMap.getDefaultMenuMap();
        return mapStore;
    }

    private static void loadIfNecessary() {
        if(sMapStore == null) return;
        load();
    }

    public static void load() {
        GamepadMapStore mapStore = null;
        if(STORE_FILE.exists() && STORE_FILE.canRead()) {
            try {
                String storeFileContent = Tools.read(STORE_FILE);
                mapStore = Tools.GLOBAL_GSON.fromJson(storeFileContent, GamepadMapStore.class);
            } catch (JsonParseException | IOException e) {
                Log.w("GamepadMapStore", "Map store failed to load!", e);
            }
        }
        if(mapStore == null) mapStore = createDefault();
        sMapStore = mapStore;
    }

    public static void save() throws IOException {
        if(sMapStore == null) throw new RuntimeException("Must load map store first!");
        FileUtils.ensureParentDirectory(STORE_FILE);
        String jsonData = Tools.GLOBAL_GSON.toJson(sMapStore);
        Tools.write(STORE_FILE.getAbsolutePath(), jsonData);
    }

    public static String exportJson() {
        if(sMapStore == null) load();
        return Tools.GLOBAL_GSON.toJson(sMapStore);
    }

    public static boolean importJson(String json) throws IOException {
        GamepadMapStore mapStore;
        try {
            mapStore = Tools.GLOBAL_GSON.fromJson(json, GamepadMapStore.class);
        } catch (JsonParseException e) {
            return false;
        }
        if(mapStore == null || !isComplete(mapStore.mInGameMap) || !isComplete(mapStore.mInMenuMap)) return false;
        sMapStore = mapStore;
        save();
        return true;
    }

    static boolean isComplete(GamepadMap map) {
        if(map == null) return false;
        for(Field field : GamepadMap.class.getFields()) {
            if(Modifier.isStatic(field.getModifiers())) continue;
            try {
                Object button = field.get(map);
                if(!(button instanceof GamepadEmulatedButton) || ((GamepadEmulatedButton) button).keycodes == null) return false;
            } catch (IllegalAccessException e) {
                return false;
            }
        }
        return true;
    }

    public static GamepadMap getGameMap() {
        loadIfNecessary();
        return sMapStore.mInGameMap;
    }

    public static GamepadMap getMenuMap() {
        loadIfNecessary();
        return sMapStore.mInMenuMap;
    }
}
