package com.fintech.payments.adapter.formance;

import com.fintech.payments.ports.CoreBankingPort;
import com.fintech.payments.ports.FundsRefusedException;
import com.fintech.payments.ports.LedgerAccount;
import com.fintech.payments.ports.LedgerAccounts;
import com.fintech.payments.ports.LedgerPosting;
import com.fintech.payments.ports.PostingReceipt;
import com.fintech.payments.ports.UnusablePostingException;
import com.fintech.payments.shared.Currency;
import com.fintech.payments.shared.Money;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

/**
 * {@link CoreBankingPort} on Formance Ledger v2.
 *
 * <p>Money set aside for a payment sits in an account of its own: {@code transfers:{id}:hold},
 * {@code credits:{id}:escrow}, or {@code returns:{id}}. Formance does not let those go
 * negative, so capture and release cannot both succeed, and neither can settle and return.
 * Only {@code clearing:{currency}}, which stands for the outside world, may.
 *
 * <p>The ledger key is sent twice. As the idempotency key it makes a repeat return the first
 * posting even when the balance has changed since. As the unique {@code reference} it
 * protects against repeats for as long as the ledger exists, and lets {@link #find} look
 * the posting up.
 */
public final class FormanceCoreBanking implements CoreBankingPort {
    private static final int MINOR_DIGITS = 2;
    private static final String LOSSES = "losses:provider-disputes:";

    private final HttpClient http;
    private final JsonMapper json = JsonMapper.builder().build();
    private final URI ledger;
    private final Duration timeout;

