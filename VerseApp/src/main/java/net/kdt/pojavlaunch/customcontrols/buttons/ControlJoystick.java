package net.kdt.pojavlaunch.customcontrols.buttons;

import static net.kdt.pojavlaunch.customcontrols.gamepad.GamepadJoystick.DIRECTION_EAST;
import static net.kdt.pojavlaunch.customcontrols.gamepad.GamepadJoystick.DIRECTION_NONE;
import static net.kdt.pojavlaunch.customcontrols.gamepad.GamepadJoystick.DIRECTION_NORTH;
import static net.kdt.pojavlaunch.customcontrols.gamepad.GamepadJoystick.DIRECTION_NORTH_EAST;
import static net.kdt.pojavlaunch.customcontrols.gamepad.GamepadJoystick.DIRECTION_NORTH_WEST;
import static net.kdt.pojavlaunch.customcontrols.gamepad.GamepadJoystick.DIRECTION_SOUTH;
import static net.kdt.pojavlaunch.customcontrols.gamepad.GamepadJoystick.DIRECTION_SOUTH_EAST;
import static net.kdt.pojavlaunch.customcontrols.gamepad.GamepadJoystick.DIRECTION_SOUTH_WEST;
import static net.kdt.pojavlaunch.customcontrols.gamepad.GamepadJoystick.DIRECTION_WEST;

import android.annotation.SuppressLint;
import android.view.MotionEvent;
import android.view.View;

import net.kdt.pojavlaunch.LwjglGlfwKeycode;
import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.customcontrols.ControlData;
import net.kdt.pojavlaunch.customcontrols.ControlJoystickData;
import net.kdt.pojavlaunch.customcontrols.ControlLayout;
import net.kdt.pojavlaunch.customcontrols.gamepad.GamepadJoystick;
import net.kdt.pojavlaunch.customcontrols.handleview.EditControlSideDialog;

import org.lwjgl.glfw.CallbackBridge;

import io.github.controlwear.virtual.joystick.android.JoystickView;

@SuppressLint("ViewConstructor")
public class ControlJoystick extends JoystickView implements ControlInterface {
    public final static int DIRECTION_FORWARD_LOCK = 8;
    // Directions keycode
    private final int[] mDirectionForwardLock = new int[]{LwjglGlfwKeycode.GLFW_KEY_LEFT_CONTROL};
    private final int[] mDirectionForward = new int[]{LwjglGlfwKeycode.GLFW_KEY_W};
    private final int[] mDirectionRight = new int[]{LwjglGlfwKeycode.GLFW_KEY_D};
    private final int[] mDirectionBackward = new int[]{LwjglGlfwKeycode.GLFW_KEY_S};
    private final int[] mDirectionLeft = new int[]{LwjglGlfwKeycode.GLFW_KEY_A};
    private ControlJoystickData mControlData;
    /** 父布局：合成事件流下真实指针 id 由它透传，见 ControlLayout#getSyntheticPointerId */
    private ControlLayout mControlLayout;
    private int mLastDirectionInt = GamepadJoystick.DIRECTION_NONE;
    private int mCurrentDirectionInt = GamepadJoystick.DIRECTION_NONE;
    /** 对应 ZL2 ObservableJoystickData.activePointer：只认自己那一根手指 */
    private int mActivePointerId = -1;
    private boolean mForwardLockDown = false;
    public ControlJoystick(ControlLayout parent, ControlJoystickData data) {
        super(parent.getContext());
        init(data, parent);
    }

    private static void sendInput(int[] keys, boolean isDown) {
        for (int key : keys) {
            CallbackBridge.sendKeyPress(key, CallbackBridge.getCurrentMods(), isDown);
        }
    }

    @Override
    public boolean postDelayed(Runnable action, long delayMillis) {
        // 摇杆库在 attach 后延时 100ms 把 ForwardLockView 加入父容器，且不判父容器是否为空：
        // 该窗口内重载布局会 detach 本视图，回调运行时 getParent() 为 null 直接 NPE。
        // 库自身 1000ms 的 removeView 回调判了子视图 attached 并 try/catch，此处对齐同一做法：
        // 仅当「已附着窗口」且「父容器非空」时才执行，二者缺一即跳过（废弃实例无需再加锁视图）。
        if (delayMillis == 100) {
            return super.postDelayed(() -> {
                if (!isAttachedToWindow() || getParent() == null) return;
                try {
                    action.run();
                } catch (Throwable ignored) {
                    // 父容器在检查与执行之间被换掉时库内回调仍会失败；
                    // 这里只丢锁视图，摇杆本体与按键映射不受影响，故不上抛到主线程。
                }
            }, delayMillis);
        }
        return super.postDelayed(action, delayMillis);
    }

    private void init(ControlJoystickData data, ControlLayout layout) {
        mControlData = data;
        mControlLayout = layout;
        setProperties(preProcessProperties(data, layout));
        setDeadzone(35);
        setFixedCenter(data.absolute);
        setAutoReCenterButton(true);

        injectBehaviors();

        setOnMoveListener(new OnMoveListener() {
            @Override
            public void onMove(int angle, int strength) {
                mLastDirectionInt = mCurrentDirectionInt;
                mCurrentDirectionInt = getDirectionInt(angle, strength);

                if (mLastDirectionInt != mCurrentDirectionInt) {
                    sendDirectionalKeycode(mLastDirectionInt, false);
                    sendDirectionalKeycode(mCurrentDirectionInt, true);
                }
            }

            @Override
            public void onForwardLock(boolean isLocked) {
                sendInput(mDirectionForwardLock, isLocked);
                mForwardLockDown = isLocked;
            }
        });
    }

