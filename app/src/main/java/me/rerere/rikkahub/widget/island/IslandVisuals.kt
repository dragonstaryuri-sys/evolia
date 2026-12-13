package me.rerere.rikkahub.widget.island

import me.rerere.rikkahub.R

/**
 * 浮岛时段：清晨 / 午后 / 傍晚。三套正式素材保持同一造型，只改变光照与环境氛围。
 */
enum class IslandTimeStyle {
    MORNING,
    AFTERNOON,
    EVENING;

    companion object {
        fun fromHour(hour: Int): IslandTimeStyle = when (hour) {
            in 5..11 -> MORNING
            in 12..17 -> AFTERNOON
            else -> EVENING
        }
    }
}

/**
 * 浮岛基础视觉资源映射：业务代码只依赖这里，不直接引用具体图片文件名。
 *
 * 第一阶段只有占位资源；清晨 / 午后 / 傍晚三个槽位先留空（null = 回退到占位背景），
 * 不为尚未制作的图片创建无效资源。正式素材完成后，只需把槽位填上对应的 drawable，
 * 不用改任何业务逻辑；需要裁剪或遮罩的效果也只在视觉渲染层处理。
 */
data class IslandVisualAssets(
    val placeholderBackground: Int,
    /** 浮岛主体占位（岛体轮廓） */
    val islandBody: Int,
    /** 浮岛底部阴影占位 */
    val islandShadow: Int,
    /** 清晨背景，未接入时为 null */
    val morningBackground: Int? = null,
    /** 午后背景，未接入时为 null */
    val afternoonBackground: Int? = null,
    /** 傍晚背景，未接入时为 null */
    val eveningBackground: Int? = null
) {
    fun backgroundFor(style: IslandTimeStyle): Int = when (style) {
        IslandTimeStyle.MORNING -> morningBackground ?: placeholderBackground
        IslandTimeStyle.AFTERNOON -> afternoonBackground ?: placeholderBackground
        IslandTimeStyle.EVENING -> eveningBackground ?: placeholderBackground
    }
}

object IslandVisuals {
    val assets: IslandVisualAssets = IslandVisualAssets(
        placeholderBackground = R.drawable.widget_island_bg_placeholder,
        // 正式岛体（2026-12 接入）：透明 3D 浮岛，drawable-nodpi 按显示尺寸缩放量；
        // 原矢量占位 widget_island_body_placeholder 保留在工程内，便于回退与对照
        islandBody = R.drawable.widget_island_body,
        // 正式岛体自带云朵底座与底部厚度，不再叠加独立阴影占位
        islandShadow = 0
    )

    fun backgroundFor(style: IslandTimeStyle): Int = assets.backgroundFor(style)
}
