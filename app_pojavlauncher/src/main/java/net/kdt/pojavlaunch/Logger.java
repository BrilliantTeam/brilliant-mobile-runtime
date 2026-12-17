package net.kdt.pojavlaunch;

import androidx.annotation.Keep;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArrayList;

/** Singleton class made to log on one file
 * The singleton part can be removed but will require more implementation from the end-dev
 */
@Keep
public class Logger {
    private static final int RECENT_BYTES = 128 * 1024;
    private static final CopyOnWriteArrayList<eventLogListener> logListeners = new CopyOnWriteArrayList<>();
    private static volatile String sLogFilePath;

    /** Print the text to the log file if not censored */
    public static native void appendToLog(String text);

    /** Reset the log file, effectively erasing any previous logs */
    private static native void begin(String logFilePath) throws IOException;

    public static void start(String logFilePath) throws IOException {
        begin(logFilePath);
        sLogFilePath = logFilePath;
    }

    public static String recent() {
        String path = sLogFilePath;
        if (path == null) return "";
        try (RandomAccessFile file = new RandomAccessFile(path, "r")) {
            long length = file.length();
            int size = (int) Math.min(length, RECENT_BYTES);
            byte[] bytes = new byte[size];
            file.seek(length - size);
            file.readFully(bytes);
            String text = new String(bytes, StandardCharsets.UTF_8);
            return size < length ? text.substring(text.indexOf('\n') + 1) : text;
        } catch (IOException e) {
            return "";
        }
    }

    /** Add a listener for the logfile, ask the native side for a listener if needed */
    public static void addLogListener(eventLogListener logListeners) {
        boolean wasEmpty = Logger.logListeners.isEmpty();
        Logger.logListeners.add(logListeners);
        if (wasEmpty) setLogListener(Logger::onEventLogged);
    }

    /** Remove a listener for the logfile, unset the native listener if no listeners left */
    public static void removeLogListener(eventLogListener logListener) {
        Logger.logListeners.remove(logListener);
        if (Logger.logListeners.isEmpty()){
            // Makes the JNI code be able to skip expensive logger callbacks
            // NOTE: was tested by rapidly smashing the log on/off button, no sync issues found :)
            setLogListener(null);
        }
    }

    private static void onEventLogged(String text) {
        for (eventLogListener logListener: Logger.logListeners) {
            logListener.onEventLogged(text);
        }
    }

    /** Small listener for anything listening to the log
     *  Performs double duty as being the interface for java listeners and the native callback
     */
    @Keep
    public interface eventLogListener {
        void onEventLogged(String text);
    }

    /** Link a log listener to the logger */
    private static native void setLogListener(eventLogListener logListener);
}
