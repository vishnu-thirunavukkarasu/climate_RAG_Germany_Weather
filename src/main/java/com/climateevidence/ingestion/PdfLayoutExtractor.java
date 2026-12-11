package com.climateevidence.ingestion;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.PDFTextStripperByArea;
import org.apache.pdfbox.text.TextPosition;
import org.springframework.stereotype.Component;

@Component
public class PdfLayoutExtractor {

    private static final float COLUMN_BODY_TOP_RATIO = 0.16f;
    private static final float COLUMN_BODY_BOTTOM_RATIO = 0.94f;
    private static final float HEADING_TOP_RATIO = 0.07f;
    private static final float CONTENT_MARGIN_RATIO = 0.04f;

    public List<ExtractedPage> extract(Path pdfPath) throws IOException {
        try (PDDocument pdf = Loader.loadPDF(pdfPath.toFile())) {
            List<ExtractedPage> pages = new ArrayList<>(pdf.getNumberOfPages());
            for (int pageIndex = 0; pageIndex < pdf.getNumberOfPages(); pageIndex++) {
                pages.add(extractPage(pdf, pageIndex));
            }
            return List.copyOf(pages);
        }
    }

    private ExtractedPage extractPage(PDDocument pdf, int pageIndex) throws IOException {
        int pageNumber = pageIndex + 1;
        PDPage page = pdf.getPage(pageIndex);
        float pageWidth = page.getMediaBox().getWidth();
        float pageHeight = page.getMediaBox().getHeight();

        ColumnLayoutDetector columnLayout = detectColumnLayout(pdf, pageNumber, pageWidth, pageHeight);
        String positionedText = extractPositionedText(pdf, pageNumber);
        if (columnLayout.hasTwoColumns()) {
            Float fullWidthCaptionY = columnLayout.fullWidthCaptionY();
            float columnBottom = fullWidthCaptionY != null
                    ? Math.min(columnLayout.columnEndY(), fullWidthCaptionY - 2)
                    : pageHeight * COLUMN_BODY_BOTTOM_RATIO;
            return new ExtractedPage(
                    pageNumber,
                    "TWO_COLUMN",
                    extractColumns(
                            page,
                            pageWidth,
                            pageHeight,
                            columnLayout.columnBoundary(),
                            columnBottom
                    ),
                    positionedText
            );
        }

        return new ExtractedPage(
                pageNumber, "SINGLE_FLOW", extractSingleFlow(pdf, pageNumber), positionedText);
    }

    private ColumnLayoutDetector detectColumnLayout(PDDocument pdf, int pageNumber, float pageWidth, float pageHeight)
            throws IOException {
        float bodyTop = pageHeight * COLUMN_BODY_TOP_RATIO;
        float bodyBottom = pageHeight * COLUMN_BODY_BOTTOM_RATIO;

        ColumnLayoutDetector detector = new ColumnLayoutDetector(pageWidth, bodyTop, bodyBottom);
        detector.setSortByPosition(true);
        detector.setStartPage(pageNumber);
        detector.setEndPage(pageNumber);
        detector.getText(pdf);
        return detector;
    }

