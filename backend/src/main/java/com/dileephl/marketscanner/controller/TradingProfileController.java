package com.dileephl.marketscanner.controller;

import com.dileephl.marketscanner.model.TradingProfile;
import com.dileephl.marketscanner.service.TradingProfileService;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/profile")
public class TradingProfileController {

    private final TradingProfileService profiles;

    public TradingProfileController(TradingProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping
    public TradingProfile current() {
        return profiles.current();
    }

    @PutMapping
    public ResponseEntity<TradingProfile> update(@RequestBody TradingProfile profile) {
        return ResponseEntity.ok(profiles.update(profile));
    }
}
