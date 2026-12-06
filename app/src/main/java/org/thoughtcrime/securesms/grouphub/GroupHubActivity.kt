package org.thoughtcrime.securesms.grouphub

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.signal.core.ui.compose.theme.SignalTheme
import org.thoughtcrime.securesms.PassphraseRequiredActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.keyvalue.SignalStore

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
    setContent { SignalTheme { Content() } }
  }

  override fun onResume() {
    super.onResume()
    if (accountId != null && isCurrentAccount()) refresh() else finish()
  }

  private fun isCurrentAccount(): Boolean = accountId == SignalStore.account.aci?.toString()

  private fun refresh() {
    lifecycleScope.launch {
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

    BackHandler(enabled = editing || sharing || hubGeneral != null) { if (!busy) back() }
    Scaffold(
      topBar = {
        TopAppBar(
          title = {
            Text(
              when {
                sharing -> stringResource(R.string.GroupHub__share)
                editing -> stringResource(if (hub == null) R.string.GroupHub__new else R.string.GroupHub__edit)
                hub != null -> hub.name
                else -> stringResource(R.string.GroupHub__title)
              }
            )
          },
          navigationIcon = { TextButton(onClick = ::back, enabled = !busy) { Text(stringResource(R.string.GroupHub__back)) } }
        )
      }
    ) { padding ->
      Column(Modifier.padding(padding)) {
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

        if (refreshFailed) {
          Text(stringResource(R.string.GroupHub__refresh_failed), Modifier.padding(16.dp))
          TextButton(onClick = ::refresh) { Text(stringResource(R.string.GroupHub__retry)) }
        }

        when {
          data == null && refreshFailed -> Unit
          data == null || openingRequestedGeneral -> CircularProgressIndicator(Modifier.padding(16.dp))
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
                    destination != general || directory != shown -> R.string.GroupHub__directory_changed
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
          editing -> EditHub(hub, requestedGeneral, chats, generalChoices, busy) { saved ->
            modifyStore({ store.save(saved, isEditing = hub != null) }) {
              editing = false
              hubGeneral = saved.general
            }
          }
          hub != null -> LazyColumn(Modifier.testTag("group-hub-list")) {
            heading(R.string.GroupHub__general)
            item {
              if (general != null) ChatRow(general) { openChat(general) }
              else Text(stringResource(R.string.GroupHub__general_unavailable), Modifier.padding(16.dp))
            }
            heading(R.string.GroupHub__subgroups)
            items(hub.subgroups, key = { it }) { id ->
              val group = chatById[id]
              if (group != null) ChatRow(group) { openChat(group) }
              else Text(stringResource(R.string.GroupHub__group_unavailable), Modifier.padding(16.dp))
            }
            if (hub.subgroups.isEmpty()) {
              item { Text(stringResource(R.string.GroupHub__no_subgroups), Modifier.padding(16.dp)) }
            }
            item {
              Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { sharing = true }, enabled = general?.canPost == true && groups.any { it.name != null }) {
                  Text(stringResource(R.string.GroupHub__share))
                }
                OutlinedButton(onClick = { editing = true }, enabled = !busy) { Text(stringResource(R.string.GroupHub__edit)) }
                TextButton(onClick = { removing = true }, enabled = !busy) { Text(stringResource(R.string.GroupHub__remove)) }
              }
            }
          }
          requestedGeneral != null -> Text(stringResource(R.string.GroupHub__general_unavailable), Modifier.padding(16.dp))
          else -> LazyColumn(Modifier.testTag("group-hub-list")) {
            item {
              Text(stringResource(R.string.GroupHub__local_description), Modifier.padding(16.dp))
              Button(onClick = { editing = true }, modifier = Modifier.padding(horizontal = 16.dp), enabled = !busy && generalChoices.isNotEmpty()) {
                Text(stringResource(R.string.GroupHub__new))
              }
              if (generalChoices.isEmpty()) {
                Text(stringResource(R.string.GroupHub__no_available_general), Modifier.padding(16.dp))
              }
            }
            items(data.hubs, key = { it.general }) { saved ->
              Text(
                saved.name,
                Modifier.fillMaxWidth().clickable { hubGeneral = saved.general }.padding(16.dp),
                style = MaterialTheme.typography.titleMedium
              )
            }
          }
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
  private fun EditHub(
    hub: GroupHub?,
    preselectedGeneral: String?,
    chats: List<GroupHubChat>,
    generalChoices: List<GroupHubChat>,
    busy: Boolean,
    save: (GroupHub) -> Unit
  ) {
    var name by remember { mutableStateOf(hub?.name.orEmpty()) }
    val fixedGeneral = hub?.general ?: preselectedGeneral
    var general by remember { mutableStateOf(fixedGeneral) }
    var selected by remember { mutableStateOf(hub?.subgroups.orEmpty()) }
    val generalId = general
    LazyColumn(Modifier.testTag("group-hub-list")) {
      item {
        OutlinedTextField(
          value = name,
          onValueChange = { name = it.take(100) },
          label = { Text(stringResource(R.string.GroupHub__name)) },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().padding(16.dp),
          enabled = !busy
        )
      }
      if (fixedGeneral != null) {
        heading(R.string.GroupHub__general)
        item {
          val chat = chats.find { it.id == fixedGeneral }
          Text(chat?.displayName() ?: stringResource(R.string.GroupHub__group_unavailable), Modifier.padding(16.dp))
        }
      } else {
        heading(R.string.GroupHub__choose_general)
        items(generalChoices, key = { "general-${it.id}" }) { chat ->
          val checked = general == chat.id
          val pick = {
            general = chat.id
            selected = selected - chat.id
          }
          Row(
            modifier = Modifier.fillMaxWidth().selectable(checked, enabled = !busy, role = Role.RadioButton, onClick = pick).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            RadioButton(selected = checked, onClick = null, modifier = Modifier.padding(vertical = 12.dp))
            Text(chat.displayName(), Modifier.padding(start = 16.dp))
          }
        }
        if (generalChoices.isEmpty()) item { Text(stringResource(R.string.GroupHub__no_available_general), Modifier.padding(16.dp)) }
      }
      heading(R.string.GroupHub__choose_subgroups)
      items(chats.filter { it.id != general }, key = { "subgroup-${it.id}" }) { chat ->
        ToggleRow(chat.displayName(), chat.id in selected, enabled = !busy) {
          selected = if (it) selected + chat.id else selected - chat.id
        }
      }
      val unknown = selected.filter { id -> chats.none { it.id == id } }
      items(unknown, key = { "missing-$it" }) { id ->
        ToggleRow(stringResource(R.string.GroupHub__group_unavailable), true, enabled = !busy) {
          selected = selected - id
        }
      }
      item {
        Button(
          onClick = {
            save(GroupHub(name = name.trim(), general = requireNotNull(generalId), subgroups = selected))
          },
          enabled = !busy && name.isNotBlank() && (hub != null || chats.any { it.canBeGeneral && it.id == generalId }),
          modifier = Modifier.padding(16.dp)
        ) { Text(stringResource(R.string.GroupHub__save)) }
      }
    }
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
    LazyColumn(Modifier.testTag("group-hub-list")) {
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
  private fun ChatRow(chat: GroupHubChat, onClick: () -> Unit) {
    Text(chat.displayName(), Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp))
  }

  @Composable
  private fun ToggleRow(label: String, checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
      modifier = Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange).padding(16.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      Checkbox(checked, onCheckedChange = null, enabled = enabled)
      Text(label, Modifier.padding(start = 16.dp))
    }
  }

  private fun LazyListScope.heading(title: Int) {
    item { Text(stringResource(title), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleSmall) }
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
