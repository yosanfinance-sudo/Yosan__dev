package com.example

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.features.dashboard.DashboardCardConfigManager
import com.example.features.dashboard.DashboardCardItem
import com.example.features.dashboard.DashboardCardType
import com.example.features.settings.DashboardSectionsSheet
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DashboardSectionsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun moveKeepsEveryCardAndClamps() {
        val d = DashboardCardConfigManager.DEFAULT_CONFIG
        val moved = DashboardCardConfigManager.move(d, 0, 2)
        assertEquals(d[0].type, moved[2].type)
        assertEquals(d[1].type, moved[0].type)
        assertEquals(d.toSet(), moved.toSet())
        assertEquals(d.last().type, DashboardCardConfigManager.move(d, d.lastIndex, 99).last().type)
        assertSame(d, DashboardCardConfigManager.move(d, 3, 3))
        assertTrue(DashboardCardConfigManager.isDefault(d))
        assertFalse(DashboardCardConfigManager.isDefault(moved))
    }

    @Test
    fun savedStringsStayCompatible() {
        val custom = DashboardCardConfigManager.move(DashboardCardConfigManager.DEFAULT_CONFIG, 4, 0)
            .map { if (it.type == DashboardCardType.LEND) it.copy(isEnabled = false) else it }
        val s = DashboardCardConfigManager.serialize(custom)
        assertEquals(custom, DashboardCardConfigManager.parse(s))
        // Pre-1.1.59 strings, with legacy ids, still parse
        val legacy = DashboardCardConfigManager.parse("BALANCE:true,LOANS:false,SPENDING:true,INCOME_CAT:true")
        assertEquals(DashboardCardItem(DashboardCardType.PERSONAL_EXPENSE, true), legacy[0])
        assertEquals(DashboardCardItem(DashboardCardType.BORROW, false), legacy[1])
        assertEquals(DashboardCardConfigManager.DEFAULT_CONFIG.size, legacy.size)
    }

    @Test
    fun switchAndResetSaveInTheSameFormat() {
        val saved = mutableListOf<String>()
        composeTestRule.setContent {
            DashboardSectionsSheet(savedConfig = null, onSave = { saved += it }, onDismiss = {})
        }
        composeTestRule.onNodeWithTag("dashboard_sections_reset").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("dashboard_section_switch_LEND").performScrollTo().performClick()
        val afterToggle = DashboardCardConfigManager.parse(saved.last())
        assertFalse(afterToggle.first { it.type == DashboardCardType.LEND }.isEnabled)

        composeTestRule.onNodeWithTag("dashboard_sections_reset").performScrollTo().performClick()
        assertEquals(DashboardCardConfigManager.serialize(DashboardCardConfigManager.DEFAULT_CONFIG), saved.last())
    }
}
