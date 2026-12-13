package me.rerere.rikkahub.widget.island

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import me.rerere.rikkahub.common.utils.LogUtil

/**
 * 浮岛小组件 Receiver 公共基类。
 *
 * 除系统常规刷新外，还响应日期 / 系统时间 / 时区变更：相伴天数与倒计时都以「今天」为基准，
 * 跨过零点后要立即重算，不能只依赖 updatePeriodMillis 的周期刷新。
 * onUpdate / onDeleted 全部沿用 Glance 默认实现（删除实例时自动清理该实例状态）。
 */
abstract class IslandWidgetReceiver : GlanceAppWidgetReceiver() {
    final override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_DATE_CHANGED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED ->
                refreshAllInstances(context)
            else -> super.onReceive(context, intent)
        }
    }

    private fun refreshAllInstances(context: Context) {
        runCatching {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, javaClass))
            if (ids.isNotEmpty()) {
                onUpdate(context, manager, ids)
            }
        }.onFailure {
            LogUtil.w(TAG, "date change refresh failed: ${it.message}")
        }
    }

    private companion object {
        const val TAG = "IslandWidgetReceiver"
    }
}

class AnniversarySmallWidgetReceiver : IslandWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = AnniversarySmallWidget()
}

class AnniversaryMediumWidgetReceiver : IslandWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = AnniversaryMediumWidget()
}

class QuoteMediumWidgetReceiver : IslandWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = QuoteMediumWidget()
}
