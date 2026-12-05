package deskmentor;

import deskmentor.StepSync.ActiveInstruction;
import deskmentor.StepSync.InstructionStatus;
import deskmentor.StepSync.OutcomeStatus;
import deskmentor.Wire.Kind;
import deskmentor.Wire.Packet;

import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

public final class SyncMultithreadingTest {
    private static final int TIMEOUT_SECONDS = 5;

    public static void main(String[] args) throws Exception {
        testSingleActiveAndValidation();
        testRevisionAndStaleRejection();
        testRecordFailureAndRetry();
        testConcurrentConfirmDoneIdempotency();
        testSnapshotPreservedAcrossScreenUpdatesAndStop();
        testDisconnectAndRejoinStates();
        testLiveTcpRelayAndCoalescing();
        testPicturePanelEdtGuards();
        System.out.println("SyncMultithreadingTest passed");
    }

    private static void testSingleActiveAndValidation() {
        StepSync sync = new StepSync();
        BufferedImage frame1 = solidImage(32, 32, Color.RED);

        check(sync.acceptInstruction("s1", 1, 1, null, null, "Klik tombol")
                == InstructionStatus.REJECTED_MISSING_SNAPSHOT, "missing frame must fail");

        check(sync.registerFrame(1, frame1), "register frame 1");
        check(!sync.registerFrame(1, frame1), "duplicate frame id rejected");
        check(!sync.registerFrame(0, frame1), "non-positive frame id rejected");

        check(sync.acceptInstruction("", 1, 1, null, null, "A") == InstructionStatus.REJECTED_INVALID, "blank stepId");
        check(sync.acceptInstruction("s1", 0, 1, null, null, "A") == InstructionStatus.REJECTED_INVALID, "rev < 1");
        check(sync.acceptInstruction("s1", 1, 1, null, null, "  ") == InstructionStatus.REJECTED_INVALID, "blank text");
        check(sync.acceptInstruction("s1", 1, 1, 0.5f, null, "A") == InstructionStatus.REJECTED_INVALID, "partial mark");
        check(sync.acceptInstruction("s1", 1, 1, 1.2f, 0.5f, "A") == InstructionStatus.REJECTED_INVALID, "mark > 1");
        check(sync.acceptInstruction("s1", 1, 1, Float.NaN, 0.5f, "A") == InstructionStatus.REJECTED_INVALID, "NaN mark");

        check(sync.acceptInstruction("s1", 1, 1, null, null, " Langkah pertama ")
                == InstructionStatus.ACCEPTED, "unmarked instruction accepted");
        ActiveInstruction active = sync.activeInstruction();
        check(active != null && active.text().equals("Langkah pertama") && active.x() == null, "active stored");

        check(sync.acceptInstruction("s2", 1, 1, 0.5f, 0.5f, "Lain")
                == InstructionStatus.REJECTED_ACTIVE_EXISTS, "second active instruction rejected");
    }

    private static void testRevisionAndStaleRejection() {
        StepSync sync = new StepSync();
        sync.registerFrame(1, solidImage(32, 32, Color.BLUE));

        check(sync.acceptInstruction("s1", 1, 1, 0.2f, 0.3f, "Klik kiri")
                == InstructionStatus.ACCEPTED, "accept rev 1");
        check(sync.acceptInstruction("s1", 2, 1, 0.2f, 0.3f, "Revisi prematur")
                == InstructionStatus.REJECTED_NOT_NEEDS_REVISION, "revision before not-yet rejected");

        check(sync.markNotYet("s1", 1) == OutcomeStatus.MARKED_NEEDS_REVISION, "mark not yet");
        check(!sync.isRecorded("s1"), "not-yet must not record");
        check(sync.markNotYet("s1", 1) == OutcomeStatus.ALREADY_NEEDS_REVISION, "idempotent not-yet");

        check(sync.acceptInstruction("s1", 1, 1, 0.2f, 0.3f, "Duplikat")
                == InstructionStatus.DUPLICATE_IGNORED, "duplicate rev 1 ignored");
        check(sync.acceptInstruction("s1", 2, 1, 0.6f, 0.4f, "Klik kanan")
                == InstructionStatus.REVISED, "rev 2 accepted");
        check(sync.acceptInstruction("s1", 1, 1, 0.2f, 0.3f, "Stale")
                == InstructionStatus.REJECTED_STALE_REVISION, "stale rev 1 rejected");

        AtomicInteger calls = new AtomicInteger();
        check(sync.confirmDone("s1", 1, inst -> {
            calls.incrementAndGet();
            return true;
        }) == OutcomeStatus.IGNORED_STALE, "stale revision done ignored");
        check(calls.get() == 0, "stale done must not invoke recorder");
    }

