package com.example;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

// [ServerMode] State machine for automated missed-call callback, IVR PIN/destination, and Leg A<->Leg B bridge
public class IPDialServerMode implements SipEngine.ServerSipListener {

    private static final String TAG = "SALAM_SERVER";
    private static final long INPUT_TIMEOUT_MS = 45_000L;

    public enum SessionState {
        IDLE,
        WAITING_CALLBACK_DELAY,
        CALLING_LEG_A,
        IVR_PIN,
        IVR_DEST,
        CALLING_LEG_B,
        BRIDGED
    }

    public interface StatusObserver {
        void onServerStatusChanged(String statusText);
    }

    private static IPDialServerMode instance;

    private final Context context;
    private final SipEngine sip;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile StatusObserver statusObserver;

    private volatile SessionState state = SessionState.IDLE;
    private volatile CallLeg legA;
    private volatile CallLeg legB;
    private volatile String activeCaller = "";
    private volatile String activeDestination = "";
    private volatile long sessionStartMs = 0L;
    private volatile long bridgedStartMs = 0L;
    private final StringBuilder dtmfBuffer = new StringBuilder();
    private int wrongPinAttempts = 0;
    private String lastError = "";

    private Runnable callbackDelayRunnable;
    private Runnable inputTimeoutRunnable;
    private Runnable maxSessionRunnable;

    private IPDialServerMode(Context c) {
        this.context = c.getApplicationContext();
        this.sip = SipEngine.get(this.context);
        this.sip.setServerListener(this);
    }

    public static synchronized IPDialServerMode getInstance(Context c) {
        if (instance == null) {
            instance = new IPDialServerMode(c);
        }
        return instance;
    }

    public void setStatusObserver(StatusObserver obs) {
        this.statusObserver = obs;
    }

    public boolean isServerModeActive() {
        return IPDialFeatureStore.isServerModeEnabled(context)
                && IPDialFeatureStore.isPanelEnabled(context)
                && !IPDialFeatureStore.isServerBlockedByPanel(context);
    }

    public SessionState getState() {
        return state;
    }

    public String getStatusSummary() {
        if (!IPDialFeatureStore.isServerModeEnabled(context)) return "Server Mode Off";
        if (IPDialFeatureStore.isServerBlockedByPanel(context)) return "Blocked / Pending on Panel";
        if (!IPDialFeatureStore.isPanelEnabled(context)) return "Paused on Panel";
        if (!sip.isRegistered()) {
            return lastError.isEmpty() ? "SIP Offline • Reconnecting" : ("Offline: " + lastError);
        }
        if (state == SessionState.IDLE) return "Registered • Idle";
        if (state == SessionState.BRIDGED) return "In Session: " + activeCaller + " -> " + activeDestination;
        return "Callback Active (" + state.name() + "): " + activeCaller;
    }

    private void notifyObserver() {
        StatusObserver obs = statusObserver;
        if (obs != null) {
            try { obs.onServerStatusChanged(getStatusSummary()); } catch (Exception ignored) {}
        }
    }

    // Normalizes BD numbers: strips non-digits, +8801X / 8801X -> 01X, accepts 01[3-9]XXXXXXXX and 09XXXXXXXXXX
    public static String normalizeBdNumber(String raw) {
        if (raw == null) return null;
        String digits = raw.replaceAll("[^0-9]", "");
        if (digits.startsWith("880") && digits.length() >= 13) {
            digits = digits.substring(2);
        } else if (digits.startsWith("00880") && digits.length() >= 15) {
            digits = digits.substring(4);
        }
        if (digits.matches("^01[3-9]\\d{8}$")) return digits;
        if (digits.matches("^09\\d{8,10}$")) return digits;
        return null;
    }

    private boolean isFamilyMember(String normalizedCaller) {
        if (normalizedCaller == null) return false;
        List<String> fam = IPDialFeatureStore.getFamilyNumbers(context);
        for (String f : fam) {
            String nf = normalizeBdNumber(f);
            if (normalizedCaller.equals(nf)) return true;
        }
        return false;
    }

    @Override
    public void onRegistrationChanged(boolean registered, int code, String message) {
        lastError = registered ? "" : (message == null ? "Registration error" : message);
        if (IPDialFeatureStore.isServerModeEnabled(context)) {
            IPDialServerSync.postStatus(context, registered, lastError);
        }
        notifyObserver();
    }

