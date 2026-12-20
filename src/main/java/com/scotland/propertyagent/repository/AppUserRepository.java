package com.scotland.propertyagent.repository;

import com.scotland.propertyagent.entity.AppUserEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUserEntity, String> {

    Optional<AppUserEntity> findByEmailIgnoreCase(String email);
}
