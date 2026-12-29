package com.fintech.payments.adapter.web;

import com.fintech.payments.adapter.web.dto.ConfirmTransferRequest;
import com.fintech.payments.adapter.web.dto.CreditAttentionResponse;
import com.fintech.payments.adapter.web.dto.CreditDecisionResponse;
import com.fintech.payments.adapter.web.dto.CustomerPaymentItemResponse;
import com.fintech.payments.adapter.web.dto.CustomerPaymentPageResponse;
import com.fintech.payments.adapter.web.dto.InboundCallbackRequest;
import com.fintech.payments.adapter.web.dto.InboundCreditResponse;
import com.fintech.payments.adapter.web.dto.OutboundCallbackRequest;
import com.fintech.payments.adapter.web.dto.PrepareTransferRequest;
import com.fintech.payments.adapter.web.dto.PrepareTransferResponse;
import com.fintech.payments.adapter.web.dto.TransferAttentionResponse;
import com.fintech.payments.adapter.web.dto.TransferDecisionResponse;
import com.fintech.payments.adapter.web.dto.TransferResponse;
import com.fintech.payments.inbound.app.CreditAttention;
import com.fintech.payments.inbound.app.DecisionResult;
import com.fintech.payments.inbound.domain.IncomingCredit;
import com.fintech.payments.outbound.app.ConfirmCommand;
import com.fintech.payments.outbound.app.PrepareCommand;
import com.fintech.payments.outbound.app.TransferAttention;
import com.fintech.payments.outbound.app.TransferDecision;
import com.fintech.payments.outbound.domain.PaymentIntent;
import com.fintech.payments.outbound.domain.Transfer;
import com.fintech.payments.projection.CustomerPayment;
import com.fintech.payments.projection.CustomerPaymentSource;
import com.fintech.payments.projection.CustomerStatusMapper;
import com.fintech.payments.projection.PaymentFeedPage;
import com.fintech.payments.providers.spi.RawInboundMessage;
import com.fintech.payments.shared.ConfigStamp;
import com.fintech.payments.shared.Currency;
import com.fintech.payments.shared.Destination;
import com.fintech.payments.shared.IdempotencyKey;
import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Limits;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.Money;
import com.fintech.payments.shared.ProviderOutcome;
import com.fintech.payments.shared.RefusedRequestException;
import com.fintech.payments.shared.TransferProfile;

import java.time.Instant;
import java.util.Arrays;
import java.util.function.Supplier;

/**
 * Maps web DTOs onto application commands and domain results back onto web responses.
 * Controllers stay free of aggregate construction.
 */
public final class WebMappings {
    private WebMappings() {
    }

    /** Runs a mapping. What it refuses is the caller's mistake, unlike the same exception from the core. */
    public static <T> T valid(Supplier<T> mapping) {
        try {
            return mapping.get();
        } catch (IllegalArgumentException refused) {
            throw new RefusedRequestException(refused.getMessage(), refused);
        }
    }

    public static TransferAttention.Reason reason(String value) {
        return oneOf(TransferAttention.Reason.class, value, "reason");
    }