    private static void testRecordFailureAndRetry() {
        StepSync sync = new StepSync();
        sync.registerFrame(1, solidImage(24, 24, Color.GREEN));
        check(sync.acceptInstruction("s1", 1, 1, null, null, "Simpan") == InstructionStatus.ACCEPTED, "accepted");

        check(sync.confirmDone("s1", 1, inst -> false) == OutcomeStatus.RECORD_FAILED, "false returns RECORD_FAILED");
        check(sync.activeInstruction() != null && !sync.isRecorded("s1"), "active kept after false");

        check(sync.confirmDone("s1", 1, inst -> {
            throw new IllegalStateException("disk full");
        }) == OutcomeStatus.RECORD_FAILED, "exception returns RECORD_FAILED");
        check(sync.activeInstruction() != null && !sync.isRecorded("s1"), "active kept after exception");

        check(sync.confirmDone("s1", 1, inst -> true) == OutcomeStatus.RECORDED_SEND_DONE, "retry succeeds");
        check(sync.activeInstruction() == null && sync.isRecorded("s1"), "recorded and cleared");
    }

    private static void testConcurrentConfirmDoneIdempotency() throws Exception {
        StepSync sync = new StepSync();
        sync.registerFrame(1, solidImage(20, 20, Color.ORANGE));
        check(sync.acceptInstruction("s-conc", 1, 1, 0.5f, 0.5f, "Klik") == InstructionStatus.ACCEPTED, "accepted");

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger recordCalls = new AtomicInteger();
        AtomicInteger recordedCount = new AtomicInteger();
        AtomicInteger inProgressOrResend = new AtomicInteger();
        List<Throwable> errors = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            Thread worker = new Thread(() -> {
                ready.countDown();
                try {
                    go.await();
                    OutcomeStatus outcome = sync.confirmDone("s-conc", 1, inst -> {
                        recordCalls.incrementAndGet();
                        Thread.sleep(35);
                        return true;
                    });
                    if (outcome == OutcomeStatus.RECORDED_SEND_DONE) {
                        recordedCount.incrementAndGet();
                    } else if (outcome == OutcomeStatus.RECORD_IN_PROGRESS
                            || outcome == OutcomeStatus.ALREADY_RECORDED_RESEND_DONE) {
                        inProgressOrResend.incrementAndGet();
                    } else {
                        synchronized (errors) {
                            errors.add(new AssertionError("Unexpected outcome: " + outcome));
                        }
                    }
                } catch (Throwable error) {
                    synchronized (errors) {
                        errors.add(error);
                    }
                } finally {
                    done.countDown();
                }
            }, "conc-confirm-" + i);
            worker.start();
        }

        check(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "workers ready");
        go.countDown();
        check(done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "workers completed");
        check(errors.isEmpty(), "no worker errors: " + errors);
        check(recordCalls.get() == 1, "recorder invoked exactly once, was " + recordCalls.get());
        check(recordedCount.get() == 1, "exactly one thread recorded, was " + recordedCount.get());
        check(inProgressOrResend.get() == threads - 1, "other threads got in-progress/resend");

