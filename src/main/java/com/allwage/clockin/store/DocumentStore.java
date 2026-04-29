package com.allwage.clockin.store;

import com.allwage.clockin.model.ClockEventDocument;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * In-memory document store simulating a NoSQL document database.
 * Documents are organized into named collections and keyed by a primary ID.
 *
 * Extended from the starter kit with a secondary eventId index on the "clocks"
 * collection to support O(1) idempotency checks without scanning all documents.
 * In production this would be a database-level unique index on the eventId field.
 */
@Component
public class DocumentStore {

    private final Map<String, Map<String, Object>> collections = new ConcurrentHashMap<>();

    /**
     * Secondary index: eventId → internal document id.
     * Maintained alongside the clock collection for fast idempotency lookups.
     * A real NoSQL database (MongoDB, DynamoDB) would handle this as a native index.
     */
    private final Map<String, String> eventIdIndex = new ConcurrentHashMap<>();

    // -------------------------------------------------------------------------
    // General document operations
    // -------------------------------------------------------------------------

    /**
     * Save a document to a collection under its primary ID.
     *
     * @param collection The collection name (e.g. "sites", "employees", "teams")
     * @param id         The primary document ID
     * @param document   The document to store
     */
    public <T> void save(@NonNull String collection, @NonNull String id, @NonNull T document) {
        collections
            .computeIfAbsent(collection, k -> new ConcurrentHashMap<>())
            .put(id, document);
    }

    /**
     * Find a document by its primary ID.
     *
     * @param collection The collection name
     * @param id         The primary document ID
     * @param type       The expected document type
     * @return The document if found and type matches
     */
    @SuppressWarnings("unchecked")
    public @NonNull <T> Optional<T> findById(
            @NonNull String collection, @NonNull String id, @NonNull Class<T> type) {
        Map<String, Object> col = collections.get(collection);
        if (col == null) return Optional.empty();
        Object doc = col.get(id);
        if (doc == null || !type.isInstance(doc)) return Optional.empty();
        return Optional.of((T) doc);
    }

    /**
     * Find all documents in a collection.
     *
     * @param collection The collection name
     * @param type       The expected document type
     * @return All matching documents
     */
    @SuppressWarnings("unchecked")
    public @NonNull <T> List<T> findAll(@NonNull String collection, @NonNull Class<T> type) {
        Map<String, Object> col = collections.get(collection);
        if (col == null) return List.of();
        return col.values().stream()
            .filter(type::isInstance)
            .map(doc -> (T) doc)
            .collect(Collectors.toList());
    }

    /**
     * Delete a document by primary ID.
     *
     * @return true if the document existed and was deleted
     */
    public boolean delete(@NonNull String collection, @NonNull String id) {
        Map<String, Object> col = collections.get(collection);
        if (col == null) return false;
        return col.remove(id) != null;
    }

    /**
     * Clear all documents from a collection.
     * Used in tests via @BeforeEach to reset state between test runs.
     */
    public void clearCollection(@NonNull String collection) {
        collections.remove(collection);
        if ("clocks".equals(collection)) {
            eventIdIndex.clear();
        }
    }

    // -------------------------------------------------------------------------
    // Clock event operations — with secondary eventId index
    // -------------------------------------------------------------------------

    /**
     * Save a clock event and register its eventId in the secondary index.
     * Must be used instead of the generic save() for clock events so the
     * idempotency index stays in sync.
     *
     * @param event The clock event to persist
     */
    public void saveClockEvent(@NonNull ClockEventDocument event) {
        save("clocks", event.id(), event);
        eventIdIndex.put(event.eventId(), event.id());
    }

    /**
     * Look up a clock event by its client-generated eventId.
     * Used for idempotency checks — O(1) via the secondary index.
     *
     * @param eventId The client-generated event ID from the mobile app
     * @return The existing clock event if this eventId was already processed
     */
    public @NonNull Optional<ClockEventDocument> findByEventId(@NonNull String eventId) {
        String internalId = eventIdIndex.get(eventId);
        if (internalId == null) return Optional.empty();
        return findById("clocks", internalId, ClockEventDocument.class);
    }
}
