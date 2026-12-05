package deskmentor;

import deskmentor.Wire.Channel;
import deskmentor.Wire.Kind;
import deskmentor.Wire.Packet;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/**
 * Pengujian otomatis Stream I/O dan Data Stream (Wire & Capture)
 * untuk seluruh paket lama dan paket baru alur Opsi 2.
 */
public final class StreamWireTest {
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();

    public static void main(String[] args) throws Exception {
        run("STREAM01_enum_ordinal_compatibility", StreamWireTest::testEnumOrdinals);
        run("STREAM02_text_and_unicode_messages", StreamWireTest::testTextAndUnicodeMessages);
        run("STREAM03_jpeg_encode_transfer_decode", StreamWireTest::testJpegRoundTrip);
        run("STREAM04_pointer_and_mark_coordinates", StreamWireTest::testPointerAndMark);
        run("STREAM05_next_screen_and_review_signals", StreamWireTest::testNextScreenAndReview);
        run("STREAM06_tutorial_html_and_receipt", StreamWireTest::testTutorialHtmlAndReceipt);
        run("STREAM07_min_and_max_boundaries", StreamWireTest::testMinAndMaxBoundaries);
        run("STREAM08_over_limit_and_invalid_rejected", StreamWireTest::testOverLimitAndInvalidData);
        run("STREAM09_mid_transfer_disconnect_eof", StreamWireTest::testMidTransferDisconnect);
        run("STREAM10_single_persistent_stream_reuse", StreamWireTest::testPersistentStreamReuse);
        run("STREAM11_capture_validation", StreamWireTest::testCaptureValidation);
        System.out.println("StreamWireTest passed (11/11)");
    }

    @FunctionalInterface
    private interface TestCase {
        void run() throws Exception;
    }

    private static void run(String name, TestCase testCase) throws Exception {
        testCase.run();
        System.out.println("[PASS] " + name);
    }

    // Pasangan socket TCP loopback untuk menguji Channel secara langsung.
    private static final class LoopbackPair implements AutoCloseable {
        final ServerSocket server;
        final Socket clientSocket;
        final Socket serverSocket;
        final Channel writer;
        final Channel reader;

        LoopbackPair() throws IOException {
            server = new ServerSocket(0, 1, LOOPBACK);
            clientSocket = new Socket(LOOPBACK, server.getLocalPort());
            serverSocket = server.accept();
            clientSocket.setSoTimeout(5_000);
            serverSocket.setSoTimeout(5_000);
            writer = new Channel(clientSocket);
            reader = new Channel(serverSocket);
        }

        @Override
        public void close() throws IOException {
            try {
                writer.close();
            } finally {
                try {
                    reader.close();
                } finally {
                    server.close();
                }
            }
        }
    }

    private static void testEnumOrdinals() {
        // Urutan ordinal harus persis sama dengan kontrak TCP terbaru agar server dan klien saling mengerti.
        Kind[] expected = {
                Kind.CREATE, Kind.JOIN, Kind.READY, Kind.ERROR, Kind.PEER_JOINED,
                Kind.PEER_LEFT, Kind.SESSION_ENDED, Kind.FRAME, Kind.POINTER, Kind.MARK,
                Kind.CHAT, Kind.STOP, Kind.NEXT_SCREEN, Kind.REVIEW,
                Kind.TUTORIAL_HTML, Kind.TUTORIAL_RECEIVED
        };
        check(Arrays.equals(Kind.values(), expected), "urutan enum Wire.Kind harus sesuai kontrak TCP");
    }

    private static void testTextAndUnicodeMessages() throws Exception {
        try (LoopbackPair pair = new LoopbackPair()) {
            String unicode = "Halo Pendamping! Langkah 1 ✓ → klik tombol «Simpan» 🎉 日本語";
            pair.writer.send(Packet.text(Kind.JOIN, "AB34CD"));
            pair.writer.send(Packet.text(Kind.READY, "AB34CD"));
            pair.writer.send(Packet.text(Kind.ERROR, "Kode tidak ditemukan."));
            pair.writer.send(Packet.text(Kind.CHAT, unicode));

            Packet join = pair.reader.read();
            Packet ready = pair.reader.read();
            Packet err = pair.reader.read();
            Packet chat = pair.reader.read();

            check(join.kind() == Kind.JOIN && join.text().equals("AB34CD"), "JOIN utuh");
            check(ready.kind() == Kind.READY && ready.text().equals("AB34CD"), "READY utuh");
            check(err.kind() == Kind.ERROR && err.text().equals("Kode tidak ditemukan."), "ERROR utuh");
            check(chat.kind() == Kind.CHAT && chat.text().equals(unicode), "CHAT Unicode utuh");
        }
    }

