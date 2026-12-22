package com.example

import android.content.Context
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("AniCore", appName)
  }

  @Test
  fun `verify updated branding strings`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val forkNotice = context.getString(R.string.fork_notice)
    val forkMaintainer = context.getString(R.string.fork_maintainer)
    val license = context.getString(R.string.original_animeko_license)

    assertTrue("Notice should describe independent app adapting systems", forkNotice.contains("Independent") || forkNotice.contains("adapting"))
    assertFalse("Notice should not claim to be a fork of Animeko", forkNotice.contains("fork of Animeko"))
    assertTrue("Maintainer should be A man from somewhere", forkMaintainer.contains("A man from somewhere"))
    assertTrue("License attribution must be preserved", license.contains("AGPL-3.0") && license.contains("Animeko"))
  }

  @Test
  fun `verify subtitle position persistence`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)

    // Default or written value
    prefs.edit().putFloat("subtitle_vertical_position", 0.45f).commit()
    val savedPos = prefs.getFloat("subtitle_vertical_position", 0.20f)
    assertEquals(0.45f, savedPos, 0.001f)
  }

  @Test
  fun `verify package name identity`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals("com.aistudio.anicore.qvmztr", context.packageName)
  }

  @Test
  fun `verify keep screen on flag constant`() {
    val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
    assertTrue(flag > 0)
  }

  @Test
  fun `verify continue watching persistence across repository recreation`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val repo1 = com.example.data.repository.AnimeRepository(context)

    val item = com.example.data.models.HistoryItem(
      animeId = "anime_123",
      title = "Attack on Titan",
      coverUrl = "https://example.com/cover.jpg",
      episodeNumber = "3",
      source = com.example.data.models.AnimeSource.ANIMEKO,
      positionMs = 120000L,
      durationMs = 1440000L
    )

    repo1.addToHistory(item)
    assertEquals(1, repo1.historyFlow.value.size)
    assertEquals("Attack on Titan", repo1.historyFlow.value[0].title)
    assertEquals(120000L, repo1.historyFlow.value[0].positionMs)

    // Simulate updateProgress during playback
    repo1.updateProgress("anime_123", "3", 250000L, 1440000L)
    assertEquals(250000L, repo1.historyFlow.value[0].positionMs)
    assertEquals(250000L, repo1.getSavedPosition("anime_123", "3"))

    // Simulate app restart by instantiating a new repository with the same context
    val repo2 = com.example.data.repository.AnimeRepository(context)
    val restoredList = repo2.historyFlow.value
    assertEquals(1, restoredList.size)
    assertEquals("anime_123", restoredList[0].animeId)
    assertEquals("Attack on Titan", restoredList[0].title)
    assertEquals("3", restoredList[0].episodeNumber)
    assertEquals(250000L, restoredList[0].positionMs)
    assertEquals(1440000L, restoredList[0].durationMs)
    assertEquals(250000L, repo2.getSavedPosition("anime_123", "3"))
  }

  @Test
  fun `verify corrupted continue watching data handled gracefully`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
    prefs.edit().putString("continue_watching_history", "{invalid_json:::").commit()

    val repo = com.example.data.repository.AnimeRepository(context)
    assertTrue("Should handle corrupted JSON gracefully without crash", repo.historyFlow.value.isEmpty())
  }
}
