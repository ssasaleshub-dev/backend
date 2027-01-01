package com.salescrm.web.rest;

import com.salescrm.service.CallWaveService;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** What the player of call recordings draws. */
@RestController
@RequestMapping("/api")
public class CallWaveResource {

    private static final int MOST = 100;

    private final CallWaveService waves;

    public CallWaveResource(CallWaveService waves) {
        this.waves = waves;
    }

    /** {@code GET /api/call-waves?calls=1,2,3} : How loud these recordings are, by call id, for everyone who can open their leads. */
    @GetMapping(value = "/call-waves", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<Map<Long, String>> getWaves(@RequestParam("calls") List<Long> calls) {
        return waves.wavesOf(calls.stream().distinct().limit(MOST).toList());
    }
}
