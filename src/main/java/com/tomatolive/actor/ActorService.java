package com.tomatolive.actor;

import java.util.Optional;
import java.util.UUID;

import com.tomatolive.security.Role;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ActorService {

    private final ActorRepository actorRepository;

    public ActorService(ActorRepository actorRepository) {
        this.actorRepository = actorRepository;
    }

    @Transactional
    public Actor createActor(Role role, String displayName, Integer capacity) {
        return createActor(role, displayName, capacity, null, null);
    }

    @Transactional
    public Actor createActor(Role role, String displayName, Integer capacity, Double lat, Double lng) {
        Actor actor = new Actor(UUID.randomUUID().toString(), role, displayName, capacity);
        if (lat != null && lng != null) {
            actor.setLocation(lat, lng);
        }
        return actorRepository.save(actor);
    }

    @Transactional(readOnly = true)
    public Optional<Actor> findById(String id) {
        return actorRepository.findById(id);
    }
}
