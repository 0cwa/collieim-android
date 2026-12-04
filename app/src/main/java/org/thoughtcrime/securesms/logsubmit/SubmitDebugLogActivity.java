package org.thoughtcrime.securesms.logsubmit;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.text.Html;
import android.text.method.LinkMovementMethod;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.webkit.WebView;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.ActivityCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.signal.core.util.ThreadUtil;
import org.signal.debuglogsviewer.DebugLogsViewer;
import org.thoughtcrime.securesms.BaseActivity;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.components.ConversationSearchBottomBar;
import org.thoughtcrime.securesms.components.ProgressCard;
import org.thoughtcrime.securesms.components.SearchView;
import org.thoughtcrime.securesms.util.BackupUtil;
import org.thoughtcrime.securesms.util.DynamicTheme;
import org.signal.core.ui.util.ThemeUtil;
import org.thoughtcrime.securesms.util.views.CircularProgressMaterialButton;

import java.io.File;
import java.io.IOException;
import org.thoughtcrime.securesms.util.FileProviderUtil;

import java.util.ArrayList;
import java.util.List;

import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

@SuppressLint("BaseActivitySubclass")
public class SubmitDebugLogActivity extends BaseActivity {

  private static final int CODE_SAVE = 24601;

  public static final String ARG_VIEW_ONLY = "args.view_only";

  private WebView                 logWebView;
  private SubmitDebugLogViewModel viewModel;

  private View                           warningBanner;
  private CircularProgressMaterialButton submitButton;
  private CircularProgressMaterialButton shareButton;
  private ConversationSearchBottomBar    searchNav;
  private View                           scrollToBottomButton;
  private View                           scrollToTopButton;
  private ProgressCard                   progressCard;

  private MenuItem searchMenuItem;
  private MenuItem saveMenuItem;

  private ImageButton filterButton;
  private ImageButton caseSensitiveButton;
  private TextView    searchPosition;
  private ImageButton searchUpButton;
  private ImageButton searchDownButton;

  private TextView uncaughtButton;
  private TextView verboseButton;
  private TextView debugButton;
  private TextView infoButton;
  private TextView warningButton;
  private TextView errorButton;

  private boolean isCaseSensitive;
  private boolean isFiltered;
  private boolean isUncaught;
  private boolean isVerbose;
  private boolean isDebug;
  private boolean isInfo;
  private boolean isWarning;
  private boolean isError;

  private final DynamicTheme        dynamicTheme = new DynamicTheme();
  private final CompositeDisposable disposables  = new CompositeDisposable();

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    dynamicTheme.onCreate(this);
    setContentView(R.layout.submit_debug_log_activity);
    getSupportActionBar().setDisplayHomeAsUpEnabled(true);
    getSupportActionBar().setTitle(org.signal.appsettings.R.string.HelpSettingsFragment__debug_log);

