package com.climateevidence.ingestion;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

/** Creates inspectable, source-cited chunks before embeddings or a vector store are added. */
@Service
public class ChunkPreviewService {

    private static final int MAX_WORDS = 180;
    private static final int OVERLAP_WORDS = 25;
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?])\\s+");
    private static final Pattern NUMBER_TOKEN = Pattern.compile("(?<!\\p{L})[-+]?\\d+(?:[.,]\\d+)*");
    private static final Pattern LETTER_TOKEN = Pattern.compile("\\p{L}{2,}");
    private static final Pattern CAPTION_LABEL =
            Pattern.compile("(?i)\\b(?:Abb\\.|Tab\\.)\\s*\\d+\\s*:|\\b(?:Abbildung|Tabelle)\\s+\\d+\\s*:");
    private static final Pattern MONTH_OR_SEASON_IN_TEXT = Pattern.compile(
            "(?iu)(?<!\\p{L})(Jan(?:uar)?|Feb(?:ruar)?|März|Mrz|Apr(?:il)?|Mai|Jun(?:i)?|Jul(?:i)?|"
                    + "Aug(?:ust)?|Sep(?:tember)?|Okt(?:ober)?|Nov(?:ember)?|Dez(?:ember)?|"
                    + "Frühling|Sommer|Herbst|Winter|Jahr)(?:\\s+(\\d{4}/\\d{2}))?(?!\\p{L})");
    private static final Pattern REPORT_YEAR_RANGE = Pattern.compile("\\b\\d{4}/\\d{2}\\b");
    private static final Pattern STATE_ROW = Pattern.compile(
            "(?iu)^(Baden-Württemberg|Bayern|Berlin|Brandenburg|Bremen|Hamburg|Hessen|"
                    + "Mecklenburg-Vorpommern|Niedersachsen|Nordrhein-Westfalen|Rheinland-Pfalz|"
                    + "Saarland|Sachsen(?:-Anhalt)?|Schleswig-Holstein|Thüringen|Deutschland)\\b.*$");
    private static final List<String> GERMAN_REGIONS_IN_REPORT_ORDER = List.of(
            "Hamburg", "Bremen", "Berlin", "Schleswig-Holstein", "Niedersachsen",
            "Nordrhein-Westfalen", "Rheinland-Pfalz", "Saarland", "Baden-Württemberg",
            "Hessen", "Bayern", "Mecklenburg-Vorpommern", "Brandenburg", "Sachsen-Anhalt",
            "Sachsen", "Thüringen", "Deutschland");
    private static final List<String> DAY_METRICS = List.of(
            "Ice days", "Frost days", "Summer days", "Hot days",
            "Days with at least 10 mm precipitation", "Days with at least 20 mm precipitation",
            "Days with at least 30 mm precipitation", "Days with snow cover");
    private static final Pattern SUMMARY_METRIC = Pattern.compile(
            "(?iu)(Temperatur|Niederschlagshöhe|Sonnenscheindauer)\\s*[:\\t ]*"
                    + "([-+]?\\d+(?:[.,]\\d+)?)\\s*(°C|mm|h)\\s*"
                    + "\\(\\s*([-+]?\\d+(?:[.,]\\d+)?)\\s*(°C|mm|h)\\s*\\)");

    public List<PreviewChunk> createChunks(
            int year,
            String sourceFile,
            List<PdfLayoutExtractor.ExtractedPage> pages) {
        List<PreviewChunk> chunks = new ArrayList<>();
        String currentSection = "";

        for (PdfLayoutExtractor.ExtractedPage page : pages) {
            PageKind pageKind = classifyPage(page.text());
            if (pageKind != PageKind.NAVIGATION) {
                currentSection = sectionForPage(page.text(), currentSection, year);
            }

            if (pageKind == PageKind.TABLE_RAW
                    || pageKind == PageKind.NAVIGATION
                    || pageKind == PageKind.DOCUMENT_METADATA
                    || pageKind == PageKind.FIGURE_PAGE) {
                if (pageKind == PageKind.TABLE_RAW) {
                    List<String> rows = page.pdfPageNumber() == 8
                            ? extractSummaryTableRows(page.text(), year)
                            : page.pdfPageNumber() == 27
                                    ? List.of(rankingReviewText(page.text(), page.positionedText()))
                                    : extractLabeledTableRows(page.text(), page.positionedText());
                    if (rows.size() >= 3) {
                        int rowNumber = 1;
                        for (String row : rows) {
                            String chunkId = "%d-p%04d-row%02d".formatted(
                                    year, page.pdfPageNumber(), rowNumber++);
                            boolean verifiedAnnualPrecipitationRow = year == 2025
                                    && page.pdfPageNumber() == 15
                                    && row.contains("Tab. 2: Gebietsmittel der Niederschlagshöhe für 2025")
                                    && row.contains("Row: Jahr |");
                            boolean verifiedAnnualTemperatureRow = (year == 2024 || year == 2025)
                                    && page.pdfPageNumber() == 14
                                    && row.contains("Tab. 1: Gebietsmittel der Temperatur für " + year)
                                    && row.contains("Row: Jahr |");
                            boolean precipitationTableOnPage15 = year == 2025
                                    && page.pdfPageNumber() == 15
                                    && row.contains("Tab. 2: Gebietsmittel der Niederschlagshöhe für 2025");
                            String chunkText = precipitationTableOnPage15
                                    ? clarifyPage15PrecipitationRow(row)
                                    : verifiedAnnualTemperatureRow
                                            ? clarifyPage14AnnualTemperatureRow(row)
                                            : row;
                            chunks.add(new PreviewChunk(
                                    chunkId,
                                    year,
                                    sourceFile,
                                    page.pdfPageNumber(),
                                    page.pdfPageNumber(),
                                    page.layout(),
                                    currentSection,
                                    verifiedAnnualPrecipitationRow || verifiedAnnualTemperatureRow
                                            ? "TABLE_ROW_VERIFIED" : "TABLE_ROW_REVIEW",
                                    verifiedAnnualPrecipitationRow || verifiedAnnualTemperatureRow,
                                    wordCount(chunkText),
                                    chunkText));
                        }
                        continue;
                    }
                    if (page.pdfPageNumber() == 27 && !rows.isEmpty()) {
                        chunks.add(new PreviewChunk(
                                "%d-p%04d-review01".formatted(year, page.pdfPageNumber()),
                                year, sourceFile, page.pdfPageNumber(), page.pdfPageNumber(), page.layout(),
                                currentSection, "TABLE_RANKING_REVIEW", false,
                                wordCount(rows.get(0)), rows.get(0)));
                        continue;
                    }
                }
                chunks.add(pageChunk(year, sourceFile, page, currentSection, pageKind));
                continue;
            }

            int chunkNumberOnPage = 1;
            for (String paragraph : joinBrokenParagraphs(page.text())) {
                PageKind paragraphKind = isCaption(paragraph) ? PageKind.FIGURE_CAPTION : PageKind.NARRATIVE;
                for (String piece : splitParagraph(paragraph)) {
                    chunks.add(new PreviewChunk(
                            "%d-p%04d-c%02d".formatted(year, page.pdfPageNumber(), chunkNumberOnPage++),
                            year,
                            sourceFile,
                            page.pdfPageNumber(),
                            page.pdfPageNumber(),
                            page.layout(),
                            currentSection,
                            paragraphKind.name(),
                            isRecommendedForIndexing(paragraphKind),
                            wordCount(piece),
                            piece));
                }
            }
        }
        return List.copyOf(mergePageBoundaryContinuations(chunks));
    }

    /**
     * Rejoins table labels with adjacent numeric lines. DWD monthly tables place the
     * month name between the value and uncertainty lines in PDF reading order.
     */
    private List<String> extractLabeledTableRows(String pageText, String positionedText) {
        List<String> positionedLines = mergeWrappedPeriodLabels(positionedText.lines()
                .map(line -> line.replaceAll("\\p{Cf}", "").replaceAll("\\s+", " ").strip())
                .filter(line -> !line.isEmpty())
                .toList());
        List<String> rows = new ArrayList<>();
        String context = tableContext(pageText);
        String regionOrder = detectedRegionOrder(pageText);
        for (String line : positionedLines) {
            Matcher state = STATE_ROW.matcher(line);
            if (state.matches() && countMatches(NUMBER_TOKEN, line) >= 10) {
                String stateValues = line.substring(state.end(1)).strip();
                rows.add(formatDayMetricRow(context, state.group(1), stateValues));
            }
        }

        List<TableEvent> events = tableEvents(positionedLines);
        for (int i = 0; i < events.size(); i++) {
            TableEvent event = events.get(i);
            if (event.label() == null) continue;
            String values = event.vector() != null
                    ? event.vector()
                    : i > 0 ? events.get(i - 1).vector() : null;
            String secondary = i + 1 < events.size() ? events.get(i + 1).vector() : null;
            if (event.vector() == null && event.label().toLowerCase(Locale.ROOT).startsWith("winter")
                    && i + 2 < events.size()
                    && events.get(i + 1).vector() != null && events.get(i + 2).vector() != null) {
                values = events.get(i + 1).vector();
                secondary = events.get(i + 2).vector();
            }
            if (values != null && secondary != null) {
                rows.add(formatTableRow(context, regionOrder, event.label(), values, secondary));
            }
        }
        return rows;
    }

    private String clarifyPage15PrecipitationRow(String row) {
        String clarified = "Table key: first value is precipitation in mm (white row); "
                + "second value is the ratio to the 1961-1990 reference period in percent (light blue row).\n"
                + row.replace(" (second line: ", " (referencePeriodPercent: ");
        return clarified.replaceAll("\\(referencePeriodPercent: ([^)]+)\\)",
                "(referencePeriodPercent: $1%)");
    }

    private String clarifyPage14AnnualTemperatureRow(String row) {
        return "Table key: first value is annual mean temperature in °C (white row); "
                + "value in parentheses is the temperature anomaly in K versus 1961–1990 (light blue row).\n"
                + row;
    }

    private String formatDayMetricRow(String context, String region, String valueLine) {
        List<String> values = numberTokens(valueLine);
        if (values.size() != DAY_METRICS.size() * 2) {
            return formatTableRow(context, "", region, valueLine, "");
        }
        StringBuilder row = new StringBuilder();
        if (!context.isBlank()) row.append(context).append('\n');
        row.append("Region: ").append(region).append(" | ");
        for (int index = 0; index < DAY_METRICS.size(); index++) {
            if (index > 0) row.append("; ");
            row.append(DAY_METRICS.get(index)).append(": ")
                    .append(values.get(index * 2)).append(" days; relative to 1961–1990: ")
                    .append(values.get(index * 2 + 1)).append('%');
        }
        return row.toString();
    }

    /** Converts the compact annual/seasonal summary into one labeled chunk per period. */
    private List<String> extractSummaryTableRows(String pageText, int year) {
        List<String> rows = new ArrayList<>();
        String context = "Klimastatistik Deutschland " + year
                + " im Detail. Values are report-year values and 1961–1990 reference-period means.";
        List<String> metrics = new ArrayList<>();
        Matcher metricMatcher = SUMMARY_METRIC.matcher(pageText.replace('\u00a0', ' '));
        while (metricMatcher.find()) {
            metrics.add("%s: %s %s (1961–1990 mean: %s %s)".formatted(
                    metricName(metricMatcher.group(1)), metricMatcher.group(2), metricMatcher.group(3),
                    metricMatcher.group(4), metricMatcher.group(5)));
        }
        if (metrics.size() != 15) return rows;
        addSummaryPeriod(rows, context, "Year " + year, metrics.subList(0, 3));
        addPairedSummaryPeriods(rows, context, "Spring " + year, "Autumn " + year,
                metrics.subList(3, 9));
        addPairedSummaryPeriods(rows, context, "Summer " + year, "Winter " + (year - 1) + "/" + year,
                metrics.subList(9, 15));
        return rows;
    }

    /** The source lays out each metric as a left/right season pair. */
    private void addPairedSummaryPeriods(
            List<String> rows, String context, String leftPeriod, String rightPeriod, List<String> metrics) {
        if (metrics.size() != 6) return;
        List<String> left = new ArrayList<>();
        List<String> right = new ArrayList<>();
        for (int index = 0; index < metrics.size(); index += 2) {
            left.add(metrics.get(index));
            right.add(metrics.get(index + 1));
        }
        addSummaryPeriod(rows, context, leftPeriod, left);
        addSummaryPeriod(rows, context, rightPeriod, right);
    }

    private void addSummaryPeriod(List<String> rows, String context, String period, List<String> metrics) {
        if (metrics.size() < 3) return;
        rows.add(context + "\nPeriod: " + period + " | " + String.join("; ", metrics.subList(0, 3)));
    }

    private String metricName(String sourceLabel) {
        return switch (sourceLabel.toLowerCase(Locale.ROOT)) {
            case "temperatur" -> "Temperature";
            case "niederschlagshöhe" -> "Precipitation";
            case "sonnenscheindauer" -> "Sunshine duration";
            default -> sourceLabel;
        };
    }

    private List<TableEvent> tableEvents(List<String> lines) {
        List<TableEvent> events = new ArrayList<>();
        for (int lineIndex = 0; lineIndex < lines.size(); lineIndex++) {
            String rawBlock = lines.get(lineIndex);
            String block = rawBlock.replaceAll("(?U)(\\p{L})-\\R(?=\\p{L})", "$1");
            String label = block.replace('\u00a0', ' ').replaceAll("\\p{Cf}", "")
                    .replaceAll("\\s+", " ").strip();
            Matcher labelMatcher = Pattern.compile(
                    "(?iu)^(Jan(?:uar)?|Feb(?:ruar)?|März|Mrz|Apr(?:il)?|Mai|Jun(?:i)?|Jul(?:i)?|"
                            + "Aug(?:ust)?|Sep(?:tember)?|Okt(?:ober)?|Nov(?:ember)?|Dez(?:ember)?|"
                            + "Frühling|Früh-|Sommer|Som-|Herbst|Winter|Jahr)(?:\\s+(\\d{4}/\\d{2}))?"
            ).matcher(label);
            if (labelMatcher.lookingAt()) {
                String period = normalizePeriodLabel(labelMatcher.group(1))
                        + (labelMatcher.group(2) == null ? "" : " " + labelMatcher.group(2));
                List<String> sameLineValues = numberTokens(REPORT_YEAR_RANGE
                        .matcher(label.substring(labelMatcher.end()).strip()).replaceAll(" "));
                if (sameLineValues.size() == GERMAN_REGIONS_IN_REPORT_ORDER.size()
                        && areClimateDataValues(sameLineValues)) {
                    events.add(new TableEvent(lineIndex, period, String.join(" ", sameLineValues)));
                } else {
                    events.add(new TableEvent(lineIndex, period, null));
                }
                continue;
            }
            List<String> values = numberTokens(REPORT_YEAR_RANGE.matcher(block).replaceAll(" "));
            if (values.size() == GERMAN_REGIONS_IN_REPORT_ORDER.size()
                    && areClimateDataValues(values)) {
                events.add(new TableEvent(lineIndex, null, String.join(" ", values)));
            }
        }
        return events;
    }

    private String normalizePeriodLabel(String label) {
        return switch (label.toLowerCase(Locale.ROOT)) {
            case "früh-" -> "Frühling";
            case "som-" -> "Sommer";
            default -> label;
        };
    }

    private List<String> mergeWrappedPeriodLabels(List<String> lines) {
        List<String> merged = new ArrayList<>();
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index);
            if ((line.equalsIgnoreCase("Früh-") || line.equalsIgnoreCase("Som-"))
                    && index + 1 < lines.size()) {
                String next = lines.get(index + 1);
                if (line.equalsIgnoreCase("Früh-") && next.equalsIgnoreCase("ling")) {
                    merged.add("Frühling");
                    index++;
                    continue;
                }
                if (line.equalsIgnoreCase("Som-") && next.equalsIgnoreCase("mer")) {
                    merged.add("Sommer");
                    index++;
                    continue;
                }
            }
            merged.add(line);
        }
        return merged;
    }

    private String rankingReviewText(String pageText, String positionedText) {
        String context = tableContext(pageText);
        String rawTable = positionedText.lines().map(String::strip).filter(line -> !line.isEmpty())
                .collect(java.util.stream.Collectors.joining("\n"));
        return (context.isBlank() ? "" : context + "\n")
                + "Ranking table retained as one review chunk because PDF text order interleaves the five "
                + "period columns; rank-to-year-to-temperature associations need visual verification.\n"
                + rawTable;
    }

    private boolean areClimateDataValues(List<String> values) {
        for (String value : values) {
            try {
                double numericValue = Double.parseDouble(value.replace(',', '.'));
                if (!Double.isFinite(numericValue) || Math.abs(numericValue) >= 1000) return false;
            } catch (NumberFormatException exception) {
                return false;
            }
        }
        return true;
    }

    private String formatTableRow(
            String context, String regionOrder, String label, String values, String secondary) {
        StringBuilder text = new StringBuilder();
        if (!context.isBlank()) text.append(context).append("\n");
        List<String> valueTokens = numberTokens(values);
        List<String> secondaryTokens = numberTokens(secondary);
        if (!regionOrder.isBlank() && valueTokens.size() == GERMAN_REGIONS_IN_REPORT_ORDER.size()) {
            text.append("Row: ").append(label).append(" | ");
            for (int i = 0; i < valueTokens.size(); i++) {
                if (i > 0) text.append("; ");
                text.append(GERMAN_REGIONS_IN_REPORT_ORDER.get(i)).append(": ").append(valueTokens.get(i));
                if (secondaryTokens.size() == valueTokens.size()) {
                    text.append(" (second line: ").append(secondaryTokens.get(i)).append(')');
                }
            }
        } else {
            text.append("Row: ").append(label).append(" | values: ").append(values);
            if (!secondary.isBlank()) text.append(" | second line: ").append(secondary);
        }
        return text.toString();
    }

    private List<String> numberTokens(String text) {
        List<String> tokens = new ArrayList<>();
        Matcher matcher = NUMBER_TOKEN.matcher(text);
        while (matcher.find()) tokens.add(matcher.group());
        return tokens;
    }

    private String tableContext(String pageText) {
        List<String> paragraphs = java.util.Arrays.stream(pageText.split("\\R{2,}"))
                .map(String::strip)
                .filter(p -> !p.isEmpty())
                .toList();
        StringBuilder context = new StringBuilder();
        for (String paragraph : paragraphs) {
            String cleaned = paragraph.replaceAll("(?i)^\\d+\\s+K\\s*l\\s*imastatusber\\s*icht\\s*\\d{4}\\s*", "")
                    .replaceAll("\\s+", " ").strip();
            if (cleaned.isBlank() || cleaned.matches("(?i)^Deutscher Wetterdienst.*")
                    || countMatches(NUMBER_TOKEN, cleaned) >= 10) continue;
            if (!context.isEmpty()) context.append(" ");
            context.append(cleaned);
            if (wordCount(context.toString()) >= 70) break;
        }
        for (String paragraph : paragraphs) {
            Matcher captionMatcher = CAPTION_LABEL.matcher(paragraph);
            if (captionMatcher.find()) {
                String caption = paragraph.substring(captionMatcher.start())
                        .replaceAll("(?i)\\s+Deutscher Wetterdienst.*$", "")
                        .replaceAll("\\s+", " ").strip();
                context.append(" Caption: ").append(truncateWords(caption, 70));
                break;
            }
        }
        return context.toString();
    }

    private String truncateWords(String text, int maxWords) {
        String[] words = text.split("\\s+");
        if (words.length <= maxWords) return text;
        return String.join(" ", java.util.Arrays.copyOfRange(words, 0, maxWords));
    }

    private record NumberHit(int position, String value) {
    }

    private record TableEvent(int position, String label, String vector) {
    }

    private String detectedRegionOrder(String positionedText) {
        String normalized = normalizeForMatching(positionedText);
        if (GERMAN_REGIONS_IN_REPORT_ORDER.stream()
                .anyMatch(region -> !normalized.contains(normalizeForMatching(region)))) return "";
        return "Region order: " + String.join(", ", GERMAN_REGIONS_IN_REPORT_ORDER);
    }

    private String normalizeForMatching(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}]", "")
                .replace("badennwürttemberg", "badenwürttemberg")
                .replace("sachsennanhalt", "sachsenanhalt");
    }

    private PreviewChunk pageChunk(
            int year,
            String sourceFile,
            PdfLayoutExtractor.ExtractedPage page,
            String section,
            PageKind pageKind) {
        String suffix = switch (pageKind) {
            case TABLE_RAW -> "table";
            case NAVIGATION -> "nav";
            case DOCUMENT_METADATA -> "meta";
            case FIGURE_PAGE -> "figure";
            default -> "page";
        };
        String previewText = pageKind == PageKind.TABLE_RAW
                ? page.positionedText().strip()
                : page.text().strip();
        return new PreviewChunk(
                "%d-p%04d-%s01".formatted(year, page.pdfPageNumber(), suffix),
                year,
                sourceFile,
                page.pdfPageNumber(),
                page.pdfPageNumber(),
                page.layout(),
                section,
                pageKind.name(),
                isRecommendedForIndexing(pageKind),
                wordCount(previewText),
                previewText);
    }

    private PageKind classifyPage(String text) {
        String normalized = text.toLowerCase(Locale.ROOT);
        int words = wordCount(text);

        if (normalized.contains("inhaltsverzeichnis")) {
            return PageKind.NAVIGATION;
        }
        if (normalized.contains("herausgeber:")
                || normalized.contains("nutzungsbedingungen")
                || normalized.contains("zitationsvorschlag")
                || (words < 20 && normalized.contains("selbstverlag"))) {
            return PageKind.DOCUMENT_METADATA;
        }
        if (isNumericTable(text)) {
            return PageKind.TABLE_RAW;
        }
        if (words <= 100 && containsCaptionLabel(text)) {
            return PageKind.FIGURE_PAGE;
        }
        return PageKind.NARRATIVE;
    }

    private boolean isNumericTable(String text) {
        String normalized = text.toLowerCase(Locale.ROOT);
        if (normalized.contains("die zehn wärmsten jahreszeiten und jahre")
                || normalized.contains("platzierungen 1-10 der wärmsten jahreszeiten")) {
            return true;
        }
        int numberCount = countMatches(NUMBER_TOKEN, text);
        int letterCount = countMatches(LETTER_TOKEN, text);
        return numberCount >= 40 && numberCount >= letterCount * 0.6;
    }

    private int countMatches(Pattern pattern, String text) {
        int count = 0;
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) count++;
        return count;
    }

    private String sectionForPage(String text, String currentSection, int year) {
        String normalized = text.toLowerCase(Locale.ROOT);
        if (normalized.contains("1. klimadaten zum jahr")) {
            return "1. Klimadaten zum Jahr " + year;
        }
        if (normalized.contains("2. regionale vielfalt des klimas")) {
            return "2. Regionale Vielfalt des Klimas in Deutschland";
        }
        if (normalized.contains("3. klimaveränderung in deutschland")) {
            return "3. Klimaveränderung in Deutschland 1881 bis " + year;
        }
        if (normalized.contains("4. deutschland im vergleich zur globalen temperaturentwicklung")) {
            return "4. Deutschland im Vergleich zur globalen Temperaturentwicklung";
        }
        if (normalized.contains("5. beobachtete und projizierte temperaturentwicklung")) {
            return "5. Beobachtete und projizierte Temperaturentwicklung für Deutschland";
        }
        return currentSection;
    }

    private List<PreviewChunk> mergePageBoundaryContinuations(List<PreviewChunk> sourceChunks) {
        List<PreviewChunk> chunks = new ArrayList<>(sourceChunks);
        for (int index = 0; index + 1 < chunks.size(); index++) {
            PreviewChunk previous = chunks.get(index);
            PreviewChunk next = chunks.get(index + 1);
            if (!isPageBoundaryContinuation(previous, next)) continue;

            int previousBoundary = lastSentenceBoundary(previous.text());
            int nextBoundary = firstSentenceBoundary(next.text());
            if (previousBoundary < 0 || nextBoundary < 0) continue;

            String previousPrefix = previous.text().substring(0, previousBoundary).strip();
            String unfinishedTail = previous.text().substring(previousBoundary).strip();
            String continuedSentence = next.text().substring(0, nextBoundary).strip();
            String remainingNextText = next.text().substring(nextBoundary).strip();
            String joinedSentence = unfinishedTail + " " + continuedSentence;
            if (wordCount(joinedSentence) > MAX_WORDS + OVERLAP_WORDS) continue;

            List<PreviewChunk> replacements = new ArrayList<>();
            if (!previousPrefix.isEmpty()) {
                replacements.add(withText(previous, previous.chunkId(), previous.startPage(),
                        previous.endPage(), previousPrefix));
            }
            String bridgeId = previousPrefix.isEmpty()
                    ? previous.chunkId()
                    : previous.chunkId() + "-cont";
            replacements.add(new PreviewChunk(
                    bridgeId,
                    previous.year(),
                    previous.sourceFile(),
                    previous.endPage(),
                    next.startPage(),
                    previous.layout(),
                    previous.section(),
                    PageKind.NARRATIVE.name(),
                    true,
                    wordCount(joinedSentence),
                    joinedSentence));
            if (!remainingNextText.isEmpty()) {
                replacements.add(withText(next, next.chunkId(), next.startPage(),
                        next.endPage(), remainingNextText));
            }

            chunks.remove(index + 1);
            chunks.remove(index);
            chunks.addAll(index, replacements);
            index += replacements.size() - 1;
        }
        return chunks;
    }

    private boolean isPageBoundaryContinuation(PreviewChunk previous, PreviewChunk next) {
        if (previous.contentType().equals(PageKind.TABLE_RAW.name())
                || next.contentType().equals(PageKind.TABLE_RAW.name())
                || !previous.contentType().equals(PageKind.NARRATIVE.name())
                || !next.contentType().equals(PageKind.NARRATIVE.name())) {
            return false;
        }
        if (next.startPage() != previous.endPage() + 1 || endsSentence(previous.text())) return false;

        String previousText = previous.text().strip();
        String nextText = next.text().strip();
        if (previousText.isEmpty() || nextText.isEmpty()) return false;
        if (!Character.isLowerCase(previousText.charAt(previousText.length() - 1))) return false;
        if (!Character.isLetter(nextText.charAt(0))) return false;
        if (previousText.matches("(?is).*\\b(?:abb|tab)\\.?\\s*\\d*\\s*:?")
                || nextText.matches("(?is)^\\d+\\s*:\\s*.*")) {
            return false;
        }

        String nextPrefix = nextText.toLowerCase(Locale.ROOT);
        return !nextPrefix.startsWith("k l imastatusbericht")
                && !nextPrefix.startsWith("inhaltsverzeichnis")
                && !nextText.matches("^\\d+\\.\\s+.*");
    }

    private PreviewChunk withText(
            PreviewChunk original,
            String chunkId,
            int startPage,
            int endPage,
            String text) {
        return new PreviewChunk(
                chunkId,
                original.year(),
                original.sourceFile(),
                startPage,
                endPage,
                original.layout(),
                original.section(),
                original.contentType(),
                original.recommendedForIndexing(),
                wordCount(text),
                text);
    }

    private int lastSentenceBoundary(String text) {
        Matcher matcher = SENTENCE_END.matcher(text);
        int boundary = -1;
        while (matcher.find()) boundary = matcher.start();
        return boundary;
    }

    private int firstSentenceBoundary(String text) {
        Matcher matcher = SENTENCE_END.matcher(text);
        return matcher.find() ? matcher.start() : -1;
    }

    private List<String> joinBrokenParagraphs(String pageText) {
        List<String> paragraphs = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String fragment : pageText.split("\\R{2,}")) {
            String cleaned = fragment.strip();
            if (cleaned.isEmpty()) continue;
            if (isCaption(cleaned)) {
                if (!current.isEmpty()) paragraphs.add(current.toString());
                current.setLength(0);
                paragraphs.add(cleaned);
            } else if (current.isEmpty()) {
                current.append(cleaned);
            } else if (!endsSentence(current)) {
                current.append(' ').append(cleaned);
            } else {
                paragraphs.add(current.toString());
                current.setLength(0);
                current.append(cleaned);
            }
        }
        if (!current.isEmpty()) paragraphs.add(current.toString());
        return paragraphs;
    }

    private boolean isCaption(String text) {
        String cleaned = text.stripLeading();
        return cleaned.regionMatches(true, 0, "Abb.", 0, 4)
                || cleaned.regionMatches(true, 0, "Abbildung ", 0, 10)
                || cleaned.regionMatches(true, 0, "Tab.", 0, 4)
                || cleaned.regionMatches(true, 0, "Tabelle ", 0, 8);
    }

    private boolean containsCaptionLabel(String text) {
        return CAPTION_LABEL.matcher(text).find();
    }

    private boolean isRecommendedForIndexing(PageKind kind) {
        return kind == PageKind.NARRATIVE
                || kind == PageKind.FIGURE_CAPTION
                || kind == PageKind.FIGURE_PAGE;
    }

    private boolean endsSentence(CharSequence text) {
        String cleaned = text.toString().strip();
        int last = cleaned.length() - 1;
        while (last >= 0 && "\"')]}".indexOf(cleaned.charAt(last)) >= 0) last--;
        return last >= 0 && ".!?".indexOf(cleaned.charAt(last)) >= 0;
    }

    private List<String> splitParagraph(String paragraph) {
        String[] words = paragraph.split("\\s+");
        if (words.length <= MAX_WORDS) return List.of(paragraph);

        List<String> sentences = new ArrayList<>();
        for (String sentence : SENTENCE_END.split(paragraph)) {
            if (!sentence.isBlank()) sentences.add(sentence.strip());
        }
        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String sentence : sentences) {
            if (wordCount(sentence) > MAX_WORDS) {
                addSentencePieces(sentence, result);
                continue;
            }
            if (!current.isEmpty() && wordCount(current.toString()) + wordCount(sentence) > MAX_WORDS) {
                result.add(current.toString());
                current.setLength(0);
            }
            if (!current.isEmpty()) current.append(' ');
            current.append(sentence);
        }
        if (!current.isEmpty()) result.add(current.toString());
        return result;
    }

    private void addSentencePieces(String sentence, List<String> output) {
        String[] words = sentence.split("\\s+");
        for (int start = 0; start < words.length; start += MAX_WORDS - OVERLAP_WORDS) {
            int end = Math.min(words.length, start + MAX_WORDS);
            output.add(String.join(" ", java.util.Arrays.copyOfRange(words, start, end)));
            if (end == words.length) break;
        }
    }

    private int wordCount(String text) {
        return text.isBlank() ? 0 : text.strip().split("\\s+").length;
    }

    private enum PageKind {
        NARRATIVE,
        FIGURE_CAPTION,
        FIGURE_PAGE,
        TABLE_RAW,
        NAVIGATION,
        DOCUMENT_METADATA
    }

    public record PreviewChunk(
            String chunkId,
            int year,
            String sourceFile,
            int startPage,
            int endPage,
            String layout,
            String section,
            String contentType,
            boolean recommendedForIndexing,
            int approximateWordCount,
            String text) {
    }
}
