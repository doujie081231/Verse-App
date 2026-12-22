package net.kdt.pojavlaunch.customcontrols;

import static android.content.Context.INPUT_METHOD_SERVICE;
import static net.kdt.pojavlaunch.Tools.currentDisplayMetrics;

import static org.lwjgl.glfw.CallbackBridge.isGrabbing;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Build;
import android.util.AttributeSet;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import com.google.gson.JsonSyntaxException;
import com.kdt.pickafile.FileListView;
import com.kdt.pickafile.FileSelectedListener;

import net.kdt.pojavlaunch.GrabListener;
import net.kdt.pojavlaunch.MinecraftGLSurface;
import com.verse.explorer.app.R;
import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.customcontrols.buttons.ControlButton;
import net.kdt.pojavlaunch.customcontrols.buttons.ControlDrawer;
import net.kdt.pojavlaunch.customcontrols.buttons.ControlInterface;
import net.kdt.pojavlaunch.customcontrols.buttons.ControlJoystick;
import net.kdt.pojavlaunch.customcontrols.buttons.ControlSubButton;
import net.kdt.pojavlaunch.customcontrols.handleview.ActionRow;
import net.kdt.pojavlaunch.customcontrols.handleview.ControlHandleView;
import net.kdt.pojavlaunch.customcontrols.handleview.EditControlSideDialog;
import net.kdt.pojavlaunch.prefs.LauncherPreferences;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

public class ControlLayout extends FrameLayout implements GrabListener {
	protected CustomControls mLayout;
	/* Accessible when inside the game by ControlInterface implementations, cached for perf. */
	private MinecraftGLSurface mGameSurface = null;

	/* Cache to buttons for performance purposes */
	private List<ControlInterface> mButtons;
	private boolean mModifiable = false;
	/** 是否绘制控件边缘：与编辑模式相互独立（编辑模式开关不应被它带上/带下） */
	private boolean mShowViewBoundaries = false;
	private boolean mIsModified;
	private boolean mControlVisible = false;

	/* 控件组：组 id → 当前是否显示；组 id → 组内控件视图；组 id → 尚未创建视图的组数据 */
	private final HashMap<String, Boolean> mGroupVisibility = new HashMap<>();
	private final HashMap<String, List<View>> mGroupViews = new HashMap<>();
	private final HashMap<String, CustomControls.ControlGroupData> mGroupData = new HashMap<>();
	private final java.util.HashSet<String> mCreatedGroups = new java.util.HashSet<>();
	/**
	 * 编辑器预览场景：null = 普通编辑态（所有控件组都显示）；
	 * "in_game" / "in_menu" = 按该场景模拟显示（对齐 ZL2 的预览模式）。
	 */
	private String mEditorPreviewScenario = null;
	/** 编辑器聚焦的控件组：其余组半透明显示，便于在复杂布局里看清当前组（控件预览） */
	private String mFocusedGroupId = null;
	/** pointerFollow 按钮在 GUI 态拖动时的光标移动回调（由宿主 Activity 注入） */
	public interface PointerFollowMoveListener { void onPointerFollowMove(float dx, float dy); }
	private PointerFollowMoveListener mPointerFollowMoveListener;
	private static final float FOCUS_DIM_ALPHA = 0.25f;
	/** 最后一次输入来源（触摸/鼠标/手柄）：驱动「鼠标或手柄操作时隐藏」的控件组 */
	private int mLastInputSource = CustomControls.ControlGroupData.INPUT_TOUCH;
	/** 编辑器预览时模拟的输入来源，只在预览模式生效 */
	private int mEditorPreviewInput = CustomControls.ControlGroupData.INPUT_TOUCH;

	private EditControlSideDialog mControlDialog = null;
	private ControlHandleView mHandleView;
	private ControlButtonMenuListener mMenuListener;
	public ActionRow mActionRow = null;
	public String mLayoutFileName;

	public ControlLayout(Context ctx) {
		super(ctx);
	}

	public ControlLayout(Context ctx, AttributeSet attrs) {
		super(ctx, attrs);
	}


	public void loadLayout(String jsonPath) throws IOException, JsonSyntaxException {
		CustomControls layout = LayoutConverter.loadAndConvertIfNecessary(jsonPath);
		if(layout != null) {
			loadLayout(layout);
			updateLoadedFileName(jsonPath);
			return;
		}

		throw new IOException("Unsupported control layout version");
	}

