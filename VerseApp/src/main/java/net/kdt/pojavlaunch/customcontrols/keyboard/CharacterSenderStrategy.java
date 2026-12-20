package net.kdt.pojavlaunch.customcontrols.keyboard;

/** Simple interface for sending chars through whatever bridge will be necessary */
public interface CharacterSenderStrategy {
    /** Called when there is a character to delete, may be called multiple times in a row */
    void sendBackspace();

    /** Called when we want to send enter specifically */
    void sendEnter();

    /** Called when there is a character to send, may be called multiple times in a row */
    void sendChar(char character);

    /** 方向键与其它未识别按键：供输入法 InputConnection 转发（对齐 ZL2） */
    default void sendLeft() {}

    default void sendRight() {}

    default void sendUp() {}

    default void sendDown() {}

    default void sendOther(android.view.KeyEvent event) {}
}
