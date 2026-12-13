/*
 * V3 input bridge implementation.
 *
 * Status:
 * - Active development
 * - Works with some bugs:
 *  + Modded versions gives broken stuff..
 *
 * 
 * - Implements glfwSetCursorPos() to handle grab camera pos correctly.
 */
 
#include <assert.h>
#include <dlfcn.h>
#include <jni.h>
#include <libgen.h>
#include <stdlib.h>
#include <string.h>
#include <stdatomic.h>
#include <math.h>
#include <stdbool.h>
#include <sys/system_properties.h>
#include <android/log.h>

#define TAG __FILE_NAME__
#include "log.h"
#include "utils.h"
#include "environ/environ.h"
#include "jvm_hooks/jvm_hooks.h"

#define EVENT_TYPE_CHAR 1000
#define EVENT_TYPE_CHAR_MODS 1001
#define EVENT_TYPE_CURSOR_ENTER 1002
#define EVENT_TYPE_KEY 1005
#define EVENT_TYPE_MOUSE_BUTTON 1006
#define EVENT_TYPE_SCROLL 1007



static void registerFunctions(JNIEnv *env);

jint JNI_OnLoad(JavaVM* vm, __attribute__((unused)) void* reserved) {
    if (pojav_environ->dalvikJavaVMPtr == NULL) {
        LOGI("Saving DVM environ...");
        //Save dalvik global JavaVM pointer
        pojav_environ->dalvikJavaVMPtr = vm;
        // Sets up the stuff that GLFW/JVM needs to communicate to Android
        // These methods are called from GLFW/JVM and connect to Android-side impls
        // These aren't separated out into a method because these can be ran so long as we are in Android-land
        // so that means this library must be loaded at least once in Android-land
        JNIEnv *dvEnv;
        (*vm)->GetEnv(vm, (void**) &dvEnv, JNI_VERSION_1_4);
        pojav_environ->bridgeClazz = (*dvEnv)->NewGlobalRef(dvEnv,(*dvEnv) ->FindClass(dvEnv,"org/lwjgl/glfw/CallbackBridge"));
        pojav_environ->method_accessAndroidClipboard = (*dvEnv)->GetStaticMethodID(dvEnv, pojav_environ->bridgeClazz, "accessAndroidClipboard", "(ILjava/lang/String;)Ljava/lang/String;");
        pojav_environ->method_onGrabStateChanged = (*dvEnv)->GetStaticMethodID(dvEnv, pojav_environ->bridgeClazz, "onGrabStateChanged", "(Z)V");
        pojav_environ->method_onDirectInputEnable = (*dvEnv)->GetStaticMethodID(dvEnv, pojav_environ->bridgeClazz, "onDirectInputEnable", "()V");
        pojav_environ->method_getAndroidDPI = (*dvEnv)->GetStaticMethodID(dvEnv, pojav_environ->bridgeClazz, "getAndroidDPI", "()F");
        pojav_environ->method_notifyLauncher = (*dvEnv)->GetStaticMethodID(dvEnv, pojav_environ->bridgeClazz, "notifyLauncher", "(I[I)Z");
        pojav_environ->isUseStackQueueCall = JNI_FALSE;
    } else if (pojav_environ->dalvikJavaVMPtr != vm) {
        LOGI("Saving JVM environ...");
        pojav_environ->runtimeJavaVMPtr = vm;
        JNIEnv *vmEnv;
        (*pojav_environ->runtimeJavaVMPtr)->GetEnv(pojav_environ->runtimeJavaVMPtr, (void**) &vmEnv, JNI_VERSION_1_4);
        hookExec(vmEnv);
        installLwjglDlopenHook(vmEnv);
        installEMUIIteratorMititgation(vmEnv);
    }

    if(pojav_environ->dalvikJavaVMPtr == vm) {
        //perform in all DVM instances, not only during first ever set up
        JNIEnv *env;
        (*vm)->GetEnv(vm, (void**) &env, JNI_VERSION_1_4);
        registerFunctions(env);
    }
    pojav_environ->isGrabbing = JNI_FALSE;
    
    return JNI_VERSION_1_4;
}

// Sets up the stuff that Android needs to communicate to GLFW/JVM
// These methods are called from Android and connect to GLFW/JVM-side impls
// These are separated out into a method because GLFW loads much later than when we need to dlopen
// pojavexec since it does more than just GLFW.
// TODO: Add checks in case someone forgets to run this method. Probably see if pojav_environ->vmGlfwClass is null or not
JNIEXPORT void JNICALL Java_org_lwjgl_glfw_GLFW_nativeInitializeGLFWNativeBridge(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz) {
    JNIEnv *vmEnv;
    (*pojav_environ->runtimeJavaVMPtr)->GetEnv(pojav_environ->runtimeJavaVMPtr, (void**) &vmEnv, JNI_VERSION_1_4);
    pojav_environ->vmGlfwClass = (*vmEnv)->NewGlobalRef(vmEnv, (*vmEnv)->FindClass(vmEnv, "org/lwjgl/glfw/GLFW"));
    pojav_environ->method_glftSetWindowAttrib = (*vmEnv)->GetStaticMethodID(vmEnv, pojav_environ->vmGlfwClass, "glfwSetWindowAttrib", "(JII)V");
    pojav_environ->method_internalWindowSizeChanged = (*vmEnv)->GetStaticMethodID(vmEnv, pojav_environ->vmGlfwClass, "internalWindowSizeChanged", "(J)V");
    pojav_environ->method_internalChangeMonitorSize = (*vmEnv)->GetStaticMethodID(vmEnv, pojav_environ->vmGlfwClass, "internalChangeMonitorSize", "(II)V");
    jfieldID field_keyDownBuffer = (*vmEnv)->GetStaticFieldID(vmEnv, pojav_environ->vmGlfwClass, "keyDownBuffer", "Ljava/nio/ByteBuffer;");
    jobject keyDownBufferJ = (*vmEnv)->GetStaticObjectField(vmEnv, pojav_environ->vmGlfwClass, field_keyDownBuffer);
    pojav_environ->keyDownBuffer = (*vmEnv)->GetDirectBufferAddress(vmEnv, keyDownBufferJ);
    jfieldID field_mouseDownBuffer = (*vmEnv)->GetStaticFieldID(vmEnv, pojav_environ->vmGlfwClass, "mouseDownBuffer", "Ljava/nio/ByteBuffer;");
    jobject mouseDownBufferJ = (*vmEnv)->GetStaticObjectField(vmEnv, pojav_environ->vmGlfwClass, field_mouseDownBuffer);
    pojav_environ->mouseDownBuffer = (*vmEnv)->GetDirectBufferAddress(vmEnv, mouseDownBufferJ);
}