    private static <E extends Enum<E>> E oneOf(Class<E> type, String value, String name) {
        return Arrays.stream(type.getEnumConstants()).filter(constant -> constant.name().equals(value)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown " + name));
    }

    public static PrepareCommand prepareCommand(PrepareTransferRequest request) {
        var market = oneOf(Market.class, request.market(), "market");
        return new PrepareCommand(
                market,
                request.callerId(),
                new Money(request.amountMinor(), oneOf(Currency.class, request.currency(), "currency")),
                payable(destination(request.destinationType(), request.institutionId(), request.identifier(), request.identifierDetail())),
                request.channel() == null || request.channel().isBlank() ? "API" : request.channel(),
                stamp(market)
        );
    }

    private static Destination payable(Destination destination) {
        if (!destination.wellFormed()) {
            throw new IllegalArgumentException("identifier is not one of a " + destination.getClass().getSimpleName());
        }
        return destination;
    }

    public static ConfirmCommand confirmCommand(ConfirmTransferRequest request) {
        var profile = request.profile() == null || request.profile().isBlank()
                ? TransferProfile.CUSTOMER
                : oneOf(TransferProfile.class, request.profile(), "profile");
        if (profile != TransferProfile.CUSTOMER && profile != TransferProfile.INTERNAL) {
            throw new IllegalArgumentException("callers may ask for CUSTOMER or INTERNAL");
        }
        return new ConfirmCommand(
                request.intentId(),
                request.callerId(),
                new IdempotencyKey(request.idempotencyKey()),
                profile,
                request.sourceAccountId(),
                oneOf(Market.class, request.market(), "market")
        );
    }

    public static PrepareTransferResponse prepareResponse(PaymentIntent intent) {
        return new PrepareTransferResponse(
                intent.id().toString(),
                intent.state().name(),
                intent.routeAvailable(),
                intent.expiresAt().toString()
        );
    }

    public static TransferResponse transferResponse(Transfer transfer) {
        var source = transfer.profile() == TransferProfile.INTERNAL
                ? CustomerPaymentSource.INTERNAL_TRANSFER
                : CustomerPaymentSource.TRANSFER;
        var customerStatus = CustomerStatusMapper.customerStatus(source, transfer.state().name()).name();
        return new TransferResponse(
                transfer.id().toString(),
                customerStatus,
                customerStatus,
                transfer.version(),
                transfer.attempts().size()
        );
    }

    public static CustomerPaymentPageResponse page(PaymentFeedPage page) {
        return new CustomerPaymentPageResponse(
                page.items().stream().map(WebMappings::item).toList(),
                page.nextCursor(),
                page.hasMore()
        );
    }

    public static InboundCreditResponse credit(IncomingCredit credit) {
        return new InboundCreditResponse(credit.id().toString(), credit.state().name(), credit.version());
    }

    public static CreditDecisionResponse decision(DecisionResult result) {
        var applied = result instanceof DecisionResult.Applied;
        var reason = result instanceof DecisionResult.Unchanged(_, var why) ? why : null;
        return new CreditDecisionResponse(
                result.credit().id().toString(),
                result.credit().state().name(),
                result.credit().version(),
                applied,
                reason
        );
    }

    public static CreditAttentionResponse attention(CreditAttention attention) {
        return new CreditAttentionResponse(attention.creditId().toString(), attention.version(), attention.reason().name(),
                attention.since(), attention.overdue());
    }

    public static TransferAttentionResponse attention(TransferAttention attention) {
        return new TransferAttentionResponse(attention.transferId().toString(), attention.attemptId() == null ? null : attention.attemptId().toString(),
                attention.providerCode(), attention.reason().name(), attention.since());
    }

    public static TransferDecisionResponse decision(TransferDecision decision) {
        var transfer = decision.transfer();
        var reason = decision instanceof TransferDecision.Unchanged(_, var why) ? why : null;
        return new TransferDecisionResponse(transfer.id().toString(), transfer.state().name(), transfer.version(),
                decision instanceof TransferDecision.Applied, reason);
    }

    public static ProviderOutcome outcome(OutboundCallbackRequest request) {
        return switch (request.outcome()) {
            case "SUCCEEDED" -> new ProviderOutcome.Succeeded(required(request.providerRef(), "providerRef"));
            case "ACCEPTED" -> new ProviderOutcome.Accepted(required(request.providerRef(), "providerRef"));
            // A failure that does not say whether money moved must not free the hold or be paid again.
            case "FAILED" -> request.moneyMoved() == null
                    ? new ProviderOutcome.Unknown(required(request.reason(), "reason"))
                    : new ProviderOutcome.Failed(request.moneyMoved(), required(request.reason(), "reason"));
            case "UNKNOWN" -> new ProviderOutcome.Unknown(required(request.reason(), "reason"));
            default -> throw new IllegalArgumentException("unknown outcome");
        };
    }

    public static Destination destination(String type, String institutionId, String identifier, String detail) {
        var institution = new InstitutionId(institutionId);
        Limits.require(identifier, "identifier", Limits.IDENTIFIER);
        if (detail != null) {
            Limits.require(detail, "identifier detail", Limits.IDENTIFIER);
        }
        return switch (type) {
            case "NigerianBankAccount" -> new Destination.NigerianBankAccount(institution, identifier);
            case "KenyanMpesaWallet" -> new Destination.KenyanMpesaWallet(institution, identifier);
            case "KenyanPaybill" -> new Destination.KenyanPaybill(institution, identifier, detail);
            case "KenyanTill" -> new Destination.KenyanTill(institution, identifier);
            case "EgyptianIban" -> new Destination.EgyptianIban(institution, identifier);
            case "EgyptianIpa" -> new Destination.EgyptianIpa(institution, identifier);
            case "SouthAfricanBankAccount" -> new Destination.SouthAfricanBankAccount(institution, identifier, detail);
            case "SouthAfricanShapId" -> new Destination.SouthAfricanShapId(institution, identifier);
            default -> throw new IllegalArgumentException("unsupported destination type");
        };
    }

    public static ConfigStamp stamp(Market market) {
        return new ConfigStamp("git:demo", "bundle:demo-1", market, "demo-rule", "DEFAULT", 1);
    }

    public static RawInboundMessage inbound(InboundCallbackRequest request) {
        var market = oneOf(Market.class, request.market(), "market");
        return new RawInboundMessage(
                request.provider(),
                market,
                request.method(),
                request.providerRef(),
                new Money(request.amountMinor(), oneOf(Currency.class, request.currency(), "currency")),
                destination(request.destinationType(), request.institutionId(), request.payerIdentifier(), request.payerIdentifierDetail()),
                request.destinationAccountRef(),
                stamp(market),
                Instant.now()
        );
    }

    private static CustomerPaymentItemResponse item(CustomerPayment payment) {
        return new CustomerPaymentItemResponse(
                payment.paymentId().toString(),
                payment.leg().name(),
                payment.source().name(),
                payment.status().name(),
                payment.amount().amountMinor(),
                payment.amount().currency().name(),
                payment.createdAt().toString()
        );
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }
}
