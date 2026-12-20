package net.kdt.pojavlaunch.customcontrols.keyboard;

/** 文本输入事件监听（对齐 ZL2 的 InputListener） */
public interface InputListener {
    void onSend(char character);

    void onBackspace();

    void onEnter();
}
