package com.example.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.data.CloudLoadState
import com.example.data.GroupMember
import com.example.data.Outing
import com.example.data.OutingRsvp
import com.example.data.RsvpChoice
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class GroupOutingRsvpRosterUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val groupId = "v2_grp_K7M9P2Q4R6T8V3W5X7Y9Z2A4B6"
    private val generationId = "a".repeat(32)
    private val outing = Outing(
        id = "outing_roster_test",
        groupId = groupId,
        groupGenerationId = generationId,
        title = "Cena del viernes"
    )

    @Test
    fun opensRosterAndShowsOnlyNamesGroupedByRsvpChoice() {
        val members = listOf(
            member("alice_123", "Alice"),
            member("bob_456", "Bob"),
            member("carol_789", "Carla"),
            member("dave_101", "Diego")
        )
        val responses = listOf(
            response("alice_123", RsvpChoice.YES),
            response("bob_456", RsvpChoice.MAYBE),
            response("carol_789", RsvpChoice.NO)
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                GroupOutingRsvpRosterAction(
                    outing = outing,
                    members = members,
                    responses = responses,
                    loadState = CloudLoadState.Loaded,
                    onRetry = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("group_outing_rsvp_roster_open_${outing.id}").performClick()
        composeTestRule.onNodeWithText("Quién va").assertIsDisplayed()
        composeTestRule.onNodeWithText("Asistirán (1)").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Quizá (1)").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("No asistirán (1)").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Sin responder (1)").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Alice").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Bob").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Carla").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Diego").performScrollTo().assertIsDisplayed()
        composeTestRule.onAllNodesWithText("alice_123").assertCountEquals(0)
    }

    @Test
    fun loadingAndReadErrorsNeverLabelMembersAsUnanswered() {
        val loadState = mutableStateOf<CloudLoadState>(CloudLoadState.Loading)
        var retryCount = 0
        composeTestRule.setContent {
            MyApplicationTheme {
                GroupOutingRsvpRosterAction(
                    outing = outing,
                    members = listOf(member("alice_123", "Alice")),
                    responses = emptyList(),
                    loadState = loadState.value,
                    onRetry = { retryCount++ }
                )
            }
        }

        composeTestRule.onNodeWithTag("group_outing_rsvp_roster_open_${outing.id}").performClick()
        composeTestRule.onNodeWithText("Verificando las respuestas del grupo…").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Sin responder (1)").assertCountEquals(0)

        composeTestRule.runOnIdle {
            loadState.value = CloudLoadState.Error("No hay conexión para consultar el grupo.")
        }
        composeTestRule.onNodeWithText("No se pudo comprobar quién respondió.").assertIsDisplayed()
        composeTestRule.onNodeWithText("No hay conexión para consultar el grupo.").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Sin responder (1)").assertCountEquals(0)
        composeTestRule.onNodeWithTag("group_outing_rsvp_roster_retry").performClick()
        composeTestRule.runOnIdle { assertThat(retryCount).isEqualTo(1) }
    }

    @Test
    fun personalOutingDoesNotOfferGroupRoster() {
        composeTestRule.setContent {
            MyApplicationTheme {
                GroupOutingRsvpRosterAction(
                    outing = outing.copy(groupId = "personal_alice"),
                    members = emptyList(),
                    responses = emptyList(),
                    loadState = CloudLoadState.Loaded,
                    onRetry = {}
                )
            }
        }

        composeTestRule.onAllNodesWithText("Ver asistentes").assertCountEquals(0)
    }

    private fun member(userId: String, name: String) = GroupMember(
        id = userId,
        userId = userId,
        groupId = groupId,
        groupGenerationId = generationId,
        displayName = name
    )

    private fun response(userId: String, choice: RsvpChoice) = OutingRsvp(
        id = userId,
        outingId = outing.id,
        userId = userId,
        groupId = groupId,
        groupGenerationId = generationId,
        choice = choice.name
    )
}
