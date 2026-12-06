package deskmentor;

import deskmentor.Wire.Kind;
import deskmentor.Wire.Packet;

import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import java.awt.AWTException;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsConfiguration;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

final class SessionWindow extends JFrame {
    private final ClientLink link;
    private final boolean demo;
    private final PicturePanel picture;
    private final JLabel connection = UiTheme.secondaryLabel("");
    private final JLabel status = UiTheme.secondaryLabel(" ");
    private final JTextArea conversation = new JTextArea(10, 18);
    private final JTextField draft = UiTheme.textField("", 11);
    private final JButton send = UiTheme.primaryButton("Kirim");
    private final JButton shot = UiTheme.primaryButton("Ambil screenshot");
    private final JButton chooseArea = UiTheme.outlineButton("Pilih area");
    private final JButton next = UiTheme.primaryButton("Next Screen");
    private final JButton review = UiTheme.secondaryButton("Review tutorial");
    private final JButton toggleAudio = UiTheme.outlineButton("Ganti perangkat contoh");
    private final JButton export = UiTheme.outlineButton("Ekspor panduan");
    private final JButton openGuide = UiTheme.outlineButton("Buka panduan");

    private final JButton sendGuide = UiTheme.primaryButton("Kirim tutorial final");
    private final JButton saveReceived = UiTheme.primaryButton("Simpan tutorial");
    private final JLabel workflowStatus = new JLabel(" ");
    private final JButton leave = UiTheme.outlineButton("Keluar sesi");
    private final Guide guide = new Guide();
    private Path exportedFile;
    private boolean exporting;
    private boolean reviewed;
    private byte[] receivedHtml;
    private boolean receivedSaved = true;
    private String pendingTutorial;
    private boolean reconnectRequired;
    private final Timer receiptTimeout = new Timer(30_000, event -> {
        if (pendingTutorial != null) {
            pendingTutorial = null;
            reconnectRequired = true;
            workflowStatus.setText("Penerimaan belum terkonfirmasi. Sambungkan ulang sebelum mencoba lagi.");
            updateActions();
        }
    });
    private final ExecutorService captures = Executors.newSingleThreadExecutor(
            task -> DeskMentor.daemon("screen-capture", task));

    private volatile boolean headset;
    private Supplier<BufferedImage> captureSource;
    private int captureGeneration;
    private boolean capturing;
    private boolean captureHidden;
    private int previousWindowState;
    private int displayedFrame;
    private BufferedImage displayedImage;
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
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setDraftListener((id, image, x, y) -> {
            guide.recordMarked(id, new Guide.Step(image, x, y, ""));
            reviewed = false;
            export.setText("Ekspor panduan (" + guide.snapshot().size() + ")");
            updateActions();
        });
        setReviewHandler(this::reviewGuide);
        setMinimumSize(new Dimension(565, 480));
        setContentPane(buildContent());
        pack();
        if (!demo) setExtendedState(JFrame.MAXIMIZED_BOTH);
        receiptTimeout.setRepeats(false);
        showPeer();
        updateActions();

