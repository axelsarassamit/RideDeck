package com.axelsarassamit.gx12;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;
import java.lang.ref.WeakReference;

/** Capability-bound host client for Dash recording and the embedded camera preview. */
public final class DashRecordingClient {
    private static final String DASH_PACKAGE = DashPackageVerifier.PACKAGE_NAME;
    private static final String DASH_SERVICE = "com.axelsarassamit.ridedeck.dash.CompanionRecordingService";
    private static final int MSG_START = 1;
    private static final int MSG_PREVIEW = 2;
    private static final int MSG_STATUS = 3;
    private static final int REQUEST_PERMISSIONS = 0x5da;
    private static final int PROTOCOL_VERSION = 1;
    private static final int MAX_FRAME_BYTES = 100000;
    private static final int MAX_TOTAL_FRAME_BYTES = 200000;
    private static final long START_GESTURE_TTL_MS = 60000L;
    private static final long START_FOCUS_RETRY_MS = 50L;
    private static final long START_FOCUS_WAIT_MS = 1000L;
    static final String START_CANCELLED_MESSAGE = "Dash start cancelled. Tap Start or Resume to try again.";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final HandlerThread IO_THREAD = startIoThread();
    private static final Handler IO = new Handler(IO_THREAD.getLooper());
    private static Context app;
    private static WeakReference<Activity> permissionActivity = new WeakReference<>(null);
    private static Messenger remote;
    private static long nextRequestId;
    private static long pendingRequestId;
    private static ServiceConnection connection;
    private static boolean bound;
    private static boolean startSent;
    private static boolean accepted;
    private static boolean recordingStartSent;
    private static boolean statusTrackingRequested;
    private static WeakReference<Activity> statusActivity = new WeakReference<>(null);
    private static boolean startGesturePending;
    private static long startGestureDeadline;
    private static long startFocusDeadline;
    private static WeakReference<Activity> startGestureActivity = new WeakReference<>(null);
    private static boolean requestPending;
    private static int pendingWhat;
    private static Listener listener;
    private static WeakReference<StatusListener> statusListener = new WeakReference<>(null);
    private static final Runnable statusRebind = () -> {
        synchronized (DashRecordingClient.class) {
            Activity activity = statusActivity.get();
            StatusListener target = statusListener.get();
            if (statusTrackingRequested && activity != null && !activity.isFinishing() && !activity.isDestroyed()
                    && target != null && target.visible() && !bound && remote == null) bindForStatus(activity);
        }
    };

    private static HandlerThread startIoThread() {
        HandlerThread thread = new HandlerThread("RideDeck-Dash-client-io");
        thread.start();
        return thread;
    }

    public interface Listener {
        boolean previewVisible();
        void onUpdate(boolean accepted, boolean starting, boolean recording, String message, Bitmap rear, Bitmap front, boolean freshStatus);
    }

    public interface StatusListener {
        boolean visible();
        void onStatus(boolean accepted, boolean starting, boolean recording, String message, boolean freshStatus);
    }

    private static final Runnable startFocusRetry = DashRecordingClient::retryStartWhenVisible;

    private static final Runnable requestTimeout = () -> { synchronized (DashRecordingClient.class) {
        if (!requestPending) return;
        int expiredWhat = pendingWhat;
        requestPending = false;
        pendingWhat = 0;
        pendingRequestId = 0L;
        if (expiredWhat == MSG_START) {
            accepted = false;
            startSent = false;
            recordingStartSent = false;
            clearStartGesture();
            notifyListener(false, false, false, "Dash did not confirm the recording request.", null, null);
            notifyStatus(false, false, false, "Dash did not confirm the recording request.");
        } else {
            notifyStatus(false, false, false, "Dash recording status is unavailable.");
        }
        MAIN.postDelayed(DashRecordingClient::scheduleNextPoll, 1000L);
    }};

    private static void clearStartGesture() {
        MAIN.removeCallbacks(startFocusRetry);
        startGesturePending = false;
        startGestureDeadline = 0L;
        startFocusDeadline = 0L;
        startGestureActivity.clear();
    }

