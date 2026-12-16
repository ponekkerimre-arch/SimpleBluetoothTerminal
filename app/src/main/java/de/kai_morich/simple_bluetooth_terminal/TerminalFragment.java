package de.kai_morich.simple_bluetooth_terminal;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.text.Editable;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.method.ScrollingMovementMethod;
import android.text.style.ForegroundColorSpan;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

public class TerminalFragment extends Fragment implements ServiceConnection, SerialListener {

    private enum Connected { False, Pending, True }
    private static final int CREATE_LOG_FILE_REQUEST = 1001;
    private static final int MACRO_COUNT = 10;

    private String deviceAddress;
    private SerialService service;

    private TextView receiveText;
    private TextView sendText;
    private TextUtil.HexWatcher hexWatcher;
    private TextView satBox;
    private TextView csqBox;
    private TextView zone1Box;
    private TextView zone2Box;


    private Connected connected = Connected.False;
    private boolean initialStart = true;
    private boolean hexEnabled = false;
    private boolean pendingNewline = false;
    private String newline = TextUtil.newline_crlf;
    private int highlightColor = 0;

    private boolean isPaused = false;
    private final SpannableStringBuilder pausedBuffer = new SpannableStringBuilder();
    private Button pauseBtn;

    private boolean isLogging = false;
    private OutputStream logOutputStream = null;
    private Button logBtn;
    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
        setRetainInstance(true);
        deviceAddress = getArguments().getString("device");
    }

    @Override
    public void onDestroy() {
        stopLogging();
        if (connected != Connected.False)
            disconnect();
        getActivity().stopService(new Intent(getActivity(), SerialService.class));
        super.onDestroy();
    }

    @Override
    public void onStart() {
        super.onStart();
        if(service != null)
            service.attach(this);
        else
            getActivity().startService(new Intent(getActivity(), SerialService.class));
    }

    @Override
    public void onStop() {
        if(service != null && !getActivity().isChangingConfigurations())
            service.detach();
        super.onStop();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onAttach(@NonNull Activity activity) {
        super.onAttach(activity);
        getActivity().bindService(new Intent(getActivity(), SerialService.class), this, Context.BIND_AUTO_CREATE);
    }

    @Override
    public void onDetach() {
        try { getActivity().unbindService(this); } catch(Exception ignored) {}
        super.onDetach();
    }

    @Override
    public void onResume() {
        super.onResume();
        if(initialStart && service != null) {
            initialStart = false;
            getActivity().runOnUiThread(this::connect);
        }
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder binder) {
        service = ((SerialService.SerialBinder) binder).getService();
        service.attach(this);
        if(initialStart && isResumed()) {
            initialStart = false;
            getActivity().runOnUiThread(this::connect);
        }
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        service = null;
    }
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        try {
            View view = inflater.inflate(R.layout.fragment_terminal, container, false);
            receiveText = view.findViewById(R.id.receive_text);
            receiveText.setTextColor(getResources().getColor(R.color.colorRecieveText));
            receiveText.setMovementMethod(ScrollingMovementMethod.getInstance());

            satBox = view.findViewById(R.id.sat_box);
            csqBox = view.findViewById(R.id.csq_box);
            zone1Box = view.findViewById(R.id.zone1_box);
            zone2Box = view.findViewById(R.id.zone2_box);


            sendText = view.findViewById(R.id.send_text);
            hexWatcher = new TextUtil.HexWatcher(sendText);
            hexWatcher.enable(hexEnabled);
            sendText.addTextChangedListener(hexWatcher);
            sendText.setHint(hexEnabled ? "HEX mode" : "");

            View sendBtn = view.findViewById(R.id.send_btn);
            sendBtn.setOnClickListener(v -> send(sendText.getText().toString()));

            pauseBtn = view.findViewById(R.id.pause_btn);
            updatePauseButton();
            pauseBtn.setOnClickListener(v -> togglePause());

            logBtn = view.findViewById(R.id.log_btn);
            updateLogButton();
            logBtn.setOnClickListener(v -> toggleLogging());

            LinearLayout leftPanel = view.findViewById(R.id.left_panel);
            setupMacroButtons(leftPanel);

            return view;
        } catch (Throwable e) {
            TextView errView = new TextView(getActivity());
            errView.setTextColor(Color.RED);
            errView.setPadding(24, 24, 24, 24);
            errView.setText("HIBA: " + e.toString() + "\nOk: " + (e.getCause() != null ? e.getCause().toString() : "nincs"));
            return errView;
        }
    }
    private void setupMacroButtons(LinearLayout leftPanel) {
        SharedPreferences prefs = getActivity().getSharedPreferences("bt_macros", Context.MODE_PRIVATE);
        for (int i = 0; i < MACRO_COUNT; i++) {
            final int index = i;
            Button btn = new Button(getActivity());
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            params.topMargin = 4;
            btn.setLayoutParams(params);
            btn.setTextSize(11f);
            btn.setPadding(4, 4, 4, 4);
            btn.setAllCaps(false);

            String defaultName = "M" + (i + 1);
            String savedName = prefs.getString("name_" + i, defaultName);
            btn.setText(savedName);

            btn.setOnClickListener(v -> {
                String cmd = prefs.getString("cmd_" + index, "");
                if (cmd.isEmpty()) {
                    Toast.makeText(getActivity(), "Tartsd nyomva a beállításhoz!", Toast.LENGTH_SHORT).show();
                } else {
                    sendText.setText(cmd);
                    if (sendText instanceof EditText) {
                        ((EditText) sendText).setSelection(cmd.length());
                    }
                }
            });

            btn.setOnLongClickListener(v -> {
                showMacroEditDialog(index, btn, prefs);
                return true;
            });

            leftPanel.addView(btn);
        }
    }

    private void showMacroEditDialog(int index, Button btn, SharedPreferences prefs) {
        LinearLayout layout = new LinearLayout(getActivity());
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(40, 20, 40, 10);

        EditText nameInput = new EditText(getActivity());
        nameInput.setHint("Gomb neve (pl. CSQ)");
        nameInput.setText(prefs.getString("name_" + index, "M" + (index + 1)));
        layout.addView(nameInput);

        EditText cmdInput = new EditText(getActivity());
        cmdInput.setHint("Parancs (pl. AT+CSQ)");
        cmdInput.setText(prefs.getString("cmd_" + index, ""));
        layout.addView(cmdInput);

        new AlertDialog.Builder(getActivity())
                .setTitle("Makró " + (index + 1) + " szerkesztése")
                .setView(layout)
                .setPositiveButton("Mentés", (dialog, which) -> {
                    String newName = nameInput.getText().toString().trim();
                    if (newName.isEmpty()) newName = "M" + (index + 1);
                    String newCmd = cmdInput.getText().toString();
                    prefs.edit()
                            .putString("name_" + index, newName)
                            .putString("cmd_" + index, newCmd)
                            .apply();
                    btn.setText(newName);
                })
                .setNegativeButton("Mégse", null)
                .show();
    }

    private void togglePause() {
        isPaused = !isPaused;
        updatePauseButton();
        if (!isPaused && pausedBuffer.length() > 0) {
            receiveText.append(pausedBuffer);
            pausedBuffer.clear();
        }
    }

    private void updatePauseButton() {
        if (pauseBtn == null) return;
        if (isPaused) {
            pauseBtn.setText("FOLYTAT");
            pauseBtn.setBackgroundColor(Color.parseColor("#C62828"));
            pauseBtn.setTextColor(Color.WHITE);
        } else {
            pauseBtn.setText("PAUSE");
            pauseBtn.setBackgroundColor(Color.parseColor("#424242"));
            pauseBtn.setTextColor(Color.WHITE);
        }
    }

    private void toggleLogging() {
        if (isLogging) {
            stopLogging();
            Toast.makeText(getActivity(), "Naplózás leállítva", Toast.LENGTH_SHORT).show();
        } else {
            String timeStamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.getDefault()).format(new Date());
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("text/plain");
            intent.putExtra(Intent.EXTRA_TITLE, "bt_log_" + timeStamp + ".txt");
            startActivityForResult(intent, CREATE_LOG_FILE_REQUEST);
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == CREATE_LOG_FILE_REQUEST && resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
            try {
                Uri uri = data.getData();
                logOutputStream = getActivity().getContentResolver().openOutputStream(uri, "wa");
                isLogging = true;
                updateLogButton();
                writeToLog("=== Naplózás elindítva ===\n");
                Toast.makeText(getActivity(), "Naplózás elindítva", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(getActivity(), "Fájl hiba: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void stopLogging() {
        isLogging = false;
        updateLogButton();
        if (logOutputStream != null) {
            try {
                logOutputStream.flush();
                logOutputStream.close();
            } catch (Exception ignored) {}
            logOutputStream = null;
        }
    }

    private void updateLogButton() {
        if (logBtn == null) return;
        if (isLogging) {
            logBtn.setText("LOG: BE");
            logBtn.setBackgroundColor(Color.parseColor("#2E7D32"));
            logBtn.setTextColor(Color.WHITE);
        } else {
            logBtn.setText("LOG: KI");
            logBtn.setBackgroundColor(Color.parseColor("#424242"));
            logBtn.setTextColor(Color.WHITE);
        }
    }

    private void writeToLog(String text) {
        if (!isLogging || logOutputStream == null) return;
        try {
            logOutputStream.write(text.getBytes());
            logOutputStream.flush();
        } catch (Exception e) {
            stopLogging();
        }
    }
    @Override
    public void onCreateOptionsMenu(@NonNull Menu menu, MenuInflater inflater) {
        inflater.inflate(R.menu.menu_terminal, menu);
    }

    public void onPrepareOptionsMenu(@NonNull Menu menu) {
        menu.findItem(R.id.hex).setChecked(hexEnabled);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            menu.findItem(R.id.backgroundNotification).setChecked(service != null && service.areNotificationsEnabled());
        } else {
            menu.findItem(R.id.backgroundNotification).setChecked(true);
            menu.findItem(R.id.backgroundNotification).setEnabled(false);
        }
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.clear) {
            receiveText.setText("");
            pausedBuffer.clear();
            highlightColor = 0;
            return true;
        } else if (id == R.id.newline) {
            String[] newlineNames = getResources().getStringArray(R.array.newline_names);
            String[] newlineValues = getResources().getStringArray(R.array.newline_values);
            int pos = java.util.Arrays.asList(newlineValues).indexOf(newline);
            AlertDialog.Builder builder = new AlertDialog.Builder(getActivity());
            builder.setTitle("Newline");
            builder.setSingleChoiceItems(newlineNames, pos, (dialog, item1) -> {
                newline = newlineValues[item1];
                dialog.dismiss();
            });
            builder.create().show();
            return true;
        } else if (id == R.id.hex) {
            hexEnabled = !hexEnabled;
            sendText.setText("");
            hexWatcher.enable(hexEnabled);
            sendText.setHint(hexEnabled ? "HEX mode" : "");
            item.setChecked(hexEnabled);
            return true;
        } else if (id == R.id.backgroundNotification) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (!service.areNotificationsEnabled() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 0);
                } else {
                    showNotificationSettings();
                }
            }
            return true;
        } else {
            return super.onOptionsItemSelected(item);
        }
    }

    private void connect() {
        try {
            BluetoothAdapter bluetoothAdapter = BluetoothAdapter.getDefaultAdapter();
            BluetoothDevice device = bluetoothAdapter.getRemoteDevice(deviceAddress);
            status("connecting...");
            connected = Connected.Pending;
            SerialSocket socket = new SerialSocket(getActivity().getApplicationContext(), device);
            service.connect(socket);
        } catch (Exception e) {
            onSerialConnectError(e);
        }
    }

    private void disconnect() {
        connected = Connected.False;
        service.disconnect();
    }

    private void send(String str) {
        if(connected != Connected.True) {
            Toast.makeText(getActivity(), "not connected", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            String msg;
            byte[] data;
            if(hexEnabled) {
                StringBuilder sb = new StringBuilder();
                TextUtil.toHexString(sb, TextUtil.fromHexString(str));
                TextUtil.toHexString(sb, newline.getBytes());
                msg = sb.toString();
                data = TextUtil.fromHexString(msg);
            } else {
                msg = str;
                data = (str + newline).getBytes();
            }
            SpannableStringBuilder spn = new SpannableStringBuilder(msg + '\n');
            spn.setSpan(new ForegroundColorSpan(getResources().getColor(R.color.colorSendText)), 0, spn.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (isPaused) {
                pausedBuffer.append(spn);
            } else {
                receiveText.append(spn);
            }
            writeToLog(">> " + msg + "\n");
            service.write(data);
        } catch (Exception e) {
            onSerialIoError(e);
        }
    }
    private void receive(ArrayDeque<byte[]> datas) {
        SpannableStringBuilder spn = new SpannableStringBuilder();
        for (byte[] data : datas) {
            if (hexEnabled) {
                spn.append(TextUtil.toHexString(data)).append('\n');
            } else {
                String msg = new String(data);
                if (newline.equals(TextUtil.newline_crlf) && msg.length() > 0) {
                    msg = msg.replace(TextUtil.newline_crlf, TextUtil.newline_lf);
                    if (pendingNewline && msg.charAt(0) == '\n') {
                        if(spn.length() >= 2) {
                            spn.delete(spn.length() - 2, spn.length());
                        } else if (!isPaused) {
                            Editable edt = receiveText.getEditableText();
                            if (edt != null && edt.length() >= 2)
                                edt.delete(edt.length() - 2, edt.length());
                        }
                    }
                    pendingNewline = msg.charAt(msg.length() - 1) == '\r';
                }
                CharSequence formatted = TextUtil.toCaretString(msg, newline.length() != 0);
                int start = spn.length();
                spn.append(formatted);
                int end = spn.length();

                String addedText = spn.subSequence(start, end).toString();
                int pos = 0;
                while (pos < addedText.length()) {
                    if (highlightColor != 0) {
                        int nl = addedText.indexOf('\n', pos);
                        if (nl == -1) {
                            spn.setSpan(new ForegroundColorSpan(highlightColor), start + pos, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                            pos = addedText.length();
                        } else {
                            spn.setSpan(new ForegroundColorSpan(highlightColor), start + pos, start + nl + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                            highlightColor = 0;
                            pos = nl + 1;
                        }
                    } else {
                        String lowerText = addedText.toLowerCase();
                        String[] words = {"hello from", "ready for", "rx:", "+csq:"};
                        int[] colors = {
                            Color.RED,
                            Color.RED,
                            Color.parseColor("#4FC3F7"),
                            Color.YELLOW
                        };

                        int earliest = -1;
                        int matchedColor = 0;
                        for (int i = 0; i < words.length; i++) {
                            int idx = lowerText.indexOf(words[i], pos);
                            if (idx != -1 && (earliest == -1 || idx < earliest)) {
                                earliest = idx;
                                matchedColor = colors[i];
                            }
                        }

                        if (earliest == -1) {
                            break;
                        } else {
                            highlightColor = matchedColor;
                            pos = earliest;
                        }
                    }
                }

                String fullAddedLower = spn.subSequence(start, end).toString().toLowerCase();

                int satIdx = fullAddedLower.indexOf("sat=");
                while (satIdx != -1) {
                    int colorEnd = Math.min(fullAddedLower.length(), satIdx + 4 + 2);
                    int nextNl = fullAddedLower.indexOf('\n', satIdx);
                    if (nextNl != -1 && nextNl < colorEnd) {
                        colorEnd = nextNl;
                    }
                    spn.setSpan(new ForegroundColorSpan(Color.WHITE), start + satIdx, start + colorEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    satIdx = fullAddedLower.indexOf("sat=", colorEnd);
                }

                int satsIdx = fullAddedLower.indexOf("sats");
                while (satsIdx != -1) {
                    int colorStart = Math.max(0, satsIdx - 3);
                    int lastNl = fullAddedLower.lastIndexOf('\n', satsIdx);
                    if (lastNl != -1 && lastNl + 1 > colorStart) {
                        colorStart = lastNl + 1;
                    }
                    int colorEnd = satsIdx + 4;
                    spn.setSpan(new ForegroundColorSpan(Color.WHITE), start + colorStart, start + colorEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    satsIdx = fullAddedLower.indexOf("sats", colorEnd);
                }

                int satSlashIdx = fullAddedLower.indexOf("sat\\");
                while (satSlashIdx != -1) {
                    int colorStart = Math.max(0, satSlashIdx - 2);
                    int lastNl = fullAddedLower.lastIndexOf('\n', satSlashIdx);
                    if (lastNl != -1 && lastNl + 1 > colorStart) {
                        colorStart = lastNl + 1;
                    }
                    int colorEnd = satSlashIdx + 4;
                    spn.setSpan(new ForegroundColorSpan(Color.WHITE), start + colorStart, start + colorEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    satSlashIdx = fullAddedLower.indexOf("sat\\", colorEnd);
                }

                String originalAdded = spn.subSequence(start, end).toString();

                int csqPos = fullAddedLower.indexOf("+csq:");
                if (csqPos != -1) {
                    int valStart = csqPos + 5;
                    int valEnd = fullAddedLower.indexOf('\n', valStart);
                    if (valEnd == -1) valEnd = originalAdded.length();
                    String csqVal = originalAdded.substring(valStart, valEnd).trim();
                    if (!csqVal.isEmpty() && csqBox != null) {
                        csqBox.setText("CSQ: " + csqVal);
                    }
                }

                int satEqPos = fullAddedLower.indexOf("sat=");
                if (satEqPos != -1) {
                    int valStart = satEqPos + 4;
                    int valEnd = Math.min(originalAdded.length(), valStart + 3);
                    int nl = fullAddedLower.indexOf('\n', valStart);
                    if (nl != -1 && nl < valEnd) valEnd = nl;
                    String satVal = originalAdded.substring(valStart, valEnd).replaceAll("[^0-9]", "");
                    if (!satVal.isEmpty() && satBox != null) {
                        satBox.setText("SAT: " + satVal);
                    }
                }
                int satsPos = fullAddedLower.indexOf("sats");
                if (satsPos == -1) satsPos = fullAddedLower.indexOf("sat\\");
                if (satsPos != -1) {
                    int valStart = Math.max(0, satsPos - 3);
                    String rawBefore = originalAdded.substring(valStart, satsPos).replaceAll("[^0-9]", "");
                    if (!rawBefore.isEmpty() && satBox != null) {
                        satBox.setText("SAT: " + rawBefore);
                    }
                }

                int z1Pos = fullAddedLower.indexOf("zone 1:");
                if (z1Pos != -1) {
                    int z1Start = z1Pos + 7;
                    int z1End = Math.min(originalAdded.length(), z1Start + 6);
                    int nl1 = fullAddedLower.indexOf('\n', z1Start);
                    if (nl1 != -1 && nl1 < z1End) z1End = nl1;
                    String z1Val = originalAdded.substring(z1Start, z1End).trim();
                    if (zone1Box != null) {
                        zone1Box.setText("Zone 1: " + z1Val);
                    }
                    spn.setSpan(new ForegroundColorSpan(Color.parseColor("#FF9800")), start + z1Pos, start + z1End, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }

                int z2Pos = fullAddedLower.indexOf("zone 2:");
                if (z2Pos != -1) {
                    int z2Start = z2Pos + 7;
                    int z2End = Math.min(originalAdded.length(), z2Start + 6);
                    int nl2 = fullAddedLower.indexOf('\n', z2Start);
                    if (nl2 != -1 && nl2 < z2End) z2End = nl2;
                    String z2Val = originalAdded.substring(z2Start, z2End).trim();
                    if (zone2Box != null) {
                        zone2Box.setText("Zone 2: " + z2Val);
                    }
                    spn.setSpan(new ForegroundColorSpan(Color.parseColor("#FF9800")), start + z2Pos, start + z2End, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                  }
                }
            }
        }
        writeToLog(spn.toString());
        if (isPaused) {
            pausedBuffer.append(spn);
        } else {
            receiveText.append(spn);
        }
    }

        private void status(String str) {
        if (receiveText == null) return;
        SpannableStringBuilder spn = new SpannableStringBuilder(str + '\n');
        spn.setSpan(new ForegroundColorSpan(getResources().getColor(R.color.colorStatusText)), 0, spn.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        writeToLog("[STATUS] " + str + "\n");
        if (isPaused) {
            pausedBuffer.append(spn);
        } else {
            receiveText.append(spn);
        }
    }

    private void showNotificationSettings() {
        Intent intent = new Intent();
        intent.setAction("android.settings.APP_NOTIFICATION_SETTINGS");
        intent.putExtra("android.provider.extra.APP_PACKAGE", getActivity().getPackageName());
        startActivity(intent);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        if(Arrays.equals(permissions, new String[]{Manifest.permission.POST_NOTIFICATIONS}) &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !service.areNotificationsEnabled())
            showNotificationSettings();
    }

    @Override
    public void onSerialConnect() {
        status("connected");
        connected = Connected.True;
    }

    @Override
    public void onSerialConnectError(Exception e) {
        status("connection failed: " + e.getMessage());
        disconnect();
    }

    @Override
    public void onSerialRead(byte[] data) {
        ArrayDeque<byte[]> datas = new ArrayDeque<>();
        datas.add(data);
        receive(datas);
    }

    public void onSerialRead(ArrayDeque<byte[]> datas) {
        receive(datas);
    }

    @Override
    public void onSerialIoError(Exception e) {
        status("connection lost: " + e.getMessage());
        disconnect();
    }
}
