package com.example.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicPostVideoUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun videoCardLoadsOnlyWhenOpenedAndShowsAnAccessibleFailureWithCloseAction() {
        val loadAttempts = AtomicInteger(0)
        val postId = "public_post_${"e".repeat(32)}"

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicPostVideo(
                    postId = postId,
                    videoPath = "public-posts/owner_123/$postId/video",
                    durationMillis = 1_750L,
                    videoUrlLoader = {
                        loadAttempts.incrementAndGet()
                        error("offline test")
                    }
                )
            }
        }

        composeTestRule.onNodeWithTag("public_post_video_$postId").assertIsDisplayed()
        composeTestRule.onNodeWithText("MP4 · 2 s").assertIsDisplayed()
        assertThat(loadAttempts.get()).isEqualTo(0)

        composeTestRule.onNodeWithTag("public_post_video_$postId").performClick()
        composeTestRule.onNodeWithText("No se pudo cargar este vídeo.").assertIsDisplayed()
        assertThat(loadAttempts.get()).isEqualTo(1)

        composeTestRule.onNodeWithText("Cerrar").performClick()
        composeTestRule.onNodeWithText("No se pudo cargar este vídeo.").assertDoesNotExist()
        composeTestRule.onNodeWithTag("public_post_video_$postId").performClick()
        composeTestRule.onNodeWithText("No se pudo cargar este vídeo.").assertIsDisplayed()
        assertThat(loadAttempts.get()).isEqualTo(2)
    }
}
