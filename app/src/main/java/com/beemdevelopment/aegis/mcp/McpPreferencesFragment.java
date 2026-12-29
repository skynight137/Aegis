package com.beemdevelopment.aegis.mcp;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;
import androidx.fragment.app.Fragment;

import com.beemdevelopment.aegis.BuildConfig;
import com.beemdevelopment.aegis.R;
import com.beemdevelopment.aegis.helpers.PermissionHelper;
import com.beemdevelopment.aegis.helpers.QrCodeHelper;
import com.beemdevelopment.aegis.vault.VaultManager;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.zxing.WriterException;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import javax.inject.Inject;

import dagger.hilt.android.AndroidEntryPoint;

/**
 * MCP settings screen, opened from the upstream preferences list through a
 * single additive Preference entry (same pattern as the audit log screen).
 * The pairing token is never shown as text: copy, QR and regenerate only.
 */
@AndroidEntryPoint
public class McpPreferencesFragment extends Fragment {
    private static final int REQUEST_NOTIFICATIONS = 8933;
    private static final McpScope[] SCOPE_ORDER =
            {McpScope.AUTO, McpScope.APPROVAL, McpScope.NEVER};

    @Inject
    VaultManager _vaultManager;

    private McpConfig _config;
    private McpAuditLog _auditLog;
    private final List<Row> _rows = new ArrayList<>();

    private TextView _status;
    private MaterialSwitch _toggle;
    private EditText _port;
    private EditText _search;
    private TextView _count;
    private LinearLayout _accountsContainer;
    private TextView _auditView;
    private boolean _bindingToggle;

    private static class Row {
        McpVaultGateway.Account account;
        View view;
        CheckBox checkBox;
        Spinner spinner;
    }

    public McpPreferencesFragment() {
        super(R.layout.fragment_mcp_preferences);
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        _config = new McpConfig(requireContext());
        _auditLog = McpAuditLog.create(requireContext());

        _status = view.findViewById(R.id.mcp_status);
        _toggle = view.findViewById(R.id.mcp_toggle);
        _port = view.findViewById(R.id.mcp_port);
        _search = view.findViewById(R.id.mcp_search);
        _count = view.findViewById(R.id.mcp_accounts_count);
        _accountsContainer = view.findViewById(R.id.mcp_accounts);
        _auditView = view.findViewById(R.id.mcp_audit);

        _toggle.setOnCheckedChangeListener((button, checked) -> {
            if (!_bindingToggle) {
                setServerEnabled(checked);
            }
        });
        view.findViewById(R.id.mcp_port_apply).setOnClickListener(v -> applyPort());
        view.findViewById(R.id.mcp_token_copy).setOnClickListener(v -> copyToken());
        view.findViewById(R.id.mcp_token_qr).setOnClickListener(v -> showTokenQr());
        view.findViewById(R.id.mcp_token_regenerate).setOnClickListener(v -> confirmRegenerate());
        view.findViewById(R.id.mcp_select_all).setOnClickListener(v -> selectVisible(0));
        view.findViewById(R.id.mcp_select_none).setOnClickListener(v -> selectVisible(1));
        view.findViewById(R.id.mcp_select_invert).setOnClickListener(v -> selectVisible(2));
        view.findViewById(R.id.mcp_set_auto).setOnClickListener(v -> setSelectedScope(McpScope.AUTO));
        view.findViewById(R.id.mcp_set_approval)
                .setOnClickListener(v -> setSelectedScope(McpScope.APPROVAL));
        view.findViewById(R.id.mcp_set_never).setOnClickListener(v -> setSelectedScope(McpScope.NEVER));
        view.findViewById(R.id.mcp_audit_export).setOnClickListener(v -> exportAuditLog());

        _search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                applySearchFilter();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        refresh();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (_config != null) {
            refresh();
        }
    }

    private void refresh() {
        _bindingToggle = true;
        _toggle.setChecked(_config.isEnabled());
        _bindingToggle = false;
        _port.setText(String.valueOf(_config.getPort()));
        refreshStatus();
        refreshAccounts();
        refreshAudit();
    }

    private void refreshStatus() {
        String error = McpServerService.getLastError();
        if (McpServerService.isRunning()) {
            int port = McpServerService.getRunningPort();
            _status.setText(getString(_vaultManager.isVaultLoaded()
                    ? R.string.mcp_status_on_unlocked
                    : R.string.mcp_status_on_locked, port));
        } else if (error != null) {
            _status.setText(error);
        } else if (_config.isEnabled()) {
            _status.setText(R.string.mcp_status_enabled_not_running);
        } else {
            _status.setText(R.string.mcp_status_off);
        }
    }

