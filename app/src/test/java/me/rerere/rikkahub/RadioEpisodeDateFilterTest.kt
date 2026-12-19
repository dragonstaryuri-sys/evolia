package me.rerere.rikkahub

import me.rerere.rikkahub.core.data.db.entity.RadioEpisodeEntity
import me.rerere.rikkahub.core.data.db.entity.RadioEpisodeStatus
import me.rerere.rikkahub.core.data.db.entity.RadioEpisodeVisibility
import me.rerere.rikkahub.data.radio.EpisodeQuery
import me.rerere.rikkahub.data.radio.EpisodeSort
import me.rerere.rikkahub.data.radio.RadioEpisodeRules
import me.rerere.rikkahub.data.radio.applyEpisodeQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * query_episodes 创建日期筛选（start_date / end_date）：
 * - 解析纯函数 RadioEpisodeRules.resolveCreatedAtRange（严格 YYYY-MM-DD、设备时区、闭区间语义）；
 * - Repository 过滤管线 applyEpisodeQuery（创建时间筛选在排序与分页之前）。
 * 可见性/权限规则不在此改动，由 RadioEpisodeVisibilityTest 固化；
 * 日期筛选在 Repository 层执行，RadioService 的 PRIVATE 过滤在其后（顺序不变）。
 */
class RadioEpisodeDateFilterTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    /** 指定时区下某时刻的毫秒时间戳（独立用 java.time 计算，作为基准值）。 */
    private fun msAt(zone: ZoneId, date: String, hour: Int, minute: Int = 0, second: Int = 0, milli: Int = 0): Long =
        LocalDate.parse(date).atTime(hour, minute, second, milli * 1_000_000)
            .atZone(zone).toInstant().toEpochMilli()

    private fun dayStart(date: String, zone: ZoneId = this.zone): Long = msAt(zone, date, 0)

    private fun episode(
        id: String,
        createdAt: Long,
        title: String = "节目$id",
        channelId: String = "ch1",
        creatorAgentId: String = "agent-a",
        status: String = RadioEpisodeStatus.PUBLISHED,
        visibility: String = RadioEpisodeVisibility.PUBLIC,
        publishedAt: Long? = null
    ) = RadioEpisodeEntity(
        id = id,
        channelId = channelId,
        title = title,
        creatorAgentId = creatorAgentId,
        status = status,
        visibility = visibility,
        createdAt = createdAt,
        updatedAt = createdAt,
        publishedAt = publishedAt
    )

    // ==================== 7.1 日期参数解析 ====================

    @Test
    fun `both dates absent means no date filter`() {
        val range = RadioEpisodeRules.resolveCreatedAtRange(null, null, zone).getOrThrow()
        assertNull(range.startTimeMs)
        assertNull(range.endTimeExclusiveMs)
    }

    @Test
    fun `blank dates treated as absent`() {
        val range = RadioEpisodeRules.resolveCreatedAtRange(" ", "", zone).getOrThrow()
        assertNull(range.startTimeMs)
        assertNull(range.endTimeExclusiveMs)
    }

    @Test
    fun `only start date sets lower bound only`() {
        val range = RadioEpisodeRules.resolveCreatedAtRange("2026-12-01", null, zone).getOrThrow()
        assertEquals(dayStart("2026-12-01"), range.startTimeMs)
        assertNull(range.endTimeExclusiveMs)
    }

    @Test
    fun `only end date sets exclusive upper bound to next day start`() {
        val range = RadioEpisodeRules.resolveCreatedAtRange(null, "2026-12-10", zone).getOrThrow()
        assertNull(range.startTimeMs)
        // 上界 = 结束日期次日 00:00（不含），完整覆盖 12-10 全天
        assertEquals(dayStart("2026-12-11"), range.endTimeExclusiveMs)
    }

    @Test
    fun `full range covers both days inclusively`() {
        val range = RadioEpisodeRules.resolveCreatedAtRange("2026-12-01", "2026-12-10", zone).getOrThrow()
        assertEquals(dayStart("2026-12-01"), range.startTimeMs)
        assertEquals(dayStart("2026-12-11"), range.endTimeExclusiveMs)
    }

    @Test
    fun `same start and end yields single full day span`() {
        val range = RadioEpisodeRules.resolveCreatedAtRange("2026-12-10", "2026-12-10", zone).getOrThrow()
        assertEquals(dayStart("2026-12-10"), range.startTimeMs)
        assertEquals(dayStart("2026-12-11"), range.endTimeExclusiveMs)
        assertEquals(24L * 60 * 60 * 1000, range.endTimeExclusiveMs!! - range.startTimeMs!!)
    }

    @Test
    fun `surrounding whitespace is trimmed`() {
        val range = RadioEpisodeRules.resolveCreatedAtRange(" 2026-12-01 ", " 2026-12-02 ", zone).getOrThrow()
        assertEquals(dayStart("2026-12-01"), range.startTimeMs)
        assertEquals(dayStart("2026-12-03"), range.endTimeExclusiveMs)
    }

    @Test
    fun `wrong separator format is rejected`() {
        val e = RadioEpisodeRules.resolveCreatedAtRange("2026/12/01", null, zone)
            .exceptionOrNull() as? IllegalArgumentException
        assertEquals("start_date 格式错误，请使用 YYYY-MM-DD", e?.message)
    }

    @Test
    fun `incomplete format is rejected`() {
        val e = RadioEpisodeRules.resolveCreatedAtRange(null, "2026-12", zone)
            .exceptionOrNull() as? IllegalArgumentException
        assertEquals("end_date 格式错误，请使用 YYYY-MM-DD", e?.message)
    }

    @Test
    fun `single digit month or day is rejected`() {
        assertTrue(RadioEpisodeRules.resolveCreatedAtRange("2026-12-1", null, zone).isFailure)
        assertTrue(RadioEpisodeRules.resolveCreatedAtRange("2026-2-01", null, zone).isFailure)
    }

    @Test
    fun `calendar invalid date is rejected without auto correction`() {
        val e = RadioEpisodeRules.resolveCreatedAtRange("2026-02-30", null, zone)
            .exceptionOrNull() as? IllegalArgumentException
        assertEquals("start_date 不是有效日期（如 2026-02-30 不存在）", e?.message)
    }

    @Test
    fun `datetime like string is rejected`() {
        assertTrue(RadioEpisodeRules.resolveCreatedAtRange("2026-12-01T10:00", null, zone).isFailure)
    }

    @Test
    fun `start after end is rejected`() {
        val e = RadioEpisodeRules.resolveCreatedAtRange("2026-12-11", "2026-12-10", zone)
            .exceptionOrNull() as? IllegalArgumentException
        assertEquals("start_date 不能晚于 end_date", e?.message)
    }

    @Test
    fun `start equals end is accepted`() {
        assertTrue(RadioEpisodeRules.resolveCreatedAtRange("2026-12-10", "2026-12-10", zone).isSuccess)
    }

    // ==================== 7.2 时区与时间边界 ====================

    @Test
    fun `conversion uses provided device timezone`() {
        // Asia/Shanghai 当天 00:00 = UTC 前一日 16:00
        val cn = RadioEpisodeRules.resolveCreatedAtRange("2026-12-01", null, zone).getOrThrow()
        assertEquals(Instant.parse("2026-11-30T16:00:00Z").toEpochMilli(), cn.startTimeMs)
        // UTC 时区下同一天的起点不同，证明 zoneId 实际参与转换
        val utc = RadioEpisodeRules.resolveCreatedAtRange("2026-12-01", null, ZoneOffset.UTC).getOrThrow()
        assertEquals(Instant.parse("2026-12-01T00:00:00Z").toEpochMilli(), utc.startTimeMs)
        assertNotEquals(cn.startTimeMs, utc.startTimeMs)
    }

    @Test
    fun `episode created at start day midnight is included`() {
        val range = RadioEpisodeRules.resolveCreatedAtRange("2026-12-01", "2026-12-10", zone).getOrThrow()
        val list = listOf(
            episode("edge-start", createdAt = dayStart("2026-12-01")),
            episode("before", createdAt = dayStart("2026-12-01") - 1)
        )
        val result = applyEpisodeQuery(list, EpisodeQuery(startTimeMs = range.startTimeMs, endTimeExclusiveMs = range.endTimeExclusiveMs))
        assertEquals(listOf("edge-start"), result.map { it.id })
    }

    @Test
    fun `episode created at last millisecond of end day is included`() {
        val range = RadioEpisodeRules.resolveCreatedAtRange("2026-12-01", "2026-12-10", zone).getOrThrow()
        val list = listOf(
            episode("edge-end", createdAt = dayStart("2026-12-11") - 1),
            episode("after", createdAt = dayStart("2026-12-11"))
        )
        val result = applyEpisodeQuery(list, EpisodeQuery(startTimeMs = range.startTimeMs, endTimeExclusiveMs = range.endTimeExclusiveMs))
        assertEquals(listOf("edge-end"), result.map { it.id })
    }

    // ==================== 7.3 条件组合 ====================

    private fun rangeDec01to10() = RadioEpisodeRules.resolveCreatedAtRange("2026-12-01", "2026-12-10", zone).getOrThrow()

    @Test
    fun `date filter combined with title query`() {
        val range = rangeDec01to10()
        val list = listOf(
            episode("in-hit", createdAt = dayStart("2026-12-05"), title = "早安电台"),
            episode("in-miss", createdAt = dayStart("2026-12-05"), title = "晚安电台"),
            episode("out-hit", createdAt = dayStart("2026-11-20"), title = "早安电台")
        )
        val query = EpisodeQuery(
            titleQuery = "早安",
            startTimeMs = range.startTimeMs,
            endTimeExclusiveMs = range.endTimeExclusiveMs
        )
        assertEquals(listOf("in-hit"), applyEpisodeQuery(list, query).map { it.id })
    }

    @Test
    fun `date filter combined with creator ids`() {
        val range = rangeDec01to10()
        val list = listOf(
            episode("a-in", createdAt = dayStart("2026-12-03"), creatorAgentId = "agent-a"),
            episode("b-in", createdAt = dayStart("2026-12-03"), creatorAgentId = "agent-b"),
            episode("a-out", createdAt = dayStart("2026-11-03"), creatorAgentId = "agent-a")
        )
        val query = EpisodeQuery(
            creatorAgentIds = listOf("agent-a"),
            startTimeMs = range.startTimeMs,
            endTimeExclusiveMs = range.endTimeExclusiveMs
        )
        assertEquals(listOf("a-in"), applyEpisodeQuery(list, query).map { it.id })
    }

    @Test
    fun `date filter combined with status`() {
        val range = rangeDec01to10()
        val list = listOf(
            episode("pub-in", createdAt = dayStart("2026-12-03"), status = RadioEpisodeStatus.PUBLISHED),
            episode("draft-in", createdAt = dayStart("2026-12-03"), status = RadioEpisodeStatus.DRAFT)
        )
        val query = EpisodeQuery(
            status = RadioEpisodeStatus.PUBLISHED,
            startTimeMs = range.startTimeMs,
            endTimeExclusiveMs = range.endTimeExclusiveMs
        )
        assertEquals(listOf("pub-in"), applyEpisodeQuery(list, query).map { it.id })
    }

    @Test
    fun `date filter combined with channel pre-filter and multiple conditions`() {
        // channelId 在 DAO 层预筛（getByChannel），applyEpisodeQuery 收到的已是该栏目列表
        val range = rangeDec01to10()
        val ch2List = listOf(
            episode("ch2-in", createdAt = dayStart("2026-12-05"), channelId = "ch2", title = "夜谈"),
            episode("ch2-draft", createdAt = dayStart("2026-12-06"), channelId = "ch2", status = RadioEpisodeStatus.DRAFT)
        )
        val query = EpisodeQuery(
            channelId = "ch2",
            status = RadioEpisodeStatus.PUBLISHED,
            titleQuery = "夜谈",
            creatorAgentIds = listOf("agent-a"),
            startTimeMs = range.startTimeMs,
            endTimeExclusiveMs = range.endTimeExclusiveMs
        )
        assertEquals(listOf("ch2-in"), applyEpisodeQuery(ch2List, query).map { it.id })
    }

    // ==================== 7.4 排序与分页 ====================

    private val sortList = listOf(
        episode("e1", createdAt = dayStart("2026-12-09"), publishedAt = dayStart("2026-12-09")),
        episode("e2", createdAt = dayStart("2026-12-01"), publishedAt = dayStart("2026-12-10")),
        episode("e3", createdAt = dayStart("2026-12-05"), publishedAt = dayStart("2026-12-05")),
        episode("beta", createdAt = dayStart("2026-12-03"), publishedAt = dayStart("2026-12-08"))
    )

    @Test
    fun `all existing sort orders work with date filter`() {
        val range = rangeDec01to10()
        val base = EpisodeQuery(startTimeMs = range.startTimeMs, endTimeExclusiveMs = range.endTimeExclusiveMs)
        assertEquals(
            listOf("e1", "e3", "beta", "e2"),
            applyEpisodeQuery(sortList, base.copy(sortBy = EpisodeSort.CREATED_DESC)).map { it.id }
        )
        assertEquals(
            listOf("e2", "beta", "e3", "e1"),
            applyEpisodeQuery(sortList, base.copy(sortBy = EpisodeSort.CREATED_ASC)).map { it.id }
        )
        // published_desc：e2(12-10) > e1(12-09) > beta(12-08) > e3(12-05)
        assertEquals(
            listOf("e2", "e1", "beta", "e3"),
            applyEpisodeQuery(sortList, base.copy(sortBy = EpisodeSort.PUBLISHED_DESC)).map { it.id }
        )
        assertEquals(
            listOf("beta", "e1", "e2", "e3"),
            applyEpisodeQuery(sortList, base.copy(sortBy = EpisodeSort.TITLE_ASC)).map { it.id }
        )
    }

    @Test
    fun `pagination applies after date filter without duplicates or gaps`() {
        val range = rangeDec01to10()
        // 10 期节目：12-01 ~ 12-10 每天一期
        val list = (1..10).map { day -> episode("d%02d".format(day), createdAt = dayStart("2026-12-%02d".format(day))) }
        val query = EpisodeQuery(
            startTimeMs = range.startTimeMs,
            endTimeExclusiveMs = range.endTimeExclusiveMs,
            sortBy = EpisodeSort.CREATED_DESC,
            page = 0,
            pageSize = 3
        )
        val pages = (0..3).map { page ->
            applyEpisodeQuery(list, query.copy(page = page)).map { it.id }
        }
        assertEquals(listOf("d10", "d09", "d08"), pages[0])
        assertEquals(listOf("d07", "d06", "d05"), pages[1])
        assertEquals(listOf("d04", "d03", "d02"), pages[2])
        assertEquals(listOf("d01"), pages[3])
        // 跨页无重复、无遗漏
        assertEquals((1..10).map { "d%02d".format(it) }.toSet(), pages.flatten().toSet())
        assertEquals(10, pages.flatten().size)
    }

    @Test
    fun `no date params keeps original sorting and paging behavior`() {
        val withoutDates = EpisodeQuery(sortBy = EpisodeSort.CREATED_DESC, page = 0, pageSize = 2)
        val withNullDates = EpisodeQuery(
            startTimeMs = null,
            endTimeExclusiveMs = null,
            sortBy = EpisodeSort.CREATED_DESC,
            page = 0,
            pageSize = 2
        )
        assertEquals(
            applyEpisodeQuery(sortList, withoutDates).map { it.id },
            applyEpisodeQuery(sortList, withNullDates).map { it.id }
        )
        assertEquals(listOf("e1", "e3"), applyEpisodeQuery(sortList, withoutDates).map { it.id })
    }

    @Test
    fun `existing page and page size clamps unchanged`() {
        val query = EpisodeQuery(page = -1, pageSize = 1000)
        // pageSize clamp 到 100：4 条全取；page -1 clamp 到 0
        assertEquals(4, applyEpisodeQuery(sortList, query).size)
    }

    // ==================== 7.5 权限边界（结构性固化） ====================

    @Test
    fun `repository pipeline does not filter visibility - service does it after`() {
        // applyEpisodeQuery 不做可见性过滤（他人 PRIVATE 也进入列表），
        // RadioService.queryEpisodes 在其后统一 filterNot(isHiddenByVisibility)——顺序不受日期筛选影响，
        // 日期筛选无法扩大权限边界。此处固化「仓库层不越权隐藏/暴露」的现状。
        val range = rangeDec01to10()
        val list = listOf(
            episode("own-private", createdAt = dayStart("2026-12-02"), creatorAgentId = "agent-a", visibility = RadioEpisodeVisibility.PRIVATE),
            episode("other-private", createdAt = dayStart("2026-12-03"), creatorAgentId = "agent-b", visibility = RadioEpisodeVisibility.PRIVATE)
        )
        val query = EpisodeQuery(
            startTimeMs = range.startTimeMs,
            endTimeExclusiveMs = range.endTimeExclusiveMs,
            sortBy = EpisodeSort.CREATED_ASC
        )
        assertEquals(
            listOf("own-private", "other-private"),
            applyEpisodeQuery(list, query).map { it.id }
        )
    }
}
