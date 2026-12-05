package deskmentor;

import java.awt.*;
import java.awt.event.*;
import java.io.IOException;
import java.net.*;
import java.util.Locale;
import javax.swing.*;
import javax.swing.border.*;

final class UiLobby {
    static void open() {
        JFrame window = new JFrame("DeskMentor");
        window.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);

        JPanel page = new JPanel(new BorderLayout(0, 16));
        page.setBackground(UiTheme.BACKGROUND);
        page.setBorder(BorderFactory.createEmptyBorder(24, 24, 20, 24));

        // Header judul & aksen sekunder
        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.setOpaque(false);
        JLabel heading = UiTheme.heading("DeskMentor");
        heading.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel subtitle = UiTheme.secondaryLabel("Pendampingan komputer dengan penunjuk langsung");
        subtitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        // Membebaskan lebar maksimum pada BoxLayout agar teks subtitle tidak terpotong pada DPI tinggi.
        subtitle.setMaximumSize(new Dimension(Integer.MAX_VALUE, subtitle.getPreferredSize().height + 4));

        JPanel accent = new JPanel();
        accent.setBackground(UiTheme.SECONDARY);
        accent.setPreferredSize(new Dimension(56, 4));
        accent.setMaximumSize(new Dimension(56, 4));
        accent.setAlignmentX(Component.LEFT_ALIGNMENT);

        header.add(heading);
        header.add(Box.createVerticalStrut(2));
        header.add(subtitle);
        header.add(Box.createVerticalStrut(10));
        header.add(accent);
        page.add(header, BorderLayout.NORTH);