#define ADD_CALLBACK_WWIN(NAME) \
JNIEXPORT jlong JNICALL Java_org_lwjgl_glfw_GLFW_nglfwSet##NAME##Callback(JNIEnv * env, jclass cls, jlong window, jlong callbackptr) { \
    void** oldCallback = (void**) &pojav_environ->GLFW_invoke_##NAME; \
    pojav_environ->GLFW_invoke_##NAME = (GLFW_invoke_##NAME##_func*) (uintptr_t) callbackptr; \
    return (jlong) (uintptr_t) *oldCallback; \
}

ADD_CALLBACK_WWIN(Char)
ADD_CALLBACK_WWIN(CharMods)
ADD_CALLBACK_WWIN(CursorEnter)
ADD_CALLBACK_WWIN(CursorPos)
ADD_CALLBACK_WWIN(Key)
ADD_CALLBACK_WWIN(MouseButton)
ADD_CALLBACK_WWIN(Scroll)

#undef ADD_CALLBACK_WWIN

void updateMonitorSize(int width, int height) {
    (*pojav_environ->glfwThreadVmEnv)->CallStaticVoidMethod(pojav_environ->glfwThreadVmEnv, pojav_environ->vmGlfwClass, pojav_environ->method_internalChangeMonitorSize, width, height);
}
void updateWindowSize(void* window) {
    (*pojav_environ->glfwThreadVmEnv)->CallStaticVoidMethod(pojav_environ->glfwThreadVmEnv, pojav_environ->vmGlfwClass, pojav_environ->method_internalWindowSizeChanged, (jlong)window);
}

void pojavPumpEvents(void* window) {
    if(pojav_environ->shouldUpdateMouse) {
        // Floored because some anticheats (Hypixel) don't like the input being too accurate.
        // Actual GLFW actually uses doubles so this is totally wrong on their end.
        pojav_environ->GLFW_invoke_CursorPos(window, floor(pojav_environ->cursorX),
                                             floor(pojav_environ->cursorY));
    }
    if(pojav_environ->shouldUpdateMonitorSize) {
        updateWindowSize(window);
    }

    size_t index = pojav_environ->outEventIndex;
    size_t targetIndex = pojav_environ->outTargetIndex;

    while (targetIndex != index) {
        GLFWInputEvent event = pojav_environ->events[index];
        switch (event.type) {
            case EVENT_TYPE_CHAR:
                if(pojav_environ->GLFW_invoke_Char) pojav_environ->GLFW_invoke_Char(window, event.i1);
                break;
            case EVENT_TYPE_CHAR_MODS:
                if(pojav_environ->GLFW_invoke_CharMods) pojav_environ->GLFW_invoke_CharMods(window, event.i1, event.i2);
                break;
            case EVENT_TYPE_KEY:
                if(pojav_environ->GLFW_invoke_Key) pojav_environ->GLFW_invoke_Key(window, event.i1, event.i2, event.i3, event.i4);
                break;
            case EVENT_TYPE_MOUSE_BUTTON:
                if(pojav_environ->GLFW_invoke_MouseButton) pojav_environ->GLFW_invoke_MouseButton(window, event.i1, event.i2, event.i3);
                break;
            case EVENT_TYPE_CURSOR_ENTER:
                if(pojav_environ->GLFW_invoke_CursorEnter) pojav_environ->GLFW_invoke_CursorEnter(window, event.i1);
                break;
            case EVENT_TYPE_SCROLL:
                if(pojav_environ->GLFW_invoke_Scroll) pojav_environ->GLFW_invoke_Scroll(window, event.i1, event.i2);
                break;
        }

        index++;
        if (index >= EVENT_WINDOW_SIZE)
            index -= EVENT_WINDOW_SIZE;
    }

    // The out target index is updated by the rewinder
}

/** Prepare the library for sending out callbacks to all windows */
void pojavStartPumping() {
    size_t counter = atomic_load_explicit(&pojav_environ->eventCounter, memory_order_acquire);
    size_t index = pojav_environ->outEventIndex;

    unsigned targetIndex = index + counter;
    if (targetIndex >= EVENT_WINDOW_SIZE)
        targetIndex -= EVENT_WINDOW_SIZE;

    // Only accessed by one unique thread, no need for atomic store
    pojav_environ->inEventCount = counter;
    pojav_environ->outTargetIndex = targetIndex;

    //PumpEvents is called for every window, so this logic should be there in order to correctly distribute events to all windows.
    if((pojav_environ->cLastX != pojav_environ->cursorX || pojav_environ->cLastY != pojav_environ->cursorY) && pojav_environ->GLFW_invoke_CursorPos) {
        pojav_environ->cLastX = pojav_environ->cursorX;
        pojav_environ->cLastY = pojav_environ->cursorY;
        pojav_environ->shouldUpdateMouse = true;
    }
    if(pojav_environ->shouldUpdateMonitorSize) {
        // Perform a monitor size update here to avoid doing it on every single window
        updateMonitorSize(pojav_environ->savedWidth, pojav_environ->savedHeight);
        // Mark the monitor size as consumed (since GLFW was made aware of it)
        pojav_environ->monitorSizeConsumed = true;
    }
}

