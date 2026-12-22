package com.rey.modelquery.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Convert;
import jakarta.persistence.Converter;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentMap;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;

class ExecutorStateTest {
    @Entity(name = "BinaryGroup")
    public static class BinaryGroup {
        @Id public Long id;
        public byte[] bucket;
    }

    private static SessionFactory factory() {
        return new Configuration().addAnnotatedClass(BinaryGroup.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:executor-state")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop").buildSessionFactory();
    }

    @Test
    void ac_src_74_first_use_and_the_other_shared_executor_caches_are_thread_safe() throws Exception {
        var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
        try (var factory = factory(); var em = factory.createEntityManager()) {
            var executor = ModelQueryExecutor.create(em, BinaryGroup.class, config);
            var synchronizedMap = Collections.synchronizedMap(Map.of()).getClass();
            var synchronizedSet = Collections.synchronizedSet(Set.of()).getClass();
            List<String> unsafe = new ArrayList<>();
            for (var field : DefaultModelQueryExecutor.class.getDeclaredFields()) {
                if (Map.class.isAssignableFrom(field.getType()) || Set.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    Object cache = field.get(executor);
                    if (!(cache instanceof ConcurrentMap) && !synchronizedMap.isInstance(cache)
                            && !synchronizedSet.isInstance(cache)) {
                        unsafe.add(field.getName());
                    }
                }
            }
            assertThat(unsafe).isEmpty();
        }
    }

    enum Status { NEW }

    @Converter
    public static class StatusConverter implements AttributeConverter<Status, String> {
        @Override
        public String convertToDatabaseColumn(Status status) {
            return status == null ? null : status.name();
        }

        @Override
        public Status convertToEntityAttribute(String code) {
            return code == null ? null : "N".equals(code) ? Status.NEW : Status.valueOf(code);
        }
    }

    @Entity(name = "CodedGroup")
    public static class CodedGroup {
        @Id public Long id;
        @Convert(converter = StatusConverter.class) public Status status;
    }

    private record StatusCount(Status status, Long count) {}

    @Test
    void ac_pag_10_distinct_sql_groups_can_decode_to_the_same_key() {
        var root = TableField.root(CodedGroup.class);
        var key = ColumnField.of(StatusCount.class, root, "status", Status.class);
        var count = Agg.<StatusCount>count(root);
        var groups = ModelQuery.builder(root, row -> new StatusCount(row.get(key), row.get(count)))
                .select(SelectSet.of(key, count)).groupBy(key).orderBy(key.asc()).build();
        // The existing table accepts legacy codes that Hibernate's generated enum constraint would exclude.
        try (var factory = new Configuration().addAnnotatedClass(CodedGroup.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:coded-groups").buildSessionFactory()) {
            factory.inTransaction(em -> {
                em.createNativeQuery("create table CodedGroup (id bigint primary key, status varchar(8))")
                        .executeUpdate();
                em.createNativeQuery("insert into CodedGroup (id, status) values (1, 'N'), (2, 'NEW'), (3, 'NEW')")
                        .executeUpdate();
                var executor = ModelQueryExecutor.create(em, CodedGroup.class, ModelQueryConfig.defaults());
                var listed = executor.list(groups, Limit.of(10));
                assertThat(listed).containsExactly(new StatusCount(Status.NEW, 1L), new StatusCount(Status.NEW, 2L));
                List<StatusCount> delivered = new ArrayList<>();
                assertThat(executor.export(groups, ExportOptions.of(2), page -> page, delivered::add)).isEqualTo(2);
                assertThat(delivered).isEqualTo(listed);

                delivered.clear();
                assertThat(executor.export(groups, ExportOptions.of(1), page -> page, delivered::add)).isEqualTo(1);
                assertThat(delivered).containsExactly(listed.get(0));
            });
        }
    }

    private record Bucket(byte[] key, Long count) {}

    @Test
    void ac_pag_10_group_keys_compare_nested_and_primitive_arrays_by_content() {
        var first = new DefaultModelQueryExecutor.GroupKey(new Object[] {null, new int[][] {{1}, {2}}});
        var equal = new DefaultModelQueryExecutor.GroupKey(new Object[] {null, new int[][] {{1}, {2}}});
        var other = new DefaultModelQueryExecutor.GroupKey(new Object[] {null, new int[][] {{1}, {3}}});
        assertThat(Set.of(first)).contains(equal).doesNotContain(other);
        assertThat(first.hashCode()).isEqualTo(equal.hashCode());
    }

    @Test
    void ac_pag_10_a_shifted_binary_group_is_exported_once() {
        var root = TableField.root(BinaryGroup.class);
        var key = ColumnField.of(Bucket.class, root, "bucket", byte[].class);
        var count = Agg.<Bucket>count(root);
        var groups = ModelQuery.builder(root, row -> new Bucket(row.get(key), row.get(count)))
                .select(SelectSet.of(key, count)).groupBy(key).orderBy(key.asc()).build();
        try (var factory = factory()) {
            factory.inTransaction(em -> {
                em.createNativeQuery("insert into BinaryGroup (id, bucket) values (1, X'01'), (2, X'02'), (3, X'03')")
                        .executeUpdate();
                var executor = ModelQueryExecutor.create(em, BinaryGroup.class, ModelQueryConfig.defaults());
                List<Byte> delivered = new ArrayList<>();
                long passed = executor.export(groups, ExportOptions.of(2), page -> {
                    if (delivered.isEmpty()) {
                        // The second page starts with a fresh byte array for the group just delivered.
                        em.createNativeQuery("insert into BinaryGroup (id, bucket) values (4, X'00')").executeUpdate();
                    }
                    return page;
                }, group -> delivered.add(group.key()[0]));
                assertThat(delivered).containsExactly((byte) 1, (byte) 2, (byte) 3);
                assertThat(passed).isEqualTo(3);
            });
        }
    }
}
