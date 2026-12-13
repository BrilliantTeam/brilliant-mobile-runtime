package net.kdt.pojavlaunch.fragments;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

import android.net.Uri;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import net.kdt.pojavlaunch.BrilliantToast;
import net.kdt.pojavlaunch.R;
import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.customcontrols.KeymapFiles;
import net.kdt.pojavlaunch.customcontrols.gamepad.Gamepad;
import net.kdt.pojavlaunch.customcontrols.gamepad.GamepadMapStore;
import net.kdt.pojavlaunch.customcontrols.gamepad.GamepadMapperAdapter;

import fr.spse.gamepad_remapper.RemapperManager;

public class GamepadMapperFragment extends Fragment implements
        View.OnKeyListener, View.OnGenericMotionListener {
    public static final String TAG = "GamepadMapperFragment";
    private final Handler mExitHandler = new Handler(Looper.getMainLooper());
    private final Runnable mExitRunnable = () -> {
        Activity activity = getActivity();
        if(activity == null) return;
        activity.onBackPressed();
    };
    private RemapperManager mInputManager;
    private GamepadMapperAdapter mMapperAdapter;
    private Gamepad mGamepad;
    private TextView mGameTab;
    private TextView mMenuTab;
    private android.graphics.Typeface mTabFont;
    private RecyclerView mRecycler;
    private InputDevice mLastDevice;
    private boolean mRemapPending;
    private final ActivityResultLauncher<String[]> mImportLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::importKeymap);
    public GamepadMapperFragment() {
        super(R.layout.fragment_controller_remapper);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        RecyclerView buttonRecyclerView = view.findViewById(R.id.gamepad_remapper_recycler);
        mRecycler = buttonRecyclerView;
        mMapperAdapter = new GamepadMapperAdapter(view.getContext());
        buttonRecyclerView.setLayoutManager(new LinearLayoutManager(view.getContext()));
        buttonRecyclerView.setAdapter(mMapperAdapter);
        buttonRecyclerView.setOnKeyListener(this);
        buttonRecyclerView.setOnGenericMotionListener(this);
        buttonRecyclerView.requestFocus();
        mInputManager = new RemapperManager(view.getContext(), Gamepad.remapperBuilder());
        mGameTab = view.findViewById(R.id.gamepad_remapper_mode_game);
        mMenuTab = view.findViewById(R.id.gamepad_remapper_mode_menu);
        mTabFont = mGameTab.getTypeface();
        mGameTab.setOnClickListener(v -> selectMode(true));
        mMenuTab.setOnClickListener(v -> selectMode(false));
        view.findViewById(R.id.gamepad_remapper_close).setOnClickListener(v -> mExitRunnable.run());
        view.findViewById(R.id.gamepad_remapper_reset).setOnClickListener(v -> requestRemap());
        view.findViewById(R.id.gamepad_remapper_keymap).setOnClickListener(v -> KeymapFiles.menu(v,
                new int[]{R.string.brilliant_keymap_export, R.string.brilliant_keymap_import},
                new int[]{R.drawable.brilliant_icon_arrow_up, R.drawable.brilliant_icon_download},
                index -> {
                    if(index == 0) KeymapFiles.share(v.getContext(), GamepadMapStore.exportJson(), "brilliant-gamepad-controls.json");
                    else mImportLauncher.launch(KeymapFiles.PICK_TYPES);
                }));
        selectMode(true);
    }

    private void selectMode(boolean grab) {
        mGameTab.setSelected(grab);
        mMenuTab.setSelected(!grab);
        mGameTab.setTypeface(mTabFont, grab ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        mMenuTab.setTypeface(mTabFont, grab ? android.graphics.Typeface.NORMAL : android.graphics.Typeface.BOLD);
        mMapperAdapter.setGrabState(grab);
    }

    private void importKeymap(Uri uri) {
        if(uri == null || getView() == null) return;
        try {
            String json = KeymapFiles.read(requireContext(), uri);
            int type = KeymapFiles.typeOf(json);
            if(type != KeymapFiles.GAMEPAD || !GamepadMapStore.importJson(json)) {
                BrilliantToast.show(requireContext(), KeymapFiles.wrongTypeMessage(type == KeymapFiles.GAMEPAD ? KeymapFiles.UNKNOWN : type));
                return;
            }
        } catch (Exception e) {
            Tools.showError(requireContext(), e);
            return;
        }
        if(mGamepad != null) mGamepad.removeSelf();
        mGamepad = null;
        mMapperAdapter = new GamepadMapperAdapter(requireContext());
        mRecycler.setAdapter(mMapperAdapter);
        selectMode(mGameTab.isSelected());
        mRecycler.requestFocus();
        BrilliantToast.show(requireContext(), R.string.brilliant_keymap_imported_gamepad);
    }

    @Override
    public void onDestroyView() {
        mExitHandler.removeCallbacks(mExitRunnable);
        if(mGamepad != null) mGamepad.removeSelf();
        mGamepad = null;
        super.onDestroyView();
    }

    private void createGamepad(View mainView, InputDevice inputDevice) {
        mGamepad = new Gamepad(mainView, inputDevice, mMapperAdapter, false) {
            @Override
            public void handleGamepadInput(int keycode, float value) {
                if(keycode == KeyEvent.KEYCODE_BUTTON_SELECT) {
                    handleExitButton(value > 0.5);
                }
                super.handleGamepadInput(keycode, value);
            }
        };
    }

    private void handleExitButton(boolean isPressed) {
        if(isPressed) mExitHandler.postDelayed(mExitRunnable, 400);
        else mExitHandler.removeCallbacks(mExitRunnable);
    }

    private void requestRemap() {
        if(mLastDevice == null) {
            mRemapPending = true;
            BrilliantToast.show(requireContext(), R.string.brilliant_remap_press_any);
            return;
        }
        startRemap(mLastDevice);
    }

    private void startRemap(InputDevice device) {
        mRemapPending = false;
        Context context = requireContext();
        String descriptor = device.getDescriptor();
        Gamepad.remapperBuilder().setRemapListener(remapper -> {
            remapper.save(context, descriptor);
            mInputManager = new RemapperManager(context, Gamepad.remapperBuilder());
            BrilliantToast.show(context, R.string.brilliant_remap_done);
        }).build(context);
    }

    @Override
    public boolean onKey(View view, int i, KeyEvent keyEvent) {
        View mainView = getView();
        if(!Gamepad.isGamepadEvent(keyEvent) || mainView == null) return false;
        if(keyEvent.getDevice() != null) mLastDevice = keyEvent.getDevice();
        if(mRemapPending && mLastDevice != null) {
            if(keyEvent.getAction() == KeyEvent.ACTION_DOWN) startRemap(mLastDevice);
            return true;
        }
        if(mGamepad == null) createGamepad(mainView, keyEvent.getDevice());
        mInputManager.handleKeyEventInput(mainView.getContext(), keyEvent, mGamepad);
        return true;
    }

    @Override
    public boolean onGenericMotion(View view, MotionEvent motionEvent) {
        View mainView = getView();
        if(!Gamepad.isGamepadEvent(motionEvent) || mainView == null) return false;
        if(motionEvent.getDevice() != null) mLastDevice = motionEvent.getDevice();
        if(mRemapPending) return true;
        if(mGamepad == null) createGamepad(mainView, motionEvent.getDevice());
        mInputManager.handleMotionEventInput(mainView.getContext(), motionEvent, mGamepad);
        return true;
    }
}
