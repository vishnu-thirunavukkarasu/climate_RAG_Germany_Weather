package com.climateevidence.api;

import java.util.List;

import com.climateevidence.ingestion.PdfExtractionService;
import com.climateevidence.ingestion.PdfExtractionService.ExtractedPdf;
import com.climateevidence.ingestion.PdfLayoutExtractor.ExtractedPage;
import com.climateevidence.ingestion.ChunkPreviewService;
import com.climateevidence.ingestion.ChunkPreviewService.PreviewChunk;
import com.climateevidence.retrieval.HybridRetrievalService;
import com.climateevidence.retrieval.KeywordRetrievalService.SearchResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/documents")
public class PdfExtractionController {

    private static final int MAX_PREVIEW_PAGES = 5;

    private final PdfExtractionService extractionService;
    private final ChunkPreviewService chunkPreviewService;
    private final HybridRetrievalService retrievalService;

    public PdfExtractionController(
            PdfExtractionService extractionService,
            ChunkPreviewService chunkPreviewService,
            HybridRetrievalService retrievalService) {
        this.extractionService = extractionService;
        this.chunkPreviewService = chunkPreviewService;
        this.retrievalService = retrievalService;
    }

    @GetMapping("/{year}/search")
    public SearchResponse searchChunks(
            @PathVariable int year,
            @RequestParam String query,
            @RequestParam(defaultValue = "5") int topK) {
        if (query.isBlank() || topK < 1 || topK > 20) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "query must not be blank and topK must be between 1 and 20");
        }
        return retrievalService.search(year, query, topK);
    }

    @GetMapping("/{year}/chunk-preview")
    public ChunkPreview previewChunks(
            @PathVariable int year,
            @RequestParam(defaultValue = "1") int startPage,
            @RequestParam(defaultValue = "0") int pageCount) {
        if (startPage < 1 || pageCount < 0 || pageCount > MAX_PREVIEW_PAGES) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "startPage must be positive and pageCount must be 0 (all remaining pages) or between 1 and "
                            + MAX_PREVIEW_PAGES
            );
        }

        ExtractedPdf pdf = extractionService.extractYear(year);
        if (startPage > pdf.pages().size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "startPage exceeds the document page count");
        }
        int endPage = pageCount == 0
                ? pdf.pages().size()
                : Math.min(pdf.pages().size(), startPage + pageCount - 1);
        List<PreviewChunk> allDocumentChunks = chunkPreviewService.createChunks(
                year, pdf.sourceFile(), pdf.pages());
        List<PreviewChunk> chunks = allDocumentChunks.stream()
                .filter(chunk -> chunk.startPage() <= endPage && chunk.endPage() >= startPage)
                .toList();
        long recommendedCount = chunks.stream().filter(PreviewChunk::recommendedForIndexing).count();
        return new ChunkPreview(
                year,
                pdf.sourceFile(),
                pdf.pages().size(),
                endPage - startPage + 1,
                chunks.size(),
                Math.toIntExact(recommendedCount),
                chunks.size() - Math.toIntExact(recommendedCount),
                chunks);
    }

    @GetMapping("/{year}/extract-preview")
    public ExtractionPreview preview(
            @PathVariable int year,
            @RequestParam(defaultValue = "1") int startPage,
            @RequestParam(defaultValue = "1") int pageCount) {
        if (startPage < 1 || pageCount < 1 || pageCount > MAX_PREVIEW_PAGES) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "startPage must be positive and pageCount must be between 1 and " + MAX_PREVIEW_PAGES
            );
        }

        ExtractedPdf extractedPdf = extractionService.extractYear(year);
        List<PreviewPage> previewPages = extractedPdf.pages().stream()
                .skip(startPage - 1L)
                .limit(pageCount)
                .map(PdfExtractionController::toPreviewPage)
                .toList();

        return new ExtractionPreview(
                year,
                extractedPdf.sourceFile(),
                extractedPdf.pages().size(),
                previewPages
        );
    }

    private static PreviewPage toPreviewPage(ExtractedPage page) {
        return new PreviewPage(page.pdfPageNumber(), page.layout(), page.text().length(), page.text());
    }

    public record ExtractionPreview(
            int year,
            String sourceFile,
            int totalPages,
            List<PreviewPage> pages) {
    }

    public record PreviewPage(int pdfPageNumber, String layout, int characterCount, String text) {
    }

    public record ChunkPreview(
            int year,
            String sourceFile,
            int totalPages,
            int pagesIncluded,
            int totalChunks,
            int recommendedForIndexingCount,
            int reviewRequiredCount,
            List<PreviewChunk> chunks) {
    }
}