    private String extractColumns(
            PDPage page,
            float pageWidth,
            float pageHeight,
            float detectedColumnBoundary,
            float detectedColumnBottom) throws IOException {
        int margin = Math.round(pageWidth * CONTENT_MARGIN_RATIO);
        int headingTop = Math.round(pageHeight * HEADING_TOP_RATIO);
        int bodyTop = Math.round(pageHeight * COLUMN_BODY_TOP_RATIO);
        int bodyBottom = Math.round(pageHeight * COLUMN_BODY_BOTTOM_RATIO);
        int columnBoundary = Math.round(detectedColumnBoundary);
        int columnBottom = Math.max(bodyTop, Math.min(bodyBottom, Math.round(detectedColumnBottom)));
        int rightEdge = Math.round(pageWidth) - margin;

        PDFTextStripperByArea areas = new PDFTextStripperByArea();
        areas.setSortByPosition(true);
        areas.addRegion("heading", new Rectangle(
                margin,
                headingTop,
                rightEdge - margin,
                bodyTop - headingTop
        ));
        areas.addRegion("left", new Rectangle(
                margin,
                bodyTop,
                columnBoundary - margin,
                columnBottom - bodyTop
        ));
        areas.addRegion("right", new Rectangle(
                columnBoundary,
                bodyTop,
                rightEdge - columnBoundary,
                columnBottom - bodyTop
        ));
        if (columnBottom < bodyBottom) {
            areas.addRegion("continuation", new Rectangle(
                    margin,
                    columnBottom,
                    rightEdge - margin,
                    bodyBottom - columnBottom
            ));
        }
        areas.extractRegions(page);

        String combined = areas.getTextForRegion("heading")
                + "\n\n"
                + areas.getTextForRegion("left")
                + "\n\n"
                + areas.getTextForRegion("right");
        if (columnBottom < bodyBottom) {
            combined += "\n\n" + areas.getTextForRegion("continuation");
        }
        return normalizeText(combined);
    }

    private String extractSingleFlow(PDDocument pdf, int pageNumber) throws IOException {
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setSortByPosition(true);
        stripper.setStartPage(pageNumber);
        stripper.setEndPage(pageNumber);
        return normalizeText(stripper.getText(pdf));
    }

    /** Keeps PDFTextStripper's visual line boundaries for tables; narrative uses normalized text. */
    private String extractPositionedText(PDDocument pdf, int pageNumber) throws IOException {
        LinePreservingStripper stripper = new LinePreservingStripper();
        stripper.setSortByPosition(true);
        stripper.setStartPage(pageNumber);
        stripper.setEndPage(pageNumber);
        stripper.getText(pdf);
        return stripper.result().strip();
    }

    private String normalizeText(String text) {
        String normalized = text.replace("\u00ad", "");
        normalized = normalized.replaceAll("(?U)(\\p{L})-[ \\t]*\\R[ \\t]*(?=\\p{L})", "$1");
        normalized = normalized.replaceAll("[ \\t]*\\R{2,}[ \\t]*", "___PARAGRAPH_BREAK___");
        normalized = normalized.replaceAll("[ \\t]*\\R[ \\t]*", " ");
        normalized = normalized.replace("___PARAGRAPH_BREAK___", "\n\n");
        normalized = normalized.replaceAll("(?<=[.!?])(?=[\\p{Lu}])", " ");
        normalized = normalized.replaceAll("[ \\t]{2,}", " ");
        return normalized.trim();
    }

    private static final class ColumnLayoutDetector extends PDFTextStripper {

        private final float pageWidth;
        private final float bodyTop;
        private final float bodyBottom;
        private final List<PageLine> candidateLines = new ArrayList<>();
        private final List<PageLine> candidateCaptions = new ArrayList<>();
        private ColumnSplit columnSplit;

        private ColumnLayoutDetector(float pageWidth, float bodyTop, float bodyBottom)
                throws IOException {
            this.pageWidth = pageWidth;
            this.bodyTop = bodyTop;
            this.bodyBottom = bodyBottom;
        }

        @Override
        protected void writeString(String text, List<TextPosition> textPositions) throws IOException {
            if (!text.isBlank() && !textPositions.isEmpty()) {
                float y = textPositions.get(0).getYDirAdj();
                if (y >= bodyTop && y <= bodyBottom) {
                    float minCenterX = Float.MAX_VALUE;
                    float maxCenterX = Float.MIN_VALUE;
                    for (TextPosition position : textPositions) {
                        float centerX = position.getXDirAdj() + position.getWidthDirAdj() / 2.0f;
                        minCenterX = Math.min(minCenterX, centerX);
                        maxCenterX = Math.max(maxCenterX, centerX);
                    }
                    PageLine line = new PageLine(y, minCenterX, maxCenterX, text.strip());
                    if (isFigureOrTableCaption(text)) {
                        candidateCaptions.add(line);
                    }
                    if (text.strip().length() >= 35) {
                        candidateLines.add(line);
                    }
                }
            }
            super.writeString(text, textPositions);
        }

