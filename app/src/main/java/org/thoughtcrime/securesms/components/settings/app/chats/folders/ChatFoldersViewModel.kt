package org.thoughtcrime.securesms.components.settings.app.chats.folders

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.reactivex.rxjava3.disposables.Disposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.swap
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.collie.criteria.CollieCriteriaSpec
import org.thoughtcrime.securesms.collie.criteria.CriteriaDomain
import org.thoughtcrime.securesms.collie.criteria.SmartChatTabsCriteriaBridge
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderEvent
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderReducer
import org.thoughtcrime.securesms.collie.criteria.ui.RuleBuilderState
import org.thoughtcrime.securesms.contacts.paged.ChatType
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.database.CollieChatFolderSql
import org.thoughtcrime.securesms.database.RxDatabaseObserver
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.recipients.Recipient
import java.util.concurrent.TimeUnit

/**
 * Maintains the state of the [ChatFoldersFragment] and [CreateFoldersFragment]
 */
class ChatFoldersViewModel : ViewModel() {

  private val internalState = MutableStateFlow(ChatFoldersSettingsState())
  val state = internalState.asStateFlow()

  // Collie: keep the catch-all row current when its sheet or another device changes folders.
  private val collieFolderChanges: Disposable = RxDatabaseObserver.chatFolders
    .throttleLatest(250, TimeUnit.MILLISECONDS)
    .subscribe { refreshCollieCatchAll() }

  override fun onCleared() {
    collieFolderChanges.dispose()
  }

  private fun refreshCollieCatchAll() {
    val (catchAll, uncategorized) = loadCollieCatchAll(ChatFoldersRepository.getCurrentFolders())
    internalState.update { it.copy(collieCatchAll = catchAll, collieUncategorizedCount = uncategorized) }
  }

  private fun loadCollieCatchAll(folders: List<ChatFolderRecord>): Pair<CollieCatchAllConfig, Int> {
    if (!CollieFlags.smartChatTabs) {
      return CollieCatchAllConfig() to 0
    }
    val catchAll = CollieChatFolderRulesStore.catchAll()
    val allChats = folders.firstOrNull { it.folderType == ChatFolderRecord.FolderType.ALL }
    val uncategorized = if (catchAll.isUncategorized && allChats != null) {
      SignalDatabase.threads.getUnarchivedConversationListCount(ConversationFilter.OFF, allChats)
    } else {
      0
    }
    return catchAll to uncategorized
  }

  /** Loads the chats the live match count and rule builder preview run over. */
  fun loadCollieChatFacts() {
    if (!CollieFlags.smartChatTabs) return
    viewModelScope.launch(Dispatchers.IO) {
      val facts = CollieChatFolderSql.loadChatFacts()
      val folders = if (CollieFlags.criteriaRuleBuilder && internalState.value.folders.isEmpty()) {
        ChatFoldersRepository.getCurrentFolders()
      } else {
        null
      }
      internalState.update {
        it.copy(
          collieChatFacts = facts,
          folders = folders ?: it.folders
        )
      }
    }
  }

  fun setShowIndividualChats(show: Boolean) {
    internalState.update {
      it.copy(currentFolder = it.currentFolder.copy(folderRecord = it.currentFolder.folderRecord.copy(showIndividualChats = show)))
    }
  }

  /** Applies the group choice to the folder once it is valid; an invalid draft is kept for display only. */
  fun updateCollieGroupRule(draft: CollieGroupRuleDraft) {
    internalState.update {
      val record = if (draft.problem == null) draft.applyTo(it.currentFolder.folderRecord) else it.currentFolder.folderRecord
      it.copy(collieGroupRuleDraft = draft, currentFolder = it.currentFolder.copy(folderRecord = record))
    }
  }

  /** Compiles current simple rules (without explicit includes/excludes) into [RuleBuilderState] and enters Advanced mode. */
  fun enterAdvancedCollieRules() {
    if (!CollieFlags.smartChatTabs || !CollieFlags.criteriaRuleBuilder) return
    internalState.update { state ->
      val record = state.currentFolder.folderRecord
      val simpleBase = record.copy(
        folderType = ChatFolderRecord.FolderType.CUSTOM,
        includedChats = emptyList(),
        excludedChats = emptyList()
      )
      val compiled = SmartChatTabsCriteriaBridge.fromRecord(simpleBase)?.spec
        ?: CollieCriteriaSpec.empty(CriteriaDomain.CHAT)
      val stripped = CollieChatFolderEvaluator.stripExceptions(compiled)
      state.copy(
        currentFolder = state.currentFolder.copy(folderRecord = record.copy(criteria = stripped)),
        collieRuleBuilderState = RuleBuilderState(stripped)
      )
    }
  }

