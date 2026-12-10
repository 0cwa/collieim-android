package org.thoughtcrime.securesms.verify

import android.content.DialogInterface
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import org.signal.core.ui.BottomSheetUtil
import org.signal.core.ui.compose.BottomSheets
import org.signal.core.ui.compose.Buttons
import org.signal.core.ui.compose.ComposeBottomSheetDialogFragment
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Previews
import org.signal.core.ui.compose.horizontalGutters
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.logsubmit.CollieDebugLogSupport
import org.signal.core.ui.R as CoreUiR

/**
 * Sheet to guide the user to their local debug log or Collie support when self key transparency fails.
 */
class SelfVerificationFailureSheet : ComposeBottomSheetDialogFragment() {

  override val peekHeightPercentage: Float = 0.75f

  companion object {

    private val TAG = Log.tag(SelfVerificationFailureSheet::class.java)

    @JvmStatic
    fun show(fragmentManager: FragmentManager) {
      Log.i(TAG, "Showing key transparency verification failure sheet")
      SignalStore.misc.hasSeenKeyTransparencyFailure = true
      SelfVerificationFailureSheet().show(fragmentManager, BottomSheetUtil.STANDARD_BOTTOM_SHEET_FRAGMENT_TAG)
    }
  }

  override fun onDismiss(dialog: DialogInterface) {
    super.onDismiss(dialog)
  }

  @Composable
  override fun SheetContent() {
    val context = LocalContext.current

    VerifyFailureSheet(
      onOpenDebugLog = {
        CollieDebugLogSupport.openDebugLogActivity(context)
        dismissAllowingStateLoss()
      },
      onOpenSupport = {
        if (!CollieDebugLogSupport.openCollieSupport(context)) {
          Toast.makeText(context, R.string.CollieDebugLog__error_no_browser, Toast.LENGTH_SHORT).show()
        }
        dismissAllowingStateLoss()
      },
      onDismiss = {
        dismissAllowingStateLoss()
      }
    )
  }
}

@Composable
fun VerifyFailureSheet(
  onOpenDebugLog: () -> Unit = {},
  onOpenSupport: () -> Unit = {},
  onDismiss: () -> Unit = {}
) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    modifier = Modifier
      .fillMaxWidth()
      .horizontalGutters()
  ) {
    BottomSheets.Handle()
    Icon(
      imageVector = ImageVector.vectorResource(CoreUiR.drawable.symbol_error_circle_24),
      contentDescription = null,
      tint = Color(0xFFC88600),
      modifier = Modifier
        .padding(top = 24.dp, bottom = 8.dp)
        .size(66.dp)
        .background(color = Color(0xFFF9E4B6), shape = CircleShape)
        .padding(12.dp)
    )

    Text(
      text = stringResource(R.string.CollieDebugLog__self_verification_title),
      style = MaterialTheme.typography.headlineSmall,
      textAlign = TextAlign.Center,
      modifier = Modifier.padding(vertical = 12.dp),
      color = MaterialTheme.colorScheme.onSurface
    )

    Text(
      text = stringResource(R.string.CollieDebugLog__self_verification_body),
      textAlign = TextAlign.Center,
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    Column(
      verticalArrangement = Arrangement.spacedBy(8.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      modifier = Modifier
        .fillMaxWidth()
        .padding(top = 32.dp, bottom = 24.dp)
    ) {
      Buttons.LargeTonal(
        onClick = onOpenDebugLog,
        modifier = Modifier.fillMaxWidth()
      ) {
        Text(stringResource(id = R.string.CollieDebugLog__open_debug_log))
      }

      Buttons.LargeTonal(
        onClick = onOpenSupport,
        modifier = Modifier.fillMaxWidth()
      ) {
        Text(stringResource(id = R.string.CollieDebugLog__open_support))
      }

      TextButton(
        onClick = onDismiss,
        modifier = Modifier.fillMaxWidth()
      ) {
        Text(stringResource(id = R.string.CollieDebugLog__no_thanks))
      }
    }
  }
}

@DayNightPreviews
@Composable
fun VerifyFailureSheetPreview() {
  Previews.BottomSheetContentPreview {
    VerifyFailureSheet()
  }
}