	public void loadLayout(CustomControls controlLayout) {
		// 重载布局前先断开旧编辑会话：否则属性对话框仍持有已被移除的旧按钮，
		// 后续修改写到已脱离布局的对象上，保存时修改就「消失」。
		clearEditingState();
		boolean sanitizedModified = false;
		if(controlLayout != null) {
			// 任何来源（v8 / ZL2 转换 / 仓库布局）都可能缺列表字段：默认布局 JSON 里
			// 就没有 mJoystickDataList。必须在 sanitize 之前补齐，否则下面遍历直接 NPE，
			// 表现为「添加方向控制键后保存，重载布局整个失败」。
			if (controlLayout.mControlDataList == null) controlLayout.mControlDataList = new ArrayList<>();
			if (controlLayout.mDrawerDataList == null) controlLayout.mDrawerDataList = new ArrayList<>();
			if (controlLayout.mJoystickDataList == null) controlLayout.mJoystickDataList = new ArrayList<>();
			sanitizedModified = LayoutSanitizer.sanitizeLayout(controlLayout);
		}
		if(mActionRow == null){
			mActionRow = new ActionRow(getContext());
			addView(mActionRow);
		}

		removeAllButtons();
		mGroupViews.clear();
		mGroupVisibility.clear();
		mGroupData.clear();
		mCreatedGroups.clear();
		if(mLayout != null) {
			mLayout.mControlDataList = null;
			mLayout = null;
		}

		System.gc();
		mapTable.clear();

		// Cleanup buttons only when input layout is null
		if (controlLayout == null) return;

		mLayout = controlLayout;
		// 兜底：任何来源的布局在渲染前都按 groupId 重建控件组成员
		mLayout.rebuildControlGroups();
		// 仓库布局存的是千分比尺寸，这里按当前屏幕重算成 dp——与 FCL「渲染时算尺寸」
		// 一致，换设备/转屏后重新加载即对齐（旧实现导入时就把尺寸焊死成 dp）
		applyPercentSizes(mLayout);

		List<CustomControls.ControlGroupData> groups = controlLayout.mControlGroups;
		if (groups != null) {
			// 仓库布局：按控件组管理，隐藏组先不创建视图，点击切换时再按需创建
			for (CustomControls.ControlGroupData group : groups) {
				mGroupData.put(group.id, group);
				mGroupVisibility.put(group.id, group.visible);
			}
			// 摇杆先于按钮创建，保证触摸分发顺序与旧版一致
			for (CustomControls.ControlGroupData group : groups) {
				if (isGroupVisible(group.id) || mModifiable) createGroupJoystickViews(group);
			}
			// 未归入任何控件组的摇杆 / 按键（编辑器里新添加的）也必须渲染。
			// 参考 ZL2：所有 widget 都参与渲染，分组只决定显隐。此前只遍历组内成员，
			// 新加的方向键保存后重载就被丢掉，表现为「添加后保存直接消失」。
			for (ControlJoystickData joystick : mLayout.mJoystickDataList) {
				if (joystick != null && mGroupData.get(joystick.groupId) == null) addJoystickView(joystick);
			}
			for (CustomControls.ControlGroupData group : groups) {
				if (isGroupVisible(group.id) || mModifiable) createGroupButtonViews(group);
			}
			for (ControlData button : mLayout.mControlDataList) {
				if (button != null && mGroupData.get(button.groupId) == null) addControlView(button);
			}
		} else {
			// Joystick(s) first, to workaround the touch dispatch
			for(ControlJoystickData joystick : mLayout.mJoystickDataList){
				addJoystickView(joystick);
			}

			//CONTROL BUTTON
			for (ControlData button : controlLayout.mControlDataList) {
				addControlView(button);
			}
		}

		//CONTROL DRAWER
		for(ControlDrawerData drawerData : controlLayout.mDrawerDataList){
			ControlDrawer drawer = addDrawerView(drawerData);
			if(mModifiable) drawer.areButtonsVisible = true;
		}

		mLayout.scaledAt = LauncherPreferences.PREF_BUTTONSIZE;

		setModified(sanitizedModified);
		mButtons = null;
		getButtonChildren(); // Force refresh
		// 按当前场景（游戏内/菜单）应用一次控件组显隐：组视图默认是 VISIBLE，
		// 不处理的话「仅菜单内」的组进游戏会一直挂在屏幕上。
		refreshGroupVisibility();
	} // loadLayout

	/** 控件组当前是否显示；未登记的组（旧版布局）视为常驻显示 */
	public boolean isGroupVisible(String groupId) {
		if (groupId == null || groupId.isEmpty()) return true;
		Boolean visible = mGroupVisibility.get(groupId);
		if (visible != null && !visible) return false;
		return isGroupVisibleInCurrentScenario(groupId);
	}

	/**
	 * 组在当前场景下是否应当显示。
	 * 游戏内 = 鼠标被捕获（对着世界）；菜单内 = 鼠标被释放（背包/聊天等界面）。
	 * 编辑器里未开预览时一律显示，开了预览就按模拟场景判断。
	 */
	private boolean isGroupVisibleInCurrentScenario(String groupId) {
		CustomControls.ControlGroupData group = mGroupData.get(groupId);
		if (group == null) return true;
		boolean grabbing;
		int inputSource;
		if (mModifiable) {
			if (mEditorPreviewScenario == null) return true;
			grabbing = CustomControls.ControlGroupData.VISIBILITY_IN_GAME.equals(mEditorPreviewScenario);
			inputSource = mEditorPreviewInput;
		} else {
			grabbing = isGrabbing();
			inputSource = mLastInputSource;
		}
		// 「用实体鼠标/手柄操作时隐藏」：优先于场景判断（对齐 ZL2 checkLayerVisibility）
		if (CustomControls.ControlGroupData.shouldHideForInput(group, inputSource)) return false;
		return CustomControls.ControlGroupData.isVisibleInScenario(group.getVisibilityTypeSafe(), grabbing);
	}

	/** 当前用于判定控件显隐的「游戏内」状态（编辑器预览时返回模拟值） */
	private boolean currentGrabbingState() {
		if (mModifiable && mEditorPreviewScenario != null) {
			return CustomControls.ControlGroupData.VISIBILITY_IN_GAME.equals(mEditorPreviewScenario);
		}
		return isGrabbing();
	}

	/**
	 * 按当前场景重算所有控件组的显示状态。
	 * 组从隐藏变为显示时按需创建视图，避免启动时就把上千个隐藏控件全建出来。
	 */
	public void refreshGroupVisibility() {
		if (mLayout == null || mGroupData.isEmpty()) return;
		for (String groupId : mGroupData.keySet()) {
			boolean visible = isGroupVisible(groupId);
			if (visible) createGroupViewsIfNeeded(groupId);
			setGroupViewsVisible(groupId, visible);
		}
		applyFocusAlpha();
	}

	@Override
	public void onGrabState(boolean grabbing) {
		// 游戏内 / 菜单切换：场景组的显隐跟着变（对齐 ZL2 的 visibilityType 行为）
		refreshGroupVisibility();
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		org.lwjgl.glfw.CallbackBridge.addGrabListener(this);
	}