    private static boolean isCurrentStartGesture(Activity origin, Listener preview) {
        return startGesturePending && SystemClock.elapsedRealtime() < startGestureDeadline
            && origin != null && !origin.isFinishing() && !origin.isDestroyed()
            && startGestureActivity.get() == origin && preview != null;
    }

    private static boolean hasVisibleStartGesture() {
        Activity origin = startGestureActivity.get();
        Listener preview = listener;
        return isCurrentStartGesture(origin, preview) && preview.previewVisible();
    }

    private static void scheduleStartFocusRetry() {
        MAIN.removeCallbacks(startFocusRetry);
        MAIN.post(startFocusRetry);
    }

    private static void beginStartFocusWait() {
        long now = SystemClock.elapsedRealtime();
        startFocusDeadline = Math.min(startGestureDeadline, now + START_FOCUS_WAIT_MS);
        scheduleStartFocusRetry();
    }

    private static synchronized void retryStartWhenVisible() {
        if (!startGesturePending || startSent || recordingStartSent) return;
        Activity origin = startGestureActivity.get();
        Listener preview = listener;
        long now = SystemClock.elapsedRealtime();
        long deadline = Math.min(startGestureDeadline, startFocusDeadline);
        boolean hostAlive = origin != null && !origin.isFinishing() && !origin.isDestroyed();
        if (!DashRecordingProtocol.shouldWaitForStartFocus(startGesturePending, hostAlive,
                preview != null, startSent || recordingStartSent, now, deadline)) {
            failPendingStartGesture();
            return;
        }
        boolean previewVisible = preview.previewVisible();
        if (DashRecordingProtocol.shouldSendVisibleStart(startGesturePending, hostAlive,
                preview != null, previewVisible, remote != null, startSent || recordingStartSent,
                now, deadline)) {
            sendStart();
            return;
        }
        if (previewVisible && remote == null && !bound) bindFromVisibleHost(origin);
        if (startGesturePending && !startSent)
            MAIN.postDelayed(startFocusRetry, START_FOCUS_RETRY_MS);
    }

    private static void failPendingStartGesture() {
        if (pendingWhat == MSG_START) clearPendingRequest();
        startSent = false;
        recordingStartSent = false;
        accepted = false;
        clearStartGesture();
        notifyListener(false, false, false, START_CANCELLED_MESSAGE, null, null, false);
        notifyStatus(false, false, false, START_CANCELLED_MESSAGE, false);
    }

