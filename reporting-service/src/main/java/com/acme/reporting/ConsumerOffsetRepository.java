package com.acme.reporting;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ConsumerOffsetRepository extends JpaRepository<ConsumerOffsetEntity, String> {

    @Query("SELECT c.lastId FROM ConsumerOffsetEntity c WHERE c.consumer = :consumer")
    Optional<Long> findLastIdByConsumer(@Param("consumer") String consumer);

    default long lastId(String consumer) {
        return findLastIdByConsumer(consumer).orElse(0L);
    }

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            INSERT INTO consumer_offset (consumer, last_id)
            VALUES (:consumer, :lastId)
            ON CONFLICT (consumer)
            DO UPDATE SET last_id = GREATEST(consumer_offset.last_id, EXCLUDED.last_id)
            """, nativeQuery = true)
    void advance(@Param("consumer") String consumer, @Param("lastId") long lastId);
}