        check(sync.confirmDone("s-conc", 1, inst -> {
            recordCalls.incrementAndGet();
            return true;
        }) == OutcomeStatus.ALREADY_RECORDED_RESEND_DONE, "repeat done resends DONE without recording");
        check(recordCalls.get() == 1, "recordCalls still 1 after resend");
        check(sync.acceptInstruction("s-conc", 1, 1, 0.5f, 0.5f, "Ulang")
                == InstructionStatus.REJECTED_ALREADY_DONE, "completed stepId cannot be reopened");
    }

    private static void testSnapshotPreservedAcrossScreenUpdatesAndStop() {
        StepSync sync = new StepSync(16);
        BufferedImage mutableSource = solidImage(16, 16, Color.RED);
        check(sync.registerFrame(1, mutableSource), "register frame 1");
        check(sync.acceptInstruction("s1", 1, 1, 0.5f, 0.5f, "Tandai merah")
                == InstructionStatus.ACCEPTED, "accept frame 1");

        // Mutate original source image to green after frame registration.
        Graphics2D g = mutableSource.createGraphics();
        g.setColor(Color.GREEN);
        g.fillRect(0, 0, 16, 16);
        g.dispose();

        // Push 25 more frames beyond default history (16) and then stop sharing.
        for (int f = 2; f <= 26; f++) {
            check(sync.registerFrame(f, solidImage(16, 16, Color.BLUE)), "register frame " + f);
        }
        sync.clearLiveFrame();

        check(!sync.isCurrentFrame(26), "live frame cleared by STOP");
        ActiveInstruction active = sync.activeInstruction();
        check(active != null && active.frameId() == 1, "active instruction survived STOP");
        int rgb = active.snapshot().getRGB(8, 8) & 0xFFFFFF;
        check(rgb == (Color.RED.getRGB() & 0xFFFFFF), "snapshot remained RED, got " + Integer.toHexString(rgb));
        check(sync.snapshotFor(1) == active.snapshot(), "pinned snapshot still addressable");
    }

    private static void testDisconnectAndRejoinStates() {
        StepSync sync = new StepSync();
        sync.registerFrame(1, solidImage(16, 16, Color.CYAN));
        sync.acceptInstruction("s1", 1, 1, null, null, "Tunggu");

        check(sync.onPeerDisconnected() != null, "active preserved on disconnect");
        ActiveInstruction uncertain = sync.onPeerRejoined(false);
        check(uncertain != null && uncertain.uncertainAfterReconnect(), "marked uncertain after unconfirmed rejoin");
        check(sync.acceptInstruction("s2", 1, 1, null, null, "Lain")
                == InstructionStatus.REJECTED_ACTIVE_EXISTS, "uncertain active not silently overwritten");

        ActiveInstruction confirmed = sync.onPeerRejoined(true);
        check(confirmed != null && !confirmed.uncertainAfterReconnect(), "confirmed clears uncertain flag");

        sync.onPeerDisconnected();
        sync.onPeerRejoined(false);
        sync.clearUncertainActive();
        check(sync.activeInstruction() == null, "explicit clearUncertainActive clears uncertain instruction");
    }

    private static void testLiveTcpRelayAndCoalescing() throws Exception {
        byte[] imgA = Capture.jpeg(solidImage(40, 40, Color.RED));
        byte[] imgB = Capture.jpeg(solidImage(40, 40, Color.BLUE));

        try (RelayServer server = new RelayServer(InetAddress.getByName("127.0.0.1"), 0)) {
            Thread acceptLoop = DeskMentor.daemon("test-relay", () -> {
                try {
                    server.serve();
                } catch (IOException ignored) { }
            });
            acceptLoop.start();

            try (TestPeer owner = TestPeer.connect("127.0.0.1", server.port(), "");
                 TestPeer ownerB = TestPeer.connect("127.0.0.1", server.port(), "");
                 TestPeer mentorB = TestPeer.connect("127.0.0.1", server.port(), ownerB.link.code)) {
                check(ownerB.await(p -> p.kind() == Kind.PEER_JOINED) != null, "session B paired");

                try (TestPeer mentor = TestPeer.connect("127.0.0.1", server.port(), owner.link.code)) {
                    check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "owner saw PEER_JOINED");

                    // 7a: FRAME + MARK sync & stale frame/mark rejection.
                    owner.link.send(Packet.frame(1, imgA));
                    Packet f1 = mentor.await(p -> p.kind() == Kind.FRAME);
                    check(f1 != null && f1.frame() == 1, "mentor received frame 1");

                    mentor.link.send(Packet.mark(Kind.MARK, 1, 0.4f, 0.5f));
                    Packet m1 = owner.await(p -> p.kind() == Kind.MARK);
                    check(m1 != null && m1.frame() == 1, "owner received mark 1");

                    owner.link.send(Packet.frame(2, imgB));
                    Packet f2 = mentor.await(p -> p.kind() == Kind.FRAME && p.frame() == 2);
                    check(f2 != null, "mentor received frame 2");

                    // Stale MARK for frame 1 must be dropped by server; valid MARK for frame 2 arrives cleanly.
                    mentor.link.send(Packet.mark(Kind.MARK, 1, 0.1f, 0.1f));
                    mentor.link.send(Packet.mark(Kind.MARK, 2, 0.7f, 0.8f));
                    Packet nextMark = owner.await(p -> p.kind() == Kind.MARK);
                    check(nextMark != null && nextMark.frame() == 2, "stale mark 1 dropped, mark 2 received");
                    check(!owner.hasMatching(p -> p.kind() == Kind.MARK && p.frame() == 1 && p.x() < 0.2f),
                            "stale mark 1 never reached owner");

                    // Stale out-of-order FRAME 1 after FRAME 2 must be dropped by server; FRAME 3 arrives directly.
                    owner.link.send(Packet.frame(1, imgA));
                    owner.link.send(Packet.frame(3, imgA));
                    Packet nextFrame = mentor.await(p -> p.kind() == Kind.FRAME);
                    check(nextFrame != null && nextFrame.frame() == 3, "stale frame 1 dropped, frame 3 received");

                    // 7b: Chat flows cleanly while background thread streams frames.
                    AtomicBoolean streamError = new AtomicBoolean();
                    Thread frameStreamer = new Thread(() -> {
                        try {
                            for (int id = 4; id <= 13; id++) {
                                owner.link.send(Packet.frame(id, (id % 2 == 0) ? imgB : imgA));
                                Thread.sleep(15);
                            }
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        } catch (Throwable error) {
                            streamError.set(true);
                        }
                    }, "test-frame-streamer");
                    frameStreamer.start();

                    for (int i = 0; i < 5; i++) {
                        owner.link.send(Packet.text(Kind.CHAT, "u-" + i));
                        mentor.link.send(Packet.text(Kind.CHAT, "m-" + i));
                    }
                    for (int i = 0; i < 5; i++) {
                        String expectedMentor = "u-" + i;
                        String expectedOwner = "m-" + i;
                        check(mentor.awaitInHistory(p -> p.kind() == Kind.CHAT && p.text().equals(expectedMentor)) != null,
                                "mentor received " + expectedMentor);
                        check(owner.awaitInHistory(p -> p.kind() == Kind.CHAT && p.text().equals(expectedOwner)) != null,
                                "owner received " + expectedOwner);
                    }
                    frameStreamer.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
                    check(!frameStreamer.isAlive() && !streamError.get(), "frame streamer finished cleanly");
                    check(mentor.awaitInHistory(p -> p.kind() == Kind.FRAME && p.frame() == 13) != null,
                            "mentor received final streamed frame 13");

                    // 7c: Burst 200 POINTER packets + 1 CHAT must coalesce without closing link.
                    for (int i = 0; i < 200; i++) {
                        mentor.link.send(Packet.mark(Kind.POINTER, 13, (i % 100) / 100f, 0.5f));
                    }
                    mentor.link.send(Packet.text(Kind.CHAT, "burst-selesai"));
                    check(owner.await(p -> p.kind() == Kind.CHAT && p.text().equals("burst-selesai")) != null,
                            "pointer burst did not overflow or drop chat");
                    check(!owner.ended.get() && !mentor.ended.get(), "connections remained open after pointer burst");

                    // 7d part 1: Parallel Session B isolation before mentor A disconnects.
                    ownerB.link.send(Packet.frame(1, imgB));
                    ownerB.link.send(Packet.text(Kind.CHAT, "rahasia-B"));
                    owner.link.send(Packet.text(Kind.CHAT, "rahasia-A"));

                    check(mentorB.await(p -> p.kind() == Kind.FRAME && p.frame() == 1) != null, "B got B frame");
                    check(mentorB.await(p -> p.kind() == Kind.CHAT && p.text().equals("rahasia-B")) != null,
                            "B got B chat");
                    check(mentor.awaitInHistory(p -> p.kind() == Kind.CHAT && p.text().equals("rahasia-A")) != null,
                            "A got A chat");
                }

                // 7d part 2: Session A mentor rejoin while Session B stays active.
                check(owner.await(p -> p.kind() == Kind.PEER_LEFT) != null, "owner A saw PEER_LEFT");

                try (TestPeer mentorRejoin = TestPeer.connect("127.0.0.1", server.port(), owner.link.code)) {
                    Packet restored = mentorRejoin.await(p -> p.kind() == Kind.FRAME);
                    check(restored != null && restored.frame() == 13,
                            "rejoined mentor received latest active frame 13 after READY");
                    check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null,
                            "owner A saw PEER_JOINED after mentor rejoin");

                    mentorB.link.send(Packet.text(Kind.CHAT, "masih-hidup-B"));
                    check(ownerB.await(p -> p.kind() == Kind.CHAT && p.text().equals("masih-hidup-B")) != null,
                            "session B unaffected by session A reconnect");
                }
                check(!owner.hasMatching(p -> p.kind() == Kind.CHAT && p.text().contains("-B")),
                        "session A did not leak session B chat");
                check(!ownerB.hasMatching(p -> p.kind() == Kind.CHAT && p.text().contains("-A")),
                        "session B did not leak session A chat");
            }
        }
    }

    private static void testPicturePanelEdtGuards() throws Exception {
        BufferedImage img1 = solidImage(120, 90, Color.RED);
        BufferedImage img2 = solidImage(120, 90, Color.BLUE);
        BufferedImage locked = solidImage(120, 90, Color.GREEN);

        SwingUtilities.invokeAndWait(() -> {
            PicturePanel panel = new PicturePanel(null);
            panel.setSize(400, 300);

            panel.showFrame(2, img2);
            panel.showFrame(1, img1);
            check(panel.currentFrame() == 2 && panel.currentImage() == img2, "PicturePanel ignored frame regression");

            panel.showAnnotation(Packet.mark(Kind.MARK, 1, 0.5f, 0.5f));
            panel.showAnnotation(Packet.mark(Kind.MARK, 2, 0.5f, 0.5f));

            BufferedImage canvas = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
            Graphics2D g1 = canvas.createGraphics();
            panel.paint(g1);
            g1.dispose();

            panel.showLockedSnapshot(locked, 0.5f, 0.5f);
            Graphics2D g2 = canvas.createGraphics();
            panel.paint(g2);
            g2.dispose();

            panel.clearLockedSnapshot();
            Graphics2D g3 = canvas.createGraphics();
            panel.paint(g3);
            g3.dispose();
        });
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
        final BlockingQueue<Packet> received = new LinkedBlockingQueue<>();
        final List<Packet> history = new ArrayList<>();
        final AtomicBoolean ended = new AtomicBoolean();

        private TestPeer(ClientLink link) {
            this.link = link;
            link.receive(packet -> {
                synchronized (history) {
                    history.add(packet);
                    history.notifyAll();
                }
                received.add(packet);
            }, () -> {
                ended.set(true);
                synchronized (history) {
                    history.notifyAll();
                }
            });
        }

        static TestPeer connect(String host, int port, String code) throws IOException {
            return new TestPeer(ClientLink.connect(host, port, code));
        }

        Packet await(Predicate<Packet> matcher) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
            while (true) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return null;
                }
                Packet next = received.poll(remaining, TimeUnit.NANOSECONDS);
                if (next == null) {
                    return null;
                }
                if (matcher.test(next)) {
                    return next;
                }
            }
        }

        Packet awaitInHistory(Predicate<Packet> matcher) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
            synchronized (history) {
                while (true) {
                    for (Packet packet : history) {
                        if (matcher.test(packet)) {
                            return packet;
                        }
                    }
                    long remainingNs = deadline - System.nanoTime();
                    if (remainingNs <= 0) {
                        return null;
                    }
                    history.wait(Math.max(1L, remainingNs / 1_000_000L));
                }
            }
        }

        boolean hasMatching(Predicate<Packet> matcher) {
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
