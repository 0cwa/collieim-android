/*
 * Copyright 2026 Collie contributors
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.search

import android.text.format.DateFormat
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Previews
import org.signal.core.ui.compose.SignalIcons
import org.thoughtcrime.securesms.R
import java.util.Locale

object SearchFilterTestTags {
  const val CHIP_BAR = "search_filter_chip_bar"
  const val CHIP_FROM = "search_filter_chip_from"
  const val CHIP_DATE = "search_filter_chip_date"
  const val CHIP_CLEAR = "search_filter_chip_clear"
  const val AUTHOR_MENU_ANYONE = "search_filter_author_menu_anyone"
  const val AUTHOR_MENU_CHOOSE = "search_filter_author_menu_choose"
  const val PRESET_7D = "search_filter_preset_7d"
  const val PRESET_30D = "search_filter_preset_30d"
  const val CLEAR_START_DATE = "search_filter_clear_start_date"
  const val CLEAR_END_DATE = "search_filter_clear_end_date"
  const val CLEAR_AUTHOR = "search_filter_clear_author"
  const val DATE_ERROR = "search_filter_date_error"
  const val SHEET_CLEAR_BUTTON = "search_filter_sheet_clear"
  const val SHEET_APPLY_BUTTON = "search_filter_sheet_apply"
}

/**
 * Inline filter chip bar rendered beneath the main search field when TrailBlazer Beta search
 * filter chips are enabled. Provides direct From/Date filter entry points and one-tap clear.
 */
@Composable
fun SearchFilterChipBar(
  searchFilter: SearchFilter,
  authorName: String?,
  onSelectAuthorClick: () -> Unit,
  onClearAuthorClick: () -> Unit,
  onDateFilterClick: () -> Unit,
  onClearAllClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  val resources = LocalResources.current
  val locale = Locale.getDefault()
  val hasAuthor = searchFilter.author != null
  val hasDate = searchFilter.startDate != null || searchFilter.endDate != null
  val filtersGroupDescription = stringResource(R.string.CollieSearch__filters_content_description)

  var showAuthorMenu by remember(hasAuthor) { mutableStateOf(false) }

  val fromChipLabel = if (hasAuthor && !authorName.isNullOrBlank()) {
    stringResource(R.string.CollieSearch__from_chip_active, authorName)
  } else {
    stringResource(R.string.CollieSearch__from_chip)
  }

  val dateChipLabel = remember(searchFilter.startDate, searchFilter.endDate, locale) {
    CollieSearchFilterDates.formatDateChipLabel(
      startDate = searchFilter.startDate,
      endDate = searchFilter.endDate,
      formatRange = { from, through -> resources.getString(R.string.CollieSearch__date_range_active, from, through) },
      formatFrom = { from -> resources.getString(R.string.CollieSearch__date_from_active, from) },
      formatThrough = { through -> resources.getString(R.string.CollieSearch__date_through_active, through) },
      locale = locale,
      patternProvider = DateFormat::getBestDateTimePattern
    ) ?: resources.getString(R.string.CollieSearch__date_chip)
  }

  val chipColors = FilterChipDefaults.filterChipColors(
    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
    iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
    selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimaryContainer
  )

  Row(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
    modifier = modifier
      .fillMaxWidth()
      .horizontalScroll(rememberScrollState())
      .padding(horizontal = 16.dp, vertical = 4.dp)
      .semantics { contentDescription = filtersGroupDescription }
      .testTag(SearchFilterTestTags.CHIP_BAR)
  ) {
    Box {
      FilterChip(
        selected = hasAuthor,
        onClick = {
          if (hasAuthor) {
            showAuthorMenu = true
          } else {
            onSelectAuthorClick()
          }
        },
        label = {
          Text(
            text = fromChipLabel,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 180.dp)
          )
        },
        leadingIcon = {
          Icon(
            imageVector = SignalIcons.Person.imageVector,
            contentDescription = null,
            modifier = Modifier.size(FilterChipDefaults.IconSize)
          )
        },
        trailingIcon = {
          Icon(
            imageVector = SignalIcons.ArrowDropDown.imageVector,
            contentDescription = null,
            modifier = Modifier.size(FilterChipDefaults.IconSize)
          )
        },
        colors = chipColors,
        border = null,
        modifier = Modifier.testTag(SearchFilterTestTags.CHIP_FROM)
      )

      DropdownMenu(
        expanded = showAuthorMenu && hasAuthor,
        onDismissRequest = { showAuthorMenu = false }
      ) {
        DropdownMenuItem(
          text = { Text(text = stringResource(R.string.CollieSearch__anyone)) },
          onClick = {
            showAuthorMenu = false
            onClearAuthorClick()
          },
          modifier = Modifier.testTag(SearchFilterTestTags.AUTHOR_MENU_ANYONE)
        )
        DropdownMenuItem(
          text = { Text(text = stringResource(R.string.CollieSearch__choose_person)) },
          onClick = {
            showAuthorMenu = false
            onSelectAuthorClick()
          },
          modifier = Modifier.testTag(SearchFilterTestTags.AUTHOR_MENU_CHOOSE)
        )
      }
    }

    FilterChip(
      selected = hasDate,
      onClick = onDateFilterClick,
      label = {
        Text(
          text = dateChipLabel,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.widthIn(max = 200.dp)
        )
      },
      leadingIcon = {
        Icon(
          imageVector = SignalIcons.Calendar.imageVector,
          contentDescription = null,
          modifier = Modifier.size(FilterChipDefaults.IconSize)
        )
      },
      trailingIcon = {
        Icon(
          imageVector = SignalIcons.ArrowDropDown.imageVector,
          contentDescription = null,
          modifier = Modifier.size(FilterChipDefaults.IconSize)
        )
      },
      colors = chipColors,
      border = null,
      modifier = Modifier.testTag(SearchFilterTestTags.CHIP_DATE)
    )

    if (!searchFilter.isEmpty) {
      AssistChip(
        onClick = onClearAllClick,
        label = {
          Text(
            text = stringResource(R.string.CollieSearch__clear_chip),
            maxLines = 1
          )
        },
        leadingIcon = {
          Icon(
            imageVector = SignalIcons.X.imageVector,
            contentDescription = null,
            modifier = Modifier.size(AssistChipDefaults.IconSize)
          )
        },
        colors = AssistChipDefaults.assistChipColors(
          containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
          labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
          leadingIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
        ),
        border = null,
        modifier = Modifier.testTag(SearchFilterTestTags.CHIP_CLEAR)
      )
    }
  }
}

@DayNightPreviews
@Composable
private fun SearchFilterChipBarEmptyPreview() {
  Previews.Preview {
    SearchFilterChipBar(
      searchFilter = SearchFilter.EMPTY,
      authorName = null,
      onSelectAuthorClick = {},
      onClearAuthorClick = {},
      onDateFilterClick = {},
      onClearAllClick = {}
    )
  }
}

@DayNightPreviews
@Composable
private fun SearchFilterChipBarActivePreview() {
  Previews.Preview {
    val (start, end) = CollieSearchFilterDates.computeQuickDateRange(CollieSearchFilterDates.QUICK_PRESET_LAST_7_DAYS)
    SearchFilterChipBar(
      searchFilter = SearchFilter(
        startDate = start,
        endDate = end,
        author = RecipientId.from(1)
      ),
      authorName = "Alice",
      onSelectAuthorClick = {},
      onClearAuthorClick = {},
      onDateFilterClick = {},
      onClearAllClick = {}
    )
  }
}