    private void setServerEnabled(boolean enabled) {
        _config.setEnabled(enabled);
        if (enabled) {
            _config.ensureToken();
            if (Build.VERSION.SDK_INT >= 33
                    && !PermissionHelper.granted(requireContext(), Manifest.permission.POST_NOTIFICATIONS)) {
                PermissionHelper.request(requireActivity(), REQUEST_NOTIFICATIONS,
                        Manifest.permission.POST_NOTIFICATIONS);
            }
            McpServerService.start(requireContext());
        } else {
            McpServerService.stop(requireContext());
        }
        // The service updates its static state asynchronously; refresh shortly.
        _status.postDelayed(this::refreshStatus, 300);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATIONS
                && (grantResults.length == 0
                || grantResults[0] != PackageManager.PERMISSION_GRANTED)) {
            Toast.makeText(requireContext(), R.string.mcp_notifications_denied,
                    Toast.LENGTH_LONG).show();
        }
    }

    private void applyPort() {
        int port;
        try {
            port = Integer.parseInt(_port.getText().toString().trim());
        } catch (NumberFormatException e) {
            port = -1;
        }
        if (!McpConfig.isValidPort(port)) {
            Toast.makeText(requireContext(), R.string.mcp_port_invalid, Toast.LENGTH_LONG).show();
            _port.setText(String.valueOf(_config.getPort()));
            return;
        }
        _config.setPort(port);
        if (McpServerService.isRunning()) {
            McpServerService.stop(requireContext());
            McpServerService.start(requireContext());
            _status.postDelayed(this::refreshStatus, 300);
        }
        Toast.makeText(requireContext(), R.string.mcp_port_applied, Toast.LENGTH_SHORT).show();
    }

    private void copyToken() {
        ClipboardManager clipboard = (ClipboardManager)
                requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("Aegis MCP pairing token",
                _config.ensureToken()));
        Toast.makeText(requireContext(), R.string.mcp_token_copied, Toast.LENGTH_SHORT).show();
    }

    private void showTokenQr() {
        try {
            JSONObject payload = new JSONObject()
                    .put("type", "aegis-mcp")
                    .put("port", _config.getPort())
                    .put("token", _config.ensureToken());
            Bitmap bitmap = QrCodeHelper.encodeToBitmap(payload.toString(), 720, 720, Color.WHITE);
            ImageView image = new ImageView(requireContext());
            image.setImageBitmap(bitmap);
            image.setAdjustViewBounds(true);
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.mcp_token_qr_title)
                    .setMessage(R.string.mcp_token_qr_text)
                    .setView(image)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        } catch (WriterException | JSONException e) {
            Toast.makeText(requireContext(), R.string.mcp_token_qr_failed,
                    Toast.LENGTH_LONG).show();
        }
    }

    private void confirmRegenerate() {
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.mcp_token_regenerate_title)
                .setMessage(R.string.mcp_token_regenerate_text)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.mcp_token_regenerate, (dialog, which) -> {
                    // The server reads the token from config on every request,
                    // so the old token stops working immediately.
                    _config.regenerateToken();
                    Toast.makeText(requireContext(), R.string.mcp_token_regenerated,
                            Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void refreshAccounts() {
        _rows.clear();
        _accountsContainer.removeAllViews();
        if (!_vaultManager.isVaultLoaded()) {
            TextView locked = new TextView(requireContext());
            locked.setText(R.string.mcp_accounts_locked);
            _accountsContainer.addView(locked);
            updateCount();
            return;
        }

        List<McpVaultGateway.Account> accounts;
        try {
            accounts = new VaultManagerGateway(_vaultManager).listAccounts();
        } catch (McpToolException e) {
            accounts = Collections.emptyList();
        }
        Collections.sort(accounts, (a, b) -> {
            int byIssuer = a.issuer.compareToIgnoreCase(b.issuer);
            return byIssuer != 0 ? byIssuer : a.name.compareToIgnoreCase(b.name);
        });

        String[] scopeLabels = {
                getString(R.string.mcp_scope_auto),
                getString(R.string.mcp_scope_approval),
                getString(R.string.mcp_scope_never)};
        for (McpVaultGateway.Account account : accounts) {
            _accountsContainer.addView(buildRow(account, scopeLabels));
        }
        applySearchFilter();
    }

    private View buildRow(McpVaultGateway.Account account, String[] scopeLabels) {
        Context context = requireContext();
        Row row = new Row();
        row.account = account;

        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(android.view.Gravity.CENTER_VERTICAL);
        layout.setPadding(0, dp(6), 0, dp(6));
        layout.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        row.checkBox = new CheckBox(context);
        row.checkBox.setOnCheckedChangeListener((button, checked) -> updateCount());
        layout.addView(row.checkBox);

        LinearLayout labels = new LinearLayout(context);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView issuer = new TextView(context);
        issuer.setText(account.issuer.isEmpty() ? account.name : account.issuer);
        issuer.setTextAppearance(android.R.style.TextAppearance_Medium);
        TextView detail = new TextView(context);
        detail.setText(account.name + " · " + account.type.toUpperCase(Locale.ROOT));
        detail.setTextAppearance(android.R.style.TextAppearance_Small);
        labels.addView(issuer);
        labels.addView(detail);
        layout.addView(labels);

        row.spinner = new Spinner(context);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(context,
                android.R.layout.simple_spinner_item, scopeLabels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        row.spinner.setAdapter(adapter);
        row.spinner.setSelection(scopeIndex(_config.scopeFor(account.id)), false);
        row.spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                _config.setScope(account.id, SCOPE_ORDER[position]);
                updateCount();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        layout.addView(row.spinner);

        row.view = layout;
        _rows.add(row);
        return layout;
    }

    private static int scopeIndex(McpScope scope) {
        for (int i = 0; i < SCOPE_ORDER.length; i++) {
            if (SCOPE_ORDER[i] == scope) {
                return i;
            }
        }
        return SCOPE_ORDER.length - 1;
    }

    /** Search hides non-matching accounts; it never reorders them. */
    private void applySearchFilter() {
        String needle = _search.getText().toString().trim().toLowerCase(Locale.ROOT);
        for (Row row : _rows) {
            boolean matches = needle.isEmpty()
                    || row.account.issuer.toLowerCase(Locale.ROOT).contains(needle)
                    || row.account.name.toLowerCase(Locale.ROOT).contains(needle)
                    || row.account.type.toLowerCase(Locale.ROOT).contains(needle);
            row.view.setVisibility(matches ? View.VISIBLE : View.GONE);
        }
        updateCount();
    }

    /** mode: 0 = all, 1 = none, 2 = invert. Applies to visible rows only. */
    private void selectVisible(int mode) {
        for (Row row : _rows) {
            if (row.view.getVisibility() != View.VISIBLE) {
                continue;
            }
            if (mode == 0) {
                row.checkBox.setChecked(true);
            } else if (mode == 1) {
                row.checkBox.setChecked(false);
            } else {
                row.checkBox.setChecked(!row.checkBox.isChecked());
            }
        }
        updateCount();
    }

    private void setSelectedScope(McpScope scope) {
        for (Row row : _rows) {
            if (row.checkBox.isChecked()) {
                _config.setScope(row.account.id, scope);
                row.spinner.setSelection(scopeIndex(scope), false);
            }
        }
        updateCount();
    }

    private void updateCount() {
        int selected = 0;
        int shared = 0;
        for (Row row : _rows) {
            if (row.checkBox.isChecked()) {
                selected++;
            }
            if (_config.scopeFor(row.account.id) != McpScope.NEVER) {
                shared++;
            }
        }
        _count.setText(getString(R.string.mcp_accounts_count, selected, shared, _rows.size()));
    }

    private void refreshAudit() {
        List<String> lines = _auditLog.readLines();
        if (lines.isEmpty()) {
            _auditView.setText(R.string.mcp_audit_empty);
            return;
        }
        Collections.reverse(lines);
        StringBuilder text = new StringBuilder();
        int limit = Math.min(lines.size(), 100);
        for (int i = 0; i < limit; i++) {
            text.append(lines.get(i)).append('\n');
        }
        _auditView.setText(text.toString());
    }

    private void exportAuditLog() {
        try {
            File source = _auditLog.getFile();
            if (!source.exists() || source.length() == 0) {
                Toast.makeText(requireContext(), R.string.mcp_audit_empty,
                        Toast.LENGTH_SHORT).show();
                return;
            }
            // file_paths.xml exposes cache/export/ through the FileProvider.
            File dir = new File(requireContext().getCacheDir(), "export");
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("Could not create export directory");
            }
            File dest = new File(dir, "mcp-audit.jsonl");
            try (FileInputStream in = new FileInputStream(source);
                 FileOutputStream out = new FileOutputStream(dest)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
            }
            Uri uri = FileProvider.getUriForFile(requireContext(),
                    BuildConfig.FILE_PROVIDER_AUTHORITY, dest);
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("application/json");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, getString(R.string.mcp_audit_title)));
        } catch (IOException e) {
            Toast.makeText(requireContext(), R.string.mcp_audit_export_failed,
                    Toast.LENGTH_LONG).show();
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
