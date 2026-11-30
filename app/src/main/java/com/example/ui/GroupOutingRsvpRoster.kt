package com.example.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.CloudLoadState
import com.example.data.GroupMember
import com.example.data.GroupOutingRsvpRoster
import com.example.data.Outing
import com.example.data.OutingRsvp
import com.example.data.RsvpChoice

@Composable
internal fun GroupOutingRsvpRosterAction(
    outing: Outing,
    members: List<GroupMember>,
    responses: List<OutingRsvp>,
    loadState: CloudLoadState,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (outing.groupId.isBlank() || outing.groupId.startsWith("personal_")) return

    var isRosterOpen by remember(outing.id, outing.groupId, outing.groupGenerationId) {
        mutableStateOf(false)
    }

    OutlinedButton(
        onClick = { isRosterOpen = true },
        modifier = modifier.testTag("group_outing_rsvp_roster_open_${outing.id}")
    ) {
        Text("Ver asistentes")
    }

    if (isRosterOpen) {
        GroupOutingRsvpRosterDialog(
            outing = outing,
            members = members,
            responses = responses,
            loadState = loadState,
            onRetry = onRetry,
            onDismiss = { isRosterOpen = false }
        )
    }
}

@Composable
internal fun GroupOutingRsvpRosterDialog(
    outing: Outing,
    members: List<GroupMember>,
    responses: List<OutingRsvp>,
    loadState: CloudLoadState,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    val roster = remember(outing.id, outing.groupId, outing.groupGenerationId, members, responses) {
        GroupOutingRsvpRoster.from(outing, members, responses)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("group_outing_rsvp_roster_dialog"),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Quién va")
                Text(
                    text = outing.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (loadState) {
                    CloudLoadState.Loading -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text("Verificando las respuestas del grupo…")
                    }
                    is CloudLoadState.Error -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("No se pudo comprobar quién respondió.")
                        Text(
                            loadState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(
                            onClick = onRetry,
                            modifier = Modifier.testTag("group_outing_rsvp_roster_retry")
                        ) {
                            Text("Reintentar")
                        }
                    }
                    CloudLoadState.GuestDemo -> Text(
                        "En la demostración no se consultan respuestas reales. Inicia sesión y confirma el acceso al grupo para ver la lista."
                    )
                    CloudLoadState.Loaded -> {
                        if (roster.attendees.isEmpty()) {
                            Text("No se encontraron miembros activos para esta generación del grupo.")
                        } else {
                            RsvpChoice.entries.forEach { choice ->
                                val people = roster.attendees.filter { it.choice == choice }
                                RsvpRosterSection(choice = choice, people = people)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cerrar") }
        }
    )
}

@Composable
private fun RsvpRosterSection(choice: RsvpChoice, people: List<com.example.data.GroupOutingRsvpAttendee>) {
    val title = when (choice) {
        RsvpChoice.YES -> "Asistirán"
        RsvpChoice.MAYBE -> "Quizá"
        RsvpChoice.NO -> "No asistirán"
        RsvpChoice.NONE -> "Sin responder"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("group_outing_rsvp_roster_section_${choice.name.lowercase()}"),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text("$title (${people.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        if (people.isEmpty()) {
            Text(
                "Nadie por ahora",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp)
            )
        } else {
            people.forEach { person ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = person.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }
}
