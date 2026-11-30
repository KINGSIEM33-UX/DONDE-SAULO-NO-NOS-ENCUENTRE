package com.example.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GroupOutingRsvpRosterTest {
    private val groupId = "v2_grp_K7M9P2Q4R6T8V3W5X7Y9Z2A4B6"
    private val generationId = "a".repeat(32)
    private val outing = Outing(
        id = "outing_123",
        groupId = groupId,
        groupGenerationId = generationId,
        title = "Cena del viernes"
    )

    @Test
    fun groupsCurrentMembersByChoiceAndUsesStableNameOrdering() {
        val members = listOf(
            member("zara", "Zara"),
            member("alice", "Alice"),
            member("bruno", "Bruno"),
            member("carla", "Carla"),
            member("diana", "Diana")
        )
        val responses = listOf(
            response("zara", RsvpChoice.YES),
            response("alice", RsvpChoice.YES),
            response("bruno", RsvpChoice.MAYBE),
            response("carla", RsvpChoice.NO)
        )

        val roster = GroupOutingRsvpRoster.from(outing, members, responses)

        assertThat(roster.attendees.map { it.userId })
            .containsExactly("alice", "zara", "bruno", "carla", "diana")
            .inOrder()
        assertThat(roster.attendees.map { it.choice })
            .containsExactly(
                RsvpChoice.YES,
                RsvpChoice.YES,
                RsvpChoice.MAYBE,
                RsvpChoice.NO,
                RsvpChoice.NONE
            ).inOrder()
        assertThat(roster.attendees.last().displayName).isEqualTo("Diana")
    }

    @Test
    fun ignoresNonMembersMalformedMembershipsAndResponsesFromOtherScopes() {
        val members = listOf(
            member("alice", "Alice"),
            member("unanswered", "Sin respuesta"),
            member("outsider", "No debe aparecer", memberGroupId = "another_group"),
            member("old_member", "Generación anterior", memberGenerationId = "b".repeat(32)),
            member("forged_user", "ID de ruta incorrecto", documentId = "different_id"),
            member("duplicate", "Duplicado 1"),
            member("duplicate", "Duplicado 2")
        )
        val responses = listOf(
            response("alice", RsvpChoice.YES),
            response("outsider", RsvpChoice.YES, responseGroupId = "another_group"),
            response("old_member", RsvpChoice.NO, responseGenerationId = "b".repeat(32)),
            response("unanswered", RsvpChoice.MAYBE, responseOutingId = "another_outing"),
            response("forged_user", RsvpChoice.NO, documentId = "forged_path")
        )

        val roster = GroupOutingRsvpRoster.from(outing, members, responses)

        assertThat(roster.attendees.map { it.userId }).containsExactly("alice", "unanswered").inOrder()
        assertThat(roster.attendees.map { it.choice })
            .containsExactly(RsvpChoice.YES, RsvpChoice.NONE)
            .inOrder()
        assertThat(roster.attendees.map { it.displayName })
            .containsNoneOf("No debe aparecer", "Generación anterior", "ID de ruta incorrecto", "Duplicado 1", "Duplicado 2")
    }

    @Test
    fun duplicateResponsesAreNotPresentedAsAConfirmedChoice() {
        val member = member("alice", "Alice")

        val roster = GroupOutingRsvpRoster.from(
            outing,
            listOf(member),
            listOf(response("alice", RsvpChoice.YES), response("alice", RsvpChoice.NO))
        )

        assertThat(roster.attendees.single().choice).isEqualTo(RsvpChoice.NONE)
    }

    @Test
    fun personalOutingsAndInvalidGenerationsHaveNoGroupRoster() {
        val personalOuting = outing.copy(groupId = "personal_alice")
        val invalidGeneration = outing.copy(groupGenerationId = "legacy")
        val member = member("alice", "Alice")

        assertThat(GroupOutingRsvpRoster.from(personalOuting, listOf(member), listOf(response("alice", RsvpChoice.YES))).attendees)
            .isEmpty()
        assertThat(GroupOutingRsvpRoster.from(invalidGeneration, listOf(member), listOf(response("alice", RsvpChoice.YES))).attendees)
            .isEmpty()
    }

    private fun member(
        userId: String,
        displayName: String,
        documentId: String = userId,
        memberGroupId: String = groupId,
        memberGenerationId: String = generationId
    ) = GroupMember(
        id = documentId,
        userId = userId,
        groupId = memberGroupId,
        groupGenerationId = memberGenerationId,
        displayName = displayName
    )

    private fun response(
        userId: String,
        choice: RsvpChoice,
        documentId: String = userId,
        responseOutingId: String = outing.id,
        responseGroupId: String = groupId,
        responseGenerationId: String = generationId
    ) = OutingRsvp(
        id = documentId,
        outingId = responseOutingId,
        userId = userId,
        groupId = responseGroupId,
        groupGenerationId = responseGenerationId,
        choice = choice.name
    )
}
