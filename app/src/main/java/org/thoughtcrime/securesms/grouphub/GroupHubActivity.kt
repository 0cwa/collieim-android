package org.thoughtcrime.securesms.grouphub

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.schedulers.Schedulers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.IconButtons
import org.signal.core.ui.compose.SignalIcons
import org.signal.core.ui.compose.theme.SignalTheme
import org.thoughtcrime.securesms.PassphraseRequiredActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.AvatarImageView
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.RxDatabaseObserver
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.recipients.rememberRecipientField
import java.util.concurrent.TimeUnit

class GroupHubActivity : PassphraseRequiredActivity() {
  companion object {
    private const val EXTRA_GENERAL = "group-hubs.general"

    internal fun forGeneral(context: Context, groupId: GroupId): Intent {
      return Intent(context, GroupHubActivity::class.java).putExtra(EXTRA_GENERAL, groupId.toString())
    }
  }

  private val requestedGeneral by lazy { intent.getStringExtra(EXTRA_GENERAL) }
  private var accountId: String? = null
  private val store by lazy { GroupHubStore(checkNotNull(accountId)) }
  private var snapshot by mutableStateOf<HubSnapshot?>(null)
  private var refreshFailed by mutableStateOf(false)
  private val snapshotMutex = Mutex()
  private val refreshTriggers = MutableSharedFlow<Unit>(
    extraBufferCapacity = 1,
    onBufferOverflow = BufferOverflow.DROP_OLDEST
  )

  override fun onCreate(savedInstanceState: Bundle?, ready: Boolean) {
    super.onCreate(savedInstanceState, ready)
    if (!CollieFlags.groupHubs) {
      finish()
      return
    }
    accountId = SignalStore.account.aci?.toString()
    if (accountId == null) {
      finish()
      return
    }
    lifecycleScope.launch {
      refreshTriggers.collect { performRefresh() }
    }
    setContent { SignalTheme { Content() } }
  }

  override fun onResume() {
    super.onResume()
    if (accountId != null && isCurrentAccount()) refresh() else finish()
  }

  private fun isCurrentAccount(): Boolean = accountId == SignalStore.account.aci?.toString()

  private fun refresh() {
    refreshTriggers.tryEmit(Unit)
  }

  private suspend fun performRefresh() {
    try {
      snapshotMutex.withLock {
        snapshot = withContext(Dispatchers.IO) {
          val chats = loadGroupHubChats()
          HubSnapshot(store.read(), chats)
        }
        refreshFailed = false
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (isCurrentAccount()) {
        refreshFailed = true
      } else {
        finish()
      }
    }
  }

  private data class HubSnapshot(val hubs: List<GroupHub>, val chats: List<GroupHubChat>)

  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  private fun Content() {
    // Keep unsaved selections in memory so Android cannot restore them into another account.
    var hubGeneral by remember { mutableStateOf<String?>(null) }
    var openingRequestedGeneral by remember { mutableStateOf(requestedGeneral != null) }
    var editing by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val data = snapshot
    val hub = data?.hubs?.find { it.general == hubGeneral }
    val chats = data?.chats.orEmpty()
    val chatById = chats.associateBy { it.id }
    val general = chatById[hub?.general]
    val groups = hub?.subgroups.orEmpty().mapNotNull(chatById::get)
    val existingGenerals = data?.hubs.orEmpty().mapTo(mutableSetOf()) { it.general }
    val generalChoices = chats.filter { it.canBeGeneral && it.id !in existingGenerals }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
      var disposable: Disposable? = null
      fun subscribeObserver() {
        if (disposable != null) return
        disposable = RxDatabaseObserver.conversationList
          .skip(1)
          .throttleLatest(200, TimeUnit.MILLISECONDS, Schedulers.io())
          .observeOn(AndroidSchedulers.mainThread())
          .subscribe(
            { if (isCurrentAccount()) refresh() },
            { /* ignore observer error */ }
          )
      }
      val observer = LifecycleEventObserver { _, event ->
        when (event) {
          Lifecycle.Event.ON_START -> subscribeObserver()
          Lifecycle.Event.ON_STOP -> {
            disposable?.dispose()
            disposable = null
          }
          else -> Unit
        }
      }
      if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
        subscribeObserver()
      }
      lifecycleOwner.lifecycle.addObserver(observer)
      onDispose {
        lifecycleOwner.lifecycle.removeObserver(observer)
        disposable?.dispose()
      }
    }

