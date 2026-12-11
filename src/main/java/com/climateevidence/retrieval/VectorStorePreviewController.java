package com.climateevidence.retrieval;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Read-only, bounded view of chunks and their stored pgvector embeddings. */
@RestController
@RequestMapping("/api/v1/vector-store")
public class VectorStorePreviewController {

    private final JdbcTemplate jdbcTemplate;

    public VectorStorePreviewController(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping("/preview")
    public VectorStorePreview preview(
            @RequestParam(defaultValue = "2025") int year,
            @RequestParam(defaultValue = "6") int limit) {
        if (year < 2018 || year > 2025) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "year must be between 2018 and 2025");
        }
        if (limit < 1 || limit > 20) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be between 1 and 20");
        }

        StoreStats stats = jdbcTemplate.queryForObject("""
                SELECT count(*) AS total_vectors,
                       count(DISTINCT metadata->>'year') AS report_years,
                       min(vector_dims(embedding)) AS min_dimensions,
                       max(vector_dims(embedding)) AS max_dimensions
                FROM climate_chunks
                """, (rs, rowNum) -> new StoreStats(
                rs.getInt("total_vectors"), rs.getInt("report_years"),
                rs.getInt("min_dimensions"), rs.getInt("max_dimensions")));

        List<VectorSample> samples = jdbcTemplate.query("""
                SELECT metadata->>'chunkId' AS chunk_id,
                       metadata->>'sourceFile' AS source_file,
                       metadata->>'startPage' AS start_page,
                       metadata->>'endPage' AS end_page,
                       metadata->>'contentType' AS content_type,
                       vector_dims(embedding) AS dimensions,
                       subvector(embedding, 1, 8)::text AS first_eight_values,
                       left(content, 260) AS content_excerpt
                FROM climate_chunks
                WHERE metadata->>'year' = ?
                ORDER BY NULLIF(metadata->>'startPage', '')::int, metadata->>'chunkId'
                LIMIT ?
                """, (rs, rowNum) -> new VectorSample(
                rs.getString("chunk_id"), rs.getString("source_file"),
                parsePage(rs.getString("start_page")), parsePage(rs.getString("end_page")),
                rs.getString("content_type"), rs.getInt("dimensions"),
                rs.getString("first_eight_values"), rs.getString("content_excerpt")),
                Integer.toString(year), limit);

        return new VectorStorePreview(year, stats.totalVectors(), stats.reportYears(),
                stats.minDimensions(), stats.maxDimensions(), samples);
    }

    private static int parsePage(String page) {
        return page == null ? 0 : Integer.parseInt(page);
    }

    public record VectorStorePreview(
            int selectedYear,
            int totalVectors,
            int reportYears,
            int minDimensions,
            int maxDimensions,
            List<VectorSample> samples) {
    }

    public record VectorSample(
            String chunkId,
            String sourceFile,
            int startPage,
            int endPage,
            String contentType,
            int dimensions,
            String firstEightValues,
            String contentExcerpt) {
    }

    private record StoreStats(int totalVectors, int reportYears, int minDimensions, int maxDimensions) {
    }
}
