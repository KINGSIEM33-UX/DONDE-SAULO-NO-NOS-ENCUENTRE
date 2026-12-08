package com.example.ui

import android.content.Context
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.BibleSection
import com.example.data.CloudLoadState
import com.example.data.DataOrigin
import com.example.data.FavoriteVerse
import com.example.data.GeminiClient
import com.example.data.GroupChatMessage
import com.example.data.GroupFeedState
import com.example.data.GroupFeedStatus
import com.example.data.GroupInvite
import com.example.data.GroupInviteCrypto
import com.example.data.GroupMember
import com.example.data.GroupPostComment
import com.example.data.GroupPostCommentCursor
import com.example.data.GroupPostCommentsPaging
import com.example.data.GroupPostCommentsState
import com.example.data.GroupPostCommentsStatus
import com.example.data.GroupPost
import com.example.data.GroupPostEditState
import com.example.data.GroupPostCursor
import com.example.data.GroupPostLikeState
import com.example.data.GroupPostLikeStatus
import com.example.data.GroupRole
import com.example.data.belongsToActiveGroup
import com.example.data.mergeGroupPostCommentPages
import com.example.data.mergeGroupPostPages
import com.example.data.InviteRedemptionOutcome
import com.example.data.NotificationHelper
import com.example.data.Outing
import com.example.data.OutingRsvp
import com.example.data.OutingStatus
import com.example.data.OutingStory
import com.example.data.FollowingEntry
import com.example.data.PublicFeedState
import com.example.data.PublicFeedStatus
import com.example.data.PublicFeedPreferencesState
import com.example.data.PublicFeedPreferencesStatus
import com.example.data.PublicFeedPreferences
import com.example.data.PublicStoryShare
import com.example.data.PublicStorySharesState
import com.example.data.PublicStorySharesStatus
import com.example.data.PublicAccountBlock
import com.example.data.PublicAccountBlocksSnapshot
import com.example.data.PublicAccountBlocksState
import com.example.data.PublicAccountBlocksStatus
import com.example.data.PublicAuthorAccessSnapshot
import com.example.data.PublicFollowingFeedPaging
import com.example.data.PublicPostEditState
import com.example.data.SavedPostsPaging
import com.example.data.SavedPostItem
import com.example.data.SavedPostsState
import com.example.data.SavedPostsStatus
import com.example.data.mergeLiveSavedPostsPage
import com.example.data.hideSavedPostsByAuthor
import com.example.data.mergeOlderSavedPostsPage
import com.example.data.PublicPost
import com.example.data.PublicPostImagePayload
import com.example.data.PublicPostVideoPayload
import com.example.data.PublicPostComment
import com.example.data.PublicPostCommentCursor
import com.example.data.PublicPostCommentsPaging
import com.example.data.PublicPostCommentsState
import com.example.data.PublicPostCommentsStatus
import com.example.data.PublicAccountReportState
import com.example.data.PublicAccountReportTarget
import com.example.data.PublicContentReportReason
import com.example.data.PublicContentReportState
import com.example.data.PublicContentReportSubmission
import com.example.data.PublicContentReportTarget
import com.example.data.PublicProfile
import com.example.data.PublicProfileDetailState
import com.example.data.PublicProfileDetailStatus
import com.example.data.PublicProfileSearchState
import com.example.data.PublicSocialActivity
import com.example.data.PublicSocialActivityState
import com.example.data.PublicSocialActivityStatus
import com.example.data.mergePublicSocialActivityPages
import com.example.data.preserveShiftedOutPublicSocialActivity
import com.example.data.loadedUnreadPublicSocialActivityIds
import com.example.data.effectivePublicFeedAuthors
import com.example.data.mergePublicPostCommentPages
import com.example.data.publicPostNewestFirstComparator
import com.example.data.visiblePublicPostComments
import com.example.data.RecentChapter
import com.example.data.Repository
import com.example.data.ResolvedChapter
import com.example.data.RsvpChoice
import com.example.data.SocialGroup
import com.example.data.SocialRepository
import com.example.data.SocialSessionPolicy
import com.example.data.SocialSyncSnapshot
import com.example.data.SoundEffectsHelper
import com.example.data.StudyEvent
import com.example.data.UserProfile
import com.example.data.VerseNote
import com.example.data.todayIsoDate
import com.example.ui.theme.ThemeMode
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.UUID