	@Override
	protected void onDetachedFromWindow() {
		super.onDetachedFromWindow();
		org.lwjgl.glfw.CallbackBridge.removeGrabListener(this);
	}

	/* ==================== 编辑器：控件组 / 场景 / 预览 ==================== */

	/**
	 * 记录最后一次输入来源（触摸 / 实体鼠标 / 手柄）。
	 * 「鼠标或手柄操作时隐藏」的控件组据此切换显隐，切换回触摸时自动恢复。
	 */
	public void noteInputSource(int inputSource) {
		if (mLastInputSource == inputSource) return;
		mLastInputSource = inputSource;
		refreshGroupVisibility();
	}

	public int getLastInputSource() {
		return mLastInputSource;
	}

	/** 编辑器预览：模拟输入来源（只在预览模式生效，用来验证「操作时隐藏」） */
	public void setEditorPreviewInput(int inputSource) {
		mEditorPreviewInput = inputSource;
		refreshGroupVisibility();
	}

	public int getEditorPreviewInput() {
		return mEditorPreviewInput;
	}

	/** 编辑器用：切换「实体鼠标操作时隐藏本组」 */
	public void setGroupHideWhenMouse(String groupId, boolean hide) {
		CustomControls.ControlGroupData group = mGroupData.get(groupId);
		if (group == null) return;
		group.hideWhenMouse = hide;
		setModified(true);
		refreshGroupVisibility();
	}

	/** 编辑器用：切换「手柄操作时隐藏本组」 */
	public void setGroupHideWhenGamepad(String groupId, boolean hide) {
		CustomControls.ControlGroupData group = mGroupData.get(groupId);
		if (group == null) return;
		group.hideWhenGamepad = hide;
		setModified(true);
		refreshGroupVisibility();
	}

	/**
	 * 编辑器用：把本组的控件并入下一个组，然后删掉本组（对齐 ZL2 的 mergeDownward）。
	 * 组顺序就是 mControlGroups 的顺序，「下层」= 列表中的下一项。
	 */
	public boolean mergeGroupDownward(String groupId) {
		if (mLayout == null || mLayout.mControlGroups == null) return false;
		List<CustomControls.ControlGroupData> groups = mLayout.mControlGroups;
		int index = -1;
		for (int i = 0; i < groups.size(); i++) {
			if (groups.get(i).id != null && groups.get(i).id.equals(groupId)) {
				index = i;
				break;
			}
		}
		if (index < 0 || index + 1 >= groups.size()) return false;
		CustomControls.ControlGroupData upper = groups.get(index);
		CustomControls.ControlGroupData lower = groups.get(index + 1);
		for (ControlData data : new ArrayList<>(upper.buttons)) {
			if (data != null) data.groupId = lower.id;
		}
		for (ControlJoystickData joystick : new ArrayList<>(upper.joysticks)) {
			if (joystick != null) joystick.groupId = lower.id;
		}
		groups.remove(index);
		mGroupData.remove(groupId);
		mGroupViews.remove(groupId);
		mCreatedGroups.remove(groupId);
		if (groupId.equals(mFocusedGroupId)) mFocusedGroupId = lower.id;
		mLayout.rebuildControlGroups();
		// 视图对象的归属变了，重新按 groupId 建索引，否则切换下层组时带不走这些控件
		rebuildGroupViewsIndex();
		setModified(true);
		refreshGroupVisibility();
		return true;
	}

	/** 按控件当前的 groupId 重建「组 → 视图」索引（合并/移组后必须重建） */
	private void rebuildGroupViewsIndex() {
		mGroupViews.clear();
		for (ControlInterface button : getButtonChildren()) {
			ControlData props = button.getProperties();
			if (props == null) continue;
			registerGroupView(props, button.getControlView());
		}
	}

	/** 编辑器用：当前布局的控件组（旧布局没有组时返回空列表） */
	public List<CustomControls.ControlGroupData> getControlGroups() {
		if (mLayout == null || mLayout.mControlGroups == null) return new ArrayList<>();
		return mLayout.mControlGroups;
	}

	/** 编辑器用：组的显隐只影响当前编辑会话，不落盘（对齐 ZL2 的 editorHide） */
	public void setEditorGroupVisible(String groupId, boolean visible) {
		if (groupId == null || groupId.isEmpty()) return;
		mGroupVisibility.put(groupId, visible);
		if (visible) createGroupViewsIfNeeded(groupId);
		setGroupViewsVisible(groupId, isGroupVisible(groupId));
		applyFocusAlpha();
	}

	/** 编辑器用：组当前是否显示（不含场景判断，眼睛图标看的是手动开关） */
	public boolean isEditorGroupVisible(String groupId) {
		Boolean visible = mGroupVisibility.get(groupId);
		return visible == null || visible;
	}

	/** 编辑器用：修改组的可见场景（写入布局数据） */
	public void setGroupVisibilityType(String groupId, String type) {
		CustomControls.ControlGroupData group = mGroupData.get(groupId);
		if (group == null) return;
		group.visibilityType = type;
		setModified(true);
		refreshGroupVisibility();
	}

	/** 编辑器用：新建控件组，返回组 id */
	public String createControlGroup(String name) {
		if (mLayout == null) return null;
		if (mLayout.mControlGroups == null) mLayout.mControlGroups = new ArrayList<>();
		CustomControls.ControlGroupData group = new CustomControls.ControlGroupData();
		group.id = "group_" + System.currentTimeMillis();
		group.name = name;
		group.visible = true;
		group.visibilityType = CustomControls.ControlGroupData.VISIBILITY_ALWAYS;
		// 与 ZL2 新建图层一致：默认在用鼠标/手柄时让位给键鼠操作
		group.hideWhenMouse = Boolean.TRUE;
		group.hideWhenGamepad = Boolean.TRUE;
		mLayout.mControlGroups.add(group);
		mGroupData.put(group.id, group);
		mGroupVisibility.put(group.id, true);
		setModified(true);
		return group.id;
	}

