package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.List;

/**
 * A row whose {@code @Version} is {@code NULL}, as one written outside the persistence provider: a bulk write changes
 * it and leaves its version {@code NULL} (spec api/14 R-WRT-16, R-WRT-35).
 */
class NullVersionWriteTest {

    record Named(Long id, String name) {}

    private static final TableField<Imported, Imported> ROOT = TableField.root(Imported.class);
    private static final ColumnField<Named, Imported, Long> ID =
            ColumnField.of(Named.class, ROOT, "id", Long.class);
    private static final ColumnField<Named, Imported, String> NAME =
            ColumnField.of(Named.class, ROOT, "name", String.class);

    @TckTest
    void ac_wrt_55_a_bulk_update_leaves_a_null_version_null(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Imported.class)) {
            seed(p);
            var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(NAME, "N").all().build();

            long written = p.factory().fromTransaction(session -> ModelQueryExecutor
                    .create(session, Imported.class, ModelQueryConfig.defaults()).update(update));

            assertThat(written).isEqualTo(2);
            assertThat(p.rows("select id, name, version from mq_imported order by id"))
                    .containsExactly("1|N|null", "2|N|5");
        }
    }

    @TckTest
    void ac_wrt_55_a_do_update_leaves_a_null_version_null(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Imported.class)) {
            seed(p);
            var columns = InsertColumns.<Named, Imported>of(ROOT).addKey(ID, Named::id)
                    .add(NAME, Named::name);
            var upsert = ValuesInsert.builder(columns, Long.class, List.of(new Named(1L, "N"), new Named(2L, "N")))
                    .onConflict(ID).doUpdate(u -> u.setFromRow(NAME)).anyUniqueKey().build();

            p.factory().inTransaction(session -> ModelQueryExecutor
                    .create(session, Imported.class, ModelQueryConfig.defaults()).insert(upsert));

            assertThat(p.rows("select id, name, version from mq_imported order by id"))
                    .containsExactly("1|N|null", "2|N|5");
        }
    }

    /** Row 1 with no version, row 2 at version 4, in a table of its own making: Hibernate 7 declares it NOT NULL. */
    private static void seed(InsertProbes p) {
        p.jdbc("drop table mq_imported");
        p.jdbc("create table mq_imported (id bigint primary key, name varchar(20), version integer)");
        p.jdbc("insert into mq_imported (id, name, version) values (1, 'r1', null), (2, 'r2', 4)");
    }

    @Entity
    @Table(name = "mq_imported")
    static class Imported {
        @Id Long id;

        String name;

        @Version
        Integer version;
    }
}
