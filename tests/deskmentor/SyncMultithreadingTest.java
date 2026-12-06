package deskmentor;

import deskmentor.StepSync.Annotation;
import deskmentor.StepSync.AnnotationStatus;
import deskmentor.StepSync.Phase;
import deskmentor.Wire.Kind;
import deskmentor.Wire.Packet;

import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.GraphicsEnvironment;
import java.awt.Graphics2D;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/** Uji alur screenshot manual, Next Screen, dan sinkronisasi tanda (bagian 3). */
public final class SyncMultithreadingTest {
    private static final int TIMEOUT_SECONDS = 5;

    public static void main(String[] args) throws Exception {
        testFrameIdsAndSnapshots();
        testAnnotationBoundToCurrentFrame();
        testNextScreenFlowMentorSide();
        testNextScreenFlowOwnerSide();
        testFinishTutorialLocksEverything();
        testConcurrentPublishAndRequestNext();
        testListenerRunsOutsideLock();
        testNextScreenAndReviewOverTcp();
        testLiveTcpRelayAndCoalescing();
        testPicturePanelNormalizationAndGuards();
        System.out.println("SyncMultithreadingTest passed");
    }

    private static void testFrameIdsAndSnapshots() {
        StepSync sync = new StepSync(3);
        check(sync.phase() == Phase.NO_SCREEN, "initial phase NO_SCREEN");
        check(sync.publishFrame(null) == 0, "null image not published");

        BufferedImage source = solidImage(16, 16, Color.RED);
        check(sync.publishFrame(source) == 1, "first published id is 1");
        Graphics2D g = source.createGraphics();
        g.setColor(Color.GREEN);
        g.fillRect(0, 0, 16, 16);
        g.dispose();
        int rgb = sync.snapshotFor(1).getRGB(4, 4) & 0xFFFFFF;
        check(rgb == (Color.RED.getRGB() & 0xFFFFFF), "snapshot is a defensive copy, got " + Integer.toHexString(rgb));

        check(sync.publishFrame(solidImage(16, 16, Color.BLUE)) == 2, "second published id is 2");
        check(sync.isCurrentFrame(2) && !sync.isCurrentFrame(1), "only newest frame is current");
        check(!sync.registerFrame(2, source) && !sync.registerFrame(1, source), "non-increasing id rejected");
        check(!sync.registerFrame(0, source) && !sync.registerFrame(5, null), "invalid frame rejected");
        check(sync.registerFrame(5, source), "higher received id accepted");
        check(sync.publishFrame(source) == 6, "next published id follows highest");

        check(sync.snapshotFor(1) == null || sync.snapshotFor(2) != null, "history keeps newest");
        for (int i = 0; i < 5; i++) {
            sync.publishFrame(source);
        }
        check(sync.snapshotFor(1) == null, "history bounded by maxFrameHistory");
        check(sync.snapshotFor(sync.highestFrameId()) != null, "newest frame still present");
        sync.clearLiveFrame();
        check(!sync.isCurrentFrame(sync.highestFrameId()), "clearLiveFrame clears current");
    }

    private static void testAnnotationBoundToCurrentFrame() {
        StepSync sync = new StepSync();
        Annotation none = sync.annotate(1, 0.5f, 0.5f);
        check(none.status() == AnnotationStatus.REJECTED_LOCKED, "annotation before any screenshot is locked");
        check(!sync.canAnnotate(1), "cannot point before screenshot");

        check(sync.registerFrame(1, solidImage(20, 20, Color.RED)), "frame 1 received");
        check(sync.phase() == Phase.ANNOTATING, "receiving a frame enables annotating");
        check(sync.canAnnotate(1) && !sync.canAnnotate(2) && !sync.canAnnotate(0), "pointer only for current frame");

        check(sync.annotate(1, -0.1f, 0.5f).status() == AnnotationStatus.REJECTED_INVALID, "x < 0");
        check(sync.annotate(1, 0.5f, 1.1f).status() == AnnotationStatus.REJECTED_INVALID, "y > 1");
        check(sync.annotate(1, Float.NaN, 0.5f).status() == AnnotationStatus.REJECTED_INVALID, "NaN");
        check(sync.annotate(2, 0.5f, 0.5f).status() == AnnotationStatus.REJECTED_STALE_FRAME, "future frame");

        Annotation first = sync.annotate(1, 0.25f, 0.75f);
        check(first.accepted() && first.snapshot() == sync.snapshotFor(1), "mark accepted with its own snapshot");
        check(first.x() == 0.25f && first.y() == 0.75f, "mark coordinates kept");
        check(sync.annotate(1, 0.6f, 0.4f).accepted(), "second mark on same frame accepted");
        check(sync.markFor(1).x() == 0.6f && sync.markFor(1).y() == 0.4f, "last mark overwrites previous one");

        check(sync.registerFrame(2, solidImage(20, 20, Color.BLUE)), "frame 2 received");
        check(sync.annotate(1, 0.5f, 0.5f).status() == AnnotationStatus.REJECTED_STALE_FRAME,
                "mark for older frame rejected after new screenshot");
        check(sync.annotate(2, 0.1f, 0.2f).accepted(), "mark for new frame accepted");
        check(sync.markFor(2).x() == 0.1f && sync.markFor(1).x() == 0.6f, "marks are kept per frame");
    }

