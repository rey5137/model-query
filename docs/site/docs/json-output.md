# JSON output

Add `io.github.rey5137:model-query-jackson` and your application's Jackson databind dependency.
Both Jackson lines are optional. Jackson 2 support starts at 2.18. When both lines share a classpath,
use a shared `jackson-annotations` release compatible with Jackson 3.

Suppose a `Book` has an ID, a title and an `@Selected SelectSet<Book>` member. If only the ID is selected,
the module writes `{"id":7}` without calling the title getter, even if the field has an initial value.
A selected null follows Jackson's inclusion rules. The selection itself stays off the wire.
Unregistered top-level types keep their ordinary serialization.

## Register before first use

Combine all roots in **one module per mapper**. Each root declares `@Selected` and has one field index.
Chain another `.model(...)` for each additional root. Register before writing anything or creating an
`ObjectWriter`. Jackson 2 rejects a populated serializer cache. An unused writer created earlier can still
populate that cache without the guard. Jackson 3 takes the module on the builder before `build()`.

### Jackson 2 and Spring Boot 3

Import `com.rey.modelquery.jackson.ModelQueryJacksonModule` and `com.fasterxml.jackson.databind.ObjectMapper`.

=== "Plain JPA"

    ```java
    var module = ModelQueryJacksonModule.builder().model(QBook.fields()).build();
    var mapper = new ObjectMapper().registerModule(module);
    ```

    If setup throws, discard the mapper. Jackson 2 can skip setup when you register the same module again,
    leaving unselected fields visible. Register the module on a fresh mapper before first use.

=== "Spring repository"

    ```java
    @Bean
    ModelQueryJacksonModule selectedBooks() {
        return ModelQueryJacksonModule.builder().model(QBook.fields()).build();
    }
    ```

    If module setup throws, discard that mapper. Retrying the same bean on it can silently skip setup and
    expose unselected fields. Let Boot configure a fresh mapper with the bean before first use.

### Jackson 3 and Spring Boot 4

If `build()` throws, discard the builder and start with a fresh one. Retrying on the same builder can skip
module setup and expose unselected fields.

Import `com.rey.modelquery.jackson3.ModelQueryJacksonModule` and `tools.jackson.databind.json.JsonMapper`.

=== "Plain JPA"

    ```java
    var module = ModelQueryJacksonModule.builder().model(QBook.fields()).build();
    var mapper = JsonMapper.builder().addModule(module).build();
    ```

=== "Spring repository"

    ```java
    @Bean
    ModelQueryJacksonModule selectedBooks() {
        return ModelQueryJacksonModule.builder().model(QBook.fields()).build();
    }
    ```

Boot installs the bean on its auto-configured mapper. Configure separately built HTTP mappers yourself.

### JAX-RS

For JAX-RS, register a `ContextResolver<ObjectMapper>` whose `getContext(Class<?> type)` returns the
configured mapper. Check that the Jackson provider serving the endpoint uses that resolver.

These examples use Jackson 2 and `jakarta.ws.rs.ext.ContextResolver`. In Spring, register the
Spring-managed resolver instance with your JAX-RS application so it receives Boot’s configured mapper.

=== "Plain JPA"

    ```java
    @jakarta.ws.rs.ext.Provider
    public class BookMapper implements ContextResolver<ObjectMapper> {
        private final ObjectMapper mapper = new ObjectMapper().registerModule(
                ModelQueryJacksonModule.builder().model(QBook.fields()).build());

        @Override
        public ObjectMapper getContext(Class<?> type) {
            return mapper;
        }
    }
    ```

=== "Spring repository"

    ```java
    @Bean
    ContextResolver<ObjectMapper> bookMapper(ObjectMapper mapper) {
        return new ContextResolver<ObjectMapper>() {
            @Override
            public ObjectMapper getContext(Class<?> type) {
                return mapper;
            }
        };
    }
    ```

## What reaches the response

The writer follows the **effective mapped selection**. It cannot enforce a requested projection or authorize
access. Selecting `author.name` can also expose `author.id` because the engine adds keys. Fetch plans can
add columns too. Use Jackson visibility rules or a separate response model for sensitive data.

A join needs its key. Each join carries its own path, even when two joins have the same model type.
Unloaded children are omitted. Loaded empty collections remain empty. A derived getter can still read
other properties. The module adds no deserializer and makes no promise about selection after a round trip.

The guard checks standard object-shaped bean serializers. It rejects incompatible subtypes, array shapes,
unwrapped properties, mapped any-getters or type IDs, and property-based object identity. If the factory
loses the guard, a virtual property normally fails the write before a getter runs. If a property filter or
`@JsonIncludeProperties` also excludes that property, or another modifier moves or drops it, the response
can include unselected fields.

### Outside the guarantee

- `@JsonValue`, custom serializers and converters control their own output. A converter that reads the model
  directly can expose skipped values. If a class-level converter delegates to the model's own bean serializer,
  the guard still applies to that serializer.
- A modifier can put a bean serializer on a nonstandard writer such as an `@JsonAppend` virtual property,
  assign one in `updateBuilder` or `orderProperties`, or hide one inside a custom container serializer.
- A later annotation introspector can supply a bean serializer. Replacing the module's introspector with
  `setAnnotationIntrospector` or `setConfig` also removes the dropped-guard check.
- Disabling `MapperFeature.USE_ANNOTATIONS` removes the dropped-guard check. If you also replace the
  serializer factory, Jackson can write the full model.
- A writer created before registration retains the old factory.

For a raw container or an edge declared as `Object`, every value can belong to the edge. The guard
refuses bean output there when it cannot safely release the value to a pass-through serializer.

### Java modules

A reader generated in the model's module needs no opening. With `@BindQueryModel` in another module,
export the model package and provide a public getter for the selection. For a setter-only private field,
open the package to the binding module instead, for example `opens books to book.binding;`.
Otherwise the first read throws `IllegalStateException` naming the model and member. Jackson may need
separate reflective access.

## Serialization cost

RFC 0040 claim 3 measured mean microseconds per 50-row page with Jackson 2.22.3 on OpenJDK 21.
The full JMH run used five forks and ten one-second iterations each for warmup and measurement.
The same-model baseline ignored only the selection. The equal-output baseline also hid eight columns
for the sparse page. Ratios divide module time by baseline time.

| Selected columns | Module | Same models | Ratio | Same JSON | Ratio |
| --- | ---: | ---: | ---: | ---: | ---: |
| 2 | 3.045 | 10.906 | 0.279× | 1.945 | 1.565× |
| 10 | 14.338 | 9.984 | 1.436× | 9.461 | 1.516× |

The module missed the **1.30× soft target** in three of four comparisons. Only the sparse page against
the same models passed. For identical JSON the module added 21.99 ns per row at two columns and
97.55 ns at ten. The benchmark did not measure join traversal or Jackson 3.
