package com.jobportal.web;

import com.jobportal.service.ProfileKeywordService;
import com.jobportal.service.ProfileKeywordService.KeywordSummary;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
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

    @PostMapping("/add")
    public KeywordSummary addKeyword(@RequestBody Map<String, String> body) {
        return keywords.addKeyword(body == null ? null : body.get("keyword"));
    }
}
