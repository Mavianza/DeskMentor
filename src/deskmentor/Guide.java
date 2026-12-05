package deskmentor;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Objects;
import java.util.HashMap;
import java.util.Map;

final class Guide {
    record Step(BufferedImage image, Float x, Float y, String text) {
        Step {
            Objects.requireNonNull(image);
            if (text == null || (x == null) != (y == null)
                    || (x != null && (!(x >= 0 && x <= 1) || !(y >= 0 && y <= 1)))) {
                throw new IllegalArgumentException("Langkah tidak valid.");
            }
        }
    }

    private final List<Step> steps = new ArrayList<>();
    private final Set<String> recordedIds = new HashSet<>();
    private final Map<Integer, Integer> markedFrames = new HashMap<>();
    private int exportedCount;

    boolean record(String id, Step step) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("ID langkah diperlukan.");
        Objects.requireNonNull(step);
        if (recordedIds.contains(id)) return false;
        steps.add(copyStep(step));
        recordedIds.add(id);
        return true;
    }

    void recordMarked(int frame, Step step) {
        Integer index = markedFrames.get(frame);
        if (index == null) {
            record("frame-" + frame, step);
            markedFrames.put(frame, steps.size() - 1);
        } else {
            steps.set(index, copyStep(step));
            exportedCount = Math.min(exportedCount, index);
        }
    }

    private static Step copyStep(Step step) {
        BufferedImage image = new BufferedImage(step.image().getWidth(), step.image().getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.drawImage(step.image(), 0, 0, null);
        graphics.dispose();
        return new Step(image, step.x(), step.y(), step.text());
    }

    List<Step> snapshot() { return List.copyOf(steps); }
    boolean hasUnexported() { return exportedCount < steps.size(); }
    void markExported(List<Step> snapshot) {
        if (snapshot.size() > steps.size() || !steps.subList(0, snapshot.size()).equals(snapshot)) {
            throw new IllegalArgumentException("Daftar ekspor tidak sesuai.");
        }
        exportedCount = Math.max(exportedCount, snapshot.size());
    }

    static void write(Path target, List<Step> steps) throws IOException {
        Path directory = target.toAbsolutePath().getParent();
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, ".deskmentor-", ".tmp");
        try {
            writeHtml(temporary, steps);
            Files.move(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static void saveReceived(Path target, byte[] html) throws IOException {
        Path absolute = target.toAbsolutePath();
        Path temporary = Files.createTempFile(absolute.getParent(), ".deskmentor-", ".tmp");
        try {
            Files.write(temporary, html);
            Files.move(temporary, absolute, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void writeHtml(Path target, List<Step> steps) throws IOException {
        try (BufferedWriter out = Files.newBufferedWriter(target, StandardCharsets.UTF_8)) {
            out.write("""
                    <!doctype html>
                    <html lang="id">
                    <head>
                      <meta charset="utf-8">
                      <meta name="viewport" content="width=device-width, initial-scale=1">
                      <title>Panduan DeskMentor</title>
                      <style>
                        body{max-width:900px;margin:40px auto;padding:0 20px;font:16px/1.6 system-ui,sans-serif;color:#1b2534}
                        li{margin:1.5em 0} img{display:block;max-width:100%;height:auto;border:1px solid #c4ceda}
                      </style>
                    </head>
                    <body><main><h1>Panduan DeskMentor</h1><ol>
                    """);
            for (Step step : steps) {
                BufferedImage image = Capture.forWire(step.image());
                Graphics2D graphics = image.createGraphics();
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (step.x() != null) {
                    PicturePanel.paintRing(graphics, Math.round(step.x() * (image.getWidth() - 1)),
                            Math.round(step.y() * (image.getHeight() - 1)), 18);
                }
                graphics.dispose();
                String data = Base64.getEncoder().encodeToString(Capture.jpeg(image));
                out.write("<li>");
                if (!step.text().isBlank()) out.write("<p>" + escape(step.text()) + "</p>");
                out.write("\n");
                out.write("<img alt=\"" + (step.x() == null ? "Tangkapan layar langkah" : "Tangkapan layar dengan tanda langkah") + "\" width=\"" + image.getWidth()
                        + "\" height=\"" + image.getHeight() + "\" src=\"data:image/jpeg;base64,");
                out.write(data);
                out.write("\"></li>\n");
            }
            out.write("</ol></main></body></html>\n");
        }
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("\r\n", "<br>").replace("\n", "<br>");
    }
}
