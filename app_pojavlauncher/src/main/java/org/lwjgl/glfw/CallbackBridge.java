package org.lwjgl.glfw;

import net.kdt.pojavlaunch.*;
import net.kdt.pojavlaunch.customcontrols.gamepad.direct.DirectGamepadEnableHandler;
import net.kdt.pojavlaunch.prefs.LauncherPreferences;

import android.content.*;
import android.util.DisplayMetrics;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.MotionEvent;

import androidx.annotation.Keep;
import androidx.annotation.Nullable;

import org.libsdl.app.SDLActivity;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import dalvik.annotation.optimization.CriticalNative;

public class CallbackBridge {
    private static final class SdlInput {
        static final Handler HANDLER;
        static {
            HandlerThread thread = new HandlerThread("SDLInput");
            thread.start();
            HANDLER = new Handler(thread.getLooper());
        }
    }

    private static final class Move implements Runnable {
        final boolean relative;
        float x, y;

        Move(boolean relative, float x, float y) {
            this.relative = relative;
            this.x = x;
            this.y = y;
        }

        @Override
        public void run() {
            float sendX, sendY;
            synchronized (Move.class) {
                if (sMove == this) sMove = null;
                sendX = x;
                sendY = y;
            }
            SDLActivity.onNativeMouse(0, MotionEvent.ACTION_MOVE, sendX, sendY, relative);
        }
    }

    private static Move sMove;

    private static void sdlMove(float x, float y, boolean relative) {
        synchronized (Move.class) {
            Move move = sMove;
            if (move != null && move.relative == relative) {
                if (relative) {
                    move.x += x;
                    move.y += y;
                } else {
                    move.x = x;
                    move.y = y;
                }
                return;
            }
            sMove = new Move(relative, x, y);
            SdlInput.HANDLER.post(sMove);
        }
    }

    private static void sdl(Runnable task) {
        synchronized (Move.class) {
            sMove = null;
            SdlInput.HANDLER.post(task);
        }
    }