/** Prepare the library for the next round of new events */
void pojavStopPumping() {
    pojav_environ->outEventIndex = pojav_environ->outTargetIndex;

    // New events may have arrived while pumping, so remove only the difference before the start and end of execution
    atomic_fetch_sub_explicit(&pojav_environ->eventCounter, pojav_environ->inEventCount, memory_order_acquire);
    // Make sure the next frame won't send mouse or monitor updates if it's unnecessary
    pojav_environ->shouldUpdateMouse = false;
    // Only reset the update flag if the monitor size was consumed by pojavStartPumping. This
    // will delay the update to next frame if it had occured between pojavStartPumping and pojavStopPumping,
    // but it's better than not having it apply at all
    if(pojav_environ->shouldUpdateMonitorSize && pojav_environ->monitorSizeConsumed) {
        pojav_environ->shouldUpdateMonitorSize = false;
        pojav_environ->monitorSizeConsumed = false;
    }

}

JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_GLFW_nglfwGetCursorPos(JNIEnv *env, __attribute__((unused)) jclass clazz, __attribute__((unused)) jlong window, jobject xpos,
                                          jobject ypos) {
    *(double*)(*env)->GetDirectBufferAddress(env, xpos) = pojav_environ->cursorX;
    *(double*)(*env)->GetDirectBufferAddress(env, ypos) = pojav_environ->cursorY;
}

JNIEXPORT void JNICALL JavaCritical_org_lwjgl_glfw_GLFW_nglfwGetCursorPosA(__attribute__((unused)) jlong window, jint lengthx, jdouble* xpos, jint lengthy, jdouble* ypos) {
    *xpos = pojav_environ->cursorX;
    *ypos = pojav_environ->cursorY;
}

JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_GLFW_nglfwGetCursorPosA(JNIEnv *env, __attribute__((unused)) jclass clazz, __attribute__((unused)) jlong window,
                                            jdoubleArray xpos, jdoubleArray ypos) {
    (*env)->SetDoubleArrayRegion(env, xpos, 0,1, &pojav_environ->cursorX);
    (*env)->SetDoubleArrayRegion(env, ypos, 0,1, &pojav_environ->cursorY);
}

JNIEXPORT void JNICALL JavaCritical_org_lwjgl_glfw_GLFW_glfwSetCursorPos(__attribute__((unused)) jlong window, jdouble xpos,
                                                                         jdouble ypos) {
    pojav_environ->cLastX = pojav_environ->cursorX = xpos;
    pojav_environ->cLastY = pojav_environ->cursorY = ypos;
}

JNIEXPORT void JNICALL
Java_org_lwjgl_glfw_GLFW_glfwSetCursorPos(__attribute__((unused)) JNIEnv *env, __attribute__((unused)) jclass clazz, __attribute__((unused)) jlong window, jdouble xpos,
                                          jdouble ypos) {
    JavaCritical_org_lwjgl_glfw_GLFW_glfwSetCursorPos(window, xpos, ypos);
}



#define TRACE(...) __android_log_print(ANDROID_LOG_INFO, "BrilliantInput", __VA_ARGS__)

bool brilliant_input_trace(void) {
    static int enabled = -1;
    if (enabled < 0) {
        char value[PROP_VALUE_MAX] = {0};
        __system_property_get("debug.brilliant.input", value);
        enabled = value[0] == '1';
    }
    return enabled;
}

JNIEXPORT jboolean JNICALL Java_org_lwjgl_glfw_CallbackBridge_nativeInputTrace(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz) {
    return brilliant_input_trace();
}

void sendData(int type, int i1, int i2, int i3, int i4) {
    GLFWInputEvent *event = &pojav_environ->events[pojav_environ->inEventIndex];
    event->type = type;
    event->i1 = i1;
    event->i2 = i2;
    event->i3 = i3;
    event->i4 = i4;

    if (++pojav_environ->inEventIndex >= EVENT_WINDOW_SIZE)
        pojav_environ->inEventIndex -= EVENT_WINDOW_SIZE;

    atomic_fetch_add_explicit(&pojav_environ->eventCounter, 1, memory_order_acquire);
}

void critical_set_stackqueue(jboolean use_input_stack_queue) {
    pojav_environ->isUseStackQueueCall = (int) use_input_stack_queue;
}

void noncritical_set_stackqueue(__attribute__((unused)) JNIEnv *env, __attribute__((unused)) jclass clazz, jboolean use_input_stack_queue) {
    critical_set_stackqueue(use_input_stack_queue);
}

JNIEXPORT jstring JNICALL Java_org_lwjgl_glfw_CallbackBridge_nativeClipboard(JNIEnv* env, __attribute__((unused)) jclass clazz, jint action, jbyteArray copySrc) {
#ifdef DEBUG
    LOGD("Debug: Clipboard access is going on\n", pojav_environ->isUseStackQueueCall);
#endif

    JNIEnv *dalvikEnv;
    (*pojav_environ->dalvikJavaVMPtr)->AttachCurrentThread(pojav_environ->dalvikJavaVMPtr, &dalvikEnv, NULL);
    assert(dalvikEnv != NULL);
    assert(pojav_environ->bridgeClazz != NULL);

    LOGD("Clipboard: Converting string\n");
    char *copySrcC;
    jstring copyDst = NULL;
    if (copySrc) {
        copySrcC = (char *)((*env)->GetByteArrayElements(env, copySrc, NULL));
        copyDst = (*dalvikEnv)->NewStringUTF(dalvikEnv, copySrcC);
    }

    LOGD("Clipboard: Calling 2nd\n");
    jstring pasteDst = convertStringJVM(dalvikEnv, env, (jstring) (*dalvikEnv)->CallStaticObjectMethod(dalvikEnv, pojav_environ->bridgeClazz, pojav_environ->method_accessAndroidClipboard, action, copyDst));

    if (copySrc) {
        (*dalvikEnv)->DeleteLocalRef(dalvikEnv, copyDst);
        (*env)->ReleaseByteArrayElements(env, copySrc, (jbyte *)copySrcC, 0);
    }
    (*pojav_environ->dalvikJavaVMPtr)->DetachCurrentThread(pojav_environ->dalvikJavaVMPtr);
    return pasteDst;
}

JNIEXPORT jboolean JNICALL JavaCritical_org_lwjgl_glfw_CallbackBridge_nativeSetInputReady(jboolean inputReady) {
#ifdef DEBUG
    LOGD("Debug: Changing input state, isReady=%d, pojav_environ->isUseStackQueueCall=%d\n", inputReady, pojav_environ->isUseStackQueueCall);
#endif
    LOGI("Input ready: %i", inputReady);
    pojav_environ->isInputReady = inputReady;
    return pojav_environ->isUseStackQueueCall;
}

