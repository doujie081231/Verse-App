/*
 * This file is part of SDL3 android-project java code.
 * Licensed under the zlib license: https://www.libsdl.org/license.php
 */

package org.libsdl.app;

import androidx.annotation.Keep;

import android.text.Editable;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.widget.EditText;

@Keep
class SDLInputConnection extends BaseInputConnection
{
    private static final String TAG = "SDLInputConnection";

    protected EditText mEditText;
    protected String mCommittedText = "";
    // updateText 里「有提交但无新增」的次数，用于区分「IME 没提交」与「提交了但被判定为重复」
    private int mNoopCommitCount;

    SDLInputConnection(View targetView, boolean fullEditor) {
        super(targetView, fullEditor);
        mEditText = new EditText(SDL.getContext());
    }

    @Override
    public Editable getEditable() {
        return mEditText.getEditableText();
    }

    @Override
    public boolean sendKeyEvent(KeyEvent event) {
        /*
         * This used to handle the keycodes from soft keyboard (and IME-translated input from hardkeyboard)
         * However, as of Ice Cream Sandwich and later, almost all soft keyboard doesn't generate key presses
         * and so we need to generate them ourselves in commitText.  To avoid duplicates on the handful of keys
         * that still do, we empty this out.
         */

        /*
         * Return DOES still generate a key event, however.  So rather than using it as the 'click a button' key
         * as we do with physical keyboards, let's just use it to hide the keyboard.
         */

//        if (event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
//            if (SDLActivity.onNativeSoftReturnKey()) {
//                return true;
//            }
//        }
//
//        return super.sendKeyEvent(event);
        //输入法（软键盘）合成的可打印字符事件不代表游戏按键，
        //转发为 SDL 按键事件会误触游戏绑定
        if ((event.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) != 0 && event.isPrintingKey()) {
            SdlImeLog.d(TAG, "sendKeyEvent: drop soft-keyboard printable keyCode=" + event.getKeyCode());
            return true;
        }
        if(KeyEvent.ACTION_DOWN == event.getAction()){
            SDLActivity.onNativeKeyDown(event.getKeyCode());
        } else SDLActivity.onNativeKeyUp(event.getKeyCode());
        return true;
    }

    @Override
    public boolean commitText(CharSequence text, int newCursorPosition) {
        SdlImeLog.i(TAG, "commitText: len=" + (text == null ? -1 : text.length())
                + " accepted=" + SdlImeController.isInputAccepted()
                + " keyboardShown=" + SdlImeController.isKeyboardShown());
        if (!super.commitText(text, newCursorPosition)) {
            SdlImeLog.w(TAG, "commitText: super rejected");
            return false;
        }
        updateText();
        return true;
    }

    @Override
    public boolean setComposingText(CharSequence text, int newCursorPosition) {
        SdlImeLog.d(TAG, "setComposingText: len=" + (text == null ? -1 : text.length()));
        if (!super.setComposingText(text, newCursorPosition)) {
            return false;
        }
        updateText();
        return true;
    }

    @Override
    public boolean deleteSurroundingText(int beforeLength, int afterLength) {
        // Workaround to capture backspace key. Ref: http://stackoverflow.com/questions>/14560344/android-backspace-in-webview-baseinputconnection
        // and https://bugzilla.libsdl.org/show_bug.cgi?id=2265
        if (beforeLength > 0 && afterLength == 0) {
            // backspace(s)
            while (beforeLength-- > 0) {
                nativeGenerateScancodeForUnichar('\b');
            }
            return true;
       }

        if (!super.deleteSurroundingText(beforeLength, afterLength)) {
            return false;
        }
        updateText();
        return true;
    }

    protected void updateText() {
        final Editable content = getEditable();
        if (content == null) {
            return;
        }

        String text = content.toString();
        int compareLength = Math.min(text.length(), mCommittedText.length());
        int matchLength, offset;

        /* Backspace over characters that are no longer in the string */
        for (matchLength = 0; matchLength < compareLength; ) {
            int codePoint = mCommittedText.codePointAt(matchLength);
            if (codePoint != text.codePointAt(matchLength)) {
                break;
            }
            matchLength += Character.charCount(codePoint);
        }
        /* FIXME: This doesn't handle graphemes, like '🌬️' */
        for (offset = matchLength; offset < mCommittedText.length(); ) {
            int codePoint = mCommittedText.codePointAt(offset);
            nativeGenerateScancodeForUnichar('\b');
            offset += Character.charCount(codePoint);
        }

        if (matchLength < text.length()) {
            String pendingText = text.subSequence(matchLength, text.length()).toString();
            if (!SDLActivity.dispatchingKeyEvent()) {
                //不为输入法提交的文本合成扫描码按键事件：文本经 nativeCommitText
                //以 SDL_EVENT_TEXT_INPUT 进入游戏，合成按键只会误触游戏绑定
                for (offset = 0; offset < pendingText.length(); ) {
                    int codePoint = pendingText.codePointAt(offset);
                    if (codePoint == '\n') {
                        if (SDLActivity.onNativeSoftReturnKey()) {
                            return;
                        }
                    }
                    offset += Character.charCount(codePoint);
                }
            }
            SdlImeLog.i(TAG, "updateText: commit " + pendingText.length() + " char(s), first=U+"
                    + Integer.toHexString(pendingText.codePointAt(0)).toUpperCase()
                    + " returning=" + SDLActivity.dispatchingKeyEvent()
                    + " accepted=" + SdlImeController.isInputAccepted());
            SDLInputConnection.nativeCommitText(pendingText, 0);
        } else {
            //IME 调了 commitText 但可编辑内容没有新增（组合输入未上屏 / 被判定为重复），
            //这类情况不会产生任何 SDL 文本事件 —— 「键盘弹出但打不了字」的典型现场
            mNoopCommitCount++;
            SdlImeLog.d(TAG, "updateText: no pending text (count=" + mNoopCommitCount
                    + ", editableLen=" + text.length() + ", committedLen=" + mCommittedText.length() + ")");
        }
        mCommittedText = text;
    }

    public static native void nativeCommitText(String text, int newCursorPosition);

    public static native void nativeGenerateScancodeForUnichar(char c);
}
