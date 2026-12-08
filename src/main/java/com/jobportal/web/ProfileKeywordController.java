package com.jobportal.web;

import com.jobportal.service.ProfileKeywordService;
import com.jobportal.service.ProfileKeywordService.KeywordSummary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/profile/keywords")
public class ProfileKeywordController {
    private final ProfileKeywordService keywords;

    public ProfileKeywordController(ProfileKeywordService keywords) {
        this.keywords = keywords;
    }

    @GetMapping
    public KeywordSummary getKeywords() { return keywords.getKeywords(); }
}
