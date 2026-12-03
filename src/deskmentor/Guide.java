package deskmentor;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

final class Guide {
    record Step(BufferedImage image, float x, float y, String text) { }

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
                UiPicturePanel.paintRing(graphics, Math.round(step.x() * (image.getWidth() - 1)),
                        Math.round(step.y() * (image.getHeight() - 1)), 18);
                graphics.dispose();
                String data = Base64.getEncoder().encodeToString(Capture.jpeg(image));
                out.write("<li><p>" + escape(step.text()) + "</p>\n");
                out.write("<img alt=\"Tangkapan layar dengan tanda langkah\" width=\"" + image.getWidth()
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
