package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.ConstraintMode;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

class InverseCopyTest {
    @Entity(name = "CopyInverse")
    @Table(name = "mq_copy_inverse64")
    static class Inverse {
        @Id Long id;
        @OneToOne(mappedBy = "parent") Owner owner;
    }

    @Entity(name = "CopyOwner")
    @Table(name = "mq_copy_owner64")
    static class Owner {
        @Id Long id;
        @OneToOne
        @JoinColumn(name = "parent_id", foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Inverse parent;
    }

    @TckTest
    void ac_wrt_69_an_inverse_copy_cannot_overwrite_the_rows_own_key(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, Inverse.class, Owner.class)) {
            p.jdbc("insert into mq_copy_inverse64(id) values (17)");
            p.jdbc("insert into mq_copy_owner64(id,parent_id) values (43,17)");
            var root = TableField.root(Inverse.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var owner = ColumnField.of(Long.class, root, "owner", Owner.class);
            var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .setExpression(owner, (stored, cb) -> stored).all().build();
            p.factory().inTransaction(em -> {
                p.forget();
                var x = ModelQueryExecutor.create(em, Inverse.class, ModelQueryConfig.defaults());
                assertThatThrownBy(() -> x.update(update)).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1609)).hasMessageContaining("inverse side");
                assertThat(p.statements()).isEmpty();
            });
            assertThat(p.rows("select id from mq_copy_inverse64")).containsExactly("17");
            assertThat(p.rows("select id,parent_id from mq_copy_owner64")).containsExactly("43|17");
        }
    }
}
