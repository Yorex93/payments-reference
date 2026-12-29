package com.fintech.payments.shared;

/**
 * Where money is going or where it came from. Sealed so every market address is a
 * distinct type: a Nigerian account number, a Kenyan wallet, paybill, or till, an
 * Egyptian IBAN or payment address, a South African proxy id or branch-code account.
 *
 * <p>The type carries its {@link Market}. Aggregates check that the destination's market
 * matches the payment and otherwise do not inspect the shape. Adding a market means a
 * new permitted subtype here plus an adapter, not a conditional in {@code Transfer} or
 * {@code IncomingCredit}. {@link #fingerprint()} is a short hash for logs and lookups;
 * {@link #maskedIdentifier()} is what may be shown. The raw identifier stays off those paths.
 */
public sealed interface Destination {

    Market market();

    InstitutionId institutionId();

    String identifier();

    default String maskedIdentifier() {
        return Identifiers.mask(identifier());
    }

    default String fingerprint() {
        return Identifiers.fingerprint(market(), institutionId(), identifier());
    }

    /**
     * Whether a payment can be sent there at all. Checked when somebody asks us to pay. An address
     * that money came from is recorded as it is: refusing it would not send the money back.
     */
    default boolean wellFormed() {
        return switch (this) {
            case NigerianBankAccount bank -> bank.accountNumber().matches("\\d{10}");
            case KenyanMpesaWallet wallet -> wallet.phoneNumber().matches("254\\d{9}");
            case KenyanPaybill paybill -> paybill.paybillNumber().matches("\\d{5,7}") && paybill.accountReference().matches("[\\w ./-]{1,20}");
            case KenyanTill till -> till.tillNumber().matches("\\d{5,7}");
            case EgyptianIban bank -> bank.iban().matches("EG\\d{27}") && Identifiers.ibanChecksumFits(bank.iban());
            case EgyptianIpa address -> address.paymentAddress().matches("[\\w.-]{1,64}@[\\w.-]{1,64}");
            case SouthAfricanShapId id -> id.shapId().matches("[\\w.+-]{1,64}@[\\w.-]{1,64}");
            case SouthAfricanBankAccount bank -> bank.accountNumber().matches("\\d{7,11}") && bank.branchCode().matches("\\d{6}");
        };
    }

    record NigerianBankAccount(InstitutionId institutionId, String accountNumber) implements Destination {
        public NigerianBankAccount {
            requireInstitution(institutionId);
            accountNumber = requireText(accountNumber, "account number");
        }

        @Override
        public Market market() {
            return Market.NG;
        }

        @Override
        public String identifier() {
            return accountNumber;
        }
    }

    record KenyanMpesaWallet(InstitutionId institutionId, String phoneNumber) implements Destination {
        public KenyanMpesaWallet {
            requireInstitution(institutionId);
            phoneNumber = requireText(phoneNumber, "phone number");
        }

        @Override
        public Market market() {
            return Market.KE;
        }

        @Override
        public String identifier() {
            return phoneNumber;
        }
    }

    record KenyanPaybill(InstitutionId institutionId, String paybillNumber, String accountReference) implements Destination {
        public KenyanPaybill {
            requireInstitution(institutionId);
            paybillNumber = requireText(paybillNumber, "paybill number");
            accountReference = requireText(accountReference, "account reference");
        }

        @Override
        public Market market() {
            return Market.KE;
        }

        @Override
        public String identifier() {
            return paybillNumber + "/" + accountReference;
        }

        @Override
        public String maskedIdentifier() {
            return Identifiers.mask(paybillNumber);
        }
    }

    record KenyanTill(InstitutionId institutionId, String tillNumber) implements Destination {
        public KenyanTill {
            requireInstitution(institutionId);
            tillNumber = requireText(tillNumber, "till number");
        }

        @Override
        public Market market() {
            return Market.KE;
        }

        @Override
        public String identifier() {
            return tillNumber;
        }
    }

    record EgyptianIban(InstitutionId institutionId, String iban) implements Destination {
        public EgyptianIban {
            requireInstitution(institutionId);
            iban = requireText(iban, "iban");
            if (!iban.startsWith("EG")) {
                throw new IllegalArgumentException("sample Egyptian IBAN must start with EG");
            }
        }

        @Override
        public Market market() {
            return Market.EG;
        }

        @Override
        public String identifier() {
            return iban;
        }
    }

    record EgyptianIpa(InstitutionId institutionId, String paymentAddress) implements Destination {
        public EgyptianIpa {
            requireInstitution(institutionId);
            paymentAddress = requireText(paymentAddress, "payment address");
            if (!paymentAddress.contains("@")) {
                throw new IllegalArgumentException("sample payment address must contain @");
            }
        }

        @Override
        public Market market() {
            return Market.EG;
        }

        @Override
        public String identifier() {
            return paymentAddress;
        }
    }

    record SouthAfricanShapId(InstitutionId institutionId, String shapId) implements Destination {
        public SouthAfricanShapId {
            requireInstitution(institutionId);
            shapId = requireText(shapId, "shap id");
        }

        @Override
        public Market market() {
            return Market.ZA;
        }

        @Override
        public String identifier() {
            return shapId;
        }
    }

    record SouthAfricanBankAccount(InstitutionId institutionId, String accountNumber, String branchCode) implements Destination {
        public SouthAfricanBankAccount {
            requireInstitution(institutionId);
            accountNumber = requireText(accountNumber, "account number");
            branchCode = requireText(branchCode, "branch code");
        }

        @Override
        public Market market() {
            return Market.ZA;
        }

        @Override
        public String identifier() {
            return branchCode + "/" + accountNumber;
        }

        @Override
        public String maskedIdentifier() {
            return Identifiers.mask(accountNumber);
        }
    }

    private static void requireInstitution(InstitutionId institutionId) {
        if (institutionId == null) {
            throw new IllegalArgumentException("institution is required");
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.strip();
    }
}
