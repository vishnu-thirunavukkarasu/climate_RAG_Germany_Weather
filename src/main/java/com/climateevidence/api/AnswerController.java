package com.climateevidence.api;

import com.climateevidence.generation.GroundedAnswerService;
import com.climateevidence.generation.GroundedAnswerService.AnswerResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/documents")
public class AnswerController {

    private final GroundedAnswerService answerService;

    public AnswerController(GroundedAnswerService answerService) {
        this.answerService = answerService;
    }

    @PostMapping("/{year}/ask")
    public AnswerResponse ask(
            @PathVariable int year,
            @RequestBody AskRequest request) {
        if (request.question() == null || request.question().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "question must not be blank");
        }
        int topK = request.topK() == null ? 5 : request.topK();
        if (topK < 1 || topK > 20) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "topK must be between 1 and 20");
        }
        return answerService.answer(year, request.question(), topK);
    }

    public record AskRequest(String question, Integer topK) {
    }
}
