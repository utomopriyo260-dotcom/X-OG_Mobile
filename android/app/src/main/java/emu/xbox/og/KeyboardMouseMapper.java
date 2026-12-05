package emu.xbox.og;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.util.HashMap;
import java.util.Map;

/**
 * Keyboard + mouse -> pad Xbox lewat NativeBridge.nativeSetButton / nativeSetAxis.
 *
 * Letakkan di android/app/src/main/java/emu/xbox/og/ (package yang sama dengan
 * MainActivity supaya konstanta AndroidInputMapper bisa dipakai langsung).
 *
 * Default:
 *   W/A/S/D      -> stik kiri        panah        -> D-pad
 *   Spasi        -> A                Ctrl kiri    -> B
 *   R            -> X                F            -> Y
 *   Q / E        -> LB / RB          Shift kiri   -> klik stik kiri
 *   Enter        -> Start            Backspace    -> Back
 *   Mouse gerak  -> stik kanan       klik kiri    -> RT
 *   klik kanan   -> LT               klik tengah  -> klik stik kanan
 */
final class KeyboardMouseMapper {
    private static final String PREF_SENS = "xog_mouse_sens";
    private static final String PREF_KEYMAP = "xog_keymap";

    // Tujuan sebuah tombol keyboard. kind: 0 = tombol pad, 1 = arah sumbu stik.
    private static final class Target {
        final int kind;
        final int id;   // tombol (BTN_*) atau sumbu (AXIS_*)
        final int dir;  // -1 / +1, hanya untuk sumbu

        Target(int kind, int id, int dir) {
            this.kind = kind;
            this.id = id;
            this.dir = dir;
        }
    }

    private final SharedPreferences prefs;
    private final Map<Integer, Target> keyMap = new HashMap<>();
    private final boolean[] axisPos = new boolean[6];
    private final boolean[] axisNeg = new boolean[6];
    private final Handler handler = new Handler(Looper.getMainLooper());

    private float mouseSensitivity;
    private float dx;
    private float dy;
    private boolean pumping;
    private int lastMouseButtons;

    KeyboardMouseMapper(SharedPreferences prefs) {
        this.prefs = prefs;
        this.mouseSensitivity = prefs.getFloat(PREF_SENS, 0.08f);
        loadKeyMap();
    }

    // ---------------------------------------------------------------- keyboard

    /** Panggil dari dispatchKeyEvent. true = event sudah ditangani. */
    boolean onKey(KeyEvent e) {
        int src = e.getSource();
        // jangan ganggu controller fisik (jalur aslinya tetap jalan)
        if ((src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) return false;
        if ((src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) return false;
        int code = e.getKeyCode();
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_VOLUME_UP
                || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_POWER) {
            return false;
        }
        Target t = keyMap.get(code);
        if (t == null) return false;
        int action = e.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return true;
        if (e.getRepeatCount() > 0) return true;
        boolean down = action == KeyEvent.ACTION_DOWN;
        if (t.kind == 0) {
            NativeBridge.nativeSetButton(t.id, down);
        } else {
            if (t.dir > 0) axisPos[t.id] = down; else axisNeg[t.id] = down;
            float v = (axisPos[t.id] ? 1f : 0f) - (axisNeg[t.id] ? 1f : 0f);
            NativeBridge.nativeSetAxis(t.id, v);
        }
        return true;
    }

    // ------------------------------------------------------------------- mouse

    /**
     * Panggil dari OnCapturedPointerListener. Saat pointer capture aktif,
     * e.getX()/getY() berisi delta relatif.
     */
    boolean onCapturedPointer(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_MOVE || a == MotionEvent.ACTION_HOVER_MOVE) {
            dx += e.getX();
            dy += e.getY();
            startPump();
        }
        int now = e.getButtonState();
        if (now != lastMouseButtons) {
            mouseButton(now, MotionEvent.BUTTON_PRIMARY, true, AndroidInputMapper.AXIS_RTRIGGER);
            mouseButton(now, MotionEvent.BUTTON_SECONDARY, true, AndroidInputMapper.AXIS_LTRIGGER);
            mouseButton(now, MotionEvent.BUTTON_TERTIARY, false, AndroidInputMapper.BTN_RS);
            lastMouseButtons = now;
        }
        return true;
    }

