# Spring Data filters

Use `SpringFilters.spec` to reuse a Spring Data specification and `SpringFilters.request` to let clients filter
by selected fields. Both produce fragments for [`Filters.apply`](filters.md). The plain JPA equivalents are
`Filters.isolated` and `RequestFilters.over`. These APIs are incubating.

## Keep joins inside the predicate

Suppose an order qualifies if **any** line has a quantity above ten. Joining lines in the outer query can
return the same order several times. Use the order's root table field (here `QOrderView.ROOT`) to run the
predicate against a fresh root inside a correlated `EXISTS`. The outer query still sees one row per order
even when several lines match.

=== "Plain JPA"

    ```java
    var query = QOrderView.query().select(QOrderView.DEFAULT)
            .where(f -> f.isolated("large line", QOrderView.ROOT,
                    (root, cb) -> cb.gt(root.join("lines").get("quantity"), 10)))
            .build();
    var rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    Specification<Order> largeLine =
            (root, query, cb) -> cb.gt(root.join("lines").get("quantity"), 10);
    var query = QOrderView.query().select(QOrderView.DEFAULT)
            .where(f -> f.apply(SpringFilters.spec("large line", QOrderView.ROOT, largeLine)))
            .build();
    var rows = repo.findAll(query, Limit.unlimited());
    ```

The wrapper correlates the inner and outer orders by identity. Joins inside one composed specification still
affect each other. Wrap predicates separately when each side of an OR needs its own joins. For SQL negation
inside the wrapper, pass `Specification.not(largeLine)` to `spec`.

Use the statement's own entity root in its `where`. A joined table or a correlated child root raises `MQ1316`.
A fetch in the isolated predicate raises `MQ1317`. On Hibernate, include `model-query-hibernate` so the check
can see fetches under treated branches that plain JPA hides.

### When to use direct

If a predicate only checks an attribute of the root and the extra `EXISTS` makes the plan worse, use
`SpringFilters.direct("open", QOrderView.ROOT, openOrders)`. It runs on the outer root like `Filters.add`.
A plural join can duplicate rows and inflate totals. An inner join can remove an order that would have
matched another branch of an OR.

Both Spring adapters call `toPredicate(root, null, cb)`. Calling `query.distinct(...)` or `query.subquery(...)`
there throws `NullPointerException`. Return a predicate even for a no-op (`cb.conjunction()`), since a null
predicate raises `MQ1305`.

### Keep the predicate stable across pages

A single page request can call `toPredicate` several times, for example to count rows and then load them.
A keyset export can call it again on each page. Both `spec` and `direct` must build the same predicate each
time. The same rule applies to `Filters.isolated`.

Read the clock once before execution and copy mutable inputs, such as a set of allowed IDs. Use those values
on every call. Never branch on the number of calls or reuse a Criteria predicate from a previous call.
If the filter changes between pages, the result can skip rows or return them twice.

## Bind request parameters

For example, `?status=OPEN&total%5Bgte%5D=10&customer.name%5Blike%5D=ann` selects open orders worth at least
ten whose customer name contains “ann”. Tomcat rejects raw brackets by default. Percent-encode `[` as `%5B`
and `]` as `%5D`, or configure Spring Boot with `server.tomcat.relaxed-query-chars=[,]`.