    private static void testJpegRoundTrip() throws Exception {
        BufferedImage source = Capture.audioExample(true);
        BufferedImage scaled = Capture.forWire(source);
        byte[] jpeg = Capture.jpeg(scaled);
        check(jpeg.length > 0 && jpeg.length <= Wire.MAX_IMAGE_BYTES, "ukuran JPEG dalam batas");

        try (LoopbackPair pair = new LoopbackPair()) {
            pair.writer.send(Packet.frame(7, jpeg));
            Packet received = pair.reader.read();
            check(received.kind() == Kind.FRAME && received.frame() == 7, "nomor frame utuh");
            check(Arrays.equals(received.image(), jpeg), "byte JPEG utuh");

            BufferedImage decoded = Capture.decode(received.image());
            check(decoded.getWidth() == scaled.getWidth() && decoded.getHeight() == scaled.getHeight(),
                    "dimensi hasil decode sama");
        }
    }

    private static void testPointerAndMark() throws Exception {
        try (LoopbackPair pair = new LoopbackPair()) {
            pair.writer.send(Packet.mark(Kind.POINTER, 3, 0.0f, 1.0f));
            pair.writer.send(Packet.mark(Kind.MARK, 3, 0.25f, 0.75f));

            Packet p = pair.reader.read();
            Packet m = pair.reader.read();
            check(p.kind() == Kind.POINTER && p.frame() == 3 && p.x() == 0.0f && p.y() == 1.0f, "POINTER utuh");
            check(m.kind() == Kind.MARK && m.frame() == 3 && m.x() == 0.25f && m.y() == 0.75f, "MARK utuh");
        }
    }

    private static void testNextScreenAndReview() throws Exception {
        try (LoopbackPair pair = new LoopbackPair()) {
            pair.writer.send(Packet.signal(Kind.CREATE));
            pair.writer.send(Packet.signal(Kind.PEER_JOINED));
            pair.writer.send(Packet.signal(Kind.STOP));
            pair.writer.send(Packet.signal(Kind.NEXT_SCREEN));
            pair.writer.send(Packet.signal(Kind.REVIEW));
            pair.writer.send(Packet.signal(Kind.PEER_LEFT));
            pair.writer.send(Packet.signal(Kind.SESSION_ENDED));

            check(pair.reader.read().kind() == Kind.CREATE, "CREATE");
            check(pair.reader.read().kind() == Kind.PEER_JOINED, "PEER_JOINED");
            check(pair.reader.read().kind() == Kind.STOP, "STOP");
            check(pair.reader.read().kind() == Kind.NEXT_SCREEN, "NEXT_SCREEN");
            check(pair.reader.read().kind() == Kind.REVIEW, "REVIEW");
            check(pair.reader.read().kind() == Kind.PEER_LEFT, "PEER_LEFT");
            check(pair.reader.read().kind() == Kind.SESSION_ENDED, "SESSION_ENDED");
        }
    }

    private static void testTutorialHtmlAndReceipt() throws Exception {
        String htmlDoc = "<!doctype html><html><body><h1>Panduan DeskMentor ✓</h1><p>Langkah: klik → simpan 🎉</p></body></html>";
        byte[] originalBytes = htmlDoc.getBytes(StandardCharsets.UTF_8);
        byte[] mutableCopy = originalBytes.clone();
        Packet sent = Packet.tutorial(mutableCopy);
        // Pastikan Packet.tutorial membuat salinan defensif sehingga perubahan array sumber tidak mengubah paket.
        mutableCopy[0] = 'X';

        try (LoopbackPair pair = new LoopbackPair()) {
            pair.writer.send(sent);
            Packet received = pair.reader.read();
            check(received.kind() == Kind.TUTORIAL_HTML, "jenis paket TUTORIAL_HTML");
            check(received.text().equals(sent.text()), "UUID transfer cocok");
            check(Arrays.equals(received.htmlBytes(), originalBytes), "isi byte HTML Unicode utuh");

            // Uji konfirmasi penerimaan (receipt) kembali ke pengirim.
            Packet receipt = received.receipt();
            check(receipt.kind() == Kind.TUTORIAL_RECEIVED && receipt.text().equals(sent.text()), "receipt cocok");
            pair.reader.send(receipt);
            Packet ack = pair.writer.read();
            check(ack.kind() == Kind.TUTORIAL_RECEIVED && ack.text().equals(sent.text()), "ACK diterima utuh");
        }
    }