	/** 编辑器用：重命名控件组 */
	public void renameControlGroup(String groupId, String name) {
		CustomControls.ControlGroupData group = mGroupData.get(groupId);
		if (group == null) return;
		group.name = name;
		setModified(true);
	}

	/**
	 * 编辑器用：删除控件组。
	 * 组内控件不删除，改为常驻显示（groupId 置空），避免误删整块布局。
	 */
	public void deleteControlGroup(String groupId) {
		if (mLayout == null || mLayout.mControlGroups == null) return;
		CustomControls.ControlGroupData target = null;
		for (CustomControls.ControlGroupData group : mLayout.mControlGroups) {
			if (group.id != null && group.id.equals(groupId)) {
				target = group;
				break;
			}
		}
		if (target == null) return;
		for (ControlData data : new ArrayList<>(target.buttons)) {
			if (data != null) data.groupId = null;
		}
		for (ControlJoystickData joystick : new ArrayList<>(target.joysticks)) {
			if (joystick != null) joystick.groupId = null;
		}
		mLayout.mControlGroups.remove(target);
		mGroupData.remove(groupId);
		mGroupVisibility.remove(groupId);
		mGroupViews.remove(groupId);
		mCreatedGroups.remove(groupId);
		if (mFocusedGroupId != null && mFocusedGroupId.equals(groupId)) mFocusedGroupId = null;
		mLayout.rebuildControlGroups();
		setModified(true);
		refreshGroupVisibility();
	}

	/** 编辑器用：预览场景（"in_game" / "in_menu"），传 null 退出预览回到编辑态 */
	public void setEditorPreviewScenario(String scenario) {
		mEditorPreviewScenario = scenario;
		refreshGroupVisibility();
	}

	public String getEditorPreviewScenario() {
		return mEditorPreviewScenario;
	}

	/** 编辑器用：聚焦某个控件组，其余组半透明（控件预览）；传 null 取消聚焦 */
	public void setFocusedGroup(String groupId) {
		mFocusedGroupId = groupId;
		applyFocusAlpha();
	}

	public String getFocusedGroup() {
		return mFocusedGroupId;
	}

	/** 编辑器用：把正在编辑的控件归入某个组；groupId 为空表示移出组 */
	public boolean assignEditingControlToGroup(String groupId) {
		if (mControlDialog == null) return false;
		ControlInterface editing = mControlDialog.getCurrentlyEditedButton();
		if (editing == null || editing.getProperties() == null) return false;
		ControlData props = editing.getProperties();
		props.groupId = (groupId == null || groupId.isEmpty()) ? null : groupId;
		for (List<View> views : mGroupViews.values()) {
			views.remove(editing.getControlView());
		}
		registerGroupView(props, editing.getControlView());
		mLayout.rebuildControlGroups();
		setModified(true);
		applyFocusAlpha();
		return true;
	}

	/** 编辑器用：正在编辑的控件属于哪个组（没有选中控件时返回 null） */
	public String getEditingControlGroupId() {
		if (mControlDialog == null) return null;
		ControlInterface editing = mControlDialog.getCurrentlyEditedButton();
		if (editing == null || editing.getProperties() == null) return null;
		return editing.getProperties().groupId;
	}

	/** 编辑器用：当前是否有选中的控件（控件组面板的归组按钮据此置灰） */
	public boolean hasEditingControl() {
		return mControlDialog != null && mControlDialog.hasCurrentlyEditedButton();
	}

	/** 点击带 bindViewGroup 的按钮：切换目标控件组的显示状态 */
	public void toggleControlGroups(List<String> groupIds) {
		if (groupIds == null || groupIds.isEmpty()) return;
		for (String groupId : groupIds) {
			if (groupId == null || groupId.isEmpty()) continue;
			boolean nextVisible = !isGroupVisible(groupId);
			mGroupVisibility.put(groupId, nextVisible);
			if (nextVisible) createGroupViewsIfNeeded(groupId);
			// 手动打开后仍要过一遍场景：菜单内点开的「仅游戏内」组不该在菜单里冒出来
			setGroupViewsVisible(groupId, isGroupVisible(groupId));
		}
	}

	/** 控件组首次显示时按需创建视图（避免启动时就加载全部隐藏组的上千个控件） */
	private void createGroupViewsIfNeeded(String groupId) {		if (mCreatedGroups.contains(groupId)) return;
		CustomControls.ControlGroupData group = mGroupData.get(groupId);
		if (group == null) return;
		createGroupJoystickViews(group);
		createGroupButtonViews(group);
		mCreatedGroups.add(groupId);
		mButtons = null;
	}

	private void createGroupJoystickViews(CustomControls.ControlGroupData group) {
		for (ControlJoystickData joystick : group.joysticks) {
			addJoystickView(joystick);
		}
	}

	private void createGroupButtonViews(CustomControls.ControlGroupData group) {
		for (ControlData button : group.buttons) {
			addControlView(button);
		}
		mCreatedGroups.add(group.id);
		mButtons = null;
	}

