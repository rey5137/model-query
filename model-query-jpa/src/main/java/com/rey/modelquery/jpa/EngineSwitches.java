package com.rey.modelquery.jpa;

/** The statement and mapping choices of one executor (R-QA-14). */
final class EngineSwitches {

    private final boolean inlineCount;
    private final boolean groupedCount;
    private final boolean directMapping;
    private final boolean primaryKeyFirst;
    private final boolean keyGroups;
    private final boolean keyJoinProof;
    private final boolean correlatedChildRounds;
    private final boolean firstPerParentRounds;

    EngineSwitches(boolean inlineCount, boolean groupedCount, boolean directMapping, boolean primaryKeyFirst,
            boolean keyGroups, boolean keyJoinProof, boolean correlatedChildRounds, boolean firstPerParentRounds) {
        this.inlineCount = inlineCount;
        this.groupedCount = groupedCount;
        this.directMapping = directMapping;
        this.primaryKeyFirst = primaryKeyFirst;
        this.keyGroups = keyGroups;
        this.keyJoinProof = keyJoinProof;
        this.correlatedChildRounds = correlatedChildRounds;
        this.firstPerParentRounds = firstPerParentRounds;
    }

    boolean firstPerParentRounds() {
        return firstPerParentRounds;
    }

    static EngineSwitches defaults() {
        return new EngineSwitches(true, true, true, true, true, true, true, true);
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

    /**
     * Whether a correlated child loads in two-root rounds of many parent keys; off, each parent loads alone through the
     * correlated sub-query lift with its own parent-key bind, the reference the rounds are checked against (R-FCH-25).
     */
    boolean correlatedChildRounds() {
        return correlatedChildRounds;
    }
}
