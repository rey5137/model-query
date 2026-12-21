package com.rey.modelquery.tck.arch.fixture.jpa;

/** Violates the dependency direction of the Jackson adapter. */
public class BadJpaJackson {
    com.rey.modelquery.tck.arch.fixture.jackson.BadJackson adapter;
}