    public static int touchTarget() {
        FutureTask<Integer> task = new FutureTask<>(CallbackBridge::nativeTouchTarget);
        sdl(task);
        try {
            return task.get(100, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            task.cancel(false);
            return -1;
        }
    }

    public static void setWindowAttrib(int attrib, int value) {
        sdl(() -> nativeSetWindowAttrib(attrib, value));
    }

    public static final Choreographer sChoreographer = Choreographer.getInstance();
    private static boolean isGrabbing = false;
    private static final ArrayList<GrabListener> grabListeners = new ArrayList<>();
    // Use a weak reference here to avoid possibly statically referencing a Context.
    private static @Nullable WeakReference<DirectGamepadEnableHandler> sDirectGamepadEnableHandler;
    
    public static final int CLIPBOARD_COPY = 2000;
    public static final int CLIPBOARD_PASTE = 2001;
    public static final int CLIPBOARD_OPEN = 2002;
    
    public static volatile int windowWidth, windowHeight;
    public static volatile int physicalWidth, physicalHeight;
    public static float mouseX, mouseY, deltaX, deltaY;
    public volatile static boolean holdingAlt, holdingCapslock, holdingCtrl,
            holdingNumlock, holdingShift;

    public static final boolean TRACE;
    public static final ByteBuffer sGamepadButtonBuffer;
    public static final FloatBuffer sGamepadAxisBuffer;
    public static boolean sGamepadDirectInput = false;
    public static boolean sdlControllerActive = false;
    private static int sMouseButtonState = 0;
    private static float sSentX, sSentY;

    public static void putMouseEventWithCoords(int button, float x, float y) {
        putMouseEventWithCoords(button, true, x, y);
        sChoreographer.postFrameCallbackDelayed(l -> putMouseEventWithCoords(button, false, x, y), 33);
    }

    public static void putMouseEventWithCoords(int button, boolean isDown, float x, float y /* , int dz, long nanos */) {
        if (!isGrabbing) sendCursorPos(x, y);
        sendMouseKeycode(button, CallbackBridge.getCurrentMods(), isDown);
    }


    public static void sendCursorPos(float x, float y) {
        float dx = x - sSentX;
        float dy = y - sSentY;
        mouseX = sSentX = x;
        mouseY = sSentY = y;
        nativeSendCursorPos(mouseX, mouseY);
        // HOVER_MOVE and MOVE are equivalent in SDL
        if (!MinecraftGLSurface.sdlEnabled) return;
        if (!isGrabbing)
            sdlMove(x, y, false);
        else if (dx != 0 || dy != 0)
            sdlMove(dx, dy, true);
    }

    /**
     * Sends keycodes if keycode is populated. Used for in-game controls.
     * Sends character if keychar is populated. Used for chat and text input.
     * You can refer to glfwSetKeyCallback for the arguments.
     * @param keycode LwjglGlfwKeycode
     * @param keychar Literal char. Modifier keys does not affect this.
     * @param scancode
     * @param modifiers The action is one of The action is one of GLFW_PRESS, or GLFW_RELEASE.
     *                  We don't have GLFW_REPEAT working.
     * @param isDown If its being pressed down or not. 1 is true.
     */
    public static void sendKeycode(int keycode, char keychar, int scancode, int modifiers, boolean isDown) {
        // TODO CHECK: This may cause input issue, not receive input!
        if(keycode != 0)  nativeSendKey(keycode,scancode,isDown ? 1 : 0, modifiers);
        // Only controlmaps goes through here, that means we need to block ISOControl or else
        // Minecraft tries to type :TAB: as a character in chat, fails, and then ignores the key,
        // breaking the tab autofill function in old versions. (like 1.12.2, 1.8.9).
        if(isDown && !Character.isISOControl(keychar)) {
            nativeSendCharMods(keychar,modifiers);
            nativeSendChar(keychar);
        }
        if (!MinecraftGLSurface.sdlEnabled) return;
        int androidKey = EfficientAndroidLWJGLKeycode.getAndroidKeycode(keycode);
        if(isDown){
            String text = keychar != 0 && !Character.isISOControl(keychar) ? String.valueOf(keychar) : null;
            sdl(() -> {
                SDLActivity.onNativeKeyDown(androidKey);
                if (text != null) SDLActivity.commitText(text);
            });
        } else sdl(() -> SDLActivity.onNativeKeyUp(androidKey));
        // If not in GUI and pressed a hotbar key, update HotbarView's last index for gesture
        // detection. This is still faulty but should be less so.
        if (isGrabbing()){
            if (keycode >= LwjglGlfwKeycode.GLFW_KEY_1 && keycode <= LwjglGlfwKeycode.GLFW_KEY_9){
                ((MainActivity) SDLActivity.getContext()).setmLastIndex(keycode - LwjglGlfwKeycode.GLFW_KEY_1);
            }
        }
    }

    public static void sendChar(char keychar, int modifiers){
        // Only an EditText goes through here, that means emojis are allowed, so no isISOControl
        // cause we might break emoji mods then.
        // See net/kdt/pojavlaunch/customcontrols/keyboard/TouchCharInput.java#L147 (onTextChanged)
        nativeSendCharMods(keychar,modifiers);
        nativeSendChar(keychar);
        if (!MinecraftGLSurface.sdlEnabled) return;
        SDLActivity.commitText(String.valueOf(keychar));
    }

    public static void sendKeyPress(int keyCode, int modifiers, boolean status) {
        sendKeyPress(keyCode, 0, modifiers, status);
    }

    public static void sendKeyPress(int keyCode, int scancode, int modifiers, boolean status) {
        sendKeyPress(keyCode, '\u0000', scancode, modifiers, status);
    }

    public static void sendKeyPress(int keyCode, char keyChar, int scancode, int modifiers, boolean status) {
        CallbackBridge.sendKeycode(keyCode, keyChar, scancode, modifiers, status);
    }

    public static void sendKeyPress(int keyCode, char keyChar, int modifiers, boolean status) {
        sendKeyPress(keyCode, keyChar, 0, modifiers, status);
    }

    public static void sendKeyPress(int keyCode) {
        sendKeyPress(keyCode, CallbackBridge.getCurrentMods(), true);
        sendKeyPress(keyCode, CallbackBridge.getCurrentMods(), false);
    }

    public static void sendMouseButton(int button, boolean status) {
        CallbackBridge.sendMouseKeycode(button, CallbackBridge.getCurrentMods(), status);
    }

    public static void sendMouseKeycode(int button, int modifiers, boolean isDown) {
        // if (isGrabbing()) DEBUG_STRING.append("MouseGrabStrace: " + android.util.Log.getStackTraceString(new Throwable()) + "\n");
        nativeSendMouseButton(button, isDown ? 1 : 0, modifiers);
        if (!MinecraftGLSurface.sdlEnabled) return;
        int aKey = -1;
        switch (button) {
            case LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_LEFT:
                aKey = MotionEvent.BUTTON_PRIMARY;
                break;
            case LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_RIGHT:
                aKey = MotionEvent.BUTTON_SECONDARY;
                break;
            case LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_MIDDLE:
                aKey = MotionEvent.BUTTON_TERTIARY;
                break;
            // Yes, back and forward are flipped, for some reason it's just flipped on SDL, don't ask
            case LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_5:
                aKey = MotionEvent.BUTTON_BACK;
                break;
            case LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_4:
                aKey = MotionEvent.BUTTON_FORWARD;
                break;
        }
        // This is disgusting. We need to do this weird stuff because this actually expects
        // MotionEvent.getButtonState(), which gives a state that does not include the key that was
        // released.
        // This really needs to be rewritten to get the MotionEvent itself...oh well
        if (aKey != -1) {
            if (isDown) {
                sMouseButtonState |= aKey;
            } else {
                sMouseButtonState &= ~aKey;
            }
            boolean grabbed = isGrabbing;
            int state = sMouseButtonState;
            float x = grabbed ? 0 : mouseX;
            float y = grabbed ? 0 : mouseY;
            sdl(() -> SDLActivity.onNativeMouse(state, isDown ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_UP, x, y, grabbed));
        }
    }

    public static void sendMouseKeycode(int keycode) {
        sendMouseKeycode(keycode, CallbackBridge.getCurrentMods(), true);
        sendMouseKeycode(keycode, CallbackBridge.getCurrentMods(), false);
    }
    
    public static void sendScroll(float xoffset, float yoffset) {
        nativeSendScroll(xoffset, yoffset);
        if (!MinecraftGLSurface.sdlEnabled) return;
        sdl(() -> SDLActivity.onNativeMouse(0, MotionEvent.ACTION_SCROLL, xoffset, yoffset, false));
    }

    public static void sendUpdateWindowSize(int w, int h) {
        nativeSendScreenSize(w, h);
    }

    public static boolean isGrabbing() {
        // Avoid going through the JNI each time.
        return isGrabbing;
    }

    // Called from JRE side
    @SuppressWarnings("unused")
    @Keep
    public static @Nullable String accessAndroidClipboard(int type, String copy) {
        switch (type) {
            case CLIPBOARD_COPY:
                MainActivity.GLOBAL_CLIPBOARD.setPrimaryClip(ClipData.newPlainText("Copy", copy));
                return null;

            case CLIPBOARD_PASTE:
                if (MainActivity.GLOBAL_CLIPBOARD.hasPrimaryClip() && MainActivity.GLOBAL_CLIPBOARD.getPrimaryClipDescription().hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)) {
                    return MainActivity.GLOBAL_CLIPBOARD.getPrimaryClip().getItemAt(0).getText().toString();
                } else {
                    return "";
                }

            case CLIPBOARD_OPEN:
                MainActivity.openLink(copy);
                return null;
            default: return null;
        }
    }