JNIEXPORT jboolean JNICALL Java_org_lwjgl_glfw_CallbackBridge_nativeSetInputReady(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz, jboolean inputReady) {
    return JavaCritical_org_lwjgl_glfw_CallbackBridge_nativeSetInputReady(inputReady);
}

JNIEXPORT void JNICALL Java_org_lwjgl_glfw_CallbackBridge_nativeSetGrabbing(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz, jboolean grabbing) {
    TRY_ATTACH_ENV(dvm_env, pojav_environ->dalvikJavaVMPtr, "nativeSetGrabbing failed!\n", return;);
    if (brilliant_input_trace()) TRACE("grab %s", grabbing ? "on" : "off");
    (*dvm_env)->CallStaticVoidMethod(dvm_env, pojav_environ->bridgeClazz, pojav_environ->method_onGrabStateChanged, grabbing);
    pojav_environ->isGrabbing = grabbing;
}

JNIEXPORT jboolean JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeEnableGamepadDirectInput(__attribute__((unused)) JNIEnv *env, __attribute__((unused))  jclass clazz) {
    TRY_ATTACH_ENV(dvm_env, pojav_environ->dalvikJavaVMPtr, "nativeEnableGamepadDirectInput failed!\n", return JNI_FALSE;);
    (*dvm_env)->CallStaticVoidMethod(dvm_env, pojav_environ->bridgeClazz, pojav_environ->method_onDirectInputEnable);
    return JNI_TRUE;
}

JNIEXPORT jfloat JNICALL Java_org_lwjgl_glfw_CallbackBridge_nativeGetAndroidDPI(JNIEnv* env, __attribute__((unused)) jclass clazz) {
    TRY_ATTACH_ENV(dvm_env, pojav_environ->dalvikJavaVMPtr, "getAndroidDPI failed!\n",);
    jfloat result = (*dvm_env)->CallStaticFloatMethod(dvm_env, pojav_environ->bridgeClazz,
                                                      pojav_environ->method_getAndroidDPI);
    return result;
}

JNIEXPORT jboolean JNICALL Java_org_lwjgl_glfw_CallbackBridge_nativeNotifyLauncher(JNIEnv* env, __attribute__((unused)) jclass clazz, jint type, jintArray action) {
    TRY_ATTACH_ENV(dvm_env, pojav_environ->dalvikJavaVMPtr, "nativeNotifyLauncher failed!\n",);
    jboolean result = (*dvm_env)->CallStaticBooleanMethod(dvm_env, pojav_environ->bridgeClazz,
                                                      pojav_environ->method_notifyLauncher, type, convertIntArrayJVM(env, dvm_env, action));
    return result;
}

jboolean critical_send_char(jchar codepoint) {
    if (pojav_environ->GLFW_invoke_Char && pojav_environ->isInputReady) {
        if (brilliant_input_trace()) TRACE("glfw char U+%04X", codepoint);
        if (pojav_environ->isUseStackQueueCall) {
            sendData(EVENT_TYPE_CHAR, codepoint, 0, 0, 0);
        } else {
            pojav_environ->GLFW_invoke_Char((void*) pojav_environ->showingWindow, (unsigned int) codepoint);
        }
        return JNI_TRUE;
    }
    return JNI_FALSE;
}

jboolean noncritical_send_char(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz, jchar codepoint) {
    return critical_send_char(codepoint);
}

jboolean critical_send_char_mods(jchar codepoint, jint mods) {
    if (pojav_environ->GLFW_invoke_CharMods && pojav_environ->isInputReady) {
        if (pojav_environ->isUseStackQueueCall) {
            sendData(EVENT_TYPE_CHAR_MODS, (int) codepoint, mods, 0, 0);
        } else {
            pojav_environ->GLFW_invoke_CharMods((void*) pojav_environ->showingWindow, codepoint, mods);
        }
        return JNI_TRUE;
    }
    return JNI_FALSE;
}

jboolean noncritical_send_char_mods(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz, jchar codepoint, jint mods) {
    return critical_send_char_mods(codepoint, mods);
}
/*
JNIEXPORT void JNICALL Java_org_lwjgl_glfw_CallbackBridge_nativeSendCursorEnter(JNIEnv* env, jclass clazz, jint entered) {
    if (pojav_environ->GLFW_invoke_CursorEnter && pojav_environ->isInputReady) {
        pojav_environ->GLFW_invoke_CursorEnter(pojav_environ->showingWindow, entered);
    }
}
*/

void critical_send_cursor_pos(jfloat x, jfloat y) {
#ifdef DEBUG
    LOGD("Sending cursor position \n");
#endif
    if (pojav_environ->GLFW_invoke_CursorPos && pojav_environ->isInputReady) {
        if (brilliant_input_trace()) TRACE("glfw cursor x=%.1f y=%.1f", x, y);
#ifdef DEBUG
        LOGD("pojav_environ->GLFW_invoke_CursorPos && pojav_environ->isInputReady \n");
#endif
        if (!pojav_environ->isCursorEntered) {
            if (pojav_environ->GLFW_invoke_CursorEnter) {
                pojav_environ->isCursorEntered = true;
                if (pojav_environ->isUseStackQueueCall) {
                    sendData(EVENT_TYPE_CURSOR_ENTER, 1, 0, 0, 0);
                } else {
                    pojav_environ->GLFW_invoke_CursorEnter((void*) pojav_environ->showingWindow, 1);
                }
            }
        }

        if (!pojav_environ->isUseStackQueueCall) {
            // Truncated by int cast in LWJGLX
            pojav_environ->GLFW_invoke_CursorPos((void*) pojav_environ->showingWindow, (double) (x), (double) (y));
        } else {
            // Floored in pojavPumpEvents
            pojav_environ->cursorX = x;
            pojav_environ->cursorY = y;
        }
    }
}

