package com.axelsarassamit.gx12;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.text.InputType;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.Chronometer;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends android.app.Activity {
    private static final String REPOSITORY = "axelsarassamit/RideDeck";
    private static final String DASH_PACKAGE = DashPackageVerifier.PACKAGE_NAME;
    private static final int REQUEST_BLUETOOTH = 12;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView deviceStatus;
    private TextView updateStatus;
    private TextView trackStatus, trackArtist, musicSource;
    private PlaybackTimelineView playbackTimeline;
    private android.app.Dialog voiceReplyReview;
    private TextView messagePreview;
    private TextView messageSource;
    private TextView dockMessage;
    private Button playPauseButton;
    private Button previousButton;
    private Button nextButton;
    private android.widget.ImageView albumArt;
    private boolean externalVoiceDeparted;
    private HeadsetMicRoute headsetMic;
    private Runnable pendingHeadsetVoice;
    private int pendingVoiceOperation;
    private GX12NotificationListener.NotificationPreview reviewTarget;
    private EditText reviewDraft;
    private static final class RetainedUi {
        GX12NotificationListener.NotificationPreview voiceTarget, reviewTarget;
        String draft;
        int voiceOperation;
    }
    private android.speech.tts.TextToSpeech speech;
    private boolean speechReady;
    private String messageApp;
    private GX12NotificationListener.NotificationPreview voiceReplyTarget;
    private GX12NotificationListener.NotificationPreview newestSeen;
    private boolean setupVisible;
    private boolean cockpitVisible;
    private Chronometer rideClock;
    private TextView rideButton;
    private Button dashButton;
    private DashRideControls dashControls;
    private DashRecordingClient.StatusListener dashStatusListener;
    private DashRecordingClient.Listener dashPreview;
    private android.app.Dialog messageReaderDialog;
    private long dashRecordingRequestedAt;
    private boolean dashRecordingConfirmed;
    private boolean dashRecordingStatusFresh;
    private boolean dashRecordingAccepted;
    private boolean dashRecordingStarting;
    private String dashRecordingMessage = "";
    private boolean dashInstalled;
    private boolean activityResumed;
    private boolean pendingDashAutoOpen;
    private int dashAutoOpenPollCount;
    private final Runnable dashAutoOpenPoll = () -> pollDashAutoOpen();
    private volatile File downloadedApk;
    private volatile HttpURLConnection activeUpdateConnection;
    private volatile long updateDeadline;
    private boolean checkingUpdate;
    private MediaController mediaController;
    private BluetoothProfile a2dpProfile;
    private BluetoothProfile headsetProfile;
    private boolean a2dpRequested;
    private boolean headsetRequested;
    private final BluetoothProfile.ServiceListener profileListener = new BluetoothProfile.ServiceListener() {
        @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
            if (profile == BluetoothProfile.A2DP) { a2dpProfile = proxy; a2dpRequested = true; }
            if (profile == BluetoothProfile.HEADSET) { headsetProfile = proxy; headsetRequested = true; }
            showBluetoothConnection();
        }
        @Override public void onServiceDisconnected(int profile) {
            if (profile == BluetoothProfile.A2DP) { a2dpProfile = null; a2dpRequested = false; }
            if (profile == BluetoothProfile.HEADSET) { headsetProfile = null; headsetRequested = false; }
            showBluetoothConnection();
        }
    };
    private final Runnable trackRefresh = new Runnable() {
        @Override public void run() {
            GX12NotificationListener.recover(MainActivity.this);
            refreshMediaSession();
            refreshWhatsAppPreview();
            if (setupVisible) refreshDeviceStatus();
            refreshRideSessionUi();
            handler.postDelayed(this, 2500);
        }
    };

    @Override protected void onCreate(Bundle state) {
        RideAppearance.prepare(this); super.onCreate(state);
        setupState = state;
        if (state != null && state.getBoolean("dash_recording_requested", false))
            dashRecordingRequestedAt = android.os.SystemClock.elapsedRealtime();
        Object retained = getLastNonConfigurationInstance();
        if (retained instanceof GX12NotificationListener.NotificationPreview) voiceReplyTarget = (GX12NotificationListener.NotificationPreview) retained;
        if (retained instanceof RetainedUi) {
            RetainedUi ui = (RetainedUi) retained;
            voiceReplyTarget = ui.voiceTarget;
            pendingVoiceOperation = ui.voiceOperation;
        }
        headsetMic = new HeadsetMicRoute(this);
        dashInstalled = DashPackageVerifier.isInstalledAndSigned(this);
        if (this instanceof SetupActivity) buildSetupScreen();
        else if (state != null && state.getBoolean("setup_visible", false)) buildSetupScreen();
        else if ("android.app.action.AUTOMATIC_ZEN_RULE".equals(getIntent().getAction())) buildSetupScreen();
        else buildScreen();
        refreshDeviceStatus();
        if (retained instanceof RetainedUi) {
            RetainedUi ui = (RetainedUi) retained;
            if (ui.reviewTarget != null) handler.post(() -> {
                if (!isFinishing() && !isDestroyed()) confirmVoiceReply(ui.reviewTarget, ui.draft);
            });
        }
        if (!(this instanceof SetupActivity)) StartupReveal.show(this,state,"Standard",RideStyle.BACKGROUND,RideTheme.accent(this),RideStyle.TEXT,()->GX12NotificationListener.activeCall!=null || getSystemService(android.media.AudioManager.class).getMode()!=android.media.AudioManager.MODE_NORMAL);
    }

    @Override protected void onStart() {
        super.onStart();
        GX12NotificationListener.activityVisible(true); RideQuietMode.visibility(this, true);
        handler.post(callRefresh);
    }
    @Override protected void onStop() {
        handler.removeCallbacks(callRefresh);
        GX12NotificationListener.activityVisible(false); RideQuietMode.visibility(this, false);
        super.onStop();
    }
    private final Runnable callRefresh = new Runnable() {
        @Override public void run() {
            refreshCallPanel(); handler.postDelayed(this, 500);
        }
    };

    private LinearLayout callPanel;
    private LinearLayout musicPanel;
    private LinearLayout messagePanel;
    private boolean compactCall;
    private GX12NotificationListener.NotificationPreview renderedCall;
    private void refreshCallPanel() {
        GX12NotificationListener.refreshCallsIfDue();
        if (callPanel == null) return;
        GX12NotificationListener.NotificationPreview call = GX12NotificationListener.activeCall;
        if (messagePanel != null) messagePanel.setVisibility(call == null ? View.VISIBLE : View.GONE);
        if (call == renderedCall) return;
        renderedCall = call;
        callPanel.removeAllViews();
        callPanel.setVisibility(call == null ? View.GONE : View.VISIBLE);
        if (call == null) return;
        if (headsetMic != null) headsetMic.release();
        if (speech != null) speech.stop();
        TextView caller = text(IncomingCallPolicy.heading(call.incoming,call.callType) + " · " + call.appName + "\n" + (call.callerName.isEmpty()?call.title:call.callerName), compactCall ? 18 : 24, RideStyle.TEXT, true);
        caller.setMaxLines(compactCall ? 2 : 4);
        caller.setEllipsize(android.text.TextUtils.TruncateAt.END);
        callPanel.addView(caller, compactCall ? new LinearLayout.LayoutParams(0, -2, 1)
            : new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout actions = new LinearLayout(this);
        if (call.callActions != null) for (android.app.Notification.Action action : call.callActions) {
            if (action == null || action.actionIntent == null || action.getRemoteInputs() != null) continue;
            Button control = rideAction(action.title == null ? "Call control" : action.title.toString(), false);
            control.setOnClickListener(v -> {
                if (GX12NotificationListener.activeCall != call) return;
                try { action.actionIntent.send(); }
                catch (android.app.PendingIntent.CanceledException error) {
                    android.widget.Toast.makeText(this, "Call control expired. Open the call screen.", android.widget.Toast.LENGTH_LONG).show();
                }
            });
            actions.addView(control, rideWeight(56));
        }
        if (call.open != null) {
            Button open = rideAction("Open call", true);
            open.setOnClickListener(v -> {
                if (GX12NotificationListener.activeCall != call) return;
                try { call.open.send(); } catch (android.app.PendingIntent.CanceledException ignored) { }
            });
            actions.addView(open, rideWeight(56));
        }
        callPanel.addView(actions, compactCall ? new LinearLayout.LayoutParams(dp(200), -2) : new LinearLayout.LayoutParams(-1, -2));
    }

    @Override protected void onResume() {
        super.onResume();
        if (refreshAfterSetup && !(this instanceof SetupActivity)) { refreshAfterSetup = false; buildScreen(); }
        RideQuietMode.refresh(this);
        boolean previouslyDashInstalled = dashInstalled;
        refreshDashInstallation();
        if (this instanceof SetupActivity && previouslyDashInstalled != dashInstalled) buildSetupScreen();
        activityResumed = true;
        dashRecordingStatusFresh = false;
        dashRecordingConfirmed = false;
        updateDashRecordingIndicator(dashRecordingAccepted, false, false, "Checking Dash camera status.");
        ensureDashRecordingStatusMonitor();
        DashRecordingClient.refreshStatus(this, dashRecordingRequestedAt > 0L);
        DashRecordingClient.refreshPreview();
        refreshRideSessionUi();
        if (dashControls != null && dashControls.isShowing()) {
            dashControls.show();
            SharedPreferences rideState = getPreferences(0);
            if (dashRecordingRequestedAt > 0L
                    && rideState.getBoolean(RideSessionState.PREF_RUNNING, false)
                    && RideDashLeaseService.isRunning()) {
                DashRecordingClient.attachPreview(this, dashPreviewListener());
            }
        }
        if (externalVoiceDeparted) { headsetMic.release(); externalVoiceDeparted = false; }
        if (deviceStatus != null) refreshDeviceStatus();
        refreshWhatsAppPreview();
        if (downloadedApk != null && canInstallPackages()) openInstaller(downloadedApk);
        handler.removeCallbacks(trackRefresh);
        handler.post(trackRefresh);
    }

    @Override protected void onPause() {
        activityResumed = false;
        cancelDashAutoOpen();
        if (dashControls != null) dashControls.pause();
        DashRecordingClient.cancelPendingStartForHostPause(this);
        dashRecordingStatusFresh = false;
        dashRecordingConfirmed = false;
        if (headsetMic != null) { externalVoiceDeparted = headsetMic.listening(); headsetMic.cancelPending(); }
        handler.removeCallbacks(trackRefresh);
        SharedPreferences prefs = getPreferences(0);
        if (prefs.getBoolean(RideSessionState.PREF_RUNNING, false)) {
            long now = android.os.SystemClock.elapsedRealtime();
            long base = prefs.getLong(RideSessionState.PREF_BASE_ELAPSED, prefs.getLong(RideSessionState.PREF_ELAPSED, 0));
            long started = prefs.getLong(RideSessionState.PREF_STARTED_ELAPSED, now);
            prefs.edit().putLong(RideSessionState.PREF_ELAPSED, RideSessionState.elapsed(base, started, now)).apply();
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        cancelDashAutoOpen();
        if (!(this instanceof SetupActivity)) {
            DashRecordingClient.finishPreview(dashPreview);
            DashRecordingClient.clearStatusListener(dashStatusListener);
        }
        if (dashControls != null) { dashControls.dismiss(); dashControls = null; }
        if (messageReaderDialog != null) { messageReaderDialog.dismiss(); messageReaderDialog = null; }
        handler.removeCallbacksAndMessages(null);
        if (headsetMic != null) headsetMic.release();
        pendingHeadsetVoice = null;
        if (voiceReplyReview != null) voiceReplyReview.dismiss();
        HttpURLConnection update = activeUpdateConnection;
        if (update != null) update.disconnect();
        if (speech != null) { speech.stop(); speech.shutdown(); }
        worker.shutdownNow();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter != null) {
            try { if (a2dpProfile != null) adapter.closeProfileProxy(BluetoothProfile.A2DP, a2dpProfile); } catch (Exception ignored) { }
            try { if (headsetProfile != null) adapter.closeProfileProxy(BluetoothProfile.HEADSET, headsetProfile); } catch (Exception ignored) { }
        }
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) ScreenChrome.apply(getWindow(), !setupVisible);
    }

    private SetupMenu setupMenu;
    private Bundle setupState;
    private boolean refreshAfterSetup;
    private void buildSetupScreen() {
        if (!(this instanceof SetupActivity)) {
            refreshAfterSetup = true;
            startActivity(new Intent(this, SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        setupVisible = true; cockpitVisible = false;
        trackArtist = null; musicSource = null; playbackTimeline = null;
        albumArt = null; messagePreview = null; messageSource = null; dockMessage = null;
        trackStatus = null; previousButton = null; playPauseButton = null; nextButton = null;
        if (setupMenu != null) { setupState = new Bundle(); setupMenu.save(setupState); }
        setupMenu = new SetupMenu(this, "RideDeck", RideTheme.accent(this), false, setupState, this::finish);
        LinearLayout sections = new LinearLayout(this); sections.setOrientation(LinearLayout.VERTICAL);
        setupMenu.add("screen", "General", "Screen & layout", "Light or dark, colours and control placement");
        setupMenu.add("audio", "General", "Headset & sound", "Bluetooth connection and music player");
        setupMenu.add("power", "General", "Background & power", "Screen awake and background access");
        setupMenu.add("help", "General", "Help & app", "Permissions, app information and updates");
        setupMenu.add("calls", "Ride", "Calls & messages", "Caller announcements, messages and read-only email");
        setupMenu.add("navigation", "Ride", "Navigation", "Your external map app and split screen");
        LinearLayout page = setupGroup(sections, "Navigation", "Choose the map app for split screen", false);
        page.addView(text("Phone navigation with your chosen map app", 16, RideStyle.TEXT, true));
        Button navigation = button("CHOOSE MAP APP");
        navigation.setOnClickListener(v -> chooseMapApp());
        page.addView(navigation, buttonParams());
        Button funRide = button("GO FOR A FUN RIDE");
        funRide.setOnClickListener(v -> startActivity(new Intent(this, FunRideActivity.class)));
        page.addView(funRide, buttonParams());
        Button rideFiles = button("GPX & ride recap");
        rideFiles.setOnClickListener(v -> RideFilesActivity.open(this));
        page.addView(rideFiles, buttonParams());
        if (dashInstalled) {
            page = setupGroup(sections, "RideDeck Dash", "Start recording after Start or Resume", false);
            CheckBox autoOpenDash = new CheckBox(this);
            autoOpenDash.setText("Start Dash recording automatically on ride start or resume");
            autoOpenDash.setTextColor(RideStyle.TEXT);
            autoOpenDash.setTextSize(16);
            if (Build.VERSION.SDK_INT >= 21) {
                autoOpenDash.setButtonTintList(android.content.res.ColorStateList.valueOf(RideTheme.accent(this)));
            }
            autoOpenDash.setChecked(RidePreferences.autoOpenDashOnRide(this));
            autoOpenDash.setOnCheckedChangeListener((button, checked) ->
                RidePreferences.setAutoOpenDashOnRide(this, checked));
            page.addView(autoOpenDash, buttonParams());
            page.addView(text("Dash recording uses its own camera settings and power checks. RideDeck shows a live angle preview.", 14, RideStyle.MUTED, false));
        }
        page = setupGroup(sections, "Cockpit appearance", "Music player, colours, messages and control placement", false);
        setupAction(page, "Appearance and colour theme", () -> RideAppearance.show(this));
        setupAction(page, "Phone mount", () -> choosePersonalization(0));
        setupAction(page, "Panel placement", () -> showLayoutChoice());
        page = setupGroup(sections, "Keep running", "Screen awake and background access", false);
        page.addView(text("RideDeck keeps the screen awake while open. Manage background access in your phone's app settings.", 14, RideStyle.MUTED, false));
        setupAction(page, "Phone app settings", () -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))));
        page = setupGroup(sections, "Permissions & quiet mode", "Music and messages, notifications and interruption control", false);
        CheckBox announceCallers = new CheckBox(this); announceCallers.setText("Announce incoming caller names"); announceCallers.setTextColor(RideStyle.TEXT); announceCallers.setTextSize(16);
        announceCallers.setChecked(RidePreferences.prefs(this).getBoolean("announce_callers",true));
        announceCallers.setOnCheckedChangeListener((button,checked)->RidePreferences.prefs(this).edit().putBoolean("announce_callers",checked).apply());
        page.addView(announceCallers,buttonParams());
        page.addView(text("Names only, never phone numbers. Uses the current audio output and volume. RideDeck quiet mode pauses during calls. Email previews are read only.",14,RideStyle.MUTED,false));
        setupAction(page, "Messages and read-only email", () -> chooseMessageApps());
        setupAction(page, "Reply method", () -> choosePersonalization(3));
        page = setupGroup(sections, "App & updates", "Permissions and app information", false);
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
            Button quiet = button(nm.isNotificationPolicyAccessGranted() ? "QUIET MODE ENABLED" : "ENABLE QUIET MODE");
            quiet.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle("Quiet mode while RideDeck is open")
                .setMessage("Allow Do Not Disturb access for RideDeck. It suppresses notification sounds and pop-ups while this app is visible, including split view. Calls, music and alarms remain allowed. Messages still appear here. Leaving RideDeck disables its quiet mode.")
                .setPositiveButton("Open settings", (dialog, which) -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)))
                .setNegativeButton("Close", null).show());
            page.addView(quiet, buttonParams());
        }
        Button access = button("MUSIC + MESSAGE ACCESS"); access.setOnClickListener(v -> openNotificationAccess());
        page.addView(access, buttonParams());
        LinearLayout permissionPage = page;
        page = setupGroup(sections, "Bluetooth & headset", "Pair devices and check your audio connection", false);
        setupAction(page, "Music player", () -> chooseMusicPlayer());
        deviceStatus = text("Checking headset...", 14, RideStyle.TEXT, false);
        addCockpitCard(page, "CONNECTIONS", deviceStatus);
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            Button nearby = button("ALLOW NEARBY DEVICES");
            nearby.setOnClickListener(v -> requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQUEST_BLUETOOTH));
            page.addView(nearby, buttonParams());
        }
        Button bluetooth = button("BLUETOOTH SETTINGS"); bluetooth.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        page.addView(bluetooth, buttonParams());
        page = setupGroup(sections, "Help & diagnostics", "Review a sanitized report before sharing", false);
        setupAction(page, "Review bug report", this::showBugReport);
        Button notifications = button("Allow app notifications"); notifications.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 24);
            else android.widget.Toast.makeText(this, "App notifications are available on this Android version.", android.widget.Toast.LENGTH_SHORT).show();
        }); permissionPage.addView(notifications, buttonParams());
        page = setupGroup(sections, "App & updates", "Installed version, updates and app information", false);
        updateStatus = text("Installed " + appVersion(), 14, RideStyle.TEXT, false);
        addCockpitCard(page, "APP UPDATES", updateStatus);
        Button update = button("CHECK FOR UPDATES"); update.setOnClickListener(v -> checkForUpdate()); page.addView(update, buttonParams());
        page.addView(text("Install updates while parked. Android may show an installation confirmation and a Google Play Protect scan. These screens are controlled by Android.", 14, RideStyle.MUTED, false));
        Button about = button("ABOUT"); about.setOnClickListener(v -> showAbout()); page.addView(about, buttonParams());
        styleSetupActions(sections);
        setContentView(setupMenu.view()); ScreenChrome.apply(getWindow(), false); setupMenu.show();
    }

    @Override public void onBackPressed() {
        if (RainLock.active(this)) return;
        if (setupVisible && setupMenu != null && setupMenu.back()) return;
        super.onBackPressed();
    }

    private void setupAction(LinearLayout page, String label, Runnable action) {
        Button button = button(label); button.setOnClickListener(v -> action.run()); page.addView(button, buttonParams());
    }

    private LinearLayout setupGroup(LinearLayout parent, String title, String summary, boolean expanded) {
        String id;
        switch (title) {
            case "Cockpit appearance": id="screen"; break;
            case "Bluetooth & headset": id="audio"; break;
            case "Keep running": id="power"; break;
            case "Permissions & quiet mode": id="calls"; break;
            case "Navigation": id="navigation"; break;
            case "Yamaha bike display": id="bike"; break;
            case "Bike data & ride book": id="data"; break;
            case "Help & diagnostics": id="help"; break;
            case "RideDeck Dash": id="dash"; break;
            default: id="help";
        }
        String section = id.equals("navigation") ? "Ride" : id.equals("bike") || id.equals("data") || id.equals("tests") ? "Yamaha" : id.equals("calls") || id.equals("dash") ? "Ride" : "General";
        LinearLayout content=setupMenu.add(id,section,title,summary);
        if (content.getParent() == null) parent.addView(content);
        return content;
    }

    private void styleSetupActions(android.view.ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof android.widget.CompoundButton) {
                android.widget.CompoundButton choice = (android.widget.CompoundButton) child;
                choice.setTextColor(RideStyle.TEXT); choice.setTextSize(16);
                choice.setButtonTintList(android.content.res.ColorStateList.valueOf(RideTheme.accent(this)));
            } else if (child instanceof Button) {
                Button action = (Button) child; action.setAllCaps(false); action.setTextSize(16);
                String label = action.getText().toString().toLowerCase(Locale.ROOT);
                if (!label.isEmpty()) action.setText(Character.toUpperCase(label.charAt(0)) + label.substring(1));
                RideStyle.action(action, true);
            } else if (child instanceof android.view.ViewGroup) styleSetupActions((android.view.ViewGroup) child);
        }
    }


    @Override public Object onRetainNonConfigurationInstance() {
        RetainedUi ui = new RetainedUi();
        ui.voiceTarget = voiceReplyTarget;
        ui.voiceOperation = pendingVoiceOperation;
        ui.reviewTarget = reviewTarget;
        ui.draft = reviewDraft == null ? "" : reviewDraft.getText().toString();
        return ui;
    }

    @Override protected void onRestoreInstanceState(Bundle state) {
        super.onRestoreInstanceState(state);
        if (state.getBoolean("rain_lock")) RainLock.engage(this);
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("rain_lock", RainLock.active(this));
        if (setupMenu != null) setupMenu.save(state);
        state.putBoolean("setup_visible", setupVisible);
        state.putBoolean("dash_recording_requested", dashRecordingRequestedAt > 0L);
        super.onSaveInstanceState(state);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 83) { headsetMic.release(); return; }
        if (request == 82) {
            headsetMic.release();
            GX12NotificationListener.NotificationPreview target = voiceReplyTarget; voiceReplyTarget = null;
            java.util.ArrayList<String> words = data == null ? null : data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
            if (result == RESULT_OK && target != null && words != null && !words.isEmpty() && !words.get(0).trim().isEmpty()) confirmVoiceReply(target, words.get(0));
            return;
        }
    }
    private void showAbout() {
        new android.app.AlertDialog.Builder(this).setTitle("RideDeck")
            .setMessage("Phone controls and split screen with your chosen navigation app. Independent of navigation and music providers.")
            .setPositiveButton("Close", null).show();
    }

    private void displayError(String message) {
        new android.app.AlertDialog.Builder(this).setTitle("RideDeck")
            .setMessage(message).setPositiveButton("Close", null).show();
    }
    private void rideMapAction() { openPhoneMap(); }
    private void openPhoneMap() {
        if (isFinishing() || isDestroyed()) return;
        buildScreen();
        openMapsAdjacent();
    }



    private void buildScreen() {
        if (this instanceof SetupActivity) { buildSetupScreen(); return; }
        setupVisible = false; cockpitVisible = true;
        trackArtist = null; musicSource = null; playbackTimeline = null;
        messagePreview = null; messageSource = null; dockMessage = null; albumArt = null;
        rideClock = null; rideButton = null; dashButton = null;
        deviceStatus = text("", 12, RideStyle.MUTED, false);
        updateStatus = text("", 12, RideStyle.MUTED, false);
        boolean portrait = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT;
        boolean compact = isInMultiWindowMode();
        boolean stacked = compact || portrait;
        boolean controlsRight = controlsOnRight();
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(RideStyle.BACKGROUND); root.setPadding(dp(12), dp(8), dp(12), dp(8));
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left + dp(12), bars.top + dp(compact ? 4 : 8), bars.right + dp(12), bars.bottom + dp(compact ? 4 : 8));
            return insets;
        });
        LinearLayout header = new LinearLayout(this); header.setGravity(Gravity.CENTER_VERTICAL);
        VelocityBrandView logo = new VelocityBrandView(this);
        logo.setContentDescription("RideDeck");
        header.addView(logo,new LinearLayout.LayoutParams(dp(88),dp(48)));
        android.widget.TextClock clock=new android.widget.TextClock(this);clock.setFormat24Hour("HH:mm");clock.setFormat12Hour("h:mm");clock.setTextSize(16);clock.setTextColor(RideStyle.TEXT);clock.setGravity(Gravity.CENTER);clock.setOnClickListener(v->RideAppearance.showOptions(this));clock.setContentDescription("Clock; appearance options");header.addView(clock,new LinearLayout.LayoutParams(0,dp(48),1));
        if (!compact) root.addView(header,new LinearLayout.LayoutParams(-1,dp(52)));
        LinearLayout workspace = new LinearLayout(this);
        workspace.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout controls = new LinearLayout(this); controls.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        LinearLayout music = rideCard("MUSIC");
        if (compact) {
            music.removeAllViews(); music.setOrientation(LinearLayout.HORIZONTAL);
            music.setGravity(Gravity.CENTER_VERTICAL); music.setPadding(dp(8), dp(4), dp(8), dp(4));
        }
        LinearLayout details = new LinearLayout(this); details.setGravity(Gravity.CENTER_VERTICAL);
        if (!compact) {
            albumArt = new android.widget.ImageView(this); albumArt.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            albumArt.setImageDrawable(new MusicArtworkDrawable());
            albumArt.setContentDescription("Album artwork");
            albumArt.setBackground(RideStyle.surface(this, RideStyle.RAISED, 8, false));
            albumArt.setClipToOutline(true);
            LinearLayout.LayoutParams art = new LinearLayout.LayoutParams(dp(portrait ? 88 : 64), dp(portrait ? 88 : 64)); art.rightMargin = dp(12);
            details.addView(albumArt, art);
        }
        LinearLayout metadataColumn = new LinearLayout(this); metadataColumn.setOrientation(LinearLayout.VERTICAL);
        musicSource = text(RidePreferences.musicName(this), 12, RideTheme.accent(this), true);
        musicSource.setSingleLine(true); metadataColumn.addView(musicSource);
        if (compact) musicSource.setVisibility(View.GONE);
        trackStatus = text("Open " + RidePreferences.musicName(this), compact ? 16 : portrait ? 22 : 20, RideStyle.TEXT, true);
        trackStatus.setMaxLines(compact ? 1 : 2); trackStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
        trackStatus.setPadding(0, dp(2), 0, dp(2)); metadataColumn.addView(trackStatus);
        trackArtist = text("Start a track to show its details", compact ? 12 : 15, RideStyle.MUTED, false);
        trackArtist.setMaxLines(1); trackArtist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        metadataColumn.addView(trackArtist);
        final TextView titleView = trackStatus, artistView = trackArtist, sourceView = musicSource;
        details.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int remaining = bottom - top - artistView.getMeasuredHeight()
                - (compact ? 0 : sourceView.getMeasuredHeight()) - titleView.getCompoundPaddingTop() - titleView.getCompoundPaddingBottom();
            int lines = compact ? 1 : Math.max(1, Math.min(2, remaining / Math.max(1, titleView.getLineHeight())));
            if (titleView.getMaxLines() != lines) titleView.setMaxLines(lines);
        });
        details.setOnClickListener(v -> openPreferredMusic());
        music.setOnClickListener(v -> openPreferredMusic());
        details.addView(metadataColumn, new LinearLayout.LayoutParams(0, -2, 1));
        music.addView(details, compact ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1));
        if (!compact) {
            playbackTimeline = new PlaybackTimelineView(this);
            LinearLayout.LayoutParams timelineParams = new LinearLayout.LayoutParams(-1, dp(26));
            timelineParams.bottomMargin = dp(6);
            music.addView(playbackTimeline, timelineParams);
        }
        LinearLayout transport = new LinearLayout(this); transport.setBaselineAligned(false);
        previousButton = rideAction("|◀", false); previousButton.setContentDescription("Previous track");
        previousButton.setOnClickListener(v -> sendMedia(MediaAction.PREVIOUS));
        playPauseButton = rideAction("▶", true); playPauseButton.setContentDescription("Play or pause music");
        playPauseButton.setOnClickListener(v -> sendMedia(MediaAction.TOGGLE));
        nextButton = rideAction("▶|", false); nextButton.setContentDescription("Next track");
        nextButton.setOnClickListener(v -> sendMedia(MediaAction.NEXT));
        transport.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams previousParams = rideWeight(compact ? 56 : 64); previousParams.topMargin = 0;
        transport.addView(previousButton, previousParams);
        LinearLayout.LayoutParams playParams = rideWeight(compact ? 56 : portrait ? 72 : 64);
        playParams.weight = compact ? 1 : 1.3f; playParams.topMargin = 0;
        transport.addView(playPauseButton, playParams);
        LinearLayout.LayoutParams nextParams = rideWeight(compact ? 56 : 64); nextParams.topMargin = 0;
        transport.addView(nextButton, nextParams); music.addView(transport, compact ? new LinearLayout.LayoutParams(dp(186), -2) : new LinearLayout.LayoutParams(-1, -2));
        if (!compact) RoadlineUi.transport(transport,previousButton,playPauseButton,nextButton);
        LinearLayout.LayoutParams musicParams = compact
            ? new LinearLayout.LayoutParams(-1, dp(72))
            : portrait ? new LinearLayout.LayoutParams(-1, 0, 0.9f)
            : new LinearLayout.LayoutParams(0, -1, 0.8f);
        if (stacked) musicParams.bottomMargin = dp(8); else musicParams.rightMargin = dp(10);
        musicPanel = music;
        android.widget.FrameLayout mediaSlot = new android.widget.FrameLayout(this);
        mediaSlot.addView(music, new android.widget.FrameLayout.LayoutParams(-1, -1));
        callPanel = rideCard("");
        callPanel.removeAllViews();
        callPanel.setBackground(RideStyle.surface(this, RideStyle.RAISED, 8, true));
        compactCall = compact;
        if (compact) callPanel.setPadding(dp(8), dp(4), dp(8), dp(4));
        callPanel.setOrientation(compact ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        callPanel.setGravity(Gravity.CENTER_VERTICAL);
        callPanel.setVisibility(View.GONE); renderedCall = null;
        controls.addView(mediaSlot, musicParams);

        LinearLayout messages = rideCard("MESSAGES");
        messages.setTag("ride_message_box");
        messages.setBackground(RideStyle.surface(this, RideStyle.PANEL, 10, false));
        messages.getChildAt(0).setVisibility(View.GONE);
        messageSource = text("LATEST MESSAGE", compact ? 13 : 14, RideTheme.accent(this), true);
        messageSource.setMaxLines(1); messageSource.setEllipsize(android.text.TextUtils.TruncateAt.END);
        messages.addView(messageSource);
        messagePreview = text("No new messages", compact ? 14 : 16, RideStyle.MUTED, false);
        messagePreview.setTextSize(compact ? 16 : portrait ? 20 : 18);
        messagePreview.setLineSpacing(dp(3), 1f);
        messagePreview.setPadding(0, dp(8), 0, dp(8));
        messagePreview.setMaxLines(portrait ? 7 : 4); messagePreview.setEllipsize(android.text.TextUtils.TruncateAt.END);
        messagePreview.setOnClickListener(v -> showFullMessage());
        messageSource.setOnClickListener(v -> showFullMessage());
        messages.setOnClickListener(v -> showFullMessage());
        messages.addView(messagePreview, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout messageActions = new LinearLayout(this);
        Button listen = rideAction("Read aloud", false); listen.setOnClickListener(v -> readMessageAloud());
        messageActions.addView(listen, rideWeight(56));
        Button seenNext = rideAction("Seen / next", false);
        seenNext.setOnClickListener(v -> acknowledgeMessage(displayedMessage()));
        messageActions.addView(seenNext, rideWeight(56));
        RoadlineUi.messageAction(listen); RoadlineUi.messageAction(seenNext);
        messages.addView(messageActions);
        messagePanel = messages;
        android.widget.FrameLayout messageSlot = new android.widget.FrameLayout(this);
        messageSlot.addView(messages, new android.widget.FrameLayout.LayoutParams(-1, -1));
        messageSlot.addView(callPanel, new android.widget.FrameLayout.LayoutParams(-1, -1));
        controls.addView(messageSlot, stacked ? new LinearLayout.LayoutParams(-1, 0, 1)
            : new LinearLayout.LayoutParams(0, -1, 1));
        if (!stacked && controlsRight) {
            controls.removeView(mediaSlot); controls.addView(mediaSlot);
            musicParams.rightMargin = 0; musicParams.leftMargin = dp(10); mediaSlot.setLayoutParams(musicParams);
        }
        workspace.addView(controls, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(-1, 0, 1); wp.topMargin = dp(8);
        root.addView(workspace, wp);

        if (!compact) {
            Button maps=RoadlineUi.mapButton(this);

            maps.setTextColor(RideTheme.accent(this));maps.setBackground(RideStyle.surface(this,RideStyle.PANEL,10,false));
            maps.setContentDescription("Maps: open chosen external navigation app");maps.setOnClickListener(v->rideMapAction());
            LinearLayout.LayoutParams mapSize=new LinearLayout.LayoutParams(-1,dp(56));mapSize.topMargin=dp(8);root.addView(maps,mapSize);
        }
        LinearLayout dock = new LinearLayout(this);
        Button settings = rideAction("Setup", false);
        settings.setOnClickListener(v -> buildSetupScreen());
        RoadlineUi.setup(settings);
        if (!compact) header.addView(settings, new LinearLayout.LayoutParams(dp(72), dp(48)));
        String[] labels = !compact ? new String[]{"Camera", "Voice"} : new String[]{"Map", "Camera", "Voice"};
        for (String label : labels) {
            Button action = rideAction(label, false);
            if (label.equals("Map")) {
                action.setContentDescription(compact ? "Map split-screen controls; hold to close RideDeck" : "Open map beside RideDeck; hold to close RideDeck");
                action.setOnLongClickListener(v -> { finishAndRemoveTask(); return true; });
            }
            action.setOnClickListener(v -> {
                switch (label) {
                    case "Map": rideMapAction(); break;
                    case "Camera": showQuickCamera(); break;
                    case "Voice": startGoogleVoice(); break;
                }
            }); dock.addView(action, rideWeight(compact ? 56 : 64));
        }
        addRideAndDashControls(dock, compact);
        Button rainLock = rideAction(compact ? "Lock" : "Rain lock", false);
        rainLock.setContentDescription("Rain lock: prevent accidental touches");
        rainLock.setOnClickListener(v -> RainLock.engage(this));
        dock.addView(rainLock, rideWeight(compact ? 56 : 64));
        if (compact) {
            settings.setContentDescription("Setup - use while parked");
            LinearLayout.LayoutParams gear = new LinearLayout.LayoutParams(dp(56), dp(56));
            gear.setMargins(dp(3), dp(4), dp(3), 0);
            dock.addView(settings, gear);
        }
        RoadlineUi.dock(dock);
        RideStyle.mirrorActions(dock,controlsRight);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(-1, -2); dp.topMargin = dp(8);
        root.addView(dock, dp);
        setContentView(root);
        ScreenChrome.apply(getWindow(), true);
        androidx.core.view.ViewCompat.requestApplyInsets(root);
        refreshDashInstallation();
        restoreRide();
        refreshMediaSession(); refreshWhatsAppPreview();
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private LinearLayout rideCard(String label) {
        LinearLayout card = new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(10), dp(14), dp(10)); card.setBackground(RideStyle.surface(this, RideStyle.PANEL, 10, false));
        TextView title = text(label, 11, RideStyle.MUTED, true); title.setLetterSpacing(0.12f);
        card.addView(title, new LinearLayout.LayoutParams(-1, dp(18))); return card;
    }

    private android.graphics.drawable.GradientDrawable rideBackground(int color, int radius) {
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(color); shape.setCornerRadius(dp(radius)); return shape;
    }

    private Button rideAction(String label, boolean primary) {
        boolean icon = java.util.Arrays.asList("Map", "Camera", "Voice", "Setup", "|◀", "▶", "▶|").contains(label);
        Button action = icon ? new ControlIconButton(this, label, primary) : button(label); action.setAllCaps(false); action.setTextSize(16);
        action.setTypeface(Typeface.DEFAULT, Typeface.BOLD); action.setMinWidth(0); action.setMinimumWidth(0);
        action.setMinHeight(dp(56)); action.setMinimumHeight(dp(56));
        action.setPadding(dp(4), dp(4), dp(4), dp(4)); action.setMaxLines(1);
        action.setTextColor(new android.content.res.ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}}, new int[]{0xff8191a1, primary ? AppearancePalette.onAccent(RideAppearance.isDark(this)) : RideStyle.TEXT}));
        action.setBackgroundTintList(null);
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, RideStyle.surface(this, RideStyle.PANEL, 8, true));
        states.addState(new int[]{android.R.attr.state_pressed}, rideBackground(RideStyle.LINE, 8));
        states.addState(new int[]{}, RideStyle.surface(this, primary ? RideTheme.accent(this) : RideStyle.RAISED, 8, !primary));
        action.setBackground(states);
        if (label.equals("Read aloud") || label.equals("Seen / next")) {
            android.graphics.drawable.Drawable mark = getDrawable(label.equals("Read aloud") ? R.drawable.control_speaker : R.drawable.control_seen);
            mark.setTint(primary ? AppearancePalette.onAccent(RideAppearance.isDark(this)) : RideTheme.accent(this));
            mark.setBounds(0, 0, dp(22), dp(22));
            action.setCompoundDrawables(mark, null, null, null); action.setCompoundDrawablePadding(dp(6));
            action.setPadding(dp(10), dp(4), dp(10), dp(4));
        }
        return action;
    }

    private LinearLayout.LayoutParams rideWeight(int height) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(height), 1);
        p.setMargins(dp(3), dp(4), dp(3), 0); return p;
    }



    private GX12NotificationListener.NotificationPreview displayedMessage() {
        List<GX12NotificationListener.NotificationPreview> messages = GX12NotificationListener.selectedPreviews(this);
        if (messages.isEmpty()) return null;
        if (messages.get(0) != newestSeen) { newestSeen = messages.get(0); messageApp = null; }
        return messages.get(0);
    }


    private void acknowledgeMessage(GX12NotificationListener.NotificationPreview item) {
        RideDeckDiagnostics.record(this, "Message seen/next requested available=" + (item != null));
        if (item == null) return;
        GX12NotificationListener.acknowledge(item);
        if (item.markRead != null) try { item.markRead.send(); }
        catch (android.app.PendingIntent.CanceledException ignored) { }
        refreshWhatsAppPreview();
    }

    private void showFullMessage() {
        GX12NotificationListener.NotificationPreview item = displayedMessage();
        android.app.Dialog reader = new android.app.Dialog(this);
        messageReaderDialog = reader;
        reader.setOnDismissListener(dialog -> { if (messageReaderDialog == reader) messageReaderDialog = null; });
        reader.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout page = new LinearLayout(this); page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(RideStyle.BACKGROUND);
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(page, (view, insets) -> {
            androidx.core.graphics.Insets edges = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            view.setPadding(edges.left + dp(16), edges.top + dp(16), edges.right + dp(16), edges.bottom + dp(16)); return insets;
        });
        TextView source = text(item == null ? "Messages" : item.appName + " - " + item.title, 24, RideTheme.accent(this), true);
        page.addView(source);
        TextView body = text(item == null ? "No message available yet. Enable music + message access in Setup and check notification previews in the selected messaging apps." : item.text, 26, RideStyle.TEXT, false);
        body.setPadding(0, dp(16), 0, dp(16));
        ScrollView scroll = new ScrollView(this); scroll.addView(body); page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout actions = new LinearLayout(this);
        Button close = rideAction("Close", false); close.setOnClickListener(v -> reader.dismiss()); actions.addView(close, rideWeight(72));
        Button read = rideAction("Seen / next", false);
        read.setEnabled(item != null);
        read.setOnClickListener(v -> {
            acknowledgeMessage(item); reader.dismiss();
            if (displayedMessage() != null) showFullMessage();
        });
        Button reply = rideAction("Reply", true); reply.setEnabled(item != null && !RidePreferences.readOnlyEmail(item.packageName));
        reply.setVisibility(item != null && RidePreferences.readOnlyEmail(item.packageName) ? View.GONE : View.VISIBLE);
        reply.setOnClickListener(v -> { reader.dismiss(); replyByVoice(item); }); if(item==null || !RidePreferences.readOnlyEmail(item.packageName)) actions.addView(reply, rideWeight(72));
        Button aloud = rideAction("Read aloud", false); aloud.setEnabled(item != null);
        aloud.setOnClickListener(v -> readMessageAloud(item)); actions.addView(aloud, rideWeight(72)); actions.addView(read, rideWeight(72));
        if (getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) {
            LinearLayout rows = new LinearLayout(this); rows.setOrientation(LinearLayout.VERTICAL);
            while (actions.getChildCount()>0) {
                LinearLayout pair = new LinearLayout(this);
                for (int column = 0; column < 2 && actions.getChildCount()>0; column++) {
                    android.view.View action = actions.getChildAt(0); actions.removeViewAt(0); pair.addView(action, rideWeight(72));
                } rows.addView(pair);
            } page.addView(rows);
        } else page.addView(actions);
        body.setOnClickListener(v -> reader.dismiss());
        reader.setContentView(page); reader.show();
        if (reader.getWindow() != null) {
            reader.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(RideStyle.BACKGROUND));
            reader.getWindow().setLayout(-1, -1);
            ScreenChrome.apply(reader.getWindow(), true);
            androidx.core.view.ViewCompat.requestApplyInsets(page);
        }
    }

    private boolean openReplyConversation(GX12NotificationListener.NotificationPreview target) {
        try {
            if (target.open != null) target.open.send();
            else {
                Intent launch = getPackageManager().getLaunchIntentForPackage(target.packageName);
                if (launch == null) { showRideMessage("Messaging app is not available."); return false; }
                startActivity(launch);
            }
            return true;
        } catch (android.app.PendingIntent.CanceledException | RuntimeException error) {
            showRideMessage("Conversation is no longer available. Try a newer message."); return false;
        }
    }

    private Button replyControl(String label, boolean primary) {
        Button action = rideAction(label, primary);
        action.setTextSize(primary ? 26 : 22);
        action.setMinHeight(dp(88)); action.setMinimumHeight(dp(88));
        action.setPadding(dp(16), dp(12), dp(16), dp(12)); action.setMaxLines(2);
        return action;
    }

    private void replyByVoice(GX12NotificationListener.NotificationPreview target) {
        pendingVoiceOperation = 2;
        if (target == null || RidePreferences.readOnlyEmail(target.packageName)) return;
        GX12NotificationListener.reloadSelected();
        if (RidePreferences.prefs(this).getInt("reply_mode", 0) == 1) {
            new android.app.AlertDialog.Builder(this).setTitle("Voice message in " + target.appName)
                .setMessage("Record a voice message in the conversation. To dictate a text reply here, choose Voice to text in Reply method.")
                .setNegativeButton("Cancel", null).setPositiveButton("Open conversation", (d, w) -> openReplyConversation(target))
                .show(); return;
        }
        // Text dictation never changes to voice-message mode because an action is missing.
        Intent speechIntent = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        speechIntent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        speechIntent.putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Reply to " + target.title + " in " + target.appName);
        speechIntent.putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        speechIntent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, VoiceLanguage.tag(this));
        voiceReplyTarget = target;
        RideDeckDiagnostics.record(this, "Text reply dictation requested app=" + target.packageName + " inline=" + (target.reply != null));
        withHeadsetMicrophone(() -> {
            try { startActivityForResult(speechIntent, 82); }
            catch (RuntimeException e) {
                headsetMic.release(); voiceReplyTarget = null;
                confirmVoiceReply(target, "");
                android.widget.Toast.makeText(this, "Speech recognition is unavailable. You can type your reply.", android.widget.Toast.LENGTH_LONG).show();
            }
        });
    }

    private void confirmVoiceReply(GX12NotificationListener.NotificationPreview target, String words) {
        if (target == null || RidePreferences.readOnlyEmail(target.packageName)) return;
        GX12NotificationListener.reloadSelected();
        if (voiceReplyReview != null) voiceReplyReview.dismiss();
        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        boolean wide = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            && getResources().getConfiguration().screenWidthDp >= 600;
        LinearLayout root = new LinearLayout(this); root.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.setBackgroundColor(RideStyle.BACKGROUND); root.setFocusableInTouchMode(true);
        LinearLayout page = new LinearLayout(this); page.setOrientation(LinearLayout.VERTICAL);
        TextView heading = text("Reply · " + target.appName, 20, RideTheme.accent(this), true); page.addView(heading);
        TextView recipient = text("To: " + target.title, 26, RideStyle.TEXT, true);
        recipient.setMaxLines(2); recipient.setEllipsize(android.text.TextUtils.TruncateAt.END);
        recipient.setPadding(0, dp(8), 0, dp(12)); page.addView(recipient);
        TextView status = text("Check your words, then send.", 18, RideStyle.MUTED, false);
        status.setPadding(0, 0, 0, dp(16)); page.addView(status);
        TextView caption = text("YOUR REPLY", 16, RideTheme.accent(this), true);
        caption.setPadding(0, 0, 0, dp(8)); page.addView(caption);
        EditText draft = new EditText(this); draft.setHint("Your reply"); draft.setText(words);
        reviewTarget = target; reviewDraft = draft;
        draft.setTextSize(28); draft.setTextColor(RideStyle.TEXT); draft.setHintTextColor(RideStyle.MUTED);
        draft.setMinLines(3); draft.setMaxLines(10); draft.setGravity(Gravity.TOP);
        draft.setPadding(dp(20), dp(16), dp(20), dp(16)); draft.setBackground(RideStyle.surface(this, RideStyle.PANEL, 12, true));
        draft.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        draft.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        draft.setOnEditorActionListener((view, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
            getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(draft.getWindowToken(), 0);
            root.requestFocus(); return true;
        });
        page.addView(draft, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout fallback = new LinearLayout(this);
        Button copy = replyControl("Copy text", false); Button open = replyControl("Open conversation", false);
        LinearLayout.LayoutParams copySize = new LinearLayout.LayoutParams(0, dp(88), 1); copySize.setMargins(0, dp(16), dp(6), 0);
        LinearLayout.LayoutParams openSize = new LinearLayout.LayoutParams(0, dp(88), 1); openSize.setMargins(dp(6), dp(16), 0, 0);
        fallback.addView(copy, copySize); fallback.addView(open, openSize); page.addView(fallback);
        ScrollView content = new ScrollView(this); content.setFillViewport(false); content.addView(page);
        root.addView(content, wide ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout controls = new LinearLayout(this); controls.setOrientation(LinearLayout.VERTICAL);
        Button send = replyControl("Send reply", true); Button again = replyControl("Speak again", false); Button cancel = replyControl("Cancel", false);
        if (wide) {
            LinearLayout.LayoutParams controlSize = new LinearLayout.LayoutParams(dp(232), -1); controlSize.leftMargin = dp(24); root.addView(controls, controlSize);
            for (Button action : new Button[]{send, again, cancel}) {
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, dp(88)); size.bottomMargin = dp(12); controls.addView(action, size);
            }
        } else {
            LinearLayout.LayoutParams controlSize = new LinearLayout.LayoutParams(-1, -2); controlSize.topMargin = dp(20); root.addView(controls, controlSize);
            controls.addView(send, new LinearLayout.LayoutParams(-1, dp(88)));
            LinearLayout secondary = new LinearLayout(this);
            LinearLayout.LayoutParams againSize = new LinearLayout.LayoutParams(0, dp(88), 1); againSize.setMargins(0, dp(12), dp(6), 0);
            LinearLayout.LayoutParams cancelSize = new LinearLayout.LayoutParams(0, dp(88), 1); cancelSize.setMargins(dp(6), dp(12), 0, 0);
            secondary.addView(again, againSize); secondary.addView(cancel, cancelSize); controls.addView(secondary);
        }
        Runnable updateAvailability = () -> {
            boolean selected = RidePreferences.selectedMessages(this).contains(target.packageName);
            boolean available = selected && target.reply != null;
            send.setEnabled(available);
            fallback.setVisibility(available ? View.GONE : View.VISIBLE);
            status.setText(available ? "Check your words, then send." : !selected
                ? "This app is no longer selected in Messaging apps. Your draft is still here."
                : "Direct reply is unavailable for this message. Copy your words, then open " + target.appName + " to paste and send.");
        };
        copy.setOnClickListener(v -> {
            android.content.ClipboardManager clipboard = getSystemService(android.content.ClipboardManager.class);
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Reply draft", draft.getText().toString()));
            android.widget.Toast.makeText(this, "Reply text copied", android.widget.Toast.LENGTH_SHORT).show();
        });
        open.setOnClickListener(v -> openReplyConversation(target));
        cancel.setOnClickListener(v -> dialog.dismiss());
        // Keep the review open behind dictation, so cancellation preserves edits.
        again.setOnClickListener(v -> replyByVoice(target));
        send.setOnClickListener(v -> {
            String replyText = draft.getText().toString().trim();
            if (replyText.isEmpty()) { draft.setError("Enter or dictate a reply first"); return; }
            GX12NotificationListener.reloadSelected();
            GX12NotificationListener.ReplyAction action = target.reply;
            if (!RidePreferences.selectedMessages(this).contains(target.packageName) || action == null) {
                updateAvailability.run(); return;
            }
            android.os.Bundle results = new android.os.Bundle(); results.putCharSequence(action.input.getResultKey(), replyText);
            Intent response = new Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            android.app.RemoteInput.addResultsToIntent(action.inputs, response, results);
            if (Build.VERSION.SDK_INT >= 28) android.app.RemoteInput.setResultsSource(response, android.app.RemoteInput.SOURCE_FREE_FORM_INPUT);
            try {
                action.intent.send(this, 0, response);
                RideDeckDiagnostics.record(this, "Text reply handed to app=" + target.packageName);
                dialog.dismiss(); android.widget.Toast.makeText(this, "Reply handed to " + target.appName, android.widget.Toast.LENGTH_SHORT).show();
            } catch (android.app.PendingIntent.CanceledException | RuntimeException error) {
                if (target.reply == action) target.reply = null;
                RideDeckDiagnostics.failure(this, BugReport.Failure.REPLY);
                RideDeckDiagnostics.record(this, "Text reply rejected app=" + target.packageName + " reason=" + error.getClass().getSimpleName());
                updateAvailability.run();
                status.setText("The reply control expired or was rejected. Your draft is still here. Copy your words, then open the conversation to paste and send.");
            }
        });
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            androidx.core.graphics.Insets edges = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            int keyboard = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom;
            view.setPadding(edges.left + dp(20), edges.top + dp(20), edges.right + dp(20), Math.max(edges.bottom, keyboard) + dp(20)); return insets;
        });
        dialog.setContentView(root); voiceReplyReview = dialog;
        dialog.setOnDismissListener(d -> {
            if (voiceReplyReview == dialog) {
                voiceReplyReview = null; reviewTarget = null; reviewDraft = null;
            }
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(RideStyle.BACKGROUND));
            dialog.getWindow().setLayout(-1, -1);
            dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            ScreenChrome.apply(dialog.getWindow(), true);
        }
        root.requestFocus(); androidx.core.view.ViewCompat.requestApplyInsets(root); updateAvailability.run();
    }

    private void showQuickCamera() {
        LinearLayout choices = new LinearLayout(this); choices.setOrientation(LinearLayout.VERTICAL);
        choices.setPadding(dp(16), dp(8), dp(16), dp(8));
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this).setTitle("Quick camera")
            .setView(choices).setNegativeButton("Cancel", null).create();
        for (boolean video : new boolean[]{false, true}) {
            LinearLayout row = new LinearLayout(this);
            for (boolean front : new boolean[]{false, true}) {
                Button action = rideAction((front ? "Front" : "Rear") + (video ? " video" : " photo"), false);
                action.setOnClickListener(v -> {
                    dialog.dismiss();
                    startActivity(new Intent(this, QuickCameraActivity.class).putExtra("front", front).putExtra("video", video));
                }); row.addView(action, rideWeight(72));
            } choices.addView(row);
        } dialog.show();
    }
    private void choosePersonalization(int which) {
            if (which == 7 || which == 5) RideAppearance.show(this);
            else if (which == 0) new android.app.AlertDialog.Builder(this).setTitle("Phone mount position")
                .setSingleChoiceItems(new String[]{"Left: music controls on left", "Centre: controls on left", "Right: music controls on right"}, RidePreferences.prefs(this).getInt("mount", 1), (d, selected) -> {
                    RidePreferences.prefs(this).edit().putInt("mount", selected).apply(); d.dismiss(); buildSetupScreen();
                }).setNegativeButton("Cancel", null).show();
            else if (which == 1) chooseMessageApps();
            else if (which == 2) chooseMapApp();
            else if (which == 3) new android.app.AlertDialog.Builder(this).setTitle("Reply method")
                .setSingleChoiceItems(new String[]{"Voice to text - confirm before sending", "Voice message - open original app"}, RidePreferences.prefs(this).getInt("reply_mode", 0), (d, choice) -> {
                    RidePreferences.prefs(this).edit().putInt("reply_mode", choice).apply(); d.dismiss();
                }).setNegativeButton("Close", null).show();
            else if (which == 4) showLayoutChoice();
            else if (which == 6) chooseMusicPlayer();
    }


    private void chooseMusicPlayer() {
        java.util.LinkedHashMap<String, String> choices = new java.util.LinkedHashMap<>();
        for (int i = 0; i < RidePreferences.MUSIC_PACKAGES.length; i++) {
            String pkg = RidePreferences.MUSIC_PACKAGES[i];
            if (getPackageManager().getLaunchIntentForPackage(pkg) != null) choices.put(pkg, RidePreferences.MUSIC_NAMES[i]);
        }
        Intent category = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC);
        for (android.content.pm.ResolveInfo app : getPackageManager().queryIntentActivities(category, 0)) {
            choices.putIfAbsent(app.activityInfo.packageName, app.loadLabel(getPackageManager()).toString());
        }
        if (choices.isEmpty()) { displayError("No supported music player is installed. Install your music app first."); return; }
        java.util.List<String> packages = new java.util.ArrayList<>(choices.keySet());
        new android.app.AlertDialog.Builder(this).setTitle("Music player")
            .setSingleChoiceItems(choices.values().toArray(new String[0]), packages.indexOf(RidePreferences.selectedMusic(this)), (dialog, which) -> {
                RidePreferences.prefs(this).edit().putString("music_app", packages.get(which)).apply();
                mediaController = null; dialog.dismiss(); buildSetupScreen();
            }).setNegativeButton("Cancel", null).show();
    }
    private void openPreferredMusic() {
        refreshMediaSession();
        if (mediaController != null) {
            PlaybackState state = mediaController.getPlaybackState();
            if (state != null && state.getState() != PlaybackState.STATE_PLAYING) mediaController.getTransportControls().play();
            return;
        }
        Intent launch = getPackageManager().getLaunchIntentForPackage(RidePreferences.selectedMusic(this));
        if (launch == null) { showRideMessage("Your selected music player is not installed. Choose a player in Setup > General > Headset & sound."); return; }
        try {
            android.content.pm.ActivityInfo info = getPackageManager().resolveActivity(launch, 0).activityInfo;
            if (info.launchMode == android.content.pm.ActivityInfo.LAUNCH_SINGLE_TASK || info.launchMode == android.content.pm.ActivityInfo.LAUNCH_SINGLE_INSTANCE) {
                showRideMessage("Opening " + RidePreferences.musicName(this) + ". Start a track, then return to RideDeck.");
                startActivity(launch);
            } else {
                launch.setFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
                startActivity(launch, android.app.ActivityOptions.makeTaskLaunchBehind().toBundle());
                showRideMessage("Opened " + RidePreferences.musicName(this) + " behind RideDeck. You may need to start a track in that app first.");
            }
        } catch (Exception error) { showRideMessage("Could not open your music player."); }
    }

    private boolean controlsOnRight() {
        int layout = RidePreferences.prefs(this).getInt("controls_side", 0);
        return layout == 2 || (layout == 0 && RidePreferences.prefs(this).getInt("mount", 1) == 2);
    }

    private void showLayoutChoice() {
        new android.app.AlertDialog.Builder(this).setTitle("Controls / map placement")
            .setSingleChoiceItems(new String[]{"Automatic: left for left/centre mount", "Controls left / map right", "Controls right / map left"},
                RidePreferences.prefs(this).getInt("controls_side", 0), (dialog, choice) -> {
                    RidePreferences.prefs(this).edit().putInt("controls_side", choice).apply();
                    dialog.dismiss(); buildScreen(); showSplitPlacementGuide();
                }).setNegativeButton("Close", null).show();
    }

    private void showSplitPlacementGuide() {
        String arrangement = controlsOnRight() ? "Maps on the left and RideDeck on the right" : "RideDeck on the left and Maps on the right";
        new android.app.AlertDialog.Builder(this).setTitle("Arrange split screen while parked")
            .setMessage("Preferred landscape layout: " + arrangement + ".\n\nAndroid controls the positions of separate apps. Open split screen from Recent apps, then use your phone's swap control or choose the first app to arrange them. Rotate to landscape for side-by-side panels. In portrait Android normally stacks the apps.\n\nThis preference arranges RideDeck's own controls; it cannot move another app's window automatically.")
            .setPositiveButton("Open map", (dialog, which) -> openMapsAdjacent())
            .setNegativeButton("Done", null).show();
    }

    private void chooseMessageApps() {
        String[] packages = RidePreferences.messagePackages(this);
        java.util.Set<String> selected = RidePreferences.selectedMessages(this);
        boolean[] checked = new boolean[packages.length];
        for (int i = 0; i < packages.length; i++) checked[i] = selected.contains(packages[i]);
        new android.app.AlertDialog.Builder(this).setTitle("Choose messages and read-only email")
            .setMultiChoiceItems(RidePreferences.MESSAGE_NAMES, checked, (dialog, which, enabled) -> checked[which] = enabled)
            .setNegativeButton("Cancel", null).setPositiveButton("Save", (dialog, which) -> {
                java.util.Set<String> enabled = new java.util.HashSet<>();
                for (int i = 0; i < packages.length; i++) if (checked[i] && !packages[i].isEmpty()) enabled.add(packages[i]);
                RidePreferences.prefs(this).edit().putStringSet("message_apps", enabled).commit();
                GX12NotificationListener.reloadSelected(); messageApp = null; buildScreen();
                android.widget.Toast.makeText(this, "Saved. New notifications from selected apps will appear after access is enabled.", android.widget.Toast.LENGTH_LONG).show();
            }).show();
    }

    private void chooseMapApp() {
        int current = java.util.Arrays.asList(RidePreferences.MAP_PACKAGES).indexOf(RidePreferences.selectedMap(this));
        new android.app.AlertDialog.Builder(this).setTitle("Navigation / rider app")
            .setSingleChoiceItems(RidePreferences.MAP_NAMES, current, (dialog, which) -> {
                RidePreferences.prefs(this).edit().putString("map_app", RidePreferences.MAP_PACKAGES[which]).apply();
                dialog.dismiss(); buildScreen();
                android.widget.Toast.makeText(this, "Selected " + RidePreferences.MAP_NAMES[which], android.widget.Toast.LENGTH_LONG).show();
            }).setNegativeButton("Cancel", null).show();
    }



    private void readMessageAloud() {
        if (!hasNotificationAccess(new ComponentName(this, GX12NotificationListener.class))) { openNotificationAccess(); return; }
        readMessageAloud(displayedMessage());
    }

    private void readMessageAloud(GX12NotificationListener.NotificationPreview preview) {
        if (preview == null) { android.widget.Toast.makeText(this, "No new message to read", android.widget.Toast.LENGTH_SHORT).show(); return; }
        if (speech == null) {
            speech = new android.speech.tts.TextToSpeech(this, result -> {
                speechReady = result == android.speech.tts.TextToSpeech.SUCCESS;
                if (speechReady) readMessageAloud(preview);
                else android.widget.Toast.makeText(this, "Speech is unavailable on this phone", android.widget.Toast.LENGTH_SHORT).show();
            });
        } else if (speechReady) {
            String content = preview.appName + ". " + preview.title + ". " + preview.text;
            int limit = android.speech.tts.TextToSpeech.getMaxSpeechInputLength() - 1;
            int chunkIndex = 0;
            for (String chunk : SpeechChunks.split(content, limit)) {
                int result = speech.speak(chunk, chunkIndex == 0 ? android.speech.tts.TextToSpeech.QUEUE_FLUSH : android.speech.tts.TextToSpeech.QUEUE_ADD,
                    null, "message-preview-" + chunkIndex++);
                if (result == android.speech.tts.TextToSpeech.ERROR) { showRideMessage("Could not read this message aloud. Check Android speech settings."); break; }
            }
        }
    }




    private void addCockpitCard(LinearLayout parent, String heading, View content) {
        LinearLayout card = new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL); card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackgroundColor(RideStyle.PANEL);
        TextView label = text(heading, 11, RideTheme.accent(this), true); card.addView(label);
        LinearLayout.LayoutParams cp = params(); cp.topMargin = dp(5); card.addView(content, cp);
        LinearLayout.LayoutParams p = params(); p.topMargin = dp(10); parent.addView(card, p);
    }

    private enum MediaAction { PREVIOUS, TOGGLE, NEXT }

    private void refreshMediaSession() {
        if (trackStatus == null) return;
        ComponentName listener = new ComponentName(this, GX12NotificationListener.class);
        if (!hasNotificationAccess(listener)) {
            mediaController = null;
            showMusicEmpty("Connect music in Setup", "Allow music access to show playback details");
            updateMediaButtons(false, false, false);
            return;
        }
        try {
            MediaSessionManager manager = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            List<MediaController> sessions = manager.getActiveSessions(listener);
            mediaController = null;
            for (MediaController session : sessions) {
                if (RidePreferences.selectedMusic(this).equals(session.getPackageName())) {
                    mediaController = session;
                    break;
                }
            }
            if (mediaController == null) {
                showMusicEmpty("Open " + RidePreferences.musicName(this), "Start a track to show its details");
                if (playPauseButton instanceof ControlIconButton) ((ControlIconButton) playPauseButton).setControl("▶");
                playPauseButton.setContentDescription("Open " + RidePreferences.musicName(this));
                updateMediaButtons(false, false, false);
                return;
            }
            MediaMetadata metadata = mediaController.getMetadata();
            String title = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
            PlaybackState state = mediaController.getPlaybackState();
            boolean playing = state != null && state.getState() == PlaybackState.STATE_PLAYING;
            String label = title == null || title.isBlank() ? "Active media player" : title;
            if (trackArtist == null && artist != null && !artist.isBlank()) label += "\n" + artist;
            if (trackArtist != null) trackArtist.setText(artist == null || artist.isBlank() ? (playing ? "Playing" : "Paused") : artist);
            if (musicSource != null) musicSource.setText(RidePreferences.musicName(this) + (playing ? " · Playing" : ""));
            if (playbackTimeline != null) {
                long duration = metadata == null ? 0 : metadata.getLong(MediaMetadata.METADATA_KEY_DURATION);
                long position = state == null ? -1 : state.getPosition();
                if (playing && position >= 0 && state.getLastPositionUpdateTime() > 0)
                    position += (long) ((android.os.SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime()) * state.getPlaybackSpeed());
                playbackTimeline.update(position, position < 0 ? 0 : duration);
            }
            trackStatus.setText(label + (cockpitVisible ? "" : (playing ? "\nPlaying" : "\nNot playing")));
            if (albumArt != null) {
                android.graphics.Bitmap image = metadata == null ? null : metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                if (image == null && metadata != null) image = metadata.getBitmap(MediaMetadata.METADATA_KEY_ART);
                if (image != null) albumArt.setImageBitmap(image);
                else albumArt.setImageDrawable(new MusicArtworkDrawable());
            }
            long actions = state == null ? 0 : state.getActions();
            updateMediaButtons(true, (actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0,
                    (actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0);
            if (playPauseButton instanceof ControlIconButton) ((ControlIconButton) playPauseButton).setControl(playing ? "Ⅱ" : "▶");
            else playPauseButton.setText(playing ? "Pause" : "Play");
            playPauseButton.setContentDescription(playing ? "Pause music" : "Play music");
        } catch (SecurityException | IllegalStateException error) {
            mediaController = null;
            showMusicEmpty("Connect music in Setup", "Enable RideDeck under Notification access");
            updateMediaButtons(false, false, false);
        }
    }

    private void showMusicEmpty(String title, String hint) {
        trackStatus.setText(title);
        if (trackArtist != null) trackArtist.setText(hint);
        if (musicSource != null) musicSource.setText(RidePreferences.musicName(this));
        if (albumArt != null) albumArt.setImageDrawable(new MusicArtworkDrawable());
        if (playbackTimeline != null) playbackTimeline.update(0, 0);
        if (playPauseButton instanceof ControlIconButton) ((ControlIconButton) playPauseButton).setControl("▶");
        if (playPauseButton != null) playPauseButton.setContentDescription("Open " + RidePreferences.musicName(this));
    }

    private void updateMediaButtons(boolean active, boolean previous, boolean next) {
        if (previousButton == null) return;
        previousButton.setEnabled(active && previous);
        playPauseButton.setEnabled(true);
        nextButton.setEnabled(active && next);
    }

    private void sendMedia(MediaAction action) {
        RideDeckDiagnostics.record(this, "Music control requested action=" + action);
        refreshMediaSession();
        if (mediaController == null) { if (action == MediaAction.TOGGLE) openPreferredMusic(); return; }
        try {
            MediaController.TransportControls controls = mediaController.getTransportControls();
            if (action == MediaAction.PREVIOUS) controls.skipToPrevious();
            else if (action == MediaAction.NEXT) controls.skipToNext();
            else {
                PlaybackState state = mediaController.getPlaybackState();
                if (state != null && state.getState() == PlaybackState.STATE_PLAYING) controls.pause();
                else controls.play();
            }
            handler.removeCallbacks(trackRefresh); handler.postDelayed(trackRefresh, 500);
        } catch (SecurityException ignored) {
            trackStatus.setText("This media player did not accept that command.");
        }
    }

    private void openNotificationAccess() {
        ComponentName listener = new ComponentName(this, GX12NotificationListener.class);
        if (hasNotificationAccess(listener)) {
            android.service.notification.NotificationListenerService.requestRebind(listener);
            GX12NotificationListener.reloadSelected();
            openNotificationSettings(listener); return;
        }
        new android.app.AlertDialog.Builder(this)
        .setTitle("Music controls and selected messages")
                .setMessage("Android Notification access is a broad, sensitive permission. If enabled, this app reads Spotify playback details, new notifications from your selected messaging and email apps, and call notifications from calling apps so it can show their call controls. Notifications may include alerts beyond chats. It ignores unselected apps' notification text except call notifications, keeps the preview temporarily on this phone, and never uploads it. You can revoke access in Android Settings. On some phones, first open App info, tap ⋮, and choose Allow restricted settings.")
                .setNegativeButton("Not now", null)
                .setNeutralButton("App info", (dialog, which) -> {
                    Intent appInfo = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
                    startActivity(appInfo);
                })
                .setPositiveButton("Notification access", (dialog, which) -> openNotificationSettings(listener))
                .show();
    }

    private void openNotificationSettings(ComponentName listener) {
        if (Build.VERSION.SDK_INT >= 30) {
            Intent detail = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS);
            detail.putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listener.flattenToString());
            try { startActivity(detail); return; } catch (android.content.ActivityNotFoundException | SecurityException ignored) { }
        }
        try { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }
        catch (android.content.ActivityNotFoundException | SecurityException e) {
            new android.app.AlertDialog.Builder(this).setTitle("Open notification access manually")
                .setMessage("In Android Settings, search for Notification access and enable RideDeck. If access is restricted, open RideDeck App info and choose Allow restricted settings from its menu when available.")
                .setNegativeButton("Close", null).setPositiveButton("Open Settings", (d, w) -> {
                    try { startActivity(new Intent(Settings.ACTION_SETTINGS)); }
                    catch (android.content.ActivityNotFoundException ignored) { android.widget.Toast.makeText(this, "Open Android Settings manually", android.widget.Toast.LENGTH_LONG).show(); }
                }).show();
        }
    }

    private boolean hasNotificationAccess(ComponentName listener) {
        String enabled = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        if (enabled == null) return false;
        for (String entry : enabled.split(":")) if (listener.equals(ComponentName.unflattenFromString(entry))) return true;
        return false;
    }

    private void refreshWhatsAppPreview() {
        refreshCallPanel();
        if (messagePreview == null && dockMessage == null) return;
        if (!hasNotificationAccess(new ComponentName(this, GX12NotificationListener.class))) {
            if (messageSource != null) messageSource.setText("Messages paused");
            if (messagePreview != null) messagePreview.setText("Allow message access in Setup");
            if (dockMessage != null) dockMessage.setText("Messages\nChoose apps and enable access in Setup.");
            return;
        }
        GX12NotificationListener.NotificationPreview preview = displayedMessage();
        if (messageSource != null) messageSource.setText(preview == null
            ? (messageApp == null ? "LATEST MESSAGE" : RidePreferences.appName(this, messageApp).toUpperCase(java.util.Locale.ROOT))
            : preview.appName.toUpperCase(java.util.Locale.ROOT) + (preview.acknowledged ? " - SEEN" : ""));
        String label = preview == null ? "No message received yet." : preview.appName + " • " + preview.title + (preview.text.isEmpty() ? "" : "\n" + preview.text);
        if (messagePreview != null) messagePreview.setText(label);
        if (dockMessage != null) dockMessage.setText("Messages\n" + (preview == null ? "No new preview" : preview.appName + " - " + preview.title + (preview.text.isEmpty() ? "" : "\n" + preview.text)));
    }

    private void refreshDashInstallation() {
        dashInstalled = DashPackageVerifier.isInstalledAndSigned(this);
        if (dashButton != null) dashButton.setVisibility(dashInstalled ? View.VISIBLE : View.GONE);
        if (!dashInstalled) dashRecordingStatusFresh = false;
        updateDashRecordingIndicator(dashRecordingAccepted, dashRecordingStarting,
            dashRecordingConfirmed, dashRecordingMessage);
    }

    private void beginDashAutoOpenAfterLease() {
        cancelDashAutoOpen();
        refreshDashInstallation();
        if (!activityResumed || !dashInstalled || !RidePreferences.autoOpenDashOnRide(this)) return;
        pendingDashAutoOpen = true;
        dashAutoOpenPollCount = 0;
        handler.post(dashAutoOpenPoll);
    }

    private void cancelDashAutoOpen() {
        pendingDashAutoOpen = false;
        dashAutoOpenPollCount = 0;
        handler.removeCallbacks(dashAutoOpenPoll);
    }

    private void pollDashAutoOpen() {
        if (!pendingDashAutoOpen) return;
        refreshDashInstallation();
        SharedPreferences rideState = getPreferences(0);
        boolean rideRunning = rideState.getBoolean(RideSessionState.PREF_RUNNING, false);
        boolean serviceRunning = RideDashLeaseService.isRunning();
        boolean leaseAuthenticated = rideState.getBoolean(RideSessionState.PREF_DASH_LEASE_ACCEPTED, false);
        boolean autoOpenEnabled = RidePreferences.autoOpenDashOnRide(this);
        if (DashAutoOpenPolicy.shouldLaunchAfterExplicitStart(pendingDashAutoOpen, activityResumed,
                rideRunning, serviceRunning, leaseAuthenticated, dashInstalled, autoOpenEnabled)) {
            pendingDashAutoOpen = false;
            handler.removeCallbacks(dashAutoOpenPoll);
            startDashRecordingAfterRideStart();
            return;
        }
        if (!activityResumed || isFinishing() || isDestroyed() || !rideRunning || !serviceRunning
                || !dashInstalled || !autoOpenEnabled || dashAutoOpenPollCount >= 40) {
            cancelDashAutoOpen();
            return;
        }
        dashAutoOpenPollCount++;
        handler.postDelayed(dashAutoOpenPoll, 250L);
    }

    private void startDashRecordingAfterRideStart() {
        refreshDashInstallation();
        if (!dashInstalled || !activityResumed) return;
        dashRecordingRequestedAt = android.os.SystemClock.elapsedRealtime();
        dashRecordingStatusFresh = false;
        dashRecordingConfirmed = false;
        dashRecordingAccepted = false;
        dashRecordingStarting = true;
        dashRecordingMessage = "Waiting for Dash camera capture.";
        updateDashRecordingIndicator(false, true, false, dashRecordingMessage);
        ensureDashRecordingStatusMonitor();
        showDashRecordingPreview();
    }

    private void ensureDashRecordingStatusMonitor() {
        if (dashButton == null || !dashInstalled) return;
        if (dashStatusListener == null) {
            dashStatusListener = new DashRecordingClient.StatusListener() {
                @Override public boolean visible() {
                    return activityResumed && dashButton != null && dashInstalled
                        && !isFinishing() && !isDestroyed()
                        && getPreferences(0).getBoolean(RideSessionState.PREF_RUNNING, false)
                        && RideDashLeaseService.isRunning();
                }
                @Override public void onStatus(boolean accepted, boolean starting, boolean recording,
                        String message, boolean freshStatus) {
                    dashRecordingStatusFresh = freshStatus;
                    updateDashRecordingIndicator(accepted, starting, recording, message);
                }
            };
        }
        DashRecordingClient.setStatusListener(dashStatusListener);
    }

    private void updateDashRecordingIndicator(boolean accepted, boolean starting, boolean recording, String message) {
        if (DashRecordingClient.START_CANCELLED_MESSAGE.equals(message)) {
            dashRecordingRequestedAt = 0L;
            dashRecordingStatusFresh = false;
        }
        dashRecordingAccepted = accepted;
        dashRecordingStarting = starting;
        dashRecordingConfirmed = recording;
        if (message != null && !message.trim().isEmpty()) dashRecordingMessage = message.trim();
        boolean fresh = dashRecordingStatusFresh;
        boolean actualRecording = fresh && recording;
        boolean actualStarting = fresh && starting;
        if (dashButton != null) {
            String label = DashDockPresentation.label(dashInstalled, actualRecording, actualStarting,
                dashRecordingRequestedAt > 0L, fresh && accepted, fresh);
            dashButton.setText(label);
            dashButton.setTextColor(actualRecording ? RideStyle.DANGER : RideStyle.TEXT);
            dashButton.setContentDescription("RideDeck Dash. "
                + (actualRecording ? "Recording. " : label.replace("\n", ". ") + ". ")
                + "Open ride controls.");
        }
        if (dashControls != null && activityResumed) dashControls.refresh();
    }

    private DashRideControls.State dashControlsState() {
        SharedPreferences prefs = getPreferences(0);
        DashRideControls.State state = new DashRideControls.State();
        state.dashAvailable = dashInstalled;
        state.rideActive = prefs.getBoolean(RideSessionState.PREF_RUNNING, false)
            && RideDashLeaseService.isRunning();
        state.elapsedMillis = state.rideActive
            ? currentRideElapsed(prefs, android.os.SystemClock.elapsedRealtime())
            : prefs.getLong(RideSessionState.PREF_ELAPSED, 0L);
        state.rideHasElapsed = state.elapsedMillis > 0L;
        state.recordingRequested = dashRecordingRequestedAt > 0L;
        state.recordingStatusFresh = dashRecordingStatusFresh;
        state.recording = dashRecordingStatusFresh && dashRecordingConfirmed;
        state.starting = dashRecordingStatusFresh && dashRecordingStarting;
        state.accepted = dashRecordingStatusFresh && dashRecordingAccepted;
        state.autoRecord = RidePreferences.autoOpenDashOnRide(this);
        state.detail = dashControlsMessage(state);
        return state;
    }

    private String dashControlsMessage(DashRideControls.State state) {
        if (!state.dashAvailable) return "Install signed RideDeck Dash to add camera recording.";
        if (!state.rideActive) return "Start or resume a ride to record with Dash and check both camera angles here.";
        if (state.recording) return "Recording with Dash. Pause or End stops the background session.";
        if (state.recordingRequested && !state.recordingStatusFresh)
            return "Checking Dash camera status.";
        if (state.starting)
            return "Dash is starting. Waiting for live camera status.";
        if (state.recordingRequested && !state.accepted)
            return "Dash is unavailable. Check its settings and try again.";
        if (state.accepted) return "Dash is ready. Start recording with the Record with Dash switch.";
        return "Start or resume a ride to record with Dash and check both camera angles here.";
    }

    private void handleDashButton() {
        showDashRideControls();
        DashRideControls.State state = dashControlsState();
        if (!state.dashAvailable || !state.rideActive) return;
        if (dashRecordingRequestedAt > 0L) {
            showDashRecordingPreview();
            return;
        }
        if (!state.autoRecord || pendingDashAutoOpen) return;
        boolean leaseAuthenticated = getPreferences(0)
            .getBoolean(RideSessionState.PREF_DASH_LEASE_ACCEPTED, false);
        if (!leaseAuthenticated) {
            beginDashAutoOpenAfterLease();
            return;
        }
        if (DashDockPresentation.shouldStartRecordingFromControls(state.rideActive,
                state.autoRecord, leaseAuthenticated, dashRecordingRequestedAt > 0L))
            startDashRecordingAfterRideStart();
    }

    private void showDashRideControls() {
        if (dashControls != null && dashControls.isShowing()) {
            dashControls.refresh();
            return;
        }
        dashControls = new DashRideControls(this, new DashRideControls.Host() {
            @Override public DashRideControls.State state() { return dashControlsState(); }
            @Override public void onRideToggle() {
                toggleRide();
                if (dashControls != null) dashControls.refresh();
            }
            @Override public void onRideEnd() {
                cancelDashAutoOpen();
                resetRide();
                if (dashControls != null) dashControls.refresh();
            }
            @Override public void onRecordWithDashChanged(boolean enabled) {
                RidePreferences.setAutoOpenDashOnRide(MainActivity.this, enabled);
                if (!enabled) {
                    cancelDashAutoOpen();
                    if (DashRecordingClient.cancelPendingStart()) {
                        dashRecordingRequestedAt = 0L;
                        dashRecordingAccepted = false;
                        dashRecordingStarting = false;
                        dashRecordingConfirmed = false;
                        updateDashRecordingIndicator(false, false, false, "Dash recording request cancelled.");
                    }
                } else if (getPreferences(0).getBoolean(RideSessionState.PREF_RUNNING, false)
                        && RideDashLeaseService.isRunning() && dashRecordingRequestedAt == 0L) {
                    if (getPreferences(0).getBoolean(RideSessionState.PREF_DASH_LEASE_ACCEPTED, false))
                        startDashRecordingAfterRideStart();
                    else beginDashAutoOpenAfterLease();
                }
                if (dashControls != null) dashControls.refresh();
            }
            @Override public void onDashSettings() { openDashSettings(); }
            @Override public void onDismiss() {
                DashRecordingClient.cancelPendingStart();
                DashRecordingClient.finishPreview(dashPreviewListener());
                if (dashControls != null) dashControls = null;
            }
        });
        dashControls.show();
    }

    private DashRecordingClient.Listener dashPreviewListener() {
        if (dashPreview != null) return dashPreview;
        dashPreview = new DashRecordingClient.Listener() {
            @Override public boolean previewVisible() {
                return dashControls != null && dashControls.previewVisible()
                    && activityResumed && !isFinishing() && !isDestroyed();
            }
            @Override public void onUpdate(boolean accepted, boolean starting, boolean recording, String message,
                    android.graphics.Bitmap rearFrame, android.graphics.Bitmap frontFrame, boolean freshStatus) {
                dashRecordingStatusFresh = freshStatus;
                updateDashRecordingIndicator(accepted, starting, recording, message);
                if (dashControls == null) return;
                String previewMessage = recording && freshStatus ? "● REC"
                    : starting && freshStatus ? "Dash is starting. Waiting for live images."
                    : !freshStatus ? "Checking Dash camera status."
                    : !accepted ? "Dash is unavailable. Check settings and try again."
                    : "Waiting for live camera preview.";
                dashControls.setPreviewStatus(previewMessage, recording && freshStatus);
                dashControls.setPreviewFrames(rearFrame, frontFrame);
                dashControls.refresh();
            }
        };
        return dashPreview;
    }

    private void showDashRecordingPreview() {
        showDashRideControls();
        if (dashControls == null) return;
        DashRecordingClient.openPreview(this, dashPreviewListener());
        dashControls.refresh();
    }

    private void refreshRideSessionUi() {
        if (rideClock == null || rideButton == null) return;
        SharedPreferences prefs = getPreferences(0);
        boolean storedRunning = prefs.getBoolean(RideSessionState.PREF_RUNNING, false);
        boolean serviceRunning = RideDashLeaseService.isRunning();
        boolean uiRunning = "Pause".contentEquals(rideButton.getText());
        if ((storedRunning && !serviceRunning) || storedRunning != uiRunning) restoreRide();
    }

    private void toggleRide() {
        if (rideClock == null || rideButton == null) return;
        SharedPreferences prefs = getPreferences(0);
        long now = android.os.SystemClock.elapsedRealtime();
        if (prefs.getBoolean(RideSessionState.PREF_RUNNING, false)) {
            long elapsed = currentRideElapsed(prefs, now);
            prefs.edit().putBoolean(RideSessionState.PREF_RUNNING, false)
                .putLong(RideSessionState.PREF_ELAPSED, elapsed)
                .remove(RideSessionState.PREF_BASE_ELAPSED)
                .remove(RideSessionState.PREF_STARTED_ELAPSED).apply();
            cancelDashAutoOpen();
            dashRecordingRequestedAt = 0L;
            dashRecordingConfirmed = false;
            dashRecordingAccepted = false;
            dashRecordingStarting = false;
            dashRecordingMessage = "Ride session paused.";
            updateDashRecordingIndicator(false, false, false, dashRecordingMessage);
            RideDashLeaseService.stop(this);
            rideClock.stop(); rideClock.setBase(now - elapsed); rideClock.setText(formatElapsed(elapsed));
            if (dashControls != null) dashControls.refresh();
            setRideButtonState("Resume");
        } else {
            long elapsed = prefs.getLong(RideSessionState.PREF_ELAPSED, 0);
            prefs.edit().putBoolean(RideSessionState.PREF_RUNNING, true)
                .putLong(RideSessionState.PREF_ELAPSED, elapsed)
                .putLong(RideSessionState.PREF_BASE_ELAPSED, elapsed)
                .putLong(RideSessionState.PREF_STARTED_ELAPSED, now).apply();
            try { RideDashLeaseService.start(this); }
            catch (RuntimeException error) {
                prefs.edit().putBoolean(RideSessionState.PREF_RUNNING, false)
                    .remove(RideSessionState.PREF_BASE_ELAPSED)
                    .remove(RideSessionState.PREF_STARTED_ELAPSED).apply();
                RideDeckDiagnostics.failure(this, BugReport.Failure.DASH_START);
                showDashMessage("Ride session could not start. Check RideDeck notifications and try again.");
                restoreRide();
                return;
            }
            rideClock.setBase(now - elapsed); rideClock.start();
            setRideButtonState("Pause");
            beginDashAutoOpenAfterLease();
        }
    }

    private long currentRideElapsed(SharedPreferences prefs, long now) {
        long base = prefs.getLong(RideSessionState.PREF_BASE_ELAPSED, prefs.getLong(RideSessionState.PREF_ELAPSED, 0));
        long started = prefs.getLong(RideSessionState.PREF_STARTED_ELAPSED, now);
        return RideSessionState.elapsed(base, started, now);
    }

    private void restoreRide() {
        if (rideClock == null || rideButton == null) return;
        SharedPreferences prefs = getPreferences(0);
        boolean storedRunning = prefs.getBoolean(RideSessionState.PREF_RUNNING, false);
        long elapsed = prefs.getLong(RideSessionState.PREF_ELAPSED, 0);
        long now = android.os.SystemClock.elapsedRealtime();
        if (RideSessionState.shouldResume(storedRunning, RideDashLeaseService.isRunning())) {
            elapsed = currentRideElapsed(prefs, now);
            rideClock.setBase(now - elapsed); rideClock.start();
            setRideButtonState("Pause");
        } else {
            if (storedRunning) {
                // If the lease service did not survive, retain its checkpoint and never restart it from this Activity.
                prefs.edit().putBoolean(RideSessionState.PREF_RUNNING, false)
                    .remove(RideSessionState.PREF_BASE_ELAPSED)
                    .remove(RideSessionState.PREF_STARTED_ELAPSED).apply();
            }
            rideClock.stop(); rideClock.setBase(now - elapsed); rideClock.setText(formatElapsed(elapsed));
            setRideButtonState(elapsed > 0 ? "Resume" : "Start");
        }
    }

    private void setRideButtonState(String label) {
        if (rideButton == null) return;
        rideButton.setText(label);
        String action = "Pause".equals(label) ? "Pause the active RideDeck ride session"
            : "Resume".equals(label) ? "Resume the RideDeck ride session" : "Start a RideDeck ride session";
        rideButton.setContentDescription(action + ". Long press to end and reset the ride.");
    }

    private String formatElapsed(long elapsed) {
        long seconds = Math.max(0, elapsed / 1000), hours = seconds / 3600, minutes = (seconds % 3600) / 60;
        return String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds % 60);
    }

    private void confirmResetRide() {
        new android.app.AlertDialog.Builder(this).setTitle("End ride")
            .setMessage("End the current RideDeck session and reset the ride timer?")
            .setPositiveButton("End ride", (dialog, which) -> resetRide())
            .setNegativeButton("Keep ride", null).show();
    }

    private void resetRide() {
        cancelDashAutoOpen();
        dashRecordingRequestedAt = 0L;
        dashRecordingConfirmed = false;
        dashRecordingAccepted = false;
        dashRecordingStarting = false;
        dashRecordingMessage = "Ride session ended.";
        updateDashRecordingIndicator(false, false, false, dashRecordingMessage);
        SharedPreferences prefs = getPreferences(0);
        prefs.edit().putBoolean(RideSessionState.PREF_RUNNING, false)
            .putLong(RideSessionState.PREF_ELAPSED, 0)
            .remove(RideSessionState.PREF_BASE_ELAPSED)
            .remove(RideSessionState.PREF_STARTED_ELAPSED).apply();
        RideDashLeaseService.stop(this);
        if (rideClock != null) {
            long now = android.os.SystemClock.elapsedRealtime();
            rideClock.stop(); rideClock.setBase(now); rideClock.setText("00:00");
        }
        setRideButtonState("Start");
    }

    private void addRideAndDashControls(LinearLayout dock, boolean compact) {
        LinearLayout rideControl = new LinearLayout(this);
        rideControl.setOrientation(LinearLayout.VERTICAL); rideControl.setGravity(Gravity.CENTER);
        rideControl.setPadding(dp(2), dp(2), dp(2), dp(2));
        rideControl.setBackground(RideStyle.surface(this, RideStyle.PANEL, 8, true));
        rideClock = new Chronometer(this); rideClock.setFormat("%s");
        rideClock.setTextColor(RideStyle.MUTED); rideClock.setTextSize(compact ? 10 : 12);
        rideClock.setTypeface(Typeface.DEFAULT, Typeface.BOLD); rideClock.setGravity(Gravity.CENTER);
        rideClock.setContentDescription("Ride session timer");
        rideClock.setBase(android.os.SystemClock.elapsedRealtime());
        rideControl.addView(rideClock, new LinearLayout.LayoutParams(-1, dp(compact ? 21 : 24)));
        rideButton = text("Start", compact ? 11 : 12, RideStyle.TEXT, true);
        rideButton.setGravity(Gravity.CENTER); rideButton.setSingleLine(true);
        rideButton.setPadding(dp(2), 0, dp(2), 0);
        rideButton.setBackground(RideStyle.surface(this, RideStyle.RAISED, 8, true));
        rideButton.setClickable(true); rideButton.setFocusable(true);
        rideButton.setOnClickListener(v -> toggleRide());
        rideButton.setOnLongClickListener(v -> { confirmResetRide(); return true; });
        rideControl.addView(rideButton, new LinearLayout.LayoutParams(-1, 0, 1));
        dock.addView(rideControl, rideWeight(compact ? 56 : 64));

        dashButton = rideAction("Dash", false);
        dashButton.setTextSize(DashDockPresentation.DOCK_BUTTON_TEXT_SIZE_SP);
        dashButton.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        dashButton.setSingleLine(false); dashButton.setMaxLines(2); dashButton.setTextSize(13);
        // rideAction supplies the shared rounded charcoal shape and dock margins.
        dashButton.setContentDescription("RideDeck Dash. Open ride controls.");
        dashButton.setVisibility(dashInstalled ? View.VISIBLE : View.GONE);
        dashButton.setOnClickListener(v -> handleDashButton());
        dock.addView(dashButton, rideWeight(compact ? DashDockPresentation.DOCK_COMPACT_HEIGHT_DP
            : DashDockPresentation.DOCK_HEIGHT_DP));
    }

    private void openDashSettings() {
        refreshDashInstallation();
        if (!dashInstalled) {
            showDashMessage("Install the signed RideDeck Dash app to change camera settings.");
            return;
        }
        Intent launch = getPackageManager().getLaunchIntentForPackage(DASH_PACKAGE);
        if (launch == null) {
            showDashMessage("RideDeck Dash settings cannot be opened.");
            return;
        }
        try { startActivity(launch); }
        catch (RuntimeException error) {
            showDashMessage("RideDeck Dash settings could not be opened.");
        }
    }

    private void showDashMessage(String message) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
    }


    private void openMapsAdjacent() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(RidePreferences.selectedMap(this));
        if (launch == null) { RideDeckDiagnostics.failure(this, BugReport.Failure.MAP_OPEN); displayError("Install " + RidePreferences.mapName(this) + " first."); return; }
        // Ask Android to place the selected map beside RideDeck when split screen is available.
        try { startAdjacent(launch); }
        catch (RuntimeException adjacentError) {
            launch.removeFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
            try { startActivity(launch); }
            catch (RuntimeException launchError) { RideDeckDiagnostics.failure(this, BugReport.Failure.MAP_OPEN); displayError("Could not open " + RidePreferences.mapName(this) + "."); }
        }
    }

    private void startAdjacent(Intent intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
        startActivity(intent);
    }






    private void withHeadsetMicrophone(Runnable listen) {
        java.util.ArrayList<String> permissions = new java.util.ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) permissions.add(Manifest.permission.RECORD_AUDIO);
        if (!permissions.isEmpty()) {
            pendingHeadsetVoice = listen; requestPermissions(permissions.toArray(new String[0]), 84); return;
        }
        pendingVoiceOperation = 0;
        android.widget.Toast.makeText(this, "Starting voice input...", android.widget.Toast.LENGTH_SHORT).show();
        headsetMic.start(listen, message -> {
            finishActivity(82); finishActivity(83); voiceReplyTarget = null; showRideMessage(message);
        });
    }

    private void startGoogleVoice() {
        pendingVoiceOperation = 1;
        withHeadsetMicrophone(() -> {
            Intent voice = new Intent(android.speech.RecognizerIntent.ACTION_VOICE_SEARCH_HANDS_FREE);
            voice.putExtra(android.speech.RecognizerIntent.EXTRA_SECURE, getSystemService(android.app.KeyguardManager.class).isKeyguardLocked());
            try { startActivityForResult(voice, 83); }
            catch (android.content.ActivityNotFoundException first) {
                try { startActivityForResult(new Intent("android.intent.action.VOICE_COMMAND"), 83); }
                catch (android.content.ActivityNotFoundException ignored) {
                    headsetMic.release(); showRideMessage("No hands-free assistant is configured. Set your digital assistant in Android Settings.");
                }
            }
        });
    }


    private void showRideMessage(String message) {
        if (trackStatus != null) trackStatus.setText(message);
        else android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
    }


    private void refreshDeviceStatus() {
        if (deviceStatus == null) return;
        if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            deviceStatus.setText("Allow nearby-device access to show connected Bluetooth headsets. Voice input still works with the phone microphone."); return;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) { deviceStatus.setText("This phone does not report Bluetooth support."); return; }
        try {
            if (!a2dpRequested) a2dpRequested = adapter.getProfileProxy(this, profileListener, BluetoothProfile.A2DP);
            if (!headsetRequested) headsetRequested = adapter.getProfileProxy(this, profileListener, BluetoothProfile.HEADSET);
            showBluetoothConnection();
        } catch (SecurityException error) { deviceStatus.setText("Bluetooth permission is needed to read the paired-device list."); }
    }

    private void showBluetoothConnection() {
        if (deviceStatus == null) return;
        try {
            java.util.LinkedHashSet<BluetoothDevice> connected = new java.util.LinkedHashSet<>();
            if (headsetProfile != null) connected.addAll(headsetProfile.getConnectedDevices());
            if (a2dpProfile != null) connected.addAll(a2dpProfile.getConnectedDevices());
            StringBuilder status = new StringBuilder();
            for (BluetoothDevice device : connected) {
                String name = device.getName();
                if (status.length() > 0) status.append("\n\n");
                status.append("Connected: ").append(name == null || name.isEmpty() ? "Bluetooth audio device" : name);
                status.append("\nMusic audio: ").append(a2dpProfile == null ? "checking" : connectionLabel(a2dpProfile.getConnectionState(device)));
                status.append("\nCall audio: ").append(headsetProfile == null ? "checking" : connectionLabel(headsetProfile.getConnectionState(device)));
            }
            if (Build.VERSION.SDK_INT >= 31) {
                android.media.AudioManager manager = getSystemService(android.media.AudioManager.class);
                for (android.media.AudioDeviceInfo device : manager.getAvailableCommunicationDevices()) {
                    if (!HeadsetMicRoute.headsetInput(device.getType(), Build.VERSION.SDK_INT)) continue;
                    String name = device.getProductName().toString();
                    boolean listed = false;
                    for (BluetoothDevice item : connected) if (name.equals(item.getName())) { listed = true; break; }
                    if (listed) continue;
                    if (status.length() > 0) status.append("\n\n");
                    status.append("Connected microphone: ").append(name.isEmpty() ? "Headset" : name);
                }
            }
            if (status.length() == 0) status.append("No Bluetooth headset connected. Voice controls use the phone microphone or a connected wired headset.");
            else status.append("\n\nVoice input prefers an available headset microphone and otherwise uses the phone microphone.\nHeadset battery is not available to this app.");
            deviceStatus.setText(status.toString());
        } catch (SecurityException error) {
            deviceStatus.setText("Bluetooth permission is needed to read connection status.");
        }
    }

    private String connectionLabel(int state) {
        if (state == BluetoothProfile.STATE_CONNECTED) return "connected";
        if (state == BluetoothProfile.STATE_CONNECTING) return "connecting";
        if (state == BluetoothProfile.STATE_DISCONNECTING) return "disconnecting";
        return "not connected";
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (DashRecordingClient.onRequestPermissionsResult(this, requestCode, results)) return;
        if (requestCode == 84) {
            Runnable next = pendingHeadsetVoice; pendingHeadsetVoice = null;
            int operation = pendingVoiceOperation; pendingVoiceOperation = 0;
            boolean granted = results.length > 0;
            for (int value : results) granted &= value == PackageManager.PERMISSION_GRANTED;
            if (granted && next != null) withHeadsetMicrophone(next);
            else if (granted && operation == 1) startGoogleVoice();
            else if (granted && operation == 2 && voiceReplyTarget != null) replyByVoice(voiceReplyTarget);
            else { voiceReplyTarget = null; showRideMessage("Microphone permission is needed for voice input."); }
        }
        if (requestCode == REQUEST_BLUETOOTH) refreshDeviceStatus();
    }

    private void showBugReport() {
        java.util.List<BugReport.Failure> history = RideDeckDiagnostics.failureHistory(this);
        String draft = BugReport.body(BuildConfig.VERSION_NAME, Build.VERSION.SDK_INT, history, true);
        String full = BugReport.body(BuildConfig.VERSION_NAME, Build.VERSION.SDK_INT, history, false);
        new android.app.AlertDialog.Builder(this)
            .setTitle("Review bug report")
            .setMessage("GitHub issues are public. Review this draft before opening GitHub. "
                + "Sign in there, add steps to reproduce, and submit it yourself. "
                + "Leave out private information. Nothing is posted from RideDeck.\n\n" + draft)
            .setPositiveButton("Report on GitHub", (dialog, which) -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(BugReport.issueUrl(draft)))); }
                catch (RuntimeException unavailable) {
                    copyBugReport(full);
                    showDashMessage("Could not open GitHub. The full report was copied.");
                }
            })
            .setNeutralButton("Copy full report", (dialog, which) -> copyBugReport(full))
            .setNegativeButton("Close", null)
            .show();
    }

    private void copyBugReport(String report) {
        android.content.ClipboardManager clipboard = getSystemService(android.content.ClipboardManager.class);
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("RideDeck bug report", report));
        showDashMessage("Bug report copied.");
    }

    private void checkForUpdate() {
        if (checkingUpdate) return;
        checkingUpdate = true;
        updateDeadline = android.os.SystemClock.elapsedRealtime() + 120000L;
        updateStatus.setText("Checking the latest public GitHub release…");
        worker.execute(() -> {
            File partial = null;
            try {
                JSONObject release = getJson("https://api.github.com/repos/" + REPOSITORY + "/releases/latest");
                String tag = release.getString("tag_name"); int localCode = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode; int releaseCode = parseVersionCode(tag);
                if (releaseCode <= localCode) { showUpdateMessage("No newer stable version is available."); return; }
                JSONArray assets = release.getJSONArray("assets"); String apkUrl = null, sumsUrl = null;
                for (int i = 0; i < assets.length(); i++) { JSONObject asset = assets.getJSONObject(i); if (BuildConfig.UPDATE_ASSET.equals(asset.getString("name"))) apkUrl = asset.getString("browser_download_url"); if ("checksums.txt".equals(asset.getString("name"))) sumsUrl = asset.getString("browser_download_url"); }
                if (apkUrl == null || sumsUrl == null) throw new IllegalStateException("The latest release is missing its APK or checksum file.");
                String expectedHash = findHash(downloadText(sumsUrl), BuildConfig.UPDATE_ASSET);
                File updateDir = new File(getCacheDir(), "updates"); if (!updateDir.exists() && !updateDir.mkdirs()) throw new IllegalStateException("Could not prepare the update folder.");
                if (updateDir.getUsableSpace() < UpdatePolicy.MAX_APK_BYTES + 32L * 1024 * 1024) throw new IllegalStateException("Not enough free space for an update.");
                partial = File.createTempFile("update-", ".part", updateDir);
                downloadFile(apkUrl, partial);
                String actualHash = sha256(partial); if (!actualHash.equalsIgnoreCase(expectedHash)) throw new SecurityException("The downloaded APK failed its SHA-256 check.");
                verifyUpdateArchive(partial, localCode, releaseCode);
                File apk = new File(updateDir, BuildConfig.UPDATE_ASSET);
                java.nio.file.Files.move(partial.toPath(), apk.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                partial = null;

                downloadedApk = apk; showUpdateMessage("Version " + tag + " is ready. Android will ask you to approve installation.");
                runOnUiThread(() -> { if (isFinishing() || isDestroyed()) return; if (canInstallPackages()) openInstaller(apk); else startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))); });
            } catch (Exception error) { RideDeckDiagnostics.failure(this, BugReport.Failure.UPDATE); showUpdateMessage("Update check failed: " + safeMessage(error)); }
            finally { if (partial != null) partial.delete(); runOnUiThread(() -> checkingUpdate = false); }
        });
    }

    private int parseVersionCode(String tag) {
        return UpdatePolicy.versionCode(tag);
    }

    private java.util.Set<String> updateSigners(PackageInfo info) throws Exception {
        android.content.pm.Signature[] signatures = Build.VERSION.SDK_INT >= 28
            ? info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners() : info.signatures;
        java.util.Set<String> result = new java.util.HashSet<>();
        if (signatures != null) for (android.content.pm.Signature signature : signatures)
            result.add(android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()), android.util.Base64.NO_WRAP));
        return result;
    }

    private void verifyUpdateArchive(File archive, int localVersion, int advertisedVersion) throws Exception {
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo candidate = getPackageManager().getPackageArchiveInfo(archive.getPath(), flags);
        PackageInfo installed = getPackageManager().getPackageInfo(getPackageName(), flags);
        if (candidate == null || !UpdatePolicy.candidate(getPackageName(), candidate.packageName, localVersion,
                candidate.versionCode, advertisedVersion, updateSigners(installed), updateSigners(candidate)))
            throw new SecurityException("Update package, version or signing identity does not match RideDeck.");
    }

    private void checkUpdateTransfer() throws java.io.IOException {
        if (Thread.currentThread().isInterrupted() || android.os.SystemClock.elapsedRealtime() > updateDeadline)
            throw new java.io.IOException("Update cancelled or timed out.");
    }

    private JSONObject getJson(String address) throws Exception { HttpURLConnection c = openConnection(address); try (InputStream in = c.getInputStream()) { return new JSONObject(readText(in)); } finally { c.disconnect(); } }
    private String downloadText(String address) throws Exception { HttpURLConnection c = openConnection(address); try (InputStream in = c.getInputStream()) { return readText(in); } finally { c.disconnect(); } }
    private HttpURLConnection openConnection(String address) throws Exception {
        for(int redirects=0;redirects<=5;redirects++) {
            checkUpdateTransfer();URL url=ReleaseUrlPolicy.validate(address,REPOSITORY);HttpURLConnection c=(HttpURLConnection)url.openConnection();
            c.setConnectTimeout(15000);c.setReadTimeout(15000);c.setInstanceFollowRedirects(false);c.setRequestProperty("User-Agent","RideDeck-Android");
            if("api.github.com".equalsIgnoreCase(url.getHost()))c.setRequestProperty("Accept","application/vnd.github+json");
            activeUpdateConnection=c;int code=c.getResponseCode();
            if(code==301||code==302||code==303||code==307||code==308){String location=c.getHeaderField("Location");c.disconnect();activeUpdateConnection=null;if(location==null)throw new java.io.IOException("Update redirect did not include a destination.");address=new URL(url,location).toString();continue;}
            if(code!=200){c.disconnect();activeUpdateConnection=null;throw new java.io.IOException("GitHub update returned HTTP "+code+".");}
            return c;
        }
        throw new java.io.IOException("Too many update redirects.");
    }
    private String readText(InputStream input) throws Exception { java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(); byte[] buffer = new byte[4096]; int n; while ((n = input.read(buffer)) != -1) { checkUpdateTransfer(); if (out.size() + n > UpdatePolicy.MAX_TEXT_BYTES) throw new java.io.IOException("Update response is too large."); out.write(buffer, 0, n); } return out.toString("UTF-8"); }
    private String findHash(String checksums, String filename) { for (String line : checksums.split("\\r?\\n")) { String[] f = line.trim().split("\\s+"); if (f.length == 2 && f[1].replaceFirst("^\\*", "").equals(filename) && f[0].matches("[a-fA-F0-9]{64}")) return f[0]; } throw new IllegalStateException("No valid SHA-256 checksum was published for the APK."); }
    private void downloadFile(String address, File target) throws Exception { HttpURLConnection c = openConnection(address); try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(target)) { byte[] buffer = new byte[8192]; int count; long total = 0; while ((count = in.read(buffer)) != -1) { checkUpdateTransfer(); total += count; if (total > UpdatePolicy.MAX_APK_BYTES) throw new java.io.IOException("Update APK is too large."); out.write(buffer, 0, count); } } finally { c.disconnect(); } }
    private String sha256(File file) throws Exception { MessageDigest d = MessageDigest.getInstance("SHA-256"); try (InputStream in = new java.io.FileInputStream(file)) { byte[] b = new byte[8192]; int n; while ((n = in.read(b)) != -1) d.update(b, 0, n); } StringBuilder s = new StringBuilder(); for (byte v : d.digest()) s.append(String.format(Locale.ROOT, "%02x", v & 0xff)); return s.toString(); }
    private boolean canInstallPackages() { return Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls(); }
    private void openInstaller(File apk) { try { Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".apkprovider", apk); Intent i = new Intent(Intent.ACTION_VIEW); i.setDataAndType(uri, "application/vnd.android.package-archive"); i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION); if (downloadedApk != null && downloadedApk.equals(apk)) downloadedApk = null; startActivity(i); } catch (Exception e) { showUpdateMessage("Could not open Android’s installer: " + safeMessage(e)); } }
    private void showUpdateMessage(String message) { runOnUiThread(() -> { if (!isFinishing() && !isDestroyed() && updateStatus != null) updateStatus.setText(message); }); }
    private String safeMessage(Exception error) { String m = error.getMessage(); return m == null || m.isBlank() ? error.getClass().getSimpleName() : m; }
    private String appVersion() { try { PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0); return info.versionName + " (" + info.versionCode + ")"; } catch (Exception ignored) { return "unknown"; } }
    private TextView text(String value, int size, int color, boolean bold) { TextView v = new TextView(this); v.setText(value); v.setTextSize(size); v.setTextColor(color); v.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL)); return v; }
    private Button button(String label) { Button b = new Button(this); b.setText(label); RideStyle.action(b, false); return b; }
    private LinearLayout.LayoutParams params() { return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); }
    private LinearLayout.LayoutParams buttonParams() { LinearLayout.LayoutParams p = params(); p.topMargin = dp(8); return p; }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

}