    // Notification types
    public static final int NOTIF_TYPE_SDL = 0;

    // Notification actions
    public static final int ACTION_INIT_LAUNCHER_INTEGRATION = 0;
    public static final int ACTION_SEND_TEXTBOX_RECT = 1;
    public static final int ACTION_INIT_CONTROLLER = 2;
    public static final int ACTION_DEINIT_CONTROLLER = 3;
    public static final int ACTION_START_TEXT_INPUT = 4;
    public static final int ACTION_STOP_TEXT_INPUT = 5;
    /**
     * Used for any sort of notification that needs to be given from the JRE side
     * @return if notification successful
     */
    // Called from JRE side via jni
    @SuppressWarnings("unused")
    @Keep
    public static boolean notifyLauncher(int type, int... action) {
        switch (type) {
            case NOTIF_TYPE_SDL:
                if (action[0] == ACTION_INIT_LAUNCHER_INTEGRATION) {
                    try {
                        // We need to load this ourselves because some mods skip loading it due to
                        // broken logic somewhere.
                        System.loadLibrary("SDL3");
                        System.loadLibrary("SDL2");
                        org.libsdl.app.SDL.setupJNI();
                        MinecraftGLSurface.sdlEnabled = true;
                        if (SDLActivity.getSDLSurface() != null) {
                            // Notifies SDL of native surface res which is needed for proper input handling
                            SDLActivity.getSDLSurface().nativeResize(windowWidth, windowHeight);
                        }
                        Logger.appendToLog("Brilliant: SDL support enabled!");
                        return true;
                    } catch (Exception e){
                        Logger.appendToLog("Brilliant: Failed to initialize SDL launcher-side integration! We will likely crash");
                    }
                }
                if (action[0] == ACTION_SEND_TEXTBOX_RECT) {
                    // implement
                }
                if (action[0] == ACTION_INIT_CONTROLLER) {
                    sdlControllerActive = true;
                    onDirectInputEnable();
                }
                if (action[0] == ACTION_DEINIT_CONTROLLER) {
                    sdlControllerActive = false;
                    onDirectInputEnable();
                }
                if (action[0] == ACTION_START_TEXT_INPUT || action[0] == ACTION_STOP_TEXT_INPUT) {
                    boolean show = action[0] == ACTION_START_TEXT_INPUT;
                    net.kdt.pojavlaunch.Tools.runOnUiThread(() -> {
                        net.kdt.pojavlaunch.customcontrols.keyboard.TouchCharInput input = net.kdt.pojavlaunch.MainActivity.touchCharInput;
                        if (input == null) return;
                        if (!show) input.disable();
                        else if (net.kdt.pojavlaunch.customcontrols.keyboard.TouchCharInput.autoShowAllowed()) input.enable();
                    });
                    return true;
                }

        }
        return false;
    }

