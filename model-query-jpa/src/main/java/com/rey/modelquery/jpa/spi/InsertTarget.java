package com.rey.modelquery.jpa.spi;

import com.rey.modelquery.annotations.Incubating;
import java.util.List;
import java.util.Objects;

/**
 * What an {@link InsertSupport} reports of an insert's root entity (R-VND-14, D-117).
 *
 * @param id how the provider generates the root's id
 * @param unsupportedMappings mappings described for {@code MQ1805}, empty when none applies. Hibernate reports
 *     a composite id with generated parts, {@code @MapsId} and, until M52.58, {@code JOINED} and secondary
 *     or join tables for providers delegating insert support alone. {@link ProviderSupport#writeTraits} reports
 *     abstract targets, roots written through several tables and inserts that lose columns first.
 * @implSpec R-VND-14, D-116, D-117
 */
@Incubating
public record InsertTarget(IdGeneration id, List<String> unsupportedMappings) {

    public InsertTarget {
        Objects.requireNonNull(id, "id");
        unsupportedMappings = List.copyOf(unsupportedMappings);
    }
}
