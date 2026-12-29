package vn.networkadmin.client.infrastructure.screenshare;

import vn.networkadmin.client.application.screenshare.ScreenFrameSender;
import vn.networkadmin.client.application.screenshare.ScreenFrameSenderFactory;
import vn.networkadmin.protocol.screenshare.ScreenFramePacket;
import vn.networkadmin.protocol.screenshare.UdpScreenFrames;
import java.io.IOException;
import java.net.*;
import javax.crypto.spec.SecretKeySpec;

/** UDP image channel. Authorization/key exchange remain on the existing pinned TLS control channel. */
public final class UdpScreenFrameSenderFactory implements ScreenFrameSenderFactory {
    @Override public ScreenFrameSender connect(String host, int port, String requestId, String clientId,
                                                String sessionId, String token) throws IOException {
        return new Sender(host, port, requestId, UdpScreenFrames.key(token));
    }
    private static final class Sender implements ScreenFrameSender {
        private final DatagramSocket socket;
        private final String requestId;
        private final SecretKeySpec key;
        private long lastSequence = -1;
        Sender(String host, int port, String requestId, SecretKeySpec key) throws IOException {
            this.requestId = requestId;
            this.key = key;
            socket = new DatagramSocket();
            try { socket.connect(InetAddress.getByName(host), port); }
            catch (IOException | RuntimeException e) { socket.close(); throw e; }
        }
        @Override public boolean requiresPeriodicFullFrame() { return true; }
        @Override public synchronized void send(ScreenFramePacket frame) throws IOException {
            if (frame.sequence() <= lastSequence) throw new IOException("UDP nonce reuse prevented");
            lastSequence = frame.sequence();
            byte[] bytes = UdpScreenFrames.serialize(frame);
            for (int i = 0; i < UdpScreenFrames.chunks(bytes.length); i++) {
                byte[] packet = UdpScreenFrames.seal(requestId, frame.sequence(), i, bytes, key);
                socket.send(new DatagramPacket(packet, packet.length));
            }
        }
        @Override public void close() { socket.close(); }
    }
}
