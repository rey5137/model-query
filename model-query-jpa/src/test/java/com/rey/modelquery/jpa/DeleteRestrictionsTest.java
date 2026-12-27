package com.rey.modelquery.jpa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.SingularAttribute;
import java.lang.reflect.Member;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

class DeleteRestrictionsTest {
    @Test
    void ac_wrt_62_only_provably_quoted_words_are_safe() {
        var checks = new ArrayList<Executable>();
        for (String sql : List.of("note <> 'select one'", "selected", "stable", "table_name",
                "'it''s a table'", "\"select\"", "`table`", "flags[1] = 2", "upper(id)", "deleted = false",
                "$PlaceHolder$.kind = 'select'", "{@}.kind = 'table'", "kind = 'select'", "/* note */ x = 1",
                "x = 'select'", "x in ('select','a')", "'it''s select'", "note = q'{it's}'",
                "a = 'x\\y'", "a = $$x$$", "x # note", "-- note\nscore = 1")) {
            checks.add(() -> assertThat(DeleteRestrictions.subquery(sql)).as(sql).isFalse());
        }
        for (String sql : List.of("exists(SeLEct 1)", "id in (TABLE t)", "-- test\rselect", "/*x*/table",
                "'select' = (select x)", "[table] IN (select x)", "[select]", "[x]]table]", "a$select",
                "/* select */ score = 1", "-- table\nlower(status) = 'a'", "kind = 'select' and x = '",
                "array[(select count(*) from a2_tag t where t.owner_id = id)][1] > 0",
                "array[score][array[1][1]] > 0 and exists(select 1 from t)",
                "flags[idx[1]] and exists(select 1 from t)", "note <> '\\'' and exists(select 1 from t)",
                "note <> '\\' and exists(select 1 from t)", "note <> E'\\'' and exists(select 1 from t)",
                "note <> $$it's$$ and exists(select 1 from t)", "score--1 > 0 and exists(select 1 from t)",
                "note <> q'{it's}' and exists(select 1 from t where t.note <> q'{it's}')",
                "q'{select}'", "nq'{table}'", "E'select'", "N'table'", "U&'select'", "x2'table'", "_'select'",
                "a = 1 # it's\n and exists(select 1 from t)", "kind = 'select' and cost = $1",
                "kind = 'select' and flags[1] = 0", "kind = 'select' and note = 'x\\y'")) {
            checks.add(() -> assertThat(DeleteRestrictions.subquery(sql)).as(sql).isTrue());
        }
        assertAll(checks);
    }

    record Sample(long id) {}

    @Test
    void ac_wrt_62_an_id_requires_a_readable_field_or_property() throws ReflectiveOperationException {
        assertThat(idFragments(Sample.class.getDeclaredField("id"))).isEmpty();
        assertThat(idFragments(Sample.class.getMethod("id"))).isEmpty();
        assertThat(idFragments(null)).containsValue("");
        assertThat(idFragments(stub(Member.class, name -> null))).containsValue("");
    }

    private static Map<String, String> idFragments(Member member) {
        var id = stub(SingularAttribute.class, name -> switch (name) {
            case "isId" -> true;
            case "getJavaMember" -> member;
            default -> null;
        });
        var root = stub(EntityType.class, name -> name.equals("getJavaType") ? Sample.class : Set.of(id));
        var model = stub(Metamodel.class, name -> Set.of(root));
        return DeleteRestrictions.annotated(model, Sample.class);
    }

    private static <T> T stub(Class<T> type, Function<String, Object> value) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (proxy, method, args) -> value.apply(method.getName())));
    }

    @Test
    void ac_wrt_62_missing_text_cannot_prove_a_restriction_safe() {
        assertThatThrownBy(() -> DeleteRestrictions.check(Object.class, Map.of("restriction", "")))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ4022))
                .hasMessageContaining("restriction").hasMessageContaining("throughEntities()");
    }
}
