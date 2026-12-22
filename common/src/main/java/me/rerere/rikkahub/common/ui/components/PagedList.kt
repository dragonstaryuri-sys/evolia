package me.rerere.rikkahub.common.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Immutable
import me.rerere.rikkahub.common.R

/**
 * 分页展示状态：全量列表只渲染前 [limit] 条，超出部分由"加载更多"入口按 [loadStep] 追加。
 *
 * 适用场景：列表渲染在非懒加载容器中（如 ExpandableCard / Column 的展开内容、
 * LazyColumn 单个 item 内部的分组列表），item 内所有子项会一次性组合，
 * 数据量增长后切换或滚动会出现可感知的卡顿，需要限制单次组合的数量。
 * 原生可懒加载的 LazyColumn 直排列表不需要它。
 *
 * 状态由调用方持有：以"内容维度"（筛选、Tab、身份等）为 key 的 remember 中创建，
 * 维度变化时重建即自动重置分页（与记忆管理页 displayLimit 的重置时机一致）。
 *
 * @param initialLimit 首屏展示条数
 * @param loadStep 每次"加载更多"追加的条数
 */
@Stable
class PagedListState(
    val initialLimit: Int,
    val loadStep: Int = initialLimit
) {
    var limit: Int by mutableIntStateOf(initialLimit)
        private set

    /** 点击"加载更多"：按 [loadStep] 扩大展示上限 */
    fun loadMore() {
        limit += loadStep
    }
}

/**
 * [pagedSlice] 的切片结果：当前可见部分 + 全量统计。
 *
 * @param visible 当前应渲染的列表（全量的前 N 条）
 * @param totalCount 全量条数
 */
@Immutable
data class PagedSlice<out T>(
    val visible: List<T>,
    val totalCount: Int
) {
    /** 尚未展示的条数 */
    val remaining: Int get() = totalCount - visible.size

    /** 是否还有未展示的内容（决定"加载更多"入口的显隐） */
    val hasMore: Boolean get() = remaining > 0
}

/**
 * 按分页状态截取列表。[state] 为 null 时不分页，原样返回。
 * limit 覆盖全量时直接返回原列表，避免多余拷贝。
 */
fun <T> List<T>.pagedSlice(state: PagedListState?): PagedSlice<T> {
    if (state == null || state.limit >= size) {
        return PagedSlice(visible = this, totalCount = size)
    }
    return PagedSlice(visible = take(state.limit), totalCount = size)
}

/**
 * 通用"加载更多"入口：展示剩余条数，点击触发追加加载。
 *
 * 与记忆管理页"查看更多"按钮同源的交互形态，抽为通用组件供各列表复用；
 * 默认配色取自主题（surfaceContainerHigh + primary），深浅色模式自动适配。
 *
 * @param remaining 剩余未展示条数
 * @param onClick 点击回调，通常调用 [PagedListState.loadMore]
 */
@Composable
fun LoadMoreItem(
    remaining: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = MaterialTheme.colorScheme.primary
) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = containerColor,
        contentColor = contentColor
    ) {
        Box(
            modifier = Modifier.padding(vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = stringResource(R.string.common_load_more, remaining),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
