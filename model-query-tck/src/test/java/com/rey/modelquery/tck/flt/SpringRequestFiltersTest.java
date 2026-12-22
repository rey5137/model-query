package com.rey.modelquery.tck.flt;

import static com.rey.modelquery.tck.flt.IsolatedFilterTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.LikeMode;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SortSpec;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.RequestFilters;
import com.rey.modelquery.spring.data.SpringFilters;
import com.rey.modelquery.tck.col.ConstantRowEntity;
import com.rey.modelquery.tck.col.ConstantStatus;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.format.support.DefaultFormattingConversionService;

class SpringRequestFiltersTest {
    private static final TableField<ConstantRowEntity, ConstantRowEntity> ROWS =
            TableField.root(ConstantRowEntity.class);
    private static final ColumnField<Key, ConstantRowEntity, Long> ID =
            ColumnField.of(Key.class, ROWS, "id", Long.class).named("id");
    private static final ColumnField<Key, ConstantRowEntity, ConstantStatus> STATUS =
            ColumnField.of(Key.class, ROWS, "status", ConstantStatus.class).named("status");
    private static final ColumnField<Key, ConstantRowEntity, ConstantStatus> STATE =
            ColumnField.of(Key.class, ROWS, "state", ConstantStatus.class).named("state");
    private static final ColumnField<Key, ConstantRowEntity, String> LABEL_FIELD =
            ColumnField.of(Key.class, ROWS, "label", String.class).named("label");
    private static final FieldIndex<Key> INDEX =
            FieldIndex.builder(Key.class).select(ID, STATUS, STATE, LABEL_FIELD).build();

    private static List<String> sql(TckDatabase db, UnaryOperator<Filters<Key>> term) {
        var query = ModelQuery.builder(ROWS, row -> new Key(row.get(ID))).select(SelectSet.of(ID))
                .primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc()).where(f -> term.apply(f)).build();
        return SqlSnapshots.capture(db, ds -> transaction(ds, em ->
                assertThat(executor(em, ConstantRowEntity.class).list(query, Limit.unlimited()))
                        .containsExactly(new Key(5L))));
    }

    @TckTest
    void ac_spr_32_paged_parameters_match_typed_filters(TckDatabase db) {
        var params = new LinkedHashMap<String, List<String>>();
        params.put("status", List.of("PENDING"));
        params.put("id[gte]", List.of("2"));
        params.put("label[like]", List.of("add"));
        params.put("page", List.of("0"));
        params.put("size", List.of("10"));
        params.put("sort", List.of("id,asc"));
        var bound = SpringFilters.request(INDEX, new DefaultConversionService()).bind(params);
        assertThat(sql(db, bound)).isNotEmpty().isEqualTo(sql(db, f -> f.eq(STATUS, ConstantStatus.PENDING)
                .gte(ID, 2L).like(LABEL_FIELD, "add", LikeMode.CONTAINS)));
    }

    @TckTest
    void ac_spr_32_resolved_page_counts_all_matching_rows(TckDatabase db) {
        var params = Map.of("status", List.of("PENDING"), "page", List.of("1"),
                "size", List.of("1"), "sort", List.of("id,asc"));
        var pageable = PageRequest.of(1, 1, Sort.by("id"));
        var bound = SpringFilters.request(INDEX, new DefaultConversionService()).bind(params);
        var order = pageable.getSort().iterator().next();
        var sort = SortSpec.of(SortSpec.Key.asc(order.getProperty()));
        var query = ModelQuery.builder(ROWS, row -> new Key(row.get(ID))).select(SelectSet.of(ID))
                .primaryKey(PrimaryKey.of(ID)).where(f -> f.apply(bound)).build().orderedBy(sort);
        var pageSpec = PageSpec.ofOffset(Math.toIntExact(pageable.getOffset()), pageable.getPageSize());
        transaction(JoinTestSupport.dataSource(db), em -> {
            var page = executor(em, ConstantRowEntity.class).page(query, pageSpec, CountMode.COUNT);
            assertThat(page.content()).containsExactly(new Key(5L));
            assertThat(page.total().orElseThrow()).isEqualTo(2L);
        });
    }

    @TckTest
    void ac_spr_32_converts_to_the_attribute_type(TckDatabase db) {
        var conversion = new DefaultConversionService();
        var binder = SpringFilters.request(INDEX, conversion);
        var params = Map.of("state", List.of("waiting"));
        assertThat(assertThrows(ModelQueryDefinitionException.class, () -> binder.bind(params)).code())
                .isEqualTo(MqCode.MQ1320);
        conversion.addConverter(String.class, ConstantStatus.class,
                raw -> "waiting".equals(raw) ? ConstantStatus.PENDING : null);
        assertThat(assertThrows(ModelQueryDefinitionException.class,
                () -> binder.bind(Map.of("state", List.of("unknown")))).code()).isEqualTo(MqCode.MQ1320);
        var bound = binder.bind(params);
        sql(db, f -> bound.apply(f.gte(ID, 2L)));
    }

    @Test
    void ac_spr_33_iso_dates_bind_alike_under_every_locale() {
        var conversion = new DefaultFormattingConversionService();
        var standard = RequestFilters.ValueConverter.standard();
        var cases = Map.of(
                LocalDate.class, List.of("2026-03-04", "2026-12-11", "2026-01-13"),
                LocalDateTime.class, List.of("2026-03-04T05:06:07", "2026-03-04T05:06"),
                LocalTime.class, List.of("05:06:07", "13:06"),
                Instant.class, List.of("2026-03-04T05:06:07Z"),
                OffsetDateTime.class, List.of("2026-03-04T05:06:07+01:00"),
                OffsetTime.class, List.of("05:06:07+01:00"),
                ZonedDateTime.class, List.of("2026-03-04T05:06:07+01:00[Europe/Paris]"));
        try {
            // The control: the request's locale reaches the service, so a locale's own format reads by it.
            LocaleContextHolder.setLocale(Locale.US);
            assertThat(conversion.convert("3/4/26", LocalDate.class)).isEqualTo(LocalDate.of(2026, 3, 4));
            for (var locale : Locale.getAvailableLocales()) {
                LocaleContextHolder.setLocale(locale);
                cases.forEach((type, texts) -> texts.forEach(text -> assertThat((Object) conversion.convert(text, type))
                        .as("%s %s %s", locale.toLanguageTag(), type.getSimpleName(), text)
                        .isEqualTo(standard.convert(text, type))));
            }
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void ac_flt_44_request_does_not_refuse_a_reserved_name_until_bind() {
        var index = FieldIndex.builder(Key.class)
                .select(ColumnField.of(Key.class, ROWS, "label", String.class).named("size")).build();
        var binder = SpringFilters.request(index, new DefaultConversionService());
        assertThat(assertThrows(ModelQueryDefinitionException.class, () -> binder.bind(Map.of())).code())
                .isEqualTo(MqCode.MQ1324);
        binder.reserving("page", "limit", "sort").bind(Map.of("size", List.of("a")));
    }

    @Test
    void ac_spr_32_renamed_page_requires_reservation() {
        var binder = SpringFilters.request(INDEX, new DefaultConversionService());
        var params = Map.of("p", List.of("0"));
        assertThat(assertThrows(ModelQueryDefinitionException.class, () -> binder.bind(params)).code())
                .isEqualTo(MqCode.MQ1318);
        binder.reserving("p").bind(params);
    }
}
