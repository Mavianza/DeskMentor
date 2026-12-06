package deskmentor;

import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;

public final class CaptureTest {
    public static void main(String[] args) throws Exception {
        GraphicsConfiguration screen = GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getDefaultScreenDevice().getDefaultConfiguration();
        Rectangle bounds = screen.getBounds();
        BufferedImage image = Capture.monitor(screen).get();
        if (image.getWidth() != bounds.width || image.getHeight() != bounds.height) {
            throw new AssertionError("Default capture must cover the selected monitor");
        }
        testDisconnectDuringCapture();
        System.out.println("CaptureTest passed");
    }

    private static void testDisconnectDuringCapture() throws Exception {
        try (RelayServer server = new RelayServer(InetAddress.getLoopbackAddress(), 0)) {
            DeskMentor.daemon("capture-test-relay", () -> {
                try { server.serve(); } catch (Exception ignored) { }
            }).start();
            ClientLink link = ClientLink.connect("127.0.0.1", server.port(), "");
            SessionWindow[] window = new SessionWindow[1];
            Field connected = SessionWindow.class.getDeclaredField("connected");
            connected.setAccessible(true);
            Method capture = SessionWindow.class.getDeclaredMethod("takeScreenshot");
            capture.setAccessible(true);
            try {
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        window[0] = new SessionWindow(link, false);
                        window[0].setVisible(true);
                        window[0].setExtendedState(JFrame.MAXIMIZED_BOTH);
                        capture.invoke(window[0]);
                        if (window[0].isVisible()) throw new AssertionError("Window was not hidden for capture");
                    } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
                });
                server.close();
                long deadline = System.currentTimeMillis() + 8000;
                boolean[] done = {false};
                while (!done[0] && System.currentTimeMillis() < deadline) {
                    Thread.sleep(25);
                    SwingUtilities.invokeAndWait(() -> {
                        try {
                            if (!(boolean) connected.get(window[0])) {
                                if (!window[0].isVisible()) throw new AssertionError("Window remained hidden after disconnect");
                                if ((window[0].getExtendedState() & JFrame.MAXIMIZED_BOTH) != JFrame.MAXIMIZED_BOTH)
                                    throw new AssertionError("Window state was not restored");
                                done[0] = true;
                            }
                        } catch (IllegalAccessException e) { throw new RuntimeException(e); }
                    });
                }
                if (!done[0]) throw new AssertionError("Disconnect was not detected");
            } finally {
                SwingUtilities.invokeAndWait(() -> { if (window[0] != null) window[0].dispose(); });
                link.close();
            }
        }
    }
}
