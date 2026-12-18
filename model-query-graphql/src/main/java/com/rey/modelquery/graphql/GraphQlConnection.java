package com.rey.modelquery.graphql;

import com.rey.modelquery.annotations.Incubating;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/** A Relay page in query order, with an exact count only when selected (R-GQL-05..07). */
@Incubating
public record GraphQlConnection<M>(List<Edge<M>> edges, PageInfo pageInfo, OptionalLong totalCount) {

    /** Copies the edges in query order (R-GQL-06). */
    public GraphQlConnection {
        edges = List.copyOf(edges);
    }

    /** A model and its opaque cursor, null when the edge cursor was omitted (R-GQL-05). */
    @Incubating
    public record Edge<M>(String cursor, M node) {}

    /** Only the requested direction can report more rows. Empty pages have no ends (R-GQL-05, R-GQL-07). */
    @Incubating
    public record PageInfo(boolean hasPreviousPage, boolean hasNextPage,
                           Optional<String> startCursor, Optional<String> endCursor) {}
}
