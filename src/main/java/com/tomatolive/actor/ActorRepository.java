package com.tomatolive.actor;

import java.util.List;
import java.util.Optional;

import com.tomatolive.security.Role;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ActorRepository extends JpaRepository<Actor, String> {
    List<Actor> findByRole(Role role);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Actor a where a.id = :id")
    Optional<Actor> findByIdForUpdate(@Param("id") String id);
}
