package deskmentor;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.AWTException;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Robot;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.function.Supplier;

final class Capture {
    private static final int IMAGE_EDGE = 1_200;
    // Kualitas JPEG 72% menjaga ukuran stream tetap hemat sekaligus mencegah pergeseran warna gelap saat ekspor panduan.
    private static final float JPEG_QUALITY = 0.72f;
    private static final int JPEG_INITIAL_BUFFER = 64 * 1024;

    static Supplier<BufferedImage> chooseArea(JFrame parent) throws AWTException {
        GraphicsConfiguration configuration = parent.getGraphicsConfiguration();
        Rectangle screen = configuration.getBounds();
        Robot robot = new Robot(configuration.getDevice());
        BufferedImage preview = resize(robot.createScreenCapture(screen), 760);
        SelectionPanel selection = new SelectionPanel(preview);
        JPanel prompt = new JPanel(new BorderLayout(0, 8));
        prompt.add(new JLabel("Seret pada pratinjau untuk memilih area yang ingin dibagikan."), BorderLayout.NORTH);
        prompt.add(selection);
        int answer = JOptionPane.showConfirmDialog(parent, prompt, "Pilih area layar",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) {
            return null;
        }
        Rectangle box = selection.box;
        if (box.width < 12 || box.height < 12) {
            JOptionPane.showMessageDialog(parent, "Pilih area yang lebih besar.");
            return null;
        }
        Rectangle area = new Rectangle(
                screen.x + screen.width * box.x / preview.getWidth(),
                screen.y + screen.height * box.y / preview.getHeight(),
                screen.width * box.width / preview.getWidth(),
                screen.height * box.height / preview.getHeight());
        return () -> robot.createScreenCapture(area);
    }

    private static final class SelectionPanel extends JPanel {
        private final BufferedImage preview;
        private Rectangle box = new Rectangle();

        SelectionPanel(BufferedImage preview) {
            this.preview = preview;
            setPreferredSize(new Dimension(preview.getWidth(), preview.getHeight()));
            setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
            MouseAdapter mouse = new MouseAdapter() {
                private Point start;

                @Override public void mousePressed(MouseEvent event) {
                    if (SwingUtilities.isLeftMouseButton(event)) {
                        start = within(event);
                        box = new Rectangle(start);
                        repaint();
                    }
                }

                @Override public void mouseDragged(MouseEvent event) {
                    if (start != null) {
                        Point end = within(event);
                        box = new Rectangle(Math.min(start.x, end.x), Math.min(start.y, end.y),
                                Math.abs(start.x - end.x), Math.abs(start.y - end.y));
                        repaint();
                    }
                }

                @Override public void mouseReleased(MouseEvent event) {
                    mouseDragged(event);
                    start = null;
                }

                private Point within(MouseEvent event) {
                    return new Point(Math.max(0, Math.min(preview.getWidth(), event.getX())),
                            Math.max(0, Math.min(preview.getHeight(), event.getY())));
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
        }

        @Override protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            graphics.drawImage(preview, 0, 0, null);
            if (!box.isEmpty()) {
                graphics.setColor(new Color(255, 198, 81, 85));
                graphics.fillRect(box.x, box.y, box.width, box.height);
                graphics.setColor(new Color(255, 198, 81));
                graphics.drawRect(box.x, box.y, box.width, box.height);
            }
        }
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
        if (image == null) {
            throw new IOException("Gambar kosong tidak dapat disandi.");
        }
        // Buffer awal 64 KiB mengurangi realokasi array saat menyandi screenshot ke byte[] (Modul 1).
        ByteArrayOutputStream output = new ByteArrayOutputStream(JPEG_INITIAL_BUFFER);
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        if (!writers.hasNext()) {
            throw new IOException("Penyandi JPEG tidak tersedia.");
        }
        ImageWriter writer = writers.next();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(output)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(JPEG_QUALITY);
            }
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return output.toByteArray();
    }

    static BufferedImage decode(byte[] image) throws IOException {
        // Validasi data biner sebelum membuka stream pembacaan gambar agar data kosong/berlebih cepat ditolak.
        if (image == null || image.length == 0 || image.length > Wire.MAX_IMAGE_BYTES) {
            throw new IOException("Ukuran data gambar tidak valid.");
        }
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
