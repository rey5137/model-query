package com.rey.modelquery.tck.arch.fixture.graphql;

import com.rey.modelquery.tck.arch.fixture.core.EngineOnly;
import com.rey.modelquery.tck.arch.fixture.jpa.JpaWithProtectedPart;
import com.rey.modelquery.tck.arch.fixture.jpa.vendor.VendorResolver;

/** Violates R-GQL-09: an unlisted engine-facing member and type, a non-public jpa type and a jpa.vendor type. */
public class BadGraphQlSeams extends JpaWithProtectedPart {
    Part part;
    EngineOnly.Internal internal;

    void use() {
        EngineOnly.seam();
        VendorResolver.productNameOf();
    }
}