	private void setGroupViewsVisible(String groupId, boolean visible) {
		List<View> views = mGroupViews.get(groupId);
		if (views == null) return;
		boolean grabbing = currentGrabbingState();
		boolean previewing = mModifiable && mEditorPreviewScenario != null;
		for (View view : views) {
			if (!visible) {
				if (view instanceof ControlInterface && view.isActivated()) {
					// 收起控件组时释放仍按住的按键，避免按键卡住
					((ControlInterface) view).sendKeyPresses(false);
				}
				view.setVisibility(View.GONE);
				continue;
			}
			// 普通编辑态：所有控件都摆出来（隐藏组也要能看见/能拖）
			if (mModifiable && !previewing) {
				view.setVisibility(View.VISIBLE);
				continue;
			}
			if (!(view instanceof ControlInterface)) {
				view.setVisibility(View.VISIBLE);
				continue;
			}
			// 游戏内或预览模式：控件自身的「游戏内/菜单内」开关仍然生效
			ControlData props = ((ControlInterface) view).getProperties();
			boolean shown = (props.displayInGame && grabbing) || (props.displayInMenu && !grabbing);
			view.setVisibility(shown ? View.VISIBLE : View.GONE);
		}
	}

	/**
	 * 聚焦组的半透明预览：非聚焦组淡出，聚焦组保持清晰。
	 * 只在编辑模式生效，退出编辑会把 alpha 还原成控件自身的 opacity。
	 */
	private void applyFocusAlpha() {
		if (!mModifiable) return;
		for (ControlInterface button : getButtonChildren()) {
			ControlData props = button.getProperties();
			boolean inFocus = mFocusedGroupId != null && props != null
					&& mFocusedGroupId.equals(props.groupId);
			button.getControlView().setAlpha(mFocusedGroupId == null || inFocus ? 1f : FOCUS_DIM_ALPHA);
		}
	}

	/** 登记按钮/摇杆所属的控件组，用于点击切换时统一显示或隐藏 */
	private void registerGroupView(ControlData data, View view) {
		if (data == null || data.groupId == null || data.groupId.isEmpty()) return;
		List<View> views = mGroupViews.get(data.groupId);
		if (views == null) {
			views = new ArrayList<>();
			mGroupViews.put(data.groupId, views);
		}
		views.add(view);
	}

	/**
	 * 按当前屏幕把仓库布局的千分比尺寸换算成 dp（在创建视图前调用）。
	 * 同时覆盖抽屉子按钮，避免抽屉里还是导入时的旧尺寸。
	 */
	private void applyPercentSizes(CustomControls layout) {
		if (layout == null) return;
		if (layout.mControlDataList != null) {
			for (ControlData data : layout.mControlDataList) {
				if (data != null) data.applyPercentSizes();
			}
		}
		if (layout.mJoystickDataList != null) {
			for (ControlJoystickData data : layout.mJoystickDataList) {
				if (data != null) data.applyPercentSizes();
			}
		}
		if (layout.mDrawerDataList != null) {
			for (ControlDrawerData drawer : layout.mDrawerDataList) {
				if (drawer == null || drawer.properties == null) continue;
				drawer.properties.applyPercentSizes();
				if (drawer.buttonProperties == null) continue;
				for (ControlData sub : drawer.buttonProperties) {
					if (sub != null) sub.applyPercentSizes();
				}
			}
		}
	}

	//CONTROL BUTTON
	public void addControlButton(ControlData controlButton) {
		mLayout.mControlDataList.add(controlButton);
		addControlView(controlButton);
	}

	private void addControlView(ControlData controlButton) {
		final ControlButton view = new ControlButton(this, controlButton);

		if (!mModifiable) {
			view.setAlpha(view.getProperties().opacity);
			view.setFocusable(false);
			view.setFocusableInTouchMode(false);
		}
		addView(view);
		registerGroupView(controlButton, view);

		setModified(true);
	}

	// CONTROL DRAWER
	public void addDrawer(ControlDrawerData drawerData){
		mLayout.mDrawerDataList.add(drawerData);
		addDrawerView();
	}

	private void addDrawerView(){
		addDrawerView(null);
	}

	private ControlDrawer addDrawerView(ControlDrawerData drawerData){

		final ControlDrawer view = new ControlDrawer(this,drawerData == null ? mLayout.mDrawerDataList.get(mLayout.mDrawerDataList.size()-1) : drawerData);

		if (!mModifiable) {
			view.setAlpha(view.getProperties().opacity);
			view.setFocusable(false);
			view.setFocusableInTouchMode(false);
		}
		addView(view);
		//CONTROL SUB BUTTON
		for (ControlData subButton : view.getDrawerData().buttonProperties) {
			addSubView(view, subButton);
		}

		setModified(true);
		return view;
	}

	//CONTROL SUB-BUTTON
	public void addSubButton(ControlDrawer drawer, ControlData controlButton){
		//Yep there isn't much here
		drawer.getDrawerData().buttonProperties.add(controlButton);
		addSubView(drawer, drawer.getDrawerData().buttonProperties.get(drawer.getDrawerData().buttonProperties.size()-1 ));
	}

	private void addSubView(ControlDrawer drawer, ControlData controlButton){
		final ControlSubButton view = new ControlSubButton(this, controlButton, drawer);

		if (!mModifiable) {
			view.setAlpha(view.getProperties().opacity);
			view.setFocusable(false);
			view.setFocusableInTouchMode(false);
		}else{
			view.setVisible(true);
		}

		addView(view);
		drawer.addButton(view);


		setModified(true);
	}

	// JOYSTICK BUTTON
	public void addJoystickButton(ControlJoystickData data){
		mLayout.mJoystickDataList.add(data);
		addJoystickView(data);
	}

	private void addJoystickView(ControlJoystickData data){
		ControlJoystick view = new ControlJoystick(this, data);

		if (!mModifiable) {
			view.setAlpha(view.getProperties().opacity);
			view.setFocusable(false);
			view.setFocusableInTouchMode(false);
		}
		addView(view);
		registerGroupView(data, view);
		// 与 addControlView 对齐：新增摇杆也是布局变更，否则编辑器/保存流程
		// 认为「未修改」，保存后新加的方向键不会写进 JSON。
		setModified(true);
	}


