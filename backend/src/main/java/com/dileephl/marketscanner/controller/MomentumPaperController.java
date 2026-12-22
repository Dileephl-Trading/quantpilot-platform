package com.dileephl.marketscanner.controller;

import com.dileephl.marketscanner.dto.MomentumPaperView;
import com.dileephl.marketscanner.service.momentum.MomentumPaperService;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;

/** Simulated portfolio only. None of these endpoints can create a broker order. */
@RestController
@RequestMapping("/api/v1/momentum-paper")
public class MomentumPaperController {
    private final MomentumPaperService momentum;

    public MomentumPaperController(MomentumPaperService momentum) {
        this.momentum = momentum;
    }

    @GetMapping
    public MomentumPaperView view() {
        return momentum.view();
    }

    @PostMapping("/start")
    public MomentumPaperView start(@RequestBody StartRequest request) {
        return momentum.start(request.capital());
    }

    @PostMapping("/pause")
    public MomentumPaperView pause() {
        return momentum.pause();
    }

    public record StartRequest(BigDecimal capital) {}
}
