package com.climateevidence.indexing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import com.climateevidence.ingestion.ChunkPreviewService;
import com.climateevidence.ingestion.ChunkPreviewService.PreviewChunk;
import com.climateevidence.ingestion.PdfExtractionService;
import com.climateevidence.ingestion.PdfExtractionService.ExtractedPdf;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Embeds and stores only reviewed document chunks in pgvector. */
@Service
public class DocumentIndexingService {

    private static final int FIRST_REPORT_YEAR = 2018;
    private static final int LAST_REPORT_YEAR = 2025;

    private final PdfExtractionService extractionService;
    private final ChunkPreviewService chunkPreviewService;
    private final VectorStore vectorStore;

    public DocumentIndexingService(
            PdfExtractionService extractionService,
            ChunkPreviewService chunkPreviewService,
            VectorStore vectorStore) {
        this.extractionService = extractionService;
        this.chunkPreviewService = chunkPreviewService;
        this.vectorStore = vectorStore;
    }

    public IndexSummary indexYear(int year) {
        if (year < FIRST_REPORT_YEAR || year > LAST_REPORT_YEAR) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "year must be between " + FIRST_REPORT_YEAR + " and " + LAST_REPORT_YEAR);
        }

        ExtractedPdf pdf = extractionService.extractYear(year);
        List<PreviewChunk> chunks = chunkPreviewService.createChunks(year, pdf.sourceFile(), pdf.pages());
        List<PreviewChunk> approvedChunks = chunks.stream()
                .filter(PreviewChunk::recommendedForIndexing)
                .toList();

        List<Document> documents = approvedChunks.stream()
                .map(DocumentIndexingService::toDocument)
                .toList();
        if (!documents.isEmpty()) {
            // Stable IDs make re-indexing a year replace its previous chunks instead of duplicating them.
            vectorStore.delete(documents.stream().map(Document::getId).toList());
            vectorStore.add(documents);
        }

        return new IndexSummary(year, pdf.sourceFile(), pdf.pages().size(), chunks.size(),
                approvedChunks.size(), chunks.size() - approvedChunks.size());
    }

    public List<IndexSummary> indexAllYears() {
        List<IndexSummary> summaries = new ArrayList<>();
        IntStream.rangeClosed(FIRST_REPORT_YEAR, LAST_REPORT_YEAR)
                .forEach(year -> summaries.add(indexYear(year)));
        return List.copyOf(summaries);
    }

    private static Document toDocument(PreviewChunk chunk) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("chunkId", chunk.chunkId());
        metadata.put("year", chunk.year());
        metadata.put("sourceFile", chunk.sourceFile());
        metadata.put("startPage", chunk.startPage());
        metadata.put("endPage", chunk.endPage());
        metadata.put("layout", chunk.layout());
        metadata.put("section", chunk.section());
        metadata.put("contentType", chunk.contentType());
        metadata.put("recommendedForIndexing", chunk.recommendedForIndexing());
        String stableUuid = UUID.nameUUIDFromBytes(chunk.chunkId().getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .toString();
        return new Document(stableUuid, chunk.text(), metadata);
    }

    public record IndexSummary(
            int year,
            String sourceFile,
            int pages,
            int chunksReviewed,
            int chunksIndexed,
            int chunksSkipped) {
    }
}
