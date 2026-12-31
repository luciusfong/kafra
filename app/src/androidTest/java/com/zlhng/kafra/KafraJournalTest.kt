package com.zlhng.kafra

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Run on a clean debug installation. */
@RunWith(AndroidJUnit4::class)
class KafraJournalTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test
    fun writeEntryFromActivityAndReviewTheWeek() {
        val vault = Vault.get(InstrumentationRegistry.getInstrumentation().targetContext)
        val planner = vault.read(PLANNER_KEY, DayPlanner())
        // Exchange rates may already have been refreshed in the background.
        val ledger = vault.read("ledger", Ledger())
        val masked = vault.read("masked", false)
        assertTrue("Use a clean debug emulator", planner.tasks.isEmpty() && ledger.accounts.isEmpty() && ledger.entries.isEmpty() &&
            vault.read(JOURNAL_KEY, Journal()) == Journal() && !vault.read("lock", false))
        try {
            val task = PlannerTask("Sample report", today().toString())
            vault.put(PLANNER_KEY, DayPlanner(tasks = listOf(task), morningEnabled = false).toggle(TaskOccurrence(task, today())))
            vault.put("masked", false)
            ActivityScenario.launch(MainActivity::class.java).use {
                ui.waitUntil(15_000) { ui.onAllNodesWithText("Today").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("Today").performClick()
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Write entry"))
                ui.onNodeWithText("Write entry").performClick()
                ui.onNode(hasSetTextAction()).assert(hasText("- Sample report", substring = true))
                ui.onNode(hasSetTextAction()).performTextReplacement("Sample note")
                ui.onNodeWithText("Save entry").performScrollTo().performClick()
                assertEquals(mapOf(today().toString() to "Sample note"), vault.read(JOURNAL_KEY, Journal()).days)

                // Closing without the save button must keep typed changes.
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Edit entry"))
                ui.onNodeWithText("Edit entry").performClick()
                ui.onNode(hasSetTextAction()).performTextReplacement("Changed note")
                ui.onNodeWithContentDescription("Close").performClick()
                assertEquals("Changed note", vault.read(JOURNAL_KEY, Journal()).days.values.single())

                ui.onNodeWithText("Weekly review").performScrollTo().performClick()
                ui.onNodeWithText("1 done · 0 still open").assertIsDisplayed()
                ui.onNode(hasText("Changed note") and hasAnyAncestor(isDialog())).performScrollTo().assertIsDisplayed()
            }
            vault.flush()
            assertFalse(vault.writeFailed.value)
        } finally {
            vault.put(PLANNER_KEY, planner)
            vault.put(JOURNAL_KEY, Journal())
            vault.put("masked", masked)
            vault.flush()
        }
    }
}
