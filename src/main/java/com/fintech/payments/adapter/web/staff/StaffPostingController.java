package com.fintech.payments.adapter.web.staff;

import com.fintech.payments.adapter.web.dto.FailingPostingResponse;
import com.fintech.payments.adapter.web.dto.HandledMessageRequest;
import com.fintech.payments.ports.FailingPostings;
import com.fintech.payments.ports.UndeliveredMessages;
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

/** Messages the relay cannot deliver. The ledger check still reports the payment if a posting really is missing. */
@RestController
@Profile({"staff", "local"})
@RequestMapping("/staff/postings")
public class StaffPostingController {
    private static final int LONGEST_LIST = 100;

    private final UndeliveredMessages messages;
    private final FailingPostings postings;

    public StaffPostingController(UndeliveredMessages messages, FailingPostings postings) {
        this.messages = messages;
        this.postings = postings;
    }

    @GetMapping("/failing")
    public List<FailingPostingResponse> failing() {
        return postings.list(LONGEST_LIST).stream().map(FailingPostingResponse::from).toList();
    }

    @PostMapping("/{messageId}/set-aside")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setAside(@PathVariable UUID messageId, @Valid @RequestBody HandledMessageRequest request) {
        if (!messages.setAside(messageId, request.actor(), request.note())) {
            throw new NotFoundException("no failing message " + messageId);
        }
    }
}