    private static PendingIntent getStartIntent(Bundle data) {
        if (data == null) return null;
        try {
            data.setClassLoader(PendingIntent.class.getClassLoader());
            if (Build.VERSION.SDK_INT >= 33) return data.getParcelable("startIntent", PendingIntent.class);
            return data.getParcelable("startIntent");
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean isTrustedDashStartIntent(PendingIntent startIntent) {
        if (startIntent == null || app == null || (Build.VERSION.SDK_INT >= 31 && !startIntent.isImmutable())
                || !DASH_PACKAGE.equals(startIntent.getCreatorPackage())
                || !DashPackageVerifier.isInstalledAndSigned(app)) return false;
        try {
            int dashUid = app.getPackageManager().getApplicationInfo(DASH_PACKAGE, 0).uid;
            return startIntent.getCreatorUid() == dashUid;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return false;
        }
    }

    private static void clearPendingRequest() {
        requestPending = false;
        pendingWhat = 0;
        pendingRequestId = 0L;
        MAIN.removeCallbacks(requestTimeout);
    }

    private static final Runnable poll = () -> { synchronized (DashRecordingClient.class) {
        Listener target = listener;
        if (!DashRecordingProtocol.shouldPoll(statusTrackingRequested, remote != null, requestPending,
                target != null && target.previewVisible(), false)) return;
        try {
            Message request = Message.obtain(null, MSG_PREVIEW);
            Bundle data = new Bundle();
            data.putInt("protocolVersion", PROTOCOL_VERSION);
            request.setData(data);
            beginRequest(request, MSG_PREVIEW, 3000L);
            remote.send(request);
        } catch (RuntimeException | RemoteException error) {
            clearPendingRequest();
            notifyListener(false, false, false, "Dash preview connection was lost.", null, null);
            MAIN.postDelayed(DashRecordingClient::scheduleNextPoll, 1000L);
        }
    }};

    private static final Runnable statusPoll = () -> { synchronized (DashRecordingClient.class) {
        StatusListener target = statusListener.get();
        if (!DashRecordingProtocol.shouldPoll(statusTrackingRequested, remote != null, requestPending,
                false, target != null && target.visible())) return;
        try {
            Message request = Message.obtain(null, MSG_STATUS);
            Bundle data = new Bundle();
            data.putInt("protocolVersion", PROTOCOL_VERSION);
            request.setData(data);
            beginRequest(request, MSG_STATUS, 3000L);
            remote.send(request);
        } catch (RuntimeException | RemoteException error) {
            clearPendingRequest();
            notifyStatus(false, false, false, "Dash recording status is unavailable.");
            MAIN.postDelayed(DashRecordingClient::scheduleNextPoll, 1000L);
        }
    }};

    private static synchronized void scheduleNextPoll() {
        Listener preview = listener;
        StatusListener status = statusListener.get();
        boolean previewVisible = preview != null && preview.previewVisible();
        boolean statusVisible = status != null && status.visible();
        if (!DashRecordingProtocol.shouldPoll(statusTrackingRequested, remote != null, requestPending,
                previewVisible, statusVisible)) return;
        if (previewVisible) MAIN.post(poll);
        else MAIN.post(statusPoll);
    }

    private DashRecordingClient() { }

    public static synchronized void start(Activity activity, Listener target) {
        if (activity == null || target == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (!DashPackageVerifier.supportsPendingIntentRecording(activity)) {
            target.onUpdate(false, false, false, "Update signed RideDeck Dash to version 0.5.3 or later.", null, null, false);
            return;
        }
        app = activity.getApplicationContext();
        listener = target;
        accepted = false;
        startSent = false;
        recordingStartSent = false;
        statusTrackingRequested = false;
        clearPendingRequest();
        clearStartGesture();
        startGestureActivity = new WeakReference<>(activity);
        startGesturePending = true;
        startGestureDeadline = SystemClock.elapsedRealtime() + START_GESTURE_TTL_MS;
        java.util.ArrayList<String> missing = new java.util.ArrayList<>();
        if (activity.checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            missing.add(android.Manifest.permission.CAMERA);
        if (activity.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            missing.add(android.Manifest.permission.RECORD_AUDIO);
        if (!missing.isEmpty()) {
            permissionActivity = new WeakReference<>(activity);
            try { activity.requestPermissions(missing.toArray(new String[0]), REQUEST_PERMISSIONS); }
            catch (RuntimeException error) {
                clearStartGesture();
                notifyListener(false, false, false, "Grant Camera and Microphone permissions to RideDeck, then try again.", null, null);
            }
            return;
        }
        beginStartFocusWait();
    }

    public static synchronized boolean onRequestPermissionsResult(Activity activity, int requestCode, int[] results) {
        if (requestCode != REQUEST_PERMISSIONS) return false;
        Activity pending = permissionActivity.get();
        permissionActivity.clear();
        if (pending != activity || activity.isFinishing() || activity.isDestroyed()) return true;
        Listener target = listener;
        if (target == null || !isCurrentStartGesture(activity, target)) {
            clearStartGesture();
            notifyListener(false, false, false, "Return to RideDeck and start the ride again to begin Dash recording.", null, null);
            return true;
        }
        boolean granted = results != null && results.length > 0;
        if (granted) for (int result : results) granted &= result == PackageManager.PERMISSION_GRANTED;
        if (!granted) {
            clearStartGesture();
            notifyListener(false, false, false, "Camera and Microphone access are required for Dash recording. Enable them for RideDeck and try again.", null, null);
            return true;
        }
        beginStartFocusWait();
        return true;
    }

    private static void bindFromVisibleHost(Activity activity) {
        Listener target = listener;
        if (target == null) return;
        if (!hasVisibleStartGesture()) {
            if (startGesturePending) scheduleStartFocusRetry();
            return;
        }
        if (remote != null) {
            sendStart();
            return;
        }
        if (bound) return;
        Intent intent = new Intent().setComponent(new ComponentName(DASH_PACKAGE, DASH_SERVICE));
        int flags = Context.BIND_AUTO_CREATE;
        if (Build.VERSION.SDK_INT >= 30) flags |= Context.BIND_INCLUDE_CAPABILITIES;
        connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, android.os.IBinder binder) {
                synchronized (DashRecordingClient.class) {
                    remote = new Messenger(binder);
                    if (DashRecordingProtocol.shouldSendStart(hasVisibleStartGesture(), false)) sendStart();
                    else if (startGesturePending) scheduleStartFocusRetry();
                    else scheduleNextPoll();
                }
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                synchronized (DashRecordingClient.class) {
                    remote = null;
                    startSent = false;
                    accepted = false;
                    clearPendingRequest();
                    clearStartGesture();
                    MAIN.removeCallbacks(poll);
                    MAIN.removeCallbacks(statusPoll);
                    notifyListener(false, false, false, "Dash recording connection ended.", null, null, false);
                }
            }
            @Override public void onBindingDied(ComponentName name) { recoverAfterBindingLoss(); }
            @Override public void onNullBinding(ComponentName name) { recoverAfterBindingLoss(); }
        };
        try {
            // Called only from the visible host Activity after an explicit recording choice.
            ServiceConnection attempted = connection;
            bound = app.bindService(intent, attempted, flags);
            if (!bound) { cleanupFailedBind(attempted); clearStartGesture(); notifyListener(false, false, false, Build.VERSION.SDK_INT < 30
                    ? "Dash background camera access is unavailable on this Android version."
                    : "Dash recording service is unavailable. Update Dash and try again.", null, null); }
        } catch (RuntimeException error) {
            cleanupFailedBind(connection);
            clearStartGesture();
            notifyListener(false, false, false, Build.VERSION.SDK_INT < 30
                    ? "Dash background camera access is unavailable on this Android version."
                    : "Dash recording service could not be reached.", null, null);
        }
    }

    private static void beginRequest(Message request, int what, long timeoutMs) {
        long requestId = nextRequestId + 1L;
        if (requestId == 0L) requestId = 1L;
        nextRequestId = requestId;
        pendingRequestId = requestId;
        final long currentRequestId = requestId;
        requestPending = true;
        pendingWhat = what;
        request.replyTo = new Messenger(new Handler(IO.getLooper()) {
            @Override public void handleMessage(Message response) {
                if (!DashRecordingProtocol.isCurrentResponse(currentRequestId, pendingRequestId,
                        what, pendingWhat, requestPending, response.what)) return;
                handleReply(response);
            }
        });
        MAIN.removeCallbacks(requestTimeout);
        MAIN.postDelayed(requestTimeout, timeoutMs);
    }

    private static synchronized void handleReply(Message message) {
                Bundle data = message.getData();
                if (!isTrustedDashReply(message)) return;
                boolean protocolOk = data != null && data.getInt("protocolVersion", 0) == PROTOCOL_VERSION;
                boolean acceptedPresent = data != null && data.containsKey("accepted");
                boolean ok = acceptedPresent && data.getBoolean("accepted", false);
                boolean starting = data != null && data.getBoolean("starting", false);
                boolean recording = data != null && data.getBoolean("recording", false);
                String text = data == null ? "Dash status is unavailable." : data.getString("message", "");
                boolean messagePresent = data != null && data.containsKey("message");
                if (message.what == MSG_STATUS) {
                    if (pendingWhat != MSG_STATUS) return;
                    clearPendingRequest();
                    boolean valid = DashRecordingProtocol.hasValidReply(protocolOk, acceptedPresent, ok,
                        data != null && data.containsKey("recording"), data != null && data.containsKey("starting"),
                        messagePresent, true);
                    if (!valid) {
                        accepted = false;
                        notifyStatus(false, false, false, "Dash recording status is unavailable.", false);
                    } else {
                        accepted = ok;
                        notifyStatus(ok, starting, recording, text, ok);
                    }
                    MAIN.postDelayed(DashRecordingClient::scheduleNextPoll, 1000L);
                    return;
                }
                if (message.what == MSG_START && pendingWhat != MSG_START) return;
                if (message.what == MSG_PREVIEW && pendingWhat != MSG_PREVIEW) return;
                if (!protocolOk || !acceptedPresent || !messagePresent) {
                    clearPendingRequest();
                    accepted = false;
                    clearStartGesture();
                    notifyListener(false, false, false, "Dash needs a compatible update.", null, null, false);
                    MAIN.postDelayed(DashRecordingClient::scheduleNextPoll, 1000L);
                    return;
                }
                if (message.what == MSG_START) {
                    clearPendingRequest();
                    PendingIntent startIntent = getStartIntent(data);
                    if (!ok || !hasVisibleStartGesture() || !isTrustedDashStartIntent(startIntent)) {
                        accepted = false;
                        startSent = false;
                        recordingStartSent = false;
                        clearStartGesture();
                        String failure = !ok ? text : !hasVisibleStartGesture()
                            ? "Return to RideDeck and start the ride again to begin Dash recording."
                            : "Dash did not provide a trusted recording start token. Update Dash and try again.";
                        notifyListener(false, false, false, failure, null, null);
                        notifyStatus(false, false, false, failure);
                        return;
                    }
                    try {
                        sendDashStart(startIntent);
                        clearStartGesture();
                        recordingStartSent = true;
                        statusTrackingRequested = true;
                        accepted = true;
                        notifyListener(true, false, false, text, null, null, false);
                        scheduleNextPoll();
                    } catch (PendingIntent.CanceledException | RuntimeException error) {
                        accepted = false;
                        startSent = false;
                        recordingStartSent = false;
                        clearStartGesture();
                        String failure = "Dash recording could not be started. Return to RideDeck and try again.";
                        notifyListener(false, false, false, failure, null, null);
                        notifyStatus(false, false, false, failure);
                    }
                } else if (message.what == MSG_PREVIEW) {
                    clearPendingRequest();
                    boolean valid = DashRecordingProtocol.hasValidReply(protocolOk, acceptedPresent, ok,
                        data.containsKey("recording"), data.containsKey("starting"), messagePresent, true);
                    if (!valid || !ok) {
                        accepted = false;
                        notifyListener(false, false, false, ok ? "Dash camera status is unavailable." : text,
                            null, null, false);
                        MAIN.postDelayed(DashRecordingClient::scheduleNextPoll, 1000L);
                        return;
                    }
                    accepted = true;
                    byte[] rearBytes = data.getByteArray("rearJpeg");
                    byte[] frontBytes = data.getByteArray("frontJpeg");
                    int total = (rearBytes == null ? 0 : rearBytes.length) + (frontBytes == null ? 0 : frontBytes.length);
                    Bitmap rear = total <= MAX_TOTAL_FRAME_BYTES ? decode(rearBytes) : null;
                    Bitmap front = total <= MAX_TOTAL_FRAME_BYTES ? decode(frontBytes) : null;
                    notifyListener(true, starting, recording, text, rear, front, true);
                    MAIN.postDelayed(DashRecordingClient::scheduleNextPoll, 1000L);
                }

    }

    private static boolean isTrustedDashReply(Message message) {
        if (message == null || app == null || !DashPackageVerifier.isInstalledAndSigned(app)) return false;
        try {
            int dashUid = app.getPackageManager().getApplicationInfo(DASH_PACKAGE, 0).uid;
            return DashRecordingProtocol.isTrustedSender(message.sendingUid, dashUid);
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return false;
        }
    }

    private static void sendDashStart(PendingIntent startIntent) throws PendingIntent.CanceledException {
        if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions options = ActivityOptions.makeBasic();
            int mode = Build.VERSION.SDK_INT >= 36
                ? ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
                : ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED;
            options.setPendingIntentBackgroundActivityStartMode(mode);
            startIntent.send(app, 0, null, null, null, null, options.toBundle());
        } else {
            startIntent.send();
        }
    }

    private static Bitmap decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_FRAME_BYTES) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth < 1 || bounds.outWidth > 1280
                || bounds.outHeight < 1 || bounds.outHeight > 1280) return null;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
    }

    private static void sendStart() {
        if (remote == null || startSent) return;
        if (!hasVisibleStartGesture()) {
            scheduleStartFocusRetry();
            return;
        }
        try {
            Message request = Message.obtain(null, MSG_START);
            Bundle data = new Bundle();
            data.putInt("protocolVersion", PROTOCOL_VERSION);
            request.setData(data);
            startSent = true;
            beginRequest(request, MSG_START, 5000L);
            remote.send(request);
        } catch (RuntimeException | RemoteException error) {
            startSent = false;
            recordingStartSent = false;
            clearStartGesture();
            clearPendingRequest();
            notifyListener(false, false, false, "Dash could not accept the recording request.", null, null);
        }
    }

    private static void notifyListener(boolean ok, boolean starting, boolean recording, String text,
            Bitmap rear, Bitmap front) {
        notifyListener(ok, starting, recording, text, rear, front, false);
    }

    private static void notifyListener(boolean ok, boolean starting, boolean recording, String text,
            Bitmap rear, Bitmap front, boolean freshStatus) {
        Listener target = listener;
        if (target != null) MAIN.post(() -> {
            Listener current = listener;
            if (current != null && current.previewVisible()) current.onUpdate(ok, starting, recording, text, rear, front, freshStatus);
        });
        notifyStatus(ok, starting, recording, text, freshStatus);
    }

    private static void notifyStatus(boolean ok, boolean starting, boolean recording, String text) {
        notifyStatus(ok, starting, recording, text, false);
    }

    private static void notifyStatus(boolean ok, boolean starting, boolean recording, String text,
            boolean freshStatus) {
        StatusListener target = statusListener.get();
        if (target == null) return;
        MAIN.post(() -> {
            StatusListener current = statusListener.get();
            if (current != null && current.visible()) current.onStatus(ok, starting, recording, text, freshStatus);
        });
    }

    public static synchronized void setStatusListener(StatusListener target) {
        statusListener = new WeakReference<>(target);
        scheduleNextPoll();
    }

    /** Reconnects only to read authenticated camera status. It never issues a recording start. */
    public static synchronized void refreshStatus(Activity activity, boolean requestWasMade) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        app = activity.getApplicationContext();
        statusActivity = new WeakReference<>(activity);
        statusTrackingRequested |= requestWasMade;
        StatusListener target = statusListener.get();
        if (!statusTrackingRequested || target == null || !target.visible()) return;
        if (remote != null) {
            scheduleNextPoll();
            return;
        }
        if (DashRecordingProtocol.shouldReconnect(statusTrackingRequested, target.visible(), bound))
            bindForStatus(activity);
    }

    private static void bindForStatus(Activity activity) {
        StatusListener target = statusListener.get();
        if (activity == null || target == null || !target.visible() || bound || remote != null
                || !statusTrackingRequested || !DashPackageVerifier.isInstalledAndSigned(app)) return;
        Intent intent = new Intent().setComponent(new ComponentName(DASH_PACKAGE, DASH_SERVICE));
        int flags = Context.BIND_AUTO_CREATE;
        if (Build.VERSION.SDK_INT >= 30) flags |= Context.BIND_INCLUDE_CAPABILITIES;
        connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, android.os.IBinder binder) {
                synchronized (DashRecordingClient.class) {
                    remote = new Messenger(binder);
                    if (DashRecordingProtocol.shouldSendStart(hasVisibleStartGesture(), true)) sendStart();
                    else scheduleNextPoll();
                }
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                synchronized (DashRecordingClient.class) {
                    remote = null;
                    clearPendingRequest();
                    notifyStatus(false, false, false, "Dash recording status is unavailable.", false);
                }
            }
            @Override public void onBindingDied(ComponentName name) { recoverAfterBindingLoss(); }
            @Override public void onNullBinding(ComponentName name) { recoverAfterBindingLoss(); }
        };
        try {
            ServiceConnection attempted = connection;
            bound = app.bindService(intent, attempted, flags);
            if (!bound) cleanupFailedBind(attempted);
            if (!bound) notifyStatus(false, false, false, "Dash recording status is unavailable.", false);
        } catch (RuntimeException error) {
            cleanupFailedBind(connection);
            notifyStatus(false, false, false, "Dash recording status is unavailable.", false);
        }
    }

    private static void recoverAfterBindingLoss() {
        synchronized (DashRecordingClient.class) {
            ServiceConnection lost = connection;
            Context context = app;
            boolean wasBound = bound;
            connection = null;
            bound = false;
            remote = null;
            startSent = false;
            accepted = false;
            clearPendingRequest();
            clearStartGesture();
            if (wasBound && lost != null && context != null) {
                try { context.unbindService(lost); } catch (RuntimeException ignored) { }
            }
            notifyStatus(false, false, false, "Dash recording status is unavailable.", false);
            StatusListener status = statusListener.get();
            if (statusTrackingRequested && statusActivity.get() != null && status != null && status.visible()) {
                MAIN.removeCallbacks(statusRebind);
                MAIN.postDelayed(statusRebind, 1000L);
            }
        }
    }

    private static void cleanupFailedBind(ServiceConnection attempted) {
        Context context = app;
        if (attempted != null && context != null) {
            try { context.unbindService(attempted); } catch (RuntimeException ignored) { }
        }
        if (connection == attempted) connection = null;
        bound = false;
        remote = null;
    }

    public static synchronized void clearStatusListener() {
        statusListener.clear();
        statusActivity.clear();
        MAIN.removeCallbacks(statusPoll);
        MAIN.removeCallbacks(statusRebind);
    }

    public static synchronized void clearStatusListener(StatusListener owner) {
        if (statusListener.get() == owner) clearStatusListener();
    }

    public static synchronized boolean cancelPendingStart() {
        if (recordingStartSent || (!startGesturePending && pendingWhat != MSG_START)) return false;
        if (pendingWhat == MSG_START) clearPendingRequest();
        startSent = false;
        accepted = false;
        permissionActivity.clear();
        clearStartGesture();
        notifyListener(false, false, false, START_CANCELLED_MESSAGE, null, null, false);
        notifyStatus(false, false, false, START_CANCELLED_MESSAGE, false);
        return true;
    }

    public static synchronized boolean cancelPendingStartForHostPause(Activity activity) {
        if (activity != null && permissionActivity.get() == activity) return false;
        return cancelPendingStart();
    }

    public static synchronized boolean attachPreview(Activity activity, Listener target) {
        if (activity == null || target == null || activity.isFinishing() || activity.isDestroyed()
                || !statusTrackingRequested || remote == null || !bound) return false;
        listener = target;
        scheduleNextPoll();
        return true;
    }

    public static synchronized void openPreview(Activity activity, Listener target) {
        if (attachPreview(activity, target)) return;
        start(activity, target);
    }

    public static synchronized void refreshPreview() {
        scheduleNextPoll();
    }

    public static synchronized void finishPreview() {
        listener = null;
        if (!recordingStartSent && (startGesturePending || pendingWhat == MSG_START)) {
            if (pendingWhat == MSG_START) clearPendingRequest();
            startSent = false;
            accepted = false;
            clearStartGesture();
            permissionActivity.clear();
        } else {
            clearStartGesture();
        }
        MAIN.removeCallbacks(poll);
        scheduleNextPoll();
    }

    public static synchronized void finishPreview(Listener owner) {
        if (listener == owner) finishPreview();
    }

    public static synchronized void end(Context context) {
        finishPreview();
        accepted = false;
        startSent = false;
        recordingStartSent = false;
        statusTrackingRequested = false;
        clearStartGesture();
        clearPendingRequest();
        remote = null;
        if (bound && connection != null) {
            try { (app == null ? context.getApplicationContext() : app).unbindService(connection); }
            catch (RuntimeException ignored) { }
        }
        bound = false;
        connection = null;
        permissionActivity.clear();
        statusListener.clear();
        statusActivity.clear();
        MAIN.removeCallbacks(statusPoll);
        MAIN.removeCallbacks(statusRebind);
    }
}
