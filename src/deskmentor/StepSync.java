package deskmentor;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Koordinator state screenshot yang aman antar-thread untuk satu jendela sesi.
 *
 * <p>Alur: Pengguna mengirim screenshot satu per satu, Pendamping memberi tanda,
 * meminta screenshot berikutnya (Next Screen), atau meninjau draf tutorial.
 * Pertukaran screenshot tetap terbuka saat review dan baru terkunci setelah
 * tutorial final dikirim/diterima. Kelas ini hanya menyimpan state; tidak ada
 * I/O (jaringan, berkas, Swing) di dalam kunci. Pemanggil mengirim paket dan
 * memanggil listener setelah metode kembali.
 */
final class StepSync {
    private static final int DEFAULT_FRAME_HISTORY = 16;

    enum Phase {
        /** Belum ada screenshot. */
        NO_SCREEN,
        /** Screenshot aktif tampil; Pendamping boleh menandai. */
        ANNOTATING,
        /** Pendamping sudah meminta screenshot berikutnya; anotasi terkunci. */
        AWAITING_NEXT,
        /** Tutorial final sudah dikirim/diterima; anotasi dan screenshot baru terkunci. */
        FINISHED
    }

    enum AnnotationStatus {
        ACCEPTED,
        REJECTED_INVALID,
        REJECTED_STALE_FRAME,
        REJECTED_LOCKED
    }

    /** Hasil {@link #annotate}. Snapshot dan koordinat terisi hanya jika diterima. */
    record Annotation(AnnotationStatus status, int frameId, BufferedImage snapshot, float x, float y) {
        boolean accepted() {
            return status == AnnotationStatus.ACCEPTED;
        }
    }

    record Mark(float x, float y) { }

    /** Titik sambung ke draft tutorial. Dipanggil di luar kunci StepSync. */
    @FunctionalInterface
    interface DraftListener {
        void onScreenAnnotated(int frameId, BufferedImage snapshot, float x, float y);
    }

    private final int maxFrameHistory;
    private final LinkedHashMap<Integer, BufferedImage> frameHistory;
    private final LinkedHashMap<Integer, Mark> marks;

    private Phase phase = Phase.NO_SCREEN;
    private int highestFrameId;
    private int currentFrameId;
    private boolean screenshotRequested;

    StepSync() {
        this(DEFAULT_FRAME_HISTORY);
    }

