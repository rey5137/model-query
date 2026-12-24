package com.rey.modelquery.tck.portability;

import static com.rey.modelquery.jpa.spi.DatabaseVendor.H2;
import static com.rey.modelquery.jpa.spi.DatabaseVendor.MYSQL;
import static com.rey.modelquery.jpa.spi.DatabaseVendor.POSTGRESQL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ChunkTransactions;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.WriteAssignment;
import com.rey.modelquery.jpa.WriteKind;
import com.rey.modelquery.portability.CallRecorder;
import com.rey.modelquery.portability.PortabilityCheck;
import com.rey.modelquery.portability.RecordedCall;
import com.rey.modelquery.portability.Target;
import com.rey.modelquery.portability.TransactionState;
import com.rey.modelquery.spring.boot.ModelQueryAutoConfiguration;
import com.rey.modelquery.spring.data.ExecutorContext;
import com.rey.modelquery.spring.data.ModelQueryExecutorDecorator;
import com.rey.modelquery.spring.data.ModelQueryRepository;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.SampleValueEntity;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import com.rey.modelquery.tck.vnd.ins.InsIdentityEntity;
import com.rey.modelquery.tck.vnd.ins.InsSequenceEntity;
import com.rey.modelquery.tck.wrt.InsertValuesTest;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import javax.sql.DataSource;
import org.example.metrics.Timed;
import org.example.orders.OrderController;
import org.example.orders.OrderService;
import org.example.orders.TimingExecutor;
import org.example.orders.TimingHandler;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * AC-INS-14: calls recorded on H2 through {@code CallRecorder.wrap}, on an executor and through a Spring repository's
 * decorator (R-SPR-18), replayed on each Tier-1 target without a container.
 */
class RecordedCallPortabilityTest {

    private static final List<Target> TARGETS = List.of(Target.of(H2, "2.5.252"), Target.of(POSTGRESQL, "17.0"),
            Target.of(MYSQL, "8.4.0"));

    record OrderRow(Long id, String status) {}
    record SampleRow(Long id) {}
    record NewCode(String code) {}
    record KeyRange(long from, long to) {}

    private static final QueryParam<Long> MIN_KEY = QueryParam.of("minimumKey", Long.class);
    private static final QueryParam<Long> MAX_KEY = QueryParam.of("maximumKey", Long.class);

