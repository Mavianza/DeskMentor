package deskmentor;

import deskmentor.Wire.*;

import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;
import javax.swing.*;

final class UiPicturePanel extends JPanel {
    private static final float POINTER_EPSILON = 0.002f;
    private BufferedImage image;
    private int frame;
    private Packet pointer;
    private Packet mark;

    UiPicturePanel(Consumer<Packet> annotate) {
        setBackground(UiTheme.CANVAS_BG);
        setPreferredSize(new Dimension(430, 320));
        getAccessibleContext().setAccessibleName("Tampilan bersama");
        if (annotate == null) {
            return;
        }
        setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
        MouseAdapter mouse = new MouseAdapter() {
            private long lastSent;
            private int lastFrame = -1;
            private float lastX = -1f;
            private float lastY = -1f;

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
                Rectangle bounds = imageBounds();
                if (bounds.contains(event.getPoint())) {
                    float x = (float) (event.getX() - bounds.x) / bounds.width;
                    float y = (float) (event.getY() - bounds.y) / bounds.height;
                    if (kind == Kind.POINTER) {
                        if (frame == lastFrame
                                && Math.abs(x - lastX) <= POINTER_EPSILON
                                && Math.abs(y - lastY) <= POINTER_EPSILON) {
                            return;
                        }
                        lastFrame = frame;
                        lastX = x;
                        lastY = y;
                    }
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
        frame = id;
        this.image = image;
        pointer = null;
        mark = null;
        repaint();
    }

    void showAnnotation(Packet packet) {
        if (image != null && packet.frame() == frame) {
            if (packet.kind() == Kind.MARK) {
                mark = packet;
            } else {
                pointer = packet;
            }
            repaint();
        }
    }

    Rectangle imageBounds() {
        if (image == null || getWidth() <= 18 || getHeight() <= 18) {
            return new Rectangle();
        }
        double scale = Math.min((double) (getWidth() - 18) / image.getWidth(),
                (double) (getHeight() - 18) / image.getHeight());
        int width = Math.max(1, (int) (image.getWidth() * scale));
        int height = Math.max(1, (int) (image.getHeight() * scale));
        return new Rectangle((getWidth() - width) / 2, (getHeight() - height) / 2, width, height);
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        Graphics2D drawing = (Graphics2D) graphics.create();
        drawing.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        drawing.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        Rectangle bounds = imageBounds();
        if (image == null) {
            String label = "Belum ada layar yang dibagikan";
            drawing.setFont(UiTheme.font(Font.PLAIN, 13f));
            FontMetrics metrics = drawing.getFontMetrics();
            drawing.setColor(new Color(0xDCE5E1));
            drawing.drawString(label, Math.max(8, (getWidth() - metrics.stringWidth(label)) / 2), getHeight() / 2);
        } else {
            drawing.drawImage(image, bounds.x, bounds.y, bounds.width, bounds.height, null);
            drawing.clip(bounds);
            if (mark != null) {
                paintRing(drawing, pointX(bounds, mark), pointY(bounds, mark), 14);
            }
            if (pointer != null) {
                int x = pointX(bounds, pointer);
                int y = pointY(bounds, pointer);
                drawing.setStroke(new BasicStroke(2.0f));
                drawing.setColor(UiTheme.PRIMARY);
                drawing.fillOval(x - 5, y - 5, 11, 11);
                drawing.setColor(UiTheme.SECONDARY);
                drawing.drawOval(x - 5, y - 5, 11, 11);
            }
        }
        drawing.dispose();
    }

    private static int pointX(Rectangle bounds, Packet packet) {
        return bounds.x + Math.round(packet.x() * (bounds.width - 1));
    }

    private static int pointY(Rectangle bounds, Packet packet) {
        return bounds.y + Math.round(packet.y() * (bounds.height - 1));
    }

    static void paintRing(Graphics2D graphics, int x, int y, int radius) {
        graphics.setStroke(new BasicStroke(5.0f));
        graphics.setColor(UiTheme.PRIMARY);
        graphics.drawOval(x - radius, y - radius, radius * 2, radius * 2);
        graphics.setStroke(new BasicStroke(2.5f));
        graphics.setColor(UiTheme.SECONDARY);
        graphics.drawOval(x - radius, y - radius, radius * 2, radius * 2);
    }
}