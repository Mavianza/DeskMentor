package deskmentor;

import java.io.IOException;
import java.net.InetAddress;
import javax.imageio.ImageIO;
import javax.swing.*;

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
            }
            if (args.length > 0 && args[0].equals("--demo")) {
                UiLobby.openDemo();
            } else {
                UiLobby.open();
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

    static int parsePort(String text) {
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