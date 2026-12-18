package com.rey.modelquery.tck.arch.fixture.jpa;

/** Violates the dependency direction of the GraphQL adapter. */
public class BadJpaGraphQl {
    com.rey.modelquery.tck.arch.fixture.graphql.BadGraphQl adapter;
}
