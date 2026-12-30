package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.core.BuiltQuery;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.Phase;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.Slice;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.benchmarks.KeyJoinDatabase.Line;
import com.rey.modelquery.tck.benchmarks.KeyJoinDatabase.Sku;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.criteria.CriteriaBuilder;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.hibernate.SessionFactory;

final class UnreadJoinQueries {
    static final int LINES = 500;
    static final int SKUS = 100;
    static final int PAGE_SIZE = 50;

    private static final TableField<Line, Line> LINES_ROOT = TableField.root(Line.class);
    private static final PageSpec FIRST_PAGE = PageSpec.ofOffset(0, PAGE_SIZE);

    enum Shape {
        NONE_0(null, 0, 0, 0),
        INNER_14(JoinKind.INNER, 2, 12, 0),
        ALL_14(JoinKind.LEFT, 2, 12, 14),
        READ_13_OF_14(JoinKind.LEFT, 2, 12, 13),
        READ_1_OF_2(JoinKind.LEFT, 1, 1, 1),
        READ_0_OF_1(JoinKind.LEFT, 0, 1, 0),
        READ_0_OF_14(JoinKind.LEFT, 2, 12, 0);

        private final JoinKind joinKind;
        private final int idJoins;
        private final int trustJoins;
        private final int readCount;

        Shape(JoinKind joinKind, int idJoins, int trustJoins, int readCount) {
            this.joinKind = joinKind;
            this.idJoins = idJoins;
            this.trustJoins = trustJoins;
            this.readCount = readCount;
        }

        JoinKind joinKind() {
            return joinKind;
        }

        int idJoins() {
            return idJoins;
        }

        int trustJoins() {
            return trustJoins;
        }

        int totalJoins() {
            return idJoins + trustJoins;
        }

        int readCount() {
            return readCount;
        }
    }

    enum Definition {
        FIXED,
        PER_CALL
    }

    record Row(long id, List<String> labels) {}

    private UnreadJoinQueries() {}

    static HikariDataSource createSeededDataSource() {
        var source = KeyJoinDatabase.dataSource("jdbc:h2:mem:unread-join-" + UUID.randomUUID());
        try (var connection = source.getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (var sql = connection.createStatement()) {
                sql.execute("create table " + KeyJoinDatabase.SKU_TABLE
                        + " (id bigint primary key, code varchar(100) not null, label varchar(100) not null)");
                sql.execute("create unique index " + KeyJoinDatabase.SKU_CODE_INDEX
                        + " on " + KeyJoinDatabase.SKU_TABLE + " (code)");
                sql.execute("create table " + KeyJoinDatabase.LINE_TABLE
                        + " (id bigint primary key, sku_code varchar(100) not null, sku_id bigint not null)");
                try (PreparedStatement insertSku = connection.prepareStatement(
                        "insert into " + KeyJoinDatabase.SKU_TABLE + " (id, code, label) values (?, ?, ?)")) {
                    for (int id = 1; id <= SKUS; id++) {
                        insertSku.setLong(1, id);
                        insertSku.setString(2, skuCode(id));
                        insertSku.setString(3, skuLabel(id));
                        insertSku.addBatch();
                    }
                    insertSku.executeBatch();
                }
                try (PreparedStatement insertLine = connection.prepareStatement(
                        "insert into " + KeyJoinDatabase.LINE_TABLE + " (id, sku_code, sku_id) values (?, ?, ?)")) {
                    for (int id = 1; id <= LINES; id++) {
                        int skuId = skuIdForLine(id);
                        insertLine.setLong(1, id);
                        insertLine.setString(2, skuCode(skuId));
                        insertLine.setLong(3, skuId);
                        insertLine.addBatch();
                    }
                    insertLine.executeBatch();
                }
                connection.commit();
            } catch (SQLException | RuntimeException | Error error) {
                try {
                    connection.rollback();
                } catch (SQLException suppressed) {
                    error.addSuppressed(suppressed);
                }
                throw error;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
            return source;
        } catch (SQLException | RuntimeException | Error error) {
            source.close();
            if (error instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (error instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException("Failed to seed H2 unread-join fixture", error);
        }
    }

    static int skuIdForLine(long lineId) {
        return 1 + (int) ((lineId - 1) % SKUS);
    }

    static String skuCode(int skuId) {
        return "SKU-" + skuId;
    }

    static String skuLabel(int skuId) {
        return "Product " + skuId;
    }

    static ModelQuery<Line, Long, Row> buildDefinition(Shape shape) {
        var rowId = ColumnField.of(Row.class, LINES_ROOT, "id", Long.class);
        var skuId = ColumnField.of(Row.class, LINES_ROOT, "skuId", Long.class);
        var skuCode = ColumnField.of(Row.class, LINES_ROOT, "skuCode", String.class);

        int total = shape.totalJoins();
        List<EntityJoin<Row, Sku>> joins = new ArrayList<>(total);
        for (int i = 0; i < shape.idJoins(); i++) {
            joins.add(EntityJoin.of("sku_" + i, Sku.class, shape.joinKind(),
                    List.of(EntityJoin.on(skuId, "id"))));
        }
        for (int i = shape.idJoins(); i < total; i++) {
            joins.add(EntityJoin.ofKey("sku_" + i, Sku.class, shape.joinKind(), Uniqueness.DECLARED,
                    KeyJoinValidation.TRUST, List.of(EntityJoin.onKey(skuCode, "code"))));
        }

        // Read the first readCount joins so any unread join is the last registered.
        List<ColumnField<Row, Sku, String>> readLabels = new ArrayList<>(shape.readCount());
        SelectSet<Row> select = SelectSet.of(rowId);
        for (int i = 0; i < shape.readCount(); i++) {
            var label = ColumnField.of(Row.class, joins.get(i).root(), "label", String.class);
            readLabels.add(label);
            select = select.with(label);
        }

        var builder = ModelQuery.builder(LINES_ROOT, row -> {
            String[] labels = new String[readLabels.size()];
            for (int i = 0; i < readLabels.size(); i++) {
                labels[i] = row.get(readLabels.get(i));
            }
            return new Row(row.get(rowId), Arrays.asList(labels));
        });
        for (var join : joins) {
            builder = builder.joinEntity(join);
        }
        return builder.primaryKey(PrimaryKey.of(rowId)).select(select).orderBy(rowId.asc()).build();
    }

    /**
     * Builds the {@link RenderOptions} used by {@link #build}.
     *
     * <p>Extension point: a future rendering mode parameter ({@code SKIP} / {@code RENDER}) wires its option here.
     */
    static RenderOptions renderOptions(SessionFactory factory) {
        var provider = new HibernateProviderSupport();
        return RenderOptions.portable()
                .withMetamodel(factory.getMetamodel())
                .withEntityJoinRenderer(provider.entityJoins().orElseThrow());
    }

    /**
     * Builds the {@link ModelQueryConfig} used by {@link #call}.
     *
     * <p>Extension point: a future rendering mode parameter ({@code SKIP} / {@code RENDER}) wires its config here.
     */
    static ModelQueryConfig config() {
        return ModelQueryConfig.defaults();
    }

    static BuiltQuery<Row> build(ModelQuery<Line, Long, Row> query, CriteriaBuilder cb, RenderOptions options) {
        return query.buildQuery(cb, Phase.MODEL, options);
    }

    static Slice<Row> call(SessionFactory factory, ModelQueryConfig config, ModelQuery<Line, Long, Row> query) {
        return factory.fromTransaction(em -> ModelQueryExecutor.create(em, Line.class, config)
                .page(query, FIRST_PAGE, CountMode.COUNT));
    }
}