    public static int getCurrentMods() {
        int currMods = 0;
        if (holdingAlt) {
            currMods |= LwjglGlfwKeycode.GLFW_MOD_ALT;
        } if (holdingCapslock) {
            currMods |= LwjglGlfwKeycode.GLFW_MOD_CAPS_LOCK;
        } if (holdingCtrl) {
            currMods |= LwjglGlfwKeycode.GLFW_MOD_CONTROL;
        } if (holdingNumlock) {
            currMods |= LwjglGlfwKeycode.GLFW_MOD_NUM_LOCK;
        } if (holdingShift) {
            currMods |= LwjglGlfwKeycode.GLFW_MOD_SHIFT;
        }
        return currMods;
    }

    public static void setModifiers(int keyCode, boolean isDown){
        switch (keyCode){
            case LwjglGlfwKeycode.GLFW_KEY_LEFT_SHIFT:
                CallbackBridge.holdingShift = isDown;
                return;

            case LwjglGlfwKeycode.GLFW_KEY_LEFT_CONTROL:
                CallbackBridge.holdingCtrl = isDown;
                return;

            case LwjglGlfwKeycode.GLFW_KEY_LEFT_ALT:
                CallbackBridge.holdingAlt = isDown;
                return;

            case LwjglGlfwKeycode.GLFW_KEY_CAPS_LOCK:
                CallbackBridge.holdingCapslock = isDown;
                return;

            case LwjglGlfwKeycode.GLFW_KEY_NUM_LOCK:
                CallbackBridge.holdingNumlock = isDown;
        }
    }

