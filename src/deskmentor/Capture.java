package deskmentor;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.swing.JFrame;
import java.awt.AWTException;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.function.Supplier;

final class Capture {
    private static final int IMAGE_EDGE = 1_200;

    // Mendelegasikan dialog pemilihan area ke UiAreaChooser agar tampilan konsisten dengan tema GUI.
    static Supplier<BufferedImage> chooseArea(JFrame parent) throws AWTException {
        return UiAreaChooser.choose(parent);
    }

    static BufferedImage resize(BufferedImage image, int maxEdge) {
        double scale = Math.min(1.0, (double) maxEdge / Math.max(image.getWidth(), image.getHeight()));
        int width = Math.max(1, (int) Math.round(image.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(image.getHeight() * scale));
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = result.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(image, 0, 0, width, height, null);
        graphics.dispose();
        return result;
    }

    static BufferedImage forWire(BufferedImage image) {
        return resize(image, IMAGE_EDGE);
    }

    static byte[] jpeg(BufferedImage image) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "jpg", output)) {
            throw new IOException("Penyandi JPEG tidak tersedia.");
        }
        return output.toByteArray();
    }

    static BufferedImage decode(byte[] image) throws IOException {
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(image))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                throw new IOException("Gambar tidak dapat dibaca.");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                if (reader.getWidth(0) > IMAGE_EDGE || reader.getHeight(0) > IMAGE_EDGE) {
                    throw new IOException("Dimensi gambar terlalu besar.");
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    static BufferedImage audioExample(boolean headset) {
        BufferedImage image = new BufferedImage(860, 510, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        graphics.setColor(new Color(244, 247, 251));
        graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
        graphics.setColor(new Color(22, 32, 49));
        graphics.setFont(new Font("Segoe UI", Font.PLAIN, 18));
        graphics.drawString("Contoh tampilan", 56, 61);
        graphics.setFont(new Font("Segoe UI", Font.BOLD, 40));
        graphics.drawString("Pengaturan suara", 53, 119);
        graphics.setFont(new Font("Segoe UI", Font.BOLD, 25));
        graphics.drawString("Perangkat keluaran", 56, 189);
        option(graphics, 220, "Speaker bawaan", !headset);
        option(graphics, 315, "Headset USB", headset);
        graphics.setColor(new Color(68, 80, 100));
        graphics.setFont(new Font("Segoe UI", Font.PLAIN, 19));
        graphics.drawString("Suara diputar melalui " + (headset ? "headset USB." : "speaker bawaan."), 56, 451);
        graphics.dispose();
        return image;
    }

    private static void option(Graphics2D graphics, int y, String label, boolean selected) {
        graphics.setColor(selected ? new Color(219, 235, 255) : Color.WHITE);
        graphics.fillRoundRect(56, y, 748, 74, 12, 12);
        graphics.setColor(new Color(29, 78, 146));
        graphics.drawOval(77, y + 25, 24, 24);
        if (selected) {
            graphics.fillOval(83, y + 31, 13, 13);
        }
        graphics.setColor(new Color(22, 32, 49));
        graphics.setFont(new Font("Segoe UI", Font.BOLD, 24));
        graphics.drawString(label, 122, y + 47);
    }
}
