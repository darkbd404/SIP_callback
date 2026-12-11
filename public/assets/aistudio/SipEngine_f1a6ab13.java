package com.my.salam.caller;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Random;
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

    private static final String TAG = "SALAM_SIP";
    private static SipEngine instance;

    private final Context context;
    private final Random random = new Random();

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

    private String fromTag;
    private String callId;
    private int cseq = 1;

    private volatile boolean registered;
    private volatile boolean inCall;
    private volatile boolean muted;
    private volatile boolean speaker;

    private String currentTarget;
    private String dialogTo;
    private String remoteRtpIp;
    private int remoteRtpPort = -1;
    private int localRtpPort = -1;

    private AudioRecord recorder;
    private AudioTrack player;
    private DatagramSocket rtpSocket;
    private Thread rtpSendThread;
    private Thread rtpReceiveThread;
    private Thread keepAliveThread;

    private String incomingCallMsg;
    private String incomingCallId;
    private String incomingFromTag;
    private String incomingToTag;
    private String incomingVia;
    private String incomingFrom;
    private String incomingTo;
    private String incomingCSeq;
    private String incomingCallerNumber = "";
    private volatile boolean isIncomingCallRing = false;

    private Listener listener;
    private SipListener sipListener;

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

    private void status(final String s) {
        Log.d(TAG, s);
        final Listener l = listener;
        final SipListener sl = sipListener;

        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(
                new Runnable() {
                    @Override public void run() {
                        if (l != null) {
                            try { l.onStatus(s); } catch (Exception ignored) {}
                        }
                        if (sl != null) {
                            try { sl.onState(s); } catch (Exception ignored) {}

                            String v = s == null ? "" : s.toLowerCase(Locale.US);
                            try {
                                if (v.contains("registered")) {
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
                }
            );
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
                            sendRegister(null, null);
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
        inCall = false;
        isIncomingCallRing = false;
        realm = null;
        nonce = null;
        opaque = null;
        qop = null;
        cnonce = null;
        nonceCount = 0;

        start();

        fromTag = token(12);
        callId = token(20) + "@" + localIp;
        cseq = 1;

        status("Registering " + username + "@" + server + ":" + serverPort);

        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    sendRegister(null, null);
                } catch (Exception e) {
                    status("REGISTER failed: " + safeMessage(e));
                    Log.e(TAG, "REGISTER send failed", e);
                }
            }
        }, "SIP-REGISTER").start();
    }

    private void sendRegister(String authHeaderName, String authValue) throws Exception {
        String uri = "sip:" + server;
        String branch = "z9hG4bK" + token(12);

        StringBuilder b = new StringBuilder();
        b.append("REGISTER ").append(uri).append(" SIP/2.0\r\n");
        b.append("Via: SIP/2.0/UDP ").append(localIp).append(":")
                .append(localSipPort).append(";branch=").append(branch).append(";rport\r\n");
        b.append("Max-Forwards: 70\r\n");
        b.append("From: <sip:").append(username).append("@").append(server)
                .append(">;tag=").append(fromTag).append("\r\n");
        b.append("To: <sip:").append(username).append("@").append(server).append(">\r\n");
        b.append("Call-ID: ").append(callId).append("\r\n");
        b.append("CSeq: ").append(cseq++).append(" REGISTER\r\n");
        b.append("Contact: <sip:").append(username).append("@").append(localIp)
                .append(":").append(localSipPort).append(";transport=udp>\r\n");
        b.append("User-Agent: Salam-SIP/Pro\r\n");
        b.append("Expires: 180\r\n");

        if (authHeaderName != null && authValue != null) {
            b.append(authHeaderName).append(": ").append(authValue).append("\r\n");
        }

        b.append("Content-Length: 0\r\n\r\n");
        sendSip(b.toString());
    }

    public void call(String peer) throws Exception {
        if (!registered) throw new Exception("Account is not registered");
        if (peer == null || peer.trim().length() == 0)
            throw new Exception("Enter destination number");

        currentTarget = normalizeUri(peer);
        dialogTo = null;
        callId = token(20) + "@" + localIp;
        cseq = 1;
        inCall = false;
        isIncomingCallRing = false;
        remoteRtpIp = null;
        remoteRtpPort = -1;

        status("Calling " + currentTarget);

        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    sendInvite(null, null);
                } catch (Exception e) {
                    status("INVITE failed: " + safeMessage(e));
                    Log.e(TAG, "INVITE send failed", e);
                }
            }
        }, "SIP-INVITE").start();
    }

    private void sendInvite(String authHeaderName, String authValue) throws Exception {
        localRtpPort = chooseRtpPort();
        String branch = "z9hG4bK" + token(12);

        String sdp =
            "v=0\r\n" +
            "o=SalamSIP 0 0 IN IP4 " + localIp + "\r\n" +
            "s=Salam SIP Call\r\n" +
            "c=IN IP4 " + localIp + "\r\n" +
            "t=0 0\r\n" +
            "m=audio " + localRtpPort + " RTP/AVP 0 8 101\r\n" +
            "a=rtpmap:0 PCMU/8000\r\n" +
            "a=rtpmap:8 PCMA/8000\r\n" +
            "a=rtpmap:101 telephone-event/8000\r\n" +
            "a=fmtp:101 0-16\r\n" +
            "a=sendrecv\r\n";

        StringBuilder b = new StringBuilder();
        b.append("INVITE ").append(currentTarget).append(" SIP/2.0\r\n");
        b.append("Via: SIP/2.0/UDP ").append(localIp).append(":")
                .append(localSipPort).append(";branch=").append(branch).append(";rport\r\n");
        b.append("Max-Forwards: 70\r\n");
        b.append("From: <sip:").append(username).append("@").append(server)
                .append(">;tag=").append(fromTag).append("\r\n");
        b.append("To: <").append(currentTarget).append(">\r\n");
        b.append("Call-ID: ").append(callId).append("\r\n");
        b.append("CSeq: ").append(cseq).append(" INVITE\r\n");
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

    public void answer() {
        if (!isIncomingCallRing || incomingCallMsg == null) {
            status("No incoming call to answer");
            return;
        }

        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    localRtpPort = chooseRtpPort();
                    parseRemoteSdp(incomingCallMsg);

                    String sdp =
                        "v=0\r\n" +
                        "o=SalamSIP 0 0 IN IP4 " + localIp + "\r\n" +
                        "s=Salam SIP Call\r\n" +
                        "c=IN IP4 " + localIp + "\r\n" +
                        "t=0 0\r\n" +
                        "m=audio " + localRtpPort + " RTP/AVP 0 8 101\r\n" +
                        "a=rtpmap:0 PCMU/8000\r\n" +
                        "a=rtpmap:8 PCMA/8000\r\n" +
                        "a=rtpmap:101 telephone-event/8000\r\n" +
                        "a=fmtp:101 0-16\r\n" +
                        "a=sendrecv\r\n";

                    StringBuilder b = new StringBuilder();
                    b.append("SIP/2.0 200 OK\r\n");
                    b.append("Via: ").append(incomingVia).append("\r\n");
                    b.append("From: ").append(incomingFrom).append("\r\n");
                    b.append("To: ").append(incomingTo).append(incomingTo.contains("tag=") ? "" : ";tag=" + incomingToTag).append("\r\n");
                    b.append("Call-ID: ").append(incomingCallId).append("\r\n");
                    b.append("CSeq: ").append(incomingCSeq).append("\r\n");
                    b.append("Contact: <sip:").append(username).append("@").append(localIp).append(":").append(localSipPort).append(";transport=udp>\r\n");
                    b.append("Content-Type: application/sdp\r\n");
                    b.append("User-Agent: Salam-SIP/Pro\r\n");
                    b.append("Content-Length: ").append(sdp.getBytes("UTF-8").length).append("\r\n\r\n");
                    b.append(sdp);

                    sendSip(b.toString());

                    isIncomingCallRing = false;
                    inCall = true;
                    status("CALL CONNECTED");
                    startAudio();
                } catch (Exception e) {
                    status("Answer failed: " + safeMessage(e));
                }
            }
        }, "SIP-ANSWER").start();
    }

    public void reject() {
        if (isIncomingCallRing && incomingCallMsg != null) {
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        StringBuilder b = new StringBuilder();
                        b.append("SIP/2.0 486 Busy Here\r\n");
                        b.append("Via: ").append(incomingVia).append("\r\n");
                        b.append("From: ").append(incomingFrom).append("\r\n");
                        b.append("To: ").append(incomingTo).append(incomingTo.contains("tag=") ? "" : ";tag=" + incomingToTag).append("\r\n");
                        b.append("Call-ID: ").append(incomingCallId).append("\r\n");
                        b.append("CSeq: ").append(incomingCSeq).append("\r\n");
                        b.append("User-Agent: Salam-SIP/Pro\r\n");
                        b.append("Content-Length: 0\r\n\r\n");
                        sendSip(b.toString());
                    } catch (Exception ignored) {}
                }
            }).start();
            isIncomingCallRing = false;
        }
        hangup();
    }

    public void hangup() {
        if (!inCall && !isIncomingCallRing) return;

        if (isIncomingCallRing) {
            reject();
            return;
        }

        try {
            String uri = currentTarget != null ? currentTarget : ("sip:" + server);
            String toHeader = (dialogTo != null && dialogTo.length() > 0)
                    ? dialogTo
                    : "<" + uri + ">";
            String msg =
                "BYE " + uri + " SIP/2.0\r\n" +
                "Via: SIP/2.0/UDP " + localIp + ":" + localSipPort +
                ";branch=z9hG4bK" + token(10) + ";rport\r\n" +
                "Max-Forwards: 70\r\n" +
                "From: <sip:" + username + "@" + server + ">;tag=" + fromTag + "\r\n" +
                "To: " + toHeader + "\r\n" +
                "Call-ID: " + callId + "\r\n" +
                "CSeq: " + (++cseq) + " BYE\r\n" +
                "Content-Length: 0\r\n\r\n";
            sendSip(msg);
        } catch (Exception e) {
            Log.e(TAG, "BYE", e);
        }

        stopAudio();
        inCall = false;
        isIncomingCallRing = false;
        status("Call ended");
        if (sipListener != null) {
            try { sipListener.onCallState("Call ended"); } catch (Exception ignored) {}
        }
    }

    public void notifyBalance(String value) {
        final SipListener sl = sipListener;
        if (sl != null) {
            try { sl.onBalance(value == null ? "" : value); } catch (Exception ignored) {}
        }
    }

    public void setMute(boolean value) {
        muted = value;
        status(value ? "Mute ON" : "Mute OFF");
    }

    public void setSpeaker(boolean value) {
        speaker = value;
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
                sendRegister(null, null);
            }
        } catch (Exception ignored) {}

        registered = false;
        hangup();
        running = false;
        if (sipSocket != null) {
            try { sipSocket.close(); } catch (Exception ignored) {}
        }
        sipSocket = null;
        status("Logged out");
    }

    public void handleIncoming(android.content.Intent intent) {
        // Compatibility handler
    }

    private void sipLoop() {
        byte[] buf = new byte[16384];

        while (running) {
            try {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                sipSocket.receive(p);
                String msg = new String(
                    p.getData(), p.getOffset(), p.getLength(), "UTF-8"
                );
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
            msg.startsWith("CANCEL ") || msg.startsWith("BYE ") || msg.startsWith("ACK ")) {
            handleIncomingRequest(msg);
            return;
        }

        int code = responseCode(msg);
        String cseqHeader = header(msg, "CSeq");
        String method = cseqHeader == null ? "" : cseqHeader.toUpperCase(Locale.US);

        if (code == 401 || code == 407) {
            String challenge = header(msg, code == 407 ? "Proxy-Authenticate" : "WWW-Authenticate");
            if (challenge == null) {
                status("SIP " + code + ": authentication challenge missing");
                return;
            }

            parseChallenge(challenge);

            try {
                String auth = buildDigest(
                    method.indexOf("REGISTER") >= 0 ? "REGISTER" : "INVITE",
                    method.indexOf("REGISTER") >= 0 ? "sip:" + server : currentTarget
                );

                if (method.indexOf("REGISTER") >= 0) {
                    status("SIP " + code + ": sending authenticated REGISTER");
                    sendRegister(code == 407 ? "Proxy-Authorization" : "Authorization", auth);
                } else if (method.indexOf("INVITE") >= 0) {
                    status("SIP " + code + ": sending authenticated INVITE");
                    sendInvite(code == 407 ? "Proxy-Authorization" : "Authorization", auth);
                }
            } catch (Exception e) {
                status("Authentication error: " + safeMessage(e));
            }
            return;
        }

        if (code == 100 || code == 180 || code == 183) {
            if (method.indexOf("REGISTER") >= 0) {
                status("Registration in progress (" + code + ")");
            } else if (code == 180 || code == 183) {
                status("Ringing...");
                if (sipListener != null) {
                    try { sipListener.onCallState("Ringing"); } catch (Exception ignored) {}
                }
            }
            return;
        }

        if (code >= 300 && method.indexOf("REGISTER") >= 0) {
            registered = false;
            String regMsg = "Registration failed: SIP " + code + " " + reasonPhrase(code);
            status(regMsg);
            final SipListener sl = sipListener;
            if (sl != null) {
                try { sl.onRegistration(code, reasonPhrase(code)); } catch (Exception ignored) {}
            }
            return;
        }

        if (code >= 300 && method.indexOf("INVITE") >= 0) {
            status("Call failed: SIP " + code + " " + reasonPhrase(code));
            inCall = false;
            stopAudio();
            return;
        }

        if (code >= 200 && code < 300 && method.indexOf("REGISTER") >= 0) {
            registered = true;
            status("REGISTERED");
            final SipListener sl = sipListener;
            if (sl != null) {
                try { sl.onRegistration(code, "Registered"); } catch (Exception ignored) {}
            }
            return;
        }

        if (code >= 200 && code < 300 && method.indexOf("INVITE") >= 0) {
            String responseTo = header(msg, "To");
            if (responseTo != null && responseTo.length() > 0) {
                dialogTo = responseTo;
            }
            parseRemoteSdp(msg);
            sendAck(msg);
            inCall = true;
            status("CALL CONNECTED");
            if (sipListener != null) {
                try { sipListener.onCallState("Connected"); } catch (Exception ignored) {}
            }
            startAudio();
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
                b.append("To: ").append(to).append(";tag=").append(token(10)).append("\r\n");
                b.append("Call-ID: ").append(callIdHeader).append("\r\n");
                b.append("CSeq: ").append(cseqHeader).append("\r\n");
                b.append("User-Agent: Salam-SIP/Pro\r\n");
                b.append("Content-Length: 0\r\n\r\n");
                sendSip(b.toString());
                return;
            }

            if (msg.startsWith("INVITE ")) {
                incomingCallMsg = msg;
                incomingVia = header(msg, "Via");
                incomingFrom = header(msg, "From");
                incomingTo = header(msg, "To");
                incomingCallId = header(msg, "Call-ID");
                incomingCSeq = header(msg, "CSeq");
                incomingToTag = token(10);
                callId = incomingCallId;

                incomingCallerNumber = extractCallerNumber(incomingFrom);

                StringBuilder b = new StringBuilder();
                b.append("SIP/2.0 180 Ringing\r\n");
                b.append("Via: ").append(incomingVia).append("\r\n");
                b.append("From: ").append(incomingFrom).append("\r\n");
                b.append("To: ").append(incomingTo).append(";tag=").append(incomingToTag).append("\r\n");
                b.append("Call-ID: ").append(incomingCallId).append("\r\n");
                b.append("CSeq: ").append(incomingCSeq).append("\r\n");
                b.append("User-Agent: Salam-SIP/Pro\r\n");
                b.append("Content-Length: 0\r\n\r\n");
                sendSip(b.toString());

                isIncomingCallRing = true;
                status("Incoming call from: " + incomingCallerNumber);

                if (sipListener != null) {
                    try {
                        sipListener.onIncomingCall(incomingCallerNumber);
                    } catch (Exception ignored) {}
                }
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

                if (incomingVia != null) {
                    StringBuilder b2 = new StringBuilder();
                    b2.append("SIP/2.0 487 Request Terminated\r\n");
                    b2.append("Via: ").append(incomingVia).append("\r\n");
                    b2.append("From: ").append(incomingFrom).append("\r\n");
                    b2.append("To: ").append(incomingTo).append(";tag=").append(incomingToTag).append("\r\n");
                    b2.append("Call-ID: ").append(incomingCallId).append("\r\n");
                    b2.append("CSeq: ").append(incomingCSeq).append("\r\n");
                    b2.append("Content-Length: 0\r\n\r\n");
                    sendSip(b2.toString());
                }

                isIncomingCallRing = false;
                inCall = false;
                stopAudio();
                status("Call ended");
                if (sipListener != null) {
                    try { sipListener.onCallState("Call ended"); } catch (Exception ignored) {}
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

                isIncomingCallRing = false;
                inCall = false;
                stopAudio();
                status("Call ended");
                if (sipListener != null) {
                    try { sipListener.onCallState("Call ended"); } catch (Exception ignored) {}
                }
                return;
            }

            if (msg.startsWith("ACK ")) {
                if (isIncomingCallRing) {
                    isIncomingCallRing = false;
                    inCall = true;
                    startAudio();
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "handleIncomingRequest error", e);
        }
    }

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

    private void sendAck(String response) {
        try {
            String uri = header(response, "Contact");
            if (uri == null) uri = currentTarget != null ? currentTarget : ("sip:" + server);
            uri = uri.replace("<", "").replace(">", "").trim();

            String to = header(response, "To");
            if (to == null) to = "<" + uri + ">";

            String msg =
                "ACK " + uri + " SIP/2.0\r\n" +
                "Via: SIP/2.0/UDP " + localIp + ":" + localSipPort +
                ";branch=z9hG4bK" + token(10) + ";rport\r\n" +
                "Max-Forwards: 70\r\n" +
                "From: <sip:" + username + "@" + server + ">;tag=" + fromTag + "\r\n" +
                "To: " + to + "\r\n" +
                "Call-ID: " + callId + "\r\n" +
                "CSeq: " + cseq + " ACK\r\n" +
                "Content-Length: 0\r\n\r\n";

            sendSip(msg);
        } catch (Exception e) {
            Log.e(TAG, "ACK", e);
        }
    }

    private void parseRemoteSdp(String msg) {
        try {
            int idx = msg.indexOf("\r\n\r\n");
            if (idx < 0) return;

            String sdp = msg.substring(idx + 4);

            Matcher c = Pattern.compile("(?m)^c=IN IP4 ([^\\r\\n]+)").matcher(sdp);
            if (c.find()) remoteRtpIp = c.group(1).trim();

            Matcher m = Pattern.compile("(?m)^m=audio (\\d+)").matcher(sdp);
            if (m.find()) remoteRtpPort = Integer.parseInt(m.group(1));

            Log.d(TAG, "Remote RTP: " + remoteRtpIp + ":" + remoteRtpPort);
        } catch (Exception e) {
            Log.e(TAG, "SDP parse", e);
        }
    }

    private void startAudio() {
        if (remoteRtpIp == null || remoteRtpPort <= 0) {
            status("Call connected, but remote RTP address was not provided");
            return;
        }

        stopAudio();

        try {
            rtpSocket = new DatagramSocket(localRtpPort);
            rtpSocket.setSoTimeout(1000);

            int minRec = AudioRecord.getMinBufferSize(
                8000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            );
            int minPlay = AudioTrack.getMinBufferSize(
                8000, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            );

            if (minRec <= 0 || minPlay <= 0) {
                status("Audio device initialization failed");
                return;
            }

            recorder = new AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                8000,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minRec * 2, 2048)
            );

            player = new AudioTrack(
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
                am.setSpeakerphoneOn(speaker);
            }

            recorder.startRecording();
            player.play();

            final InetAddress remote = InetAddress.getByName(remoteRtpIp);
            final int rport = remoteRtpPort;

            rtpSendThread = new Thread(new Runnable() {
                @Override public void run() {
                    int seq = 0;
                    long timestamp = 0;
                    byte[] pcm = new byte[320];
                    byte[] payload = new byte[160];
                    byte[] packet = new byte[172];

                    while (inCall && rtpSocket != null && !rtpSocket.isClosed()) {
                        try {
                            int n = recorder.read(pcm, 0, pcm.length);
                            if (n < 0) break;

                            if (muted) {
                                for (int i = 0; i < 160; i++) payload[i] = (byte) 0xFF;
                            } else {
                                pcm16ToPcmu(pcm, n, payload);
                            }

                            packet[0] = (byte) 0x80;
                            packet[1] = 0;
                            packet[2] = (byte) ((seq >> 8) & 0xff);
                            packet[3] = (byte) (seq & 0xff);
                            packet[4] = (byte) ((timestamp >> 24) & 0xff);
                            packet[5] = (byte) ((timestamp >> 16) & 0xff);
                            packet[6] = (byte) ((timestamp >> 8) & 0xff);
                            packet[7] = (byte) (timestamp & 0xff);
                            packet[8] = 0;
                            packet[9] = 0;
                            packet[10] = 0;
                            packet[11] = 1;

                            System.arraycopy(payload, 0, packet, 12, 160);
                            rtpSocket.send(new DatagramPacket(packet, packet.length, remote, rport));

                            seq = (seq + 1) & 0xffff;
                            timestamp += 160;
                        } catch (Exception e) {
                            break;
                        }
                    }
                }
            }, "RTP-TX");

            rtpReceiveThread = new Thread(new Runnable() {
                @Override public void run() {
                    byte[] packet = new byte[2048];

                    while (inCall && rtpSocket != null && !rtpSocket.isClosed()) {
                        try {
                            DatagramPacket p = new DatagramPacket(packet, packet.length);
                            rtpSocket.receive(p);

                            if (p.getLength() <= 12) continue;

                            byte[] pcm = new byte[(p.getLength() - 12) * 2];
                            pcMuToPcm16(packet, 12, pcm);

                            if (player != null)
                                player.write(pcm, 0, pcm.length);
                        } catch (java.net.SocketTimeoutException e) {
                            // continue
                        } catch (Exception e) {
                            break;
                        }
                    }
                }
            }, "RTP-RX");

            rtpSendThread.start();
            rtpReceiveThread.start();
        } catch (Exception e) {
            status("Audio start failed: " + safeMessage(e));
            stopAudio();
        }
    }

    private void stopAudio() {
        if (recorder != null) {
            try { recorder.stop(); } catch (Exception ignored) {}
            try { recorder.release(); } catch (Exception ignored) {}
            recorder = null;
        }

        if (player != null) {
            try { player.stop(); } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }

        if (rtpSocket != null) {
            try { rtpSocket.close(); } catch (Exception ignored) {}
            rtpSocket = null;
        }
    }

    private void sendSip(String msg) throws Exception {
        if (server == null || server.length() == 0)
            throw new Exception("SIP server is empty");

        if (!running || sipSocket == null || sipSocket.isClosed())
            start();

        InetAddress address = InetAddress.getByName(server);
        byte[] data = msg.getBytes("UTF-8");
        DatagramPacket p = new DatagramPacket(
            data, data.length, address, serverPort
        );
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

        if (x.toLowerCase(Locale.US).startsWith("sip:"))
            return x;

        if (x.indexOf("@") >= 0)
            return "sip:" + x;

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
        Pattern p = Pattern.compile(
            "(?im)^" + Pattern.quote(name) + "\\s*:\\s*(.+)$"
        );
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
        for (int i = 0; i < d.length; i++)
            out.append(String.format(Locale.US, "%02x", d[i] & 0xff));

        return out.toString();
    }

    private String token(int length) {
        String chars = "abcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder s = new StringBuilder(length);

        for (int i = 0; i < length; i++)
            s.append(chars.charAt(random.nextInt(chars.length())));

        return s.toString();
    }

    private String safeMessage(Throwable e) {
        if (e == null) return "Unknown error";
        String m = e.getMessage();
        return (m == null || m.trim().length() == 0)
            ? e.getClass().getSimpleName()
            : m;
    }

    private String discoverLocalIp() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> e =
                java.net.NetworkInterface.getNetworkInterfaces();

            while (e.hasMoreElements()) {
                java.net.NetworkInterface ni = e.nextElement();

                java.util.Enumeration<java.net.InetAddress> a =
                    ni.getInetAddresses();

                while (a.hasMoreElements()) {
                    InetAddress ip = a.nextElement();

                    if (!ip.isLoopbackAddress() &&
                        ip.getHostAddress().indexOf(':') < 0) {
                        return ip.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}

        return "0.0.0.0";
    }

    private void pcm16ToPcmu(byte[] pcm, int n, byte[] out) {
        int samples = Math.min(n / 2, out.length);

        for (int i = 0; i < samples; i++) {
            int lo = pcm[i * 2] & 0xff;
            int hi = pcm[i * 2 + 1];
            short s = (short) ((hi << 8) | lo);
            out[i] = linearToUlaw(s);
        }

        for (int i = samples; i < out.length; i++)
            out[i] = (byte) 0xFF;
    }

    private void pcMuToPcm16(byte[] packet, int off, byte[] out) {
        int samples = Math.min(out.length / 2, packet.length - off);

        for (int i = 0; i < samples; i++) {
            short s = ulawToLinear(packet[off + i]);

            out[i * 2] = (byte) (s & 0xff);
            out[i * 2 + 1] = (byte) ((s >> 8) & 0xff);
        }
    }

    private byte linearToUlaw(short pcmVal) {
        int sign = pcmVal < 0 ? 0x80 : 0;
        int v = pcmVal < 0 ? -pcmVal : pcmVal;

        if (v > 32635) v = 32635;

        v += 132;

        int exp = 7;
        for (int mask = 0x4000;
             (v & mask) == 0 && exp > 0;
             mask >>= 1) {
            exp--;
        }

        int mant = (v >> (exp + 3)) & 0x0f;

        return (byte) ~(sign | (exp << 4) | mant);
    }

    private short ulawToLinear(byte u) {
        int x = (~u) & 0xff;
        int sign = x & 0x80;
        int exp = (x >> 4) & 7;
        int mant = x & 15;

        int v = ((mant << 3) + 132) << exp;
        v -= 132;

        return (short) (sign != 0 ? -v : v);
    }
}