    /** @param timeout for one call. A timeout means "unknown", and the caller repeats the same key. */
    public FormanceCoreBanking(URI baseUrl, String ledgerName, Duration timeout) {
        this.ledger = URI.create(baseUrl.toString().replaceAll("/+$", "") + "/v2/" + ledgerName);
        this.timeout = timeout;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    /** Creates the ledger unless it is already there. */
    public void createLedger() {
        var response = exchange(request("").POST(HttpRequest.BodyPublishers.noBody()));
        if (response.statusCode() >= 300 && !errorCode(response).equals("LEDGER_ALREADY_EXISTS")) {
            throw unexpected("create the ledger", response);
        }
    }

    @Override
    public PostingReceipt reserveHold(String idempotencyKey, UUID transferId, Money amount, String sourceAccount) {
        return debitCustomer(LedgerPosting.reserveHold(idempotencyKey, transferId, amount, sourceAccount));
    }

    @Override
    public PostingReceipt captureHold(String idempotencyKey, UUID transferId, Money amount, String beneficiaryAccount) {
        return post(LedgerPosting.captureHold(idempotencyKey, transferId, amount, beneficiaryAccount));
    }

    @Override
    public PostingReceipt releaseHold(String idempotencyKey, UUID transferId, Money amount, String sourceAccount) {
        return post(LedgerPosting.releaseHold(idempotencyKey, transferId, amount, sourceAccount));
    }

    @Override
    public PostingReceipt postInboundCredit(String idempotencyKey, UUID creditId, Money amount, String accountRef) {
        return post(LedgerPosting.postInboundCredit(idempotencyKey, amount, accountRef));
    }

    @Override
    public PostingReceipt escrow(String idempotencyKey, UUID creditId, Money amount) {
        return post(LedgerPosting.escrow(idempotencyKey, creditId, amount));
    }

    @Override
    public PostingReceipt settle(String idempotencyKey, UUID creditId, Money amount, String merchantAccount) {
        return post(LedgerPosting.settle(idempotencyKey, creditId, amount, merchantAccount));
    }

    @Override
    public PostingReceipt fundReturn(String idempotencyKey, UUID creditId, Money amount, String creditedAccount) {
        var posting = LedgerPosting.fundReturn(idempotencyKey, creditId, amount, creditedAccount);
        return creditedAccount == null ? post(posting) : debitCustomer(posting);
    }

    @Override
    public PostingReceipt sendReturn(String idempotencyKey, UUID creditId, Money amount) {
        return post(LedgerPosting.sendReturn(idempotencyKey, creditId, amount));
    }

    @Override
    public PostingReceipt reverseSendReturn(String idempotencyKey, UUID creditId, Money amount) {
        return post(LedgerPosting.reverseSendReturn(idempotencyKey, creditId, amount));
    }

    @Override
    public PostingReceipt refund(String idempotencyKey, UUID transferId, Money amount, String account) {
        return post(LedgerPosting.refund(idempotencyKey, amount, account));
    }

    @Override
    public PostingReceipt writeOff(String idempotencyKey, UUID transferId, Money amount) {
        return post(LedgerPosting.writeOff(idempotencyKey, transferId, amount));
    }

    @Override
    public PostingReceipt reverseWriteOff(String idempotencyKey, UUID transferId, Money amount) {
        return post(LedgerPosting.reverseWriteOff(idempotencyKey, transferId, amount));
    }

    @Override
    public Optional<PostingReceipt> find(String idempotencyKey) {
        var query = json.createObjectNode();
        query.putObject("$match").put("reference", idempotencyKey);
        var response = send(request("/transactions?pageSize=1").method("GET", body(query)));
        if (response.statusCode() != 200) {
            throw unexpected("find " + idempotencyKey, response);
        }
        var found = json.readTree(response.body()).path("cursor").path("data");
        return found.isEmpty() ? Optional.empty() : Optional.of(receipt(found.get(0)));
    }

    /** What the account can spend. */
    @Override
    public long balance(String accountRef, Currency currency) {
        var response = send(request("/accounts/" + account(accountRef) + "?expand=volumes").GET());
        if (response.statusCode() == 404) {
            return 0;
        }
        if (response.statusCode() != 200) {
            throw unexpected("read a balance", response);
        }
        return json.readTree(response.body()).path("data").path("volumes").path(asset(currency)).path("balance").asLong(0);
    }

    @Override
    public Map<String, Object> request(LedgerPosting posting) {
        var currency = posting.amount().currency();
        var request = new LinkedHashMap<String, Object>();
        request.put("reference", posting.key());
        request.put("postings", List.of(Map.of(
                "source", nameOf(posting.source(), currency),
                "destination", nameOf(posting.destination(), currency),
                "amount", posting.amount().amountMinor(),
                "asset", asset(currency))));
        request.put("metadata", Map.of("operation", posting.operation(), "account_ref", accountRef(posting)));
        if (posting.mayOverdraw()) {
            request.put("force", true);
        }
        return request;
    }

    @Override
    public String nameOf(LedgerAccount account, Currency currency) {
        return switch (account) {
            case LedgerAccount.Outside _ -> "clearing:" + currency;
            case LedgerAccount.Hold(var transferId) -> "transfers:" + transferId + ":hold";
            case LedgerAccount.Escrow(var creditId) -> "credits:" + creditId + ":escrow";
            case LedgerAccount.Named(var accountRef) -> account(accountRef);
        };
    }

    private String accountRef(LedgerPosting posting) {
        return posting.accountRef() == null ? nameOf(posting.destination(), posting.amount().currency()) : posting.accountRef();
    }

    private PostingReceipt debitCustomer(LedgerPosting posting) {
        try {
            return post(posting);
        } catch (InsufficientFunds shortOfFunds) {
            throw new FundsRefusedException("INSUFFICIENT_FUNDS");
        }
    }

    private PostingReceipt post(LedgerPosting posting) {
        var response = send(request("/transactions")
                .header("Idempotency-Key", posting.key())
                .POST(body(request(posting))));
        if (response.statusCode() == 200) {
            return receipt(json.readTree(response.body()).path("data"));
        }
        var error = errorCode(response);
        if (error.equals("CONFLICT") || error.equals("INSUFFICIENT_FUND")) {
            // The key may have been posted already, by a race or before the ledger forgot its idempotency keys.
            var existing = find(posting.key());
            if (existing.isPresent()) {
                return requireSame(posting, existing.get());
            }
        }
        if (error.equals("INSUFFICIENT_FUND")) {
            throw new InsufficientFunds(posting.key());
        }
        throw unexpected("post " + posting.key(), response);
    }

    private PostingReceipt requireSame(LedgerPosting wanted, PostingReceipt existing) {
        var currency = wanted.amount().currency();
        if (!existing.amount().equals(wanted.amount()) || !existing.operation().equals(wanted.operation())
                || !existing.accountRef().equals(accountRef(wanted))
                || !existing.source().equals(nameOf(wanted.source(), currency))
                || !existing.destination().equals(nameOf(wanted.destination(), currency))) {
            throw new IllegalStateException(wanted.key() + " was already used for a different posting");
        }
        return existing;
    }

    /** Somebody may have made or undone a transaction by hand, so it need not look like one of ours. */
    private static PostingReceipt receipt(JsonNode transaction) {
        var key = transaction.path("reference").asString();
        if (transaction.path("reverted").asBoolean(false)) {
            throw new UnusablePostingException(key, "was undone");
        }
        if (transaction.path("postings").size() != 1) {
            throw new UnusablePostingException(key, "moves money more than once");
        }
        var posting = transaction.path("postings").get(0);
        var metadata = transaction.path("metadata");
        var unit = posting.path("asset").asString();
        var currency = Stream.of(Currency.values()).filter(known -> asset(known).equals(unit)).findFirst()
                .orElseThrow(() -> new UnusablePostingException(key, "is in another unit than ours: " + unit));
        return new PostingReceipt(
                key,
                metadata.path("operation").asString(""),
                new Money(posting.path("amount").asLong(), currency),
                "formance-" + transaction.path("id").asLong(),
                metadata.path("account_ref").asString(""),
                posting.path("source").asString(),
                posting.path("destination").asString()
        );
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(ledger + path)).timeout(timeout).header("Content-Type", "application/json");
    }

