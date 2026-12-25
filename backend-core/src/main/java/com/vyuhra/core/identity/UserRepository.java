package com.vyuhra.core.identity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<UserEntity, UUID> {

    Optional<UserEntity> findByExternalIssuerAndExternalSubjectId(
            String externalIssuer,
            String externalSubjectId
    );

    @Query("SELECT u FROM UserEntity u WHERE LOWER(TRIM(u.email)) = :normalizedEmail")
    List<UserEntity> findAllByNormalizedEmail(@Param("normalizedEmail") String normalizedEmail);
}
