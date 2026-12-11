package com.climateevidence.ingestion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PdfExtractionService {

    private static final String FILE_NAME_PATTERN = "Klimastatusbericht Deutschland %d.pdf";

    private final Path documentsDirectory;
    private final PdfLayoutExtractor layoutExtractor;

    public PdfExtractionService(
            @Value("${app.documents.directory:data_pdf}") String documentsDirectory,
            PdfLayoutExtractor layoutExtractor) {
        this.documentsDirectory = Path.of(documentsDirectory).toAbsolutePath().normalize();
        this.layoutExtractor = layoutExtractor;
    }

    public ExtractedPdf extractYear(int year) {
        Path pdfPath = documentsDirectory.resolve(FILE_NAME_PATTERN.formatted(year)).normalize();
        if (!pdfPath.startsWith(documentsDirectory) || !Files.isRegularFile(pdfPath)) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "No climate report PDF found for year " + year
            );
        }

        try {
            List<PdfLayoutExtractor.ExtractedPage> pages = layoutExtractor.extract(pdfPath);
            return new ExtractedPdf(pdfPath.getFileName().toString(), pages);
        } catch (IOException exception) {
            throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "Could not extract text from the climate report PDF",
                    exception
            );
        }
    }

    public record ExtractedPdf(String sourceFile, List<PdfLayoutExtractor.ExtractedPage> pages) {
    }
}