void noncritical_send_cursor_pos(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz,  jfloat x, jfloat y) {
    critical_send_cursor_pos(x, y);
}
#define max(a,b) \
   ({ __typeof__ (a) _a = (a); \
       __typeof__ (b) _b = (b); \
     _a > _b ? _a : _b; })
void critical_send_key(jint key, jint scancode, jint action, jint mods) {
    if (pojav_environ->GLFW_invoke_Key && pojav_environ->isInputReady) {
        if (brilliant_input_trace()) TRACE("glfw key %s %d mods=0x%x", action ? "down" : "up", key, mods);
        pojav_environ->keyDownBuffer[max(0, key-31)] = (jbyte) action;
        if (pojav_environ->isUseStackQueueCall) {
            sendData(EVENT_TYPE_KEY, key, scancode, action, mods);
        } else {
            pojav_environ->GLFW_invoke_Key((void*) pojav_environ->showingWindow, key, scancode, action, mods);
        }
    }
}
void noncritical_send_key(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz, jint key, jint scancode, jint action, jint mods) {
    critical_send_key(key, scancode, action, mods);
}

void critical_send_mouse_button(jint button, jint action, jint mods) {
    if (pojav_environ->GLFW_invoke_MouseButton && pojav_environ->isInputReady) {
        if (brilliant_input_trace()) TRACE("glfw button %s %d", action ? "down" : "up", button);
        pojav_environ->mouseDownBuffer[max(0, button)] = (jbyte) action;
        if (pojav_environ->isUseStackQueueCall) {
            sendData(EVENT_TYPE_MOUSE_BUTTON, button, action, mods, 0);
        } else {
            pojav_environ->GLFW_invoke_MouseButton((void*) pojav_environ->showingWindow, button, action, mods);
        }
    }
}

void noncritical_send_mouse_button(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz, jint button, jint action, jint mods) {
    critical_send_mouse_button(button, action, mods);
}

void critical_send_screen_size(jint width, jint height) {
    pojav_environ->savedWidth = width;
    pojav_environ->savedHeight = height;
    // Even if there was call to pojavStartPumping that consumed the size, this call
    // might happen right after it (or right before pojavStopPumping)
    // So unmark the size as "consumed"
    pojav_environ->monitorSizeConsumed = false;
    pojav_environ->shouldUpdateMonitorSize = true;
    // Don't use the direct updates  for screen dimensions.
    // This is done to ensure that we have predictable conditions to correctly call
    // updateMonitorSize() and updateWindowSize() while on the render thread with an attached
    // JNIEnv.
}

void noncritical_send_screen_size(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz, jint width, jint height) {
    critical_send_screen_size(width, height);
}

void critical_send_scroll(jdouble xoffset, jdouble yoffset) {
    if (pojav_environ->GLFW_invoke_Scroll && pojav_environ->isInputReady) {
        if (brilliant_input_trace()) TRACE("glfw wheel x=%.2f y=%.2f", xoffset, yoffset);
        if (pojav_environ->isUseStackQueueCall) {
            sendData(EVENT_TYPE_SCROLL, (int)xoffset, (int)yoffset, 0, 0);
        } else {
            pojav_environ->GLFW_invoke_Scroll((void*) pojav_environ->showingWindow, (double) xoffset, (double) yoffset);
        }
    }
}

void noncritical_send_scroll(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz, jdouble xoffset, jdouble yoffset) {
    critical_send_scroll(xoffset, yoffset);
}


JNIEXPORT void JNICALL Java_org_lwjgl_glfw_GLFW_nglfwSetShowingWindow(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz, jlong window) {
    pojav_environ->showingWindow = (jlong) window;
}

static void push_sdl_restored(void);

JNIEXPORT void JNICALL Java_org_lwjgl_glfw_CallbackBridge_nativeSetWindowAttrib(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz, jint attrib, jint value) {
    if (attrib == 0x20004 && value) push_sdl_restored();
    // Check for stack queue no longer necessary here as the JVM crash's origin is resolved
    if (!pojav_environ->showingWindow) {
        // If the window is not shown, there is nothing to do yet.
        return;
    }

    // We cannot use pojav_environ->runtimeJNIEnvPtr_JRE here because that environment is attached
    // on the thread that loaded pojavexec (which is the thread that first references the GLFW class)
    // But this method is only called from the Android UI thread

    // Technically the better solution would be to have a permanently attached env pointer stored
    // in environ for the Android UI thread but this is the only place that uses it
    // (very rarely, only in lifecycle callbacks) so i dont care

    TRY_ATTACH_ENV(jvm_env, pojav_environ->runtimeJavaVMPtr, "nativeSetWindowAttrib failed: %i", return;);

    (*jvm_env)->CallStaticVoidMethod(
            jvm_env, pojav_environ->vmGlfwClass,
            pojav_environ->method_glftSetWindowAttrib,
            (jlong) pojav_environ->showingWindow, attrib, value
    );

    // Attaching every time is annoying, so stick the attachment to the Android GUI thread around
}

#define TOUCH_NAMES 32

static const char* touch_default = "net.minecraft.client.Minecraft~net.minecraft.world.phys.HitResult~net.minecraft.world.phys.HitResult$Type~net.minecraft.client.player.LocalPlayer~net.minecraft.world.item.ItemStack~net.minecraft.world.item.ItemUseAnimation~net.minecraft.world.food.FoodProperties~"
        "getInstance~()Lnet/minecraft/client/Minecraft;~hitResult~Lnet/minecraft/world/phys/HitResult;~player~Lnet/minecraft/client/player/LocalPlayer;~getType~()Lnet/minecraft/world/phys/HitResult$Type;~"
        "getMainHandItem~()Lnet/minecraft/world/item/ItemStack;~getOffhandItem~canEat~getUseAnimation~()Lnet/minecraft/world/item/ItemUseAnimation;~NONE~Lnet/minecraft/world/item/ItemUseAnimation;~ENTITY~Lnet/minecraft/world/phys/HitResult$Type;~canAlwaysEat~"
        "A~net.minecraft.core.component.DataComponents~FOOD~Lnet/minecraft/core/component/DataComponentType;~get~(Lnet/minecraft/core/component/DataComponentType;)Ljava/lang/Object;";

