package deskmentor;

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;

public class GuideWorkflowTest {
    private static Object get(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }
    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }
    private static void call(Object object, String name, Class<?>[] types, Object... values) throws Exception {
        Method method = object.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        method.invoke(object, values);
    }
    private static void edt(Runnable action) throws Exception { SwingUtilities.invokeAndWait(action); }
    private static void waitFor(java.util.concurrent.Callable<Boolean> condition) throws Exception {
        long until = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < until) {
            final boolean[] result = {false};
            edt(() -> { try { result[0] = condition.call(); } catch (Exception e) { throw new RuntimeException(e); } });
            if (result[0]) return;
            Thread.sleep(25);
        }
        throw new AssertionError("Timed out waiting for workflow");
    }
    public static void main(String[] args) throws Exception {
        try (RelayServer server = new RelayServer(InetAddress.getLoopbackAddress(), 0)) {
            DeskMentor.daemon("test-relay", () -> { try { server.serve(); } catch (Exception ignored) { } }).start();
            ClientLink user = ClientLink.connect("127.0.0.1", server.port(), "");
            ClientLink mentor = ClientLink.connect("127.0.0.1", server.port(), user.code);
            SessionWindow[] windows = new SessionWindow[2];
            Path dir = Files.createTempDirectory("deskmentor-workflow-");
            try {
                edt(() -> { windows[0] = new SessionWindow(user, false); windows[1] = new SessionWindow(mentor, false); });
                waitFor(() -> (boolean) get(windows[0], "paired"));
                edt(() -> { try {
                    BufferedImage frame = new BufferedImage(60, 60, BufferedImage.TYPE_INT_RGB);
                    call(windows[0], "showFrame", new Class<?>[]{int.class, BufferedImage.class}, 1, frame);
                    call(windows[1], "showFrame", new Class<?>[]{int.class, BufferedImage.class}, 1, frame);
                    call(windows[1], "recordMarkedStep", new Class<?>[]{Guide.Step.class},
                            new Guide.Step(new BufferedImage(60, 60, BufferedImage.TYPE_INT_RGB), .5f, .5f, ""));
                    Guide guide = (Guide) get(windows[1], "guide");
                    Path html = dir.resolve("reviewed.html");
                    Guide.write(html, guide.snapshot());
                    guide.markExported(guide.snapshot());
                    set(windows[1], "exportedFile", html);
                    set(windows[1], "reviewed", true);
                    set(windows[1], "pendingTutorial", "expected");
                    call(windows[1], "applyPacket", new Class<?>[]{Wire.Packet.class},
                            Wire.Packet.text(Wire.Kind.TUTORIAL_RECEIVED, "other"));
                    if (!"expected".equals(get(windows[1], "pendingTutorial"))) throw new AssertionError("wrong ACK accepted");
                    set(windows[1], "pendingTutorial", null);
                    mentor.send(Wire.Packet.signal(Wire.Kind.REVIEW));
                } catch (Exception e) { throw new RuntimeException(e); } });
                waitFor(() -> ((JLabel) get(windows[0], "workflowStatus")).getText().contains("mereview"));
                edt(() -> { try { call(windows[1], "sendTutorial", new Class<?>[0]); } catch (Exception e) { throw new RuntimeException(e); } });
                waitFor(() -> get(windows[0], "receivedHtml") != null && get(windows[1], "pendingTutorial") == null
                        && ((JLabel) get(windows[1], "workflowStatus")).getText().contains("belum tentu disimpan"));
                byte[][] content = new byte[1][];
                edt(() -> { try { content[0] = (byte[]) get(windows[0], "receivedHtml");
                    if ((boolean) get(windows[0], "receivedSaved")) throw new AssertionError("ACK treated as disk save");
                } catch (Exception e) { throw new RuntimeException(e); } });
                Path saved = dir.resolve("saved.html");
                Guide.saveReceived(saved, content[0]);
                if (!java.util.Arrays.equals(content[0], Files.readAllBytes(saved))) throw new AssertionError("HTML mismatch");
                edt(() -> { try {
                    set(windows[1], "pendingTutorial", "pending");
                    call(windows[1], "applyPacket", new Class<?>[]{Wire.Packet.class}, Wire.Packet.signal(Wire.Kind.PEER_LEFT));
                    if (get(windows[1], "pendingTutorial") != null
                            || !((JLabel) get(windows[1], "workflowStatus")).getText().contains("belum terkonfirmasi")
                            || ((Guide) get(windows[1], "guide")).snapshot().isEmpty())
                        throw new AssertionError("disconnect lost draft or falsely confirmed transfer");
                } catch (Exception e) { throw new RuntimeException(e); } });
                System.out.println("GuideWorkflowTest passed (review, transfer, matching ACK, memory then save)");
            } finally {
                edt(() -> { if (windows[0] != null) windows[0].dispose(); if (windows[1] != null) windows[1].dispose(); });
                user.close(); mentor.close();
                try (var paths = Files.walk(dir)) { paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> { try { Files.delete(path); } catch (Exception e) { throw new RuntimeException(e); } }); }
            }
        }
    }
}