  /** Switches back to Simple mode by clearing criteria while preserving the previous simple rule draft. */
  fun exitAdvancedCollieRules() {
    internalState.update { state ->
      state.copy(
        currentFolder = state.currentFolder.copy(folderRecord = state.currentFolder.folderRecord.copy(criteria = null)),
        collieRuleBuilderState = null
      )
    }
  }

  /** Applies a [RuleBuilderEvent] to the active advanced criteria draft, keeping explicit includes/excludes stripped. */
  fun onCollieRuleBuilderEvent(event: RuleBuilderEvent) {
    if (!CollieFlags.smartChatTabs || !CollieFlags.criteriaRuleBuilder) return
    internalState.update { state ->
      val builderState = state.collieRuleBuilderState
        ?: state.currentFolder.folderRecord.criteria?.let { RuleBuilderState(it) }
        ?: return@update state
      val reduced = RuleBuilderReducer.reduce(builderState, event)
      val stripped = CollieChatFolderEvaluator.stripExceptions(reduced.spec)
      state.copy(
        collieRuleBuilderState = reduced.copy(spec = stripped),
        currentFolder = state.currentFolder.copy(folderRecord = state.currentFolder.folderRecord.copy(criteria = stripped))
      )
    }
  }

  fun hasCollieRuleProblem(): Boolean = state.value.hasCollieRuleProblem()

  fun loadCurrentFolders(context: Context) {
    viewModelScope.launch(Dispatchers.Default) {
      val folders = ChatFoldersRepository.getCurrentFolders()
      val suggestedFolders = getSuggestedFolders(context, folders)
      val (catchAll, uncategorized) = loadCollieCatchAll(folders)

      internalState.update {
        it.copy(
          folders = folders,
          suggestedFolders = suggestedFolders,
          currentFolder = ChatFolder(),
          originalFolder = ChatFolder(),
          collieGroupRuleDraft = CollieGroupRuleDraft(),
          collieRuleBuilderState = null,
          collieCatchAll = catchAll,
          collieUncategorizedCount = uncategorized
        )
      }
    }
  }

  suspend fun shouldShowEducationSheet(): Boolean {
    if (SignalStore.uiHints.hasSeenChatFoldersEducationSheet) {
      return false
    }

    return withContext(Dispatchers.Default) {
      ChatFoldersRepository.getFolderCount() == 1
    }
  }

  private fun getSuggestedFolders(context: Context, currentFolders: List<ChatFolderRecord>): List<ChatFolderRecord> {
    var showIndividualSuggestion = true
    var showGroupSuggestion = true
    var showUnreadSuggestion = true

    currentFolders
      .filter { folder -> folder.includedChats.isEmpty() && folder.excludedChats.isEmpty() }
      .forEach { folder ->
        if (folder.showIndividualChats && !folder.showGroupChats) {
          showIndividualSuggestion = false
        } else if (folder.showGroupChats && !folder.showIndividualChats) {
          showGroupSuggestion = false
        } else if (folder.showUnread && folder.showIndividualChats && folder.showGroupChats) {
          showUnreadSuggestion = false
        }
      }

    val suggestions: MutableList<ChatFolderRecord> = mutableListOf()
    if (showIndividualSuggestion) {
      suggestions.add(
        ChatFolderRecord(
          name = context.getString(R.string.ChatFoldersFragment__one_on_one_chats),
          showIndividualChats = true,
          folderType = ChatFolderRecord.FolderType.INDIVIDUAL,
          showMutedChats = true
        )
      )
    }
    if (showGroupSuggestion) {
      suggestions.add(
        ChatFolderRecord(
          name = context.getString(R.string.ChatFoldersFragment__groups),
          showGroupChats = true,
          folderType = ChatFolderRecord.FolderType.GROUP,
          showMutedChats = true
        )
      )
    }
    if (showUnreadSuggestion) {
      suggestions.add(
        ChatFolderRecord(
          name = context.getString(R.string.ChatFoldersFragment__unread),
          showUnread = true,
          showIndividualChats = true,
          showGroupChats = true,
          showMutedChats = true,
          folderType = ChatFolderRecord.FolderType.UNREAD
        )
      )
    }
    return suggestions
  }

