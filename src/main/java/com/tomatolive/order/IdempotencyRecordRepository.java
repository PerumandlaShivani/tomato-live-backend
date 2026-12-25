package com.tomatolive.order;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecord, String> {
    Optional<IdempotencyRecord> findByActorIdAndIdempotencyKey(String actorId, String idempotencyKey);
}
