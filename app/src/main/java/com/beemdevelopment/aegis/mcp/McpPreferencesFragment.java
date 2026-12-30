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
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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
    // Account data is loaded once and rendered through a RecyclerView.
    // Inflating one row (with a Spinner) per account into a ScrollView
    // hung the screen on vaults with many entries (ANR/exit on device).
    private final List<McpVaultGateway.Account> _accounts = new ArrayList<>();
    private final List<McpVaultGateway.Account> _filtered = new ArrayList<>();
    private final Set<UUID> _selected = new HashSet<>();
    private final Map<UUID, McpScope> _scopes = new HashMap<>();
    private AccountsAdapter _adapter;
    private boolean _accountsLoaded;

    private TextView _status;
    private MaterialSwitch _toggle;
    private EditText _port;
    private EditText _search;
    private TextView _count;
    private RecyclerView _accountsView;
    private TextView _accountsLocked;
    private TextView _auditView;
    private TextView _auditSize;
    private TextView _diagnostics;
    private TextView _testResult;
    private boolean _bindingToggle;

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
        _accountsView = view.findViewById(R.id.mcp_accounts);
        _accountsLocked = view.findViewById(R.id.mcp_accounts_locked);
        _adapter = new AccountsAdapter();
        _accountsView.setLayoutManager(new LinearLayoutManager(requireContext()));
        _accountsView.setAdapter(_adapter);
        _auditView = view.findViewById(R.id.mcp_audit);
        _auditSize = view.findViewById(R.id.mcp_audit_size);
        _diagnostics = view.findViewById(R.id.mcp_diagnostics);
        _testResult = view.findViewById(R.id.mcp_test_result);

        _toggle.setOnCheckedChangeListener((button, checked) -> {
            if (!_bindingToggle) {
                setServerEnabled(checked);
            }
        });
        view.findViewById(R.id.mcp_port_apply).setOnClickListener(v -> applyPort());
        view.findViewById(R.id.mcp_token_copy).setOnClickListener(v -> copyToken());
        view.findViewById(R.id.mcp_token_qr).setOnClickListener(v -> showTokenQr());
        view.findViewById(R.id.mcp_token_regenerate).setOnClickListener(v -> confirmRegenerate());
        view.findViewById(R.id.mcp_test_connection).setOnClickListener(v -> testConnection());
        view.findViewById(R.id.mcp_select_all).setOnClickListener(v -> selectVisible(0));
        view.findViewById(R.id.mcp_select_none).setOnClickListener(v -> selectVisible(1));
        view.findViewById(R.id.mcp_select_invert).setOnClickListener(v -> selectVisible(2));
        view.findViewById(R.id.mcp_set_auto).setOnClickListener(v -> setSelectedScope(McpScope.AUTO));
        view.findViewById(R.id.mcp_set_approval)
                .setOnClickListener(v -> setSelectedScope(McpScope.APPROVAL));
        view.findViewById(R.id.mcp_set_never).setOnClickListener(v -> setSelectedScope(McpScope.NEVER));
        view.findViewById(R.id.mcp_audit_export).setOnClickListener(v -> exportAuditLog());
        view.findViewById(R.id.mcp_audit_clear).setOnClickListener(v -> confirmClearAudit());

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
            // Status only: rebuilding the account list on every resume was
            // half of the hang. Reload accounts only if they never loaded
            // (vault was locked when the screen first opened).
            // Enabled state persists across process death; the service
            // does not. Restart it when the user returns to this screen
            // instead of showing a dead toggle that claims to be on.
            if (_config.isEnabled() && !McpServerService.isRunning()) {
                McpServerService.start(requireContext());
                _status.postDelayed(this::refreshStatus, 300);
            }
            refreshStatus();
            refreshDiagnostics();
            if (!_accountsLoaded) {
                refreshAccounts();
            }
        }
    }

    private void refresh() {
        _bindingToggle = true;
        _toggle.setChecked(_config.isEnabled());
        _bindingToggle = false;
        _port.setText(String.valueOf(_config.getPort()));
        refreshStatus();
        refreshDiagnostics();
        refreshAccounts();
        refreshAudit();
    }

    /**
     * Version + token fingerprint + last regenerate time. The fingerprint
     * must visibly change after regenerate; comparing it with the server
     * fingerprint (test connection / audit log) tells whether this screen
     * and the listening server hold the same token.
     */
    private void refreshDiagnostics() {
        if (_diagnostics == null) {
            return;
        }
        String token = _config.storedToken();
        if (token == null) {
            _diagnostics.setText(getString(R.string.mcp_diagnostics_no_token,
                    BuildConfig.VERSION_NAME));
            return;
        }
        long updatedAt = _config.tokenUpdatedAt();
        String updated = updatedAt > 0
                ? java.text.DateFormat.getDateTimeInstance(
                        java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM)
                        .format(new java.util.Date(updatedAt))
                : "-";
        _diagnostics.setText(getString(R.string.mcp_diagnostics,
                BuildConfig.VERSION_NAME, McpConfig.fingerprint(token), updated));
    }

    private void testConnection() {
        int port = McpServerService.isRunning()
                ? McpServerService.getRunningPort() : _config.getPort();
        String token = _config.storedToken();
        String storedFp = McpConfig.fingerprint(token);
        _testResult.setText(R.string.mcp_test_running);
        new Thread(() -> {
            McpConnectionTester.Result result = McpConnectionTester.test(port, token);
            if (getView() == null) {
                return;
            }
            getView().post(() -> {
                switch (result.outcome) {
                    case OK:
                        _testResult.setText(getString(R.string.mcp_test_ok, port, storedFp));
                        break;
                    case UNAUTHORIZED:
                        _testResult.setText(getString(R.string.mcp_test_unauthorized,
                                storedFp,
                                result.serverFingerprint != null
                                        ? result.serverFingerprint : "unknown"));
                        break;
                    case UNREACHABLE:
                        _testResult.setText(getString(R.string.mcp_test_unreachable, port));
                        break;
                    default:
                        _testResult.setText(getString(R.string.mcp_test_error,
                                result.httpStatus, port));
                        break;
                }
                refreshDiagnostics();
                refreshAudit();
            });
        }, "mcp-test-connection").start();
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
            try {
                _config.ensureToken();
            } catch (IllegalStateException e) {
                _config.setEnabled(false);
                _bindingToggle = true;
                _toggle.setChecked(false);
                _bindingToggle = false;
                Toast.makeText(requireContext(), R.string.mcp_token_regenerate_failed,
                        Toast.LENGTH_LONG).show();
                refreshDiagnostics();
                return;
            }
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
        String token;
        try {
            token = _config.ensureToken();
        } catch (IllegalStateException e) {
            Toast.makeText(requireContext(), R.string.mcp_token_regenerate_failed,
                    Toast.LENGTH_LONG).show();
            return;
        }
        ClipboardManager clipboard = (ClipboardManager)
                requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("Aegis MCP pairing token", token));
        // Verify by reading the clipboard back: some OEM clipboards
        // silently keep the previous clip, which looks exactly like
        // "token tetap" after regenerate.
        boolean verified = false;
        ClipData clip = clipboard.getPrimaryClip();
        if (clip != null && clip.getItemCount() > 0) {
            CharSequence text = clip.getItemAt(0).getText();
            verified = text != null && token.contentEquals(text);
        }
        refreshDiagnostics();
        Toast.makeText(requireContext(),
                verified ? R.string.mcp_token_copied : R.string.mcp_token_copy_failed,
                verified ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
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
        } catch (WriterException | JSONException | IllegalStateException e) {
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
                    // so the old token stops working immediately. Readback
                    // is verified inside regenerateToken; never toast a
                    // false success.
                    try {
                        _config.regenerateToken();
                        refreshDiagnostics();
                        Toast.makeText(requireContext(), R.string.mcp_token_regenerated,
                                Toast.LENGTH_SHORT).show();
                    } catch (IllegalStateException e) {
                        refreshDiagnostics();
                        Toast.makeText(requireContext(),
                                R.string.mcp_token_regenerate_failed,
                                Toast.LENGTH_LONG).show();
                    }
                })
                .show();
    }

    private void refreshAccounts() {
        _accounts.clear();
        _filtered.clear();
        _selected.clear();
        _scopes.clear();
        if (!_vaultManager.isVaultLoaded()) {
            _accountsLoaded = false;
            _accountsView.setVisibility(View.GONE);
            _accountsLocked.setVisibility(View.VISIBLE);
            _adapter.notifyDataSetChanged();
            updateCount();
            return;
        }
        _accountsLocked.setVisibility(View.GONE);
        _accountsView.setVisibility(View.VISIBLE);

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
        _accounts.addAll(accounts);
        for (McpVaultGateway.Account account : _accounts) {
            _scopes.put(account.id, _config.scopeFor(account.id));
        }
        _accountsLoaded = true;
        applySearchFilter();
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
        _filtered.clear();
        for (McpVaultGateway.Account account : _accounts) {
            if (needle.isEmpty()
                    || account.issuer.toLowerCase(Locale.ROOT).contains(needle)
                    || account.name.toLowerCase(Locale.ROOT).contains(needle)
                    || account.type.toLowerCase(Locale.ROOT).contains(needle)) {
                _filtered.add(account);
            }
        }
        _adapter.notifyDataSetChanged();
        updateCount();
    }

    /** mode: 0 = all, 1 = none, 2 = invert. Applies to visible rows only. */
    private void selectVisible(int mode) {
        for (McpVaultGateway.Account account : _filtered) {
            if (mode == 0) {
                _selected.add(account.id);
            } else if (mode == 1) {
                _selected.remove(account.id);
            } else if (!_selected.remove(account.id)) {
                _selected.add(account.id);
            }
        }
        _adapter.notifyDataSetChanged();
        updateCount();
    }

    private void setSelectedScope(McpScope scope) {
        Map<UUID, McpScope> changes = new HashMap<>();
        for (UUID id : _selected) {
            if (_scopes.get(id) != scope) {
                _scopes.put(id, scope);
                changes.put(id, scope);
            }
        }
        if (!changes.isEmpty()) {
            _config.setScopes(changes);
        }
        _adapter.notifyDataSetChanged();
        updateCount();
    }

    private void updateCount() {
        int shared = 0;
        for (McpScope scope : _scopes.values()) {
            if (scope != McpScope.NEVER) {
                shared++;
            }
        }
        _count.setText(getString(R.string.mcp_accounts_count,
                _selected.size(), shared, _accounts.size()));
    }

    private class AccountsAdapter extends RecyclerView.Adapter<AccountsAdapter.Holder> {
        private final String[] _scopeLabels = new String[SCOPE_ORDER.length];

        AccountsAdapter() {
            // Labels resolved lazily in onCreateViewHolder: fragment may
            // not be attached yet when the adapter is constructed.
        }

        class Holder extends RecyclerView.ViewHolder {
            final CheckBox checkBox;
            final TextView issuer;
            final TextView detail;
            final Spinner spinner;
            boolean binding;

            Holder(View itemView, CheckBox checkBox, TextView issuer,
                   TextView detail, Spinner spinner) {
                super(itemView);
                this.checkBox = checkBox;
                this.issuer = issuer;
                this.detail = detail;
                this.spinner = spinner;
            }
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context context = parent.getContext();
            if (_scopeLabels[0] == null) {
                _scopeLabels[0] = getString(R.string.mcp_scope_auto);
                _scopeLabels[1] = getString(R.string.mcp_scope_approval);
                _scopeLabels[2] = getString(R.string.mcp_scope_never);
            }
            LinearLayout layout = new LinearLayout(context);
            layout.setOrientation(LinearLayout.HORIZONTAL);
            layout.setGravity(android.view.Gravity.CENTER_VERTICAL);
            layout.setPadding(0, dp(6), 0, dp(6));
            layout.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));

            CheckBox checkBox = new CheckBox(context);
            layout.addView(checkBox);

            LinearLayout labels = new LinearLayout(context);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView issuer = new TextView(context);
            issuer.setTextAppearance(android.R.style.TextAppearance_Medium);
            TextView detail = new TextView(context);
            detail.setTextAppearance(android.R.style.TextAppearance_Small);
            labels.addView(issuer);
            labels.addView(detail);
            layout.addView(labels);

            Spinner spinner = new Spinner(context);
            ArrayAdapter<String> adapter = new ArrayAdapter<>(context,
                    android.R.layout.simple_spinner_item, _scopeLabels);
            adapter.setDropDownViewResource(
                    android.R.layout.simple_spinner_dropdown_item);
            spinner.setAdapter(adapter);
            layout.addView(spinner);

            Holder holder = new Holder(layout, checkBox, issuer, detail, spinner);
            checkBox.setOnCheckedChangeListener((button, checked) -> {
                if (holder.binding) {
                    return;
                }
                int pos = holder.getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION) {
                    return;
                }
                UUID id = _filtered.get(pos).id;
                if (checked) {
                    _selected.add(id);
                } else {
                    _selected.remove(id);
                }
                updateCount();
            });
            spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parentView, View view,
                                           int position, long id) {
                    // Initial/bind callbacks must not write config: with
                    // many accounts that was a write + recount per row.
                    if (holder.binding) {
                        return;
                    }
                    int pos = holder.getBindingAdapterPosition();
                    if (pos == RecyclerView.NO_POSITION) {
                        return;
                    }
                    McpVaultGateway.Account account = _filtered.get(pos);
                    McpScope scope = SCOPE_ORDER[position];
                    if (_scopes.get(account.id) != scope) {
                        _scopes.put(account.id, scope);
                        _config.setScope(account.id, scope);
                        updateCount();
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> parentView) {
                }
            });
            return holder;
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            McpVaultGateway.Account account = _filtered.get(position);
            holder.binding = true;
            holder.checkBox.setChecked(_selected.contains(account.id));
            holder.issuer.setText(account.issuer.isEmpty() ? account.name : account.issuer);
            holder.detail.setText(account.name + " \u00b7 "
                    + account.type.toUpperCase(Locale.ROOT));
            holder.spinner.setSelection(
                    scopeIndex(_scopes.getOrDefault(account.id, McpScope.NEVER)), false);
            holder.binding = false;
        }

        @Override
        public int getItemCount() {
            return _filtered.size();
        }
    }

    private void refreshAudit() {
        // Tail-only, off the main thread: a grown audit log must never
        // block opening this screen.
        new Thread(() -> {
            List<String> lines = _auditLog.readTail(100);
            int count = _auditLog.countLines();
            long bytes = _auditLog.sizeBytes();
            Collections.reverse(lines);
            String text = lines.isEmpty() ? null : String.join("\n", lines);
            if (getView() == null) {
                return;
            }
            getView().post(() -> {
                if (_auditView == null) {
                    return;
                }
                _auditView.setText(text != null ? text
                        : getString(R.string.mcp_audit_empty));
                _auditSize.setText(getString(R.string.mcp_audit_size, count,
                        android.text.format.Formatter.formatShortFileSize(
                                requireContext(), bytes)));
            });
        }, "mcp-audit-load").start();
    }

    private void confirmClearAudit() {
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.mcp_audit_clear_title)
                .setMessage(R.string.mcp_audit_clear_text)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.mcp_audit_clear, (dialog, which) -> {
                    _auditLog.clear();
                    Toast.makeText(requireContext(), R.string.mcp_audit_cleared,
                            Toast.LENGTH_SHORT).show();
                    refreshAudit();
                })
                .show();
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