        // Kartu form putih
        JPanel card = new JPanel(new GridBagLayout());
        card.setBackground(UiTheme.SURFACE);
        card.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(UiTheme.BORDER, 1, true),
                BorderFactory.createEmptyBorder(16, 18, 16, 18)));

        JTextField host = UiTheme.textField(DeskMentor.LOOPBACK, 16);
        JTextField code = UiTheme.textField("", 16);
        JTextField port = UiTheme.textField(Integer.toString(DeskMentor.PORT), 16);

        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.HORIZONTAL;

        addRow(card, gbc, 0, "Alamat server", host);
        addRow(card, gbc, 1, "Kode sesi untuk bergabung", code);

        JCheckBox advanced = UiTheme.checkBox("Pengaturan lanjutan (port)");
        gbc.gridx = 0;
        gbc.gridy = 2;
        gbc.gridwidth = 2;
        gbc.insets = new Insets(8, 0, 4, 0);
        card.add(advanced, gbc);

        JLabel portLabel = UiTheme.label("Port");
        portLabel.setLabelFor(port);
        portLabel.setVisible(false);
        port.setVisible(false);

        gbc.gridwidth = 1;
        gbc.gridx = 0;
        gbc.gridy = 3;
        gbc.weightx = 0.0;
        gbc.insets = new Insets(5, 0, 5, 14);
        card.add(portLabel, gbc);

        gbc.gridx = 1;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(5, 0, 5, 0);
        card.add(port, gbc);

        advanced.addActionListener(event -> {
            portLabel.setVisible(advanced.isSelected());
            port.setVisible(advanced.isSelected());
            window.pack();
        });

        page.add(card, BorderLayout.CENTER);

        // Tombol & status
        JPanel footer = new JPanel(new BorderLayout(0, 10));
        footer.setOpaque(false);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 0));
        buttons.setOpaque(false);
        JButton create = UiTheme.primaryButton("Buat sesi");
        JButton join = UiTheme.secondaryButton("Gabung sesi");
        JButton demo = UiTheme.outlineButton("Coba Demo");
        buttons.add(create);
        buttons.add(join);
        buttons.add(demo);
        footer.add(buttons, BorderLayout.NORTH);

        JLabel feedback = UiTheme.secondaryLabel("Jalankan server untuk sesi antarperangkat.");
        footer.add(feedback, BorderLayout.SOUTH);
        page.add(footer, BorderLayout.SOUTH);

        create.addActionListener(event -> join(window, host, port, "", feedback, create, join));
        join.addActionListener(event -> {
            String value = code.getText().strip().toUpperCase(Locale.ROOT);
            if (value.matches("[A-Z0-9]{6}")) {
                join(window, host, port, value, feedback, create, join);
            } else {
                feedback.setText("Masukkan enam karakter kode sesi.");
            }
        });
        demo.addActionListener(event -> openDemo());

        // Lobi memakai ukuran normal di tengah layar, bukan maximized, agar ringkas saat memilih sesi.
        window.setContentPane(page);
        window.pack();
        window.setMinimumSize(new Dimension(500, 310));
        window.setLocationRelativeTo(null);
        window.setVisible(true);
    }

    private static void addRow(JPanel form, GridBagConstraints gbc, int row, String text, JTextField input) {
        JLabel label = UiTheme.label(text);
        label.setLabelFor(input);

        gbc.gridx = 0;
        gbc.gridy = row;
        gbc.weightx = 0.0;
        gbc.ipadx = 14;
        gbc.insets = new Insets(5, 0, 5, 14);
        form.add(label, gbc);

        gbc.gridx = 1;
        gbc.weightx = 1.0;
        gbc.ipadx = 0;
        gbc.insets = new Insets(5, 0, 5, 0);
        form.add(input, gbc);
    }

    private static void join(JFrame lobby, JTextField hostField, JTextField portField, String code,
            JLabel feedback, JButton create, JButton join) {
        String host = hostField.getText().strip();
        if (host.isEmpty()) {
            feedback.setText("Isi alamat server.");
            return;
        }
        int port;
        try {
            port = DeskMentor.parsePort(portField.getText().strip());
        } catch (IllegalArgumentException invalid) {
            feedback.setText("Port harus berupa angka dari 1 sampai 65535.");
            return;
        }
        create.setEnabled(false);
        join.setEnabled(false);
        feedback.setText("Menghubungkan ke server...");
        DeskMentor.daemon("client-connect", () -> {
            try {
                ClientLink link = ClientLink.connect(host, port, code);
                SwingUtilities.invokeLater(() -> {
                    if (!lobby.isDisplayable()) {
                        link.close();
                        return;
                    }
                    create.setEnabled(true);
                    join.setEnabled(true);
                    feedback.setText("Terhubung ke sesi " + link.code + ".");
                    // Membuka satu-satunya jendela sesi utama (SessionWindow) dalam keadaan maximized.
                    SessionWindow session = new SessionWindow(link, false);
                    session.setLocationRelativeTo(lobby);
                    session.setExtendedState(session.getExtendedState() | JFrame.MAXIMIZED_BOTH);
                    session.setVisible(true);
                });
            } catch (IOException error) {
                SwingUtilities.invokeLater(() -> {
                    create.setEnabled(true);
                    join.setEnabled(true);
                    if (error instanceof ConnectException || error instanceof UnknownHostException) {
                        feedback.setText("Server belum bisa dijangkau. Cek alamat dan port.");
                    } else if (error instanceof SocketTimeoutException) {
                        feedback.setText("Waktu tunggu koneksi ke server habis. Periksa alamat atau jaringan.");
                    } else {
                        feedback.setText(error.getMessage() == null
                                ? "Gagal terhubung ke server." : error.getMessage());
                    }
                });
            }
        }).start();
    }

    static void openDemo() {
        try {
            RelayServer server = new RelayServer(InetAddress.getByName(DeskMentor.LOOPBACK), 0);
            DeskMentor.daemon("local-demo-server", () -> {
                try {
                    server.serve();
                } catch (IOException error) {
                    server.close();
                }
            }).start();
            DeskMentor.daemon("local-demo-connect", () -> {
                ClientLink owner = null;
                try {
                    owner = ClientLink.connect(DeskMentor.LOOPBACK, server.port(), "");
                    ClientLink mentor = ClientLink.connect(DeskMentor.LOOPBACK, server.port(), owner.code);
                    ClientLink ownerLink = owner;
                    SwingUtilities.invokeLater(() -> showDemoWindows(server, ownerLink, mentor));
                } catch (IOException error) {
                    RelayServer.closeQuietly(owner);
                    server.close();
                    SwingUtilities.invokeLater(() -> showDemoError(error));
                }
            }).start();
        } catch (IOException error) {
            showDemoError(error);
        }
    }

    private static void showDemoWindows(RelayServer server, ClientLink ownerLink, ClientLink mentorLink) {
        // Mode demo satu laptop menampilkan dua SessionWindow berdampingan (tidak dimaksimalkan).
        SessionWindow owner = new SessionWindow(ownerLink, true);
        SessionWindow mentor = new SessionWindow(mentorLink, true);
        Rectangle area = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        int width = Math.min(860, Math.max(640, (area.width - 24) / 2));
        int height = Math.min(660, Math.max(520, area.height - 42));
        int x = area.x + Math.max(6, (area.width - 2 * width - 10) / 2);
        int y = area.y + Math.max(6, (area.height - height) / 2);
        owner.setBounds(x, y, width, height);
        int mentorX = Math.min(x + width + 10, area.x + area.width - width);
        mentor.setBounds(Math.max(area.x, mentorX), y, width, height);
        WindowAdapter cleanup = new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                if (!owner.isDisplayable() && !mentor.isDisplayable()) {
                    server.close();
                }
            }
        };
        owner.addWindowListener(cleanup);
        mentor.addWindowListener(cleanup);
        owner.setVisible(true);
        mentor.setVisible(true);
        owner.startExample();
    }

    private static void showDemoError(IOException error) {
        JOptionPane.showMessageDialog(null, "Demo gagal dimulai. " + error.getMessage(),
                "DeskMentor", JOptionPane.ERROR_MESSAGE);
    }
}