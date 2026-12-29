package vn.networkadmin.admin.infrastructure.screenshare;

import vn.networkadmin.admin.application.screenshare.ScreenFrameDataEvents;
import vn.networkadmin.admin.application.screenshare.ScreenFrameDataPort;
import vn.networkadmin.protocol.screenshare.UdpScreenFrames;
import vn.networkadmin.protocol.screenshare.ScreenFramePacket;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.*;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** UDP receiver, one bounded in-flight image per consented share. */
public final class UdpScreenFrameDataServer implements ScreenFrameDataPort {
    private final InetAddress bind;
    private final int configuredPort;
    private final ScreenFrameDataEvents events;
    private final ConcurrentHashMap<String, Share> shares = new ConcurrentHashMap<>();
    private volatile DatagramSocket socket;
    private volatile boolean closed;
    public UdpScreenFrameDataServer(InetAddress bind, int port, ScreenFrameDataEvents events) {
        this.bind = Objects.requireNonNull(bind); configuredPort = port; this.events = Objects.requireNonNull(events);
    }
    @Override public synchronized int start() throws IOException {
        if (closed) throw new IllegalStateException("UDP server closed");
        if (socket != null) return socket.getLocalPort();
        DatagramSocket s = new DatagramSocket(null);
        try { s.setReceiveBufferSize(4 * 1024 * 1024); s.bind(new InetSocketAddress(bind, configuredPort)); }
        catch (IOException | RuntimeException e) { s.close(); throw e; }
        socket = s;
        Thread.ofVirtual().name("udp-screen-receiver").start(() -> receive(s));
        return s.getLocalPort();
    }
    @Override public int port() { DatagramSocket s = socket; return s == null ? configuredPort : s.getLocalPort(); }
    @Override public synchronized void authorize(String requestId, String clientId, String sessionId, String token) {
        if (closed) throw new IllegalStateException("UDP server closed");
        shares.putIfAbsent(requestId, new Share(new Identity(requestId, clientId, sessionId), UdpScreenFrames.key(token)));
    }
    @Override public synchronized void revoke(String requestId) { shares.remove(requestId); }
    private void receive(DatagramSocket s) {
        byte[] buffer = new byte[UdpScreenFrames.MAX_DATAGRAM + 1];
        while (!closed && !s.isClosed()) {
            DatagramPacket datagram = new DatagramPacket(buffer, buffer.length);
            try {
                s.receive(datagram);
                byte[] packet = Arrays.copyOf(buffer, datagram.getLength());
                UdpScreenFrames.Header h = UdpScreenFrames.header(packet);
                Share share = shares.get(h.requestId());
                if (share == null || h.sequence() <= share.processed) continue;
                // Authenticate before allocating a potentially large assembly.
                byte[] fragment = UdpScreenFrames.open(packet, h, share.key);
                if (share.assembly == null || h.sequence() > share.assembly.sequence())
                    share.assembly = new UdpScreenFrames.Assembly(h);
                if (h.sequence() != share.assembly.sequence() || !share.assembly.add(h, fragment)) continue;
                ScreenFramePacket frame = share.assembly.frame();
                share.assembly = null;
                share.processed = frame.sequence();
                // A lost delta invalidates the chain. Wait for a periodic full frame.
                if (!frame.fullFrame() && frame.sequence() != share.applied + 1) continue;
                if (share.applied < 0 && !frame.fullFrame()) continue;
                if (shares.get(h.requestId()) != share) continue;
                share.applied = frame.sequence();
                events.publish(new ScreenFrameDataEvents.FrameReceived(share.identity, frame));
            } catch (IOException | RuntimeException ignored) {
                // Malformed, incomplete, stale, or unauthenticated datagrams are discarded.
            }
        }
    }
    @Override public synchronized void close() {
        closed = true; shares.clear();
        if (socket != null) socket.close();
    }
    private static final class Share {
        final Identity identity;
        final SecretKeySpec key;
        long processed = -1, applied = -1;
        UdpScreenFrames.Assembly assembly;
        Share(Identity identity, SecretKeySpec key) { this.identity = identity; this.key = key; }
    }
}
