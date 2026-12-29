package com.fintech.payments.runtime;

import com.fintech.payments.ports.VersionedStore;
import com.fintech.payments.shared.Versioned;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Maps each aggregate type to its repository, so a command can save a model without being
 * handed the repository. Filled once by the composition root.
 */
public final class DomainRegistry {
    private final Map<Class<?>, VersionedStore<?>> stores = new ConcurrentHashMap<>();

    public <T extends Versioned> DomainRegistry register(Class<T> type, VersionedStore<T> store) {
        if (stores.putIfAbsent(type, store) != null) {
            throw new IllegalStateException(type.getSimpleName() + " already has a repository");
        }
        return this;
    }

    @SuppressWarnings("unchecked") // register ties each class to a store of the same type
    <T extends Versioned> VersionedStore<T> storeFor(T model) {
        var store = stores.get(model.getClass());
        if (store == null) {
            throw new IllegalStateException("no repository is registered for " + model.getClass().getSimpleName());
        }
        return (VersionedStore<T>) store;
    }
}
