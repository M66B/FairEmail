package eu.faircode.email;

/*
    This file is part of FairEmail.

    FairEmail is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    FairEmail is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with FairEmail.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2018-2026 by Marcel Bokhorst (M66B)
*/

import android.app.DatePickerDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.DatePicker;
import android.widget.ImageButton;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.constraintlayout.widget.Group;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.lifecycle.Observer;
import androidx.preference.PreferenceManager;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Calendar;
import java.util.List;
import java.util.Objects;

public class FragmentDialogSearch extends FragmentDialogBase {
    private ExecutorService suggestionExecutor;
    private final AtomicInteger suggestionGeneration = new AtomicInteger();
    private Handler suggestionHandler;
    private Runnable pendingSuggestionQuery;

    private static final int MAX_SUGGESTIONS = 3;
    private static final int RECENTLY_TOUCHED = 7 * 24; // hours

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        final Bundle args = getArguments();
        final long account = args.getLong("account", -1);
        final long folder = args.getLong("folder", -1);
        final String type = args.getString("type");

        final BoundaryCallbackMessages.SearchCriteria criteria = (BoundaryCallbackMessages.SearchCriteria) args.getSerializable("criteria");
        final boolean server = args.getBoolean("server");

        final Context context = getContext();
        final boolean pro = ActivityBilling.isPro(context);

        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        final boolean fts = prefs.getBoolean("fts", false);
        final boolean last_fts = prefs.getBoolean("last_fts", true);
        final boolean last_search_senders = prefs.getBoolean("last_search_senders", true);
        final boolean last_search_recipients = prefs.getBoolean("last_search_recipients", true);
        final boolean last_search_subject = prefs.getBoolean("last_search_subject", true);
        final boolean last_search_keywords = prefs.getBoolean("last_search_keywords", false);
        final boolean last_search_message = prefs.getBoolean("last_search_message", true);
        final boolean last_search_notes = prefs.getBoolean("last_search_notes", true);
        final boolean last_search_filenames = prefs.getBoolean("last_search_filenames", false);
        final boolean last_search_trash = prefs.getBoolean("last_search_trash", true);
        final boolean last_search_junk = prefs.getBoolean("last_search_junk", true);
        final boolean last_search_device = prefs.getBoolean("last_search_device", true);

        final View dview = LayoutInflater.from(context).inflate(R.layout.dialog_search, null);

        final TextViewSearchAction etQuery = dview.findViewById(R.id.etQuery);
        final Button btnSearch1 = dview.findViewById(R.id.btnSearch1);
        final Button btnSearch2 = dview.findViewById(R.id.btnSearch2);
        final Button btnSearch3 = dview.findViewById(R.id.btnSearch3);
        final ImageButton ibResetSearches = dview.findViewById(R.id.ibResetSearches);

