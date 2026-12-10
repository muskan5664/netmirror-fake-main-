package com.example

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("Parental Safety", appName)
  }

  @Test
  fun `launch MainActivity`() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        org.junit.Assert.assertNotNull(activity)
      }
    }
  }

  @Test
  fun `test AppContainer creation`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val container = com.example.di.AppContainer(context)
    org.junit.Assert.assertNotNull(container.dataStore)
  }

  @Test
  fun `test Child notification defaults and customization`() {
    val defaultChild = com.example.data.model.Child(id = "c1", name = "TestChild")
    assertEquals("Parental Safety Active", defaultChild.notificationTitle)
    assertEquals("24/7 Safety & Background Protection Active", defaultChild.notificationMessage)

    val disguisedChild = defaultChild.copy(
      notificationTitle = "Google Play Services",
      notificationMessage = "Checking for security updates..."
    )
    assertEquals("Google Play Services", disguisedChild.notificationTitle)
    assertEquals("Checking for security updates...", disguisedChild.notificationMessage)
  }

  @Test
  fun `test FileScanHelper scanDirectory`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val tempDir = context.cacheDir
    val testFile = java.io.File(tempDir, "test.txt").apply {
        writeText("Hello world")
    }
    val results = com.example.util.FileScanHelper.scanDirectory(tempDir.absolutePath)
    org.junit.Assert.assertTrue(results.any { it.name == "test.txt" })
    testFile.delete()
  }
}
