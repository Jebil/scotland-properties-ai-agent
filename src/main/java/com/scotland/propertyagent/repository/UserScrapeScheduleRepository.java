package com.scotland.propertyagent.repository;

import com.scotland.propertyagent.entity.UserScrapeScheduleEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface UserScrapeScheduleRepository extends JpaRepository<UserScrapeScheduleEntity, String> {

    List<UserScrapeScheduleEntity> findByEnabledTrue();
}