static struct {
    int state;
    bool components;
    jclass minecraft;
    jmethodID getInstance, getType, mainHand, offHand, useAnimation, food, item, canAlwaysEat, canEat, ordinal;
    jfieldID hitResult, player;
    jobject entity, none, foodType;
} touch;

#define TOUCH_CHECK(env, fail) do { if ((*env)->ExceptionCheck(env)) return fail; } while (0)

static jclass touch_class(JNIEnv* env, jobject loader, jmethodID loadClass, const char* name) {
    jstring text = (*env)->NewStringUTF(env, name);
    TOUCH_CHECK(env, NULL);
    jclass found = (*env)->CallObjectMethod(env, loader, loadClass, text);
    TOUCH_CHECK(env, NULL);
    return found;
}

static jobject touch_loader(JNIEnv* env) {
    jclass thread = (*env)->FindClass(env, "java/lang/Thread");
    TOUCH_CHECK(env, NULL);
    jmethodID all = (*env)->GetStaticMethodID(env, thread, "getAllStackTraces", "()Ljava/util/Map;");
    TOUCH_CHECK(env, NULL);
    jobject map = (*env)->CallStaticObjectMethod(env, thread, all);
    TOUCH_CHECK(env, NULL);
    jmethodID keySet = (*env)->GetMethodID(env, (*env)->FindClass(env, "java/util/Map"), "keySet", "()Ljava/util/Set;");
    TOUCH_CHECK(env, NULL);
    jobject keys = (*env)->CallObjectMethod(env, map, keySet);
    TOUCH_CHECK(env, NULL);
    jmethodID toArray = (*env)->GetMethodID(env, (*env)->FindClass(env, "java/util/Set"), "toArray", "()[Ljava/lang/Object;");
    TOUCH_CHECK(env, NULL);
    jobjectArray threads = (*env)->CallObjectMethod(env, keys, toArray);
    TOUCH_CHECK(env, NULL);
    jmethodID getName = (*env)->GetMethodID(env, thread, "getName", "()Ljava/lang/String;");
    TOUCH_CHECK(env, NULL);
    jmethodID getLoader = (*env)->GetMethodID(env, thread, "getContextClassLoader", "()Ljava/lang/ClassLoader;");
    TOUCH_CHECK(env, NULL);
    jsize count = (*env)->GetArrayLength(env, threads);
    for (jsize i = 0; i < count; i++) {
        jobject each = (*env)->GetObjectArrayElement(env, threads, i);
        jstring name = (*env)->CallObjectMethod(env, each, getName);
        TOUCH_CHECK(env, NULL);
        const char* chars = name ? (*env)->GetStringUTFChars(env, name, NULL) : NULL;
        bool render = chars && strcmp(chars, "Render thread") == 0;
        if (chars) (*env)->ReleaseStringUTFChars(env, name, chars);
        if (render) return (*env)->CallObjectMethod(env, each, getLoader);
        (*env)->DeleteLocalRef(env, name);
        (*env)->DeleteLocalRef(env, each);
    }
    return NULL;
}

static char* touch_property(JNIEnv* env) {
    jclass system = (*env)->FindClass(env, "java/lang/System");
    TOUCH_CHECK(env, NULL);
    jmethodID get = (*env)->GetStaticMethodID(env, system, "getProperty", "(Ljava/lang/String;)Ljava/lang/String;");
    TOUCH_CHECK(env, NULL);
    jstring value = (*env)->CallStaticObjectMethod(env, system, get, (*env)->NewStringUTF(env, "brilliant.touch"));
    TOUCH_CHECK(env, NULL);
    if (value == NULL) return NULL;
    const char* chars = (*env)->GetStringUTFChars(env, value, NULL);
    char* copy = chars ? strdup(chars) : NULL;
    if (chars) (*env)->ReleaseStringUTFChars(env, value, chars);
    return copy;
}

static bool touch_resolve(JNIEnv* env, jobject loader, jmethodID loadClass, char** n) {
    jclass classes[7];
    for (int i = 0; i < 7; i++) {
        classes[i] = touch_class(env, loader, loadClass, n[i]);
        TOUCH_CHECK(env, false);
    }
    jclass extra = touch_class(env, loader, loadClass, n[27]);
    TOUCH_CHECK(env, false);
    touch.components = n[26][0] == 'A';
    touch.getInstance = (*env)->GetStaticMethodID(env, classes[0], n[7], n[8]);
    TOUCH_CHECK(env, false);
    touch.hitResult = (*env)->GetFieldID(env, classes[0], n[9], n[10]);
    TOUCH_CHECK(env, false);
    touch.player = (*env)->GetFieldID(env, classes[0], n[11], n[12]);
    TOUCH_CHECK(env, false);
    touch.getType = (*env)->GetMethodID(env, classes[1], n[13], n[14]);
    TOUCH_CHECK(env, false);
    touch.mainHand = (*env)->GetMethodID(env, classes[3], n[15], n[16]);
    TOUCH_CHECK(env, false);
    touch.offHand = (*env)->GetMethodID(env, classes[3], n[17], n[16]);
    TOUCH_CHECK(env, false);
    touch.canEat = (*env)->GetMethodID(env, classes[3], n[18], "(Z)Z");
    TOUCH_CHECK(env, false);
    touch.useAnimation = (*env)->GetMethodID(env, classes[4], n[19], n[20]);
    TOUCH_CHECK(env, false);
    touch.canAlwaysEat = (*env)->GetMethodID(env, classes[6], n[25], "()Z");
    TOUCH_CHECK(env, false);
    jfieldID none = (*env)->GetStaticFieldID(env, classes[5], n[21], n[22]);
    TOUCH_CHECK(env, false);
    jfieldID entity = (*env)->GetStaticFieldID(env, classes[2], n[23], n[24]);
    TOUCH_CHECK(env, false);
    jobject foodType = NULL;
    if (touch.components) {
        jfieldID field = (*env)->GetStaticFieldID(env, extra, n[28], n[29]);
        TOUCH_CHECK(env, false);
        foodType = (*env)->GetStaticObjectField(env, extra, field);
        touch.food = (*env)->GetMethodID(env, classes[4], n[30], n[31]);
    } else {
        touch.item = (*env)->GetMethodID(env, classes[4], n[28], n[29]);
        TOUCH_CHECK(env, false);
        touch.food = (*env)->GetMethodID(env, extra, n[30], n[31]);
    }
    TOUCH_CHECK(env, false);
    touch.ordinal = (*env)->GetMethodID(env, (*env)->FindClass(env, "java/lang/Enum"), "ordinal", "()I");
    TOUCH_CHECK(env, false);
    touch.minecraft = (*env)->NewGlobalRef(env, classes[0]);
    touch.entity = (*env)->NewGlobalRef(env, (*env)->GetStaticObjectField(env, classes[2], entity));
    touch.none = (*env)->NewGlobalRef(env, (*env)->GetStaticObjectField(env, classes[5], none));
    touch.foodType = foodType ? (*env)->NewGlobalRef(env, foodType) : NULL;
    return !(*env)->ExceptionCheck(env);
}

