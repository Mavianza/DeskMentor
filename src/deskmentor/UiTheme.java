package deskmentor;

import java.awt.*;
import java.awt.event.*;
import javax.swing.*;
import javax.swing.border.*;

final class UiTheme {
    // Palet warna utama & sekunder
    static final Color PRIMARY = new Color(0x00523F);
    static final Color PRIMARY_HOVER = new Color(0x003D2F);
    static final Color SECONDARY = new Color(0xEEBA30);
    static final Color SECONDARY_HOVER = new Color(0xD9A520);

    // Warna teks
    static final Color TEXT_PRIMARY = new Color(0x000000);
    static final Color TEXT_SECONDARY = new Color(0x5D5D5D);

    // Warna latar, kartu, batas, dan kanvas layar
    static final Color BACKGROUND = new Color(0xF5F7F6);
    static final Color SURFACE = Color.WHITE;
    static final Color BORDER = new Color(0xD4DCD9);
    static final Color CANVAS_BG = new Color(0x13221D);

    private static final String FONT_FAMILY = resolveFont();

    private static String resolveFont() {
        String[] available = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
        for (String name : available) {
            if (name.equalsIgnoreCase("Poppins")) {
                return name;
            }
        }
        return "Segoe UI";
    }

    static Font font(int style, float size) {
        return new Font(FONT_FAMILY, style, Math.round(size));
    }

    static JLabel heading(String text) {
        JLabel label = new JLabel(text);
        label.setFont(font(Font.BOLD, 26f));
        label.setForeground(PRIMARY);
        return label;
    }

    static JLabel sectionTitle(String text) {
        JLabel label = new JLabel(text);
        label.setFont(font(Font.BOLD, 13f));
        label.setForeground(TEXT_PRIMARY);
        return label;
    }

    static JLabel label(String text) {
        JLabel label = new JLabel(text);
        label.setFont(font(Font.PLAIN, 13f));
        label.setForeground(TEXT_PRIMARY);
        return label;
    }

    static JLabel secondaryLabel(String text) {
        JLabel label = new JLabel(text);
        label.setFont(font(Font.PLAIN, 12f));
        label.setForeground(TEXT_SECONDARY);
        return label;
    }

    static JTextField textField(String initial, int columns) {
        JTextField field = new JTextField(initial, columns);
        field.setFont(font(Font.PLAIN, 13f));
        field.setForeground(TEXT_PRIMARY);
        field.setCaretColor(PRIMARY);
        field.setBackground(SURFACE);
        Border normal = BorderFactory.createCompoundBorder(
                new LineBorder(BORDER, 1, true),
                BorderFactory.createEmptyBorder(7, 10, 7, 10));
        Border focused = BorderFactory.createCompoundBorder(
                new LineBorder(PRIMARY, 2, true),
                BorderFactory.createEmptyBorder(6, 9, 6, 9));
        field.setBorder(normal);
        field.addFocusListener(new FocusAdapter() {
            @Override public void focusGained(FocusEvent e) { field.setBorder(focused); }
            @Override public void focusLost(FocusEvent e) { field.setBorder(normal); }
        });
        return field;
    }

    static JCheckBox checkBox(String text) {
        JCheckBox box = new JCheckBox(text);
        box.setFont(font(Font.PLAIN, 12.5f));
        box.setForeground(TEXT_SECONDARY);
        box.setOpaque(false);
        box.setFocusPainted(false);
        box.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return box;
    }

    static JButton primaryButton(String text) {
        return new StyledButton(text, PRIMARY, PRIMARY_HOVER, Color.WHITE, null);
    }

    static JButton secondaryButton(String text) {
        return new StyledButton(text, SECONDARY, SECONDARY_HOVER, TEXT_PRIMARY, null);
    }

    static JButton outlineButton(String text) {
        return new StyledButton(text, SURFACE, new Color(0xEAF1EE), PRIMARY, PRIMARY);
    }

    private static final class StyledButton extends JButton {
        private final Color baseBg;
        private final Color hoverBg;
        private final Color baseFg;
        private final Color outline;
        private boolean hovered;

        StyledButton(String text, Color baseBg, Color hoverBg, Color fg, Color outline) {
            super(text);
            this.baseBg = baseBg;
            this.hoverBg = hoverBg;
            this.baseFg = fg;
            this.outline = outline;
            setFont(font(Font.BOLD, 12.5f));
            setForeground(fg);
            setFocusPainted(false);
            setBorderPainted(false);
            setContentAreaFilled(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 14));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hovered = false; repaint(); }
            });
        }

        @Override
        public void setEnabled(boolean enabled) {
            super.setEnabled(enabled);
            setForeground(enabled ? baseFg : TEXT_SECONDARY);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int arc = 10;
            Color fill = !isEnabled() ? new Color(0xE3E7E5) : (hovered ? hoverBg : baseBg);
            g2.setColor(fill);
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), arc, arc);
            if (outline != null && isEnabled()) {
                g2.setColor(outline);
                g2.setStroke(new BasicStroke(1.5f));
                g2.drawRoundRect(1, 1, getWidth() - 2, getHeight() - 2, arc, arc);
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }
}
