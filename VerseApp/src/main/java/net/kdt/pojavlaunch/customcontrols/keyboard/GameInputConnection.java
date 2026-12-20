package net.kdt.pojavlaunch.customcontrols.keyboard;

import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.CompletionInfo;
import android.view.inputmethod.CorrectionInfo;
import android.view.inputmethod.CursorAnchorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputContentInfo;
import android.view.inputmethod.InputMethodManager;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 游戏文本输入的 InputConnection 实现（对齐 ZL2 的 LegacyTextInput.InputConnectionImpl）。
 *
 * 输入法在组合（拼音/候选词）阶段会频繁 setComposingText / commitText / deleteSurroundingText；
 * 若直接让输入法改 EditText，TextWatcher 只能看到最终长度差，会把拼音组合串、
 * 重复文本当作真实字符发给游戏，且删除时对不上游戏侧状态。这里独立维护文本缓冲，
 * 只在提交/删除/回车/réal 字符时通过 CharacterSenderStrategy 发给游戏。
 */
public class GameInputConnection extends BaseInputConnection {
    public interface CloseCallback {
        void onCloseInputMethod();
    }

    private final View view;
    private final InputMethodManager imm;
    private final CharacterSenderStrategy sender;
    private final CloseCallback closeCallback;
    private final String inputMethodIdentifier;

    private final StringBuilder textBuffer = new StringBuilder();
    private int cursorPosition = 0;
    private int composingStart = -1;
    private int composingEnd = -1;

    private boolean inBatchEdit = false;
    private int pendingBackspaceCount = 0;
    private final StringBuilder pendingTextToSend = new StringBuilder();

