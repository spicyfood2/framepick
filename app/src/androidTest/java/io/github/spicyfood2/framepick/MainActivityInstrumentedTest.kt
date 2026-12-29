package io.github.spicyfood2.framepick

import android.graphics.Bitmap
import android.net.Uri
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
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.not
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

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
    }

    private fun captureEmulatorScreenshot(filename: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val shot = instrumentation.uiAutomation.takeScreenshot() ?: return
        val dir = instrumentation.targetContext.getExternalFilesDir(null) ?: return
        val outFile = File(dir, filename)
        FileOutputStream(outFile).use { stream ->
            shot.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        shot.recycle()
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
}
