package vn.networkadmin.admin.infrastructure.screenshare;

import org.junit.jupiter.api.Test;
import vn.networkadmin.admin.application.screenshare.ScreenFrameDataEvents;
import vn.networkadmin.client.infrastructure.screenshare.UdpScreenFrameSenderFactory;
import vn.networkadmin.protocol.screenshare.ScreenFramePacket;
import vn.networkadmin.protocol.screenshare.UdpScreenFrames;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class UdpScreenFrameDataServerIntegrationTest {
    private static final String ID = "request-one";
    private static final String KEY = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);

    @Test void authenticatedUdpFramesRecoverAfterLossAndRevokeStopsReceiving() throws Exception {
        byte[] jpeg = jpeg();
        assertTrue(jpeg.length > UdpScreenFrames.CHUNK);
        LocalScreenFrameDataEvents events = new LocalScreenFrameDataEvents();
        BlockingQueue<ScreenFrameDataEvents.FrameReceived> received = new LinkedBlockingQueue<>();
        events.subscribe(e -> { if (e instanceof ScreenFrameDataEvents.FrameReceived frame) received.add(frame); });
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        try (UdpScreenFrameDataServer server = new UdpScreenFrameDataServer(loopback, 0, events);
             DatagramSocket raw = new DatagramSocket()) {
            int port = server.start();
            try (var sender = new UdpScreenFrameSenderFactory().connect("127.0.0.1", port, ID, "client", "session", KEY)) {
                server.authorize(ID, "client", "session", KEY);
                sender.send(frame(0, true, jpeg));
                var first = received.poll(3, TimeUnit.SECONDS);
                assertNotNull(first);
                assertArrayEquals(jpeg, first.frame().jpeg());
                assertEquals("session", first.identity().sessionId());
                // Frame 1 deliberately loses one fragment; subsequent delta cannot be applied.
                send(raw, loopback, port, frame(1, false, jpeg), true, false);
                send(raw, loopback, port, frame(2, false, jpeg), false, false);
                assertNull(received.poll(300, TimeUnit.MILLISECONDS));
                // Tampering cannot yield an authenticated full frame.
                send(raw, loopback, port, frame(3, true, jpeg), false, true);
                assertNull(received.poll(300, TimeUnit.MILLISECONDS));
                // Reversed fragment order is accepted within a single frame.
                send(raw, loopback, port, frame(4, true, jpeg), false, false);
                var recovered = received.poll(3, TimeUnit.SECONDS);
                assertNotNull(recovered);
                assertEquals(4, recovered.frame().sequence());
                assertArrayEquals(jpeg, recovered.frame().jpeg());
                send(raw, loopback, port, frame(5, false, jpeg), false, false);
                var delta = received.poll(3, TimeUnit.SECONDS);
                assertNotNull(delta);
                assertEquals(5, delta.frame().sequence());
                server.revoke(ID);
                send(raw, loopback, port, frame(6, true, jpeg), false, false);
                assertNull(received.poll(300, TimeUnit.MILLISECONDS));
            }
        }
    }
    private static ScreenFramePacket frame(long sequence, boolean full, byte[] jpeg) {
        return new ScreenFramePacket(sequence, full, 0, 0, 128, 128, jpeg);
    }
    private static byte[] jpeg() throws Exception {
        BufferedImage image = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
        Random r = new Random(7);
        for (int y = 0; y < image.getHeight(); y++)
            for (int x = 0; x < image.getWidth(); x++) image.setRGB(x,y,r.nextInt());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "jpeg", out));
        return out.toByteArray();
    }
    private static void send(DatagramSocket socket, InetAddress host, int port, ScreenFramePacket frame,
                             boolean loseFragment, boolean tamper) throws Exception {
        byte[] bytes = UdpScreenFrames.serialize(frame);
        for (int i = UdpScreenFrames.chunks(bytes.length) - 1; i >= 0; i--) {
            if (loseFragment && i == 0) continue;
            byte[] packet = UdpScreenFrames.seal(ID, frame.sequence(), i, bytes, UdpScreenFrames.key(KEY));
            assertTrue(packet.length <= UdpScreenFrames.MAX_DATAGRAM);
            if (tamper && i == 0) packet[packet.length - 1] ^= 1;
            socket.send(new DatagramPacket(packet, packet.length, host, port));
        }
    }
}
