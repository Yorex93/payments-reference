/**
 * In-memory doubles for the customer-payment hot store and the archive reader.
 *
 * <p>They copy the version guard and the shard filter a Spanner adapter would enforce.
 * They are not a persistence design.
 */
package com.fintech.payments.projection.memory;
