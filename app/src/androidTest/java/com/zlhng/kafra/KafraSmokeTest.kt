package com.zlhng.kafra

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Run on a clean debug installation. No Google account or broker credentials are needed. */
@RunWith(AndroidJUnit4::class)
class KafraSmokeTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test
    fun encryptedWealthAndPrivateAgenda() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.packageName.endsWith(".debug"))
        val vault = Vault.get(context)
        val ledger = vault.read("ledger", Ledger())
        val planner = vault.read(PLANNER_KEY, DayPlanner())
        val feeds = vault.read(DISCOVER_FEEDS, initialFeeds)
        val masked = vault.read("masked", false)
        val google = vault.read(GOOGLE_KEY, GoogleCache())
        assumeTrue("Use a clean debug emulator", ledger.accounts.isEmpty() && ledger.entries.isEmpty() &&
            planner.tasks.isEmpty() && !vault.read("lock", false) &&
            google.mail == null && google.calendar == null &&
            !vault.brokerConnected("IBKR") && !vault.brokerConnected("moomoo"))

        try {
            // The fixtures are in MYR, so the workflow works offline and does not depend on current FX.
            vault.put(DISCOVER_FEEDS, emptyList<Channel>())
            vault.put(PLANNER_KEY, DayPlanner(morningEnabled = false))
            vault.put("masked", false)
            vault.recordBalances(listOf(
                Balance("CIMB", "Synthetic savings", "MYR", 1_234.56, today().toString()),
                Balance("TNG", "Synthetic wallet", "MYR", 20.00, today().toString())
            ))
            vault.flush()
            assertFalse("Could not persist the test accounts", vault.writeFailed.value)
            val header = ByteArray(16)
            context.getDatabasePath("kafra.db").inputStream().use { assertEquals(16, it.read(header)) }
            assertFalse(header.decodeToString().startsWith("SQLite format 3"))

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val total = "RM 1,254.56"
                ui.waitUntil(15_000) { ui.onAllNodesWithText(total).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText(total).assertIsDisplayed()
                ui.onNodeWithContentDescription("Hide balances").performClick()
                ui.onNodeWithText(total).assertDoesNotExist()
                ui.onNodeWithContentDescription("Show balances").assertIsDisplayed()

                ui.onNodeWithText("Today").performClick()
                ui.onNodeWithText("Financial details hidden").assertIsDisplayed()
                ui.onNodeWithContentDescription("Show balances").performClick()
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Add task"))
                ui.onNodeWithText("Add task").performClick()
                val title = "Review sample statement"
                ui.onNode(hasSetTextAction()).performTextInput(title)
                ui.onNode(hasText("Add task") and hasClickAction() and hasAnyAncestor(isDialog()))
                    .performScrollTo().performClick()
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription(title))
                ui.onNodeWithContentDescription(title).assertIsOff().performClick()
                ui.onNodeWithContentDescription(title).assertIsOn()
                vault.flush()
                assertFalse(vault.writeFailed.value)
                val task = vault.read(PLANNER_KEY, DayPlanner()).tasks.single()
                assertEquals(title, task.title)
                assertTrue(task.due in task.completed)

                ui.onNodeWithText("Discover").performClick()
                ui.onNodeWithText("News").assertIsDisplayed()
                ui.onNodeWithText("Podcasts").performClick()
                ui.onNodeWithText("Queue").assertIsDisplayed()
                ui.onNodeWithText("Wealth").performClick()
                ui.onNodeWithText(total).assertIsDisplayed()
                ui.onNodeWithContentDescription("Hide balances").performClick()
                scenario.recreate()
                ui.waitUntil(15_000) {
                    ui.onAllNodesWithContentDescription("Show balances").fetchSemanticsNodes().isNotEmpty()
                }
                ui.onNodeWithText(total).assertDoesNotExist()
            }
        } finally {
            vault.put("ledger", ledger)
            vault.put(PLANNER_KEY, planner)
            vault.put(DISCOVER_FEEDS, feeds)
            vault.put("masked", masked)
            vault.flush()
        }
    }
}