  fun setCurrentFolder(folder: ChatFolderRecord) {
    viewModelScope.launch(Dispatchers.Default) {
      val includedRecipients = folder.includedChats.mapNotNull { threadId ->
        SignalDatabase.threads.getRecipientForThreadId(threadId)
      }
      val excludedRecipients = folder.excludedChats.mapNotNull { threadId ->
        SignalDatabase.threads.getRecipientForThreadId(threadId)
      }

      val updatedFolder = ChatFolder(
        folderRecord = folder,
        includedRecipients = includedRecipients.toSet(),
        excludedRecipients = excludedRecipients.toSet()
      )

      val initialCriteria = if (CollieFlags.smartChatTabs && CollieFlags.criteriaRuleBuilder) folder.criteria else null
      internalState.update {
        it.copy(
          originalFolder = updatedFolder,
          currentFolder = updatedFolder,
          collieGroupRuleDraft = CollieGroupRuleDraft.from(folder),
          collieRuleBuilderState = initialCriteria?.let { spec -> RuleBuilderState(spec) }
        )
      }
    }
  }

  fun updateName(name: String) {
    val updatedFolder = internalState.value.currentFolder.folderRecord.copy(
      name = name.substring(0, minOf(name.length, 32))
    )

    internalState.update {
      it.copy(currentFolder = it.currentFolder.copy(folderRecord = updatedFolder))
    }
  }

  fun toggleShowUnread(showUnread: Boolean) {
    val updatedFolder = internalState.value.currentFolder.folderRecord.copy(
      showUnread = showUnread
    )

    internalState.update {
      it.copy(currentFolder = it.currentFolder.copy(folderRecord = updatedFolder))
    }
  }

  fun toggleShowMutedChats(showMuted: Boolean) {
    val updatedFolder = internalState.value.currentFolder.folderRecord.copy(
      showMutedChats = showMuted
    )

    internalState.update {
      it.copy(currentFolder = it.currentFolder.copy(folderRecord = updatedFolder))
    }
  }

  fun showDeleteDialog(show: Boolean) {
    internalState.update {
      it.copy(showDeleteDialog = show)
    }
  }

  fun deleteFolder(context: Context) {
    viewModelScope.launch(Dispatchers.Default) {
      ChatFoldersRepository.deleteFolder(internalState.value.originalFolder.folderRecord)

      loadCurrentFolders(context)
      internalState.update {
        it.copy(showDeleteDialog = false)
      }
    }
  }

  fun showConfirmationDialog(show: Boolean) {
    internalState.update {
      it.copy(showConfirmationDialog = show)
    }
  }

  fun createFolder(context: Context, folder: ChatFolderRecord? = null) {
    viewModelScope.launch(Dispatchers.Default) {
      val currentFolder = if (folder != null) ChatFolder(folder) else internalState.value.currentFolder
      ChatFoldersRepository.createFolder(currentFolder.folderRecord, currentFolder.includedRecipients, currentFolder.excludedRecipients)
      loadCurrentFolders(context)

      internalState.update {
        it.copy(showConfirmationDialog = false)
      }
    }
  }

  fun updateItemPosition(fromIndex: Int, toIndex: Int) {
    val folders = state.value.folders.swap(fromIndex, toIndex)
    val updatedFolders = folders.mapIndexed { index, chatFolderRecord ->
      chatFolderRecord.copy(position = index)
    }
    internalState.update {
      it.copy(folders = updatedFolders)
    }
  }

  fun saveItemPositions() {
    val updatedFolders = state.value.folders.mapIndexed { index, chatFolderRecord ->
      chatFolderRecord.copy(position = index)
    }
    viewModelScope.launch(Dispatchers.Default) {
      ChatFoldersRepository.updatePositions(updatedFolders)
    }
  }

  fun updateFolder(context: Context) {
    viewModelScope.launch(Dispatchers.Default) {
      val currentFolder = internalState.value.currentFolder
      ChatFoldersRepository.updateFolder(currentFolder.folderRecord, currentFolder.includedRecipients, currentFolder.excludedRecipients)
      loadCurrentFolders(context)

      internalState.update {
        it.copy(showConfirmationDialog = false)
      }
    }
  }

  fun setPendingChats() {
    viewModelScope.launch(Dispatchers.Default) {
      val currentFolder = internalState.value.currentFolder
      val includedChats = currentFolder.includedRecipients.map { recipient -> recipient.id }.toMutableSet()
      val excludedChats = currentFolder.excludedRecipients.map { recipient -> recipient.id }.toMutableSet()

      val chatTypes: MutableSet<ChatType> = mutableSetOf()
      if (currentFolder.folderRecord.showIndividualChats) {
        chatTypes.add(ChatType.INDIVIDUAL)
      }
      if (currentFolder.folderRecord.showGroupChats) {
        chatTypes.add(ChatType.GROUPS)
      }

      internalState.update {
        it.copy(
          pendingIncludedRecipients = includedChats,
          pendingExcludedRecipients = excludedChats,
          pendingChatTypes = chatTypes
        )
      }
    }
  }

