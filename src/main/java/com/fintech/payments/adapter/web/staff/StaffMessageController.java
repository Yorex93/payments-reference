package com.fintech.payments.adapter.web.staff;

import com.fintech.payments.adapter.web.dto.HandledMessageRequest;
import com.fintech.payments.adapter.web.dto.RefusedMessageResponse;
import com.fintech.payments.ports.ProviderMessageLog;
import com.fintech.payments.shared.NotFoundException;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Provider messages the service refused. As with the other staff paths, nothing here checks who is calling. */
@RestController
@Profile({"staff", "local"})
@RequestMapping("/staff/messages")
public class StaffMessageController {
    private static final int LONGEST_LIST = 100;

    private final ProviderMessageLog messages;

    public StaffMessageController(ProviderMessageLog messages) {
        this.messages = messages;
    }

    @GetMapping("/refused")
    public List<RefusedMessageResponse> refused() {
        return messages.refused(LONGEST_LIST).stream().map(RefusedMessageResponse::from).toList();
    }

    @PostMapping("/{messageId}/handled")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void handled(@PathVariable UUID messageId, @Valid @RequestBody HandledMessageRequest request) {
        if (!messages.handled(messageId, request.actor(), request.note())) {
            throw new NotFoundException("no refused message " + messageId);
        }
    }
}
