package deskmentor;

import deskmentor.Wire.Channel;
import deskmentor.Wire.Kind;
import deskmentor.Wire.Packet;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.EOFException;
import java.io.IOException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Pengujian otomatis Bagian 1 (TCP Socket dan Pengelolaan Sesi):
 * mencakup matriks TCP01-TCP09 serta validasi input, handshake, batas koneksi,
 * penanganan kesalahan, dan pencegahan kebocoran resource socket.
 */
public final class TcpSessionTest {
    private static final int TIMEOUT_MS = 4_000;
    private static byte[] imgRed;
    private static byte[] imgBlue;

    public static void main(String[] args) throws Exception {
        imgRed = Capture.jpeg(solidImage(32, 32, Color.RED));
        imgBlue = Capture.jpeg(solidImage(32, 32, Color.BLUE));

        run("TCP01_create_join_valid", TcpSessionTest::testTcp01CreateAndValidJoin);
        run("TCP02_invalid_join_then_valid", TcpSessionTest::testTcp02InvalidJoinThenValid);
        run("TCP03_concurrent_dual_join_and_third_client", TcpSessionTest::testTcp03ConcurrentDualJoinAndThirdClient);
        run("TCP04_mentor_leave_and_rejoin", TcpSessionTest::testTcp04MentorLeaveAndRejoin);
        run("TCP05_owner_leave_session_ended_and_old_code_rejected", TcpSessionTest::testTcp05OwnerLeaveAndOldCodeRejected);
        run("TCP06_parallel_sessions_isolation", TcpSessionTest::testTcp06ParallelSessionsIsolation);
        run("TCP07_stop_then_rejoin_and_replay_policy", TcpSessionTest::testTcp07StopThenRejoinAndReplayPolicy);
        run("TCP08_abrupt_disconnect_and_invalid_handshake", TcpSessionTest::testTcp08AbruptDisconnectAndInvalidHandshake);
        run("TCP09_stale_mark_wrong_role_and_spoofed_control", TcpSessionTest::testTcp09StaleMarkWrongRoleAndSpoofedControl);
        run("HARDENING01_input_validation_and_zero_socket_leak", TcpSessionTest::testInputValidationAndZeroSocketLeak);
        run("HARDENING02_connection_failures_and_error_messages", TcpSessionTest::testConnectionFailureAndErrorMessages);
        run("HARDENING03_double_receive_guard_and_graceful_close", TcpSessionTest::testDoubleReceiveGuardAndGracefulClose);
        run("HARDENING04_worker_pool_saturation_clear_error", TcpSessionTest::testWorkerPoolSaturationReturnsClearError);
        run("HARDENING05_pointer_burst_coalescing_regression", TcpSessionTest::testPointerBurstCoalescingRegression);
        run("HARDENING06_server_lifecycle_logging", TcpSessionTest::testServerLifecycleLogging);

        System.out.println("TcpSessionTest passed (15/15)");
    }

    @FunctionalInterface
    private interface TestCase {
        void run() throws Exception;
    }

    private static void run(String name, TestCase testCase) throws Exception {
        testCase.run();
        System.out.println("[PASS] " + name);
    }

    private static RelayServer startServer() throws IOException {
        return startServer(null);
    }

    private static RelayServer startServer(Consumer<String> logger) throws IOException {
        RelayServer server = new RelayServer(InetAddress.getByName("127.0.0.1"), 0, logger);
        DeskMentor.daemon("test-relay-server", () -> {
            try {
                server.serve();
            } catch (IOException ignored) { }
        }).start();
        return server;
    }