    //Called from JRE side
    @SuppressWarnings("unused")
    @Keep
    private static void onDirectInputEnable() {
        Log.i("CallbackBridge", "onDirectInputEnable()");
        DirectGamepadEnableHandler enableHandler = Tools.getWeakReference(sDirectGamepadEnableHandler);
        if(enableHandler != null) enableHandler.onDirectGamepadEnabled();
        sGamepadDirectInput = true;
    }

    //Called from JRE side
    @SuppressWarnings("unused")
    @Keep
    private static void onGrabStateChanged(final boolean grabbing) {
        if (isGrabbing != grabbing && windowWidth > 0 && windowHeight > 0) {
            mouseX = sSentX = windowWidth / 2f;
            mouseY = sSentY = windowHeight / 2f;
        }
        isGrabbing = grabbing;
        sChoreographer.postFrameCallbackDelayed((time) -> {
            // If the grab re-changed, skip notify process
            if(isGrabbing != grabbing) return;

            System.out.println("Grab changed : " + grabbing);
            synchronized (grabListeners) {
                for (GrabListener g : grabListeners) g.onGrabState(grabbing);
            }

        }, 16);

    }
    public static void addGrabListener(GrabListener listener) {
        synchronized (grabListeners) {
            listener.onGrabState(isGrabbing);
            grabListeners.add(listener);
        }
    }
    public static void removeGrabListener(GrabListener listener) {
        synchronized (grabListeners) {
            grabListeners.remove(listener);
        }
    }

    public static FloatBuffer createGamepadAxisBuffer() {
        ByteBuffer axisByteBuffer = nativeCreateGamepadAxisBuffer();
        // NOTE: hardcoded order (also in jre_lwjgl3glfw CallbackBridge)
        return axisByteBuffer.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
    }

    public static void setDirectGamepadEnableHandler(DirectGamepadEnableHandler h) {
        sDirectGamepadEnableHandler = new WeakReference<>(h);
    }
    @Keep // Used to implement glfwGetWindowContentScale for imgui-java
    private static float getAndroidDPI(){
        DisplayMetrics metrics = new DisplayMetrics();
        metrics.setToDefaults();
        // Multiply by scale factor because we scale the resolution on this, so we also scale DPI on it
        return metrics.density * LauncherPreferences.PREF_SCALE_FACTOR;
    }

    @Keep @CriticalNative public static native void nativeSetUseInputStackQueue(boolean useInputStackQueue);

    @Keep @CriticalNative private static native boolean nativeSendChar(char codepoint);
    // GLFW: GLFWCharModsCallback deprecated, but is Minecraft still use?
    @Keep @CriticalNative private static native boolean nativeSendCharMods(char codepoint, int mods);
    @Keep @CriticalNative private static native void nativeSendKey(int key, int scancode, int action, int mods);
    // private static native void nativeSendCursorEnter(int entered);
    @Keep @CriticalNative private static native void nativeSendCursorPos(float x, float y);
    @Keep @CriticalNative private static native void nativeSendMouseButton(int button, int action, int mods);
    @Keep @CriticalNative private static native void nativeSendScroll(double xoffset, double yoffset);
    @Keep @CriticalNative private static native void nativeSendScreenSize(int width, int height);
    @Keep public static native int nativeTouchTarget();
    public static native void nativeSetWindowAttrib(int attrib, int value);
    private static native ByteBuffer nativeCreateGamepadButtonBuffer();
    private static native ByteBuffer nativeCreateGamepadAxisBuffer();
    private static native boolean nativeInputTrace();
    static {
        System.loadLibrary("pojavexec");
        TRACE = nativeInputTrace();
        sGamepadButtonBuffer = nativeCreateGamepadButtonBuffer();
        sGamepadAxisBuffer = createGamepadAxisBuffer();
    }
}

