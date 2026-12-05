package deskmentor;

import deskmentor.Wire.Kind;
import deskmentor.Wire.Packet;

import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import java.awt.AWTException;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

final class SessionWindow extends JFrame {
    private final ClientLink link;
    private final boolean demo;
    private final PicturePanel picture;
    private final JLabel connection = new JLabel();
    private final JLabel status = new JLabel(" ");
    private final JTextArea conversation = new JTextArea(10, 18);
    private final JTextField draft = new JTextField(11);
    private final JButton send = new JButton("Kirim");
    private final JButton shot = new JButton("Ambil screenshot");
    private final JButton chooseArea = new JButton("Pilih area");
    private final JButton next = new JButton("Next Screen");
    private final JButton review = new JButton("Review tutorial");
    private final JButton toggleAudio = new JButton("Ganti perangkat contoh");
    private final JButton saveStep = new JButton("Simpan langkah");
    private final JButton export = new JButton("Ekspor panduan");
    private final JButton leave = new JButton("Keluar sesi");
    private final List<Guide.Step> steps = new ArrayList<>();
    private final ExecutorService captures = Executors.newSingleThreadExecutor(
            task -> DeskMentor.daemon("screen-capture", task));

    private volatile boolean headset;
    private Supplier<BufferedImage> captureSource;
    private int captureGeneration;
    private boolean capturing;
    private int displayedFrame;
    private BufferedImage displayedImage;
    private Guide.Step lastMark;
    private String latestInstruction = "";
    private boolean connected = true;
    private boolean paired;
    private final StepSync stepSync = new StepSync();
    private StepSync.DraftListener draftListener;
    private Runnable reviewHandler;

    SessionWindow(ClientLink link, boolean demo) {
        super("DeskMentor | " + (link.owner ? "Pengguna" : "Pendamping"));
        this.link = link;
        this.demo = demo;
        paired = !link.owner;
        picture = new PicturePanel(link.owner ? null : this::annotateLocally);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(565, 480));
        setContentPane(buildContent());
        pack();
        showPeer();
        updateActions();

