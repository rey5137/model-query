package com.rey.modelquery.hibernate;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class HibernateColumnRulesTest {
    @Test
    void ac_col_81_only_plain_types_prove_the_definition_has_no_default() {
        for (String definition : List.of(
                "varchar(80)", "NUMERIC ( 19 , 2 )", "Decimal(8,1)", " integer ", "uuid", "timestamp(6)")) {
            assertThat(HibernateColumnRules.unprovenDefinition(definition)).as(definition).isFalse();
        }
        for (String definition : List.of(
                "integer check (qty >= 0)",
                "integer check (cast(qty as varchar) <> $$default$$)",
                "integer /* outer /* inner */ default 42",
                "integer /* outer /* inner */ default */",
                "varchar(80) comment 'default ''as (1)'''",
                "enum('default','generated','as (x)')",
                "\"default\".\"as (type)\"",
                "[dbo].[default]",
                "`generated`",
                "number(10) /* default 42 */",
                "integer -- generated always as (1)",
                "numeric(" + "1".repeat(30000) + "x)",
                "integer generated always as (price * units)",
                "timestamp with time zone DEFAULT current_timestamp",
                "enum('default','other') default 'other'",
                "number(10) as (quantity + 1) virtual",
                "[int] CONSTRAINT [default] DEFAULT ((42))",
                "integer /* as (x) */ default 1")) {
            assertThat(HibernateColumnRules.unprovenDefinition(definition)).as(definition).isTrue();
        }
    }
}
