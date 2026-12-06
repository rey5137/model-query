package com.rey.modelquery.jpa;

/** Per-executor path choices for the RFC 0029 acceptance spike. */
record EngineSwitches(boolean inlineCount, boolean groupedCount, boolean directMapping, boolean primaryKeyFirst,
        boolean keyGroups) {

    static EngineSwitches defaults() {
        return new EngineSwitches(true, true, true, true, true);
    }
}