        link.receive(this::receive, () -> SwingUtilities.invokeLater(() -> finish("Koneksi ke server terputus.")));
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                finish("Sesi ditutup.");
                captures.shutdownNow();
            }
        });
    }

    private JPanel buildContent() {
        JPanel page = new JPanel(new BorderLayout(12, 12));
        page.setBorder(BorderFactory.createEmptyBorder(15, 15, 12, 15));
        page.setBackground(new Color(241, 244, 248));
        JPanel header = new JPanel(new BorderLayout(10, 2));
        header.setOpaque(false);
        JLabel title = new JLabel(link.owner ? "Pengguna" : "Pendamping");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 24f));
        header.add(title, BorderLayout.WEST);
        header.add(connection, BorderLayout.SOUTH);

        JPanel sessionActions = new JPanel(new FlowLayout(FlowLayout.TRAILING, 7, 0));
        sessionActions.setOpaque(false);
        if (!demo) {
            sessionActions.add(new JLabel("Kode " + link.code));
            JButton copy = new JButton("Salin kode");
            copy.addActionListener(event -> {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(link.code), null);
                setStatus("Kode sesi disalin.");
            });
            sessionActions.add(copy);
        }
        leave.addActionListener(event -> {
            if (connected) {
                finish("Sesi ditinggalkan.");
            } else {
                dispose();
            }
        });
        sessionActions.add(leave);
        header.add(sessionActions, BorderLayout.EAST);
        page.add(header, BorderLayout.NORTH);

        JPanel screen = new JPanel(new BorderLayout(0, 7));
        screen.setOpaque(false);
        screen.add(new JLabel(link.owner ? "Tampilan yang dibagikan" : "Tampilan pengguna"), BorderLayout.NORTH);
        screen.add(picture);
        JPanel pictureActions = new JPanel(new FlowLayout(FlowLayout.LEADING, 5, 1));
        pictureActions.setOpaque(false);
        if (link.owner) {
            shot.addActionListener(event -> takeScreenshot());
            pictureActions.add(shot);
            if (demo) {
                toggleAudio.addActionListener(event -> headset = !headset);
                pictureActions.add(toggleAudio);
            } else {
                chooseArea.addActionListener(event -> changeArea());
                pictureActions.add(chooseArea);
            }
        } else {
            next.addActionListener(event -> requestNextScreen());
            review.addActionListener(event -> requestReview());
            pictureActions.add(next);
            pictureActions.add(review);
        }
        if (!link.owner) {
            JLabel hint = new JLabel("Gerakkan penunjuk. Klik pada gambar untuk menaruh lingkaran.");
            JPanel south = new JPanel(new BorderLayout());
            south.setOpaque(false);
            south.add(hint, BorderLayout.NORTH);
            south.add(pictureActions, BorderLayout.SOUTH);
            screen.add(south, BorderLayout.SOUTH);
        } else {
            screen.add(pictureActions, BorderLayout.SOUTH);
        }
        page.add(screen);

        JPanel chat = new JPanel(new BorderLayout(5, 7));
        chat.setOpaque(false);
        chat.setPreferredSize(new Dimension(194, 235));
        JLabel chatTitle = new JLabel("Chat sesi");
        chat.add(chatTitle, BorderLayout.NORTH);
        conversation.setEditable(false);
        conversation.setFont(draft.getFont().deriveFont(13f));
        conversation.setLineWrap(true);
        conversation.setWrapStyleWord(true);
        conversation.setBorder(BorderFactory.createEmptyBorder(6, 7, 6, 7));
        conversation.getAccessibleContext().setAccessibleName("Riwayat chat sesi");
        chat.add(new JScrollPane(conversation));
        JPanel compose = new JPanel(new BorderLayout(4, 0));
        compose.setOpaque(false);
        draft.getAccessibleContext().setAccessibleName("Pesan untuk pasangan sesi");
        compose.add(draft);
        compose.add(send, BorderLayout.EAST);
        send.addActionListener(event -> sendChat());
        draft.addActionListener(event -> sendChat());
        chat.add(compose, BorderLayout.SOUTH);
        page.add(chat, BorderLayout.EAST);

        JPanel footer = new JPanel(new BorderLayout(6, 4));
        footer.setOpaque(false);
        footer.add(status, BorderLayout.NORTH);
        if (link.owner) {
            JPanel guideActions = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
            guideActions.setOpaque(false);
            saveStep.addActionListener(event -> saveStep());
            export.addActionListener(event -> exportGuide());
            guideActions.add(saveStep);
            guideActions.add(export);
            footer.add(guideActions, BorderLayout.SOUTH);
        }
        page.add(footer, BorderLayout.SOUTH);
        return page;
    }

    /** Mode demo: siapkan contoh tampilan dan kirim screenshot pertama. */
    void startExample() {
        captureSource = () -> Capture.audioExample(headset);
        takeScreenshot();
    }

    /** Titik sambung draft tutorial (bagian 4). Dipanggil di event thread, sekali per tanda yang diterima. */
    void setDraftListener(StepSync.DraftListener listener) {
        this.draftListener = listener;
    }

    /** Titik sambung layar review (bagian 4). Dipanggil di event thread setelah REVIEW terkirim. */
    void setReviewHandler(Runnable handler) {
        this.reviewHandler = handler;
    }

    // ---- Pengguna: screenshot manual --------------------------------------

    private boolean chooseCaptureArea() {
        if (demo) {
            captureSource = () -> Capture.audioExample(headset);
            return true;
        }
        try {
            Supplier<BufferedImage> source = Capture.chooseArea(this);
            if (source == null || !connected) {
                return false;
            }
            captureSource = source;
            return true;
        } catch (AWTException | RuntimeException error) {
            setStatus("Area layar tidak bisa diambil.");
            return false;
        }
    }

    private void changeArea() {
        if (connected && !capturing && chooseCaptureArea()) {
            setStatus("Area diganti. Tekan Ambil screenshot.");
        }
    }

    private void takeScreenshot() {
        if (!link.owner || !connected || capturing) {
            return;
        }
        if (stepSync.phase() == StepSync.Phase.REVIEWING) {
            setStatus("Pendamping sedang meninjau tutorial.");
            return;
        }
        if (captureSource == null && !chooseCaptureArea()) {
            return;
        }
        Supplier<BufferedImage> source = captureSource;
        int generation = captureGeneration;
        capturing = true;
        setStatus("Mengambil screenshot...");
        updateActions();
        captures.execute(() -> {
            try {
                BufferedImage image = Capture.forWire(source.get());
                byte[] bytes = Capture.jpeg(image);
                SwingUtilities.invokeLater(() -> screenshotReady(generation, image, bytes));
            } catch (IOException | RuntimeException error) {
                SwingUtilities.invokeLater(() -> screenshotFailed(generation));
            }
        });
    }

    private void screenshotFailed(int generation) {
        capturing = false;
        if (connected && generation == captureGeneration) {
            setStatus("Screenshot tidak bisa diambil.");
        }
        updateActions();
    }

    private void screenshotReady(int generation, BufferedImage image, byte[] bytes) {
        capturing = false;
        if (!connected || generation != captureGeneration) {
            updateActions();
            return;
        }
        if (bytes.length > Wire.MAX_IMAGE_BYTES) {
            setStatus("Screenshot terlalu besar. Pilih area yang lebih kecil.");
        } else if (!demo && !confirmSend(image)) {
            setStatus("Pengiriman screenshot dibatalkan.");
        } else if (connected) {
            int id = stepSync.publishFrame(image);
            if (id == 0) {
                setStatus("Pendamping sedang meninjau tutorial. Screenshot tidak dikirim.");
            } else {
                picture.setOverlay("");
                displayRegistered(id);
                link.send(Packet.frame(id, bytes));
                setStatus("Screenshot terkirim. Menunggu tanda dari Pendamping.");
            }
        }
        updateActions();
    }

    private boolean confirmSend(BufferedImage image) {
        Object[] options = {"Kirim", "Batal"};
        int answer = JOptionPane.showOptionDialog(this,
                new JLabel(new ImageIcon(Capture.resize(image, 480))),
                "Kirim screenshot ini ke Pendamping?", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
        return answer == 0;
    }

    // ---- Pendamping: anotasi, Next Screen, review -------------------------

    /** Dipanggil PicturePanel untuk pointer/tanda lokal. true berarti diterima dan sudah dikirim. */
    private boolean annotateLocally(Packet packet) {
        if (!connected || !paired) {
            return false;
        }
        if (packet.kind() != Kind.MARK) {
            if (!stepSync.canAnnotate(packet.frame())) {
                return false;
            }
            link.send(packet);
            return true;
        }
        StepSync.Annotation result = stepSync.annotate(packet.frame(), packet.x(), packet.y());
        if (!result.accepted()) {
            return false;
        }
        link.send(packet);
        StepSync.DraftListener listener = draftListener;
        if (listener != null) {
            listener.onScreenAnnotated(result.frameId(), result.snapshot(), result.x(), result.y());
        }
        setStatus("Tanda masuk draft tutorial. Tekan Next Screen untuk screenshot berikutnya.");
        updateActions();
        return true;
    }

    private void requestNextScreen() {
        if (link.owner || !connected || !stepSync.requestNext()) {
            return;
        }
        link.send(Packet.signal(Kind.NEXT_SCREEN));
        picture.setOverlay("Menunggu screenshot berikutnya...");
        setStatus("Permintaan dikirim. Menunggu Pengguna mengirim screenshot berikutnya.");
        updateActions();
    }

    void requestReview() {
        if (link.owner || !connected || !stepSync.enterReview()) {
            return;
        }
        link.send(Packet.signal(Kind.REVIEW));
        picture.setOverlay("Meninjau tutorial");
        setStatus("Meninjau tutorial.");
        updateActions();
        Runnable handler = reviewHandler;
        if (handler != null) {
            handler.run();
        }
    }

    // ---- Paket masuk -------------------------------------------------------

    private void receive(Packet packet) {
        if (packet.kind() == Kind.FRAME) {
            try {
                BufferedImage image = Capture.decode(packet.image());
                SwingUtilities.invokeLater(() -> {
                    if (connected && showFrame(packet.frame(), image)) {
                        picture.setOverlay(stepSync.phase() == StepSync.Phase.REVIEWING ? "Meninjau tutorial" : "");
                        setStatus("Screenshot baru diterima. Tunjuk atau tandai bagian yang dimaksud.");
                        updateActions();
                    }
                });
            } catch (IOException error) {
                SwingUtilities.invokeLater(() -> setStatus("Gambar dari sesi tidak dapat dibaca."));
            }
        } else {
            SwingUtilities.invokeLater(() -> applyPacket(packet));
        }
    }

    private void applyPacket(Packet packet) {
        if (!connected) {
            return;
        }
        switch (packet.kind()) {
            case PEER_JOINED, PEER_LEFT -> {
                paired = packet.kind() == Kind.PEER_JOINED;
                if (packet.kind() == Kind.PEER_LEFT) {
                    stepSync.onPeerLeft();
                    if (link.owner) {
                        picture.setOverlay("");
                    }
                }
                showPeer();
                updateActions();
            }
            case SESSION_ENDED -> finish("Pengguna sudah menutup sesi.");
            case NEXT_SCREEN -> {
                if (link.owner && stepSync.onNextScreenRequested()) {
                    picture.setOverlay("Kirim screenshot berikutnya");
                    setStatus("Pendamping meminta screenshot berikutnya. Tekan Ambil screenshot.");
                    Toolkit.getDefaultToolkit().beep();
                    updateActions();
                }
            }
            case REVIEW -> {
                if (link.owner && stepSync.enterReview()) {
                    picture.setOverlay("Pendamping meninjau tutorial");
                    setStatus("Pendamping sedang meninjau tutorial.");
                    updateActions();
                }
            }
            case POINTER, MARK -> {
                if (stepSync.isCurrentFrame(packet.frame())) {
                    picture.showAnnotation(packet);
                    if (packet.kind() == Kind.MARK) {
                        BufferedImage snapshot = stepSync.snapshotFor(packet.frame());
                        if (snapshot != null) {
                            lastMark = new Guide.Step(snapshot, packet.x(), packet.y(), "");
                            saveStep.setEnabled(true);
                            setStatus("Tanda diterima. Simpan jika ingin memasukkannya ke panduan.");
                        }
                    }
                }
            }
            case CHAT -> {
                if (link.owner) {
                    latestInstruction = packet.text();
                }
                addChat(link.owner ? "Pendamping" : "Pengguna", packet.text());
            }
            default -> { }
        }
    }

    /** Frame dari pasangan (atau 0/null untuk mengosongkan). false jika ditolak karena id tidak naik. */
    private boolean showFrame(int id, BufferedImage image) {
        if (id > 0 && image != null) {
            if (!stepSync.registerFrame(id, image)) {
                return false;
            }
            displayRegistered(id);
        } else {
            stepSync.clearLiveFrame();
            displayedFrame = 0;
            displayedImage = null;
            picture.showFrame(0, null);
        }
        return true;
    }

    /** Tampilkan frame yang sudah terdaftar di StepSync (milik sendiri atau dari pasangan). */
    private void displayRegistered(int id) {
        BufferedImage snapshot = stepSync.snapshotFor(id);
        displayedFrame = id;
        displayedImage = snapshot;
        picture.showFrame(id, snapshot);
    }

    StepSync stepSync() {
        return stepSync;
    }

    private void sendChat() {
        String message = draft.getText().strip();
        if (message.isEmpty() || !connected || !paired) {
            return;
        }
        if (message.length() > Wire.MAX_TEXT) {
            setStatus("Pesan maksimal " + Wire.MAX_TEXT + " karakter.");
            return;
        }
        link.send(Packet.text(Kind.CHAT, message));
        addChat("Kamu", message);
        draft.setText("");
    }

    private void addChat(String name, String message) {
        conversation.append(name + "\n" + message + "\n\n");
        conversation.setCaretPosition(conversation.getDocument().getLength());
    }

    private void saveStep() {
        Guide.Step mark = lastMark;
        if (mark == null) {
            return;
        }
        String instruction = (String) JOptionPane.showInputDialog(this,
                "Instruksi yang ingin disimpan bersama gambar dan lingkaran.",
                "Simpan langkah", JOptionPane.PLAIN_MESSAGE, null, null, latestInstruction);
        if (instruction == null || instruction.isBlank()) {
            return;
        }
        steps.add(new Guide.Step(mark.image(), mark.x(), mark.y(), instruction.strip()));
        if (lastMark == mark) {
            lastMark = null;
            saveStep.setEnabled(false);
        }
        export.setText("Ekspor panduan (" + steps.size() + ")");
        export.setEnabled(true);
        setStatus("Langkah " + steps.size() + " tersimpan dalam panduan sesi.");
    }

    private void exportGuide() {
        Path file = Path.of("Panduan", "DeskMentor-" + link.code + "-" + System.currentTimeMillis() + ".html");
        List<Guide.Step> snapshot = List.copyOf(steps);
        export.setEnabled(false);
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws IOException {
                Guide.write(file, snapshot);
                return null;
            }

            @Override protected void done() {
                export.setEnabled(true);
                try {
                    get();
                    setStatus("Tersimpan di folder Panduan. " + file.getFileName());
                } catch (Exception error) {
                    setStatus("Panduan gagal disimpan. Periksa izin tulis folder aplikasi.");
                }
            }
        }.execute();
    }

    private void finish(String message) {
        if (!connected) {
            return;
        }
        connected = false;
        paired = false;
        link.close();
        captureGeneration++;
        capturing = false;
        showFrame(0, null);
        picture.setOverlay("");
        showPeer();
        leave.setText("Tutup");
        setStatus(message);
    }

    private void showPeer() {
        connection.setText(!connected ? "Sesi berakhir" : paired ? "Pasangan terhubung" : "Menunggu pendamping");
    }

    private void setStatus(String message) {
        status.setText(message);
    }

    private void updateActions() {
        send.setEnabled(connected && paired);
        draft.setEnabled(connected && paired);
        StepSync.Phase phase = stepSync.phase();
        shot.setEnabled(connected && !capturing && phase != StepSync.Phase.REVIEWING);
        shot.setText(stepSync.screenshotRequested() ? "Ambil screenshot berikutnya" : "Ambil screenshot");
        chooseArea.setEnabled(connected && !capturing);
        toggleAudio.setEnabled(connected);
        next.setEnabled(connected && phase == StepSync.Phase.ANNOTATING);
        review.setEnabled(connected && phase != StepSync.Phase.REVIEWING && stepSync.highestFrameId() > 0);
        saveStep.setEnabled(lastMark != null);
        export.setEnabled(!steps.isEmpty());
    }
}
