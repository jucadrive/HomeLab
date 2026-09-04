package com.example.homelab.outbox.api;

import com.example.homelab.outbox.api.dto.OutboxReplayResponse;
import com.example.homelab.outbox.application.OutboxReplayService;
import com.example.homelab.outbox.domain.OutboxEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/outbox-events")
@RequiredArgsConstructor
public class OutboxAdminController {

    private final OutboxReplayService outboxReplayService;

    @PostMapping("/{eventId}/replay")
    public ResponseEntity<OutboxReplayResponse> replay(@PathVariable Long eventId) {
        OutboxEvent event = outboxReplayService.replay(eventId);

        return ResponseEntity.ok(OutboxReplayResponse.from(event));
    }
}