    private void mouseButton(int now, int mask, boolean isAxis, int id) {
        boolean was = (lastMouseButtons & mask) != 0;
        boolean is = (now & mask) != 0;
        if (was == is) return;
        if (isAxis) NativeBridge.nativeSetAxis(id, is ? 1f : 0f);
        else NativeBridge.nativeSetButton(id, is);
    }

    private void startPump() {
        if (pumping) return;
        pumping = true;
        handler.post(pump);
    }

    /** Tiap ~16 ms: ubah delta mouse jadi nilai stik kanan, lalu reset. */
    private final Runnable pump = new Runnable() {
        @Override
        public void run() {
            float sx = clamp(dx * mouseSensitivity);
            float sy = clamp(dy * mouseSensitivity);
            boolean idle = Math.abs(dx) < 0.01f && Math.abs(dy) < 0.01f;
            NativeBridge.nativeSetAxis(AndroidInputMapper.AXIS_RSTICK_X, sx);
            NativeBridge.nativeSetAxis(AndroidInputMapper.AXIS_RSTICK_Y, sy);
            dx = 0f;
            dy = 0f;
            if (idle) {
                pumping = false;
            } else {
                handler.postDelayed(this, 16);
            }
        }
    };

    private static float clamp(float v) {
        return Math.max(-1f, Math.min(1f, v));
    }

    // --------------------------------------------------------- pengaturan/keymap

    void setMouseSensitivity(float s) {
        mouseSensitivity = s;
        prefs.edit().putFloat(PREF_SENS, s).apply();
    }

    /** Lepas semua input keyboard/mouse (panggil saat pause, kehilangan fokus, atau stop). */
    void releaseAll() {
        for (int i = 0; i < 6; i++) {
            if (axisPos[i] || axisNeg[i]) NativeBridge.nativeSetAxis(i, 0f);
            axisPos[i] = false;
            axisNeg[i] = false;
        }
        for (Target t : keyMap.values()) {
            if (t.kind == 0) NativeBridge.nativeSetButton(t.id, false);
        }
        if ((lastMouseButtons & MotionEvent.BUTTON_PRIMARY) != 0) {
            NativeBridge.nativeSetAxis(AndroidInputMapper.AXIS_RTRIGGER, 0f);
        }
        if ((lastMouseButtons & MotionEvent.BUTTON_SECONDARY) != 0) {
            NativeBridge.nativeSetAxis(AndroidInputMapper.AXIS_LTRIGGER, 0f);
        }
        if ((lastMouseButtons & MotionEvent.BUTTON_TERTIARY) != 0) {
            NativeBridge.nativeSetButton(AndroidInputMapper.BTN_RS, false);
        }
        lastMouseButtons = 0;
        dx = 0f;
        dy = 0f;
        NativeBridge.nativeSetAxis(AndroidInputMapper.AXIS_RSTICK_X, 0f);
        NativeBridge.nativeSetAxis(AndroidInputMapper.AXIS_RSTICK_Y, 0f);
    }

    /** Salinan keymap: keyCode -> {kind, id, dir}. Dipakai MappingDialog. */
    java.util.Map<Integer, int[]> snapshot() {
        java.util.Map<Integer, int[]> m = new java.util.HashMap<>();
        for (Map.Entry<Integer, Target> en : keyMap.entrySet()) {
            Target t = en.getValue();
            m.put(en.getKey(), new int[] {t.kind, t.id, t.dir});
        }
        return m;
    }

    float getMouseSensitivity() {
        return mouseSensitivity;
    }

