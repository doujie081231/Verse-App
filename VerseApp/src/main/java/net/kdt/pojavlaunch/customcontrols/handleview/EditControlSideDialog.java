package net.kdt.pojavlaunch.customcontrols.handleview;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import static net.kdt.pojavlaunch.Tools.currentDisplayMetrics;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import com.kdt.SideDialogView;

import net.kdt.pojavlaunch.EfficientAndroidLWJGLKeycode;
import com.verse.explorer.app.R;
import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.colorselector.ColorSelector;
import net.kdt.pojavlaunch.customcontrols.ControlData;
import net.kdt.pojavlaunch.customcontrols.ControlDrawerData;
import net.kdt.pojavlaunch.customcontrols.ControlJoystickData;
import net.kdt.pojavlaunch.customcontrols.buttons.ControlDrawer;
import net.kdt.pojavlaunch.customcontrols.buttons.ControlInterface;
import net.kdt.pojavlaunch.utils.interfaces.SimpleItemSelectedListener;
import net.kdt.pojavlaunch.utils.interfaces.SimpleSeekBarListener;
import net.kdt.pojavlaunch.utils.interfaces.SimpleTextWatcher;

import java.util.List;

public class EditControlSideDialog extends SideDialogView {

    private final Spinner[] mKeycodeSpinners = new Spinner[4];
    public boolean internalChanges = false; // True when we programmatically change stuff.
    private final View.OnLayoutChangeListener mLayoutChangedListener = new View.OnLayoutChangeListener() {
        @Override
        public void onLayoutChange(View v, int left, int top, int right, int bottom, int oldLeft, int oldTop, int oldRight, int oldBottom) {
            if (internalChanges) return;

            internalChanges = true;
            float width = textToSizePx(mWidthEditText.getText().toString());

            if (width >= 0 && Math.abs((right - left) - width) > 1) {
                mWidthEditText.setText(sizeToText(right - left));
            }
            float height = textToSizePx(mHeightEditText.getText().toString());
            if (height >= 0 && Math.abs((bottom - top) - height) > 1) {
                mHeightEditText.setText(sizeToText(bottom - top));
            }

            internalChanges = false;
        }
    };
    private EditText mNameEditText, mWidthEditText, mHeightEditText;
    @SuppressLint("UseSwitchCompatOrMaterialCode")
    private Switch mToggleSwitch, mPassthroughSwitch, mSwipeableSwitch, mForwardLockSwitch, mAbsoluteTrackingSwitch;
    private Spinner mOrientationSpinner;
    private final TextView[] mKeycodeTextviews = new TextView[4];
    private SeekBar mStrokeWidthSeekbar, mCornerRadiusSeekbar, mAlphaSeekbar;
    private TextView mStrokePercentTextView, mCornerRadiusPercentTextView, mAlphaPercentTextView;
    private TextView mSelectBackgroundColor, mSelectStrokeColor;
    private ArrayAdapter<String> mAdapter;
    private List<String> mSpecialArray;
    private CheckBox mDisplayInGameCheckbox, mDisplayInMenuCheckbox;
    private ControlInterface mCurrentlyEditedButton;
    /**
     * 尺寸输入方式。对齐 ZL2 的 ButtonSize.Type.Percentage / Dp：
     * 默认按「屏幕高度的百分比」输入（换设备/换分辨率时按键仍是同样比例），
     * 点标题可切回精确像素。底层依然写回 ControlData 的 px→dp 存储，
     * 旧布局无需迁移。
     */
    private boolean mSizeInPercent = true;
    // Decorative textviews
    private TextView mOrientationTextView, mMappingTextView, mNameTextView,
            mCornerRadiusTextView, mVisibilityTextView, mSizeTextview, mSizeXTextView;

    // Color selector related stuff
    private ColorSelector mColorSelector;
    private final ViewGroup mParent;

    public EditControlSideDialog(Context context, ViewGroup parent) {
        super(context, parent, R.layout.dialog_control_button_setting);
        mParent = parent;
    }

    @Override
    protected void onInflate() {
        bindLayout();
        buildColorSelector();
        loadAdapter();
        setupRealTimeListeners();
        // 首次选按钮时对话框可能还没 inflate（mKeycodeSpinners 里都是 null，绑不了监听），
        // 等这里视图建好、adapter 就绪后补绑一次当前按钮的键位下拉。
        if (mCurrentlyEditedButton != null) {
            bindKeycodeSpinnerListeners(mCurrentlyEditedButton);
        }
    }

