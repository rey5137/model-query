package com.rey.modelquery.sample.graphql;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GraphQlShopTest {
    @Test
    void ac_gql_01_shop_loads_children_and_the_last_order() {
        var result = GraphQlShop.run();
        assertThat(result.getErrors()).isEmpty();
        Map<String, Object> data = result.getData();
        var orders = (List<?>) data.get("orders");
        assertThat(orders).hasSize(5);
        assertThat(orders.get(4)).isEqualTo(Map.of("id", "5", "items", List.of(Map.of("sku", "MOUSE"))));
        var page = (Map<?, ?>) data.get("page");
        assertThat(page.get("edges")).isEqualTo(List.of(Map.of("node", Map.of("id", "5"))));
        assertThat(page.get("totalCount")).isEqualTo(5);
        assertThat((String) ((Map<?, ?>) page.get("pageInfo")).get("endCursor")).isNotBlank();
    }
}
