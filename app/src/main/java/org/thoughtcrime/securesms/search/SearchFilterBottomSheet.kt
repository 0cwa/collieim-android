package org.thoughtcrime.securesms.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.bundleOf
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.setFragmentResult
import com.google.android.material.datepicker.CalendarConstraints
import com.google.android.material.datepicker.DateValidatorPointBackward
import com.google.android.material.datepicker.DateValidatorPointForward
import com.google.android.material.datepicker.MaterialDatePicker
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.BottomSheetUtil
import org.signal.core.ui.compose.BottomSheets
import org.signal.core.ui.compose.Buttons
import org.signal.core.ui.compose.ComposeBottomSheetDialogFragment
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.flags.CollieFlags
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.util.DateUtils
import java.util.Locale
import kotlin.time.Duration.Companion.days

/**
 * A bottom sheet that allows you to aly additional filters to message search.
 */
class SearchFilterBottomSheet : ComposeBottomSheetDialogFragment() {

  override val peekHeightPercentage: Float = 0.66f

  companion object {
    const val REQUEST_KEY = "search_filter_result"
    const val RESULT_ACTION = "action"
    const val RESULT_START_DATE = "start_date"
    const val RESULT_END_DATE = "end_date"
    const val RESULT_AUTHOR_ID = "author_id"

    const val ACTION_APPLY = "apply"
    const val ACTION_CLEAR = "clear"
    const val ACTION_SELECT_AUTHOR = "select_author"

    private const val ARG_START_DATE = "arg_start_date"
    private const val ARG_END_DATE = "arg_end_date"
    private const val ARG_AUTHOR_ID = "arg_author_id"
    private const val TAG_START_DATE_PICKER = "START_DATE_PICKER"
    private const val TAG_END_DATE_PICKER = "END_DATE_PICKER"

    @JvmStatic
    fun show(fragmentManager: FragmentManager, startDate: Long?, endDate: Long?, authorId: RecipientId?) {
      val fragment = SearchFilterBottomSheet().apply {
        arguments = bundleOf(
          ARG_START_DATE to (startDate ?: -1L),
          ARG_END_DATE to (endDate ?: -1L),
          ARG_AUTHOR_ID to authorId?.serialize()
        )
      }
      fragment.show(fragmentManager, BottomSheetUtil.STANDARD_BOTTOM_SHEET_FRAGMENT_TAG)
    }
  }