	private void removeAllButtons() {
		for(ControlInterface button : getButtonChildren()){
			removeView(button.getControlView());
		}

		System.gc();
		//i wanna be sure that all the removed Views will be removed after a reload
		//because if frames will slowly go down after many control changes it will be warm and bad
	}

	public void saveLayout(String path) throws Exception {
		mLayout.save(path);
		setModified(false);
	}

	public boolean isControlVisible(){
		return mControlVisible;
	}

	public void toggleControlVisible(){
		mControlVisible = !mControlVisible;
		setControlVisible(mControlVisible);
	}

	public float getLayoutScale(){
		return mLayout.scaledAt;
	}

	public CustomControls getLayout(){
		return mLayout;
	}

	public void setControlVisible(boolean isVisible) {
		if (mModifiable) return; // Not using on custom controls activity

		mControlVisible = isVisible;
		for(ControlInterface button : getButtonChildren()){
			button.setVisible(((button.getProperties().displayInGame && isGrabbing()) || (button.getProperties().displayInMenu && !isGrabbing()))
					&& isVisible
					&& isGroupVisible(button.getProperties().groupId));
		}
	}

	public void setModifiable(boolean isModifiable) {
		if(!isModifiable && mModifiable){
			removeEditWindow();
		}
		mModifiable = isModifiable;
		if(isModifiable){
			// 打开编辑器时清掉上次遗留的预览/聚焦状态
			mEditorPreviewScenario = null;
			mFocusedGroupId = null;
			// 编辑模式：把尚未创建的控件组也全部展开，便于查看和调整
			if (!mGroupData.isEmpty()) {
				for (String groupId : mGroupData.keySet()) {
					createGroupViewsIfNeeded(groupId);
				}
			}
			// In edit mode, all controls have to be shown
			for(ControlInterface button : getButtonChildren()){
				button.setVisible(true);
				button.getControlView().setAlpha(1f);
			}
		} else {
			mEditorPreviewScenario = null;
			mFocusedGroupId = null;
			// 退出编辑器：alpha 交还给控件自身的透明度，再按当前场景恢复显隐
			for (ControlInterface button : getButtonChildren()) {
				ControlData props = button.getProperties();
				button.getControlView().setAlpha(props == null ? 1f : props.opacity);
			}
			refreshGroupVisibility();
		}
	}

	public boolean getModifiable(){
		return mModifiable;
	}

	/** 显示/隐藏控件边缘（只影响描边绘制，不改变编辑模式） */
	public void setShowViewBoundaries(boolean show) {
		mShowViewBoundaries = show;
		for (ControlInterface button : getButtonChildren()) {
			button.getControlView().invalidate();
		}
	}

	public boolean getShowViewBoundaries() {
		return mShowViewBoundaries;
	}

	public void setModified(boolean isModified) {
		mIsModified = isModified;
	}

	public boolean isModified() {
		return mIsModified;
	}

	public List<ControlInterface> getButtonChildren(){
		if(mModifiable || mButtons == null){
			mButtons = new ArrayList<>();
			for(int i=0; i<getChildCount(); ++i){
				View v = getChildAt(i);
				if(v instanceof ControlInterface)
					mButtons.add(((ControlInterface) v));
			}
		}

		return mButtons;
	}

	public void refreshControlButtonPositions(){
		for(ControlInterface button : getButtonChildren()){
			button.setDynamicX(button.getProperties().dynamicX);
			button.setDynamicY(button.getProperties().dynamicY);
		}
	}

    @Override
    public void onViewRemoved(View child) {
        super.onViewRemoved(child);
        if(child instanceof ControlInterface && mControlDialog != null){
            if (child == mControlDialog.getCurrentlyEditedButton()) {
                clearEditingState();
            }
        }
    }

    /**
	 * Load the layout if needed, and pass down the burden of filling values
	 * to the button at hand.
	 */
	public void editControlButton(ControlInterface button){
		if(mControlDialog == null){
			// When the panel is null, it needs to inflate first.
			// So inflate it, then process it on the next frame
			mControlDialog = new EditControlSideDialog(getContext(), this);
			post(() -> editControlButton(button));
			return;
		}

		mControlDialog.internalChanges = true;
		mControlDialog.setCurrentlyEditedButton(button);

		mControlDialog.appear(button.getControlView().getX() + button.getControlView().getWidth()/2f < currentDisplayMetrics.widthPixels/2f);
		button.loadEditValues(mControlDialog);

		mControlDialog.internalChanges = false;

		mControlDialog.disappearColor();

		if(mHandleView == null){
			mHandleView = new ControlHandleView(getContext());
			addView(mHandleView);
		}
		mHandleView.setControlButton(button);

		//mHandleView.show();
	}

	/** Swap the panel if the button position requires it */
	public void adaptPanelPosition(){
		if(mControlDialog != null) mControlDialog.adaptPanelPosition();
	}


	final HashMap<View, ControlInterface> mapTable = new HashMap<>();