Use `FieldIndex.only` to expose just the fields clients may filter. Here `params` maps each decoded key to
a list of strings. A Spring MVC controller can accept `@RequestParam MultiValueMap<String, String> params`
alongside a [`Pageable`](spring.md#pageable-and-sort) and inject `mvcConversionService`. Keep the fixed tenant
restriction and the bound fragment in **one** `where` call. A second call replaces the first.

=== "Plain JPA"

    ```java
    var allowed = QOrderView.fields().only(List.of("status", "total", "customer.name"));
    var binder = RequestFilters.over(allowed, RequestFilters.ValueConverter.standard());
    var bound = binder.bind(params);
    var query = QOrderView.query().select(QOrderView.DEFAULT)
            .where(f -> f.eq(QOrderView.TENANT, tenant).apply(bound))
            .build();
    var rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    var allowed = QOrderView.fields().only(List.of("status", "total", "customer.name"));
    var binder = SpringFilters.request(allowed, mvcConversionService);
    var bound = binder.bind(params);
    var query = QOrderView.query().select(QOrderView.DEFAULT)
            .where(f -> f.eq(QOrderView.TENANT, tenant).apply(bound))
            .build();
    var page = repo.findPage(query, pageable, CountMode.COUNT);
    ```

Both binders skip `page`, `size` and `sort`. If the application renames or prefixes paging parameters,
use the binder returned by `binder.reserving("p", "size", "sort")` for a page key named `p`.
This replaces the entire reserved set. Every other key must bind. The binder combines terms with AND.

A field that shares a reserved name, such as a column called `size`, cannot be filtered by that key, so `bind`
refuses it with `MQ1324` on every call, even with no parameters. Fix it either way:

- reserve other keys with `binder.reserving(...)`, matching the paging parameters your application uses, or
- leave the field out of the allow-list with `FieldIndex.only(...)`.

`MQ1324` is a mistake in the application, so it is not among `requestErrors()`. `bindValues` reserves no name.

### Names and operators

Use `name=value` for equality or `name[op]=value` for an explicit operator. A dot belongs to the field name,
so `total.gte` names a field and `total[gte]` compares the total.

| Operator | Meaning |
| --- | --- |
| `eq` (default), `in` | Match any supplied value. |
| `ne`, `notIn` | Exclude all supplied values. |
| `gt`, `gte`, `lt`, `lte` | Compare a comparable field to one value, with equality included for `gte` and `lte`. |
| `like` | Match a substring of a string. The characters `%` and `_` are literal. |
| `isNull` | Use `true` for null and `false` for non-null. |

Repeat a key or separate values with commas for the first two rows. Multiple values turn `eq` into `in`
and `ne` into `notIn`. A literal comma cannot be expressed. Other operators take one value.

Except for the `isNull` flag, conversion targets the boxed Java attribute type. For example, if JPA stores
an order status enum as a single letter, register a Spring converter from `String` to the enum to accept
a custom spelling. JPA then handles the database representation.

`RequestFilters.ValueConverter.standard()` parses ISO values for `LocalDate`, `LocalDateTime`, `LocalTime`,
`Instant`, `OffsetDateTime`, `OffsetTime` and `ZonedDateTime`. Other non-enum `java.time` types raise `MQ1320` with
this converter; `java.time` enums such as `DayOfWeek` convert by name. `SpringFilters.request` uses the supplied Spring `ConversionService` instead.
Send ISO text for dates and times. The service reads other text by the request's locale unless the application
configures formats, and a configured format may refuse ISO text.

A `BigDecimal` or `BigInteger` may have at most 1,000 digits and a scale from -1,000 to 1,000; anything past that is
`MQ1320`, as is a text longer than 2,100 characters for such a column.

## Return HTTP 400 for binding errors

`bind` throws `ModelQueryDefinitionException` before execution. An unknown or excluded name gets the same
`MQ1318`. Malformed keys or values get `MQ1319`, failed or missing conversions get `MQ1320`, and incompatible
operators get `MQ1321`. Use `RequestFilters.requestErrors()` to distinguish these from application errors.
The following Spring MVC advice works with either execution path. It keeps web dependencies in the application.

```java
@ControllerAdvice
class FilterErrors {
    @ExceptionHandler(ModelQueryDefinitionException.class)
    ResponseEntity<Void> handle(ModelQueryDefinitionException error) {
        if (RequestFilters.requestErrors().contains(error.code())) {
            return ResponseEntity.badRequest().build();
        }
        throw error;
    }
}
```
