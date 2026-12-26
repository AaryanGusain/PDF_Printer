package com.widgetpreneur.pdfprinter

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class NewPasswordTest : WorkspaceTest() {
    private fun fill(field: String, text: String) = compose.onNode(hasSetTextAction() and hasText(field)).performTextReplacement(text)

    @Test fun aNewPasswordIsNeitherTooShortNorTooLong() {
        val source = stored(makeTextPdf(work.resolve("$tag.pdf")), 2)
        home {
            open<Route.ProtectPdf> { push(Route.ProtectPdf(source)) }
            fun save() = visible("Save protected copy").performScrollTo()
            visible("Use 6 characters or more.").assertIsDisplayed()
            for (short in listOf("a", "12345")) {
                fill("New password", short); fill("Confirm password", short)
                save().assertIsNotEnabled()
            }
            fill("New password", "ü".repeat(70)); fill("Confirm password", "ü".repeat(70))
            visible("This password is too long.").assertExists()
            save().assertIsNotEnabled()
            fill("New password", "123456"); fill("Confirm password", "123456")
            save().assertIsEnabled()
        }
    }

    /** Another app may allow a shorter one, and its PDFs keep it. */
    @Test fun aShortPasswordThatAPdfAlreadyHasStillWorks() = runBlocking {
        val short = work.resolve("Short.pdf")
        engine.load(makeTextPdf(work.resolve("Open.pdf"))).use { pdf ->
            pdf.protect(StandardProtectionPolicy("abc", "abc", AccessPermission()).apply { encryptionKeyLength = 256 })
            pdf.save(short)
        }
        engine.rememberPassword(short, "abc")
        val redacted = engine.saveRedactedCopy(short, work.resolve("Redacted.pdf"), mapOf(0 to listOf(PageRegion(.1f, .1f, .5f, .2f))))
        assertEquals(engine.pdfAccess(short, "abc").pages, engine.pdfAccess(redacted, "abc").pages)
    }
}
