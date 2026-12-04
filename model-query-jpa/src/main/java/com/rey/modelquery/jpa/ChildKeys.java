package com.rey.modelquery.jpa;

import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Objects;
import java.util.Set;

/**
 * Per-parent dedupe without a hash table for small child groups (R-FCH-04, D-99). Grows only: removal is
 * unsupported.
 */
final class ChildKeys extends AbstractSet<Object> {

    private static final int LINEAR_LIMIT = 8;

    private Object[] small = new Object[LINEAR_LIMIT];
    private int size;
    private Set<Object> large;

    @Override
    public boolean add(Object key) {
        if (large != null) {
            return large.add(key);
        }
        for (int i = 0; i < size; i++) {
            if (Objects.equals(small[i], key)) {
                return false;
            }
        }
        if (size < LINEAR_LIMIT) {
            small[size++] = key;
            return true;
        }
        large = new HashSet<>(Arrays.asList(small));
        small = null;
        return large.add(key);
    }

    @Override
    public boolean contains(Object key) {
        if (large != null) {
            return large.contains(key);
        }
        for (int i = 0; i < size; i++) {
            if (Objects.equals(small[i], key)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public int size() {
        return large == null ? size : large.size();
    }

    @Override
    public Iterator<Object> iterator() {
        return Collections.unmodifiableCollection(
                large == null ? Arrays.asList(small).subList(0, size) : large).iterator();
    }
}
