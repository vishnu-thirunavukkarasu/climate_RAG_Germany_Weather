package com.climateevidence.indexing;

import java.util.List;

import com.climateevidence.indexing.DocumentIndexingService.IndexSummary;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/documents")
public class DocumentIndexController {

    private final DocumentIndexingService indexingService;

    public DocumentIndexController(DocumentIndexingService indexingService) {
        this.indexingService = indexingService;
    }

    @PostMapping("/{year}/index")
    public IndexSummary indexYear(@PathVariable int year) {
        return indexingService.indexYear(year);
    }

    @PostMapping("/index-all")
    public List<IndexSummary> indexAllYears() {
        return indexingService.indexAllYears();
    }
}
