package me.rerere.rikkahub.ui.pages.assistant.detail

import me.rerere.rikkahub.ui.pages.assistant.detail.MilestoneFormRules.Error
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 里程碑表单校验与未保存状态比较的纯函数单测。 */
class MilestoneFormRulesTest {

    private val date: LocalDate = LocalDate.of(2026, 12, 12)

    @Test
    fun `complete form is valid`() {
        assertNull(MilestoneFormRules.validate("初次相遇", "第一次聊天", date))
    }

    @Test
    fun `title is required first`() {
        assertEquals(Error.TITLE_REQUIRED, MilestoneFormRules.validate("  ", "", null))
        assertEquals(Error.TITLE_REQUIRED, MilestoneFormRules.validate("", "内容", date))
    }

    @Test
    fun `content is required`() {
        assertEquals(Error.CONTENT_REQUIRED, MilestoneFormRules.validate("标题", "   ", date))
    }

    @Test
    fun `date is required`() {
        assertEquals(Error.DATE_REQUIRED, MilestoneFormRules.validate("标题", "内容", null))
    }

    @Test
    fun `edit state is not dirty when nothing changed`() {
        val state = MilestoneEditState(
            loading = false,
            id = "1",
            title = "标题",
            content = "内容",
            date = date,
            isAnniversary = false,
            initial = MilestoneDraft("标题", "内容", date, false)
        )
        assertEquals(false, state.isDirty)
    }

    @Test
    fun `changing title content date or anniversary makes state dirty`() {
        val initial = MilestoneDraft("标题", "内容", date, false)
        fun state(
            title: String = "标题",
            content: String = "内容",
            day: LocalDate? = date,
            anniversary: Boolean = false
        ) = MilestoneEditState(
            loading = false, id = "1", title = title, content = content,
            date = day, isAnniversary = anniversary, initial = initial
        )

        assertEquals(true, state(title = "新标题").isDirty)
        assertEquals(true, state(content = "新内容").isDirty)
        assertEquals(true, state(day = date.plusDays(1)).isDirty)
        assertEquals(true, state(anniversary = true).isDirty)
    }

    @Test
    fun `whitespace-only edits are not treated as changes`() {
        val state = MilestoneEditState(
            loading = false, id = "1", title = " 标题 ", content = "内容\n",
            date = date, isAnniversary = false,
            initial = MilestoneDraft("标题", "内容", date, false)
        )
        assertEquals(false, state.isDirty)
    }

    @Test
    fun `state is not dirty while loading or when record is missing`() {
        val initial = MilestoneDraft("标题", "内容", date, false)
        assertEquals(false, MilestoneEditState(loading = true, title = "x", initial = initial).isDirty)
        assertEquals(
            false,
            MilestoneEditState(loading = false, notFound = true, title = "x", initial = initial).isDirty
        )
        assertEquals(false, MilestoneEditState(loading = false, title = "x", initial = null).isDirty)
    }

    @Test
    fun `reverting to the initial values clears dirty state`() {
        val initial = MilestoneDraft("标题", "内容", date, false)
        val state = MilestoneEditState(
            loading = false, id = "1", title = "标题", content = "内容",
            date = date, isAnniversary = false, initial = initial
        )
        assertEquals(true, state.copy(isAnniversary = true).isDirty)
        assertEquals(false, state.copy(isAnniversary = true).copy(isAnniversary = false).isDirty)
    }
}
