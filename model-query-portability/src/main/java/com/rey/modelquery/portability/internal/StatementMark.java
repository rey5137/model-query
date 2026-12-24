package com.rey.modelquery.portability.internal;

import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.spi.VendorProfile;
import jakarta.persistence.EntityManagerFactory;

/**
 * Whether a statement after a call's first could still be refused on one target, told from its factory, its vendor
 * profile and the check's configuration.
 *
 * @implSpec R-INS-12, D-418
 */
@FunctionalInterface
interface StatementMark {

    boolean test(EntityManagerFactory emf, VendorProfile profile, ModelQueryConfig config);
}
