package io.github.spicyfood2.framepick

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.spicyfood2.framepick.analysis.SharpnessAnalyzer
import io.github.spicyfood2.framepick.imaging.ImageLoader
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.not
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityInstrumentedTest {

    private fun waitForResultVisible(scenario: ActivityScenario<MainActivity>, timeoutMs: Long = 8000L) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            var visible = false
            scenario.onActivity { activity ->
                visible = activity.findViewById<View>(R.id.resultContainer).visibility == View.VISIBLE
            }
            if (visible) return
            SystemClock.sleep(100)
        }
        throw AssertionError("Timed out after ${timeoutMs}ms waiting for resultContainer to become visible.")
    }

    private fun waitForStatusContaining(
        scenario: ActivityScenario<MainActivity>,
        substring: String,
        timeoutMs: Long = 5000L,
    ) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            var matched = false
            scenario.onActivity { activity ->
                val txt = activity.findViewById<android.widget.TextView>(R.id.statusText).text?.toString() ?: ""
                matched = txt.contains(substring, ignoreCase = true)
            }
            if (matched) return
            SystemClock.sleep(100)
        }
        throw AssertionError("Timed out after ${timeoutMs}ms waiting for statusText to contain '$substring'.")
    }

    private fun captureEmulatorScreenshot(filename: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val pfd = instrumentation.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/$filename")
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }

    @Test
    fun launchSampleCompareScreenshotAndReset() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            onView(withId(R.id.btnTrySample)).check(matches(isDisplayed()))
            onView(withId(R.id.btnChoosePhotos)).check(matches(isDisplayed()))
            onView(withId(R.id.resultContainer)).check(matches(not(isDisplayed())))

            onView(withId(R.id.btnTrySample)).perform(click())
            waitForResultVisible(scenario)

            onView(withId(R.id.verdictText)).check(matches(withText(R.string.verdict_a_sharper)))
            onView(withId(R.id.scoreAText)).check(matches(withText(containsString("Score"))))
            onView(withId(R.id.scoreBText)).check(matches(withText(containsString("Score"))))
            onView(withId(R.id.cautionHeading)).check(matches(isDisplayed()))

            captureEmulatorScreenshot("framepick-emulator-demo.png")

            // Swap A / B flips verdict from Photo A to Photo B and back again.
            onView(withId(R.id.btnSwapCandidates)).perform(scrollTo(), click())
            onView(withId(R.id.verdictText)).check(matches(withText(R.string.verdict_b_sharper)))

            // Simulate configuration change (rotation): ViewModel retains swapped comparison state.
            scenario.recreate()
            onView(withId(R.id.resultContainer)).check(matches(isDisplayed()))
            onView(withId(R.id.verdictText)).check(matches(withText(R.string.verdict_b_sharper)))

            // Swapping a second time restores the original verdict.
            onView(withId(R.id.btnSwapCandidates)).perform(scrollTo(), click())
            onView(withId(R.id.verdictText)).check(matches(withText(R.string.verdict_a_sharper)))

            // Shared tap-to-select ROI updates region explanation, survives rotation, and resets cleanly.
            onView(withId(R.id.btnResetRoi)).check(matches(not(isDisplayed())))
            scenario.onActivity {
                it.selectRoiForTest(SharpnessAnalyzer.RoiSelection(0.25f, 0.25f))
            }
            onView(withId(R.id.btnResetRoi)).check(matches(isDisplayed()))
            onView(withId(R.id.explanationText)).check(matches(withText(containsString("128×128"))))

            scenario.recreate()
            onView(withId(R.id.btnResetRoi)).check(matches(isDisplayed()))
            onView(withId(R.id.explanationText)).check(matches(withText(containsString("128×128"))))

            onView(withId(R.id.btnResetRoi)).perform(scrollTo(), click())
            onView(withId(R.id.btnResetRoi)).check(matches(not(isDisplayed())))
            onView(withId(R.id.explanationText)).check(matches(withText(containsString("256×256"))))

            onView(withId(R.id.btnCompareAgain)).perform(scrollTo(), click())
            onView(withId(R.id.resultContainer)).check(matches(not(isDisplayed())))
            onView(withId(R.id.statusText)).check(matches(withText(R.string.status_ready)))
        }
    }

    @Test
    fun cancelWrongCountAndMalformedSelectionDoNotCrash() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // 1. Cancel (empty selection)
            scenario.onActivity { it.handleSelectedUris(emptyList()) }
            onView(withId(R.id.statusText)).check(matches(withText(R.string.status_canceled)))

            // 2. Wrong count (1 photo)
            scenario.onActivity {
                it.handleSelectedUris(listOf(Uri.parse("content://io.github.spicyfood2.framepick.invalid/one")))
            }
            onView(withId(R.id.statusText)).check(matches(withText(containsString("received 1"))))

            // 3. Two unreadable / malformed URIs
            scenario.onActivity {
                it.handleSelectedUris(
                    listOf(
                        Uri.parse("content://io.github.spicyfood2.framepick.invalid/a"),
                        Uri.parse("content://io.github.spicyfood2.framepick.invalid/b"),
                    ),
                )
            }
            waitForStatusContaining(scenario, "Could not read")
            onView(withId(R.id.statusText)).check(matches(withText(containsString("Could not read"))))
            onView(withId(R.id.resultContainer)).check(matches(not(isDisplayed())))
        }
    }

    @Test
    fun prepareBitmapHandlesNonSquare256pxAndSquare256pxWithoutRecycleCrash() {
        val nonSquare256 = Bitmap.createBitmap(400, 256, Bitmap.Config.ARGB_8888)
        nonSquare256.eraseColor(Color.DKGRAY)
        val cand1 = ImageLoader.prepareBitmap(nonSquare256)
        assertFalse(cand1.previewBitmap.isRecycled)
        assertEquals(SharpnessAnalyzer.ANALYSIS_SIZE, cand1.analysisImage.width)
        assertEquals(SharpnessAnalyzer.ANALYSIS_SIZE, cand1.analysisImage.height)
        cand1.previewBitmap.recycle()

        val square256 = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        square256.eraseColor(Color.GRAY)
        val cand2 = ImageLoader.prepareBitmap(square256)
        assertFalse(cand2.previewBitmap.isRecycled)
        assertEquals(0.0, SharpnessAnalyzer.laplacianVariance(cand2.analysisImage), 1e-9)
        cand2.previewBitmap.recycle()
    }
}