    StepSync(int maxFrameHistory) {
        if (maxFrameHistory < 1) {
            throw new IllegalArgumentException("maxFrameHistory harus >= 1.");
        }
        this.maxFrameHistory = maxFrameHistory;
        this.frameHistory = new LinkedHashMap<>(16, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Integer, BufferedImage> eldest) {
                return size() > StepSync.this.maxFrameHistory;
            }
        };
        this.marks = new LinkedHashMap<>(16, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Integer, Mark> eldest) {
                return size() > StepSync.this.maxFrameHistory;
            }
        };
    }

    // ---- Screenshot --------------------------------------------------------

    /**
     * Sisi Pengguna: beri id berikutnya dan daftarkan screenshot dalam satu langkah atomik.
     *
     * @return id frame, atau 0 jika gambar null atau sesi tutorial sudah selesai
     */
    synchronized int publishFrame(BufferedImage image) {
        if (image == null || phase == Phase.FINISHED) {
            return 0;
        }
        int id = highestFrameId + 1;
        store(id, image);
        screenshotRequested = false;
        return id;
    }

    /**
     * Sisi Pendamping (atau penerima mana pun): daftarkan frame yang diterima.
     *
     * @return false jika id tidak naik atau gambar tidak valid
     */
    synchronized boolean registerFrame(int frameId, BufferedImage image) {
        if (frameId <= 0 || image == null || frameId <= highestFrameId) {
            return false;
        }
        store(frameId, image);
        return true;
    }

    private void store(int frameId, BufferedImage image) {
        highestFrameId = frameId;
        currentFrameId = frameId;
        frameHistory.put(frameId, copyImage(image));
        if (phase != Phase.FINISHED) {
            phase = Phase.ANNOTATING;
        }
    }

    synchronized void clearLiveFrame() {
        currentFrameId = 0;
    }

    synchronized boolean isCurrentFrame(int frameId) {
        return frameId > 0 && frameId == currentFrameId;
    }

    synchronized int currentLiveFrameId() {
        return currentFrameId;
    }

    synchronized int highestFrameId() {
        return highestFrameId;
    }

    synchronized BufferedImage snapshotFor(int frameId) {
        return frameHistory.get(frameId);
    }

    synchronized Phase phase() {
        return phase;
    }

    // ---- Anotasi (Pendamping) ---------------------------------------------

    /** Pointer dan tanda hanya boleh dikirim untuk frame yang sedang tampil dan belum terkunci. */
    synchronized boolean canAnnotate(int frameId) {
        return phase == Phase.ANNOTATING && frameId > 0 && frameId == currentFrameId;
    }

    /**
     * Catat tanda untuk satu screenshot. Tanda baru pada frame yang sama menimpa tanda lama
     * sehingga draft memuat satu entri per screenshot.
     */
    synchronized Annotation annotate(int frameId, float x, float y) {
        if (!(x >= 0f && x <= 1f) || !(y >= 0f && y <= 1f)) {
            return rejected(AnnotationStatus.REJECTED_INVALID, frameId);
        }
        if (phase != Phase.ANNOTATING) {
            return rejected(AnnotationStatus.REJECTED_LOCKED, frameId);
        }
        BufferedImage snapshot = frameHistory.get(frameId);
        if (frameId <= 0 || frameId != currentFrameId || snapshot == null) {
            return rejected(AnnotationStatus.REJECTED_STALE_FRAME, frameId);
        }
        marks.put(frameId, new Mark(x, y));
        return new Annotation(AnnotationStatus.ACCEPTED, frameId, snapshot, x, y);
    }

    synchronized Mark markFor(int frameId) {
        return marks.get(frameId);
    }

    private static Annotation rejected(AnnotationStatus status, int frameId) {
        return new Annotation(status, frameId, null, 0f, 0f);
    }

    // ---- Next Screen dan selesai tutorial ---------------------------------

    /**
     * Sisi Pendamping: minta screenshot berikutnya dan kunci anotasi sampai gambar baru tiba.
     *
     * @return false jika belum ada screenshot aktif atau permintaan sudah berjalan
     */
    synchronized boolean requestNext() {
        if (phase != Phase.ANNOTATING || currentFrameId <= 0) {
            return false;
        }
        phase = Phase.AWAITING_NEXT;
        return true;
    }

    /**
     * Sisi Pengguna: Pendamping meminta screenshot berikutnya.
     *
     * @return true hanya saat permintaan baru (bukan duplikat, bukan saat tutorial selesai)
     */
    synchronized boolean onNextScreenRequested() {
        if (phase == Phase.FINISHED || screenshotRequested) {
            return false;
        }
        screenshotRequested = true;
        return true;
    }

    synchronized boolean screenshotRequested() {
        return screenshotRequested;
    }

    /**
     * Akhiri sesi tutorial setelah tutorial final dikirim/diterima (dipakai kedua sisi).
     * Mengunci anotasi, Next Screen, dan screenshot baru.
     *
     * @return false jika belum ada screenshot atau sesi tutorial sudah selesai
     */
    synchronized boolean finishTutorial() {
        if (phase == Phase.FINISHED || highestFrameId <= 0) {
            return false;
        }
        phase = Phase.FINISHED;
        screenshotRequested = false;
        return true;
    }

    /** Pasangan keluar: status permintaan di Pengguna dibersihkan karena Pendamping kehilangan state-nya. */
    synchronized void onPeerLeft() {
        screenshotRequested = false;
    }

    static BufferedImage copyImage(BufferedImage source) {
        BufferedImage copy = new BufferedImage(
                source.getWidth(),
                source.getHeight(),
                BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = copy.createGraphics();
        try {
            graphics.drawImage(source, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return copy;
    }
}