    private static void testTcp01CreateAndValidJoin() throws Exception {
        try (RelayServer server = startServer();
             TestPeer owner = TestPeer.connect(server.port(), "");
             // Uji normalisasi kode: spasi dan huruf kecil tetap diterima secara konsisten.
             TestPeer mentor = TestPeer.connect(server.port(), " " + owner.link.code.toLowerCase(Locale.ROOT) + " ")) {
            check(RelayServer.isValidSessionCode(owner.link.code), "kode sesi 6 karakter valid");
            check(owner.link.owner && !mentor.link.owner, "peran owner dan mentor sesuai");
            check(owner.link.code.equals(mentor.link.code), "kode sesi sama di kedua sisi");
            check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "owner menerima PEER_JOINED");

            owner.link.send(Packet.frame(1, imgRed));
            Packet frame = mentor.await(p -> p.kind() == Kind.FRAME && p.frame() == 1);
            check(frame != null && frame.image().length == imgRed.length, "mentor menerima FRAME 1");

            mentor.link.send(Packet.mark(Kind.MARK, 1, 0.5f, 0.5f));
            Packet mark = owner.await(p -> p.kind() == Kind.MARK && p.frame() == 1);
            check(mark != null, "owner menerima MARK pada frame aktif");

            owner.link.send(Packet.text(Kind.CHAT, "halo-mentor"));
            mentor.link.send(Packet.text(Kind.CHAT, "halo-owner"));
            check(mentor.await(p -> p.kind() == Kind.CHAT && p.text().equals("halo-mentor")) != null, "chat owner tiba");
            check(owner.await(p -> p.kind() == Kind.CHAT && p.text().equals("halo-owner")) != null, "chat mentor tiba");
        }
    }

    private static void testTcp02InvalidJoinThenValid() throws Exception {
        try (RelayServer server = startServer();
             TestPeer owner = TestPeer.connect(server.port(), "")) {
            // 1. Kode valid secara format tetapi tidak terdaftar.
            try (ClientLink ignored = ClientLink.connect("127.0.0.1", server.port(), "ZZZZZZ")) {
                throw new AssertionError("Kode tidak ditemukan harus ditolak.");
            } catch (IOException expected) {
                check(expected.getMessage() != null && expected.getMessage().contains("tidak ditemukan"),
                        "pesan kode tidak ditemukan jelas: " + expected.getMessage());
            }

            // 2. Kirim kode dengan format rusak langsung ke server melalui socket mentah.
            try (Socket raw = new Socket("127.0.0.1", server.port())) {
                raw.setSoTimeout(TIMEOUT_MS);
                Channel channel = new Channel(raw);
                channel.send(Packet.text(Kind.JOIN, "AB!@"));
                Packet reply = channel.read();
                check(reply.kind() == Kind.ERROR && reply.text().contains("Format kode sesi"),
                        "server menolak format kode tidak valid dengan ERROR jelas: " + reply);
            }

            // 3. Sesi sah tetap dapat digunakan setelah percobaan gagal.
            try (TestPeer mentor = TestPeer.connect(server.port(), owner.link.code)) {
                check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "sesi sah tetap bisa digabung");
            }
        }
    }

    private static void testTcp03ConcurrentDualJoinAndThirdClient() throws Exception {
        try (RelayServer server = startServer()) {
            for (int round = 0; round < 10; round++) {
                try (TestPeer owner = TestPeer.connect(server.port(), "")) {
                    CountDownLatch ready = new CountDownLatch(2);
                    CountDownLatch go = new CountDownLatch(1);
                    AtomicInteger accepted = new AtomicInteger();
                    AtomicInteger rejected = new AtomicInteger();
                    AtomicReference<TestPeer> winner = new AtomicReference<>();

                    Runnable racer = () -> {
                        ready.countDown();
                        try {
                            go.await();
                            TestPeer peer = TestPeer.connect(server.port(), owner.link.code);
                            accepted.incrementAndGet();
                            winner.set(peer);
                        } catch (IOException expected) {
                            rejected.incrementAndGet();
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                    };
                    Thread t1 = new Thread(racer, "join-race-1");
                    Thread t2 = new Thread(racer, "join-race-2");
                    t1.start();
                    t2.start();
                    check(ready.await(TIMEOUT_MS, TimeUnit.MILLISECONDS), "kedua thread siap");
                    go.countDown();
                    t1.join(TIMEOUT_MS);
                    t2.join(TIMEOUT_MS);

                    check(accepted.get() == 1 && rejected.get() == 1,
                            "ronde " + round + " harus 1 diterima dan 1 ditolak");
                    check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "owner menerima PEER_JOINED");

                    // Klien ketiga mencoba bergabung saat slot penuh.
                    try (ClientLink ignored = ClientLink.connect("127.0.0.1", server.port(), owner.link.code)) {
                        throw new AssertionError("Klien ketiga harus ditolak.");
                    } catch (IOException expected) {
                        check(expected.getMessage() != null && expected.getMessage().contains("pendamping"),
                                "pesan penolakan klien ketiga jelas: " + expected.getMessage());
                    }

                    // Pastikan pasangan sah tidak terganggu dan tidak menerima PEER_LEFT palsu.
                    String msg = "masih-aktif-" + round;
                    try (TestPeer validMentor = winner.get()) {
                        owner.link.send(Packet.text(Kind.CHAT, msg));
                        check(validMentor.await(p -> p.kind() == Kind.CHAT && p.text().equals(msg)) != null,
                                "pasangan sah masih dapat chat");
                        check(!owner.has(p -> p.kind() == Kind.PEER_LEFT),
                                "penolakan klien lain tidak memicu PEER_LEFT");
                    }
                }
            }
        }
    }

    private static void testTcp04MentorLeaveAndRejoin() throws Exception {
        try (RelayServer server = startServer();
             TestPeer owner = TestPeer.connect(server.port(), "")) {
            String code = owner.link.code;
            for (int cycle = 1; cycle <= 2; cycle++) {
                try (TestPeer mentor = TestPeer.connect(server.port(), code)) {
                    check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "siklus " + cycle + " PEER_JOINED");
                    String msg = "rejoin-ok-" + cycle;
                    mentor.link.send(Packet.text(Kind.CHAT, msg));
                    check(owner.await(p -> p.kind() == Kind.CHAT && p.text().equals(msg)) != null,
                            "chat siklus " + cycle + " diterima");
                }
                check(owner.await(p -> p.kind() == Kind.PEER_LEFT) != null, "siklus " + cycle + " PEER_LEFT");
            }
        }
    }

    private static void testTcp05OwnerLeaveAndOldCodeRejected() throws Exception {
        try (RelayServer server = startServer()) {
            for (int round = 0; round < 10; round++) {
                TestPeer owner = TestPeer.connect(server.port(), "");
                String code = owner.link.code;
                try (TestPeer mentor = TestPeer.connect(server.port(), code)) {
                    check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "pasangan terbentuk");
                    owner.close();
                    check(mentor.await(p -> p.kind() == Kind.SESSION_ENDED) != null,
                            "ronde " + round + " mentor menerima SESSION_ENDED");
                    check(mentor.awaitEnd(), "ronde " + round + " koneksi mentor berakhir");
                }

                try (ClientLink ignored = ClientLink.connect("127.0.0.1", server.port(), code)) {
                    throw new AssertionError("Kode lama harus ditolak setelah pengguna keluar.");
                } catch (IOException expected) {
                    check(expected.getMessage() != null
                                    && (expected.getMessage().contains("tidak ditemukan")
                                    || expected.getMessage().contains("berakhir")),
                            "pesan kode lama jelas: " + expected.getMessage());
                }
            }
            check(awaitCondition(() -> server.activeSessionCount() == 0 && server.activeClientCount() == 0),
                    "tidak ada sesi atau socket bocor setelah seluruh sesi berakhir");
        }
    }

    private static void testTcp06ParallelSessionsIsolation() throws Exception {
        try (RelayServer server = startServer();
             TestPeer ownerA = TestPeer.connect(server.port(), "");
             TestPeer mentorA = TestPeer.connect(server.port(), ownerA.link.code);
             TestPeer ownerB = TestPeer.connect(server.port(), "");
             TestPeer mentorB = TestPeer.connect(server.port(), ownerB.link.code)) {
            check(ownerA.await(p -> p.kind() == Kind.PEER_JOINED) != null, "A terhubung");
            check(ownerB.await(p -> p.kind() == Kind.PEER_JOINED) != null, "B terhubung");
            check(server.activeSessionCount() == 2, "tercatat tepat 2 sesi aktif");

            ownerA.link.send(Packet.frame(1, imgRed));
            ownerB.link.send(Packet.frame(1, imgBlue));
            ownerA.link.send(Packet.text(Kind.CHAT, "pesan-sesi-A"));
            ownerB.link.send(Packet.text(Kind.CHAT, "pesan-sesi-B"));

            Packet frameA = mentorA.await(p -> p.kind() == Kind.FRAME);
            Packet frameB = mentorB.await(p -> p.kind() == Kind.FRAME);
            check(frameA != null && frameA.image().length == imgRed.length, "mentor A menerima gambar A");
            check(frameB != null && frameB.image().length == imgBlue.length, "mentor B menerima gambar B");
            check(mentorA.await(p -> p.kind() == Kind.CHAT && p.text().equals("pesan-sesi-A")) != null, "chat A");
            check(mentorB.await(p -> p.kind() == Kind.CHAT && p.text().equals("pesan-sesi-B")) != null, "chat B");

            mentorA.link.send(Packet.mark(Kind.MARK, 1, 0.2f, 0.2f));
            mentorB.link.send(Packet.mark(Kind.MARK, 1, 0.8f, 0.8f));
            Packet markA = ownerA.await(p -> p.kind() == Kind.MARK);
            Packet markB = ownerB.await(p -> p.kind() == Kind.MARK);
            check(markA != null && Math.abs(markA.x() - 0.2f) < 0.01f, "tanda A ke owner A");
            check(markB != null && Math.abs(markB.x() - 0.8f) < 0.01f, "tanda B ke owner B");

            check(!mentorA.has(p -> p.kind() == Kind.CHAT && p.text().equals("pesan-sesi-B")), "tidak bocor B->A");
            check(!mentorB.has(p -> p.kind() == Kind.CHAT && p.text().equals("pesan-sesi-A")), "tidak bocor A->B");
        }
    }

    private static void testTcp07StopThenRejoinAndReplayPolicy() throws Exception {
        try (RelayServer server = startServer();
             TestPeer owner = TestPeer.connect(server.port(), "")) {
            // Bagian 1: FRAME -> STOP -> mentor1 keluar -> mentor2 masuk => gambar sebelum STOP tidak dikirim ulang.
            try (TestPeer mentor1 = TestPeer.connect(server.port(), owner.link.code)) {
                check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "m1 masuk");
                owner.link.send(Packet.frame(1, imgRed));
                check(mentor1.await(p -> p.kind() == Kind.FRAME && p.frame() == 1) != null, "m1 terima frame 1");
                owner.link.send(Packet.signal(Kind.STOP));
                check(mentor1.await(p -> p.kind() == Kind.STOP) != null, "m1 terima STOP");
            }
            check(owner.await(p -> p.kind() == Kind.PEER_LEFT) != null, "m1 keluar");

            try (TestPeer mentor2 = TestPeer.connect(server.port(), owner.link.code)) {
                check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "m2 masuk");
                owner.link.send(Packet.text(Kind.CHAT, "cek-setelah-stop"));
                check(mentor2.await(p -> p.kind() == Kind.CHAT && p.text().equals("cek-setelah-stop")) != null,
                        "m2 terima chat");
                check(!mentor2.has(p -> p.kind() == Kind.FRAME),
                        "gambar sebelum STOP tidak boleh dikirim ulang ke pendamping baru");

                // Bagian 2: Kebijakan sementara tetap mengirim ulang frame aktif saat belum STOP.
                owner.link.send(Packet.frame(2, imgBlue));
                check(mentor2.await(p -> p.kind() == Kind.FRAME && p.frame() == 2) != null, "m2 terima frame 2");
            }
            check(owner.await(p -> p.kind() == Kind.PEER_LEFT) != null, "m2 keluar");

            try (TestPeer mentor3 = TestPeer.connect(server.port(), owner.link.code)) {
                check(mentor3.await(p -> p.kind() == Kind.FRAME && p.frame() == 2) != null,
                        "kebijakan sementara: frame aktif tanpa STOP tetap dikirim ulang saat rejoin");
            }
        }
    }

    private static void testTcp08AbruptDisconnectAndInvalidHandshake() throws Exception {
        try (RelayServer server = startServer()) {
            // 1. Klien terhubung lalu putus mendadak sebelum mengirim handshake.
            try (Socket abrupt = new Socket("127.0.0.1", server.port())) {
                // Langsung tutup.
            }

            // 2. Klien mengirim paket awal selain CREATE/JOIN -> server mengirim ERROR eksplisit.
            try (Socket wrongHello = new Socket("127.0.0.1", server.port())) {
                wrongHello.setSoTimeout(TIMEOUT_MS);
                Channel channel = new Channel(wrongHello);
                channel.send(Packet.text(Kind.CHAT, "tanpa-handshake"));
                Packet reply = channel.read();
                check(reply.kind() == Kind.ERROR && reply.text().contains("Handshake tidak valid"),
                        "server balas ERROR untuk handshake tidak valid: " + reply);
            }

            // 3. Klien mengirim tag byte rusak (255).
            try (Socket corrupt = new Socket("127.0.0.1", server.port())) {
                corrupt.getOutputStream().write(255);
                corrupt.getOutputStream().flush();
            }

            check(awaitCondition(() -> server.activeClientCount() == 0 && server.activeSessionCount() == 0),
                    "resource server bersih setelah klien rusak");

            // 4. Server tetap menerima sesi baru secara normal.
            try (TestPeer owner = TestPeer.connect(server.port(), "");
                 TestPeer mentor = TestPeer.connect(server.port(), owner.link.code)) {
                check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "server tetap sehat");
            }
        }

        // 5. Uji sisi klien terhadap server palsu yang membalas paket non-READY atau kode READY rusak.
        try (ServerSocket fakeServer = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            DeskMentor.daemon("fake-handshake-server", () -> {
                try {
                    // Koneksi 1: kirim CHAT sebagai balasan handshake.
                    try (Socket s1 = fakeServer.accept(); Channel ch1 = new Channel(s1)) {
                        ch1.read();
                        ch1.send(Packet.text(Kind.CHAT, "bukan-ready"));
                    }
                    // Koneksi 2: kirim READY dengan kode tidak valid.
                    try (Socket s2 = fakeServer.accept(); Channel ch2 = new Channel(s2)) {
                        ch2.read();
                        ch2.send(Packet.text(Kind.READY, "BAD"));
                    }
                    // Koneksi 3: kirim READY dengan kode tidak cocok terhadap JOIN.
                    try (Socket s3 = fakeServer.accept(); Channel ch3 = new Channel(s3)) {
                        ch3.read();
                        ch3.send(Packet.text(Kind.READY, "ZZZZZZ"));
                    }
                    // Koneksi 4: langsung tutup tanpa balasan (EOF).
                    try (Socket s4 = fakeServer.accept()) {
                        // Tutup segera.
                    }
                } catch (IOException ignored) { }
            }).start();

            try (ClientLink ignored = ClientLink.connect("127.0.0.1", fakeServer.getLocalPort(), "")) {
                throw new AssertionError("Balasan CHAT harus ditolak.");
            } catch (IOException expected) {
                check(expected.getMessage().contains("handshake"), "balasan bukan READY ditolak: " + expected.getMessage());
            }

            try (ClientLink ignored = ClientLink.connect("127.0.0.1", fakeServer.getLocalPort(), "")) {
                throw new AssertionError("Kode READY rusak harus ditolak.");
            } catch (IOException expected) {
                check(expected.getMessage().contains("tidak valid"), "kode READY rusak ditolak: " + expected.getMessage());
            }

            try (ClientLink ignored = ClientLink.connect("127.0.0.1", fakeServer.getLocalPort(), "ABCDEF")) {
                throw new AssertionError("Kode READY tidak cocok harus ditolak.");
            } catch (IOException expected) {
                check(expected.getMessage().contains("tidak cocok"), "kode READY beda ditolak: " + expected.getMessage());
            }

            try (ClientLink ignored = ClientLink.connect("127.0.0.1", fakeServer.getLocalPort(), "")) {
                throw new AssertionError("EOF handshake harus gagal.");
            } catch (IOException expected) {
                String friendly = ClientLink.describeError(expected);
                check(friendly.contains("handshake") || friendly.contains("terputus"),
                        "pesan EOF handshake informatif: " + friendly);
            }
        }
    }

    private static void testTcp09StaleMarkWrongRoleAndSpoofedControl() throws Exception {
        try (RelayServer server = startServer();
             TestPeer owner = TestPeer.connect(server.port(), "");
             TestPeer mentor = TestPeer.connect(server.port(), owner.link.code)) {
            check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "terhubung");

            owner.link.send(Packet.frame(1, imgRed));
            check(mentor.await(p -> p.kind() == Kind.FRAME && p.frame() == 1) != null, "frame 1");
            owner.link.send(Packet.frame(2, imgBlue));
            check(mentor.await(p -> p.kind() == Kind.FRAME && p.frame() == 2) != null, "frame 2");

            // Paket tidak sah dari mentor: MARK lama, FRAME, STOP, dan sinyal kontrol palsu.
            mentor.link.send(Packet.mark(Kind.MARK, 1, 0.1f, 0.1f));
            mentor.link.send(Packet.frame(99, imgRed));
            mentor.link.send(Packet.signal(Kind.STOP));
            mentor.link.send(Packet.signal(Kind.SESSION_ENDED));
            mentor.link.send(Packet.signal(Kind.PEER_LEFT));
            mentor.link.send(Packet.signal(Kind.PEER_JOINED));
            mentor.link.send(Packet.text(Kind.READY, "HACKED"));
            mentor.link.send(Packet.text(Kind.CHAT, "batas-mentor"));

            check(owner.await(p -> p.kind() == Kind.CHAT && p.text().equals("batas-mentor")) != null, "batas mentor");
            check(!owner.has(p -> p.kind() == Kind.MARK && p.frame() == 1), "MARK lama ditolak");
            check(!owner.has(p -> p.kind() == Kind.FRAME), "FRAME dari mentor ditolak");
            check(!owner.has(p -> p.kind() == Kind.STOP), "STOP dari mentor ditolak");
            check(!owner.has(p -> p.kind() == Kind.SESSION_ENDED), "SESSION_ENDED palsu dari mentor ditolak");
            check(!owner.has(p -> p.kind() == Kind.PEER_LEFT), "PEER_LEFT palsu dari mentor ditolak");
            check(!owner.has(p -> p.kind() == Kind.READY), "READY palsu ditolak");

            // Paket tidak sah dari owner: POINTER, MARK, dan sinyal kontrol palsu.
            owner.link.send(Packet.mark(Kind.POINTER, 2, 0.5f, 0.5f));
            owner.link.send(Packet.mark(Kind.MARK, 2, 0.5f, 0.5f));
            owner.link.send(Packet.signal(Kind.SESSION_ENDED));
            owner.link.send(Packet.text(Kind.ERROR, "palsu"));
            owner.link.send(Packet.text(Kind.CHAT, "batas-owner"));

            check(mentor.await(p -> p.kind() == Kind.CHAT && p.text().equals("batas-owner")) != null, "batas owner");
            check(!mentor.has(p -> p.kind() == Kind.POINTER), "POINTER dari owner ditolak");
            check(!mentor.has(p -> p.kind() == Kind.MARK), "MARK dari owner ditolak");
            check(!mentor.has(p -> p.kind() == Kind.SESSION_ENDED), "SESSION_ENDED palsu dari owner ditolak");
            check(!mentor.has(p -> p.kind() == Kind.ERROR), "ERROR palsu dari owner ditolak");
        }
    }

    private static void testInputValidationAndZeroSocketLeak() throws Exception {
        try (RelayServer server = startServer()) {
            int port = server.port();

            expectIllegalArg(() -> ClientLink.connect(null, port, ""), "host null");
            expectIllegalArg(() -> ClientLink.connect("   ", port, ""), "host kosong");
            expectIllegalArg(() -> ClientLink.connect("127.0.0.1", 0, ""), "port 0");
            expectIllegalArg(() -> ClientLink.connect("127.0.0.1", -5, ""), "port negatif");
            expectIllegalArg(() -> ClientLink.connect("127.0.0.1", 65_536, ""), "port > 65535");
            expectIllegalArg(() -> ClientLink.connect("127.0.0.1", port, null), "kode null");
            expectIllegalArg(() -> ClientLink.connect("127.0.0.1", port, "   "), "kode spasi saja");
            expectIllegalArg(() -> ClientLink.connect("127.0.0.1", port, "ABC"), "kode < 6 karakter");
            expectIllegalArg(() -> ClientLink.connect("127.0.0.1", port, "ABC!@#"), "kode karakter ilegal");

            // Seluruh validasi harus gagal sebelum membuka koneksi TCP ke server.
            check(server.activeClientCount() == 0 && server.activeSessionCount() == 0,
                    "validasi gagal tidak boleh membuka atau membocorkan socket ke server");
        }

        // Validasi DeskMentor.parsePort dan konstruktor RelayServer.
        check(DeskMentor.parsePort(" 5050 ") == 5050, "parsePort valid dengan spasi");
        expectIllegalArg(() -> DeskMentor.parsePort(null), "parsePort null");
        expectIllegalArg(() -> DeskMentor.parsePort(""), "parsePort kosong");
        expectIllegalArg(() -> DeskMentor.parsePort("abc"), "parsePort non-angka");
        expectIllegalArg(() -> DeskMentor.parsePort("0"), "parsePort 0");
        expectIllegalArg(() -> DeskMentor.parsePort("70000"), "parsePort > 65535");

        expectIllegalArg(() -> new RelayServer(null, 0), "RelayServer alamat null");
        expectIllegalArg(() -> new RelayServer(InetAddress.getByName("127.0.0.1"), -1), "RelayServer port negatif");
        expectIllegalArg(() -> new RelayServer(InetAddress.getByName("127.0.0.1"), 70_000), "RelayServer port > 65535");
    }

    private static void testConnectionFailureAndErrorMessages() throws Exception {
        // Cari port yang tidak sedang didengarkan.
        int closedPort;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            closedPort = probe.getLocalPort();
        }
        try (ClientLink ignored = ClientLink.connect("127.0.0.1", closedPort, "")) {
            throw new AssertionError("Koneksi ke port tertutup harus gagal.");
        } catch (IOException expected) {
            String message = ClientLink.describeError(expected);
            check(message.contains("tidak dapat dijangkau") || message.contains("terputus"),
                    "pesan koneksi ditolak informatif: " + message);
        }

        // Uji pemetaan pesan kesalahan jaringan bahasa Indonesia.
        check(ClientLink.describeError(new ConnectException("Connection refused")).contains("tidak dapat dijangkau"),
                "pesan ConnectException");
        check(ClientLink.describeError(new UnknownHostException("bad.host")).contains("tidak dikenali"),
                "pesan UnknownHostException");
        check(ClientLink.describeError(new BindException("Address already in use")).contains("sudah digunakan"),
                "pesan BindException");
        check(ClientLink.describeError(new SocketTimeoutException("Connect timed out")).contains("Waktu tunggu koneksi"),
                "pesan connect timeout");
        check(ClientLink.describeError(new SocketTimeoutException("Read timed out")).contains("handshake tepat waktu"),
                "pesan read timeout");
        check(ClientLink.describeError(new EOFException()).contains("sebelum handshake selesai"),
                "pesan EOFException");
        check(ClientLink.describeError(new SocketException("Connection reset")).contains("terputus"),
                "pesan SocketException");
        check(ClientLink.describeError(new IOException("Kode sesi tidak ditemukan.")).equals("Kode sesi tidak ditemukan."),
                "pesan ERROR dari server dipertahankan utuh");
    }

    private static void testDoubleReceiveGuardAndGracefulClose() throws Exception {
        RelayServer server = new RelayServer(InetAddress.getByName("127.0.0.1"), 0);
        AtomicReference<Throwable> serveError = new AtomicReference<>();
        CountDownLatch serveStopped = new CountDownLatch(1);
        DeskMentor.daemon("graceful-serve", () -> {
            try {
                server.serve();
            } catch (Throwable error) {
                serveError.set(error);
            } finally {
                serveStopped.countDown();
            }
        }).start();

        ClientLink link = ClientLink.connect("127.0.0.1", server.port(), "");
        try {
            boolean nullRejected = false;
            try {
                link.receive(null, () -> { });
            } catch (NullPointerException expected) {
                nullRejected = true;
            }
            check(nullRejected, "receive menolak callback null");

            CountDownLatch ended = new CountDownLatch(1);
            link.receive(packet -> { }, ended::countDown);

            boolean secondRejected = false;
            try {
                link.receive(packet -> { }, () -> { });
            } catch (IllegalStateException expected) {
                secondRejected = true;
            }
            check(secondRejected, "pemanggilan receive kedua ditolak agar stream tidak rusak");

            // Penutupan server secara sengaja harus menghentikan serve() bersih tanpa exception.
            server.close();
            server.close(); // Idempoten.
            check(serveStopped.await(TIMEOUT_MS, TimeUnit.MILLISECONDS), "loop serve() berhenti bersih");
            check(serveError.get() == null, "serve() tidak melempar SocketException saat shutdown sengaja: " + serveError.get());
            check(ended.await(TIMEOUT_MS, TimeUnit.MILLISECONDS), "klien mendeteksi penutupan server");
            check(server.activeSessionCount() == 0 && server.activeClientCount() == 0, "state server kosong pasca close");
        } finally {
            link.close();
            link.close(); // Idempoten.
            server.close();
        }
    }

    private static void testWorkerPoolSaturationReturnsClearError() throws Exception {
        try (RelayServer server = startServer()) {
            List<TestPeer> peers = new ArrayList<>();
            try {
                for (int i = 0; i < RelayServer.MAX_CLIENTS; i++) {
                    peers.add(TestPeer.connect(server.port(), ""));
                }
                check(server.activeClientCount() == RelayServer.MAX_CLIENTS, "pool terisi penuh 16 klien");

                for (int attempt = 0; attempt < 3; attempt++) {
                    try (ClientLink ignored = ClientLink.connect("127.0.0.1", server.port(), "")) {
                        throw new AssertionError("Klien ke-17 harus ditolak saat server penuh.");
                    } catch (IOException expected) {
                        check(expected.getMessage() != null && expected.getMessage().contains("penuh"),
                                "percobaan " + attempt + " klien ke-17 harus mendapat ERROR penuh, dapat: " + expected);
                    }
                }
            } finally {
                for (TestPeer peer : peers) {
                    peer.close();
                }
            }

            check(awaitCondition(() -> server.activeClientCount() == 0 && server.activeSessionCount() == 0),
                    "semua 16 slot dibersihkan setelah klien ditutup");

            // Setelah slot kosong, sesi baru harus kembali diterima.
            try (TestPeer freshOwner = TestPeer.connect(server.port(), "");
                 TestPeer freshMentor = TestPeer.connect(server.port(), freshOwner.link.code)) {
                check(freshOwner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "server pulih setelah saturasi");
            }
        }
    }

    private static void testPointerBurstCoalescingRegression() throws Exception {
        try (RelayServer server = startServer();
             TestPeer owner = TestPeer.connect(server.port(), "");
             TestPeer mentor = TestPeer.connect(server.port(), owner.link.code)) {
            check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "terhubung");
            owner.link.send(Packet.frame(1, imgRed));
            check(mentor.await(p -> p.kind() == Kind.FRAME && p.frame() == 1) != null, "frame 1 tiba");

            for (int i = 0; i < 200; i++) {
                mentor.link.send(Packet.mark(Kind.POINTER, 1, (i % 100) / 100f, 0.5f));
            }
            mentor.link.send(Packet.text(Kind.CHAT, "setelah-burst"));
            check(owner.await(p -> p.kind() == Kind.CHAT && p.text().equals("setelah-burst")) != null,
                    "coalescing antrean Amanta tetap menjaga chat pasca burst 200 pointer");
            check(!owner.ended.get() && !mentor.ended.get(), "koneksi tetap hidup pasca burst pointer");
        }
    }

    private static void testServerLifecycleLogging() throws Exception {
        List<String> logs = Collections.synchronizedList(new ArrayList<>());
        try (RelayServer server = startServer(logs::add);
             TestPeer owner = TestPeer.connect(server.port(), "")) {
            try (TestPeer mentor = TestPeer.connect(server.port(), owner.link.code)) {
                check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "mentor masuk");
            }
            check(owner.await(p -> p.kind() == Kind.PEER_LEFT) != null, "mentor keluar");
            owner.close();
            check(awaitCondition(() -> logs.stream().anyMatch(line -> line.contains("berakhir"))),
                    "log akhir sesi tercatat");
        }
        check(logs.stream().anyMatch(line -> line.contains("dibuat")), "log CREATE tercatat");
        check(logs.stream().anyMatch(line -> line.contains("bergabung")), "log JOIN tercatat");
        check(logs.stream().anyMatch(line -> line.contains("slot dibuka kembali")), "log PEER_LEFT tercatat");
    }

    private static void expectIllegalArg(ThrowingAction action, String description) {
        try {
            action.run();
            throw new AssertionError("Harusnya melempar IllegalArgumentException untuk: " + description);
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage() != null && !expected.getMessage().isBlank(),
                    "pesan IllegalArgumentException tidak kosong untuk: " + description);
        } catch (Exception other) {
            throw new AssertionError("Harusnya IllegalArgumentException untuk " + description + ", malah: " + other);
        }
    }

    @FunctionalInterface
    private interface ThrowingAction {
        void run() throws Exception;
    }

    private static boolean awaitCondition(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(20);
        }
        return condition.getAsBoolean();
    }

    private static BufferedImage solidImage(int width, int height, Color color) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(color);
            graphics.fillRect(0, 0, width, height);
        } finally {
            graphics.dispose();
        }
        return image;
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class TestPeer implements AutoCloseable {
        final ClientLink link;
        final BlockingQueue<Packet> queue = new LinkedBlockingQueue<>();
        final List<Packet> history = new ArrayList<>();
        final AtomicBoolean ended = new AtomicBoolean();
        final CountDownLatch endLatch = new CountDownLatch(1);

        private TestPeer(ClientLink link) {
            this.link = link;
            link.receive(packet -> {
                synchronized (history) {
                    history.add(packet);
                }
                queue.add(packet);
            }, () -> {
                ended.set(true);
                endLatch.countDown();
            });
        }

        static TestPeer connect(int port, String code) throws IOException {
            return new TestPeer(ClientLink.connect("127.0.0.1", port, code));
        }

        Packet await(Predicate<Packet> matcher) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
            while (true) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return null;
                }
                Packet next = queue.poll(remaining, TimeUnit.NANOSECONDS);
                if (next == null) {
                    return null;
                }
                if (matcher.test(next)) {
                    return next;
                }
            }
        }

        boolean awaitEnd() throws InterruptedException {
            return endLatch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        }

        boolean has(Predicate<Packet> matcher) {
            synchronized (history) {
                return history.stream().anyMatch(matcher);
            }
        }

        @Override
        public void close() {
            link.close();
        }
    }
}