static bool touch_try(JNIEnv* env, jobject loader, jmethodID loadClass, char* table) {
    char* names[TOUCH_NAMES];
    int count = 0;
    for (char* save = NULL, *part = strtok_r(table, "~", &save); part && count < TOUCH_NAMES; part = strtok_r(NULL, "~", &save)) names[count++] = part;
    if (count != TOUCH_NAMES) return false;
    bool ok = touch_resolve(env, loader, loadClass, names);
    jthrowable error = (*env)->ExceptionOccurred(env);
    (*env)->ExceptionClear(env);
    if (!ok && error && brilliant_input_trace()) {
        jstring text = (*env)->CallObjectMethod(env, error, (*env)->GetMethodID(env, (*env)->FindClass(env, "java/lang/Throwable"), "toString", "()Ljava/lang/String;"));
        const char* chars = text && !(*env)->ExceptionCheck(env) ? (*env)->GetStringUTFChars(env, text, NULL) : NULL;
        TRACE("touch names %s failed: %s", names[0], chars ? chars : "?");
        if (chars) (*env)->ReleaseStringUTFChars(env, text, chars);
        (*env)->ExceptionClear(env);
    }
    return ok;
}

static bool touch_prepare(JNIEnv* env) {
    jobject loader = touch_loader(env);
    TOUCH_CHECK(env, false);
    if (loader == NULL) return false;
    jmethodID loadClass = (*env)->GetMethodID(env, (*env)->FindClass(env, "java/lang/ClassLoader"), "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;");
    TOUCH_CHECK(env, false);
    char* property = touch_property(env);
    (*env)->ExceptionClear(env);
    bool ok = false;
    for (char* save = NULL, *table = property ? strtok_r(property, "|", &save) : NULL; table && !ok; table = strtok_r(NULL, "|", &save)) {
        char* copy = strdup(table);
        ok = touch_try(env, loader, loadClass, copy);
        free(copy);
    }
    free(property);
    if (!ok) {
        char* copy = strdup(touch_default);
        ok = touch_try(env, loader, loadClass, copy);
        free(copy);
    }
    return ok;
}

static int touch_usable(JNIEnv* env, jobject player, jmethodID hand) {
    jobject stack = (*env)->CallObjectMethod(env, player, hand);
    TOUCH_CHECK(env, -1);
    if (stack == NULL) return 0;
    jobject animation = (*env)->CallObjectMethod(env, stack, touch.useAnimation);
    TOUCH_CHECK(env, -1);
    if ((*env)->IsSameObject(env, animation, touch.none)) return 0;
    jint kind = (*env)->CallIntMethod(env, animation, touch.ordinal);
    TOUCH_CHECK(env, -1);
    if (kind == 3) return 2;
    jobject food;
    if (touch.components) {
        food = (*env)->CallObjectMethod(env, stack, touch.food, touch.foodType);
    } else {
        jobject item = (*env)->CallObjectMethod(env, stack, touch.item);
        TOUCH_CHECK(env, -1);
        food = item ? (*env)->CallObjectMethod(env, item, touch.food) : NULL;
    }
    TOUCH_CHECK(env, -1);
    if (food == NULL) return 1;
    jboolean always = (*env)->CallBooleanMethod(env, food, touch.canAlwaysEat);
    TOUCH_CHECK(env, -1);
    jboolean edible = (*env)->CallBooleanMethod(env, player, touch.canEat, always);
    TOUCH_CHECK(env, -1);
    return edible ? 1 : 0;
}

static jint touch_target(JNIEnv* env) {
    if (touch.state == 0) touch.state = touch_prepare(env) ? 1 : -1;
    if (touch.state < 0) return -1;
    jobject mc = (*env)->CallStaticObjectMethod(env, touch.minecraft, touch.getInstance);
    TOUCH_CHECK(env, -1);
    if (mc == NULL) return -1;
    jobject player = (*env)->GetObjectField(env, mc, touch.player);
    if (player == NULL) return -1;
    jobject hit = (*env)->GetObjectField(env, mc, touch.hitResult);
    jboolean entity = JNI_FALSE;
    if (hit != NULL) {
        jobject type = (*env)->CallObjectMethod(env, hit, touch.getType);
        TOUCH_CHECK(env, -1);
        entity = (*env)->IsSameObject(env, type, touch.entity);
    }
    int main = touch_usable(env, player, touch.mainHand);
    if (main < 0) return -1;
    int off = touch_usable(env, player, touch.offHand);
    if (off < 0) return -1;
    return (entity ? 1 : 0) | (main == 1 || off == 1 ? 2 : 0) | (main == 2 || off == 2 ? 4 : 0);
}