    @Override
    protected void onDestroy() {
        if (mColorSelector != null) mColorSelector.disappear(true);
    }

    private void buildColorSelector() {
        mColorSelector = new ColorSelector(mParent.getContext(), mParent, null);
    }

    /**
     * Slide the layout into the visible screen area
     */
    public void appearColor(boolean fromRight, int color) {
        mColorSelector.show(fromRight, color == -1 ? Color.WHITE : color);
    }

    /**
     * Slide out the layout
     */
    public void disappearColor() {
        if (mColorSelector != null) mColorSelector.disappear(false);
    }

    /**
     * Slide out the first visible layer.
     *
     * @return True if the last layer is disappearing
     */
    public boolean disappearLayer() {
        if (mColorSelector.isDisplaying()) {
            disappearColor();
            return false;
        } else {
            disappear(false);
            return true;
        }
    }

    /**
     * Switch the panels position if needed
     */
    public void adaptPanelPosition() {
        if (mDisplaying) {
            boolean isAtRight = mCurrentlyEditedButton.getControlView().getX() + mCurrentlyEditedButton.getControlView().getWidth() / 2f < currentDisplayMetrics.widthPixels / 2f;
            appear(isAtRight);
            if (mColorSelector.isDisplaying()) {
                Tools.runOnUiThread(() -> appearColor(isAtRight, mCurrentlyEditedButton.getProperties().bgColor));
            }
        }
    }

    public static void setPercentageText(TextView textView, int progress) {
        textView.setText(textView.getContext().getString(R.string.percent_format, progress));
    }

    /* LOADING VALUES */

    /**
     * Load values for basic control data
     */
    /** 把内部像素值换算成当前输入框单位的文本 */
    private String sizeToText(float px) {
        if (mSizeInPercent) {
            float percent = px / Math.max(1f, currentDisplayMetrics.heightPixels) * 100f;
            return String.format(java.util.Locale.US, "%.1f", percent);
        }
        return String.valueOf(Math.round(px));
    }

    /** 把输入框文本换算成内部像素值；非法输入返回 -1 */
    private float textToSizePx(String text) {
        float value = safeParseFloat(text);
        if (value < 0) return -1f;
        return mSizeInPercent
                ? value / 100f * currentDisplayMetrics.heightPixels
                : value;
    }

    private void refreshSizeInputs() {
        if (mCurrentlyEditedButton == null) return;
        internalChanges = true;
        mWidthEditText.setText(sizeToText(mCurrentlyEditedButton.getProperties().getWidth()));
        mHeightEditText.setText(sizeToText(mCurrentlyEditedButton.getProperties().getHeight()));
        internalChanges = false;
    }

    private void updateSizeLabels() {
        mSizeTextview.setText(mSizeInPercent ? "尺寸（屏幕高度 % · 点此切换 px）" : "尺寸（像素 px · 点此切换 %）");
        mWidthEditText.setHint(mSizeInPercent ? "宽 %" : "宽 px");
        mHeightEditText.setHint(mSizeInPercent ? "高 %" : "高 px");
    }

    /** 通知所属布局：用户改了属性，退出/保存前需要走保存确认 */
    private void markModified() {
        if (mParent instanceof net.kdt.pojavlaunch.customcontrols.ControlLayout) {
            ((net.kdt.pojavlaunch.customcontrols.ControlLayout) mParent).setModified(true);
        }
    }

