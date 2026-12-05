package deskmentor;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;

public class GuideTest {
    public static void main(String[] args) throws Exception {
        BufferedImage image = new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB);
        Guide guide = new Guide();
        Guide automatic = new Guide();
        check(automatic.record("mark-1", new Guide.Step(image, 0.5f, 0.5f, "")), "marked screenshot needs no chat");
        image.setRGB(10, 10, 0xffffff);
        check((automatic.snapshot().get(0).image().getRGB(10, 10) & 0xffffff) == 0,
                "marked screenshot survives the next frame");
        image.setRGB(10, 10, 0);
        Guide marks = new Guide();
        marks.recordMarked(1, new Guide.Step(image, .2f, .2f, ""));
        marks.markExported(marks.snapshot());
        marks.recordMarked(1, new Guide.Step(image, .8f, .8f, ""));
        check(marks.snapshot().size() == 1 && marks.snapshot().get(0).x() == .8f && marks.hasUnexported(),
                "new mark replaces same frame and becomes unexported");
        check(guide.record("step-1", new Guide.Step(image, null, null, "First")), "first record");
        image.setRGB(50, 32, 0xffffff);
        check(!guide.record("step-1", new Guide.Step(image, null, null, "duplicate")), "duplicate rejected");
        check(guide.hasUnexported(), "new step unexported");
        var snapshot = guide.snapshot();
        check(guide.record("step-2", new Guide.Step(image, 0.5f, 0.5f, "Second")), "second record");
        Path dir = Files.createTempDirectory("deskmentor-guide-test-");
        try {
            Path target = dir.resolve("guide.html");
            Guide.write(target, snapshot);
            guide.markExported(snapshot);
            check(guide.hasUnexported(), "new step remains unexported");
            String html = Files.readString(target);
            check(html.contains("First") && !html.contains("duplicate"), "saved text");
            String encoded = html.split("data:image/jpeg;base64,")[1].split("\"")[0];
            BufferedImage rendered = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(encoded)));
            check((rendered.getRGB(50, 32) & 0xffffff) == 0, "unmarked snapshot is independent of source changes");
            Files.writeString(dir.resolve("blocker"), "file");
            try { Guide.write(dir.resolve("blocker").resolve("x.html"), guide.snapshot()); throw new AssertionError("failure expected"); }
            catch (java.io.IOException expected) { }
            check(guide.hasUnexported(), "failure retains pending steps");
            byte[] received = "<html>tutorial final</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            Path saved = dir.resolve("received.html");
            Guide.saveReceived(saved, received);
            check(java.util.Arrays.equals(received, Files.readAllBytes(saved)), "received HTML saved unchanged");
            try { Guide.saveReceived(dir.resolve("blocker").resolve("received.html"), received); throw new AssertionError("save failure expected"); }
            catch (java.io.IOException expected) { }
            check(java.util.Arrays.equals(received, Files.readAllBytes(saved)), "failed save retains earlier file");
            Path marked = dir.resolve("marked.html");
            Guide.write(marked, guide.snapshot());
            String markedHtml = Files.readString(marked);
            check(markedHtml.contains("Second"), "marked step exported");
            String markedData = markedHtml.split("data:image/jpeg;base64,")[2].split("\"")[0];
            BufferedImage markedImage = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(markedData)));
            check((markedImage.getRGB(68, 50) & 0xffffff) != 0, "marker visible in exported image");
            guide.markExported(guide.snapshot());
            check(!guide.hasUnexported(), "successful export clears pending status");
        } finally {
            try (var files = Files.walk(dir)) { files.sorted(java.util.Comparator.reverseOrder()).forEach(p -> { try { Files.delete(p); } catch (Exception e) { throw new RuntimeException(e); } }); }
        }
        System.out.println("GuideTest passed");
    }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
