/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.chats.folders

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.signal.appsettings.asCollieSettingTitle
import org.signal.core.ui.compose.BottomSheets
import org.signal.core.ui.compose.Buttons
import org.signal.core.ui.compose.ComposeBottomSheetDialogFragment
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Dialogs
import org.signal.core.ui.compose.Previews
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.R
import org.signal.core.ui.R as CoreUiR

/**
 * Edits the built-in "All chats" tab: keep it, or turn it into a renamable tab of uncategorized chats that can hide
 * itself when empty. Opened from chat folder settings and from the tab's long-press menu.
 */
class CollieCatchAllTabEditorSheet : ComposeBottomSheetDialogFragment() {

  override val peekHeightPercentage: Float = 1f

  @Composable
  override fun SheetContent() {
    var initial by remember { mutableStateOf<CollieCatchAllConfig?>(null) }

    LaunchedEffect(Unit) {
      initial = withContext(Dispatchers.IO) { CollieChatFolderRulesStore.catchAll() }
    }

    initial?.let { config ->
      CollieCatchAllTabEditorContent(
        initial = config,
        onDirtyChanged = { isCancelable = !it },
        onClose = { dismissAllowingStateLoss() },
        onSave = { updated ->
          withContext(Dispatchers.IO) {
            ChatFoldersRepository.saveCatchAll(updated)
          }
        }
      )
    }
  }

  companion object {
    const val TAG = "CollieCatchAllTabEditor"

    @JvmStatic
    fun show(fragmentManager: FragmentManager) {
      if (fragmentManager.findFragmentByTag(TAG) == null) {
        CollieCatchAllTabEditorSheet().show(fragmentManager, TAG)
      }
    }
  }
}

/** Helpers for showing Collie's catch-all tab settings in View-based UI. */
object CollieCatchAllTabEditor {
  /** An italic title, marking a Collie-added setting outside the Collie settings screen. */
  fun italicTitle(text: String): CharSequence {
    return SpannableString(text).apply { setSpan(StyleSpan(Typeface.ITALIC), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
  }
}

@Composable
fun CollieCatchAllTabEditorContent(
  initial: CollieCatchAllConfig,
  onSave: suspend (CollieCatchAllConfig) -> Unit,
  onClose: () -> Unit = {},
  onDirtyChanged: (Boolean) -> Unit = {}
) {
  val scope = rememberCoroutineScope()
  var mode by remember(initial) { mutableStateOf(initial.mode) }
  var name by remember(initial) { mutableStateOf(initial.customName) }
  var hideWhenEmpty by remember(initial) { mutableStateOf(initial.hideWhenEmpty) }
  var showDiscard by remember { mutableStateOf(false) }
  var saving by remember { mutableStateOf(false) }
  var saveError by remember { mutableStateOf(false) }
  val trimmedName = name.trim()
  val dirty = mode != initial.mode || trimmedName != initial.customName.trim() || hideWhenEmpty != initial.hideWhenEmpty
  SideEffect { onDirtyChanged(dirty || saving) }
  val requestClose = {
    if (!saving) {
      if (dirty) showDiscard = true else onClose()
    }
  }
  BackHandler { requestClose() }

  if (showDiscard) {
    Dialogs.SimpleAlertDialog(
      title = stringResource(R.string.CreateFoldersFragment__discard_changes_title),
      body = stringResource(R.string.CreateFoldersFragment__you_will_lose_changes),
      confirm = stringResource(R.string.CreateFoldersFragment__discard),
      onConfirm = onClose,
      dismiss = stringResource(android.R.string.cancel),
      onDismiss = { showDiscard = false },
      onDismissRequest = { showDiscard = false }
    )
  }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 24.dp)
      .padding(bottom = 24.dp)
  ) {
    BottomSheets.Handle(modifier = Modifier.align(Alignment.CenterHorizontally))

    Text(
      text = stringResource(R.string.CollieSmartTabs__catch_all_tab).asCollieSettingTitle(),
      style = MaterialTheme.typography.titleLarge,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.padding(top = 16.dp, bottom = 16.dp)
    )

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
      ModeCard(
        selected = mode == CollieCatchAllMode.ALL,
        title = stringResource(R.string.CollieSmartTabs__mode_all_title),
        description = stringResource(R.string.CollieSmartTabs__mode_all_description),
        enabled = !saving,
        onClick = {
          mode = CollieCatchAllMode.ALL
          saveError = false
        },
        modifier = Modifier.testTag(CollieSmartTabsTestTags.MODE_ALL)
      )
      ModeCard(
        selected = mode == CollieCatchAllMode.UNCATEGORIZED,
        title = stringResource(R.string.CollieSmartTabs__mode_uncategorized_title),
        description = stringResource(R.string.CollieSmartTabs__mode_uncategorized_description),
        enabled = !saving,
        onClick = {
          mode = CollieCatchAllMode.UNCATEGORIZED
          saveError = false
        },
        modifier = Modifier.testTag(CollieSmartTabsTestTags.MODE_UNCATEGORIZED)
      )
    }

