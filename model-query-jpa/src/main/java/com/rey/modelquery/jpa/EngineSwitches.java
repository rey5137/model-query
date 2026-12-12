package com.rey.modelquery.jpa;

/** The statement and mapping choices of one executor (R-QA-14). */
final class EngineSwitches {

    private final boolean inlineCount;
    private final boolean groupedCount;
    private final boolean directMapping;
    private final boolean primaryKeyFirst;
    private final boolean keyGroups;
    private final boolean keyJoinProof;

    EngineSwitches(boolean inlineCount, boolean groupedCount, boolean directMapping, boolean primaryKeyFirst,
            boolean keyGroups, boolean keyJoinProof) {
        this.inlineCount = inlineCount;
        this.groupedCount = groupedCount;
        this.directMapping = directMapping;
        this.primaryKeyFirst = primaryKeyFirst;
        this.keyGroups = keyGroups;
        this.keyJoinProof = keyJoinProof;
    }

    static EngineSwitches defaults() {
        return new EngineSwitches(true, true, true, true, true, true);
    }

    boolean inlineCount() {
        return inlineCount;
    }

    boolean groupedCount() {
        return groupedCount;
    }

    boolean directMapping() {
        return directMapping;
    }

    boolean primaryKeyFirst() {
        return primaryKeyFirst;
    }

    boolean keyGroups() {
        return keyGroups;
    }

    boolean keyJoinProof() {
        return keyJoinProof;
    }
}
