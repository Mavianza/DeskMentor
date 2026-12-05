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

    static final int MAX_HTML_BYTES = 8 * 1024 * 1024;

    enum Kind {
        CREATE, JOIN, READY, ERROR, PEER_JOINED, PEER_LEFT, SESSION_ENDED,
        FRAME, POINTER, MARK, CHAT, STOP,
        NEXT_SCREEN, REVIEW, TUTORIAL_HTML, TUTORIAL_RECEIVED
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

        // Gunakan ID unik setiap kali mengirim, termasuk saat mencoba ulang.
        static Packet tutorial(byte[] html) {
            if (html == null || html.length == 0 || html.length > MAX_HTML_BYTES)
                throw new IllegalArgumentException("Ukuran tutorial harus 1 byte sampai 8 MiB.");
            return new Packet(Kind.TUTORIAL_HTML, java.util.UUID.randomUUID().toString(),
                    0, 0, 0, html.clone());
        }

        byte[] htmlBytes() {
            if (kind != Kind.TUTORIAL_HTML) throw new IllegalStateException("Bukan tutorial.");
            return image.clone();
        }

        Packet receipt() {
            if (kind != Kind.TUTORIAL_HTML) throw new IllegalStateException("Bukan tutorial.");
            return text(Kind.TUTORIAL_RECEIVED, text);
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
                case TUTORIAL_RECEIVED, TUTORIAL_HTML -> {
                    String id = in.readUTF();
                    if (!validId(id)) throw new IOException("ID transfer tidak valid.");
                    if (kind == Kind.TUTORIAL_RECEIVED) yield Packet.text(kind, id);
                    int size = in.readInt();
                    if (size <= 0 || size > MAX_HTML_BYTES) throw new IOException("Ukuran tutorial tidak valid.");
                    byte[] bytes = new byte[size];
                    in.readFully(bytes);
                    yield new Packet(kind, id, 0, 0, 0, bytes);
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
            if ((packet.kind() == Kind.TUTORIAL_RECEIVED || packet.kind() == Kind.TUTORIAL_HTML)
                    && !validId(packet.text())) throw new IOException("ID transfer tidak valid.");
            if (packet.kind() == Kind.TUTORIAL_HTML && (packet.image() == null
                    || packet.image().length == 0 || packet.image().length > MAX_HTML_BYTES))
                throw new IOException("Ukuran tutorial tidak valid.");
            out.writeByte(packet.kind().ordinal());
            switch (packet.kind()) {
                case TUTORIAL_HTML -> {
                    out.writeUTF(packet.text());
                    out.writeInt(packet.image().length);
                    out.write(packet.image());
                }
                case JOIN, READY, ERROR, CHAT, TUTORIAL_RECEIVED -> out.writeUTF(packet.text());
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

        private static boolean validId(String id) {
            return id != null && id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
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