    LaunchedEffect(data, openingRequestedGeneral) {
      val target = requestedGeneral
      if (data != null && target != null && openingRequestedGeneral) {
        hubGeneral = data.hubs.find { it.general == target }?.general
        editing = hubGeneral == null && chatById[target]?.canBeGeneral == true
        openingRequestedGeneral = false
      }
    }

    fun back() {
      when {
        sharing -> sharing = false
        editing && (hub != null || requestedGeneral == null) -> editing = false
        requestedGeneral != null -> finish()
        hubGeneral != null -> hubGeneral = null
        else -> finish()
      }
    }

    fun modifyStore(block: () -> Unit, onSuccess: () -> Unit) {
      busy = true
      scope.launch {
        try {
          snapshotMutex.withLock {
            val hubs = withContext(Dispatchers.IO) {
              block()
              store.read()
            }
            snapshot = snapshot?.copy(hubs = hubs)
            onSuccess()
          }
          refresh()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          error = R.string.GroupHub__error
        } finally {
          busy = false
        }
      }
    }

    error?.let { message ->
      AlertDialog(
        onDismissRequest = { error = null },
        text = { Text(stringResource(message)) },
        confirmButton = { TextButton(onClick = { error = null }) { Text(stringResource(android.R.string.ok)) } }
      )
    }

    if (removing && hub != null) {
      AlertDialog(
        onDismissRequest = { removing = false },
        title = { Text(stringResource(R.string.GroupHub__remove)) },
        text = { Text(stringResource(R.string.GroupHub__remove_body)) },
        confirmButton = {
          TextButton(onClick = {
            removing = false
            modifyStore({ store.delete(hub.general) }) {
              hubGeneral = null
              if (requestedGeneral != null) finish()
            }
          }) { Text(stringResource(R.string.GroupHub__remove)) }
        },
        dismissButton = { TextButton(onClick = { removing = false }) { Text(stringResource(android.R.string.cancel)) } }
      )
    }

    if (data != null && !openingRequestedGeneral && !sharing && editing) {
      EditHub(
        hub = hub,
        preselectedGeneral = requestedGeneral,
        chats = chats,
        generalChoices = generalChoices,
        busy = busy,
        refreshFailed = refreshFailed,
        onRetry = ::refresh,
        onBack = ::back
      ) { saved ->
        modifyStore({ store.save(saved, isEditing = hub != null) }) {
          editing = false
          hubGeneral = saved.general
        }
      }
      return
    }

    val showCreateAction = !sharing &&
      hub == null &&
      requestedGeneral == null &&
      data != null &&
      !openingRequestedGeneral &&
      data.hubs.isNotEmpty() &&
      generalChoices.isNotEmpty()

