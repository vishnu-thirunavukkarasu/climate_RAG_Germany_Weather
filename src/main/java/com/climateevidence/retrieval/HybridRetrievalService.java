package com.climateevidence.retrieval;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.climateevidence.retrieval.KeywordRetrievalService.SearchResponse;
import com.climateevidence.retrieval.KeywordRetrievalService.SearchResult;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;

/** Combines exact keyword matches with semantic pgvector results using reciprocal rank fusion. */
@Service
public class HybridRetrievalService {

    private static final int RRF_CONSTANT = 60;

    private final KeywordRetrievalService keywordRetrievalService;
    private final VectorStore vectorStore;

    public HybridRetrievalService(KeywordRetrievalService keywordRetrievalService, VectorStore vectorStore) {
        this.keywordRetrievalService = keywordRetrievalService;
        this.vectorStore = vectorStore;
    }

    public SearchResponse search(int year, String query, int topK) {
        SearchResponse keywordResponse = keywordRetrievalService.search(year, query, topK);
        Map<String, Candidate> candidates = new LinkedHashMap<>();
        int keywordRank = 0;
        for (SearchResult result : keywordResponse.results()) {
            if (!result.recommendedForIndexing()) continue;
            keywordRank++;
            candidates.put(result.chunkId(), new Candidate(result, keywordRank, null));
        }

        List<Document> vectorResults = vectorStore.similaritySearch(SearchRequest.builder()
                .query(query)
                .topK(topK)
                .filterExpression("year == " + year)
                .build());
        int vectorRank = 0;
        for (Document document : vectorResults) {
            SearchResult result = toSearchResult(document);
            if (!result.recommendedForIndexing()) continue;
            vectorRank++;
            Candidate existing = candidates.get(result.chunkId());
            if (existing == null) {
                candidates.put(result.chunkId(), new Candidate(result, null, vectorRank));
            } else {
                candidates.put(result.chunkId(), new Candidate(existing.result(), existing.keywordRank(), vectorRank));
            }
        }

        List<SearchResult> fusedResults = candidates.values().stream()
                .sorted(Comparator.comparingDouble(Candidate::fusedScore).reversed()
                        .thenComparingInt(candidate -> candidate.result().startPage()))
                .limit(topK)
                .map(Candidate::withFusedScore)
                .toList();
        return new SearchResponse(year, query, keywordResponse.expandedQueryTerms(),
                keywordResponse.chunksSearched(), fusedResults.size(), fusedResults);
    }

    private SearchResult toSearchResult(Document document) {
        Map<String, Object> metadata = document.getMetadata();
        String chunkId = metadataString(metadata, "chunkId", document.getId());
        return new SearchResult(
                chunkId,
                metadataString(metadata, "sourceFile", "unknown source"),
                metadataInt(metadata, "startPage"),
                metadataInt(metadata, "endPage"),
                metadataString(metadata, "contentType", "NARRATIVE"),
                Boolean.TRUE.equals(metadata.get("recommendedForIndexing")),
                0.0,
                List.of(),
                document.getText());
    }

    private String metadataString(Map<String, Object> metadata, String key, String fallback) {
        Object value = metadata.get(key);
        return value == null ? fallback : value.toString();
    }

    private int metadataInt(Map<String, Object> metadata, String key) {
        Object value = metadata.get(key);
        if (value instanceof Number number) return number.intValue();
        return value == null ? 0 : Integer.parseInt(value.toString());
    }

    private record Candidate(SearchResult result, Integer keywordRank, Integer vectorRank) {

        double fusedScore() {
            double keywordScore = keywordRank == null ? 0.0 : 1.0 / (RRF_CONSTANT + keywordRank);
            double vectorScore = vectorRank == null ? 0.0 : 1.0 / (RRF_CONSTANT + vectorRank);
            return keywordScore + vectorScore;
        }

        SearchResult withFusedScore() {
            return new SearchResult(result.chunkId(), result.sourceFile(), result.startPage(), result.endPage(),
                    result.contentType(), result.recommendedForIndexing(), fusedScore(), result.matchedTerms(),
                    result.text());
        }
    }
}
