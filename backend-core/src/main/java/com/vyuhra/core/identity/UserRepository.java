package com.vyuhra.core.identity;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<UserEntity, UUID> {

    Optional<UserEntity> findByExternalIssuerAndExternalSubjectId(
            String externalIssuer,
            String externalSubjectId
    );
}
