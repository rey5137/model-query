package com.rey.modelquery.processor;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.rey.modelquery.processor.ProcessorHarness.compile;
import static com.rey.modelquery.processor.ProcessorHarness.errors;
import static com.rey.modelquery.processor.ProcessorHarness.generatedFlat;
import static com.rey.modelquery.processor.ProcessorHarness.source;
import static org.assertj.core.api.Assertions.assertThat;

import com.google.testing.compile.Compilation;
import javax.tools.JavaFileObject;
import org.junit.jupiter.api.Test;

/** Primitive fields over columns that can be NULL ({@code processor/30} R-PROC-50). */
class PrimitiveNullTest {

    private static final String HEAD = """
            package nul;

            import com.rey.modelquery.annotations.*;
            import java.math.BigDecimal;

            """;

    private static final JavaFileObject ORDER = source("nul.OrderEntity", """
            package nul;

            import jakarta.persistence.*;

            @Entity
            public class OrderEntity {
                @Id
                Long id;
                Integer paid;
                @Column(nullable = false)
                Integer lines;
                @Basic(optional = false)
                Integer items;
                int version;
                Long repId;
                @Embedded
                Money money;
                @ManyToOne
                Customer customer;
            }
            """);

    private static final JavaFileObject CUSTOMER = source("nul.Customer", """
            package nul;

            @jakarta.persistence.Entity
            public class Customer {
                @jakarta.persistence.Id
                Long id;
                @jakarta.persistence.Column(nullable = false)
                Integer score;
                Integer rating;
            }
            """);

    private static final JavaFileObject MONEY = source("nul.Money", """
            package nul;

            @jakarta.persistence.Embeddable
            public class Money {
                Integer cents;
            }
            """);

    private static final JavaFileObject CONVERTER = source("nul.Doubled", HEAD + """
            public class Doubled implements com.rey.modelquery.core.ColumnConverter<Integer, Integer> {
                public Integer toModel(Integer attribute) {
                    return attribute * 2;
                }

                public Integer toAttribute(Integer model) {
                    return model / 2;
                }
            }
            """);

    private static JavaFileObject type(String name, String declaration) {
        return source("nul." + name, HEAD + declaration);
    }

    private static Compilation compileWith(JavaFileObject... models) {
        var sources = new java.util.ArrayList<>(java.util.List.of(ORDER, CUSTOMER, MONEY, CONVERTER));
        sources.addAll(java.util.List.of(models));
        return compile(sources.toArray(JavaFileObject[]::new));
    }

    private static String nullable(String where, String attribute, String entity, String boxed) {
        return "MQ3009: " + where + ": a primitive can't hold NULL, and the column reads the nullable attribute '"
                + attribute + "' of " + entity + " (declare nullable = false or optional = false there if it is never "
                + "NULL); use " + boxed;
    }

    @Test
    void ac_proc_80_a_primitive_over_a_nullable_attribute_is_mq3009_once() {
        Compilation compilation = compileWith(type("OrderView", """
                @QueryModel(root = OrderEntity.class)
                public class OrderView {
                    @PrimaryKey Long id;
                    int paid;
                    @Column(attribute = "money.cents") int cents;
                    @Column(attribute = "paid", converter = Doubled.class) int doubled;
                }
                """), type("OrderRecord", """
                @QueryModel(root = OrderEntity.class)
                public record OrderRecord(@PrimaryKey @Column(attribute = "paid") int id, int lines) {}
                """));

        assertThat(errors(compilation)).containsExactlyInAnyOrder(
                nullable("OrderView.paid", "paid", "OrderEntity", "Integer"),
                nullable("OrderView.cents", "money.cents", "OrderEntity", "Integer"),
                nullable("OrderView.doubled", "paid", "OrderEntity", "Integer"),
                nullable("OrderRecord.id", "paid", "OrderEntity", "Integer"),
                "MQ3009: OrderRecord.lines: primitive components can't be null when not selected; use Integer");
    }