    public GameInputConnection(View view, InputMethodManager imm,
                               CharacterSenderStrategy sender,
                               CloseCallback closeCallback) {
        super(view, true);
        this.view = view;
        this.imm = imm;
        this.sender = sender;
        this.closeCallback = closeCallback;
        String identifier = "";
        try {
            identifier = Settings.Secure.getString(
                    view.getContext().getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        } catch (Throwable ignored) {
        }
        this.inputMethodIdentifier = identifier == null ? "" : identifier;
    }

    private boolean isMicrosoftSwiftKey() {
        return inputMethodIdentifier.contains("com.microsoft.swiftkey")
                || inputMethodIdentifier.contains("com.touchtype.swiftkey")
                || inputMethodIdentifier.contains("swiftkey");
    }

    private void sendText(String text) {
        for (int i = 0; i < text.length(); i++) {
            sender.sendChar(text.charAt(i));
        }
        if (isMicrosoftSwiftKey()) {
            cursorPosition = 0;
            textBuffer.setLength(0);
        }
    }

    private void flushPendingText() {
        for (int i = 0; i < pendingBackspaceCount; i++) sender.sendBackspace();
        pendingBackspaceCount = 0;
        if (pendingTextToSend.length() > 0) {
            sendText(pendingTextToSend.toString());
            pendingTextToSend.setLength(0);
        }
    }

    @Override
    public boolean commitText(CharSequence text, int newCursorPosition) {
        int composingLength = 0;
        if (composingStart >= 0 && composingStart < composingEnd) {
            int safeStart = Math.max(0, Math.min(composingStart, textBuffer.length()));
            int safeEnd = Math.max(0, Math.min(composingEnd, textBuffer.length()));
            composingLength = safeEnd - safeStart;
            if (safeStart < safeEnd) {
                textBuffer.delete(safeStart, safeEnd);
                cursorPosition = safeStart;
            }
            composingStart = -1;
            composingEnd = -1;
        }

        int insertAt = Math.max(0, Math.min(cursorPosition, textBuffer.length()));
        textBuffer.insert(insertAt, text);
        cursorPosition = insertAt + text.length();
        String newText = text.toString();

        if (isMicrosoftSwiftKey()) {
            sendText(newText);
        } else if (inBatchEdit) {
            if (composingLength > 0) pendingBackspaceCount += composingLength;
            pendingTextToSend.append(newText);
        } else {
            for (int i = 0; i < composingLength; i++) sender.sendBackspace();
            if (!newText.isEmpty()) sendText(newText);
        }
        updateInputMethodState();
        return true;
    }

    @Override
    public boolean sendKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_ENTER:
                    sender.sendEnter();
                    if (closeCallback != null) closeCallback.onCloseInputMethod();
                    break;
                case KeyEvent.KEYCODE_DEL:
                    if (cursorPosition > 0) {
                        textBuffer.deleteCharAt(cursorPosition - 1);
                        cursorPosition--;
                        updateInputMethodState();
                    }
                    sender.sendBackspace();
                    break;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    sender.sendLeft();
                    break;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    sender.sendRight();
                    break;
                case KeyEvent.KEYCODE_DPAD_UP:
                    sender.sendUp();
                    break;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    sender.sendDown();
                    break;
                default:
                    int unicode = event.getUnicodeChar();
                    if (unicode != 0) {
                        char c = (char) unicode;
                        int insertAt = Math.max(0, Math.min(cursorPosition, textBuffer.length()));
                        textBuffer.insert(insertAt, c);
                        cursorPosition = insertAt + 1;
                        updateInputMethodState();
                        sender.sendChar(c);
                    } else {
                        sender.sendOther(event);
                    }
                    break;
            }
        }
        return true;
    }

    @Override
    public boolean setComposingRegion(int start, int end) {
        if (start >= 0 && start <= textBuffer.length()
                && end >= 0 && end <= textBuffer.length() && start <= end) {
            composingStart = start;
            composingEnd = end;
            updateInputMethodState();
            return true;
        }
        return false;
    }

    @Override
    public CharSequence getTextBeforeCursor(int length, int flags) {
        int start = Math.max(0, cursorPosition - length);
        int end = Math.max(0, Math.min(cursorPosition, textBuffer.length()));
        start = Math.min(start, end);
        return textBuffer.substring(start, end);
    }

    @Override
    public CharSequence getTextAfterCursor(int length, int flags) {
        int start = Math.max(0, Math.min(cursorPosition, textBuffer.length()));
        int end = Math.min(textBuffer.length(), start + length);
        return textBuffer.substring(start, end);
    }

    @Override
    public CharSequence getSelectedText(int flags) {
        return null;
    }

    @Override
    public boolean setComposingText(CharSequence text, int newCursorPosition) {
        if (composingStart >= 0 && composingStart < composingEnd) {
            int safeStart = Math.max(0, Math.min(composingStart, textBuffer.length()));
            int safeEnd = Math.max(0, Math.min(composingEnd, textBuffer.length()));
            if (isMicrosoftSwiftKey() || safeStart < safeEnd) {
                textBuffer.delete(safeStart, safeEnd);
                cursorPosition = safeStart;
            }
        } else {
            if (cursorPosition < textBuffer.length()) {
                textBuffer.delete(cursorPosition, textBuffer.length());
            }
            composingStart = cursorPosition;
        }
        int insertAt = Math.max(0, Math.min(cursorPosition, textBuffer.length()));
        textBuffer.insert(insertAt, text);
        composingStart = insertAt;
        composingEnd = insertAt + text.length();
        cursorPosition = composingEnd;
        updateInputMethodState();
        return true;
    }

    @Override
    public boolean finishComposingText() {
        if (composingStart >= 0 && composingStart < composingEnd) {
            int safeStart = Math.max(0, Math.min(composingStart, textBuffer.length()));
            int safeEnd = Math.max(0, Math.min(composingEnd, textBuffer.length()));
            if (safeStart < safeEnd) {
                String composedText = textBuffer.substring(safeStart, safeEnd);
                if (isMicrosoftSwiftKey()) {
                    sendText(composedText);
                } else if (inBatchEdit) {
                    pendingTextToSend.append(composedText);
                } else {
                    sendText(composedText);
                }
            }
            composingStart = -1;
            composingEnd = -1;
        }
        updateInputMethodState();
        return true;
    }

    @Override
    public boolean setSelection(int start, int end) {
        if (start >= 0 && start <= textBuffer.length() && end >= 0 && end <= textBuffer.length()) {
            cursorPosition = end;
            updateInputMethodState();
            return true;
        }
        return false;
    }

    @Override
    public boolean deleteSurroundingText(int beforeLength, int afterLength) {
        int deleteStart = Math.max(0, cursorPosition - beforeLength);
        int deleteEnd = Math.max(0, Math.min(cursorPosition, textBuffer.length()));
        if (deleteStart < deleteEnd) {
            textBuffer.delete(deleteStart, deleteEnd);
            cursorPosition = deleteStart;
            if (isMicrosoftSwiftKey() || !inBatchEdit) {
                for (int i = 0; i < beforeLength; i++) sender.sendBackspace();
            } else {
                pendingBackspaceCount += beforeLength;
            }
        }
        updateInputMethodState();
        return true;
    }

    @Override
    public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
        int deleteStart = Math.max(0, cursorPosition - beforeLength);
        int deleteEnd = Math.max(0, Math.min(cursorPosition, textBuffer.length()));
        if (deleteStart < deleteEnd) {
            textBuffer.delete(deleteStart, deleteEnd);
            cursorPosition = deleteStart;
            if (isMicrosoftSwiftKey()) {
                for (int i = 0; i < beforeLength; i++) sender.sendBackspace();
            }
            updateInputMethodState();
        }
        return true;
    }

    @Override
    public boolean beginBatchEdit() {
        if (!isMicrosoftSwiftKey()) {
            inBatchEdit = true;
            pendingBackspaceCount = 0;
            pendingTextToSend.setLength(0);
        }
        return true;
    }

    @Override
    public boolean endBatchEdit() {
        if (!isMicrosoftSwiftKey()) {
            inBatchEdit = false;
            flushPendingText();
        }
        return true;
    }

    @Override
    public boolean clearMetaKeyStates(int states) {
        return true;
    }

    @Override
    public void closeConnection() {
    }

    @Override
    public boolean commitCompletion(CompletionInfo text) {
        return false;
    }

    @Override
    public boolean commitContent(InputContentInfo inputContentInfo, int flags, Bundle opts) {
        return false;
    }

    @Override
    public boolean commitCorrection(CorrectionInfo correctionInfo) {
        return false;
    }

    @Override
    public boolean performEditorAction(int editorAction) {
        sender.sendEnter();
        if (closeCallback != null) closeCallback.onCloseInputMethod();
        return true;
    }

    @Override
    public boolean performContextMenuAction(int id) {
        return false;
    }

    @Override
    public boolean performPrivateCommand(String action, Bundle data) {
        return false;
    }

    @Override
    public boolean reportFullscreenMode(boolean enabled) {
        return true;
    }

    @Override
    public boolean requestCursorUpdates(int cursorUpdateMode) {
        if ((cursorUpdateMode & InputConnectionConstants.CURSOR_UPDATE_IMMEDIATE) != 0) {
            updateCursorAnchorInfo();
            return true;
        }
        return false;
    }

    @Override
    public int getCursorCapsMode(int reqModes) {
        return 0;
    }

    @Override
    public ExtractedText getExtractedText(ExtractedTextRequest request, int flags) {
        ExtractedText extracted = new ExtractedText();
        extracted.text = textBuffer;
        extracted.startOffset = 0;
        extracted.partialStartOffset = -1;
        extracted.partialEndOffset = -1;
        extracted.selectionStart = cursorPosition;
        extracted.selectionEnd = cursorPosition;
        return extracted;
    }

    @Override
    public Handler getHandler() {
        return null;
    }

    private void updateCursorAnchorInfo() {
        if (imm == null || view == null) return;
        try {
            CursorAnchorInfo.Builder builder = new CursorAnchorInfo.Builder();
            builder.setSelectionRange(cursorPosition, cursorPosition);
            if (composingStart >= 0 && composingStart < composingEnd) {
                int safeStart = Math.max(0, Math.min(composingStart, textBuffer.length()));
                int safeEnd = Math.max(0, Math.min(composingEnd, textBuffer.length()));
                if (safeStart < safeEnd) {
                    builder.setComposingText(safeStart, textBuffer.substring(safeStart, safeEnd));
                }
            }
            builder.setInsertionMarkerLocation(100f, 500f, 100f, 550f,
                    CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION);
            builder.setMatrix(view.getMatrix());
            imm.updateCursorAnchorInfo(view, builder.build());
        } catch (Throwable ignored) {
        }
    }

    private void updateInputMethodState() {
        if (imm != null && view != null) {
            try {
                imm.updateSelection(view, cursorPosition, cursorPosition, composingStart, composingEnd);
            } catch (Throwable ignored) {
            }
        }
        updateCursorAnchorInfo();
    }

    /** CursorAnchorInfo / InputConnection 常量兼容写法，避免依赖 API 34 新增符号 */
    private static final class InputConnectionConstants {
        static final int CURSOR_UPDATE_IMMEDIATE = 1;
    }
}
