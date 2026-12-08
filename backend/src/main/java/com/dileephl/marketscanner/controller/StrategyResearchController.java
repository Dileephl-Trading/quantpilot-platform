package com.dileephl.marketscanner.controller;

import com.dileephl.marketscanner.dto.StrategyResearchView.Job;
import com.dileephl.marketscanner.dto.StrategyResearchView.PaperStatus;
import com.dileephl.marketscanner.dto.StrategyResearchView.Request;
import com.dileephl.marketscanner.dto.StrategyResearchView.VolumeAudit;
import com.dileephl.marketscanner.service.live.LiveMarketService;
import com.dileephl.marketscanner.service.strategy.StrategyPaperService;
import com.dileephl.marketscanner.service.strategy.StrategyResearchService;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/v1/scanner/research")
public class StrategyResearchController {
    private final StrategyResearchService research;
    private final StrategyPaperService paper;
    private final LiveMarketService live;

    public StrategyResearchController(
            StrategyResearchService research, StrategyPaperService paper, LiveMarketService live) {
        this.research = research;
        this.paper = paper;
        this.live = live;
    }

    @GetMapping("/replay")
    public Job status() {
        return research.status();
    }

    @PostMapping("/replay")
    public Job replay(@RequestBody Request request) {
        return research.start(request);
    }

    @GetMapping("/volume")
    public VolumeAudit compareVolume(@RequestParam String symbol, @RequestParam LocalDate date) {
        return research.compareVolume(symbol, date);
    }

    @GetMapping("/paper")
    public PaperStatus paper() {
        return paper.status();
    }

    @PostMapping("/paper/start")
    public PaperStatus startPaper() {
        return live.startStrategyPaper();
    }

    @PostMapping("/paper/stop")
    public PaperStatus stopPaper() {
        return paper.stop();
    }
}