    @Test
    void ac_proc_80_a_column_that_is_never_null_takes_a_primitive_and_is_read_with_required() {
        Compilation compilation = compileWith(type("OrderView", """
                @QueryModel(root = OrderEntity.class)
                public class OrderView {
                    @PrimaryKey long id;
                    int lines;
                    int items;
                    int version;

                    public void setId(long id) {}
                    public void setLines(int lines) {}
                    public void setItems(int items) {}
                    public void setVersion(int version) {}
                }
                """), type("OrderPatch", """
                @UpdateModel(root = OrderEntity.class)
                public class OrderPatch {
                    @PrimaryKey long id;
                    int paid;
                }
                """), type("NewOrder", """
                @InsertModel(root = OrderEntity.class)
                public record NewOrder(@PrimaryKey long id, int paid) {}
                """), source("nul.LineId", """
                package nul;

                @jakarta.persistence.Embeddable
                public class LineId {
                    Long orderId;
                    Integer line;
                }
                """), source("nul.LineEntity", """
                package nul;

                @jakarta.persistence.Entity
                public class LineEntity {
                    @jakarta.persistence.EmbeddedId
                    LineId id;
                }
                """), type("LineView", """
                @QueryModel(root = LineEntity.class)
                public record LineView(@PrimaryKey @Column(attribute = "id.orderId") long order,
                        @PrimaryKey @Column(attribute = "id.line") int line) {}
                """));

        assertThat(compilation).succeeded();
        assertThat(generatedFlat(compilation, "nul.QOrderView"))
                .contains("m.setLines(row.required(LINES, \"OrderView.lines\"))");
        assertThat(generatedFlat(compilation, "nul.QLineView"))
                .contains("row.required(ORDER, \"LineView.order\")");
    }

    @Test
    void ac_proc_80_a_treat_and_a_left_entity_join_are_mq3009_and_an_inner_join_follows_the_attribute() {
        Compilation compilation = compileWith(source("nul.Payment", """
                package nul;

                @jakarta.persistence.Entity
                public class Payment {
                    @jakarta.persistence.Id
                    Long id;
                }
                """), source("nul.CardPayment", """
                package nul;

                @jakarta.persistence.Entity
                public class CardPayment extends Payment {
                    @jakarta.persistence.Column(nullable = false)
                    Integer attempts;
                }
                """), type("PaymentView", """
                @QueryModel(root = Payment.class)
                public class PaymentView {
                    @PrimaryKey Long id;
                    @Column(treat = CardPayment.class) int attempts;
                }
                """), type("OrderView", """
                @QueryModel(root = OrderEntity.class)
                @JoinEntity(name = "rep", entity = Customer.class, on = @JoinEntity.On(column = "repId"))
                @JoinEntity(name = "owner", entity = Customer.class, type = JoinKind.INNER,
                        on = @JoinEntity.On(column = "repId"))
                public class OrderView {
                    @PrimaryKey Long id;
                    Long repId;
                    @Column(entityJoin = "rep", attribute = "score") int repScore;
                    @Column(entityJoin = "owner", attribute = "score") int ownerScore;
                    @Column(entityJoin = "owner", attribute = "rating") int ownerRating;

                    public void setId(Long id) {}
                    public void setRepId(Long repId) {}
                    public void setRepScore(int score) {}
                    public void setOwnerScore(int score) {}
                    public void setOwnerRating(int rating) {}
                }
                """));

        assertThat(errors(compilation)).containsExactlyInAnyOrder(
                "MQ3009: PaymentView.attempts: a primitive can't hold NULL, and the column is a treat column, NULL "
                        + "in a row of another subtype; use Integer",
                "MQ3009: OrderView.repScore: a primitive can't hold NULL, and the column comes through the LEFT "
                        + "entity join 'rep', which may match no row; use Integer",
                nullable("OrderView.ownerRating", "rating", "Customer", "Integer"));
    }