        final ImageButton ibInfo = dview.findViewById(R.id.ibInfo);
        final ImageButton ibFlagged = dview.findViewById(R.id.ibFlagged);
        final ImageButton ibUnseen = dview.findViewById(R.id.ibUnseen);
        final ImageButton ibHidden = dview.findViewById(R.id.ibHidden);
        final ImageButton ibInvite = dview.findViewById(R.id.ibInvite);
        final ImageButton ibAttachment = dview.findViewById(R.id.ibAttachment);
        final ImageButton ibNotes = dview.findViewById(R.id.ibNotes);
        final TextView tvHintFts = dview.findViewById(R.id.tvHintFts);
        final ImageButton ibMore = dview.findViewById(R.id.ibMore);
        final TextView tvMore = dview.findViewById(R.id.tvMore);
        final CheckBox cbSearchIndex = dview.findViewById(R.id.cbSearchIndex);
        final CheckBox cbSenders = dview.findViewById(R.id.cbSenders);
        final CheckBox cbRecipients = dview.findViewById(R.id.cbRecipients);
        final CheckBox cbSubject = dview.findViewById(R.id.cbSubject);
        final CheckBox cbKeywords = dview.findViewById(R.id.cbKeywords);
        final CheckBox cbMessage = dview.findViewById(R.id.cbMessage);
        final TextView tvSearchTextUnsupported = dview.findViewById(R.id.tvSearchTextUnsupported);
        final CheckBox cbNotes = dview.findViewById(R.id.cbNotes);
        final CheckBox cbFileNames = dview.findViewById(R.id.cbFileNames);
        final CheckBox cbHeaders = dview.findViewById(R.id.cbHeaders);
        final CheckBox cbHtml = dview.findViewById(R.id.cbHtml);
        final CheckBox cbSearchTrash = dview.findViewById(R.id.cbSearchTrash);
        final CheckBox cbSearchJunk = dview.findViewById(R.id.cbSearchJunk);
        final CheckBox cbUnseen = dview.findViewById(R.id.cbUnseen);
        final CheckBox cbFlagged = dview.findViewById(R.id.cbFlagged);
        final CheckBox cbHidden = dview.findViewById(R.id.cbHidden);
        final CheckBox cbImportance = dview.findViewById(R.id.cbImportance);
        final Spinner spImportance = dview.findViewById(R.id.spImportance);
        final CheckBox cbEncrypted = dview.findViewById(R.id.cbEncrypted);
        final CheckBox cbAttachments = dview.findViewById(R.id.cbAttachments);
        final Spinner spMessageSize = dview.findViewById(R.id.spMessageSize);
        final Button btnBefore = dview.findViewById(R.id.btnBefore);
        final Button btnAfter = dview.findViewById(R.id.btnAfter);
        final TextView tvBefore = dview.findViewById(R.id.tvBefore);
        final TextView tvAfter = dview.findViewById(R.id.tvAfter);
        final CheckBox cbSearchDevice = dview.findViewById(R.id.cbSearchDevice);
        final Group grpMore = dview.findViewById(R.id.grpMore);