  @Composable
  override fun SheetContent() {
    val context = LocalContext.current
    val resources = LocalResources.current
    val args = requireArguments()
    val enhancedFilters = CollieFlags.searchFilterChips

    var startDate by rememberSaveable {
      val v = args.getLong(ARG_START_DATE, -1L)
      mutableStateOf(if (v == -1L) null else v)
    }
    var endDate by rememberSaveable {
      val v = args.getLong(ARG_END_DATE, -1L)
      mutableStateOf(if (v == -1L) null else v)
    }
    var authorIdRaw by rememberSaveable { mutableStateOf(args.getString(ARG_AUTHOR_ID)) }
    val authorId = remember(authorIdRaw) { authorIdRaw?.let { RecipientId.from(it.toLong()) } }

    val authorName = remember(authorId) {
      authorId?.let {
        Recipient.resolved(it).getDisplayName(context)
      }
    }

    val startDateText = remember(startDate) {
      startDate?.let { DateUtils.getDayPrecisionTimeString(context, Locale.getDefault(), it) }
        ?: resources.getString(R.string.SearchFilterBottomSheet__not_set)
    }

    val endDateText = remember(endDate) {
      endDate?.let { DateUtils.getDayPrecisionTimeString(context, Locale.getDefault(), it) }
        ?: resources.getString(R.string.SearchFilterBottomSheet__not_set)
    }

    val invalidRange = enhancedFilters && CollieSearchFilterDates.isDateRangeInvalid(startDate, endDate)
    val isLast7DaysSelected = enhancedFilters && CollieSearchFilterDates.isMatchingQuickDateRange(
      startDate = startDate,
      endDate = endDate,
      days = CollieSearchFilterDates.QUICK_PRESET_LAST_7_DAYS
    )
    val isLast30DaysSelected = enhancedFilters && CollieSearchFilterDates.isMatchingQuickDateRange(
      startDate = startDate,
      endDate = endDate,
      days = CollieSearchFilterDates.QUICK_PRESET_LAST_30_DAYS
    )

    if (enhancedFilters) {
      DisposableEffect(childFragmentManager) {
        val existingStart = childFragmentManager.findFragmentByTag(TAG_START_DATE_PICKER) as? MaterialDatePicker<*>
        val existingEnd = childFragmentManager.findFragmentByTag(TAG_END_DATE_PICKER) as? MaterialDatePicker<*>
        existingStart?.clearOnPositiveButtonClickListeners()
        existingStart?.clearOnDismissListeners()
        existingStart?.addOnPositiveButtonClickListener { selection ->
          (selection as? Long)?.let { startDate = CollieSearchFilterDates.utcMidnightToLocalStartMillis(it) }
        }
        existingEnd?.clearOnPositiveButtonClickListeners()
        existingEnd?.clearOnDismissListeners()
        existingEnd?.addOnPositiveButtonClickListener { selection ->
          (selection as? Long)?.let { endDate = CollieSearchFilterDates.utcMidnightToLocalEndMillis(it) }
        }
        onDispose {
          existingStart?.clearOnPositiveButtonClickListeners()
          existingStart?.clearOnDismissListeners()
          existingEnd?.clearOnPositiveButtonClickListeners()
          existingEnd?.clearOnDismissListeners()
        }
      }
    }

    SearchFilterSheetContent(
      startDateText = startDateText,
      endDateText = endDateText,
      authorName = authorName ?: stringResource(R.string.SearchFilterBottomSheet__anyone),
      enhancedFilters = enhancedFilters,
      isLast7DaysSelected = isLast7DaysSelected,
      isLast30DaysSelected = isLast30DaysSelected,
      isDateRangeInvalid = invalidRange,
      onQuickPresetClick = { days ->
        val (presetStart, presetEnd) = CollieSearchFilterDates.computeQuickDateRange(days)
        startDate = presetStart
        endDate = presetEnd
      },
      onStartDateClick = {
        if (enhancedFilters) {
          if (childFragmentManager.findFragmentByTag(TAG_START_DATE_PICKER) != null) {
            return@SearchFilterSheetContent
          }
          val todayUtc = MaterialDatePicker.todayInUtcMilliseconds()
          val maxUtc = endDate?.let { CollieSearchFilterDates.localTimestampToUtcMidnight(it) }
          val openAtUtc = CollieSearchFilterDates.computePickerOpenAt(
            selectedLocalMillis = startDate,
            minUtc = null,
            maxUtc = maxUtc,
            todayUtc = todayUtc
          )
          val constraintsBuilder = CalendarConstraints.Builder().setOpenAt(openAtUtc)
          if (maxUtc != null) {
            constraintsBuilder
              .setEnd(maxUtc)
              .setValidator(DateValidatorPointBackward.before(maxUtc))
          }

          val datePicker = MaterialDatePicker.Builder.datePicker()
            .setTitleText(resources.getString(R.string.SearchFilterBottomSheet__select_date))
            .setCalendarConstraints(constraintsBuilder.build())
            .apply {
              startDate?.let {
                val selectedUtc = CollieSearchFilterDates.localTimestampToUtcMidnight(it)
                if (maxUtc == null || selectedUtc <= maxUtc) {
                  setSelection(selectedUtc)
                }
              }
            }
            .build()

          datePicker.addOnPositiveButtonClickListener { selection ->
            startDate = CollieSearchFilterDates.utcMidnightToLocalStartMillis(selection)
          }
          datePicker.addOnDismissListener {
            datePicker.clearOnPositiveButtonClickListeners()
            datePicker.clearOnDismissListeners()
          }
          datePicker.show(childFragmentManager, TAG_START_DATE_PICKER)
        } else {
          val datePicker = MaterialDatePicker.Builder.datePicker()
            .setTitleText(resources.getString(R.string.SearchFilterBottomSheet__select_date))
            .apply {
              startDate?.let { setSelection(it) }
            }
            .build()

          datePicker.addOnPositiveButtonClickListener { selection ->
            startDate = selection
          }
          datePicker.show(childFragmentManager, TAG_START_DATE_PICKER)
        }
      },
      onClearStartDateClick = if (enhancedFilters && startDate != null) {
        { startDate = null }
      } else {
        null
      },
      onEndDateClick = {
        if (enhancedFilters) {
          if (childFragmentManager.findFragmentByTag(TAG_END_DATE_PICKER) != null) {
            return@SearchFilterSheetContent
          }
          val todayUtc = MaterialDatePicker.todayInUtcMilliseconds()
          val minUtc = startDate?.let { CollieSearchFilterDates.localTimestampToUtcMidnight(it) }
          val openAtUtc = CollieSearchFilterDates.computePickerOpenAt(
            selectedLocalMillis = endDate,
            minUtc = minUtc,
            maxUtc = null,
            todayUtc = todayUtc
          )
          val constraintsBuilder = CalendarConstraints.Builder().setOpenAt(openAtUtc)
          if (minUtc != null) {
            constraintsBuilder
              .setStart(minUtc)
              .setValidator(DateValidatorPointForward.from(minUtc))
          }

          val datePicker = MaterialDatePicker.Builder.datePicker()
            .setTitleText(resources.getString(R.string.SearchFilterBottomSheet__select_date))
            .setCalendarConstraints(constraintsBuilder.build())
            .apply {
              endDate?.let {
                val selectedUtc = CollieSearchFilterDates.localTimestampToUtcMidnight(it)
                if (minUtc == null || selectedUtc >= minUtc) {
                  setSelection(selectedUtc)
                }
              }
            }
            .build()

          datePicker.addOnPositiveButtonClickListener { selection ->
            endDate = CollieSearchFilterDates.utcMidnightToLocalEndMillis(selection)
          }
          datePicker.addOnDismissListener {
            datePicker.clearOnPositiveButtonClickListeners()
            datePicker.clearOnDismissListeners()
          }
          datePicker.show(childFragmentManager, TAG_END_DATE_PICKER)
        } else {
          val datePicker = MaterialDatePicker.Builder.datePicker()
            .setTitleText(resources.getString(R.string.SearchFilterBottomSheet__select_date))
            .apply {
              endDate?.let { setSelection(it) }
            }
            .build()

          datePicker.addOnPositiveButtonClickListener { selection ->
            // Set to end of the selected day
            endDate = selection + 1.days.inWholeMilliseconds - 1
          }
          datePicker.show(childFragmentManager, TAG_END_DATE_PICKER)
        }
      },
      onClearEndDateClick = if (enhancedFilters && endDate != null) {
        { endDate = null }
      } else {
        null
      },
      onAuthorClick = {
        setFragmentResult(
          REQUEST_KEY,
          bundleOf(
            RESULT_ACTION to ACTION_SELECT_AUTHOR,
            RESULT_START_DATE to (startDate ?: -1L),
            RESULT_END_DATE to (endDate ?: -1L),
            RESULT_AUTHOR_ID to authorId?.serialize()
          )
        )
        dismissAllowingStateLoss()
      },
      onClearAuthorClick = if (enhancedFilters && authorId != null) {
        { authorIdRaw = null }
      } else {
        null
      },
      onApplyClick = {
        if (invalidRange) {
          return@SearchFilterSheetContent
        }
        setFragmentResult(
          REQUEST_KEY,
          bundleOf(
            RESULT_ACTION to ACTION_APPLY,
            RESULT_START_DATE to (startDate ?: -1L),
            RESULT_END_DATE to (endDate ?: -1L),
            RESULT_AUTHOR_ID to authorId?.serialize()
          )
        )
        dismissAllowingStateLoss()
      },
      onClearClick = {
        setFragmentResult(
          REQUEST_KEY,
          bundleOf(
            RESULT_ACTION to ACTION_CLEAR
          )
        )
        dismissAllowingStateLoss()
      }
    )
  }
}

