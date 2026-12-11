package com.example;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SipEngine {

    public interface SipListener {
        void onState(String value);
        void onRegistration(int code, String message);
        void onCallState(String state);
        void onIncomingCall(String number);
        void onBalance(String value);
    }

    public interface Listener {
        void onStatus(String status);
    }

    // [ServerMode] Leg-aware listener for Server Mode (incoming calls, DTMF, multi-leg states)
    public interface ServerSipListener {
        void onRegistrationChanged(boolean registered, int code, String message);
        void onIncomingCall(CallLeg leg, String callerNumber);
        void onCallStateChanged(CallLeg leg, CallLeg.State state, String reason);
        void onDtmfReceived(CallLeg leg, char digit);
    }

    private static final String TAG = "SALAM_SIP";
    private static SipEngine instance;

    private final Context context;
    private final Random random = new Random();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private DatagramSocket sipSocket;
    private Thread sipThread;
    private volatile boolean running;

    private String username;
    private String password;
    private String server;
    private int serverPort = 5060;
    private String localIp = "0.0.0.0";
    private int localSipPort;

    private String realm;
    private String nonce;
    private String opaque;
    private String qop;
    private String cnonce;
    private int nonceCount = 0;

    // Registration dialog state
    private String regFromTag;
    private String regCallId;
    private int regCseq = 1;

    private volatile boolean registered;

    // [ServerMode] Multi-leg registry & primary UI leg compatibility
    private final ConcurrentHashMap<String, CallLeg> activeLegs = new ConcurrentHashMap<String, CallLeg>();
    private volatile CallLeg primaryLeg;

    private Thread keepAliveThread;

    private Listener listener;
    private SipListener sipListener;
    // [ServerMode]
    private volatile ServerSipListener serverListener;

    private SipEngine(Context c) {
        context = c.getApplicationContext();
    }

    public static synchronized SipEngine get(Context c) {
        if (instance == null) instance = new SipEngine(c);
        return instance;
    }

    public synchronized void setListener(Listener l) {
        listener = l;
    }

    public synchronized void setListener(SipListener l) {
        sipListener = l;
    }

    // [ServerMode]
    public synchronized void setServerListener(ServerSipListener l) {
        serverListener = l;
    }

    // [ServerMode]
    public Context getContext() {
        return context;
    }

    private void status(final String s) {
        Log.d(TAG, s);
        final Listener l = listener;
        final SipListener sl = sipListener;

        try {
            mainHandler.post(new Runnable() {
                @Override public void run() {
                    if (l != null) {
                        try { l.onStatus(s); } catch (Exception ignored) {}
                    }
                    if (sl != null) {
                        try { sl.onState(s); } catch (Exception ignored) {}

                        String v = s == null ? "" : s.toLowerCase(Locale.US);
                        try {
                            if (v.contains("registered") && !v.contains("unregistered")) {
                                sl.onRegistration(200, "Registered");
                            } else if (v.contains("registration failed")) {
                                sl.onRegistration(-1, s);
                            } else if (v.startsWith("calling")) {
                                sl.onCallState("Calling");
                            } else if (v.contains("ringing")) {
                                sl.onCallState("Ringing");
                            } else if (v.contains("call connected")) {
                                sl.onCallState("Connected");
                            } else if (v.contains("call failed")) {
                                sl.onCallState("Error");
                            } else if (v.contains("call ended")) {
                                sl.onCallState("Call ended");
                            }
                        } catch (Exception ignored) {}
                    }
                }
            });
        } catch (Exception ignored) {}
    }

    public synchronized void start() throws Exception {
        if (running && sipSocket != null && !sipSocket.isClosed()) return;

        try {
            if (sipSocket != null) {
                try { sipSocket.close(); } catch (Exception ignored) {}
            }

            sipSocket = new DatagramSocket(0);
            localSipPort = sipSocket.getLocalPort();
            localIp = discoverLocalIp();

            running = true;
            sipThread = new Thread(new Runnable() {
                @Override public void run() { sipLoop(); }
            }, "SIP-UDP");
            sipThread.start();

            startKeepAliveTimer();
            status("SIP engine started: " + localIp + ":" + localSipPort);
        } catch (Exception e) {
            running = false;
            if (sipSocket != null) {
                try { sipSocket.close(); } catch (Exception ignored) {}
            }
            sipSocket = null;
            throw new Exception("UDP start failed: " + safeMessage(e), e);
        }
    }

    private void startKeepAliveTimer() {
        if (keepAliveThread != null && keepAliveThread.isAlive()) return;
        keepAliveThread = new Thread(new Runnable() {
            @Override public void run() {
                while (running) {
                    try {
                        Thread.sleep(30000);
                        if (registered && username != null && server != null) {
                            sendRegister(null, null, 180);
                        }
                    } catch (Exception ignored) {}
                }
            }
        }, "SIP-KEEPALIVE");
        keepAliveThread.start();
    }

    public boolean isRegistered() {
        return registered;
    }

    // [ServerMode] Re-register immediately after network / Wi-Fi change
    public void triggerReRegister() {
        if (username == null || password == null || server == null) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    localIp = discoverLocalIp();
                    if (sipSocket == null || sipSocket.isClosed()) {
                        running = false;
                        start();
                    }
                    sendRegister(null, null, 180);
                    Log.d(TAG, "[ServerMode] Triggered SIP re-register on " + localIp);
                } catch (Exception e) {
                    registered = false;
                    notifyServerRegistration(false, -1, safeMessage(e));
                    status("Registration failed: " + safeMessage(e));
                }
            }
        }, "SIP-REREG").start();
    }

    public void login(String user, String pass, String host, int port) throws Exception {
        if (user == null || user.trim().length() == 0)
            throw new Exception("Username is empty");
        if (pass == null || pass.length() == 0)
            throw new Exception("Password is empty");
        if (host == null || host.trim().length() == 0)
            throw new Exception("SIP server is empty");

        username = user.trim();
        password = pass;
        server = host.trim();

        if (server.toLowerCase(Locale.US).startsWith("sip:"))
            server = server.substring(4);
        if (server.toLowerCase(Locale.US).startsWith("sips:"))
            server = server.substring(5);

        int colon = server.lastIndexOf(':');
        if (colon > 0 && server.indexOf(']') < colon) {
            if (port <= 0) {
                try { port = Integer.parseInt(server.substring(colon + 1)); }
                catch (Exception ignored) {}
            }
            server = server.substring(0, colon);
        }

        serverPort = port > 0 ? port : 5060;
        registered = false;
        realm = null;
        nonce = null;
        opaque = null;
        qop = null;
        cnonce = null;
        nonceCount = 0;

        start();

        regFromTag = token(12);
        regCallId = token(20) + "@" + localIp;
        regCseq = 1;

        status("Registering " + username + "@" + server + ":" + serverPort);

        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    sendRegister(null, null, 180);
                } catch (Exception e) {
                    status("Registration failed: " + safeMessage(e));
                    notifyServerRegistration(false, -1, safeMessage(e));
                    Log.e(TAG, "REGISTER send failed", e);
                }
            }
        }, "SIP-REGISTER").start();
    }

    private void sendRegister(String authHeaderName, String authValue, int expires) throws Exception {
        String uri = "sip:" + server;
        String branch = "z9hG4bK" + token(12);

        StringBuilder b = new StringBuilder();
        b.append("REGISTER ").append(uri).append(" SIP/2.0\r\n");
        b.append("Via: SIP/2.0/UDP ").append(localIp).append(":")
                .append(localSipPort).append(";branch=").append(branch).append(";rport\r\n");
        b.append("Max-Forwards: 70\r\n");
        b.append("From: <sip:").append(username).append("@").append(server)
                .append(">;tag=").append(regFromTag).append("\r\n");
        b.append("To: <sip:").append(username).append("@").append(server).append(">\r\n");
        b.append("Call-ID: ").append(regCallId).append("\r\n");
        b.append("CSeq: ").append(regCseq++).append(" REGISTER\r\n");
        b.append("Contact: <sip:").append(username).append("@").append(localIp)
                .append(":").append(localSipPort).append(";transport=udp>\r\n");
        b.append("User-Agent: Salam-SIP/Pro\r\n");
        b.append("Expires: ").append(expires).append("\r\n");

        if (authHeaderName != null && authValue != null) {
            b.append(authHeaderName).append(": ").append(authValue).append("\r\n");
        }

        b.append("Content-Length: 0\r\n\r\n");
        sendSip(b.toString());
    }

    // ==================== LEG-AWARE API [ServerMode] ====================

    public CallLeg startCall(String peer, boolean isServerLeg) throws Exception {
        if (!registered) throw new Exception("Account is not registered");
        if (peer == null || peer.trim().length() == 0)
            throw new Exception("Enter destination number");

        localIp = discoverLocalIp();
        String targetUri = normalizeUri(peer);
        String cid = token(20) + "@" + localIp;
        String ltag = token(12);
        final CallLeg leg = new CallLeg("LEG-" + token(6), cid, ltag, true, isServerLeg);
        leg.remoteNumber = peer.trim();
        leg.remoteTargetUri = targetUri;
        leg.dialogFrom = "<sip:" + username + "@" + server + ">;tag=" + ltag;
        leg.dialogTo = "<" + targetUri + ">";
        leg.cseq = 1;
        leg.state = CallLeg.State.CALLING;

        activeLegs.put(cid, leg);
        if (!isServerLeg) {
            primaryLeg = leg;
            status("Calling " + targetUri);
        } else {
            Log.d(TAG, "[ServerMode] Outgoing leg " + leg.legId + " calling " + targetUri);
        }
        notifyLegState(leg, CallLeg.State.CALLING, "Calling");

        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    sendInvite(leg, null, null);
                } catch (Exception e) {
                    leg.state = CallLeg.State.ENDED;
                    activeLegs.remove(leg.callId);
                    if (leg == primaryLeg) {
                        status("Call failed: " + safeMessage(e));
                    }
                    notifyLegState(leg, CallLeg.State.ENDED, "INVITE failed: " + safeMessage(e));
                    Log.e(TAG, "INVITE send failed", e);
                }
            }
        }, "SIP-INVITE-" + leg.legId).start();

        return leg;
    }

    public void answer(final CallLeg leg, final boolean isServerLeg) {
        if (leg == null || leg.incomingInviteMsg == null || leg.state != CallLeg.State.RINGING) {
            if (!isServerLeg) status("No incoming call to answer");
            return;
        }
        leg.isServerLeg = isServerLeg;
        if (!isServerLeg) primaryLeg = leg;

        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    leg.localRtpPort = chooseRtpPort();
                    parseRemoteSdp(leg, leg.incomingInviteMsg);

                    String sdp = buildSdp(leg.localRtpPort);
                    String toHeader = leg.incomingTo.contains("tag=")
                            ? leg.incomingTo
                            : (leg.incomingTo + ";tag=" + leg.localTag);

                    StringBuilder b = new StringBuilder();
                    b.append("SIP/2.0 200 OK\r\n");
                    b.append("Via: ").append(leg.incomingVia).append("\r\n");
                    b.append("From: ").append(leg.incomingFrom).append("\r\n");
                    b.append("To: ").append(toHeader).append("\r\n");
                    b.append("Call-ID: ").append(leg.callId).append("\r\n");
                    b.append("CSeq: ").append(leg.incomingCSeq).append("\r\n");
                    b.append("Contact: <sip:").append(username).append("@").append(localIp)
                            .append(":").append(localSipPort).append(";transport=udp>\r\n");
                    b.append("Content-Type: application/sdp\r\n");
                    b.append("User-Agent: Salam-SIP/Pro\r\n");
                    b.append("Content-Length: ").append(sdp.getBytes("UTF-8").length).append("\r\n\r\n");
                    b.append(sdp);

                    sendSip(b.toString());

                    leg.dialogTo = leg.incomingFrom;
                    leg.dialogFrom = toHeader;
                    leg.state = CallLeg.State.CONNECTED;
                    if (!leg.isServerLeg) status("CALL CONNECTED");
                    notifyLegState(leg, CallLeg.State.CONNECTED, "Connected");
                    startLegMedia(leg);
                } catch (Exception e) {
                    leg.state = CallLeg.State.ENDED;
                    activeLegs.remove(leg.callId);
                    if (!leg.isServerLeg) status("Answer failed: " + safeMessage(e));
                    notifyLegState(leg, CallLeg.State.ENDED, "Answer failed: " + safeMessage(e));
                }
            }
        }, "SIP-ANSWER-" + leg.legId).start();
    }

    public void reject(CallLeg leg) {
        rejectIncoming(leg, 486, "Busy Here");
    }

    public void rejectIncoming(final CallLeg leg, final int code, final String reason) {
        if (leg == null) return;
        if (leg.state == CallLeg.State.RINGING && leg.incomingInviteMsg != null) {
            leg.state = CallLeg.State.ENDING;
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        String toHeader = leg.incomingTo.contains("tag=")
                                ? leg.incomingTo
                                : (leg.incomingTo + ";tag=" + leg.localTag);
                        StringBuilder b = new StringBuilder();
                        b.append("SIP/2.0 ").append(code).append(" ").append(reason).append("\r\n");
                        b.append("Via: ").append(leg.incomingVia).append("\r\n");
                        b.append("From: ").append(leg.incomingFrom).append("\r\n");
                        b.append("To: ").append(toHeader).append("\r\n");
                        b.append("Call-ID: ").append(leg.callId).append("\r\n");
                        b.append("CSeq: ").append(leg.incomingCSeq).append("\r\n");
                        b.append("User-Agent: Salam-SIP/Pro\r\n");
                        b.append("Content-Length: 0\r\n\r\n");
                        sendSip(b.toString());
                    } catch (Exception ignored) {}
                }
            }, "SIP-REJECT-" + leg.legId).start();
        }
        cleanupLeg(leg, "Rejected " + code);
    }

    public void hangup(final CallLeg leg) {
        if (leg == null || leg.state == CallLeg.State.ENDED || leg.state == CallLeg.State.IDLE) return;

        if (!leg.isOutgoing && leg.state == CallLeg.State.RINGING) {
            reject(leg);
            return;
        }

        final CallLeg.State prevState = leg.state;
        leg.state = CallLeg.State.ENDING;

        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    if (leg.isOutgoing && (prevState == CallLeg.State.CALLING || prevState == CallLeg.State.RINGING)) {
                        String uri = leg.remoteTargetUri.length() > 0 ? leg.remoteTargetUri : ("sip:" + server);
                        String cancelMsg =
                            "CANCEL " + uri + " SIP/2.0\r\n" +
                            "Via: SIP/2.0/UDP " + localIp + ":" + localSipPort +
                            ";branch=z9hG4bK" + token(10) + ";rport\r\n" +
                            "Max-Forwards: 70\r\n" +
                            "From: " + leg.dialogFrom + "\r\n" +
                            "To: " + leg.dialogTo + "\r\n" +
                            "Call-ID: " + leg.callId + "\r\n" +
                            "CSeq: " + leg.cseq + " CANCEL\r\n" +
                            "Content-Length: 0\r\n\r\n";
                        sendSip(cancelMsg);
                    } else {
                        String uri = (leg.remoteContact != null && leg.remoteContact.length() > 0)
                                ? leg.remoteContact
                                : (leg.remoteTargetUri.length() > 0 ? leg.remoteTargetUri : ("sip:" + server));
                        String byeMsg =
                            "BYE " + uri + " SIP/2.0\r\n" +
                            "Via: SIP/2.0/UDP " + localIp + ":" + localSipPort +
                            ";branch=z9hG4bK" + token(10) + ";rport\r\n" +
                            "Max-Forwards: 70\r\n" +
                            "From: " + leg.dialogFrom + "\r\n" +
                            "To: " + leg.dialogTo + "\r\n" +
                            "Call-ID: " + leg.callId + "\r\n" +
                            "CSeq: " + (++leg.cseq) + " BYE\r\n" +
                            "Content-Length: 0\r\n\r\n";
                        sendSip(byeMsg);
                    }
                } catch (Exception e) {
                    Log.e(TAG, "hangup/BYE error", e);
                }
            }
        }, "SIP-BYE-" + leg.legId).start();

        cleanupLeg(leg, "Call ended");
    }

    // [ServerMode] Bridge two server legs via RTP relay (with PCMU/PCMA transcoding if codecs differ)
    public void bridgeLegs(CallLeg legA, CallLeg legB) {
        if (legA == null || legB == null) return;
        legA.passThroughDtmf = true;
        legB.passThroughDtmf = true;
        legA.bridgePeer = legB;
        legB.bridgePeer = legA;
        Log.d(TAG, "[ServerMode] Bridged " + legA.legId + " (PT=" + legA.negotiatedPayloadType +
                ") <-> " + legB.legId + " (PT=" + legB.negotiatedPayloadType + ")");
    }

    public void unbridgeLegs(CallLeg legA, CallLeg legB) {
        if (legA != null) legA.bridgePeer = null;
        if (legB != null) legB.bridgePeer = null;
    }

    public void playPrompt(CallLeg leg, String promptName, Runnable onComplete) {
        WavPromptPlayer.playAsync(context, leg, promptName, onComplete);
    }

    public void stopPrompt(CallLeg leg) {
        WavPromptPlayer.stop(leg);
    }

    // [ServerMode]
    public void startRingback(CallLeg leg) {
        WavPromptPlayer.playRingbackLoop(leg);
    }

    private void cleanupLeg(CallLeg leg, String reason) {
        if (leg == null) return;
        CallLeg peer = leg.bridgePeer;
        if (peer != null) {
            peer.bridgePeer = null;
        }
        leg.stopMedia();
        leg.state = CallLeg.State.ENDED;
        activeLegs.remove(leg.callId);

        if (leg == primaryLeg) {
            primaryLeg = null;
            status("Call ended");
            if (sipListener != null) {
                try { sipListener.onCallState("Call ended"); } catch (Exception ignored) {}
            }
        }
        notifyLegState(leg, CallLeg.State.ENDED, reason);
    }

    // ==================== EXISTING SINGLE-CALL PUBLIC API ====================

    public void call(String peer) throws Exception {
        primaryLeg = startCall(peer, false);
    }

    public void answer() {
        CallLeg leg = primaryLeg;
        if (leg == null) leg = findRingingLeg();
        answer(leg, false);
    }

    public void reject() {
        CallLeg leg = primaryLeg;
        if (leg == null) leg = findRingingLeg();
        if (leg != null) reject(leg);
    }

    public void hangup() {
        CallLeg leg = primaryLeg;
        if (leg != null) {
            hangup(leg);
        }
    }

    public void sendDtmf(char digit) {
        sendDtmf(primaryLeg, digit);
    }

    // [ServerMode] Send RFC 2833 + SIP INFO DTMF on a leg
    public void sendDtmf(final CallLeg leg, final char digit) {
        if (leg == null || leg.state != CallLeg.State.CONNECTED) return;
        final int ev;
        if (digit >= '0' && digit <= '9') ev = digit - '0';
        else if (digit == '*') ev = 10;
        else if (digit == '#') ev = 11;
        else return;

        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    byte[] pkt = new byte[16];
                    long ts;
                    synchronized (leg.txLock) {
                        ts = leg.outTimestamp;
                        leg.outTimestamp += 160;
                    }
                    for (int i = 0; i < 4; i++) {
                        boolean end = (i == 3);
                        int seq;
                        synchronized (leg.txLock) {
                            seq = leg.outSeq;
                            leg.outSeq = (leg.outSeq + 1) & 0xffff;
                        }
                        leg.writeRtpHeader(pkt, leg.telephoneEventPt, seq, ts, leg.outSsrc, i == 0);
                        pkt[12] = (byte) ev;
                        pkt[13] = (byte) (end ? 0x8A : 0x0A);
                        int dur = (i + 1) * 160;
                        pkt[14] = (byte) ((dur >> 8) & 0xff);
                        pkt[15] = (byte) (dur & 0xff);
                        leg.sendRtpPacket(pkt, 16);
                        Thread.sleep(20);
                    }
                } catch (Exception ignored) {}
            }
        }, "SIP-DTMF-TX").start();
    }

    private CallLeg findRingingLeg() {
        for (CallLeg l : activeLegs.values()) {
            if (l.state == CallLeg.State.RINGING) return l;
        }
        return null;
    }

    public void notifyBalance(String value) {
        final SipListener sl = sipListener;
        if (sl != null) {
            try { sl.onBalance(value == null ? "" : value); } catch (Exception ignored) {}
        }
    }

    public void setMute(boolean value) {
        if (primaryLeg != null) primaryLeg.muted = value;
        status(value ? "Mute ON" : "Mute OFF");
    }

    public void setSpeaker(boolean value) {
        if (primaryLeg != null) primaryLeg.speaker = value;
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.setMode(AudioManager.MODE_IN_COMMUNICATION);
                am.setSpeakerphoneOn(value);
            }
        } catch (Exception ignored) {}
        status(value ? "Speaker ON" : "Speaker OFF");
    }

    public void logout() {
        try {
            if (registered) {
                sendRegister(null, null, 0);
            }
        } catch (Exception ignored) {}

        registered = false;
        for (CallLeg leg : activeLegs.values()) {
            hangup(leg);
        }
        activeLegs.clear();
        primaryLeg = null;
        running = false;
        if (sipSocket != null) {
            try { sipSocket.close(); } catch (Exception ignored) {}
        }
        sipSocket = null;
        notifyServerRegistration(false, 0, "Logged out");
        status("Logged out");
    }

    public void handleIncoming(android.content.Intent intent) {
        // Compatibility handler
    }

    // ==================== SIP TRANSPORT & DISPATCH ====================

    private void sendInvite(CallLeg leg, String authHeaderName, String authValue) throws Exception {
        if (leg.localRtpPort <= 0) {
            leg.localRtpPort = chooseRtpPort();
        }
        String branch = "z9hG4bK" + token(12);
        String sdp = buildSdp(leg.localRtpPort);

        StringBuilder b = new StringBuilder();
        b.append("INVITE ").append(leg.remoteTargetUri).append(" SIP/2.0\r\n");
        b.append("Via: SIP/2.0/UDP ").append(localIp).append(":")
                .append(localSipPort).append(";branch=").append(branch).append(";rport\r\n");
        b.append("Max-Forwards: 70\r\n");
        b.append("From: ").append(leg.dialogFrom).append("\r\n");
        b.append("To: ").append(leg.dialogTo).append("\r\n");
        b.append("Call-ID: ").append(leg.callId).append("\r\n");
        b.append("CSeq: ").append(leg.cseq).append(" INVITE\r\n");
        b.append("Contact: <sip:").append(username).append("@").append(localIp)
                .append(":").append(localSipPort).append(";transport=udp>\r\n");
        b.append("Content-Type: application/sdp\r\n");
        b.append("User-Agent: Salam-SIP/Pro\r\n");

        if (authHeaderName != null && authValue != null) {
            b.append(authHeaderName).append(": ").append(authValue).append("\r\n");
        }

        b.append("Content-Length: ").append(sdp.getBytes("UTF-8").length).append("\r\n\r\n");
        b.append(sdp);

        sendSip(b.toString());
    }

    private String buildSdp(int rtpPort) {
        return "v=0\r\n" +
            "o=SalamSIP 0 0 IN IP4 " + localIp + "\r\n" +
            "s=Salam SIP Call\r\n" +
            "c=IN IP4 " + localIp + "\r\n" +
            "t=0 0\r\n" +
            "m=audio " + rtpPort + " RTP/AVP 0 8 101\r\n" +
            "a=rtpmap:0 PCMU/8000\r\n" +
            "a=rtpmap:8 PCMA/8000\r\n" +
            "a=rtpmap:101 telephone-event/8000\r\n" +
            "a=fmtp:101 0-16\r\n" +
            "a=sendrecv\r\n";
    }

    private void sipLoop() {
        byte[] buf = new byte[16384];

        while (running) {
            try {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                sipSocket.receive(p);
                String msg = new String(p.getData(), p.getOffset(), p.getLength(), "UTF-8");
                handleSip(msg);
            } catch (SocketException e) {
                if (running) Log.e(TAG, "SIP socket", e);
            } catch (Exception e) {
                if (running) Log.e(TAG, "SIP receive", e);
            }
        }
    }

    private void handleSip(String msg) {
        Log.d(TAG, "SIP RX:\n" + msg);

        if (msg.startsWith("INVITE ") || msg.startsWith("OPTIONS ") ||
            msg.startsWith("CANCEL ") || msg.startsWith("BYE ") ||
            msg.startsWith("ACK ") || msg.startsWith("INFO ")) {
            handleIncomingRequest(msg);
            return;
        }

        int code = responseCode(msg);
        String cseqHeader = header(msg, "CSeq");
        String method = cseqHeader == null ? "" : cseqHeader.toUpperCase(Locale.US);
        String msgCallId = header(msg, "Call-ID");
        CallLeg leg = msgCallId != null ? activeLegs.get(msgCallId) : null;

        if (code == 401 || code == 407) {
            String challenge = header(msg, code == 407 ? "Proxy-Authenticate" : "WWW-Authenticate");
            if (challenge == null) {
                status("SIP " + code + ": authentication challenge missing");
                return;
            }

            parseChallenge(challenge);

            try {
                boolean isReg = method.contains("REGISTER");
                String targetUri = isReg ? ("sip:" + server) : (leg != null ? leg.remoteTargetUri : ("sip:" + server));
                String auth = buildDigest(isReg ? "REGISTER" : "INVITE", targetUri);

                if (isReg) {
                    status("SIP " + code + ": sending authenticated REGISTER");
                    sendRegister(code == 407 ? "Proxy-Authorization" : "Authorization", auth, 180);
                } else if (method.contains("INVITE") && leg != null) {
                    leg.cseq++;
                    if (leg == primaryLeg) status("SIP " + code + ": sending authenticated INVITE");
                    sendInvite(leg, code == 407 ? "Proxy-Authorization" : "Authorization", auth);
                }
            } catch (Exception e) {
                status("Authentication error: " + safeMessage(e));
            }
            return;
        }

        if (code == 100 || code == 180 || code == 183) {
            if (method.contains("REGISTER")) {
                status("Registration in progress (" + code + ")");
            } else if ((code == 180 || code == 183) && leg != null) {
                if (leg.state == CallLeg.State.CALLING) leg.state = CallLeg.State.RINGING;
                if (leg == primaryLeg) status("Ringing...");
                notifyLegState(leg, CallLeg.State.RINGING, "Ringing");
                // Early media SDP if 183
                if (code == 183 && msg.contains("\r\n\r\n")) {
                    parseRemoteSdp(leg, msg);
                }
            }
            return;
        }

        if (code >= 300 && method.contains("REGISTER")) {
            registered = false;
            String regMsg = "Registration failed: SIP " + code + " " + reasonPhrase(code);
            status(regMsg);
            notifyServerRegistration(false, code, reasonPhrase(code));
            final SipListener sl = sipListener;
            if (sl != null) {
                try { sl.onRegistration(code, reasonPhrase(code)); } catch (Exception ignored) {}
            }
            return;
        }

        if (code >= 300 && method.contains("INVITE")) {
            if (leg != null) {
                if (leg == primaryLeg) status("Call failed: SIP " + code + " " + reasonPhrase(code));
                sendAck(leg, msg);
                cleanupLeg(leg, "SIP " + code + " " + reasonPhrase(code));
            }
            return;
        }

        if (code >= 200 && code < 300 && method.contains("REGISTER")) {
            registered = true;
            status("REGISTERED");
            notifyServerRegistration(true, code, "Registered");
            final SipListener sl = sipListener;
            if (sl != null) {
                try { sl.onRegistration(code, "Registered"); } catch (Exception ignored) {}
            }
            return;
        }

        if (code >= 200 && code < 300 && method.contains("INVITE") && leg != null) {
            String responseTo = header(msg, "To");
            if (responseTo != null && responseTo.length() > 0) {
                leg.dialogTo = responseTo;
            }
            String contact = header(msg, "Contact");
            if (contact != null) {
                Matcher cm = Pattern.compile("<([^>]+)>").matcher(contact);
                leg.remoteContact = cm.find() ? cm.group(1) : contact.trim();
            }
            parseRemoteSdp(leg, msg);
            sendAck(leg, msg);
            leg.state = CallLeg.State.CONNECTED;
            if (leg == primaryLeg) {
                status("CALL CONNECTED");
                if (sipListener != null) {
                    try { sipListener.onCallState("Connected"); } catch (Exception ignored) {}
                }
            }
            notifyLegState(leg, CallLeg.State.CONNECTED, "Connected");
            startLegMedia(leg);
        }
    }

    private void handleIncomingRequest(String msg) {
        try {
            if (msg.startsWith("OPTIONS ")) {
                String via = header(msg, "Via");
                String from = header(msg, "From");
                String to = header(msg, "To");
                String callIdHeader = header(msg, "Call-ID");
                String cseqHeader = header(msg, "CSeq");

                StringBuilder b = new StringBuilder();
                b.append("SIP/2.0 200 OK\r\n");
                b.append("Via: ").append(via).append("\r\n");
                b.append("From: ").append(from).append("\r\n");
                b.append("To: ").append(to).append(to != null && to.contains("tag=") ? "" : ";tag=" + token(10)).append("\r\n");
                b.append("Call-ID: ").append(callIdHeader).append("\r\n");
                b.append("CSeq: ").append(cseqHeader).append("\r\n");
                b.append("User-Agent: Salam-SIP/Pro\r\n");
                b.append("Content-Length: 0\r\n\r\n");
                sendSip(b.toString());
                return;
            }

            // [ServerMode] Handle incoming SIP INFO (DTMF relay or plain dtmf)
            if (msg.startsWith("INFO ")) {
                String via = header(msg, "Via");
                String from = header(msg, "From");
                String to = header(msg, "To");
                String callIdHeader = header(msg, "Call-ID");
                String cseqHeader = header(msg, "CSeq");

                StringBuilder b = new StringBuilder();
                b.append("SIP/2.0 200 OK\r\n");
                b.append("Via: ").append(via).append("\r\n");
                b.append("From: ").append(from).append("\r\n");
                b.append("To: ").append(to).append("\r\n");
                b.append("Call-ID: ").append(callIdHeader).append("\r\n");
                b.append("CSeq: ").append(cseqHeader).append("\r\n");
                b.append("Content-Length: 0\r\n\r\n");
                sendSip(b.toString());

                CallLeg leg = callIdHeader != null ? activeLegs.get(callIdHeader) : null;
                if (leg != null) {
                    char digit = parseSipInfoDtmf(msg);
                    if (digit != 0) {
                        Log.d(TAG, "[ServerMode] SIP INFO DTMF '" + digit + "' on " + leg.legId);
                        dispatchDtmf(leg, digit);
                    }
                }
                return;
            }

            if (msg.startsWith("INVITE ")) {
                String callIdHeader = header(msg, "Call-ID");
                if (callIdHeader == null) return;

                // Re-INVITE on existing connected leg (e.g. session refresh or media update)
                CallLeg existing = activeLegs.get(callIdHeader);
                if (existing != null) {
                    parseRemoteSdp(existing, msg);
                    String sdp = buildSdp(existing.localRtpPort > 0 ? existing.localRtpPort : chooseRtpPort());
                    StringBuilder b = new StringBuilder();
                    b.append("SIP/2.0 200 OK\r\n");
                    b.append("Via: ").append(header(msg, "Via")).append("\r\n");
                    b.append("From: ").append(header(msg, "From")).append("\r\n");
                    b.append("To: ").append(header(msg, "To")).append("\r\n");
                    b.append("Call-ID: ").append(callIdHeader).append("\r\n");
                    b.append("CSeq: ").append(header(msg, "CSeq")).append("\r\n");
                    b.append("Contact: <sip:").append(username).append("@").append(localIp)
                            .append(":").append(localSipPort).append(";transport=udp>\r\n");
                    b.append("Content-Type: application/sdp\r\n");
                    b.append("Content-Length: ").append(sdp.getBytes("UTF-8").length).append("\r\n\r\n");
                    b.append(sdp);
                    sendSip(b.toString());
                    return;
                }

                localIp = discoverLocalIp();
                String ltag = token(10);
                CallLeg leg = new CallLeg("LEG-" + token(6), callIdHeader, ltag, false, false);
                leg.incomingInviteMsg = msg;
                leg.incomingVia = header(msg, "Via");
                leg.incomingFrom = header(msg, "From");
                leg.incomingTo = header(msg, "To");
                leg.incomingCSeq = header(msg, "CSeq");
                leg.remoteNumber = extractCallerNumber(leg.incomingFrom);
                String contact = header(msg, "Contact");
                if (contact != null) {
                    Matcher cm = Pattern.compile("<([^>]+)>").matcher(contact);
                    leg.remoteContact = cm.find() ? cm.group(1) : contact.trim();
                }
                leg.state = CallLeg.State.RINGING;
                activeLegs.put(callIdHeader, leg);

                // Check if Server Mode wants to handle this incoming call first
                ServerSipListener srv = serverListener;
                IPDialServerMode serverMode = IPDialServerMode.getInstance(context);
                if (serverMode != null && serverMode.isServerModeActive()) {
                    // Do not send 180 Ringing yet if Server Mode immediately rejects with 486
                    if (srv != null) {
                        srv.onIncomingCall(leg, leg.remoteNumber);
                    } else {
                        serverMode.onIncomingCall(leg, leg.remoteNumber);
                    }
                    return;
                }

                // Normal UI incoming call flow
                passIncomingToNormalUi(leg);
                return;
            }

            if (msg.startsWith("CANCEL ")) {
                String via = header(msg, "Via");
                String from = header(msg, "From");
                String to = header(msg, "To");
                String callIdHeader = header(msg, "Call-ID");
                String cseqHeader = header(msg, "CSeq");

                StringBuilder b = new StringBuilder();
                b.append("SIP/2.0 200 OK\r\n");
                b.append("Via: ").append(via).append("\r\n");
                b.append("From: ").append(from).append("\r\n");
                b.append("To: ").append(to).append("\r\n");
                b.append("Call-ID: ").append(callIdHeader).append("\r\n");
                b.append("CSeq: ").append(cseqHeader).append("\r\n");
                b.append("Content-Length: 0\r\n\r\n");
                sendSip(b.toString());

                CallLeg leg = callIdHeader != null ? activeLegs.get(callIdHeader) : null;
                if (leg != null && leg.incomingVia != null) {
                    String toHeader = leg.incomingTo.contains("tag=")
                            ? leg.incomingTo
                            : (leg.incomingTo + ";tag=" + leg.localTag);
                    StringBuilder b2 = new StringBuilder();
                    b2.append("SIP/2.0 487 Request Terminated\r\n");
                    b2.append("Via: ").append(leg.incomingVia).append("\r\n");
                    b2.append("From: ").append(leg.incomingFrom).append("\r\n");
                    b2.append("To: ").append(toHeader).append("\r\n");
                    b2.append("Call-ID: ").append(leg.callId).append("\r\n");
                    b2.append("CSeq: ").append(leg.incomingCSeq).append("\r\n");
                    b2.append("Content-Length: 0\r\n\r\n");
                    sendSip(b2.toString());
                    cleanupLeg(leg, "Cancelled by caller");
                }
                return;
            }

            if (msg.startsWith("BYE ")) {
                String via = header(msg, "Via");
                String from = header(msg, "From");
                String to = header(msg, "To");
                String callIdHeader = header(msg, "Call-ID");
                String cseqHeader = header(msg, "CSeq");

                StringBuilder b = new StringBuilder();
                b.append("SIP/2.0 200 OK\r\n");
                b.append("Via: ").append(via).append("\r\n");
                b.append("From: ").append(from).append("\r\n");
                b.append("To: ").append(to).append("\r\n");
                b.append("Call-ID: ").append(callIdHeader).append("\r\n");
                b.append("CSeq: ").append(cseqHeader).append("\r\n");
                b.append("Content-Length: 0\r\n\r\n");
                sendSip(b.toString());

                CallLeg leg = callIdHeader != null ? activeLegs.get(callIdHeader) : null;
                if (leg != null) {
                    cleanupLeg(leg, "Remote BYE");
                }
                return;
            }

            if (msg.startsWith("ACK ")) {
                String callIdHeader = header(msg, "Call-ID");
                CallLeg leg = callIdHeader != null ? activeLegs.get(callIdHeader) : null;
                if (leg != null && leg.state == CallLeg.State.RINGING) {
                    leg.state = CallLeg.State.CONNECTED;
                    startLegMedia(leg);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "handleIncomingRequest error", e);
        }
    }

    // [ServerMode] Allows Server Mode to forward an unknown caller to the normal phone UI
    public void passIncomingToNormalUi(CallLeg leg) {
        if (leg == null || leg.state != CallLeg.State.RINGING) return;
        try {
            primaryLeg = leg;
            String toHeader = leg.incomingTo.contains("tag=")
                    ? leg.incomingTo
                    : (leg.incomingTo + ";tag=" + leg.localTag);
            StringBuilder b = new StringBuilder();
            b.append("SIP/2.0 180 Ringing\r\n");
            b.append("Via: ").append(leg.incomingVia).append("\r\n");
            b.append("From: ").append(leg.incomingFrom).append("\r\n");
            b.append("To: ").append(toHeader).append("\r\n");
            b.append("Call-ID: ").append(leg.callId).append("\r\n");
            b.append("CSeq: ").append(leg.incomingCSeq).append("\r\n");
            b.append("User-Agent: Salam-SIP/Pro\r\n");
            b.append("Content-Length: 0\r\n\r\n");
            sendSip(b.toString());

            status("Incoming call from: " + leg.remoteNumber);
            if (sipListener != null) {
                try { sipListener.onIncomingCall(leg.remoteNumber); } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            Log.e(TAG, "passIncomingToNormalUi error", e);
        }
    }

    private char parseSipInfoDtmf(String msg) {
        int idx = msg.indexOf("\r\n\r\n");
        if (idx < 0) return 0;
        String body = msg.substring(idx + 4).trim();
        String ct = header(msg, "Content-Type");
        String ctLow = ct == null ? "" : ct.toLowerCase(Locale.US);

        if (ctLow.contains("dtmf-relay")) {
            Matcher m = Pattern.compile("(?im)^Signal\\s*=\\s*([0-9*#A-Da-d])").matcher(body);
            if (m.find()) {
                return m.group(1).charAt(0);
            }
        } else if (ctLow.contains("dtmf") || body.length() == 1) {
            if (body.length() > 0) {
                char c = body.charAt(0);
                if ((c >= '0' && c <= '9') || c == '*' || c == '#') return c;
            }
        }
        return 0;
    }

    private void dispatchDtmf(final CallLeg leg, final char digit) {
        // [ServerMode] Stop any playing IVR prompt immediately on first DTMF digit
        if (leg.promptPlaying) {
            WavPromptPlayer.stop(leg);
        }
        final ServerSipListener srv = serverListener;
        if (srv != null) {
            try { srv.onDtmfReceived(leg, digit); } catch (Exception ignored) {}
        }
    }

    private void notifyLegState(final CallLeg leg, final CallLeg.State state, final String reason) {
        final ServerSipListener srv = serverListener;
        if (srv != null) {
            try { srv.onCallStateChanged(leg, state, reason); } catch (Exception ignored) {}
        }
    }

    private void notifyServerRegistration(boolean reg, int code, String msg) {
        final ServerSipListener srv = serverListener;
        if (srv != null) {
            try { srv.onRegistrationChanged(reg, code, msg); } catch (Exception ignored) {}
        }
    }

    // ==================== SDP & MEDIA / RTP RELAY ====================

    private void parseRemoteSdp(CallLeg leg, String msg) {
        try {
            int idx = msg.indexOf("\r\n\r\n");
            if (idx < 0) return;

            String sdp = msg.substring(idx + 4);

            Matcher c = Pattern.compile("(?m)^c=IN IP4 ([^\\r\\n]+)").matcher(sdp);
            if (c.find()) leg.remoteRtpIp = c.group(1).trim();

            Matcher m = Pattern.compile("(?m)^m=audio (\\d+)\\s+RTP/AVP\\s+([^\\r\\n]+)").matcher(sdp);
            if (m.find()) {
                leg.remoteRtpPort = Integer.parseInt(m.group(1));
                String[] pts = m.group(2).trim().split("\\s+");
                for (String ptStr : pts) {
                    if ("0".equals(ptStr)) {
                        leg.negotiatedPayloadType = AudioCodecUtil.PT_PCMU;
                        break;
                    } else if ("8".equals(ptStr)) {
                        leg.negotiatedPayloadType = AudioCodecUtil.PT_PCMA;
                        break;
                    }
                }
            } else {
                Matcher m2 = Pattern.compile("(?m)^m=audio (\\d+)").matcher(sdp);
                if (m2.find()) leg.remoteRtpPort = Integer.parseInt(m2.group(1));
            }

            Matcher te = Pattern.compile("(?im)^a=rtpmap:(\\d+)\\s+telephone-event/8000").matcher(sdp);
            if (te.find()) {
                leg.telephoneEventPt = Integer.parseInt(te.group(1));
            }

            Log.d(TAG, leg.legId + " Remote RTP: " + leg.remoteRtpIp + ":" + leg.remoteRtpPort +
                    " PT=" + leg.negotiatedPayloadType + " TE=" + leg.telephoneEventPt);
        } catch (Exception e) {
            Log.e(TAG, "SDP parse", e);
        }
    }

    private void startLegMedia(final CallLeg leg) {
        if (leg.remoteRtpIp == null || leg.remoteRtpPort <= 0) {
            if (!leg.isServerLeg) status("Call connected, but remote RTP address was not provided");
            return;
        }

        if (leg.rtpSocket != null && !leg.rtpSocket.isClosed()) return;

        try {
            leg.rtpSocket = new DatagramSocket(leg.localRtpPort);
            leg.rtpSocket.setSoTimeout(500);
            leg.latchedRemoteAddr = InetAddress.getByName(leg.remoteRtpIp);
            leg.latchedRemotePort = leg.remoteRtpPort;
            leg.lastTxTimeMs = System.currentTimeMillis();

            // [ServerMode] If server leg, do NOT open AudioRecord/AudioTrack (phone mic/speaker stay off)
            if (!leg.isServerLeg) {
                int minRec = AudioRecord.getMinBufferSize(
                    8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                int minPlay = AudioTrack.getMinBufferSize(
                    8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);

                if (minRec <= 0 || minPlay <= 0) {
                    status("Audio device initialization failed");
                    return;
                }

                leg.recorder = new AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    8000,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minRec * 2, 2048)
                );

                leg.player = new AudioTrack(
                    AudioManager.STREAM_VOICE_CALL,
                    8000,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minPlay * 2, 2048),
                    AudioTrack.MODE_STREAM
                );

                AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    am.setMode(AudioManager.MODE_IN_COMMUNICATION);
                    am.setSpeakerphoneOn(leg.speaker);
                }

                leg.recorder.startRecording();
                leg.player.play();

                leg.rtpSendThread = new Thread(new Runnable() {
                    @Override public void run() {
                        byte[] pcm = new byte[320];
                        byte[] packet = new byte[172];
                        while (leg.state == CallLeg.State.CONNECTED && leg.rtpSocket != null && !leg.rtpSocket.isClosed()) {
                            try {
                                int n = leg.recorder.read(pcm, 0, pcm.length);
                                if (n < 0) break;

                                int pt = leg.negotiatedPayloadType;
                                if (leg.muted) {
                                    byte sil = AudioCodecUtil.silenceByte(pt);
                                    for (int i = 0; i < 160; i++) packet[12 + i] = sil;
                                } else if (pt == AudioCodecUtil.PT_PCMA) {
                                    AudioCodecUtil.pcm16ToPcma(pcm, n, packet, 12, 160);
                                } else {
                                    AudioCodecUtil.pcm16ToPcmu(pcm, n, packet, 12, 160);
                                }

                                synchronized (leg.txLock) {
                                    leg.writeRtpHeader(packet, pt, leg.outSeq, leg.outTimestamp, leg.outSsrc, false);
                                    leg.outSeq = (leg.outSeq + 1) & 0xffff;
                                    leg.outTimestamp += 160;
                                }
                                leg.sendRtpPacket(packet, packet.length);
                            } catch (Exception e) {
                                break;
                            }
                        }
                    }
                }, "RTP-TX-" + leg.legId);
                leg.rtpSendThread.start();
            } else {
                // [ServerMode] RTP Keep-Alive thread so silent legs stay NAT-punched & open
                leg.keepAliveThread = new Thread(new Runnable() {
                    @Override public void run() {
                        byte[] silPkt = new byte[172];
                        while (leg.state == CallLeg.State.CONNECTED && leg.rtpSocket != null && !leg.rtpSocket.isClosed()) {
                            try {
                                Thread.sleep(400);
                                if (!leg.promptPlaying && (System.currentTimeMillis() - leg.lastTxTimeMs) >= 400) {
                                    int pt = leg.negotiatedPayloadType;
                                    byte sil = AudioCodecUtil.silenceByte(pt);
                                    for (int i = 0; i < 160; i++) silPkt[12 + i] = sil;
                                    synchronized (leg.txLock) {
                                        leg.writeRtpHeader(silPkt, pt, leg.outSeq, leg.outTimestamp, leg.outSsrc, false);
                                        leg.outSeq = (leg.outSeq + 1) & 0xffff;
                                        leg.outTimestamp += 160;
                                    }
                                    leg.sendRtpPacket(silPkt, silPkt.length);
                                }
                            } catch (InterruptedException e) {
                                break;
                            } catch (Exception ignored) {}
                        }
                    }
                }, "RTP-KA-" + leg.legId);
                leg.keepAliveThread.start();
            }

            // RTP Receive Thread (handles NAT latching, RFC 2833 DTMF, normal AudioTrack OR Server Mode relay)
            leg.rtpReceiveThread = new Thread(new Runnable() {
                @Override public void run() {
                    byte[] packet = new byte[2048];
                    byte[] relayPacket = new byte[2048];

                    while (leg.state == CallLeg.State.CONNECTED && leg.rtpSocket != null && !leg.rtpSocket.isClosed()) {
                        try {
                            DatagramPacket p = new DatagramPacket(packet, packet.length);
                            leg.rtpSocket.receive(p);
                            int len = p.getLength();
                            if (len <= 12) continue;

                            // NAT latching per leg
                            if (p.getAddress() != null && p.getPort() > 0) {
                                leg.latchedRemoteAddr = p.getAddress();
                                leg.latchedRemotePort = p.getPort();
                            }

                            int csrcCount = packet[0] & 0x0f;
                            int headerLen = 12 + (csrcCount * 4);
                            if (len <= headerLen) continue;
                            int payloadLen = len - headerLen;
                            int rxPt = packet[1] & 0x7f;

                            // 1. Check RFC 2833 telephone-event DTMF
                            if (rxPt == leg.telephoneEventPt && payloadLen >= 4) {
                                handleRfc2833Packet(leg, packet, headerLen);
                                CallLeg peer = leg.bridgePeer;
                                if (leg.isServerLeg && leg.passThroughDtmf && peer != null && peer.state == CallLeg.State.CONNECTED) {
                                    // Optionally pass RFC 2833 through when bridged
                                    relayRfc2833(peer, packet, headerLen, payloadLen, relayPacket);
                                }
                                continue;
                            }

                            // 2. Server Mode: RTP relay bridge to peer leg
                            if (leg.isServerLeg) {
                                CallLeg peer = leg.bridgePeer;
                                if (peer != null && peer.state == CallLeg.State.CONNECTED && !peer.promptPlaying) {
                                    int srcPt = (rxPt == AudioCodecUtil.PT_PCMA) ? AudioCodecUtil.PT_PCMA : AudioCodecUtil.PT_PCMU;
                                    int dstPt = peer.negotiatedPayloadType;
                                    if (12 + payloadLen <= relayPacket.length) {
                                        AudioCodecUtil.transcodePayload(srcPt, packet, headerLen, payloadLen, dstPt, relayPacket, 12);
                                        synchronized (peer.txLock) {
                                            peer.writeRtpHeader(relayPacket, dstPt, peer.outSeq, peer.outTimestamp, peer.outSsrc, false);
                                            peer.outSeq = (peer.outSeq + 1) & 0xffff;
                                            peer.outTimestamp += payloadLen; // 1 byte = 1 sample in G.711
                                        }
                                        peer.sendRtpPacket(relayPacket, 12 + payloadLen);
                                    }
                                }
                                continue;
                            }

                            // 3. Normal UI call: play via AudioTrack
                            if (leg.player != null) {
                                byte[] pcm = new byte[payloadLen * 2];
                                if (rxPt == AudioCodecUtil.PT_PCMA) {
                                    AudioCodecUtil.pcmaToPcm16(packet, headerLen, payloadLen, pcm);
                                } else {
                                    AudioCodecUtil.pcmuToPcm16(packet, headerLen, payloadLen, pcm);
                                }
                                leg.player.write(pcm, 0, pcm.length);
                            }
                        } catch (java.net.SocketTimeoutException e) {
                            // continue
                        } catch (Exception e) {
                            break;
                        }
                    }
                }
            }, "RTP-RX-" + leg.legId);

            leg.rtpReceiveThread.start();
        } catch (Exception e) {
            if (!leg.isServerLeg) status("Audio start failed: " + safeMessage(e));
            leg.stopMedia();
        }
    }

    // [ServerMode] Decode RFC 2833 RTP packet (byte 0 = event, byte 1 bit 7 = end flag), report once per RTP timestamp
    private void handleRfc2833Packet(CallLeg leg, byte[] packet, int payloadOffset) {
        long rtpTimestamp = ((packet[4] & 0xffL) << 24)
                | ((packet[5] & 0xffL) << 16)
                | ((packet[6] & 0xffL) << 8)
                | (packet[7] & 0xffL);

        int event = packet[payloadOffset] & 0xff;
        boolean endFlag = (packet[payloadOffset + 1] & 0x80) != 0;

        char digit = mapDtmfEvent(event);
        if (digit == 0) return;

        if (rtpTimestamp != leg.lastDtmfTimestamp || event != leg.lastDtmfEvent) {
            leg.lastDtmfTimestamp = rtpTimestamp;
            leg.lastDtmfEvent = event;
            leg.dtmfTimestampReported = false;
        }

        if (!leg.dtmfTimestampReported && (endFlag || true)) {
            leg.dtmfTimestampReported = true;
            Log.d(TAG, "[ServerMode] RFC 2833 DTMF '" + digit + "' on " + leg.legId + " ts=" + rtpTimestamp);
            dispatchDtmf(leg, digit);
        }
    }

    private void relayRfc2833(CallLeg peer, byte[] packet, int headerLen, int payloadLen, byte[] relayPacket) {
        try {
            int outLen = Math.min(payloadLen, relayPacket.length - 12);
            System.arraycopy(packet, headerLen, relayPacket, 12, outLen);
            synchronized (peer.txLock) {
                peer.writeRtpHeader(relayPacket, peer.telephoneEventPt, peer.outSeq, peer.outTimestamp, peer.outSsrc, false);
                peer.outSeq = (peer.outSeq + 1) & 0xffff;
            }
            peer.sendRtpPacket(relayPacket, 12 + outLen);
        } catch (Exception ignored) {}
    }

    private char mapDtmfEvent(int event) {
        if (event >= 0 && event <= 9) return (char) ('0' + event);
        if (event == 10) return '*';
        if (event == 11) return '#';
        return 0;
    }

    // ==================== SIP HELPERS ====================

    private String extractCallerNumber(String fromHeader) {
        if (fromHeader == null) return "Unknown";
        try {
            Matcher m = Pattern.compile("sip:([^@>]+)").matcher(fromHeader);
            if (m.find()) return m.group(1);
        } catch (Exception ignored) {}
        return "Unknown";
    }

    private void parseChallenge(String challenge) {
        realm = param(challenge, "realm");
        nonce = param(challenge, "nonce");
        opaque = param(challenge, "opaque");
        String requestedQop = param(challenge, "qop");
        qop = requestedQop;

        if (qop != null && qop.indexOf(",") >= 0) {
            if (qop.toLowerCase(Locale.US).indexOf("auth") >= 0) qop = "auth";
            else qop = qop.split(",")[0].trim();
        }

        cnonce = token(16);
        nonceCount++;
    }

    private String buildDigest(String method, String uri) throws Exception {
        if (realm == null || nonce == null) throw new Exception("Incomplete SIP digest challenge");

        String ha1 = md5(username + ":" + realm + ":" + password);
        String ha2 = md5(method + ":" + uri);

        String response;
        StringBuilder a = new StringBuilder();

        a.append("Digest username=\"").append(username).append("\"");
        a.append(", realm=\"").append(realm).append("\"");
        a.append(", nonce=\"").append(nonce).append("\"");
        a.append(", uri=\"").append(uri).append("\"");

        if (qop != null && qop.trim().length() > 0) {
            String nc = String.format(Locale.US, "%08x", nonceCount);
            response = md5(ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":" + qop + ":" + ha2);
            a.append(", qop=").append(qop);
            a.append(", nc=").append(nc);
            a.append(", cnonce=\"").append(cnonce).append("\"");
        } else {
            response = md5(ha1 + ":" + nonce + ":" + ha2);
        }

        a.append(", response=\"").append(response).append("\"");
        if (opaque != null) a.append(", opaque=\"").append(opaque).append("\"");

        return a.toString();
    }

    private void sendAck(CallLeg leg, String response) {
        try {
            String uri = header(response, "Contact");
            if (uri == null) uri = leg.remoteTargetUri.length() > 0 ? leg.remoteTargetUri : ("sip:" + server);
            Matcher cm = Pattern.compile("<([^>]+)>").matcher(uri);
            if (cm.find()) uri = cm.group(1);
            else uri = uri.replace("<", "").replace(">", "").trim();

            String to = header(response, "To");
            if (to == null) to = leg.dialogTo;

            String msg =
                "ACK " + uri + " SIP/2.0\r\n" +
                "Via: SIP/2.0/UDP " + localIp + ":" + localSipPort +
                ";branch=z9hG4bK" + token(10) + ";rport\r\n" +
                "Max-Forwards: 70\r\n" +
                "From: " + leg.dialogFrom + "\r\n" +
                "To: " + to + "\r\n" +
                "Call-ID: " + leg.callId + "\r\n" +
                "CSeq: " + leg.cseq + " ACK\r\n" +
                "Content-Length: 0\r\n\r\n";

            sendSip(msg);
        } catch (Exception e) {
            Log.e(TAG, "ACK", e);
        }
    }

    private void sendSip(String msg) throws Exception {
        if (server == null || server.length() == 0)
            throw new Exception("SIP server is empty");

        if (!running || sipSocket == null || sipSocket.isClosed())
            start();

        InetAddress address = InetAddress.getByName(server);
        byte[] data = msg.getBytes("UTF-8");
        DatagramPacket p = new DatagramPacket(data, data.length, address, serverPort);
        sipSocket.send(p);
        Log.d(TAG, "SIP TX to " + address.getHostAddress() + ":" + serverPort + "\n" + msg);
    }

    private int chooseRtpPort() throws Exception {
        DatagramSocket s = new DatagramSocket(0);
        int p = s.getLocalPort();
        s.close();
        if ((p & 1) != 0) p++;
        return p;
    }

    private String normalizeUri(String peer) {
        String x = peer.trim();
        if (x.toLowerCase(Locale.US).startsWith("sip:")) return x;
        if (x.indexOf("@") >= 0) return "sip:" + x;
        return "sip:" + x + "@" + server;
    }

    private int responseCode(String msg) {
        try {
            Matcher m = Pattern.compile("^SIP/2\\.0\\s+(\\d{3})", Pattern.CASE_INSENSITIVE).matcher(msg);
            if (m.find()) return Integer.parseInt(m.group(1));
        } catch (Exception ignored) {}
        return 0;
    }

    private String reasonPhrase(int code) {
        switch (code) {
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 407: return "Proxy Authentication Required";
            case 408: return "Request Timeout";
            case 480: return "Temporarily Unavailable";
            case 486: return "Busy Here";
            case 487: return "Request Terminated";
            case 500: return "Server Internal Error";
            case 503: return "Service Unavailable";
            default: return "";
        }
    }

    private String header(String msg, String name) {
        Pattern p = Pattern.compile("(?im)^" + Pattern.quote(name) + "\\s*:\\s*(.+)$");
        Matcher m = p.matcher(msg);
        return m.find() ? m.group(1).trim() : null;
    }

    private String param(String text, String name) {
        Pattern p = Pattern.compile(
            "(?:^|[,;\\s])" + Pattern.quote(name) +
            "\\s*=\\s*(?:\"([^\"]+)\"|([^,;\\s]+))",
            Pattern.CASE_INSENSITIVE
        );
        Matcher m = p.matcher(text);
        if (!m.find()) return null;
        return m.group(1) != null ? m.group(1) : m.group(2);
    }

    private String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] d = md.digest(s.getBytes("UTF-8"));
        StringBuilder out = new StringBuilder();
        for (byte b : d) out.append(String.format(Locale.US, "%02x", b & 0xff));
        return out.toString();
    }

    private String token(int length) {
        String chars = "abcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder s = new StringBuilder(length);
        for (int i = 0; i < length; i++) s.append(chars.charAt(random.nextInt(chars.length())));
        return s.toString();
    }

    private String safeMessage(Throwable e) {
        if (e == null) return "Unknown error";
        String m = e.getMessage();
        return (m == null || m.trim().length() == 0) ? e.getClass().getSimpleName() : m;
    }

    private String discoverLocalIp() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> e =
                java.net.NetworkInterface.getNetworkInterfaces();
            while (e.hasMoreElements()) {
                java.net.NetworkInterface ni = e.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                java.util.Enumeration<java.net.InetAddress> a = ni.getInetAddresses();
                while (a.hasMoreElements()) {
                    InetAddress ip = a.nextElement();
                    if (!ip.isLoopbackAddress() && ip.getHostAddress().indexOf(':') < 0) {
                        return ip.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return "0.0.0.0";
    }
}
