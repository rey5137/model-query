package com.rey.modelquery.jpa;

import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.RenderOptions;
import jakarta.persistence.EntityManager;
import java.util.Optional;

/** Access to the internal key select, independent of the public write's R-WRT-08 metamodel check. */
public final class KeysetWriteHooks {
    private KeysetWriteHooks() {}

    /** Resume just past the last valid key. A NULL key must never reach the write callback (AC-PAG-35). */
    public static <M> void resume(EntityManager em, ModelUpdate<?, M> update) {
        var cb = em.getCriteriaBuilder();
        var loop = new KeysetWrite(cb, (on, built, keyset, cursor) -> on.createQuery(built.query()),
                failure -> failure, em, null, Optional.empty());
        var write = new KeysetWrite.Keyed<>(update, update.primaryKey(), update.distinctKeys(),
                (on, run) -> DefaultModelQueryExecutor.writeKeySelect(update.primaryKey(), cb,
                        update.buildKeySelect(cb, RenderOptions.portable()), Optional.empty()),
                (on, keys) -> { throw new AssertionError("unexpected write after the last key: " + keys); },
                update.startAfter(), update::modelKey);
        loop.run(write, 1, false);
    }
}
