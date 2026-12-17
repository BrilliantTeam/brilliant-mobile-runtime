package net.kdt.pojavlaunch.customcontrols;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.kdt.pojavlaunch.R;
import net.kdt.pojavlaunch.Tools;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.IntConsumer;

public final class KeymapFiles {
    public static final int TOUCH = 0;
    public static final int GAMEPAD = 1;
    public static final int UNKNOWN = -1;
    public static final String[] PICK_TYPES = {"*/*"};
    private static final int MAX_BYTES = 1024 * 1024;

    private KeymapFiles() {}

    public static void share(Context context, String json, String fileName) {
        try {
            File dir = new File(context.getCacheDir(), "keymaps");
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create " + dir);
            File file = new File(dir, fileName);
            Tools.write(file.getAbsolutePath(), json);
            Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", file);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("application/json")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            context.startActivity(Intent.createChooser(send, context.getString(R.string.brilliant_keymap_export)));
        } catch (Exception e) {
            Tools.showError(context, e);
        }
    }

    public static String read(Context context, Uri uri) throws IOException {
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("Cannot open " + uri);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                if (out.size() > MAX_BYTES) throw new IOException("Keymap file too large");
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    public static int typeOf(String json) {
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (root.has("mControlDataList")) return TOUCH;
            if (root.has("mInGameMap") && root.has("mInMenuMap")) return GAMEPAD;
        } catch (Exception ignored) {
        }
        return UNKNOWN;
    }

    public static int wrongTypeMessage(int type) {
        if (type == TOUCH) return R.string.brilliant_keymap_wrong_touch;
        if (type == GAMEPAD) return R.string.brilliant_keymap_wrong_gamepad;
        return R.string.brilliant_keymap_invalid;
    }

    public static PopupWindow menu(View anchor, int[] labels, int[] icons, IntConsumer pick) {
        Context context = anchor.getContext();
        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackgroundResource(R.drawable.background_control_editor);
        PopupWindow popup = new PopupWindow(list, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, false);
        popup.setOutsideTouchable(true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setElevation(Tools.dpToPx(8));
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView item = (TextView) LayoutInflater.from(context).inflate(R.layout.brilliant_menu_item, list, false);
            item.setText(labels[i]);
            item.setCompoundDrawablesRelativeWithIntrinsicBounds(icons[i], 0, 0, 0);
            item.setMinWidth((int) Tools.dpToPx(200));
            item.setOnClickListener(v -> {
                popup.dismiss();
                pick.accept(index);
            });
            list.addView(item);
        }
        list.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        popup.setWidth(list.getMeasuredWidth());
        popup.setHeight(list.getMeasuredHeight());
        popup.showAsDropDown(anchor);
        return popup;
    }
}
