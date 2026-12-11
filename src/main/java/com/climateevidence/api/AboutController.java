package com.climateevidence.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/about")
public class AboutController {

    @GetMapping
    public AboutResponse about() {
        return new AboutResponse(
                "Climate Evidence Explorer",
                "A research assistant for finding evidence in climate documents"
        );
    }

    public record AboutResponse(String name, String description) {
    }
}
