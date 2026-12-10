package constant

import kotlin.test.Test
import kotlin.test.assertEquals

class TabConstantsTest {

    @Test
    fun parseHomeTabListFiltersUnknownKeysDeduplicatesAndCapsAtFive() {
        val raw = """
            [
              "tab_schedule",
              "tab_unknown_future",
              "tab_memo",
              "tab_schedule",
              "tab_agent",
              "tab_deposit",
              "tab_time_card",
              "tab_settings"
            ]
        """.trimIndent()

        assertEquals(
            listOf(
                TabConstants.TAB_SCHEDULE,
                TabConstants.TAB_MEMO,
                TabConstants.TAB_AGENT,
                TabConstants.TAB_DEPOSIT,
                TabConstants.TAB_TIME_CARD
            ),
            TabConstants.parseHomeTabList(raw)
        )
    }

    @Test
    fun parseHomeTabListFallsBackToDefaultWhenEmptyOrMalformed() {
        assertEquals(TabConstants.DEFAULT_HOME_TABS, TabConstants.parseHomeTabList("[]"))
        assertEquals(TabConstants.DEFAULT_HOME_TABS, TabConstants.parseHomeTabList("""["unknown_a","unknown_b"]"""))
        assertEquals(TabConstants.DEFAULT_HOME_TABS, TabConstants.parseHomeTabList("not-json"))
    }
}
