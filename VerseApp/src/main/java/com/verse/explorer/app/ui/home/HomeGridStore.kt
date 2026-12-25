package com.verse.explorer.app.ui.home

import android.content.Context
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.verse.explorer.cardgrid.state.GridCard
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** 单张主页卡片的持久化数据 */
data class HomeCardSnapshot(
    @SerializedName("id") val id: String = "",
    @SerializedName("type") val type: String = "",
    @SerializedName("x") val x: Int = 0,
    @SerializedName("y") val y: Int = 0,
    @SerializedName("width") val width: Int = 0,
    @SerializedName("height") val height: Int = 0
)

/** 主页网格布局的持久化快照，[columns] 为保存时的网格列数 */
data class HomeGridSnapshot(
    @SerializedName("columns") val columns: Int = 0,
    @SerializedName("cards") val cards: List<HomeCardSnapshot> = emptyList()
)

/**
 * 主页网格布局的持久化：
 * 使用主页网格专用的偏好文件存储序列化 JSON，与启动器设置存储分离，
 * 仅用户卡片参与持久化。
 */
object HomeGridStore {
    private const val PREFS = "home_grid"
    // v6：改键名丢弃既有快照。旧快照里的固定功能卡片按「贴顶」行位置持久化，
    // 改为按可视高度垂直居中播种后需重新播种才能生效。
    private const val KEY_LAYOUT = "homeCardLayout_v6"
    /** 主页头像卡片是否展示 3D 玩家模型（双击头像切换，重启后保持） */
    private const val KEY_ACCOUNT_MODEL_SHOWN = "accountModelShown"

    private val gson = Gson()

    /** 「重置主页布局」信号：设置页触发，主页收到后清空卡片并按默认布局重新播种 */
    private val _resetEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val resetEvents: SharedFlow<Unit> = _resetEvents

    /** 读取布局快照，无有效数据时返回 null */
    fun load(context: Context): HomeGridSnapshot? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val json = prefs.getString(KEY_LAYOUT, null) ?: return null
        if (json.isBlank()) return null
        val snapshot = runCatching {
            gson.fromJson(json, HomeGridSnapshot::class.java)
        }.getOrNull()?.takeIf { it.cards.isNotEmpty() } ?: return null
        // 历史版本曾把玩家模型作为独立卡片写入布局，会额外占用纵向空间；
        // 检测到该遗留记录时丢弃旧快照，按默认布局重新播种（模型改由头像卡片双击切换）
        val legacyModel = snapshot.cards.any {
            it.id == LEGACY_MODEL_ID || it.type == LEGACY_MODEL_TYPE
        }
        if (legacyModel) {
            clear(context)
            return null
        }
        return snapshot
    }

    /** 历史独立模型卡片的固定 id 与类型 id */
    private const val LEGACY_MODEL_ID = "system_player_model"
    private const val LEGACY_MODEL_TYPE = "player_model_card"

    /** 清空布局快照 */
    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_LAYOUT).apply()
    }

    /** 主页头像卡片是否展示 3D 模型（持久化，重启软件后保持） */
    fun isAccountModelShown(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ACCOUNT_MODEL_SHOWN, false)

    /** 保存主页头像卡片 2D/3D 形态 */
    fun setAccountModelShown(context: Context, shown: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ACCOUNT_MODEL_SHOWN, shown).apply()
    }

    /** 重置主页布局：清空快照并通知主页重新播种 */
    fun requestReset(context: Context) {
        clear(context)
        _resetEvents.tryEmit(Unit)
    }

    /** 保存布局快照 */
    fun save(context: Context, cards: List<GridCard>, columns: Int) {
        val snapshot = HomeGridSnapshot(
            columns = columns,
            cards = cards.map { card ->
                HomeCardSnapshot(
                    id = card.id,
                    type = card.type.typeId,
                    x = card.layout.x,
                    y = card.layout.y,
                    width = card.layout.width,
                    height = card.layout.height
                )
            }
        )
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_LAYOUT, gson.toJson(snapshot)).apply()
    }

}
