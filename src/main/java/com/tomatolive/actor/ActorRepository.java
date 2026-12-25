package com.tomatolive.actor;

import java.util.List;

import com.tomatolive.security.Role;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ActorRepository extends JpaRepository<Actor, String> {
    List<Actor> findByRole(Role role);
}
