package net.kdt.pojavlaunch.customcontrols.keyboard;


import static android.content.Context.INPUT_METHOD_SERVICE;

import android.content.Context;
import android.text.Editable;
import android.text.Selection;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 游戏内文本输入代理控件（对齐 ZL2 的 TouchCharInput）：
 * 平时隐藏且禁用，弹出快捷输入时启用；文本由自定义 InputConnection 进入游戏，
 * 避免输入法组合/候选/删除直接改 EditText 时 TextWatcher 把拼音串当字符发进游戏。
 */
public class TouchCharInput extends androidx.appcompat.widget.AppCompatEditText {
    public static final String TEXT_FILLER = "                              ";

    /** 文本输入事件回调（对齐 ZL2 InputListener） */
    public interface InputListener {
        void onSend(char character);
        void onBackspace();
        void onEnter();
    }

    private static TouchCharInput sActiveInput;
    private boolean mIsDoingInternalChanges = false;
    private CharacterSenderStrategy mCharacterSender;
    private InputListener mListener;

    public TouchCharInput(@NonNull Context context) {
        this(context, null);
    }

    public TouchCharInput(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, android.R.attr.editTextStyle);
    }

    public TouchCharInput(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | android.text.InputType.TYPE_TEXT_VARIATION_FILTER
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        setImeOptions(EditorInfo.IME_ACTION_DONE
                | EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        setup();
    }

    /**
     * Intercepts the back key to disable focus
     * Does not affect the rest of the activity.
     */
    @Override
    public boolean onKeyPreIme(final int keyCode, final KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
            disableKeyboard();
        }
        return super.onKeyPreIme(keyCode, event);
    }

    /** 打开游戏内快捷输入（对齐 ZL2 enableKeyboard） */
    public void enableKeyboard() {
        if (com.tungsten.fcl.game.sdl.SdlBridge.getSdlEnabled()
                && com.tungsten.fcl.game.sdl.SdlBridge.isSdlRenderActive()) {
            org.libsdl.app.SDLActivity.enableSDLEditKeyboard();
            return;
        }
        enable();
        sActiveInput = this;
        clear();
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    /** 关闭游戏内快捷输入（对齐 ZL2 disableKeyboard） */
    public void disableKeyboard() {
        if (com.tungsten.fcl.game.sdl.SdlBridge.getSdlEnabled()
                && com.tungsten.fcl.game.sdl.SdlBridge.isSdlRenderActive()) {
            org.libsdl.app.SDLActivity.disableSDLEditKeyboard();
            if (sActiveInput == this) {
                sActiveInput = null;
            }
            return;
        }
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
        clearFocus();
        setVisibility(GONE);
        setEnabled(false);
        if (sActiveInput == this) {
            sActiveInput = null;
        }
    }

    /** 当前是否有活跃的输入栏编辑器 */
    public static boolean isActive() {
        return sActiveInput != null;
    }

    /** 禁用当前活动的输入框（SDL 输入法接管前调用） */
    public static void disableActiveInput() {
        if (sActiveInput != null) {
            sActiveInput.disableKeyboard();
        }
    }

    /** Regain ability to exist, take focus and have some text being input */
    public void enable() {
        setEnabled(true);
        setFocusable(true);
        setVisibility(VISIBLE);
        requestFocus();
    }

    /** Lose ability to exist, take focus and have some text being input */
    public void disable() {
        disableKeyboard();
    }

    /**
     * Clear the EditText from any leftover inputs
     * It does not affect the in-game input
     */
    public void clear() {
        mIsDoingInternalChanges = true;
        setText(TEXT_FILLER);
        setSelection(TEXT_FILLER.length());
        mIsDoingInternalChanges = false;
    }

    public void setCharacterSender(CharacterSenderStrategy characterSender) {
        mCharacterSender = characterSender;
    }

    public void setListener(InputListener listener) {
        mListener = listener;
    }

    private void sendChar(char c) {
        if (mListener != null) mListener.onSend(c);
        else if (mCharacterSender != null) mCharacterSender.sendChar(c);
    }

    private void sendBackspace() {
        if (mListener != null) mListener.onBackspace();
        else if (mCharacterSender != null) mCharacterSender.sendBackspace();
    }

    private void sendEnter() {
        if (mListener != null) mListener.onEnter();
        else if (mCharacterSender != null) mCharacterSender.sendEnter();
    }

    private void closeInputMethod() {
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
        disableKeyboard();
    }

    @Override
    public android.view.inputmethod.InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        if (mCharacterSender == null) {
            return super.onCreateInputConnection(outAttrs);
        }
        outAttrs.inputType = android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | android.text.InputType.TYPE_TEXT_VARIATION_NORMAL;
        outAttrs.imeOptions = EditorInfo.IME_ACTION_DONE
                | EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI;
        outAttrs.initialSelStart = 0;
        outAttrs.initialSelEnd = 0;
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(INPUT_METHOD_SERVICE);
        return new GameInputConnection(this, imm, mCharacterSender, this::closeInputMethod);
    }

    /** This function deals with anything that has to be executed when the constructor is called */
    private void setup() {
        setOnEditorActionListener((textView, i, keyEvent) -> {
            InputMethodManager imm = (InputMethodManager) getContext().getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
            sendEnter();
            clear();
            return false;
        });
        clear();
        disableKeyboard();
    }

    /**
     * We take the new chars, and send them to the game.
     * If less chars are present, remove some.
     * The text is always cleaned up.
     */
    @Override
    protected void onTextChanged(CharSequence text, int start, int lengthBefore, int lengthAfter) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter);
        if (mIsDoingInternalChanges) return;
        if (mCharacterSender != null || mListener != null) {
            for (int i = 0; i < lengthBefore; ++i) {
                sendBackspace();
            }
            for (int i = start, count = 0; count < lengthAfter; ++i, ++count) {
                sendChar(text.charAt(i));
            }
        }
        if (text.length() < 1) {
            clear();
        }
    }

    /**
     * Toggle on and off the soft keyboard, depending of the state.
     * 保留旧入口给快捷面板键盘键使用。
     */
    public void switchKeyboardState() {
        if (com.tungsten.fcl.game.sdl.SdlBridge.getSdlEnabled()
                && com.tungsten.fcl.game.sdl.SdlBridge.isSdlRenderActive()) {
            if (org.libsdl.app.SDLActivity.isSDLEditKeyboardShown()) {
                org.libsdl.app.SDLActivity.disableSDLEditKeyboard();
            } else {
                org.libsdl.app.SDLActivity.enableSDLEditKeyboard();
            }
            return;
        }
        if (hasFocus()) {
            clear();
            disableKeyboard();
        } else {
            enableKeyboard();
        }
    }
}