    private static void testMinAndMaxBoundaries() throws Exception {
        try (LoopbackPair pair = new LoopbackPair()) {
            // Teks kosong (0) dan tepat batas MAX_TEXT (600).
            String maxText = "a".repeat(Wire.MAX_TEXT);
            pair.writer.send(Packet.text(Kind.CHAT, ""));
            pair.writer.send(Packet.text(Kind.CHAT, maxText));
            check(pair.reader.read().text().isEmpty(), "teks minimum 0 karakter diterima");
            check(pair.reader.read().text().equals(maxText), "teks maksimum 600 karakter diterima");

            // Tutorial ukuran minimum 1 byte.
            byte[] minHtml = new byte[]{60};
            pair.writer.send(Packet.tutorial(minHtml));
            Packet gotMin = pair.reader.read();
            check(Arrays.equals(gotMin.htmlBytes(), minHtml), "HTML minimum 1 byte diterima");

            // Gambar tepat batas MAX_IMAGE_BYTES (1.600.000 byte) dikirim di thread terpisah agar buffer TCP tidak penuh.
            byte[] maxImage = new byte[Wire.MAX_IMAGE_BYTES];
            maxImage[0] = 12;
            maxImage[maxImage.length - 1] = 34;
            sendAsyncAndVerify(pair, Packet.frame(1, maxImage), got ->
                    got.kind() == Kind.FRAME && got.image().length == Wire.MAX_IMAGE_BYTES
                            && got.image()[0] == 12 && got.image()[got.image().length - 1] == 34);

            // Tutorial HTML tepat batas MAX_HTML_BYTES (8 MiB).
            byte[] maxHtml = new byte[Wire.MAX_HTML_BYTES];
            maxHtml[0] = 65;
            maxHtml[maxHtml.length - 1] = 90;
            Packet maxTutorial = Packet.tutorial(maxHtml);
            sendAsyncAndVerify(pair, maxTutorial, got ->
                    got.kind() == Kind.TUTORIAL_HTML && got.text().equals(maxTutorial.text())
                            && got.htmlBytes().length == Wire.MAX_HTML_BYTES
                            && got.htmlBytes()[0] == 65 && got.htmlBytes()[Wire.MAX_HTML_BYTES - 1] == 90);
        }
    }

