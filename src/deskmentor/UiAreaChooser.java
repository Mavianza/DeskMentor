package deskmentor;

import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.util.function.Supplier;
import javax.swing.*;

final class UiAreaChooser {
    static Supplier<BufferedImage> choose(JFrame parent, GraphicsConfiguration configuration,
                                           BufferedImage screenshot) throws AWTException {
        Rectangle screen = configuration.getBounds();
        Robot robot = new Robot(configuration.getDevice());
        BufferedImage preview = Capture.resize(screenshot, 760);
        SelectionPanel selection = new SelectionPanel(preview);

        JPanel prompt = new JPanel(new BorderLayout(0, 8));
        prompt.add(UiTheme.label("Seret pada pratinjau untuk memilih area yang ingin dibagikan."), BorderLayout.NORTH);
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
                graphics.setColor(new Color(0xEE, 0xBA, 0x30, 85));
                graphics.fillRect(box.x, box.y, box.width, box.height);
                graphics.setColor(UiTheme.SECONDARY);
                graphics.drawRect(box.x, box.y, box.width, box.height);
            }
        }
    }
}