        link.receive(this::receive, () -> SwingUtilities.invokeLater(() -> {
            if (connected) {
                finish("Koneksi ke server terputus.");
                if (!link.owner && guide.hasUnexported() && !exporting) {
                    int choice = JOptionPane.showConfirmDialog(this,
                            "Koneksi terputus. Ekspor langkah yang belum diekspor sekarang?",
                            "Ekspor panduan", JOptionPane.YES_NO_OPTION);
                    if (choice == JOptionPane.YES_OPTION) exportGuide(null);
                }
            }
        }));
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) {
                requestExit(true);
            }
            @Override public void windowClosed(WindowEvent event) {
                finish("Sesi ditutup.");
                captures.shutdownNow();
            }
        });
    }

    private JPanel buildContent() {
        JPanel page = new JPanel(new BorderLayout(12, 12));
        page.setBorder(BorderFactory.createEmptyBorder(15, 15, 12, 15));
        page.setBackground(UiTheme.BACKGROUND);
        JPanel header = new JPanel(new BorderLayout(10, 2));
        header.setOpaque(false);
        JLabel title = UiTheme.heading(link.owner ? "Pengguna" : "Pendamping");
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
        leave.addActionListener(event -> requestExit(!connected));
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
        JPanel messages = new JPanel(new java.awt.GridLayout(0, 1));
        messages.setOpaque(false);
        messages.add(status);
        messages.add(workflowStatus);
        footer.add(messages, BorderLayout.NORTH);
        JPanel guideActions = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        guideActions.setOpaque(false);
        openGuide.setEnabled(false);
        openGuide.addActionListener(event -> openExportedGuide());
        if (!link.owner) {
            export.addActionListener(event -> exportGuide(null));

            sendGuide.addActionListener(event -> sendTutorial());
            guideActions.add(export);

            guideActions.add(sendGuide);
            guideActions.add(openGuide);
        } else {
            saveReceived.addActionListener(event -> saveTutorial());
            guideActions.add(saveReceived);
            guideActions.add(openGuide);
        }
        footer.add(guideActions, BorderLayout.SOUTH);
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

    private void changeArea() {
        if (!connected || capturing) return;
        GraphicsConfiguration configuration = getGraphicsConfiguration();
        int generation = captureGeneration;
        capturing = true;
        updateActions();
        hideForCapture();
        captures.execute(() -> {
            try {
                Thread.sleep(400);
                BufferedImage preview = Capture.monitor(configuration).get();
                SwingUtilities.invokeLater(() -> {
                    restoreAfterCapture();
                    if (!connected || generation != captureGeneration) {
                        capturing = false;
                        updateActions();
                        return;
                    }
                    try {
                        Supplier<BufferedImage> source = UiAreaChooser.choose(this, configuration, preview);
                        if (source != null && connected && generation == captureGeneration) {
                            captureSource = source;
                            setStatus("Area diganti. Tekan Ambil screenshot.");
                        }
                    } catch (AWTException | RuntimeException error) {
                        setStatus("Area layar tidak bisa diambil.");
                    } finally {
                        capturing = false;
                        updateActions();
                    }
                });
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                SwingUtilities.invokeLater(() -> screenshotFailed(generation));
            } catch (AWTException | RuntimeException error) {
                SwingUtilities.invokeLater(() -> screenshotFailed(generation));
            }
        });
    }

    private void hideForCapture() {
        previousWindowState = getExtendedState();
        captureHidden = isVisible();
        if (captureHidden) setVisible(false);
    }

    private void restoreAfterCapture() {
        if (captureHidden) {
            captureHidden = false;
            if (isDisplayable()) {
                setVisible(true);
                setExtendedState(previousWindowState);
            }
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
        Supplier<BufferedImage> source = captureSource;
        GraphicsConfiguration configuration = getGraphicsConfiguration();
        int generation = captureGeneration;
        capturing = true;
        setStatus("Mengambil screenshot...");
        updateActions();
        if (!demo) hideForCapture();
        captures.execute(() -> {
            try {
                if (!demo) Thread.sleep(400);
                BufferedImage image = Capture.forWire((source != null ? source : Capture.monitor(configuration)).get());
                byte[] bytes = Capture.jpeg(image);
                SwingUtilities.invokeLater(() -> screenshotReady(generation, image, bytes));
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                SwingUtilities.invokeLater(() -> screenshotFailed(generation));
            } catch (AWTException | IOException | RuntimeException error) {
                SwingUtilities.invokeLater(() -> screenshotFailed(generation));
            }
        });
    }

    private void screenshotFailed(int generation) {
        restoreAfterCapture();
        capturing = false;
        if (connected && generation == captureGeneration) {
            setStatus("Screenshot tidak bisa diambil.");
        }
        updateActions();
    }

    private void screenshotReady(int generation, BufferedImage image, byte[] bytes) {
        restoreAfterCapture();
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
                    if (pendingTutorial != null) {
                        pendingTutorial = null;
                        receiptTimeout.stop();
                        workflowStatus.setText("Transfer belum terkonfirmasi; draf tetap tersedia.");
                    }
                    reconnectRequired = false;
                    stepSync.onPeerLeft();
                    if (link.owner) picture.setOverlay("");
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
                    workflowStatus.setText("Pendamping sedang mereview dokumen tutorial, mohon tunggu.");
                    picture.setOverlay("Pendamping meninjau tutorial");
                    setStatus("Pendamping sedang meninjau tutorial.");
                    updateActions();
                }
            }
            case POINTER, MARK -> {
                if (stepSync.isCurrentFrame(packet.frame())) {
                    picture.showAnnotation(packet);
                }
            }
            case CHAT -> {
                addChat(link.owner ? "Pendamping" : "Pengguna", packet.text());
            }

            case TUTORIAL_HTML -> {
                if (link.owner) {
                    if (!receivedSaved) {
                        workflowStatus.setText("Simpan tutorial sebelumnya sebelum menerima tutorial baru.");
                        break;
                    }
                    receivedHtml = packet.htmlBytes();
                    receivedSaved = false;
                    exportedFile = null;
                    openGuide.setEnabled(false);
                    link.send(packet.receipt());
                    workflowStatus.setText("Tutorial diterima. Simpan untuk membukanya.");
                    updateActions();
                }
            }
            case TUTORIAL_RECEIVED -> {
                if (!link.owner && packet.text().equals(pendingTutorial)) {
                    pendingTutorial = null;
                    receiptTimeout.stop();
                    workflowStatus.setText("Tutorial diterima aplikasi Pengguna; belum tentu disimpan.");
                    updateActions();
                }
            }
            case ERROR -> {
                if (pendingTutorial != null) {
                    pendingTutorial = null;
                    receiptTimeout.stop();
                    reconnectRequired = true;
                    workflowStatus.setText("Transfer gagal atau belum terkonfirmasi. Sambungkan ulang sebelum mencoba lagi.");
                    updateActions();
                }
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

    // Called on the Swing event thread with the image marked by the Pendamping.
    private void recordMarkedStep(Guide.Step step) {
        if (link.owner || !SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Pencatatan hanya untuk Pendamping pada event thread.");
        }
        guide.record(UUID.randomUUID().toString(), step);
        reviewed = false;
        export.setText("Ekspor panduan (" + guide.snapshot().size() + ")");
        updateActions();
    }

    private void reviewGuide() {
        if (!connected || !paired || exporting || guide.snapshot().isEmpty()) return;
        workflowStatus.setText("Sedang menyiapkan draf untuk review.");
        exportGuide(() -> {
            if (openExportedGuide()) {
                reviewed = !guide.hasUnexported();
                workflowStatus.setText("Draf dibuka untuk diperiksa. Kirim setelah selesai review.");
                updateActions();
            }
        });
    }

    private void sendTutorial() {
        if (!connected || !paired || exporting || pendingTutorial != null || reconnectRequired
                || !reviewed || exportedFile == null || guide.hasUnexported()) return;
        Path file = exportedFile;
        exporting = true;
        updateActions();
        new SwingWorker<Packet, Void>() {
            @Override protected Packet doInBackground() throws IOException {
                long size = Files.size(file);
                if (size <= 0 || size > Wire.MAX_HTML_BYTES) throw new IOException("Ukuran tutorial melebihi batas.");
                return Packet.tutorial(Files.readAllBytes(file));
            }
            @Override protected void done() {
                exporting = false;
                try {
                    Packet packet = get();
                    if (!connected || !paired || guide.hasUnexported()) {
                        workflowStatus.setText("Pengiriman dibatalkan; review ulang draf atau sambungkan kembali.");
                    } else {
                        pendingTutorial = packet.text();
                        link.send(packet);
                        receiptTimeout.restart();
                        workflowStatus.setText("Mengirim tutorial; menunggu konfirmasi penerimaan.");
                    }
                } catch (Exception error) {
                    workflowStatus.setText("Tutorial gagal disiapkan atau melebihi 8 MiB; draf tetap tersedia.");
                }
                updateActions();
            }
        }.execute();
    }

    private void saveTutorial() {
        if (receivedHtml == null || exporting) return;
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new java.io.File("Panduan-DeskMentor.html"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path file = chooser.getSelectedFile().toPath();
        if (Files.exists(file) && JOptionPane.showConfirmDialog(this, "Ganti file yang sudah ada?",
                "Simpan tutorial", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        byte[] bytes = receivedHtml;
        exporting = true;
        updateActions();
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws IOException {
                Guide.saveReceived(file, bytes);
                return null;
            }
            @Override protected void done() {
                exporting = false;
                try {
                    get();
                    if (receivedHtml == bytes) {
                        receivedSaved = true;
                        exportedFile = file.toAbsolutePath();
                        openGuide.setEnabled(true);
                        workflowStatus.setText("Tutorial tersimpan. Anda dapat membukanya.");
                    }
                } catch (Exception error) {
                    workflowStatus.setText("Tutorial gagal disimpan; data masih tersedia untuk dicoba lagi.");
                }
                updateActions();
            }
        }.execute();
    }

    private void exportGuide(Runnable afterSuccess) {
        if (exporting || guide.snapshot().isEmpty()) return;
        reviewed = false;
        Path file = Path.of("Panduan", "DeskMentor-" + link.code + "-" + System.currentTimeMillis() + ".html");
        List<Guide.Step> snapshot = guide.snapshot();
        exporting = true;
        updateActions();
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws IOException {
                Guide.write(file, snapshot);
                return null;
            }

            @Override protected void done() {
                exporting = false;
                try {
                    get();
                    guide.markExported(snapshot);
                    exportedFile = file.toAbsolutePath();
                    openGuide.setEnabled(true);
                    setStatus("Tersimpan di folder Panduan. " + file.getFileName());
                    updateActions();
                    if (afterSuccess != null) afterSuccess.run();
                } catch (Exception error) {
                    setStatus("Panduan gagal disimpan. Periksa izin tulis folder aplikasi.");
                    updateActions();
                }
            }
        }.execute();
    }

    private boolean openExportedGuide() {
        try {
            if (exportedFile == null || !Desktop.isDesktopSupported()
                    || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                setStatus("Panduan tidak dapat dibuka otomatis. Buka folder Panduan.");
                return false;
            }
            Desktop.getDesktop().open(exportedFile.toFile());
            return true;
        } catch (IOException | RuntimeException error) {
            setStatus("Panduan tidak dapat dibuka. Buka folder Panduan.");
            return false;
        }
    }

    private void requestExit(boolean closeWindow) {
        if (exporting) {
            setStatus("Tunggu ekspor panduan selesai.");
            return;
        }
        Runnable exit = () -> {
            if (closeWindow) dispose();
            else finish("Sesi ditinggalkan.");
        };
        if (link.owner && !receivedSaved && JOptionPane.showConfirmDialog(this,
                "Tutorial yang diterima belum disimpan. Tutup tanpa menyimpannya?", "Simpan tutorial",
                JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        if (!link.owner && guide.hasUnexported()) {
            Object[] options = {"Ekspor dan tutup", "Tutup tanpa ekspor", "Batal"};
            int choice = JOptionPane.showOptionDialog(this,
                    "Ada langkah yang belum diekspor. Ekspor panduan sekarang?",
                    "Ekspor panduan", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE,
                    null, options, options[0]);
            if (choice == 0) {
                exportGuide(() -> {
                    if (guide.hasUnexported()) requestExit(closeWindow);
                    else if (!closeWindow || openExportedGuide()) exit.run();
                });
                return;
            }
            if (choice != 1) return;
        }
        exit.run();
    }

    private void finish(String message) {
        if (!connected) {
            return;
        }
        connected = false;
        paired = false;
        if (pendingTutorial != null) {
            pendingTutorial = null;
            receiptTimeout.stop();
            workflowStatus.setText("Transfer belum terkonfirmasi; draf tetap tersedia.");
        }
        link.close();
        captureGeneration++;
        restoreAfterCapture();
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
        shot.setEnabled(link.owner && connected && !capturing && phase != StepSync.Phase.REVIEWING);
        shot.setText(stepSync.screenshotRequested() ? "Ambil screenshot berikutnya" : "Ambil screenshot");
        chooseArea.setEnabled(connected && !capturing);
        toggleAudio.setEnabled(connected);
        next.setEnabled(connected && paired && phase == StepSync.Phase.ANNOTATING);
        review.setEnabled(connected && paired && phase != StepSync.Phase.REVIEWING && !guide.snapshot().isEmpty());
        export.setEnabled(!exporting && !guide.snapshot().isEmpty());
        sendGuide.setEnabled(!link.owner && connected && paired && !exporting && !reconnectRequired && pendingTutorial == null && reviewed && exportedFile != null && !guide.hasUnexported());
        saveReceived.setEnabled(link.owner && receivedHtml != null && !exporting);
    }
}