    BackHandler(enabled = sharing || hubGeneral != null) { if (!busy) back() }
    Scaffold(
      topBar = {
        TopAppBar(
          title = {
            Text(
              text = when {
                sharing -> stringResource(R.string.GroupHub__share)
                hub != null -> hub.name
                else -> stringResource(R.string.GroupHub__title)
              },
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          },
          navigationIcon = {
            IconButtons.IconButton(onClick = ::back, enabled = !busy) {
              Icon(
                imageVector = SignalIcons.ArrowStart.imageVector,
                contentDescription = stringResource(R.string.GroupHub__back)
              )
            }
          },
          actions = {
            if (showCreateAction) {
              IconButtons.IconButton(onClick = { editing = true }, enabled = !busy) {
                Icon(
                  imageVector = SignalIcons.Plus.imageVector,
                  contentDescription = stringResource(R.string.GroupHub__new)
                )
              }
            }
          }
        )
      }
    ) { padding ->
      Column(Modifier.fillMaxSize().padding(padding)) {
        if (refreshFailed) {
          RefreshFailedBanner(onRetry = ::refresh)
        }

        when {
          data == null && refreshFailed -> Unit
          data == null || openingRequestedGeneral -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
          }
          sharing && hub != null -> Directory(hub, general, groups, busy) { entries, linked, shown ->
            busy = true
            val heading = getString(R.string.GroupHub__directory_heading)
            scope.launch {
              try {
                val result = withContext(Dispatchers.IO) {
                  val current = loadGroupHubChats().associateBy { it.id }
                  val destination = current[hub.general]
                  val directory = directoryText(heading, entries, linked, current)
                  val savedHub = store.read().find { it.general == hub.general }
                  when {
                    !savedHub.containsDirectorySelection(entries) -> R.string.GroupHub__directory_changed
                    destination == null || !destination.canPost -> R.string.GroupHub__general_unavailable
                    destination.copy(unreadCount = 0, isForcedUnread = false) != general?.copy(unreadCount = 0, isForcedUnread = false) ||
                      directory != shown -> R.string.GroupHub__directory_changed
                    SignalDatabase.drafts.getDrafts(destination.threadId).isNotEmpty() -> R.string.GroupHub__draft_exists
                    else -> 0
                  }
                }
                if (result == 0 && general != null) {
                  openChat(general, shown)
                } else {
                  error = result
                  sharing = false
                  refresh()
                }
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                error = R.string.GroupHub__error
              } finally {
                busy = false
              }
            }
          }
          hub != null -> HubDetail(
            hub = hub,
            general = general,
            chatById = chatById,
            canShare = general?.canPost == true && groups.any { it.name != null },
            busy = busy,
            onOpenChat = ::openChat,
            onShare = { sharing = true },
            onEdit = { editing = true },
            onRemove = { removing = true }
          )
          requestedGeneral != null -> Text(stringResource(R.string.GroupHub__general_unavailable), Modifier.padding(16.dp))
          data.hubs.isEmpty() -> EmptyHubState(
            canCreate = generalChoices.isNotEmpty(),
            busy = busy,
            onCreate = { editing = true }
          )
          else -> HubList(
            hubs = data.hubs,
            chatById = chatById,
            onSelectHub = { hubGeneral = it.general }
          )
        }
      }
    }
  }

  private fun openChat(chat: GroupHubChat, draft: String? = null) {
    if (!isCurrentAccount()) {
      finish()
      return
    }
    val builder = ConversationIntents.createBuilderSync(this, chat.recipientId, chat.threadId)
    if (draft != null) builder.withDraftText(draft).withShareDataTimestamp(System.currentTimeMillis())
    startActivity(builder.build())
  }

  @Composable
  private fun RefreshFailedBanner(onRetry: () -> Unit) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Text(
        text = stringResource(R.string.GroupHub__refresh_failed),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.weight(1f)
      )
      TextButton(onClick = onRetry) {
        Text(stringResource(R.string.GroupHub__retry))
      }
    }
  }

  @Composable
  private fun EmptyHubState(
    canCreate: Boolean,
    busy: Boolean,
    onCreate: () -> Unit
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(horizontal = 32.dp)
        .testTag("group-hub-empty"),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      Box(
        modifier = Modifier
          .size(64.dp)
          .clip(CircleShape)
          .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center
      ) {
        Icon(
          imageVector = SignalIcons.Group.imageVector,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier.size(32.dp)
        )
      }
      Spacer(Modifier.height(20.dp))
      Text(
        text = stringResource(R.string.GroupHub__empty_title),
        style = MaterialTheme.typography.titleLarge,
        textAlign = TextAlign.Center
      )
      Spacer(Modifier.height(8.dp))
      Text(
        text = stringResource(if (canCreate) R.string.GroupHub__empty_body else R.string.GroupHub__empty_body_no_groups),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
      )
      Spacer(Modifier.height(6.dp))
      Text(
        text = stringResource(R.string.GroupHub__only_on_this_device),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
      )
      if (canCreate) {
        Spacer(Modifier.height(24.dp))
        Button(onClick = onCreate, enabled = !busy) {
          Icon(
            imageVector = SignalIcons.Plus.imageVector,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
          )
          Spacer(Modifier.width(8.dp))
          Text(stringResource(R.string.GroupHub__new))
        }
      }
    }
  }

  @Composable
  private fun HubList(
    hubs: List<GroupHub>,
    chatById: Map<String, GroupHubChat>,
    onSelectHub: (GroupHub) -> Unit
  ) {
    LazyColumn(Modifier.fillMaxSize().testTag("group-hub-list")) {
      item(key = "device-only-caption") {
        Text(
          text = stringResource(R.string.GroupHub__only_on_this_device),
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
      items(hubs, key = { it.general }) { saved ->
        val generalChat = chatById[saved.general]
        val roomCount = resolvedRoomCount(saved, chatById)
        val unreadSummary = summarizeHubUnread(saved, chatById)
        val subtitle = if (generalChat != null) {
          pluralStringResource(R.plurals.GroupHub__room_count, roomCount, roomCount)
        } else {
          stringResource(R.string.GroupHub__group_unavailable)
        }
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelectHub(saved) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
          GroupAvatar(recipientId = generalChat?.recipientId, size = 40.dp)
          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
          ) {
            Text(
              text = saved.name,
              style = MaterialTheme.typography.bodyLarge,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = subtitle,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }
          UnreadPill(summary = unreadSummary)
          Icon(
            imageVector = SignalIcons.ChevronRight.imageVector,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
      }
    }
  }

  @Composable
  private fun HubDetail(
    hub: GroupHub,
    general: GroupHubChat?,
    chatById: Map<String, GroupHubChat>,
    canShare: Boolean,
    busy: Boolean,
    onOpenChat: (GroupHubChat) -> Unit,
    onShare: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit
  ) {
    val roomCount = resolvedRoomCount(hub, chatById)
    LazyColumn(Modifier.fillMaxSize().testTag("group-hub-list")) {
      item(key = "hub-header") {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 16.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
          GroupAvatar(recipientId = general?.recipientId, size = 48.dp)
          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
          ) {
            Text(
              text = hub.name,
              style = MaterialTheme.typography.titleLarge,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = pluralStringResource(R.plurals.GroupHub__room_count, roomCount, roomCount),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
              text = stringResource(R.string.GroupHub__only_on_this_device),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
        HorizontalDivider()
      }

      heading(R.string.GroupHub__general)
      item(key = "hub-general") {
        if (general != null) {
          ChatRow(general) { onOpenChat(general) }
        } else {
          Text(
            text = stringResource(R.string.GroupHub__general_unavailable),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
      }

      heading(R.string.GroupHub__rooms)
      items(hub.subgroups, key = { it }) { id ->
        val group = chatById[id]
        if (group != null) {
          ChatRow(group) { onOpenChat(group) }
        } else {
          UnavailableChatRow()
        }
      }
      if (hub.subgroups.isEmpty()) {
        item(key = "hub-no-rooms") {
          Text(
            text = stringResource(R.string.GroupHub__no_rooms),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
      }

      item(key = "hub-actions") {
        HorizontalDivider(Modifier.padding(top = 8.dp))
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Button(onClick = onShare, enabled = !busy && canShare) {
            Text(stringResource(R.string.GroupHub__share))
          }
          OutlinedButton(onClick = onEdit, enabled = !busy) {
            Text(stringResource(R.string.GroupHub__edit_rooms))
          }
          TextButton(onClick = onRemove, enabled = !busy) {
            Text(
              text = stringResource(R.string.GroupHub__remove),
              color = MaterialTheme.colorScheme.error
            )
          }
        }
      }
    }
  }

  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  private fun EditHub(
    hub: GroupHub?,
    preselectedGeneral: String?,
    chats: List<GroupHubChat>,
    generalChoices: List<GroupHubChat>,
    busy: Boolean,
    refreshFailed: Boolean,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    save: (GroupHub) -> Unit
  ) {
    // Keep unsaved selections in memory so Android cannot restore them into another account.
    val fixedGeneral = hub?.general ?: preselectedGeneral
    var step by remember { mutableIntStateOf(if (fixedGeneral != null) 2 else 1) }
    var general by remember { mutableStateOf(fixedGeneral) }
    var selected by remember { mutableStateOf(hub?.subgroups.orEmpty()) }
    var query by remember { mutableStateOf("") }

    val unnamedFallback = stringResource(R.string.GroupHub__unnamed)
    val generalId = general
    val generalChat = chats.find { it.id == generalId }
    val generalDisplayName = generalChat?.displayName() ?: hub?.name ?: unnamedFallback
    val candidateChats = chats.filter { it.id != generalId }
    val hasCandidates = generalId != null && candidateChats.isNotEmpty()
    val hasValidGeneral = hub != null ||
      (preselectedGeneral != null && chats.any { it.canBeGeneral && it.id == generalId }) ||
      generalChoices.any { it.id == generalId }
    val isStep1 = step == 1 && fixedGeneral == null

    val handleBack = {
      if (!busy) {
        if (!isStep1 && fixedGeneral == null) {
          step = 1
          query = ""
        } else {
          onBack()
        }
      }
    }

    BackHandler(enabled = true) { handleBack() }

    Scaffold(
      topBar = {
        TopAppBar(
          title = {
            Text(
              text = when {
                isStep1 -> stringResource(R.string.GroupHub__new)
                hub != null -> stringResource(R.string.GroupHub__edit_rooms_for, generalDisplayName)
                else -> generalDisplayName
              },
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          },
          navigationIcon = {
            IconButtons.IconButton(onClick = handleBack, enabled = !busy) {
              Icon(
                imageVector = SignalIcons.ArrowStart.imageVector,
                contentDescription = stringResource(R.string.GroupHub__back)
              )
            }
          }
        )
      },
      bottomBar = {
        Surface(
          color = MaterialTheme.colorScheme.surface,
          tonalElevation = 2.dp
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .navigationBarsPadding()
              .imePadding()
          ) {
            HorizontalDivider()
            if (isStep1) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
              ) {
                Button(
                  onClick = {
                    step = 2
                    query = ""
                  },
                  enabled = !busy && hasValidGeneral && hasCandidates
                ) {
                  Text(stringResource(R.string.GroupHub__next))
                }
              }
            } else {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Text(
                  text = pluralStringResource(R.plurals.GroupHub__rooms_selected, selected.size, selected.size),
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                )
                if (fixedGeneral == null) {
                  OutlinedButton(
                    onClick = {
                      step = 1
                      query = ""
                    },
                    enabled = !busy
                  ) {
                    Text(stringResource(R.string.GroupHub__back))
                  }
                }
                Button(
                  onClick = {
                    val hubName = hub?.name ?: (generalChat?.name?.takeIf(String::isNotBlank) ?: unnamedFallback)
                    save(GroupHub(name = hubName.trim(), general = requireNotNull(generalId), subgroups = selected))
                  },
                  enabled = !busy && hasValidGeneral && (hub != null || hasCandidates)
                ) {
                  Text(stringResource(R.string.GroupHub__save))
                }
              }
            }
          }
        }
      }
    ) { padding ->
      Column(
        modifier = Modifier
          .fillMaxSize()
          .padding(padding)
      ) {
        if (refreshFailed) {
          RefreshFailedBanner(onRetry = onRetry)
        }

        if (isStep1) {
          val hasAnyPair = generalChoices.isNotEmpty() && chats.size > 1
          val filteredGenerals = filterGroupHubChats(generalChoices, query, unnamedFallback)
          val showNoOtherGroups = (generalId != null && !hasCandidates) || (generalChoices.isNotEmpty() && chats.size <= 1)

          Text(
            text = stringResource(R.string.GroupHub__choose_general_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
          )

          if (hasAnyPair) {
            GroupHubSearchField(
              query = query,
              onQueryChange = { query = it },
              enabled = !busy,
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
            )
          }

          if (showNoOtherGroups) {
            Text(
              text = stringResource(R.string.GroupHub__no_other_groups),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
          }

          LazyColumn(
            modifier = Modifier
              .weight(1f)
              .fillMaxWidth()
              .testTag("group-hub-list")
          ) {
            when {
              generalChoices.isEmpty() -> item(key = "no-general") {
                Text(
                  text = stringResource(R.string.GroupHub__no_available_general),
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.padding(16.dp)
                )
              }

              filteredGenerals.isEmpty() -> item(key = "no-general-matches") {
                Text(
                  text = stringResource(R.string.GroupHub__no_search_matches),
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.padding(16.dp)
                )
              }

              else -> items(filteredGenerals, key = { "general-${it.id}" }) { chat ->
                val checked = general == chat.id
                val pick = {
                  if (general != chat.id) {
                    general = chat.id
                    selected = emptyList()
                  }
                }
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .selectable(selected = checked, enabled = !busy, role = Role.RadioButton, onClick = pick)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                  GroupAvatar(recipientId = chat.recipientId, size = 40.dp)
                  Text(
                    text = chat.displayName(),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                  )
                  RadioButton(selected = checked, onClick = null, enabled = !busy)
                }
              }
            }
          }
        } else {
          val filteredCandidates = filterGroupHubChats(candidateChats, query, unnamedFallback)
          val unknown = selected.filter { id -> chats.none { it.id == id } }

          Text(
            text = stringResource(R.string.GroupHub__choose_rooms_hint, generalDisplayName),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
          )

          if (candidateChats.isNotEmpty()) {
            GroupHubSearchField(
              query = query,
              onQueryChange = { query = it },
              enabled = !busy,
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
            )
          }

          LazyColumn(
            modifier = Modifier
              .weight(1f)
              .fillMaxWidth()
              .testTag("group-hub-list")
          ) {
            if (candidateChats.isEmpty() && unknown.isEmpty()) {
              item(key = "no-room-candidates") {
                Text(
                  text = stringResource(R.string.GroupHub__no_other_groups),
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.padding(16.dp)
                )
              }
            } else if (filteredCandidates.isEmpty() && (query.isNotBlank() || unknown.isEmpty())) {
              item(key = "no-room-matches") {
                Text(
                  text = stringResource(R.string.GroupHub__no_search_matches),
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.padding(16.dp)
                )
              }
            }

            items(filteredCandidates, key = { "subgroup-${it.id}" }) { chat ->
              val checked = chat.id in selected
              RoomToggleRow(
                label = chat.displayName(),
                recipientId = chat.recipientId,
                checked = checked,
                enabled = !busy
              ) { isChecked ->
                selected = if (isChecked) {
                  if (chat.id in selected) selected else selected + chat.id
                } else {
                  selected - chat.id
                }
              }
            }

            if (query.isBlank() && unknown.isNotEmpty()) {
              items(unknown, key = { "missing-$it" }) { id ->
                RoomToggleRow(
                  label = stringResource(R.string.GroupHub__group_unavailable),
                  recipientId = null,
                  checked = true,
                  enabled = !busy
                ) {
                  selected = selected - id
                }
              }
            }
          }
        }
      }
    }
  }

  @Composable
  private fun GroupHubSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier
  ) {
    OutlinedTextField(
      value = query,
      onValueChange = onQueryChange,
      placeholder = { Text(stringResource(R.string.GroupHub__search_groups)) },
      leadingIcon = {
        Icon(
          imageVector = SignalIcons.Search.imageVector,
          contentDescription = null
        )
      },
      trailingIcon = {
        if (query.isNotEmpty()) {
          IconButtons.IconButton(onClick = { onQueryChange("") }, enabled = enabled) {
            Icon(
              imageVector = SignalIcons.X.imageVector,
              contentDescription = stringResource(R.string.GroupHub__clear_search)
            )
          }
        }
      },
      singleLine = true,
      enabled = enabled,
      shape = RoundedCornerShape(24.dp),
      modifier = modifier.testTag("group-hub-search")
    )
  }

  @Composable
  private fun Directory(
    hub: GroupHub,
    general: GroupHubChat?,
    groups: List<GroupHubChat>,
    busy: Boolean,
    openComposer: (List<String>, List<String>, String) -> Unit
  ) {
    var entries by remember { mutableStateOf(emptyList<String>()) }
    var linked by remember { mutableStateOf(emptyList<String>()) }
    var preview by remember { mutableStateOf<String?>(null) }
    val heading = stringResource(R.string.GroupHub__directory_heading)
    val previewText = preview
    LazyColumn(Modifier.fillMaxSize().testTag("group-hub-list")) {
      item {
        Text(
          stringResource(R.string.GroupHub__destination, general?.displayName() ?: stringResource(R.string.GroupHub__group_unavailable)),
          Modifier.padding(16.dp),
          style = MaterialTheme.typography.titleMedium
        )
      }
      if (previewText == null) {
        item { Text(stringResource(R.string.GroupHub__share_description), Modifier.padding(horizontal = 16.dp)) }
        items(groups.filter { it.name != null }, key = { it.id }) { chat ->
          ToggleRow(chat.displayName(), chat.id in entries, enabled = !busy) {
            entries = if (it) entries + chat.id else entries - chat.id
            if (!it) linked = linked - chat.id
          }
          if (chat.id in entries) {
            if (chat.inviteLink != null) {
              ToggleRow(stringResource(R.string.GroupHub__include_link), chat.id in linked, enabled = !busy) {
                linked = if (it) linked + chat.id else linked - chat.id
              }
            } else {
              Text(stringResource(R.string.GroupHub__no_link), Modifier.padding(start = 48.dp, bottom = 8.dp))
            }
          }
        }
        item {
          Button(
            onClick = { preview = directoryText(heading, hub.subgroups.filter { it in entries }, linked, groups.associateBy { it.id }) },
            enabled = entries.isNotEmpty() && !busy,
            modifier = Modifier.padding(16.dp)
          ) { Text(stringResource(R.string.GroupHub__preview)) }
        }
      } else {
        item { Text(previewText, Modifier.fillMaxWidth().padding(16.dp)) }
        item {
          Text(stringResource(R.string.GroupHub__send_description), Modifier.padding(horizontal = 16.dp))
          Button(
            onClick = { openComposer(hub.subgroups.filter { it in entries }, linked, previewText) },
            enabled = !busy,
            modifier = Modifier.padding(16.dp)
          ) { Text(stringResource(R.string.GroupHub__open_composer)) }
          TextButton(onClick = { preview = null }, enabled = !busy) { Text(stringResource(R.string.GroupHub__edit_entries)) }
        }
      }
    }
  }

  @Composable
  private fun GroupHubChat.displayName(): String = name ?: stringResource(R.string.GroupHub__unnamed)

  @Composable
  private fun GroupAvatar(
    recipientId: RecipientId?,
    size: Dp = 40.dp
  ) {
    if (recipientId != null) {
      val context = LocalContext.current
      val avatarState by rememberRecipientField(recipientId) {
        Triple(getDisplayName(context), this, profileAvatarFileDetails)
      }
      AndroidView(
        factory = {
          AvatarImageView(context).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            initialize(context, null)
          }
        },
        modifier = Modifier
          .size(size)
          .clip(CircleShape)
      ) { view ->
        if (!isDestroyed && !isFinishing) {
          view.setAvatarUsingProfile(avatarState.second)
        }
      }
    } else {
      Box(
        modifier = Modifier
          .size(size)
          .clip(CircleShape)
          .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
      ) {
        Icon(
          imageVector = SignalIcons.Group.imageVector,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(size * 0.55f)
        )
      }
    }
  }

  @Composable
  private fun UnreadPill(
    summary: GroupHubUnreadSummary,
    modifier: Modifier = Modifier
  ) {
    val countText = summary.formattedCount()
    when {
      countText != null -> {
        val description = pluralStringResource(
          R.plurals.GroupHub__unread_count,
          summary.unreadCount,
          summary.unreadCount
        )
        Box(
          modifier = modifier
            .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary)
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .clearAndSetSemantics { contentDescription = description },
          contentAlignment = Alignment.Center
        ) {
          Text(
            text = countText,
            color = MaterialTheme.colorScheme.onPrimary,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
          )
        }
      }

      summary.hasMarkedUnread -> {
        val description = stringResource(R.string.GroupHub__marked_unread)
        Box(
          modifier = modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary)
            .semantics { contentDescription = description }
        )
      }
    }
  }

  @Composable
  private fun ChatRow(chat: GroupHubChat, onClick: () -> Unit) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .clickable(onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      GroupAvatar(recipientId = chat.recipientId, size = 40.dp)
      Text(
        text = chat.displayName(),
        modifier = Modifier.weight(1f),
        style = MaterialTheme.typography.bodyLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
      UnreadPill(summary = summarizeRoomUnread(chat.unreadCount, chat.isForcedUnread))
      Icon(
        imageVector = SignalIcons.ChevronRight.imageVector,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }
  }

  @Composable
  private fun UnavailableChatRow() {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      GroupAvatar(recipientId = null, size = 40.dp)
      Text(
        text = stringResource(R.string.GroupHub__group_unavailable),
        modifier = Modifier.weight(1f),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }
  }

  @Composable
  private fun RoomToggleRow(
    label: String,
    recipientId: RecipientId?,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
        .padding(horizontal = 16.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
      GroupAvatar(recipientId = recipientId, size = 40.dp)
      Text(
        text = label,
        modifier = Modifier.weight(1f),
        style = MaterialTheme.typography.bodyLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
    }
  }

  @Composable
  private fun ToggleRow(label: String, checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
        .padding(16.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Checkbox(checked, onCheckedChange = null, enabled = enabled)
      Text(label, Modifier.padding(start = 16.dp))
    }
  }

  private fun LazyListScope.heading(title: Int) {
    item {
      Text(
        text = stringResource(title),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }
  }
}

private fun directoryText(
  heading: String,
  entries: List<String>,
  linked: List<String>,
  chats: Map<String, GroupHubChat>
): String? {
  val available = chats.mapNotNull { (id, chat) ->
    chat.name?.let { id to GroupHubDirectoryEntry(it, chat.inviteLink) }
  }.toMap()
  return composeGroupHubDirectory(heading, entries, linked, available)
}