    /** 把适配器下标换算成键码；越界返回 null */
    private Integer keycodeAtAdapterIndex(int adapterIndex) {
        if (mSpecialArray == null || mAdapter == null) return null;
        if (adapterIndex < 0 || adapterIndex >= mAdapter.getCount()) return null;
        if (adapterIndex < mSpecialArray.size()) {
            return adapterIndex - mSpecialArray.size();
        }
        int keyIndex = adapterIndex - mSpecialArray.size();
        try {
            return (int) EfficientAndroidLWJGLKeycode.getValueByIndex(keyIndex);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private int adapterIndexForKeycode(int keycode) {
        if (mSpecialArray == null) return 0;
        int index;
        if (keycode < 0) {
            index = keycode + mSpecialArray.size();
        } else {
            int keyIndex = EfficientAndroidLWJGLKeycode.getIndexByValue(keycode);
            index = keyIndex < 0 ? 0 : keyIndex + mSpecialArray.size();
        }
        if (mAdapter != null && mAdapter.getCount() > 0) {
            index = Math.max(0, Math.min(index, mAdapter.getCount() - 1));
        }
        return Math.max(0, index);
    }

    /** 同步键值栏文本；loadValues 与选择回调共用 */
    private void refreshKeycodeTextview(int slot) {
        if (slot < 0 || slot >= mKeycodeSpinners.length || mAdapter == null) return;
        if (mKeycodeSpinners[slot] == null) return;
        int position = mKeycodeSpinners[slot].getSelectedItemPosition();
        if (position < 0 || position >= mAdapter.getCount()) return;
        Object item = mAdapter.getItem(position);
        if (item instanceof String) {
            mKeycodeTextviews[slot].setText((String) item);
        }
    }

    /**
     * 把某个键位槽设为适配器下标对应的键：同时写回属性、同步下拉与键值栏文本。
     * KeyPicker 回调与下拉选择都走这里，不再依赖 AdapterView 延迟的 onItemSelected
     * （同位置选中时它不会再回调，键值栏也不会刷新）。
     */
    private void applyKeycodeSelection(int slot, int adapterIndex) {
        if (mCurrentlyEditedButton == null) return;
        ControlData props = mCurrentlyEditedButton.getProperties();
        if (props == null || props.keycodes == null || slot < 0 || slot >= props.keycodes.length) return;
        Integer keycode = keycodeAtAdapterIndex(adapterIndex);
        if (keycode == null) return;
        boolean changed = props.keycodes[slot] != keycode;
        props.keycodes[slot] = keycode;
        Spinner spinner = mKeycodeSpinners[slot];
        if (spinner != null && spinner.getSelectedItemPosition() != adapterIndex) {
            spinner.setSelection(adapterIndex);
        }
        refreshKeycodeTextview(slot);
        if (changed) markModified();
    }

    public void loadValues(ControlData data) {
        setDefaultVisibilitySetting();
        mOrientationTextView.setVisibility(GONE);
        mOrientationSpinner.setVisibility(GONE);
        mForwardLockSwitch.setVisibility(GONE);
        mAbsoluteTrackingSwitch.setVisibility(GONE);

        mNameEditText.setText(data.name);
        internalChanges = true;
        mWidthEditText.setText(sizeToText(data.getWidth()));
        mHeightEditText.setText(sizeToText(data.getHeight()));
        internalChanges = false;

        mAlphaSeekbar.setProgress((int) (data.opacity * 100));
        mStrokeWidthSeekbar.setProgress((int) data.strokeWidth * 10);
        mCornerRadiusSeekbar.setProgress((int) data.cornerRadius);

        setPercentageText(mAlphaPercentTextView, (int) (data.opacity * 100));
        setPercentageText(mStrokePercentTextView, (int) data.strokeWidth * 10);
        setPercentageText(mCornerRadiusPercentTextView, (int) data.cornerRadius);

        mToggleSwitch.setChecked(data.isToggle);
        mPassthroughSwitch.setChecked(data.passThruEnabled);
        mSwipeableSwitch.setChecked(data.isSwipeable);

        mDisplayInGameCheckbox.setChecked(data.displayInGame);
        mDisplayInMenuCheckbox.setChecked(data.displayInMenu);

        for (int i = 0; i < data.keycodes.length && i < mKeycodeSpinners.length; i++) {
            int adapterIndex = adapterIndexForKeycode(data.keycodes[i]);
            setSpinnerSelectionSafe(mKeycodeSpinners[i], adapterIndex);
            refreshKeycodeTextview(i);
        }
    }

    /**
     * 安全设置下拉选中项：索引越界（负值或超出列表长度）时钳制到有效范围，
     * 避免 AdapterView 直接忽略越界 setSelection 导致下拉显示空白/选不中。
     */
    private void setSpinnerSelectionSafe(Spinner spinner, int index) {
        if (spinner == null || spinner.getAdapter() == null) {
            return;
        }
        int count = spinner.getAdapter().getCount();
        if (count <= 0) {
            return;
        }
        spinner.setSelection(Math.max(0, Math.min(index, count - 1)));
    }

    /**
     * Load values for extended control data
     */
    public void loadValues(ControlDrawerData data) {
        loadValues(data.properties);

        mOrientationSpinner.setSelection(
                ControlDrawerData.orientationToInt(data.orientation));

        mMappingTextView.setVisibility(GONE);
        for (int i = 0; i < mKeycodeSpinners.length; i++) {
            mKeycodeSpinners[i].setVisibility(GONE);
            mKeycodeTextviews[i].setVisibility(GONE);
        }

        mOrientationTextView.setVisibility(VISIBLE);
        mOrientationSpinner.setVisibility(VISIBLE);

        mSwipeableSwitch.setVisibility(View.GONE);
        mPassthroughSwitch.setVisibility(View.GONE);
        mToggleSwitch.setVisibility(View.GONE);
    }

    /**
     * Load values for the joystick
     */
    public void loadJoystickValues(ControlJoystickData data) {
        loadValues(data);

        mMappingTextView.setVisibility(GONE);
        for (int i = 0; i < mKeycodeSpinners.length; i++) {
            mKeycodeSpinners[i].setVisibility(GONE);
            mKeycodeTextviews[i].setVisibility(GONE);
        }

        mNameTextView.setVisibility(GONE);
        mNameEditText.setVisibility(GONE);

        mCornerRadiusTextView.setVisibility(GONE);
        mCornerRadiusSeekbar.setVisibility(GONE);
        mCornerRadiusPercentTextView.setVisibility(GONE);

        mSwipeableSwitch.setVisibility(View.GONE);
        mPassthroughSwitch.setVisibility(View.GONE);
        mToggleSwitch.setVisibility(View.GONE);

        mForwardLockSwitch.setVisibility(VISIBLE);
        mForwardLockSwitch.setChecked(data.forwardLock);

        mAbsoluteTrackingSwitch.setVisibility(VISIBLE);
        mAbsoluteTrackingSwitch.setChecked(data.absolute);
    }

    /**
     * Load values for sub buttons
     */
    public void loadSubButtonValues(ControlData data, ControlDrawerData.Orientation drawerOrientation) {
        loadValues(data);

        // Size linked to the parent drawer depending on the drawer settings
        if(drawerOrientation != ControlDrawerData.Orientation.FREE){
            mSizeTextview.setVisibility(GONE);
            mSizeXTextView.setVisibility(GONE);
            mWidthEditText.setVisibility(GONE);
            mHeightEditText.setVisibility(GONE);
        }

        // No conditional, already depends on the parent drawer visibility
        mVisibilityTextView.setVisibility(GONE);
        mDisplayInMenuCheckbox.setVisibility(GONE);
        mDisplayInGameCheckbox.setVisibility(GONE);
    }

    private void loadAdapter() {
        //Initialize adapter for keycodes
        mAdapter = new ArrayAdapter<>(mDialogContent.getContext(), R.layout.item_centered_textview);
        mSpecialArray = ControlData.buildSpecialButtonArray();

        mAdapter.addAll(mSpecialArray);
        mAdapter.addAll(EfficientAndroidLWJGLKeycode.generateKeyName());
        mAdapter.setDropDownViewResource(android.R.layout.simple_list_item_single_choice);

        for (Spinner spinner : mKeycodeSpinners) {
            spinner.setAdapter(mAdapter);
        }

        // Orientation spinner
        ArrayAdapter<ControlDrawerData.Orientation> adapter = new ArrayAdapter<>(mDialogContent.getContext(), android.R.layout.simple_spinner_item);
        adapter.addAll(ControlDrawerData.getOrientations());
        adapter.setDropDownViewResource(android.R.layout.simple_list_item_single_choice);

        mOrientationSpinner.setAdapter(adapter);
    }

    private void setDefaultVisibilitySetting() {
        for (int i = 0; i < ((ViewGroup)mDialogContent).getChildCount(); ++i) {
            ((ViewGroup)mDialogContent).getChildAt(i).setVisibility(VISIBLE);
        }
        for(Spinner s : mKeycodeSpinners) {
            s.setVisibility(View.INVISIBLE);
        }
    }

    private void bindLayout() {
        mNameEditText = mDialogContent.findViewById(R.id.editName_editText);
        mWidthEditText = mDialogContent.findViewById(R.id.editSize_editTextX);
        mHeightEditText = mDialogContent.findViewById(R.id.editSize_editTextY);
        mToggleSwitch = mDialogContent.findViewById(R.id.checkboxToggle);
        mPassthroughSwitch = mDialogContent.findViewById(R.id.checkboxPassThrough);
        mSwipeableSwitch = mDialogContent.findViewById(R.id.checkboxSwipeable);
        mForwardLockSwitch = mDialogContent.findViewById(R.id.checkboxForwardLock);
        mAbsoluteTrackingSwitch = mDialogContent.findViewById(R.id.checkboxAbsoluteFingerTracking);
        mKeycodeSpinners[0] = mDialogContent.findViewById(R.id.editMapping_spinner_1);
        mKeycodeSpinners[1] = mDialogContent.findViewById(R.id.editMapping_spinner_2);
        mKeycodeSpinners[2] = mDialogContent.findViewById(R.id.editMapping_spinner_3);
        mKeycodeSpinners[3] = mDialogContent.findViewById(R.id.editMapping_spinner_4);
        mKeycodeTextviews[0] = mDialogContent.findViewById(R.id.mapping_1_textview);
        mKeycodeTextviews[1] = mDialogContent.findViewById(R.id.mapping_2_textview);
        mKeycodeTextviews[2] = mDialogContent.findViewById(R.id.mapping_3_textview);
        mKeycodeTextviews[3] = mDialogContent.findViewById(R.id.mapping_4_textview);
        mOrientationSpinner = mDialogContent.findViewById(R.id.editOrientation_spinner);
        mStrokeWidthSeekbar = mDialogContent.findViewById(R.id.editStrokeWidth_seekbar);
        mCornerRadiusSeekbar = mDialogContent.findViewById(R.id.editCornerRadius_seekbar);
        mAlphaSeekbar = mDialogContent.findViewById(R.id.editButtonOpacity_seekbar);
        mSelectBackgroundColor = mDialogContent.findViewById(R.id.editBackgroundColor_textView);
        mSelectStrokeColor = mDialogContent.findViewById(R.id.editStrokeColor_textView);
        mStrokePercentTextView = mDialogContent.findViewById(R.id.editStrokeWidth_textView_percent);
        mAlphaPercentTextView = mDialogContent.findViewById(R.id.editButtonOpacity_textView_percent);
        mCornerRadiusPercentTextView = mDialogContent.findViewById(R.id.editCornerRadius_textView_percent);
        mDisplayInGameCheckbox = mDialogContent.findViewById(R.id.visibility_game_checkbox);
        mDisplayInMenuCheckbox = mDialogContent.findViewById(R.id.visibility_menu_checkbox);

        //Decorative stuff
        mMappingTextView = mDialogContent.findViewById(R.id.editMapping_textView);
        mOrientationTextView = mDialogContent.findViewById(R.id.editOrientation_textView);
        mNameTextView = mDialogContent.findViewById(R.id.editName_textView);
        mCornerRadiusTextView = mDialogContent.findViewById(R.id.editCornerRadius_textView);
        mVisibilityTextView = mDialogContent.findViewById(R.id.visibility_textview);
        mSizeTextview = mDialogContent.findViewById(R.id.editSize_textView);
        mSizeXTextView = mDialogContent.findViewById(R.id.editSize_x_textView);
    }

    /**
     * A long function linking all the displayed data on the popup and,
     * the currently edited mCurrentlyEditedButton
     * @noinspection SuspiciousNameCombination
     */
    private void setupRealTimeListeners() {
        // ZL2 的 ButtonSize.Type 切换：默认屏幕比例，点标题切精确像素
        updateSizeLabels();
        mSizeTextview.setOnClickListener(v -> {
            mSizeInPercent = !mSizeInPercent;
            updateSizeLabels();
            refreshSizeInputs();
        });

        mNameEditText.addTextChangedListener((SimpleTextWatcher) s -> {
            if (internalChanges) return;

            mCurrentlyEditedButton.getProperties().name = s.toString();

            // Cheap and unoptimized, doesn't break the abstraction layer
            mCurrentlyEditedButton.setProperties(mCurrentlyEditedButton.getProperties(), false);
            markModified();
        });

        mWidthEditText.addTextChangedListener((SimpleTextWatcher) s -> {
            if (internalChanges) return;

            float width = textToSizePx(s.toString());
            if (width >= 0) {
                mCurrentlyEditedButton.getProperties().setWidth(width);
                if (mCurrentlyEditedButton.getProperties() instanceof ControlJoystickData) {
                    // Joysticks are square
                     mCurrentlyEditedButton.getProperties().setHeight(width);
                }
                mCurrentlyEditedButton.updateProperties();
                markModified();
            }
        });

        mHeightEditText.addTextChangedListener((SimpleTextWatcher) s -> {
            if (internalChanges) return;

            float height = textToSizePx(s.toString());
            if (height >= 0) {
                mCurrentlyEditedButton.getProperties().setHeight(height);
                if (mCurrentlyEditedButton.getProperties() instanceof ControlJoystickData) {
                    // Joysticks are square
                    mCurrentlyEditedButton.getProperties().setWidth(height);
                }
                mCurrentlyEditedButton.updateProperties();
                markModified();
            }
        });

        mSwipeableSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (internalChanges) return;
            mCurrentlyEditedButton.getProperties().isSwipeable = isChecked;
        });
        mToggleSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (internalChanges) return;
            mCurrentlyEditedButton.getProperties().isToggle = isChecked;
        });
        mPassthroughSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (internalChanges) return;
            mCurrentlyEditedButton.getProperties().passThruEnabled = isChecked;
        });
        mForwardLockSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (internalChanges) return;
            if(mCurrentlyEditedButton.getProperties() instanceof ControlJoystickData){
                ((ControlJoystickData) mCurrentlyEditedButton.getProperties()).forwardLock = isChecked;
            }
        });
        mAbsoluteTrackingSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (internalChanges) return;
            if(mCurrentlyEditedButton.getProperties() instanceof ControlJoystickData){
                ((ControlJoystickData) mCurrentlyEditedButton.getProperties()).absolute = isChecked;
            }
        });

        mAlphaSeekbar.setOnSeekBarChangeListener((SimpleSeekBarListener) (seekBar, progress, fromUser) -> {
            if (internalChanges) return;
            mCurrentlyEditedButton.getProperties().opacity = mAlphaSeekbar.getProgress() / 100f;
            mCurrentlyEditedButton.getControlView().setAlpha(mAlphaSeekbar.getProgress() / 100f);
            setPercentageText(mAlphaPercentTextView, progress);
        });

        mStrokeWidthSeekbar.setOnSeekBarChangeListener((SimpleSeekBarListener) (seekBar, progress, fromUser) -> {
            if (internalChanges) return;
            mCurrentlyEditedButton.getProperties().strokeWidth = mStrokeWidthSeekbar.getProgress() / 10F;
            mCurrentlyEditedButton.setBackground();
            setPercentageText(mStrokePercentTextView, progress);
        });

        mCornerRadiusSeekbar.setOnSeekBarChangeListener((SimpleSeekBarListener) (seekBar, progress, fromUser) -> {
            if (internalChanges) return;
            mCurrentlyEditedButton.getProperties().cornerRadius = mCornerRadiusSeekbar.getProgress();
            mCurrentlyEditedButton.setBackground();
            setPercentageText(mCornerRadiusPercentTextView, progress);
        });


        for (int i = 0; i < mKeycodeSpinners.length; ++i) {
            int finalI = i;
            // 点「键值」栏：弹虚拟键盘直接点按键（原来是长下拉列表，要一个个往下滑）
            mKeycodeTextviews[i].setOnClickListener(v ->
                    KeyPickerDialog.show(
                            v.getContext(),
                            mSpecialArray.size(),
                            mSpecialArray,
                            mKeycodeSpinners[finalI].getSelectedItemPosition(),
                            index -> applyKeycodeSelection(finalI, index)));
            // 长按仍保留原下拉：输入法键、媒体键等冷门键在这里还能选到
            mKeycodeTextviews[i].setOnLongClickListener(v -> {
                mKeycodeSpinners[finalI].performClick();
                return true;
            });
        }


        mOrientationSpinner.setOnItemSelectedListener((SimpleItemSelectedListener) (parent, view, position, id) -> {
            // Side note, spinner listeners are fired later than all the other ones.
            // Meaning the internalChanges bool is useless here.

            if (mCurrentlyEditedButton instanceof ControlDrawer) {
                ControlDrawerData.Orientation orientation = ControlDrawerData.intToOrientation(mOrientationSpinner.getSelectedItemPosition());
                if (((ControlDrawer) mCurrentlyEditedButton).drawerData.orientation != orientation) {
                    ((ControlDrawer) mCurrentlyEditedButton).drawerData.orientation = orientation;
                    ((ControlDrawer) mCurrentlyEditedButton).syncButtons();
                    markModified();
                }
            }
        });

        mDisplayInGameCheckbox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (internalChanges) return;
            mCurrentlyEditedButton.getProperties().displayInGame = isChecked;
        });

        mDisplayInMenuCheckbox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (internalChanges) return;
            mCurrentlyEditedButton.getProperties().displayInMenu = isChecked;
        });

        mSelectStrokeColor.setOnClickListener(v -> {
            mColorSelector.setAlphaEnabled(false);
            mColorSelector.setColorSelectionListener(color -> {
                mCurrentlyEditedButton.getProperties().strokeColor = color;
                mCurrentlyEditedButton.setBackground();
            });
            appearColor(isAtRight(), mCurrentlyEditedButton.getProperties().strokeColor);
        });

        mSelectBackgroundColor.setOnClickListener(v -> {
            mColorSelector.setAlphaEnabled(true);
            mColorSelector.setColorSelectionListener(color -> {
                mCurrentlyEditedButton.getProperties().bgColor = color;
                mCurrentlyEditedButton.setBackground();
            });
            appearColor(isAtRight(), mCurrentlyEditedButton.getProperties().bgColor);
        });
    }

    private float safeParseFloat(String string) {
        float out = -1; // -1
        try {
            out = Float.parseFloat(string);
        } catch (NumberFormatException e) {
            Log.e("EditControlPopup", e.toString());
        }
        return out;
    }

    public void setCurrentlyEditedButton(ControlInterface button) {
        if (mCurrentlyEditedButton != null)
            mCurrentlyEditedButton.getControlView().removeOnLayoutChangeListener(mLayoutChangedListener);
        mCurrentlyEditedButton = button;
        if (button == null) {
            unbindKeycodeSpinnerListeners();
            return;
        }
        button.getControlView().addOnLayoutChangeListener(mLayoutChangedListener);
        // 首次选择按钮时对话框还没 inflate（mKeycodeSpinners 尚未赋值，元素全为 null），
        // 这时绑不了监听，交给 onInflate 结束后补绑；已 inflate 时则立即绑定。
        bindKeycodeSpinnerListeners(button);
    }

    /**
     * 把键位下拉的选中监听绑定到指定按钮对象：AdapterView 的 onItemSelected 会晚于
     * loadValues 异步派发，若回调时读取「当前编辑对象」会把上一个按钮/程序的选中位置
     * 写到新选中的按钮上（修改键位后保存错乱/丢失）。未 inflate 时对应 spinner 为 null，跳过。
     */
    private void bindKeycodeSpinnerListeners(final ControlInterface target) {
        if (target == null) return;
        for (int i = 0; i < mKeycodeSpinners.length; ++i) {
            final int slot = i;
            final Spinner spinner = mKeycodeSpinners[i];
            if (spinner == null) continue;
            spinner.setOnItemSelectedListener((SimpleItemSelectedListener) (parent, view, position, id) -> {
                if (mCurrentlyEditedButton != target) return;
                if (spinner.getSelectedItemPosition() != position) return;
                if (target.getProperties() == null || target.getProperties().keycodes == null ||
                        slot >= target.getProperties().keycodes.length) {
                    return;
                }
                // 程序同步选择与用户改选都会走到这里；只在键码确实变化时标记修改
                applyKeycodeSelection(slot, position);
            });
        }
    }

    /** 布局重载/关闭编辑窗口时断开对已移除控件的引用，避免继续写入旧对象 */
    public void clearCurrentlyEditedButton() {
        setCurrentlyEditedButton(null);
    }

    private void unbindKeycodeSpinnerListeners() {
        for (Spinner spinner : mKeycodeSpinners) {
            if (spinner != null) spinner.setOnItemSelectedListener(null);
        }
    }

    /** 编辑器「控件组」面板用：当前选中的控件（没选中时为 null） */
    public ControlInterface getCurrentlyEditedButton() {
        return mCurrentlyEditedButton;
    }

    /** 编辑器「控件组」面板用：当前控件是否正在被编辑 */
    public boolean hasCurrentlyEditedButton() {
        return mCurrentlyEditedButton != null;
    }

}