data class ChatMessage(
    val sender: String, // "user", "ai", "saulo"
    val text: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class TriviaQuestion(
    val id: Int,
    val question: String,
    val options: List<String>,
    val correctIndex: Int,
    val explanation: String
)

enum class AppWorld {
    WORLD_1_SOCIAL,
    WORLD_2_BIBLE
}

enum class PublicPostLikeStatus { LOADING, READY, ERROR }

enum class PublicPostSaveStatus { LOADING, READY, ERROR }

data class PublicPostSaveState(
    val status: PublicPostSaveStatus = PublicPostSaveStatus.LOADING,
    val isSaved: Boolean = false,
    val isSaving: Boolean = false,
    val message: String? = null
)

data class PublicPostLikeState(
    val status: PublicPostLikeStatus = PublicPostLikeStatus.LOADING,
    val isLiked: Boolean = false,
    val isSaving: Boolean = false,
    val message: String? = null
)

data class OwnSocialDataExportUiState(
    val isExporting: Boolean = false,
    val message: String? = null,
    val succeeded: Boolean = false
)

class MainViewModel(
    private val repository: Repository,
    private val socialRepository: SocialRepository? = repository.firestore?.let { SocialRepository(it) },
    private val publicFeedPreferencesObserver: ((String) -> Flow<PublicFeedPreferences>)? = null,
    private val publicAccountBlocksObserver: ((String) -> Flow<PublicAccountBlocksSnapshot>)? = null,
    private val publicFollowingMutation: (suspend (String, Boolean, String) -> Result<Unit>)? = null
) : ViewModel() {

    private companion object {
        const val PERSONAL_SCOPE_SENTINEL = "__personal_no_group__"
    }

    private fun dateOffsetIso(daysOffset: Int): String {
        val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, daysOffset) }
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
    }

    // --- Two Worlds Switcher State ---
    val currentWorld = MutableStateFlow(AppWorld.WORLD_1_SOCIAL)
    val world1Tab = MutableStateFlow("profile") // "profile", "feed", "group_feed", "outings", "map", "chat", "games"
    val world2ActiveTab = MutableStateFlow("library")
    val showSettingsModal = MutableStateFlow(false)
    val showSocialAgentModal = MutableStateFlow(false)
    val showCameraStoriesModal = MutableStateFlow(false)
    val showOutingHistoryModal = MutableStateFlow(false)
    val defaultCurrency = MutableStateFlow("€")
    val notificationsEnabled = MutableStateFlow(true)
    val soundEffectsEnabled = MutableStateFlow(true)

    // --- Theme State (Persisted via DataStore) ---
    val themeMode = MutableStateFlow(ThemeMode.SOCIAL_CLARO)

    // --- Auth & Cloud Session State ---
    val currentUserId = MutableStateFlow<String?>(null)
    val isUserLoggedIn = MutableStateFlow(false)
    val userEmail = MutableStateFlow("")
    val authStatusMessage = MutableStateFlow<String?>(null)
    val activeSocialGroup = MutableStateFlow<SocialGroup?>(null)
    val activeGroupMembers = MutableStateFlow<List<GroupMember>>(emptyList())
    val activeGroupInvites = MutableStateFlow<List<GroupInvite>>(emptyList())
    val groupOutingRsvpState = MutableStateFlow<CloudLoadState>(CloudLoadState.GuestDemo)
    val groupOutingRsvpResponsesState = MutableStateFlow<List<OutingRsvp>>(emptyList())
    val groupFeedState = MutableStateFlow(GroupFeedState())
    val groupPostEditState = MutableStateFlow(GroupPostEditState())
    val publicProfile = MutableStateFlow<PublicProfile?>(null)
    val publicProfileActionMessage = MutableStateFlow<String?>(null)
    val isUpdatingPublicProfile = MutableStateFlow(false)
    val followingEntries = MutableStateFlow<List<FollowingEntry>>(emptyList())
    val publicFeedState = MutableStateFlow(PublicFeedState())
    val publicStorySharesState = MutableStateFlow(PublicStorySharesState())
    val publicFeedPreferencesState = MutableStateFlow(PublicFeedPreferencesState())
    val publicAccountBlocksState = MutableStateFlow(PublicAccountBlocksState())
    val publicPostEditState = MutableStateFlow(PublicPostEditState())
    val publicPostLikeStates = MutableStateFlow<Map<String, PublicPostLikeState>>(emptyMap())
    val publicPostSaveStates = MutableStateFlow<Map<String, PublicPostSaveState>>(emptyMap())
    val savedPostsState = MutableStateFlow(SavedPostsState())
    val publicPostCommentsStates = MutableStateFlow<Map<String, PublicPostCommentsState>>(emptyMap())
    val publicContentReportState = MutableStateFlow(PublicContentReportState())
    val publicAccountReportState = MutableStateFlow(PublicAccountReportState())
    val ownSocialDataExportState = MutableStateFlow(OwnSocialDataExportUiState())
    val publicProfileSearchState = MutableStateFlow(PublicProfileSearchState())
    val publicProfileDetailState = MutableStateFlow(PublicProfileDetailState())
    val publicSocialActivityState = MutableStateFlow(PublicSocialActivityState())
    val groupPostCommentsStates = MutableStateFlow<Map<String, GroupPostCommentsState>>(emptyMap())
    val currentGroupRole = MutableStateFlow<GroupRole?>(null)
    val inviteActionFeedback = MutableStateFlow<String?>(null)
    val isInviteActionBusy = MutableStateFlow(false)
    val socialSyncState = MutableStateFlow(SocialSyncSnapshot.forGuestDemo())

    private var currentAuthDisplayName: String? = null
    private var currentAuthPhotoUrl: String? = null
    private var profileJob: Job? = null
    private var groupJob: Job? = null
    private var membersJob: Job? = null
    private var invitesJob: Job? = null
    private var outingsJob: Job? = null
    private var groupOutingRsvpsJob: Job? = null
    private var chatJob: Job? = null
    private var storiesJob: Job? = null
    private var groupFeedJob: Job? = null
    private var groupFeedLoadMoreJob: Job? = null
    private var publicProfileJob: Job? = null
    private var followingJob: Job? = null
    private var publicFeedJob: Job? = null
    private var publicStorySharesJob: Job? = null
    private var publicStorySharesExpiryJob: Job? = null
    private var publicStorySharesSessionGeneration = 0L
    private var publicStorySharesObservedAuthors: List<String>? = null
    private var publicProfileSearchJob: Job? = null
    private var publicProfileDetailJob: Job? = null
    private var publicProfileDetailSessionGeneration = 0L
    private var publicSocialActivityObserverJob: Job? = null
    private var publicSocialActivityLoadMoreJob: Job? = null
    private var publicSocialActivitySessionGeneration = 0L
    private var publicSocialActivityRecentItems: List<PublicSocialActivity> = emptyList()
    private var publicSocialActivityOlderItems: List<PublicSocialActivity> = emptyList()
    private var publicSocialActivityHasStartedPagination = false
    private val publicSocialActivityMutationJobs = mutableSetOf<Job>()
    private val publicSocialActionJobs = mutableSetOf<Job>()
    private val publicFollowingActionJobs = mutableSetOf<Job>()
    private var followingObserverGeneration = 0L
    private var followingActionSessionGeneration = 0L
    private var nextFollowingActionGeneration = 0L
    private data class PublicFollowingActionOwnership(
        val uid: String,
        val sessionGeneration: Long,
        val actionGeneration: Long,
        val observerGeneration: Long
    )
    private val publicFollowingActionOwnership = mutableMapOf<String, PublicFollowingActionOwnership>()
    private val publicPostLikeJobs = mutableMapOf<String, Job>()
    private var publicPostLikeSessionGeneration = 0L
    private val publicPostSaveJobs = mutableMapOf<String, Job>()
    private var publicPostSaveSessionGeneration = 0L
    private var savedPostsObserverJob: Job? = null
    private var savedPostsAccessObserverJob: Job? = null
    private var savedPostsLoadMoreJob: Job? = null
    private val savedPostsActionJobs = mutableSetOf<Job>()
    private var savedPostsLifecycleGeneration = 0L
    private var savedPostsObservedScope: String? = null
    private var savedPostsAccessSessionGeneration = 0L
    private var savedPostsAccessObserverGeneration = 0L
    private var savedPostsAccessObservedScope: String? = null
    private var savedPostsAccessObservedUserId: String? = null
    private var savedPostsAccessObservedAuthors: Set<String> = emptySet()
    private val savedPostsKnownAuthorsByPostId = mutableMapOf<String, String>()
    private var savedPostsAccessStatesByAuthor: Map<String, PublicAuthorAccessSnapshot> = emptyMap()
    private val savedPostsAccessUnavailableAuthors = mutableSetOf<String>()
    private var savedPostsRecentPageIds: List<String> = emptyList()
    private var savedPostsHasLoadedOlderPage = false
    private var publicPostCommentsObserverJob: Job? = null
    private var publicPostCommentsLoadMoreJob: Job? = null
    private val publicPostCommentsMutationJobs = mutableSetOf<Job>()
    private var publicPostCommentsObservedScope: String? = null
    private var publicPostCommentsSessionGeneration = 0L
    private var publicPostCommentsAccessObserverJob: Job? = null
    private var publicPostCommentsAccessRecoveryJob: Job? = null
    private var publicPostCommentsAccessObserverGeneration = 0L
    private var publicPostCommentsAccessObservedScope: String? = null
    private var publicPostCommentsAccessObservedAuthors: Set<String> = emptySet()
    private var publicPostCommentsAccessStatesByAuthor: Map<String, PublicAuthorAccessSnapshot> = emptyMap()
    private val publicPostCommentsAccessUnavailableAuthors = mutableSetOf<String>()
    private var publicPostCommentsActiveParent: PublicPostComment? = null
    private var publicPostCommentsOlderCursor: PublicPostCommentCursor? = null
    private var publicPostCommentsRecent: List<PublicPostComment> = emptyList()
    private var publicPostCommentsOlder: List<PublicPostComment> = emptyList()
    private var publicPostCommentsHasStartedPagination = false
    private var publicContentReportSessionGeneration = 0L
    private var publicAccountReportSessionGeneration = 0L
    private var ownSocialDataExportJob: Job? = null
    private var publicPostEditSessionGeneration = 0L
    private var publicFeedObservedAuthors: List<String>? = null
    private var publicFeedObserverGeneration = 0L
    private var publicFeedPreferencesSessionGeneration = 0L
    private var publicAccountBlocksSessionGeneration = 0L
    private var publicAccountBlocksContentGeneration = 0L
    private var publicAccountBlocksLastIdsForSession: Set<String>? = null
    private var publicFeedCandidateSnapshot: List<PublicPost> = emptyList()
    private var publicFeedLatestSnapshot: List<PublicPost> = emptyList()
    private var publicFeedVisiblePostCount = 0
    private var publicFeedHasStartedPagination = false
    private var publicFeedAdoptNextSnapshotOnCollect = false
    private val publicFeedLocallyDeletedPostIds = mutableSetOf<String>()
    private val groupPostLikeJobs = mutableMapOf<String, Job>()
    private var groupPostCommentsObserverJob: Job? = null
    private var groupPostCommentsLoadMoreJob: Job? = null
    private val groupPostCommentsMutationJobs = mutableSetOf<Job>()
    private var groupPostCommentsObservedScope: String? = null
    private var groupPostCommentsOlderCursor: GroupPostCommentCursor? = null
    private var groupPostCommentsRecent: List<GroupPostComment> = emptyList()
    private var groupPostCommentsOlder: List<GroupPostComment> = emptyList()
    private var groupPostCommentsHasStartedPagination = false
    private var groupFeedObservedScope: String? = null
    private var groupPostEditSessionGeneration = 0L
    private var groupFeedRecentPosts: List<GroupPost> = emptyList()
    private var groupFeedOlderPosts: List<GroupPost> = emptyList()
    private var groupFeedRecentPageIds: List<String> = emptyList()
    private var groupFeedOlderCursor: GroupPostCursor? = null
    private var groupFeedHasStartedPagination = false
    private var groupOutingRsvpObservedScope: String? = null
    private var groupOutingRsvpCachedScope: String? = null
    private var observedGroupId: String? = null
    private var groupOutingsBase: List<Outing> = emptyList()
    private var groupOutingRsvpResponses: List<OutingRsvp> = emptyList()

    private val authStateListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
        val user = firebaseAuth.currentUser
        if (user != null) {
            val isSameActiveRealSession =
                currentUserId.value == user.uid && socialSyncState.value.origin == DataOrigin.CLOUD_REAL
            currentUserId.value = user.uid
            isUserLoggedIn.value = true
            userEmail.value = user.email ?: ""
            currentAuthDisplayName = user.displayName
            currentAuthPhotoUrl = user.photoUrl?.toString()
            if (!isSameActiveRealSession) {
                clearOwnSocialDataExportState()
                followingActionSessionGeneration++
                publicFollowingActionOwnership.clear()
                onAuthenticatedSessionStarted(
                    uid = user.uid,
                    displayName = user.displayName,
                    email = user.email,
                    photoUrl = user.photoUrl?.toString()
                )
            }
        } else {
            clearOwnSocialDataExportState()
            val wasAuthenticated = isUserLoggedIn.value ||
                currentUserId.value != null ||
                socialSyncState.value.origin == DataOrigin.CLOUD_REAL
            currentUserId.value = null
            isUserLoggedIn.value = false
            userEmail.value = ""
            currentAuthDisplayName = null
            currentAuthPhotoUrl = null
            if (wasAuthenticated) {
                followingActionSessionGeneration++
                publicFollowingActionOwnership.clear()
                enterGuestDemoMode()
            } else {
                stopCloudObservers()
                activeSocialGroup.value = null
                observedGroupId = null
                socialSyncState.value = SocialSyncSnapshot.forGuestDemo()
            }
        }
    }

    // --- World 1: User Profile, Tastes/Curiosities & Group ---
    private val defaultGuestProfile = UserProfile(
        userId = "local_user",
        username = "alex_salidas",
        bio = "Organizando planes, rutas y encuentros con el grupo.",
        avatarUrl = "avatar_obsidian",
        curiosities = listOf(
            "Cocina artesanal",
            "Senderismo de montaña",
            "Bolera y ocio nocturno",
            "Fotografía urbana",
            "Juegos de mesa"
        ),
        groupId = "QUEDA-2026",
        groupInviteCode = "QUEDA-2026",
        groupName = "Los Inseparables",
        gamesHighScore = 340L
    )

    val userProfile = MutableStateFlow(defaultGuestProfile)

    private val defaultGuestMembers = listOf(
        "Alex (Tú)",
        "Sofía",
        "Mateo",
        "Valeria",
        "Lucas",
        "Elena"
    )
    val groupMembers = MutableStateFlow(defaultGuestMembers)

    // --- World 1: Outings (Salidas y Quedadas) with dynamic dates relative to today ---
    private val defaultOutings = listOf(
        Outing(
            id = "outing_upcoming_confirmed",
            ownerId = "local_user",
            groupId = "QUEDA-2026",
            title = "Cena & Noche de Bolera",
            location = "Ozone Bowling & Burger Plaza",
            meetingPoint = "Fuente de la Plaza Mayor (Entrada Norte)",
            dateIso = dateOffsetIso(2),
            time = "20:30",
            status = OutingStatus.CONFIRMED.name,
            budgetPerPerson = "18 €",
            kitItems = "Calcetines para bolera, carnet joven y batería portátil",
            additionalInfo = "Reserva confirmada para la pista 4. Se recomienda llegar 10 minutos antes.",
            placePhotoUrl = "preset_bowling",
            destLat = 40.4168,
            destLng = -3.7038,
            meetLat = 40.4155,
            meetLng = -3.7074,
            rsvpYesCount = 5L,
            rsvpMaybeCount = 1L,
            rsvpNoCount = 0L,
            myRsvp = RsvpChoice.YES.name,
            albumPhotos = listOf("memory_bowling_1", "memory_burger_2", "memory_selfie_3")
        ),
        Outing(
            id = "outing_upcoming_planned",
            ownerId = "local_user",
            groupId = "QUEDA-2026",
            title = "Ruta de Senderismo y Picnic",
            location = "Mirador del Valle Verde",
            meetingPoint = "Estación Central - Andén 2",
            dateIso = dateOffsetIso(6),
            time = "09:30",
            status = OutingStatus.PLANNED.name,
            budgetPerPerson = "12 €",
            kitItems = "Mochila, 1.5L de agua, gorra, bocadillo y manta de picnic",
            additionalInfo = "Pendiente de confirmar según la previsión meteorológica del jueves.",
            placePhotoUrl = "preset_mountain",
            destLat = 40.4240,
            destLng = -3.6880,
            meetLat = 40.4205,
            meetLng = -3.6930,
            rsvpYesCount = 3L,
            rsvpMaybeCount = 2L,
            rsvpNoCount = 0L,
            myRsvp = RsvpChoice.MAYBE.name,
            albumPhotos = listOf("memory_hiking_1")
        ),
        Outing(
            id = "outing_upcoming_cancelled",
            ownerId = "local_user",
            groupId = "QUEDA-2026",
            title = "Cine al Aire Libre",
            location = "Terraza Parque del Sur",
            meetingPoint = "Puerta de Alcalá",
            dateIso = dateOffsetIso(11),
            time = "21:00",
            status = OutingStatus.CANCELLED.name,
            budgetPerPerson = "10 €",
            kitItems = "Chaqueta abrigada",
            additionalInfo = "Cancelada por aviso de lluvia intensa. Se reprogramará el próximo mes.",
            placePhotoUrl = "preset_cinema",
            destLat = 40.4110,
            destLng = -3.6980,
            meetLat = 40.4199,
            meetLng = -3.6887,
            rsvpYesCount = 1L,
            rsvpMaybeCount = 0L,
            rsvpNoCount = 4L,
            myRsvp = RsvpChoice.NO.name,
            albumPhotos = emptyList()
        ),
        Outing(
            id = "outing_upcoming_escape",
            ownerId = "local_user",
            groupId = "QUEDA-2026",
            title = "Tarde de Escape Room",
            location = "Enigma Escape Center",
            meetingPoint = "Cafetería Sol (Esquina Reloj)",
            dateIso = dateOffsetIso(16),
            time = "18:00",
            status = OutingStatus.CONFIRMED.name,
            budgetPerPerson = "22 €",
            kitItems = "Ropa cómoda",
            additionalInfo = "Nivel difícil: El Misterio del Faraón (60 minutos).",
            placePhotoUrl = "preset_escape",
            destLat = 40.4215,
            destLng = -3.7055,
            meetLat = 40.4170,
            meetLng = -3.7035,
            rsvpYesCount = 6L,
            rsvpMaybeCount = 0L,
            rsvpNoCount = 0L,
            myRsvp = RsvpChoice.YES.name,
            albumPhotos = listOf("memory_escape_1", "memory_icecream_2")
        ),
        Outing(
            id = "outing_history_past",
            ownerId = "local_user",
            groupId = "QUEDA-2026",
            title = "Encuentro en el Lago",
            location = "Lago Azul Club",
            meetingPoint = "Parking Norte",
            dateIso = dateOffsetIso(-45),
            time = "13:00",
            status = OutingStatus.CONFIRMED.name,
            budgetPerPerson = "25 €",
            kitItems = "Toalla y protector solar",
            additionalInfo = "Jornada completa de verano con todo el grupo.",
            placePhotoUrl = "preset_beach",
            destLat = 40.4085,
            destLng = -3.7120,
            meetLat = 40.4100,
            meetLng = -3.7100,
            rsvpYesCount = 6L,
            rsvpMaybeCount = 0L,
            rsvpNoCount = 0L,
            myRsvp = RsvpChoice.YES.name,
            albumPhotos = listOf("memory_bbq_1", "memory_lake_2")
        )
    )

    val outings = MutableStateFlow<List<Outing>>(defaultOutings)
    val selectedOutingForDetail = MutableStateFlow<Outing?>(null)

    // --- World 1: Group Social Chat Messages (Guest Mode Demo) ---
    private val defaultGroupChat = listOf(
        GroupChatMessage(
            id = "msg_1",
            senderId = "sofia_1",
            senderName = "Sofía",
            groupId = "QUEDA-2026",
            text = "Ya dejé confirmada la Cena y Noche de Bolera en el calendario del grupo.",
            messageType = "TEXT",
            reactions = listOf("👍")
        ),
        GroupChatMessage(
            id = "msg_2",
            senderId = "mateo_2",
            senderName = "Mateo",
            groupId = "QUEDA-2026",
            text = "Nota de voz (0:08)",
            messageType = "VOICE",
            audioDurationSec = 8L,
            transcription = "Perfecto, yo llevo batería portátil y nos vemos en el punto de encuentro a las 20:30.",
            reactions = listOf("👍")
        ),
        GroupChatMessage(
            id = "msg_3",
            senderId = "valeria_3",
            senderName = "Valeria",
            groupId = "QUEDA-2026",
            text = "He compartido la ficha actualizada de nuestra próxima salida.",
            messageType = "OUTING_SHARE",
            sharedOutingId = "outing_upcoming_confirmed",
            sharedOutingTitle = "Cena & Noche de Bolera (${dateOffsetIso(2)} • 18 €)",
            reactions = emptyList()
        )
    )
    val groupChatMessages = MutableStateFlow<List<GroupChatMessage>>(defaultGroupChat)

    // --- World 1: Instantáneas (Stories) (Guest Mode Demo) ---
    private val defaultStories = listOf(
        OutingStory(
            id = "story_1",
            authorId = "valeria_3",
            authorName = "Valeria",
            groupId = "QUEDA-2026",
            caption = "Preparando la noche de bolera con el equipo.",
            filterStyle = "OBSIDIAN",
            mediaUri = "story_bowling_neon",
            outingTitle = "Cena & Noche de Bolera",
            likesCount = 14L
        ),
        OutingStory(
            id = "story_2",
            authorId = "sofia_1",
            authorName = "Sofía",
            groupId = "QUEDA-2026",
            caption = "Vistas del Mirador para la ruta del sábado.",
            filterStyle = "WARM_GOLD",
            mediaUri = "story_mountain_sunset",
            outingTitle = "Ruta de Senderismo y Picnic",
            likesCount = 9L
        ),
        OutingStory(
            id = "story_3",
            authorId = "mateo_2",
            authorName = "Mateo",
            groupId = "QUEDA-2026",
            caption = "Listos para el Escape Room del fin de semana.",
            filterStyle = "FOREST",
            mediaUri = "story_pizza_party",
            outingTitle = "Tarde de Escape Room",
            likesCount = 19L
        )
    )
    val stories = MutableStateFlow<List<OutingStory>>(defaultStories)

    // --- World 1: Agentic AI Assistant Chat ---
    val socialAgentMessages = MutableStateFlow<List<ChatMessage>>(
        listOf(
            ChatMessage(
                "ai",
                "Soy tu asistente de Adora. Puedo crear salidas en el calendario y mapa, actualizar su estado, confirmar tu asistencia o preparar el kit del grupo. ¿Qué necesitas organizar?"
            )
        )
    )
    val isSocialAgentBusy = MutableStateFlow(false)

    // --- World 2: Bible & Spiritual Study State ---
    val searchTerm = MutableStateFlow("")
    val activeCategory = MutableStateFlow("Todos")

    val favoriteVerses: StateFlow<List<FavoriteVerse>> = repository.allFavoriteVerses
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentChapters: StateFlow<List<RecentChapter>> = repository.recentChapters
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val studyEvents: StateFlow<List<StudyEvent>> = repository.studyEvents
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val sectionsState: StateFlow<List<BibleSection>> = combine(
        repository.allSections,
        searchTerm,
        activeCategory
    ) { sections, query, cat ->
        sections.filter { section ->
            val matchesCategory = cat == "Todos" || section.category.equals(cat, ignoreCase = true)
            val matchesSearch = query.isEmpty() ||
                section.title.contains(query, ignoreCase = true) ||
                section.content.contains(query, ignoreCase = true) ||
                section.contentNTV.contains(query, ignoreCase = true) ||
                section.contentNVI.contains(query, ignoreCase = true) ||
                section.contentTLA.contains(query, ignoreCase = true) ||
                section.passageReference.contains(query, ignoreCase = true)
            matchesCategory && matchesSearch
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allSectionsUnfiltered: StateFlow<List<BibleSection>> = repository.allSections
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val selectedSection = MutableStateFlow<BibleSection?>(null)
    val textSizeSp = MutableStateFlow(18f)
    val textPaddingDp = MutableStateFlow(16f)
    val studyPoints = MutableStateFlow(repository.getStudyPoints())
    val streakDays = MutableStateFlow(repository.getStreakDays())
    val unlockedAchievements = MutableStateFlow<List<String>>(emptyList())
    val analyticsEnabled = MutableStateFlow(repository.isAnalyticsEnabled())
    val bibleVersion = MutableStateFlow("RVR1960")

    val chatMessages = MutableStateFlow<List<ChatMessage>>(
        listOf(
            ChatMessage(
                "saulo",
                "Bienvenido al Mundo Bíblico de estudio y reflexión espiritual. Pregúntame sobre cualquier pasaje, pídemelo en el lector o agenda una sesión de estudio."
            )
        )
    )
    val isGeneratingResponse = MutableStateFlow(false)

    private val triviaPool = listOf(
        TriviaQuestion(
            id = 1,
            question = "¿Quién fue el primer hombre creado según el libro de Génesis?",
            options = listOf("Abraham", "Adán", "Noé"),
            correctIndex = 1,
            explanation = "¡Exacto! Según Génesis 2:7, Dios formó a Adán del polvo de la tierra."
        ),
        TriviaQuestion(
            id = 2,
            question = "¿Qué turno sacerdotal pertenecía a Hupa según la división de suertes en 1 Crónicas 24?",
            options = listOf("El décimo turno", "El decimatercer turno", "El decimoquinto turno"),
            correctIndex = 1,
            explanation = "¡Exacto! Según 1 Crónicas 24:13, la decimatercera suerte tocó a Hupa, y la decimacuarta a Jesebeab."
        ),
        TriviaQuestion(
            id = 3,
            question = "¿De qué metal estaba recubierta la rejilla del altar de las ofrendas del Tabernáculo?",
            options = listOf("Oro de Ofir", "Plata purificada", "Bronce sacrificado"),
            correctIndex = 2,
            explanation = "¡Correcto! En Éxodo 35, se detalla que la rejilla del altar de las ofrendas quemadas estaba elaborada en bronce."
        ),
        TriviaQuestion(
            id = 4,
            question = "En cuanto a la Ley y el celo religioso pre-conversión, ¿cómo se describía a sí mismo Saulo de Tarso?",
            options = listOf("Fariseo de celo intachable y perseguidor", "Un líder saduceo conciliador", "Escriba humilde del desierto"),
            correctIndex = 0,
            explanation = "¡Preciso! En Filipenses 3, declara: «en cuanto al celo, perseguidor de la iglesia; en cuanto a la justicia que la Ley exige, intachable»."
        ),
        TriviaQuestion(
            id = 5,
            question = "¿Cuál es el último libro de la Biblia?",
            options = listOf("Apocalipsis", "Judas", "Malaquías"),
            correctIndex = 0,
            explanation = "¡Correcto! Apocalipsis es el último libro y trata sobre las revelaciones proféticas."
        ),
        TriviaQuestion(
            id = 6,
            question = "¿En qué camino tuvo Saulo de Tarso su encuentro transformador con Jesús?",
            options = listOf("Camino a Jericó", "Camino a Damasco", "Camino a Emaús"),
            correctIndex = 1,
            explanation = "¡Exacto! En Hechos 9, Saulo iba camino a Damasco cuando una luz del cielo lo rodeó."
        ),
        TriviaQuestion(
            id = 7,
            question = "¿Qué salmo comienza con «Jehová es mi pastor; nada me faltará»?",
            options = listOf("Salmo 23", "Salmo 91", "Salmo 119"),
            correctIndex = 0,
            explanation = "¡Así es! El Salmo 23 de David es uno de los cantos de confianza más conocidos de las Escrituras."
        )
    )

    val currentTrivia = MutableStateFlow(triviaPool[0])
    val triviaAnsweredStatus = MutableStateFlow<Int?>(null)

    private val generativeModel by lazy {
        Firebase.ai.generativeModel(GeminiClient.MODEL_NAME)
    }

    var chapterExplanation = MutableStateFlow<String?>(null)
    var isGeneratingExplanation = MutableStateFlow(false)
    var rawChapterExplanation = MutableStateFlow<String?>(null)
    var isGeneratingRawExplanation = MutableStateFlow(false)

    init {
        updateAchievements()
        // Restore persisted user preferences from DataStore
        viewModelScope.launch {
            repository.preferences.settingsFlow
                .catch { e -> Log.w("MainViewModel", "Preferences flow error: ${e.message}") }
                .collect { prefs ->
                    themeMode.value = prefs.themeMode
                    defaultCurrency.value = prefs.defaultCurrency
                    notificationsEnabled.value = prefs.notificationsEnabled
                    soundEffectsEnabled.value = prefs.soundEffectsEnabled
                    textSizeSp.value = prefs.textSizeSp
                    textPaddingDp.value = prefs.textPaddingDp
                    bibleVersion.value = prefs.bibleVersion
                    world2ActiveTab.value = prefs.world2ActiveTab
                }
        }
        try {
            if (repository.isFirebaseAvailable) {
                FirebaseAuth.getInstance().addAuthStateListener(authStateListener)
            }
        } catch (e: Exception) {
            Log.w("MainViewModel", "FirebaseAuth listener registration skipped: ${e.message}")
        }
    }

    override fun onCleared() {
        super.onCleared()
        try {
            if (repository.isFirebaseAvailable) {
                FirebaseAuth.getInstance().removeAuthStateListener(authStateListener)
            }
        } catch (_: Exception) {
        }
        stopCloudObservers()
    }

    fun playFeedbackSound(success: Boolean = true) {
        if (success) {
            SoundEffectsHelper.playSuccess(soundEffectsEnabled.value)
        } else {
            SoundEffectsHelper.playTap(soundEffectsEnabled.value)
        }
    }

    // --- Session Mode Transitions (Guest Demo vs. Authenticated Cloud Real) ---
    private fun onAuthenticatedSessionStarted(
        uid: String,
        displayName: String?,
        email: String?,
        photoUrl: String?
    ) {
        stopCloudObservers()
        observedGroupId = null
        groupOutingRsvpState.value = CloudLoadState.Loading
        activeSocialGroup.value = null
        activeGroupMembers.value = emptyList()
        activeGroupInvites.value = emptyList()
        currentGroupRole.value = null
        inviteActionFeedback.value = null
        isInviteActionBusy.value = false
        selectedOutingForDetail.value = null
        outings.value = emptyList()

        // Immediately discard all Guest Demo data so fictional items are never shown or written as real.
        userProfile.value = SocialSessionPolicy.buildCleanRealUserProfile(
            uid = uid,
            displayName = displayName,
            email = email,
            photoUrl = photoUrl
        )
        groupMembers.value = emptyList()
        outings.value = emptyList()
        groupChatMessages.value = emptyList()
        stories.value = emptyList()
        socialSyncState.value = SocialSyncSnapshot.forRealUserLoading()

        startCloudObservers(uid)
        startPublicSocialActivityObserver(uid)
    }

    private fun enterGuestDemoMode() {
        stopCloudObservers()
        activeSocialGroup.value = null
        activeGroupMembers.value = emptyList()
        activeGroupInvites.value = emptyList()
        currentGroupRole.value = GroupRole.OWNER
        inviteActionFeedback.value = null
        isInviteActionBusy.value = false
        observedGroupId = null
        selectedOutingForDetail.value = null
        groupOutingRsvpState.value = CloudLoadState.GuestDemo
        userProfile.value = defaultGuestProfile
        groupMembers.value = defaultGuestMembers
        outings.value = defaultOutings
        groupChatMessages.value = defaultGroupChat
        stories.value = defaultStories
        socialSyncState.value = SocialSyncSnapshot.forGuestDemo()
    }

    fun refreshCloudData() {
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid == null || repo == null) {
            authStatusMessage.value = "Inicia sesión con Google para cargar tus datos en la nube"
            return
        }
        observedGroupId = null
        socialSyncState.value = SocialSyncSnapshot.forRealUserLoading()
        authStatusMessage.value = "Actualizando datos desde Firebase…"
        startCloudObservers(uid)
    }

    // --- Cloud Realtime Observers (Read-Only on Sign-In, Zero Fictional Auto-Seeding) ---
    private fun startCloudObservers(uid: String) {
        val repo = socialRepository
        groupOutingRsvpState.value = CloudLoadState.Loading
        if (repo == null) {
            val unavailableErr = CloudLoadState.Error(
                message = "Firebase Firestore no está inicializado en esta compilación.",
                hasCachedRealData = false
            )
            socialSyncState.value = SocialSyncSnapshot(
                origin = DataOrigin.CLOUD_REAL,
                profileState = unavailableErr,
                groupState = unavailableErr,
                outingsState = unavailableErr,
                chatState = unavailableErr,
                storiesState = unavailableErr
            )
            groupOutingRsvpState.value = unavailableErr
            return
        }
        stopCloudObservers(preserveFollowingActions = true)

        startPublicSocialObservers(uid)

        profileJob = viewModelScope.launch {
            repo.observeUserProfile(uid)
                .catch { e ->
                    Log.w("MainViewModel", "Profile observer error: ${e.message}")
                    val err = SocialSessionPolicy.resolveErrorState(
                        scopeLabel = "tu perfil",
                        throwable = e,
                        currentOrigin = socialSyncState.value.origin,
                        currentItemCount = 0
                    )
                    val cur = socialSyncState.value
                    socialSyncState.value = cur.copy(
                        origin = DataOrigin.CLOUD_REAL,
                        profileState = err,
                        groupState = if (cur.groupState is CloudLoadState.Loading) err else cur.groupState,
                        outingsState = if (cur.outingsState is CloudLoadState.Loading) {
                            CloudLoadState.Error(err.message, hasCachedRealData = outings.value.isNotEmpty())
                        } else cur.outingsState,
                        chatState = if (cur.chatState is CloudLoadState.Loading) {
                            CloudLoadState.Error(err.message, hasCachedRealData = groupChatMessages.value.isNotEmpty())
                        } else cur.chatState,
                        storiesState = if (cur.storiesState is CloudLoadState.Loading) {
                            CloudLoadState.Error(err.message, hasCachedRealData = stories.value.isNotEmpty())
                        } else cur.storiesState
                    )
                    if (groupOutingRsvpState.value is CloudLoadState.Loading) {
                        groupOutingRsvpState.value = CloudLoadState.Error(
                            message = err.message,
                            hasCachedRealData = false
                        )
                    }
                    authStatusMessage.value = err.message
                }
                .collect { remoteProfile ->
                    val (resolvedProfile, _) = SocialSessionPolicy.resolveProfileOnCloudEmit(
                        remoteProfile = remoteProfile,
                        uid = uid,
                        displayName = currentAuthDisplayName,
                        email = userEmail.value,
                        photoUrl = currentAuthPhotoUrl
                    )
                    userProfile.value = resolvedProfile
                    socialSyncState.value = socialSyncState.value.copy(
                        origin = DataOrigin.CLOUD_REAL,
                        profileState = CloudLoadState.Loaded
                    )

                    val targetGroup = SocialSessionPolicy.resolveTargetGroupId(resolvedProfile)
                    if (targetGroup.isNotBlank()) {
                        if (observedGroupId != targetGroup) {
                            startGroupScopedObservers(uid, targetGroup, resolvedProfile)
                        }
                    } else {
                        if (observedGroupId != PERSONAL_SCOPE_SENTINEL) {
                            startPersonalScopedObservers(uid)
                        }
                    }
                }
        }
    }

    private fun startPersonalScopedObservers(uid: String) {
        val repo = socialRepository ?: return
        clearGroupPostEditState()
        resetGroupOutingRsvpObserver()
        groupOutingRsvpState.value = CloudLoadState.Loaded
        observedGroupId = PERSONAL_SCOPE_SENTINEL
        groupJob?.cancel()
        membersJob?.cancel()
        invitesJob?.cancel()
        outingsJob?.cancel()
        chatJob?.cancel()
        storiesJob?.cancel()
        groupFeedJob?.cancel()
        groupJob = null
        membersJob = null
        invitesJob = null
        groupFeedJob = null
        groupFeedObservedScope = null
        clearGroupFeedPagination()
        groupFeedState.value = GroupFeedState(status = GroupFeedStatus.SIGNED_OUT)

        activeSocialGroup.value = null
        activeGroupMembers.value = emptyList()
        activeGroupInvites.value = emptyList()
        currentGroupRole.value = null
        groupMembers.value = emptyList()
        outings.value = emptyList()
        selectedOutingForDetail.value = null
        socialSyncState.value = socialSyncState.value.copy(
            origin = DataOrigin.CLOUD_REAL,
            groupState = CloudLoadState.Loaded,
            outingsState = CloudLoadState.Loading,
            chatState = CloudLoadState.Loading,
            storiesState = CloudLoadState.Loading
        )

        outingsJob = viewModelScope.launch {
            repo.observeOutings(uid)
                .catch { e ->
                    Log.w("MainViewModel", "Personal outings observer error: ${e.message}")
                    val err = SocialSessionPolicy.resolveErrorState(
                        scopeLabel = "tus salidas",
                        throwable = e,
                        currentOrigin = socialSyncState.value.origin,
                        currentItemCount = outings.value.size
                    )
                    socialSyncState.value = socialSyncState.value.copy(outingsState = err)
                    authStatusMessage.value = err.message
                }
                .collect { remoteOutings ->
                    outings.value = remoteOutings
                    socialSyncState.value = socialSyncState.value.copy(outingsState = CloudLoadState.Loaded)
                }
        }

        chatJob = viewModelScope.launch {
            repo.observeChatMessages(uid)
                .catch { e ->
                    Log.w("MainViewModel", "Personal chat observer error: ${e.message}")
                    val err = SocialSessionPolicy.resolveErrorState(
                        scopeLabel = "los mensajes",
                        throwable = e,
                        currentOrigin = socialSyncState.value.origin,
                        currentItemCount = groupChatMessages.value.size
                    )
                    socialSyncState.value = socialSyncState.value.copy(chatState = err)
                }
                .collect { remoteMessages ->
                    groupChatMessages.value = remoteMessages
                    socialSyncState.value = socialSyncState.value.copy(chatState = CloudLoadState.Loaded)
                }
        }

        storiesJob = viewModelScope.launch {
            repo.observeStories(uid)
                .catch { e ->
                    Log.w("MainViewModel", "Personal stories observer error: ${e.message}")
                    val err = SocialSessionPolicy.resolveErrorState(
                        scopeLabel = "las instantáneas",
                        throwable = e,
                        currentOrigin = socialSyncState.value.origin,
                        currentItemCount = stories.value.size
                    )
                    socialSyncState.value = socialSyncState.value.copy(storiesState = err)
                }
                .collect { remoteStories ->
                    stories.value = remoteStories
                    socialSyncState.value = socialSyncState.value.copy(storiesState = CloudLoadState.Loaded)
                }
        }
    }

    private fun startGroupScopedObservers(uid: String, groupId: String, profile: UserProfile) {
        val repo = socialRepository ?: return
        clearGroupPostEditState()
        resetGroupOutingRsvpObserver()
        groupOutingRsvpState.value = CloudLoadState.Loading
        observedGroupId = groupId
        groupJob?.cancel()
        membersJob?.cancel()
        invitesJob?.cancel()
        outingsJob?.cancel()
        chatJob?.cancel()
        storiesJob?.cancel()
        groupFeedJob?.cancel()
        invitesJob = null
        groupFeedJob = null
        groupFeedObservedScope = null
        clearGroupFeedPagination()
        groupFeedState.value = GroupFeedState(status = GroupFeedStatus.LOADING)

        activeSocialGroup.value = null
        activeGroupMembers.value = emptyList()
        activeGroupInvites.value = emptyList()
        currentGroupRole.value = null
        outings.value = emptyList()
        selectedOutingForDetail.value = null

        socialSyncState.value = socialSyncState.value.copy(
            origin = DataOrigin.CLOUD_REAL,
            groupState = CloudLoadState.Loading,
            outingsState = CloudLoadState.Loading,
            chatState = CloudLoadState.Loading,
            storiesState = CloudLoadState.Loading
        )

        groupJob = viewModelScope.launch {
            repo.observeGroup(groupId)
                .catch { e ->
                    Log.w("MainViewModel", "Group observer error: ${e::class.simpleName ?: "Unknown"}")
                    if (isCurrentGroupFeedScope(uid, groupId)) {
                        clearGroupPostEditState()
                        groupFeedJob?.cancel()
                        groupFeedJob = null
                        groupFeedObservedScope = null
                        clearGroupFeedPagination()
                        groupFeedState.value = GroupFeedState(
                            status = GroupFeedStatus.ERROR,
                            message = "No se pudo verificar el acceso al feed del grupo."
                        )
                    }
                        val err = SocialSessionPolicy.resolveErrorState(
                            scopeLabel = "el grupo",
                            throwable = e,
                            currentOrigin = socialSyncState.value.origin,
                            currentItemCount = groupMembers.value.size
                        )
                        socialSyncState.value = socialSyncState.value.copy(groupState = err)
                        failGroupOutingRsvpObserver("No se pudo verificar el acceso al grupo para cargar las respuestas.")
                }
                .collect { remoteGroup ->
                    activeSocialGroup.value = remoteGroup
                    invalidateUnavailableGroupPostEdit()
                    if (remoteGroup != null) {
                        if (remoteGroup.name.isNotBlank() && userProfile.value.groupName != remoteGroup.name) {
                            userProfile.value = userProfile.value.copy(groupName = remoteGroup.name)
                        }
                        refreshDerivedGroupState(uid, remoteGroup, activeGroupMembers.value)
                        ensureGroupOutingRsvpObserver(uid, groupId, remoteGroup)
                        // Reversible self-backfill for ALREADY-EXISTING legacy memberIds members
                        if (remoteGroup.memberIds.contains(uid) &&
                            activeGroupMembers.value.none { it.userId == uid }
                        ) {
                            viewModelScope.launch {
                                repo.backfillLegacyMembershipIfNeeded(
                                    group = remoteGroup,
                                    userId = uid,
                                    displayName = userProfile.value.username.ifBlank { profile.username }
                                )
                            }
                        }
                    } else {
                        groupMembers.value = emptyList()
                        currentGroupRole.value = null
                        activeGroupMembers.value = emptyList()
                        clearGroupPostEditState()
                        failGroupOutingRsvpObserver("No se pudo verificar la generación del grupo para las respuestas.")
                        groupFeedJob?.cancel()
                        groupFeedJob = null
                        groupFeedObservedScope = null
                        clearGroupFeedPagination()
                        groupFeedState.value = GroupFeedState(
                            status = GroupFeedStatus.ERROR,
                            message = "No tienes acceso al feed de este grupo."
                        )
                        ensureInvitesObserver(groupId, canManage = false)
                    }
                    socialSyncState.value = socialSyncState.value.copy(groupState = CloudLoadState.Loaded)
                }
        }

        membersJob = viewModelScope.launch {
            repo.observeGroupMembers(groupId)
                .catch { e ->
                    Log.w("MainViewModel", "Group members observer error: ${e::class.simpleName ?: "Unknown"}")
                    if (isCurrentGroupFeedScope(uid, groupId)) {
                        clearGroupPostEditState()
                        groupFeedJob?.cancel()
                        groupFeedJob = null
                        groupFeedObservedScope = null
                        clearGroupFeedPagination()
                        val message = SocialSessionPolicy.formatLoadErrorMessage(
                            scopeLabel = "la membresía de este grupo",
                            throwable = e
                        )
                        groupFeedState.value = GroupFeedState(
                            status = GroupFeedStatus.ERROR,
                            message = message
                        )
                    }
                    failGroupOutingRsvpObserver("No se pudo verificar tu membresía para responder a las salidas.")
                }
                .collect { v2Members ->
                    activeGroupMembers.value = v2Members
                    invalidateUnavailableGroupPostEdit()
                    refreshDerivedGroupState(uid, activeSocialGroup.value, v2Members)
                    ensureGroupOutingRsvpObserver(uid, groupId, activeSocialGroup.value)
                }
        }

        outingsJob = viewModelScope.launch {
            repo.observeGroupOutings(groupId)
                .catch { e ->
                    Log.w("MainViewModel", "Group outings observer error: ${e.message}")
                    val err = SocialSessionPolicy.resolveErrorState(
                        scopeLabel = "las salidas del grupo",
                        throwable = e,
                        currentOrigin = socialSyncState.value.origin,
                        currentItemCount = outings.value.size
                    )
                    socialSyncState.value = socialSyncState.value.copy(outingsState = err)
                    authStatusMessage.value = err.message
                }
                .collect { remoteOutings ->
                    // Real accounts NEVER auto-seed fictional demo outings into Firestore.
                    groupOutingsBase = remoteOutings
                    applyGroupOutingRsvpOverlay()
                    ensureGroupOutingRsvpObserver(uid, groupId, activeSocialGroup.value)
                    socialSyncState.value = socialSyncState.value.copy(outingsState = CloudLoadState.Loaded)
                }
        }

        chatJob = viewModelScope.launch {
            repo.observeGroupChatMessages(groupId)
                .catch { e ->
                    Log.w("MainViewModel", "Chat observer error: ${e.message}")
                    val err = SocialSessionPolicy.resolveErrorState(
                        scopeLabel = "los mensajes del grupo",
                        throwable = e,
                        currentOrigin = socialSyncState.value.origin,
                        currentItemCount = groupChatMessages.value.size
                    )
                    socialSyncState.value = socialSyncState.value.copy(chatState = err)
                }
                .collect { remoteMessages ->
                    groupChatMessages.value = remoteMessages
                    socialSyncState.value = socialSyncState.value.copy(chatState = CloudLoadState.Loaded)
                }
        }

        storiesJob = viewModelScope.launch {
            repo.observeGroupStories(groupId)
                .catch { e ->
                    Log.w("MainViewModel", "Stories observer error: ${e.message}")
                    val err = SocialSessionPolicy.resolveErrorState(
                        scopeLabel = "las instantáneas del grupo",
                        throwable = e,
                        currentOrigin = socialSyncState.value.origin,
                        currentItemCount = stories.value.size
                    )
                    socialSyncState.value = socialSyncState.value.copy(storiesState = err)
                }
                .collect { remoteStories ->
                    stories.value = remoteStories
                    socialSyncState.value = socialSyncState.value.copy(storiesState = CloudLoadState.Loaded)
                }
        }
    }

    private fun refreshDerivedGroupState(
        uid: String,
        group: SocialGroup?,
        v2Members: List<GroupMember>
    ) {
        val merged = LinkedHashMap<String, Pair<String, GroupRole>>()
        // First add authoritative v2 subcollection members
        v2Members.forEach { member ->
            merged[member.userId] = member.displayName.ifBlank { "Miembro" } to member.groupRole
        }
        // Merge any un-backfilled legacy memberIds so no legacy member disappears during transition
        group?.memberIds?.forEach { legacyUid ->
            if (!merged.containsKey(legacyUid)) {
                val legacyName = group.memberNames[legacyUid]?.ifBlank { "Miembro" } ?: "Miembro"
                val legacyRole = if (group.createdBy == legacyUid) GroupRole.OWNER else GroupRole.MEMBER
                merged[legacyUid] = legacyName to legacyRole
            }
        }

        groupMembers.value = merged.entries.map { (memberUid, pair) ->
            val (name, role) = pair
            val selfSuffix = if (memberUid == uid) " (Tú)" else ""
            val roleSuffix = when (role) {
                GroupRole.OWNER -> " · Propietario"
                GroupRole.ADMIN -> " · Admin"
                GroupRole.MEMBER -> ""
            }
            "$name$selfSuffix$roleSuffix"
        }

        val resolvedRole = merged[uid]?.second
            ?: when {
                group != null && group.createdBy == uid -> GroupRole.OWNER
                else -> null
            }
        currentGroupRole.value = resolvedRole
        val activeGid = group?.id?.ifBlank { observedGroupId.orEmpty() } ?: observedGroupId.orEmpty()
        if (activeGid.isNotBlank() && activeGid != PERSONAL_SCOPE_SENTINEL) {
            ensureInvitesObserver(activeGid, canManage = resolvedRole?.canManageInvites == true)
            ensureGroupFeedObserver(uid, activeGid)
        }
    }

    private fun clearGroupFeedPagination() {
        groupFeedLoadMoreJob?.cancel()
        groupFeedLoadMoreJob = null
        groupPostLikeJobs.values.forEach { it.cancel() }
        groupPostLikeJobs.clear()
        groupPostCommentsObserverJob?.cancel()
        groupPostCommentsObserverJob = null
        groupPostCommentsLoadMoreJob?.cancel()
        groupPostCommentsLoadMoreJob = null
        cancelGroupPostCommentsMutationJobs()
        groupPostCommentsObservedScope = null
        groupPostCommentsOlderCursor = null
        groupPostCommentsRecent = emptyList()
        groupPostCommentsOlder = emptyList()
        groupPostCommentsHasStartedPagination = false
        groupPostCommentsStates.value = emptyMap()
        if (groupFeedState.value.postLikeStates.isNotEmpty()) {
            groupFeedState.value = groupFeedState.value.copy(postLikeStates = emptyMap())
        }
        groupFeedRecentPosts = emptyList()
        groupFeedOlderPosts = emptyList()
        groupFeedRecentPageIds = emptyList()
        groupFeedOlderCursor = null
        groupFeedHasStartedPagination = false
    }

    private fun isCurrentGroupFeedScope(uid: String, groupId: String, generationId: String? = null): Boolean {
        return uid.isNotBlank() && groupId.isNotBlank() &&
            currentUserId.value == uid &&
            socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
            observedGroupId == groupId &&
            (generationId == null || activeSocialGroup.value?.let {
                it.id == groupId && it.generationId == generationId
            } == true)
    }

    private fun ensureGroupFeedObserver(uid: String, groupId: String) {
        val generationId = activeSocialGroup.value
            ?.takeIf { it.id == groupId }
            ?.generationId
            .orEmpty()
        if (!generationId.matches(Regex("^[a-f0-9]{32}$"))) {
            clearGroupPostEditState()
            groupFeedJob?.cancel()
            groupFeedJob = null
            groupFeedObservedScope = null
            clearGroupFeedPagination()
            groupFeedState.value = GroupFeedState(
                status = GroupFeedStatus.ERROR,
                message = "No se pudo verificar la generación del grupo para abrir el feed."
            )
            return
        }
        if (!isCurrentGroupFeedScope(uid, groupId, generationId)) return
        val membership = activeGroupMembers.value.firstOrNull {
            it.userId == uid && it.groupId == groupId && it.groupGenerationId == generationId
        }
        if (membership == null) {
            clearGroupPostEditState()
            groupFeedJob?.cancel()
            groupFeedJob = null
            groupFeedObservedScope = null
            clearGroupFeedPagination()
            groupFeedState.value = GroupFeedState(
                status = GroupFeedStatus.ERROR,
                message = "Tu membresía todavía no está confirmada para este feed privado."
            )
            return
        }

        val scope = "$uid::$groupId::$generationId"
        if (groupFeedObservedScope == scope && groupFeedJob?.isActive == true) return
        val repo = socialRepository ?: run {
            groupFeedState.value = GroupFeedState(
                status = GroupFeedStatus.ERROR,
                message = "Firebase no está disponible en esta compilación."
            )
            return
        }
        groupFeedJob?.cancel()
        clearGroupFeedPagination()
        groupFeedObservedScope = scope
        groupFeedState.value = GroupFeedState(status = GroupFeedStatus.LOADING)
        groupFeedJob = viewModelScope.launch {
            flow { emitAll(repo.observeGroupPosts(groupId, generationId)) }
                .catch { e ->
                    if (!isCurrentGroupFeedScope(uid, groupId, generationId)) return@catch
                    Log.w("MainViewModel", "Group feed observer error: ${e::class.simpleName ?: "Unknown"}")
                    clearGroupPostEditState()
                    groupFeedObservedScope = null
                    clearGroupFeedPagination()
                    groupFeedState.value = GroupFeedState(
                        status = GroupFeedStatus.ERROR,
                        message = "No se pudo cargar el feed privado del grupo. Comprueba tu acceso y vuelve a actualizar."
                    )
                }
                .collect { page ->
                    val stillMember = activeGroupMembers.value.any {
                        it.userId == uid && it.groupId == groupId && it.groupGenerationId == generationId
                    }
                    if (!isCurrentGroupFeedScope(uid, groupId, generationId) || !stillMember) return@collect
                    val currentGenerationPosts = page.posts.filter {
                        it.belongsToGeneration(groupId, generationId)
                    }
                    val currentPageIds = currentGenerationPosts.map { it.id }
                    if (groupFeedHasStartedPagination &&
                        groupFeedRecentPageIds.isNotEmpty() &&
                        currentPageIds != groupFeedRecentPageIds
                    ) {
                        groupFeedState.value = groupFeedState.value.copy(hasNewerPosts = true)
                        return@collect
                    }
                    groupFeedRecentPosts = currentGenerationPosts
                    groupFeedRecentPageIds = currentPageIds
                    if (!groupFeedHasStartedPagination) groupFeedOlderCursor = page.nextCursor
                    val mergedPosts = mergeGroupPostPages(groupFeedRecentPosts, groupFeedOlderPosts)
                    val hasMore = if (groupFeedHasStartedPagination) {
                        groupFeedState.value.hasMore
                    } else {
                        page.hasMore
                    }
                    groupFeedState.value = groupFeedState.value.copy(
                        status = if (mergedPosts.isEmpty()) GroupFeedStatus.EMPTY else GroupFeedStatus.READY,
                        posts = mergedPosts,
                        message = null,
                        hasMore = hasMore
                    )
                    invalidateUnavailableGroupPostEdit()
                }
        }
    }

    private fun ensureInvitesObserver(groupId: String, canManage: Boolean) {
        val repo = socialRepository ?: return
        if (!canManage) {
            invitesJob?.cancel()
            invitesJob = null
            activeGroupInvites.value = emptyList()
            return
        }
        if (invitesJob != null) return
        invitesJob = viewModelScope.launch {
            repo.observeGroupInvites(groupId)
                .catch { e ->
                    Log.w("MainViewModel", "Group invites observer error: ${e.message}")
                }
                .collect { invites ->
                    activeGroupInvites.value = invites
            }
        }
    }

    private fun ensureGroupOutingRsvpObserver(uid: String, groupId: String, group: SocialGroup?) {
        val currentGroup = group?.takeIf { it.id == groupId }
        val generationId = currentGroup?.generationId.orEmpty()
        if (currentGroup == null || !generationId.matches(Regex("^[a-f0-9]{32}$"))) {
            failGroupOutingRsvpObserver(
                "No se puede verificar la generación actual del grupo. Las respuestas requieren una migración segura."
            )
            return
        }
        if (!isCurrentGroupFeedScope(uid, groupId, generationId)) return

        val hasCurrentV2Membership = activeGroupMembers.value.any {
            it.userId == uid && it.groupId == groupId && it.groupGenerationId == generationId
        }
        if (!hasCurrentV2Membership) {
            failGroupOutingRsvpObserver(
                "Tu membresía v2 aún no está verificada. No se mostrarán ni guardarán respuestas hasta confirmar el acceso seguro al grupo."
            )
            return
        }
        val currentMemberIds = activeGroupMembers.value
            .filter { it.groupId == groupId && it.groupGenerationId == generationId }
            .map { it.userId }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()

        val repo = socialRepository ?: run {
            failGroupOutingRsvpObserver("Firebase no está disponible para cargar las respuestas del grupo.")
            return
        }
        val scope = "$uid::$groupId::$generationId::${currentMemberIds.joinToString("|")}"
        if (groupOutingRsvpObservedScope == scope && groupOutingRsvpsJob?.isActive == true) return

        groupOutingRsvpsJob?.cancel()
        groupOutingRsvpObservedScope = scope
        if (groupOutingRsvpCachedScope != scope) {
            groupOutingRsvpResponses = emptyList()
            groupOutingRsvpResponsesState.value = emptyList()
            groupOutingRsvpCachedScope = null
        }
        groupOutingRsvpState.value = CloudLoadState.Loading
        applyGroupOutingRsvpOverlay()
        groupOutingRsvpsJob = viewModelScope.launch {
            repo.observeGroupOutingRsvps(groupId, generationId, currentMemberIds)
                .catch { e ->
                    if (!isCurrentGroupFeedScope(uid, groupId, generationId)) return@catch
                    if (!isCurrentGroupRsvpScope(uid, groupId, generationId)) {
                        failGroupOutingRsvpObserver(
                            "Tu membresía v2 ya no está confirmada; las respuestas se han ocultado."
                        )
                        return@catch
                    }
                    Log.w("MainViewModel", "Group outing RSVP observer error: ${e.message}")
                    val message = SocialSessionPolicy.formatLoadErrorMessage(
                        scopeLabel = "las respuestas de asistencia del grupo",
                        throwable = e
                    )
                    val keepCachedSnapshot = SocialSessionPolicy.shouldRetainCachedGroupRsvpSnapshot(
                        scopeIsStillAuthorized = isCurrentGroupRsvpScope(uid, groupId, generationId),
                        failureIsTransient = isTransientGroupRsvpFailure(e)
                    )
                    if (keepCachedSnapshot) {
                        groupOutingRsvpObservedScope = null
                        groupOutingRsvpState.value = CloudLoadState.Error(
                            message = message,
                            hasCachedRealData = groupOutingRsvpCachedScope == scope
                        )
                    } else {
                        failGroupOutingRsvpObserver(message)
                    }
                }
                .collect { responses ->
                    if (!isCurrentGroupRsvpScope(uid, groupId, generationId)) return@collect
                    groupOutingRsvpResponses = responses
                    groupOutingRsvpResponsesState.value = responses
                    groupOutingRsvpCachedScope = scope
                    groupOutingRsvpState.value = CloudLoadState.Loaded
                    applyGroupOutingRsvpOverlay()
                }
        }
    }

    private fun isCurrentGroupRsvpScope(uid: String, groupId: String, generationId: String): Boolean {
        return isCurrentGroupFeedScope(uid, groupId, generationId) &&
            activeGroupMembers.value.any {
                it.userId == uid && it.groupId == groupId && it.groupGenerationId == generationId
            }
    }

    private fun applyGroupOutingRsvpOverlay() {
        val group = activeSocialGroup.value ?: return
        val groupId = group.id
        val generationId = group.generationId
        if (!generationId.matches(Regex("^[a-f0-9]{32}$"))) return

        val currentMemberIds = activeGroupMembers.value
            .filter { it.groupId == groupId && it.groupGenerationId == generationId }
            .map { it.userId }
            .toSet()
        val responsesByOuting = groupOutingRsvpResponses
            .filter { it.userId in currentMemberIds && it.belongsToCurrentGroup(groupId, generationId) }
            .groupBy { it.outingId }
        val uid = currentUserId.value
        val updated = groupOutingsBase.map { outing ->
            if (outing.groupId != groupId || outing.groupGenerationId != generationId) {
                outing
            } else {
                val responses = responsesByOuting[outing.id].orEmpty()
                outing.copy(
                    rsvpYesCount = responses.count { it.rsvpChoice == RsvpChoice.YES }.toLong(),
                    rsvpMaybeCount = responses.count { it.rsvpChoice == RsvpChoice.MAYBE }.toLong(),
                    rsvpNoCount = responses.count { it.rsvpChoice == RsvpChoice.NO }.toLong(),
                    myRsvp = responses.firstOrNull { it.userId == uid }?.choice ?: RsvpChoice.NONE.name,
                    rsvpByUser = emptyMap()
                )
            }
        }.sortedBy { it.dateIso + " " + it.time }
        outings.value = updated
        selectedOutingForDetail.value = selectedOutingForDetail.value?.let { selected ->
            updated.firstOrNull { it.id == selected.id } ?: selected
        }
    }

    private fun failGroupOutingRsvpObserver(message: String) {
        groupOutingRsvpsJob?.cancel()
        groupOutingRsvpsJob = null
        groupOutingRsvpObservedScope = null
        groupOutingRsvpCachedScope = null
        groupOutingRsvpResponses = emptyList()
        groupOutingRsvpResponsesState.value = emptyList()
        groupOutingRsvpState.value = CloudLoadState.Error(message, hasCachedRealData = false)
        applyGroupOutingRsvpOverlay()
    }

    private fun resetGroupOutingRsvpObserver() {
        groupOutingRsvpsJob?.cancel()
        groupOutingRsvpsJob = null
        groupOutingRsvpObservedScope = null
        groupOutingRsvpCachedScope = null
        groupOutingsBase = emptyList()
        groupOutingRsvpResponses = emptyList()
        groupOutingRsvpResponsesState.value = emptyList()
    }

    private fun findRsvpFirestoreException(error: Throwable): FirebaseFirestoreException? {
        return generateSequence(error as Throwable?) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
    }

    private fun isTransientGroupRsvpFailure(error: Throwable): Boolean {
        return findRsvpFirestoreException(error)?.code in setOf(
            FirebaseFirestoreException.Code.UNAVAILABLE,
            FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
            FirebaseFirestoreException.Code.ABORTED,
            FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED,
            FirebaseFirestoreException.Code.INTERNAL,
            FirebaseFirestoreException.Code.UNKNOWN
        )
    }

    private fun stopCloudObservers(preserveFollowingActions: Boolean = false) {
        followingObserverGeneration++
        stopPublicPostComments(clearState = true)
        stopPublicSocialActivityObserver()
        stopPublicStorySharesObserver()
        clearPublicPostEditState()
        clearPublicContentReportState()
        clearPublicAccountReportState()
        clearPublicPostLikeStates()
        clearPublicPostSaveStates()
        stopSavedPostsObserver()
        resetGroupOutingRsvpObserver()
        profileJob?.cancel()
        groupJob?.cancel()
        membersJob?.cancel()
        invitesJob?.cancel()
        outingsJob?.cancel()
        chatJob?.cancel()
        storiesJob?.cancel()
        groupFeedJob?.cancel()
        groupFeedLoadMoreJob?.cancel()
        publicProfileJob?.cancel()
        followingJob?.cancel()
        publicFeedJob?.cancel()
        publicProfileSearchJob?.cancel()
        publicProfileDetailJob?.cancel()
        publicFeedPreferencesSessionGeneration++
        publicAccountBlocksSessionGeneration++
        publicAccountBlocksContentGeneration++
        publicSocialActionJobs.toList().forEach { it.cancel() }
        publicSocialActionJobs.clear()
        if (!preserveFollowingActions) {
            publicFollowingActionJobs.toList().forEach { it.cancel() }
            publicFollowingActionJobs.clear()
            publicFollowingActionOwnership.clear()
        }
        profileJob = null
        groupJob = null
        membersJob = null
        invitesJob = null
        outingsJob = null
        chatJob = null
        storiesJob = null
        groupFeedJob = null
        publicProfileJob = null
        followingJob = null
        publicFeedJob = null
        publicProfileSearchJob = null
        publicProfileDetailJob = null
        publicProfileDetailSessionGeneration++
        groupFeedObservedScope = null
        clearGroupFeedPagination()
        publicFeedObserverGeneration++
        clearPublicFollowingFeedPagination(clearDeletedPostIds = true)
        groupFeedState.value = GroupFeedState(status = GroupFeedStatus.SIGNED_OUT)
        clearGroupPostEditState()
        publicProfile.value = null
        publicProfileActionMessage.value = null
        isUpdatingPublicProfile.value = false
        publicProfileDetailState.value = PublicProfileDetailState()
        followingEntries.value = emptyList()
        publicFeedState.value = PublicFeedState(status = PublicFeedStatus.SIGNED_OUT)
        publicStorySharesState.value = PublicStorySharesState()
        publicFeedPreferencesState.value = PublicFeedPreferencesState()
        publicAccountBlocksState.value = PublicAccountBlocksState()
        publicProfileSearchState.value = PublicProfileSearchState()
        publicFeedObservedAuthors = null
    }

    private fun clearPublicSocialActivityPagination() {
        publicSocialActivityLoadMoreJob?.cancel()
        publicSocialActivityLoadMoreJob = null
        publicSocialActivityRecentItems = emptyList()
        publicSocialActivityOlderItems = emptyList()
        publicSocialActivityHasStartedPagination = false
    }

    private fun stopPublicSocialActivityObserver() {
        publicSocialActivitySessionGeneration++
        publicSocialActivityObserverJob?.cancel()
        publicSocialActivityObserverJob = null
        clearPublicSocialActivityPagination()
        publicSocialActivityMutationJobs.toList().forEach { it.cancel() }
        publicSocialActivityMutationJobs.clear()
        publicSocialActivityState.value = PublicSocialActivityState()
    }

    private fun startPublicSocialActivityObserver(uid: String) {
        val repository = socialRepository
        publicSocialActivityObserverJob?.cancel()
        clearPublicSocialActivityPagination()
        publicSocialActivityMutationJobs.toList().forEach { it.cancel() }
        publicSocialActivityMutationJobs.clear()
        val generation = ++publicSocialActivitySessionGeneration
        publicSocialActivityState.value = if (repository == null) {
            PublicSocialActivityState(
                status = PublicSocialActivityStatus.ERROR,
                message = "La actividad no está disponible ahora."
            )
        } else {
            PublicSocialActivityState(status = PublicSocialActivityStatus.LOADING)
        }
        if (repository == null) return

        val observer = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                repository.observePublicSocialActivity(uid).collect { page ->
                    if (!isCurrentPublicSocialActivityScope(uid, generation)) return@collect
                    val previousRecent = publicSocialActivityRecentItems
                    if (publicSocialActivityHasStartedPagination) {
                        publicSocialActivityOlderItems = preserveShiftedOutPublicSocialActivity(
                            previousRecent,
                            page.items,
                            publicSocialActivityOlderItems
                        )
                    }
                    publicSocialActivityRecentItems = page.items
                    val mergedItems = mergePublicSocialActivityPages(
                        publicSocialActivityRecentItems,
                        publicSocialActivityOlderItems
                    )
                    val current = publicSocialActivityState.value
                    val confirmedReadIds = mergedItems.filterNot { it.isUnread }.map { it.id }.toSet()
                    val locallyReadIds = current.locallyReadIds - confirmedReadIds
                    val busyIds = current.busyIds.filter { busyId ->
                        mergedItems.any { it.id == busyId && current.isUnread(it) }
                    }.toSet()
                    publicSocialActivityState.value = current.copy(
                        status = PublicSocialActivityStatus.READY,
                        items = mergedItems,
                        nextCursor = if (publicSocialActivityHasStartedPagination) {
                            current.nextCursor
                        } else {
                            page.nextCursor
                        },
                        hasMore = if (publicSocialActivityHasStartedPagination) current.hasMore else page.hasMore,
                        busyIds = busyIds,
                        locallyReadIds = locallyReadIds
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("MainViewModel", "Public social activity observer error: ${error.message}")
                if (isCurrentPublicSocialActivityScope(uid, generation)) {
                    clearPublicSocialActivityPagination()
                    publicSocialActivityState.value = PublicSocialActivityState(
                        status = PublicSocialActivityStatus.ERROR,
                        message = "No se pudo cargar la actividad. Comprueba la conexión y vuelve a intentarlo."
                    )
                }
            }
        }
        publicSocialActivityObserverJob = observer
        observer.start()
    }

    private fun isCurrentPublicSocialActivityScope(uid: String, generation: Long): Boolean =
        currentUserId.value == uid && socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
            publicSocialActivitySessionGeneration == generation

    fun retryPublicSocialActivity() {
        currentUserId.value?.let(::startPublicSocialActivityObserver)
    }

    fun loadMorePublicSocialActivity() {
        val uid = currentUserId.value ?: return
        val repository = socialRepository ?: return
        val state = publicSocialActivityState.value
        val cursor = state.nextCursor ?: return
        if (state.status != PublicSocialActivityStatus.READY || !state.hasMore || state.isLoadingMore) return
        val generation = publicSocialActivitySessionGeneration
        if (!isCurrentPublicSocialActivityScope(uid, generation) || publicSocialActivityLoadMoreJob?.isActive == true) {
            return
        }
        publicSocialActivityHasStartedPagination = true
        publicSocialActivityState.value = state.copy(isLoadingMore = true, message = null)
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = repository.fetchOlderPublicSocialActivityPage(cursor)
                if (!isCurrentPublicSocialActivityScope(uid, generation) ||
                    publicSocialActivityState.value.nextCursor !== cursor
                ) return@launch
                result.onSuccess { page ->
                    publicSocialActivityOlderItems = mergePublicSocialActivityPages(
                        page.items,
                        publicSocialActivityOlderItems
                    )
                    val mergedItems = mergePublicSocialActivityPages(
                        publicSocialActivityRecentItems,
                        publicSocialActivityOlderItems
                    )
                    val current = publicSocialActivityState.value
                    val confirmedReadIds = mergedItems.filterNot { it.isUnread }.map { it.id }.toSet()
                    publicSocialActivityState.value = current.copy(
                        items = mergedItems,
                        nextCursor = page.nextCursor,
                        hasMore = page.hasMore,
                        isLoadingMore = false,
                        message = null,
                        locallyReadIds = current.locallyReadIds - confirmedReadIds
                    )
                }.onFailure { error ->
                    Log.w("MainViewModel", "Public social activity pagination error: ${error.message}")
                    publicSocialActivityState.value = publicSocialActivityState.value.copy(
                        isLoadingMore = false,
                        message = "No se pudo cargar más actividad. Vuelve a intentarlo."
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrentPublicSocialActivityScope(uid, generation)) {
                    publicSocialActivityState.value = publicSocialActivityState.value.copy(
                        isLoadingMore = false,
                        message = "No se pudo cargar más actividad. Vuelve a intentarlo."
                    )
                }
                Log.w("MainViewModel", "Public social activity pagination error: ${error.message}")
            }
        }
        publicSocialActivityLoadMoreJob = job
        job.invokeOnCompletion {
            if (publicSocialActivityLoadMoreJob === job) publicSocialActivityLoadMoreJob = null
        }
        job.start()
    }

    fun markPublicSocialActivityRead(activityId: String) {
        val uid = currentUserId.value ?: return
        val repository = socialRepository ?: return
        val state = publicSocialActivityState.value
        val activity = state.items.firstOrNull { it.id == activityId } ?: return
        if (!state.isUnread(activity) || activityId in state.busyIds ||
            socialSyncState.value.origin != DataOrigin.CLOUD_REAL
        ) return
        val generation = publicSocialActivitySessionGeneration
        publicSocialActivityState.value = state.copy(
            busyIds = state.busyIds + activityId,
            message = null
        )
        val mutation = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = repository.markPublicSocialActivityRead(activityId, uid)
                if (!isCurrentPublicSocialActivityScope(uid, generation)) return@launch
                val latest = publicSocialActivityState.value
                val latestActivity = latest.items.firstOrNull { it.id == activityId }
                val locallyReadIds = if (result.isSuccess && latestActivity?.isUnread == true) {
                    latest.locallyReadIds + activityId
                } else {
                    latest.locallyReadIds - activityId
                }
                publicSocialActivityState.value = latest.copy(
                    busyIds = latest.busyIds - activityId,
                    locallyReadIds = locallyReadIds,
                    message = if (result.isFailure) {
                        "No se pudo marcar la actividad como leída."
                    } else {
                        latest.message
                    }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
        publicSocialActivityMutationJobs += mutation
        mutation.invokeOnCompletion { publicSocialActivityMutationJobs.remove(mutation) }
        mutation.start()
    }

    fun markLoadedPublicSocialActivityRead() {
        val uid = currentUserId.value ?: return
        val repository = socialRepository ?: return
        val state = publicSocialActivityState.value
        val activityIds = loadedUnreadPublicSocialActivityIds(state, uid)
        if (state.status != PublicSocialActivityStatus.READY || activityIds.isEmpty() ||
            state.isMarkingLoadedRead || state.busyIds.isNotEmpty() ||
            socialSyncState.value.origin != DataOrigin.CLOUD_REAL
        ) return

        val generation = publicSocialActivitySessionGeneration
        publicSocialActivityState.value = state.copy(
            isMarkingLoadedRead = true,
            busyIds = state.busyIds + activityIds,
            message = null
        )
        val mutation = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = repository.markPublicSocialActivitiesRead(activityIds, uid)
                if (!isCurrentPublicSocialActivityScope(uid, generation)) return@launch
                val latest = publicSocialActivityState.value
                val progress = result.getOrNull()
                val readIds = progress?.readIds.orEmpty()
                val locallyReadIds = latest.locallyReadIds + readIds
                val failure = progress?.failure ?: result.exceptionOrNull()
                val completedCount = readIds.intersect(activityIds.toSet()).size
                publicSocialActivityState.value = latest.copy(
                    isMarkingLoadedRead = false,
                    busyIds = latest.busyIds - activityIds.toSet(),
                    locallyReadIds = locallyReadIds,
                    message = when {
                        failure != null && completedCount > 0 ->
                            "Se marcaron $completedCount de ${activityIds.size} eventos cargados; no se completó el resto. Inténtalo de nuevo."
                        failure != null -> "No se pudo marcar la actividad cargada como leída. Inténtalo de nuevo."
                        completedCount == activityIds.size -> "Actividad cargada marcada como leída."
                        else -> "La actividad cambió mientras se marcaba; revisa la lista e inténtalo de nuevo."
                    }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
        publicSocialActivityMutationJobs += mutation
        mutation.invokeOnCompletion { publicSocialActivityMutationJobs.remove(mutation) }
        mutation.start()
    }

    private fun clearPublicPostLikeStates() {
        publicPostLikeSessionGeneration++
        publicPostLikeJobs.values.toList().forEach { it.cancel() }
        publicPostLikeJobs.clear()
        publicPostLikeStates.value = emptyMap()
    }

    private fun clearPublicFollowingFeedPagination(clearDeletedPostIds: Boolean) {
        publicFeedCandidateSnapshot = emptyList()
        publicFeedLatestSnapshot = emptyList()
        publicFeedVisiblePostCount = 0
        publicFeedHasStartedPagination = false
        publicFeedAdoptNextSnapshotOnCollect = false
        if (clearDeletedPostIds) publicFeedLocallyDeletedPostIds.clear()
    }

    private fun clearPublicContentReportState() {
        publicContentReportSessionGeneration++
        publicContentReportState.value = PublicContentReportState()
    }

    private fun clearPublicAccountReportState() {
        publicAccountReportSessionGeneration++
        publicAccountReportState.value = PublicAccountReportState()
    }

    private fun stopPublicPostComments(clearState: Boolean) {
        publicPostCommentsSessionGeneration++
        publicPostCommentsObserverJob?.cancel()
        publicPostCommentsObserverJob = null
        publicPostCommentsAccessObserverGeneration++
        publicPostCommentsAccessObserverJob?.cancel()
        publicPostCommentsAccessObserverJob = null
        publicPostCommentsAccessRecoveryJob?.cancel()
        publicPostCommentsAccessRecoveryJob = null
        publicPostCommentsAccessObservedScope = null
        publicPostCommentsAccessObservedAuthors = emptySet()
        publicPostCommentsAccessStatesByAuthor = emptyMap()
        publicPostCommentsAccessUnavailableAuthors.clear()
        publicPostCommentsActiveParent = null
        publicPostCommentsLoadMoreJob?.cancel()
        publicPostCommentsLoadMoreJob = null
        publicPostCommentsMutationJobs.toList().forEach { it.cancel() }
        publicPostCommentsMutationJobs.clear()
        publicPostCommentsObservedScope = null
        publicPostCommentsOlderCursor = null
        publicPostCommentsRecent = emptyList()
        publicPostCommentsOlder = emptyList()
        publicPostCommentsHasStartedPagination = false
        if (clearState) publicPostCommentsStates.value = emptyMap()
        invalidateUnavailablePublicContentReport()
    }

    private fun isCurrentPublicPostCommentsScope(
        uid: String,
        postId: String,
        parentCommentId: String,
        sessionGeneration: Long
    ): Boolean {
        val state = publicPostCommentsStates.value[postId] ?: return false
        val expectedScope = "$uid::$postId::$parentCommentId"
        val parent = state.parentComment
        return currentUserId.value == uid &&
            socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
            publicAccountBlocksState.value.status == PublicAccountBlocksStatus.READY &&
            (parent == null || parent.authorId !in (
                publicAccountBlocksState.value.blockedUserIds + publicPostCommentsAccessUnavailableAuthors
            )) &&
            publicPostCommentsSessionGeneration == sessionGeneration &&
            publicPostCommentsObservedScope == expectedScope &&
            activePublicPost(postId) != null &&
            parent?.id.orEmpty() == parentCommentId &&
            (parent == null || (parent.parentCommentId.isEmpty() && parent.belongsToConversation(postId, "")))
    }

    private fun updatePublicPostCommentsAccessObserver(
        uid: String,
        postId: String,
        parentCommentId: String,
        sessionGeneration: Long
    ) {
        val repo = socialRepository ?: return
        val state = publicPostCommentsStates.value[postId] ?: return
        if (!isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration)) return
        val scope = "$uid::$postId::$parentCommentId"
        val authors = buildSet {
            state.parentComment?.authorId?.takeIf { it != uid }?.let(::add)
            publicPostCommentsRecent.asSequence().map { it.authorId }.filter { it != uid }.forEach(::add)
            publicPostCommentsOlder.asSequence().map { it.authorId }.filter { it != uid }.forEach(::add)
            if (publicPostCommentsAccessObservedScope == scope) {
                publicPostCommentsAccessObservedAuthors.filter { it != uid }.forEach(::add)
            }
        }.toSortedSet()
        if (publicPostCommentsAccessObserverJob?.isActive == true &&
            publicPostCommentsAccessObservedScope == scope &&
            publicPostCommentsAccessObservedAuthors == authors
        ) return

        publicPostCommentsAccessObserverJob?.cancel()
        val observerGeneration = ++publicPostCommentsAccessObserverGeneration
        publicPostCommentsAccessObservedScope = scope
        publicPostCommentsAccessObservedAuthors = authors
        publicPostCommentsAccessStatesByAuthor = publicPostCommentsAccessStatesByAuthor.filterKeys { it in authors }
        publicPostCommentsAccessUnavailableAuthors.retainAll(authors)
        if (authors.isEmpty()) {
            publicPostCommentsAccessObserverJob = null
            publicPostCommentsAccessStatesByAuthor = emptyMap()
            publicPostCommentsAccessUnavailableAuthors.clear()
            return
        }

        publicPostCommentsAccessObserverJob = viewModelScope.launch {
            repo.observePublicAuthorAccess(authors.toList())
                .catch { error ->
                    if (error is CancellationException) throw error
                    if (!isCurrentPublicPostCommentsAccessScope(
                            uid, postId, parentCommentId, sessionGeneration, observerGeneration, scope, authors
                        )
                    ) return@catch
                    Log.w("MainViewModel", "Public comment author access observer error: ${error.message}")
                    publicPostCommentsAccessStatesByAuthor = emptyMap()
                    publicPostCommentsAccessUnavailableAuthors.addAll(authors)
                    applyPublicPostCommentsAccessUnavailable(postId, authors)
                    startPublicPostCommentsAccessRecovery(uid, postId, parentCommentId, sessionGeneration, authors)
                }
                .collect { accessByAuthor ->
                    if (!isCurrentPublicPostCommentsAccessScope(
                            uid, postId, parentCommentId, sessionGeneration, observerGeneration, scope, authors
                        )
                    ) return@collect
                    val previouslyUnavailable = publicPostCommentsAccessUnavailableAuthors.intersect(authors)
                    val deniedAuthors = (authors - accessByAuthor.keys) +
                        accessByAuthor.filterValues { !it.canRead }.keys +
                        (authors intersect publicAccountBlocksState.value.blockedUserIds)
                    publicPostCommentsAccessStatesByAuthor = accessByAuthor.filterKeys { it in authors }
                    publicPostCommentsAccessUnavailableAuthors.removeAll(authors)
                    publicPostCommentsAccessUnavailableAuthors.addAll(deniedAuthors)

                    if (deniedAuthors.isNotEmpty()) {
                        applyPublicPostCommentsAccessUnavailable(postId, deniedAuthors)
                        startPublicPostCommentsAccessRecovery(
                            uid, postId, parentCommentId, sessionGeneration, deniedAuthors
                        )
                    }

                    val recoveredAuthors = previouslyUnavailable - deniedAuthors
                    if (recoveredAuthors.isNotEmpty()) {
                        val activeParent = publicPostCommentsStates.value[postId]?.parentComment
                        startPublicPostCommentsObserver(uid, postId, activeParent)
                    }
                }
        }
    }

    private fun startPublicPostCommentsAccessRecovery(
        uid: String,
        postId: String,
        parentCommentId: String,
        sessionGeneration: Long,
        unavailableAuthors: Set<String>
    ) {
        val repo = socialRepository ?: return
        if (!isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration)) return
        val recoveryAuthors = (unavailableAuthors + publicPostCommentsAccessUnavailableAuthors)
            .filter { it !in publicAccountBlocksState.value.blockedUserIds }
            .toSortedSet()
        if (recoveryAuthors.isEmpty()) return

        publicPostCommentsAccessRecoveryJob?.cancel()
        publicPostCommentsAccessRecoveryJob = viewModelScope.launch {
            var retryDelayMs = 1_000L
            var recovered = false
            // Permission-denied snapshot listeners can terminate, so recheck the author index directly.
            while (isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration)) {
                try {
                    val accessByAuthor = repo.fetchPublicAuthorAccess(recoveryAuthors.toList())
                    if (recoveryAuthors.all { accessByAuthor[it]?.canRead == true }) {
                        recovered = true
                        break
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w("MainViewModel", "Public comment access recovery check failed: ${error.message}")
                }
                withContext(Dispatchers.IO) { delay(retryDelayMs) }
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(5_000L)
            }
            if (!recovered || !isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration)) {
                return@launch
            }
            val activeParent = publicPostCommentsStates.value[postId]?.parentComment
            publicPostCommentsAccessRecoveryJob = null
            startPublicPostCommentsObserver(uid, postId, activeParent)
        }
    }

    private fun isCurrentPublicPostCommentsAccessScope(
        uid: String,
        postId: String,
        parentCommentId: String,
        sessionGeneration: Long,
        observerGeneration: Long = publicPostCommentsAccessObserverGeneration,
        scope: String = "$uid::$postId::$parentCommentId",
        authors: Set<String> = publicPostCommentsAccessObservedAuthors
    ): Boolean = currentUserId.value == uid &&
        socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
        publicAccountBlocksState.value.status == PublicAccountBlocksStatus.READY &&
        publicPostCommentsSessionGeneration == sessionGeneration &&
        publicPostCommentsAccessObserverGeneration == observerGeneration &&
        publicPostCommentsObservedScope == scope &&
        publicPostCommentsAccessObservedScope == scope &&
        publicPostCommentsAccessObservedAuthors == authors &&
        activePublicPost(postId) != null &&
        publicPostCommentsStates.value[postId]?.parentComment?.id.orEmpty() == parentCommentId

    private fun applyPublicPostCommentsAccessUnavailable(postId: String, unavailableAuthors: Set<String>) {
        val state = publicPostCommentsStates.value[postId] ?: return
        if (state.parentComment?.authorId in unavailableAuthors) {
            stopPublicPostComments(clearState = true)
            return
        }
        val unavailable = publicAccountBlocksState.value.blockedUserIds + publicPostCommentsAccessUnavailableAuthors
        publicPostCommentsRecent = publicPostCommentsRecent.filterNot { it.authorId in unavailable }
        publicPostCommentsOlder = publicPostCommentsOlder.filterNot { it.authorId in unavailable }
        updatePublicPostCommentsState(postId) {
            it.copy(
                comments = visiblePublicPostComments(
                    mergePublicPostCommentPages(publicPostCommentsRecent, publicPostCommentsOlder),
                    unavailable
                )
            )
        }
    }

    private fun isFirestorePermissionDenied(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is FirebaseFirestoreException &&
                current.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
            ) return true
            current = current.cause
        }
        return false
    }

    private fun publicCommentsRetryDelayMs(attempt: Long): Long {
        var delayMs = 1_000L
        repeat(attempt.coerceAtMost(5L).toInt()) {
            delayMs = (delayMs * 2).coerceAtMost(30_000L)
        }
        return delayMs
    }

    private fun updatePublicPostCommentsState(
        postId: String,
        transform: (PublicPostCommentsState) -> PublicPostCommentsState
    ) {
        val current = publicPostCommentsStates.value[postId] ?: return
        publicPostCommentsStates.value = publicPostCommentsStates.value + (postId to transform(current))
        invalidateUnavailablePublicContentReport()
    }

    private fun isCurrentPublicPostLikeScope(
        uid: String,
        postId: String,
        sessionGeneration: Long
    ): Boolean {
        val isAvailable = activePublicPost(postId) != null
        return currentUserId.value == uid &&
            socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
            publicPostLikeSessionGeneration == sessionGeneration &&
            isAvailable &&
            postId !in publicFeedState.value.deletingPostIds
    }

    private fun startPublicSocialObservers(uid: String) {
        val repo = socialRepository ?: return
        val followingGeneration = ++followingObserverGeneration
        val preferencesGeneration = ++publicFeedPreferencesSessionGeneration
        val blocksGeneration = ++publicAccountBlocksSessionGeneration
        publicAccountBlocksContentGeneration++
        publicAccountBlocksLastIdsForSession = null
        publicProfileSearchState.value = publicProfileSearchState.value.copy(
            busyUserIds = publicProfileSearchState.value.busyUserIds +
                publicFollowingActionOwnership
                    .filterValues { it.uid == uid && it.sessionGeneration == followingActionSessionGeneration }
                    .keys,
            message = null
        )
        publicFeedPreferencesState.value = PublicFeedPreferencesState(status = PublicFeedPreferencesStatus.LOADING)
        publicAccountBlocksState.value = PublicAccountBlocksState(status = PublicAccountBlocksStatus.LOADING)
        savedPostsState.value = savedPostsState.value.copy(items = savedPostsState.value.items.map { it.copy(post = null) })
        followingEntries.value = emptyList()
        publicFeedState.value = PublicFeedState(status = PublicFeedStatus.LOADING)
        publicStorySharesState.value = PublicStorySharesState(status = PublicStorySharesStatus.LOADING)
        publicProfileJob = viewModelScope.launch {
            flow { emitAll(repo.observePublicProfile(uid)) }
                .catch { error ->
                    Log.w("MainViewModel", "Public profile observer error: ${error.message}")
                    if (currentUserId.value == uid) {
                        publicProfile.value = null
                        isUpdatingPublicProfile.value = false
                        publicProfileActionMessage.value = "No se pudo cargar el estado del perfil público."
                    }
                }
                .collect { profile ->
                    if (currentUserId.value == uid) {
                        publicProfile.value = profile?.takeIf { it.belongsTo(uid) }
                    }
                }
        }
        startSavedPostsObserver(uid)
        followingJob = viewModelScope.launch {
            combine(
                flow { emitAll(repo.observeFollowing(uid)) },
                flow {
                    emitAll(
                        publicFeedPreferencesObserver?.invoke(uid)
                            ?: repo.observePublicFeedPreferences(uid)
                    )
                },
                flow {
                    emitAll(publicAccountBlocksObserver?.invoke(uid) ?: repo.observePublicAccountBlocks(uid))
                }
            ) { entries, preferences, blocks -> Triple(entries, preferences, blocks) }
                .catch { error ->
                    if (followingObserverGeneration != followingGeneration) return@catch
                    Log.w("MainViewModel", "Following/private-preferences/block observer error: ${error.message}")
                    failPublicFeedPreferencesSession(uid, preferencesGeneration, blocksGeneration)
                }
                .collect { (entries, preferences, blocks) ->
                    if (followingObserverGeneration != followingGeneration) return@collect
                    if (!isCurrentPublicFeedPreferencesSession(uid, preferencesGeneration) ||
                        !isCurrentPublicAccountBlocksSession(uid, blocksGeneration)
                    ) return@collect
                    if (preferences.viewerId != uid || blocks.blockerId != uid) {
                        failPublicFeedPreferencesSession(uid, preferencesGeneration, blocksGeneration)
                        return@collect
                    }
                    if (blocks.isOverflow || blocks.hasMalformedRecords ||
                        blocks.blocks.any { !it.belongsTo(uid, it.blockedUserId) }
                    ) {
                        failPublicFeedPreferencesSession(
                            uid,
                            preferencesGeneration,
                            blocksGeneration,
                            blockErrorMessage = "La lista privada de cuentas bloqueadas no es válida o supera el límite. El feed se ha pausado por seguridad.",
                            blockRows = blocks.blocks
                        )
                        return@collect
                    }
                    val validEntries = entries.filter { it.belongsTo(uid, it.followedId) }
                    followingEntries.value = validEntries
                    val newBlockedIds = blocks.blocks.map { it.blockedUserId }.toSet()
                    val blockSetChanged = publicAccountBlocksLastIdsForSession != newBlockedIds
                    if (blockSetChanged) {
                        publicAccountBlocksContentGeneration++
                        applyPublicBlockVisibility(newBlockedIds)
                        publicAccountBlocksLastIdsForSession = newBlockedIds
                    }
                    publicAccountBlocksState.value = publicAccountBlocksState.value.copy(
                        status = PublicAccountBlocksStatus.READY,
                        blocks = blocks.blocks,
                        message = null
                    )
                    publicFeedPreferencesState.value = publicFeedPreferencesState.value.copy(
                        status = PublicFeedPreferencesStatus.READY,
                        mutedAuthorIds = preferences.mutedAuthorIds
                    )
                    if (blockSetChanged) retrySavedPublicPosts()
                    startPublicFeedObserver(
                        uid,
                        validEntries.map { it.followedId },
                        preferences.mutedAuthorIds,
                        newBlockedIds
                    )
                }
        }
    }

    private fun acquirePublicFollowingAction(targetId: String, uid: String): PublicFollowingActionOwnership? {
        if (publicFollowingActionOwnership.containsKey(targetId)) return null
        val ownership = PublicFollowingActionOwnership(
            uid = uid,
            sessionGeneration = followingActionSessionGeneration,
            actionGeneration = ++nextFollowingActionGeneration,
            observerGeneration = followingObserverGeneration
        )
        publicFollowingActionOwnership[targetId] = ownership
        return ownership
    }

    private fun finishPublicFollowingAction(
        targetId: String,
        ownership: PublicFollowingActionOwnership,
        message: String
    ) {
        if (publicFollowingActionOwnership[targetId] != ownership) return
        publicFollowingActionOwnership.remove(targetId)
        val canPublishFeedback = currentUserId.value == ownership.uid &&
            ownership.sessionGeneration == followingActionSessionGeneration &&
            socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
            publicFeedPreferencesState.value.status !in setOf(
                PublicFeedPreferencesStatus.SIGNED_OUT,
                PublicFeedPreferencesStatus.ERROR
            ) &&
            publicAccountBlocksState.value.status !in setOf(
                PublicAccountBlocksStatus.SIGNED_OUT,
                PublicAccountBlocksStatus.ERROR
            )
        publicProfileSearchState.value = publicProfileSearchState.value.copy(
            busyUserIds = publicProfileSearchState.value.busyUserIds - targetId,
            message = if (canPublishFeedback) message else publicProfileSearchState.value.message
        )
        if (canPublishFeedback && publicProfileDetailState.value.targetUserId == targetId) {
            publicProfileDetailState.value = publicProfileDetailState.value.copy(actionMessage = message)
        }
    }

    private fun isCurrentPublicAccountBlocksSession(uid: String, generation: Long): Boolean =
        currentUserId.value == uid && socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
            publicAccountBlocksSessionGeneration == generation

    private fun isCurrentPublicFeedPreferencesSession(uid: String, generation: Long): Boolean =
        currentUserId.value == uid && socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
            publicFeedPreferencesSessionGeneration == generation

    private fun failPublicFeedPreferencesSession(
        uid: String,
        generation: Long,
        blocksGeneration: Long,
        blockErrorMessage: String? = null,
        blockRows: List<PublicAccountBlock>? = null
    ) {
        if (!isCurrentPublicFeedPreferencesSession(uid, generation) ||
            !isCurrentPublicAccountBlocksSession(uid, blocksGeneration)
        ) return
        val message = blockErrorMessage
            ?: "No se pudieron cargar tus seguidos, preferencias privadas o cuentas bloqueadas. El feed se ha pausado por seguridad. Revisa la conexión y vuelve a intentarlo."
        followingEntries.value = emptyList()
        publicFeedPreferencesState.value = PublicFeedPreferencesState(
            status = PublicFeedPreferencesStatus.ERROR,
            message = message
        )
        publicAccountBlocksState.value = PublicAccountBlocksState(
            status = PublicAccountBlocksStatus.ERROR,
            blocks = blockRows ?: emptyList(),
            busyUserIds = emptySet(),
            message = message
        )
        publicAccountBlocksContentGeneration++
        publicAccountBlocksLastIdsForSession = null
        publicProfileSearchState.value = publicProfileSearchState.value.copy(
            profiles = emptyList(),
            isSearching = false,
            busyUserIds = publicProfileSearchState.value.busyUserIds,
            message = message
        )
        val detailPosts = publicProfileDetailState.value.posts
        publicProfileDetailSessionGeneration++
        publicProfileDetailJob?.cancel()
        publicProfileDetailJob = null
        publicProfileDetailState.value = PublicProfileDetailState()
        releaseDetachedPublicProfilePosts(detailPosts)
        stopPublicPostComments(clearState = true)
        val hiddenSavedItems = savedPostsState.value.items.map { it.copy(post = null) }
        stopSavedPostsObserver()
        savedPostsState.value = SavedPostsState(
            status = SavedPostsStatus.ERROR,
            items = hiddenSavedItems,
            message = message
        )
        publicFeedJob?.cancel()
        publicFeedJob = null
        publicFeedObserverGeneration++
        publicFeedObservedAuthors = null
        stopPublicStorySharesObserver()
        publicStorySharesState.value = PublicStorySharesState(
            status = PublicStorySharesStatus.ERROR,
            message = message
        )
        clearPublicFollowingFeedPagination(clearDeletedPostIds = false)
        clearPublicPostLikeStates()
        clearPublicPostSaveStates()
        publicFeedState.value = PublicFeedState(status = PublicFeedStatus.ERROR, message = message)
    }

    private fun startPublicFeedObserver(
        uid: String,
        followedIds: List<String>,
        mutedAuthorIds: Set<String>,
        blockedAuthorIds: Set<String>,
        forceRestart: Boolean = false
    ) {
        val repo = socialRepository ?: return
        if (currentUserId.value != uid || socialSyncState.value.origin != DataOrigin.CLOUD_REAL ||
            publicFeedPreferencesState.value.status != PublicFeedPreferencesStatus.READY ||
            publicAccountBlocksState.value.status != PublicAccountBlocksStatus.READY
        ) return
        val authors = effectivePublicFeedAuthors(uid, followedIds, mutedAuthorIds, blockedAuthorIds)
        startPublicStorySharesObserver(uid, authors, forceRestart)
        val sameScope = publicFeedObservedAuthors == authors
        if (sameScope && publicFeedJob?.isActive == true && !forceRestart) return
        publicFeedJob?.cancel()
        if (publicPostCommentsStates.value.keys.none { activePublicPost(it) != null }) {
            stopPublicPostComments(clearState = true)
        }
        if (!sameScope) {
            clearPublicPostLikeStates()
            clearPublicPostSaveStates()
            clearPublicFollowingFeedPagination(clearDeletedPostIds = false)
            publicFeedObservedAuthors = authors
        }
        val preserveVisiblePagesOnRefresh = publicFeedAdoptNextSnapshotOnCollect &&
            sameScope && publicFeedCandidateSnapshot.isNotEmpty()
        val observerGeneration = ++publicFeedObserverGeneration
        if (!preserveVisiblePagesOnRefresh) {
            publicFeedState.value = publicFeedState.value.copy(
                status = PublicFeedStatus.LOADING,
                posts = emptyList(),
                message = null,
                hasMore = false,
                hasNewerPosts = false
            )
        } else {
            publicFeedState.value = publicFeedState.value.copy(message = "Actualizando publicaciones…")
        }
        publicFeedJob = viewModelScope.launch {
            flow { emitAll(repo.observePublicFeed(authors)) }
                .catch { error ->
                    Log.w("MainViewModel", "Public Following feed observer error: ${error.message}")
                    if (isCurrentPublicFeedScope(uid, authors, observerGeneration)) {
                        publicFeedAdoptNextSnapshotOnCollect = false
                        val visiblePosts = publicFeedCandidateSnapshot.take(publicFeedVisiblePostCount)
                        val hasSnapshot = visiblePosts.isNotEmpty()
                        publicFeedState.value = publicFeedState.value.copy(
                            status = if (hasSnapshot) PublicFeedStatus.READY else PublicFeedStatus.ERROR,
                            posts = visiblePosts,
                            message = "No se pudo actualizar el feed público. Comprueba la conexión y vuelve a intentarlo.",
                            hasMore = publicFeedCandidateSnapshot.size > visiblePosts.size,
                            hasNewerPosts = publicFeedLatestSnapshot != publicFeedCandidateSnapshot
                        )
                        invalidateUnavailablePublicPostConversation()
                    }
                }
                .collect { posts ->
                    if (isCurrentPublicFeedScope(uid, authors, observerGeneration)) {
                        val validPosts = posts.asSequence()
                            .filter {
                                it.isValidPublicPost() && it.createdAt != null && it.id !in publicFeedLocallyDeletedPostIds
                            }
                            .distinctBy { it.id }
                            .sortedWith(publicPostNewestFirstComparator)
                            .take(PublicFollowingFeedPaging.MAX_SNAPSHOT_POSTS)
                            .toList()
                        val isExplicitRefresh = publicFeedAdoptNextSnapshotOnCollect &&
                            publicFeedCandidateSnapshot.isNotEmpty()
                        publicFeedLatestSnapshot = validPosts
                        val previous = publicFeedState.value
                        if (isExplicitRefresh) {
                            if (publicFeedCandidateSnapshot.map { it.id } != validPosts.map { it.id }) {
                                clearPublicPostLikeStates()
                                clearPublicPostSaveStates()
                            }
                            publicFeedCandidateSnapshot = validPosts
                            publicFeedVisiblePostCount = minOf(
                                publicFeedVisiblePostCount.coerceAtLeast(PublicFollowingFeedPaging.PAGE_SIZE),
                                validPosts.size
                            )
                            publicFeedHasStartedPagination = publicFeedVisiblePostCount > PublicFollowingFeedPaging.PAGE_SIZE
                            publicFeedAdoptNextSnapshotOnCollect = false
                            val visiblePosts = publicFeedCandidateSnapshot.take(publicFeedVisiblePostCount)
                            publicFeedState.value = previous.copy(
                                status = if (visiblePosts.isEmpty()) PublicFeedStatus.EMPTY else PublicFeedStatus.READY,
                                posts = visiblePosts,
                                message = null,
                                hasMore = publicFeedCandidateSnapshot.size > visiblePosts.size,
                                hasNewerPosts = false
                            )
                        } else if (publicFeedCandidateSnapshot.isEmpty()) {
                            if (publicFeedCandidateSnapshot.map { it.id } != validPosts.map { it.id } &&
                                publicFeedCandidateSnapshot.isNotEmpty()
                            ) {
                                clearPublicPostLikeStates()
                                clearPublicPostSaveStates()
                            }
                            publicFeedCandidateSnapshot = validPosts
                            publicFeedVisiblePostCount = minOf(PublicFollowingFeedPaging.PAGE_SIZE, validPosts.size)
                            publicFeedHasStartedPagination = false
                            val visiblePosts = publicFeedCandidateSnapshot.take(publicFeedVisiblePostCount)
                            publicFeedState.value = previous.copy(
                                status = if (visiblePosts.isEmpty()) PublicFeedStatus.EMPTY else PublicFeedStatus.READY,
                                posts = visiblePosts,
                                message = null,
                                hasMore = publicFeedCandidateSnapshot.size > visiblePosts.size,
                                hasNewerPosts = false
                            )
                        } else {
                            val visiblePosts = publicFeedCandidateSnapshot.take(publicFeedVisiblePostCount)
                            publicFeedState.value = previous.copy(
                                status = if (visiblePosts.isEmpty()) PublicFeedStatus.EMPTY else PublicFeedStatus.READY,
                                posts = visiblePosts,
                                message = null,
                                hasMore = publicFeedCandidateSnapshot.size > visiblePosts.size,
                                hasNewerPosts = validPosts != publicFeedCandidateSnapshot
                            )
                        }
                        invalidateUnavailablePublicPostConversation()
                    }
                }
        }
    }

    private fun isCurrentPublicFeedScope(uid: String, authors: List<String>, generation: Long): Boolean =
        currentUserId.value == uid && socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
            publicFeedPreferencesState.value.status == PublicFeedPreferencesStatus.READY &&
            publicAccountBlocksState.value.status == PublicAccountBlocksStatus.READY &&
            publicFeedObserverGeneration == generation && publicFeedObservedAuthors == authors &&
            authors == effectivePublicFeedAuthors(
                uid,
                followingEntries.value.map { it.followedId },
                publicFeedPreferencesState.value.mutedAuthorIds,
                publicAccountBlocksState.value.blockedUserIds
            )

    private fun stopPublicStorySharesObserver() {
        publicStorySharesSessionGeneration++
        publicStorySharesJob?.cancel()
        publicStorySharesJob = null
        publicStorySharesExpiryJob?.cancel()
        publicStorySharesExpiryJob = null
        publicStorySharesObservedAuthors = null
        publicStorySharesState.value = PublicStorySharesState()
    }

    private fun startPublicStorySharesObserver(
        uid: String,
        authors: List<String>,
        forceRestart: Boolean = false
    ) {
        val repo = socialRepository
        if (repo == null || currentUserId.value != uid ||
            socialSyncState.value.origin != DataOrigin.CLOUD_REAL ||
            publicFeedPreferencesState.value.status != PublicFeedPreferencesStatus.READY ||
            publicAccountBlocksState.value.status != PublicAccountBlocksStatus.READY ||
            uid !in authors
        ) return
        val cleanAuthors = authors.map(String::trim).distinct()
        val expectedAuthors = effectivePublicFeedAuthors(
            uid,
            followingEntries.value.map { it.followedId },
            publicFeedPreferencesState.value.mutedAuthorIds,
            publicAccountBlocksState.value.blockedUserIds
        )
        if (cleanAuthors != expectedAuthors) return

        val sameScope = publicStorySharesObservedAuthors == cleanAuthors
        if (sameScope && publicStorySharesJob?.isActive == true && !forceRestart) return
        publicStorySharesJob?.cancel()
        publicStorySharesExpiryJob?.cancel()
        val generation = ++publicStorySharesSessionGeneration
        publicStorySharesObservedAuthors = cleanAuthors
        val previous = publicStorySharesState.value
        publicStorySharesState.value = PublicStorySharesState(
            status = PublicStorySharesStatus.LOADING,
            shares = if (sameScope) previous.shares.filter { it.isActiveAt() } else emptyList(),
            isSharing = previous.isSharing && sameScope && !forceRestart,
            isRemoving = previous.isRemoving && sameScope && !forceRestart,
            actionMessage = previous.actionMessage.takeIf { sameScope && !forceRestart }
        )
        publicStorySharesJob = viewModelScope.launch {
            try {
                repo.observePublicStoryShares(cleanAuthors, uid).collect { shares ->
                    if (!isCurrentPublicStorySharesScope(uid, cleanAuthors, generation)) return@collect
                    val visibleShares = shares.filter { it.authorId in cleanAuthors && it.isActiveAt() }
                    publicStorySharesState.value = publicStorySharesState.value.copy(
                        status = PublicStorySharesStatus.READY,
                        shares = visibleShares,
                        message = null
                    )
                    schedulePublicStoryShareExpiry(uid, cleanAuthors, generation)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("MainViewModel", "Public story shares observer error: ${error.message}")
                if (isCurrentPublicStorySharesScope(uid, cleanAuthors, generation)) {
                    publicStorySharesExpiryJob?.cancel()
                    publicStorySharesExpiryJob = null
                    publicStorySharesState.value = publicStorySharesState.value.copy(
                        status = PublicStorySharesStatus.ERROR,
                        shares = emptyList(),
                        message = "No se pudieron cargar las historias públicas. Comprueba la conexión y vuelve a intentarlo."
                    )
                }
            }
        }
    }

    private fun isCurrentPublicStorySharesScope(uid: String, authors: List<String>, generation: Long): Boolean =
        currentUserId.value == uid && socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
            publicFeedPreferencesState.value.status == PublicFeedPreferencesStatus.READY &&
            publicAccountBlocksState.value.status == PublicAccountBlocksStatus.READY &&
            publicStorySharesSessionGeneration == generation && publicStorySharesObservedAuthors == authors &&
            authors == effectivePublicFeedAuthors(
                uid,
                followingEntries.value.map { it.followedId },
                publicFeedPreferencesState.value.mutedAuthorIds,
                publicAccountBlocksState.value.blockedUserIds
            )

    private fun schedulePublicStoryShareExpiry(uid: String, authors: List<String>, generation: Long) {
        publicStorySharesExpiryJob?.cancel()
        val nextExpiryMillis = publicStorySharesState.value.shares
            .mapNotNull { it.expiresAt?.toDate()?.time }
            .minOrNull() ?: return
        publicStorySharesExpiryJob = viewModelScope.launch {
            delay((nextExpiryMillis - System.currentTimeMillis()).coerceAtLeast(1L))
            if (!isCurrentPublicStorySharesScope(uid, authors, generation)) return@launch
            val current = publicStorySharesState.value
            publicStorySharesState.value = current.copy(shares = current.shares.filter { it.isActiveAt() })
            schedulePublicStoryShareExpiry(uid, authors, generation)
        }
    }

    fun retryPublicStoryShares() {
        val uid = currentUserId.value ?: return
        if (publicFeedPreferencesState.value.status != PublicFeedPreferencesStatus.READY ||
            publicAccountBlocksState.value.status != PublicAccountBlocksStatus.READY
        ) return
        val authors = effectivePublicFeedAuthors(
            uid,
            followingEntries.value.map { it.followedId },
            publicFeedPreferencesState.value.mutedAuthorIds,
            publicAccountBlocksState.value.blockedUserIds
        )
        startPublicStorySharesObserver(uid, authors, forceRestart = true)
    }

    fun sharePublicPostAsStory(postId: String) {
        val uid = currentUserId.value
        val repo = socialRepository
        val cleanPostId = postId.trim()
        val state = publicStorySharesState.value
        if (uid == null || repo == null || state.status != PublicStorySharesStatus.READY ||
            !cleanPostId.matches(Regex("^public_post_[a-f0-9]{32}$"))
        ) {
            publicStorySharesState.value = state.copy(
                actionMessage = "Las historias no están disponibles ahora. Comprueba la conexión e inténtalo de nuevo."
            )
            return
        }
        val post = activePublicPost(cleanPostId)
        if (post == null || post.authorId != uid) {
            publicStorySharesState.value = state.copy(
                actionMessage = "Solo puedes compartir una publicación pública propia como historia."
            )
            return
        }
        if (state.isSharing || state.isRemoving) return
        val authors = publicStorySharesObservedAuthors ?: return
        val generation = publicStorySharesSessionGeneration
        if (!isCurrentPublicStorySharesScope(uid, authors, generation)) return
        publicStorySharesState.value = state.copy(isSharing = true, actionMessage = null)
        launchPublicSocialAction(uid, onUnexpectedFailure = {
            if (isCurrentPublicStorySharesScope(uid, authors, generation)) {
                publicStorySharesState.value = publicStorySharesState.value.copy(
                    isSharing = false,
                    actionMessage = "No se pudo compartir la publicación como historia."
                )
            }
        }) {
            val result = repo.sharePublicPostAsStory(cleanPostId, uid)
            if (!isCurrentPublicStorySharesScope(uid, authors, generation)) return@launchPublicSocialAction
            publicStorySharesState.value = publicStorySharesState.value.copy(
                isSharing = false,
                actionMessage = result.fold(
                    onSuccess = { "Publicación compartida en tu historia durante 24 h." },
                    onFailure = { "No se pudo compartir la publicación como historia. Comprueba que siga disponible." }
                )
            )
        }
    }

    fun createPublicTextStory(text: String) {
        val uid = currentUserId.value
        val repo = socialRepository
        val cleanText = text.trim()
        val state = publicStorySharesState.value
        if (uid == null || repo == null || state.status != PublicStorySharesStatus.READY) {
            publicStorySharesState.value = state.copy(
                actionMessage = "Las historias no están disponibles ahora. Comprueba la conexión e inténtalo de nuevo."
            )
            return
        }
        if (cleanText.isBlank() || cleanText.length > PublicStoryShare.MAX_TEXT_LENGTH) {
            publicStorySharesState.value = state.copy(
                actionMessage = "Escribe un texto de hasta ${PublicStoryShare.MAX_TEXT_LENGTH} caracteres."
            )
            return
        }
        if (state.isSharing || state.isRemoving) return
        val authors = publicStorySharesObservedAuthors ?: return
        val generation = publicStorySharesSessionGeneration
        if (!isCurrentPublicStorySharesScope(uid, authors, generation)) return
        publicStorySharesState.value = state.copy(isSharing = true, actionMessage = null)
        launchPublicSocialAction(uid, onUnexpectedFailure = {
            if (isCurrentPublicStorySharesScope(uid, authors, generation)) {
                publicStorySharesState.value = publicStorySharesState.value.copy(
                    isSharing = false,
                    actionMessage = "No se pudo publicar la historia de texto."
                )
            }
        }) {
            val result = repo.createPublicTextStory(cleanText, uid)
            if (!isCurrentPublicStorySharesScope(uid, authors, generation)) return@launchPublicSocialAction
            publicStorySharesState.value = publicStorySharesState.value.copy(
                isSharing = false,
                actionMessage = result.fold(
                    onSuccess = { "Tu historia de texto se publicó durante 24 h." },
                    onFailure = { "No se pudo publicar la historia. Comprueba que tu perfil público siga activo." }
                )
            )
        }
    }

    fun createPublicImageStory(uri: Uri, contentResolver: ContentResolver?) {
        createPublicMediaStory(uri, contentResolver, isVideo = false)
    }

    fun createPublicVideoStory(uri: Uri, contentResolver: ContentResolver?) {
        createPublicMediaStory(uri, contentResolver, isVideo = true)
    }

    private fun createPublicMediaStory(uri: Uri, contentResolver: ContentResolver?, isVideo: Boolean) {
        val uid = currentUserId.value
        val repo = socialRepository
        val state = publicStorySharesState.value
        if (uid == null || repo == null || state.status != PublicStorySharesStatus.READY) {
            publicStorySharesState.value = state.copy(
                actionMessage = "Las historias no están disponibles ahora. Comprueba la conexión e inténtalo de nuevo."
            )
            return
        }
        if (state.isSharing || state.isRemoving) return
        val authors = publicStorySharesObservedAuthors ?: return
        val generation = publicStorySharesSessionGeneration
        if (!isCurrentPublicStorySharesScope(uid, authors, generation)) return
        publicStorySharesState.value = state.copy(isSharing = true, actionMessage = null)
        launchPublicSocialAction(uid, onUnexpectedFailure = { error ->
            if (isCurrentPublicStorySharesScope(uid, authors, generation)) {
                publicStorySharesState.value = publicStorySharesState.value.copy(
                    isSharing = false,
                    actionMessage = error.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: "No se pudo preparar el medio de la historia."
                )
            }
        }) {
            val resolver = checkNotNull(contentResolver) { "No se pudo leer el medio seleccionado" }
            val image = if (isVideo) null else PublicPostImagePayload.readFrom(resolver, uri)
            val video = if (isVideo) PublicPostVideoPayload.readFrom(resolver, uri) else null
            if (!isCurrentPublicStorySharesScope(uid, authors, generation)) return@launchPublicSocialAction
            val result = repo.createPublicMediaStory(uid, image, video)
            if (!isCurrentPublicStorySharesScope(uid, authors, generation)) return@launchPublicSocialAction
            publicStorySharesState.value = publicStorySharesState.value.copy(
                isSharing = false,
                actionMessage = result.fold(
                    onSuccess = {
                        "Tu historia de ${if (isVideo) "vídeo" else "foto"} se publicó durante 24 h."
                    },
                    onFailure = {
                        "No se pudo publicar el medio de la historia. Comprueba que tu perfil público siga activo."
                    }
                )
            )
        }
    }

    fun deletePublicStoryShare() {
        val uid = currentUserId.value
        val repo = socialRepository
        val state = publicStorySharesState.value
        if (uid == null || repo == null || state.status != PublicStorySharesStatus.READY ||
            state.shares.none { it.authorId == uid }
        ) return
        if (state.isSharing || state.isRemoving) return
        val authors = publicStorySharesObservedAuthors ?: return
        val generation = publicStorySharesSessionGeneration
        if (!isCurrentPublicStorySharesScope(uid, authors, generation)) return
        publicStorySharesState.value = state.copy(isRemoving = true, actionMessage = null)
        launchPublicSocialAction(uid, onUnexpectedFailure = {
            if (isCurrentPublicStorySharesScope(uid, authors, generation)) {
                publicStorySharesState.value = publicStorySharesState.value.copy(
                    isRemoving = false,
                    actionMessage = "No se pudo retirar tu historia."
                )
            }
        }) {
            val result = repo.deletePublicStoryShare(uid)
            if (!isCurrentPublicStorySharesScope(uid, authors, generation)) return@launchPublicSocialAction
            publicStorySharesState.value = publicStorySharesState.value.copy(
                isRemoving = false,
                actionMessage = result.fold(
                    onSuccess = { "Tu historia se ha retirado." },
                    onFailure = { "No se pudo retirar tu historia. Comprueba la conexión e inténtalo de nuevo." }
                )
            )
        }
    }

    private fun replacePublicFollowingFeedPost(post: PublicPost) {
        publicFeedCandidateSnapshot = publicFeedCandidateSnapshot.map { if (it.id == post.id) post else it }
        publicFeedLatestSnapshot = publicFeedLatestSnapshot.map { if (it.id == post.id) post else it }
        publicFeedState.value = publicFeedState.value.copy(
            posts = publicFeedState.value.posts.map { if (it.id == post.id) post else it },
            hasNewerPosts = publicFeedLatestSnapshot != publicFeedCandidateSnapshot
        )
    }

    private fun removePublicFollowingFeedPost(postId: String) {
        publicFeedLocallyDeletedPostIds += postId
        publicFeedCandidateSnapshot = publicFeedCandidateSnapshot.filterNot { it.id == postId }
        publicFeedLatestSnapshot = publicFeedLatestSnapshot.filterNot { it.id == postId }
        publicFeedVisiblePostCount = minOf(publicFeedVisiblePostCount, publicFeedCandidateSnapshot.size)
        val visiblePosts = publicFeedCandidateSnapshot.take(publicFeedVisiblePostCount)
        publicFeedState.value = publicFeedState.value.copy(
            status = if (visiblePosts.isEmpty()) PublicFeedStatus.EMPTY else PublicFeedStatus.READY,
            posts = visiblePosts,
            hasMore = publicFeedCandidateSnapshot.size > visiblePosts.size,
            hasNewerPosts = publicFeedLatestSnapshot != publicFeedCandidateSnapshot
        )
    }

    private fun removePublicFollowingFeedPostsByAuthor(authorId: String) {
        val hiddenPostIds = (publicFeedCandidateSnapshot + publicFeedLatestSnapshot + publicFeedState.value.posts)
            .filter { it.authorId == authorId }
            .map { it.id }
            .toSet()
        if (hiddenPostIds.isEmpty()) return

        publicFeedCandidateSnapshot = publicFeedCandidateSnapshot.filterNot { it.id in hiddenPostIds }
        publicFeedLatestSnapshot = publicFeedLatestSnapshot.filterNot { it.id in hiddenPostIds }
        publicFeedVisiblePostCount = minOf(publicFeedVisiblePostCount, publicFeedCandidateSnapshot.size)
        val visiblePosts = publicFeedCandidateSnapshot.take(publicFeedVisiblePostCount)
        publicFeedState.value = publicFeedState.value.copy(
            status = if (visiblePosts.isEmpty()) PublicFeedStatus.EMPTY else PublicFeedStatus.READY,
            posts = visiblePosts,
            hasMore = publicFeedCandidateSnapshot.size > visiblePosts.size,
            hasNewerPosts = publicFeedLatestSnapshot != publicFeedCandidateSnapshot
        )
        if (publicPostCommentsStates.value.keys.any { it in hiddenPostIds }) {
            stopPublicPostComments(clearState = true)
        }
        clearPublicPostLikeStates()
        clearPublicPostSaveStates()
        invalidateUnavailablePublicPostConversation()
    }

    fun loadMorePublicFollowingPosts() {
        val uid = currentUserId.value ?: return
        val authors = publicFeedObservedAuthors ?: return
        if (publicFeedPreferencesState.value.status != PublicFeedPreferencesStatus.READY ||
            publicAccountBlocksState.value.status != PublicAccountBlocksStatus.READY
        ) return
        val expectedAuthors = effectivePublicFeedAuthors(
            uid,
            followingEntries.value.map { it.followedId },
            publicFeedPreferencesState.value.mutedAuthorIds,
            publicAccountBlocksState.value.blockedUserIds
        )
        if (authors != expectedAuthors ||
            !isCurrentPublicFeedScope(uid, authors, publicFeedObserverGeneration) ||
            publicFeedState.value.status != PublicFeedStatus.READY ||
            !publicFeedState.value.hasMore
        ) return
        val nextVisibleCount = minOf(
            publicFeedVisiblePostCount + PublicFollowingFeedPaging.PAGE_SIZE,
            publicFeedCandidateSnapshot.size
        )
        if (nextVisibleCount <= publicFeedVisiblePostCount) return
        publicFeedVisiblePostCount = nextVisibleCount
        publicFeedHasStartedPagination = true
        val visiblePosts = publicFeedCandidateSnapshot.take(publicFeedVisiblePostCount)
        publicFeedState.value = publicFeedState.value.copy(
            posts = visiblePosts,
            hasMore = publicFeedCandidateSnapshot.size > visiblePosts.size,
            hasNewerPosts = publicFeedLatestSnapshot != publicFeedCandidateSnapshot
        )
    }

    fun refreshPublicFollowingFeed() {
        val uid = currentUserId.value ?: return
        if (socialSyncState.value.origin != DataOrigin.CLOUD_REAL ||
            !publicFeedState.value.hasNewerPosts || publicFeedAdoptNextSnapshotOnCollect
        ) return
        val authors = publicFeedObservedAuthors ?: return
        val followedIds = followingEntries.value.map { it.followedId }
        val mutedAuthorIds = publicFeedPreferencesState.value.mutedAuthorIds
        val blockedAuthorIds = publicAccountBlocksState.value.blockedUserIds
        if (publicFeedPreferencesState.value.status != PublicFeedPreferencesStatus.READY ||
            publicAccountBlocksState.value.status != PublicAccountBlocksStatus.READY ||
            authors != effectivePublicFeedAuthors(uid, followedIds, mutedAuthorIds, blockedAuthorIds) ||
            !isCurrentPublicFeedScope(uid, authors, publicFeedObserverGeneration)
        ) return
        publicFeedAdoptNextSnapshotOnCollect = true
        startPublicFeedObserver(uid, followedIds, mutedAuthorIds, blockedAuthorIds, forceRestart = true)
    }

    private fun launchPublicSocialAction(
        uid: String,
        onUnexpectedFailure: (Exception) -> Unit = {},
        action: suspend () -> Unit
    ) {
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e("MainViewModel", "Unexpected public-social action failure: ${error.message}", error)
                if (currentUserId.value == uid) onUnexpectedFailure(error)
            } finally {
                publicSocialActionJobs.remove(coroutineContext[Job])
            }
        }
        publicSocialActionJobs += job
        job.start()
    }

    private fun launchPublicFollowingAction(
        uid: String,
        onUnexpectedFailure: (Exception) -> Unit = {},
        action: suspend () -> Unit
    ) {
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e("MainViewModel", "Unexpected public-following action failure: ${error.message}", error)
                if (currentUserId.value == uid) onUnexpectedFailure(error)
            } finally {
                publicFollowingActionJobs.remove(coroutineContext[Job])
            }
        }
        publicFollowingActionJobs += job
        job.start()
    }
    fun setPublicProfileEnabled(enabled: Boolean) {
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid == null || repo == null) {
            publicProfileActionMessage.value = "Inicia sesión para activar un perfil público."
            return
        }
        if (isUpdatingPublicProfile.value) return
        isUpdatingPublicProfile.value = true
        publicProfileActionMessage.value = null
        launchPublicSocialAction(uid, onUnexpectedFailure = {
            isUpdatingPublicProfile.value = false
            publicProfileActionMessage.value = "No se pudo actualizar el perfil público: ${it.localizedMessage ?: "error inesperado"}"
        }) {
            val result = repo.setPublicProfileEnabled(enabled, uid)
            if (currentUserId.value == uid) {
                isUpdatingPublicProfile.value = false
                publicProfileActionMessage.value = result.fold(
                    onSuccess = {
                        if (enabled) "Perfil público activado. Se mostrarán tu nombre, biografía y avatar HTTPS sin credenciales ni parámetros."
                        else "Perfil retirado del descubrimiento. Las publicaciones ya compartidas siguen siendo públicas hasta que las borres."
                    },
                    onFailure = { "No se pudo actualizar el perfil público: ${it.localizedMessage ?: "error de conexión o permisos"}" }
                )
            }
        }
    }

    fun searchPublicProfiles(query: String) {
        val cleanQuery = query.take(PublicProfile.MAX_USERNAME_LENGTH + 1)
        publicProfileSearchState.value = publicProfileSearchState.value.copy(
            query = cleanQuery,
            profiles = emptyList(),
            isSearching = cleanQuery.trim().removePrefix("@").trim().length >= 2,
            message = null
        )
        publicProfileSearchJob?.cancel()
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid == null || repo == null) {
            publicProfileSearchState.value = publicProfileSearchState.value.copy(
                isSearching = false,
                message = "Inicia sesión para descubrir perfiles públicos."
            )
            return
        }
        if (cleanQuery.trim().removePrefix("@").trim().length < 2) {
            publicProfileSearchState.value = publicProfileSearchState.value.copy(isSearching = false)
            return
        }
        publicProfileSearchJob = viewModelScope.launch {
            delay(250)
            if (currentUserId.value != uid) return@launch
            val result = try {
                repo.searchPublicProfiles(cleanQuery)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
            result.fold(
                onSuccess = { profiles ->
                    if (currentUserId.value == uid && publicProfileSearchState.value.query == cleanQuery &&
                        publicAccountBlocksState.value.status == PublicAccountBlocksStatus.READY
                    ) {
                        publicProfileSearchState.value = publicProfileSearchState.value.copy(
                            profiles = profiles.filterNot { it.userId in publicAccountBlocksState.value.blockedUserIds },
                            isSearching = false,
                            message = if (profiles.isEmpty()) "No se encontraron perfiles públicos con ese nombre." else null
                        )
                    }
                },
                onFailure = { error ->
                    if (currentUserId.value == uid && publicProfileSearchState.value.query == cleanQuery) {
                        publicProfileSearchState.value = publicProfileSearchState.value.copy(
                            isSearching = false,
                            profiles = emptyList(),
                            message = "No se pudo buscar: ${error.localizedMessage ?: "error de conexión"}"
                        )
                    }
                }
            )
        }
    }

    fun openPublicProfileDetail(targetUserId: String, focusedPostId: String? = null) {
        val cleanTargetId = targetUserId.trim()
        val requestedFocusedPostId = focusedPostId?.trim()
        val cleanFocusedPostId = requestedFocusedPostId?.takeIf {
            it.matches(Regex("^public_post_[a-f0-9]{32}$"))
        }
        val uid = currentUserId.value
        val repo = socialRepository
        clearPublicAccountReportState()
        val previousPosts = publicProfileDetailState.value.posts
        publicProfileDetailSessionGeneration++
        val generation = publicProfileDetailSessionGeneration
        publicProfileDetailJob?.cancel()
        publicProfileDetailJob = null
        publicProfileDetailState.value = PublicProfileDetailState(
            targetUserId = cleanTargetId.takeIf { it.matches(Regex("^[a-zA-Z0-9_-]{1,128}$")) },
            focusedPostId = cleanFocusedPostId,
            status = PublicProfileDetailStatus.LOADING
        )
        releaseDetachedPublicProfilePosts(previousPosts)
        invalidateUnavailablePublicPostConversation()

        if (uid == null || repo == null || socialSyncState.value.origin != DataOrigin.CLOUD_REAL) {
            publicProfileDetailState.value = publicProfileDetailState.value.copy(
                status = PublicProfileDetailStatus.ERROR,
                message = "Inicia sesión para ver perfiles públicos."
            )
            return
        }
        if (!cleanTargetId.matches(Regex("^[a-zA-Z0-9_-]{1,128}$"))) {
            publicProfileDetailState.value = publicProfileDetailState.value.copy(
                status = PublicProfileDetailStatus.ERROR,
                message = "Este perfil público no está disponible."
            )
            return
        }
        if (requestedFocusedPostId != null && cleanFocusedPostId == null) {
            publicProfileDetailState.value = publicProfileDetailState.value.copy(
                status = PublicProfileDetailStatus.ERROR,
                message = "Esta publicación no está disponible."
            )
            return
        }
        if (publicAccountBlocksState.value.status != PublicAccountBlocksStatus.READY ||
            cleanTargetId in publicAccountBlocksState.value.blockedUserIds
        ) {
            publicProfileDetailState.value = publicProfileDetailState.value.copy(
                status = PublicProfileDetailStatus.ERROR,
                message = "Este perfil público no está disponible."
            )
            return
        }

        val detailJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val profileResult = repo.getDiscoverablePublicProfile(cleanTargetId, uid)
                if (!isCurrentPublicProfileDetailScope(uid, cleanTargetId, generation)) return@launch
                // A focused post has its own block-aware read rule. A deleted or hidden profile
                // may itself be unreadable to this viewer while an older public post remains visible.
                if (profileResult.isFailure && cleanFocusedPostId == null) {
                    publicProfileDetailState.value = publicProfileDetailState.value.copy(
                        status = PublicProfileDetailStatus.ERROR,
                        message = "Este perfil público no está disponible o no se pudo cargar."
                    )
                    return@launch
                }
                val profile = profileResult.getOrNull()
                if (profile == null && cleanTargetId != uid && cleanFocusedPostId == null) {
                    publicProfileDetailState.value = publicProfileDetailState.value.copy(
                        status = PublicProfileDetailStatus.ERROR,
                        message = "Este perfil público ya no está disponible."
                    )
                    return@launch
                }
                val notice = if (profile == null) {
                    if (cleanTargetId == uid) {
                        "Tu perfil público está desactivado. Las publicaciones anteriores siguen siendo públicas."
                    } else if (profileResult.isFailure) {
                        "No se pudo mostrar el perfil público. Se comprobará si esta publicación sigue disponible."
                    } else {
                        "El perfil público ya no está disponible. Se comprobará si esta publicación sigue siendo pública."
                    }
                } else {
                    null
                }
                publicProfileDetailState.value = publicProfileDetailState.value.copy(
                    profile = profile,
                    notice = notice
                )

                val focusedPostFlow: Flow<PublicPost?> = cleanFocusedPostId?.let { postId ->
                    flow {
                        val initialResult = repo.getPublicPostById(postId, cleanTargetId, uid)
                        if (!isCurrentPublicProfileDetailScope(uid, cleanTargetId, generation)) return@flow
                        val initialPost = initialResult.getOrElse { throw it }
                        emit(initialPost)
                        if (initialPost != null) {
                            emitAll(repo.observePublicPostById(postId, cleanTargetId, uid))
                        }
                    }
                } ?: flowOf(null)
                val detailPostsFlow = if (profile == null && cleanTargetId != uid && cleanFocusedPostId != null) {
                    focusedPostFlow.map { focusedPost -> focusedPost to emptyList() }
                } else {
                    // Render an authorized focused post without waiting for the profile feed listener.
                    val profilePostsFlow = repo.observePublicFeed(listOf(cleanTargetId))
                        .onStart { emit(emptyList()) }
                    focusedPostFlow.combine(profilePostsFlow) { focusedPost, posts -> focusedPost to posts }
                }
                detailPostsFlow
                    .collect { (focusedPost, posts) ->
                        if (!isCurrentPublicProfileDetailScope(uid, cleanTargetId, generation)) return@collect
                        val feedPosts = posts.filter { it.authorId == cleanTargetId && it.isValidPublicPost() }
                        val current = publicProfileDetailState.value
                        if (cleanFocusedPostId != null && focusedPost == null && current.focusedPostId == cleanFocusedPostId) {
                            val profileCheck = repo.getDiscoverablePublicProfile(cleanTargetId, uid)
                            if (!isCurrentPublicProfileDetailScope(uid, cleanTargetId, generation)) return@collect
                            if (cleanTargetId != uid && cleanFocusedPostId == null &&
                                profileCheck.isSuccess && profileCheck.getOrNull() == null
                            ) {
                                markPublicProfileDetailUnavailable(cleanTargetId)
                                return@collect
                            }
                            val visiblePosts = feedPosts.filterNot { it.id == cleanFocusedPostId }
                            val detachedPosts = current.posts.filterNot { old -> visiblePosts.any { it.id == old.id } }
                            publicProfileDetailState.value = current.copy(
                                status = PublicProfileDetailStatus.ERROR,
                                profile = profileCheck.getOrNull() ?: current.profile,
                                posts = visiblePosts,
                                message = if (profileCheck.isFailure) {
                                    "No se pudo comprobar esta publicación. Comprueba la conexión y vuelve a intentarlo."
                                } else {
                                    "Esta publicación ya no está disponible para tu cuenta."
                                }
                            )
                            releaseDetachedPublicProfilePosts(detachedPosts)
                            invalidateUnavailablePublicPostConversation()
                            return@collect
                        }
                        val validPosts = listOfNotNull(focusedPost) + feedPosts.filterNot { it.id == focusedPost?.id }
                        if (feedPosts.isEmpty() && focusedPost == null && cleanTargetId != uid) {
                            // An empty snapshot can mean either "no posts" or that Rules just hid
                            // this author's index. Recheck the profile so a new external block is
                            // shown as unavailable rather than as a genuinely empty profile.
                            val profileCheck = repo.getDiscoverablePublicProfile(cleanTargetId, uid)
                            if (!isCurrentPublicProfileDetailScope(uid, cleanTargetId, generation)) return@collect
                            if (profileCheck.isFailure || profileCheck.getOrNull() == null) {
                                markPublicProfileDetailUnavailable(cleanTargetId)
                                return@collect
                            }
                        }
                        val detachedPosts = current.posts.filterNot { old -> validPosts.any { it.id == old.id } }
                        publicProfileDetailState.value = current.copy(
                            status = if (validPosts.isEmpty()) PublicProfileDetailStatus.EMPTY else PublicProfileDetailStatus.READY,
                            posts = validPosts,
                            message = null
                        )
                        releaseDetachedPublicProfilePosts(detachedPosts)
                        invalidateUnavailablePublicPostConversation()
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("MainViewModel", "Public profile detail observer error: ${error.message}")
                if (isCurrentPublicProfileDetailScope(uid, cleanTargetId, generation)) {
                    val profileCheck = if (cleanTargetId != uid) {
                        repo.getDiscoverablePublicProfile(cleanTargetId, uid)
                    } else {
                        null
                    }
                    if (!isCurrentPublicProfileDetailScope(uid, cleanTargetId, generation)) return@launch
                    if (profileCheck?.isSuccess == true && profileCheck.getOrNull() == null) {
                        markPublicProfileDetailUnavailable(cleanTargetId)
                    } else {
                        val current = publicProfileDetailState.value
                        val visiblePosts = current.posts.filterNot { it.id == cleanFocusedPostId }
                        val detachedPosts = current.posts.filterNot { old -> visiblePosts.any { it.id == old.id } }
                        publicProfileDetailState.value = current.copy(
                            status = PublicProfileDetailStatus.ERROR,
                            posts = visiblePosts,
                            message = if (cleanFocusedPostId != null) {
                                "No se pudo comprobar esta publicación. Comprueba la conexión y vuelve a intentarlo."
                            } else {
                                "No se pudieron cargar las publicaciones públicas. Comprueba la conexión y vuelve a intentarlo."
                            }
                        )
                        releaseDetachedPublicProfilePosts(detachedPosts)
                        invalidateUnavailablePublicPostConversation()
                    }
                }
            } finally {
                if (publicProfileDetailJob === coroutineContext[Job]) publicProfileDetailJob = null
            }
        }
        publicProfileDetailJob = detailJob
        detailJob.start()
    }

    private fun markPublicProfileDetailUnavailable(targetUserId: String) {
        clearPublicAccountReportState()
        val hiddenCommentPost = publicPostCommentsStates.value.keys.any { postId ->
            activePublicPost(postId)?.authorId == targetUserId
        }
        val latest = publicProfileDetailState.value
        val detachedPosts = latest.posts
        publicProfileDetailState.value = latest.copy(
            status = PublicProfileDetailStatus.ERROR,
            profile = null,
            posts = emptyList(),
            message = "Este perfil público no está disponible."
        )
        removePublicFollowingFeedPostsByAuthor(targetUserId)
        retrySavedPublicPosts()
        if (hiddenCommentPost) stopPublicPostComments(clearState = true)
        releaseDetachedPublicProfilePosts(detachedPosts)
        invalidateUnavailablePublicPostConversation()
    }

    fun retryPublicProfileDetail() {
        val state = publicProfileDetailState.value
        state.targetUserId?.let { openPublicProfileDetail(it, state.focusedPostId) }
    }

    fun closePublicProfileDetail() {
        clearPublicAccountReportState()
        val previousPosts = publicProfileDetailState.value.posts
        publicProfileDetailSessionGeneration++
        publicProfileDetailJob?.cancel()
        publicProfileDetailJob = null
        publicProfileDetailState.value = PublicProfileDetailState()
        releaseDetachedPublicProfilePosts(previousPosts)
        invalidateUnavailablePublicPostConversation()
    }

    private fun isCurrentPublicProfileDetailScope(uid: String, targetUserId: String, generation: Long): Boolean =
        currentUserId.value == uid && socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
            publicProfileDetailSessionGeneration == generation &&
            publicAccountBlocksState.value.status == PublicAccountBlocksStatus.READY &&
            targetUserId !in publicAccountBlocksState.value.blockedUserIds &&
            publicProfileDetailState.value.targetUserId == targetUserId

    private fun releaseDetachedPublicProfilePosts(posts: List<PublicPost>) {
        posts.forEach { post ->
            val isInFollowing = publicFeedState.value.posts.any { it.id == post.id && it.isValidPublicPost() }
            val isInSavedPosts = savedPostsState.value.items.any { item ->
                item.postId == post.id && item.post?.isValidPublicPost() == true
            }
            if (!isInFollowing && !isInSavedPosts) {
                publicPostLikeJobs.remove(post.id)?.cancel()
                publicPostLikeStates.value = publicPostLikeStates.value - post.id
                publicPostSaveJobs.remove(post.id)?.cancel()
                publicPostSaveStates.value = publicPostSaveStates.value - post.id
            }
        }
    }

    private fun applyPublicBlockVisibility(
        blockedAuthorIds: Set<String>,
        keepUnavailableProfileOpen: Boolean = false
    ) {
        val activeComments = publicPostCommentsStates.value.entries.firstOrNull()
        if (activeComments != null) {
            val (postId, state) = activeComments
            val blockedCommentAuthors = blockedAuthorIds + publicPostCommentsAccessUnavailableAuthors
            val blockedParent = state.parentComment?.authorId?.let { it in blockedCommentAuthors } == true
            if (blockedParent) {
                stopPublicPostComments(clearState = true)
            } else {
                val visibleComments = visiblePublicPostComments(
                    mergePublicPostCommentPages(publicPostCommentsRecent, publicPostCommentsOlder),
                    blockedCommentAuthors
                )
                publicPostCommentsStates.value = mapOf(postId to state.copy(comments = visibleComments))
            }
        }
        val visibleStoryShares = publicStorySharesState.value.shares.filterNot { it.authorId in blockedAuthorIds }
        if (visibleStoryShares.size != publicStorySharesState.value.shares.size) {
            publicStorySharesState.value = publicStorySharesState.value.copy(shares = visibleStoryShares)
        }
        if (blockedAuthorIds.isEmpty()) return
        val detailPosts = publicProfileDetailState.value.posts
        val knownPosts = publicFeedCandidateSnapshot + publicFeedLatestSnapshot +
            publicFeedState.value.posts + detailPosts + savedPostsState.value.items.mapNotNull { it.post }
        val savedPostIdsByBlockedAuthor = savedPostsKnownAuthorsByPostId
            .filterValues { it in blockedAuthorIds }
            .keys
        val blockedPostIds = knownPosts.filter { it.authorId in blockedAuthorIds }
            .map { it.id }
            .toSet() + savedPostIdsByBlockedAuthor

        publicFeedCandidateSnapshot = publicFeedCandidateSnapshot.filterNot { it.authorId in blockedAuthorIds }
        publicFeedLatestSnapshot = publicFeedLatestSnapshot.filterNot { it.authorId in blockedAuthorIds }
        publicFeedVisiblePostCount = minOf(publicFeedVisiblePostCount, publicFeedCandidateSnapshot.size)
        val visiblePosts = publicFeedCandidateSnapshot.take(publicFeedVisiblePostCount)
        if (blockedPostIds.isNotEmpty() || publicFeedState.value.posts.any { it.authorId in blockedAuthorIds }) {
            val wasVisible = publicFeedState.value.status in setOf(PublicFeedStatus.READY, PublicFeedStatus.EMPTY)
            publicFeedState.value = publicFeedState.value.copy(
                status = if (!wasVisible) publicFeedState.value.status else
                    if (visiblePosts.isEmpty()) PublicFeedStatus.EMPTY else PublicFeedStatus.READY,
                posts = visiblePosts,
                hasMore = publicFeedCandidateSnapshot.size > visiblePosts.size,
                hasNewerPosts = publicFeedLatestSnapshot != publicFeedCandidateSnapshot
            )
        }
        savedPostsState.value = hideSavedPostsByAuthor(savedPostsState.value, blockedAuthorIds).copy(
            items = savedPostsState.value.items.map { item ->
                if (item.postId in savedPostIdsByBlockedAuthor) item.copy(post = null) else item
            }
        )
        publicProfileSearchState.value = publicProfileSearchState.value.copy(
            profiles = publicProfileSearchState.value.profiles.filterNot { it.userId in blockedAuthorIds }
        )
        if (publicProfileDetailState.value.targetUserId in blockedAuthorIds) {
            if (keepUnavailableProfileOpen) {
                val previous = publicProfileDetailState.value
                publicProfileDetailSessionGeneration++
                publicProfileDetailJob?.cancel()
                publicProfileDetailJob = null
                publicProfileDetailState.value = previous.copy(
                    status = PublicProfileDetailStatus.ERROR,
                    profile = null,
                    posts = emptyList(),
                    message = "Este perfil público no está disponible."
                )
                releaseDetachedPublicProfilePosts(detailPosts)
            } else {
                closePublicProfileDetail()
            }
        } else if (detailPosts.any { it.authorId in blockedAuthorIds }) {
            publicProfileDetailState.value = publicProfileDetailState.value.copy(
                posts = detailPosts.filterNot { it.authorId in blockedAuthorIds }
            )
            releaseDetachedPublicProfilePosts(detailPosts.filter { it.authorId in blockedAuthorIds })
        }
        if (blockedPostIds.any { it in publicPostCommentsStates.value }) {
            stopPublicPostComments(clearState = true)
        }
        if (blockedPostIds.isNotEmpty()) {
            clearPublicPostLikeStates()
            clearPublicPostSaveStates()
        }
        invalidateUnavailablePublicPostConversation()
    }

    fun setPublicAccountBlocked(
        targetUserId: String,
        targetUsername: String,
        targetAvatarUrl: String,
        shouldBlock: Boolean
    ) {
        val uid = currentUserId.value
        val repo = socialRepository
        val targetId = targetUserId.trim()
        val currentBlocks = publicAccountBlocksState.value
        if (uid == null || repo == null || socialSyncState.value.origin != DataOrigin.CLOUD_REAL) {
            publicAccountBlocksState.value = currentBlocks.copy(message = "Inicia sesión para gestionar las cuentas bloqueadas.")
            return
        }
        val isRecoverableUnblock = !shouldBlock &&
            currentBlocks.status == PublicAccountBlocksStatus.ERROR &&
            targetId in currentBlocks.blockedUserIds
        if (currentBlocks.status != PublicAccountBlocksStatus.READY && !isRecoverableUnblock) {
            publicAccountBlocksState.value = currentBlocks.copy(
                message = "La lista privada de cuentas bloqueadas no está disponible; inténtalo de nuevo."
            )
            return
        }
        if (!targetId.matches(Regex("^[a-zA-Z0-9_-]{1,128}$")) || targetId == uid) return
        val isCurrentlyBlocked = targetId in currentBlocks.blockedUserIds
        if (isCurrentlyBlocked == shouldBlock || targetId in currentBlocks.busyUserIds) return
        if (shouldBlock && currentBlocks.blocks.size >= PublicAccountBlock.MAX_BLOCKED_PUBLIC_ACCOUNTS) {
            publicAccountBlocksState.value = currentBlocks.copy(
                message = "Has alcanzado el límite de ${PublicAccountBlock.MAX_BLOCKED_PUBLIC_ACCOUNTS} cuentas bloqueadas."
            )
            return
        }

        val generation = publicAccountBlocksSessionGeneration
        publicAccountBlocksState.value = currentBlocks.copy(
            busyUserIds = currentBlocks.busyUserIds + targetId,
            message = null
        )
        fun finish(message: String) {
            if (!isCurrentPublicAccountBlocksSession(uid, generation)) return
            publicAccountBlocksState.value = publicAccountBlocksState.value.copy(
                busyUserIds = publicAccountBlocksState.value.busyUserIds - targetId,
                message = message
            )
            if (publicProfileDetailState.value.targetUserId == targetId) {
                publicProfileDetailState.value = publicProfileDetailState.value.copy(actionMessage = message)
            }
        }
        launchPublicSocialAction(uid, onUnexpectedFailure = { error ->
            finish("No se pudo actualizar el bloqueo: ${error.localizedMessage ?: "error inesperado"}")
        }) {
            val result = repo.setPublicAccountBlocked(
                targetUserId = targetId,
                shouldBlock = shouldBlock,
                targetUsername = targetUsername,
                targetAvatarUrl = targetAvatarUrl,
                blockerId = uid
            )
            if (!isCurrentPublicAccountBlocksSession(uid, generation)) return@launchPublicSocialAction
            result.fold(
                onSuccess = {
                    val oldState = publicAccountBlocksState.value
                    val isRecoveringInvalidList = !shouldBlock &&
                        oldState.status != PublicAccountBlocksStatus.READY
                    val updatedBlocks = if (shouldBlock) {
                        if (targetId in oldState.blockedUserIds) oldState.blocks else oldState.blocks +
                            PublicAccountBlock.pending(uid, targetId, targetUsername, targetAvatarUrl)
                    } else {
                        oldState.blocks.filterNot { it.blockedUserId == targetId }
                    }
                    val message = if (shouldBlock) {
                        "Cuenta bloqueada. Sus perfiles y publicaciones públicas quedan ocultos para ambos. El seguimiento eliminado no se restaurará al desbloquear."
                    } else {
                        "Cuenta desbloqueada. El seguimiento eliminado no se ha restaurado."
                    }
                    publicAccountBlocksState.value = oldState.copy(
                        status = if (isRecoveringInvalidList) oldState.status else PublicAccountBlocksStatus.READY,
                        blocks = updatedBlocks,
                        busyUserIds = oldState.busyUserIds - targetId,
                        message = if (isRecoveringInvalidList) {
                            "Registro eliminado. Se está volviendo a comprobar la lista privada."
                        } else message
                    )
                    if (isRecoveringInvalidList) {
                        retryPublicSocial()
                        return@fold
                    }
                    val updatedBlockedIds = publicAccountBlocksState.value.blockedUserIds
                    publicAccountBlocksLastIdsForSession = updatedBlockedIds
                    publicAccountBlocksContentGeneration++
                    applyPublicBlockVisibility(updatedBlockedIds)
                    startPublicFeedObserver(
                        uid = uid,
                        followedIds = followingEntries.value.map { it.followedId },
                        mutedAuthorIds = publicFeedPreferencesState.value.mutedAuthorIds,
                        blockedAuthorIds = publicAccountBlocksState.value.blockedUserIds
                    )
                    if (publicProfileDetailState.value.targetUserId == targetId && shouldBlock) {
                        closePublicProfileDetail()
                    }
                    // A block can revoke access to a previously hydrated saved-post body.
                    // An unblock must also fetch fresh server data, never revive the old cache.
                    retrySavedPublicPosts()
                },
                onFailure = { error ->
                    finish("No se pudo ${if (shouldBlock) "bloquear" else "desbloquear"} esta cuenta: ${error.localizedMessage ?: "error de conexión o permisos"}")
                }
            )
        }
    }

    fun setPublicAuthorMuted(targetUserId: String, targetName: String, shouldMute: Boolean) {
        val uid = currentUserId.value
        val repo = socialRepository
        val targetId = targetUserId.trim()
        val cleanName = targetName.trim().take(60).ifBlank { "esta cuenta" }
        val currentPreferences = publicFeedPreferencesState.value
        if (uid == null || repo == null || socialSyncState.value.origin != DataOrigin.CLOUD_REAL) {
            publicFeedPreferencesState.value = currentPreferences.copy(
                message = "Inicia sesión para cambiar las cuentas silenciadas."
            )
            return
        }
        if (currentPreferences.status != PublicFeedPreferencesStatus.READY) {
            publicFeedPreferencesState.value = currentPreferences.copy(
                message = "Las preferencias privadas todavía no están disponibles; el feed sigue pausado."
            )
            return
        }
        if (!targetId.matches(Regex("^[a-zA-Z0-9_-]{1,128}$")) || targetId == uid) return
        if ((targetId in currentPreferences.mutedAuthorIds) == shouldMute ||
            targetId in currentPreferences.busyAuthorIds
        ) return

        val preferencesGeneration = publicFeedPreferencesSessionGeneration
        publicFeedPreferencesState.value = currentPreferences.copy(
            busyAuthorIds = currentPreferences.busyAuthorIds + targetId,
            message = null
        )
        if (publicProfileDetailState.value.targetUserId == targetId) {
            publicProfileDetailState.value = publicProfileDetailState.value.copy(actionMessage = null)
        }
        fun finish(message: String) {
            if (!isCurrentPublicFeedPreferencesSession(uid, preferencesGeneration) ||
                publicFeedPreferencesState.value.status != PublicFeedPreferencesStatus.READY
            ) return
            publicFeedPreferencesState.value = publicFeedPreferencesState.value.copy(
                busyAuthorIds = publicFeedPreferencesState.value.busyAuthorIds - targetId,
                message = message
            )
            if (publicProfileDetailState.value.targetUserId == targetId) {
                publicProfileDetailState.value = publicProfileDetailState.value.copy(actionMessage = message)
            }
        }
        launchPublicSocialAction(uid, onUnexpectedFailure = { error ->
            finish("No se pudo actualizar la lista de cuentas silenciadas: ${error.localizedMessage ?: "error inesperado"}")
        }) {
            val result = repo.setPublicAuthorMuted(targetId, shouldMute, uid)
            if (!isCurrentPublicFeedPreferencesSession(uid, preferencesGeneration)) return@launchPublicSocialAction
            val message = result.fold(
                onSuccess = {
                    if (shouldMute) {
                        "$cleanName se ha silenciado solo en tu feed Siguiendo. No se ha bloqueado y sus publicaciones siguen disponibles en su perfil y en otras secciones."
                    } else {
                        "$cleanName vuelve a aparecer en tu feed Siguiendo cuando lo sigues."
                    }
                },
                onFailure = { error ->
                    "No se pudo ${if (shouldMute) "silenciar" else "quitar el silencio a"} $cleanName: ${error.localizedMessage ?: "error de conexión o permisos"}"
                }
            )
            finish(message)
        }
    }

    fun unfollowPublicAccount(entry: FollowingEntry) {
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid == null || repo == null || socialSyncState.value.origin != DataOrigin.CLOUD_REAL) {
            publicProfileSearchState.value = publicProfileSearchState.value.copy(
                message = "Inicia sesión para gestionar tus cuentas seguidas."
            )
            return
        }
        if (publicFeedPreferencesState.value.status != PublicFeedPreferencesStatus.READY ||
            publicAccountBlocksState.value.status != PublicAccountBlocksStatus.READY
        ) {
            publicProfileSearchState.value = publicProfileSearchState.value.copy(
                message = "La lista privada de cuentas seguidas todavía no está disponible; inténtalo de nuevo."
            )
            return
        }
        val targetId = entry.followedId
        if (!entry.belongsTo(uid, targetId) ||
            followingEntries.value.none { it.belongsTo(uid, targetId) }
        ) {
            publicProfileSearchState.value = publicProfileSearchState.value.copy(
                message = "Esta cuenta seguida ya no está disponible en tu lista actual."
            )
            return
        }
        val observedEntry = followingEntries.value.firstOrNull { it.belongsTo(uid, targetId) } ?: return
        val ownership = acquirePublicFollowingAction(targetId, uid) ?: return
        publicProfileSearchState.value = publicProfileSearchState.value.copy(
            busyUserIds = publicProfileSearchState.value.busyUserIds + targetId,
            message = null
        )
        fun finish(message: String) {
            finishPublicFollowingAction(targetId, ownership, message)
        }
        launchPublicFollowingAction(uid, onUnexpectedFailure = { error ->
            finish("No se pudo dejar de seguir esta cuenta: ${error.localizedMessage ?: "error inesperado"}")
        }) {
            val result = publicFollowingMutation?.invoke(targetId, false, uid)
                ?: repo.setFollowing(targetId, false, uid)
            result.fold(
                onSuccess = {
                    finish("Has dejado de seguir a @${observedEntry.followedUsername.ifBlank { "esta cuenta" }}.")
                },
                onFailure = { error ->
                    finish("No se pudo dejar de seguir esta cuenta: ${error.localizedMessage ?: "error de conexión o permisos"}")
                }
            )
        }
    }

    fun setFollowing(profile: PublicProfile, shouldFollow: Boolean) {
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid == null || repo == null) {
            publicProfileSearchState.value = publicProfileSearchState.value.copy(
                message = "Inicia sesión para seguir perfiles."
            )
            return
        }
        if (!profile.belongsTo(profile.userId) || profile.userId == uid) return
        val targetId = profile.userId
        val ownership = acquirePublicFollowingAction(targetId, uid) ?: return
        publicProfileSearchState.value = publicProfileSearchState.value.copy(
            busyUserIds = publicProfileSearchState.value.busyUserIds + targetId,
            message = null
        )
        if (publicProfileDetailState.value.targetUserId == targetId) {
            publicProfileDetailState.value = publicProfileDetailState.value.copy(actionMessage = null)
        }
        launchPublicFollowingAction(uid, onUnexpectedFailure = {
            finishPublicFollowingAction(
                targetId,
                ownership,
                "No se pudo actualizar el seguimiento: ${it.localizedMessage ?: "error inesperado"}"
            )
        }) {
            val result = publicFollowingMutation?.invoke(targetId, shouldFollow, uid)
                ?: repo.setFollowing(targetId, shouldFollow, uid)
            val message = result.fold(
                onSuccess = { if (shouldFollow) "Ahora sigues a @${profile.username}." else "Has dejado de seguir a @${profile.username}." },
                onFailure = { "No se pudo actualizar el seguimiento: ${it.localizedMessage ?: "perfil no disponible"}" }
            )
            finishPublicFollowingAction(targetId, ownership, message)
        }
    }

    fun publishPublicPost(
        text: String,
        imageUri: Uri? = null,
        contentResolver: ContentResolver? = null,
        videoUri: Uri? = null
    ) {
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid == null || repo == null) {
            publicFeedState.value = publicFeedState.value.copy(actionMessage = "Inicia sesión para publicar.")
            return
        }
        if (text.isBlank() && imageUri == null && videoUri == null) {
            publicFeedState.value = publicFeedState.value.copy(
                actionMessage = "Escribe algo o añade una foto o vídeo antes de publicar."
            )
            return
        }
        if (imageUri != null && videoUri != null) {
            publicFeedState.value = publicFeedState.value.copy(
                actionMessage = "Una publicación solo puede incluir una foto o un vídeo."
            )
            return
        }
        if (publicFeedState.value.isPublishing) return
        publicFeedState.value = publicFeedState.value.copy(isPublishing = true, actionMessage = null)
        launchPublicSocialAction(uid, onUnexpectedFailure = {
            publicFeedState.value = publicFeedState.value.copy(
                isPublishing = false,
                actionMessage = "No se pudo publicar: ${it.localizedMessage ?: "error inesperado"}"
            )
        }) {
            val image = imageUri?.let { uri ->
                PublicPostImagePayload.readFrom(
                    checkNotNull(contentResolver) { "No se pudo leer la imagen seleccionada" },
                    uri
                )
            }
            val video = videoUri?.let { uri ->
                PublicPostVideoPayload.readFrom(
                    checkNotNull(contentResolver) { "No se pudo leer el vídeo seleccionado" },
                    uri
                )
            }
            val result = repo.createPublicPost(text, uid, image, video)
            if (currentUserId.value == uid) {
                publicFeedState.value = publicFeedState.value.copy(
                    isPublishing = false,
                    actionMessage = result.fold(
                        onSuccess = {
                            if (video != null) "Vídeo compartido públicamente."
                            else "Publicación compartida públicamente."
                        },
                        onFailure = { "No se pudo publicar: ${it.localizedMessage ?: "perfil público inactivo o error de conexión"}" }
                    ),
                    publishSuccessToken = if (result.isSuccess) publicFeedState.value.publishSuccessToken + 1 else publicFeedState.value.publishSuccessToken
                )
            }
        }
    }

    fun beginEditPublicPost(post: PublicPost) {
        val uid = currentUserId.value ?: return
        if (socialSyncState.value.origin != DataOrigin.CLOUD_REAL || publicPostEditState.value.isSaving) return
        val activePost = activePublicPost(post.id) ?: return
        if (activePost.authorId != uid || !activePost.isValidPublicPost()) return
        val generation = ++publicPostEditSessionGeneration
        publicPostEditState.value = PublicPostEditState(
            postId = activePost.id,
            originalText = activePost.text,
            draft = activePost.text,
            allowBlankText = activePost.imagePath.isNotBlank() || activePost.videoPath.isNotBlank(),
            sessionGeneration = generation
        )
    }

    fun updatePublicPostEditDraft(text: String) {
        val state = publicPostEditState.value
        if (!state.isOpen || state.isSaving) return
        if (text.length > PublicPost.MAX_TEXT_LENGTH) {
            publicPostEditState.value = state.copy(
                message = "El texto no puede superar ${PublicPost.MAX_TEXT_LENGTH} caracteres."
            )
            return
        }
        publicPostEditState.value = state.copy(draft = text, message = null)
    }

    fun cancelPublicPostEdit() {
        if (publicPostEditState.value.isSaving) return
        clearPublicPostEditState()
    }

    fun savePublicPostEdit() {
        val state = publicPostEditState.value
        val postId = state.postId ?: return
        val uid = currentUserId.value ?: return
        val repo = socialRepository ?: return
        if (state.isSaving) return
        if (!isCurrentPublicPostEditScope(uid, postId, state.sessionGeneration)) {
            clearPublicPostEditStateIfCurrent(postId, state.sessionGeneration)
            return
        }
        val cleanText = state.draft.trim()
        if ((!state.allowBlankText && cleanText.isBlank()) || cleanText.length > PublicPost.MAX_TEXT_LENGTH) {
            publicPostEditState.value = state.copy(
                message = if (state.allowBlankText) {
                    "El texto no puede superar ${PublicPost.MAX_TEXT_LENGTH} caracteres."
                } else {
                    "Escribe un texto de 1 a ${PublicPost.MAX_TEXT_LENGTH} caracteres."
                }
            )
            return
        }
        publicPostEditState.value = state.copy(isSaving = true, message = null)
        launchPublicSocialAction(uid, onUnexpectedFailure = {
            if (isCurrentPublicPostEditScope(uid, postId, state.sessionGeneration)) {
                publicPostEditState.value = publicPostEditState.value.copy(
                    isSaving = false,
                    message = "No se pudo editar la publicación. Comprueba la conexión e inténtalo de nuevo."
                )
            } else {
                clearPublicPostEditStateIfCurrent(postId, state.sessionGeneration)
            }
        }) {
            val result = repo.editPublicPost(postId, cleanText, uid)
            if (!isCurrentPublicPostEditScope(uid, postId, state.sessionGeneration)) {
                clearPublicPostEditStateIfCurrent(postId, state.sessionGeneration)
                return@launchPublicSocialAction
            }
            result.fold(
                onSuccess = { updatedPost ->
                    if (updatedPost.id != postId || updatedPost.authorId != uid || !updatedPost.isValidPublicPost()) {
                        publicPostEditState.value = publicPostEditState.value.copy(
                            isSaving = false,
                            message = "No se pudo confirmar la publicación editada. Vuelve a intentarlo."
                        )
                    } else {
                        replacePublicFollowingFeedPost(updatedPost)
                        savedPostsState.value = savedPostsState.value.copy(
                            items = savedPostsState.value.items.map { item ->
                                if (item.postId == postId && item.post != null) item.copy(post = updatedPost) else item
                            }
                        )
                        publicProfileDetailState.value = publicProfileDetailState.value.copy(
                            posts = publicProfileDetailState.value.posts.map { if (it.id == postId) updatedPost else it }
                        )
                        clearPublicPostEditStateIfCurrent(postId, state.sessionGeneration)
                    }
                },
                onFailure = {
                    if (isCurrentPublicPostEditScope(uid, postId, state.sessionGeneration)) {
                        publicPostEditState.value = publicPostEditState.value.copy(
                            isSaving = false,
                            message = "No se pudo editar la publicación. Comprueba la conexión e inténtalo de nuevo."
                        )
                    } else {
                        clearPublicPostEditStateIfCurrent(postId, state.sessionGeneration)
                    }
                }
            )
        }
    }

    private fun isCurrentPublicPostEditScope(uid: String, postId: String, sessionGeneration: Long): Boolean {
        val state = publicPostEditState.value
        val post = activePublicPost(postId) ?: return false
        return currentUserId.value == uid &&
            socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
            state.postId == postId && state.sessionGeneration == sessionGeneration &&
            publicPostEditSessionGeneration == sessionGeneration &&
            post.authorId == uid && post.isValidPublicPost() &&
            postId !in publicFeedState.value.deletingPostIds
    }

    private fun clearPublicPostEditStateIfCurrent(postId: String, sessionGeneration: Long) {
        val state = publicPostEditState.value
        if (state.postId == postId && state.sessionGeneration == sessionGeneration) clearPublicPostEditState()
    }

    private fun clearPublicPostEditState() {
        publicPostEditSessionGeneration++
        publicPostEditState.value = PublicPostEditState()
    }

    private fun invalidateUnavailablePublicPostEdit() {
        val state = publicPostEditState.value
        val postId = state.postId ?: return
        if (!isCurrentPublicPostEditScope(
                currentUserId.value ?: "",
                postId,
                state.sessionGeneration
            )
        ) clearPublicPostEditStateIfCurrent(postId, state.sessionGeneration)
    }

    fun deletePublicPost(postId: String) {
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid == null || repo == null) return
        if (postId in publicFeedState.value.deletingPostIds) return
        val detailGeneration = publicProfileDetailSessionGeneration.takeIf {
            publicProfileDetailState.value.posts.any { post -> post.id == postId }
        }
        if (detailGeneration != null) {
            publicProfileDetailState.value = publicProfileDetailState.value.copy(actionMessage = null)
        }
        if (postId in publicPostCommentsStates.value) stopPublicPostComments(clearState = true)
        publicPostSaveJobs.remove(postId)?.cancel()
        publicPostSaveStates.value = publicPostSaveStates.value - postId
        publicFeedState.value = publicFeedState.value.copy(
            deletingPostIds = publicFeedState.value.deletingPostIds + postId,
            actionMessage = null
        )
        invalidateUnavailablePublicPostEdit()
        launchPublicSocialAction(uid, onUnexpectedFailure = {
            publicFeedState.value = publicFeedState.value.copy(
                deletingPostIds = publicFeedState.value.deletingPostIds - postId,
                actionMessage = "No se pudo borrar la publicación: ${it.localizedMessage ?: "error inesperado"}"
            )
            if (detailGeneration != null && publicProfileDetailSessionGeneration == detailGeneration) {
                publicProfileDetailState.value = publicProfileDetailState.value.copy(
                    actionMessage = "No se pudo borrar la publicación. Vuelve a intentarlo."
                )
            }
        }) {
            val result = repo.deletePublicPost(postId, uid)
            if (currentUserId.value == uid) {
                if (result.isSuccess) {
                    removePublicFollowingFeedPost(postId)
                    savedPostsState.value = savedPostsState.value.copy(
                        items = savedPostsState.value.items.map { item ->
                            if (item.postId == postId) item.copy(post = null) else item
                        }
                    )
                    val detail = publicProfileDetailState.value
                    if (detail.posts.any { it.id == postId }) {
                        val remainingProfilePosts = detail.posts.filterNot { it.id == postId }
                        publicProfileDetailState.value = detail.copy(
                            status = if (remainingProfilePosts.isEmpty()) PublicProfileDetailStatus.EMPTY else detail.status,
                            posts = remainingProfilePosts,
                            focusedPostId = detail.focusedPostId.takeUnless { it == postId }
                        )
                    }
                    invalidateUnavailablePublicPostConversation()
                }
                if (detailGeneration != null && publicProfileDetailSessionGeneration == detailGeneration) {
                    publicProfileDetailState.value = publicProfileDetailState.value.copy(
                        actionMessage = if (result.isSuccess) "Publicación eliminada."
                        else "No se pudo borrar la publicación. Vuelve a intentarlo."
                    )
                }
                publicFeedState.value = publicFeedState.value.copy(
                    deletingPostIds = publicFeedState.value.deletingPostIds - postId,
                    actionMessage = result.fold(
                        onSuccess = { "Publicación eliminada." },
                        onFailure = { "No se pudo borrar la publicación: ${it.localizedMessage ?: "error de conexión"}" }
                    )
                )
            }
        }
    }

    fun openPublicContentReport(target: PublicContentReportTarget) {
        val uid = currentUserId.value ?: return
        if (publicContentReportState.value.isSubmitting) return
        if (socialSyncState.value.origin != DataOrigin.CLOUD_REAL ||
            !target.isValid() || !isReportablePublicContentTarget(target, uid)
        ) return
        publicContentReportSessionGeneration++
        publicContentReportState.value = PublicContentReportState(target = target)
    }

    fun selectPublicContentReportReason(reason: PublicContentReportReason) {
        val current = publicContentReportState.value
        if (current.target == null || current.isSubmitting || current.submission != null) return
        publicContentReportState.value = current.copy(reason = reason, errorMessage = null)
    }

    fun dismissPublicContentReport() {
        if (publicContentReportState.value.isSubmitting) return
        clearPublicContentReportState()
    }

    fun submitPublicContentReport() {
        val uid = currentUserId.value
        val repo = socialRepository
        val current = publicContentReportState.value
        val target = current.target ?: return
        val reason = current.reason ?: return
        if (current.isSubmitting || current.submission != null) return
        if (uid == null || repo == null || socialSyncState.value.origin != DataOrigin.CLOUD_REAL) {
            publicContentReportState.value = current.copy(
                errorMessage = "Inicia sesión para enviar un reporte."
            )
            return
        }
        if (!isReportablePublicContentTarget(target, uid)) {
            publicContentReportState.value = current.copy(
                errorMessage = "Este contenido ya no está disponible para denunciar."
            )
            return
        }

        val sessionGeneration = publicContentReportSessionGeneration
        publicContentReportState.value = current.copy(isSubmitting = true, errorMessage = null)
        launchPublicSocialAction(
            uid,
            onUnexpectedFailure = { error ->
                if (isCurrentPublicContentReportScope(uid, target, sessionGeneration)) {
                    publicContentReportState.value = publicContentReportState.value.copy(
                        isSubmitting = false,
                        errorMessage = "No se pudo guardar el reporte. Inténtalo de nuevo."
                    )
                }
                Log.w("MainViewModel", "Unexpected public-content report failure: ${error.message}")
            }
        ) {
            try {
                val result = repo.submitPublicContentReport(target, reason, uid)
                if (isCurrentPublicContentReportScope(uid, target, sessionGeneration)) {
                    result.fold(
                        onSuccess = { submission ->
                            publicContentReportState.value = publicContentReportState.value.copy(
                                isSubmitting = false,
                                submission = submission,
                                errorMessage = null
                            )
                        },
                        onFailure = {
                            publicContentReportState.value = publicContentReportState.value.copy(
                                isSubmitting = false,
                                errorMessage = "No se pudo guardar el reporte. Comprueba la conexión e inténtalo de nuevo."
                            )
                        }
                    )
                }
            } finally {
                clearUnavailablePublicContentReportIfCurrent(target, sessionGeneration)
            }
        }
    }

    private fun isReportablePublicContentTarget(target: PublicContentReportTarget, uid: String): Boolean {
        val post = activePublicPost(target.postId) ?: return false
        val commentId = target.commentId ?: return post.authorId != uid
        val state = publicPostCommentsStates.value[target.postId] ?: return false
        if (state.status != PublicPostCommentsStatus.READY) return false
        val parentId = target.parentCommentId
        val comment = if (parentId.isEmpty()) {
            state.parentComment?.takeIf { it.id == commentId }
                ?: if (state.parentComment == null) state.comments.firstOrNull { it.id == commentId } else null
        } else {
            val parent = state.parentComment ?: return false
            if (parent.id != parentId || !parent.belongsToConversation(target.postId, "")) return false
            state.comments.firstOrNull { it.id == commentId }
        } ?: return false
        return !comment.isDeleted && comment.authorId != uid &&
            comment.belongsToConversation(target.postId, parentId)
    }

    private fun isCurrentPublicContentReportScope(
        uid: String,
        target: PublicContentReportTarget,
        sessionGeneration: Long
    ): Boolean = currentUserId.value == uid &&
        socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
        publicContentReportSessionGeneration == sessionGeneration &&
        publicContentReportState.value.target == target &&
        isReportablePublicContentTarget(target, uid)

    private fun clearUnavailablePublicContentReportIfCurrent(
        target: PublicContentReportTarget,
        sessionGeneration: Long
    ) {
        val uid = currentUserId.value ?: return
        if (publicContentReportSessionGeneration == sessionGeneration &&
            publicContentReportState.value.target == target &&
            !isReportablePublicContentTarget(target, uid)
        ) {
            clearPublicContentReportState()
        }
    }

    fun openPublicAccountReport(target: PublicAccountReportTarget) {
        val uid = currentUserId.value ?: return
        if (publicAccountReportState.value.isSubmitting) return
        if (socialSyncState.value.origin != DataOrigin.CLOUD_REAL ||
            !target.isValid() || !isReportablePublicAccountTarget(target, uid)
        ) return
        publicAccountReportSessionGeneration++
        publicAccountReportState.value = PublicAccountReportState(target = target)
    }

    fun selectPublicAccountReportReason(reason: PublicContentReportReason) {
        val current = publicAccountReportState.value
        if (current.target == null || current.isSubmitting || current.submission != null) return
        publicAccountReportState.value = current.copy(reason = reason, errorMessage = null)
    }

    fun dismissPublicAccountReport() {
        if (publicAccountReportState.value.isSubmitting) return
        clearPublicAccountReportState()
    }

    fun submitPublicAccountReport() {
        val uid = currentUserId.value
        val repo = socialRepository
        val current = publicAccountReportState.value
        val target = current.target ?: return
        val reason = current.reason ?: return
        if (current.isSubmitting || current.submission != null) return
        if (uid == null || repo == null || socialSyncState.value.origin != DataOrigin.CLOUD_REAL) {
            publicAccountReportState.value = current.copy(errorMessage = "Inicia sesión para enviar un reporte.")
            return
        }
        if (!isReportablePublicAccountTarget(target, uid)) {
            publicAccountReportState.value = current.copy(
                errorMessage = "Esta cuenta ya no está disponible para denunciar."
            )
            return
        }

        val sessionGeneration = publicAccountReportSessionGeneration
        publicAccountReportState.value = current.copy(isSubmitting = true, errorMessage = null)
        launchPublicSocialAction(
            uid,
            onUnexpectedFailure = { error ->
                if (isCurrentPublicAccountReportScope(uid, target, sessionGeneration)) {
                    publicAccountReportState.value = publicAccountReportState.value.copy(
                        isSubmitting = false,
                        errorMessage = "No se pudo guardar el reporte. Inténtalo de nuevo."
                    )
                }
                Log.w("MainViewModel", "Unexpected public-account report failure: ${error.message}")
            }
        ) {
            try {
                val result = repo.submitPublicAccountReport(target, reason, uid)
                if (isCurrentPublicAccountReportScope(uid, target, sessionGeneration)) {
                    result.fold(
                        onSuccess = { submission ->
                            publicAccountReportState.value = publicAccountReportState.value.copy(
                                isSubmitting = false,
                                submission = submission,
                                errorMessage = null
                            )
                        },
                        onFailure = {
                            publicAccountReportState.value = publicAccountReportState.value.copy(
                                isSubmitting = false,
                                errorMessage = "No se pudo guardar el reporte. Comprueba la conexión e inténtalo de nuevo."
                            )
                        }
                    )
                }
            } finally {
                clearUnavailablePublicAccountReportIfCurrent(target, sessionGeneration)
            }
        }
    }

    private fun isReportablePublicAccountTarget(target: PublicAccountReportTarget, uid: String): Boolean {
        val detail = publicProfileDetailState.value
        return target.isValid() && target.accountId != uid &&
            socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
            publicAccountBlocksState.value.status == PublicAccountBlocksStatus.READY &&
            target.accountId !in publicAccountBlocksState.value.blockedUserIds &&
            detail.targetUserId == target.accountId &&
            detail.status in setOf(PublicProfileDetailStatus.READY, PublicProfileDetailStatus.EMPTY) &&
            detail.profile?.belongsTo(target.accountId) == true
    }

    private fun isCurrentPublicAccountReportScope(
        uid: String,
        target: PublicAccountReportTarget,
        sessionGeneration: Long
    ): Boolean = currentUserId.value == uid &&
        socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
        publicAccountReportSessionGeneration == sessionGeneration &&
        publicAccountReportState.value.target == target &&
        isReportablePublicAccountTarget(target, uid)

    private fun clearUnavailablePublicAccountReportIfCurrent(
        target: PublicAccountReportTarget,
        sessionGeneration: Long
    ) {
        val uid = currentUserId.value ?: return
        if (publicAccountReportSessionGeneration == sessionGeneration &&
            publicAccountReportState.value.target == target &&
            !isReportablePublicAccountTarget(target, uid)
        ) {
            clearPublicAccountReportState()
        }
    }

    fun retryPublicSocial() {
        val uid = currentUserId.value ?: return
        stopPublicPostComments(clearState = true)
        clearPublicPostLikeStates()
        clearPublicPostSaveStates()
        stopSavedPostsObserver()
        publicProfileJob?.cancel()
        followingJob?.cancel()
        publicFeedObserverGeneration++
        publicFeedJob?.cancel()
        publicFeedJob = null
        publicFeedObservedAuthors = null
        clearPublicFollowingFeedPagination(clearDeletedPostIds = false)
        publicFeedState.value = publicFeedState.value.copy(
            status = PublicFeedStatus.LOADING,
            posts = emptyList(),
            message = null,
            hasMore = false,
            hasNewerPosts = false
        )
        startPublicSocialObservers(uid)
    }

    private fun clearPublicPostSaveStates() {
        publicPostSaveSessionGeneration++
        publicPostSaveJobs.values.toList().forEach { it.cancel() }
        publicPostSaveJobs.clear()
        publicPostSaveStates.value = emptyMap()
    }

    private fun stopSavedPostsObserver() {
        stopSavedPostsMarkerObserver()
        savedPostsAccessSessionGeneration++
        savedPostsAccessObserverGeneration++
        savedPostsAccessObserverJob?.cancel()
        savedPostsAccessObserverJob = null
        savedPostsAccessObservedScope = null
        savedPostsAccessObservedUserId = null
        savedPostsAccessObservedAuthors = emptySet()
        savedPostsKnownAuthorsByPostId.clear()
        savedPostsAccessStatesByAuthor = emptyMap()
        savedPostsAccessUnavailableAuthors.clear()
    }

    private fun stopSavedPostsMarkerObserver() {
        savedPostsLifecycleGeneration++
        savedPostsObserverJob?.cancel()
        savedPostsObserverJob = null
        savedPostsLoadMoreJob?.cancel()
        savedPostsLoadMoreJob = null
        savedPostsActionJobs.toList().forEach { it.cancel() }
        savedPostsActionJobs.clear()
        savedPostsObservedScope = null
        savedPostsRecentPageIds = emptyList()
        savedPostsHasLoadedOlderPage = false
        savedPostsState.value = SavedPostsState()
        invalidateUnavailablePublicPostConversation()
    }

    private fun sanitizeSavedPostsForBlockState(state: SavedPostsState): SavedPostsState {
        val blocks = publicAccountBlocksState.value
        return if (blocks.status == PublicAccountBlocksStatus.READY) {
            hideSavedPostsByAuthor(state, blocks.blockedUserIds + savedPostsAccessUnavailableAuthors)
        } else {
            state.copy(items = state.items.map { it.copy(post = null) })
        }
    }

    private fun rememberSavedPostsAuthors(items: List<SavedPostItem>) {
        val currentPostIds = items.mapTo(mutableSetOf()) { it.postId }
        savedPostsKnownAuthorsByPostId.keys.retainAll(currentPostIds)
        items.forEach { item ->
            item.post?.authorId?.takeIf(String::isNotBlank)?.let { authorId ->
                savedPostsKnownAuthorsByPostId[item.postId] = authorId
            }
        }
    }

    private fun updateSavedPostsAccessObserver(uid: String) {
        val repo = socialRepository ?: return
        val authors = savedPostsKnownAuthorsByPostId.values
            .asSequence()
            .filter { it != uid }
            .toSortedSet()
        val scope = "saved-access::$uid::$savedPostsAccessSessionGeneration"
        if (authors.isEmpty()) {
            savedPostsAccessObserverGeneration++
            savedPostsAccessObserverJob?.cancel()
            savedPostsAccessObserverJob = null
            savedPostsAccessObservedScope = scope
            savedPostsAccessObservedUserId = uid
            savedPostsAccessObservedAuthors = emptySet()
            savedPostsAccessStatesByAuthor = emptyMap()
            savedPostsAccessUnavailableAuthors.clear()
            return
        }
        if (savedPostsAccessObserverJob?.isActive == true &&
            savedPostsAccessObservedScope == scope &&
            savedPostsAccessObservedUserId == uid &&
            savedPostsAccessObservedAuthors == authors
        ) return

        savedPostsAccessObserverJob?.cancel()
        val observerGeneration = ++savedPostsAccessObserverGeneration
        val sessionGeneration = savedPostsAccessSessionGeneration
        savedPostsAccessObservedScope = scope
        savedPostsAccessObservedUserId = uid
        savedPostsAccessObservedAuthors = authors
        savedPostsAccessStatesByAuthor = savedPostsAccessStatesByAuthor.filterKeys { it in authors }
        savedPostsAccessUnavailableAuthors.retainAll(authors)

        savedPostsAccessObserverJob = viewModelScope.launch {
            repo.observePublicAuthorAccess(authors.toList())
                .catch { error ->
                    if (error is CancellationException) throw error
                    if (isCurrentSavedPostsAccessScope(uid, scope, authors, observerGeneration, sessionGeneration)) {
                        Log.w("MainViewModel", "Saved-post author access observer error: ${error.message}")
                        savedPostsAccessUnavailableAuthors.addAll(authors)
                        applyPublicBlockVisibility(authors, keepUnavailableProfileOpen = true)
                        savedPostsState.value = savedPostsState.value.copy(
                            message = "No se pudo comprobar el acceso a algunas publicaciones guardadas. Actualiza para volver a intentarlo."
                        )
                    }
                }
                .collect { accessByAuthor ->
                    if (!isCurrentSavedPostsAccessScope(uid, scope, authors, observerGeneration, sessionGeneration)) {
                        return@collect
                    }
                    val previousAccess = savedPostsAccessStatesByAuthor
                    val previouslyUnavailable = savedPostsAccessUnavailableAuthors.intersect(authors)
                    val deniedAuthors = (authors - accessByAuthor.keys) +
                        accessByAuthor.filterValues { !it.canRead }.keys
                    savedPostsAccessStatesByAuthor = accessByAuthor.filterKeys { it in authors }
                    savedPostsAccessUnavailableAuthors.removeAll(authors)
                    savedPostsAccessUnavailableAuthors.addAll(deniedAuthors)

                    if (deniedAuthors.isNotEmpty()) {
                        applyPublicBlockVisibility(deniedAuthors, keepUnavailableProfileOpen = true)
                    } else {
                        savedPostsState.value = sanitizeSavedPostsForBlockState(savedPostsState.value)
                    }

                    val accessRecoveredOrChanged = authors.any { authorId ->
                        accessByAuthor[authorId]?.canRead == true &&
                            (previousAccess[authorId] != accessByAuthor[authorId] || authorId in previouslyUnavailable)
                    }
                    if (accessRecoveredOrChanged && savedPostsState.value.status != SavedPostsStatus.LOADING) {
                        retrySavedPublicPosts()
                    }
                }
        }
    }

    private fun isCurrentSavedPostsAccessScope(
        uid: String,
        scope: String,
        authors: Set<String>,
        observerGeneration: Long,
        sessionGeneration: Long
    ): Boolean = currentUserId.value == uid &&
        socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
        savedPostsAccessSessionGeneration == sessionGeneration &&
        savedPostsAccessObserverGeneration == observerGeneration &&
        savedPostsAccessObservedScope == scope &&
        savedPostsAccessObservedUserId == uid &&
        savedPostsAccessObservedAuthors == authors

    private fun startSavedPostsObserver(uid: String) {
        val repo = socialRepository ?: return
        if (savedPostsObserverJob?.isActive == true &&
            savedPostsObservedScope?.startsWith("saved::$uid::") == true
        ) return
        stopSavedPostsMarkerObserver()
        val lifecycleGeneration = savedPostsLifecycleGeneration
        val blockGeneration = publicAccountBlocksContentGeneration
        val scope = "saved::$uid::$lifecycleGeneration"
        savedPostsObservedScope = scope
        savedPostsState.value = SavedPostsState(status = SavedPostsStatus.LOADING)
        updateSavedPostsAccessObserver(uid)
        savedPostsObserverJob = viewModelScope.launch {
            repo.observeSavedPublicPosts(SavedPostsPaging.PAGE_SIZE)
                .catch { error ->
                    if (currentUserId.value == uid && savedPostsObservedScope == scope &&
                        publicAccountBlocksContentGeneration == blockGeneration
                    ) {
                        savedPostsState.value = SavedPostsState(
                            status = SavedPostsStatus.ERROR,
                            message = "No se pudieron cargar tus guardados. Vuelve a intentarlo."
                        )
                        invalidateUnavailablePublicPostConversation()
                    }
                }
                .collect { page ->
                    if (currentUserId.value != uid || savedPostsObservedScope != scope ||
                        publicAccountBlocksContentGeneration != blockGeneration
                    ) return@collect
                    val merge = mergeLiveSavedPostsPage(
                        currentState = savedPostsState.value,
                        page = page,
                        previousRecentPageIds = savedPostsRecentPageIds,
                        hasLoadedOlderPage = savedPostsHasLoadedOlderPage,
                        isLoadMoreInFlight = savedPostsLoadMoreJob?.isActive == true
                    )
                    if (merge.pageBoundaryChanged) {
                        savedPostsLoadMoreJob?.cancel()
                        savedPostsLoadMoreJob = null
                        savedPostsHasLoadedOlderPage = false
                    }
                    savedPostsRecentPageIds = merge.recentPageIds
                    rememberSavedPostsAuthors(merge.state.items)
                    savedPostsState.value = sanitizeSavedPostsForBlockState(merge.state)
                    updateSavedPostsAccessObserver(uid)
                    invalidateUnavailablePublicPostConversation()
                }
        }
    }

    fun retrySavedPublicPosts() {
        val uid = currentUserId.value ?: return
        stopSavedPostsMarkerObserver()
        startSavedPostsObserver(uid)
    }

    fun loadMoreSavedPublicPosts() {
        val uid = currentUserId.value ?: return
        val repo = socialRepository ?: return
        val state = savedPostsState.value
        val cursor = state.cursor ?: return
        if (state.status != SavedPostsStatus.READY || !state.hasMore || state.isLoadingMore) return
        val scope = savedPostsObservedScope ?: return
        val lifecycleGeneration = savedPostsLifecycleGeneration
        val blockGeneration = publicAccountBlocksContentGeneration
        if (savedPostsLoadMoreJob?.isActive == true) return
        savedPostsState.value = state.copy(isLoadingMore = true, message = null)
        savedPostsLoadMoreJob = viewModelScope.launch {
            try {
                val result = repo.fetchOlderSavedPublicPostsPage(cursor, SavedPostsPaging.PAGE_SIZE)
                if (currentUserId.value != uid || savedPostsLifecycleGeneration != lifecycleGeneration ||
                    publicAccountBlocksContentGeneration != blockGeneration ||
                    savedPostsObservedScope != scope || savedPostsState.value.cursor !== cursor
                ) return@launch
                result.onSuccess { page ->
                    val merged = mergeOlderSavedPostsPage(savedPostsState.value.items, page.items)
                    savedPostsHasLoadedOlderPage = true
                    savedPostsState.value = sanitizeSavedPostsForBlockState(savedPostsState.value.copy(
                        status = if (merged.isEmpty()) SavedPostsStatus.EMPTY else SavedPostsStatus.READY,
                        items = merged,
                        cursor = page.nextCursor,
                        hasMore = page.hasMore,
                        isLoadingMore = false
                    ))
                    rememberSavedPostsAuthors(merged)
                    updateSavedPostsAccessObserver(uid)
                }.onFailure {
                    savedPostsState.value = savedPostsState.value.copy(isLoadingMore = false, message = "No se pudieron cargar más guardados.")
                }
            } finally {
                if (savedPostsLoadMoreJob === coroutineContext[Job]) savedPostsLoadMoreJob = null
            }
        }
    }

    fun removeSavedPublicPost(postId: String) {
        val uid = currentUserId.value ?: return
        val repo = socialRepository ?: return
        val scope = savedPostsObservedScope ?: return
        val lifecycleGeneration = savedPostsLifecycleGeneration
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = repo.setOwnPublicPostSaved(postId, false)
                if (currentUserId.value != uid || savedPostsLifecycleGeneration != lifecycleGeneration ||
                    savedPostsObservedScope != scope
                ) return@launch
                result.onSuccess {
                    val remaining = savedPostsState.value.items.filterNot { it.postId == postId }
                    publicPostSaveStates.value[postId]?.let { saveState ->
                        publicPostSaveStates.value = publicPostSaveStates.value +
                            (postId to saveState.copy(status = PublicPostSaveStatus.READY, isSaved = false, isSaving = false, message = null))
                    }
                    savedPostsState.value = savedPostsState.value.copy(
                        status = if (remaining.isEmpty()) SavedPostsStatus.EMPTY else SavedPostsStatus.READY,
                        items = remaining,
                        message = null
                    )
                    invalidateUnavailablePublicPostConversation()
                }.onFailure {
                    savedPostsState.value = savedPostsState.value.copy(message = "No se pudo quitar este guardado.")
                }
            } finally {
                savedPostsActionJobs.remove(coroutineContext[Job])
            }
        }
        savedPostsActionJobs += job
        job.start()
    }

    fun loadPublicPostSaved(postId: String) {
        val uid = currentUserId.value ?: return
        val repo = socialRepository ?: return
        val generation = publicPostSaveSessionGeneration
        if (!isCurrentPublicPostLikeScope(uid, postId, publicPostLikeSessionGeneration)) return
        val existing = publicPostSaveStates.value[postId]
        if (existing?.status == PublicPostSaveStatus.READY || existing?.isSaving == true) return
        if (publicPostSaveJobs[postId]?.isActive == true) return
        publicPostSaveStates.value = publicPostSaveStates.value + (
            postId to PublicPostSaveState(isSaved = existing?.isSaved ?: false)
        )
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = repo.getOwnPublicPostSaved(postId)
                if (currentUserId.value != uid || generation != publicPostSaveSessionGeneration ||
                    !isCurrentPublicPostLikeScope(uid, postId, publicPostLikeSessionGeneration)
                ) return@launch
                publicPostSaveStates.value = publicPostSaveStates.value + (postId to result.fold(
                    { saved -> PublicPostSaveState(PublicPostSaveStatus.READY, isSaved = saved) },
                    { PublicPostSaveState(PublicPostSaveStatus.ERROR, isSaved = existing?.isSaved ?: false, message = "No se pudo comprobar el guardado.") }
                ))
            } finally {
                if (publicPostSaveJobs[postId] === coroutineContext[Job]) publicPostSaveJobs.remove(postId)
            }
        }
        publicPostSaveJobs[postId] = job
        job.start()
    }

    fun togglePublicPostSaved(postId: String) {
        val current = publicPostSaveStates.value[postId] ?: return
        if (current.status == PublicPostSaveStatus.ERROR) {
            loadPublicPostSaved(postId)
            return
        }
        setPublicPostSaved(postId, !current.isSaved)
    }

    fun setPublicPostSaved(postId: String, saved: Boolean) {
        val uid = currentUserId.value ?: return
        val repo = socialRepository ?: return
        val current = publicPostSaveStates.value[postId] ?: return
        if (!isCurrentPublicPostLikeScope(uid, postId, publicPostLikeSessionGeneration)) return
        if (current.isSaving || current.status != PublicPostSaveStatus.READY) return
        if (publicPostSaveJobs[postId]?.isActive == true) return
        val generation = publicPostSaveSessionGeneration
        publicPostSaveStates.value = publicPostSaveStates.value + (postId to current.copy(isSaving = true, message = null))
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = repo.setOwnPublicPostSaved(postId, saved)
                if (currentUserId.value != uid || generation != publicPostSaveSessionGeneration ||
                    !isCurrentPublicPostLikeScope(uid, postId, publicPostLikeSessionGeneration)
                ) return@launch
                publicPostSaveStates.value = publicPostSaveStates.value + (postId to result.fold(
                    { PublicPostSaveState(PublicPostSaveStatus.READY, isSaved = saved) },
                    { PublicPostSaveState(PublicPostSaveStatus.ERROR, isSaved = current.isSaved, message = "No se pudo actualizar el guardado.") }
                ))
            } finally {
                if (publicPostSaveJobs[postId] === coroutineContext[Job]) publicPostSaveJobs.remove(postId)
            }
        }
        publicPostSaveJobs[postId] = job
        job.start()
    }

    fun loadPublicPostLike(postId: String) {
        val uid = currentUserId.value ?: return
        val repo = socialRepository ?: run {
            publicPostLikeStates.value = publicPostLikeStates.value + (
                postId to PublicPostLikeState(
                    status = PublicPostLikeStatus.ERROR,
                    message = "No se pudo comprobar tu reacción. Toca para reintentar."
                )
            )
            return
        }
        val sessionGeneration = publicPostLikeSessionGeneration
        if (!isCurrentPublicPostLikeScope(uid, postId, sessionGeneration)) return
        val existing = publicPostLikeStates.value[postId]
        if (existing != null && existing.status != PublicPostLikeStatus.ERROR) return
        if (publicPostLikeJobs[postId]?.isActive == true) return

        publicPostLikeStates.value = publicPostLikeStates.value + (
            postId to PublicPostLikeState(
                status = PublicPostLikeStatus.LOADING,
                isLiked = existing?.isLiked ?: false
            )
        )
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = repo.getOwnPublicPostLike(postId)
                if (!isCurrentPublicPostLikeScope(uid, postId, sessionGeneration)) return@launch
                publicPostLikeStates.value = publicPostLikeStates.value + (
                    postId to result.fold(
                        onSuccess = { liked -> PublicPostLikeState(PublicPostLikeStatus.READY, isLiked = liked) },
                        onFailure = {
                            Log.w("MainViewModel", "Public post like read error: ${it::class.simpleName ?: "Unknown"}")
                            PublicPostLikeState(
                                status = PublicPostLikeStatus.ERROR,
                                isLiked = existing?.isLiked ?: false,
                                message = "No se pudo comprobar tu reacción. Toca para reintentar."
                            )
                        }
                    )
                )
            } finally {
                if (publicPostLikeJobs[postId] === coroutineContext[Job]) publicPostLikeJobs.remove(postId)
            }
        }
        publicPostLikeJobs[postId] = job
        job.start()
    }

    fun togglePublicPostLike(postId: String) {
        val uid = currentUserId.value ?: return
        val sessionGeneration = publicPostLikeSessionGeneration
        if (!isCurrentPublicPostLikeScope(uid, postId, sessionGeneration)) return
        val previous = publicPostLikeStates.value[postId] ?: return
        if (previous.status == PublicPostLikeStatus.ERROR) {
            loadPublicPostLike(postId)
            return
        }
        if (previous.status != PublicPostLikeStatus.READY || previous.isSaving) return
        val repo = socialRepository ?: return
        val shouldLike = !previous.isLiked
        publicPostLikeStates.value = publicPostLikeStates.value + (
            postId to previous.copy(isSaving = true, message = null)
        )
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = repo.setOwnPublicPostLike(postId, shouldLike)
                if (!isCurrentPublicPostLikeScope(uid, postId, sessionGeneration)) return@launch
                publicPostLikeStates.value = publicPostLikeStates.value + (
                    postId to result.fold(
                        onSuccess = { PublicPostLikeState(PublicPostLikeStatus.READY, isLiked = shouldLike) },
                        onFailure = {
                            Log.w("MainViewModel", "Public post like write error: ${it::class.simpleName ?: "Unknown"}")
                            PublicPostLikeState(
                                status = PublicPostLikeStatus.ERROR,
                                isLiked = previous.isLiked,
                                message = "No se pudo guardar tu reacción. Toca para reintentar."
                            )
                        }
                    )
                )
            } finally {
                if (publicPostLikeJobs[postId] === coroutineContext[Job]) publicPostLikeJobs.remove(postId)
            }
        }
        publicPostLikeJobs[postId]?.cancel()
        publicPostLikeJobs[postId] = job
        job.start()
    }

    fun togglePublicPostComments(postId: String) {
        if (postId in publicPostCommentsStates.value) {
            closePublicPostComments(postId)
            return
        }
        val uid = currentUserId.value ?: return
        if (!isPublicPostAvailableForComments(postId)) return
        stopPublicPostComments(clearState = true)
        publicPostCommentsStates.value = mapOf(postId to PublicPostCommentsState())
        startPublicPostCommentsObserver(uid, postId, parentComment = null)
    }

    fun closePublicPostComments(postId: String) {
        if (postId in publicPostCommentsStates.value) stopPublicPostComments(clearState = true)
    }

    private fun invalidateUnavailablePublicPostConversation() {
        val activePostId = publicPostCommentsStates.value.keys.firstOrNull()
        if (activePostId != null && activePublicPost(activePostId) == null) {
            stopPublicPostComments(clearState = true)
        }
        val target = publicContentReportState.value.target
        val uid = currentUserId.value
        if (target != null && (uid == null || !isReportablePublicContentTarget(target, uid))) {
            clearPublicContentReportState()
        }
        invalidateUnavailablePublicPostEdit()
    }
    private fun invalidateUnavailablePublicContentReport() {
        val target = publicContentReportState.value.target ?: return
        val uid = currentUserId.value
        if (uid == null || !isReportablePublicContentTarget(target, uid)) {
            clearPublicContentReportState()
        }
    }
    private fun activePublicPost(postId: String): PublicPost? {
        if (postId in publicFeedState.value.deletingPostIds) return null
        publicFeedState.value.posts.firstOrNull { it.id == postId && it.isValidPublicPost() }?.let { return it }
        publicProfileDetailState.value.posts.firstOrNull {
            it.id == postId && it.authorId == publicProfileDetailState.value.targetUserId && it.isValidPublicPost()
        }?.let { return it }
        return savedPostsState.value.items.firstOrNull { item ->
            item.post?.let { post -> item.postId == postId && post.id == postId && post.isValidPublicPost() } == true
        }?.post
    }
    private fun isPublicPostAvailableForComments(postId: String): Boolean =
        activePublicPost(postId) != null

    fun openPublicPostCommentThread(postId: String, rootComment: PublicPostComment) {
        val uid = currentUserId.value ?: return
        val state = publicPostCommentsStates.value[postId] ?: return
        if (state.parentComment != null || rootComment.parentCommentId.isNotEmpty() ||
            !rootComment.belongsToConversation(postId, "") ||
            state.comments.none { it.id == rootComment.id } ||
            !isPublicPostAvailableForComments(postId)
        ) return
        startPublicPostCommentsObserver(uid, postId, rootComment)
    }

    fun returnToPublicPostComments(postId: String) {
        val uid = currentUserId.value ?: return
        if (publicPostCommentsStates.value[postId]?.parentComment == null ||
            !isPublicPostAvailableForComments(postId)
        ) return
        startPublicPostCommentsObserver(uid, postId, parentComment = null)
    }

    private fun startPublicPostCommentsObserver(
        uid: String,
        postId: String,
        parentComment: PublicPostComment?
    ) {
        if (currentUserId.value != uid || !isPublicPostAvailableForComments(postId) ||
            publicAccountBlocksState.value.status != PublicAccountBlocksStatus.READY ||
            parentComment?.authorId?.let {
                it in (publicAccountBlocksState.value.blockedUserIds + publicPostCommentsAccessUnavailableAuthors)
            } == true
        ) return
        val parentCommentId = parentComment?.id.orEmpty()
        val scope = "$uid::$postId::$parentCommentId"
        stopPublicPostComments(clearState = false)
        val sessionGeneration = publicPostCommentsSessionGeneration
        publicPostCommentsObservedScope = scope
        publicPostCommentsActiveParent = parentComment
        val previous = publicPostCommentsStates.value[postId] ?: PublicPostCommentsState()
        publicPostCommentsStates.value = mapOf(
            postId to previous.copy(
                status = PublicPostCommentsStatus.LOADING,
                parentComment = parentComment,
                comments = emptyList(),
                nextCursor = null,
                hasMore = false,
                isLoadingMore = false,
                isPublishing = false,
                deletingCommentIds = emptySet(),
                draft = "",
                editingCommentId = null,
                editingDraft = "",
                isSavingEdit = false,
                message = null
            )
        )
        invalidateUnavailablePublicContentReport()
        val repo = socialRepository
        if (repo == null) {
            updatePublicPostCommentsState(postId) {
                it.copy(
                    status = PublicPostCommentsStatus.ERROR,
                    message = "Firebase no está disponible para cargar los comentarios."
                )
            }
            return
        }
        updatePublicPostCommentsAccessObserver(uid, postId, parentCommentId, sessionGeneration)
        publicPostCommentsObserverJob = viewModelScope.launch {
            repo.observePublicPostComments(postId, parentCommentId)
                .retryWhen { error, attempt ->
                    if (error is CancellationException) throw error
                    if (!isFirestorePermissionDenied(error) ||
                        !isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration)
                    ) return@retryWhen false
                    Log.w("MainViewModel", "Public post comments access denied; retrying after backoff")
                    publicPostCommentsRecent = emptyList()
                    publicPostCommentsOlder = emptyList()
                    publicPostCommentsOlderCursor = null
                    publicPostCommentsHasStartedPagination = false
                    updatePublicPostCommentsState(postId) {
                        it.copy(
                            status = PublicPostCommentsStatus.ERROR,
                            comments = emptyList(),
                            nextCursor = null,
                            hasMore = false,
                            isLoadingMore = false,
                            message = "Algunos comentarios no están disponibles. Se volverá a comprobar el acceso."
                        )
                    }
                    delay(publicCommentsRetryDelayMs(attempt))
                    true
                }
                .catch { error ->
                    if (error is CancellationException) throw error
                    if (!isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration)) return@catch
                    Log.w("MainViewModel", "Public post comments observer error: ${error::class.simpleName ?: "Unknown"}")
                    publicPostCommentsRecent = emptyList()
                    publicPostCommentsOlder = emptyList()
                    publicPostCommentsOlderCursor = null
                    publicPostCommentsHasStartedPagination = false
                    updatePublicPostCommentsState(postId) {
                        it.copy(
                            status = PublicPostCommentsStatus.ERROR,
                            comments = emptyList(),
                            nextCursor = null,
                            hasMore = false,
                            isLoadingMore = false,
                            message = "No se pudieron cargar los comentarios. Comprueba tu acceso y vuelve a intentarlo."
                        )
                    }
                }
                .collect { page ->
                    if (!isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration)) return@collect
                    val previousRecent = publicPostCommentsRecent
                    if (!publicPostCommentsHasStartedPagination) {
                        publicPostCommentsOlderCursor = page.nextCursor
                    } else {
                        val visibleIds = page.comments.map { it.id }.toSet()
                        val shiftedOut = previousRecent.filterNot { it.id in visibleIds }
                        publicPostCommentsOlder = mergePublicPostCommentPages(shiftedOut, publicPostCommentsOlder)
                    }
                    publicPostCommentsRecent = page.comments
                    val current = publicPostCommentsStates.value[postId] ?: return@collect
                    publicPostCommentsStates.value = mapOf(
                        postId to current.copy(
                            status = PublicPostCommentsStatus.READY,
                            comments = visiblePublicPostComments(
                                mergePublicPostCommentPages(publicPostCommentsRecent, publicPostCommentsOlder),
                                publicAccountBlocksState.value.blockedUserIds + publicPostCommentsAccessUnavailableAuthors
                            ),
                            nextCursor = publicPostCommentsOlderCursor,
                            hasMore = if (publicPostCommentsHasStartedPagination) current.hasMore else page.hasMore,
                            message = null
                        )
                    )
                    updatePublicPostCommentsAccessObserver(uid, postId, parentCommentId, sessionGeneration)
                    invalidateUnavailablePublicContentReport()
                }
        }
    }

    fun retryPublicPostComments(postId: String) {
        val uid = currentUserId.value ?: return
        val state = publicPostCommentsStates.value[postId] ?: return
        if (state.status != PublicPostCommentsStatus.ERROR || !isPublicPostAvailableForComments(postId)) return
        startPublicPostCommentsObserver(uid, postId, state.parentComment)
    }

    fun loadMorePublicPostComments(postId: String) {
        val uid = currentUserId.value ?: return
        val state = publicPostCommentsStates.value[postId] ?: return
        val parentCommentId = state.parentComment?.id.orEmpty()
        val cursor = publicPostCommentsOlderCursor ?: return
        val repo = socialRepository ?: return
        val sessionGeneration = publicPostCommentsSessionGeneration
        if (!isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration) ||
            state.status != PublicPostCommentsStatus.READY || !state.hasMore || state.isLoadingMore
        ) return
        publicPostCommentsHasStartedPagination = true
        publicPostCommentsStates.value = mapOf(postId to state.copy(isLoadingMore = true, message = null))
        publicPostCommentsLoadMoreJob = viewModelScope.launch {
            var result = repo.fetchOlderPublicPostCommentsPage(postId, parentCommentId, cursor)
            var retryAttempt = 0L
            while (result.exceptionOrNull()?.let { isFirestorePermissionDenied(it) } == true &&
                isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration) &&
                publicPostCommentsOlderCursor === cursor
            ) {
                updatePublicPostCommentsState(postId) {
                    it.copy(message = "Algunos comentarios no están disponibles. Se volverá a comprobar el acceso.")
                }
                delay(publicCommentsRetryDelayMs(retryAttempt++))
                result = repo.fetchOlderPublicPostCommentsPage(postId, parentCommentId, cursor)
            }
            if (!isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration) ||
                publicPostCommentsOlderCursor !== cursor
            ) {
                publicPostCommentsLoadMoreJob = null
                return@launch
            }
            result.onSuccess { page ->
                publicPostCommentsOlder = mergePublicPostCommentPages(page.comments, publicPostCommentsOlder)
                publicPostCommentsOlderCursor = page.nextCursor
                updatePublicPostCommentsState(postId) {
                    it.copy(
                        comments = visiblePublicPostComments(
                            mergePublicPostCommentPages(publicPostCommentsRecent, publicPostCommentsOlder),
                            publicAccountBlocksState.value.blockedUserIds + publicPostCommentsAccessUnavailableAuthors
                        ),
                        nextCursor = page.nextCursor,
                        hasMore = page.hasMore,
                        isLoadingMore = false,
                        message = null
                    )
                }
                updatePublicPostCommentsAccessObserver(uid, postId, parentCommentId, sessionGeneration)
            }.onFailure { error ->
                Log.w("MainViewModel", "Public post comments pagination error: ${error::class.simpleName ?: "Unknown"}")
                updatePublicPostCommentsState(postId) {
                    it.copy(isLoadingMore = false, message = "No se pudieron cargar más comentarios. Vuelve a intentarlo.")
                }
            }
            publicPostCommentsLoadMoreJob = null
        }
    }

    fun updatePublicPostCommentDraft(postId: String, draft: String) {
        val state = publicPostCommentsStates.value[postId] ?: return
        if (state.status != PublicPostCommentsStatus.READY || state.isPublishing) return
        updatePublicPostCommentsState(postId) {
            it.copy(draft = draft.take(PublicPostCommentsPaging.MAX_TEXT_LENGTH), message = null)
        }
    }

    fun publishPublicPostComment(postId: String) {
        val uid = currentUserId.value ?: return
        val state = publicPostCommentsStates.value[postId] ?: return
        val parentComment = state.parentComment
        val parentCommentId = parentComment?.id.orEmpty()
        val text = state.draft.trim().take(PublicPostCommentsPaging.MAX_TEXT_LENGTH)
        val repo = socialRepository
        if (text.isBlank() || state.isPublishing || parentComment?.isDeleted == true || repo == null ||
            !isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, publicPostCommentsSessionGeneration)
        ) return
        if (publicProfile.value?.belongsTo(uid) != true) {
            updatePublicPostCommentsState(postId) {
                it.copy(message = "Activa tu perfil público desde Inicio para publicar un comentario.")
            }
            return
        }
        updatePublicPostCommentsState(postId) { it.copy(isPublishing = true, message = null) }
        val sessionGeneration = publicPostCommentsSessionGeneration
        val mutationJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val result = repo.createPublicPostComment(
                postId = postId,
                text = text,
                parentCommentId = parentCommentId,
                userId = uid
            )
            if (!isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration)) return@launch
            result.onSuccess {
                updatePublicPostCommentsState(postId) {
                    it.copy(
                        draft = "",
                        isPublishing = false,
                        message = null,
                        publishSuccessToken = it.publishSuccessToken + 1L
                    )
                }
            }.onFailure { error ->
                Log.w("MainViewModel", "Public post comment write error: ${error::class.simpleName ?: "Unknown"}")
                updatePublicPostCommentsState(postId) {
                    it.copy(
                        isPublishing = false,
                        message = if (publicProfile.value?.belongsTo(uid) != true) {
                            "Activa tu perfil público desde Inicio para publicar un comentario."
                        } else "No se pudo publicar el comentario. Comprueba tu conexión y vuelve a intentarlo."
                    )
                }
            }
        }
        publicPostCommentsMutationJobs += mutationJob
        mutationJob.invokeOnCompletion { publicPostCommentsMutationJobs.remove(mutationJob) }
        mutationJob.start()
    }

    private fun findPublicPostComment(state: PublicPostCommentsState, commentId: String): PublicPostComment? =
        state.comments.firstOrNull {
            it.id == commentId && it.authorId !in (
                publicAccountBlocksState.value.blockedUserIds + publicPostCommentsAccessUnavailableAuthors
            )
        } ?: state.parentComment?.takeIf {
            it.id == commentId && it.authorId !in (
                publicAccountBlocksState.value.blockedUserIds + publicPostCommentsAccessUnavailableAuthors
            )
        }

    private fun updateCachedPublicPostComment(
        commentId: String,
        transform: (PublicPostComment) -> PublicPostComment
    ) {
        publicPostCommentsRecent = publicPostCommentsRecent.map {
            if (it.id == commentId) transform(it) else it
        }
        publicPostCommentsOlder = publicPostCommentsOlder.map {
            if (it.id == commentId) transform(it) else it
        }
    }

    fun beginEditPublicPostComment(postId: String, commentId: String) {
        val uid = currentUserId.value ?: return
        val state = publicPostCommentsStates.value[postId] ?: return
        val comment = findPublicPostComment(state, commentId) ?: return
        if (comment.authorId != uid || comment.isDeleted || state.isSavingEdit) return
        updatePublicPostCommentsState(postId) {
            it.copy(editingCommentId = commentId, editingDraft = comment.text, message = null)
        }
    }

    fun updatePublicPostCommentEditDraft(postId: String, draft: String) {
        val state = publicPostCommentsStates.value[postId] ?: return
        if (state.editingCommentId == null || state.isSavingEdit) return
        updatePublicPostCommentsState(postId) {
            it.copy(editingDraft = draft.take(PublicPostCommentsPaging.MAX_TEXT_LENGTH))
        }
    }

    fun cancelEditPublicPostComment(postId: String) {
        val state = publicPostCommentsStates.value[postId] ?: return
        if (state.isSavingEdit) return
        updatePublicPostCommentsState(postId) {
            it.copy(editingCommentId = null, editingDraft = "", message = null)
        }
    }

    fun saveEditPublicPostComment(postId: String, commentId: String) {
        val uid = currentUserId.value ?: return
        val state = publicPostCommentsStates.value[postId] ?: return
        val comment = findPublicPostComment(state, commentId) ?: return
        val parentCommentId = state.parentComment?.id.orEmpty()
        val text = state.editingDraft.trim().take(PublicPostCommentsPaging.MAX_TEXT_LENGTH)
        val repo = socialRepository ?: return
        val sessionGeneration = publicPostCommentsSessionGeneration
        if (state.editingCommentId != commentId || state.isSavingEdit || text.isBlank() ||
            comment.authorId != uid || comment.isDeleted ||
            !isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration)
        ) return
        updatePublicPostCommentsState(postId) { it.copy(isSavingEdit = true, message = null) }
        val mutationJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val result = repo.editPublicPostComment(
                postId = postId,
                commentId = commentId,
                parentCommentId = comment.parentCommentId,
                text = text,
                userId = uid
            )
            if (!isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration)) return@launch
            result.onSuccess {
                updateCachedPublicPostComment(commentId) { existing ->
                    if (existing.isDeleted) existing else existing.copy(text = text)
                }
                updatePublicPostCommentsState(postId) { current ->
                    fun edited(existing: PublicPostComment): PublicPostComment =
                        if (existing.isDeleted) existing else existing.copy(text = text)
                    current.copy(
                        comments = current.comments.map { if (it.id == commentId) edited(it) else it },
                        parentComment = current.parentComment?.let { if (it.id == commentId) edited(it) else it },
                        editingCommentId = null,
                        editingDraft = "",
                        isSavingEdit = false,
                        message = null
                    )
                }
            }.onFailure { error ->
                Log.w("MainViewModel", "Public post comment edit error: ${error::class.simpleName ?: "Unknown"}")
                updatePublicPostCommentsState(postId) {
                    it.copy(isSavingEdit = false, message = "No se pudo editar el comentario. Vuelve a intentarlo.")
                }
            }
        }
        publicPostCommentsMutationJobs += mutationJob
        mutationJob.invokeOnCompletion { publicPostCommentsMutationJobs.remove(mutationJob) }
        mutationJob.start()
    }

    fun softDeletePublicPostComment(postId: String, commentId: String) {
        removePublicPostComment(postId, commentId, asPostAuthor = false)
    }

    fun removePublicPostCommentAsPostAuthor(postId: String, commentId: String) {
        removePublicPostComment(postId, commentId, asPostAuthor = true)
    }

    private fun removePublicPostComment(postId: String, commentId: String, asPostAuthor: Boolean) {
        val uid = currentUserId.value ?: return
        val state = publicPostCommentsStates.value[postId] ?: return
        val comment = findPublicPostComment(state, commentId) ?: return
        val post = activePublicPost(postId) ?: return
        val parentCommentId = state.parentComment?.id.orEmpty()
        val repo = socialRepository ?: return
        val sessionGeneration = publicPostCommentsSessionGeneration
        val canRemove = if (asPostAuthor) post.authorId == uid && comment.authorId != uid else comment.authorId == uid
        if (!canRemove || comment.isDeleted || state.isSavingEdit ||
            commentId in state.deletingCommentIds ||
            !isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration)
        ) return
        updatePublicPostCommentsState(postId) {
            it.copy(deletingCommentIds = it.deletingCommentIds + commentId, message = null)
        }
        val mutationJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val result = if (asPostAuthor) {
                repo.softDeletePublicPostCommentAsPostAuthor(
                    postId = postId,
                    commentId = commentId,
                    parentCommentId = comment.parentCommentId,
                    userId = uid
                )
            } else {
                repo.softDeletePublicPostComment(
                    postId = postId,
                    commentId = commentId,
                    parentCommentId = comment.parentCommentId,
                    userId = uid
                )
            }
            if (!isCurrentPublicPostCommentsScope(uid, postId, parentCommentId, sessionGeneration)) return@launch
            result.onSuccess {
                updateCachedPublicPostComment(commentId) {
                    it.copy(text = "", isDeleted = true, removedBy = uid)
                }
                updatePublicPostCommentsState(postId) { current ->
                    current.copy(
                        comments = current.comments.map {
                            if (it.id == commentId) it.copy(text = "", isDeleted = true, removedBy = uid) else it
                        },
                        parentComment = current.parentComment?.let {
                            if (it.id == commentId) it.copy(text = "", isDeleted = true, removedBy = uid) else it
                        },
                        deletingCommentIds = current.deletingCommentIds - commentId,
                        editingCommentId = current.editingCommentId.takeUnless { it == commentId },
                        editingDraft = if (current.editingCommentId == commentId) "" else current.editingDraft,
                        message = null
                    )
                }
            }.onFailure { error ->
                Log.w("MainViewModel", "Public post comment delete error: ${error::class.simpleName ?: "Unknown"}")
                updatePublicPostCommentsState(postId) {
                    it.copy(
                        deletingCommentIds = it.deletingCommentIds - commentId,
                        message = "No se pudo retirar el comentario. Comprueba tu acceso y vuelve a intentarlo."
                    )
                }
            }
        }
        publicPostCommentsMutationJobs += mutationJob
        mutationJob.invokeOnCompletion { publicPostCommentsMutationJobs.remove(mutationJob) }
        mutationJob.start()
    }

    // --- World Switching & Navigation ---
    fun switchToWorld2Bible() {
        currentWorld.value = AppWorld.WORLD_2_BIBLE
    }

    fun switchToWorld1Social() {
        currentWorld.value = AppWorld.WORLD_1_SOCIAL
        if (themeMode.value != ThemeMode.SOCIAL_CLARO && themeMode.value != ThemeMode.SOCIAL_OSCURO) {
            updateThemeMode(ThemeMode.SOCIAL_CLARO)
        }
    }

    fun setWorld2ActiveTab(tab: String) {
        world2ActiveTab.value = tab
        viewModelScope.launch { repository.preferences.setWorld2ActiveTab(tab) }
    }

    fun toggleDarkLightSocialTheme() {
        val next = if (themeMode.value == ThemeMode.SOCIAL_OSCURO) {
            ThemeMode.SOCIAL_CLARO
        } else {
            ThemeMode.SOCIAL_OSCURO
        }
        updateThemeMode(next)
    }

    fun updateDefaultCurrency(currency: String) {
        defaultCurrency.value = currency
        viewModelScope.launch { repository.preferences.setDefaultCurrency(currency) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        notificationsEnabled.value = enabled
        viewModelScope.launch { repository.preferences.setNotificationsEnabled(enabled) }
    }

    fun setSoundEffectsEnabled(enabled: Boolean) {
        soundEffectsEnabled.value = enabled
        viewModelScope.launch { repository.preferences.setSoundEffectsEnabled(enabled) }
    }

    // --- World 1: Profile, Curiosities & Group Actions ---
    fun updateProfileInfo(newUsername: String, newBio: String, newAvatar: String) {
        val updated = userProfile.value.copy(
            username = newUsername.ifBlank { userProfile.value.username },
            bio = newBio,
            avatarUrl = newAvatar
        )
        userProfile.value = updated
        persistProfileIfAuthenticated(updated)
        val uid = currentUserId.value
        val repo = socialRepository
        val activeGid = SocialSessionPolicy.resolveTargetGroupId(updated)
        if (uid != null && repo != null && activeGid.isNotBlank()) {
            viewModelScope.launch {
                repo.updateOwnMemberDisplayName(activeGid, uid, updated.username)
            }
        }
    }

    fun addCuriosity(item: String) {
        val trimmed = item.trim()
        if (trimmed.isBlank()) return
        val current = userProfile.value.curiosities.toMutableList()
        if (!current.contains(trimmed) && current.size < 20) {
            current.add(0, trimmed)
            val updated = userProfile.value.copy(curiosities = current)
            userProfile.value = updated
            persistProfileIfAuthenticated(updated)
        }
    }

    fun removeCuriosity(item: String) {
        val current = userProfile.value.curiosities.toMutableList()
        current.remove(item)
        val updated = userProfile.value.copy(curiosities = current)
        userProfile.value = updated
        persistProfileIfAuthenticated(updated)
    }

    fun clearInviteActionFeedback() {
        inviteActionFeedback.value = null
    }

    fun createNewOutingGroup(groupNameInput: String) {
        val cleanName = groupNameInput.trim().ifBlank { "Grupo de Salidas" }
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid != null && repo != null) {
            isInviteActionBusy.value = true
            inviteActionFeedback.value = "Creando grupo seguro en la nube…"
            viewModelScope.launch {
                repo.createGroupAtomic(
                    groupName = cleanName,
                    creatorUid = uid,
                    creatorName = userProfile.value.username
                ).onSuccess { createdGroup ->
                    // groupInviteCode is intentionally empty: groupId is NEVER reused as an invite code.
                    val updated = userProfile.value.copy(
                        groupName = createdGroup.name,
                        groupInviteCode = "",
                        groupId = createdGroup.id
                    )
                    userProfile.value = updated
                    repo.saveUserProfile(updated, uid)
                    startGroupScopedObservers(uid, createdGroup.id, updated)
                    val msg = "Grupo '${createdGroup.name}' creado. Genera una invitación revocable para añadir personas."
                    inviteActionFeedback.value = msg
                    authStatusMessage.value = msg
                }.onFailure { err ->
                    val msg = "No se pudo crear el grupo en la nube: ${err.localizedMessage ?: "error de red o permisos"}"
                    inviteActionFeedback.value = msg
                    authStatusMessage.value = msg
                }
                isInviteActionBusy.value = false
            }
        } else {
            val demoGroupId = "demo_local_group"
            val updated = userProfile.value.copy(
                groupName = cleanName,
                groupInviteCode = "",
                groupId = demoGroupId
            )
            userProfile.value = updated
            currentGroupRole.value = GroupRole.OWNER
            activeGroupInvites.value = emptyList()
            groupMembers.value = listOf("${updated.username} (Tú) · Propietario")
            val msg = "Grupo '$cleanName' creado solo en modo demo local (inicia sesión para sincronizar)."
            inviteActionFeedback.value = msg
            authStatusMessage.value = msg
        }
    }

    fun generateGroupInvite(
        maxUses: Int = 1,
        expiresInHours: Int = 24,
        onCreated: (GroupInvite) -> Unit = {}
    ) {
        val uid = currentUserId.value
        val repo = socialRepository
        val activeGroupId = SocialSessionPolicy.resolveTargetGroupId(userProfile.value)
        val groupName = activeSocialGroup.value?.name?.ifBlank { userProfile.value.groupName }
            ?: userProfile.value.groupName.ifBlank { "Grupo" }

        if (activeGroupId.isBlank()) {
            inviteActionFeedback.value = "Primero crea o únete a un grupo para generar invitaciones."
            return
        }

        if (uid != null && repo != null) {
            if (currentGroupRole.value?.canManageInvites != true) {
                inviteActionFeedback.value = "Solo el propietario o administradores pueden crear invitaciones."
                return
            }
            isInviteActionBusy.value = true
            inviteActionFeedback.value = "Generando invitación segura de 160 bits…"
            viewModelScope.launch {
                repo.createGroupInvite(
                    groupId = activeGroupId,
                    groupNamePreview = groupName,
                    creatorUid = uid,
                    maxUses = maxUses.toLong(),
                    expiresInHours = expiresInHours.toLong()
                ).onSuccess { invite ->
                    val usesLabel = if (maxUses == 1) "1 uso" else "$maxUses usos"
                    inviteActionFeedback.value = "Invitación creada ($usesLabel · ${expiresInHours}h). Compártela o revócala cuando quieras."
                    onCreated(invite)
                }.onFailure { err ->
                    inviteActionFeedback.value = "No se pudo crear la invitación: ${err.localizedMessage ?: "sin permisos o sin conexión"}"
                }
                isInviteActionBusy.value = false
            }
        } else {
            val demoToken = GroupInviteCrypto.generateHighEntropyInviteToken()
            val demoInvite = GroupInvite(
                token = demoToken,
                groupId = activeGroupId,
                groupNamePreview = groupName,
                createdBy = SocialSessionPolicy.GUEST_DEMO_USER_ID,
                revoked = false,
                expiresAt = com.google.firebase.Timestamp(java.util.Date(System.currentTimeMillis() + expiresInHours * 3_600_000L)),
                maxUses = maxUses.toLong(),
                useCount = 0L
            )
            activeGroupInvites.value = listOf(demoInvite) + activeGroupInvites.value
            inviteActionFeedback.value = "Invitación de demostración local creada (no sincronizada en la nube)."
            onCreated(demoInvite)
        }
    }

    fun revokeGroupInvite(token: String) {
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid != null && repo != null) {
            isInviteActionBusy.value = true
            viewModelScope.launch {
                repo.revokeGroupInvite(token)
                    .onSuccess {
                        inviteActionFeedback.value = "Invitación revocada. Ya no podrá usarse para entrar al grupo."
                    }
                    .onFailure { err ->
                        inviteActionFeedback.value = "No se pudo revocar la invitación: ${err.localizedMessage ?: "error de permisos"}"
                    }
                isInviteActionBusy.value = false
            }
        } else {
            activeGroupInvites.value = activeGroupInvites.value.map {
                if (it.token == token) it.copy(revoked = true) else it
            }
            inviteActionFeedback.value = "Invitación local revocada."
        }
    }

    fun joinOutingGroupByCode(inviteCodeInput: String, groupNameHint: String = "") {
        val normalized = GroupInviteCrypto.normalizeInviteToken(inviteCodeInput)
        if (normalized.isBlank()) {
            val msg = "Pega un token de invitación válido (INV-…)."
            inviteActionFeedback.value = msg
            authStatusMessage.value = msg
            return
        }
        if (GroupInviteCrypto.isLegacyGroupCode(inviteCodeInput)) {
            val msg = "Los códigos antiguos de 4 dígitos (ej. QUEDA-2026) ya no permiten autounirse por seguridad. Pide al propietario del grupo una invitación nueva (INV-…)."
            inviteActionFeedback.value = msg
            authStatusMessage.value = msg
            return
        }

        val uid = currentUserId.value
        val repo = socialRepository
        if (uid != null && repo != null) {
            isInviteActionBusy.value = true
            inviteActionFeedback.value = "Validando invitación y uniéndote de forma atómica…"
            viewModelScope.launch {
                when (
                    val outcome = repo.redeemInviteAndJoinGroupAtomic(
                        rawTokenInput = inviteCodeInput,
                        userId = uid,
                        displayName = userProfile.value.username
                    )
                ) {
                    is InviteRedemptionOutcome.Joined -> {
                        val updated = userProfile.value.copy(
                            groupId = outcome.group.id,
                            groupInviteCode = "",
                            groupName = outcome.group.name.ifBlank { groupNameHint.ifBlank { "Grupo" } }
                        )
                        userProfile.value = updated
                        repo.saveUserProfile(updated, uid)
                        startGroupScopedObservers(uid, outcome.group.id, updated)
                        val msg = if (outcome.alreadyMember) {
                            "Ya perteneces a '${updated.groupName}' (no se consumió ningún uso adicional)."
                        } else {
                            "¡Te has unido a '${updated.groupName}'!"
                        }
                        inviteActionFeedback.value = msg
                        authStatusMessage.value = msg
                    }
                    is InviteRedemptionOutcome.LegacyCodeUnsupported -> {
                        val msg = "Los códigos antiguos (ej. QUEDA-2026) ya no admiten autounirse. Pide al propietario una invitación segura (INV-…)."
                        inviteActionFeedback.value = msg
                        authStatusMessage.value = msg
                    }
                    is InviteRedemptionOutcome.InvalidOrUnavailable -> {
                        inviteActionFeedback.value = outcome.message
                        authStatusMessage.value = outcome.message
                    }
                    is InviteRedemptionOutcome.Error -> {
                        inviteActionFeedback.value = outcome.message
                        authStatusMessage.value = outcome.message
                    }
                }
                isInviteActionBusy.value = false
            }
        } else {
            if (!GroupInviteCrypto.isHighEntropyInviteToken(normalized)) {
                val msg = "Formato de token no válido. Debe empezar por INV- y contener el código completo."
                inviteActionFeedback.value = msg
                authStatusMessage.value = msg
                return
            }
            val displayGroup = groupNameHint.trim().ifBlank { "Grupo Demo" }
            val updated = userProfile.value.copy(
                groupId = "demo_joined_group",
                groupInviteCode = "",
                groupName = displayGroup
            )
            userProfile.value = updated
            currentGroupRole.value = GroupRole.MEMBER
            val msg = "Unión simulada solo en modo demo local. Inicia sesión con Google para unirte a un grupo real."
            inviteActionFeedback.value = msg
            authStatusMessage.value = msg
        }
    }

    fun leaveCurrentGroup() {
        val uid = currentUserId.value
        val repo = socialRepository
        val activeGroupId = SocialSessionPolicy.resolveTargetGroupId(userProfile.value)
        if (activeGroupId.isBlank()) return

        if (uid != null && repo != null) {
            if (currentGroupRole.value == GroupRole.OWNER) {
                inviteActionFeedback.value = "Eres el propietario del grupo; las reglas protegen la propiedad para evitar grupos huérfanos."
                return
            }
            isInviteActionBusy.value = true
            viewModelScope.launch {
                repo.leaveGroup(activeGroupId, uid)
                    .onSuccess {
                        val updated = userProfile.value.copy(
                            groupId = "",
                            groupInviteCode = "",
                            groupName = ""
                        )
                        userProfile.value = updated
                        repo.saveUserProfile(updated, uid)
                        startPersonalScopedObservers(uid)
                        val msg = "Has salido del grupo correctamente."
                        inviteActionFeedback.value = msg
                        authStatusMessage.value = msg
                    }
                    .onFailure { err ->
                        inviteActionFeedback.value = "No se pudo salir del grupo: ${err.localizedMessage ?: "error de permisos o conexión"}"
                    }
                isInviteActionBusy.value = false
            }
        } else {
            val updated = userProfile.value.copy(groupId = "", groupInviteCode = "", groupName = "")
            userProfile.value = updated
            activeGroupInvites.value = emptyList()
            groupMembers.value = emptyList()
            currentGroupRole.value = null
            inviteActionFeedback.value = "Has salido del grupo local (modo demo)."
        }
    }

    fun addMiniGameScore(points: Int) {
        if (points <= 0) return
        val newScore = userProfile.value.gamesHighScore + points
        val updated = userProfile.value.copy(gamesHighScore = newScore)
        userProfile.value = updated
        playFeedbackSound(true)
        persistProfileIfAuthenticated(updated)
    }

    private fun persistProfileIfAuthenticated(profile: UserProfile) {
        val uid = currentUserId.value ?: return
        val repo = socialRepository ?: return
        viewModelScope.launch {
            repo.saveUserProfile(profile, uid).onFailure { err ->
                authStatusMessage.value = "Error al guardar perfil: ${err.localizedMessage}"
            }
        }
    }

    private fun resolveActiveWriteGroupId(): String {
        val uid = currentUserId.value
        val profileGroup = SocialSessionPolicy.resolveTargetGroupId(userProfile.value)
        return if (uid != null) {
            SocialSessionPolicy.resolveGroupIdForWrite(profileGroup, uid)
        } else {
            profileGroup.ifBlank { SocialSessionPolicy.GUEST_DEMO_GROUP_ID }
        }
    }

    // --- World 1: Outing CRUD, Calendar & Map Actions ---
    fun saveOrUpdateOuting(outing: Outing) {
        val existingList = outings.value.toMutableList()
        val existingIdx = existingList.indexOfFirst { it.id == outing.id && outing.id.isNotBlank() }
        val activeGroupId = resolveActiveWriteGroupId()
        val finalOuting = if (outing.id.isBlank()) {
            outing.copy(
                id = "outing_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                ownerId = currentUserId.value ?: SocialSessionPolicy.GUEST_DEMO_USER_ID,
                groupId = activeGroupId
            )
        } else {
            outing.copy(groupId = outing.groupId.ifBlank { activeGroupId })
        }

        val isNew = existingIdx < 0
        if (existingIdx >= 0) {
            existingList[existingIdx] = finalOuting
        } else {
            existingList.add(finalOuting)
        }
        outings.value = existingList.sortedBy { it.dateIso + " " + it.time }

        if (isNew || finalOuting.outingStatus == OutingStatus.CONFIRMED) {
            NotificationHelper.showOutingNotification(
                context = repository.appContext,
                enabled = notificationsEnabled.value,
                title = if (isNew) "Nueva salida: ${finalOuting.title}" else "Salida actualizada: ${finalOuting.title}",
                body = "${finalOuting.dateIso} a las ${finalOuting.time} • ${finalOuting.location}"
            )
        }

        val uid = currentUserId.value
        val repo = socialRepository
        if (uid != null && repo != null) {
            viewModelScope.launch {
                repo.upsertOuting(finalOuting, uid).onFailure { err ->
                    authStatusMessage.value = "No se pudo sincronizar '${finalOuting.title}': ${err.localizedMessage}"
                }
            }
        }
    }

    fun updateOutingStatusColor(outingId: String, newStatus: OutingStatus) {
        val target = outings.value.firstOrNull { it.id == outingId } ?: return
        saveOrUpdateOuting(target.copy(status = newStatus.name))
    }

    fun updateOutingRsvp(outingId: String, choice: RsvpChoice) {
        val target = outings.value.firstOrNull { it.id == outingId } ?: return
        if (!target.groupId.startsWith("personal_") && !socialSyncState.value.isGuestDemo) {
            val uid = currentUserId.value ?: return
            val group = activeSocialGroup.value
            val generationId = target.groupGenerationId
            if (group?.id != target.groupId || group.generationId != generationId ||
                groupOutingRsvpState.value !is CloudLoadState.Loaded ||
                !isCurrentGroupRsvpScope(uid, target.groupId, generationId)
            ) {
                val message = (groupOutingRsvpState.value as? CloudLoadState.Error)?.message
                    ?: "Tu acceso v2 al grupo aún no está verificado; no se ha guardado ninguna respuesta."
                authStatusMessage.value = message
                return
            }
            val repo = socialRepository ?: return
            playFeedbackSound(false)
            viewModelScope.launch {
                repo.updateGroupOutingRsvpTransactional(
                    outingId = outingId,
                    groupId = target.groupId,
                    groupGenerationId = generationId,
                    choice = choice,
                    userId = uid
                ).onFailure { err ->
                    val message = "No se pudo guardar tu respuesta: ${err.localizedMessage ?: "comprueba tu acceso y conexión"}"
                    if (isCurrentGroupFeedScope(uid, target.groupId, generationId) &&
                        (!isCurrentGroupRsvpScope(uid, target.groupId, generationId) ||
                            findRsvpFirestoreException(err)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED)
                    ) {
                        failGroupOutingRsvpObserver(message)
                    }
                    authStatusMessage.value = message
                }
            }
            return
        }

        val uid = currentUserId.value ?: SocialSessionPolicy.GUEST_DEMO_USER_ID

        val updatedMap = target.rsvpByUser.toMutableMap()
        if (choice == RsvpChoice.NONE) {
            updatedMap.remove(uid)
        } else {
            updatedMap[uid] = choice.name
        }

        val updated: Outing = if (target.rsvpByUser.isNotEmpty() || currentUserId.value != null) {
            val yes = updatedMap.values.count { it == RsvpChoice.YES.name }.toLong()
            val maybe = updatedMap.values.count { it == RsvpChoice.MAYBE.name }.toLong()
            val no = updatedMap.values.count { it == RsvpChoice.NO.name }.toLong()
            target.copy(
                myRsvp = choice.name,
                rsvpByUser = updatedMap,
                rsvpYesCount = yes,
                rsvpMaybeCount = maybe,
                rsvpNoCount = no
            )
        } else {
            val prevChoice = target.rsvpChoice
            var yes = target.rsvpYesCount
            var maybe = target.rsvpMaybeCount
            var no = target.rsvpNoCount
            if (prevChoice == RsvpChoice.YES && yes > 0) yes--
            if (prevChoice == RsvpChoice.MAYBE && maybe > 0) maybe--
            if (prevChoice == RsvpChoice.NO && no > 0) no--
            when (choice) {
                RsvpChoice.YES -> yes++
                RsvpChoice.MAYBE -> maybe++
                RsvpChoice.NO -> no++
                RsvpChoice.NONE -> {}
            }
            target.copy(
                myRsvp = choice.name,
                rsvpByUser = updatedMap,
                rsvpYesCount = yes,
                rsvpMaybeCount = maybe,
                rsvpNoCount = no
            )
        }

        val currentList = outings.value.toMutableList()
        val idx = currentList.indexOfFirst { it.id == outingId }
        if (idx >= 0) {
            currentList[idx] = updated
            outings.value = currentList
        }
        if (selectedOutingForDetail.value?.id == outingId) {
            selectedOutingForDetail.value = updated
        }
        playFeedbackSound(false)

        val authUid = currentUserId.value
        val repo = socialRepository
        if (authUid != null && repo != null) {
            viewModelScope.launch {
                repo.updateOutingRsvpTransactional(outingId, authUid, choice).onFailure { err ->
                    authStatusMessage.value = "Error al guardar tu asistencia: ${err.localizedMessage}"
                }
            }
        }
    }

    fun updateOutingCoordinates(
        outingId: String,
        isDestination: Boolean,
        lat: Double,
        lng: Double,
        placeLabel: String? = null
    ) {
        val target = outings.value.firstOrNull { it.id == outingId } ?: return
        val updated = if (isDestination) {
            target.copy(
                destLat = lat,
                destLng = lng,
                location = placeLabel?.takeIf { it.isNotBlank() } ?: target.location
            )
        } else {
            target.copy(
                meetLat = lat,
                meetLng = lng,
                meetingPoint = placeLabel?.takeIf { it.isNotBlank() } ?: target.meetingPoint
            )
        }
        saveOrUpdateOuting(updated)
    }

    fun addPhotoToOutingAlbum(outingId: String, photoUriOrPreset: String) {
        val target = outings.value.firstOrNull { it.id == outingId } ?: outings.value.firstOrNull() ?: return
        val updatedPhotos = (listOf(photoUriOrPreset) + target.albumPhotos).take(20)
        saveOrUpdateOuting(target.copy(albumPhotos = updatedPhotos))
    }

    fun deleteOuting(outingId: String) {
        val target = outings.value.firstOrNull { it.id == outingId } ?: return
        if (!socialSyncState.value.isGuestDemo && !target.groupId.startsWith("personal_")) {
            authStatusMessage.value =
                "Las salidas grupales no se borran para conservar sus respuestas; márcala como cancelada."
            return
        }
        outings.value = outings.value.filterNot { it.id == outingId }
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid != null && repo != null) {
            viewModelScope.launch {
                repo.deleteOuting(outingId).onFailure { err ->
                    authStatusMessage.value = "Error al eliminar la salida: ${err.localizedMessage}"
                }
            }
        }
    }

    // --- World 1: Private group feed ---
    fun visibleGroupFeedPosts(posts: List<GroupPost>): List<GroupPost> {
        val uid = currentUserId.value ?: return emptyList()
        val group = activeSocialGroup.value ?: return emptyList()
        val generationId = group.generationId
        val isV2Member = activeGroupMembers.value.any {
            it.userId == uid && it.groupId == group.id && it.groupGenerationId == generationId
        }
        if (!isV2Member || !isCurrentGroupFeedScope(uid, group.id, generationId)) return emptyList()
        return posts.filter { it.belongsToGeneration(group.id, generationId) }
    }

    private fun isCurrentGroupPostLikeScope(
        uid: String,
        groupId: String,
        generationId: String,
        postId: String
    ): Boolean {
        val scope = "$uid::$groupId::$generationId"
        if (!isCurrentGroupFeedScope(uid, groupId, generationId) || groupFeedObservedScope != scope) return false
        val group = activeSocialGroup.value ?: return false
        if (!activeGroupMembers.value.any { it.belongsToActiveGroup(uid, group) }) return false
        return groupFeedState.value.posts.any {
            it.id == postId && it.belongsToGeneration(groupId, generationId)
        }
    }

    private fun updateGroupPostLikeState(postId: String, likeState: GroupPostLikeState) {
        val current = groupFeedState.value
        if (current.posts.none { it.id == postId }) return
        groupFeedState.value = current.copy(
            postLikeStates = current.postLikeStates + (postId to likeState)
        )
    }

    fun loadGroupPostLike(postId: String) {
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        val generationId = group.generationId
        if (postId in groupFeedState.value.deletingPostIds ||
            !isCurrentGroupPostLikeScope(uid, group.id, generationId, postId)
        ) return
        val existing = groupFeedState.value.postLikeStates[postId]
        if (existing != null && existing.status != GroupPostLikeStatus.ERROR) return
        if (groupPostLikeJobs[postId]?.isActive == true) return
        val repo = socialRepository ?: run {
            updateGroupPostLikeState(
                postId,
                GroupPostLikeState(
                    status = GroupPostLikeStatus.ERROR,
                    message = "No se pudo comprobar tu reacción."
                )
            )
            return
        }

        updateGroupPostLikeState(
            postId,
            GroupPostLikeState(
                status = GroupPostLikeStatus.LOADING,
                isLiked = existing?.isLiked ?: false
            )
        )
        val likeJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = repo.getOwnGroupPostLike(postId, group.id, generationId)
                if (!isCurrentGroupPostLikeScope(uid, group.id, generationId, postId)) return@launch
                result.onSuccess { isLiked ->
                    updateGroupPostLikeState(
                        postId,
                        GroupPostLikeState(status = GroupPostLikeStatus.READY, isLiked = isLiked)
                    )
                }.onFailure { error ->
                    Log.w("MainViewModel", "Group post like read error: ${error::class.simpleName ?: "Unknown"}")
                    updateGroupPostLikeState(
                        postId,
                        GroupPostLikeState(
                            status = GroupPostLikeStatus.ERROR,
                            message = "No se pudo comprobar tu reacción. Toca para reintentar."
                        )
                    )
                }
            } finally {
                if (groupPostLikeJobs[postId] === coroutineContext[Job]) groupPostLikeJobs.remove(postId)
            }
        }
        groupPostLikeJobs[postId] = likeJob
        likeJob.start()
    }

    fun toggleGroupPostLike(postId: String) {
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        val generationId = group.generationId
        if (!isCurrentGroupPostLikeScope(uid, group.id, generationId, postId)) return
        val previous = groupFeedState.value.postLikeStates[postId] ?: return
        if (previous.status == GroupPostLikeStatus.ERROR) {
            loadGroupPostLike(postId)
            return
        }
        if (previous.status != GroupPostLikeStatus.READY || previous.isSaving) return
        val repo = socialRepository ?: run {
            updateGroupPostLikeState(
                postId,
                previous.copy(
                    status = GroupPostLikeStatus.ERROR,
                    message = "No se pudo guardar tu reacción."
                )
            )
            return
        }
        val shouldLike = !previous.isLiked
        updateGroupPostLikeState(postId, previous.copy(isSaving = true, message = null))

        val likeJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = repo.setOwnGroupPostLike(
                    postId = postId,
                    groupId = group.id,
                    generationId = generationId,
                    liked = shouldLike
                )
                if (!isCurrentGroupPostLikeScope(uid, group.id, generationId, postId)) return@launch
                result.onSuccess {
                    updateGroupPostLikeState(
                        postId,
                        GroupPostLikeState(status = GroupPostLikeStatus.READY, isLiked = shouldLike)
                    )
                }.onFailure { error ->
                    Log.w("MainViewModel", "Group post like write error: ${error::class.simpleName ?: "Unknown"}")
                    updateGroupPostLikeState(
                        postId,
                        GroupPostLikeState(
                            status = GroupPostLikeStatus.ERROR,
                            isLiked = previous.isLiked,
                            message = "No se pudo guardar tu reacción. Toca para reintentar."
                        )
                    )
                }
            } finally {
                if (groupPostLikeJobs[postId] === coroutineContext[Job]) groupPostLikeJobs.remove(postId)
            }
        }
        groupPostLikeJobs[postId] = likeJob
        likeJob.start()
    }

    private fun isCurrentGroupPostCommentsScope(
        uid: String,
        groupId: String,
        generationId: String,
        postId: String,
        parentCommentId: String
    ): Boolean {
        val state = groupPostCommentsStates.value[postId] ?: return false
        val selectedParent = state.parentComment
        val selectedParentId = selectedParent?.id.orEmpty()
        val expectedScope = "$uid::$groupId::$generationId::$postId::$parentCommentId"
        return postId !in groupFeedState.value.deletingPostIds &&
            isCurrentGroupPostLikeScope(uid, groupId, generationId, postId) &&
            groupPostCommentsObservedScope == expectedScope &&
            selectedParentId == parentCommentId &&
            (selectedParent == null || (
                selectedParent.parentCommentId.isBlank() &&
                    selectedParent.postId == postId &&
                    selectedParent.groupId == groupId &&
                    selectedParent.groupGenerationId == generationId
                ))
    }

    private fun updateGroupPostCommentsState(
        postId: String,
        transform: (GroupPostCommentsState) -> GroupPostCommentsState
    ) {
        val current = groupPostCommentsStates.value[postId] ?: return
        groupPostCommentsStates.value = groupPostCommentsStates.value + (postId to transform(current))
    }

    private fun stopGroupPostCommentsObserver(clearState: Boolean) {
        groupPostCommentsObserverJob?.cancel()
        groupPostCommentsObserverJob = null
        groupPostCommentsLoadMoreJob?.cancel()
        groupPostCommentsLoadMoreJob = null
        cancelGroupPostCommentsMutationJobs()
        groupPostCommentsObservedScope = null
        groupPostCommentsOlderCursor = null
        groupPostCommentsRecent = emptyList()
        groupPostCommentsOlder = emptyList()
        groupPostCommentsHasStartedPagination = false
        if (clearState) groupPostCommentsStates.value = emptyMap()
    }

    private fun cancelGroupPostCommentsMutationJobs() {
        groupPostCommentsMutationJobs.toList().forEach { it.cancel() }
        groupPostCommentsMutationJobs.clear()
    }

    fun toggleGroupPostComments(postId: String) {
        if (postId in groupPostCommentsStates.value) {
            closeGroupPostComments(postId)
            return
        }
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        val generationId = group.generationId
        if (!isCurrentGroupPostLikeScope(uid, group.id, generationId, postId) ||
            postId in groupFeedState.value.deletingPostIds
        ) return
        stopGroupPostCommentsObserver(clearState = true)
        groupPostCommentsStates.value = mapOf(postId to GroupPostCommentsState())
        startGroupPostCommentsObserver(uid, group.id, generationId, postId, parentComment = null)
    }

    fun closeGroupPostComments(postId: String) {
        if (postId !in groupPostCommentsStates.value) return
        stopGroupPostCommentsObserver(clearState = true)
    }

    fun openGroupPostCommentThread(postId: String, rootComment: GroupPostComment) {
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        val generationId = group.generationId
        val currentState = groupPostCommentsStates.value[postId] ?: return
        if (currentState.parentComment != null ||
            !rootComment.parentCommentId.isBlank() ||
            !rootComment.belongsToConversation(postId, group.id, generationId, "") ||
            currentState.comments.none { it.id == rootComment.id } ||
            !isCurrentGroupPostLikeScope(uid, group.id, generationId, postId)
        ) return
        startGroupPostCommentsObserver(uid, group.id, generationId, postId, rootComment)
    }

    fun returnToGroupPostComments(postId: String) {
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        val currentState = groupPostCommentsStates.value[postId] ?: return
        if (currentState.parentComment == null ||
            !isCurrentGroupPostLikeScope(uid, group.id, group.generationId, postId)
        ) return
        startGroupPostCommentsObserver(uid, group.id, group.generationId, postId, parentComment = null)
    }

    private fun startGroupPostCommentsObserver(
        uid: String,
        groupId: String,
        generationId: String,
        postId: String,
        parentComment: GroupPostComment?
    ) {
        if (!isCurrentGroupPostLikeScope(uid, groupId, generationId, postId)) return
        val parentCommentId = parentComment?.id.orEmpty()
        val scope = "$uid::$groupId::$generationId::$postId::$parentCommentId"
        groupPostCommentsObserverJob?.cancel()
        groupPostCommentsLoadMoreJob?.cancel()
        groupPostCommentsLoadMoreJob = null
        cancelGroupPostCommentsMutationJobs()
        groupPostCommentsObservedScope = scope
        groupPostCommentsOlderCursor = null
        groupPostCommentsRecent = emptyList()
        groupPostCommentsOlder = emptyList()
        groupPostCommentsHasStartedPagination = false
        val priorState = groupPostCommentsStates.value[postId] ?: GroupPostCommentsState()
        groupPostCommentsStates.value = mapOf(
            postId to priorState.copy(
                status = GroupPostCommentsStatus.LOADING,
                parentComment = parentComment,
                comments = emptyList(),
                nextCursor = null,
                hasMore = false,
                isLoadingMore = false,
                isPublishing = false,
                deletingCommentIds = emptySet(),
                draft = "",
                editingCommentId = null,
                editingDraft = "",
                isSavingEdit = false,
                message = null
            )
        )
        val repo = socialRepository
        if (repo == null) {
            updateGroupPostCommentsState(postId) {
                it.copy(status = GroupPostCommentsStatus.ERROR, message = "Firebase no está disponible para cargar los comentarios.")
            }
            return
        }
        val observerJob = viewModelScope.launch {
            repo.observeGroupPostComments(postId, groupId, generationId, parentCommentId)
                .catch { error ->
                    if (!isCurrentGroupPostCommentsScope(uid, groupId, generationId, postId, parentCommentId)) return@catch
                    Log.w("MainViewModel", "Group post comments observer error: ${error::class.simpleName ?: "Unknown"}")
                    updateGroupPostCommentsState(postId) {
                        it.copy(
                            status = GroupPostCommentsStatus.ERROR,
                            isLoadingMore = false,
                            message = "No se pudieron cargar los comentarios. Comprueba tu acceso y vuelve a intentarlo."
                        )
                    }
                }
                .collect { page ->
                    if (!isCurrentGroupPostCommentsScope(uid, groupId, generationId, postId, parentCommentId)) return@collect
                    if (!groupPostCommentsHasStartedPagination) groupPostCommentsOlderCursor = page.nextCursor
                    groupPostCommentsRecent = page.comments
                    val current = groupPostCommentsStates.value[postId] ?: return@collect
                    groupPostCommentsStates.value = mapOf(
                        postId to current.copy(
                            status = GroupPostCommentsStatus.READY,
                            comments = mergeGroupPostCommentPages(groupPostCommentsRecent, groupPostCommentsOlder),
                            nextCursor = groupPostCommentsOlderCursor,
                            hasMore = if (groupPostCommentsHasStartedPagination) current.hasMore else page.hasMore,
                            message = null
                        )
                    )
                }
        }
        groupPostCommentsObserverJob = observerJob
    }

    fun retryGroupPostComments(postId: String) {
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        val currentState = groupPostCommentsStates.value[postId] ?: return
        if (currentState.status != GroupPostCommentsStatus.ERROR ||
            !isCurrentGroupPostLikeScope(uid, group.id, group.generationId, postId)
        ) return
        startGroupPostCommentsObserver(
            uid,
            group.id,
            group.generationId,
            postId,
            currentState.parentComment
        )
    }

    fun loadMoreGroupPostComments(postId: String) {
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        val generationId = group.generationId
        val parentCommentId = groupPostCommentsStates.value[postId]?.parentComment?.id.orEmpty()
        val state = groupPostCommentsStates.value[postId] ?: return
        val cursor = groupPostCommentsOlderCursor ?: return
        val repo = socialRepository ?: return
        if (!isCurrentGroupPostCommentsScope(uid, group.id, generationId, postId, parentCommentId) ||
            state.status != GroupPostCommentsStatus.READY || !state.hasMore || state.isLoadingMore
        ) return
        groupPostCommentsHasStartedPagination = true
        groupPostCommentsStates.value = mapOf(postId to state.copy(isLoadingMore = true, message = null))
        groupPostCommentsLoadMoreJob = viewModelScope.launch {
            val result = repo.fetchOlderGroupPostCommentsPage(
                postId,
                group.id,
                generationId,
                parentCommentId,
                cursor
            )
            if (!isCurrentGroupPostCommentsScope(uid, group.id, generationId, postId, parentCommentId) ||
                groupPostCommentsOlderCursor !== cursor
            ) return@launch
            result.onSuccess { page ->
                groupPostCommentsOlder = mergeGroupPostCommentPages(groupPostCommentsOlder, page.comments)
                groupPostCommentsOlderCursor = page.nextCursor
                updateGroupPostCommentsState(postId) {
                    it.copy(
                        comments = mergeGroupPostCommentPages(groupPostCommentsRecent, groupPostCommentsOlder),
                        nextCursor = page.nextCursor,
                        hasMore = page.hasMore,
                        isLoadingMore = false,
                        message = null
                    )
                }
            }.onFailure { error ->
                Log.w("MainViewModel", "Group post comments pagination error: ${error::class.simpleName ?: "Unknown"}")
                updateGroupPostCommentsState(postId) {
                    it.copy(
                        isLoadingMore = false,
                        message = "No se pudieron cargar más comentarios. Vuelve a intentarlo."
                    )
                }
            }
            groupPostCommentsLoadMoreJob = null
        }
    }

    fun updateGroupPostCommentDraft(postId: String, draft: String) {
        val state = groupPostCommentsStates.value[postId] ?: return
        if (state.status != GroupPostCommentsStatus.READY || state.isPublishing) return
        updateGroupPostCommentsState(postId) {
            it.copy(draft = draft.take(GroupPostCommentsPaging.MAX_TEXT_LENGTH), message = null)
        }
    }

    fun publishGroupPostComment(postId: String) {
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        val generationId = group.generationId
        val state = groupPostCommentsStates.value[postId] ?: return
        val parentComment = state.parentComment
        val parentCommentId = parentComment?.id.orEmpty()
        val text = state.draft.trim().take(GroupPostCommentsPaging.MAX_TEXT_LENGTH)
        val membership = activeGroupMembers.value.firstOrNull { it.belongsToActiveGroup(uid, group) }
        val repo = socialRepository
        if (text.isBlank() || state.isPublishing || membership == null || repo == null ||
            parentComment?.isDeleted == true ||
            !isCurrentGroupPostCommentsScope(uid, group.id, generationId, postId, parentCommentId)
        ) return
        val authorName = membership.displayName.trim().take(80).ifBlank { "Miembro" }
        updateGroupPostCommentsState(postId) { it.copy(isPublishing = true, message = null) }
        val mutationJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val result = repo.createGroupPostComment(
                postId = postId,
                groupId = group.id,
                generationId = generationId,
                authorName = authorName,
                text = text,
                parentCommentId = parentCommentId,
                userId = uid
            )
            if (!isCurrentGroupPostCommentsScope(uid, group.id, generationId, postId, parentCommentId)) return@launch
            result.onSuccess {
                if (!isCurrentGroupPostCommentsScope(uid, group.id, generationId, postId, parentCommentId)) return@onSuccess
                updateGroupPostCommentsState(postId) {
                    it.copy(
                        draft = "",
                        isPublishing = false,
                        message = null,
                        publishSuccessToken = it.publishSuccessToken + 1L
                    )
                }
            }.onFailure { error ->
                if (!isCurrentGroupPostCommentsScope(uid, group.id, generationId, postId, parentCommentId)) return@onFailure
                Log.w("MainViewModel", "Group post comment write error: ${error::class.simpleName ?: "Unknown"}")
                updateGroupPostCommentsState(postId) {
                    it.copy(
                        isPublishing = false,
                        message = "No se pudo publicar el comentario. Comprueba tu conexión y acceso."
                    )
                }
            }
        }
        groupPostCommentsMutationJobs += mutationJob
        mutationJob.invokeOnCompletion { groupPostCommentsMutationJobs.remove(mutationJob) }
        mutationJob.start()
    }

    private fun findGroupPostComment(state: GroupPostCommentsState, commentId: String): GroupPostComment? =
        state.comments.firstOrNull { it.id == commentId } ?: state.parentComment?.takeIf { it.id == commentId }

    fun beginEditGroupPostComment(postId: String, commentId: String) {
        val uid = currentUserId.value ?: return
        val state = groupPostCommentsStates.value[postId] ?: return
        val comment = findGroupPostComment(state, commentId) ?: return
        if (comment.authorId != uid || comment.isDeleted || state.isSavingEdit) return
        updateGroupPostCommentsState(postId) {
            it.copy(editingCommentId = commentId, editingDraft = comment.text, message = null)
        }
    }

    fun updateGroupPostCommentEditDraft(postId: String, draft: String) {
        val state = groupPostCommentsStates.value[postId] ?: return
        if (state.editingCommentId == null || state.isSavingEdit) return
        updateGroupPostCommentsState(postId) {
            it.copy(editingDraft = draft.take(GroupPostCommentsPaging.MAX_TEXT_LENGTH))
        }
    }

    fun cancelEditGroupPostComment(postId: String) {
        val state = groupPostCommentsStates.value[postId] ?: return
        if (state.isSavingEdit) return
        updateGroupPostCommentsState(postId) {
            it.copy(editingCommentId = null, editingDraft = "", message = null)
        }
    }

    fun saveEditGroupPostComment(postId: String, commentId: String) {
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        val state = groupPostCommentsStates.value[postId] ?: return
        val comment = findGroupPostComment(state, commentId) ?: return
        val parentCommentId = state.parentComment?.id.orEmpty()
        val text = state.editingDraft.trim().take(GroupPostCommentsPaging.MAX_TEXT_LENGTH)
        val repo = socialRepository ?: return
        if (state.editingCommentId != commentId || state.isSavingEdit || text.isBlank() ||
            comment.authorId != uid || comment.isDeleted ||
            !isCurrentGroupPostCommentsScope(uid, group.id, group.generationId, postId, parentCommentId)
        ) return
        updateGroupPostCommentsState(postId) { it.copy(isSavingEdit = true, message = null) }
        val mutationJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val result = repo.editGroupPostComment(
                postId = postId,
                groupId = group.id,
                generationId = group.generationId,
                commentId = commentId,
                parentCommentId = comment.parentCommentId,
                text = text,
                userId = uid
            )
            if (!isCurrentGroupPostCommentsScope(uid, group.id, group.generationId, postId, parentCommentId)) return@launch
            result.onSuccess {
                if (!isCurrentGroupPostCommentsScope(uid, group.id, group.generationId, postId, parentCommentId)) return@onSuccess
                updateGroupPostCommentsState(postId) { current ->
                    val edited = comment.copy(text = text)
                    current.copy(
                        comments = current.comments.map { if (it.id == commentId) edited else it },
                        parentComment = current.parentComment?.let { if (it.id == commentId) edited else it },
                        editingCommentId = null,
                        editingDraft = "",
                        isSavingEdit = false,
                        message = null
                    )
                }
            }.onFailure { error ->
                if (!isCurrentGroupPostCommentsScope(uid, group.id, group.generationId, postId, parentCommentId)) return@onFailure
                Log.w("MainViewModel", "Group post comment edit error: ${error::class.simpleName ?: "Unknown"}")
                updateGroupPostCommentsState(postId) {
                    it.copy(isSavingEdit = false, message = "No se pudo editar el comentario. Vuelve a intentarlo.")
                }
            }
        }
        groupPostCommentsMutationJobs += mutationJob
        mutationJob.invokeOnCompletion { groupPostCommentsMutationJobs.remove(mutationJob) }
        mutationJob.start()
    }

    fun softDeleteGroupPostComment(postId: String, commentId: String) {
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        val generationId = group.generationId
        val state = groupPostCommentsStates.value[postId] ?: return
        val comment = findGroupPostComment(state, commentId) ?: return
        val parentCommentId = state.parentComment?.id.orEmpty()
        val repo = socialRepository ?: return
        if (comment.authorId != uid || comment.isDeleted || state.isSavingEdit ||
            commentId in state.deletingCommentIds ||
            !isCurrentGroupPostCommentsScope(uid, group.id, generationId, postId, parentCommentId)
        ) return
        updateGroupPostCommentsState(postId) {
            it.copy(deletingCommentIds = it.deletingCommentIds + commentId, message = null)
        }
        val mutationJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val result = repo.softDeleteGroupPostComment(
                postId = postId,
                groupId = group.id,
                generationId = generationId,
                commentId = commentId,
                parentCommentId = comment.parentCommentId,
                userId = uid
            )
            if (!isCurrentGroupPostCommentsScope(uid, group.id, generationId, postId, parentCommentId)) return@launch
            result.onSuccess {
                if (!isCurrentGroupPostCommentsScope(uid, group.id, generationId, postId, parentCommentId)) return@onSuccess
                updateGroupPostCommentsState(postId) { current ->
                    val deleted = comment.copy(text = "", isDeleted = true)
                    current.copy(
                        comments = current.comments.map { if (it.id == commentId) deleted else it },
                        parentComment = current.parentComment?.let { if (it.id == commentId) deleted else it },
                        deletingCommentIds = current.deletingCommentIds - commentId,
                        editingCommentId = current.editingCommentId.takeUnless { it == commentId },
                        editingDraft = if (current.editingCommentId == commentId) "" else current.editingDraft,
                        message = null
                    )
                }
            }.onFailure { error ->
                if (!isCurrentGroupPostCommentsScope(uid, group.id, generationId, postId, parentCommentId)) return@onFailure
                Log.w("MainViewModel", "Group post comment delete error: ${error::class.simpleName ?: "Unknown"}")
                updateGroupPostCommentsState(postId) {
                    it.copy(
                        deletingCommentIds = it.deletingCommentIds - commentId,
                        message = "No se pudo eliminar el comentario. Comprueba tu acceso y vuelve a intentarlo."
                    )
                }
            }
        }
        groupPostCommentsMutationJobs += mutationJob
        mutationJob.invokeOnCompletion { groupPostCommentsMutationJobs.remove(mutationJob) }
        mutationJob.start()
    }

    fun beginEditGroupPost(postId: String) {
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        if (socialSyncState.value.origin != DataOrigin.CLOUD_REAL || groupPostEditState.value.isSaving) return
        val post = groupFeedState.value.posts.firstOrNull { it.id == postId } ?: return
        if (post.authorId != uid || !post.belongsToGeneration(group.id, group.generationId) ||
            postId in groupFeedState.value.deletingPostIds ||
            !isCurrentGroupFeedScope(uid, group.id, group.generationId) ||
            activeGroupMembers.value.none { it.belongsToActiveGroup(uid, group) }
        ) return
        val sessionGeneration = ++groupPostEditSessionGeneration
        groupPostEditState.value = GroupPostEditState(
            postId = post.id,
            groupId = group.id,
            groupGenerationId = group.generationId,
            originalText = post.text,
            draft = post.text,
            sessionGeneration = sessionGeneration
        )
    }

    fun updateGroupPostEditDraft(text: String) {
        val state = groupPostEditState.value
        if (!state.isOpen || state.isSaving) return
        if (text.length > 2000) {
            groupPostEditState.value = state.copy(message = "El texto no puede superar 2000 caracteres.")
            return
        }
        groupPostEditState.value = state.copy(draft = text, message = null)
    }

    fun cancelGroupPostEdit() {
        if (groupPostEditState.value.isSaving) return
        clearGroupPostEditState()
    }

    fun saveGroupPostEdit() {
        val state = groupPostEditState.value
        val postId = state.postId ?: return
        val groupId = state.groupId ?: return
        val generationId = state.groupGenerationId ?: return
        val uid = currentUserId.value ?: return
        val repo = socialRepository ?: return
        if (state.isSaving) return
        if (!isCurrentGroupPostEditScope(uid, postId, groupId, generationId, state.sessionGeneration)) {
            clearGroupPostEditStateIfCurrent(postId, state.sessionGeneration)
            return
        }
        val post = groupFeedState.value.posts.firstOrNull { it.id == postId } ?: run {
            clearGroupPostEditStateIfCurrent(postId, state.sessionGeneration)
            return
        }
        val cleanText = state.draft.trim()
        if (cleanText.isBlank() || cleanText.length > 2000) {
            groupPostEditState.value = state.copy(
                message = "Escribe un texto de 1 a 2000 caracteres."
            )
            return
        }
        groupPostEditState.value = state.copy(isSaving = true, message = null)
        viewModelScope.launch {
            val result = repo.editGroupPost(
                postId = postId,
                expectedGroupId = groupId,
                expectedGenerationId = generationId,
                text = cleanText,
                userId = uid
            )
            if (!isCurrentGroupPostEditScope(uid, postId, groupId, generationId, state.sessionGeneration)) {
                clearGroupPostEditStateIfCurrent(postId, state.sessionGeneration)
                return@launch
            }
            result.fold(
                onSuccess = { updatedPost ->
                    if (updatedPost.id != postId || updatedPost.authorId != uid ||
                        !updatedPost.belongsToGeneration(groupId, generationId) ||
                        updatedPost.text != cleanText || updatedPost.createdAt != post.createdAt ||
                        updatedPost.updatedAt == null
                    ) {
                        groupPostEditState.value = groupPostEditState.value.copy(
                            isSaving = false,
                            message = "No se pudo confirmar la publicación editada. Vuelve a intentarlo."
                        )
                    } else {
                        replaceGroupFeedPost(updatedPost)
                        clearGroupPostEditStateIfCurrent(postId, state.sessionGeneration)
                    }
                },
                onFailure = { error ->
                    Log.w("MainViewModel", "Group post edit error: ${error::class.simpleName ?: "Unknown"}")
                    groupPostEditState.value = groupPostEditState.value.copy(
                        isSaving = false,
                        message = "No se pudo editar la publicación. Comprueba tu acceso y vuelve a intentarlo."
                    )
                }
            )
        }
    }

    private fun isCurrentGroupPostEditScope(
        uid: String,
        postId: String,
        groupId: String,
        generationId: String,
        sessionGeneration: Long
    ): Boolean {
        val state = groupPostEditState.value
        val group = activeSocialGroup.value ?: return false
        val post = groupFeedState.value.posts.firstOrNull { it.id == postId } ?: return false
        return currentUserId.value == uid && socialSyncState.value.origin == DataOrigin.CLOUD_REAL &&
            state.postId == postId && state.groupId == groupId && state.groupGenerationId == generationId &&
            state.sessionGeneration == sessionGeneration && groupPostEditSessionGeneration == sessionGeneration &&
            group.id == groupId && group.generationId == generationId &&
            groupFeedObservedScope == "$uid::$groupId::$generationId" &&
            isCurrentGroupFeedScope(uid, groupId, generationId) &&
            activeGroupMembers.value.any { it.belongsToActiveGroup(uid, group) } &&
            post.authorId == uid && post.belongsToGeneration(groupId, generationId) &&
            postId !in groupFeedState.value.deletingPostIds
    }

    private fun clearGroupPostEditStateIfCurrent(postId: String, sessionGeneration: Long) {
        val state = groupPostEditState.value
        if (state.postId == postId && state.sessionGeneration == sessionGeneration) clearGroupPostEditState()
    }

    private fun clearGroupPostEditState() {
        groupPostEditSessionGeneration++
        groupPostEditState.value = GroupPostEditState()
    }

    private fun invalidateUnavailableGroupPostEdit() {
        val state = groupPostEditState.value
        val postId = state.postId ?: return
        val groupId = state.groupId ?: return
        val generationId = state.groupGenerationId ?: return
        if (!isCurrentGroupPostEditScope(
                currentUserId.value.orEmpty(),
                postId,
                groupId,
                generationId,
                state.sessionGeneration
            )
        ) clearGroupPostEditStateIfCurrent(postId, state.sessionGeneration)
    }

    private fun replaceGroupFeedPost(updatedPost: GroupPost) {
        groupFeedRecentPosts = groupFeedRecentPosts.map { if (it.id == updatedPost.id) updatedPost else it }
        groupFeedOlderPosts = groupFeedOlderPosts.map { if (it.id == updatedPost.id) updatedPost else it }
        val current = groupFeedState.value
        groupFeedState.value = current.copy(
            posts = current.posts.map { if (it.id == updatedPost.id) updatedPost else it }
        )
    }

    fun retryGroupFeed() {
        val uid = currentUserId.value ?: return
        val groupId = activeSocialGroup.value?.id ?: return
        if (!isCurrentGroupFeedScope(uid, groupId)) return
        groupFeedJob?.cancel()
        groupFeedJob = null
        groupFeedObservedScope = null
        clearGroupFeedPagination()
        ensureGroupFeedObserver(uid, groupId)
    }

    fun loadMoreGroupPosts() {
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        val groupId = group.id
        val generationId = group.generationId
        val scope = "$uid::$groupId::$generationId"
        val state = groupFeedState.value
        val cursor = groupFeedOlderCursor ?: return
        val repo = socialRepository ?: return
        val isStillMember = activeGroupMembers.value.any {
            it.userId == uid && it.groupId == groupId && it.groupGenerationId == generationId
        }
        if (!isCurrentGroupFeedScope(uid, groupId, generationId) ||
            groupFeedObservedScope != scope || !isStillMember || !state.hasMore ||
            state.isLoadingMore || state.hasNewerPosts
        ) return

        groupFeedHasStartedPagination = true
        groupFeedState.value = state.copy(isLoadingMore = true, loadMoreMessage = null)
        groupFeedLoadMoreJob = viewModelScope.launch {
            val result = repo.fetchOlderGroupPostsPage(groupId, generationId, cursor)
            if (groupFeedObservedScope != scope || groupFeedOlderCursor !== cursor ||
                !isCurrentGroupFeedScope(uid, groupId, generationId)
            ) return@launch
            val stillMember = activeGroupMembers.value.any {
                it.userId == uid && it.groupId == groupId && it.groupGenerationId == generationId
            }
            if (!stillMember) return@launch
            if (groupFeedState.value.hasNewerPosts) {
                groupFeedState.value = groupFeedState.value.copy(isLoadingMore = false)
                groupFeedLoadMoreJob = null
                return@launch
            }
            result.onSuccess { page ->
                groupFeedOlderPosts = mergeGroupPostPages(groupFeedOlderPosts, page.posts)
                groupFeedOlderCursor = page.nextCursor
                val mergedPosts = mergeGroupPostPages(groupFeedRecentPosts, groupFeedOlderPosts)
                groupFeedState.value = groupFeedState.value.copy(
                    status = if (mergedPosts.isEmpty()) GroupFeedStatus.EMPTY else GroupFeedStatus.READY,
                    posts = mergedPosts,
                    hasMore = page.hasMore,
                    isLoadingMore = false,
                    loadMoreMessage = null
                )
            }.onFailure {
                groupFeedState.value = groupFeedState.value.copy(
                    isLoadingMore = false,
                    loadMoreMessage = "No se pudo cargar más historial. Comprueba tu conexión y vuelve a intentarlo."
                )
            }
            groupFeedLoadMoreJob = null
        }
    }

    fun retryGroupOutingRsvps() {
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        val generationId = group.generationId
        if (!isCurrentGroupRsvpScope(uid, group.id, generationId)) {
            failGroupOutingRsvpObserver(
                "Tu membresía v2 ya no está confirmada; las respuestas se han ocultado."
            )
            return
        }
        groupOutingRsvpsJob?.cancel()
        groupOutingRsvpsJob = null
        groupOutingRsvpObservedScope = null
        ensureGroupOutingRsvpObserver(uid, group.id, group)
    }

    fun createGroupPost(text: String) {
        val uid = currentUserId.value
        val repo = socialRepository
        val group = activeSocialGroup.value
        val cleanText = text.trim().take(2000)
        if (uid.isNullOrBlank() || repo == null || group == null) {
            groupFeedState.value = groupFeedState.value.copy(
                status = GroupFeedStatus.ERROR,
                message = "Inicia sesión y entra en un grupo para publicar."
            )
            return
        }
        if (cleanText.isBlank()) return
        if (groupFeedState.value.isPublishing) return
        val membership = activeGroupMembers.value.firstOrNull {
            it.belongsToActiveGroup(uid, group)
        }
        if (membership == null || !isCurrentGroupFeedScope(uid, group.id)) {
            groupFeedState.value = groupFeedState.value.copy(
                status = GroupFeedStatus.ERROR,
                message = "Tu membresía todavía no está confirmada para publicar en este grupo."
            )
            return
        }

        val groupId = group.id
        val authorName = membership.displayName.trim().ifBlank { "Miembro" }
        groupFeedState.value = groupFeedState.value.copy(
            isPublishing = true,
            message = null,
            actionMessage = null
        )
        viewModelScope.launch {
            repo.createGroupPost(
                GroupPost(
                    authorId = uid,
                    authorName = authorName,
                    groupId = groupId,
                    text = cleanText
                ),
                uid
            ).onSuccess {
                if (isCurrentGroupFeedScope(uid, groupId)) {
                    groupFeedState.value = groupFeedState.value.copy(
                        isPublishing = false,
                        actionMessage = null,
                        publishSuccessToken = groupFeedState.value.publishSuccessToken + 1,
                        publishSuccessGroupId = groupId
                    )
                }
            }.onFailure { err ->
                if (isCurrentGroupFeedScope(uid, groupId)) {
                    groupFeedState.value = groupFeedState.value.copy(
                        isPublishing = false,
                        actionMessage = "No se pudo publicar: ${err.localizedMessage ?: "revisa tu conexión y acceso"}"
                    )
                }
            }
        }
    }

    fun deleteGroupPost(postId: String) {
        val uid = currentUserId.value ?: return
        val group = activeSocialGroup.value ?: return
        val post = groupFeedState.value.posts.firstOrNull { it.id == postId } ?: return
        val isV2Member = activeGroupMembers.value.any { it.belongsToActiveGroup(uid, group) }
        if (post.authorId != uid || post.groupId != group.id || !isV2Member ||
            !isCurrentGroupFeedScope(uid, group.id) || postId in groupFeedState.value.deletingPostIds ||
            groupFeedState.value.postLikeStates[postId]?.isSaving == true
        ) return
        val repo = socialRepository ?: return
        if (groupPostEditState.value.postId == postId) clearGroupPostEditState()
        groupPostLikeJobs.remove(postId)?.cancel()
        groupFeedState.value = groupFeedState.value.copy(
            deletingPostIds = groupFeedState.value.deletingPostIds + postId,
            postLikeStates = groupFeedState.value.postLikeStates - postId,
            actionMessage = null
        )
        viewModelScope.launch {
            repo.deleteGroupPost(postId, group.id, uid).onSuccess {
                if (isCurrentGroupFeedScope(uid, group.id)) {
                    groupFeedState.value = groupFeedState.value.copy(
                        deletingPostIds = groupFeedState.value.deletingPostIds - postId,
                        postLikeStates = groupFeedState.value.postLikeStates - postId,
                        actionMessage = null
                    )
                }
            }.onFailure { err ->
                if (isCurrentGroupFeedScope(uid, group.id)) {
                    groupFeedState.value = groupFeedState.value.copy(
                        deletingPostIds = groupFeedState.value.deletingPostIds - postId,
                        actionMessage = "No se pudo borrar la publicación: ${err.localizedMessage ?: "permiso denegado"}"
                    )
                    loadGroupPostLike(postId)
                }
            }
        }
    }

    // --- World 1: Group Chat & Voice Notes ---
    fun sendGroupTextMessage(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        val msg = GroupChatMessage(
            id = "msg_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            senderId = currentUserId.value ?: SocialSessionPolicy.GUEST_DEMO_USER_ID,
            senderName = userProfile.value.username.ifBlank { "Usuario" },
            groupId = SocialSessionPolicy.resolveTargetGroupId(userProfile.value),
            text = clean,
            messageType = "TEXT"
        )
        groupChatMessages.value = groupChatMessages.value + msg
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid != null && repo != null) {
            viewModelScope.launch {
                repo.sendChatMessage(msg, uid).onFailure { err ->
                    authStatusMessage.value = "Error al enviar mensaje: ${err.localizedMessage}"
                }
            }
        }
    }

    fun sendGroupVoiceMessage(
        durationSec: Int,
        transcriptionText: String,
        audioUrl: String = ""
    ) {
        val cleanDur = durationSec.coerceAtLeast(1)
        val msg = GroupChatMessage(
            id = "msg_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            senderId = currentUserId.value ?: SocialSessionPolicy.GUEST_DEMO_USER_ID,
            senderName = userProfile.value.username.ifBlank { "Usuario" },
            groupId = SocialSessionPolicy.resolveTargetGroupId(userProfile.value),
            text = "Nota de voz (0:${cleanDur.toString().padStart(2, '0')})",
            messageType = "VOICE",
            audioDurationSec = cleanDur.toLong(),
            audioUrl = audioUrl,
            transcription = transcriptionText.trim()
        )
        groupChatMessages.value = groupChatMessages.value + msg
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid != null && repo != null) {
            viewModelScope.launch {
                repo.sendChatMessage(msg, uid).onFailure { err ->
                    authStatusMessage.value = "Error al enviar nota de voz: ${err.localizedMessage}"
                }
            }
        }
    }

    fun shareOutingToGroupChat(outing: Outing) {
        val msg = GroupChatMessage(
            id = "msg_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            senderId = currentUserId.value ?: SocialSessionPolicy.GUEST_DEMO_USER_ID,
            senderName = userProfile.value.username.ifBlank { "Usuario" },
            groupId = SocialSessionPolicy.resolveTargetGroupId(userProfile.value),
            text = "He compartido la salida '${outing.title}'. ¿Quién se apunta?",
            messageType = "OUTING_SHARE",
            sharedOutingId = outing.id,
            sharedOutingTitle = "${outing.title} (${outing.dateIso} • ${outing.time} • ${outing.budgetPerPerson})"
        )
        groupChatMessages.value = groupChatMessages.value + msg
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid != null && repo != null) {
            viewModelScope.launch {
                repo.sendChatMessage(msg, uid).onFailure { err ->
                    authStatusMessage.value = "Error al compartir salida en el chat: ${err.localizedMessage}"
                }
            }
        }
    }

    fun toggleReactionOnChatMessage(messageId: String, emoji: String) {
        val currentList = groupChatMessages.value.toMutableList()
        val idx = currentList.indexOfFirst { it.id == messageId }
        if (idx == -1) return
        val msg = currentList[idx]
        val newReactions = if (msg.reactions.contains(emoji)) {
            msg.reactions - emoji
        } else {
            (msg.reactions + emoji).take(10)
        }
        currentList[idx] = msg.copy(reactions = newReactions)
        groupChatMessages.value = currentList

        val uid = currentUserId.value
        val repo = socialRepository
        if (uid != null && repo != null) {
            viewModelScope.launch {
                repo.updateMessageReactions(messageId, newReactions).onFailure { err ->
                    authStatusMessage.value = "Error al actualizar reacción: ${err.localizedMessage}"
                }
            }
        }
    }

    // --- World 1: Instantáneas (Stories) ---
    fun publishInstantaneaStory(
        caption: String,
        filterStyle: String,
        mediaUri: String,
        outingTitle: String
    ) {
        val story = OutingStory(
            id = "story_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            authorId = currentUserId.value ?: SocialSessionPolicy.GUEST_DEMO_USER_ID,
            authorName = userProfile.value.username.ifBlank { "Usuario" },
            groupId = SocialSessionPolicy.resolveTargetGroupId(userProfile.value),
            caption = caption.ifBlank { "Recuerdo compartido con el grupo" },
            filterStyle = filterStyle,
            mediaUri = mediaUri,
            outingTitle = outingTitle,
            likesCount = 1L
        )
        stories.value = listOf(story) + stories.value
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid != null && repo != null) {
            viewModelScope.launch {
                repo.createStory(story, uid).onFailure { err ->
                    authStatusMessage.value = "Error al publicar instantánea: ${err.localizedMessage}"
                }
            }
        }
    }

    fun likeInstantaneaStory(storyId: String) {
        val current = stories.value.toMutableList()
        val idx = current.indexOfFirst { it.id == storyId }
        if (idx == -1) return
        val target = current[idx]
        val newCount = target.likesCount + 1L
        current[idx] = target.copy(likesCount = newCount)
        stories.value = current

        val uid = currentUserId.value
        val repo = socialRepository
        if (uid != null && repo != null) {
            viewModelScope.launch {
                repo.likeStory(storyId, newCount).onFailure { err ->
                    authStatusMessage.value = "Error al dar me gusta: ${err.localizedMessage}"
                }
            }
        }
    }

    // --- World 1: Agentic AI Assistant Command Execution ---
    fun sendSocialAgentPrompt(prompt: String) {
        val clean = prompt.trim()
        if (clean.isBlank() || isSocialAgentBusy.value) return

        socialAgentMessages.value = socialAgentMessages.value + ChatMessage("user", clean)
        isSocialAgentBusy.value = true

        viewModelScope.launch {
            try {
                val summary = outings.value.joinToString("\n") {
                    "- ${it.title} (${it.dateIso} ${it.time}) en ${it.location} | Estado: ${it.status} | Llevar: ${it.budgetPerPerson} | Kit: ${it.kitItems}"
                }
                val actionResp = GeminiClient.runSocialAgentCommand(clean, summary)
                var executionBanner = ""

                when (actionResp.actionType.uppercase()) {
                    "CREATE_OUTING" -> {
                        val newOuting = Outing(
                            title = actionResp.title.ifBlank { "Salida creada con IA" },
                            location = actionResp.location.ifBlank { "Centro" },
                            meetingPoint = actionResp.meetingPoint.ifBlank { "Punto de encuentro principal" },
                            dateIso = actionResp.dateIso.ifBlank { todayIsoDate() },
                            time = actionResp.time.ifBlank { "20:00" },
                            status = actionResp.status.ifBlank { OutingStatus.CONFIRMED.name },
                            budgetPerPerson = actionResp.budgetPerPerson.ifBlank { "15 ${defaultCurrency.value}" },
                            kitItems = actionResp.kitItems,
                            additionalInfo = actionResp.additionalInfo
                        )
                        saveOrUpdateOuting(newOuting)
                        executionBanner = "\n\n✅ [Acción ejecutada: Salida '${newOuting.title}' añadida al calendario (${newOuting.dateIso}) y al mapa con estado ${newOuting.outingStatus.label}]"
                    }
                    "UPDATE_STATUS" -> {
                        val target = findOutingByQuery(actionResp.targetTitleQuery)
                        if (target != null) {
                            val newSt = OutingStatus.fromString(actionResp.status)
                            updateOutingStatusColor(target.id, newSt)
                            executionBanner = "\n\n✅ [Acción ejecutada: Estado de '${target.title}' cambiado a ${newSt.label}]"
                        } else {
                            executionBanner = "\n\n⚠️ [No encontré una salida que coincida con '${actionResp.targetTitleQuery}'. Indica el nombre exacto.]"
                        }
                    }
                    "RSVP" -> {
                        val target = findOutingByQuery(actionResp.targetTitleQuery)
                        if (target != null) {
                            val rsvp = RsvpChoice.fromString(actionResp.rsvpChoice)
                            updateOutingRsvp(target.id, rsvp)
                            executionBanner = "\n\n✅ [Acción ejecutada: Asistencia marcada como '${rsvp.label}' en '${target.title}']"
                        } else {
                            executionBanner = "\n\n⚠️ [No encontré una salida que coincida con '${actionResp.targetTitleQuery}'.]"
                        }
                    }
                    "UPDATE_KIT" -> {
                        val target = findOutingByQuery(actionResp.targetTitleQuery)
                        if (target != null && actionResp.kitItems.isNotBlank()) {
                            saveOrUpdateOuting(target.copy(kitItems = actionResp.kitItems))
                            executionBanner = "\n\n✅ [Acción ejecutada: Kit de la Quedada actualizado en '${target.title}']"
                        } else if (target == null) {
                            executionBanner = "\n\n⚠️ [No encontré la salida '${actionResp.targetTitleQuery}' para actualizar el kit.]"
                        }
                    }
                    "SWITCH_THEME" -> {
                        val targetTheme = when (actionResp.themeTarget.uppercase()) {
                            "DARK", "OSCURO" -> ThemeMode.SOCIAL_OSCURO
                            "LIGHT", "CLARO" -> ThemeMode.SOCIAL_CLARO
                            "ZEN" -> ThemeMode.MINIMALISTA
                            else -> if (themeMode.value == ThemeMode.SOCIAL_OSCURO) ThemeMode.SOCIAL_CLARO else ThemeMode.SOCIAL_OSCURO
                        }
                        updateThemeMode(targetTheme)
                        executionBanner = "\n\n✅ [Acción ejecutada: Tema cambiado a ${targetTheme.name}]"
                    }
                }

                socialAgentMessages.value = socialAgentMessages.value + ChatMessage(
                    "ai",
                    actionResp.replyText + executionBanner
                )
            } finally {
                isSocialAgentBusy.value = false
            }
        }
    }

    private fun findOutingByQuery(query: String): Outing? {
        val clean = query.trim()
        if (clean.isBlank()) {
            return if (outings.value.size == 1) outings.value.first() else null
        }
        return outings.value.firstOrNull {
            it.title.contains(clean, ignoreCase = true) || it.location.contains(clean, ignoreCase = true)
        }
    }

    // --- World 2: Study Calendar Events (Persisted in Room) ---
    fun addStudyEvent(title: String, details: String, dateIso: String, time: String = "19:00") {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) return
        viewModelScope.launch {
            repository.insertStudyEvent(
                StudyEvent(
                    title = cleanTitle,
                    details = details.trim(),
                    dateIso = dateIso.ifBlank { todayIsoDate() },
                    time = time.ifBlank { "19:00" }
                )
            )
            NotificationHelper.showOutingNotification(
                context = repository.appContext,
                enabled = notificationsEnabled.value,
                title = "Estudio agendado: $cleanTitle",
                body = "${dateIso.ifBlank { todayIsoDate() }} • ${time.ifBlank { "19:00" }}"
            )
        }
    }

    fun toggleStudyEventCompleted(event: StudyEvent) {
        viewModelScope.launch {
            repository.setStudyEventCompleted(event.id, !event.completed)
            if (!event.completed) {
                repository.addPowerXP(25)
                repository.updateStreak()
                studyPoints.value = repository.getStudyPoints()
                streakDays.value = repository.getStreakDays()
                updateAchievements()
            }
        }
    }

    fun deleteStudyEvent(eventId: Int) {
        viewModelScope.launch {
            repository.deleteStudyEvent(eventId)
        }
    }

    // --- World 2: Bible & Spiritual Methods ---
    fun saveRecentChapter(bibleId: String, chapterId: String, reference: String) {
        viewModelScope.launch {
            repository.insertRecentChapter(
                RecentChapter(
                    chapterId = chapterId,
                    bibleId = bibleId,
                    reference = reference
                )
            )
            repository.updateStreak()
            streakDays.value = repository.getStreakDays()
        }
    }

    suspend fun getCachedBibleChapter(bibleId: String, chapterId: String): ResolvedChapter? =
        repository.getCachedBibleChapter(bibleId, chapterId)

    suspend fun cacheBibleChapter(chapter: ResolvedChapter) =
        repository.cacheBibleChapter(chapter)

    fun saveFavoriteVerse(sectionId: String, reference: String, text: String, bibleId: String? = null) {
        viewModelScope.launch {
            repository.insertFavoriteVerse(
                FavoriteVerse(
                    sectionId = sectionId,
                    bibleId = bibleId,
                    verseReference = reference,
                    verseText = text
                )
            )
            playFeedbackSound(false)
        }
    }

    fun deleteFavoriteVerse(id: Int) {
        viewModelScope.launch {
            repository.deleteFavoriteVerse(id)
        }
    }

    fun clearRawChapterExplanation() {
        rawChapterExplanation.value = null
        isGeneratingRawExplanation.value = false
    }

    fun explainRawChapter(chapterTitle: String, chapterContent: String) {
        if (isGeneratingRawExplanation.value) return
        isGeneratingRawExplanation.value = true
        rawChapterExplanation.value = null
        viewModelScope.launch {
            try {
                val prompt = "Proporciona un breve resumen, contexto histórico y aplicación espiritual del siguiente capítulo bíblico. Sé conciso y teológicamente preciso.\nCapítulo: $chapterTitle\nContenido:\n${chapterContent.take(8000)}"
                val response = withTimeout(60_000L) {
                    generativeModel.generateContent(prompt)
                }
                val responseText = response.text
                rawChapterExplanation.value = if (!responseText.isNullOrBlank()) {
                    responseText
                } else {
                    "El modelo devolvió una respuesta vacía."
                }
            } catch (e: TimeoutCancellationException) {
                Log.e("MainViewModel", "Raw chapter explanation timed out", e)
                rawChapterExplanation.value = "La generación tardó más de 60 segundos. Por favor, inténtalo de nuevo."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("MainViewModel", "Raw chapter explanation failed", e)
                rawChapterExplanation.value = "Error al conectar con la IA: ${e.localizedMessage ?: "Error desconocido"}"
            } finally {
                isGeneratingRawExplanation.value = false
            }
        }
    }

    fun explainChapter(section: BibleSection) {
        if (section.aiExplanation != null) {
            chapterExplanation.value = section.aiExplanation
            return
        }
        if (isGeneratingExplanation.value) return
        isGeneratingExplanation.value = true
        chapterExplanation.value = null
        viewModelScope.launch {
            try {
                val prompt = "Proporciona un breve resumen y el contexto histórico del siguiente capítulo bíblico. Sé conciso y teológicamente preciso, enfatizando su significado principal. Capítulo: ${section.title}\nContenido:\n${section.content}"
                val response = withTimeout(60_000L) {
                    generativeModel.generateContent(prompt)
                }
                val responseText = response.text
                if (!responseText.isNullOrBlank()) {
                    chapterExplanation.value = responseText
                    repository.updateAiExplanation(section.id, responseText)
                    selectedSection.value = selectedSection.value?.copy(aiExplanation = responseText)
                } else {
                    chapterExplanation.value = "No se pudo obtener un resumen en este momento."
                }
            } catch (e: TimeoutCancellationException) {
                chapterExplanation.value = "La generación tardó más de 60 segundos."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                chapterExplanation.value = "Error al conectar con la IA: ${e.localizedMessage ?: "Error desconocido"}"
            } finally {
                isGeneratingExplanation.value = false
            }
        }
    }

    fun selectSection(section: BibleSection?) {
        selectedSection.value = section
        if (section != null) {
            chapterExplanation.value = section.aiExplanation
            val params = android.os.Bundle().apply {
                putString("section_id", section.id)
                putString("section_title", section.title)
            }
            repository.logEvent("select_content", params)
        } else {
            chapterExplanation.value = null
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val verseNotes: StateFlow<List<VerseNote>> = selectedSection
        .filterNotNull()
        .flatMapLatest { section ->
            repository.getVerseNotesForSection(section.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun saveVerseNote(sectionId: String, verseRef: String, note: String, bibleId: String? = null) {
        if (note.isBlank()) return
        viewModelScope.launch {
            repository.insertVerseNote(
                VerseNote(
                    sectionId = sectionId,
                    bibleId = bibleId,
                    verseReference = verseRef,
                    noteText = note.trim()
                )
            )
            studyPoints.value = repository.getStudyPoints()
            updateAchievements()
        }
    }

    fun getNotesForChapter(chapterId: String, bibleId: String) = repository.getVerseNotesForChapter(chapterId, bibleId)

    fun deleteVerseNote(id: Int) {
        viewModelScope.launch {
            repository.deleteVerseNote(id)
        }
    }

    fun setBibleVersion(version: String) {
        bibleVersion.value = version
        viewModelScope.launch { repository.preferences.setBibleVersion(version) }
    }

    fun toggleAnalytics(enabled: Boolean) {
        repository.setAnalyticsEnabled(enabled)
        analyticsEnabled.value = enabled
    }

    fun toggleBookmark(id: String, currentVal: Boolean) {
        viewModelScope.launch {
            repository.setBookmarked(id, !currentVal)
        }
    }

    fun toggleRead(id: String, currentVal: Boolean) {
        viewModelScope.launch {
            repository.markRead(id, !currentVal)
            studyPoints.value = repository.getStudyPoints()
            streakDays.value = repository.getStreakDays()
            updateAchievements()
        }
    }

    fun saveAnnotation(id: String, text: String) {
        viewModelScope.launch {
            repository.updateNotes(id, text)
            studyPoints.value = repository.getStudyPoints()
            updateAchievements()
        }
    }

    fun sendChatMessage(prompt: String) {
        if (prompt.isBlank() || isGeneratingResponse.value) return
        val currentList = chatMessages.value.toMutableList()
        currentList.add(ChatMessage("user", prompt.trim()))
        chatMessages.value = currentList
        isGeneratingResponse.value = true

        viewModelScope.launch {
            try {
                val answer = GeminiClient.chatWithSaul(prompt.trim())
                var displayAnswer = answer

                if (displayAnswer.contains("[CMD:FONT:")) {
                    val regex = "\\[CMD:FONT:(\\d+)]".toRegex()
                    regex.find(displayAnswer)?.let { match ->
                        match.groupValues[1].toFloatOrNull()?.let { updateTextSize(it) }
                        displayAnswer = displayAnswer.replace(match.value, "")
                    }
                }
                if (displayAnswer.contains("[CMD:THEME:ZEN]")) {
                    updateThemeMode(ThemeMode.MINIMALISTA)
                    displayAnswer = displayAnswer.replace("[CMD:THEME:ZEN]", "")
                }
                if (displayAnswer.contains("[CMD:THEME:DEFAULT]")) {
                    updateThemeMode(ThemeMode.PERGAMINO)
                    displayAnswer = displayAnswer.replace("[CMD:THEME:DEFAULT]", "")
                }
                if (displayAnswer.contains("[CMD:EVENT:")) {
                    val regex = "\\[CMD:EVENT:(.*?)]".toRegex()
                    regex.find(displayAnswer)?.let { match ->
                        val parts = match.groupValues[1].split("|")
                        val evTitle = parts.getOrNull(0)?.trim().orEmpty().ifBlank { "Estudio Bíblico" }
                        val evDetails = parts.getOrNull(1)?.trim().orEmpty()
                        val evDate = parts.getOrNull(2)?.trim().orEmpty().ifBlank { todayIsoDate() }
                        addStudyEvent(evTitle, evDetails, evDate)
                        displayAnswer = displayAnswer.replace(
                            match.value,
                            "\n✅ [Evento guardado en tu Calendario Bíblico: $evTitle ($evDate)]\n"
                        )
                    }
                }
                if (displayAnswer.contains("[CMD:VERSE:")) {
                    val regex = "\\[CMD:VERSE:(.*?)]".toRegex()
                    regex.find(displayAnswer)?.let { match ->
                        val ref = match.groupValues[1].trim()
                        setQuery(ref)
                        displayAnswer = displayAnswer.replace(match.value, "\n🔎 [Búsqueda preparada: $ref]\n")
                    }
                }

                chatMessages.value = chatMessages.value + ChatMessage("ai", displayAnswer.trim())
                repository.addPowerXP(25)
                repository.updateStreak()
                studyPoints.value = repository.getStudyPoints()
                streakDays.value = repository.getStreakDays()
                updateAchievements()
            } finally {
                isGeneratingResponse.value = false
            }
        }
    }

    fun selectCategory(cat: String) {
        activeCategory.value = cat
    }

    fun setQuery(query: String) {
        searchTerm.value = query
    }

    fun submitTriviaAnswer(selectedIndex: Int) {
        triviaAnsweredStatus.value = selectedIndex
        if (selectedIndex == currentTrivia.value.correctIndex) {
            repository.addPowerXP(100)
            repository.updateStreak()
            studyPoints.value = repository.getStudyPoints()
            streakDays.value = repository.getStreakDays()
            playFeedbackSound(true)
            updateAchievements()
        }
    }

    fun nextTrivia() {
        val nextIndex = (0 until triviaPool.size).filter { it != currentTrivia.value.id - 1 }.randomOrNull() ?: 0
        currentTrivia.value = triviaPool[nextIndex]
        triviaAnsweredStatus.value = null
    }

    private fun updateAchievements() {
        val points = repository.getStudyPoints()
        val streak = repository.getStreakDays()
        val list = mutableListOf<String>()
        if (points >= 50) list.add("Primeros Pasos en la Palabra (50 XP)")
        if (points >= 150) list.add("Estudioso del Tabernáculo (150 XP)")
        if (points >= 350) list.add("Compañero de Estudio (350 XP)")
        if (points >= 600) list.add("Teólogo Dedicado (600 XP)")
        if (streak >= 3) list.add("Racha Constante ($streak días)")
        unlockedAchievements.value = list
    }

    fun updateThemeMode(mode: ThemeMode) {
        themeMode.value = mode
        viewModelScope.launch { repository.preferences.setThemeMode(mode) }
    }

    fun updateTextSize(size: Float) {
        val clamped = size.coerceIn(12f, 34f)
        textSizeSp.value = clamped
        viewModelScope.launch { repository.preferences.setTextSizeSp(clamped) }
    }

    fun updateTextPadding(padding: Float) {
        val clamped = padding.coerceIn(8f, 32f)
        textPaddingDp.value = clamped
        viewModelScope.launch { repository.preferences.setTextPaddingDp(clamped) }
    }

    private fun clearOwnSocialDataExportState() {
        ownSocialDataExportJob?.cancel()
        ownSocialDataExportJob = null
        ownSocialDataExportState.value = OwnSocialDataExportUiState()
    }

    fun exportOwnSocialDataToUri(
        uri: Uri,
        expectedUserId: String,
        contentResolver: ContentResolver
    ) {
        val cleanUserId = expectedUserId.trim()
        val sessionIsCurrent = {
            cleanUserId.isNotBlank() &&
                currentUserId.value == cleanUserId &&
                FirebaseAuth.getInstance().currentUser?.uid == cleanUserId
        }
        if (!sessionIsCurrent()) {
            ownSocialDataExportState.value = OwnSocialDataExportUiState(
                message = "La sesión cambió; inicia de nuevo la exportación."
            )
            return
        }
        val repo = socialRepository
        if (repo == null) {
            ownSocialDataExportState.value = OwnSocialDataExportUiState(
                message = "La exportación social no está disponible en esta configuración."
            )
            return
        }
        if (ownSocialDataExportState.value.isExporting) return

        ownSocialDataExportJob?.cancel()
        ownSocialDataExportState.value = OwnSocialDataExportUiState(isExporting = true)
        ownSocialDataExportJob = viewModelScope.launch(Dispatchers.IO) {
            var destinationMayExist = false
            try {
                val export = repo.createOwnSocialDataExport(cleanUserId).getOrThrow()
                check(sessionIsCurrent()) { "La sesión cambió; vuelve a intentarlo" }
                val bytes = export.toPrettyJson().toByteArray(Charsets.UTF_8)
                check(bytes.size <= 512 * 1024) {
                    "El archivo de exportación supera el tamaño permitido"
                }
                check(sessionIsCurrent()) { "La sesión cambió; vuelve a intentarlo" }

                destinationMayExist = true
                val output = contentResolver.openOutputStream(uri, "wt")
                    ?: error("No se pudo abrir el archivo elegido")
                output.use { stream ->
                    stream.write(bytes)
                    stream.flush()
                }
                check(sessionIsCurrent()) { "La sesión cambió durante la exportación" }
                destinationMayExist = false
                if (sessionIsCurrent()) {
                    ownSocialDataExportState.value = OwnSocialDataExportUiState(
                        message = "Archivo JSON guardado en la ubicación elegida.",
                        succeeded = true
                    )
                }
            } catch (cancelled: CancellationException) {
                if (destinationMayExist) {
                    runCatching { contentResolver.delete(uri, null, null) }
                }
                throw cancelled
            } catch (error: Exception) {
                val cleanupCount = if (destinationMayExist) {
                    runCatching { contentResolver.delete(uri, null, null) }.getOrDefault(0)
                } else 0
                if (currentUserId.value == cleanUserId) {
                    val currentSession = sessionIsCurrent()
                    val message = when {
                        !currentSession && cleanupCount <= 0 ->
                            "La sesión cambió. Comprueba si quedó un archivo parcial y elimínalo."
                        !currentSession -> "La sesión cambió; se canceló la exportación."
                        else -> "No se pudo preparar o guardar el archivo. Comprueba la conexión y vuelve a intentarlo."
                    }
                    ownSocialDataExportState.value = OwnSocialDataExportUiState(message = message)
                }
            }
        }
    }

    fun handleSyncWithFirebase() {
        val uid = currentUserId.value
        val repo = socialRepository
        if (uid == null || repo == null) {
            authStatusMessage.value = "Inicia sesión con Google para sincronizar en la nube"
            return
        }
        // Never blindly push local/guest demo data to Firestore on sync;
        // refresh real cloud observers instead so remote data is loaded honestly.
        refreshCloudData()
    }

    fun handleLogout() {
        clearOwnSocialDataExportState()
        repository.logout()
        GeminiClient.resetSessions()
        currentUserId.value = null
        isUserLoggedIn.value = false
        userEmail.value = ""
        currentAuthDisplayName = null
        currentAuthPhotoUrl = null
        enterGuestDemoMode()
        authStatusMessage.value = "Sesión cerrada correctamente (modo invitado)"
    }

    fun scheduleCalendarEvent(context: Context, section: BibleSection) {
        try {
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, "Estudio: ${section.title}")
                putExtra(CalendarContract.Events.DESCRIPTION, "Pasaje: ${section.passageReference}\n\n${section.description}")
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, Calendar.getInstance().timeInMillis)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, Calendar.getInstance().timeInMillis + 3600000)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, "No se pudo abrir la aplicación de calendario", Toast.LENGTH_SHORT).show()
        }
    }

    fun shareVerse(context: Context, text: String, title: String) {
        val shareIntent = Intent().apply {
            action = Intent.ACTION_SEND
            putExtra(Intent.EXTRA_TEXT, "«$text» — ($title)")
            type = "text/plain"
        }
        context.startActivity(Intent.createChooser(shareIntent, "Compartir pasaje bíblico"))
    }

    fun shareVerseNote(context: Context, verseRef: String, noteText: String, chapterTitle: String) {
        val shareIntent = Intent().apply {
            action = Intent.ACTION_SEND
            putExtra(Intent.EXTRA_TEXT, "Versículo: $verseRef ($chapterTitle)\n\nMi Reflexión:\n\"$noteText\"")
            type = "text/plain"
        }
        context.startActivity(Intent.createChooser(shareIntent, "Compartir reflexión"))
    }
}

class ViewModelFactory(private val repository: Repository) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return MainViewModel(repository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