        private boolean hasTwoColumns() {
            columnSplit = findBestColumnSplit();
            return columnSplit != null;
        }

        private Float fullWidthCaptionY() {
            return candidateCaptions.stream()
                    .filter(line -> line.y() >= columnSplit.endY() - 20.0f)
                    .map(PageLine::y)
                    .min(Float::compare)
                    .orElse(null);
        }

        private boolean isFigureOrTableCaption(String text) {
            String normalized = text.stripLeading().toLowerCase(java.util.Locale.ROOT);
            return normalized.startsWith("abb.")
                    || normalized.startsWith("abbildung ")
                    || normalized.startsWith("tab.")
                    || normalized.startsWith("tabelle ");
        }

        private ColumnSplit findBestColumnSplit() {
            float firstBoundary = pageWidth * 0.45f;
            float lastBoundary = pageWidth * 0.55f;
            float step = pageWidth * 0.002f;
            ColumnSplit best = null;
            float bestScore = 0;

            for (float boundary = firstBoundary; boundary <= lastBoundary; boundary += step) {
                float candidateBoundary = boundary;
                List<PageLine> leftLines = candidateLines.stream()
                        .filter(line -> line.maxX() < candidateBoundary)
                        .toList();
                List<PageLine> rightLines = candidateLines.stream()
                        .filter(line -> line.minX() > candidateBoundary)
                        .toList();
                if (leftLines.size() < 5 || rightLines.size() < 5) {
                    continue;
                }

                float leftTop = leftLines.stream().map(PageLine::y).min(Float::compare).orElseThrow();
                float leftBottom = leftLines.stream().map(PageLine::y).max(Float::compare).orElseThrow();
                float rightTop = rightLines.stream().map(PageLine::y).min(Float::compare).orElseThrow();
                float rightBottom = rightLines.stream().map(PageLine::y).max(Float::compare).orElseThrow();
                float shorterSpan = Math.min(leftBottom - leftTop, rightBottom - rightTop);
                float overlap = Math.max(0, Math.min(leftBottom, rightBottom) - Math.max(leftTop, rightTop));
                if (shorterSpan < 50 || overlap / shorterSpan < 0.2f) {
                    continue;
                }

                float score = Math.min(leftLines.size(), rightLines.size()) * (overlap / shorterSpan);
                if (score > bestScore) {
                    bestScore = score;
                    float leftEdge = leftLines.stream().map(PageLine::maxX).max(Float::compare).orElseThrow();
                    float rightEdge = rightLines.stream().map(PageLine::minX).min(Float::compare).orElseThrow();
                    float gutterCenter = (leftEdge + rightEdge) / 2.0f;
                    best = new ColumnSplit(gutterCenter, Math.max(leftBottom, rightBottom) + 18);
                }
            }
            return best;
        }

        private float columnBoundary() {
            return columnSplit.boundary();
        }

        private float columnEndY() {
            return columnSplit.endY();
        }

        private record PageLine(float y, float minX, float maxX, String text) {
        }

        private record ColumnSplit(float boundary, float endY) {
        }
    }

    private static final class LinePreservingStripper extends PDFTextStripper {
        private final StringBuilder output = new StringBuilder();

        private LinePreservingStripper() throws IOException {
        }

        @Override
        protected void writeString(String text, List<TextPosition> textPositions) {
            output.append(text);
        }

        @Override
        protected void writeWordSeparator() {
            output.append(' ');
        }

        @Override
        protected void writeLineSeparator() {
            output.append('\n');
        }

        @Override
        protected void writeParagraphSeparator() {
            output.append('\n');
        }

        private String result() {
            return output.toString().replaceAll("[ \\t]+\\n", "\\n");
        }
    }

    public record ExtractedPage(int pdfPageNumber, String layout, String text, String positionedText) {
    }
}