    @Test
    void ac_proc_80_a_source_column_is_followed_to_the_attribute_and_an_aggregate_is_left_to_the_read() {
        Compilation compilation = compileWith(type("Rows", """
                @SourceModel(root = OrderEntity.class)
                public record Rows(@PrimaryKey Long id, Long repId, Integer paid, Integer lines) {}
                """), type("Totals", """
                @SourceModel(root = OrderEntity.class)
                public record Totals(@PrimaryKey @GroupBy @Column(attribute = "lines") Integer lines,
                        @Aggregate(fn = AggregateFunction.MAX, attribute = "paid") Integer paid) {}
                """), type("OverRows", """
                @QueryModel(root = Rows.class)
                public class OverRows {
                    @PrimaryKey long id;
                    int paid;
                    int lines;
                }
                """), type("OverTotals", """
                @QueryModel(root = Totals.class)
                public class OverTotals {
                    @PrimaryKey int lines;
                    int paid;

                    public void setLines(int lines) {}
                    public void setPaid(int paid) {}
                }
                """), type("Joined", """
                @QueryModel(root = OrderEntity.class)
                @JoinSource(name = "left", source = Totals.class,
                        on = @JoinSource.On(column = "lines", key = "lines"))
                @JoinSource(name = "inner", source = Totals.class, type = JoinKind.INNER,
                        on = @JoinSource.On(column = "lines", key = "lines"))
                public class Joined {
                    @PrimaryKey Long id;
                    int lines;
                    @SourceColumn(join = "left", field = "lines") int leftLines;
                    @SourceColumn(join = "inner", field = "lines") int innerLines;
                    @SourceColumn(join = "inner", field = "paid") int innerPaid;

                    public void setId(Long id) {}
                    public void setLines(int lines) {}
                    public void setLeftLines(int lines) {}
                    public void setInnerLines(int lines) {}
                    public void setInnerPaid(int paid) {}
                }
                """));

        assertThat(errors(compilation)).containsExactlyInAnyOrder(
                "MQ3009: Joined.leftLines: a primitive can't hold NULL, and the column comes through the LEFT source "
                        + "join 'left', which may match no row; use Integer",
                nullable("OverRows.paid", "paid", "OrderEntity", "Integer"));
    }

    @Test
    void ac_proc_80_an_embedded_id_part_at_any_depth_and_a_maps_id_key_are_never_null() {
        Compilation compilation = compileWith(source("nul.Sub", """
                package nul;

                @jakarta.persistence.Embeddable
                public class Sub {
                    Integer deep;
                }
                """), source("nul.LineId", """
                package nul;

                import jakarta.persistence.*;

                @Embeddable
                public class LineId {
                    Long orderId;
                    Integer line;
                    @Embedded
                    Sub sub;
                }
                """), source("nul.LineEntity", """
                package nul;

                import jakarta.persistence.*;

                @Entity
                public class LineEntity {
                    @EmbeddedId
                    LineId id;
                    @MapsId("orderId")
                    @ManyToOne
                    OrderEntity order;
                    @Embedded
                    Sub extra;
                }
                """), source("nul.Note", """
                package nul;

                import jakarta.persistence.*;

                @Entity
                public class Note {
                    @Id
                    Long id;
                    @ManyToOne(optional = false)
                    LineEntity parent;
                }
                """), type("LineView", """
                @QueryModel(root = LineEntity.class)
                public class LineView {
                    @PrimaryKey @Column(attribute = "id.orderId") long orderId;
                    @PrimaryKey @Column(attribute = "id.sub.deep") int deep;
                    @Column(attribute = "order") long order;
                    @Column(attribute = "extra.deep") int extra;

                    public void setOrderId(long orderId) {}
                    public void setDeep(int deep) {}
                    public void setOrder(long order) {}
                    public void setExtra(int extra) {}
                }
                """), type("NoteView", """
                @QueryModel(root = OrderEntity.class)
                @JoinEntity(name = "note", entity = Note.class, type = JoinKind.INNER,
                        on = @JoinEntity.On(column = "repId"))
                public class NoteView {
                    @PrimaryKey Long id;
                    Long repId;
                    @Column(entityJoin = "note", attribute = "parent.id.line") int line;

                    public void setId(Long id) {}
                    public void setRepId(Long repId) {}
                    public void setLine(int line) {}
                }
                """));

        assertThat(errors(compilation)).containsExactly(
                nullable("LineView.extra", "extra.deep", "LineEntity", "Integer"));
    }
}