    private HttpRequest.BodyPublisher body(Object content) {
        return HttpRequest.BodyPublishers.ofString(json.writeValueAsString(content));
    }

    /** Creates the ledger if it is not there yet, so a role can start before the ledger does. */
    private HttpResponse<String> send(HttpRequest.Builder request) {
        var response = exchange(request);
        if (response.statusCode() == 404 && errorCode(response).equals("LEDGER_NOT_FOUND")) {
            createLedger();
            return exchange(request);
        }
        return response;
    }

    private HttpResponse<String> exchange(HttpRequest.Builder request) {
        // The timeout of the request ends with the first bytes of the answer. This one covers all of it.
        var answer = http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString());
        try {
            return answer.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException failure) {
            throw new IllegalStateException("the ledger did not answer", failure.getCause());
        } catch (TimeoutException late) {
            answer.cancel(true);
            throw new IllegalStateException("the ledger did not answer in time", late);
        } catch (InterruptedException interrupted) {
            answer.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the ledger", interrupted);
        }
    }

    private String errorCode(HttpResponse<String> response) {
        try {
            return json.readTree(response.body()).path("errorCode").asString("");
        } catch (RuntimeException notJson) {
            return "";
        }
    }

    /** The code only: Formance messages name accounts. */
    private IllegalStateException unexpected(String action, HttpResponse<String> response) {
        return new IllegalStateException("the ledger could not " + action + ": " + response.statusCode() + " " + errorCode(response));
    }

    private static String asset(Currency currency) {
        return currency + "/" + MINOR_DIGITS;
    }

    private static String account(String accountRef) {
        if (LedgerAccounts.isLoss(accountRef)) {
            return LOSSES + segment(accountRef.substring(accountRef.indexOf(':') + 1));
        }
        return LedgerAccounts.isReturn(accountRef)
                ? "returns:" + segment(accountRef.substring(accountRef.indexOf(':') + 1))
                : "customers:" + segment(accountRef);
    }

    /** Formance allows letters, digits, and "-_". Anything else, and "_" itself, becomes "_" plus hex, so no two refs collide. */
    private static String segment(String ref) {
        if (ref == null || ref.isBlank()) {
            throw new IllegalArgumentException("account reference is required");
        }
        var segment = new StringBuilder();
        for (var value : ref.getBytes(StandardCharsets.UTF_8)) {
            var character = (char) (value & 0xff);
            var plain = character == '-' || (character < 128 && Character.isLetterOrDigit(character));
            segment.append(plain ? String.valueOf(character) : "_%02x".formatted(value & 0xff));
        }
        return segment.toString();
    }

    /** Extends IllegalStateException: on an account payments owns, it means the money was already used. */
    private static final class InsufficientFunds extends IllegalStateException {
        InsufficientFunds(String key) {
            super("the money for " + key + " is not there");
        }
    }
}