    private static final TableField<OrderEntity, OrderEntity> ROOT = TableField.root(OrderEntity.class);
    private static final ColumnField<OrderRow, OrderEntity, Long> ID =
            ColumnField.of(OrderRow.class, ROOT, "id", Long.class);
    private static final ColumnField<OrderRow, OrderEntity, String> STATUS =
            ColumnField.of(OrderRow.class, ROOT, "status", String.class);
    private static final ModelQuery.Builder<OrderEntity, Long, OrderRow> ORDERS_BUILDER =
            ModelQuery.builder(ROOT, row -> new OrderRow(row.get(ID), row.get(STATUS)))
                    .select(SelectSet.of(ID, STATUS)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc());
    private static final ModelQuery<OrderEntity, Long, OrderRow> ORDERS = ORDERS_BUILDER.build();
    private static final ModelUpdate<OrderEntity, ?> HOLD = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))
            .set(STATUS, "HELD").where(f -> f.eq(ID, 1L)).build();
    private static final ModelUpdate<OrderEntity, ?> HOLD_IN_CHUNKS = ModelUpdate.builder(ROOT)
            .primaryKey(PrimaryKey.of(ID)).set(STATUS, "HELD").where(f -> f.eq(ID, 1L))
            .chunked(ChunkOptions.size(10).commitEachChunk()).build();

    private static final TableField<SampleValueEntity, SampleValueEntity> SAMPLE_ROOT =
            TableField.root(SampleValueEntity.class);
    private static final ColumnField<SampleRow, SampleValueEntity, Long> SAMPLE_ID =
            ColumnField.of(SampleRow.class, SAMPLE_ROOT, "id", Long.class);
    private static final ModelQuery<SampleValueEntity, Long, SampleRow> SAMPLES =
            ModelQuery.builder(SAMPLE_ROOT, row -> new SampleRow(row.get(SAMPLE_ID)))
                    .select(SelectSet.of(SAMPLE_ID)).primaryKey(PrimaryKey.of(SAMPLE_ID)).orderBy(SAMPLE_ID.asc())
                    .build();

    private static final ModelQuery<OrderEntity, Long, OrderRow> DEEP =
            ORDERS_BUILDER.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
    private static final ModelQuery<OrderEntity, ?, OrderRow> ORDERS_RETURNED =
            ModelQuery.builder(ROOT, row -> new OrderRow(row.get(ID), row.get(STATUS)))
                    .select(SelectSet.of(ID, STATUS)).build();

    private static final TableField<InsSequenceEntity, InsSequenceEntity> SEQUENCED_ROOT =
            TableField.root(InsSequenceEntity.class);
    private static final ModelPersist<InsSequenceEntity, Long, NewCode> SEQUENCED = ModelPersist.of(
            InsertColumns.<NewCode, InsSequenceEntity>of(SEQUENCED_ROOT).add(
                    ColumnField.of(NewCode.class, SEQUENCED_ROOT, "code", String.class), NewCode::code),
            Long.class, new NewCode("s1"));
    private static final TableField<InsIdentityEntity, InsIdentityEntity> IDENTITY_ROOT =
            TableField.root(InsIdentityEntity.class);
    private static final ModelPersist<InsIdentityEntity, Long, NewCode> IDENTIFIED = ModelPersist.of(
            InsertColumns.<NewCode, InsIdentityEntity>of(IDENTITY_ROOT).add(
                    ColumnField.of(NewCode.class, IDENTITY_ROOT, "code", String.class), NewCode::code),
            Long.class, new NewCode("i1"));

    private static SessionFactory factory;

    @BeforeAll
    static void boot() {
        factory = JoinTestSupport.sessionFactory(TckDatabases.get(TckTarget.h2()));
    }

    @AfterAll
    static void close() {
        factory.close();
    }

    @Test
    void ac_ins_14_a_wrapped_executor_records_each_call_and_replays_it_on_the_targets() {
        CallRecorder recorder = CallRecorder.create();
        AtomicInteger applicationRuns = new AtomicInteger();
        inTransaction(em -> {
            OrderService service = new OrderService(recorder.wrap(OrderEntity.class, executor(em), em));
            service.search(ORDERS);
            service.find(ORDERS_BUILDER.where(f -> f.eq(ID, 1L)).build());
            service.find(ORDERS, 1L);
            service.streamed(ORDERS, rows -> applicationRuns.addAndGet((int) rows.count()));
            service.export(ORDERS_BUILDER.where(f -> f.lte(ID, 4L)).build(), row -> applicationRuns.incrementAndGet());
        });
        assertThat(applicationRuns).hasValue(7);

        List<RecordedCall> calls = recorder.calls();
        assertThat(calls).extracting(call -> call.method().getName())
                .containsExactly("page", "one", "one", "stream", "export");
        // The overloads of one are two methods.
        assertThat(calls.get(1).method()).isNotEqualTo(calls.get(2).method());
        assertThat(calls).extracting(call -> call.method().getParameterCount()).containsExactly(3, 1, 2, 3, 4);
        assertThat(calls).extracting(RecordedCall::inTransaction).containsOnly(TransactionState.IN);
        assertThat(calls).extracting(RecordedCall::label).allMatch(Pattern.compile(
                "OrderService\\.(search|find|streamed|export):\\d+ (page|one|stream|export)").asMatchPredicate());
        // Each function argument is a marker, not the application's closure.
        assertThat(calls.get(3).arguments().get(2)).isNotInstanceOf(Function.class)
                .hasToString("<Function argument 2>");
        assertThat(calls.get(4).arguments().subList(2, 4)).noneMatch(argument -> argument instanceof Function<?, ?>
                || argument instanceof Consumer<?>);

        List<String> lines = report(check(ModelQueryConfig.defaults()).replay(calls));
        assertThat(lines.get(0)).isEqualTo("Not portable: 3 of 21 results failed");
        for (Target target : TARGETS) {
            String on = Pattern.quote(" on " + target + ": REACHED ");
            assertThat(lines).anyMatch(line -> line.matches("OrderService\\.search:\\d+ page \\[count]" + on + ".*"))
                    .anyMatch(line -> line.matches("OrderService\\.search:\\d+ page \\[content]" + on + ".*"))
                    .anyMatch(line -> line.matches("OrderService\\.streamed:\\d+ stream" + on + ".*"))
                    .anyMatch(line -> line.matches("OrderService\\.export:\\d+ export" + on + ".*"));
            assertThat(lines).filteredOn(line -> line.matches("OrderService\\.find:\\d+ one" + on + ".*")).hasSize(2);
        }
        // Replay passed the harness's own functions: the application's closures did not run again.
        assertThat(applicationRuns).hasValue(7);
    }

    @Test
    void ac_ins_14_equal_calls_are_one_record_and_identical_result_lines_collapse() {
        CallRecorder recorder = CallRecorder.create();
        inTransaction(em -> {
            OrderService service = new OrderService(recorder.wrap(OrderEntity.class, executor(em), em));
            for (int i = 0; i < 3; i++) {
                service.find(ORDERS, 1L);
            }
            // A query built per request has no value equality: a record per call, one report line per target.
            service.find(ORDERS_BUILDER.where(f -> f.eq(ID, 2L)).build());
            service.find(ORDERS_BUILDER.where(f -> f.eq(ID, 2L)).build());
        });

        List<RecordedCall> calls = recorder.calls();
        assertThat(calls).extracting(RecordedCall::times).containsExactly(3L, 1L, 1L);
        assertThat(calls.get(0).label()).matches("OrderService\\.find:\\d+ one x3");

        List<String> lines = report(check(ModelQueryConfig.defaults()).replay(calls));
        assertThat(lines.get(0)).isEqualTo("Not portable: 3 of 9 results failed");
        for (Target target : TARGETS) {
            String on = Pattern.quote(" on " + target + ": REACHED ");
            assertThat(lines).filteredOn(line -> line.matches("OrderService\\.find:\\d+ one x3" + on + ".*"))
                    .hasSize(1);
            assertThat(lines).filteredOn(line -> line.matches("OrderService\\.find:\\d+ one x2" + on + ".*"))
                    .hasSize(1);
        }
    }

    @Test
    void ac_ins_14_calls_past_the_bound_and_a_failed_recording_fail_the_check() {
        CallRecorder recorder = CallRecorder.create(1);
        Collection<Long> uncopyable = new AbstractCollection<>() {
            @Override
            public Iterator<Long> iterator() {
                return List.of(1L, 2L).iterator();
            }

            @Override
            public int size() {
                return 2;
            }

            @Override
            public Object[] toArray() {
                throw new IllegalStateException("cannot copy");
            }
        };
        inTransaction(em -> {
            OrderService service = new OrderService(recorder.wrap(OrderEntity.class, executor(em), em));
            service.find(ORDERS, 1L);
            service.find(ORDERS, 2L);
            // The recording fails; the application's call still runs.
            assertThat(service.byKeys(ORDERS, uncopyable)).containsOnlyKeys(1L, 2L);
        });

        List<RecordedCall> calls = recorder.calls();
        assertThat(calls).singleElement().extracting(call -> call.arguments().get(1)).isEqualTo(1L);
        List<String> lines = report(PortabilityCheck.of(classes(), ModelQueryConfig.defaults())
                .targets(TARGETS.toArray(Target[]::new)).replay(calls));
        assertThat(lines.get(0)).isEqualTo("Not portable: 2 of 5 results failed");
        assertThat(lines.subList(1, 4))
                .allMatch(line -> line.matches("OrderService\\.find:\\d+ one on .*: REACHED .*"));
        assertThat(lines.subList(4, 6)).containsExactly(
                "recording: 1 call past the bound of 1 not kept; record with CallRecorder.create(maxCalls) and a "
                        + "larger bound",
                "recording: 1 call failed to record, the first with java.lang.IllegalStateException: cannot copy");
    }

    @Test
    void ac_ins_14_the_transaction_state_is_recorded_and_replayed() {
        CallRecorder recorder = CallRecorder.create();
        try (EntityManager em = factory.createEntityManager()) {
            OrderService service = new OrderService(recorder.wrap(OrderEntity.class, executor(em), em));
            // Outside a transaction the application's own call is refused, rethrown unchanged after recording.
            ModelQueryException refused = catchThrowableOfType(() -> service.rename(HOLD), ModelQueryException.class);
            assertThat(refused.code()).isEqualTo(MqCode.MQ2501);
            em.getTransaction().begin();
            try {
                assertThat(service.rename(HOLD)).isEqualTo(1L);
            } finally {
                em.getTransaction().rollback();
            }
        }
        // Without an EntityManager, a commitEachChunk() write replays outside a transaction and any other in one.
        CallRecorder plain = CallRecorder.create();
        try (EntityManager em = factory.createEntityManager()) {
            OrderService service = new OrderService(plain.wrap(OrderEntity.class, executor(em)));
            catchThrowableOfType(() -> service.rename(HOLD_IN_CHUNKS), ModelQueryException.class);
            catchThrowableOfType(() -> service.rename(HOLD), ModelQueryException.class);
        }

        List<RecordedCall> calls = recorder.calls();
        assertThat(calls).extracting(RecordedCall::inTransaction).containsExactly(TransactionState.OUTSIDE,
                TransactionState.IN);
        assertThat(plain.calls()).extracting(RecordedCall::inTransaction).containsOnly(TransactionState.UNKNOWN);
        List<RecordedCall> all = new ArrayList<>(calls);
        all.addAll(plain.calls());
        // The harness's own ChunkTransactions serves a commitEachChunk() write run outside a transaction.
        List<String> lines = report(check(ModelQueryConfig.defaults().chunkTransactions(new ApplicationChunks()))
                .replay(all));
        // The in-transaction update of each recorder renders one statement: one line, x2.
        assertThat(lines.get(0)).isEqualTo("Not portable: 6 of 12 results failed");
        for (Target target : TARGETS) {
            String on = Pattern.quote(" on " + target + ": ");
            List<String> rename = lines.stream().filter(line -> line.matches("OrderService\\.rename:.*" + on + ".*"))
                    .toList();
            assertThat(rename).hasSize(3);
            assertThat(rename.get(0)).matches("OrderService\\.rename:\\d+ update" + on + "REFUSED MQ2501: .*");
            assertThat(rename.get(1)).matches("OrderService\\.rename:\\d+ update x2" + on + "REACHED .*");
            assertThat(rename.get(2)).matches("OrderService\\.rename:\\d+ update" + on + "REACHED .*");
        }
    }

    @Test
    void ac_ins_14_a_root_outside_the_unit_fails_unless_left_out() {
        CallRecorder recorder = CallRecorder.create();
        inTransaction(em -> {
            OrderService service = new OrderService(recorder.wrap(OrderEntity.class, executor(em), em));
            service.find(ORDERS, 1L);
            ModelQueryExecutor<SampleValueEntity> samples = recorder.wrap(SampleValueEntity.class,
                    ModelQueryExecutor.create(em, SampleValueEntity.class, ModelQueryConfig.defaults()), em);
            OrderService.elsewhere(() -> samples.list(SAMPLES, Limit.of(1)));
        });
        List<RecordedCall> calls = recorder.calls();

        AssertionError outside = catchThrowableOfType(check(ModelQueryConfig.defaults()).replay(calls)::assertPortable,
                AssertionError.class);
        assertThat(outside.getMessage().lines()).containsExactly("Portability check set up wrongly, nothing ran:",
                "replayed root " + SampleValueEntity.class.getName() + " is not an entity of the unit: check its "
                        + "calls with its own unit, or leaveOut(SampleValueEntity.class, reason)");

        List<String> lines = report(check(ModelQueryConfig.defaults()).replay(calls)
                .leaveOut(SampleValueEntity.class, "checked with the samples unit"));
        assertThat(lines.get(0)).isEqualTo("Not portable: 3 of 6 results failed");
        assertThat(lines).noneMatch(line -> line.contains(" list on "))
                .endsWith("SampleValueEntity left out: checked with the samples unit");

        AssertionError managed = catchThrowableOfType(check(ModelQueryConfig.defaults()).replay(calls)
                .leaveOut(SampleValueEntity.class, " ").leaveOut(OrderEntity.class, "kept elsewhere")::assertPortable,
                AssertionError.class);
        // Each setup problem is listed: a blank reason does not hide the managed root.
        assertThat(managed.getMessage().lines()).containsExactly("Portability check set up wrongly, nothing ran:",
                "leaveOut of SampleValueEntity gives no reason",
                "leaveOut of OrderEntity: the unit manages it, so its calls are checked here too");
        managed = catchThrowableOfType(check(ModelQueryConfig.defaults()).replay(calls)
                .leaveOut(SampleValueEntity.class, "samples").leaveOut(OrderEntity.class, "kept elsewhere")
                ::assertPortable, AssertionError.class);
        assertThat(managed.getMessage().lines()).containsExactly("Portability check set up wrongly, nothing ran:",
                "leaveOut of OrderEntity: the unit manages it, so its calls are checked here too");

        AssertionError empty = catchThrowableOfType(check(ModelQueryConfig.defaults())
                .replay(CallRecorder.create().calls())::assertPortable, AssertionError.class);
        assertThat(empty.getMessage()).contains(
                "replay of no recorded calls: record through CallRecorder.wrap(...) before calls()");
    }

    @Test
    void ac_ins_14_an_empty_replay_shows_the_calls_its_recording_dropped_or_failed() {
        CallRecorder bounded = CallRecorder.create(0);
        inTransaction(em -> new OrderService(bounded.wrap(OrderEntity.class, executor(em), em)).find(ORDERS, 1L));
        List<RecordedCall> calls = bounded.calls();
        assertThat(calls).isEmpty();

        AssertionError empty = catchThrowableOfType(PortabilityCheck.of(classes(), ModelQueryConfig.defaults())
                .targets(TARGETS.toArray(Target[]::new)).replay(calls)::assertPortable, AssertionError.class);
        assertThat(empty.getMessage().lines()).containsExactly("Portability check set up wrongly, nothing ran:",
                "replay of no recorded calls: record through CallRecorder.wrap(...) before calls()",
                "no calls: add call(...) or sweep(...)",
                "recording: 1 call past the bound of 0 not kept; record with CallRecorder.create(maxCalls) and a "
                        + "larger bound");
    }

    @Test
    void ac_ins_14_two_snapshots_of_one_recorder_count_its_recording_once_at_the_latest() {
        CallRecorder recorder = CallRecorder.create(1);
        inTransaction(em -> {
            OrderService service = new OrderService(recorder.wrap(OrderEntity.class, executor(em), em));
            service.find(ORDERS, 1L);
            service.find(ORDERS, 2L);
        });
        List<RecordedCall> first = recorder.calls();
        inTransaction(em -> new OrderService(recorder.wrap(OrderEntity.class, executor(em), em)).find(ORDERS, 3L));
        List<RecordedCall> latest = recorder.calls();

        List<String> lines = report(PortabilityCheck.of(classes(), ModelQueryConfig.defaults())
                .targets(TARGETS.toArray(Target[]::new)).replay(latest).replay(first));
        // One count line, the latest snapshot's 2 dropped calls; the kept call's identical lines collapse.
        assertThat(lines.get(0)).isEqualTo("Not portable: 1 of 4 results failed");
        assertThat(lines).filteredOn(line -> line.startsWith("recording: ")).containsExactly(
                "recording: 2 calls past the bound of 1 not kept; record with CallRecorder.create(maxCalls) and a "
                        + "larger bound");
    }

    @Test
    void ac_ins_14_calls_through_a_spring_repository_record_as_its_executor_s_calls_and_replay_on_the_targets() {
        List<RecordedCall> calls;
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean("dataSource", DataSource.class,
                    () -> JoinTestSupport.dataSource(TckDatabases.get(TckTarget.h2())));
            context.register(RepositoryJpa.class, ModelQueryAutoConfiguration.class, RecordCalls.class);
            context.refresh();
            @SuppressWarnings("unchecked")
            ModelQueryRepository<OrderEntity> orders = context.getBean("orderRepository", ModelQueryRepository.class);
            OrderController controller = new OrderController(orders);

            assertThat(controller.list(ORDERS, PageRequest.of(0, 2)).getContent()).hasSize(2);
            assertThat(controller.list(ORDERS, PageRequest.of(1, 2, Sort.by(Sort.Order.desc("status"))))
                    .getContent()).hasSize(2);
            assertThat(controller.show(ORDERS, 1L)).isPresent();
            new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                    .executeWithoutResult(status -> assertThat(controller.recent(ORDERS)).hasSize(3));
            calls = context.getBean(CallRecorder.class).calls();
        }

        // The executor's calls, after SpringPaging translated each Pageable, from the application's caller.
        assertThat(calls).extracting(RecordedCall::label).containsExactly(
                "OrderController.list:28 page", "OrderController.list:28 page", "OrderController.show:33 one",
                "OrderController.recent:38 list");
        assertThat(calls).<Object>extracting(call -> call.method().getDeclaringClass())
                .containsOnly(ModelQueryExecutor.class);
        assertThat(calls.get(0).arguments().subList(1, 3)).containsExactly(PageSpec.of(0, 2), CountMode.COUNT);
        assertThat(calls.get(1).arguments().subList(1, 3)).containsExactly(PageSpec.of(1, 2), CountMode.COUNT);
        assertThat(calls.get(1).arguments().get(0)).isNotEqualTo(calls.get(0).arguments().get(0));
        // The shared EntityManager the decorator was given reads the repository's transaction.
        assertThat(calls).extracting(RecordedCall::inTransaction).containsExactly(TransactionState.OUTSIDE,
                TransactionState.OUTSIDE, TransactionState.OUTSIDE, TransactionState.IN);

        // Replayed on the executor, never the repository: the two pages' equal count statements are one line.
        List<String> lines = report(check(ModelQueryConfig.defaults()).replay(calls));
        assertThat(lines.get(0)).isEqualTo("Not portable: 3 of 18 results failed");
        for (Target target : TARGETS) {
            String on = Pattern.quote(" on " + target + ": REACHED select ");
            assertThat(lines)
                    .anyMatch(line -> line.matches("OrderController\\.list:\\d+ page x2 \\[count]" + on + ".*"))
                    .anyMatch(line -> line.matches("OrderController\\.list:\\d+ page \\[content]" + on
                            + ".* order by 1 .*"))
                    .anyMatch(line -> line.matches("OrderController\\.list:\\d+ page \\[content]" + on
                            + ".* order by 2 desc,1 .*"))
                    .anyMatch(line -> line.matches("OrderController\\.show:\\d+ one" + on + ".*"))
                    .anyMatch(line -> line.matches("OrderController\\.recent:\\d+ list" + on + ".*"));
        }
    }

    @ParameterizedTest
    @ValueSource(classes = { TimeByDelegation.class, TimeByProxy.class })
    void ac_ins_14_an_application_decorator_ordered_outside_the_recorder_is_never_the_call_site(Class<?> timing) {
        List<RecordedCall> calls;
        AtomicInteger timed;
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean("dataSource", DataSource.class,
                    () -> JoinTestSupport.dataSource(TckDatabases.get(TckTarget.h2())));
            context.register(RepositoryJpa.class, ModelQueryAutoConfiguration.class, RecordCalls.class, timing);
            context.refresh();
            @SuppressWarnings("unchecked")
            ModelQueryRepository<OrderEntity> orders = context.getBean("orderRepository", ModelQueryRepository.class);
            OrderController controller = new OrderController(orders);

            controller.list(ORDERS, PageRequest.of(0, 2));
            controller.show(ORDERS, 1L);
            controller.recent(ORDERS);
            calls = context.getBean(CallRecorder.class).calls();
            timed = context.getBean("timed", AtomicInteger.class);
        }

        // Each call passed the application's decorator before the recorder, which read past it to the caller.
        assertThat(timed).hasValue(3);
        assertThat(calls).extracting(RecordedCall::label).containsExactly(
                "OrderController.list:28 page", "OrderController.show:33 one", "OrderController.recent:38 list");
    }

    @Test
    void ac_ins_14_a_decorator_delegating_through_a_helper_ordered_outside_makes_the_helper_the_call_site() {
        @SuppressWarnings("unchecked")
        ModelQueryExecutor<OrderEntity> stub = (ModelQueryExecutor<OrderEntity>) java.lang.reflect.Proxy
                .newProxyInstance(getClass().getClassLoader(), new Class<?>[] { ModelQueryExecutor.class },
                        (proxy, method, args) -> null);
        CallRecorder recorder = CallRecorder.create();
        ModelQueryExecutor<OrderEntity> recording = recorder.wrap(OrderEntity.class, stub);

        // What a metrics decorator ordered outside the recorder does: its frame is skipped as an executor's or the
        // library's, the helper's is the first outside them (documented in R-INS-14).
        Timed.call(() -> recording.list(ORDERS, Limit.of(1)));

        assertThat(recorder.calls()).extracting(RecordedCall::label).singleElement().asString()
                .matches("Timed\\.call:\\d+ list");
    }

    @Test
    void ac_ins_40_a_replayed_call_is_marked_as_a_sweep_of_its_definition_and_what_its_method_adds() {
        CallRecorder recorder = CallRecorder.create();
        try (EntityManager em = factory.createEntityManager()) {
            ModelQueryExecutor<OrderEntity> orders = recorder.wrap(OrderEntity.class, executor(em), em);
            ModelQueryExecutor<InsSequenceEntity> sequenced = recorder.wrap(InsSequenceEntity.class,
                    ModelQueryExecutor.create(em, InsSequenceEntity.class, ModelQueryConfig.defaults()), em);
            ModelQueryExecutor<InsIdentityEntity> identity = recorder.wrap(InsIdentityEntity.class,
                    ModelQueryExecutor.create(em, InsIdentityEntity.class, ModelQueryConfig.defaults()), em);
            // Only the recording matters here: what the application's own call does on this database does not.
            ignore(em, () -> orders.list(ORDERS, Limit.unlimited()));
            ignore(em, () -> orders.update(HOLD));
            ignore(em, () -> sequenced.persist(SEQUENCED));
            ignore(em, () -> identity.persist(IDENTIFIED));
            ignore(em, () -> orders.export(ORDERS, ExportOptions.defaults(), page -> page, row -> { }));
            ignore(em, () -> orders.updateReturning(HOLD, ORDERS_RETURNED));
            ignore(em, () -> orders.page(DEEP, PageSpec.ofOffset(10, 5), CountMode.COUNT));
            ignore(em, () -> orders.page(DEEP, PageSpec.ofOffset(20, 5), CountMode.ONLY_COUNT));
            ignore(em, () -> orders.count(DEEP));
        }

        List<String> lines = report(check(ModelQueryConfig.defaults()).replay(recorder.calls())
                .call("direct", OrderEntity.class, x -> x.update(HOLD)));

        String marked = "REACHED \\(first statement only\\) ";
        String unmarked = "REACHED (?!\\().*";
        for (Target target : TARGETS) {
            String on = Pattern.quote(" on " + target + ": ");
            // The calls are made from this test, which the recorder takes for the library's own frames.
            String site = "\\S+:\\d+ ";
            assertOne(lines, site + "list" + on + unmarked);
            assertOne(lines, "direct" + on + unmarked);
            // A drawn id's first statement is the draw; an identity insert's is the insert.
            assertThat(lines).filteredOn(line -> line.matches(site + "persist" + on + marked + ".*")).singleElement()
                    .asString().doesNotContain("insert");
            assertThat(lines).filteredOn(line -> line.matches(site + "persist" + on + unmarked)).singleElement()
                    .asString().contains("insert into ins_identity");
            assertOne(lines, site + "export" + on + marked + ".*");
            // A page's count is a whole statement; its keys read is the first of two.
            assertOne(lines, site + "page \\[count]" + on + unmarked);
            assertOne(lines, site + "page \\[keys]" + on + marked + ".*");
            assertOne(lines, site + "page" + on + unmarked);
            // A count is one whole statement, though its query is primary-key-first.
            assertOne(lines, site + "count" + on + unmarked);
            // As a sweep of the update: MySQL renders it key-first (R-WRT-11).
            assertOne(lines, site + "update" + on + (target.vendor() == MYSQL ? marked + ".*" : unmarked));
        }
        for (Target target : List.of(TARGETS.get(1), TARGETS.get(2))) {
            assertThat(lines).noneMatch(line -> line.matches(".* updateReturning" + Pattern.quote(" on " + target)
                    + ": " + unmarked));
        }
        assertOne(lines, ".* updateReturning" + Pattern.quote(" on " + TARGETS.get(1)) + ": " + marked + ".*");
    }

    @Test
    void ac_ins_41_a_replayed_key_read_that_can_send_a_further_statement_is_marked() {
        CallRecorder recorder = CallRecorder.create();
        List<Long> many = LongStream.rangeClosed(1, 5_000).boxed().toList();
        try (EntityManager em = factory.createEntityManager()) {
            ModelQueryExecutor<OrderEntity> orders = recorder.wrap(OrderEntity.class, executor(em), em);
            ignore(em, () -> orders.byKeys(ORDERS, List.of(1L, 2L)));
            ignore(em, () -> orders.byKeys(ORDERS, many));
            ignore(em, () -> orders.byKeys(ranged(keyRanges()), List.of(1L, 2L)));
            ignore(em, () -> orders.one(ranged(keyRanges()), 1L));
            ignore(em, () -> orders.one(ranged(keyRanges().verifyMissing(new KeyRange(1, 21))), 2L));
        }

        List<RecordedCall> calls = recorder.calls();
        assertThat(calls).hasSize(5);
        List<String> lines = report(check(ModelQueryConfig.defaults()).replay(calls));

        for (Target target : TARGETS) {
            List<String> results = lines.stream()
                    .filter(line -> line.contains(" on " + target + ": REACHED "))
                    .filter(line -> line.contains(" byKeys on ") || line.contains(" one on "))
                    .toList();
            // In recorded order: few keys, keys that may take a further round, keys in groups, one key with no
            // second read, one key read again when its group lacks it.
            assertThat(results).extracting(line -> line.contains("(first statement only)"))
                    .containsExactly(false, true, true, false, true);
        }
    }

    @Test
    void ac_ins_40_a_keyed_write_over_the_key_threshold_is_marked_replayed_and_swept() {
        CallRecorder recorder = CallRecorder.create();
        try (EntityManager em = factory.createEntityManager()) {
            ModelQueryExecutor<OrderEntity> orders = recorder.wrap(OrderEntity.class, executor(em), em);
            ignore(em, () -> orders.update(Keyed.UPDATE_UNDER));
            ignore(em, () -> orders.update(Keyed.UPDATE_OVER));
            ignore(em, () -> orders.delete(Keyed.DELETE_UNDER));
            ignore(em, () -> orders.delete(Keyed.DELETE_OVER));
        }

        List<String> lines = report(onH2(ModelQueryConfig.defaults()).replay(recorder.calls()).sweep(Keyed.class));

        assertThat(marks(lines, "\\S+:\\d+ update")).containsExactly(false, true);
        assertThat(marks(lines, "\\S+:\\d+ delete")).containsExactly(false, true);
        assertThat(marks(lines, "Keyed\\.UPDATE_OVER update")).containsExactly(true);
        assertThat(marks(lines, "Keyed\\.UPDATE_UNDER update")).containsExactly(false);
        assertThat(marks(lines, "Keyed\\.DELETE_OVER delete")).containsExactly(true);
        assertThat(marks(lines, "Keyed\\.DELETE_UNDER delete")).containsExactly(false);
    }

    /** A row binds its code, the seeded version and the write assignment, so 12 binds take 4 rows. */
    @Test
    void ac_ins_40_a_values_insert_over_the_bind_limit_is_marked_replayed_and_swept() {
        ModelQueryConfig config = ModelQueryConfig.defaults()
                .vendorProfiles(List.of(InsertValuesTest.limited(TckDatabases.get(TckTarget.h2()), 12,
                        Integer.MAX_VALUE)))
                .writeAssignments(List.of(WriteAssignment.of(InsIdentityEntity.class, "name", String.class,
                        WriteKind.INSERT, () -> "server")));

        assertValuesInsertMarks(config);
    }

    @Test
    void ac_ins_40_a_values_insert_over_the_row_limit_is_marked_replayed_and_swept() {
        assertValuesInsertMarks(ModelQueryConfig.defaults()
                .vendorProfiles(List.of(InsertValuesTest.limited(TckDatabases.get(TckTarget.h2()), 65_535, 4))));
    }

    private void assertValuesInsertMarks(ModelQueryConfig config) {
        CallRecorder recorder = CallRecorder.create();
        try (EntityManager em = factory.createEntityManager()) {
            ModelQueryExecutor<InsIdentityEntity> identity = recorder.wrap(InsIdentityEntity.class,
                    ModelQueryExecutor.create(em, InsIdentityEntity.class, config), em);
            ignore(em, () -> identity.insert(Rows.FOUR));
            ignore(em, () -> identity.insert(Rows.FIVE));
        }

        List<String> lines = report(onH2(config).replay(recorder.calls()).sweep(Rows.class));

        assertThat(marks(lines, "\\S+:\\d+ insert( x2)?")).containsExactly(false, true);
        assertThat(marks(lines, "Rows\\.FOUR insert")).containsExactly(false);
        assertThat(marks(lines, "Rows\\.FIVE insert")).containsExactly(true);
    }

    @Test
    void ac_ins_40_only_an_offset_page_above_the_threshold_marks_a_primary_key_first_query() {
        ModelQuery<OrderEntity, Long, OrderRow> above =
                ORDERS_BUILDER.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(10)).build();
        CallRecorder recorder = CallRecorder.create();
        try (EntityManager em = factory.createEntityManager()) {
            ModelQueryExecutor<OrderEntity> orders = recorder.wrap(OrderEntity.class, executor(em), em);
            ignore(em, () -> orders.list(DEEP, Limit.unlimited()));
            ignore(em, () -> orders.first(DEEP));
            ignore(em, () -> orders.one(DEEP));
            ignore(em, () -> orders.one(DEEP, 1L));
            ignore(em, () -> orders.byKeys(DEEP, List.of(1L)));
            ignore(em, () -> orders.stream(DEEP, Limit.unlimited(), rows -> rows.count()));
            ignore(em, () -> orders.page(DEEP, KeysetSpec.first(5)));
            ignore(em, () -> orders.page(above, PageSpec.ofOffset(10, 5), CountMode.NO_COUNT));
            ignore(em, () -> orders.page(above, PageSpec.ofOffset(15, 5), CountMode.NO_COUNT));
        }

        List<String> lines = report(onH2(ModelQueryConfig.defaults()).replay(recorder.calls()));

        for (String call : List.of("list", "first", "one", "byKeys", "stream")) {
            assertThat(marks(lines, "\\S+:\\d+ " + call)).as(call).isNotEmpty().containsOnly(false);
        }
        // The keyset page, the offset at the threshold, then the one above it, whose keys read is the first of two.
        assertThat(marks(lines, "\\S+:\\d+ page( \\[keys])?")).containsExactly(false, false, true);
    }

    @Test
    void ac_ins_41_duplicated_keys_count_once() {
        CallRecorder recorder = CallRecorder.create();
        try (EntityManager em = factory.createEntityManager()) {
            ModelQueryExecutor<OrderEntity> orders = recorder.wrap(OrderEntity.class, executor(em), em);
            ignore(em, () -> orders.byKeys(ORDERS, Collections.nCopies(5_000, 1L)));
        }

        List<String> lines = report(onH2(ModelQueryConfig.defaults()).replay(recorder.calls()));

        assertThat(marks(lines, "\\S+:\\d+ byKeys")).containsExactly(false);
    }

    private static PortabilityCheck onH2(ModelQueryConfig config) {
        return PortabilityCheck.of(classes(), config).targets(TARGETS.get(0))
                .call("empty", OrderEntity.class, executor -> null);
    }

    /** Whether each H2 line of a call whose label matches {@code label} is marked, in report order. */
    private static List<Boolean> marks(List<String> lines, String label) {
        String on = Pattern.quote(" on " + TARGETS.get(0) + ": ");
        return lines.stream().filter(line -> line.matches(label + on + ".*"))
                .map(line -> line.contains("(first statement only)")).toList();
    }

    /** Keyed writes on each side of the key threshold, for a sweep. */
    static final class Keyed {
        static final ModelUpdate<OrderEntity, ?> UPDATE_UNDER = ModelUpdate.builder(ROOT)
                .primaryKey(PrimaryKey.of(ID)).set(STATUS, "HELD").whereKeys(keys(4_096)).build();
        static final ModelUpdate<OrderEntity, ?> UPDATE_OVER = ModelUpdate.builder(ROOT)
                .primaryKey(PrimaryKey.of(ID)).set(STATUS, "HELD").whereKeys(keys(4_097)).build();
        static final ModelDelete<OrderEntity, ?> DELETE_UNDER = ModelDelete.builder(ROOT)
                .primaryKey(PrimaryKey.of(ID)).whereKeys(keys(4_096)).build();
        static final ModelDelete<OrderEntity, ?> DELETE_OVER = ModelDelete.builder(ROOT)
                .primaryKey(PrimaryKey.of(ID)).whereKeys(keys(4_097)).build();
    }

    /** Values inserts of four and five rows, for a sweep. */
    static final class Rows {
        static final ValuesInsert<InsIdentityEntity, Long, NewCode> FOUR = codes(4);
        static final ValuesInsert<InsIdentityEntity, Long, NewCode> FIVE = codes(5);

        private static ValuesInsert<InsIdentityEntity, Long, NewCode> codes(int count) {
            return ValuesInsert.builder(InsertColumns.<NewCode, InsIdentityEntity>of(IDENTITY_ROOT).add(
                    ColumnField.of(NewCode.class, IDENTITY_ROOT, "code", String.class), NewCode::code), Long.class,
                    IntStream.range(0, count).mapToObj(i -> new NewCode("r" + i)).toList()).build();
        }
    }

    /** The mark's key count is half of what the executor reads in one round, so a change of the latter fails here. */
    @Test
    void ac_ins_41_the_marked_key_count_is_half_of_what_the_executor_reads_in_one_round() {
        int round = 8192;

        assertThat(statements(round)).isEqualTo(1);
        assertThat(statements(round + 1)).isEqualTo(2);

        CallRecorder recorder = CallRecorder.create();
        try (EntityManager em = factory.createEntityManager()) {
            ModelQueryExecutor<OrderEntity> orders = recorder.wrap(OrderEntity.class, executor(em), em);
            ignore(em, () -> orders.byKeys(ORDERS, keys(round / 2)));
            ignore(em, () -> orders.byKeys(ORDERS, keys(round / 2 + 1)));
        }
        List<String> lines = report(PortabilityCheck.of(classes(), ModelQueryConfig.defaults()).targets(TARGETS.get(0))
                .call("empty", OrderEntity.class, executor -> null).replay(recorder.calls()));
        assertThat(lines).filteredOn(line -> line.contains(" byKeys on "))
                .extracting(line -> line.contains("(first statement only)"))
                .containsExactly(false, true);
    }

    /** The statements the application's own {@code byKeys} of {@code count} keys sends on H2. */
    private static int statements(int count) {
        return SqlSnapshots.capture(TckDatabases.get(TckTarget.h2()), dataSource -> {
            try (SessionFactory own = JoinTestSupport.sessionFactory(dataSource)) {
                own.inSession(em -> executor(em).byKeys(ORDERS, keys(count)));
            }
        }).size();
    }

    private static List<Long> keys(int count) {
        return LongStream.rangeClosed(1, count).boxed().toList();
    }

    private static void assertOne(List<String> lines, String regex) {
        assertThat(lines).filteredOn(line -> line.matches(regex)).as(regex).hasSize(1);
    }

    /** Runs one call in its own rolled-back transaction, whatever it does. */
    private static void ignore(EntityManager em, Runnable call) {
        em.getTransaction().begin();
        try {
            call.run();
        } catch (RuntimeException expectedOrNot) {
            // recorded before it ran
        } finally {
            em.getTransaction().rollback();
        }
    }

    private static KeyGroups.Builder<Long, KeyRange> keyRanges() {
        return KeyGroups.by(Long.class, key -> key <= 10 ? new KeyRange(1, 11) : new KeyRange(11, 21))
                .bind(MIN_KEY, KeyRange::from).bind(MAX_KEY, KeyRange::to);
    }

    private static ModelQuery<OrderEntity, Long, OrderRow> ranged(KeyGroups.Builder<Long, KeyRange> groups) {
        return ranged(groups.assumeInRange());
    }

    private static ModelQuery<OrderEntity, Long, OrderRow> ranged(KeyGroups<Long, KeyRange> groups) {
        return ORDERS_BUILDER.where(f -> f.compare(ID, Op.GTE, Expr.param(MIN_KEY))
                .compare(ID, Op.LT, Expr.param(MAX_KEY))).keyGroups(groups).build();
    }

    /** A check of the TCK unit on the targets, with a failing call so the report is thrown. */
    private static PortabilityCheck check(ModelQueryConfig config) {
        return PortabilityCheck.of(classes(), config).targets(TARGETS.toArray(Target[]::new))
                .call("empty", OrderEntity.class, executor -> null);
    }

    private static List<String> report(PortabilityCheck check) {
        AssertionError failure = catchThrowableOfType(check::assertPortable, AssertionError.class);
        assertThat(failure).isNotNull();
        return failure.getMessage().lines().toList();
    }

    private static ModelQueryExecutor<OrderEntity> executor(EntityManager em) {
        return ModelQueryExecutor.create(em, OrderEntity.class, ModelQueryConfig.defaults());
    }

    private static void inTransaction(Consumer<EntityManager> work) {
        try (EntityManager em = factory.createEntityManager()) {
            em.getTransaction().begin();
            try {
                work.accept(em);
            } finally {
                em.getTransaction().rollback();
            }
        }
    }

    private static List<Class<?>> classes() {
        return OfflineBootTest.TCK_UNIT.stream().<Class<?>>map(name -> {
            try {
                return Class.forName(name);
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        }).toList();
    }

    /** The TCK's entities on H2 and the {@code tck.spr} repositories, which the starter gives the fragment. */
    @Configuration(proxyBeanMethods = false)
    @EnableJpaRepositories(basePackages = "com.rey.modelquery.tck.spr")
    static class RepositoryJpa {

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setPackagesToScan(OrderEntity.class.getPackageName());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none"));
            return factory;
        }

        @Bean
        PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory) {
            return new JpaTransactionManager(entityManagerFactory);
        }
    }

    /** A test's recorder of every repository's calls, as R-SPR-18 shows it. */
    @Configuration(proxyBeanMethods = false)
    static class RecordCalls {

        @Bean
        CallRecorder recorder() {
            return CallRecorder.create();
        }

        @Bean
        @Order(1)
        ModelQueryExecutorDecorator recording(CallRecorder recorder) {
            return new ModelQueryExecutorDecorator() {
                @Override
                public <E> ModelQueryExecutor<E> decorate(ModelQueryExecutor<E> executor, ExecutorContext<E> context) {
                    return recorder.wrap(context.rootEntity(), executor, context.entityManager());
                }
            };
        }
    }

    /** The application's timing decorator, an executor delegating to the recorder's, ordered outside it. */
    @Configuration(proxyBeanMethods = false)
    static class TimeByDelegation {

        @Bean
        AtomicInteger timed() {
            return new AtomicInteger();
        }

        @Bean
        @Order(2)
        ModelQueryExecutorDecorator timing(AtomicInteger timed) {
            return new ModelQueryExecutorDecorator() {
                @Override
                public <E> ModelQueryExecutor<E> decorate(ModelQueryExecutor<E> executor, ExecutorContext<E> context) {
                    return new TimingExecutor<>(executor, timed);
                }
            };
        }
    }

    /** The application's timing decorator, a JDK proxy over the recorder's executor, ordered outside it. */
    @Configuration(proxyBeanMethods = false)
    static class TimeByProxy {

        @Bean
        AtomicInteger timed() {
            return new AtomicInteger();
        }

        @Bean
        @Order(2)
        ModelQueryExecutorDecorator timing(AtomicInteger timed) {
            return new ModelQueryExecutorDecorator() {
                @Override
                public <E> ModelQueryExecutor<E> decorate(ModelQueryExecutor<E> executor, ExecutorContext<E> context) {
                    return TimingHandler.wrap(executor, timed);
                }
            };
        }
    }

    /** The application's callback, which serves its own factory only; the check replaces it with the harness's. */
    private static final class ApplicationChunks implements ChunkTransactions {
        @Override
        public <T> T inNewTransaction(EntityManagerFactory emf, Function<EntityManager, T> chunk) {
            throw new AssertionError("the application's callback ran");
        }

        @Override
        public void checkServes(EntityManagerFactory emf) {
            throw new IllegalStateException("serves the application's factory only");
        }
    }
}