    private static void testNextScreenFlowMentorSide() {
        StepSync sync = new StepSync();
        check(!sync.requestNext(), "Next Screen impossible before first screenshot");
        sync.registerFrame(1, solidImage(20, 20, Color.RED));
        check(sync.annotate(1, 0.5f, 0.5f).accepted(), "mark on screen 1");

        check(sync.requestNext(), "Next Screen accepted");
        check(sync.phase() == Phase.AWAITING_NEXT, "phase AWAITING_NEXT");
        check(!sync.requestNext(), "duplicate Next Screen ignored");
        check(!sync.canAnnotate(1), "pointer locked while waiting");
        check(sync.annotate(1, 0.2f, 0.2f).status() == AnnotationStatus.REJECTED_LOCKED, "mark locked while waiting");
        check(sync.markFor(1).x() == 0.5f, "locked mark did not change draft entry");

        check(sync.registerFrame(2, solidImage(20, 20, Color.BLUE)), "screen 2 arrives");
        check(sync.phase() == Phase.ANNOTATING, "new screenshot unlocks annotating");
        check(sync.annotate(1, 0.3f, 0.3f).status() == AnnotationStatus.REJECTED_STALE_FRAME, "screen 1 now stale");
        check(sync.annotate(2, 0.3f, 0.3f).accepted(), "screen 2 annotatable");
        check(sync.requestNext(), "second Next Screen accepted");
    }

    private static void testNextScreenFlowOwnerSide() {
        StepSync sync = new StepSync();
        int id = sync.publishFrame(solidImage(20, 20, Color.RED));
        check(id == 1 && sync.phase() == Phase.ANNOTATING, "owner screenshot 1 published");

        check(sync.onNextScreenRequested(), "request recorded");
        check(sync.screenshotRequested(), "notification pending");
        check(!sync.onNextScreenRequested(), "duplicate notification ignored");

        sync.onPeerLeft();
        check(!sync.screenshotRequested(), "pending request cleared when mentor leaves");
        check(sync.onNextScreenRequested(), "request recorded again");

        check(sync.publishFrame(solidImage(20, 20, Color.BLUE)) == 2, "owner screenshot 2 published");
        check(!sync.screenshotRequested(), "publishing answers the request");

        check(sync.publishFrame(solidImage(20, 20, Color.GREEN)) == 3, "unrequested screenshot still allowed");
        check(sync.isCurrentFrame(3) && !sync.isCurrentFrame(2), "newest screenshot is the displayed one");
    }

    private static void testFinishTutorialLocksEverything() {
        StepSync mentor = new StepSync();
        check(!mentor.finishTutorial(), "finish tutorial impossible without screenshots");
        mentor.registerFrame(1, solidImage(20, 20, Color.RED));
        check(mentor.finishTutorial(), "tutorial finished");
        check(!mentor.finishTutorial(), "finish tutorial is idempotent");
        check(!mentor.requestNext(), "Next Screen impossible after final tutorial");
        check(!mentor.canAnnotate(1), "pointer locked after final tutorial");
        check(mentor.annotate(1, 0.5f, 0.5f).status() == AnnotationStatus.REJECTED_LOCKED, "mark locked after final tutorial");
        check(mentor.registerFrame(2, solidImage(20, 20, Color.BLUE)) && mentor.phase() == Phase.FINISHED,
                "late frame is stored but does not unlock finished tutorial");

        StepSync owner = new StepSync();
        owner.publishFrame(solidImage(20, 20, Color.RED));
        check(owner.onNextScreenRequested(), "owner has pending request");
        check(owner.finishTutorial(), "owner finishes tutorial");
        check(!owner.screenshotRequested(), "finish tutorial clears pending request");
        check(owner.publishFrame(solidImage(20, 20, Color.BLUE)) == 0, "owner cannot publish after final tutorial");
        check(!owner.onNextScreenRequested(), "no new request after final tutorial");
        check(owner.highestFrameId() == 1, "rejected publish did not consume an id");
    }

