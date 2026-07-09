package com.tlcn.sportsnet_backend.repository;

import com.tlcn.sportsnet_backend.entity.ClubMedia;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ClubMediaRepository extends JpaRepository<ClubMedia, String> {
    List<ClubMedia> findByClubId(String clubId);
}
