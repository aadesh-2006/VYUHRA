package com.vyuhra.core.identity;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface SystemRoleRepository extends JpaRepository<SystemRoleEntity, UUID> {

    Optional<SystemRoleEntity> findByName(String name);
}
