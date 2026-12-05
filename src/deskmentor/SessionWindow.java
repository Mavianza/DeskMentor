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
import javax.swing.border.LineBorder;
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
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

final class SessionWindow extends JFrame {
    private static final Color CODE_BADGE_BG = new Color(0xE6EFEA);

    private final ClientLink link;
    private final boolean demo;
    private final PicturePanel picture;
    private final JLabel connection = UiTheme.secondaryLabel("");
    private final JLabel status = UiTheme.secondaryLabel(" ");
    private final JTextArea conversation = new JTextArea(10, 18);
    private final JTextField draft = UiTheme.textField("", 11);
    private final JButton send = UiTheme.primaryButton("Kirim");
    private final JButton share = UiTheme.primaryButton("");
    private final JButton toggleAudio = UiTheme.outlineButton("Ganti perangkat contoh");
    private final JButton saveStep = UiTheme.secondaryButton("Simpan langkah");
    private final JButton export = UiTheme.outlineButton("Ekspor panduan");
    private final JButton leave = UiTheme.outlineButton("Keluar sesi");
    private final List<Guide.Step> steps = new ArrayList<>();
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
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        // Ukuran minimum menjaga tombol, area screenshot, dan kolom chat tetap terbaca saat jendela diperkecil.
        setMinimumSize(new Dimension(640, 520));
        setContentPane(buildContent());
        pack();
        if (!demo) {
            // Sesi normal diberi ukuran dasar nyaman untuk mode restore, lalu dibuka maximized agar area layar lega.
            setSize(Math.max(getWidth(), 980), Math.max(getHeight(), 680));
            setExtendedState(getExtendedState() | JFrame.MAXIMIZED_BOTH);
        }
        showPeer();
        updateActions();

        // Menerima paket jaringan di thread baca latar; perubahan UI selalu diteruskan ke Swing EDT.
        link.receive(this::receive, () -> SwingUtilities.invokeLater(() -> finish("Koneksi ke server terputus.")));
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                finish("Sesi ditutup.");
                captures.shutdownNow();
            }
        });
    }

    private JPanel buildContent() {
        JPanel page = new JPanel(new BorderLayout(14, 12));
        page.setBorder(BorderFactory.createEmptyBorder(16, 18, 14, 18));
        page.setBackground(UiTheme.BACKGROUND);

        // Header peran, status pasangan, lencana kode sesi, dan tombol keluar.
        JPanel header = new JPanel(new BorderLayout(10, 2));
        header.setOpaque(false);
        JLabel title = UiTheme.heading(link.owner ? "Pengguna" : "Pendamping");
        header.add(title, BorderLayout.WEST);
        header.add(connection, BorderLayout.SOUTH);

        JPanel sessionActions = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
        sessionActions.setOpaque(false);
        if (!demo) {
            JLabel codeBadge = new JLabel("Kode: " + link.code);
            codeBadge.setFont(UiTheme.font(Font.BOLD, 12.5f));
            codeBadge.setForeground(UiTheme.PRIMARY);
            codeBadge.setOpaque(true);
            codeBadge.setBackground(CODE_BADGE_BG);
            codeBadge.setBorder(BorderFactory.createCompoundBorder(
                    new LineBorder(UiTheme.BORDER, 1, true),
                    BorderFactory.createEmptyBorder(6, 10, 6, 10)));
            sessionActions.add(codeBadge);

            JButton copy = UiTheme.secondaryButton("Salin kode");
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

        // Panel tengah berisi kanvas tampilan bersama beserta kontrol berbagi/petunjuk peran.
        JPanel screen = new JPanel(new BorderLayout(0, 8));
        screen.setOpaque(false);
        screen.add(UiTheme.sectionTitle(link.owner ? "Tampilan yang dibagikan" : "Tampilan pengguna"),
                BorderLayout.NORTH);

        JPanel pictureFrame = new JPanel(new BorderLayout());
        pictureFrame.setBorder(new LineBorder(UiTheme.BORDER, 1, true));
        pictureFrame.add(picture, BorderLayout.CENTER);
        screen.add(pictureFrame, BorderLayout.CENTER);

        JPanel pictureActions = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 2));
        pictureActions.setOpaque(false);
        if (link.owner) {
            share.addActionListener(event -> toggleSharing());
            pictureActions.add(share);
            if (demo) {
                toggleAudio.addActionListener(event -> headset = !headset);
                pictureActions.add(toggleAudio);
            }
        } else {
            JLabel hint = UiTheme.secondaryLabel(
                    "Gerakkan penunjuk. Klik pada gambar untuk menaruh lingkaran.");
            hint.setBorder(BorderFactory.createEmptyBorder(4, 2, 4, 12));
            pictureActions.setLayout(new BorderLayout());
            pictureActions.add(hint, BorderLayout.CENTER);
        }
        screen.add(pictureActions, BorderLayout.SOUTH);
        page.add(screen, BorderLayout.CENTER);

        // Panel samping chat dalam kartu putih terpisah agar percakapan mudah dibaca di samping layar.
        JPanel chat = new JPanel(new BorderLayout(6, 8));
        chat.setBackground(UiTheme.SURFACE);
        chat.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(UiTheme.BORDER, 1, true),
                BorderFactory.createEmptyBorder(10, 10, 10, 10)));
        chat.setPreferredSize(new Dimension(260, 240));
        chat.add(UiTheme.sectionTitle("Chat sesi"), BorderLayout.NORTH);

        conversation.setEditable(false);
        conversation.setFont(UiTheme.font(Font.PLAIN, 12.5f));
        conversation.setForeground(UiTheme.TEXT_PRIMARY);
        conversation.setBackground(UiTheme.BACKGROUND);
        conversation.setLineWrap(true);
        conversation.setWrapStyleWord(true);
        conversation.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        conversation.getAccessibleContext().setAccessibleName("Riwayat chat sesi");

        JScrollPane scroll = new JScrollPane(conversation);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(new LineBorder(UiTheme.BORDER, 1, true));
        chat.add(scroll, BorderLayout.CENTER);

        JPanel compose = new JPanel(new BorderLayout(6, 0));
        compose.setOpaque(false);
        draft.getAccessibleContext().setAccessibleName("Pesan untuk pasangan sesi");
        compose.add(draft, BorderLayout.CENTER);
        compose.add(send, BorderLayout.EAST);
        send.addActionListener(event -> sendChat());
        draft.addActionListener(event -> sendChat());
        chat.add(compose, BorderLayout.SOUTH);
        page.add(chat, BorderLayout.EAST);

        // Footer menampilkan pesan status sesi dan aksi panduan.
        JPanel footer = new JPanel(new BorderLayout(6, 6));
        footer.setOpaque(false);
        footer.add(status, BorderLayout.NORTH);
        if (link.owner) {
            JPanel guideActions = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 0));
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
        export.setEnabled(!steps.isEmpty());
    }
}
