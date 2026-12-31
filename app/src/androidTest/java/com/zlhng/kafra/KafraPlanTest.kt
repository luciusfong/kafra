package com.zlhng.kafra

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Run on a clean debug installation. */
@RunWith(AndroidJUnit4::class)
class KafraPlanTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun type(label: String, text: String) =
        ui.onNode(hasSetTextAction() and hasText(label, substring = true)).performScrollTo().performTextInput(text)
    private fun tap(label: String) = ui.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()

    @Test
    fun planBudgetBillDebtAndGoal() {
        val vault = Vault.get(InstrumentationRegistry.getInstrumentation().targetContext)
        val ledger = vault.read("ledger", Ledger())
        val planner = vault.read(PLANNER_KEY, DayPlanner())
        val feeds = vault.read(DISCOVER_FEEDS, initialFeeds)
        val masked = vault.read("masked", false)
        assumeTrue("Use a clean debug emulator", ledger.accounts.isEmpty() && ledger.entries.isEmpty() &&
            vault.read(PLAN_KEY, MoneyPlan()) == MoneyPlan() && !vault.read("lock", false))
        try {
            vault.put(DISCOVER_FEEDS, emptyList<Channel>())
            vault.put(PLANNER_KEY, DayPlanner(morningEnabled = false))
            vault.put("masked", false)
            vault.recordBalances(listOf(Balance("CIMB", "Synthetic savings", "MYR", 1_000.0, today().toString())))
            vault.recordEntries(listOf(Entry("CIMB", today().toString(), "Sample lunch", -30.0, category = "Food")))
            // Reminders stay off here because the permission prompt is outside the app.
            vault.put(PLAN_KEY, MoneyPlan(bills = listOf(Bill("Sample phone", 50.0, today().toString(), remind = false))))
            ActivityScenario.launch(MainActivity::class.java).use {
                ui.waitUntil(15_000) { ui.onAllNodesWithText("Plan").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("Plan").performScrollTo().performClick()
                ui.onNodeWithText("RM 950.00").assertExists()
                ui.onNodeWithText("Mark paid").performScrollTo().performClick()
                ui.onNodeWithText("Undo last").assertExists()
                assertEquals(setOf(today().toString()), vault.read(PLAN_KEY, MoneyPlan()).bills.single().paid)

                tap("Set budgets")
                type("Food", "100")
                tap("Save budgets")
                ui.onNodeWithText("RM 30.00 of RM 100.00").performScrollTo().assertIsDisplayed()

                tap("Add debt")
                type("Debt name", "Sample loan")
                type("Amount owed", "400")
                tap("Save debt")
                ui.onNodeWithText("Sample loan").performScrollTo().assertIsDisplayed()

                tap("Add goal")
                type("Goal name", "Sample goal")
                type("Target", "200")
                type("Saved", "50")
                tap("Save goal")
                ui.onNodeWithText("25%").performScrollTo().assertIsDisplayed()

                ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
                ui.onNodeWithText("Overview").performScrollTo().performClick()
                ui.onNodeWithText("RM 600.00").assertIsDisplayed()
                ui.onNodeWithText("Assets RM 1,000.00 · Debts RM 400.00").assertIsDisplayed()
            }
            vault.flush()
            assertFalse(vault.writeFailed.value)
        } finally {
            vault.put("ledger", ledger)
            vault.put(PLAN_KEY, MoneyPlan())
            vault.put(PLANNER_KEY, planner)
            vault.put(DISCOVER_FEEDS, feeds)
            vault.put("masked", masked)
            vault.flush()
        }
    }
}
