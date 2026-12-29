package com.fintech.payments.roles;

import com.fintech.payments.ports.AcceptanceRequirement;
import com.fintech.payments.ports.DestinationPolicy;
import com.fintech.payments.ports.ResolvedAccount;
import com.fintech.payments.providers.eg.EgyptianAchProvider;
import com.fintech.payments.providers.eg.EgyptianInboundAdapter;
import com.fintech.payments.providers.eg.InstaPayProvider;
import com.fintech.payments.providers.ke.MpesaB2cProvider;
import com.fintech.payments.providers.ke.MpesaInboundAdapter;
import com.fintech.payments.providers.ng.AsyncNipProvider;
import com.fintech.payments.providers.ng.NgPosInboundAdapter;
import com.fintech.payments.providers.ng.SyncNipProvider;
import com.fintech.payments.providers.za.PayShapProvider;
import com.fintech.payments.providers.za.SouthAfricanEftProvider;
import com.fintech.payments.providers.za.SouthAfricanInboundAdapter;
import com.fintech.payments.routing.ProviderCandidate;
import com.fintech.payments.routing.RoutingPolicy;
import com.fintech.payments.routing.RoutingStrategy;
import com.fintech.payments.runtime.CommandInterceptor;
import com.fintech.payments.shared.InstitutionId;
import com.fintech.payments.shared.Market;
import com.fintech.payments.shared.ProviderOutcome;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Scripted providers and routes for every market. */
public final class DemoPlatform {
    private DemoPlatform() {
    }

    public static PaymentsComposition create() {
        return builder().build();
    }

    /** The demo providers and routes, open to a real database or ledger. */
    public static PaymentsBuilder builder(CommandInterceptor... interceptors) {
        var ngBank = new InstitutionId("demo-ng-bank");
        var keWallet = new InstitutionId("demo-ke-wallet");
        var egBank = new InstitutionId("demo-eg-bank");
        var zaBank = new InstitutionId("demo-za-bank");
        var nip = new SyncNipProvider("demo-ng-nip-a").scriptSubmit(new ProviderOutcome.Succeeded("demo-ng-sync"));
        var asyncNip = new AsyncNipProvider("demo-ng-nip-async").scriptSubmit(new ProviderOutcome.Unknown("DEMO_TIMEOUT"));
        var mpesa = new MpesaB2cProvider().scriptSubmit(new ProviderOutcome.Accepted("demo-ke-ack"));
        var instapay = new InstaPayProvider().scriptSubmit(new ProviderOutcome.Succeeded("demo-eg-instant"));
        var ach = new EgyptianAchProvider().scriptSubmit(new ProviderOutcome.Accepted("demo-eg-batch"));
        var payshap = new PayShapProvider().scriptSubmit(new ProviderOutcome.Succeeded("demo-za-instant"));
        var eft = new SouthAfricanEftProvider().scriptSubmit(new ProviderOutcome.Accepted("demo-za-batch"));
        var builder = PaymentsComposition.builder();
        List.of(interceptors).forEach(builder::interceptor);
        return builder
                .provider(nip)
                .provider(asyncNip)
                .provider(mpesa)
                .provider(instapay)
                .provider(ach)
                .provider(payshap)
                .provider(eft)
                .inboundProvider(new NgPosInboundAdapter())
                .inboundProvider(new MpesaInboundAdapter())
                .inboundProvider(new EgyptianInboundAdapter())
                .inboundProvider(new SouthAfricanInboundAdapter())
                .account(Market.NG, "0001112299", new ResolvedAccount("0001112299", "demo-friend",
                        new DestinationPolicy("CURRENT", "demo-friend", AcceptanceRequirement.NONE, "demo-friend")))
                .policy(priorityPolicy(Market.NG, nip.providerCode(), ngBank))
                .policy(priorityPolicy(Market.KE, mpesa.providerCode(), keWallet))
                .policy(priorityPolicy(Market.EG, instapay.providerCode(), egBank))
                .policy(priorityPolicy(Market.ZA, payshap.providerCode(), zaBank));
    }

    private static RoutingPolicy priorityPolicy(Market market, String providerCode, InstitutionId institutionId) {
        var group = "demo-" + market.name().toLowerCase(Locale.ROOT) + "-group";
        return new RoutingPolicy(
                market,
                1,
                true,
                RoutingStrategy.PRIORITY,
                0,
                group,
                List.of(new ProviderCandidate(providerCode, market, 0, 10, 1_000_000, 1, 100_000_000, Set.of(institutionId), group)),
                List.of()
        );
    }
}