    private static void testOverLimitAndInvalidData() throws Exception {
        // 1. Validasi factory Packet.tutorial.
        expectIllegalArg(() -> Packet.tutorial(null), "tutorial null");
        expectIllegalArg(() -> Packet.tutorial(new byte[0]), "tutorial 0 byte");
        expectIllegalArg(() -> Packet.tutorial(new byte[Wire.MAX_HTML_BYTES + 1]), "tutorial > 8 MiB");

        // 2. Validasi sebelum menulis di send() — stream harus tetap sehat sesudah penolakan.
        try (LoopbackPair pair = new LoopbackPair()) {
            expectIO(() -> pair.writer.send(null), "kirim paket null");
            expectIO(() -> pair.writer.send(Packet.text(Kind.CHAT, "x".repeat(Wire.MAX_TEXT + 1))), "chat > 600");
            expectIO(() -> pair.writer.send(Packet.text(Kind.CHAT, null)), "chat null");
            expectIO(() -> pair.writer.send(Packet.frame(0, new byte[]{1})), "frame <= 0");
            expectIO(() -> pair.writer.send(Packet.frame(1, new byte[0])), "frame kosong");
            expectIO(() -> pair.writer.send(Packet.frame(1, new byte[Wire.MAX_IMAGE_BYTES + 1])), "frame > 1.6 MB");
            expectIO(() -> pair.writer.send(Packet.mark(Kind.MARK, 1, -0.1f, 0.5f)), "mark x < 0");
            expectIO(() -> pair.writer.send(Packet.mark(Kind.MARK, 1, Float.NaN, 0.5f)), "mark NaN");
            expectIO(() -> pair.writer.send(Packet.text(Kind.TUTORIAL_RECEIVED, "bukan-uuid")), "receipt UUID rusak");
            expectIO(() -> pair.writer.send(new Packet(Kind.TUTORIAL_HTML, "bukan-uuid", 0, 0, 0, new byte[]{1})),
                    "tutorial UUID rusak");
            expectIO(() -> pair.writer.send(new Packet(Kind.TUTORIAL_HTML, UUID.randomUUID().toString(),
                    0, 0, 0, new byte[Wire.MAX_HTML_BYTES + 1])), "tutorial > 8 MiB di send");

            // Karena validasi dilakukan sebelum menulis byte apa pun, paket valid berikutnya tetap terbaca utuh.
            pair.writer.send(Packet.text(Kind.CHAT, "stream-tetap-utuh"));
            Packet after = pair.reader.read();
            check(after.kind() == Kind.CHAT && after.text().equals("stream-tetap-utuh"),
                    "stream tidak rusak setelah penolakan paket ilegal");
        }

        // 3. Validasi sisi read() terhadap header rusak / melebihi batas (sebelum alokasi byte[]).
        verifyReadRejects(out -> out.writeByte(255), "tag tidak dikenal");
        verifyReadRejects(out -> {
            out.writeByte(Kind.CHAT.ordinal());
            out.writeUTF("x".repeat(Wire.MAX_TEXT + 1));
        }, "read CHAT > 600");
        verifyReadRejects(out -> {
            out.writeByte(Kind.FRAME.ordinal());
            out.writeInt(1);
            out.writeInt(Wire.MAX_IMAGE_BYTES + 1);
        }, "read FRAME > 1.6 MB");
        verifyReadRejects(out -> {
            out.writeByte(Kind.TUTORIAL_HTML.ordinal());
            out.writeUTF("uuid-palsu");
            out.writeInt(10);
        }, "read TUTORIAL_HTML UUID palsu");
        verifyReadRejects(out -> {
            out.writeByte(Kind.TUTORIAL_HTML.ordinal());
            out.writeUTF(UUID.randomUUID().toString());
            out.writeInt(Wire.MAX_HTML_BYTES + 1);
        }, "read TUTORIAL_HTML > 8 MiB");
        verifyReadRejects(out -> {
            out.writeByte(Kind.TUTORIAL_HTML.ordinal());
            out.writeUTF(UUID.randomUUID().toString());
            out.writeInt(0);
        }, "read TUTORIAL_HTML ukuran 0");
        verifyReadRejects(out -> {
            out.writeByte(Kind.TUTORIAL_HTML.ordinal());
            out.writeUTF(UUID.randomUUID().toString());
            out.writeInt(-5);
        }, "read TUTORIAL_HTML ukuran negatif");
    }

    private static void testMidTransferDisconnect() throws Exception {
        // Putus koneksi di tengah transfer HTML (header menjanjikan 100 KB, hanya dikirim 50 byte).
        try (ServerSocket server = new ServerSocket(0, 1, LOOPBACK);
             Socket client = new Socket(LOOPBACK, server.getLocalPort());
             Socket accepted = server.accept();
             Channel reader = new Channel(accepted)) {
            accepted.setSoTimeout(3_000);
            DataOutputStream raw = new DataOutputStream(client.getOutputStream());
            raw.writeByte(Kind.TUTORIAL_HTML.ordinal());
            raw.writeUTF(UUID.randomUUID().toString());
            raw.writeInt(100_000);
            raw.write(new byte[50]);
            raw.flush();
            client.close();

            try {
                reader.read();
                throw new AssertionError("Transfer HTML terpotong harus gagal dengan EOFException.");
            } catch (EOFException expected) {
                // Diharapkan: readFully menolak data parsial.
            }
        }

        // Putus koneksi di tengah transfer FRAME JPEG.
        try (ServerSocket server = new ServerSocket(0, 1, LOOPBACK);
             Socket client = new Socket(LOOPBACK, server.getLocalPort());
             Socket accepted = server.accept();
             Channel reader = new Channel(accepted)) {
            accepted.setSoTimeout(3_000);
            DataOutputStream raw = new DataOutputStream(client.getOutputStream());
            raw.writeByte(Kind.FRAME.ordinal());
            raw.writeInt(1);
            raw.writeInt(50_000);
            raw.write(new byte[20]);
            raw.flush();
            client.close();

            try {
                reader.read();
                throw new AssertionError("Transfer FRAME terpotong harus gagal dengan EOFException.");
            } catch (EOFException expected) {
                // Diharapkan.
            }
        }
    }