    AnimatedVisibility(visible = mode == CollieCatchAllMode.UNCATEGORIZED) {
      val graphemeCount = remember(name) { CollieCatchAllConfig.countGraphemes(name) }
      Column(modifier = Modifier.padding(top = 16.dp)) {
        TextField(
          value = name,
          onValueChange = {
            name = CollieCatchAllConfig.capCatchAllName(it)
            saveError = false
          },
          enabled = !saving,
          label = { Text(text = stringResource(R.string.CollieSmartTabs__tab_name).asCollieSettingTitle()) },
          placeholder = { Text(text = stringResource(R.string.CollieSmartTabs__other)) },
          supportingText = {
            Text(
              text = stringResource(R.string.CollieSmartTabs__tab_name_count, graphemeCount, CollieCatchAllConfig.NAME_LIMIT),
              modifier = Modifier.testTag(CollieSmartTabsTestTags.NAME_COUNT)
            )
          },
          trailingIcon = if (name.isNotEmpty()) {
            {
              IconButton(
                onClick = {
                  name = ""
                  saveError = false
                },
                enabled = !saving,
                modifier = Modifier.testTag(CollieSmartTabsTestTags.NAME_CLEAR)
              ) {
                Icon(
                  painter = painterResource(CoreUiR.drawable.symbol_x_24),
                  contentDescription = stringResource(R.string.CollieSmartTabs__clear_tab_name)
                )
              }
            }
          } else {
            null
          },
          singleLine = true,
          keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
          modifier = Modifier
            .fillMaxWidth()
            .testTag(CollieSmartTabsTestTags.NAME)
        )

        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier
            .fillMaxWidth()
            .toggleable(
              value = hideWhenEmpty,
              enabled = !saving,
              role = Role.Switch,
              onValueChange = {
                hideWhenEmpty = it
                saveError = false
              }
            )
            .padding(vertical = 16.dp)
            .testTag(CollieSmartTabsTestTags.HIDE_WHEN_EMPTY)
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.CollieSmartTabs__hide_when_empty).asCollieSettingTitle(),
              style = MaterialTheme.typography.bodyLarge
            )
            Text(
              text = stringResource(R.string.CollieSmartTabs__hide_when_empty_description),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
          Switch(checked = hideWhenEmpty, onCheckedChange = null, enabled = !saving, modifier = Modifier.padding(start = 16.dp))
        }

        Text(
          text = stringResource(R.string.CollieSmartTabs__unread_only_note),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }

    if (saveError) {
      Text(
        text = stringResource(R.string.CollieSmartTabs__save_error),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier
          .padding(top = 12.dp)
          .semantics { liveRegion = LiveRegionMode.Assertive }
          .testTag(CollieSmartTabsTestTags.SAVE_ERROR)
      )
    }

    Row(
      modifier = Modifier.align(Alignment.End).padding(top = 24.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      TextButton(
        onClick = requestClose,
        enabled = !saving,
        modifier = Modifier.testTag(CollieSmartTabsTestTags.CANCEL)
      ) {
        Text(text = stringResource(android.R.string.cancel))
      }
      Buttons.LargeTonal(
        enabled = dirty && !saving,
        onClick = {
          if (!dirty || saving) return@LargeTonal
          saving = true
          saveError = false
          val updated = CollieCatchAllConfig(mode = mode, customName = trimmedName, hideWhenEmpty = hideWhenEmpty)
          scope.launch {
            try {
              onSave(updated)
              saving = false
              onClose()
            } catch (e: CancellationException) {
              throw e
            } catch (t: Throwable) {
              Log.w(CollieCatchAllTabEditorSheet.TAG, "Failed to save catch-all tab settings", t)
              saving = false
              saveError = true
            }
          }
        },
        modifier = Modifier.testTag(CollieSmartTabsTestTags.SAVE)
      ) {
        if (saving) {
          CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            strokeWidth = 2.dp
          )
          Spacer(modifier = Modifier.width(8.dp))
        }
        Text(text = stringResource(R.string.CreateFoldersFragment__save))
      }
    }
  }
}

@Composable
private fun ModeCard(
  selected: Boolean,
  title: String,
  description: String,
  enabled: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
    border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
    modifier = modifier
      .fillMaxWidth()
      .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.padding(start = 8.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
    ) {
      RadioButton(selected = selected, onClick = null, enabled = enabled, modifier = Modifier.padding(horizontal = 8.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(text = title, style = MaterialTheme.typography.bodyLarge)
        Text(
          text = description,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }
  }
}

/** Test tags for the smart chat tab screens. */
object CollieSmartTabsTestTags {
  const val MODE_ALL = "collie_catch_all_mode_all"
  const val MODE_UNCATEGORIZED = "collie_catch_all_mode_uncategorized"
  const val NAME = "collie_catch_all_name"
  const val NAME_COUNT = "collie_catch_all_name_count"
  const val NAME_CLEAR = "collie_catch_all_name_clear"
  const val HIDE_WHEN_EMPTY = "collie_catch_all_hide_when_empty"
  const val SAVE = "collie_catch_all_save"
  const val SAVE_ERROR = "collie_catch_all_save_error"
  const val CANCEL = "collie_catch_all_cancel"
  const val DIRECT_MESSAGES = "collie_rules_direct_messages"
  const val GROUPS_PREFIX = "collie_rules_groups_"
  const val MIN_FIELD = "collie_rules_min"
  const val MAX_FIELD = "collie_rules_max"
  const val MATCH_COUNT = "collie_rules_match_count"
  const val ADVANCED_RULES = "collie_rules_advanced"
  const val SIMPLE_RULES = "collie_rules_simple"
  const val FOLDER_SAVE = "collie_folder_save"
}

@DayNightPreviews
@Composable
private fun CatchAllTabEditorPreview() {
  Previews.BottomSheetPreview {
    CollieCatchAllTabEditorContent(initial = CollieCatchAllConfig(mode = CollieCatchAllMode.UNCATEGORIZED), onSave = {})
  }
}