    @Override
    public synchronized void onIncomingCall(CallLeg leg, String callerNumber) {
        if (!isServerModeActive()) {
            sip.passIncomingToNormalUi(leg);
            return;
        }

        String normCaller = normalizeBdNumber(callerNumber);
        Log.d(TAG, "Incoming INVITE from raw='" + callerNumber + "' normalized='" + normCaller + "' state=" + state);

        // Rule 8: Only one session at a time
        if (state != SessionState.IDLE) {
            Log.d(TAG, "Rejecting busy second call from " + callerNumber);
            sip.rejectIncoming(leg, 486, "Busy Here");
            logSession(normCaller != null ? normCaller : callerNumber, "", 0, "busy");
            return;
        }

        boolean family = isFamilyMember(normCaller);
        if (!family) {
            // Remember unknown caller as potential 001# callback target if needed
            String behavior = IPDialFeatureStore.getUnknownCallerBehavior(context);
            if ("reject".equalsIgnoreCase(behavior)) {
                Log.d(TAG, "Rejecting unknown caller: " + callerNumber);
                sip.rejectIncoming(leg, 486, "Busy Here");
                logSession(callerNumber, "", 0, "rejected_unknown");
            } else {
                Log.d(TAG, "Passing unknown caller to normal UI ring: " + callerNumber);
                sip.passIncomingToNormalUi(leg);
            }
            return;
        }

        // Check daily limit
        int maxDay = IPDialFeatureStore.getMaxSessionsPerDay(context);
        if (maxDay > 0 && IPDialFeatureStore.getTodaySessionsCount(context) >= maxDay) {
            Log.w(TAG, "Daily session limit reached (" + maxDay + "); rejecting " + normCaller);
            sip.rejectIncoming(leg, 486, "Busy Here");
            logSession(normCaller, "", 0, "daily_limit");
            return;
        }

        // Step 2: Reject without answering (SIP 486 Busy Here) so caller pays 0 balance
        sip.rejectIncoming(leg, 486, "Busy Here");
        Log.d(TAG, "Rejected family missed call 486 Busy Here: " + normCaller);

        // Step 3: Schedule callback after configurable delay (default 2s)
        activeCaller = normCaller;
        activeDestination = "";
        sessionStartMs = System.currentTimeMillis();
        bridgedStartMs = 0L;
        wrongPinAttempts = 0;
        dtmfBuffer.setLength(0);
        state = SessionState.WAITING_CALLBACK_DELAY;
        notifyObserver();

        int delayMs = IPDialFeatureStore.getCallbackDelaySec(context) * 1000;
        cancelTimers();
        callbackDelayRunnable = new Runnable() {
            @Override public void run() {
                startCallbackLegA();
            }
        };
        handler.postDelayed(callbackDelayRunnable, delayMs);
    }

    private synchronized void startCallbackLegA() {
        if (state != SessionState.WAITING_CALLBACK_DELAY || !isServerModeActive()) {
            resetSession();
            return;
        }
        try {
            state = SessionState.CALLING_LEG_A;
            notifyObserver();
            Log.d(TAG, "Dialing Leg A callback to " + activeCaller);
            legA = sip.startCall(activeCaller, true);
        } catch (Exception e) {
            Log.e(TAG, "Failed to start Leg A: " + e.getMessage());
            logSession(activeCaller, "", 0, "leg_a_failed");
            resetSession();
        }
    }

