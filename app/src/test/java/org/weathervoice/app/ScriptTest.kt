package org.weathervoice.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The script that tests on emulators names the phone tests one by one, so a new one is easily forgotten. */
class ScriptTest {
    @Test fun everyPhoneTestIsRun() {
        val source = File("src/androidTest/java/org/weathervoice/app/PhoneTest.kt").readText()
        val tests = Regex("@Test fun (\\w+)").findAll(source).map { it.groupValues[1] }.toList()
        assertTrue(tests.size > 20)
        val script = File("../tools/emulator-test.sh").readText()
        assertEquals("not in tools/emulator-test.sh", emptyList<String>(), tests.filterNot { Regex("\\b$it\\b").containsMatchIn(script) })
    }
}
