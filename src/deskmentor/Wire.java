package deskmentor;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;

final class Wire {
    static final int MAX_IMAGE_BYTES = 1_600_000;
    static final int MAX_TEXT = 600;

    enum Kind {
        CREATE, JOIN, READY, ERROR, PEER_JOINED, PEER_LEFT, SESSION_ENDED,
        FRAME, POINTER, MARK, CHAT, STOP
    }

    record Packet(Kind kind, String text, int frame, float x, float y, byte[] image) {
        static Packet signal(Kind kind) {
            return new Packet(kind, "", 0, 0, 0, null);
        }

        static Packet text(Kind kind, String text) {
            return new Packet(kind, text, 0, 0, 0, null);
        }

        static Packet frame(int frame, byte[] image) {
            return new Packet(Kind.FRAME, "", frame, 0, 0, image);
        }

        static Packet mark(Kind kind, int frame, float x, float y) {
            return new Packet(kind, "", frame, x, y, null);
        }
    }

    static final class Channel implements AutoCloseable {
        private static final Kind[] KINDS = Kind.values();
        private final Socket socket;
        private final DataInputStream in;
        private final DataOutputStream out;

        Channel(Socket socket) throws IOException {
            this.socket = socket;
            socket.setTcpNoDelay(true);
            in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
        }

        Packet read() throws IOException {
            int tag = in.readUnsignedByte();
            if (tag >= KINDS.length) {
                throw new IOException("Jenis pesan tidak dikenal.");
            }
            Kind kind = KINDS[tag];
            return switch (kind) {
                case JOIN, READY, ERROR, CHAT -> {
                    String text = in.readUTF();
                    if (text.length() > MAX_TEXT) {
                        throw new IOException("Pesan terlalu panjang.");
                    }
                    yield Packet.text(kind, text);
                }
                case FRAME -> {
                    int frame = in.readInt();
                    int size = in.readInt();
                    if (frame <= 0 || size <= 0 || size > MAX_IMAGE_BYTES) {
                        throw new IOException("Ukuran atau nomor gambar tidak valid.");
                    }
                    byte[] bytes = new byte[size];
                    in.readFully(bytes);
                    yield Packet.frame(frame, bytes);
                }
                case POINTER, MARK -> {
                    int frame = in.readInt();
                    float x = in.readFloat();
                    float y = in.readFloat();
                    if (frame <= 0 || !unit(x) || !unit(y)) {
                        throw new IOException("Posisi penunjuk tidak valid.");
                    }
                    yield Packet.mark(kind, frame, x, y);
                }
                default -> Packet.signal(kind);
            };
        }

        synchronized void send(Packet packet) throws IOException {
            out.writeByte(packet.kind().ordinal());
            switch (packet.kind()) {
                case JOIN, READY, ERROR, CHAT -> out.writeUTF(packet.text());
                case FRAME -> {
                    out.writeInt(packet.frame());
                    out.writeInt(packet.image().length);
                    out.write(packet.image());
                }
                case POINTER, MARK -> {
                    out.writeInt(packet.frame());
                    out.writeFloat(packet.x());
                    out.writeFloat(packet.y());
                }
                default -> { }
            }
            out.flush();
        }

        private static boolean unit(float value) {
            return value >= 0 && value <= 1;
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