  fun addThreadsToFolder(threadIds: LongArray?) {
    if (threadIds == null || threadIds.isEmpty()) {
      return
    }
    viewModelScope.launch {
      val updatedFolder = internalState.value.currentFolder
      val includedRecipients = mutableSetOf<Recipient>()
      threadIds.forEach { threadId ->
        val recipient = SignalDatabase.threads.getRecipientForThreadId(threadId)
        if (recipient != null) {
          includedRecipients.add(recipient)
        }
      }

      internalState.update {
        it.copy(
          currentFolder = updatedFolder.copy(
            includedRecipients = includedRecipients
          )
        )
      }
    }
  }

  fun addIncludedChat(recipientId: RecipientId) {
    val includedChats = internalState.value.pendingIncludedRecipients.plus(recipientId)
    internalState.update {
      it.copy(pendingIncludedRecipients = includedChats)
    }
  }

  fun addExcludedChat(recipientId: RecipientId) {
    val excludedChats = internalState.value.pendingExcludedRecipients.plus(recipientId)
    internalState.update {
      it.copy(pendingExcludedRecipients = excludedChats)
    }
  }

  fun removeIncludedChat(recipientId: RecipientId) {
    val includedChats = internalState.value.pendingIncludedRecipients.minus(recipientId)
    internalState.update {
      it.copy(pendingIncludedRecipients = includedChats)
    }
  }

  fun removeExcludedChat(recipientId: RecipientId) {
    val excludedChats = internalState.value.pendingExcludedRecipients.minus(recipientId)
    internalState.update {
      it.copy(pendingExcludedRecipients = excludedChats)
    }
  }

  fun addChatType(chatType: ChatType) {
    val updatedChatTypes = internalState.value.pendingChatTypes.plus(chatType)
    internalState.update {
      it.copy(
        pendingChatTypes = updatedChatTypes
      )
    }
  }

  fun removeChatType(chatType: ChatType) {
    val updatedChatTypes = internalState.value.pendingChatTypes.minus(chatType)
    internalState.update {
      it.copy(
        pendingChatTypes = updatedChatTypes
      )
    }
  }

  fun savePendingChats() {
    viewModelScope.launch(Dispatchers.Default) {
      val includedChatIds = internalState.value.pendingIncludedRecipients
      val excludedChatIds = internalState.value.pendingExcludedRecipients
      val showIndividualChats = internalState.value.pendingChatTypes.contains(ChatType.INDIVIDUAL)
      val showGroupChats = internalState.value.pendingChatTypes.contains(ChatType.GROUPS)

      val includedRecipients = includedChatIds.map(Recipient::resolved).toSet()
      val excludedRecipients = excludedChatIds.map(Recipient::resolved).toSet()

      internalState.update {
        val currentFolder = it.currentFolder
        val groupsChanged = currentFolder.folderRecord.showGroupChats != showGroupChats
        val folderRecord = currentFolder.folderRecord.copy(
          showIndividualChats = showIndividualChats,
          showGroupChats = showGroupChats,
          groupSizeRule = currentFolder.folderRecord.groupSizeRule.takeIf { showGroupChats }
        )
        it.copy(
          currentFolder = currentFolder.copy(
            folderRecord = folderRecord,
            includedRecipients = includedRecipients,
            excludedRecipients = excludedRecipients
          ),
          pendingIncludedRecipients = emptySet(),
          pendingExcludedRecipients = emptySet(),
          collieGroupRuleDraft = if (groupsChanged) CollieGroupRuleDraft.from(folderRecord) else it.collieGroupRuleDraft
        )
      }
    }
  }

  fun hasChanges(): Boolean {
    val currentFolder = state.value.currentFolder
    val originalFolder = state.value.originalFolder

    return if (currentFolder.folderRecord.id == -1L) {
      currentFolder.includedRecipients.isNotEmpty() ||
        currentFolder.folderRecord.showIndividualChats ||
        currentFolder.folderRecord.showGroupChats ||
        (CollieFlags.smartChatTabs && CollieFlags.criteriaRuleBuilder && currentFolder.folderRecord.criteria != null)
    } else {
      originalFolder != currentFolder ||
        originalFolder.includedRecipients != currentFolder.includedRecipients ||
        originalFolder.excludedRecipients != currentFolder.excludedRecipients
    }
  }

  fun setCurrentFolderId(folderId: Long) {
    if (folderId != -1L) {
      viewModelScope.launch(Dispatchers.Default) {
        val folder = ChatFoldersRepository.getFolder(folderId)
        setCurrentFolder(folder)
      }
    }
  }

  fun hasEmptyName(): Boolean {
    return state.value.currentFolder.folderRecord.name.isEmpty()
  }

  fun shouldSetInitialFolder(): Boolean = state.value.shouldInitializeFolder()
}
