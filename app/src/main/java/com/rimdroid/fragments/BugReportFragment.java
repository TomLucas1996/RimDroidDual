package com.rimdroid.fragments;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.rimdroid.BuildConfig;
import com.rimdroid.LogExporter;
import com.rimdroid.R;
import com.rimdroid.game.GameInstance;
import com.rimdroid.game.GameInstanceManager;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * "Report a bug" as one screen: one instance picker, the log bundle ({@link LogExporter}) saved to a
 * file, and a new issue in RimDroid Dual's GitHub repository to attach it to. (RimDroid sends its
 * reports by email to its author; this fork's problems are not theirs.)
 */
public class BugReportFragment extends Fragment {

    private Spinner spInstance;
    private Button btnEmail, btnSave;
    private final List<GameInstance> instances = new ArrayList<>();
    private boolean hasChooseRow;

    private final ActivityResultLauncher<String> saveLauncher = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/zip"), uri -> {
                if (uri != null) saveReport(uri);
            });

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_bug_report, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View v, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(v, savedInstanceState);
        spInstance = v.findViewById(R.id.sp_bug_report_instance);
        btnEmail = v.findViewById(R.id.btn_bug_report_email);
        btnSave = v.findViewById(R.id.btn_bug_report_save);
        TextView address = v.findViewById(R.id.tv_bug_report_address);
        address.setText(getString(R.string.bug_report_url));
        v.findViewById(R.id.btn_bug_report_copy).setOnClickListener(x -> {
            ClipboardManager cm = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("url", getString(R.string.bug_report_url)));
            Toast.makeText(requireContext(), R.string.bug_report_copied, Toast.LENGTH_SHORT).show();
        });

        GameInstanceManager.requireSingleton().reload();
        instances.clear();
        instances.addAll(GameInstanceManager.requireSingleton().getInstances());
        List<String> names = new ArrayList<>();
        // Several instances: the reporter says which game misbehaved (1.5, 1.6 and 1.7 logs differ).
        // None: the email still goes, without logs - a failed install is a report we need too.
        hasChooseRow = instances.size() > 1;
        if (hasChooseRow) names.add(getString(R.string.bug_report_pick_instance));
        if (instances.isEmpty()) names.add(getString(R.string.no_instances));
        for (GameInstance gi : instances) names.add(gi.getName());
        ArrayAdapter<String> a = new ArrayAdapter<>(requireContext(), android.R.layout.simple_spinner_item, names);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spInstance.setAdapter(a);
        spInstance.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View view, int pos, long id) { updateButtons(); }
            @Override public void onNothingSelected(AdapterView<?> p) { updateButtons(); }
        });
        btnEmail.setOnClickListener(x -> openIssue());
        btnSave.setOnClickListener(x -> saveLauncher.launch("rimdroid_report_" + timestamp() + ".zip"));
        updateButtons();
    }

    private boolean chosen() {
        return !hasChooseRow || spInstance.getSelectedItemPosition() > 0;
    }

    @Nullable
    private GameInstance selected() {
        if (instances.isEmpty()) return null;
        int i = spInstance.getSelectedItemPosition() - (hasChooseRow ? 1 : 0);
        return i >= 0 && i < instances.size() ? instances.get(i) : null;
    }

    private void updateButtons() {
        boolean ok = chosen();
        btnEmail.setEnabled(ok);
        btnSave.setEnabled(ok && !instances.isEmpty());   // the file is the logs: none without an instance
    }

    private static String timestamp() {
        return new SimpleDateFormat("ddMMyyyy_HHmm", Locale.US).format(new Date());
    }

    private static String device(@Nullable GameInstance instance) {
        return "Device: " + Build.MANUFACTURER + " " + Build.MODEL
                + "\nAndroid: " + Build.VERSION.RELEASE
                + "\nRimDroid Dual: " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"
                + (instance != null ? "\nInstance: " + instance.getName() : "");
    }

    // ---- on GitHub ----

    /** A new issue in this fork's repository, title and device filled in; the logs are attached by hand. */
    private void openIssue() {
        String title = getString(R.string.bug_report_subject,
                new SimpleDateFormat("ddMMyyyy", Locale.US).format(new Date()));
        // Always English, whatever the launcher's language, so reports need no translating.
        android.content.res.Configuration en = new android.content.res.Configuration(getResources().getConfiguration());
        en.setLocale(Locale.ENGLISH);
        String body = requireContext().createConfigurationContext(en).getString(R.string.bug_report_body, device(selected()));
        Uri uri = Uri.parse(getString(R.string.bug_report_url)).buildUpon()
                .appendQueryParameter("title", title)
                .appendQueryParameter("body", body)
                .build();
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(requireContext(), R.string.bug_report_no_mail_use_file, Toast.LENGTH_LONG).show();
        }
    }

    // ---- to a file ----

    private void saveReport(@NonNull Uri uri) {
        GameInstance instance = selected();
        if (instance == null) return;
        Context app = requireContext().getApplicationContext();
        Toast.makeText(app, R.string.bug_report_preparing, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String error;
            try (OutputStream out = app.getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new java.io.IOException("cannot open the file");
                LogExporter.Result r = LogExporter.export(app, instance, out);
                error = r.ok() ? null : r.error;
            } catch (Throwable t) {
                error = t.getMessage() != null ? t.getMessage() : t.toString();
            }
            final String msg = error == null ? app.getString(R.string.bug_report_saved)
                    : app.getString(R.string.bug_report_save_failed, error);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                    Toast.makeText(app, msg, Toast.LENGTH_LONG).show());
        }, "bug-report-save").start();
    }
}
