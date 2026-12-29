package vn.networkadmin.protocol.screenshare;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.BitSet;

/** Small datagrams, per-share AES-GCM key sent only over the consented TLS control channel. */
public final class UdpScreenFrames {
    private static final int MAGIC = 0x4E415355; // NASU
    public static final int CHUNK = 1024;
    public static final int MAX_DATAGRAM = 1200;
    public static final int MAX_FRAME = 4 * 1024 * 1024;
    private UdpScreenFrames() {}
    public static SecretKeySpec key(String token) {
        byte[] bytes = Base64.getUrlDecoder().decode(token);
        if (bytes.length != 32) throw new IllegalArgumentException("Invalid UDP screen key");
        return new SecretKeySpec(bytes, "AES");
    }
    public record Header(String requestId, long sequence, int index, int total, int headerSize) {}
    public static Header header(byte[] packet) throws IOException {
        if (packet.length < 38 || packet.length > MAX_DATAGRAM) throw new IOException("Invalid datagram length");
        ByteBuffer b = ByteBuffer.wrap(packet);
        if (b.getInt() != MAGIC) throw new IOException("Invalid magic");
        int n = Byte.toUnsignedInt(b.get());
        if (n < 1 || n > 64 || b.remaining() < n + 16 + 16) throw new IOException("Invalid request ID");
        byte[] id = new byte[n]; b.get(id);
        long sequence = b.getLong();
        int index = b.getInt(), total = b.getInt();
        if (sequence < 0 || total < ScreenFrameProtocol.HEADER_BYTES || total > MAX_FRAME
                || index < 0 || index >= chunks(total)) throw new IOException("Invalid fragment");
        int expected = Math.min(CHUNK, total - index * CHUNK);
        if (b.remaining() != expected + 16) throw new IOException("Invalid fragment size");
        return new Header(new String(id, StandardCharsets.US_ASCII), sequence, index, total, b.position());
    }
    public static int chunks(int total) { return (total + CHUNK - 1) / CHUNK; }
    public static byte[] serialize(ScreenFramePacket frame) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ScreenFrameProtocol.writeFrame(out, frame);
        byte[] bytes = out.toByteArray();
        if (bytes.length > MAX_FRAME) throw new IOException("UDP screen frame exceeds 4 MiB");
        return bytes;
    }
    public static byte[] seal(String requestId, long sequence, int index, byte[] frame, SecretKeySpec key) throws IOException {
        byte[] id = requestId.getBytes(StandardCharsets.US_ASCII);
        if (id.length < 1 || id.length > 64 || sequence < 0 || frame.length > MAX_FRAME
                || index < 0 || index >= chunks(frame.length)) throw new IOException("Invalid screen fragment");
        byte[] header = ByteBuffer.allocate(5 + id.length + 16).putInt(MAGIC).put((byte)id.length)
                .put(id).putLong(sequence).putInt(index).putInt(frame.length).array();
        int offset = index * CHUNK;
        byte[] clear = Arrays.copyOfRange(frame, offset, Math.min(offset + CHUNK, frame.length));
        byte[] cipher = crypt(Cipher.ENCRYPT_MODE, key, sequence, index, header, clear);
        return ByteBuffer.allocate(header.length + cipher.length).put(header).put(cipher).array();
    }
    public static byte[] open(byte[] packet, Header h, SecretKeySpec key) throws IOException {
        return crypt(Cipher.DECRYPT_MODE, key, h.sequence, h.index,
                Arrays.copyOf(packet, h.headerSize), Arrays.copyOfRange(packet, h.headerSize, packet.length));
    }
    private static byte[] crypt(int mode, SecretKeySpec key, long sequence, int index,
                                byte[] header, byte[] input) throws IOException {
        try {
            // Unique per share key: the sender must never reuse a frame sequence.
            byte[] nonce = ByteBuffer.allocate(12).putLong(sequence).putInt(index).array();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(header);
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) { throw new IOException("Screen datagram authentication failed", e); }
    }
    /** Only one in-flight frame per share; newer frames replace incomplete older ones. */
    public static final class Assembly {
        private final long sequence;
        private final byte[] bytes;
        private final BitSet received = new BitSet();
        public Assembly(Header h) { sequence = h.sequence; bytes = new byte[h.total]; }
        public long sequence() { return sequence; }
        public boolean add(Header h, byte[] fragment) {
            if (h.sequence != sequence || h.total != bytes.length || received.get(h.index)) return false;
            int offset = h.index * CHUNK;
            if (fragment.length != Math.min(CHUNK, bytes.length - offset)) return false;
            System.arraycopy(fragment, 0, bytes, offset, fragment.length);
            received.set(h.index);
            return received.cardinality() == chunks(bytes.length);
        }
        public ScreenFramePacket frame() throws IOException {
            if (received.cardinality() != chunks(bytes.length)) throw new IOException("Incomplete frame");
            ByteArrayInputStream input = new ByteArrayInputStream(bytes);
            ScreenFramePacket packet = ScreenFrameProtocol.readFrame(input);
            if (packet == null || packet.sequence() != sequence || input.available() != 0)
                throw new IOException("Invalid reassembled frame");
            return packet;
        }
    }
}