JNIEXPORT jint JNICALL Java_org_lwjgl_glfw_CallbackBridge_nativeTouchTarget(__attribute__((unused)) JNIEnv* env, __attribute__((unused)) jclass clazz) {
    if (touch.state < 0 || pojav_environ->runtimeJavaVMPtr == NULL) return -1;
    TRY_ATTACH_ENV(jvm_env, pojav_environ->runtimeJavaVMPtr, "nativeTouchTarget failed: %i", return -1;);
    if ((*jvm_env)->PushLocalFrame(jvm_env, 64) != 0) {
        (*jvm_env)->ExceptionClear(jvm_env);
        return -1;
    }
    jint result = touch_target(jvm_env);
    (*jvm_env)->ExceptionClear(jvm_env);
    (*jvm_env)->PopLocalFrame(jvm_env, NULL);
    if (brilliant_input_trace()) TRACE("touch target %d", result);
    return result;
}
const static JNINativeMethod critical_fcns[] = {
        {"nativeSetUseInputStackQueue", "(Z)V", critical_set_stackqueue},
        {"nativeSendChar", "(C)Z", critical_send_char},
        {"nativeSendCharMods", "(CI)Z", critical_send_char_mods},
        {"nativeSendKey", "(IIII)V", critical_send_key},
        {"nativeSendCursorPos", "(FF)V", critical_send_cursor_pos},
        {"nativeSendMouseButton", "(III)V", critical_send_mouse_button},
        {"nativeSendScroll", "(DD)V", critical_send_scroll},
        {"nativeSendScreenSize", "(II)V", critical_send_screen_size}
};

const static JNINativeMethod noncritical_fcns[] = {
        {"nativeSetUseInputStackQueue", "(Z)V", noncritical_set_stackqueue},
        {"nativeSendChar", "(C)Z", noncritical_send_char},
        {"nativeSendCharMods", "(CI)Z", noncritical_send_char_mods},
        {"nativeSendKey", "(IIII)V", noncritical_send_key},
        {"nativeSendCursorPos", "(FF)V", noncritical_send_cursor_pos},
        {"nativeSendMouseButton", "(III)V", noncritical_send_mouse_button},
        {"nativeSendScroll", "(DD)V", noncritical_send_scroll},
        {"nativeSendScreenSize", "(II)V", noncritical_send_screen_size}
};


static bool criticalNativeAvailable;

void dvm_testCriticalNative(void* arg0, void* arg1, void* arg2, void* arg3) {
    if(arg0 != 0 && arg2 == 0 && arg3 == 0) {
        criticalNativeAvailable = false;
    }else if (arg0 == 0 && arg1 == 0){
        criticalNativeAvailable = true;
    }else {
        criticalNativeAvailable = false; // just to be safe
    }
}

static bool tryCriticalNative(JNIEnv *env) {
    static const JNINativeMethod testJNIMethod[] = {
            { "testCriticalNative", "(II)V", dvm_testCriticalNative}
    };
    jclass criticalNativeTest = (*env)->FindClass(env, "net/kdt/pojavlaunch/CriticalNativeTest");
    if(criticalNativeTest == NULL) {
        LOGD("No CriticalNativeTest class found !");
        (*env)->ExceptionClear(env);
        return false;
    }
    jmethodID criticalNativeTestMethod = (*env)->GetStaticMethodID(env, criticalNativeTest, "invokeTest", "()V");
    (*env)->RegisterNatives(env, criticalNativeTest, testJNIMethod, 1);
    (*env)->CallStaticVoidMethod(env, criticalNativeTest, criticalNativeTestMethod);
    (*env)->UnregisterNatives(env, criticalNativeTest);
    return criticalNativeAvailable;
}

static void registerFunctions(JNIEnv *env) {
    bool use_critical_cc = tryCriticalNative(env);
    jclass bridge_class = (*env)->FindClass(env, "org/lwjgl/glfw/CallbackBridge");
    if(use_critical_cc) {
        LOGI("CriticalNative is available. Enjoy the 4.6x times faster input!");
    }else{
        LOGI("CriticalNative is not available. Upgrade, maybe?");
    }
    (*env)->RegisterNatives(env,
                            bridge_class,
                            use_critical_cc ? critical_fcns : noncritical_fcns,
                            sizeof(critical_fcns)/sizeof(critical_fcns[0]));
}

JNIEXPORT jlong JNICALL
Java_org_lwjgl_glfw_GLFW_internalGetGamepadDataPointer(JNIEnv *env, jclass clazz) {
    return (jlong) &pojav_environ->gamepadState;
}

JNIEXPORT jobject JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeCreateGamepadButtonBuffer(JNIEnv *env, jclass clazz) {
    return (*env)->NewDirectByteBuffer(env, &pojav_environ->gamepadState.buttons, sizeof(pojav_environ->gamepadState.buttons));
}

JNIEXPORT jobject JNICALL
Java_org_lwjgl_glfw_CallbackBridge_nativeCreateGamepadAxisBuffer(JNIEnv *env, jclass clazz) {
    return (*env)->NewDirectByteBuffer(env, &pojav_environ->gamepadState.axes, sizeof(pojav_environ->gamepadState.axes));
}

// HACK: Legacy4J has faulty detection that hardwires us to GLFW unless we init SDL ourselves.
// This is a horribly made function that should really have more checks around it but meh.
#include <SDL3/SDL.h>

static inline void initSubsystem(void) {
    typedef int (*SDL_Init_Func)(uint32_t flags);
    void* handle = dlopen("libSDL3.so", RTLD_NOW);
    SDL_Init_Func SDL_Init = (SDL_Init_Func)dlsym(handle, "SDL_Init");
    SDL_Init(SDL_INIT_GAMEPAD | SDL_INIT_JOYSTICK | SDL_INIT_EVENTS);
}
static void push_sdl_restored(void) {
    void* handle = dlopen("libSDL3.so", RTLD_NOLOAD | RTLD_NOW);
    if (!handle) return;
    SDL_InitFlags (*was_init)(SDL_InitFlags) = dlsym(handle, "SDL_WasInit");
    bool (*push_event)(SDL_Event*) = dlsym(handle, "SDL_PushEvent");
    if (was_init && push_event && was_init(SDL_INIT_VIDEO)) {
        SDL_Event event = {0};
        event.type = SDL_EVENT_WINDOW_RESTORED;
        push_event(&event);
    }
    dlclose(handle);
}
JNIEXPORT void JNICALL
Java_net_kdt_pojavlaunch_Tools_00024SDL_initializeControllerSubsystems(JNIEnv *env, jclass clazz){
    // Please ensure that you have already dlopen'ed SDL3 before calling this.
    initSubsystem();
}
