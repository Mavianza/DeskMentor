package deskmentor;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.util.UUID;

final class Wire {
    static final int MAX_IMAGE_BYTES = 1_600_000;
    static final int MAX_TEXT = 600;
    // Batas maksimum dokumen tutorial HTML final (8 MiB) sesuai kontrak protokol TCP terbaru.
    static final int MAX_HTML_BYTES = 8 * 1024 * 1024;

    // Urutan enum tidak boleh diubah karena pengiriman memakai nilai ordinal (1 byte tag).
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

        // Membuat paket tutorial HTML dengan ID UUID unik setiap pengiriman agar konfirmasi penerimaan akurat.
        static Packet tutorial(byte[] html) {
            if (html == null || html.length == 0 || html.length > MAX_HTML_BYTES) {
                throw new IllegalArgumentException("Ukuran tutorial harus 1 byte sampai 8 MiB.");
            }
            return new Packet(Kind.TUTORIAL_HTML, UUID.randomUUID().toString(),
                    0, 0, 0, html.clone());
        }

        byte[] htmlBytes() {
            if (kind != Kind.TUTORIAL_HTML) {
                throw new IllegalStateException("Bukan tutorial.");
            }
            return image.clone();
        }

        // Membuat paket konfirmasi penerimaan dengan ID transfer yang sama persis dengan tutorial yang diterima.
        Packet receipt() {
            if (kind != Kind.TUTORIAL_HTML) {
                throw new IllegalStateException("Bukan tutorial.");
            }
            return text(Kind.TUTORIAL_RECEIVED, text);
        }

        static Packet mark(Kind kind, int frame, float x, float y) {
            return new Packet(kind, "", frame, x, y, null);
        }
    }

    static final class Channel implements AutoCloseable {
        // Buffer 64 KiB mengurangi frekuensi pemanggilan I/O saat mengirim screenshot JPEG maupun HTML besar (Modul 1).
        private static final int STREAM_BUFFER = 64 * 1024;
        private static final Kind[] KINDS = Kind.values();
        private final Socket socket;
        private final DataInputStream in;
        private final DataOutputStream out;

        Channel(Socket socket) throws IOException {
            this.socket = socket;
            socket.setTcpNoDelay(true);
            // Stream dibuat sekali selama koneksi hidup agar tidak boros membuka/menutup stream tiap pesan.
            in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), STREAM_BUFFER));
            out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), STREAM_BUFFER));
        }

        Packet read() throws IOException {
            // Membaca 1 byte tag untuk menentukan jenis pesan dan format payload berikutnya (Modul 2).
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
                    if (!validId(id)) {
                        throw new IOException("ID transfer tidak valid.");
                    }
                    if (kind == Kind.TUTORIAL_RECEIVED) {
                        yield Packet.text(kind, id);
                    }
                    // Validasi panjang data sebelum mengalokasikan array byte agar aman dari data rusak atau terlalu besar.
                    int size = in.readInt();
                    if (size <= 0 || size > MAX_HTML_BYTES) {
                        throw new IOException("Ukuran tutorial tidak valid.");
                    }
                    byte[] bytes = new byte[size];
                    // readFully menunggu sampai seluruh byte HTML tiba utuh, atau melempar EOFException jika koneksi putus.
                    in.readFully(bytes);
                    yield new Packet(kind, id, 0, 0, 0, bytes);
                }
                case FRAME -> {
                    int frame = in.readInt();
                    int size = in.readInt();
                    // Validasi nomor dan batas ukuran gambar sebelum alokasi memori.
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
            // Validasi dilakukan sebelum menulis byte apa pun agar kesalahan tidak merusak urutan stream TCP.
            validateOutbound(packet);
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
            // Flush dipanggil sekali di akhir satu pesan utuh agar buffer 64 KiB langsung dikirim ke jaringan.
            out.flush();
        }

        private static void validateOutbound(Packet packet) throws IOException {
            if (packet == null || packet.kind() == null) {
                throw new IOException("Paket tidak boleh kosong.");
            }
            switch (packet.kind()) {
                case JOIN, READY, ERROR, CHAT -> {
                    if (packet.text() == null || packet.text().length() > MAX_TEXT) {
                        throw new IOException("Pesan teks tidak valid atau terlalu panjang.");
                    }
                }
                case TUTORIAL_RECEIVED -> {
                    if (!validId(packet.text())) {
                        throw new IOException("ID transfer tidak valid.");
                    }
                }
                case TUTORIAL_HTML -> {
                    if (!validId(packet.text())) {
                        throw new IOException("ID transfer tidak valid.");
                    }
                    if (packet.image() == null || packet.image().length == 0
                            || packet.image().length > MAX_HTML_BYTES) {
                        throw new IOException("Ukuran tutorial tidak valid.");
                    }
                }
                case FRAME -> {
                    if (packet.frame() <= 0 || packet.image() == null || packet.image().length == 0
                            || packet.image().length > MAX_IMAGE_BYTES) {
                        throw new IOException("Ukuran atau nomor gambar tidak valid.");
                    }
                }
                case POINTER, MARK -> {
                    if (packet.frame() <= 0 || !unit(packet.x()) || !unit(packet.y())) {
                        throw new IOException("Posisi penunjuk tidak valid.");
                    }
                }
                default -> { }
            }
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