    private static void testPersistentStreamReuse() throws Exception {
        // Kirim 50 pesan campuran secara berurutan lewat satu Channel tanpa membuka/menutup stream berulang.
        BufferedImage sample = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = sample.createGraphics();
        g.setColor(new Color(0x00523F));
        g.fillRect(0, 0, 64, 48);
        g.dispose();
        byte[] jpeg = Capture.jpeg(sample);

        try (LoopbackPair pair = new LoopbackPair()) {
            for (int i = 1; i <= 10; i++) {
                pair.writer.send(Packet.frame(i, jpeg));
                pair.writer.send(Packet.mark(Kind.POINTER, i, 0.2f, 0.3f));
                pair.writer.send(Packet.mark(Kind.MARK, i, 0.4f, 0.6f));
                pair.writer.send(Packet.text(Kind.CHAT, "pesan-" + i));
                pair.writer.send(Packet.signal(Kind.NEXT_SCREEN));

                check(pair.reader.read().frame() == i, "frame urutan " + i);
                check(pair.reader.read().kind() == Kind.POINTER, "pointer urutan " + i);
                check(pair.reader.read().kind() == Kind.MARK, "mark urutan " + i);
                check(pair.reader.read().text().equals("pesan-" + i), "chat urutan " + i);
                check(pair.reader.read().kind() == Kind.NEXT_SCREEN, "next screen urutan " + i);
            }
        }
    }

    private static void testCaptureValidation() throws Exception {
        expectIO(() -> Capture.jpeg(null), "Capture.jpeg null");
        expectIO(() -> Capture.decode(null), "Capture.decode null");
        expectIO(() -> Capture.decode(new byte[0]), "Capture.decode kosong");
        expectIO(() -> Capture.decode(new byte[]{1, 2, 3, 4}), "Capture.decode byte bukan gambar");
        expectIO(() -> Capture.decode(new byte[Wire.MAX_IMAGE_BYTES + 1]), "Capture.decode > MAX_IMAGE_BYTES");
    }

    @FunctionalInterface
    private interface RawWriter {
        void write(DataOutputStream out) throws IOException;
    }

    private static void verifyReadRejects(RawWriter rawWriter, String label) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, LOOPBACK);
             Socket client = new Socket(LOOPBACK, server.getLocalPort());
             Socket accepted = server.accept();
             Channel reader = new Channel(accepted)) {
            accepted.setSoTimeout(3_000);
            DataOutputStream out = new DataOutputStream(client.getOutputStream());
            rawWriter.write(out);
            out.flush();
            client.shutdownOutput();
            try {
                reader.read();
                throw new AssertionError("Harusnya gagal saat membaca: " + label);
            } catch (IOException expected) {
                // Diharapkan.
            }
        }
    }

    private static void sendAsyncAndVerify(
            LoopbackPair pair, Packet packet, java.util.function.Predicate<Packet> checkPacket) throws Exception {
        final IOException[] sendError = new IOException[1];
        Thread sender = new Thread(() -> {
            try {
                pair.writer.send(packet);
            } catch (IOException e) {
                sendError[0] = e;
            }
        }, "stream-test-sender");
        sender.start();
        Packet received = pair.reader.read();
        sender.join(5_000);
        if (sendError[0] != null) {
            throw sendError[0];
        }
        check(!sender.isAlive(), "thread pengirim selesai");
        check(checkPacket.test(received), "payload besar diterima utuh");
    }

    @FunctionalInterface
    private interface ThrowingIO {
        void run() throws IOException;
    }

    private static void expectIO(ThrowingIO action, String label) {
        try {
            action.run();
            throw new AssertionError("Harusnya melempar IOException untuk: " + label);
        } catch (IOException expected) {
            // Diharapkan.
        }
    }

    private static void expectIllegalArg(Runnable action, String label) {
        try {
            action.run();
            throw new AssertionError("Harusnya melempar IllegalArgumentException untuk: " + label);
        } catch (IllegalArgumentException expected) {
            // Diharapkan.
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