    void setKeyButton(int keyCode, int button) {
        keyMap.put(keyCode, new Target(0, button, 0));
        saveKeyMap();
    }

    void setKeyAxis(int keyCode, int axis, int dir) {
        keyMap.put(keyCode, new Target(1, axis, dir));
        saveKeyMap();
    }

    void clearKey(int keyCode) {
        keyMap.remove(keyCode);
        saveKeyMap();
    }

    void resetKeyMap() {
        keyMap.clear();
        putDefaults();
        saveKeyMap();
    }

    private void putDefaults() {
        keyMap.put(KeyEvent.KEYCODE_W, new Target(1, AndroidInputMapper.AXIS_LSTICK_Y, -1));
        keyMap.put(KeyEvent.KEYCODE_S, new Target(1, AndroidInputMapper.AXIS_LSTICK_Y, +1));
        keyMap.put(KeyEvent.KEYCODE_A, new Target(1, AndroidInputMapper.AXIS_LSTICK_X, -1));
        keyMap.put(KeyEvent.KEYCODE_D, new Target(1, AndroidInputMapper.AXIS_LSTICK_X, +1));
        keyMap.put(KeyEvent.KEYCODE_DPAD_UP, new Target(0, AndroidInputMapper.BTN_DPAD_UP, 0));
        keyMap.put(KeyEvent.KEYCODE_DPAD_DOWN, new Target(0, AndroidInputMapper.BTN_DPAD_DOWN, 0));
        keyMap.put(KeyEvent.KEYCODE_DPAD_LEFT, new Target(0, AndroidInputMapper.BTN_DPAD_LEFT, 0));
        keyMap.put(KeyEvent.KEYCODE_DPAD_RIGHT, new Target(0, AndroidInputMapper.BTN_DPAD_RIGHT, 0));
        keyMap.put(KeyEvent.KEYCODE_SPACE, new Target(0, AndroidInputMapper.BTN_A, 0));
        keyMap.put(KeyEvent.KEYCODE_CTRL_LEFT, new Target(0, AndroidInputMapper.BTN_B, 0));
        keyMap.put(KeyEvent.KEYCODE_R, new Target(0, AndroidInputMapper.BTN_X, 0));
        keyMap.put(KeyEvent.KEYCODE_F, new Target(0, AndroidInputMapper.BTN_Y, 0));
        keyMap.put(KeyEvent.KEYCODE_Q, new Target(0, AndroidInputMapper.BTN_LB, 0));
        keyMap.put(KeyEvent.KEYCODE_E, new Target(0, AndroidInputMapper.BTN_RB, 0));
        keyMap.put(KeyEvent.KEYCODE_ENTER, new Target(0, AndroidInputMapper.BTN_START, 0));
        keyMap.put(KeyEvent.KEYCODE_DEL, new Target(0, AndroidInputMapper.BTN_BACK, 0));
        keyMap.put(KeyEvent.KEYCODE_SHIFT_LEFT, new Target(0, AndroidInputMapper.BTN_LS, 0));
    }

    private void saveKeyMap() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, Target> en : keyMap.entrySet()) {
            Target t = en.getValue();
            if (sb.length() > 0) sb.append(';');
            sb.append(en.getKey()).append('=').append(t.kind).append(',').append(t.id).append(',').append(t.dir);
        }
        prefs.edit().putString(PREF_KEYMAP, sb.toString()).apply();
    }

    private void loadKeyMap() {
        keyMap.clear();
        String s = prefs.getString(PREF_KEYMAP, null);
        if (s != null && !s.isEmpty()) {
            for (String item : s.split(";")) {
                try {
                    String[] kv = item.split("=");
                    String[] p = kv[1].split(",");
                    keyMap.put(Integer.parseInt(kv[0]),
                            new Target(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])));
                } catch (Exception ignored) {
                    // lewati entri rusak
                }
            }
        }
        if (keyMap.isEmpty()) putDefaults();
    }
}