        ibInfo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Helper.hideKeyboard(etQuery);
                Helper.viewFAQ(v.getContext(), 13);
            }
        });

        final SearchOverlayLayout overlayRoot = dview.findViewById(R.id.searchOverlayRoot);
        final ScrollView scrollSearch = dview.findViewById(R.id.scrollSearch);
        final RecyclerView rvSuggestions = dview.findViewById(R.id.rvSuggestions);
        final SearchSuggestionAdapter suggestionsAdapter = new SearchSuggestionAdapter(context);

        suggestionExecutor = Executors.newSingleThreadExecutor();
        suggestionHandler = new Handler(Looper.getMainLooper());
        rvSuggestions.setLayoutManager(new LinearLayoutManager(context));
        rvSuggestions.setAdapter(suggestionsAdapter);
        rvSuggestions.setItemAnimator(null);
        rvSuggestions.setHasFixedSize(true);
        rvSuggestions.setItemViewCacheSize(MAX_SUGGESTIONS);
        rvSuggestions.setNestedScrollingEnabled(false);
        rvSuggestions.setFocusable(false);
        rvSuggestions.setFocusableInTouchMode(false);

        overlayRoot.setOutsideTouchHandler(etQuery, rvSuggestions, () -> {
            suggestionGeneration.incrementAndGet();
            if (pendingSuggestionQuery != null)
                suggestionHandler.removeCallbacks(pendingSuggestionQuery);
            rvSuggestions.setVisibility(View.GONE);
        });

        final Runnable positionSuggestions = () -> {
            if (suggestionsAdapter.getItemCount() == 0)
                return;
            if (!etQuery.isShown() || !etQuery.hasFocus()) {
                rvSuggestions.setVisibility(View.GONE);
                return;
            }

            int[] editLocation = new int[2];
            int[] rootLocation = new int[2];
            etQuery.getLocationInWindow(editLocation);
            overlayRoot.getLocationInWindow(rootLocation);
            int top = editLocation[1] - rootLocation[1] + etQuery.getHeight();
            // Align the overlay with the actual input field, not the padded ScrollView
            int left = Math.max(0, editLocation[0] - rootLocation[0]);
            int width = Math.min(etQuery.getWidth(), overlayRoot.getWidth() - left);
            if (width <= 0)
                return;
            if (top < 0)
                return; // The search field may be moving during scrolling
            int rowHeight = Math.round(48 * getResources().getDisplayMetrics().density);
            int available = overlayRoot.getHeight() - top;
            if (available < rowHeight)
                return; // Transient resize/IME animation: keep the list state
            int height = Math.min(suggestionsAdapter.getItemCount() * rowHeight, available);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) rvSuggestions.getLayoutParams();
            if (lp.topMargin != top || lp.leftMargin != left ||
                    lp.width != width || lp.height != height) {
                lp.gravity = Gravity.TOP | Gravity.LEFT;
                lp.topMargin = top;
                lp.leftMargin = left;
                lp.width = width;
                lp.height = height;
                rvSuggestions.setLayoutParams(lp);
            }
            rvSuggestions.bringToFront();
        };

        scrollSearch.setOnScrollChangeListener((View.OnScrollChangeListener)
                (v, scrollX, scrollY, oldScrollX, oldScrollY) -> positionSuggestions.run());
        overlayRoot.getViewTreeObserver().addOnGlobalLayoutListener(positionSuggestions::run);

        etQuery.setActionRunnable(() -> etQuery.setText(null));
        etQuery.setActionEnabled(true);

        final boolean[] selectingSuggestion = new boolean[1];
        suggestionsAdapter.setOnSelect(suggestion -> {
            selectingSuggestion[0] = true;
            suggestionGeneration.incrementAndGet();
            if (pendingSuggestionQuery != null)
                suggestionHandler.removeCallbacks(pendingSuggestionQuery);
            rvSuggestions.setVisibility(View.GONE);
            etQuery.setText(suggestion);
            etQuery.setSelection(etQuery.length());
            selectingSuggestion[0] = false;

            // Match the recent-search buttons: selecting a suggestion runs the search
            // Post to let the RecyclerView finish dispatching this click first
            etQuery.post(() -> {
                Dialog current = getDialog();
                if (isAdded() && current instanceof AlertDialog) {
                    Button positive = ((AlertDialog) current).getButton(DialogInterface.BUTTON_POSITIVE);
                    if (positive != null)
                        positive.performClick();
                }
            });
        });

        etQuery.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                final int generation = suggestionGeneration.incrementAndGet();
                if (pendingSuggestionQuery != null)
                    suggestionHandler.removeCallbacks(pendingSuggestionQuery);

                final String query = s.toString();
                if (selectingSuggestion[0])
                    return;
                if (query.length() < 2) {
                    suggestionsAdapter.setSuggestions(new ArrayList<>());
                    rvSuggestions.setVisibility(View.GONE);
                    return;
                }
                // Keep the current suggestions visible while the next filtered
                // result is pending. Hiding here caused flicker on every keystroke.

                // Snapshot UI state on the main thread, never read widgets in the worker
                final boolean ftsEnabled = cbSearchIndex.isEnabled() && cbSearchIndex.isChecked();
                final boolean searchSubject = cbSubject.isChecked();
                final boolean searchSenders = cbSenders.isChecked();

                pendingSuggestionQuery = () -> {
                    if (suggestionExecutor == null || suggestionExecutor.isShutdown())
                        return;
                    suggestionExecutor.execute(() -> {
                        List<String> result = new ArrayList<>();
                        try {
                            String keyword = TupleKeyword.getKeyword(context, query);
                            if (!TextUtils.isEmpty(keyword))
                                result.add(keyword);

                            if (ftsEnabled) {
                                SQLiteDatabase ftsDb = Fts4DbHelper.getInstance(context);
                                result.addAll(Fts4DbHelper.getSuggestions(
                                        ftsDb, query + "%", MAX_SUGGESTIONS));
                            } else {
                                DB db = DB.getInstance(context);
                                try (Cursor cursor = db.message().getSuggestions(
                                        searchSubject, searchSenders,
                                        account < 0 ? null : account,
                                        folder < 0 ? null : folder,
                                        "%" + query + "%", MAX_SUGGESTIONS)) {
                                    if (cursor != null) {
                                        int column = cursor.getColumnIndexOrThrow("suggestion");
                                        while (cursor.moveToNext())
                                            result.add(cursor.getString(column));
                                    }
                                }
                            }
                        } catch (Throwable ex) {
                            Log.e(ex);
                        }
                        // Do not show duplicate suggestions or more than MAX_SUGGESTIONS
                        List<String> unique = new ArrayList<>();
                        for (String item : result)
                            if (!TextUtils.isEmpty(item) && !unique.contains(item)) {
                                unique.add(item);
                                if (unique.size() == MAX_SUGGESTIONS)
                                    break;
                            }
                        suggestionHandler.post(() -> {
                            if (generation != suggestionGeneration.get() ||
                                    !query.contentEquals(etQuery.getText()) ||
                                    !etQuery.isAttachedToWindow() || !etQuery.hasFocus())
                                return;
                            suggestionsAdapter.setSuggestions(unique);
                            if (unique.isEmpty())
                                rvSuggestions.setVisibility(View.GONE);
                            else {
                                // Set bounds before showing so the first layout does not resize the dialog
                                positionSuggestions.run();
                                if (rvSuggestions.getLayoutParams().height > 0)
                                    rvSuggestions.setVisibility(View.VISIBLE);
                            }
                            Log.i("Search inline suggestions=" + unique.size());
                        });
                    });
                };
                suggestionHandler.postDelayed(pendingSuggestionQuery, 120);
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        etQuery.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) {
                suggestionGeneration.incrementAndGet();
                rvSuggestions.setVisibility(View.GONE);
            }
        });

        View.OnClickListener onSearch = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                etQuery.setText(((TextView) v).getText());
                ((AlertDialog) getDialog()).getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            }
        };

        View.OnLongClickListener onCopy = new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                String text = ((TextView) v).getText().toString();

                etQuery.setText(text);

                ClipboardManager cbm = Helper.getSystemService(v.getContext(), ClipboardManager.class);
                cbm.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text));

                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)
                    ToastEx.makeText(context, R.string.title_clipboard_copied, Toast.LENGTH_LONG).show();

                return true;
            }
        };

        Button[] btn = new Button[]{btnSearch1, btnSearch2, btnSearch3};

        int searches = 0;
        for (int i = 0; i < btn.length; i++)
            if (prefs.contains("last_search" + (i + 1)))
                searches++;

        for (int i = 0; i < btn.length; i++) {
            if (prefs.contains("last_search" + (i + 1))) {
                String search = prefs.getString("last_search" + (i + 1), null);
                btn[i].setText(search);
                btn[i].setOnClickListener(onSearch);
                btn[i].setOnLongClickListener(onCopy);
                btn[i].setVisibility(View.VISIBLE);
            } else
                btn[i].setVisibility(searches > 0 ? View.INVISIBLE : View.GONE);
        }

        ibResetSearches.setVisibility(searches > 0 ? View.VISIBLE : View.GONE);

        ibResetSearches.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SharedPreferences.Editor editor = prefs.edit();
                for (int i = 1; i <= 3; i++) {
                    editor.remove("last_search" + i);
                    btn[i - 1].setVisibility(View.GONE);
                }
                editor.apply();
                ibResetSearches.setVisibility(View.GONE);
            }
        });

        tvHintFts.setVisibility(last_fts && fts && pro ? View.VISIBLE : View.GONE);

        View.OnClickListener onMore = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Helper.hideKeyboard(etQuery);

                if (grpMore.getVisibility() == View.VISIBLE) {
                    ibMore.setImageLevel(1);
                    grpMore.setVisibility(View.GONE);
                    cbHeaders.setVisibility(View.GONE);
                    cbHtml.setVisibility(View.GONE);
                    cbSearchTrash.setVisibility(View.GONE);
                    cbSearchJunk.setVisibility(View.GONE);
                } else {
                    ibMore.setImageLevel(0);
                    grpMore.setVisibility(View.VISIBLE);
                    if (BuildConfig.DEBUG) {
                        cbHeaders.setVisibility(View.VISIBLE);
                        cbHtml.setVisibility(View.VISIBLE);
                    }
                    if (folder < 0) {
                        cbSearchTrash.setVisibility(View.VISIBLE);
                        cbSearchJunk.setVisibility(View.VISIBLE);
                    }
                }
            }
        };

        ibMore.setOnClickListener(onMore);
        tvMore.setOnClickListener(onMore);

        Runnable evalMore = new RunnableEx("more") {
            @Override
            protected void delegate() {
                boolean last_search_senders = prefs.getBoolean("last_search_senders", true);
                boolean last_search_recipients = prefs.getBoolean("last_search_recipients", true);
                boolean last_search_subject = prefs.getBoolean("last_search_subject", true);
                boolean last_search_message = prefs.getBoolean("last_search_message", true);

                boolean all = (last_search_senders && last_search_recipients && last_search_subject && last_search_message);
                int color = Helper.resolveColor(context, all ? android.R.attr.textColorSecondary : R.attr.colorWarning);
                ibMore.setImageTintList(ColorStateList.valueOf(color));
                tvMore.setTextColor(color);
                tvMore.setTypeface(all ? Typeface.DEFAULT : Typeface.DEFAULT_BOLD);
            }
        };

        evalMore.run();

        cbSearchIndex.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean("last_fts", isChecked).apply();
                tvHintFts.setVisibility(isChecked && fts && pro ? View.VISIBLE : View.GONE);
            }
        });

        cbSenders.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean("last_search_senders", isChecked).apply();
                evalMore.run();
            }
        });

        cbRecipients.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean("last_search_recipients", isChecked).apply();
                evalMore.run();
            }
        });

        cbSubject.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean("last_search_subject", isChecked).apply();
                evalMore.run();
            }
        });

        cbKeywords.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean("last_search_keywords", isChecked).apply();
            }
        });

        cbMessage.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean("last_search_message", isChecked).apply();
                evalMore.run();
            }
        });

        cbNotes.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean("last_search_notes", isChecked).apply();
            }
        });

        cbFileNames.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean("last_search_filenames", isChecked).apply();
            }
        });

        cbSearchTrash.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean("last_search_trash", isChecked).apply();
            }
        });

        cbSearchJunk.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean("last_search_junk", isChecked).apply();
            }
        });

        spMessageSize.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                parent.post(new Runnable() {
                    @Override
                    public void run() {
                        //parent.requestFocusFromTouch();
                    }
                });
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                // Do nothing
            }
        });

        btnAfter.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickDate(tvAfter);
            }
        });

        btnBefore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickDate(tvBefore);
            }
        });

        ibMore.setImageLevel(1);

        if (criteria == null) {
            cbSearchIndex.setChecked(last_fts && fts && pro);
            cbSearchIndex.setEnabled(fts && pro);
            cbSenders.setChecked(last_search_senders);
            cbRecipients.setChecked(last_search_recipients);
            cbSubject.setChecked(last_search_subject);
            cbKeywords.setChecked(last_search_keywords);
            cbMessage.setChecked(last_search_message);
            cbNotes.setChecked(last_search_notes);
            cbFileNames.setChecked(last_search_filenames);
            cbSearchTrash.setChecked(last_search_trash);
            cbSearchJunk.setChecked(last_search_junk);
            spImportance.setSelection(1);
            tvAfter.setText(null);
            tvBefore.setText(null);
            cbSearchDevice.setChecked(last_search_device);
        } else {
            etQuery.setText(criteria.query);
            cbSearchIndex.setChecked(criteria.fts);
            cbSearchIndex.setEnabled(criteria.fts && pro);
            cbSenders.setChecked(criteria.in_senders);
            cbRecipients.setChecked(criteria.in_recipients);
            cbSubject.setChecked(criteria.in_subject);
            cbKeywords.setChecked(criteria.in_keywords);
            cbMessage.setChecked(criteria.in_message);
            cbNotes.setChecked(criteria.in_notes);
            cbFileNames.setChecked(criteria.in_filenames);
            cbSearchTrash.setChecked(criteria.in_trash);
            cbSearchJunk.setChecked(criteria.in_junk);
            cbHeaders.setChecked(criteria.in_headers);
            cbHtml.setChecked(criteria.in_html);
            // criteria.with_folder_type
            cbUnseen.setChecked(criteria.with_unseen);
            cbFlagged.setChecked(criteria.with_flagged);
            cbHidden.setChecked(criteria.with_hidden);
            cbImportance.setChecked(criteria.with_importance != null);
            spImportance.setSelection(criteria.with_importance == null ? 0 : criteria.with_importance);
            cbEncrypted.setChecked(criteria.with_encrypted);
            cbAttachments.setChecked(criteria.with_attachments);

            if (criteria.with_size != null) {
                int[] sizes = getResources().getIntArray(R.array.sizeValues);
                for (int pos = 0; pos < sizes.length; pos++)
                    if (Objects.equals(sizes[pos], criteria.with_size)) {
                        spMessageSize.setSelection(pos);
                        break;
                    }
            }

            tvSearchTextUnsupported.setText(getString(R.string.title_search_text_unsupported,
                    "full text search not supported"));

            cbSearchTrash.setChecked(criteria.in_trash);
            cbSearchJunk.setChecked(criteria.in_junk);

            DateFormat DF = Helper.getDateInstance(getContext());

            if (criteria.after == null) {
                tvAfter.setText(null);
                tvAfter.setTag(null);
            } else {
                tvAfter.setText(DF.format(criteria.after));
                Calendar cal = Calendar.getInstance();
                cal.setTimeInMillis(criteria.after);
                tvAfter.setTag(cal);
            }

            if (criteria.before == null) {
                tvBefore.setText(null);
                tvBefore.setTag(null);
            } else {
                tvBefore.setText(DF.format(criteria.before));
                Calendar cal = Calendar.getInstance();
                cal.setTimeInMillis(criteria.before);
                tvBefore.setTag(cal);
            }

            cbSearchDevice.setChecked(!server);
        }

        cbSearchDevice.setEnabled(account > 0 && folder > 0);

        grpMore.setVisibility(View.GONE);
        cbHeaders.setVisibility(View.GONE);
        cbHtml.setVisibility(View.GONE);
        cbSearchTrash.setVisibility(View.GONE);
        cbSearchJunk.setVisibility(View.GONE);

        final Runnable checkOnDevice = new RunnableEx("checkOnDevice") {
            @Override
            protected void delegate() {
                boolean device = cbSearchDevice.isChecked();
                cbNotes.setEnabled(device);
                cbFileNames.setEnabled(device);
                cbHeaders.setEnabled(device);
                cbHtml.setEnabled(device);
                cbHidden.setEnabled(device);
                cbImportance.setEnabled(device);
                spImportance.setEnabled(device);
                cbEncrypted.setEnabled(device);
                cbAttachments.setEnabled(device);
            }
        };

        checkOnDevice.run();
        cbSearchDevice.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(@NonNull CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean("last_search_device", isChecked).apply();
                checkOnDevice.run();
            }
        });

        final AlertDialog dialog = new AlertDialog.Builder(context)
                .setView(dview)
                .setPositiveButton(android.R.string.yes, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        try {
                            BoundaryCallbackMessages.SearchCriteria criteria = new BoundaryCallbackMessages.SearchCriteria();

                            criteria.query = etQuery.getText().toString().trim();
                            if (TextUtils.isEmpty(criteria.query))
                                criteria.query = null;

                            criteria.fts = (cbSearchIndex.isChecked() && cbSearchIndex.isEnabled());
                            criteria.in_senders = cbSenders.isChecked();
                            criteria.in_recipients = cbRecipients.isChecked();
                            criteria.in_subject = cbSubject.isChecked();
                            criteria.in_keywords = cbKeywords.isChecked();
                            criteria.in_message = cbMessage.isChecked();
                            criteria.in_notes = cbNotes.isChecked();
                            criteria.in_filenames = cbFileNames.isChecked();
                            criteria.in_headers = cbHeaders.isChecked();
                            criteria.in_html = cbHtml.isChecked();
                            criteria.with_folder_type = type;
                            criteria.with_unseen = cbUnseen.isChecked();
                            criteria.with_flagged = cbFlagged.isChecked();
                            criteria.with_hidden = cbHidden.isChecked();
                            criteria.with_importance = (cbImportance.isChecked() ? spImportance.getSelectedItemPosition() : null);
                            criteria.with_encrypted = cbEncrypted.isChecked();
                            criteria.with_attachments = cbAttachments.isChecked();

                            if (!criteria.fts) {
                                int pos = spMessageSize.getSelectedItemPosition();
                                if (pos > 0) {
                                    int[] sizes = getResources().getIntArray(R.array.sizeValues);
                                    criteria.with_size = sizes[pos];
                                }
                            }

                            criteria.in_trash = cbSearchTrash.isChecked();
                            criteria.in_junk = cbSearchJunk.isChecked();

                            Object after = tvAfter.getTag();
                            Object before = tvBefore.getTag();

                            if (after != null)
                                criteria.after = ((Calendar) after).getTimeInMillis();
                            if (before != null)
                                criteria.before = ((Calendar) before).getTimeInMillis();

                            boolean device = (cbSearchDevice.isChecked() || !cbSearchDevice.isEnabled());

                            if (criteria.query != null) {
                                List<String> searches = new ArrayList<>();
                                for (int i = 1; i <= 3; i++)
                                    if (prefs.contains("last_search" + i)) {
                                        String search = prefs.getString("last_search" + i, null);
                                        searches.add(search);
                                    }

                                searches.remove(criteria.query);
                                searches.add(0, criteria.query);

                                SharedPreferences.Editor editor = prefs.edit();
                                for (int i = 1; i <= Math.min(3, searches.size()); i++)
                                    editor.putString("last_search" + i, searches.get(i - 1));
                                editor.apply();
                            }

                            Helper.hideKeyboard(etQuery);

                            if (criteria.query != null && criteria.query.startsWith("raw:"))
                                new SimpleTask<EntityFolder>() {
                                    @Override
                                    protected EntityFolder onExecute(Context context, Bundle args) {
                                        long aid = args.getLong("account", -1);

                                        DB db = DB.getInstance(context);
                                        EntityAccount account = null;
                                        if (aid < 0) {
                                            List<EntityAccount> accounts = db.account().getSynchronizingAccounts(EntityAccount.TYPE_IMAP);
                                            if (accounts == null)
                                                return null;
                                            for (EntityAccount a : accounts)
                                                if (a.isGmail())
                                                    if (account == null)
                                                        account = a;
                                                    else
                                                        return null;
                                        } else
                                            account = db.account().getAccount(aid);

                                        if (account == null || !account.isGmail())
                                            return null;

                                        return db.folder().getFolderByType(account.id, EntityFolder.ARCHIVE);
                                    }

                                    @Override
                                    protected void onExecuted(Bundle args, EntityFolder archive) {
                                        FragmentMessages.search(
                                                context, getViewLifecycleOwner(), getParentFragmentManager(),
                                                account,
                                                archive == null ? folder : archive.id,
                                                archive != null || !device,
                                                criteria);
                                    }

                                    @Override
                                    protected void onException(Bundle args, Throwable ex) {
                                        Log.e(ex);
                                    }
                                }.execute(context, getViewLifecycleOwner(), getArguments(), "search:raw");
                            else
                                FragmentMessages.search(
                                        context, getViewLifecycleOwner(), getParentFragmentManager(),
                                        account, folder,
                                        !device,
                                        criteria);
                        } catch (Throwable ex) {
                            Log.e(ex);
                        }
                    }
                })
                .setNegativeButton(android.R.string.no, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        // Do nothing
                    }
                })
                .create();

        View.OnClickListener onClick = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();

                BoundaryCallbackMessages.SearchCriteria criteria = new BoundaryCallbackMessages.SearchCriteria();
                criteria.with_folder_type = type;
                int id = v.getId();
                if (id == R.id.ibFlagged)
                    criteria.with_flagged = true;
                else if (id == R.id.ibUnseen)
                    criteria.with_unseen = true;
                else if (id == R.id.ibHidden)
                    criteria.with_hidden = true;
                else if (id == R.id.ibInvite) {
                    criteria.with_attachments = true;
                    criteria.with_types = new String[]{"text/calendar"};
                } else if (id == R.id.ibAttachment)
                    criteria.with_attachments = true;
                else if (id == R.id.ibNotes)
                    criteria.with_notes = true;

                boolean device = (cbSearchDevice.isChecked() || !cbSearchDevice.isEnabled());

                FragmentMessages.search(
                        context, getViewLifecycleOwner(), getParentFragmentManager(),
                        account, folder,
                        !device,
                        criteria);
            }
        };

        ibNotes.setOnClickListener(onClick);
        ibAttachment.setOnClickListener(onClick);
        ibInvite.setOnClickListener(onClick);
        ibHidden.setOnClickListener(onClick);
        ibUnseen.setOnClickListener(onClick);
        ibFlagged.setOnClickListener(onClick);

        ibFlagged.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                dialog.dismiss();

                FragmentDialogColor fragment = new FragmentDialogColor();
                fragment.setArguments(args);
                fragment.setTargetActivity((ActivityBase) getActivity(), ActivityView.REQUEST_FLAG_COLOR);
                fragment.show(getParentFragmentManager(), "search:color");

                return true;
            }
        });

        ibHidden.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                dialog.dismiss();

                BoundaryCallbackMessages.SearchCriteria criteria = new BoundaryCallbackMessages.SearchCriteria();
                criteria.with_folder_type = type;
                criteria.touched = RECENTLY_TOUCHED;

                FragmentMessages.search(
                        context, getViewLifecycleOwner(), getParentFragmentManager(),
                        account, -1L,
                        false,
                        criteria);

                return true;
            }
        });

        etQuery.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_GO ||
                        (event != null &&
                                (event.getKeyCode() == KeyEvent.KEYCODE_ENTER ||
                                        event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER))) {
                    dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
                    return true;
                }
                return false;
            }
        });

        DB db = DB.getInstance(context);
        db.message().liveFts().observe(getViewLifecycleOwner(), new Observer<TupleFtsStats>() {
            private TupleFtsStats last = null;

            @Override
            public void onChanged(TupleFtsStats stats) {
                if (stats == null)
                    cbSearchIndex.setText(R.string.title_search_use_index);
                else if (last == null || !last.equals(stats)) {
                    int perc = (int) (100 * stats.fts / (float) stats.total);
                    cbSearchIndex.setText(getString(R.string.title_name_count,
                            getString(R.string.title_search_use_index), perc + "%"));
                }
                last = stats;
            }
        });

        dialog.setCanceledOnTouchOutside(false);
        return dialog;
    }

    @Override
    public void onActivityCreated(@Nullable Bundle savedInstanceState) {
        super.onActivityCreated(savedInstanceState);
        getDialog().getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
    }

    @Override
    public void onDismiss(@NonNull DialogInterface dialog) {
        suggestionGeneration.incrementAndGet();
        if (suggestionHandler != null && pendingSuggestionQuery != null)
            suggestionHandler.removeCallbacks(pendingSuggestionQuery);
        if (suggestionExecutor != null) {
            suggestionExecutor.shutdownNow();
            suggestionExecutor = null;
        }
        super.onDismiss(dialog);
        getActivity().getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
    }

    private void pickDate(TextView tv) {
        Object tag = tv.getTag();
        final Calendar cal = (tag == null ? Calendar.getInstance() : (Calendar) tag);

        DatePickerDialog picker = new DatePickerDialog(getContext(),
                new DatePickerDialog.OnDateSetListener() {
                    @Override
                    public void onDateSet(DatePicker view, int year, int month, int day) {
                        cal.set(Calendar.MILLISECOND, 0);
                        cal.set(Calendar.SECOND, 0);
                        cal.set(Calendar.MINUTE, 0);
                        cal.set(Calendar.HOUR_OF_DAY, 0);

                        cal.set(Calendar.YEAR, year);
                        cal.set(Calendar.MONTH, month);
                        cal.set(Calendar.DAY_OF_MONTH, day);

                        DateFormat DF = Helper.getDateInstance(getContext());

                        tv.setTag(cal);
                        tv.setText(DF.format(cal.getTime()));
                    }
                },
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH));

        picker.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override
            public void onCancel(DialogInterface dialog) {
                tv.setTag(null);
                tv.setText(null);
            }
        });

        picker.show();
    }
}