    /**
     * 记录并释放自己的指针。对应 ZL2 touchModifier 里
     * 「changedToDown 时占用 activePointer / changedToUp 时释放并清空」的状态机：
     * 摇杆只跟踪一根手指，其它手指按下、点击别的按键都不影响它的方向。
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (mActivePointerId == -1) {
                // 合成事件流（GameActivity 逐指针构造的单指事件）指针 id 恒为 0，
                // 用 0 记录会让别的按键的合成流被认成自己那根手指，这里取父布局透传的真实 id
                int synthetic = mControlLayout != null ? mControlLayout.getSyntheticPointerId() : -1;
                mActivePointerId = synthetic >= 0 ? synthetic : ev.getPointerId(ev.getActionIndex());
            }
        }
        boolean handled = super.dispatchTouchEvent(ev);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            int synthetic = mControlLayout != null ? mControlLayout.getSyntheticPointerId() : -1;
            releaseKeys(synthetic >= 0 ? synthetic : ev.getPointerId(ev.getActionIndex()));
        } else if (action == MotionEvent.ACTION_CANCEL) {
            releaseKeys(-1);
        }
        return handled;
    }

    /** pointerId < 0 = 无条件释放；否则只有该指针是摇杆跟踪的指针时才释放。 */
    public void releaseKeys(int pointerId) {
        if (pointerId >= 0 && mActivePointerId >= 0 && pointerId != mActivePointerId) return;
        if (pointerId >= 0 && mActivePointerId == -1) return;
        releaseAllKeys();
    }

    /** 对应 ZL2 onCompositionDispose：把当前方向、上一方向与前进锁全部抬起。 */
    public void releaseAllKeys() {
        if (mCurrentDirectionInt != DIRECTION_NONE) {
            sendDirectionalKeycode(mCurrentDirectionInt, false);
        }
        if (mLastDirectionInt != DIRECTION_NONE && mLastDirectionInt != mCurrentDirectionInt) {
            sendDirectionalKeycode(mLastDirectionInt, false);
        }
        if (mForwardLockDown) {
            sendInput(mDirectionForwardLock, false);
            mForwardLockDown = false;
        }
        mLastDirectionInt = DIRECTION_NONE;
        mCurrentDirectionInt = DIRECTION_NONE;
        mActivePointerId = -1;
    }

    @Override
    public View getControlView() {
        return this;
    }

    @Override
    public ControlData getProperties() {
        return mControlData;
    }

    @Override
    public void setProperties(ControlData properties, boolean changePos) {
        mControlData = (ControlJoystickData) properties;
        mControlData.isHideable = true;
        ControlInterface.super.setProperties(properties, changePos);
        postDelayed(() -> {
            setForwardLockDistance(mControlData.forwardLock ? (int) Tools.dpToPx(60) : 0);
            setFixedCenter(mControlData.absolute);
        }, 10);
    }

    @Override
    public void removeButton() {
        getControlLayoutParent().getLayout().mJoystickDataList.remove(getProperties());
        getControlLayoutParent().removeView(this);
    }

    @Override
    public void cloneButton() {
        ControlJoystickData data = new ControlJoystickData(mControlData);
        getControlLayoutParent().addJoystickButton(data);
    }


    @Override
    public void setBackground() {
        setBorderWidth((int) Tools.dpToPx(getProperties().strokeWidth * (getControlLayoutParent().getLayoutScale()/100f)));
        setBorderColor(getProperties().strokeColor);
        setBackgroundColor(getProperties().bgColor);
    }

    @Override
    public void sendKeyPresses(boolean isDown) {
        // 控件组收起 / 布局重载时 ControlLayout 会调用 sendKeyPresses(false)，
        // 原来这里是空实现，导致摇杆方向在切换布局后一直卡住（ZL2 由
        // onCompositionDispose 释放，这里补上等价行为）。
        if (!isDown) releaseAllKeys();
    }

    @Override
    protected void onDetachedFromWindow() {
        releaseAllKeys();
        super.onDetachedFromWindow();
    }

    @Override
    public void loadEditValues(EditControlSideDialog editControlPopup) {
        editControlPopup.loadJoystickValues(mControlData);
    }

    private int getDirectionInt(int angle, int intensity) {
        if (intensity == 0) return DIRECTION_NONE;
        return (int) (((angle + 22.5) / 45) % 8);
    }

    private void sendDirectionalKeycode(int direction, boolean isDown) {
        switch (direction) {
            case DIRECTION_NORTH:
                sendInput(mDirectionForward, isDown);
                break;
            case DIRECTION_NORTH_EAST:
                sendInput(mDirectionForward, isDown);
                sendInput(mDirectionRight, isDown);
                break;
            case DIRECTION_EAST:
                sendInput(mDirectionRight, isDown);
                break;
            case DIRECTION_SOUTH_EAST:
                sendInput(mDirectionRight, isDown);
                sendInput(mDirectionBackward, isDown);
                break;
            case DIRECTION_SOUTH:
                sendInput(mDirectionBackward, isDown);
                break;
            case DIRECTION_SOUTH_WEST:
                sendInput(mDirectionBackward, isDown);
                sendInput(mDirectionLeft, isDown);
                break;
            case DIRECTION_WEST:
                sendInput(mDirectionLeft, isDown);
                break;
            case DIRECTION_NORTH_WEST:
                sendInput(mDirectionForward, isDown);
                sendInput(mDirectionLeft, isDown);
                break;
            case DIRECTION_FORWARD_LOCK:
                sendInput(mDirectionForwardLock, isDown);
                break;
        }
    }

}
