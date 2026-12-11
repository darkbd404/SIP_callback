package com.example;

import android.media.AudioRecord;
import android.media.AudioTrack;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Random;

// [ServerMode] Represents a single SIP call dialog / media leg (supports 2+ simultaneous legs)
public class CallLeg {

    public enum State {
        IDLE, CALLING, RINGING, CONNECTED, ENDING, ENDED
    }

    public final String legId;
    public volatile String callId;
    public volatile String localTag;
    public volatile String remoteTag;
    public volatile int cseq = 1;
    public volatile boolean isOutgoing;
    public volatile boolean isServerLeg;

    public volatile String remoteNumber = "";
    public volatile String remoteTargetUri = "";
    public volatile String remoteContact = "";
    public volatile String dialogFrom = "";
    public volatile String dialogTo = "";

    // Incoming INVITE transaction headers (used for 180/200/486/487)
    public volatile String incomingInviteMsg;
    public volatile String incomingVia;
    public volatile String incomingFrom;
    public volatile String incomingTo;
    public volatile String incomingCSeq;

    // SDP & RTP media parameters
    public volatile String remoteRtpIp;
    public volatile int remoteRtpPort = -1;
    public volatile InetAddress latchedRemoteAddr;
    public volatile int latchedRemotePort = -1;
    public volatile int localRtpPort = -1;
    public volatile int negotiatedPayloadType = AudioCodecUtil.PT_PCMU;
    public volatile int telephoneEventPt = 101;

    public volatile State state = State.IDLE;
    public volatile boolean muted = false;
    public volatile boolean speaker = false;

    // RTP socket & threads
    public volatile DatagramSocket rtpSocket;
    public volatile Thread rtpSendThread;
    public volatile Thread rtpReceiveThread;
    public volatile Thread keepAliveThread;
    public volatile AudioRecord recorder;
    public volatile AudioTrack player;

    // Outgoing RTP stream counters (for continuous stream rewriting & IVR prompts)
    public final Object txLock = new Object();
    public int outSeq = 0;
    public long outTimestamp = 0;
    public final long outSsrc;
    public volatile long lastTxTimeMs = 0L;

    // RFC 2833 DTMF deduplication per RTP timestamp
    public long lastDtmfTimestamp = -1L;
    public int lastDtmfEvent = -1;
    public boolean dtmfTimestampReported = false;

    // Server Mode bridge & IVR state
    public volatile CallLeg bridgePeer = null;
    public volatile boolean passThroughDtmf = false;
    public volatile boolean promptPlaying = false;
    public volatile Thread promptThread = null;

    public CallLeg(String legId, String callId, String localTag, boolean isOutgoing, boolean isServerLeg) {
        this.legId = legId;
        this.callId = callId;
        this.localTag = localTag;
        this.isOutgoing = isOutgoing;
        this.isServerLeg = isServerLeg;
        this.outSsrc = Math.abs(new Random().nextInt()) + 1L;
    }

    public synchronized void sendRtpPacket(byte[] packet, int length) throws Exception {
        DatagramSocket sock = rtpSocket;
        if (sock == null || sock.isClosed()) return;
        InetAddress addr = latchedRemoteAddr;
        int port = latchedRemotePort;
        if (addr == null && remoteRtpIp != null && remoteRtpIp.length() > 0) {
            addr = InetAddress.getByName(remoteRtpIp);
            port = remoteRtpPort;
            latchedRemoteAddr = addr;
            latchedRemotePort = port;
        }
        if (addr == null || port <= 0) return;
        sock.send(new DatagramPacket(packet, length, addr, port));
        lastTxTimeMs = System.currentTimeMillis();
    }

    public void writeRtpHeader(byte[] packet, int payloadType, int seq, long timestamp, long ssrc, boolean marker) {
        packet[0] = (byte) 0x80;
        packet[1] = (byte) ((marker ? 0x80 : 0x00) | (payloadType & 0x7f));
        packet[2] = (byte) ((seq >> 8) & 0xff);
        packet[3] = (byte) (seq & 0xff);
        packet[4] = (byte) ((timestamp >> 24) & 0xff);
        packet[5] = (byte) ((timestamp >> 16) & 0xff);
        packet[6] = (byte) ((timestamp >> 8) & 0xff);
        packet[7] = (byte) (timestamp & 0xff);
        packet[8] = (byte) ((ssrc >> 24) & 0xff);
        packet[9] = (byte) ((ssrc >> 16) & 0xff);
        packet[10] = (byte) ((ssrc >> 8) & 0xff);
        packet[11] = (byte) (ssrc & 0xff);
    }

    public void stopMedia() {
        promptPlaying = false;
        Thread pt = promptThread;
        if (pt != null) {
            pt.interrupt();
            promptThread = null;
        }
        bridgePeer = null;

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
}