    @Override
    public synchronized void onCallStateChanged(CallLeg leg, CallLeg.State legState, String reason) {
        if (leg == null || !leg.isServerLeg) return;
        Log.d(TAG, "Server leg " + leg.legId + " -> " + legState + " (" + reason + ")");

        if (leg == legA) {
            if (legState == CallLeg.State.CONNECTED) {
                IPDialFeatureStore.incrementTodaySessionsCount(context);
                resetInputTimeout();
                String pin = IPDialFeatureStore.getServerPin(context);
                dtmfBuffer.setLength(0);

                if (pin != null && !pin.isEmpty()) {
                    state = SessionState.IVR_PIN;
                    notifyObserver();
                    sip.playPrompt(legA, "welcome", new Runnable() {
                        @Override public void run() {
                            if (state == SessionState.IVR_PIN && legA != null) {
                                sip.playPrompt(legA, "enter_pin", null);
                            }
                        }
                    });
                } else {
                    state = SessionState.IVR_DEST;
                    notifyObserver();
                    sip.playPrompt(legA, "welcome", new Runnable() {
                        @Override public void run() {
                            if (state == SessionState.IVR_DEST && legA != null) {
                                sip.playPrompt(legA, "enter_number", null);
                            }
                        }
                    });
                }
            } else if (legState == CallLeg.State.ENDED) {
                endSessionAndLog(determineLegEndResult(reason, true));
            }
        } else if (leg == legB) {
            if (legState == CallLeg.State.RINGING) {
                if (state == SessionState.CALLING_LEG_B && legA != null && legA.state == CallLeg.State.CONNECTED) {
                    sip.startRingback(legA);
                }
            } else if (legState == CallLeg.State.CONNECTED) {
                state = SessionState.BRIDGED;
                bridgedStartMs = System.currentTimeMillis();
                cancelInputTimeout();
                sip.stopPrompt(legA);
                sip.bridgeLegs(legA, legB);
                startMaxSessionTimer();
                notifyObserver();
            } else if (legState == CallLeg.State.ENDED) {
                sip.stopPrompt(legA);
                if (state == SessionState.CALLING_LEG_B && legA != null && legA.state == CallLeg.State.CONNECTED) {
                    // Leg B busy/failed before bridging -> log attempt and return to IVR_DEST redial loop
                    final String endReason = determineLegEndResult(reason, false);
                    logSession(activeCaller, activeDestination, 0, endReason);
                    legB = null;
                    activeDestination = "";
                    dtmfBuffer.setLength(0);
                    state = SessionState.IVR_DEST;
                    resetInputTimeout();
                    notifyObserver();
                    sip.playPrompt(legA, "busy", new Runnable() {
                        @Override public void run() {
                            if (state == SessionState.IVR_DEST && legA != null && legA.state == CallLeg.State.CONNECTED) {
                                sip.playPrompt(legA, "enter_number", null);
                            }
                        }
                    });
                } else {
                    endSessionAndLog("completed");
                }
            }
        }
    }

    @Override
    public synchronized void onDtmfReceived(CallLeg leg, char digit) {
        if (leg == null || leg != legA) return;
        if (state != SessionState.IVR_PIN && state != SessionState.IVR_DEST) return;

        Log.d(TAG, "IVR DTMF '" + digit + "' in state " + state + " buf='" + dtmfBuffer + "'");
        resetInputTimeout();

        if (digit == '*') {
            dtmfBuffer.setLength(0);
            return;
        }

        if (digit == '#') {
            String input = dtmfBuffer.toString();
            dtmfBuffer.setLength(0);
            if (state == SessionState.IVR_PIN) {
                handlePinSubmit(input);
            } else if (state == SessionState.IVR_DEST) {
                handleDestSubmit(input);
            }
            return;
        }

        if (dtmfBuffer.length() < 20) {
            dtmfBuffer.append(digit);
        }
    }

    private void handlePinSubmit(String enteredPin) {
        String expected = IPDialFeatureStore.getServerPin(context);
        if (expected.equals(enteredPin)) {
            Log.d(TAG, "PIN verified for " + activeCaller);
            wrongPinAttempts = 0;
            state = SessionState.IVR_DEST;
            notifyObserver();
            sip.playPrompt(legA, "enter_number", null);
        } else {
            wrongPinAttempts++;
            Log.w(TAG, "Wrong PIN attempt " + wrongPinAttempts + " for " + activeCaller);
            if (wrongPinAttempts >= 3) {
                sip.playPrompt(legA, "goodbye", new Runnable() {
                    @Override public void run() {
                        endSessionAndLog("wrong_pin");
                    }
                });
            } else {
                sip.playPrompt(legA, "wrong_pin", null);
            }
        }
    }

    private void handleDestSubmit(String input) {
        String resolved = resolveDestination(input);
        if (resolved == null) {
            Log.w(TAG, "Invalid destination input: '" + input + "'");
            sip.playPrompt(legA, "invalid_number", null);
            return;
        }

        activeDestination = resolved;
        IPDialFeatureStore.setLastDestination(context, resolved);
        IPDialFeatureStore.setLastIncomingForCaller(context, resolved, activeCaller);
        state = SessionState.CALLING_LEG_B;
        cancelInputTimeout();
        notifyObserver();

        Log.d(TAG, "Connecting Leg B to " + resolved);
        sip.playPrompt(legA, "connecting", new Runnable() {
            @Override public void run() {
                if (state == SessionState.CALLING_LEG_B && legA != null && legA.state == CallLeg.State.CONNECTED) {
                    try {
                        legB = sip.startCall(activeDestination, true);
                    } catch (Exception e) {
                        Log.e(TAG, "Failed to dial Leg B: " + e.getMessage());
                        endSessionAndLog("leg_b_failed");
                    }
                }
            }
        });
    }

