package com.dileephl.marketscanner.controller;

import com.dileephl.marketscanner.dto.WatchTrialView;
import com.dileephl.marketscanner.service.live.WatchTrialService;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Scores watch suggestions. None of these endpoints can create a broker order. */
@RestController
@RequestMapping("/api/v1/watch-trial")
public class WatchTrialController {
    private final WatchTrialService trial;

    public WatchTrialController(WatchTrialService trial) {
        this.trial = trial;
    }

    @GetMapping
    public WatchTrialView view() {
        return trial.view();
    }

    @PostMapping("/restart")
    public WatchTrialView restart() {
        return trial.restart();
    }
}