    // Insets are re-dispatched by appcompat's ActionBarOverlayLayout with the action bar height folded into the top inset.
    ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, insets) -> {
      Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
      v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
      return WindowInsetsCompat.CONSUMED;
    });

    this.viewModel = new ViewModelProvider(this, new SubmitDebugLogViewModel.Factory()).get(SubmitDebugLogViewModel.class);
    getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
      @Override
      public void handleOnBackPressed() {
        final Intent nextIntent = getIntent().getParcelableExtra("next_intent");
        if (nextIntent != null) {
          startActivity(nextIntent);
        }
        finish();
      }
    });

    initView();
    initViewModel();
  }

  @Override
  protected void onResume() {
    super.onResume();
    dynamicTheme.onResume(this);
  }

  @Override
  public boolean useScreenLock() {
    return false;
  }

  @Override
  public boolean onCreateOptionsMenu(Menu menu) {
    getMenuInflater().inflate(R.menu.submit_debug_log_normal, menu);

    this.searchMenuItem = menu.findItem(R.id.menu_search);
    this.saveMenuItem   = menu.findItem(R.id.menu_save);

    this.searchNav           = findViewById(R.id.debug_log_search_nav);
    this.filterButton        = findViewById(R.id.debug_log_filter);
    this.caseSensitiveButton = findViewById(R.id.case_sensitive_button);
    this.searchPosition      = findViewById(R.id.debug_log_search_position);
    this.searchUpButton      = findViewById(R.id.debug_log_search_up);
    this.searchDownButton    = findViewById(R.id.debug_log_search_down);

    this.uncaughtButton = findViewById(R.id.debug_log_signalUncaughtException);
    this.verboseButton  = findViewById(R.id.debug_log_verbose);
    this.debugButton    = findViewById(R.id.debug_log_debug);
    this.infoButton     = findViewById(R.id.debug_log_info);
    this.warningButton  = findViewById(R.id.debug_log_warning);
    this.errorButton    = findViewById(R.id.debug_log_error);

    searchUpButton.setOnClickListener(v -> {
      DebugLogsViewer.onSearchUp(logWebView);
      DebugLogsViewer.getSearchPosition(logWebView, position -> searchPosition.setText(position));
    });

    searchDownButton.setOnClickListener(v -> {
      DebugLogsViewer.onSearchDown(logWebView);
      DebugLogsViewer.getSearchPosition(logWebView, position -> searchPosition.setText(position));
    });

    caseSensitiveButton.setOnClickListener(v -> {
      DebugLogsViewer.onToggleCaseSensitive(logWebView);
      DebugLogsViewer.getSearchPosition(logWebView, position -> searchPosition.setText(position));
      isCaseSensitive = !isCaseSensitive;

      int backgroundColor = isCaseSensitive ? R.drawable.circle_tint_darker : R.drawable.circle_touch_highlight_background;
      caseSensitiveButton.setBackground(getResources().getDrawable(backgroundColor));
    });

    filterButton.setOnClickListener(v -> {
      isFiltered = !isFiltered;
      if (isFiltered) {
        DebugLogsViewer.onFilter(logWebView);
        searchPosition.setVisibility(View.GONE);
        searchUpButton.setVisibility(View.GONE);
        searchDownButton.setVisibility(View.GONE);
        filterButton.setBackground(getResources().getDrawable(R.drawable.circle_tint_darker));
      } else {
        DebugLogsViewer.onFilterClose(logWebView);
        searchPosition.setVisibility(View.VISIBLE);
        searchUpButton.setVisibility(View.VISIBLE);
        searchDownButton.setVisibility(View.VISIBLE);
        DebugLogsViewer.getSearchPosition(logWebView, position -> searchPosition.setText(position));
        DebugLogsViewer.scrollToTop(logWebView);
        filterButton.setBackground(getResources().getDrawable(R.drawable.circle_touch_highlight_background));
      }
    });

    SearchView searchView = (SearchView) searchMenuItem.getActionView();
    SearchView.OnQueryTextListener queryListener = new SearchView.OnQueryTextListener() {
      @Override
      public boolean onQueryTextSubmit(String query) {
        return true;
      }

      @Override
      public boolean onQueryTextChange(String query) {
        DebugLogsViewer.onSearchInput(logWebView, query);
        if (isFiltered) {
          DebugLogsViewer.onFilter(logWebView);
        } else {
          DebugLogsViewer.onSearch(logWebView);
          DebugLogsViewer.getSearchPosition(logWebView, position -> searchPosition.setText(position));
        }
        return true;
      }
    };

    searchMenuItem.setOnActionExpandListener(new MenuItem.OnActionExpandListener() {
      @Override
      public boolean onMenuItemActionExpand(MenuItem item) {
        searchNav.setVisibility(View.VISIBLE);
        submitButton.setVisibility(View.GONE);
        shareButton.setVisibility(View.GONE);
        searchView.setOnQueryTextListener(queryListener);
        return true;
      }

      @Override
      public boolean onMenuItemActionCollapse(MenuItem item) {
        onFilterLevelClose();
        searchNav.setVisibility(View.GONE);
        submitButton.setVisibility(View.VISIBLE);
        if (!getIntent().getBooleanExtra(ARG_VIEW_ONLY, false)) shareButton.setVisibility(View.VISIBLE);
        DebugLogsViewer.onSearchClose(logWebView);
        DebugLogsViewer.onFilterClose(logWebView);
        DebugLogsViewer.getSearchPosition(logWebView, position -> searchPosition.setText(position));
        searchView.setOnQueryTextListener(null);
        return true;
      }
    });

    verboseButton.setOnClickListener(v -> {
      isVerbose = !isVerbose;
      onFilterLevel(v, isVerbose);
    });

    debugButton.setOnClickListener(v -> {
      isDebug = !isDebug;
      onFilterLevel(v, isDebug);
    });

    infoButton.setOnClickListener(v -> {
      isInfo = !isInfo;
      onFilterLevel(v, isInfo);
    });

    warningButton.setOnClickListener(v -> {
      isWarning = !isWarning;
      onFilterLevel(v, isWarning);
    });

    errorButton.setOnClickListener(v -> {
      isError = !isError;
      onFilterLevel(v, isError);
    });

    uncaughtButton.setOnClickListener(v -> {
      isUncaught = !isUncaught;
      onFilterLevel(v, isUncaught);
    });

    if (viewModel.getMode().getValue() != null) {
      presentMode(viewModel.getMode().getValue());
    }

    return true;
  }

  private void onFilterLevel(View view, boolean isChecked) {
    view.setBackgroundTintList(ColorStateList.valueOf(ThemeUtil.getThemedColor(this, (isChecked) ? R.color.transparent_black_25 : R.attr.signal_background_secondary)));

    List<String> selectedLevels = new ArrayList<>();

    if (isVerbose) selectedLevels.add("\" V \"");
    if (isDebug) selectedLevels.add("\" D \"");
    if (isInfo) selectedLevels.add("\" I \"");
    if (isWarning) selectedLevels.add("\" W \"");
    if (isError) selectedLevels.add("\" E \"");
    if (isUncaught) selectedLevels.add("\" SignalUncaughtException:\"");

    DebugLogsViewer.onFilterLevel(logWebView, "[" + String.join(",", selectedLevels) + "]");
    DebugLogsViewer.getSearchPosition(logWebView, position -> searchPosition.setText(position));
  }

  private void onFilterLevelClose() {
    isVerbose  = false;
    isDebug    = false;
    isInfo     = false;
    isWarning  = false;
    isError    = false;
    isUncaught = false;

    int backgroundColor = ThemeUtil.getThemedColor(this, R.attr.signal_text_secondary);

    verboseButton.setBackgroundTintList(ColorStateList.valueOf(backgroundColor));
    debugButton.setBackgroundTintList(ColorStateList.valueOf(backgroundColor));
    infoButton.setBackgroundTintList(ColorStateList.valueOf(backgroundColor));
    warningButton.setBackgroundTintList(ColorStateList.valueOf(backgroundColor));
    errorButton.setBackgroundTintList(ColorStateList.valueOf(backgroundColor));
    uncaughtButton.setBackgroundTintList(ColorStateList.valueOf(backgroundColor));

    DebugLogsViewer.onFilterLevel(logWebView, "[]");
  }

  @Override
  public boolean onOptionsItemSelected(MenuItem item) {
    super.onOptionsItemSelected(item);

    if (item.getItemId() == android.R.id.home) {
      getOnBackPressedDispatcher().onBackPressed();
      return true;
    } else if (item.getItemId() == R.id.menu_save) {
      onSaveClicked();
    }

    return false;
  }

  private void onSaveClicked() {
    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.setType("application/zip");
    intent.putExtra(Intent.EXTRA_TITLE, BackupUtil.getBackupFilenamePrefix() + "-log-" + System.currentTimeMillis() + ".zip");

    startActivityForResult(intent, CODE_SAVE);
  }

  private void onShareClicked() {
    try {
      File directory = new File(getCacheDir(), "debug-log-shares");
      if (!directory.exists() && !directory.mkdirs()) throw new IOException("Cannot create share directory");
      File[] oldFiles = directory.listFiles();
      if (oldFiles != null) {
        for (File oldFile : oldFiles) {
          if (oldFile.lastModified() < System.currentTimeMillis() - 24 * 60 * 60 * 1000L) oldFile.delete();
        }
      }
      File file = File.createTempFile("debug-log-", ".zip", directory);
      Uri uri = FileProviderUtil.getUriFor(this, file);
      shareButton.setEnabled(false);
      new SubmitDebugLogRepository().writeLogToDisk(uri, viewModel.getFirstViewTime(), success -> runOnUiThread(() -> {
        shareButton.setEnabled(true);
        if (success) {
          Intent intent = new Intent(Intent.ACTION_SEND).setType("application/zip")
              .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
          startActivity(Intent.createChooser(intent, getString(R.string.SubmitDebugLogActivity_share)));
        } else {
          file.delete();
          Toast.makeText(this, R.string.SubmitDebugLogActivity_failed_to_save, Toast.LENGTH_SHORT).show();
        }
      }));
    } catch (IOException e) {
      Toast.makeText(this, R.string.SubmitDebugLogActivity_failed_to_save, Toast.LENGTH_SHORT).show();
    }
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
    super.onActivityResult(requestCode, resultCode, data);

    if (requestCode == CODE_SAVE && resultCode == Activity.RESULT_OK) {
      Uri uri = data != null ? data.getData() : null;
      viewModel.onDiskSaveLocationReady(uri);
      if (progressCard != null) {
        progressCard.setVisibility(View.VISIBLE);
      }
    }
  }

  private void initView() {
    this.logWebView           = findViewById(R.id.debug_log_lines);
    this.warningBanner        = findViewById(R.id.debug_log_warning_banner);
    this.submitButton         = findViewById(R.id.debug_log_submit_button);
    this.shareButton          = findViewById(R.id.debug_log_share_button);
    TextView helper = findViewById(R.id.debug_log_warning_banner);
    helper.setText(Html.fromHtml(getString(R.string.collie_debug_log_helper), Html.FROM_HTML_MODE_COMPACT));
    helper.setMovementMethod(LinkMovementMethod.getInstance());
    this.scrollToBottomButton = findViewById(R.id.debug_log_scroll_to_bottom);
    this.scrollToTopButton    = findViewById(R.id.debug_log_scroll_to_top);
    this.progressCard         = findViewById(R.id.debug_log_progress_card);

    DebugLogsViewer.initWebView(logWebView, this, () -> {
      logWebView.animate().alpha(1f).setDuration(250).start();
      subscribeToLogLines();
    });

    boolean isViewOnly = getIntent().getBooleanExtra(ARG_VIEW_ONLY, false);
    if (isViewOnly) {
      submitButton.setText(R.string.SubmitDebugLogActivity_close);
      submitButton.setOnClickListener(v -> ActivityCompat.finishAfterTransition(this));
    } else {
      submitButton.setText(R.string.SubmitDebugLogActivity_save);
      submitButton.setOnClickListener(v -> onSaveClicked());
      shareButton.setOnClickListener(v -> onShareClicked());
    }

    scrollToTopButton.setOnClickListener(v -> DebugLogsViewer.scrollToTop(logWebView));
    scrollToBottomButton.setOnClickListener(v -> DebugLogsViewer.scrollToBottom(logWebView));

    this.progressCard.setVisibility(View.VISIBLE);
  }

  private void initViewModel() {
    viewModel.getMode().observe(this, this::presentMode);
    viewModel.getEvents().observe(this, this::presentEvents);
    viewModel.getSlowPrefixWarning().observe(this, this::presentSlowPrefixWarning);
  }

  private void presentSlowPrefixWarning(@NonNull Long durationMillis) {
    int durationSeconds = (int) Math.round(durationMillis / 1000.0);
    new MaterialAlertDialogBuilder(this)
        .setTitle(R.string.SubmitDebugLogActivity_slow_log_title)
        .setMessage(getString(R.string.SubmitDebugLogActivity_slow_log_message, durationSeconds))
        .setPositiveButton(android.R.string.ok, null)
        .show();
  }

  private void subscribeToLogLines() {
    Disposable disposable = viewModel.getLogLinesObservable()
                                     .observeOn(Schedulers.io())
                                     .subscribe(this::appendLines, throwable -> {
                                       // Handle error
                                       ThreadUtil.runOnMain(() -> {
                                         this.progressCard.setVisibility(View.GONE);
                                       });
                                     });
    disposables.add(disposable);
  }

  private void appendLines(@NonNull List<String> lines) {
    ThreadUtil.runOnMain(() -> {
      warningBanner.setVisibility(View.VISIBLE);
      submitButton.setVisibility(View.VISIBLE);
      if (!getIntent().getBooleanExtra(ARG_VIEW_ONLY, false)) shareButton.setVisibility(View.VISIBLE);
    });

    StringBuilder lineBuilder = new StringBuilder();

    for (String line : lines) {
      lineBuilder.append(line).append("\n");
    }

    DebugLogsViewer.appendLines(logWebView, lineBuilder.toString());
  }

  private void presentMode(@NonNull SubmitDebugLogViewModel.Mode mode) {
    if (searchMenuItem == null || saveMenuItem == null) {
      return;
    }

    switch (mode) {
      case LOADING:
        searchNav.setVisibility(View.GONE);
        saveMenuItem.setVisible(false);
        searchMenuItem.setVisible(false);
        progressCard.setVisibility(View.VISIBLE);
        submitButton.setEnabled(false);
        shareButton.setEnabled(false);
        logWebView.setAlpha(0.25f);
        break;
      case NORMAL:
        searchNav.setVisibility(View.GONE);
        saveMenuItem.setVisible(true);
        searchMenuItem.setVisible(true);
        progressCard.setVisibility(View.GONE);
        submitButton.setEnabled(true);
        shareButton.setEnabled(true);
        logWebView.setAlpha(1f);
        break;

    }
  }

  private void presentEvents(@NonNull SubmitDebugLogViewModel.Event event) {
    switch (event) {
      case FILE_SAVE_SUCCESS:
        Toast.makeText(this, R.string.SubmitDebugLogActivity_save_complete, Toast.LENGTH_SHORT).show();
        if (progressCard != null) {
          progressCard.setVisibility(View.GONE);
        }
        break;
      case FILE_SAVE_ERROR:
        if (progressCard != null) progressCard.setVisibility(View.GONE);
        Toast.makeText(this, R.string.SubmitDebugLogActivity_failed_to_save, Toast.LENGTH_SHORT).show();
        break;
    }
  }

  @Override
  protected void onDestroy() {
    super.onDestroy();
    disposables.dispose();
  }
}
