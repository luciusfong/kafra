package com.zlhng.kafra

import android.widget.FrameLayout
import android.widget.TextView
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
class KafraClaimsTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun type(label: String, text: String) =
        ui.onNode(hasSetTextAction() and hasText(label, substring = true)).performScrollTo().performTextInput(text)
    private fun tap(label: String) = ui.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()
    private fun waitFor(text: String) =
        ui.waitUntil(15_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun recordSubmitAndPayAClaim() {
        val vault = Vault.get(context)
        val masked = vault.read("masked", false)
        assertTrue("Use a clean debug emulator", vault.read(CLAIMS, ClaimBook()) == ClaimBook() && !vault.read("lock", false))
        try {
            vault.put("masked", false)
            ActivityScenario.launch(MainActivity::class.java).use {
                waitFor("Claims")
                ui.onNodeWithText("Claims").performScrollTo().performClick()
                tap("New claim")
                tap("Create claim")
                tap("Add trip")
                type("Place or customer", "Sample site")
                type("Total distance", "100")
                tap("Save trip")
                tap("Add expense")
                tap("Toll")
                type("Amount", "5.50")
                tap("Save expense")
                // 100 km at RM 0.65, one day at RM 80 and a RM 5.50 toll.
                ui.onNode(hasText("RM 150.50") and hasAnyAncestor(isDialog())).performScrollTo().assertIsDisplayed()
                tap("Mark as submitted")
                assertEquals(ClaimStatus.SUBMITTED, vault.read(CLAIMS, ClaimBook()).claims.single().status)
                ui.onNodeWithText("Add trip").assertDoesNotExist()
                tap("Mark as paid")
                ui.onNodeWithContentDescription("Close").performClick()
                assertEquals(150.5, vault.read(CLAIMS, ClaimBook()).sum(ClaimStatus.PAID), 0.0)
            }
        } finally {
            vault.put(CLAIMS, ClaimBook())
            vault.put("masked", masked)
            vault.flush()
        }
    }

    @Test
    fun widgetButtonsOpenTheFormsAndSave() {
        val vault = Vault.get(context)
        val planner = vault.read(PLANNER_KEY, DayPlanner())
        val ledger = vault.read("ledger", Ledger())
        assertTrue("Use a clean debug emulator", planner.tasks.isEmpty() && ledger.entries.isEmpty() && !vault.read("lock", false))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = quickViews(context).apply(context, FrameLayout(context))
            assertEquals("+ Spending", view.findViewById<TextView>(R.id.quick_spend).text.toString())
            assertTrue(view.findViewById<TextView>(R.id.quick_task).hasOnClickListeners())
        }
        try {
            ActivityScenario.launch<MainActivity>(quickIntent(context, QUICK_TASK)).use {
                waitFor("PRIORITY")
                ui.onNode(hasSetTextAction()).performTextInput("Sample quick task")
                ui.onNode(hasText("Add task") and hasClickAction() and hasAnyAncestor(isDialog())).performScrollTo().performClick()
                ui.waitUntil(5_000) { vault.read(PLANNER_KEY, DayPlanner()).tasks.size == 1 }
                ui.onNode(isDialog()).assertDoesNotExist()
            }
            ActivityScenario.launch<MainActivity>(quickIntent(context, QUICK_SPEND)).use {
                waitFor("Save transaction")
                type("Description", "Sample coffee")
                type("Amount", "7.20")
                tap("Save transaction")
                ui.waitUntil(5_000) { vault.read("ledger", Ledger()).entries.size == 1 }
                assertEquals(-7.2, vault.read("ledger", Ledger()).entries.single().amount, 0.0)
                ui.onNode(isDialog()).assertDoesNotExist()
            }
            // The form must wait behind the lock screen.
            vault.put("lock", true)
            ActivityScenario.launch<MainActivity>(quickIntent(context, QUICK_SPEND)).use {
                waitFor("Kafra is locked")
                ui.onNodeWithText("Save transaction").assertDoesNotExist()
            }
        } finally {
            vault.put("lock", false)
            vault.put(PLANNER_KEY, planner)
            vault.update("ledger", Ledger()) { it.copy(entries = emptyList()) }
            vault.flush()
        }
    }
}
