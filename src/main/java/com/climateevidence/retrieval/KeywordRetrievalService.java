package com.climateevidence.retrieval;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.climateevidence.ingestion.ChunkPreviewService;
import com.climateevidence.ingestion.ChunkPreviewService.PreviewChunk;
import com.climateevidence.ingestion.PdfExtractionService;
import com.climateevidence.ingestion.PdfExtractionService.ExtractedPdf;
import org.springframework.stereotype.Service;

/** A small, explainable lexical retriever used before adding embeddings or a vector store. */
@Service
public class KeywordRetrievalService {

    private static final int DEFAULT_TOP_K = 5;
    private static final int MAX_TOP_K = 20;
    private static final Pattern TOKEN_SEPARATOR = Pattern.compile("[^\\p{Alnum}]+");
    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "by", "for", "from", "had", "has", "have",
            "how", "i", "in", "is", "it", "of", "on", "or", "the", "this", "to", "was", "were",
            "what", "which", "who", "with", "year", "im", "der", "die", "das", "ein", "eine", "und",
            "von", "zu", "wie", "war", "waren", "ist", "sind");
    private static final Map<String, List<String>> ENGLISH_TO_REPORT_TERMS = Map.ofEntries(
            Map.entry("precipitation", List.of("niederschlag", "niederschlagshohe", "niederschlagssumme", "regen")),
            Map.entry("rain", List.of("niederschlag", "niederschlagshohe", "niederschlagssumme", "regen")),
            Map.entry("rainfall", List.of("niederschlag", "niederschlagshohe", "niederschlagssumme", "regen")),
            Map.entry("temperature", List.of("temperatur", "temperaturabweichung")),
            Map.entry("warm", List.of("warm", "temperatur")),
            Map.entry("sunshine", List.of("sonnenschein", "sonnenscheindauer")),
            Map.entry("sunlight", List.of("sonnenschein", "sonnenscheindauer")),
            Map.entry("annual", List.of("jahr", "jahresmittel", "jahressumme")),
            Map.entry("state", List.of("gebiet", "gebietsmittel", "region", "regionen", "bundesland", "bundeslaender")),
            Map.entry("states", List.of("gebiet", "gebietsmittel", "region", "regionen", "bundesland", "bundeslaender",
                    "hamburg", "bremen", "berlin", "schleswig", "holstein", "niedersachsen", "nordrhein",
                    "westfalen", "rheinland", "pfalz", "saarland", "baden", "wuerttemberg", "hessen",
                    "bayern", "mecklenburg", "vorpommern", "brandenburg", "sachsen", "anhalt", "thueringen")),
            Map.entry("across", List.of("gebiet", "gebietsmittel", "regionen")),
            Map.entry("germany", List.of("deutschland", "deutsch")),
            Map.entry("german", List.of("deutschland", "deutsch", "deutschlands")),
            Map.entry("lowest", List.of("niedrigste", "minimum", "geringste")),
            Map.entry("low", List.of("niedrig", "gering", "minimum")),
            Map.entry("highest", List.of("hoechste", "maximum", "groesste")),
            Map.entry("hottest", List.of("warm", "highest", "maximum")),
            Map.entry("warmest", List.of("warm", "highest", "maximum")),
            Map.entry("hot", List.of("warm", "temperatur")),
            Map.entry("average", List.of("mittel", "mittelwert", "durchschnitt")));
    private static final Map<String, Set<String>> METRIC_QUERY_ALIASES = Map.of(
            "precipitation", Set.of("precipitation", "rain", "rainfall"),
            "temperature", Set.of("temperature", "warm"),
            "sunshine", Set.of("sunshine", "sunlight"));
    private static final Map<String, Set<String>> METRIC_REPORT_TERMS = Map.of(
            "precipitation", Set.of("niederschlag", "niederschlagshohe", "niederschlagssumme", "regen"),
            "temperature", Set.of("temperatur", "temperaturabweichung"),
            "sunshine", Set.of("sonnenschein", "sonnenscheindauer"));

    private final PdfExtractionService extractionService;
    private final ChunkPreviewService chunkPreviewService;

    public KeywordRetrievalService(
            PdfExtractionService extractionService,
            ChunkPreviewService chunkPreviewService) {
        this.extractionService = extractionService;
        this.chunkPreviewService = chunkPreviewService;
    }

    public SearchResponse search(int year, String query, int topK) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("query must not be blank");
        }
        if (topK < 1 || topK > MAX_TOP_K) {
            throw new IllegalArgumentException("topK must be between 1 and " + MAX_TOP_K);
        }

        ExtractedPdf pdf = extractionService.extractYear(year);
        List<PreviewChunk> chunks = chunkPreviewService.createChunks(year, pdf.sourceFile(), pdf.pages());
        List<String> queryTerms = expandQuery(query);
        List<PreviewChunk> searchableChunks = chunks.stream()
                .filter(chunk -> !chunk.contentType().equals("NAVIGATION")
                        && !chunk.contentType().equals("DOCUMENT_METADATA"))
                .toList();
        List<SearchResult> results = searchableChunks.stream()
                .map(chunk -> score(chunk, queryTerms))
                .filter(result -> result.score() > 0)
                .sorted((left, right) -> {
                    int byScore = Double.compare(right.score(), left.score());
                    if (byScore != 0) return byScore;
                    return Integer.compare(left.startPage(), right.startPage());
                })
                .limit(topK)
                .toList();

        return new SearchResponse(year, query, queryTerms, searchableChunks.size(), results.size(), results);
    }

    private SearchResult score(PreviewChunk chunk, List<String> queryTerms) {
        List<String> chunkTokens = tokenize(chunk.section() + " " + chunk.contentType() + " " + chunk.text());
        Set<String> tokenSet = new LinkedHashSet<>(chunkTokens);
        List<String> matchedTerms = queryTerms.stream().filter(tokenSet::contains).toList();
        if (!matchesRequestedMetric(queryTerms, matchedTerms)) {
            return new SearchResult(chunk.chunkId(), chunk.sourceFile(), chunk.startPage(), chunk.endPage(),
                    chunk.contentType(), chunk.recommendedForIndexing(), 0.0, List.of(), chunk.text());
        }
        if (matchedTerms.isEmpty()) {
            return new SearchResult(chunk.chunkId(), chunk.sourceFile(), chunk.startPage(), chunk.endPage(),
                    chunk.contentType(), chunk.recommendedForIndexing(), 0.0, List.of(), chunk.text());
        }

        int occurrences = 0;
        for (String term : matchedTerms) {
            for (String token : chunkTokens) {
                if (token.equals(term)) occurrences++;
            }
        }
        double score = (double) matchedTerms.size() / queryTerms.size() + Math.log1p(occurrences);
        String lowerText = chunk.text().toLowerCase(Locale.ROOT);
        if (queryTerms.contains("annual")
                && chunk.contentType().equals("TABLE_ROW_VERIFIED")
                && lowerText.contains("row: jahr |")) {
            score += 1.5;
        }
        boolean asksForExtreme = queryTerms.stream().anyMatch(Set.of(
                "highest", "hottest", "warmest", "maximum", "lowest", "coldest", "smallest", "least")::contains);
        if (asksForExtreme
                && chunk.contentType().equals("TABLE_ROW_VERIFIED")
                && lowerText.contains("row: jahr |")) {
            score += 2.0;
        }
        if (queryTerms.contains("annual") && chunk.contentType().startsWith("TABLE_ROW")) {
            if (lowerText.contains("row: jahr |")) {
                score += 0.75;
            } else {
                score -= 0.5;
            }
            if (lowerText.contains("änderung") || lowerText.contains("trend") || lowerText.contains("seit 1881")) {
                score -= 1.0;
            }
        }
        return new SearchResult(chunk.chunkId(), chunk.sourceFile(), chunk.startPage(), chunk.endPage(),
                chunk.contentType(), chunk.recommendedForIndexing(), Math.round(score * 1000.0) / 1000.0,
                matchedTerms, chunk.text());
    }

    private boolean matchesRequestedMetric(List<String> queryTerms, List<String> matchedTerms) {
        for (Map.Entry<String, Set<String>> metric : METRIC_QUERY_ALIASES.entrySet()) {
            boolean requested = metric.getValue().stream().anyMatch(queryTerms::contains);
            if (requested && METRIC_REPORT_TERMS.get(metric.getKey()).stream().noneMatch(matchedTerms::contains)) {
                return false;
            }
        }
        return true;
    }

    private List<String> expandQuery(String query) {
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        for (String token : tokenize(query)) {
            if (STOP_WORDS.contains(token)) continue;
            terms.add(token);
            terms.addAll(ENGLISH_TO_REPORT_TERMS.getOrDefault(token, List.of()));
        }
        return List.copyOf(terms);
    }

    private List<String> tokenize(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT);
        List<String> tokens = new ArrayList<>();
        for (String token : TOKEN_SEPARATOR.split(normalized)) {
            if (!token.isBlank()) tokens.add(token);
        }
        return tokens;
    }

    public record SearchResponse(
            int year,
            String query,
            List<String> expandedQueryTerms,
            int chunksSearched,
            int resultCount,
            List<SearchResult> results) {
    }

    public record SearchResult(
            String chunkId,
            String sourceFile,
            int startPage,
            int endPage,
            String contentType,
            boolean recommendedForIndexing,
            double score,
            List<String> matchedTerms,
            String text) {
    }
}