    private String resolveDestination(String input) {
        if (input == null || input.isEmpty()) return null;

        // 000# = redial last destination
        if ("000".equals(input)) {
            String last = IPDialFeatureStore.getLastDestination(context);
            return normalizeBdNumber(last);
        }

        // 001# = call back last number that called this caller (if known)
        if ("001".equals(input)) {
            String lastCaller = IPDialFeatureStore.getLastIncomingForCaller(context, activeCaller);
            return normalizeBdNumber(lastCaller);
        }

        // Speed dial 1# to 50#
        if (input.length() <= 2) {
            try {
                int slot = Integer.parseInt(input);
                if (slot >= 1 && slot <= 50) {
                    Map<Integer, String> speed = IPDialFeatureStore.getSpeedDials(context);
                    return normalizeBdNumber(speed.get(slot));
                }
            } catch (NumberFormatException ignored) {}
        }

        // Full BD 01XXXXXXXXX or 09XXXXXXXXXX
        return normalizeBdNumber(input);
    }

    private void resetInputTimeout() {
        cancelInputTimeout();
        inputTimeoutRunnable = new Runnable() {
            @Override public void run() {
                if (state == SessionState.IVR_PIN || state == SessionState.IVR_DEST) {
                    Log.w(TAG, "45s IVR input timeout; hanging up Leg A");
                    if (legA != null && legA.state == CallLeg.State.CONNECTED) {
                        sip.playPrompt(legA, "goodbye", new Runnable() {
                            @Override public void run() {
                                endSessionAndLog("timeout");
                            }
                        });
                    } else {
                        endSessionAndLog("timeout");
                    }
                }
            }
        };
        handler.postDelayed(inputTimeoutRunnable, INPUT_TIMEOUT_MS);
    }

    private void cancelInputTimeout() {
        if (inputTimeoutRunnable != null) {
            handler.removeCallbacks(inputTimeoutRunnable);
            inputTimeoutRunnable = null;
        }
    }

    private void startMaxSessionTimer() {
        if (maxSessionRunnable != null) handler.removeCallbacks(maxSessionRunnable);
        long maxMs = IPDialFeatureStore.getMaxSessionMinutes(context) * 60_000L;
        maxSessionRunnable = new Runnable() {
            @Override public void run() {
                if (state == SessionState.BRIDGED) {
                    Log.w(TAG, "Max session duration reached; ending call");
                    endSessionAndLog("max_duration");
                }
            }
        };
        handler.postDelayed(maxSessionRunnable, maxMs);
    }

    private void cancelTimers() {
        if (callbackDelayRunnable != null) {
            handler.removeCallbacks(callbackDelayRunnable);
            callbackDelayRunnable = null;
        }
        cancelInputTimeout();
        if (maxSessionRunnable != null) {
            handler.removeCallbacks(maxSessionRunnable);
            maxSessionRunnable = null;
        }
    }

    private String determineLegEndResult(String reason, boolean isLegA) {
        if (reason != null && reason.contains("486")) return isLegA ? "caller_busy" : "dest_busy";
        if (bridgedStartMs > 0L) return "completed";
        return isLegA ? "caller_no_answer" : "dest_failed";
    }

    private synchronized void endSessionAndLog(String result) {
        if (state == SessionState.IDLE) return;

        cancelTimers();
        CallLeg a = legA;
        CallLeg b = legB;
        legA = null;
        legB = null;

        sip.unbridgeLegs(a, b);
        if (a != null && a.state != CallLeg.State.ENDED) sip.hangup(a);
        if (b != null && b.state != CallLeg.State.ENDED) sip.hangup(b);

        int durSec = 0;
        if (bridgedStartMs > 0L) {
            durSec = (int) ((System.currentTimeMillis() - bridgedStartMs) / 1000L);
        }

        logSession(activeCaller, activeDestination, durSec, result);
        resetSession();
    }

    private void logSession(String caller, String dest, int durationS, String result) {
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        String startedAt = iso.format(new Date(sessionStartMs > 0 ? sessionStartMs : System.currentTimeMillis()));
        IPDialServerSync.enqueueLog(context, caller, dest, startedAt, durationS, result);
    }

    private void resetSession() {
        state = SessionState.IDLE;
        activeCaller = "";
        activeDestination = "";
        sessionStartMs = 0L;
        bridgedStartMs = 0L;
        dtmfBuffer.setLength(0);
        wrongPinAttempts = 0;
        notifyObserver();
    }

    public synchronized void stopAll() {
        endSessionAndLog("stopped");
    }
}
