package deskmentor;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.Rectangle;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.net.InetAddress;
import java.util.Locale;

public final class DeskMentor {
    static final String LOOPBACK = "127.0.0.1";
    static final int PORT = 5050;

    public static void main(String[] args) {
        ImageIO.setUseCache(false);
        if (args.length > 0 && args[0].equals("--server")) {
            runServer(args);
            return;
        }
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception fallback) {
                // Swing's default look and feel can still render the demo.
            }
            if (args.length > 0 && args[0].equals("--demo")) {
                openDemo();
            } else {
                openLobby();
            }
        });
    }

    private static void runServer(String[] args) {
        String bind = args.length >= 2 ? args[1] : LOOPBACK;
        try {
            int port = args.length >= 3 ? parsePort(args[2]) : PORT;
            try (RelayServer server = new RelayServer(InetAddress.getByName(bind), port)) {
                System.out.println("Server DeskMentor mendengarkan di " + bind + ":" + server.port());
                System.out.println("Tekan Ctrl+C untuk menghentikan server.");
                server.serve();
            }
        } catch (IllegalArgumentException | IOException error) {
            System.err.println("Server gagal dijalankan. " + error.getMessage());
            System.exit(1);
        }
    }

    private static void openLobby() {
        JFrame window = new JFrame("DeskMentor");
        window.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        JPanel page = new JPanel(new BorderLayout(0, 14));
        page.setBorder(BorderFactory.createEmptyBorder(20, 20, 16, 20));
        JLabel heading = new JLabel("DeskMentor");
        heading.setFont(heading.getFont().deriveFont(Font.BOLD, 29f));
        page.add(heading, BorderLayout.NORTH);
        JPanel form = new JPanel(new GridLayout(0, 2, 8, 8));
        JTextField host = new JTextField(LOOPBACK, 16);
        JTextField port = new JTextField(Integer.toString(PORT), 6);
        JTextField code = new JTextField(6);
        field(form, "Alamat server", host);
        field(form, "Kode sesi untuk bergabung", code);
        JCheckBox advanced = new JCheckBox("Pengaturan lanjutan (port)");
        JLabel portLabel = new JLabel("Port");
        portLabel.setLabelFor(port);
        portLabel.setVisible(false);
        port.setVisible(false);
        advanced.addActionListener(event -> {
            portLabel.setVisible(advanced.isSelected());
            port.setVisible(advanced.isSelected());
            window.pack();
        });
        form.add(advanced);
        form.add(new JLabel());
        form.add(portLabel);
        form.add(port);
        page.add(form);
        JPanel footer = new JPanel(new BorderLayout(0, 4));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        JButton create = new JButton("Buat sesi");
        JButton join = new JButton("Gabung sesi");
        JButton demo = new JButton("Coba Demo");
        buttons.add(demo);
        buttons.add(create);
        buttons.add(join);
        footer.add(buttons, BorderLayout.NORTH);
        JLabel feedback = new JLabel("Jalankan server untuk sesi antarperangkat.");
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
        window.setContentPane(page);
        window.pack();
        window.setMinimumSize(new Dimension(440, 225));
        window.setLocationRelativeTo(null);
        window.setVisible(true);
    }

    private static void field(JPanel form, String text, JTextField input) {
        JLabel label = new JLabel(text);
        label.setLabelFor(input);
        form.add(label);
        form.add(input);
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
            port = parsePort(portField.getText().strip());
        } catch (IllegalArgumentException invalid) {
            feedback.setText("Port harus berupa angka dari 1 sampai 65535.");
            return;
        }
        create.setEnabled(false);
        join.setEnabled(false);
        feedback.setText("Menghubungkan ke server...");
        daemon("client-connect", () -> {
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
                    SessionWindow session = new SessionWindow(link, false);
                    session.setLocationRelativeTo(lobby);
                    session.setVisible(true);
                });
            } catch (IOException error) {
                SwingUtilities.invokeLater(() -> {
                    create.setEnabled(true);
                    join.setEnabled(true);
                    if (error instanceof java.net.ConnectException || error instanceof java.net.UnknownHostException) {
                        feedback.setText("Server belum bisa dijangkau. Cek alamat dan port.");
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
            RelayServer server = new RelayServer(InetAddress.getByName(LOOPBACK), 0);
            daemon("local-demo-server", () -> {
                try {
                    server.serve();
                } catch (IOException error) {
                    server.close();
                }
            }).start();
            daemon("local-demo-connect", () -> {
                ClientLink owner = null;
                try {
                    owner = ClientLink.connect(LOOPBACK, server.port(), "");
                    ClientLink mentor = ClientLink.connect(LOOPBACK, server.port(), owner.code);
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
        SessionWindow owner = new SessionWindow(ownerLink, true);
        SessionWindow mentor = new SessionWindow(mentorLink, true);
        Rectangle area = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        int width = Math.min(850, Math.max(565, (area.width - 24) / 2));
        int height = Math.min(650, Math.max(480, area.height - 42));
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

    private static int parsePort(String text) {
        int port = Integer.parseInt(text);
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("Port di luar rentang.");
        }
        return port;
    }

    static Thread daemon(String name, Runnable body) {
        Thread thread = new Thread(body, name);
        thread.setDaemon(true);
        return thread;
    }
}