	//While this is called onTouch, this should only be called from a ControlButton.
	public void onTouch(View v, MotionEvent ev) {
		ControlInterface lastControlButton = mapTable.get(v);

		// Map location to screen coordinates
		ev.offsetLocation(v.getX(), v.getY());


		//Check if the action is cancelling, reset the lastControl button associated to the view
		if (ev.getActionMasked() == MotionEvent.ACTION_UP
				|| ev.getActionMasked() == MotionEvent.ACTION_CANCEL
				|| ev.getActionMasked() == MotionEvent.ACTION_POINTER_UP) {
			if (lastControlButton != null) lastControlButton.sendKeyPresses(false);
			mapTable.put(v, null);
			return;
		}

		if (ev.getActionMasked() != MotionEvent.ACTION_MOVE) return;


		//Optimization pass to avoid looking at all children again
		if (lastControlButton != null) {
			System.out.println("last control button check" + ev.getX() + "-" + ev.getY() + "-" + lastControlButton.getControlView().getX() + "-" + lastControlButton.getControlView().getY());
			if (ev.getX() > lastControlButton.getControlView().getX()
					&& ev.getX() < lastControlButton.getControlView().getX() + lastControlButton.getControlView().getWidth()
					&& ev.getY() > lastControlButton.getControlView().getY()
					&& ev.getY() < lastControlButton.getControlView().getY() + lastControlButton.getControlView().getHeight()) {
				return;
			}
		}

		//Release last keys
		if (lastControlButton != null) lastControlButton.sendKeyPresses(false);
		mapTable.remove(v);

		// Update the state of all swipeable buttons
		for (ControlInterface button : getButtonChildren()) {
			if (!button.getProperties().isSwipeable) continue;

			if (ev.getX() > button.getControlView().getX()
					&& ev.getX() < button.getControlView().getX() + button.getControlView().getWidth()
					&& ev.getY() > button.getControlView().getY()
					&& ev.getY() < button.getControlView().getY() + button.getControlView().getHeight()) {

				//Press the new key
				if (!button.equals(lastControlButton)) {
					button.sendKeyPresses(true);
					mapTable.put(v, button);
					return;
				}

			}
		}
	}

	/**
	 * 合成事件流对应的真实指针 id（-1 = 原生事件流）。
	 *
	 * GameActivity 在「首根手指落在空白区」的手势里会逐指针合成单指事件，
	 * MotionEvent.obtain 造出来的事件指针 id 恒为 0：摇杆按 0 记录自己的手指，
	 * 另一根手指点别的按键时合成流的抬起又带着 id 0 打进来，摇杆就被误判成
	 * 「我的手指抬了」而断开。真实 id 从这里透传，两处都用它，身份才不丢。
	 */
	private int mSyntheticPointerId = -1;

	public void setSyntheticPointerId(int pointerId) { mSyntheticPointerId = pointerId; }

	public int getSyntheticPointerId() { return mSyntheticPointerId; }

	/**
	 * 参考 ZL2 的 PointerEventBus / ObservableJoystickData.activePointer：
	 * 指针抬起必须通知摇杆释放方向键，且不能依赖「抬起坐标仍命中摇杆」。
	 * 游戏内触摸是手动分发的（GameActivity 会合成单指事件），UP 时手指常已滑出
	 * 摇杆矩形，JoystickView 收不到 UP，onMove 不再回调，最后按下的方向（常见为右）
	 * 就一直保持按下。这里在父容器层兜底派发释放。
	 */
	@Override
	public boolean dispatchTouchEvent(MotionEvent ev) {
		boolean handled = super.dispatchTouchEvent(ev);
		int synthetic = mSyntheticPointerId;
		switch (ev.getActionMasked()) {
			case MotionEvent.ACTION_UP:
				releaseJoystickKeys(synthetic >= 0 ? synthetic : ev.getPointerId(0));
				break;
			case MotionEvent.ACTION_POINTER_UP:
				releaseJoystickKeys(synthetic >= 0 ? synthetic : ev.getPointerId(ev.getActionIndex()));
				break;
			case MotionEvent.ACTION_CANCEL:
				releaseJoystickKeys(-1);
				break;
			default:
				break;
		}
		return handled;
	}

	/** pointerId < 0 表示无条件释放（手势取消 / 菜单唤起 / 布局重载）。 */
	public void releaseJoystickKeys(int pointerId) {
		for (ControlInterface control : getButtonChildren()) {
			View view = control.getControlView();
			if (view instanceof ControlJoystick) {
				((ControlJoystick) view).releaseKeys(pointerId);
			}
		}
	}

	@SuppressLint("ClickableViewAccessibility")
	@Override
	public boolean onTouchEvent(MotionEvent event) {
		if (mModifiable && event.getActionMasked() != MotionEvent.ACTION_UP || mControlDialog == null)
			return true;

		InputMethodManager imm = (InputMethodManager) getContext().getSystemService(INPUT_METHOD_SERVICE);

		// When the input window cannot be hidden, it returns false
		if(!imm.hideSoftInputFromWindow(getWindowToken(), 0)){
			if(mControlDialog.disappearLayer()){
				mActionRow.setFollowedButton(null);
				mHandleView.hide();
			}
		}
		return true;
	}

	private void clearEditingState() {
		if (mControlDialog != null) {
			mControlDialog.clearCurrentlyEditedButton();
			mControlDialog.disappearColor();
			mControlDialog.disappear(false);
		}
		if (mActionRow != null) mActionRow.setFollowedButton(null);
		if (mHandleView != null) mHandleView.hide();
	}

	public void removeEditWindow() {
		InputMethodManager imm = (InputMethodManager) getContext().getSystemService(INPUT_METHOD_SERVICE);

		// When the input window cannot be hidden, it returns false
		imm.hideSoftInputFromWindow(getWindowToken(), 0);
		clearEditingState();
	}

	public void save(String path){
		try {
			mLayout.save(path);
		} catch (IOException e) {Log.e("ControlLayout", "Failed to save the layout at:" + path);}
	}


	public boolean hasMenuButton() {
		for(ControlInterface controlInterface : getButtonChildren()){
			for (int keycode : controlInterface.getProperties().keycodes) {
				if (keycode == ControlData.SPECIALBTN_MENU) return true;
			}
		}
		return false;
	}

	public void setMenuListener(ControlButtonMenuListener menuListener) {
		this.mMenuListener = menuListener;
	}