@Composable
private fun SearchFilterSheetContent(
  startDateText: String,
  endDateText: String,
  authorName: String,
  enhancedFilters: Boolean,
  isLast7DaysSelected: Boolean,
  isLast30DaysSelected: Boolean,
  isDateRangeInvalid: Boolean,
  onQuickPresetClick: (Int) -> Unit,
  onStartDateClick: () -> Unit,
  onClearStartDateClick: (() -> Unit)?,
  onEndDateClick: () -> Unit,
  onClearEndDateClick: (() -> Unit)?,
  onAuthorClick: () -> Unit,
  onClearAuthorClick: (() -> Unit)?,
  onApplyClick: () -> Unit,
  onClearClick: () -> Unit
) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    modifier = Modifier.fillMaxWidth()
  ) {
    BottomSheets.Handle()

    Text(
      text = stringResource(R.string.SearchFilterBottomSheet__filter_search),
      style = MaterialTheme.typography.titleLarge,
      modifier = Modifier.padding(top = 18.dp, bottom = if (enhancedFilters) 16.dp else 24.dp)
    )

    if (enhancedFilters) {
      val presetColors = FilterChipDefaults.filterChipColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
      )

      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 24.dp, vertical = 4.dp)
      ) {
        FilterChip(
          selected = isLast7DaysSelected,
          onClick = { onQuickPresetClick(CollieSearchFilterDates.QUICK_PRESET_LAST_7_DAYS) },
          label = {
            Text(
              text = stringResource(R.string.CollieSearch__date_last_7_days),
              maxLines = 1
            )
          },
          colors = presetColors,
          border = null,
          modifier = Modifier.testTag(SearchFilterTestTags.PRESET_7D)
        )

        FilterChip(
          selected = isLast30DaysSelected,
          onClick = { onQuickPresetClick(CollieSearchFilterDates.QUICK_PRESET_LAST_30_DAYS) },
          label = {
            Text(
              text = stringResource(R.string.CollieSearch__date_last_30_days),
              maxLines = 1
            )
          },
          colors = presetColors,
          border = null,
          modifier = Modifier.testTag(SearchFilterTestTags.PRESET_30D)
        )
      }
    }

    FilterRow(
      label = stringResource(R.string.SearchFilterBottomSheet__start_date),
      value = startDateText,
      onClick = onStartDateClick,
      onClearClick = onClearStartDateClick,
      clearContentDescription = if (enhancedFilters) stringResource(R.string.CollieSearch__clear_start_date) else null,
      clearTestTag = SearchFilterTestTags.CLEAR_START_DATE
    )

    FilterRow(
      label = stringResource(R.string.SearchFilterBottomSheet__end_date),
      value = endDateText,
      onClick = onEndDateClick,
      onClearClick = onClearEndDateClick,
      clearContentDescription = if (enhancedFilters) stringResource(R.string.CollieSearch__clear_end_date) else null,
      clearTestTag = SearchFilterTestTags.CLEAR_END_DATE
    )

    if (enhancedFilters && isDateRangeInvalid) {
      Text(
        text = stringResource(R.string.CollieSearch__date_range_invalid),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 24.dp, vertical = 4.dp)
          .semantics { liveRegion = LiveRegionMode.Polite }
          .testTag(SearchFilterTestTags.DATE_ERROR)
      )
    }

    FilterRow(
      label = stringResource(R.string.SearchFilterBottomSheet__author),
      value = authorName,
      onClick = onAuthorClick,
      onClearClick = onClearAuthorClick,
      clearContentDescription = if (enhancedFilters) stringResource(R.string.CollieSearch__clear_author) else null,
      clearTestTag = SearchFilterTestTags.CLEAR_AUTHOR
    )

    Row(
      horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = 18.dp, end = 18.dp, top = 24.dp, bottom = 24.dp)
    ) {
      Buttons.MediumTonal(
        onClick = onClearClick,
        modifier = Modifier.testTag(SearchFilterTestTags.SHEET_CLEAR_BUTTON)
      ) {
        Text(stringResource(R.string.SearchFilterBottomSheet__clear))
      }

      Buttons.MediumTonal(
        onClick = onApplyClick,
        enabled = !isDateRangeInvalid,
        modifier = Modifier.testTag(SearchFilterTestTags.SHEET_APPLY_BUTTON)
      ) {
        Text(stringResource(R.string.SearchFilterBottomSheet__apply))
      }
    }
  }
}

@Composable
private fun FilterRow(
  label: String,
  value: String,
  onClick: () -> Unit,
  onClearClick: (() -> Unit)? = null,
  clearContentDescription: String? = null,
  clearTestTag: String? = null
) {
  Row(
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .padding(horizontal = 24.dp, vertical = if (onClearClick != null) 4.dp else 16.dp)
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodyLarge
    )
    Row(
      horizontalArrangement = Arrangement.End,
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.weight(1f)
    ) {
      Text(
        text = value,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f, fill = false)
      )
      if (onClearClick != null && clearContentDescription != null) {
        IconButton(
          onClick = onClearClick,
          modifier = Modifier
            .padding(start = 4.dp)
            .then(if (clearTestTag != null) Modifier.testTag(clearTestTag) else Modifier)
        ) {
          Icon(
            imageVector = ImageVector.vectorResource(R.drawable.ic_x_20),
            contentDescription = clearContentDescription,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
          )
        }
      }
      Icon(
        imageVector = ImageVector.vectorResource(R.drawable.ic_expand_down_24),
        contentDescription = null,
        modifier = Modifier
          .padding(start = if (onClearClick != null) 0.dp else 8.dp)
          .size(24.dp)
      )
    }
  }
}