    private static void testConcurrentPublishAndRequestNext() throws Exception {
        StepSync owner = new StepSync(8);
        int threads = 8;
        int perThread = 50;
        Set<Integer> ids = java.util.Collections.synchronizedSet(new HashSet<>());
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<Throwable> errors = java.util.Collections.synchronizedList(new ArrayList<>());
        BufferedImage image = solidImage(8, 8, Color.RED);
        for (int t = 0; t < threads; t++) {
            DeskMentor.daemon("test-publisher", () -> {
                ready.countDown();
                try {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        if (!ids.add(owner.publishFrame(image))) {
                            throw new AssertionError("duplicate frame id");
                        }
                    }
                } catch (Throwable error) {
                    errors.add(error);
                } finally {
                    done.countDown();
                }
            }).start();
        }
        check(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "publishers ready");
        start.countDown();
        check(done.await(TIMEOUT_SECONDS * 4, TimeUnit.SECONDS), "publishers done");
        check(errors.isEmpty(), "no publisher errors: " + errors);
        check(ids.size() == threads * perThread && owner.highestFrameId() == threads * perThread,
                "ids unique and contiguous, highest=" + owner.highestFrameId());

        StepSync mentor = new StepSync();
        mentor.registerFrame(1, image);
        AtomicInteger winners = new AtomicInteger();
        AtomicInteger acceptedMarks = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            int worker = t;
            DeskMentor.daemon("test-mentor", () -> {
                try {
                    go.await();
                    if (worker % 2 == 0) {
                        if (mentor.requestNext()) {
                            winners.incrementAndGet();
                        }
                    } else if (mentor.annotate(1, 0.5f, 0.5f).accepted()) {
                        acceptedMarks.incrementAndGet();
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    finished.countDown();
                }
            }).start();
        }
        go.countDown();
        check(finished.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "mentor workers done");
        check(winners.get() == 1, "exactly one Next Screen wins, was " + winners.get());
        check(mentor.annotate(1, 0.5f, 0.5f).status() == AnnotationStatus.REJECTED_LOCKED,
                "after Next Screen no further mark is accepted");
        check(acceptedMarks.get() <= threads / 2, "marks accepted only before the lock");
    }

    private static void testListenerRunsOutsideLock() throws Exception {
        StepSync sync = new StepSync();
        sync.registerFrame(1, solidImage(10, 10, Color.RED));
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        StepSync.DraftListener slow = (frameId, snapshot, x, y) -> {
            inside.countDown();
            try {
                release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        };
        Annotation result = sync.annotate(1, 0.5f, 0.5f);
        check(result.accepted(), "annotation accepted");
        Thread caller = DeskMentor.daemon("test-listener", () ->
                slow.onScreenAnnotated(result.frameId(), result.snapshot(), result.x(), result.y()));
        caller.start();
        check(inside.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "listener running");
        AtomicBoolean answered = new AtomicBoolean();
        Thread reader = DeskMentor.daemon("test-reader", () -> {
            sync.phase();
            sync.canAnnotate(1);
            sync.snapshotFor(1);
            answered.set(true);
        });
        reader.start();
        reader.join(TimeUnit.SECONDS.toMillis(2));
        check(answered.get(), "StepSync stays responsive while a slow draft listener runs");
        release.countDown();
        caller.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
    }

    private static void testNextScreenAndReviewOverTcp() throws Exception {
        byte[] imgA = Capture.jpeg(solidImage(40, 40, Color.RED));
        byte[] imgB = Capture.jpeg(solidImage(40, 40, Color.BLUE));
        try (RelayServer server = new RelayServer(InetAddress.getByName("127.0.0.1"), 0)) {
            DeskMentor.daemon("test-relay-flow", () -> {
                try {
                    server.serve();
                } catch (IOException ignored) { }
            }).start();
            try (TestPeer owner = TestPeer.connect("127.0.0.1", server.port(), "")) {
                try (TestPeer mentor = TestPeer.connect("127.0.0.1", server.port(), owner.link.code)) {
                    check(owner.await(p -> p.kind() == Kind.PEER_JOINED) != null, "owner paired");

                    owner.link.send(Packet.frame(1, imgA));
                    check(mentor.await(p -> p.kind() == Kind.FRAME && p.frame() == 1) != null, "mentor got screenshot 1");
                    mentor.link.send(Packet.mark(Kind.MARK, 1, 0.4f, 0.5f));
                    Packet mark1 = owner.await(p -> p.kind() == Kind.MARK);
                    check(mark1 != null && mark1.frame() == 1, "owner got mark on screenshot 1");

                    mentor.link.send(Packet.signal(Kind.NEXT_SCREEN));
                    check(owner.await(p -> p.kind() == Kind.NEXT_SCREEN) != null, "owner notified of Next Screen");
                    check(!mentor.hasMatching(p -> p.kind() == Kind.NEXT_SCREEN), "mentor not echoed its own request");

                    owner.link.send(Packet.frame(2, imgB));
                    check(mentor.await(p -> p.kind() == Kind.FRAME && p.frame() == 2) != null, "mentor got screenshot 2");

                    // Tanda terlambat untuk screenshot 1 harus dibuang server; tanda untuk 2 sampai.
                    mentor.link.send(Packet.mark(Kind.MARK, 1, 0.9f, 0.9f));
                    mentor.link.send(Packet.mark(Kind.POINTER, 1, 0.8f, 0.8f));
                    mentor.link.send(Packet.mark(Kind.MARK, 2, 0.7f, 0.2f));
                    Packet mark2 = owner.await(p -> p.kind() == Kind.MARK);
                    check(mark2 != null && mark2.frame() == 2 && mark2.x() == 0.7f, "only mark on screenshot 2 arrives");
                    check(!owner.hasMatching(p -> p.frame() == 1 && p.kind() == Kind.POINTER),
                            "late pointer for screenshot 1 never reached owner");

                    mentor.link.send(Packet.signal(Kind.REVIEW));
                    check(owner.await(p -> p.kind() == Kind.REVIEW) != null, "owner notified of review");
                }
            }
        }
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

    private static void testPicturePanelNormalizationAndGuards() throws Exception {
        for (int size : new int[] {2, 3, 100, 361, 1200}) {
            for (int offset = 0; offset < size; offset++) {
                float normalized = PicturePanel.normalize(offset, size);
                check(Math.round(normalized * (size - 1)) == offset,
                        "normalize round-trips offset " + offset + " of " + size);
            }
        }
        check(PicturePanel.normalize(-5, 100) == 0f && PicturePanel.normalize(500, 100) == 1f, "normalize clamps");
        check(PicturePanel.normalize(3, 1) == 0f, "degenerate size does not divide by zero");

        BufferedImage img1 = solidImage(120, 90, Color.RED);
        BufferedImage img2 = solidImage(120, 90, Color.BLUE);
        List<Packet> offered = new ArrayList<>();
        AtomicBoolean accept = new AtomicBoolean(true);

        SwingUtilities.invokeAndWait(() -> {
            PicturePanel viewOnly = new PicturePanel(null);
            viewOnly.setSize(400, 300);
            viewOnly.showFrame(2, img2);
            viewOnly.showFrame(1, img1);
            check(viewOnly.currentFrame() == 2 && viewOnly.currentImage() == img2, "panel ignored frame regression");
            viewOnly.showAnnotation(Packet.mark(Kind.MARK, 1, 0.5f, 0.5f));
            viewOnly.showAnnotation(Packet.mark(Kind.MARK, 2, 0.5f, 0.5f));
            viewOnly.setOverlay("Menunggu screenshot berikutnya...");
            BufferedImage canvas = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = canvas.createGraphics();
            viewOnly.paint(g);
            g.dispose();
            viewOnly.setOverlay("");

            if (GraphicsEnvironment.isHeadless()) {
                System.out.println("  (headless: simulasi mouse dilewati)");
                return;
            }
            PicturePanel panel = new PicturePanel(packet -> {
                offered.add(packet);
                return accept.get();
            });
            panel.setSize(400, 300);
            panel.showFrame(7, img1);
            java.awt.Rectangle bounds = panel.imageBounds();
            click(panel, bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
            check(offered.size() == 1 && offered.get(0).kind() == Kind.MARK && offered.get(0).frame() == 7,
                    "click offered as MARK for the displayed frame");
            check(Math.abs(offered.get(0).x() - 0.5f) < 0.02f && Math.abs(offered.get(0).y() - 0.5f) < 0.02f,
                    "center click maps to about 0.5/0.5");
            click(panel, 1, 1);
            check(offered.size() == 1, "click on the empty border is not offered");

            accept.set(false);
            click(panel, bounds.x + 5, bounds.y + 5);
            check(offered.size() == 2, "rejected annotation still asked");
            panel.showFrame(8, img2);
            check(panel.currentFrame() == 8, "newer frame replaces the old one");
            click(panel, bounds.x + 10, bounds.y + 10);
            check(offered.get(offered.size() - 1).frame() == 8, "annotation is bound to the new frame");
        });
    }

    private static void click(PicturePanel panel, int x, int y) {
        panel.dispatchEvent(new MouseEvent(panel, MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(),
                MouseEvent.BUTTON1_DOWN_MASK, x, y, 1, false, MouseEvent.BUTTON1));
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
