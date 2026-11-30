package deskmentor;

import deskmentor.Wire.Kind;
import deskmentor.Wire.Packet;

import javax.swing.BorderFactory;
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
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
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
    private final JButton share = new JButton();
    private final JButton toggleAudio = new JButton("Ganti perangkat contoh");
    private final JButton saveStep = new JButton("Simpan langkah");
    private final JButton export = new JButton("Ekspor panduan");
    private final JButton openGuide = new JButton("Buka panduan");
    private final JButton leave = new JButton("Keluar sesi");
    private final Guide guide = new Guide();
    private Path exportedFile;
    private boolean exporting;
    private final ScheduledExecutorService captures = Executors.newSingleThreadScheduledExecutor(
            task -> DeskMentor.daemon("screen-capture", task));

    private volatile boolean headset;
    private ScheduledFuture<?> capture;
    private int captureGeneration;
    private int nextFrame;
    private int displayedFrame;
    private BufferedImage displayedImage;
    private Guide.Step lastMark;
    private String latestInstruction = "";
    private boolean connected = true;
    private boolean paired;

    SessionWindow(ClientLink link, boolean demo) {
        super("DeskMentor | " + (link.owner ? "Pengguna" : "Pendamping"));
        this.link = link;
        this.demo = demo;
        paired = !link.owner;
        picture = new PicturePanel(link.owner ? null : link::send);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(565, 480));
        setContentPane(buildContent());
        pack();
        showPeer();
        updateActions();

        link.receive(this::receive, () -> SwingUtilities.invokeLater(() -> {
            if (connected) {
                finish("Koneksi ke server terputus.");
                if (link.owner && guide.hasUnexported() && !exporting) {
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
            share.addActionListener(event -> toggleSharing());
            pictureActions.add(share);
            if (demo) {
                toggleAudio.addActionListener(event -> headset = !headset);
                pictureActions.add(toggleAudio);
            }
        } else {
            pictureActions.add(new JLabel("Gerakkan penunjuk. Klik pada gambar untuk menaruh lingkaran."));
        }
        screen.add(pictureActions, BorderLayout.SOUTH);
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
            export.addActionListener(event -> exportGuide(null));
            openGuide.setEnabled(false);
            openGuide.addActionListener(event -> openExportedGuide());
            guideActions.add(saveStep);
            guideActions.add(export);
            guideActions.add(openGuide);
            footer.add(guideActions, BorderLayout.SOUTH);
        }
        page.add(footer, BorderLayout.SOUTH);
        return page;
    }

    void startExample() {
        startCapture(() -> Capture.audioExample(headset));
    }

    private void toggleSharing() {
        if (capture != null) {
            stopCapture(true);
            setStatus("Berbagi layar dihentikan.");
            return;
        }
        if (demo) {
            startExample();
            return;
        }
        try {
            Supplier<BufferedImage> source = Capture.chooseArea(this);
            if (source != null && connected) {
                startCapture(source);
            }
        } catch (AWTException | RuntimeException error) {
            setStatus("Area layar tidak bisa diambil.");
        }
    }

    private void startCapture(Supplier<BufferedImage> source) {
        int generation = ++captureGeneration;
        capture = captures.scheduleWithFixedDelay(new Runnable() {
            private byte[] previous;

            @Override public void run() {
                try {
                    BufferedImage image = Capture.forWire(source.get());
                    byte[] bytes = Capture.jpeg(image);
                    if (!Arrays.equals(previous, bytes)) {
                        previous = bytes;
                        SwingUtilities.invokeLater(() -> publish(generation, image, bytes));
                    }
                } catch (IOException | RuntimeException error) {
                    SwingUtilities.invokeLater(() -> {
                        if (generation == captureGeneration) {
                            stopCapture(true);
                            setStatus("Tangkapan layar tidak bisa diperbarui.");
                        }
                    });
                }
            }
        }, 250, 900, TimeUnit.MILLISECONDS);
        setStatus(demo ? "Contoh suara dibagikan. Coba ganti perangkat keluaran."
                : "Area layar dibagikan dan diperbarui otomatis.");
        updateActions();
    }

    private void publish(int generation, BufferedImage image, byte[] bytes) {
        if (!connected || generation != captureGeneration) {
            return;
        }
        if (bytes.length > Wire.MAX_IMAGE_BYTES) {
            stopCapture(true);
            setStatus("Tangkapan terlalu besar. Pilih area yang lebih kecil.");
            return;
        }
        int id = ++nextFrame;
        showFrame(id, image);
        link.send(Packet.frame(id, bytes));
    }

    private void stopCapture(boolean informPeer) {
        captureGeneration++;
        if (capture != null) {
            capture.cancel(false);
            capture = null;
        }
        showFrame(0, null);
        if (informPeer) {
            link.send(Packet.signal(Kind.STOP));
        }
        updateActions();
    }

    private void receive(Packet packet) {
        if (packet.kind() == Kind.FRAME) {
            try {
                BufferedImage image = Capture.decode(packet.image());
                SwingUtilities.invokeLater(() -> {
                    if (connected) {
                        showFrame(packet.frame(), image);
                        setStatus("Tampilan diperbarui. Tunjuk bagian yang dimaksud.");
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
                showPeer();
                updateActions();
            }
            case SESSION_ENDED -> finish("Pengguna sudah menutup sesi.");
            case STOP -> {
                showFrame(0, null);
                setStatus("Pengguna menghentikan berbagi.");
            }
            case POINTER, MARK -> {
                picture.showAnnotation(packet);
                if (packet.kind() == Kind.MARK && displayedImage != null && packet.frame() == displayedFrame) {
                    lastMark = new Guide.Step(displayedImage, packet.x(), packet.y(), "");
                    saveStep.setEnabled(true);
                    setStatus("Tanda diterima. Simpan jika ingin memasukkannya ke panduan.");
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

    private void showFrame(int id, BufferedImage image) {
        displayedFrame = id;
        displayedImage = image;
        picture.showFrame(id, image);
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
        recordConfirmedStep(UUID.randomUUID().toString(), new Guide.Step(mark.image(), mark.x(), mark.y(), instruction.strip()));
        if (lastMark == mark) {
            lastMark = null;
            saveStep.setEnabled(false);
        }
        setStatus("Langkah " + guide.snapshot().size() + " tersimpan dalam panduan sesi.");
    }

    // Called on the Swing event thread after the agreed instruction is confirmed.
    boolean recordConfirmedStep(String stepId, Guide.Step step) {
        if (!link.owner || !SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Pencatatan hanya untuk Pengguna pada event thread.");
        }
        boolean added = guide.record(stepId, step);
        export.setText("Ekspor panduan (" + guide.snapshot().size() + ")");
        updateActions();
        return added;
    }

    private void exportGuide(Runnable afterSuccess) {
        if (exporting || guide.snapshot().isEmpty()) return;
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
        if (link.owner && guide.hasUnexported()) {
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
        link.close();
        stopCapture(false);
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
        share.setEnabled(connected);
        share.setText(capture == null ? demo ? "Bagikan contoh" : "Bagikan area layar" : "Hentikan berbagi");
        toggleAudio.setEnabled(connected && capture != null);
        saveStep.setEnabled(lastMark != null);
        export.setEnabled(!exporting && !guide.snapshot().isEmpty());
    }
}
