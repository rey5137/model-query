package com.rey.modelquery.hibernate;

import java.util.Arrays;
import org.hibernate.Version;
import org.hibernate.query.sqm.mutation.spi.SqmMultiTableInsertStrategy;

/** The handler introduced with buildHandler groups insert columns by table id (D-440). */
final class HibernateLine {
    private static final boolean BUILD_HANDLER = Arrays.stream(SqmMultiTableInsertStrategy.class.getDeclaredMethods())
            .anyMatch(method -> method.getName().equals("buildHandler"));

    private HibernateLine() {}

    static boolean insertColumnsByTableId() {
        return BUILD_HANDLER;
    }

    static boolean assignsEachColumn() {
        return Version.getVersionString().startsWith("6.");
    }
}