	public void notifyAppMenu() {
		if(mMenuListener != null) mMenuListener.onClickedMenu();
	}

	public void setPointerFollowMoveListener(PointerFollowMoveListener listener) {
		mPointerFollowMoveListener = listener;
	}

	/** pointerFollow 按钮在 GUI 态拖动：按帧增量移动光标（由 GameInputHandler 按屏幕坐标口径落点） */
	public void dispatchPointerFollowMove(float dx, float dy) {
		if (mPointerFollowMoveListener != null) mPointerFollowMoveListener.onPointerFollowMove(dx, dy);
	}

	/** Cached getter for perf purposes */
	public MinecraftGLSurface getGameSurface(){
		if(mGameSurface == null){
			mGameSurface = findViewById(R.id.main_game_render_view);
		}
		return mGameSurface;
	}

	public void askToExit(EditorExitable editorExitable) {
		if(mIsModified) {
			openSaveDialog(editorExitable);
		}else{
			openExitDialog(editorExitable);
		}
	}

	public void updateLoadedFileName(String path) {
		String name = new File(path).getName();
		if (name.endsWith(".json")) name = name.substring(0, name.length() - 5);
		mLayoutFileName = name;
	}

	public String saveToDirectory(String name) throws Exception{
		String jsonPath = Tools.CTRLMAP_PATH + "/" + name + ".json";
		saveLayout(jsonPath);
		return jsonPath;
	}

	class OnClickExitListener implements View.OnClickListener {
		private final AlertDialog mDialog;
		private final EditText mEditText;
		private final EditorExitable mListener;

		public OnClickExitListener(AlertDialog mDialog, EditText mEditText, EditorExitable mListener) {
			this.mDialog = mDialog;
			this.mEditText = mEditText;
			this.mListener = mListener;
		}

		@Override
		public void onClick(View v) {
			Context context = v.getContext();
			if (mEditText.getText().toString().isEmpty()) {
				mEditText.setError(context.getString(R.string.global_error_field_empty));
				return;
			}
			try {
				String jsonPath = saveToDirectory(mEditText.getText().toString());
				Toast.makeText(context, context.getString(R.string.global_save) + ": " + jsonPath, Toast.LENGTH_SHORT).show();
				mDialog.dismiss();
				if(mListener != null) mListener.exitEditor();
			} catch (Throwable th) {
				Tools.showError(context, th, mListener != null);
			}
		}
	}

	public void openSaveDialog(EditorExitable editorExitable) {
		final Context context = getContext();
		final EditText edit = new EditText(context);
		edit.setSingleLine();
		edit.setText(mLayoutFileName);

		AlertDialog.Builder builder = new AlertDialog.Builder(context);
		builder.setTitle(R.string.global_save);
		builder.setView(edit);
		builder.setPositiveButton(R.string.global_confirm, null);
		builder.setNegativeButton(R.string.global_cancel, null);
		if(editorExitable != null) builder.setNeutralButton(R.string.global_save_and_exit, null);
		final AlertDialog dialog = builder.create();
		dialog.setOnShowListener(dialogInterface -> {
			dialog.getButton(AlertDialog.BUTTON_POSITIVE)
					.setOnClickListener(new OnClickExitListener(dialog, edit, null));
			if(editorExitable != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
					.setOnClickListener(new OnClickExitListener(dialog, edit, editorExitable));
		});
		dialog.show();
	}

	public void openLoadDialog() {
		AlertDialog.Builder builder = new AlertDialog.Builder(getContext());
		builder.setTitle(R.string.global_load);
		builder.setPositiveButton(R.string.global_cancel, null);

		final AlertDialog dialog = builder.create();
		FileListView flv = new FileListView(dialog, "json");
		if(Build.VERSION.SDK_INT < 29)flv.listFileAt(new File(Tools.CTRLMAP_PATH));
		else flv.lockPathAt(new File(Tools.CTRLMAP_PATH));
		flv.setFileSelectedListener(new FileSelectedListener(){

			@Override
			public void onFileSelected(File file, String path) {
				try {
					loadLayout(path);
				}catch (IOException e) {
					Tools.showError(getContext(), e);
				}
				dialog.dismiss();
			}
		});
		dialog.setView(flv);
		dialog.show();
	}

	public void openSetDefaultDialog() {
		AlertDialog.Builder builder = new AlertDialog.Builder(getContext());
		builder.setTitle(R.string.customctrl_selectdefault);
		builder.setPositiveButton(R.string.global_cancel, null);

		final AlertDialog dialog = builder.create();
		FileListView flv = new FileListView(dialog, "json");
		flv.lockPathAt(new File(Tools.CTRLMAP_PATH));
		flv.setFileSelectedListener(new FileSelectedListener(){

			@Override
			public void onFileSelected(File file, String path) {
				try {
					LauncherPreferences.DEFAULT_PREF.edit().putString("defaultCtrl", path).apply();
					LauncherPreferences.PREF_DEFAULTCTRL_PATH = path;loadLayout(path);
				}catch (IOException|JsonSyntaxException e) {
					Tools.showError(getContext(), e);
				}
				dialog.dismiss();
			}
		});
		dialog.setView(flv);
		dialog.show();
	}

	public void openExitDialog(EditorExitable exitListener) {
		AlertDialog.Builder builder = new AlertDialog.Builder(getContext());
		builder.setTitle(R.string.customctrl_editor_exit_title);
		builder.setMessage(R.string.customctrl_editor_exit_msg);
		builder.setPositiveButton(R.string.global_yes, (d,w)->exitListener.exitEditor());
		builder.setNegativeButton(R.string.global_no, (d,w)->{});
		builder.show();
	}

	public boolean areControlVisible(){
		return mControlVisible;
	}
}
