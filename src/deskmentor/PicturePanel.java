package deskmentor;

import deskmentor.Wire.Kind;
import deskmentor.Wire.Packet;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;

final class PicturePanel extends JPanel {
    private BufferedImage image;
    private int frame;
    private int highestFrame;
    private Packet pointer;
    private Packet mark;
    private BufferedImage lockedImage;
    private Float lockedX;
    private Float lockedY;

    PicturePanel(Consumer<Packet> annotate) {
        setBackground(new Color(24, 33, 47));
        setPreferredSize(new Dimension(410, 310));
        getAccessibleContext().setAccessibleName("Tampilan bersama");
        if (annotate == null) {
            return;
        }
        setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
        MouseAdapter mouse = new MouseAdapter() {
            private long lastSent;

            @Override public void mouseMoved(MouseEvent event) {
                if (System.nanoTime() - lastSent >= 50_000_000) {
                    lastSent = System.nanoTime();
                    send(event, Kind.POINTER);
                }
            }

            @Override public void mousePressed(MouseEvent event) {
                if (SwingUtilities.isLeftMouseButton(event)) {
                    send(event, Kind.MARK);
                }
            }

            private void send(MouseEvent event, Kind kind) {
                if (lockedImage != null || image == null || frame <= 0) {
                    return;
                }
                Rectangle bounds = imageBounds();
                if (bounds.contains(event.getPoint())) {
                    float x = Math.max(0f, Math.min(1f, (float) (event.getX() - bounds.x) / bounds.width));
                    float y = Math.max(0f, Math.min(1f, (float) (event.getY() - bounds.y) / bounds.height));
                    Packet packet = Packet.mark(kind, frame, x, y);
                    annotate.accept(packet);
                    showAnnotation(packet);
                }
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    void showFrame(int id, BufferedImage image) {
        if (id > 0 && id < highestFrame) {
            return;
        }
        if (id > 0) {
            highestFrame = id;
        }
        frame = id;
        this.image = image;
        pointer = null;
        mark = null;
        repaint();
    }

    void showAnnotation(Packet packet) {
        if (image != null && frame > 0 && packet.frame() == frame) {
            if (packet.kind() == Kind.MARK) {
                mark = packet;
            } else {
                pointer = packet;
            }
            repaint();
        }
    }

    int currentFrame() {
        return frame;
    }

    BufferedImage currentImage() {
        return image;
    }

    void showLockedSnapshot(BufferedImage snapshot, Float x, Float y) {
        lockedImage = snapshot;
        lockedX = x;
        lockedY = y;
        repaint();
    }

    void clearLockedSnapshot() {
        lockedImage = null;
        lockedX = null;
        lockedY = null;
        repaint();
    }

    Rectangle imageBounds() {
        return imageBounds(image);
    }

    private Rectangle imageBounds(BufferedImage target) {
        if (target == null || getWidth() <= 18 || getHeight() <= 18) {
            return new Rectangle();
        }
        double scale = Math.min((double) (getWidth() - 18) / target.getWidth(),
                (double) (getHeight() - 18) / target.getHeight());
        int width = Math.max(1, (int) (target.getWidth() * scale));
        int height = Math.max(1, (int) (target.getHeight() * scale));
        return new Rectangle((getWidth() - width) / 2, (getHeight() - height) / 2, width, height);
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        Graphics2D drawing = (Graphics2D) graphics.create();
        drawing.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        drawing.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        if (lockedImage != null) {
            Rectangle bounds = imageBounds(lockedImage);
            if (!bounds.isEmpty()) {
                drawing.drawImage(lockedImage, bounds.x, bounds.y, bounds.width, bounds.height, null);
                drawing.clip(bounds);
                if (lockedX != null && lockedY != null) {
                    paintRing(drawing, pointX(bounds, lockedX), pointY(bounds, lockedY), 14);
                }
            }
        } else {
            Rectangle bounds = imageBounds(image);
            if (image == null) {
                String label = "Belum ada layar yang dibagikan";
                FontMetrics metrics = drawing.getFontMetrics();
                drawing.setColor(new Color(228, 234, 242));
                drawing.drawString(label, Math.max(8, (getWidth() - metrics.stringWidth(label)) / 2), getHeight() / 2);
            } else if (!bounds.isEmpty()) {
                drawing.drawImage(image, bounds.x, bounds.y, bounds.width, bounds.height, null);
                drawing.clip(bounds);
                if (mark != null) {
                    paintRing(drawing, pointX(bounds, mark.x()), pointY(bounds, mark.y()), 14);
                }
                if (pointer != null) {
                    int x = pointX(bounds, pointer.x());
                    int y = pointY(bounds, pointer.y());
                    drawing.setStroke(new BasicStroke(2.0f));
                    drawing.setColor(new Color(24, 33, 47));
                    drawing.fillOval(x - 5, y - 5, 11, 11);
                    drawing.setColor(new Color(255, 209, 105));
                    drawing.drawOval(x - 5, y - 5, 11, 11);
                }
            }
        }
        drawing.dispose();
    }

    private static int pointX(Rectangle bounds, float normalizedX) {
        return bounds.x + Math.round(normalizedX * (bounds.width - 1));
    }

    private static int pointY(Rectangle bounds, float normalizedY) {
        return bounds.y + Math.round(normalizedY * (bounds.height - 1));
    }

    static void paintRing(Graphics2D graphics, int x, int y, int radius) {
        graphics.setStroke(new BasicStroke(5.0f));
        graphics.setColor(new Color(27, 37, 52));
        graphics.drawOval(x - radius, y - radius, radius * 2, radius * 2);
        graphics.setStroke(new BasicStroke(2.5f));
        graphics.setColor(new Color(255, 209, 105));
        graphics.drawOval(x - radius, y - radius, radius * 2, radius * 2);
    }
}
