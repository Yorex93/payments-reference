package com.fintech.payments.shared;

/**
 * Who asked for something. The type says which kind of actor it is, so an API client that
 * calls itself "scheduler" is still an API client. Stored with every event, so anything
 * added to a kind here, such as roles, reaches the audit trail too.
 *
 * <p>This records who the request says it came from. Nothing here proves it.
 */
public sealed interface Principal {
    String id();

    String kind();

    /** One string for logs and storage, for example {@code caller:demo-caller}. */
    default String reference() {
        return kind() + ":" + id();
    }

    /** The inverse of {@link #kind} and {@link #id}, for reading a stored principal. */
    static Principal of(String kind, String id) {
        return switch (kind) {
            case "caller" -> new ApiClient(id);
            case "provider" -> new Provider(id);
            case "merchant" -> new Merchant(id);
            case "staff" -> new Staff(id);
            case "system" -> new SystemJob(id);
            default -> throw new IllegalArgumentException("unknown principal kind " + kind);
        };
    }

    record ApiClient(String id) implements Principal {
        public ApiClient {
            requireId(id);
        }

        @Override
        public String kind() {
            return "caller";
        }
    }

    record Provider(String id) implements Principal {
        public Provider {
            requireId(id);
        }

        @Override
        public String kind() {
            return "provider";
        }
    }

    record Merchant(String id) implements Principal {
        /** For requests that do not say which merchant user decided. */
        public static final Merchant UNIDENTIFIED = new Merchant("unidentified");

        public Merchant {
            requireId(id);
        }

        @Override
        public String kind() {
            return "merchant";
        }
    }

    record Staff(String id) implements Principal {
        /** For requests that do not say which member of staff decided. */
        public static final Staff UNIDENTIFIED = new Staff("unidentified");

        public Staff {
            requireId(id);
        }

        @Override
        public String kind() {
            return "staff";
        }
    }

    record SystemJob(String id) implements Principal {
        public SystemJob {
            requireId(id);
        }

        @Override
        public String kind() {
            return "system";
        }
    }

    private static void requireId(String id) {
        Limits.require(id, "principal id", Limits.IDENTIFIER);
    }
}
